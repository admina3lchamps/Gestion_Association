import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { MyTasksService } from './my-tasks.service';
import { MultiSelectOption } from '../components/multi-select.component';
import { AssociationEvent, DashboardResponse, PlanningTask } from '../models/planning.models';
import { applyPickedTaskDate, clampTaskOffset, computeTaskDate, nearestTaskOffset, setExactTaskDate, formatDateFr, MAX_TASK_OFFSET, MIN_TASK_OFFSET, todayIso } from '../utils/dates';
import { scrollBehavior } from '../utils/motion';
import { downloadCalendar } from '../utils/icalendar';
import { OTHER_TASK_CATEGORY, sortTaskCategories, TASK_CATEGORIES, taskCategoryIcon, taskCategoryName } from '../utils/task-categories';
import { NBSP } from '../utils/typography';
import { TASK_STATUSES, TASK_TODO, isTaskCancelled, isTaskClosed, taskStatusTone } from '../utils/task-status';

/** Planning : une catégorie de tâches d'une activité (dépliable). */
export interface TaskCategoryGroup {
  /** Identifiant stable de la catégorie dans son activité (clé de l'état déplié, le temps de l'écran) */
  key: string;
  name: string;
  icon: string;
  tasks: PlanningTask[];
  /** Nombre de tâches encore à faire, ni faites ni annulées (affiché entre parenthèses à côté du nom) */
  remaining: number;
  /** Date de la prochaine tâche encore à faire (absente si tout est fait ou annulé) */
  nextDate?: string;
}

/**
 * Planning : une activité et ses tâches (après filtres), regroupées par catégorie (ordre alphabétique, tâches par date
 * croissante). La tâche « Jour J » sans catégorie n'a pas de ligne : son libellé et sa date sont affichés sur la ligne
 * de l'activité (`dayJ`, indépendant des filtres). `tasks` : ordre de parcours de la fiche avec ‹ ›.
 */
export interface EventTaskGroup {
  event: AssociationEvent;
  tasks: PlanningTask[];
  dayJ: PlanningTask[];
  categories: TaskCategoryGroup[];
}

/**
 * Tâches du planning (injecté sous le nom `tasks`) : vues du Planning et « À venir ».
 *  - filtres communs aux deux onglets (TaskFiltersComponent) et case « Mes tâches » (OnlyMineComponent) ;
 *  - listes affichées, calculées à partir des données de la saison (AppStateService.dashboard) et mises en cache
 *    (filteredEventGroups, upcomingTasks : la fiche détaillée les parcourt avec ses flèches ‹ ›) ;
 *  - activités enroulées, catégories de tâches dépliables (repliées par défaut), événements terminés (masqués par
 *    défaut, affichés par la puce « Terminés » ou dès qu'ils sont choisis dans le filtre « Événement ») ;
 *  - fenêtre « Nouvelle tâche » (AddTaskDialogComponent) et modifications directes dans les tableaux :
 *    POST/PUT/DELETE /api/tasks.
 */
@Injectable({ providedIn: 'root' })
export class TasksService {
  constructor(
    private api: PlanningApiService,
    private state: AppStateService,
    private myTasks: MyTasksService
  ) {
    state.dashboardApplied.subscribe((data) => this.onDashboardApplied(data));
    state.seasonSelected.subscribe(() => {
      this.filterEventIds = [];
      this.newTask.eventId = undefined;
    });
  }

  /** Met à jour les filtres et l'activité proposée pour une nouvelle tâche. */
  private onDashboardApplied(data: DashboardResponse): void {
    this.eventFilterOptions = data.events
      .filter((e) => e.id !== undefined)
      .map((e) => ({ value: e.id as number, label: e.name }));
    // Filtre « Responsable » : les choix des listes, puis les membres désactivés qui portent encore une tâche — ils ne
    // se désignent plus, mais leurs tâches doivent se retrouver
    const held = [...new Set(data.tasks.map((t) => t.responsible).filter((r) => this.state.isInactiveMember(r)))];
    this.responsibleFilterOptions = [...this.state.responsibleOptions.map((r) => ({ value: r, label: r })),
      ...held.map((r) => ({ value: r, label: this.state.personLabel(r) }))];
    // Retire des filtres les valeurs qui n'existent plus (autre saison, membre supprimé…)
    this.filterEventIds = this.filterEventIds.filter((id) => data.events.some((e) => e.id === id));
    this.filterResponsibles = this.filterResponsibles.filter((r) => this.responsibleFilterOptions.some((o) => o.value === r));
    if (!data.events.some((e) => e.id === this.newTask.eventId)) {
      this.newTask.eventId = data.events.length > 0 ? data.events[0].id : undefined;
    }
    if (this.collapseOnNextApply) {
      this.collapseOnNextApply = false;
      for (const e of data.events) {
        if (e.id !== undefined) {
          this.collapsedEvents[e.id] = true;
        }
      }
    }
  }

  /** trackBy des groupes d'activités du Planning. */
  trackGroup(_index: number, group: EventTaskGroup): number | undefined {
    return group.event.id;
  }

  /** trackBy des catégories de tâches d'une activité. */
  trackCategory(_index: number, category: TaskCategoryGroup): string {
    return category.key;
  }

