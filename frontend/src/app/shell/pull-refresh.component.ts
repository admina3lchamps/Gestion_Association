import { ChangeDetectionStrategy, Component, ElementRef, EventEmitter, Input, NgZone, OnDestroy, OnInit, Output, inject } from '@angular/core';
import { IconComponent } from '../components/icon.component';
import { reducedMotion } from '../utils/motion';

/** Distance (px) que le doigt doit parcourir vers le bas pour qu'un lâcher actualise l'écran : un grand mouvement */
const THRESHOLD_PX = 120;
/**
 * Déplacement (px) à partir duquel le geste se reconnaît : vers le bas, ou autre chose (défilement, changement
 * d'onglet). En deçà, c'est encore un appui : rien n'est retenu — un `touchmove` retenu trop tôt peut faire perdre son
 * clic à un appui qui glisse de quelques pixels.
 */
const SLOP_PX = 10;
/**
 * Le même, quand c'est le PREMIER `touchmove` que la page reçoit pour ce geste. Le défilement ne se retient
 * (`preventDefault`) qu'à partir du premier `touchmove` que le navigateur livre — s'il passe, la page défile et les
 * suivants ne sont plus « cancelable ». Or Chrome (le moteur de l'application Android) n'en livre aucun tant que le
 * doigt n'est pas sorti de sa zone de tolérance (mesuré sous Chrome piloté : le premier arrive à 16 px ; la tolérance
 * d'un téléphone est plus courte) : ce premier événement est déjà un vrai déplacement, et la décision se prend sur
 * lui. Un navigateur qui livre les `touchmove` dès le premier pixel (iPhone) reçoit d'abord de petits mouvements,
 * sous ce seuil : la décision y attend `SLOP_PX`.
 */
const FIRST_SLOP_PX = 6;
/** « En haut », à ce nombre de pixels près : un défilement arrêté à deux pixels du haut ne se voit pas, et le geste doit partir */
const TOP_SLACK_PX = 3;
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
/**
 * Écran « en profondeur » qui, sur smartphone, couvre tout l'écran — barre du haut comprise (conversation ouverte de la
 * messagerie : `position: fixed`) : le geste n'y part pas. La pastille, sous la barre du haut, ne s'y verrait pas ; le
 * clavier se fermerait sans raison visible ; et son fil se relève seul.
 */
const COVERING = '.chat-thread';
/**
 * Liste déroulante de la page restée dépliée (filtre, statut, responsable, « Réglages », couleurs d'une note ou d'un
 * événement, « Joindre » de la messagerie) : on y choisit, on n'actualise pas
 */
const OPEN_LIST = 'main .popover, main .ms-panel, main .note-color-popover, main .cp-panel, main .chat-attach-menu';

/** Geste suivi : point de départ, zones qui défilent autour de lui, et ce qu'il est devenu */
interface Pull {
  x: number;
  y: number;
  /** Zones qui défilent verticalement entre le point de départ et la page : le geste ne part que si elles sont en haut */
  scrollers: HTMLElement[];
  /** Un `touchmove` a déjà été reçu pour ce geste (voir `FIRST_SLOP_PX`) */
  moved: boolean;
  /** Le geste est reconnu : vers le bas, la pastille le suit */
  pulling: boolean;
  /** Où en est le doigt sous son point de départ (px), et le plus bas qu'il soit descendu */
  dy: number;
  low: number;
  /** Animations réduites : la pastille paraît à sa place, sans suivre le doigt */
  still: boolean;
}

