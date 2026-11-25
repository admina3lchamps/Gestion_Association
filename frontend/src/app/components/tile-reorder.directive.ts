import { Directive, ElementRef, EventEmitter, Input, NgZone, OnDestroy, OnInit, Output } from '@angular/core';

/** Durée de l'appui (ms) avant de pouvoir déplacer une icône */
const LONG_PRESS_MS = 450;
/** Déplacement du doigt (px) au-delà duquel l'appui est considéré comme un défilement de la page */
const MOVE_TOLERANCE_PX = 10;
/** Déplacement de la souris (px) à partir duquel le glisser commence (en deçà : simple clic) */
const MOUSE_DRAG_PX = 6;
/** Bord de l'écran (px) où la page défile pendant un déplacement, et pas de défilement (px) */
const SCROLL_EDGE_PX = 70;
const SCROLL_STEP_PX = 14;

/**
 * Déplacement d'icônes ou de lignes d'une liste par glisser-déposer. Au doigt : appui long, puis glisser jusqu'à la
 * place voulue et lâcher. À la souris (si `reorderMouse`) : cliquer-glisser. La page défile près des bords de l'écran.
 * Utilisé par le launcher, les icônes des Paramètres, et les listes de Notes, « À faire » et Stocks.
 *
 * Usage : `<div [appTileReorder]="ids" (reordered)="enregistrer($event)">` ; chaque icône porte `data-tile-id="…"`.
 * La directive ne modifie pas l'affichage elle-même : elle émet le nouvel ordre des identifiants, que le composant
 * enregistre (l'affichage suit). Pendant le déplacement : l'icône suit le doigt (classe `tile-dragging`) et l'icône
 * sous le doigt est signalée (classe `tile-drop-target`). Le toucher qui suit un déplacement n'ouvre pas l'icône.
 */
@Directive({
  selector: '[appTileReorder]',
  standalone: true,
  host: { class: 'reorder-host' }
})
export class TileReorderDirective implements OnInit, OnDestroy {
  /** Identifiants des icônes, dans l'ordre affiché */
  @Input('appTileReorder') ids: string[] = [];
  /** Nouvel ordre des identifiants après un déplacement */
  @Output() reordered = new EventEmitter<string[]>();
  /** Élément déplacé et élément sur lequel il a été lâché (listes hiérarchiques : pages et sous-pages) */
  @Output() moved = new EventEmitter<{ id: string; targetId: string }>();
  /** Glisser-déposer à la souris (ordinateur) en plus de l'appui long au doigt */
  @Input() reorderMouse = false;
  /** Déplacement désactivé (consultation seule) */
  @Input() reorderDisabled = false;

  private pressTimer?: ReturnType<typeof setTimeout>;
  private start?: { x: number; y: number };
  private pressed?: HTMLElement;
  private dragged?: HTMLElement;
  private target?: HTMLElement;
  private suppressClickUntil = 0;
  private touchPress = false;
  private startScrollY = 0;
  private last?: { x: number; y: number };
  private scrollTimer?: ReturnType<typeof setInterval>;
  private readonly cleanups: (() => void)[] = [];
  private readonly onMouseMove = (e: MouseEvent) => this.onMouseDrag(e);
  private readonly onMouseUp = (e: MouseEvent) => this.finish(e);

  constructor(private host: ElementRef<HTMLElement>, private zone: NgZone) {}

  /** Écoute hors de la détection de changements d'Angular (nombreux événements touchmove) */
  ngOnInit(): void {
    this.zone.runOutsideAngular(() => {
      this.listen('touchstart', (e) => this.onStart(e as TouchEvent), { passive: true });
      // passive: false, pour empêcher le défilement de la page pendant le déplacement d'une icône
      this.listen('touchmove', (e) => this.onMove(e as TouchEvent), { passive: false });
      this.listen('touchend', (e) => this.onEnd(e as TouchEvent));
      this.listen('touchcancel', () => this.reset());
      this.listen('mousedown', (e) => this.onMouseDown(e as MouseEvent));
      // Pas de menu « Ouvrir le lien… » du navigateur lors de l'appui long (le clic droit de la souris reste disponible)
      this.listen('contextmenu', (e) => {
        if (this.touchPress || this.dragged) {
          e.preventDefault();
        }
      });
      // Le toucher qui termine un déplacement n'ouvre pas l'icône
      this.listen('click', (e) => {
        if (Date.now() < this.suppressClickUntil) {
          e.preventDefault();
          e.stopPropagation();
        }
      }, { capture: true });
    });
  }

  ngOnDestroy(): void {
    this.reset();
    this.cleanups.forEach((c) => c());
  }

  private listen(type: string, handler: (e: Event) => void, options?: AddEventListenerOptions): void {
    const el = this.host.nativeElement;
    el.addEventListener(type, handler, options);
    this.cleanups.push(() => el.removeEventListener(type, handler, options));
  }

  private tileAt(x: number, y: number): HTMLElement | undefined {
    const el = document.elementFromPoint(x, y)?.closest<HTMLElement>('[data-tile-id]');
    return el && this.host.nativeElement.contains(el) ? el : undefined;
  }