  // ===== Filtres communs (Planning, À venir) =====

  /** Filtres à choix multiples (liste vide = pas de filtre), communs aux onglets Planning et À venir */
  filterEventIds: number[] = [];
  filterResponsibles: string[] = [];
  filterStatuses: string[] = [];

  /** Choix du filtre « Statut » */
  readonly statusFilterOptions: MultiSelectOption<string>[] = TASK_STATUSES.map((value) => ({ value, label: value }));

  /** Choix des listes « Statut » (fiche, nouvelle tâche, À venir) : la liste commune, Annulé compris */
  readonly statuses = TASK_STATUSES;

  /** Couleur de la liste « Statut » d'une ligne (st-todo, st-prog, st-done, st-cancel) */
  statusClass(status?: string | null): string {
    return 'st-' + taskStatusTone(status);
  }

  /** Onglet « À venir » : les tâches faites ou annulées n'y figurent pas, ces statuts n'y sont donc pas proposés */
  readonly upcomingStatusFilterOptions = this.statusFilterOptions.filter((o) => !isTaskClosed({ status: o.value }));
  private upcomingStatusesSource?: string[];
  private upcomingStatusesCache: string[] = [];
  /** Choix des filtres « Événement » et « Responsable » (recalculés dans applyDashboard) */
  eventFilterOptions: MultiSelectOption<number>[] = [];
  responsibleFilterOptions: MultiSelectOption<string>[] = [];
  /** Recherche libre (description, activité, responsable) */
  searchQuery: string = '';
  /** Filtres rapides du Planning : tâches en retard, tâches sans responsable, tâches confiées à un membre désactivé */
  onlyLate = false;
  onlyUnassigned = false;
  onlyInactive = false;

  /** Tâche encore à faire dont la date est passée (une tâche faite ou annulée n'est jamais en retard). */
  isLate(t: PlanningTask): boolean {
    return !isTaskClosed(t) && !!t.taskDate && t.taskDate < todayIso();
  }

  /** Date du Jour J d'une activité (celle de sa tâche « Jour J » si elle a été déplacée). */
  dayJDate(group: EventTaskGroup): string {
    return group.dayJ.length ? group.dayJ[0].taskDate || group.event.dateJ : group.event.dateJ;
  }

  /** Nombre de filtres rapides actifs (bouton « Effacer »). */
  get quickFilterCount(): number {
    return [this.myTasks.onlyMine, this.onlyLate, this.onlyUnassigned, this.onlyInactive, this.showDoneEvents, this.searchQuery.trim() !== '',
      this.filterEventIds.length > 0, this.filterResponsibles.length > 0, this.filterStatuses.length > 0].filter(Boolean).length;
  }

  /** Efface les filtres rapides et les filtres à choix multiples. */
  clearQuickFilters(): void {
    this.clearFilters();
    this.myTasks.setOnlyMine(false);
    this.showDoneEvents = false;
  }

  /** Nombre de tâches en retard / sans responsable de la saison affichée (pastilles des filtres rapides). */
  get lateCount(): number {
    return this.state.dashboard?.tasks.filter((t) => this.isLate(t)).length ?? 0;
  }

  get unassignedCount(): number {
    return this.state.dashboard?.tasks.filter((t) => !isTaskClosed(t) && this.state.isUnassigned(t.responsible)).length ?? 0;
  }

  /** Tâches à faire encore confiées à un membre désactivé : à réattribuer, ou à transférer (administrateurs). */
  get inactiveCount(): number {
    return this.state.dashboard?.tasks.filter((t) => !isTaskClosed(t) && this.state.isInactiveMember(t.responsible)).length ?? 0;
  }
  /** Smartphone : filtres repliés sous le bouton « 🔍 Filtres » */
  filtersOpen = false;

  /** Nombre de filtres actifs (affiché sur le bouton « 🔍 Filtres ») */
  get activeFilterCount(): number {
    return [this.filterEventIds.length > 0, this.filterResponsibles.length > 0,
      this.filterStatuses.length > 0,
      this.searchQuery.trim() !== '', this.onlyLate, this.onlyUnassigned, this.onlyInactive].filter(Boolean).length;
  }

  /** Au moins un filtre actif (bouton « ✕ Effacer les filtres »). */
  get hasActiveFilters(): boolean {
    return this.filterEventIds.length > 0 || this.filterResponsibles.length > 0
      || this.filterStatuses.length > 0 || this.searchQuery.trim() !== '';
  }

  /** Efface tous les filtres. */
  clearFilters(): void {
    this.filterEventIds = [];
    this.filterResponsibles = [];
    this.filterStatuses = [];
    this.searchQuery = '';
    this.onlyLate = false;
    this.onlyUnassigned = false;
    this.onlyInactive = false;
  }

  /** Statuts filtrés applicables à l'onglet « À venir » (sans « Fait » ni « Annulé »), tableau stable pour le composant de filtre. */
  get upcomingFilterStatuses(): string[] {
    if (this.upcomingStatusesSource !== this.filterStatuses) {
      this.upcomingStatusesSource = this.filterStatuses;
      this.upcomingStatusesCache = this.filterStatuses.filter((st) => !isTaskClosed({ status: st }));
    }
    return this.upcomingStatusesCache;
  }

