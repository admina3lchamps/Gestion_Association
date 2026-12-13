import { Directive, ElementRef, EventEmitter, NgZone, OnDestroy, OnInit, Output, inject } from '@angular/core';
import { NavService } from '../services/nav.service';
import { moveInNavLayout } from '../utils/nav-layout';
import { navKeyAfter, navListOf } from '../utils/nav-personal';

/** Déplacement du pointeur (px), bouton enfoncé, à partir duquel le glisser commence (en deçà : simple clic) */
const START_PX = 6;
/** Temps de survol (ms) d'un menu replié avant qu'il se déplie pour y déposer un onglet */
const UNFOLD_MS = 550;
/** Hauteur (px) des bords haut et bas du menu où une ligne tenue le fait défiler (menu plus haut que l'écran) */
const EDGE_PX = 36;

/** Où la ligne glissée serait déposée : menu d'arrivée (onglet seulement) et élément devant lequel elle se place (null : à la fin). */
interface Drop {
  menu: string | null;
  before: string | null;
}

interface Drag {
  key: string;
  row: HTMLElement;
  pointerId: number;
  x0: number;
  y0: number;
  x: number;
  y: number;
  active: boolean;
  cancelled: boolean;
  ghost?: HTMLElement;
  line?: HTMLElement;
  /** Dépôt possible à l'endroit survolé ; null : interdit ; undefined : rien à faire (même place, hors des lignes) */
  drop?: Drop | null;
  /** Ligne survolée (dépôt « dans » un menu, ou dépôt interdit) */
  over?: HTMLElement;
  unfold?: { menu: string; timer: ReturnType<typeof setTimeout> };
  /** Défilement du menu en cours : -1 vers le haut, 1 vers le bas */
  edge?: number;
  scroll?: ReturnType<typeof setInterval>;
}

/**
 * Menu latéral de l'ordinateur rangé par chacun (posée sur la zone qui défile du menu, `.side-scroll`, sous le logo :
 * app.component.html). Les lignes sont repérées par `data-nav-key` (menu : « planning » ; onglet : « planning:todo »,
 * avec `data-nav-menu` = le menu qui l'affiche). L'organisation est PERSONNELLE : `NavService.arrange` l'applique et
 * l'enregistre avec les préférences de l'ordinateur ; les règles sont celles de l'organisation des administrateurs
 * (`moveInNavLayout`).
 *
 *  - SOURIS ou STYLET (pas le doigt : le toucher garde son comportement) : on glisse la ligne elle-même. Un clic simple
 *    ouvre toujours l'écran ; le glisser commence après {@link START_PX} px, bouton enfoncé. Un trait montre où la ligne
 *    se placera ; un onglet se dépose aussi SUR un menu (à la fin ; un menu replié se déplie après un court survol) ; un
 *    dépôt interdit est signalé (curseur, ligne hachurée). Échap, ou lâcher hors du menu : rien ne change. Le clic qui
 *    termine le geste n'ouvre pas d'écran. Un menu plus haut que l'écran défile quand la ligne approche de son bord.
 *  - CLAVIER : sur une ligne, Alt + ↑ / ↓ la monte / la descend ; un onglet en bout de menu passe dans le menu voisin.
 *    Le focus suit la ligne, le déplacement est annoncé (zone `aria-live` marquée `data-side-announce`).
 *
 * Les écouteurs sont posés hors de la zone Angular (aucune détection de changement pendant le mouvement) ; seul le
 * dépôt y rentre. Le DOM n'est modifié qu'au dépôt, par Angular : pendant le geste, seuls des repères sont ajoutés.
 */
@Directive({ selector: '[appSideReorder]', standalone: true })
export class SideReorderDirective implements OnInit, OnDestroy {
  /** Menu à déplier : survolé avec un onglet, ou qui vient d'en recevoir un au clavier */
  @Output() readonly unfold = new EventEmitter<string>();

  private readonly nav = inject(NavService);
  private readonly zone = inject(NgZone);
  private readonly host: HTMLElement = inject(ElementRef).nativeElement;
  private drag?: Drag;

  ngOnInit(): void {
    this.zone.runOutsideAngular(() => {
      this.host.addEventListener('pointerdown', this.onDown);
      this.host.addEventListener('keydown', this.onKey);
    });
  }

  ngOnDestroy(): void {
    this.host.removeEventListener('pointerdown', this.onDown);
    this.host.removeEventListener('keydown', this.onKey);
    this.finish();
  }

  // ===== Lignes du menu, telles qu'elles sont affichées =====

