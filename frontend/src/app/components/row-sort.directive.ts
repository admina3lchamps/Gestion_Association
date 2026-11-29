import { ChangeDetectorRef, Directive, ElementRef, EventEmitter, Input, NgZone, OnDestroy, OnInit, Output } from '@angular/core';
import { guardTouchDrag, pointerDrag } from '../utils/pointer-drag';

/**
 * Lignes d'une liste à ordonner par leur poignée : fenêtres « Sections » des Notes, « Catégories » des Stocks et de
 * l'Administratif.
 *
 * Usage : `<div [appRowSort]="ids" [sortLabel]="nomDe" (sorted)="enregistrer($event)">` ; chaque ligne porte
 * `data-sort-id="…"` et contient sa poignée, `<button type="button" class="row-grip" data-sort-grip aria-label="…">`.
 *  - souris, stylet, doigt : glisser la poignée (aussitôt, sans appui long : elle ne sert qu'à cela) ; `Échap` annule ;
 *  - clavier : flèche haut ou bas sur la poignée — la nouvelle place est annoncée (zone `aria-live` créée ici) et le
 *    focus reste sur la poignée (de même après un glisser à la souris : les flèches marchent aussitôt).
 * La directive ne change pas l'ordre du DOM : pendant le glisser, la ligne saisie suit le pointeur et ses voisines lui
 * font place (par `transform`) ; au lâcher, elle émet le nouvel ordre des identifiants, que le composant applique
 * aussitôt à sa liste, puis enregistre. Dans une fenêtre, c'est la fenêtre qui défile près de ses bords, jamais la
 * page derrière (`scroller` de `pointerDrag`). Styles : bloc « Lignes à ordonner par leur poignée » de `redesign.css`.
 */
@Directive({
  selector: '[appRowSort]',
  standalone: true,
  host: { class: 'row-sort' }
})
export class RowSortDirective implements OnInit, OnDestroy {
  /** Identifiants des lignes, dans l'ordre affiché */
  @Input('appRowSort') ids: string[] = [];
  /** Déplacement désactivé (consultation seule) */
  @Input() sortDisabled = false;
  /** Nom d'une ligne, pour l'annonce de sa nouvelle place */
  @Input() sortLabel: (id: string) => string = (id) => id;
  /** Nouvel ordre des identifiants après un déplacement */
  @Output() sorted = new EventEmitter<string[]>();

  private live?: HTMLElement;
  private destroyed = false;
  private readonly cleanups: (() => void)[] = [];

  constructor(private host: ElementRef<HTMLElement>, private zone: NgZone, private cdr: ChangeDetectorRef) {}

  ngOnInit(): void {
    const el = this.host.nativeElement;
    this.live = document.createElement('div');
    this.live.className = 'visually-hidden';
    this.live.setAttribute('aria-live', 'polite');
    this.live.setAttribute('aria-atomic', 'true');
    el.appendChild(this.live);
    // Hors de la détection de changements d'Angular (nombreux pointermove)
    this.zone.runOutsideAngular(() => {
      this.cleanups.push(guardTouchDrag(el));
      this.listen('pointerdown', (e) => this.onDown(e as PointerEvent));
      this.listen('keydown', (e) => this.onKey(e as KeyboardEvent));
      // Appui prolongé sur la poignée (WebView Android comprise) : pas de menu contextuel
      this.listen('contextmenu', (e) => {
        if (this.gripAt(e)) {
          e.preventDefault();
        }
      });
    });
  }

  ngOnDestroy(): void {
    this.destroyed = true;
    this.cleanups.forEach((c) => c());
    this.live?.remove();
  }

  /**
   * Applique un nouvel ordre : émis, puis rendu ICI, tout de suite — la ligne ne repasse pas un instant par son
   * ancienne place, et le focus peut être remis sur sa poignée (déplacée dans le DOM, elle l'a perdu ; attendre le
   * rendu d'Angular par un minuteur ne suffit pas sous Firefox : les flèches suivantes seraient perdues).
   */
  private apply(order: string[], id: string, focus: boolean): void {
    this.zone.run(() => {
      this.sorted.emit(order);
      this.cdr.detectChanges();
      if (focus) {
        this.rows()[this.ids.indexOf(id)]?.querySelector<HTMLElement>('[data-sort-grip]')?.focus();
      }
    });
  }

  private listen(type: string, handler: (e: Event) => void): void {
    const el = this.host.nativeElement;
    el.addEventListener(type, handler);
    this.cleanups.push(() => el.removeEventListener(type, handler));
  }

  /** Ligne dont la poignée reçoit l'événement (les identifiants se comparent tels quels, jamais dans un sélecteur). */
  private gripAt(e: Event): { row: HTMLElement; id: string } | undefined {
    const row = (e.target as HTMLElement | null)?.closest?.('[data-sort-grip]')?.closest<HTMLElement>('[data-sort-id]');
    const id = row?.dataset['sortId'];
    return row && id !== undefined && this.host.nativeElement.contains(row) ? { row, id } : undefined;
  }

