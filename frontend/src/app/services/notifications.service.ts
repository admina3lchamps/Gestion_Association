import { plural } from '../utils/typography';
import { Injectable } from '@angular/core';
import { AppStateService } from './app-state.service';
import { MyTasksService } from './my-tasks.service';
import { MessagesService } from './messages.service';
import { TasksService } from './tasks.service';
import { TodosService } from './todos.service';
import { DetailService } from './detail.service';
import { NavService } from './nav.service';
import { CrService } from './cr.service';
import { ActiveMessage, DashboardResponse, PinnedCr, PlanningTask, TodoItem } from '../models/planning.models';
import { computeTaskDate, formatDateFr, relativeDayLabel, todayIso } from '../utils/dates';
import { isTaskCancelled, isTaskClosed } from '../utils/task-status';
import { localPrefs } from '../utils/storage';

export interface AppNotification {
  /** Clé stable : sert à mémoriser « lu » sur l'appareil */
  id: string;
  icon: string;
  tone: 'danger' | 'warning' | 'info' | 'primary';
  title: string;
  text: string;
  open: () => void;
}

/**
 * Notifications de la cloche : calculées à partir des données déjà chargées (Jour J des événements de la saison
 * affichée, pour tous ; mes tâches en retard ou proches, éléments « À faire » dont je suis responsable arrivés à
 * échéance sans être faits, messages du bureau en cours, compte rendu épinglé quand le bureau a prévenu les membres —
 * jusqu'à ce que la personne l'ouvre —, et pour le bureau : tâches sans responsable). L'état « lu »
 * est mémorisé sur l'appareil.
 * Les éléments « À faire » sont ceux déjà lus par l'Accueil ou par Planning › À faire.
 */
@Injectable({ providedIn: 'root' })
export class NotificationsService {
  private static readonly KEY = 'notifRead';
  private read = new Set<string>(JSON.parse(localPrefs.get(NotificationsService.KEY) || '[]') as string[]);
  private static readonly DISMISSED_KEY = 'notifDismissed';
  /** Notifications effacées par l'utilisateur (clés mémorisées sur l'appareil) */
  private dismissed = new Set<string>(JSON.parse(localPrefs.get(NotificationsService.DISMISSED_KEY) || '[]') as string[]);
  private cache: AppNotification[] = [];
  private cacheSource?: {
    tasks?: PlanningTask[]; todos: TodoItem[]; member?: string | null; messages: ActiveMessage[]; today: string; unassigned: number;
    dashboard?: DashboardResponse; pinnedCr: PinnedCr | null; crOpened: number;
  };

  constructor(
    private state: AppStateService,
    private myTasks: MyTasksService,
    private messages: MessagesService,
    private tasks: TasksService,
    private todos: TodosService,
    private detail: DetailService,
    private nav: NavService,
    private cr: CrService
  ) {}

