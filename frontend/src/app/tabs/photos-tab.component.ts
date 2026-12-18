import { Component, ElementRef, HostBinding, NgZone, OnDestroy, ViewChild, inject, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AppStateService } from '../services/app-state.service';
import { AppearanceService, PHOTO_SIZES } from '../services/appearance.service';
import { PhotoGroup, PhotosService } from '../services/photos.service';
import { IconComponent } from '../components/icon.component';
import { Photo, PhotoMemory, PhotoSize } from '../models/planning.models';

/** Hauteur visée d'une rangée de la mosaïque pour chaque taille de vignettes, en pixels : [ordinateur, smartphone] */
const ROW_HEIGHTS: Record<PhotoSize, [number, number]> = { xsmall: [96, 72], small: [132, 104], large: [176, 150], xlarge: [250, 230] };
const SIZE_LABELS: Record<PhotoSize, string> = { xsmall: 'Très petites', small: 'Petites', large: 'Grandes', xlarge: 'Très grandes' };

/**
 * Échanges › Photos : fil des photos et vidéos de l'association (stockées dans SharePoint), regroupées par activité, en
 * mosaïque (chaque photo en entier), avec filtres (année, saison, activité, favoris…), frise des dates, souvenirs et
 * recherche. La suite du fil se charge à l'approche du bas de la page. Chacun règle la taille des vignettes avec le
 * curseur de la barre (choix gardé par appareil avec ses préférences d'apparence).
 */
