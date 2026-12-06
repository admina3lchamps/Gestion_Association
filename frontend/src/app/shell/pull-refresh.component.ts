import { ChangeDetectionStrategy, Component, ElementRef, EventEmitter, Input, NgZone, OnDestroy, OnInit, Output, inject } from '@angular/core';
import { IconComponent } from '../components/icon.component';
import { reducedMotion } from '../utils/motion';

/** Distance (px) que le doigt doit parcourir vers le bas pour qu'un lâcher actualise l'écran : un grand mouvement */
const THRESHOLD_PX = 120;
/** Déplacement (px) à partir duquel le geste se reconnaît : vers le bas, ou autre chose (défilement, changement d'onglet) */
const SLOP_PX = 10;
/** Place de la pastille sous la barre du haut (px) : cachée, au repos pendant la lecture, tirée au plus loin */
const HIDDEN_PX = -48;
const REST_PX = 14;
const FAR_PX = 28;
/**
 * Là où le geste ne part jamais : champ de saisie (c'est une saisie), poignée ou bouton qui se glisse lui-même (image
 * du compte, blocs de l'Accueil, lignes à ordonner, barre d'une tâche de la chronologie).
 */
const BLOCKED = 'input, textarea, select, [contenteditable="true"], .avatar-btn, .home-grip, .home-size, .row-grip, [data-sort-grip], .nav-ed-grip, '
  + '.tl-bar, canvas';
/** Liste déroulante de la page restée dépliée (filtre, statut, responsable, « Réglages », couleurs) : on y choisit, on n'actualise pas */
const OPEN_LIST = 'main .popover, main .ms-panel, main .note-color-popover';

/** Geste suivi : point de départ, zones qui défilent autour de lui, et ce qu'il est devenu */
interface Pull {
  x: number;
  y: number;
  /** Zones qui défilent verticalement entre le point de départ et la page : le geste ne vaut que tant qu'elles sont en haut */
  scrollers: HTMLElement[];
  /** Le geste est reconnu : vers le bas, la pastille le suit */
  pulling: boolean;
  /** Animations réduites : la pastille paraît à sa place, sans suivre le doigt */
  still: boolean;
}

/**
 * Actualiser l'écran en le tirant vers le bas, sur un écran tactile (smartphone, tablette) : page en haut, un grand
 * glissement du doigt vers le bas fait sortir une pastille de sous la barre du haut ; lâché au-delà du seuil, `pulled`
 * est émis — la coquille relit alors l'écran (`AppComponent.refreshNow`) et la pastille tourne tant que `busy` est vrai.
 * Posé dans la barre du haut, dont il occupe le dessous (rien n'y reçoit d'appui).
 *
 * Le geste n'est qu'OBSERVÉ (écoutes passives, hors de la zone d'Angular) : rien n'est retenu au navigateur, le
 * défilement reste le sien. Il ne part que si rien ne peut défiler vers le haut sous le doigt — page en haut, zone qui
 * défile en haut elle aussi —, sans fenêtre, menu ni liste déroulante ouverts, hors des éléments de `BLOCKED` ; il
 * s'abandonne dès que la page défile, qu'un second doigt se pose ou qu'un autre geste a pris la main (ligne ou bloc
 * glissé après un appui long, image du compte tirée). Un geste de côté ne compte pas : il change d'onglet.
 *
 * Le même résultat s'obtient sans geste par « Actualiser », dans le menu du compte (souris, clavier, lecteur d'écran).
 */