  private rowOf(target: EventTarget | null): HTMLElement | null {
    const row = target instanceof Element ? target.closest<HTMLElement>('[data-nav-key]') : null;
    return row && this.host.contains(row) ? row : null;
  }

  private rows(): HTMLElement[] {
    return Array.from(this.host.querySelectorAll<HTMLElement>('[data-nav-key]')).filter((row) => row.offsetParent !== null);
  }

  private keyOf(row: HTMLElement): string {
    return row.dataset['navKey']!;
  }

  /** Menu qui affiche une ligne : lui-même pour un menu. */
  private menuOf(row: HTMLElement): string {
    return row.dataset['navMenu'] ?? this.keyOf(row);
  }

  private isTab(key: string): boolean {
    return key.includes(':');
  }

  /** Clés affichées de la liste d'une ligne : les menus de son groupe, ou les onglets de son menu. */
  private shownList(key: string, menu: string | null): string[] {
    const rows = this.rows();
    if (menu) {
      return rows.filter((row) => row.dataset['navMenu'] === menu).map((row) => this.keyOf(row));
    }
    const group = navListOf(this.nav.desktopLayout, key);
    return rows.map((row) => this.keyOf(row)).filter((k) => group.includes(k));
  }

  // ===== Glisser (souris, stylet) =====

  private readonly onDown = (e: PointerEvent): void => {
    const row = this.rowOf(e.target);
    if (!row || e.button !== 0 || e.pointerType === 'touch' || !e.isPrimary || this.drag || !this.nav.canArrange) {
      return;
    }
    this.drag = { key: this.keyOf(row), row, pointerId: e.pointerId, x0: e.clientX, y0: e.clientY, x: e.clientX, y: e.clientY,
      active: false, cancelled: false };
    document.addEventListener('pointermove', this.onMove);
    document.addEventListener('pointerup', this.onUp);
    document.addEventListener('pointercancel', this.onCancel);
  };

  private readonly onMove = (e: PointerEvent): void => {
    const drag = this.drag;
    if (!drag || e.pointerId !== drag.pointerId || drag.cancelled) {
      return;
    }
    drag.x = e.clientX;
    drag.y = e.clientY;
    if (!drag.active) {
      if (Math.hypot(drag.x - drag.x0, drag.y - drag.y0) < START_PX) {
        return;
      }
      this.start(drag);
    }
    e.preventDefault();
    this.follow(drag);
  };

  private start(drag: Drag): void {
    drag.active = true;
    drag.row.classList.add('side-drag-src');
    document.documentElement.classList.add('side-reordering');
    drag.ghost = document.createElement('div');
    drag.ghost.className = 'side-drag-ghost';
    drag.ghost.textContent = this.nav.labelOfKey(drag.key);
    drag.ghost.setAttribute('aria-hidden', 'true');
    document.body.appendChild(drag.ghost);
    drag.line = document.createElement('div');
    drag.line.className = 'side-drop-line';
    drag.line.hidden = true;
    this.host.appendChild(drag.line);
    window.addEventListener('keydown', this.onDragKey, true);
  }

  /** Repères mis à jour d'après la position du pointeur. */
  private follow(drag: Drag): void {
    drag.ghost!.style.transform = `translate(${drag.x + 14}px, ${drag.y + 10}px)`;
    const box = this.host.getBoundingClientRect();
    const inside = drag.x >= box.left && drag.x <= box.right && drag.y >= box.top && drag.y <= box.bottom;
    const edge = !inside ? 0 : drag.y < box.top + EDGE_PX ? -1 : drag.y > box.bottom - EDGE_PX ? 1 : 0;
    if (edge !== (drag.edge ?? 0)) {
      clearInterval(drag.scroll);
      drag.edge = edge;
      drag.scroll = edge ? setInterval(() => {
        const from = this.host.scrollTop;
        this.host.scrollTop += edge * 10;
        if (this.host.scrollTop !== from) {
          this.follow(drag);
        }
      }, 30) : undefined;
    }
    const spot = inside ? this.locate(drag) : null;
    drag.drop = inside ? spot?.drop : null;
    this.mark(drag, spot?.over && (spot.drop === null || spot.lineY === undefined) ? spot.over : undefined);
    document.documentElement.classList.toggle('side-drop-no', drag.drop === null);
    const line = drag.line!;
    line.hidden = !spot?.drop || spot.lineY === undefined;
    if (!line.hidden) {
      line.style.top = `${spot!.lineY! - box.top + this.host.scrollTop - 1}px`;
      line.style.left = `${spot!.over.getBoundingClientRect().left - box.left}px`;
      line.style.width = `${spot!.over.getBoundingClientRect().width}px`;
    }
    // Onglet tenu au-dessus d'un menu replié : il se déplie, pour viser une place parmi ses onglets
    const menu = spot?.drop && spot.lineY === undefined && !this.host.querySelector(`[data-nav-menu="${spot.drop.menu}"]`)
      ? spot.drop.menu! : undefined;
    if (drag.unfold?.menu !== menu) {
      clearTimeout(drag.unfold?.timer);
      drag.unfold = menu ? {
        menu, timer: setTimeout(() => {
          this.zone.run(() => this.unfold.emit(menu));
          setTimeout(() => this.drag === drag && drag.active && !drag.cancelled && this.follow(drag));
        }, UNFOLD_MS)
      } : undefined;
    }
  }