/**
 * Actualiser l'écran en le tirant vers le bas, sur un écran tactile (smartphone, tablette) : page en haut, un grand
 * glissement du doigt vers le bas fait sortir une pastille de sous la barre du haut ; lâché au-delà du seuil, `pulled`
 * est émis — la coquille relit alors l'écran (`AppComponent.refreshNow`) et la pastille tourne tant que `busy` est vrai.
 * Posé dans la barre du haut, dont il occupe le dessous (rien n'y reçoit d'appui).
 *
 * Le geste ne part que si rien ne peut défiler vers le haut sous le doigt — page en haut, zone qui défile en haut elle
 * aussi, à `TOP_SLACK_PX` près —, sans fenêtre, menu ni liste déroulante ouverts, hors des éléments de `BLOCKED` et
 * d'un écran qui couvre la barre du haut (`COVERING`).
 *
 * Tant qu'il n'est pas reconnu, il n'est qu'observé : le défilement reste au navigateur (un geste vers le haut ou de
 * côté n'est jamais retenu : il défile, il change d'onglet). Reconnu — vers le bas —, il RETIENT le défilement
 * (`preventDefault` sur `touchmove`, écouté sans `passive`) jusqu'au lâcher : un doigt ne descend pas en ligne droite,
 * et sous Chrome le moindre retour vers le haut ferait défiler la page de ce retour (défilement « accroché » au doigt)
 * — le geste s'abandonnait, la page restait défilée d'un pixel qu'on ne voit pas, et le geste suivant ne partait plus.
 * Là où le défilement ne se retient pas (événement non « cancelable »), il est toléré, et ce que la page ou une zone a
 * défilé pendant le geste est remis en haut au lâcher. Parti de côté plus qu'il n'est descendu, le geste reste suivi
 * mais ne vaut plus (pastille désarmée : lâcher ne fait rien).
 *
 * Il est rendu au navigateur — qui reprend alors le défilement — quand le doigt repasse au-dessus de son point de
 * départ (c'est devenu un défilement) ; il s'abandonne aussi quand un second doigt se pose ou qu'un autre geste a
 * pris la main (ligne ou bloc glissé après un appui long, image du compte tirée).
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
    // Un toucher qui commence pendant un geste suivi est un second doigt : le geste s'abandonne, et ce que le retour
    // du doigt a fait défiler est remis en haut (son `touchstart` arrive avant tout `touchmove` à deux doigts)
    this.abandon(true);
    const target = e.target instanceof Element ? e.target : null;
    if (this.busy || e.touches.length !== 1 || !target || !this.mayStart(target)) {
      return;
    }
    const scrollers = this.scrollersAround(target);
    if (scrollers.some((zone) => zone.scrollTop > TOP_SLACK_PX)) {
      return;
    }
    this.pull = { x: e.touches[0].clientX, y: e.touches[0].clientY, scrollers, moved: false, pulling: false, dy: 0, low: 0,
      still: reducedMotion() };
  };

  private readonly onMove = (e: TouchEvent): void => {
    const pull = this.pull;
    if (!pull) {
      return;
    }
    const root = document.documentElement.classList;
    // Un autre geste a pris la main (ligne glissée, bouton tiré : il retient l'événement) : la page est à lui
    if (e.defaultPrevented || root.contains('reorder-dragging') || root.contains('side-reordering')) {
      this.abandon(false);
      return;
    }
    // Un second doigt s'est posé (filet : son `touchstart` a déjà fait abandonner le geste)
    if (e.touches.length !== 1) {
      this.abandon(true);
      return;
    }
    const dx = e.touches[0].clientX - pull.x;
    const dy = e.touches[0].clientY - pull.y;
    if (!pull.pulling) {
      const reach = pull.moved ? SLOP_PX : FIRST_SLOP_PX;
      pull.moved = true;
      if (Math.abs(dx) < reach && Math.abs(dy) < reach) {
        return;
      }
      if (dy <= 0 || dy < 1.5 * Math.abs(dx)) {
        // Vers le haut ou de côté : défilement, changement d'onglet
        this.pull = undefined;
        return;
      }
      pull.pulling = true;
      this.badge?.classList.add('pulling');
    } else if (dy <= 0) {
      // Le doigt est repassé au-dessus de son point de départ : c'est devenu un défilement, rendu au navigateur
      this.abandon(false);
      return;
    }
    pull.dy = dy;
    pull.low = Math.max(pull.low, dy);
    // Geste reconnu : la page ne défile pas sous lui (un retour du doigt, même d'un pixel, la ferait défiler d'autant)
    if (e.cancelable) {
      e.preventDefault();
    }
    this.draw(pull, dx, dy);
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
    if (touch) {
      pull.dy = dy;
    }
    this.unscroll(pull);
    if (e.type === 'touchend' && PullRefreshComponent.enough(dx, dy)) {
      // La pastille passe de « tirée » à « en lecture » dans la même passe : elle ne repart pas se cacher entre les deux
      this.zone.run(() => this.pulled.emit());
    }
    this.rest();
  };

  ngOnInit(): void {
    this.zone.runOutsideAngular(() => {
      // Écoute au niveau du document, en fin de parcours : un geste retenu par un élément (preventDefault) se voit ici
      document.addEventListener('touchstart', this.onStart, { passive: true });
      // (sans `passive` : le geste reconnu retient le défilement ; hors de lui, rien n'est jamais retenu)
      document.addEventListener('touchmove', this.onMove, { passive: false });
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
    return window.scrollY <= TOP_SLACK_PX && (window.visualViewport?.scale ?? 1) <= 1.01
      && !document.documentElement.classList.contains('has-overlay') && !document.querySelector(OPEN_LIST)
      && !!target.closest('main, header.top') && !target.closest(BLOCKED) && !PullRefreshComponent.covered(target);
  }

  /** Le point de départ est dans un écran qui couvre la barre du haut (`COVERING`, quand il est en position fixe). */
  private static covered(target: Element): boolean {
    const screen = target.closest(COVERING);
    return !!screen && getComputedStyle(screen).position === 'fixed';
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

  /**
   * Lâché ici, le doigt actualise : assez bas, et toujours plus bas que de côté (un geste fini de côté change d'onglet).
   * Une seule règle pour l'aspect de la pastille et pour le lâcher.
   */
  private static enough(dx: number, dy: number): boolean {
    return dy >= THRESHOLD_PX && dy >= Math.abs(dx);
  }

  /** La pastille suit le doigt : elle sort de sous la barre, et change d'aspect dès qu'un lâcher suffit. */
  private draw(pull: Pull, dx: number, dy: number): void {
    const badge = this.badge;
    if (!badge) {
      return;
    }
    const progress = Math.max(0, dy / THRESHOLD_PX);
    badge.classList.toggle('armed', PullRefreshComponent.enough(dx, dy));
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

  /**
   * Geste abandonné en route : la pastille rentre. `unscroll` : ce que le retour du doigt a fait défiler pendant le
   * geste (défilement qui ne se retenait pas) est remis en haut — pas quand un autre geste a pris la main : la page
   * est alors à lui (une ligne glissée près du bas de l'écran la fait défiler).
   */
  private abandon(unscroll = false): void {
    const pull = this.pull;
    this.pull = undefined;
    if (pull?.pulling) {
      if (unscroll) {
        this.unscroll(pull);
      }
      this.rest();
    }
  }

  /**
   * Remet en haut la page et les zones du geste, s'il les a fait défiler. Il n'est parti que parce qu'elles étaient en
   * haut : là où le défilement ne se retient pas, le retour du doigt les fait défiler d'autant — sans cela, un écart
   * d'un pixel, invisible, empêcherait le geste suivant de partir. Seul ce défilement-là est défait : il ne dépasse
   * pas le retour du doigt depuis son point le plus bas (un défilement plus long vient d'ailleurs, et reste).
   */
  private unscroll(pull: Pull): void {
    const back = pull.low - pull.dy + TOP_SLACK_PX;
    if (window.scrollY > 0 && window.scrollY <= back) {
      window.scrollTo(0, 0);
    }
    for (const zone of pull.scrollers) {
      if (zone.scrollTop > 0 && zone.scrollTop <= back) {
        zone.scrollTop = 0;
      }
    }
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
