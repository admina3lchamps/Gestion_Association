/**
 * Glisser à pointeur : UN seul mécanisme pour la souris, le stylet et le doigt, sans Angular ni bibliothèque
 * (événements Pointer : le glisser-déposer HTML5 ne marche pas au doigt).
 *
 *  - souris, stylet : le glisser commence dès que le pointeur s'éloigne de quelques pixels (en deçà : simple clic) ;
 *  - doigt : il commence après un APPUI LONG sans bouger (vibration brève si le téléphone le permet) ; un toucher
 *    bref ou un glissement sans appui long est laissé au navigateur, qui fait défiler la page comme d'habitude ;
 *  - près du haut ou du bas de l'écran, la page défile toute seule (ou, dans une fenêtre, l'élément `scroller`) ;
 *  - `Échap`, ou un geste repris par le navigateur (`pointercancel`), annule.
 *
 * Emploi (Accueil : `pages/home-page.component.ts`) :
 *  1. une fois, sur un élément qui contient les poignées : `guardTouchDrag(element)` — écouteur `touchmove` non passif
 *     posé à l'avance (iOS n'honore pas un écouteur ajouté pendant le geste), qui ne retient le défilement de la page
 *     QUE pendant un glisser au doigt en cours ;
 *  2. sur la poignée : `(pointerdown)="…pointerDrag($event, { start, move, end })"`, appelé hors de la zone d'Angular
 *     (nombreux `pointermove`) ; styles de la poignée : `touch-action: pan-y` (le défilement vertical reste au
 *     navigateur tant que rien n'est attrapé), `user-select: none`, `-webkit-touch-callout: none`, et `contextmenu`
 *     neutralisé (menu de l'appui long, WebView Android comprise).
 * Pendant le glisser, <html> porte la classe `reorder-dragging` (pas de sélection de texte ; app.component.css).
 * Ce fichier ne déplace rien lui-même : l'appelant affiche l'élément saisi et le repère d'insertion, et applique le
 * nouvel ordre dans `end(true)`. Toute fonction de glisser garde une alternative au clavier (WCAG 2.1, 2.5.7).
 */
export interface PointerDrag {
  /** Doigt : durée de l'appui long qui attrape l'élément (ms ; défaut 450) ; 0 : glisser immédiat, comme à la souris. */
  longPress?: number;
  /**
   * Élément qui défile près de ses bords pendant le glisser, à la place de la page : liste dans une fenêtre (la page
   * derrière ne doit pas bouger). Les lignes d'une fenêtre : `components/row-sort.directive.ts`.
   */
  scroller?: HTMLElement;
  /** Le glisser commence ; `touch` : au doigt. Suivi aussitôt d'un premier `move`. */
  start(touch: boolean): void;
  /** Position du pointeur dans la fenêtre (clientX, clientY) ; rappelé quand la page défile toute seule. */
  move(x: number, y: number): void;
  /** Fin du glisser : `dropped` vrai au lâcher, faux s'il est annulé (Échap, geste repris par le navigateur). */
  end(dropped: boolean): void;
}

/** Durée de l'appui (ms) avant d'attraper au doigt : celle des listes de Notes, « À faire » et Stocks (TileReorderDirective) */
const LONG_PRESS_MS = 450;
/** Doigt : déplacement (px) au-delà duquel l'appui est un défilement de la page */
const TOUCH_SLOP_PX = 10;
/** Souris : déplacement (px) à partir duquel le glisser commence */
const MOUSE_START_PX = 4;
/**
 * Bandes (px) en haut et en bas de l'écran où la page défile — la barre du haut de l'application comprise, et au doigt
 * la barre de navigation du bas —, et pas du défilement (px toutes les 16 ms)
 */
const SCROLL_TOP_PX = 110;
const SCROLL_BOTTOM_PX = 64;
const SCROLL_BOTTOM_TOUCH_PX = 120;
const SCROLL_STEP_PX = 12;
/** Bande (px) en haut et en bas d'un élément qui défile lui-même (`scroller`) */
const SCROLLER_EDGE_PX = 48;

/** Un seul glisser à la fois */
let busy = false;
/** Glisser au doigt en cours : le défilement de la page est retenu (voir guardTouchDrag) */
let touchDragging = false;

/**
 * À poser une fois sur un élément qui contient les poignées : retient le défilement de la page pendant un glisser au
 * doigt, et seulement alors. Rend la fonction qui retire l'écouteur.
 */
