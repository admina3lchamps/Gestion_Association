import { mergeVisibleOrder } from '../utils/reorder';
import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { MyTasksService } from './my-tasks.service';
import { NavService } from './nav.service';
import { AssociationEvent, TodoItem } from '../models/planning.models';
import { todayIso } from '../utils/dates';
import { TASK_CANCELLED, TASK_DONE, TASK_STATUSES } from '../utils/task-status';

/**
 * Onglet « À faire » (injecté sous le nom `todos`) : liste indépendante des saisons, chargée à l'ouverture de l'onglet
 * (GET /api/todos) et relue quand une autre personne termine son édition. Choix du statut dans la liste
 * (PUT /api/todos/{id}), suppression (DELETE /api/todos/{id}, bureau). Ajout et modification : fiche (DetailService).
 */
@Injectable({ providedIn: 'root' })
export class TodosService {
  readonly statuses = TASK_STATUSES.filter((s) => s !== TASK_CANCELLED);
  private readonly savingStatus = new Set<number>();
  private read = 0;

  constructor(
    private api: PlanningApiService,
    private state: AppStateService,
    private myTasks: MyTasksService,
    private nav: NavService
  ) {
    state.locksReleased.subscribe(() => {
      if (state.activeTab === 'todo') {
        this.loadTodos();
      }
    });
  }

  /** Éléments de la liste « À faire » */
  items: TodoItem[] = [];
  /** Chargement de la liste en cours */
  todosLoading = false;
  /** « À faire » : éléments déjà faits affichés ou masqués (masqués à chaque arrivée sur l'écran) */
  showDoneTodos = false;
  private visibleCache?: { items: TodoItem[]; member: string | null; showDone: boolean; board: boolean; rows: TodoItem[]; ids: string[] };
  /** Cache de todoEventOptions */
  private todoEventOptionsCache?: { events?: AssociationEvent[]; extra: number | null; options: { id: number; name: string }[] };

  /** GET /api/todos. */
  loadTodos(): void {
    const request = ++this.read;
    this.todosLoading = true;
    this.api.getTodos().subscribe({
      next: (items) => {
        if (request !== this.read) return;
        this.items = items;
        this.todosLoading = false;
      },
      error: (e: HttpErrorResponse) => {
        if (request !== this.read) return;
        this.todosLoading = false;
        console.error(e);
        this.state.showToast('Erreur lors du chargement de la liste « À faire »');
      }
    });
  }

  /** Glisser-déposer : nouvel ordre des éléments affichés, enregistré pour tous. */
  reorderVisible(order: string[]): void {
    if (!this.state.canEditTodos) {
      return;
    }
    const ids = mergeVisibleOrder(this.items.map((t) => t.id!), order.map(Number));
    const byId = new Map(this.items.map((t) => [t.id, t]));
    // Affichage immédiat ; la liste du serveur confirme ensuite
    this.items = ids.map((id) => byId.get(id)!).filter(Boolean);
    this.api.reorderTodos(ids).subscribe({
      next: (items) => (this.items = items),
      error: (e: HttpErrorResponse) => {
        this.state.onWriteError(e);
        this.loadTodos();
      }
    });
  }

  /** Identifiants des éléments affichés (glisser-déposer de la liste). */
  get visibleIds(): string[] {
    return this.visible.ids;
  }

  /** Éléments affichés : éléments faits masqués si demandé, filtre « Mes tâches ». */
  get visibleTodos(): TodoItem[] {
    return this.visible.rows;
  }

  private get visible() {
    const member = this.myTasks.onlyMine ? this.myTasks.myMemberName : null;
    const board = this.state.activeTab === 'todo' && this.nav.boardView;
    const showDone = board || this.showDoneTodos;
    const cached = this.visibleCache;
    if (cached && cached.items === this.items && cached.member === member && cached.showDone === showDone && cached.board === board) {
      return cached;
    }
    const rows = this.items.filter((t) => (showDone || !t.done) && (!member || this.myTasks.isMine(t.responsible)));
    if (board) rows.sort((a, b) => this.statuses.indexOf(a.status) - this.statuses.indexOf(b.status));
    this.visibleCache = { items: this.items, member, showDone, board, rows, ids: rows.map((t) => String(t.id)) };
    return this.visibleCache;
  }