  private onStart(e: TouchEvent): void {
    const tile = (e.target as HTMLElement | null)?.closest<HTMLElement>('[data-tile-id]');
    if (this.reorderDisabled || e.touches.length !== 1 || !tile) {
      return;
    }
    this.start = { x: e.touches[0].clientX, y: e.touches[0].clientY };
    this.pressed = tile;
    this.touchPress = true;
    this.pressTimer = setTimeout(() => this.beginDrag(), LONG_PRESS_MS);
  }

  /** Souris : le glisser commence dès que le pointeur s'éloigne (pas sur un bouton, une case ou un champ de la ligne). */
  private onMouseDown(e: MouseEvent): void {
    const target = e.target as HTMLElement | null;
    const tile = target?.closest<HTMLElement>('[data-tile-id]');
    if (!this.reorderMouse || this.reorderDisabled || e.button !== 0 || !tile
        || target?.closest('button, input, select, textarea, a, label, [contenteditable="true"]')) {
      return;
    }
    this.start = { x: e.clientX, y: e.clientY };
    this.pressed = tile;
    document.addEventListener('mousemove', this.onMouseMove);
    document.addEventListener('mouseup', this.onMouseUp);
  }

  private onMouseDrag(e: MouseEvent): void {
    if (!this.start) {
      return;
    }
    if (!this.dragged) {
      if (Math.hypot(e.clientX - this.start.x, e.clientY - this.start.y) < MOUSE_DRAG_PX) {
        return;
      }
      this.beginDrag();
    }
    e.preventDefault();
    this.follow(e.clientX, e.clientY);
  }

  private beginDrag(): void {
    if (!this.pressed) {
      return;
    }
    this.dragged = this.pressed;
    this.dragged.classList.add('tile-dragging');
    document.documentElement.classList.add('reorder-dragging');
    window.getSelection()?.removeAllRanges();
    this.startScrollY = window.scrollY;
    if (this.touchPress) {
      navigator.vibrate?.(25);
    }
    // Liste plus haute que l'écran : la page défile tant que le doigt ou la souris reste près d'un bord
    this.scrollTimer = setInterval(() => {
      if (!this.last) {
        return;
      }
      const step = this.last.y < SCROLL_EDGE_PX ? -SCROLL_STEP_PX
        : this.last.y > window.innerHeight - SCROLL_EDGE_PX ? SCROLL_STEP_PX : 0;
      if (step !== 0) {
        window.scrollBy(0, step);
        this.follow(this.last.x, this.last.y);
      }
    }, 16);
  }

  /** L'élément déplacé suit le pointeur ; l'élément survolé est signalé. */
  private follow(x: number, y: number): void {
    if (!this.dragged || !this.start) {
      return;
    }
    this.last = { x, y };
    const dx = x - this.start.x;
    const dy = y - this.start.y + (window.scrollY - this.startScrollY);
    this.dragged.style.transform = `translate(${dx}px, ${dy}px) scale(1.01)`;
    const over = this.tileAt(x, y);
    const target = over && over !== this.dragged ? over : undefined;
    if (target !== this.target) {
      this.target?.classList.remove('tile-drop-target');
      target?.classList.add('tile-drop-target');
      this.target = target;
    }
  }

  private onMove(e: TouchEvent): void {
    const touch = e.touches[0];
    if (!this.start || !touch) {
      return;
    }
    if (!this.dragged) {
      // Le doigt bouge avant la fin de l'appui long : c'est un défilement, pas un déplacement d'icône
      if (Math.hypot(touch.clientX - this.start.x, touch.clientY - this.start.y) > MOVE_TOLERANCE_PX) {
        this.reset();
      }
      return;
    }
    e.preventDefault();
    this.follow(touch.clientX, touch.clientY);
  }

  private onEnd(e: TouchEvent): void {
    this.finish(e);
  }

  /** Fin du geste (doigt levé ou bouton de la souris relâché) : émet le nouvel ordre si l'élément a changé de place. */
  private finish(e: Event): void {
    const dragged = this.dragged;
    const target = this.target;
    if (dragged) {
      this.suppressClickUntil = Date.now() + 500;
      if (e.cancelable) {
        e.preventDefault();
      }
    }
    this.reset();
    const from = dragged ? this.ids.indexOf(dragged.dataset['tileId'] ?? '') : -1;
    const to = target ? this.ids.indexOf(target.dataset['tileId'] ?? '') : -1;
    if (from >= 0 && to >= 0 && from !== to) {
      const order = [...this.ids];
      const [moved] = order.splice(from, 1);
      order.splice(to, 0, moved);
      this.zone.run(() => {
        this.moved.emit({ id: this.ids[from], targetId: this.ids[to] });
        this.reordered.emit(order);
      });
    }
  }

  private reset(): void {
    clearTimeout(this.pressTimer);
    this.pressTimer = undefined;
    this.start = undefined;
    this.pressed = undefined;
    this.touchPress = false;
    this.last = undefined;
    clearInterval(this.scrollTimer);
    this.scrollTimer = undefined;
    document.removeEventListener('mousemove', this.onMouseMove);
    document.removeEventListener('mouseup', this.onMouseUp);
    document.documentElement.classList.remove('reorder-dragging');
    if (this.dragged) {
      this.dragged.classList.remove('tile-dragging');
      this.dragged.style.transform = '';
      this.dragged = undefined;
    }
    this.target?.classList.remove('tile-drop-target');
    this.target = undefined;
  }
}