  /** Clé des filtres actifs : un changement de filtre invalide les caches du Planning et d'« À venir ». */
  private get filterKey(): string {
    return [this.filterEventIds.join(','), this.filterResponsibles.join(','), this.filterStatuses.join(','), this.searchQuery,
      this.showDoneEvents, this.myTasks.onlyMine, this.myTasks.myMemberName, this.onlyLate, this.onlyUnassigned, this.onlyInactive].join('|');
  }

  /** Filtres responsable, statut, « Mes tâches » et recherche (description, activité, responsable). */
  private matchesTaskFilters(t: PlanningTask, ev: AssociationEvent, statuses: string[] = this.filterStatuses): boolean {
    if (this.myTasks.onlyMine && this.myTasks.myMemberName && !this.myTasks.isMine(t.responsible)) return false;
    if (this.onlyLate && !this.isLate(t)) return false;
    if (this.onlyUnassigned && (isTaskClosed(t) || !this.state.isUnassigned(t.responsible))) return false;
    if (this.onlyInactive && (isTaskClosed(t) || !this.state.isInactiveMember(t.responsible))) return false;
    if (this.filterResponsibles.length > 0 && !this.filterResponsibles.includes(t.responsible)) return false;
    if (statuses.length > 0 && !statuses.includes(t.status)) return false;
    const q = this.searchQuery.trim().toLowerCase();
    return !q || t.description.toLowerCase().includes(q) || ev.name.toLowerCase().includes(q)
      || t.responsible.toLowerCase().includes(q);
  }

  // ===== Onglet Planning (activités et tâches) =====

  /**
   * Planning : les événements dont toutes les tâches sont faites ou annulées sont masqués par défaut ; réglage de la personne,
   * posé par la puce « Terminés ». L'état affiché est {@link doneEventsShown}.
   */
  showDoneEvents = false;

  /**
   * Un événement terminé est choisi dans le filtre « Événement » : le choisir, c'est demander à le voir. Il est donc
   * affiché d'office et la puce « Terminés » apparaît cochée et inactive. `showDoneEvents` n'est pas modifié : le
   * réglage d'avant est retrouvé dès que le filtre ne désigne plus d'événement terminé.
   */
  get doneEventPicked(): boolean {
    return this.filterEventIds.length > 0
      && (this.state.dashboard?.events.some((e) => this.filterEventIds.includes(e.id as number) && this.isEventDone(e)) ?? false);
  }

  /** État de la puce « Terminés » : cochée par la personne, ou d'office tant qu'un événement terminé est choisi. */
  get doneEventsShown(): boolean {
    return this.showDoneEvents || this.doneEventPicked;
  }

  /** Clic sur la puce « Terminés » : sans effet tant qu'elle est tenue cochée par le filtre « Événement ». */
  toggleDoneEvents(): void {
    if (!this.doneEventPicked) {
      this.showDoneEvents = !this.showDoneEvents;
    }
  }
  /** Activités enroulées dans le planning (identifiant → true) */
  collapsedEvents: { [eventId: number]: boolean } = {};

  // Caches : les tableaux liés aux *ngFor doivent garder la même référence entre deux cycles
  // de détection de changement, sinon les lignes (et leurs ngModel) sont recréées en boucle.
  private groupsCache: EventTaskGroup[] = [];
  private groupsCacheKey = '';
  private groupsCacheDashboard?: DashboardResponse;

  /** Formulaire « Nouvelle tâche » */
  newTask: Partial<PlanningTask> = {
    eventId: undefined,
    description: '',
    comment: '',
    offsetValue: -1,
    offsetUnit: 'semaines',
    status: TASK_TODO,
    responsible: 'À définir',
    responsiblePersonId: null
  };

  showAddTaskModal = false;
  /** Création de la tâche en cours : bouton désactivé (pas de double envoi) */
  newTaskSaving = false;

  /**
   * Planning : activités et leurs tâches après filtres (tableau mis en cache tant que données et filtres
   * sont inchangés).
   */
  get filteredEventGroups(): EventTaskGroup[] {
    if (!this.state.dashboard) return [];
    const key = this.filterKey;
    if (this.groupsCacheDashboard === this.state.dashboard && this.groupsCacheKey === key) {
      return this.groupsCache;
    }
    this.groupsCacheDashboard = this.state.dashboard;
    this.groupsCacheKey = key;
    this.groupsCache = this.computeEventGroups();
    return this.groupsCache;
  }

  private boardSource?: EventTaskGroup[];
  private boardCache: PlanningTask[] = [];

  /** Même ordre pour les colonnes et les flèches de la fiche : statut puis date, hors repères du Jour J. */
  get boardTasks(): PlanningTask[] {
    const groups = this.filteredEventGroups;
    if (groups !== this.boardSource) {
      this.boardSource = groups;
      this.boardCache = groups.flatMap(g => g.categories.flatMap(c => c.tasks))
        .sort((a, b) => TASK_STATUSES.indexOf(a.status) - TASK_STATUSES.indexOf(b.status)
          || (a.taskDate ?? '').localeCompare(b.taskDate ?? ''));
    }
    return this.boardCache;
  }