@Component({
  selector: 'section[app-photos-tab]',
  host: { class: 'panel' },
  standalone: true,
  imports: [CommonModule, FormsModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './photos-tab.component.html'
})
export class PhotosTabComponent implements OnDestroy {
  protected readonly photos = inject(PhotosService);
  protected readonly state = inject(AppStateService);
  protected readonly appearance = inject(AppearanceService);
  private readonly zone = inject(NgZone);
  private observer?: IntersectionObserver;
  private resizeObserver?: ResizeObserver;

  /** Même seuil que la feuille de style : pas appearance.isMobile, vrai aussi pour un téléphone tenu en paysage */
  private readonly narrowQuery = window.matchMedia('(max-width: 768px)');
  private narrow = this.narrowQuery.matches;
  private readonly onNarrowChange = (e: MediaQueryListEvent) => this.zone.run(() => (this.narrow = e.matches));

  constructor() {
    this.narrowQuery.addEventListener('change', this.onNarrowChange);
  }

  /** Présentation « fil par jour » (façon Google Photos) choisie par les administrateurs. */
  @HostBinding('class.photo-google') get google(): boolean {
    return this.photos.layout === 'google';
  }

  /** Curseur en cours de déplacement : la taille s'applique tout de suite, elle n'est enregistrée qu'au relâchement */
  private sizePreview: PhotoSize | null = null;

  /**
   * Taille des vignettes sans choix personnel : sur smartphone, le réglage des administrateurs (petites : 3 par rangée
   * environ ; grandes : 2 ; très grandes : 1) ; sur ordinateur, « grandes ».
   */
  private get defaultSize(): PhotoSize {
    return this.narrow ? this.state.photoThumbsMobile : 'large';
  }

  /** Taille des vignettes affichée : choix personnel pour cet appareil (AppearanceService), sinon taille par défaut. */
  get size(): PhotoSize {
    return this.sizePreview ?? this.appearance.photoSize ?? this.defaultSize;
  }

  /** Position du curseur (0 : très petites) et son libellé, lu par les lecteurs d'écran */
  get sizeIndex(): number {
    return PHOTO_SIZES.indexOf(this.size);
  }

  get sizeLabel(): string {
    return SIZE_LABELS[this.size];
  }

  readonly sizeMax = PHOTO_SIZES.length - 1;

  /** Curseur déplacé (souris, doigt, flèches du clavier) : nouvelle taille, sans recharger le fil. */
  previewSize(index: number | string): void {
    const size = PHOTO_SIZES[Number(index)];
    if (size && size !== this.size) {
      this.keepInView();
      this.sizePreview = size;
    }
  }

  /** Curseur relâché : le choix est enregistré pour cet appareil ; la taille par défaut n'est pas un choix personnel. */
  chooseSize(index: number | string): void {
    this.previewSize(index);
    const size = this.size;
    this.sizePreview = null;
    const choice = size === this.defaultSize ? null : size;
    if (choice !== this.appearance.photoSize) {
      this.appearance.setPhotoSize(choice);
    }
  }

  /** La photo du haut de l'écran y reste quand la taille change : le défilement suit la nouvelle hauteur des rangées. */
  private keepInView(): void {
    const cells = Array.from(document.querySelectorAll<HTMLElement>('.photo-group .photo-cell'));
    const anchor = cells.find((c) => c.getBoundingClientRect().bottom > 0);
    if (!anchor || window.scrollY === 0) {
      return;
    }
    const top = anchor.getBoundingClientRect().top;
    // Après la mise à jour de la mosaïque (fin de l'événement en cours), avant l'affichage
    this.zone.runOutsideAngular(() => requestAnimationFrame(() => {
      if (anchor.isConnected) {
        window.scrollBy(0, anchor.getBoundingClientRect().top - top);
      }
    }));
  }

  /** Hauteur visée d'une rangée de la mosaïque, selon la taille des vignettes et la largeur de l'écran. */
  @HostBinding('style.--photo-row.px') get rowHeight(): number {
    return ROW_HEIGHTS[this.size][this.narrow ? 1 : 0];
  }

  /** Espace entre les vignettes : plus serré dans la présentation par jour. */
  @HostBinding('style.--photo-gap.px') get gap(): number {
    return this.google ? (this.narrow ? 2 : 4) : (this.narrow ? 3 : 6);
  }

  /** Filtres montrés ou cachés par la personne ; à l'arrivée : montrés sur ordinateur, cachés sur smartphone. */
  private filtersToggle: boolean | null = null;

  get showFilters(): boolean {
    return this.filtersToggle ?? !this.appearance.isMobile;
  }

  toggleFilters(): void {
    this.filtersToggle = !this.showFilters;
  }

  /** Largeur disponible pour la mosaïque (0 tant qu'elle n'est pas mesurée) */
  private width = 0;
  private readonly boxes = new Map<number, { w: number; h: number }>();
  private laidOut: { groups: PhotoGroup[]; width: number; version: number; row: number; gap: number } | null = null;

  /** Repère sans hauteur, de la largeur des rangées : la mosaïque se recalcule quand elle change (fenêtre, menu replié). */
  @ViewChild('measure') set measure(ref: ElementRef<HTMLElement> | undefined) {
    this.resizeObserver?.disconnect();
    if (!ref) {
      return;
    }
    // Après la détection de changement en cours (le fil a déjà été évalué avec l'ancienne largeur), avant l'affichage
    void Promise.resolve().then(() => this.zone.run(() => (this.width = ref.nativeElement.clientWidth)));
    if ('ResizeObserver' in window) {
      this.resizeObserver = new ResizeObserver(() => {
        const width = ref.nativeElement.clientWidth;
        if (width !== this.width) {
          this.zone.run(() => (this.width = width));
        }
      });
      this.resizeObserver.observe(ref.nativeElement);
    }
  }

  /** Groupes du fil, la mosaïque étant à jour pour la largeur de l'écran. */
  get groups(): PhotoGroup[] {
    const groups = this.photos.groups();
    const at = this.laidOut;
    const row = this.rowHeight;
    const gap = this.gap;
    if (!at || at.groups !== groups || at.width !== this.width || at.version !== this.photos.ratioVersion || at.row !== row || at.gap !== gap) {
      this.boxes.clear();
      if (this.width > 0) {
        for (const g of groups) {
          justify(g.photos.map((p) => ({ id: p.id, ratio: this.photos.ratioOf(p) })), this.width, row, gap, this.boxes);
        }
      }
      this.laidOut = { groups, width: this.width, version: this.photos.ratioVersion, row, gap };
    }
    return groups;
  }

  /** Taille de la vignette dans la mosaïque (null avant la première mesure : la feuille de style s'en charge). */
  box(p: Photo): { w: number; h: number } | null {
    return this.boxes.get(p.id) ?? null;
  }

  /**
   * Bouton « Afficher plus » : recréé après chaque tranche, il déclenche la suivante dès qu'il approche de l'écran —
   * sauf après un échec (`photos.moreFailed`) : recréé lui aussi, et déjà près de l'écran, il la relancerait sans fin.
   */
  @ViewChild('more') set more(ref: ElementRef<HTMLElement> | undefined) {
    this.observer?.disconnect();
    if (ref && 'IntersectionObserver' in window) {
      this.observer = new IntersectionObserver((entries) => {
        if (entries.some((e) => e.isIntersecting) && !this.photos.moreFailed) {
          this.zone.run(() => this.photos.loadMore(true));
        }
      }, { rootMargin: '600px' });
      this.observer.observe(ref.nativeElement);
    }
  }

  ngOnDestroy(): void {
    this.observer?.disconnect();
    this.resizeObserver?.disconnect();
    this.narrowQuery.removeEventListener('change', this.onNarrowChange);
    clearTimeout(this.pressTimer);
  }

  private pressTimer?: ReturnType<typeof setTimeout>;
  /** Un appui long vient de cocher la photo : le clic qui suit le relâchement ne doit pas l'ouvrir ni la décocher */
  private pressed = false;

  /** Clic sur une vignette : ouvre la photo, ou la coche quand une sélection est en cours. */
  onTile(p: Photo): void {
    if (this.pressed) {
      this.pressed = false;
      return;
    }
    if (this.photos.selection.size > 0) {
      this.photos.toggleSelect(p);
    } else {
      this.photos.openPhoto(p);
    }
  }

  /**
   * Téléphone : un appui long commence la sélection par cette photo. Deux signaux, le premier arrivé l'emporte : notre
   * minuterie (une demi-seconde sans bouger) et l'événement « menu contextuel » que le téléphone émet pour un appui long
   * (il peut interrompre le toucher juste avant la fin de la minuterie).
   */
  onPressStart(p: Photo): void {
    this.pressed = false;
    clearTimeout(this.pressTimer);
    this.pressTimer = setTimeout(() => this.zone.run(() => this.longPress(p)), 500);
  }

  /** Le doigt a bougé (défilement) ou le toucher est interrompu : ce n'est pas un appui long. */
  onPressEnd(): void {
    clearTimeout(this.pressTimer);
  }

  /** Doigt relevé : le clic qui suit un appui long est ignoré, pas les suivants. */
  onTouchEnd(): void {
    clearTimeout(this.pressTimer);
    if (this.pressed) {
      setTimeout(() => (this.pressed = false), 350);
    }
  }

  onContextMenu(event: Event, p: Photo): void {
    if (this.appearance.isMobile) {
      // Pas de menu de l'image : l'appui long sert à cocher
      event.preventDefault();
      this.longPress(p);
    }
  }

  private longPress(p: Photo): void {
    clearTimeout(this.pressTimer);
    if (this.pressed) {
      return;
    }
    this.pressed = true;
    if (!this.photos.selection.has(p.id)) {
      this.photos.toggleSelect(p);
    }
  }

  /** La frise des dates ne s'affiche que s'il y a plusieurs mois entre lesquels choisir. */
  get showScrub(): boolean {
    const years = this.photos.scrub;
    return !!this.photos.filters.until || years.length > 1 || (years.length === 1 && years[0].months.length > 1);
  }

  trackYear(_: number, y: { year: number }): number {
    return y.year;
  }

  trackMonth(_: number, m: { month: string }): string {
    return m.month;
  }

  trackMemory(_: number, m: PhotoMemory): number {
    return m.yearsAgo;
  }

  trackGroup(_: number, g: PhotoGroup): string {
    return g.key;
  }

  trackPhoto(_: number, p: Photo): number {
    return p.id;
  }

  trackAlbum(_: number, a: { album: string }): string {
    return a.album;
  }
}

/**
 * Mosaïque « justifiée » : les photos gardent leur format ; chaque rangée occupe toute la largeur, à une hauteur aussi
 * proche que possible de `target`. La dernière rangée, incomplète, reste à la hauteur visée (alignée à gauche).
 */
export function justify(items: { id: number; ratio: number }[], width: number, target: number, gap: number,
                        out: Map<number, { w: number; h: number }>): void {
  // Marge d'un demi-pixel : des largeurs arrondies ne doivent jamais faire passer une photo à la ligne
  const heightOf = (ratios: number, count: number) => (width - 0.5 - gap * (count - 1)) / ratios;
  const place = (row: { id: number; ratio: number }[], height: number) => {
    for (const item of row) {
      out.set(item.id, { w: Math.floor(Math.min(width, item.ratio * height) * 100) / 100, h: Math.floor(height * 100) / 100 });
    }
  };
  let row: { id: number; ratio: number }[] = [];
  let ratios = 0;
  for (const item of items) {
    const before = row.length > 0 ? heightOf(ratios, row.length) : Infinity;
    const after = heightOf(ratios + item.ratio, row.length + 1);
    if (after > target) {
      row.push(item);
      ratios += item.ratio;
      continue;
    }
    // La rangée est pleine : avec ou sans cette photo, selon ce qui approche le plus la hauteur visée
    if (before <= target * 1.4 && before - target < target - after) {
      place(row, before);
      row = [item];
      ratios = item.ratio;
    } else {
      row.push(item);
      place(row, after);
      row = [];
      ratios = 0;
    }
  }
  if (row.length > 0) {
    place(row, Math.min(target, heightOf(ratios, row.length)));
  }
}