export function guardTouchDrag(container: HTMLElement): () => void {
  const guard = (e: TouchEvent) => {
    if (touchDragging && e.cancelable) {
      e.preventDefault();
    }
  };
  container.addEventListener('touchmove', guard, { passive: false });
  return () => container.removeEventListener('touchmove', guard);
}

/** À appeler dans le `pointerdown` d'une poignée (ou d'une ligne) : suit le pointeur jusqu'au lâcher. */
export function pointerDrag(down: PointerEvent, drag: PointerDrag): void {
  if (busy || (down.pointerType === 'mouse' && down.button !== 0)) {
    return;
  }
  busy = true;
  const handle = down.currentTarget as HTMLElement;
  const touch = down.pointerType === 'touch';
  const wait = touch ? drag.longPress ?? LONG_PRESS_MS : 0;
  let x = down.clientX;
  let y = down.clientY;
  let active = false;
  let pressTimer: ReturnType<typeof setTimeout> | undefined;
  let scrollTimer: ReturnType<typeof setInterval> | undefined;

  const begin = (): void => {
    active = true;
    touchDragging = touch;
    document.documentElement.classList.add('reorder-dragging');
    window.getSelection()?.removeAllRanges();
    if (touch) {
      navigator.vibrate?.(20);
    }
    drag.start(touch);
    drag.move(x, y);
    // Page plus haute que l'écran : elle défile tant que le pointeur reste près d'un bord
    scrollTimer = setInterval(() => {
      const box = drag.scroller;
      if (box) {
        const edges = box.getBoundingClientRect();
        const move = y < edges.top + SCROLLER_EDGE_PX ? -SCROLL_STEP_PX : y > edges.bottom - SCROLLER_EDGE_PX ? SCROLL_STEP_PX : 0;
        const from = box.scrollTop;
        if (move !== 0) {
          box.scrollTop = from + move;
        }
        if (box.scrollTop !== from) {
          drag.move(x, y);
        }
        return;
      }
      const bottom = window.innerHeight - (touch ? SCROLL_BOTTOM_TOUCH_PX : SCROLL_BOTTOM_PX);
      const step = y < SCROLL_TOP_PX ? -SCROLL_STEP_PX : y > bottom ? SCROLL_STEP_PX : 0;
      if (step !== 0) {
        const before = window.scrollY;
        window.scrollBy({ top: step, behavior: 'instant' });
        if (window.scrollY !== before) {
          drag.move(x, y);
        }
      }
    }, 16);
  };

  const finish = (dropped: boolean): void => {
    clearTimeout(pressTimer);
    clearInterval(scrollTimer);
    window.removeEventListener('pointermove', onMove, true);
    window.removeEventListener('pointerup', onEnd, true);
    window.removeEventListener('pointercancel', onEnd, true);
    document.removeEventListener('keydown', onKey, true);
    try {
      handle.releasePointerCapture(down.pointerId);
    } catch {
      // capture déjà rendue
    }
    busy = false;
    touchDragging = false;
    if (active) {
      active = false;
      document.documentElement.classList.remove('reorder-dragging');
      drag.end(dropped);
    }
  };

  const onMove = (e: PointerEvent): void => {
    if (e.pointerId !== down.pointerId) {
      return;
    }
    x = e.clientX;
    y = e.clientY;
    if (!active) {
      const far = Math.hypot(x - down.clientX, y - down.clientY);
      if (wait > 0) {
        // Le doigt bouge avant la fin de l'appui long : c'est un défilement, on laisse faire le navigateur
        if (far > TOUCH_SLOP_PX) {
          finish(false);
        }
      } else if (far >= MOUSE_START_PX) {
        begin();
      }
      return;
    }
    e.preventDefault();
    drag.move(x, y);
  };
  const onEnd = (e: PointerEvent): void => {
    if (e.pointerId === down.pointerId) {
      finish(e.type === 'pointerup');
    }
  };
  const onKey = (e: KeyboardEvent): void => {
    if (e.key === 'Escape' && active) {
      e.preventDefault();
      e.stopPropagation();
      finish(false);
    }
  };

  try {
    handle.setPointerCapture(down.pointerId);
  } catch {
    // pointeur déjà relâché : les écouteurs de la fenêtre suffisent
  }
  window.addEventListener('pointermove', onMove, true);
  window.addEventListener('pointerup', onEnd, true);
  window.addEventListener('pointercancel', onEnd, true);
  document.addEventListener('keydown', onKey, true);
  if (wait > 0) {
    pressTimer = setTimeout(begin, wait);
  }
}
