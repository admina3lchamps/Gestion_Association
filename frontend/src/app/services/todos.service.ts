import { mergeVisibleOrder } from '../utils/reorder';
import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { MyTasksService } from './my-tasks.service';
import { AssociationEvent, TodoItem } from '../models/planning.models';
import { todayIso } from '../utils/dates';

/**
 * Onglet « À faire » (injecté sous le nom `todos`) : liste indépendante des saisons, chargée à l'ouverture de l'onglet
 * (GET /api/todos) et relue quand une autre personne termine son édition. Case « Fait » dans la liste
 * (PUT /api/todos/{id}), suppression (DELETE /api/todos/{id}, bureau). Ajout et modification : fiche (DetailService).
 */
@Injectable({ providedIn: 'root' })
export class TodosService {
  constructor(
    private api: PlanningApiService,
    private state: AppStateService,
    private myTasks: MyTasksService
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
  /** Cache de todoEventOptions */
  private todoEventOptionsCache?: { events?: AssociationEvent[]; extra: number | null; options: { id: number; name: string }[] };

  /** GET /api/todos. */
  loadTodos(): void {
    this.todosLoading = true;
    this.api.getTodos().subscribe({
      next: (items) => {
        this.items = items;
        this.todosLoading = false;
      },
      error: (e: HttpErrorResponse) => {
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
    return this.visibleTodos.map((t) => String(t.id));
  }

  /** Éléments affichés : éléments faits masqués si demandé, filtre « Mes tâches ». */
  get visibleTodos(): TodoItem[] {
    const mine = this.myTasks.onlyMine && !!this.myTasks.myMemberName;
    return this.items.filter((t) => (this.showDoneTodos || !t.done) && (!mine || this.myTasks.isMine(t.responsible)));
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

  /**
   * Case « Fait » cochée directement dans la liste : enregistrée immédiatement. {@code box} : la case cliquée, remise
   * dans l'état enregistré si l'écriture est refusée.
   */
  toggleTodoDone(t: TodoItem, done: boolean, box?: HTMLInputElement): void {
    if (!t.id) {
      return;
    }
    this.api.updateTodo(t.id, { ...t, done }).subscribe({
      next: () => {
        this.loadTodos();
        this.state.showToast(done ? `« ${t.title} » : fait ✔` : `« ${t.title} » : à refaire`);
      },
      error: (e: HttpErrorResponse) => {
        // `t.done` n'a pas changé : Angular ne réécrit donc pas la case, il faut la décocher (ou recocher) à la main
        if (box) {
          box.checked = !!t.done;
        }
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