  exportCalendar(): void {
    const entries = this.boardTasks.filter(t => !isTaskCancelled(t)).map(t => ({
      id: t.id, date: t.taskDate, summary: t.eventName ? `${t.eventName} — ${t.description}` : t.description
    }));
    if (!downloadCalendar('taches', entries)) {
      this.state.showToast('Aucune tâche datée et non annulée à exporter avec ces filtres.');
    }
  }

  /** Un filtre porte sur les tâches elles-mêmes (responsable, statut, recherche, en retard, non attribuées, « Mes tâches »). */
  private get taskFiltered(): boolean {
    return this.filterResponsibles.length > 0 || this.filterStatuses.length > 0 || !!this.searchQuery.trim()
      || this.onlyLate || this.onlyUnassigned || this.onlyInactive
      || (this.myTasks.onlyMine && !!this.myTasks.myMemberName);
  }

  /**
   * Calcule les groupes (sans cache) ; dès qu'un filtre de tâche est actif, les activités sans tâche
   * correspondante sont masquées.
   */
  private computeEventGroups(): EventTaskGroup[] {
    if (!this.state.dashboard) return [];
    const groups: EventTaskGroup[] = [];
    const taskFiltered = this.taskFiltered;

    const picked = this.filterEventIds.length > 0;

    for (const ev of this.state.dashboard.events) {
      if (picked && !this.filterEventIds.includes(ev.id as number)) {
        continue;
      }
      // Événement choisi dans le filtre : affiché même s'il est terminé (voir doneEventPicked)
      if (!picked && !this.showDoneEvents && this.isEventDone(ev)) {
        continue;
      }
      const evTasks = this.state.dashboard.tasks.filter((t) => t.eventId === ev.id && this.matchesTaskFilters(t, ev));
      if (evTasks.length > 0 || !taskFiltered) {
        groups.push(this.buildGroup(ev, evTasks, this.state.dashboard.tasks.filter((t) => t.eventId === ev.id && this.isDayJ(t))));
      }
    }
    this.taskFilterActive = taskFiltered;
    return groups;
  }

  /** Tâche « Jour J » : sa date est celle de l'événement (ligne de l'activité dans le Planning, fiche sans décalage ni catégorie). */
  isDayJ(task: Partial<PlanningTask>): boolean {
    // Sans indication du serveur (saisie en cours) : sa règle, « JOUR J » dans la description. Une tâche qui cite
    // seulement le jour J (« veille du Jour J ») reste une tâche ordinaire.
    return task.dayJTask ?? (task.description ?? '').includes('JOUR J');
  }

  /** Répartit par catégorie les tâches d'une activité (déjà triées par date) ; `dayJ` : tâches « Jour J » de la ligne d'activité. */
  private buildGroup(event: AssociationEvent, evTasks: PlanningTask[], dayJ: PlanningTask[]): EventTaskGroup {
    const byName = new Map<string, PlanningTask[]>();
    for (const t of evTasks) {
      if (!this.isDayJ(t)) {
        const name = taskCategoryName(t);
        byName.set(name, [...(byName.get(name) ?? []), t]);
      }
    }
    const categories = sortTaskCategories(byName.keys()).map((name) => {
      const tasks = byName.get(name) ?? [];
      return {
        key: `${event.id}|${name}`,
        name,
        icon: taskCategoryIcon(name),
        tasks,
        remaining: tasks.filter((t) => !isTaskClosed(t)).length,
        nextDate: tasks.find((t) => !isTaskClosed(t) && !!t.taskDate)?.taskDate
      };
    });
    return { event, tasks: [...dayJ, ...categories.flatMap((c) => c.tasks)], dayJ, categories };
  }

  /**
   * Activité terminée : au moins une tâche, toutes faites ou annulées. La tâche « Jour J », qui n'a plus de ligne dans le
   * Planning, compte aussi comme faite une fois sa date passée.
   */
  private isEventDone(ev: AssociationEvent): boolean {
    const tasks = this.state.dashboard?.tasks.filter((t) => t.eventId === ev.id) ?? [];
    const today = todayIso();
    return tasks.length > 0
      && tasks.every((t) => isTaskClosed(t) || (this.isDayJ(t) && !!t.taskDate && t.taskDate < today));
  }

  /** Nombre d'événements terminés de la saison (affiché dans la puce « Terminés »). */
  get doneEventCount(): number {
    return this.state.dashboard?.events.filter((e) => this.isEventDone(e)).length ?? 0;
  }

  /** Activité enroulée (tâches masquées) dans le Planning. */
  isCollapsed(eventId?: number): boolean {
    return eventId !== undefined && !!this.collapsedEvents[eventId];
  }

  /** Triangle d'une activité : enroule ou déroule ses tâches. */
  toggleEvent(eventId?: number): void {
    if (eventId !== undefined) {
      this.collapsedEvents[eventId] = !this.collapsedEvents[eventId];
    }
  }

  // ===== Catégories de tâches (repliées à chaque arrivée sur l'écran) =====

  /** Catégories dépliées (clé « activité|catégorie ») */
  private openCategories = new Set<string>();
  /** Un filtre de tâche est actif (recherche, statut, responsable, « Mes tâches ») : les catégories sont alors toutes dépliées */
  taskFilterActive = false;

