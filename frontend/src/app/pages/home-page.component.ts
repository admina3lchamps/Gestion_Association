import { Component, OnInit, inject } from '@angular/core';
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
import { AssociationEvent, DashboardResponse, PlanningTask, TodoItem } from '../models/planning.models';
import { computeTaskDate, relativeDayLabel, todayIso } from '../utils/dates';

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
 */
@Component({
  selector: 'div[app-home-page]',
  standalone: true,
  imports: [CommonModule, IconComponent, PersonComponent, HomeWelcomeComponent],
  templateUrl: './home-page.component.html'
})
export class HomePageComponent implements OnInit {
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
  protected readonly today = todayIso();

  ngOnInit(): void {
    // Relu à chaque arrivée sur l'Accueil, comme « À faire » : « Activité récente » montre les dernières modifications
    if (this.state.isAdmin) {
      this.history.loadChanges();
    }
    if (this.showTodos) {
      this.todos.loadTodos();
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