  private mark(drag: Drag, over: HTMLElement | undefined): void {
    if (drag.over !== over) {
      drag.over?.classList.remove('side-drop-into', 'side-drop-refused');
      drag.over = over;
    }
    over?.classList.toggle('side-drop-refused', drag.drop === null);
    over?.classList.toggle('side-drop-into', !!drag.drop);
  }

  /**
   * Dépôt à l'endroit du pointeur : la ligne survolée (`over`), le dépôt (`drop` : null s'il est interdit, undefined
   * s'il ne change rien) et, quand la ligne se place ENTRE deux autres, la hauteur du trait (`lineY`).
   */
  private locate(drag: Drag): { over: HTMLElement; drop: Drop | null | undefined; lineY?: number } | null {
    let over = this.rows().find((row) => {
      const r = row.getBoundingClientRect();
      return drag.y >= r.top - 2 && drag.y <= r.bottom + 2;
    });
    if (!over) {
      return null;
    }
    const layout = this.nav.desktopLayout;
    const overKey = this.keyOf(over);
    const menu = this.menuOf(over);
    const moved = drag.key;
    let top = over.getBoundingClientRect().top;
    let bottom = over.getBoundingClientRect().bottom;
    let target = overKey;
    let into: string | null;
    if (this.isTab(moved)) {
      if (!this.isTab(overKey)) {
        // Onglet SUR un menu : à la fin de ses onglets
        const last = this.shownList(moved, menu).at(-1);
        const drop = last === moved ? undefined : this.allowed(moved, { menu, before: null });
        return { over, drop };
      }
      into = menu;
    } else {
      // Menu : il se place avant ou après le menu survolé (avec ses onglets), jamais dedans
      target = menu;
      into = null;
      const head = this.rows().find((row) => this.keyOf(row) === menu) ?? over;
      const tabs = this.rows().filter((row) => row.dataset['navMenu'] === menu);
      top = head.getBoundingClientRect().top;
      bottom = (tabs.at(-1) ?? head).getBoundingClientRect().bottom;
      // Le trait et les repères se posent sur la ligne du menu, pas sur l'onglet survolé
      over = head;
      if (!navListOf(layout, moved).includes(target)) {
        // Menu de l'autre groupe (principal / « Bureau »)
        return { over, drop: null };
      }
    }
    const after = drag.y > (top + bottom) / 2;
    const shown = this.shownList(moved, into);
    const from = shown.indexOf(moved);
    const to = shown.indexOf(target);
    if (target === moved || (from >= 0 && to === from + (after ? -1 : 1))) {
      return { over, drop: undefined };
    }
    const list = into ? layout.tabs[into] ?? [] : navListOf(layout, target);
    const drop = this.allowed(moved, { menu: into, before: after ? navKeyAfter(list, target, moved) : target });
    return { over, drop, lineY: after ? bottom : top };
  }

  /** Le dépôt s'il est permis par les règles de l'organisation des menus ; null sinon. */
  private allowed(key: string, drop: Drop): Drop | null {
    return moveInNavLayout(this.nav.menuSeeds, this.nav.desktopLayout, key, drop.menu, drop.before) ? drop : null;
  }

  private readonly onUp = (e: PointerEvent): void => {
    const drag = this.drag;
    if (!drag || e.pointerId !== drag.pointerId) {
      return;
    }
    if (drag.active) {
      this.swallowClick();
      if (!drag.cancelled) {
        drag.x = e.clientX;
        drag.y = e.clientY;
        this.follow(drag);
        const drop = drag.drop;
        if (drop) {
          this.zone.run(() => this.nav.arrange(drag.key, drop.menu, drop.before));
        }
      }
    }
    this.finish();
  };

  private readonly onCancel = (e: PointerEvent): void => {
    if (this.drag && e.pointerId === this.drag.pointerId) {
      this.finish();
    }
  };