  /** Catégorie dépliée (toujours quand un filtre de tâche est actif, pour montrer les tâches trouvées). */
  isCategoryOpen(category: TaskCategoryGroup): boolean {
    return this.taskFilterActive || this.openCategories.has(category.key);
  }

  /** Ligne d'une catégorie : déplie ou replie ses tâches. */
  toggleCategory(category: TaskCategoryGroup): void {
    if (this.taskFilterActive) {
      return;
    }
    if (!this.openCategories.delete(category.key)) {
      this.openCategories.add(category.key);
    }
  }

  /** Résumé d'une catégorie : « 3 tâches · prochaine le 12/03 », « 3 tâches · toutes faites » (ou « toutes annulées »). */
  categorySummary(category: TaskCategoryGroup): string {
    const n = category.tasks.length;
    const parts = [`${n} tâche${n > 1 ? 's' : ''}`];
    if (category.remaining === 0) {
      parts.push(category.tasks.every((t) => isTaskCancelled(t)) ? (n > 1 ? 'toutes annulées' : 'annulée') : (n > 1 ? 'toutes faites' : 'faite'));
    }
    if (category.nextDate) {
      const [, month, day] = category.nextDate.split('-');
      parts.push(`prochaine le ${day}/${month}`);
    }
    return parts.join(' · ');
  }

  /** Une tâche encore à faire de la catégorie est en retard (date passée). */
  isCategoryLate(category: TaskCategoryGroup): boolean {
    return !!category.nextDate && category.nextDate < todayIso();
  }

  /** Catégories proposées dans la fiche d'une tâche (ordre alphabétique) : celles de base et celles créées par le bureau dans la saison. */
  get categoryOptions(): string[] {
    const dashboard = this.state.dashboard;
    if (this.categoryOptionsDashboard !== dashboard) {
      this.categoryOptionsDashboard = dashboard;
      const used = (dashboard?.tasks ?? []).map((t) => t.category?.trim() ?? '').filter((c) => !!c);
      this.categoryOptionsCache = sortTaskCategories([...TASK_CATEGORIES, ...used, OTHER_TASK_CATEGORY]);
    }
    return this.categoryOptionsCache;
  }

  /** Fiche ou « Nouvelle tâche » dont la catégorie est en cours de création (saisie libre, bureau) */
  customCategoryDraft?: Partial<PlanningTask>;
  /** Valeur de l'option « ➕ Nouvelle catégorie… » */
  readonly newCategoryValue = '__nouvelle__';

  /** Choix dans la liste des catégories : « Autres » retire la catégorie, « Nouvelle catégorie » passe en saisie libre. */
  onCategorySelect(draft: Partial<PlanningTask>, value: string): void {
    if (value === this.newCategoryValue) {
      this.customCategoryDraft = draft;
      draft.category = '';
    } else {
      draft.category = value === OTHER_TASK_CATEGORY ? '' : value;
    }
  }

  /** Bouton « Liste » : abandonne la création d'une catégorie. */
  cancelCustomCategory(draft: Partial<PlanningTask>): void {
    this.customCategoryDraft = undefined;
    draft.category = '';
  }

  private categoryOptionsCache: string[] = [];
  private categoryOptionsDashboard?: DashboardResponse;
  readonly otherCategory = OTHER_TASK_CATEGORY;

  /** Tout est déplié : activités et catégories affichées (bouton « Tout replier »). */
  get allExpanded(): boolean {
    const groups = this.filteredEventGroups;
    return groups.length > 0
      && groups.every((g) => !this.isCollapsed(g.event.id) && g.categories.every((c) => this.isCategoryOpen(c)));
  }

  private collapseOnNextApply = false;

  /**
   * Replie toutes les activités et toutes les catégories à chaque arrivée sur Planning › Liste ou Chronologie (ordinateur
   * et smartphone). Deux exceptions, pour les liens qui visent des tâches : arrivée avec un filtre de tâches posé par un
   * lien de l'Accueil ou du suivi du bureau (en retard, non attribuées, statut…), où les activités trouvées restent
   * dépliées ; et activité demandée par {@link revealEvent}, seule dépliée.
   */
  collapseAllOnOpen(): void {
    const events = this.state.dashboard?.events;
    const collapsed = !(this.onlyLate || this.onlyUnassigned || this.onlyInactive || this.myTasks.onlyMine || this.filterStatuses.length > 0
      || this.filterResponsibles.length > 0 || !!this.searchQuery.trim());
    if (!events) {
      this.collapseOnNextApply = collapsed;
    } else {
      for (const e of events) {
        if (e.id !== undefined) {
          this.collapsedEvents[e.id] = collapsed;
        }
      }
    }
    this.openCategories.clear();
    this.applyReveal();
  }

  /** Activité à montrer dépliée à la prochaine ouverture du Planning (clic sur un événement de l'Accueil) */
  private revealId?: number;

  /**
   * Montre une activité dans le Planning en liste : filtres effacés, activité et catégories dépliées (les autres
   * repliées), puis défilement jusqu'à elle. À appeler juste avant d'ouvrir Planning › Liste.
   */
  revealEvent(event: AssociationEvent): void {
    this.clearQuickFilters();
    // Événement terminé : masqué par défaut, donc affiché (même règle que la puce « Terminés » : isEventDone)
    this.showDoneEvents = this.isEventDone(event);
    this.revealId = event.id;
    this.applyReveal();
    setTimeout(() => {
      this.revealId = undefined;
      document.querySelector(`.ev-card[data-event-id="${event.id}"]`)?.scrollIntoView({ block: 'start', behavior: scrollBehavior() });
    }, 350);
  }

