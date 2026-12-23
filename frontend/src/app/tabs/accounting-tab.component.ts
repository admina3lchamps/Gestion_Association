import { PluralPipe } from '../components/plural.pipe';
import { AfterViewChecked, ChangeDetectionStrategy, Component, DoCheck, ElementRef, HostListener, OnDestroy, OnInit, ViewChild, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { NavService } from '../services/nav.service';
import { AccountingService, AccountingView, EntryRow, ForecastActivityRow } from '../services/accounting.service';
import { AppearanceService } from '../services/appearance.service';
import { IconComponent } from '../components/icon.component';
import { DateInputComponent } from '../components/date-input.component';
import { RowSortDirective } from '../components/row-sort.directive';
import { MultiChoiceComponent } from '../components/multi-choice.component';
import { KeepUnitsPipe } from '../components/keep-units.pipe';
import { ATTACHMENT_ACCEPT, ATTACHMENT_HINT } from '../utils/attachment-types';

/** Application restée en arrière-plan plus longtemps que cela : l'écran est relu au retour (un autre membre a pu saisir). */
const STALE_AFTER_MS = 60_000;
/** Espace gardé entre la liste « Réglages » et le bord de l'écran, en pixels */
const SETTINGS_MARGIN = 12;

/**
 * Onglet « Comptabilité » (administrateurs ; bureau, une fois qu'ils la lui ont ouverte) : soldes des comptes, journal des
 * recettes, dépenses et mouvements, chèques et remises, bilan par événement, section Gym, bilan de l'exercice — de la
 * comptabilité affichée : la principale, ou une comptabilité à part (Gym, fête…), choisie par sa puce.
 * Posé sur <section class="panel" app-accounting-tab>, chargé à la demande (@defer) ; données et actions :
 * AccountingService, que la coquille ne connaît pas — l'écran le prévient donc lui-même de son arrivée et de son départ.
 */
@Component({
  selector: 'section[app-accounting-tab]',
  host: { class: 'panel' },
  standalone: true,
  imports: [PluralPipe, CommonModule, FormsModule, IconComponent, DateInputComponent, RowSortDirective, MultiChoiceComponent, KeepUnitsPipe],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './accounting-tab.component.html'
})
export class AccountingTabComponent implements OnInit, DoCheck, AfterViewChecked, OnDestroy {
  protected readonly acc = inject(AccountingService);
  /** Justificatifs : types proposés par le sélecteur de fichiers, et infobulle du bouton d'ajout. */
  protected readonly attachmentAccept = ATTACHMENT_ACCEPT;
  protected readonly attachmentHint = ATTACHMENT_HINT;
  protected readonly nav = inject(NavService);
  /** Smartphone : listes déroulantes à la place des puces (comptabilités) et des onglets (rubriques) */
  protected readonly appearance = inject(AppearanceService);

  @ViewChild('exerciseSelect') private exerciseSelect?: ElementRef<HTMLSelectElement>;
  @ViewChild('bookSelect') private bookSelect?: ElementRef<HTMLSelectElement>;
  @ViewChild('viewSelect') private viewSelect?: ElementRef<HTMLSelectElement>;
  @ViewChild('settingsToggle') private settingsToggle?: ElementRef<HTMLButtonElement>;

  /**
   * Smartphone : les filtres du Journal sont dépliés — par « Filtres », ou parce qu'un choix vient d'être fait dans
   * l'une de leurs listes (ils le sont de toute façon quand un filtre est choisi)
   */
  filtersOpen = false;
  /** La liste du bouton « Réglages » est dépliée */
  settingsOpen = false;
  private hiddenAt = 0;
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  ngOnInit(): void {
    this.acc.open();
  }

  /** Compte ou « Vue comme » changés pendant que l'écran est affiché : il est relu pour le nouveau profil. */
  ngDoCheck(): void {
    this.acc.follow();
  }

  /**
   * La liste des exercices montre toujours celui qui est affiché : un choix resté sans suite (lecture en échec) y est
   * défait. Une liste ne suit pas d'elle-même un modèle resté le même.
   */
  ngAfterViewChecked(): void {
    const select = this.exerciseSelect?.nativeElement;
    const shown = this.acc.exercise?.id;
    if (select && shown != null && !this.acc.switching && select.value !== String(shown)) {
      select.value = String(shown);
    }
    // Smartphone : de même les listes « Comptabilité » (celle qui est demandée, comme la puce marquée) et « Rubrique »
    this.keep(this.bookSelect, this.acc.bookId == null ? '' : String(this.acc.bookId));
    this.keep(this.viewSelect, this.acc.view);
    this.followAdding();
    if (this.focusToggle) {
      this.focusToggle = false;
      this.host.nativeElement.querySelector<HTMLElement>('.acc-select-toggle')?.focus();
    }
    if (this.showCopy) {
      this.showCopy = false;
      const card = this.host.nativeElement.querySelector<HTMLElement>('.acc-entry-card');
      if (card) {
        card.scrollTop = 0;
        card.tabIndex = -1;
        card.focus({ preventScroll: true });
      }
    }
    this.placeBulkBar();
    this.placeSettings();
  }

  private keep(list: ElementRef<HTMLSelectElement> | undefined, value: string): void {
    const select = list?.nativeElement;
    if (select && select.value !== value) {
      select.value = value;
    }
  }

  /** « Sélectionner » vient d'être actionné, ou « Terminer » : le bouton a changé de place, le foyer le suit */
  private focusToggle = false;
  /** « Dupliquer » vient d'être actionné : la fenêtre montre la copie, à présenter depuis le haut */
  private showCopy = false;

  /**
   * « Dupliquer » : la fenêtre passe à la copie. Le bouton actionné n'y est plus : le foyer va à la fenêtre elle-même
   * (pas à un champ — le clavier d'un téléphone la couvrirait), remontée en haut : la copie se relit depuis sa date.
   */
  duplicate(): void {
    this.showCopy = this.acc.duplicateEntry();
  }
  /** Largeur de l'écran et taille du texte pour lesquelles la barre de sélection a été placée */
  private bulkBarKey = '';

  /**
   * « Sélectionner » laisse place à « Terminer », dans la barre de sélection, et inversement : le foyer suit le bouton
   * (il était sur celui qui vient de disparaître). Aussi actionné par le retour du téléphone (bouton caché de la
   * barre) : il termine la sélection au lieu de quitter l'écran.
   */
  toggleSelecting(): void {
    this.acc.toggleSelecting();
    this.focusToggle = true;
  }

  /** Rubrique choisie dans la liste du smartphone. */
  setView(view: string): void {
    this.acc.setView(view as AccountingView);
  }

  /**
   * La barre de sélection se fige sous la barre du haut et la barre d'onglets, dont la hauteur dépend de l'appareil
   * et de la taille du texte : mesurée quand la sélection commence, puis quand l'une ou l'autre change.
   */
  private placeBulkBar(): void {
    if (!this.acc.selecting) {
      this.bulkBarKey = '';
      return;
    }
    const key = `${window.innerWidth}|${this.appearance.fontScale}`;
    if (key !== this.bulkBarKey) {
      this.bulkBarKey = key;
      const height = (selector: string): number => document.querySelector<HTMLElement>(selector)?.offsetHeight ?? 0;
      this.host.nativeElement.style.setProperty('--acc-bulk-top', `${height('.top') + height('.main .sub-bar')}px`);
    }
  }

  /**
   * Fenêtre d'une écriture, « + Ajouter… » : la liste laisse place au champ du nom, puis revient — le foyer suit (il
   * était sur l'élément qui vient de disparaître), pour que la saisie continue au clavier.
   */
  private followAdding(): void {
    const adding = this.acc.adding;
    if (adding === this.addingShown) {
      return;
    }
    const before = this.addingShown;
    this.addingShown = adding;
    if (this.acc.entryOpen) {
      const list = before === 'mode' ? 'acc-mode' : before === 'scope' ? 'acc-scope' : 'acc-category';
      document.getElementById(adding ? 'acc-adding-name' : list)?.focus();
    }
  }

  ngOnDestroy(): void {
    this.acc.leave();
  }

  /** Ce que la fenêtre d'une écriture montrait au dernier rendu : la liste, ou le champ d'ajout de l'une d'elles */
  private addingShown = '';

  @HostListener('document:visibilitychange')
  onVisibilityChange(): void {
    if (document.hidden) {
      this.hiddenAt = Date.now();
    } else if (this.hiddenAt && Date.now() - this.hiddenAt > STALE_AFTER_MS) {
      this.hiddenAt = 0;
      this.acc.refresh();
    }
  }

  toggleSettings(): void {
    this.settingsOpen = !this.settingsOpen;
  }

  /** Largeur de l'écran et bords du bouton pour lesquels la liste « Réglages » a été placée */
  private settingsKey = '';

  /**
   * La liste « Réglages » est plus large que son bouton — bien plus quand le téléphone agrandit le texte sans agrandir
   * la mise en page (taille de police d'Android) —, et le bouton n'est pas toujours du même côté : dernier de sa rangée
   * sur ordinateur et sur un petit smartphone, premier de la rangée suivante dès que trois boutons tiennent de front.
   * La liste part donc du bord du bouton d'où l'écran lui laisse le plus de place (le droit à place égale), et ne
   * dépasse pas cette place — jamais hors de l'écran. Mesuré quand elle se déplie, puis quand la largeur de l'écran ou
   * la place du bouton change ; posé sur l'élément lui-même, comme la place de la barre de sélection.
   */
  private placeSettings(): void {
    const toggle = this.settingsOpen ? this.settingsToggle?.nativeElement : undefined;
    const holder = toggle?.parentElement;
    if (!toggle || !holder) {
      this.settingsKey = '';
      return;
    }
    const box = toggle.getBoundingClientRect();
    const width = document.documentElement.clientWidth;
    const key = `${width}|${Math.round(box.left)}|${Math.round(box.right)}`;
    // (un écran redessiné pendant que la liste est dépliée a un élément neuf, sans rien de posé)
    if (key !== this.settingsKey || !holder.style.getPropertyValue('--acc-settings-room')) {
      this.settingsKey = key;
      const fromLeft = width - box.left > box.right + 1;
      holder.classList.toggle('from-left', fromLeft);
      holder.style.setProperty('--acc-settings-room', `${Math.max(0, Math.floor((fromLeft ? width - box.left : box.right) - SETTINGS_MARGIN))}px`);
    }
  }

  /** Échap, ou retour du téléphone (bouton caché actionné par la coquille) : la liste se replie, le foyer revient au bouton. */
  @HostListener('document:keydown.escape')
  closeSettings(): void {
    if (this.settingsOpen) {
      this.settingsOpen = false;
      this.settingsToggle?.nativeElement.focus();
    }
  }

  /** Un appui ailleurs que dans « Réglages » replie la liste. */
  @HostListener('document:click', ['$event'])
  onDocumentClick(event: Event): void {
    if (this.settingsOpen && !this.host.nativeElement.querySelector('.acc-settings')?.contains(event.target as Node)) {
      this.settingsOpen = false;
    }
  }

  /**
   * Ouvre la fenêtre d'un réglage ; la liste se replie. Le foyer passe d'abord au bouton « Réglages » : la ligne
   * choisie disparaît avec la liste, et la coquille rend le foyer, à la fermeture de la fenêtre, à ce qui l'avait
   * quand elle s'est ouverte.
   */
  openSetting(which: 'accounts' | 'categories' | 'scopes' | 'modes' | 'books'): void {
    this.settingsOpen = false;
    this.settingsToggle?.nativeElement.focus();
    if (this.acc.switching) {
      return;
    }
    if (which === 'accounts') {
      this.acc.accountsOpen = true;
    } else if (which === 'categories') {
      this.acc.categoriesOpen = true;
    } else if (which === 'scopes') {
      this.acc.scopesOpen = true;
    } else if (which === 'modes') {
      this.acc.modesOpen = true;
    } else {
      this.acc.openBooks();
    }
  }

  get filtersShown(): boolean {
    return this.filtersOpen || this.acc.narrowed;
  }

  /** Replier les filtres les retire : un filtre caché n'est jamais actif. */
  toggleFilters(): void {
    if (this.filtersShown) {
      this.filtersOpen = false;
      this.acc.resetChoices();
    } else {
      this.filtersOpen = true;
    }
  }

  /** Par identifiant ; la « Section Gym », seule à pouvoir n'en avoir aucun, n'est jamais dans une liste. */
  trackById(_: number, item: { id: number | null }): number | null {
    return item.id;
  }

  trackByRow(_: number, row: EntryRow): number {
    return row.entry.id;
  }

  /** Ligne d'un rattachement ou d'une nature, solde suivi : par sa clé. */
  trackByKey(_: number, row: { key: string }): string {
    return row.key;
  }

  trackByForecastActivity(_: number, activity: ForecastActivityRow): number {
    return activity.activityId;
  }

  trackByCode(_: number, mode: { code: string }): string {
    return mode.code;
  }

  trackBySeason(_: number, group: { season: string }): string {
    return group.season;
  }

  /** Justificatif en attente : l'objet lui-même (deux fichiers peuvent porter le même nom). */
  trackByItem<T>(_: number, item: T): T {
    return item;
  }
}