  /** Nombre d'éléments faits (affiché à côté de la case « Afficher les tâches terminées »). */
  get doneTodoCount(): number {
    return this.items.filter((t) => t.done).length;
  }

  /** Case « Afficher les tâches terminées ». */
  toggleShowDoneTodos(show: boolean): void {
    this.showDoneTodos = show;
  }

  /** Échéance dépassée et élément pas encore fait. */
  isTodoLate(t: TodoItem): boolean {
    return !t.done && !!t.dueDate && t.dueDate < todayIso();
  }

  /** Événements proposés pour le lien : saison affichée, plus l'événement déjà lié s'il est d'une autre saison. */
  todoEventOptions(t: TodoItem): { id: number; name: string }[] {
    // Liste mise en cache : une nouvelle liste à chaque rafraîchissement redessinerait la liste déroulante ouverte
    const extra = t.eventId && !(this.state.dashboard?.events ?? []).some((e) => e.id === t.eventId) ? t.eventId : null;
    const c = this.todoEventOptionsCache;
    if (c && c.events === this.state.dashboard?.events && c.extra === extra) {
      return c.options;
    }
    const options = (this.state.dashboard?.events ?? [])
      .filter((e) => e.id !== undefined)
      .map((e) => ({ id: e.id as number, name: e.name }));
    if (t.eventId && !options.some((o) => o.id === t.eventId)) {
      options.unshift({ id: t.eventId, name: t.eventName ?? 'Événement #' + t.eventId });
    }
    this.todoEventOptionsCache = { events: this.state.dashboard?.events, extra, options };
    return options;
  }

  statusLabel(status: string): string {
    return status === TASK_DONE ? 'Terminée' : status;
  }

  canEdit(t: TodoItem): boolean {
    return !!t.id && this.state.canEditTodos && !this.state.lockedBy('todo', t.id) && !this.savingStatus.has(t.id);
  }

  /** La fiche et la liste envoient aussi la case comprise par l'ancienne version du serveur. */
  withStatus(t: TodoItem, status: string): TodoItem {
    return { ...t, status, done: status === TASK_DONE };
  }

  /** Choix immédiat dans la liste ou depuis l'Accueil, sans modifier la ligne avant la réponse. */
  setStatus(t: TodoItem, status: string): void {
    const id = t.id;
    if (!id || !this.canEdit(t) || status === t.status || !this.statuses.includes(status)) return;
    this.savingStatus.add(id);
    this.api.updateTodo(id, this.withStatus(t, status)).subscribe({
      next: (saved) => {
        this.savingStatus.delete(id);
        this.items = this.items.map((item) => item.id === id ? saved : item);
        this.loadTodos();
        this.state.showToast(`« ${saved.title} » : ${this.statusLabel(saved.status)}`);
      },
      error: (e: HttpErrorResponse) => {
        this.savingStatus.delete(id);
        this.onTodoError(e);
      }
    });
  }

  /** DELETE /api/todos/{id} (bureau). */
  removeTodo(t: TodoItem): void {
    if (!t.id) {
      return;
    }
    this.api.deleteTodo(t.id).subscribe({
      next: () => {
        this.loadTodos();
        this.state.showToast('Supprimé de la liste « À faire »');
      },
      error: (e: HttpErrorResponse) => this.onTodoError(e, 'Suppression réservée aux membres du bureau')
    });
  }

  /** Erreur d'enregistrement « À faire » : message du serveur (sinon `forbidden` pour un refus 403), puis liste relue. */
  onTodoError(e: HttpErrorResponse, forbidden = 'Action non autorisée'): void {
    this.state.showToast(this.state.serverMessage(e)
      || (e.status === 403 ? forbidden : "Erreur lors de l'enregistrement"));
    this.loadTodos();
  }
}