  private applyReveal(): void {
    const id = this.revealId;
    if (id === undefined) {
      return;
    }
    for (const e of this.state.dashboard?.events ?? []) {
      if (e.id !== undefined) {
        this.collapsedEvents[e.id] = e.id !== id;
      }
    }
    for (const group of this.filteredEventGroups) {
      if (group.event.id === id) {
        group.categories.forEach((c) => this.openCategories.add(c.key));
      }
    }
  }

  /**
   * Planning limité aux tâches encore à faire d'une activité (lien « Voir » du suivi du bureau) : à appeler juste avant
   * d'ouvrir Planning › Liste.
   */
  showOpenTasksOf(event: AssociationEvent): void {
    this.clearQuickFilters();
    if (event.id !== undefined) {
      this.filterEventIds = [event.id];
      this.collapsedEvents[event.id] = false;
    }
    this.filterStatuses = this.statusFilterOptions.map((o) => o.value).filter((status) => !isTaskClosed({ status }));
  }

  /** Toutes les catégories d'une activité sont dépliées (bouton « Tout replier » de l'activité). */
  isEventExpanded(group: EventTaskGroup): boolean {
    return !this.isCollapsed(group.event.id) && group.categories.every((c) => this.isCategoryOpen(c));
  }

  /** Bouton « Tout déplier / Tout replier » d'une activité : l'activité et toutes ses catégories de tâches. */
  setEventExpanded(group: EventTaskGroup, expanded: boolean): void {
    if (group.event.id !== undefined && expanded) {
      this.collapsedEvents[group.event.id] = false;
    }
    for (const category of group.categories) {
      if (expanded) {
        this.openCategories.add(category.key);
      } else {
        this.openCategories.delete(category.key);
      }
    }
  }

  /** Bouton « Tout replier / Tout déplier » : activités et catégories de tâches. */
  setAllCollapsed(collapsed: boolean): void {
    for (const e of this.state.dashboard?.events ?? []) {
      if (e.id !== undefined) {
        this.collapsedEvents[e.id] = collapsed;
      }
    }
    for (const group of this.filteredEventGroups) {
      for (const category of group.categories) {
        if (collapsed) {
          this.openCategories.delete(category.key);
        } else {
          this.openCategories.add(category.key);
        }
      }
    }
  }

  // ===== Saisie du décalage (-9 à +9) et choix direct de la date au calendrier (fiche tâche / nouvelle tâche) =====

  /** Valeur affichée dans le champ de décalage à 1 chiffre (vide, avec « — », quand la tâche a une date fixe). */
  offsetInputValue(draft: Partial<PlanningTask>): string {
    return draft.fixedDate ? '' : String(clampTaskOffset(draft.offsetValue ?? 0));
  }

  /** Jour J de l'activité d'une tâche en cours de saisie. */
  private dateJOf(draft: Partial<PlanningTask>): string | undefined {
    return this.state.dashboard?.events.find((e) => e.id === draft.eventId)?.dateJ ?? undefined;
  }

  /**
   * Boutons − / + dans la fiche ou « Nouvelle tâche », bornés entre -9 et +9. Depuis une date fixe, on repart du
   * décalage le plus proche de cette date, dans le sens demandé (et non d'un ancien décalage, parfois à des mois de là).
   */
  stepDraftOffset(draft: Partial<PlanningTask>, delta: -1 | 1, inputEl?: HTMLInputElement): void {
    const fixed = draft.fixedDate;
    const dateJ = this.dateJOf(draft);
    if (fixed) {
      // Sans Jour J, la date fixe est la seule date de la tâche : elle reste
      if (!dateJ) {
        return;
      }
      const next = { offsetValue: draft.offsetValue, offsetUnit: draft.offsetUnit, fixedDate: null };
      applyPickedTaskDate(next, fixed, dateJ);
      const near = computeTaskDate(dateJ, next.offsetValue, next.offsetUnit);
      // Le décalage le plus proche est déjà du côté demandé : c'est le premier pas
      const alreadyThere = delta > 0 ? near > fixed : near < fixed;
      next.offsetValue = clampTaskOffset((next.offsetValue ?? 0) + (alreadyThere ? 0 : delta));
      const date = computeTaskDate(dateJ, next.offsetValue, next.offsetUnit);
      // Date fixe au-delà de ±9 mois : aucun décalage n'existe de ce côté, la date fixe reste (elle ne recule pas)
      if (delta > 0 ? date <= fixed : date >= fixed) {
        this.state.showToast(`Date au-delà de 9${NBSP}mois du Jour${NBSP}J : choisissez la date au calendrier`);
        return;
      }
      Object.assign(draft, next);
    } else {
      draft.offsetValue = clampTaskOffset((draft.offsetValue ?? 0) + delta);
    }
    if (inputEl) {
      inputEl.value = this.offsetInputValue(draft);
    }
  }