@Component({
  selector: 'app-pull-refresh',
  standalone: true,
  imports: [IconComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  template: `
    <span class="pull-refresh" [class.busy]="busy" aria-hidden="true"><app-icon name="rotate-right"></app-icon></span>
    <span class="visually-hidden pull-refresh-status" role="status">{{ status }}</span>`
})
export class PullRefreshComponent implements OnInit, OnDestroy {
  /** Lecture en cours : la pastille reste sous la barre du haut et tourne ; un nouveau geste attend */
  @Input() busy = false;
  /** Ce qui est dit aux lecteurs d'écran (« Actualisation… », « Écran actualisé ») */
  @Input() status = '';
  /** Le doigt a été lâché au-delà du seuil */
  @Output() readonly pulled = new EventEmitter<void>();

  private readonly host: HTMLElement = inject(ElementRef).nativeElement;
  private readonly zone = inject(NgZone);
  private pull?: Pull;

  private get badge(): HTMLElement | null {
    return this.host.querySelector<HTMLElement>('.pull-refresh');
  }

  private readonly onStart = (e: TouchEvent): void => {
    this.abandon();
    const target = e.target instanceof Element ? e.target : null;
    if (this.busy || e.touches.length !== 1 || !target || !this.mayStart(target)) {
      return;
    }
    const scrollers = this.scrollersAround(target);
    if (scrollers.some((zone) => zone.scrollTop > 0)) {
      return;
    }
    this.pull = { x: e.touches[0].clientX, y: e.touches[0].clientY, scrollers, pulling: false, still: reducedMotion() };
  };

  private readonly onMove = (e: TouchEvent): void => {
    const pull = this.pull;
    if (!pull) {
      return;
    }
    const root = document.documentElement.classList;
    // Un autre geste a pris la main (ligne glissée, bouton tiré : il retient l'événement), ou la page s'est mise à défiler
    if (e.touches.length !== 1 || e.defaultPrevented || root.contains('reorder-dragging') || root.contains('side-reordering')
        || window.scrollY > 0 || pull.scrollers.some((zone) => zone.scrollTop > 0)) {
      this.abandon();
      return;
    }
    const dx = e.touches[0].clientX - pull.x;
    const dy = e.touches[0].clientY - pull.y;
    if (!pull.pulling) {
      if (Math.abs(dx) < SLOP_PX && Math.abs(dy) < SLOP_PX) {
        return;
      }
      if (dy <= 0 || dy < 1.5 * Math.abs(dx)) {
        // Vers le haut ou de côté : défilement, changement d'onglet
        this.pull = undefined;
        return;
      }
      pull.pulling = true;
      this.badge?.classList.add('pulling');
    }
    this.draw(pull, dy);
  };

  private readonly onEnd = (e: TouchEvent): void => {
    const pull = this.pull;
    this.pull = undefined;
    if (!pull?.pulling) {
      return;
    }
    const touch = e.changedTouches[0];
    const dx = touch ? touch.clientX - pull.x : 0;
    const dy = touch ? touch.clientY - pull.y : 0;
    // Lâché assez bas, et toujours plus bas que de côté (un geste fini de côté change d'onglet, il n'actualise pas)
    const released = e.type === 'touchend' && dy >= THRESHOLD_PX && dy >= Math.abs(dx) && window.scrollY <= 0
      && !pull.scrollers.some((zone) => zone.scrollTop > 0);
    if (released) {
      // La pastille passe de « tirée » à « en lecture » dans la même passe : elle ne repart pas se cacher entre les deux
      this.zone.run(() => this.pulled.emit());
    }
    this.rest();
  };

  ngOnInit(): void {
    this.zone.runOutsideAngular(() => {
      // Écoute au niveau du document, en fin de parcours : un geste retenu par un élément (preventDefault) se voit ici
      document.addEventListener('touchstart', this.onStart, { passive: true });
      document.addEventListener('touchmove', this.onMove, { passive: true });
      document.addEventListener('touchend', this.onEnd, { passive: true });
      document.addEventListener('touchcancel', this.onEnd, { passive: true });
    });
  }

  ngOnDestroy(): void {
    document.removeEventListener('touchstart', this.onStart);
    document.removeEventListener('touchmove', this.onMove);
    document.removeEventListener('touchend', this.onEnd);
    document.removeEventListener('touchcancel', this.onEnd);
  }

  /**
   * Le geste peut-il partir d'ici ? Dans la page ou la barre du haut, page en haut et non agrandie, sans fenêtre, menu
   * ni liste déroulante ouverts.
   */
  private mayStart(target: Element): boolean {
    return window.scrollY <= 0 && (window.visualViewport?.scale ?? 1) <= 1.01
      && !document.documentElement.classList.contains('has-overlay') && !document.querySelector(OPEN_LIST)
      && !!target.closest('main, header.top') && !target.closest(BLOCKED);
  }

  /** Zones qui défilent verticalement autour du point de départ (tableau des présences, chronologie, fil d'une conversation). */
  private scrollersAround(target: Element): HTMLElement[] {
    const zones: HTMLElement[] = [];
    for (let el: Element | null = target; el && el !== document.body; el = el.parentElement) {
      if (el instanceof HTMLElement && el.scrollHeight > el.clientHeight + 1 && /auto|scroll/.test(getComputedStyle(el).overflowY)) {
        zones.push(el);
      }
    }
    return zones;
  }

  /** La pastille suit le doigt : elle sort de sous la barre, et change d'aspect dès qu'un lâcher suffit. */
  private draw(pull: Pull, dy: number): void {
    const badge = this.badge;
    if (!badge) {
      return;
    }
    const progress = Math.max(0, dy / THRESHOLD_PX);
    badge.classList.toggle('armed', progress >= 1);
    badge.style.opacity = String(Math.min(1, progress));
    if (pull.still) {
      // Animations réduites : à sa place d'emblée, elle paraît en fondu
      badge.style.transform = `translateY(${REST_PX}px)`;
    } else {
      const y = progress <= 1 ? HIDDEN_PX + progress * (REST_PX - HIDDEN_PX) : REST_PX + Math.min(1, progress - 1) * (FAR_PX - REST_PX);
      badge.style.transform = `translateY(${y.toFixed(1)}px)`;
      badge.style.setProperty('--pull-turn', Math.min(1, progress).toFixed(2));
    }
  }

  /** Geste abandonné en route : la pastille rentre. */
  private abandon(): void {
    if (this.pull?.pulling) {
      this.rest();
    }
    this.pull = undefined;
  }

  /** Plus rien n'est posé par le geste : la feuille de style reprend la main (pastille cachée, ou en lecture). */
  private rest(): void {
    const badge = this.badge;
    if (badge) {
      badge.classList.remove('pulling', 'armed');
      badge.style.removeProperty('opacity');
      badge.style.removeProperty('transform');
      badge.style.removeProperty('--pull-turn');
    }
  }
}
