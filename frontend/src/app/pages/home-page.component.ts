import { ChangeDetectionStrategy, ChangeDetectorRef, Component, ElementRef, NgZone, OnDestroy, OnInit, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { AppStateService } from '../services/app-state.service';
import { NavService } from '../services/nav.service';
import { AppearanceService } from '../services/appearance.service';
import { TasksService } from '../services/tasks.service';
import { EventsService } from '../services/events.service';
import { MyTasksService } from '../services/my-tasks.service';
import { TodosService } from '../services/todos.service';
import { MessagesService } from '../services/messages.service';
import { DetailService } from '../services/detail.service';
import { ChangeHistoryService } from '../services/change-history.service';
import { WelcomeService } from '../services/welcome.service';
import { IconComponent } from '../components/icon.component';
import { PersonComponent } from '../components/person.component';
import { HomeWelcomeComponent } from './home-welcome.component';
import { HomeFavoritesComponent } from './home-favorites.component';
import { FavoritesService } from '../services/favorites.service';
import { AssociationEvent, DashboardResponse, PlanningTask, TodoItem } from '../models/planning.models';
import { computeTaskDate, relativeDayLabel, todayIso } from '../utils/dates';
import { HOME_DEFAULT_LAYOUT, HomeBlockId, HomeLayout, moveHomeBlock, normalizeHomeLayout, sameHomeLayout, storedHomeLayout } from '../utils/home-layout';
import { guardTouchDrag, pointerDrag } from '../utils/pointer-drag';
import { reducedMotion } from '../utils/motion';

/** Glisser en cours : le bloc saisi, sa hauteur (celle du repère d'insertion) et l'endroit où il se poserait */
interface HomeDrop {
  id: HomeBlockId;
  height: number;
  /** Colonne affichée (0 ou 1) et bloc avant lequel le repère est rendu (null : à la fin de la colonne) */
  column: number;
  before: HomeBlockId | null;
}

interface UpcomingEvent {
  event: AssociationEvent;
  done: number;
  total: number;
  days: number;
}

/**
 * Accueil : message d'accueil de l'association (écrit lettre après lettre à l'ouverture, HomeWelcomeComponent), message épinglé, accès aux espaces réservés (bureau, administrateurs), chiffres clés (qui ouvrent le Planning filtré), mes tâches à cocher, liste « À faire »
 * commune (pour tous), événements dont la personne est responsable globale, prochains événements, points à traiter
 * (bureau) et activité récente (administrateurs).
 *
 * Les blocs sont déplaçables par leur poignée — souris, clavier (flèches), doigt après un appui long
 * (`utils/pointer-drag.ts`) — dans leur colonne ou vers l'autre. La disposition est gardée par compte et par appareil
 * avec le thème (`AppearanceService.homeLayout`, `utils/home-layout.ts`) ; « Rétablir la disposition » la retire.
 * Ajouter un bloc : son identifiant dans `utils/home-layout.ts` et `UserAppearanceService` (serveur), une entrée de
 * `blocks` ci-dessous et un `@case` dans le gabarit.
 */
@Component({
  selector: 'div[app-home-page]',
  standalone: true,
  imports: [CommonModule, IconComponent, PersonComponent, HomeWelcomeComponent, HomeFavoritesComponent],
  changeDetection: ChangeDetectionStrategy.Eager,
  templateUrl: './home-page.component.html'
})
export class HomePageComponent implements OnInit, OnDestroy {
  protected readonly state = inject(AppStateService);
  protected readonly nav = inject(NavService);
  protected readonly appearance = inject(AppearanceService);
  protected readonly tasks = inject(TasksService);
  protected readonly events = inject(EventsService);
  protected readonly myTasks = inject(MyTasksService);
  protected readonly todos = inject(TodosService);
  protected readonly messages = inject(MessagesService);
  protected readonly detail = inject(DetailService);
  protected readonly history = inject(ChangeHistoryService);
  protected readonly welcome = inject(WelcomeService);
  private readonly favorites = inject(FavoritesService);
  protected readonly today = todayIso();
  private readonly host: HTMLElement = inject(ElementRef).nativeElement;
  private readonly zone = inject(NgZone);
  private readonly cdr = inject(ChangeDetectorRef);

  /**
   * Blocs déplaçables de l'Accueil : nom (lu dans la poignée et les annonces) et condition d'affichage. Un identifiant
   * de `HOME_BLOCKS` sans entrée ici n'est pas affiché et garde sa place dans la disposition.
   */
  protected readonly blocks: { [id in HomeBlockId]?: { label: string; shown: () => boolean } } = {
    myTasks: { label: 'Mes tâches', shown: () => true },
    todos: { label: 'À faire', shown: () => this.showTodos },
    // Rendu par HomeFavoritesComponent, qui ne s'affiche pas en « Vue comme une personne »
    favorites: { label: 'Favoris', shown: () => this.favorites.available },
    bureau: { label: 'Bureau · à traiter', shown: () => this.state.isBureau },
    myEvents: { label: 'Mes événements', shown: () => !!this.myTasks.myMemberName },
    upcoming: { label: 'Prochains événements', shown: () => true },
    activity: { label: 'Activité récente', shown: () => this.state.isAdmin && this.history.changes.length > 0 }
  };
  private readonly isShown = (id: HomeBlockId): boolean => !!this.blocks[id]?.shown();

  /** Une seule colonne à l'écran : même seuil que `.home-grid` dans redesign.css */
  private readonly narrow = window.matchMedia('(max-width: 1100px)');
  private readonly onNarrow = (): void => this.zone.run(() => this.cdr.markForCheck());
  private releaseTouchGuard?: () => void;

  /** Glisser en cours (null : aucun) */
  protected drop: HomeDrop | null = null;
  /** Dernier déplacement, annoncé aux lecteurs d'écran */
  protected moveMessage = '';

  ngOnInit(): void {
    // Relu à chaque arrivée sur l'Accueil, comme « À faire » : « Activité récente » montre les dernières modifications
    if (this.state.isAdmin) {
      this.history.loadChanges();
    }
    if (this.showTodos) {
      this.todos.loadTodos();
    }
    this.narrow.addEventListener('change', this.onNarrow);
    this.zone.runOutsideAngular(() => (this.releaseTouchGuard = guardTouchDrag(this.host)));
  }

  ngOnDestroy(): void {
    this.narrow.removeEventListener('change', this.onNarrow);
    this.releaseTouchGuard?.();
  }

  // ===== Blocs déplaçables =====

  private layoutCache: HomeLayout = HOME_DEFAULT_LAYOUT;
  private layoutSource: unknown = null;

  /** Disposition complète (blocs masqués compris), d'après ce qui est gardé pour cet appareil. */
  private get layout(): HomeLayout {
    const source = this.appearance.homeLayout ?? null;
    if (source !== this.layoutSource) {
      this.layoutSource = source;
      this.layoutCache = normalizeHomeLayout(source);
    }
    return this.layoutCache;
  }

  private columnsCache: HomeBlockId[][] = [];
  private columnsKey = '';

  /** Blocs affichés, par colonne ; sur une seule colonne : colonne 1 puis colonne 2 (tableaux mis en cache). */
  get columns(): HomeBlockId[][] {
    const [left, right] = this.layout.map((column) => column.filter(this.isShown));
    const columns = this.narrow.matches ? [[...left, ...right]] : [left, right];
    const key = columns.map((column) => column.join(',')).join('|');
    if (key !== this.columnsKey) {
      this.columnsKey = key;
      this.columnsCache = columns;
    }
    return this.columnsCache;
  }

  /** La disposition diffère de celle d'origine : le lien « Rétablir la disposition » est proposé. */
  get layoutChanged(): boolean {
    return !sameHomeLayout(this.layout, HOME_DEFAULT_LAYOUT);
  }

  resetLayout(): void {
    this.appearance.setHomeLayout(undefined, (e) => this.state.onWriteError(e));
    this.moveMessage = 'Disposition d\'origine rétablie';
    this.focusGrip(this.columns.flat()[0]);
  }

  /** Pose le bloc dans la colonne affichée `column`, avant `before` (null : à la fin) ; enregistre si l'ordre change. */
  private place(id: HomeBlockId, column: number, before: HomeBlockId | null): void {
    const next = moveHomeBlock(this.layout, id, this.narrow.matches ? null : column, before, this.isShown);
    // Rien ne change à l'écran (bloc reposé à sa place, parmi des blocs masqués) : rien à enregistrer
    const seen = (layout: HomeLayout): string =>
      (this.narrow.matches ? [[...layout[0], ...layout[1]]] : layout).map((blocks) => blocks.filter(this.isShown).join(',')).join('|');
    if (seen(next) === seen(this.layout)) {
      return;
    }
    this.appearance.setHomeLayout(storedHomeLayout(next), (e) => this.state.onWriteError(e));
    const columns = this.columns;
    const c = columns.findIndex((blocks) => blocks.includes(id));
    this.moveMessage = `${this.blocks[id]?.label} : position ${columns[c].indexOf(id) + 1} sur ${columns[c].length}`
      + (columns.length > 1 ? `, colonne de ${c === 0 ? 'gauche' : 'droite'}` : '');
  }

  private blockElement(id: HomeBlockId): HTMLElement | null {
    return this.host.querySelector<HTMLElement>(`[data-block="${id}"]`);
  }

  /**
   * Le focus revient sur la poignée du bloc : déplacé dans le DOM (ou recréé dans l'autre colonne), il l'a perdu. Le
   * rendu est fait ICI, tout de suite : attendre celui d'Angular par un minuteur ne suffit pas — il est différé
   * (`eventCoalescing`) et, sous Firefox, le minuteur passait avant lui : le focus retombait sur la page et les
   * flèches suivantes ne déplaçaient plus rien. Au clavier, la page suit le bloc ; après un glisser, elle ne bouge pas.
   */
  private focusGrip(id: HomeBlockId | undefined, preventScroll = false): void {
    if (id) {
      this.cdr.detectChanges();
      this.blockElement(id)?.querySelector<HTMLElement>('.home-grip')?.focus({ preventScroll });
    }
  }

  /** Clavier, sur la poignée : haut / bas dans la colonne, gauche / droite vers l'autre colonne (au même rang). */
  onGripKey(event: KeyboardEvent, id: HomeBlockId): void {
    const step = ({ ArrowUp: [0, -1], ArrowDown: [0, 1], ArrowLeft: [-1, 0], ArrowRight: [1, 0] } as { [key: string]: number[] })[event.key];
    if (!step || this.drop) {
      return;
    }
    event.preventDefault();
    const columns = this.columns;
    const from = columns.findIndex((blocks) => blocks.includes(id));
    const to = from + step[0];
    if (from < 0 || to < 0 || to >= columns.length) {
      return;
    }
    const others = columns[to].filter((x) => x !== id);
    const index = columns[from].indexOf(id);
    const rank = step[0] !== 0 ? Math.min(index, others.length) : index + step[1];
    if (rank < 0 || rank > others.length) {
      return;
    }
    this.place(id, to, others[rank] ?? null);
    this.focusGrip(id);
  }

  /** Appui sur la poignée (souris, stylet, doigt) : `pointerDrag` décide quand le glisser commence. */
  onGripDown(event: PointerEvent, id: HomeBlockId): void {
    const block = this.blockElement(id);
    if (!block || this.drop) {
      return;
    }
    let dx = 0;
    let dy = 0;
    this.zone.runOutsideAngular(() => pointerDrag(event, {
      start: () => {
        // Le bloc quitte le flux et suit le pointeur ; le repère prend sa place : la page ne bouge pas
        const r = block.getBoundingClientRect();
        const column = this.columns.findIndex((blocks) => blocks.includes(id));
        const after = this.columns[column].slice(this.columns[column].indexOf(id) + 1);
        this.drop = { id, height: r.height, column, before: after[0] ?? null };
        this.cdr.detectChanges();
        Object.assign(block.style, { left: `${r.left}px`, top: `${r.top}px`, width: `${r.width}px`, height: `${r.height}px` });
        // Un ancêtre transformé déplacerait le repère de « position: fixed » : on corrige d'après la place obtenue
        const got = block.getBoundingClientRect();
        dx = r.left - got.left;
        dy = r.top - got.top;
      },
      move: (x, y) => {
        block.style.transform = `translate(${Math.round(dx + x - event.clientX)}px, ${Math.round(dy + y - event.clientY)}px)`;
        const drop = this.drop;
        const target = this.dropTarget(id, x, y) ?? this.homePlace(id);
        if (drop && (drop.column !== target.column || drop.before !== target.before)) {
          this.drop = { ...drop, ...target };
          this.cdr.detectChanges();
        }
      },
      end: (dropped) => this.zone.run(() => {
        const drop = this.drop;
        const from = block.getBoundingClientRect();
        const focused = block.contains(document.activeElement);
        this.drop = null;
        if (drop && dropped) {
          this.place(id, drop.column, drop.before);
        }
        this.cdr.detectChanges();
        ['left', 'top', 'width', 'height', 'transform'].forEach((property) => block.style.removeProperty(property));
        this.settle(id, from);
        if (focused) {
          this.focusGrip(id, true);
        }
      })
    }));
  }

  /** Place actuelle du bloc dans ce qui est affiché : là où il retourne si on le lâche hors d'une colonne. */
  private homePlace(id: HomeBlockId): { column: number; before: HomeBlockId | null } {
    const column = Math.max(0, this.columns.findIndex((blocks) => blocks.includes(id)));
    const blocks = this.columns[column] ?? [];
    return { column, before: blocks[blocks.indexOf(id) + 1] ?? null };
  }

  /**
   * Endroit visé par le pointeur : la colonne sous lui, avant le premier bloc dont il n'a pas passé le milieu (là où
   * le bloc est affiché à cet instant : le repère, en se déplaçant, éloigne ce milieu du pointeur — il ne tremble
   * pas) ; null hors des colonnes.
   */
  private dropTarget(id: HomeBlockId, x: number, y: number): { column: number; before: HomeBlockId | null } | null {
    const grid = this.host.querySelector<HTMLElement>('.home-grid');
    const g = grid?.getBoundingClientRect();
    if (!grid || !g || x < g.left - 24 || x > g.right + 24 || y < g.top - 120 || y > g.bottom + 120) {
      return null;
    }
    const stacks = Array.from(grid.querySelectorAll<HTMLElement>(':scope > .stack'));
    const column = stacks.length > 1 && x > (stacks[0].getBoundingClientRect().right + stacks[1].getBoundingClientRect().left) / 2 ? 1 : 0;
    for (const other of Array.from(stacks[column].querySelectorAll<HTMLElement>(':scope > [data-block]'))) {
      const r = other.getBoundingClientRect();
      if (other.dataset['block'] !== id && y < r.top + r.height / 2) {
        return { column, before: other.dataset['block'] as HomeBlockId };
      }
    }
    return { column, before: null };
  }

  /** Au lâcher : le bloc glisse de l'endroit où le pointeur l'a laissé jusqu'à sa place (sauf animations réduites). */
  private settle(id: HomeBlockId, from: DOMRect): void {
    const block = this.blockElement(id);
    if (!block || reducedMotion() || !block.animate) {
      return;
    }
    const to = block.getBoundingClientRect();
    if (Math.abs(from.left - to.left) + Math.abs(from.top - to.top) >= 2) {
      block.animate([{ transform: `translate(${from.left - to.left}px, ${from.top - to.top}px)`, zIndex: 5 }, { transform: 'none', zIndex: 5 }],
        { duration: 180, easing: 'ease-out' });
    }
  }

  private mineCache: PlanningTask[] = [];
  private mineSource?: PlanningTask[];

  /** Mes tâches non terminées, par date (tableau mis en cache). */
  get mine(): PlanningTask[] {
    const source = this.myTasks.data?.tasks;
    if (source !== this.mineSource) {
      this.mineSource = source;
      this.mineCache = (source ?? []).filter((t) => t.status !== 'Fait')
        .sort((a, b) => (a.taskDate ?? '').localeCompare(b.taskDate ?? ''));
    }
    return this.mineCache;
  }

  get lateMine(): number {
    return this.mine.filter((t) => !!t.taskDate && t.taskDate < this.today).length;
  }

  get weekMine(): number {
    const limit = computeTaskDate(this.today, 7);
    return this.mine.filter((t) => !!t.taskDate && t.taskDate >= this.today && t.taskDate <= limit).length;
  }

  private upcomingCache: UpcomingEvent[] = [];
  private upcomingSource?: unknown;

  /** Les quatre prochaines activités, avec leur avancement. */
  get upcoming(): UpcomingEvent[] {
    const d = this.state.dashboard;
    if (d !== this.upcomingSource) {
      this.upcomingSource = d;
      this.upcomingCache = (d?.events ?? []).filter((e) => e.dateJ >= this.today)
        .sort((a, b) => a.dateJ.localeCompare(b.dateJ)).slice(0, 4)
        .map((event) => this.withProgress(event, d!));
    }
    return this.upcomingCache;
  }

  private withProgress(event: AssociationEvent, d: DashboardResponse): UpcomingEvent {
    const ts = d.tasks.filter((t) => t.eventId === event.id);
    return { event, total: ts.length, done: ts.filter((t) => t.status === 'Fait').length,
      days: Math.round((Date.parse(event.dateJ) - Date.parse(this.today)) / 86_400_000) };
  }

  private myEventsCache: UpcomingEvent[] = [];
  private myEventsSource?: unknown;
  private myEventsMember?: string | null;

  /** Événements à venir de la saison dont la personne (membre relié au compte) est responsable globale. */
  get myEvents(): UpcomingEvent[] {
    const d = this.state.dashboard;
    const member = this.myTasks.myMemberName;
    if (d !== this.myEventsSource || member !== this.myEventsMember) {
      this.myEventsSource = d;
      this.myEventsMember = member;
      this.myEventsCache = (d?.events ?? []).filter((e) => e.dateJ >= this.today && this.myTasks.isMine(e.globalResponsible))
        .sort((a, b) => a.dateJ.localeCompare(b.dateJ))
        .map((event) => this.withProgress(event, d!));
    }
    return this.myEventsCache;
  }

  /** Encadré « À faire » : affiché tant que la rubrique Planning › À faire est disponible pour la personne. */
  get showTodos(): boolean {
    return this.nav.isVisible('planning', 'todo');
  }

  private static readonly TODO_ROWS = 6;
  private openTodosCache: TodoItem[] = [];
  private todoRowsCache: TodoItem[] = [];
  private openTodosSource?: TodoItem[];

  /** Éléments « À faire » non faits, dans l'ordre de la liste commune (tableaux mis en cache). */
  get openTodos(): TodoItem[] {
    if (this.todos.items !== this.openTodosSource) {
      this.openTodosSource = this.todos.items;
      this.openTodosCache = this.todos.items.filter((t) => !t.done);
      this.todoRowsCache = this.openTodosCache.slice(0, HomePageComponent.TODO_ROWS);
    }
    return this.openTodosCache;
  }

  /** Les premiers éléments « À faire », affichés dans l'encadré. */
  get todoRows(): TodoItem[] {
    return this.openTodos.length ? this.todoRowsCache : [];
  }

  /** Événement lié et responsable, sous le titre d'un élément « À faire ». */
  todoMeta(t: TodoItem): string {
    return [t.eventName, this.state.isUnassigned(t.responsible ?? undefined) ? null : t.responsible].filter((x) => !!x).join(' · ');
  }

  completeTodo(t: TodoItem, e: Event): void {
    e.stopPropagation();
    if (this.state.canEditTodos) {
      this.todos.toggleTodoDone(t, true);
    }
  }

  /** Activités à venir sans responsable global (bureau). */
  get eventsWithoutLead(): number {
    return (this.state.dashboard?.events ?? []).filter((e) => e.dateJ >= this.today && this.state.isUnassigned(e.globalResponsible)).length;
  }

  rel(date?: string | null): string {
    return date ? relativeDayLabel(date, this.today) : '';
  }

  /** Chiffre clé « Prochain événement » : Planning en liste, sur cet événement, ses tâches dépliées. */
  openNextEvent(): void {
    const next = this.upcoming[0]?.event;
    if (next) {
      this.tasks.revealEvent(next);
    }
    this.nav.goFiltered('planning', 'list');
  }

  /** Chiffre clé : ouvre le Planning avec le filtre correspondant. */
  openPlanning(filter: 'mine' | 'late' | 'unassigned' | 'all'): void {
    this.tasks.clearQuickFilters();
    if (filter === 'mine' || filter === 'late') {
      this.myTasks.setOnlyMine(!!this.myTasks.myMemberName);
    }
    this.tasks.onlyLate = filter === 'late';
    this.tasks.onlyUnassigned = filter === 'unassigned';
    this.nav.goFiltered('planning', 'list');
  }

  /** Case à cocher d'une de mes tâches : passe à « Fait » (la liste est relue avec le tableau de bord). */
  complete(task: PlanningTask, e: Event): void {
    e.stopPropagation();
    if (!this.state.canEditSeason) {
      return;
    }
    this.tasks.setStatus(task, 'Fait');
  }
}