  /** Liste mise en cache tant que les données ne changent pas (utilisée par un *ngFor). */
  get items(): AppNotification[] {
    const today = todayIso();
    const tasks = this.myTasks.data?.tasks;
    const messages = this.messages.activeMessages;
    const unassigned = this.state.isBureau ? this.tasks.unassignedCount : 0;
    const todos = this.todos.items;
    const member = this.myTasks.myMemberName;
    const dashboard = this.state.dashboard;
    const pinnedCr = this.cr.pinned;
    const crOpened = this.cr.openedVersion;
    const prev = this.cacheSource;
    if (prev && prev.tasks === tasks && prev.todos === todos && prev.member === member && prev.messages === messages && prev.today === today
        && prev.unassigned === unassigned && prev.dashboard === dashboard && prev.pinnedCr === pinnedCr && prev.crOpened === crOpened) {
      return this.cache;
    }
    this.cacheSource = { tasks, todos, member, messages, today, unassigned, dashboard, pinnedCr, crOpened };
    const out: AppNotification[] = [];
    // Jour J d'un événement, pour tous : même date que Planning › Liste (celle de la tâche « Jour J » si elle a été
    // déplacée) ; rien si cette tâche est annulée
    for (const event of dashboard?.events ?? []) {
      const dayJ = dashboard!.tasks.filter((t) => t.eventId === event.id && this.tasks.isDayJ(t));
      if (event.id === undefined || (dayJ[0] && isTaskCancelled(dayJ[0]))
          || this.tasks.dayJDate({ event, tasks: dayJ, dayJ, categories: [] }) !== today) {
        continue;
      }
      out.push({
        id: `dayj-${event.id}-${today}`, icon: 'calendar', tone: 'primary', title: `★ Jour J — ${event.name}`,
        text: "C'est aujourd'hui !", open: () => this.detail.openDayJ({ event, dayJ })
      });
    }
    const soon = computeTaskDate(today, 7);
    for (const t of (tasks ?? []).filter((x) => !isTaskClosed(x) && x.taskDate && x.taskDate <= soon).slice(0, 6)) {
      const late = (t.taskDate as string) < today;
      out.push({
        id: `task-${t.id}-${t.taskDate}`, icon: late ? 'alert' : 'clock', tone: late ? 'danger' : 'warning',
        title: t.description, text: `${t.eventName ?? 'Planning'} · ${relativeDayLabel(t.taskDate as string, today)}`,
        open: () => this.detail.openMyTask(t)
      });
    }
    // « À faire » : échéance atteinte ou dépassée, élément non fait dont la personne est responsable
    for (const t of todos.filter((x) => !x.done && !!x.dueDate && x.dueDate <= today && this.myTasks.isMine(x.responsible)).slice(0, 6)) {
      const late = (t.dueDate as string) < today;
      out.push({
        id: `todo-${t.id}-${t.dueDate}`, icon: late ? 'alert' : 'clock', tone: late ? 'danger' : 'warning',
        title: t.title, text: late ? `À faire · échéance dépassée (${formatDateFr(t.dueDate as string)})` : "À faire · échéance aujourd'hui",
        open: () => {
          this.nav.go('planning', 'todo');
          this.detail.openTodoDetail(t);
        }
      });
    }
    for (const m of messages.filter((x) => x.current).slice(0, 4)) {
      out.push({
        id: `msg-${m.id}`, icon: m.pinned ? 'pin' : 'msg', tone: 'primary', title: m.title,
        text: (m.body ?? '').slice(0, 90) || 'Message du bureau', open: () => this.nav.go('comms', 'messages')
      });
    }
    // Compte rendu épinglé par le bureau, qui a prévenu les membres : jusqu'à ce qu'il soit ouvert sur cet appareil
    if (pinnedCr && pinnedCr.notified && !pinnedCr.pinnedByMe && !this.cr.isPinOpened(pinnedCr.pinId)) {
      out.push({
        id: `cr-pin-${pinnedCr.pinId}`, icon: 'pin', tone: 'primary', title: 'Compte rendu à lire', text: pinnedCr.title,
        open: () => this.cr.openPinned()
      });
    }
    if (unassigned > 0) {
      out.push({
        // Clé du mois : une fois effacée, la notification ne revient que le mois suivant
        id: `unassigned-${today.slice(0, 7)}`, icon: 'user', tone: 'info', title: `${plural(unassigned, 'tâche')} sans responsable`,
        text: 'À attribuer dans le Planning', open: () => {
          this.tasks.clearQuickFilters();
          this.tasks.onlyUnassigned = true;
          this.nav.goFiltered('planning', 'list');
        }
      });
    }
    this.cache = out.filter((n) => !this.dismissed.has(n.id));
    return this.cache;
  }

  isRead(n: AppNotification): boolean {
    return this.read.has(n.id);
  }

  get hasUnread(): boolean {
    return this.items.some((n) => !this.read.has(n.id));
  }

  markRead(n: AppNotification): void {
    this.read.add(n.id);
    this.persist();
  }

  markAllRead(): void {
    this.items.forEach((n) => this.read.add(n.id));
    this.persist();
  }

  /** Efface une notification : elle ne s'affiche plus sur cet appareil. */
  dismiss(n: AppNotification): void {
    this.dismissed.add(n.id);
    this.saveDismissed();
  }

  /** Efface toutes les notifications affichées. */
  dismissAll(): void {
    this.items.forEach((n) => this.dismissed.add(n.id));
    this.saveDismissed();
  }

  private saveDismissed(): void {
    this.cacheSource = undefined;
    // Les 200 dernières clés suffisent (les notifications effacées finissent par ne plus exister)
    this.dismissed = new Set([...this.dismissed].slice(-200));
    localPrefs.set(NotificationsService.DISMISSED_KEY, JSON.stringify([...this.dismissed]));
  }

  /**
   * Ne conserve que les clés encore d'actualité (la liste ne grossit pas indéfiniment). Celles des éléments « À faire »
   * sont gardées : ils ne figurent dans la liste qu'une fois chargés (Accueil, Planning › À faire) et reviendraient « non lus ».
   */
  private persist(): void {
    const current = new Set(this.items.map((n) => n.id));
    this.read = new Set([...this.read].filter((id) => current.has(id) || id.startsWith('todo-')).slice(-200));
    localPrefs.set(NotificationsService.KEY, JSON.stringify([...this.read]));
  }
}