  /** Bloque au clavier toute saisie au-delà d'un chiffre (-9 à +9) et gère les flèches ↑ / ↓. */
  onDraftOffsetKeydown(e: KeyboardEvent, draft: Partial<PlanningTask>, inputEl: HTMLInputElement): void {
    if (e.ctrlKey || e.metaKey || e.altKey) {
      return;
    }
    if (e.key === 'ArrowUp') {
      e.preventDefault();
      this.stepDraftOffset(draft, 1, inputEl);
      return;
    }
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      this.stepDraftOffset(draft, -1, inputEl);
      return;
    }
    const navKeys = ['Backspace', 'Delete', 'Tab', 'Enter', 'Escape', 'ArrowLeft', 'ArrowRight', 'Home', 'End'];
    if (navKeys.includes(e.key)) {
      return;
    }
    const start = inputEl.selectionStart ?? 0;
    const end = inputEl.selectionEnd ?? 0;
    const before = inputEl.value.slice(0, start) + inputEl.value.slice(end);
    if (e.key === '-' || e.key === '+') {
      if (start !== 0 || /^[+-]/.test(before)) {
        e.preventDefault();
      }
      return;
    }
    if (/^\d$/.test(e.key)) {
      const digitsCount = before.replace(/\D/g, '').length;
      if (digitsCount >= 1) {
        e.preventDefault();
      }
      return;
    }
    e.preventDefault();
  }

  /** Saisie ou collage dans le champ de décalage : limité à un chiffre (-9 à +9). */
  onDraftOffsetInput(draft: Partial<PlanningTask>, inputEl: HTMLInputElement): void {
    const raw = inputEl.value.trim();
    draft.fixedDate = null;
    if (raw === '' || raw === '-' || raw === '+') {
      draft.offsetValue = 0;
      return;
    }
    const neg = raw.startsWith('-');
    const digits = raw.replace(/\D/g, '');
    if (!digits) {
      inputEl.value = neg ? '-' : '';
      draft.offsetValue = 0;
      return;
    }
    const clamped = clampTaskOffset((neg ? -1 : 1) * Number(digits));
    draft.offsetValue = clamped;
    inputEl.value = String(clamped);
  }

  /** Fin de saisie du décalage : normalise un éventuel « - » isolé en « 0 ». */
  onDraftOffsetBlur(draft: Partial<PlanningTask>, inputEl: HTMLInputElement): void {
    if (!draft.fixedDate) {
      draft.offsetValue = clampTaskOffset(draft.offsetValue ?? 0);
      inputEl.value = String(draft.offsetValue);
    } else {
      inputEl.value = '';
    }
  }

  /**
   * Changement d'unité (jours / semaines / mois) : revient au calcul par décalage. Depuis une date fixe, le décalage
   * retenu est celui qui, dans cette unité, reste au plus près de la date.
   */
  onDraftUnitChange(draft: Partial<PlanningTask>, unit: string): void {
    const fixed = draft.fixedDate;
    const dateJ = this.dateJOf(draft);
    draft.offsetUnit = unit;
    // Sans Jour J, la date fixe est la seule date de la tâche : elle reste
    if (fixed && !dateJ) {
      return;
    }
    draft.fixedDate = null;
    draft.offsetValue = fixed && dateJ ? nearestTaskOffset(dateJ, fixed, unit) : clampTaskOffset(draft.offsetValue ?? 0);
  }

  /** Date positionnée à l'ouverture du calendrier d'une tâche (date actuelle de la tâche, sinon Jour J ou aujourd'hui). */
  taskCalendarValue(draft: Partial<PlanningTask>): string {
    return this.state.computeTaskDate(draft)
      || this.state.dashboard?.events.find((e) => e.id === draft.eventId)?.dateJ
      || todayIso();
  }

  /** Tâche dont le calendrier de l'application est ouvert (fiche ou « Nouvelle tâche ») ; un seul à la fois. */
  taskCalendarDraft: Partial<PlanningTask> | null = null;

  /** 📅 : ouvre le calendrier sous le bouton, positionné sur la date de la tâche (`taskCalendarValue`) ; le referme s'il l'est. */
  openTaskCalendar(draft: Partial<PlanningTask>): void {
    this.taskCalendarDraft = this.taskCalendarDraft === draft ? null : draft;
  }

  closeTaskCalendar(): void {
    this.taskCalendarDraft = null;
  }

  /**
   * « Aujourd'hui » en bas du calendrier : comme la date du jour choisie au calendrier (décalage recalculé, sinon date
   * fixe). Le calendrier reste ouvert, sur ce jour.
   */
  setTaskToday(draft: Partial<PlanningTask>, offsetInputEl?: HTMLInputElement): void {
    this.onTaskCalendarPick(draft, todayIso(), offsetInputEl);
  }

  /**
   * Date choisie dans le calendrier : la tâche prend exactement cette date. Décalage (-9..+9, jours, semaines ou mois)
   * s'il tombe juste dessus, sinon date fixe.
   */
  onTaskCalendarPick(draft: Partial<PlanningTask>, pickedIso: string, offsetInputEl?: HTMLInputElement): void {
    if (!pickedIso) {
      return;
    }
    setExactTaskDate(draft, pickedIso, this.dateJOf(draft));
    if (offsetInputEl) {
      offsetInputEl.value = this.offsetInputValue(draft);
    }
  }

  readonly minOffset = MIN_TASK_OFFSET;
  readonly maxOffset = MAX_TASK_OFFSET;

  /** Modification directe dans le tableau : PUT /api/tasks/{id}, puis rechargement (date recalculée par le serveur). */
  onTaskChange(task: PlanningTask): void {
    if (!task.id) return;
    this.api.updateTask(task.id, task).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        this.state.loadDashboard();
        this.state.showToast('Tâche mise à jour');
      }
    });
  }

  /**
   * Responsable choisi dans un menu ou une liste (Planning › Liste, À venir) : le nom et l'identité de la personne du
   * membre choisi (`PersonChoice`) — le serveur enregistre le nom de ce membre ; jamais un nom à rapprocher.
   */
  setResponsible(task: PlanningTask, name: string, personId: number | null | undefined): void {
    if (!this.canEdit(task)) return;
    task.responsible = name;
    task.responsiblePersonId = personId ?? null;
    this.onTaskChange(task);
  }

  /** Change le statut d'une tâche (menu de statut, tableau, case à cocher de l'Accueil). */
  setStatus(task: PlanningTask, status: string): void {
    if (task.status === status || !this.canEdit(task)) return;
    task.status = status;
    this.onTaskChange(task);
  }

  /** Tâche modifiable : saison ouverte, droits, fiche non ouverte par quelqu'un d'autre. */
  canEdit(task: PlanningTask): boolean {
    return this.state.canEditSeason && !this.state.lockedBy('task', task.id);
  }

  /**
   * Chronologie : nouvelle date d'une tâche glissée. Décalage par rapport au Jour J quand il tombe juste sur la date
   * choisie, sinon date fixe.
   */
  setDate(task: PlanningTask, iso: string, confirmed = false): void {
    if (task.taskDate === iso || !this.canEdit(task)) return;
    // Tâche déjà passée : modification confirmée (évite de déplacer par mégarde une tâche d'un événement terminé) ;
    // `confirmed` : la confirmation a déjà été demandée par l'appelant (glissement dans la Chronologie)
    if (!confirmed && task.taskDate && task.taskDate < todayIso() && !window.confirm(
      `« ${task.description} » est une tâche passée (${formatDateFr(task.taskDate)}).\n\nLa déplacer au ${formatDateFr(iso)} ?`)) {
      return;
    }
    setExactTaskDate(task, iso, task.dateJ);
    task.taskDate = iso;
    this.onTaskChange(task);
  }

  /** Fenêtre « Nouvelle tâche » : POST /api/tasks. */
  submitNewTask(): void {
    if (this.newTaskSaving || !this.newTask.eventId || !this.newTask.description?.trim()) return;
    this.newTask.offsetValue = clampTaskOffset(this.newTask.offsetValue ?? 0);
    this.newTaskSaving = true;
    this.api.createTask(this.newTask).subscribe({
      error: (e: HttpErrorResponse) => {
        this.newTaskSaving = false;
        this.state.onWriteError(e);
      },
      next: () => {
        this.newTaskSaving = false;
        this.showAddTaskModal = false;
        this.customCategoryDraft = undefined;
        this.newTask.description = '';
        this.newTask.comment = '';
        this.newTask.fixedDate = null;
        this.state.loadDashboard();
        this.state.showToast('Tâche ajoutée au planning');
      }
    });
  }

  /** DELETE /api/tasks/{id} (confirmation demandée par l'appelant). */
  removeTask(task: PlanningTask): void {
    if (!task.id) return;
    this.api.deleteTask(task.id).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        this.state.loadDashboard();
        this.state.showToast('Tâche supprimée');
      }
    });
  }

  // ===== Onglet « À venir » =====

  /** Cache de upcomingTasks (même principe que groupsCache) */
  private upcomingCache: PlanningTask[] = [];
  private upcomingCacheKey = '';
  private upcomingCacheDashboard?: DashboardResponse;

  /** Onglet « À venir » : tâches encore à faire, ni faites ni annulées (en retard comprises, affichées en rouge), par date croissante. */
  get upcomingTasks(): PlanningTask[] {
    if (!this.state.dashboard) return [];
    const key = this.filterKey + '|' + todayIso();
    if (this.upcomingCacheDashboard === this.state.dashboard && this.upcomingCacheKey === key) {
      return this.upcomingCache;
    }
    const events = new Map(this.state.dashboard.events.map((e) => [e.id, e]));
    this.upcomingCache = this.state.dashboard.tasks
      .filter((t) => {
        const ev = events.get(t.eventId);
        return !!ev && !!t.taskDate && !isTaskClosed(t)
          && (this.filterEventIds.length === 0 || this.filterEventIds.includes(t.eventId))
          && this.matchesTaskFilters(t, ev, this.upcomingFilterStatuses);
      })
      .sort((a, b) => (a.taskDate ?? '').localeCompare(b.taskDate ?? '')
        || (events.get(a.eventId)?.dateJ ?? '').localeCompare(events.get(b.eventId)?.dateJ ?? '')
        || a.description.localeCompare(b.description, 'fr'));
    this.upcomingCacheDashboard = this.state.dashboard;
    this.upcomingCacheKey = key;
    return this.upcomingCache;
  }
}