  /** Échap pendant le glisser : rien ne change, et aucune fenêtre ne se ferme à la place. */
  private readonly onDragKey = (e: KeyboardEvent): void => {
    const drag = this.drag;
    if (e.key === 'Escape' && drag?.active) {
      e.preventDefault();
      e.stopImmediatePropagation();
      drag.cancelled = true;
      this.clearMarks(drag);
    }
  };

  /** Le clic produit par le relâchement qui termine un glisser n'ouvre aucun écran. */
  private swallowClick(): void {
    const stop = (click: Event) => {
      click.stopPropagation();
      click.preventDefault();
    };
    window.addEventListener('click', stop, true);
    setTimeout(() => window.removeEventListener('click', stop, true), 80);
  }

  private clearMarks(drag: Drag): void {
    clearTimeout(drag.unfold?.timer);
    drag.unfold = undefined;
    clearInterval(drag.scroll);
    drag.edge = 0;
    drag.ghost?.remove();
    drag.line?.remove();
    drag.row.classList.remove('side-drag-src');
    drag.over?.classList.remove('side-drop-into', 'side-drop-refused');
    document.documentElement.classList.remove('side-reordering', 'side-drop-no');
  }

  private finish(): void {
    const drag = this.drag;
    if (!drag) {
      return;
    }
    this.clearMarks(drag);
    document.removeEventListener('pointermove', this.onMove);
    document.removeEventListener('pointerup', this.onUp);
    document.removeEventListener('pointercancel', this.onCancel);
    window.removeEventListener('keydown', this.onDragKey, true);
    this.drag = undefined;
  }

  // ===== Clavier : Alt + ↑ / ↓ sur une ligne =====

  private readonly onKey = (e: KeyboardEvent): void => {
    const row = this.rowOf(e.target);
    if (!row || !e.altKey || e.ctrlKey || e.metaKey || e.shiftKey || (e.key !== 'ArrowUp' && e.key !== 'ArrowDown')
      || !this.nav.canArrange) {
      return;
    }
    e.preventDefault();
    e.stopPropagation();
    this.zone.run(() => this.step(row, e.key === 'ArrowUp'));
  };

  private step(row: HTMLElement, up: boolean): void {
    const key = this.keyOf(row);
    const label = this.nav.labelOfKey(key);
    const layout = this.nav.desktopLayout;
    const tab = this.isTab(key);
    const menu = tab ? this.menuOf(row) : null;
    const shown = this.shownList(key, menu);
    const neighbour = shown[shown.indexOf(key) + (up ? -1 : 1)];
    let drop: Drop | null = null;
    let said = `${label} ne peut pas ${up ? 'monter' : 'descendre'} davantage`;
    if (neighbour) {
      const list = menu ? layout.tabs[menu] ?? [] : navListOf(layout, key);
      drop = { menu, before: up ? neighbour : navKeyAfter(list, neighbour, key) };
      said = `${label} déplacé ${up ? 'avant' : 'après'} ${this.nav.labelOfKey(neighbour)}`;
    } else if (tab) {
      // Onglet en bout de menu : il passe dans le menu voisin qui reçoit des onglets (à la fin en montant, au début en descendant)
      const menus = this.rows().map((r) => this.keyOf(r)).filter((k) => !this.isTab(k));
      const holds = (id: string) => !!this.nav.menuSeeds.find((seed) => seed.id === id)?.holdsTabs;
      const next = (up ? menus.slice(0, menus.indexOf(menu!)).reverse() : menus.slice(menus.indexOf(menu!) + 1)).find(holds);
      if (next) {
        drop = { menu: next, before: up ? null : layout.tabs[next]?.[0] ?? null };
        said = `${label} déplacé dans ${this.nav.labelOfKey(next)}`;
      }
    }
    if (drop && !this.nav.arrange(key, drop.menu, drop.before)) {
      said = `${label} reste dans ${this.nav.labelOfKey(menu ?? key)}`;
      drop = null;
    }
    if (drop?.menu && drop.menu !== menu) {
      this.unfold.emit(drop.menu);
    }
    this.announce(said);
    if (drop) {
      // Angular déplace la ligne (elle perd le focus) : il lui est rendu une fois l'affichage à jour
      setTimeout(() => this.host.querySelector<HTMLElement>(`[data-nav-key="${key}"]`)?.focus());
    }
  }

  private announce(text: string): void {
    const live = this.host.querySelector('[data-side-announce]');
    if (live) {
      // Vidée d'abord : deux annonces identiques de suite sont lues toutes les deux
      live.textContent = '';
      setTimeout(() => (live.textContent = text), 30);
    }
  }
}