  /** Lignes affichées, dans l'ordre des identifiants ; vide si l'affichage ne correspond pas à la liste. */
  private rows(): HTMLElement[] {
    const found = Array.from(this.host.nativeElement.querySelectorAll<HTMLElement>('[data-sort-id]'));
    const rows = this.ids.map((id) => found.find((r) => r.dataset['sortId'] === id));
    return rows.every((r) => !!r) ? (rows as HTMLElement[]) : [];
  }

  /** Fenêtre qui contient la liste, sinon l'ancêtre qui défile vraiment ; sans l'un ni l'autre, c'est la page. */
  private scrollerOf(el: HTMLElement): HTMLElement | undefined {
    const card = el.closest<HTMLElement>('.modal-card');
    if (card) {
      return card;
    }
    for (let p = el.parentElement; p && p !== document.body; p = p.parentElement) {
      const overflow = getComputedStyle(p).overflowY;
      if ((overflow === 'auto' || overflow === 'scroll') && p.scrollHeight > p.clientHeight + 1) {
        return p;
      }
    }
    return undefined;
  }

  private moved(from: number, to: number): string[] {
    const order = [...this.ids];
    order.splice(to, 0, order.splice(from, 1)[0]);
    return order;
  }

  private onDown(e: PointerEvent): void {
    const grip = this.gripAt(e);
    const ids = this.ids;
    const rows = grip && !this.sortDisabled ? this.rows() : [];
    const from = grip ? rows.indexOf(grip.row) : -1;
    if (!grip || from < 0 || rows.length < 2) {
      return;
    }
    const el = this.host.nativeElement;
    const row = grip.row;
    const scroller = this.scrollerOf(el);
    const gripButton = (e.target as HTMLElement).closest<HTMLElement>('[data-sort-grip]');
    let boxes: DOMRect[] = [];
    let startScroll = 0;
    let step = 0;
    let to = from;
    pointerDrag(e, {
      longPress: 0,
      scroller,
      start: () => {
        boxes = rows.map((r) => r.getBoundingClientRect());
        startScroll = scroller?.scrollTop ?? 0;
        // Place que la ligne saisie libère ou prend : sa hauteur et l'écart entre deux lignes
        step = boxes[from].height + Math.max(0, boxes[1].top - boxes[0].bottom);
        row.classList.add('row-sort-lifted');
        el.classList.add('row-sorting');
      },
      move: (_x, y) => {
        const wanted = y - e.clientY + (scroller?.scrollTop ?? 0) - startScroll;
        const dy = Math.max(boxes[0].top - boxes[from].top, Math.min(boxes[boxes.length - 1].bottom - boxes[from].bottom, wanted));
        row.style.transform = `translateY(${dy}px)`;
        to = from;
        rows.forEach((r, i) => {
          if (i === from) {
            return;
          }
          // Une voisine fait place dès que le bord de la ligne saisie dépasse son milieu (le haut en montant, le bas en
          // descendant) : la première et la dernière place s'atteignent sans sortir de la liste
          const middle = boxes[i].top + boxes[i].height / 2;
          const passed = i < from ? boxes[from].top + dy < middle : boxes[from].bottom + dy > middle;
          r.style.transform = passed ? `translateY(${i < from ? step : -step}px)` : '';
          if (passed) {
            to += i < from ? -1 : 1;
          }
        });
      },
      end: (dropped) => {
        el.classList.remove('row-sorting');
        row.classList.remove('row-sort-lifted');
        rows.forEach((r) => (r.style.transform = ''));
        // Fenêtre fermée ou liste changée pendant le geste (relecture) : rien n'est déplacé
        if (dropped && to !== from && !this.destroyed && ids.length === this.ids.length && ids.every((id, i) => id === this.ids[i])) {
          // La poignée saisie à la souris avait le focus : elle le garde (les flèches marchent aussitôt)
          this.apply(this.moved(from, to), grip.id, document.activeElement === gripButton);
        }
      }
    });
  }

  private onKey(e: KeyboardEvent): void {
    const delta = e.key === 'ArrowUp' ? -1 : e.key === 'ArrowDown' ? 1 : 0;
    const grip = delta !== 0 && !e.altKey && !e.ctrlKey && !e.metaKey && !this.sortDisabled ? this.gripAt(e) : undefined;
    const from = grip ? this.ids.indexOf(grip.id) : -1;
    if (!grip || from < 0) {
      return;
    }
    e.preventDefault();
    const to = from + delta;
    if (to < 0 || to >= this.ids.length) {
      return;
    }
    this.apply(this.moved(from, to), grip.id, true);
    // Place annoncée : celle que la ligne a vraiment (le composant peut avoir refusé le déplacement)
    const place = this.ids.indexOf(grip.id);
    if (this.live && place >= 0) {
      this.live.textContent = `${this.sortLabel(grip.id)} : position ${place + 1} sur ${this.ids.length}`;
    }
  }
}
