import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { AppearanceService } from './appearance.service';
import { EventTaskGroup, TasksService } from './tasks.service';
import { EventsService } from './events.service';
import { AdminAccountsService } from './admin-accounts.service';
import { MembersService } from './members.service';
import { TodosService } from './todos.service';
import { AdherentsService } from './adherents.service';
import { ChangeHistoryService } from './change-history.service';
import { MyTasksService } from './my-tasks.service';
import { NavService } from './nav.service';
import {
  AdminAccount,
  AssociationEvent,
  ChangeEntry,
  ItemComment,
  LockType,
  MemberRow,
  PlanningTask,
  TodoItem
} from '../models/planning.models';
import { todayIso } from '../utils/dates';
import { TASK_TODO } from '../utils/task-status';

/**
 * Fiche détaillée ouverte (clic sur une ligne, ou toucher une ligne sur smartphone) : `draft` est une copie
 * modifiable de l'élément ; membres et modifications de l'historique sont relus par leur identifiant.
 */
export type DetailPanel =
  | { kind: 'task'; draft: PlanningTask }
  | { kind: 'event'; draft: AssociationEvent }
  | { kind: 'admin'; draft: AdminAccount }
  | { kind: 'todo'; draft: TodoItem }
  | { kind: 'member'; memberId: number }
  | { kind: 'change'; changeId: number };

/**
 * Fiche détaillée (injecté sous le nom `detail`) : la fenêtre ouverte depuis une ligne d'un onglet (tâche, événement,
 * entrée administrative, « À faire », membre, modification de l'historique), affichée par DetailDialogComponent.
 *  - une fiche travaille sur une copie (« draft ») de la ligne : rien n'est enregistré avant « Enregistrer »
 *    (PUT /api/tasks|events|admin-accounts|todos/{id}, POST /api/todos pour un nouvel élément) ;
 *  - si la personne peut modifier la ligne, un verrou d'édition est posé (PUT /api/locks/{type}/{id}), renouvelé toutes
 *    les 30 s et libéré à la fermeture (DELETE) ; ligne déjà en cours d'édition : consultation seule ;
 *  - flèches ‹ › et glissement gauche / droite : élément précédent / suivant de la liste affichée à l'écran
 *    (detailSiblings, d'où les dépendances vers les services des onglets) ;
 *  - fiche ouverte depuis « Mes tâches » : retour à la liste à sa fermeture (myTasksReturn).
 */
@Injectable({ providedIn: 'root' })
export class DetailService {
  constructor(
    private api: PlanningApiService,
    private state: AppStateService,
    private appearance: AppearanceService,
    private tasks: TasksService,
    private events: EventsService,
    private admin: AdminAccountsService,
    private members: MembersService,
    private todos: TodosService,
    private adherents: AdherentsService,
    private changeHistory: ChangeHistoryService,
    private myTasks: MyTasksService,
    private nav: NavService
  ) {
    // Après le chargement d'une saison : tâche demandée depuis « Mes tâches » (openMyTask)
    state.dashboardLoaded.subscribe(() => this.openPendingMyTask());
  }

  // ===== Fiche ouverte et verrou d'édition =====

  /** Fiche détaillée ouverte (clic sur une ligne, ou toucher une ligne sur smartphone) */
  panel?: DetailPanel;
  /** Fiche Administratif : mot de passe affiché en clair */
  detailPasswordVisible = false;
  /** Fiche ouverte en consultation seule : nom de la personne qui édite la ligne */
  detailLockedBy = '';
  /** Verrou posé pour la fiche ouverte (libéré à sa fermeture) */
  private detailLock?: { type: LockType; id: number };
  /** Renouvellement périodique du verrou de la fiche ouverte */
  private detailLockTimer?: ReturnType<typeof setInterval>;
  /** Enregistrement ou duplication en cours : boutons du bas de la fiche désactivés (pas de double envoi) */
  saving = false;
  /** Numéro de la fiche ouverte : les réponses arrivées après sa fermeture ou son remplacement sont ignorées */
  private detailSeq = 0;
  /** Fiche ouverte depuis « Mes tâches » : retour à la liste à sa fermeture */
  private myTasksReturn = false;
  /** Fiche demandée depuis la fenêtre « Mes tâches » (et non depuis l'Accueil ou la cloche) */
  private pendingMyTaskReturn = false;
  /** Tâche de « Mes tâches » à ouvrir dès que la saison en cours est chargée */
  private pendingMyTaskId?: number;

  // ===== Ouverture et fermeture =====

  /**
   * Clic sur une ligne de tableau : ouvre la fiche, sauf sur un champ, un bouton ou un lien
   * (la modification directe dans le tableau reste possible).
   */
  onRowClick(e: MouseEvent, kind: 'task' | 'event' | 'admin' | 'change', item: unknown): void {
    if ((e.target as HTMLElement | null)?.closest('input, select, textarea, button, a, label')) {
      return;
    }
    switch (kind) {
      case 'task': this.openTaskDetail(item as PlanningTask); break;
      case 'event': this.openEventDetail(item as AssociationEvent); break;
      case 'admin': this.openAdminDetail(item as AdminAccount); break;
      case 'change': this.openChangeDetail(item as ChangeEntry); break;
    }
  }

  /** Fiche d'une tâche (modifiable si la saison l'est). */
  openTaskDetail(task: PlanningTask): void {
    this.openLockedDetail('task', task.id, this.state.canEditSeason, () => {
      const t = this.state.dashboard?.tasks.find((x) => x.id === task.id);
      return t ? { kind: 'task', draft: { ...t } } : undefined;
    });
  }

  /** Fiche d'une activité (modifiable par le bureau). */
  openEventDetail(ev: AssociationEvent): void {
    this.openLockedDetail('event', ev.id, this.state.canEditSeasonBureau, () => {
      const e = this.state.dashboard?.events.find((x) => x.id === ev.id);
      return e ? { kind: 'event', draft: { ...e } } : undefined;
    });
  }

  /**
   * Jour J d'une activité (date de l'activité dans Planning › Liste, ligne « ★ Jour J » d'« À venir ») : fiche de sa
   * tâche « Jour J », sinon celle de l'activité.
   */
  openDayJ(group: Pick<EventTaskGroup, 'event' | 'dayJ'>): void {
    if (group.dayJ[0]) {
      this.openTaskDetail(group.dayJ[0]);
    } else {
      this.openEventDetail(group.event);
    }
  }

  /** Fiche d'une entrée Administratif ; administrateurs : propriétaires possibles chargés une seule fois. */
  openAdminDetail(a: AdminAccount): void {
    this.detailPasswordVisible = false;
    if (this.state.isAdmin && this.admin.ownerOptions.length === 0) {
      this.api.getAdminOwners().subscribe({ next: (o) => (this.admin.ownerOptions = o), error: (e) => console.error(e) });
    }
    // Propriétaire, bureau et administrateurs (droit calculé par le serveur)
    this.openLockedDetail('admin', a.id, !!a.editable, () => {
      const x = this.state.dashboard?.adminAccounts.find((y) => y.id === a.id);
      return x ? { kind: 'admin', draft: { ...x } } : undefined;
    });
  }

  /** Fiche d'un membre (présences et nom) ; membre désactivé : en consultation, sans verrou d'édition. */
  openMemberDetail(m: MemberRow): void {
    this.memberNameDraft = m.name;
    if (m.id !== undefined) {
      const memberId = m.id;
      this.openLockedDetail('member', memberId, this.state.canEditSeason && !m.inactive, () => ({ kind: 'member', memberId }));
    }
  }

  /** Détail d'une modification de l'historique (consultation, sans verrou). */
  openChangeDetail(c: ChangeEntry): void {
    this.closeDetail();
    this.panel = { kind: 'change', changeId: c.id };
  }

  /** Fiche d'un élément « À faire » (avec verrou d'édition). */
  openTodoDetail(t: TodoItem): void {
    this.openLockedDetail('todo', t.id, this.state.canEditTodos, () => {
      const x = this.todos.items.find((y) => y.id === t.id);
      return x ? { kind: 'todo', draft: { ...x } } : undefined;
    });
  }

  /** « Ajouter » : fiche vide, créée au premier enregistrement. */
  openNewTodo(): void {
    this.closeDetail();
    this.panel = {
      kind: 'todo',
      draft: { title: '', todoDate: todayIso(), dueDate: null, eventId: null, responsible: 'À définir', responsiblePersonId: null,
        status: TASK_TODO, done: false, comment: '' }
    };
  }

  /**
   * Ouvre la fiche puis, si la personne peut modifier la ligne, pose un verrou d'édition :
   * - verrou obtenu : données relues (dernière version) et verrou renouvelé tant que la fiche reste ouverte ;
   * - ligne déjà en cours d'édition : fiche en consultation seule avec le nom de la personne qui édite.
   */
  private openLockedDetail(type: LockType, id: number | undefined, canEdit: boolean, build: () => DetailPanel | undefined): void {
    this.closeDetail();
    const panel = build();
    if (!panel) {
      return;
    }
    this.panel = panel;
    const seq = ++this.detailSeq;
    if (!canEdit || id === undefined) {
      return;
    }
    const other = this.state.lockedBy(type, id);
    if (other) {
      this.detailLockedBy = other;
      return;
    }
    this.api.acquireLock(type, id).subscribe({
      next: () => {
        if (seq !== this.detailSeq) {
          // Fiche déjà fermée ou remplacée entre-temps
          this.api.releaseLock(type, id).subscribe({ error: () => undefined });
          return;
        }
        this.detailLock = { type, id };
        this.detailLockTimer = setInterval(() => this.api.acquireLock(type, id).subscribe({
          error: (e: HttpErrorResponse) => {
            if (e.status !== 409) {
              return;
            }
            if (e.error?.lockedBy) {
              this.detailLockedBy = e.error.lockedBy;
            } else if (seq === this.detailSeq) {
              // 409 sans « lockedBy » : saison terminée entre-temps, personne n'édite la ligne
              clearInterval(this.detailLockTimer);
              this.detailLockTimer = undefined;
              this.state.onWriteError(e);
            }
          }
        }), AppStateService.LOCK_RENEW_MS);
        // Relecture des données : la fiche affiche la dernière version enregistrée
        const untouched = JSON.stringify(this.panel);
        this.api.getDashboard(this.state.selectedSeasonId).subscribe({
          next: (data) => {
            this.state.applyDashboard(data);
            if (seq === this.detailSeq && JSON.stringify(this.panel) === untouched) {
              this.panel = build() ?? this.panel;
            }
          },
          error: (e) => console.error(e)
        });
      },
      error: (e: HttpErrorResponse) => {
        if (seq !== this.detailSeq) {
          return;
        }
        if (e.status === 409 && e.error?.lockedBy) {
          this.detailLockedBy = e.error.lockedBy;
          this.state.otherLocks = { ...this.state.otherLocks, [`${type}:${id}`]: this.detailLockedBy };
        } else if (e.status === 409) {
          // 409 sans « lockedBy » : saison terminée (message du serveur) ; la relecture passe la fiche en consultation seule
          this.state.onWriteError(e);
        } else {
          console.error(e);
        }
      }
    });
  }

  /**
   * Ferme la fiche : libère le verrou, arrête son renouvellement et revient à « Mes tâches » si la fiche
   * en venait.
   */
  closeDetail(): void {
    this.detailSeq++;
    if (this.detailLockTimer) {
      clearInterval(this.detailLockTimer);
      this.detailLockTimer = undefined;
    }
    const lock = this.detailLock;
    this.detailLock = undefined;
    if (lock) {
      this.api.releaseLock(lock.type, lock.id).subscribe({ error: () => undefined });
    }
    this.panel = undefined;
    this.detailLockedBy = '';
    if (this.myTasksReturn) {
      this.myTasksReturn = false;
      this.myTasks.returnToMyTasks();
    }
  }

  /**
   * Fermeture de la page : libère le verrou avec fetch « keepalive » (une requête HttpClient serait
   * interrompue) ; le jeton CSRF est donc ajouté à la main.
   */
  releaseDetailLockOnExit(): void {
    const lock = this.detailLock;
    if (!lock) {
      return;
    }
    const token = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.substring('XSRF-TOKEN='.length);
    fetch(`/api/locks/${lock.type}/${lock.id}`, {
      method: 'DELETE',
      keepalive: true,
      credentials: 'same-origin',
      headers: token ? { 'X-XSRF-TOKEN': decodeURIComponent(token) } : {}
    }).catch(() => undefined);
  }

  // ===== Élément précédent / suivant (flèches ‹ › et glissement gauche / droite) =====

  /**
   * Éléments parcourus par les flèches de la fiche, dans l'ordre affiché à l'écran : tâches du Planning (filtres
   * appliqués), d'« À venir » ou de « Mes tâches » selon l'endroit d'où la fiche a été ouverte ; événements ; entrées
   * Administratif ; « À faire » ; membres ; modifications de l'historique (filtres appliqués).
   */
  private get detailSiblings(): { id?: number }[] {
    switch (this.panel?.kind) {
      case 'task':
        if (this.myTasksReturn) {
          return this.myTasks.data?.tasks ?? [];
        }
        if (this.state.activeTab === 'upcoming') return this.nav.boardView ? this.tasks.boardTasks : this.tasks.upcomingTasks;
        return this.tasks.filteredEventGroups.flatMap((g) => g.tasks);
      case 'event': return this.state.activeTab === 'events' ? this.events.visibleEvents : this.state.dashboard?.events ?? [];
      case 'admin': return this.admin.sortedAdminAccounts;
      case 'todo': return this.todos.visibleTodos;
      case 'member': return [...this.state.regularMembers, ...this.state.volunteerMembers, ...this.state.inactiveMembers];
      case 'change': return this.changeHistory.filteredChanges;
      default: return [];
    }
  }

  /** Identifiant de l'élément affiché dans la fiche */
  private get detailId(): number | undefined {
    const d = this.panel;
    if (!d) {
      return undefined;
    }
    return d.kind === 'member' ? d.memberId : d.kind === 'change' ? d.changeId : d.draft.id;
  }

  /** Position (0…) de l'élément affiché dans la liste parcourue, -1 s'il n'y figure pas (ex. filtre modifié) */
  get detailIndex(): number {
    const id = this.detailId;
    return id === undefined ? -1 : this.detailSiblings.findIndex((x) => x.id === id);
  }

  get detailCount(): number {
    return this.detailSiblings.length;
  }

  /** Modifications non enregistrées dans la fiche (comparaison avec l'élément tel qu'il est enregistré) */
  private get detailDirty(): boolean {
    const d = this.panel;
    if (!d || d.kind === 'member' || d.kind === 'change') {
      return false;
    }
    const saved = d.kind === 'task' ? this.state.dashboard?.tasks.find((x) => x.id === d.draft.id)
      : d.kind === 'event' ? this.state.dashboard?.events.find((x) => x.id === d.draft.id)
      : d.kind === 'admin' ? this.state.dashboard?.adminAccounts.find((x) => x.id === d.draft.id)
      : this.todos.items.find((x) => x.id === d.draft.id);
    return !!saved && JSON.stringify({ ...saved }) !== JSON.stringify(d.draft);
  }

  /** Flèches ‹ › : ouvre la fiche de l'élément précédent (-1) ou suivant (+1), après confirmation si la fiche a été modifiée. */
  openSiblingDetail(delta: -1 | 1): void {
    const d = this.panel;
    // Nouvelle fiche ou fiche absente de la liste filtrée : pas de voisin (le glissement ne doit pas perdre la saisie)
    if (this.detailIndex < 0) {
      return;
    }
    const target = this.detailSiblings[this.detailIndex + delta];
    if (!d || !target || (this.detailDirty && !window.confirm('Abandonner les modifications non enregistrées de cette fiche ?'))) {
      return;
    }
    // Ouvrir une fiche ferme la précédente : le retour à « Mes tâches » n'a lieu qu'à la fermeture de la dernière
    const backToMyTasks = this.myTasksReturn;
    this.myTasksReturn = false;
    switch (d.kind) {
      case 'task': this.openTaskDetail(target as PlanningTask); break;
      case 'event': this.openEventDetail(target as AssociationEvent); break;
      case 'admin': this.openAdminDetail(target as AdminAccount); break;
      case 'todo': this.openTodoDetail(target as TodoItem); break;
      case 'member': this.openMemberDetail(target as MemberRow); break;
      case 'change': this.openChangeDetail(target as ChangeEntry); break;
    }
    this.myTasksReturn = backToMyTasks;
  }

  private detailSwipeStart?: { x: number; y: number; time: number };

  /**
   * Début d'un glissement sur une fiche. Il fonctionne partout, y compris sur les zones de texte et les listes : un
   * glissement ne place pas le curseur (il faut toucher le champ pour le modifier). Seule exception : le champ en cours
   * de saisie (celui qui a le curseur), où le doigt sert à déplacer le curseur ou sélectionner du texte.
   */
  onDetailSwipeStart(e: TouchEvent): void {
    const target = e.target as HTMLElement | null;
    const field = target?.closest('input, textarea, select, [contenteditable="true"]');
    const editing = !!field && field === document.activeElement;
    this.detailSwipeStart = this.appearance.detailSwipe && e.touches.length === 1 && !editing
      ? { x: e.touches[0].clientX, y: e.touches[0].clientY, time: Date.now() }
      : undefined;
  }

  /**
   * Fin du glissement sur une fiche : vers la gauche → élément suivant, vers la droite → précédent (comme on tourne
   * une page). Geste net et surtout horizontal, en moins de 0,8 s. {@code adherent} : fiche de l'onglet Adhérents.
   */
  onDetailSwipeEnd(e: TouchEvent, adherent = false): void {
    const start = this.detailSwipeStart;
    this.detailSwipeStart = undefined;
    if (!start || e.changedTouches.length === 0) {
      return;
    }
    const dx = e.changedTouches[0].clientX - start.x;
    const dy = e.changedTouches[0].clientY - start.y;
    if (Math.abs(dx) < 70 || Math.abs(dx) < 2 * Math.abs(dy) || Date.now() - start.time > 800) {
      return;
    }
    const delta = dx < 0 ? 1 : -1;
    if (adherent) {
      this.adherents.openSiblingAdherent(delta);
    } else {
      this.openSiblingDetail(delta);
    }
  }

  // ===== Contenu et droits de la fiche =====

  /** Membre affiché dans la fiche : relu dans les données à jour (les présences sont enregistrées immédiatement). */
  get detailMember(): MemberRow | undefined {
    const d = this.panel;
    return d?.kind === 'member' ? this.state.dashboard?.memberMatrix.rows.find((r) => r.id === d.memberId) : undefined;
  }

  /** Modification affichée dans la fiche. */
  get detailChange(): ChangeEntry | undefined {
    const d = this.panel;
    return d?.kind === 'change' ? this.changeHistory.changes.find((c) => c.id === d.changeId) : undefined;
  }

  /** Modification autorisée pour la fiche ouverte (mêmes règles que dans les tableaux, ligne non verrouillée). */
  get detailEditable(): boolean {
    if (this.detailLockedBy) {
      return false;
    }
    switch (this.panel?.kind) {
      case 'task': return this.state.canEditSeason;
      case 'event': return this.state.canEditSeasonBureau;
      // Propriétaire, bureau et administrateurs (droit calculé par le serveur)
      case 'admin': return !!this.panel.draft.editable && !this.state.readOnlyView && !this.state.readOnlyBlocked;
      case 'todo': return this.state.canEditTodos;
      default: return false;
    }
  }

  /** Présences modifiables dans la fiche d'un membre ; celles d'un membre désactivé ne se modifient plus. */
  get detailAttendanceEditable(): boolean {
    return this.state.canEditSeason && !this.detailLockedBy && !this.detailMember?.inactive;
  }

  /** Bouton « Supprimer » de la fiche : selon le type de ligne et les droits. */
  get detailCanDelete(): boolean {
    if (this.detailLockedBy) {
      return false;
    }
    switch (this.panel?.kind) {
      case 'task': return this.state.canEditSeason;
      case 'event': return this.state.canEditSeasonBureau;
      // Seul un participant supplémentaire se retire d'ici ; un membre : administrateurs (Administration › Comptes)
      case 'member': return this.state.canEditSeasonBureau && this.detailMember?.category !== 'MEMBRE';
      // Suppression réservée au bureau et aux administrateurs (pas au propriétaire)
      case 'admin': return this.state.isBureau && !this.state.readOnlyView && !this.state.readOnlyBlocked;
      case 'todo': return this.state.isBureau && this.state.canEditTodos && !!this.panel.draft.id;
      default: return false;
    }
  }

  // ===== Actions de la fiche : enregistrer, supprimer, dupliquer… =====

  /** Tâche déjà passée dont la date (décalage, unité ou date fixe) est modifiée dans la fiche : confirmation demandée. */
  private confirmPastTaskDate(draft: PlanningTask): boolean {
    const saved = this.state.dashboard?.tasks.find((t) => t.id === draft.id);
    if (!saved?.taskDate || saved.taskDate >= todayIso()) {
      return true;
    }
    const changed = saved.offsetValue !== draft.offsetValue || saved.offsetUnit !== draft.offsetUnit
      || (saved.fixedDate ?? null) !== (draft.fixedDate ?? null);
    return !changed || window.confirm(`« ${draft.description} » est une tâche passée (${saved.taskDate.split('-').reverse().join('/')}).\n\nModifier sa date ?`);
  }

  /** « Enregistrer » dans la fiche : PUT (ou POST pour un nouvel élément « À faire »), puis fermeture et rechargement. */
  saveDetail(): void {
    const d = this.panel;
    if (!d || !this.detailEditable || this.saving) {
      return;
    }
    const done = (message: string) => ({
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
      },
      next: () => {
        this.saving = false;
        this.closeDetail();
        this.state.loadDashboard();
        this.state.showToast(message);
      }
    });
    // `saving` n'est posé qu'au moment de l'envoi : une sortie anticipée (champ vide, confirmation refusée) ne le bloque pas
    switch (d.kind) {
      case 'task':
        if (!d.draft.id || !d.draft.description?.trim()) return;
        if (!this.confirmPastTaskDate(d.draft)) return;
        this.saving = true;
        this.api.updateTask(d.draft.id, d.draft).subscribe(done('Tâche mise à jour'));
        break;
      case 'event':
        if (!d.draft.id || !d.draft.name?.trim()) return;
        this.saving = true;
        this.api.updateEvent(d.draft.id, d.draft).subscribe(done(`Événement « ${d.draft.name} » recalculé`));
        break;
      case 'admin':
        if (!d.draft.id || !d.draft.name?.trim()) return;
        this.saving = true;
        this.api.updateAdminAccount(d.draft.id, d.draft).subscribe(done('Entrée enregistrée'));
        break;
      case 'todo': {
        if (!d.draft.title?.trim()) {
          this.state.showToast('Indiquez ce qu\'il y a à faire');
          return;
        }
        const saved = {
          error: (e: HttpErrorResponse) => {
            this.saving = false;
            this.todos.onTodoError(e);
          },
          next: () => {
            this.saving = false;
            this.closeDetail();
            this.todos.loadTodos();
            this.state.showToast(d.draft.id ? 'Enregistré' : 'Ajouté à la liste « À faire »');
          }
        };
        this.saving = true;
        const item = this.todos.withStatus(d.draft, d.draft.status);
        if (item.id) {
          this.api.updateTodo(item.id, item).subscribe(saved);
        } else {
          this.api.createTodo(item).subscribe(saved);
        }
        break;
      }
    }
  }

  /** « Supprimer » dans la fiche, après confirmation. */
  deleteDetail(): void {
    const d = this.panel;
    if (!d) {
      return;
    }
    const name = d.kind === 'task' ? d.draft.description
      : d.kind === 'todo' ? d.draft.title
      : d.kind === 'event' || d.kind === 'admin' ? d.draft.name
      : d.kind === 'member' ? this.detailMember?.name : '';
    if (!window.confirm(`Supprimer « ${name} » ?`)) {
      return;
    }
    switch (d.kind) {
      case 'task': this.tasks.removeTask(d.draft); break;
      case 'event': this.events.removeEvent(d.draft); break;
      case 'admin': this.admin.removeAdmin(d.draft); break;
      case 'todo': this.todos.removeTodo(d.draft); break;
      case 'member': if (this.detailMember) this.members.removeMember(this.detailMember); break;
      default: return;
    }
    this.closeDetail();
  }

  /**
   * Duplique la tâche ouverte dans la même activité, avec les valeurs affichées dans la fiche
   * (la tâche d'origine n'est modifiée que par « Enregistrer »), puis ouvre la fiche de la copie.
   */
  duplicateTask(): void {
    const d = this.panel;
    if (d?.kind !== 'task' || !this.state.canEditSeason || this.saving) {
      return;
    }
    const source = d.draft;
    const copy: Partial<PlanningTask> = {
      eventId: source.eventId,
      description: `${(source.description ?? '').trim()} (copie)`,
      offsetValue: source.offsetValue,
      offsetUnit: source.offsetUnit,
      fixedDate: source.fixedDate ?? null,
      status: source.status,
      // Le responsable est recopié avec l'identité de sa personne
      responsible: source.responsible,
      responsiblePersonId: source.responsiblePersonId ?? null,
      dayJTask: source.dayJTask,
      category: source.category ?? ''
    };
    this.saving = true;
    this.api.createTask(copy).subscribe({
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
      },
      next: (created) => {
        this.saving = false;
        // Ouverte depuis « Mes tâches » : le retour à la liste se fera à la fermeture de la copie
        const backToMyTasks = this.myTasksReturn;
        this.myTasksReturn = false;
        this.closeDetail();
        this.state.showToast('Tâche dupliquée');
        this.api.getDashboard(this.state.selectedSeasonId).subscribe({
          next: (data) => {
            this.state.applyDashboard(data);
            this.openTaskDetail(created);
            this.myTasksReturn = backToMyTasks;
          },
          error: (e) => console.error(e)
        });
      }
    });
  }

  /** Copie de l'événement et de toutes ses tâches, puis ouverture de sa fiche. */
  duplicateEvent(): void {
    const d = this.panel;
    if (d?.kind !== 'event' || !d.draft.id || this.saving) {
      return;
    }
    this.saving = true;
    this.api.duplicateEvent(d.draft.id).subscribe({
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.state.onWriteError(e);
      },
      next: (created) => {
        this.saving = false;
        this.closeDetail();
        this.state.showToast(`Événement « ${created.name} » créé avec ses tâches`);
        this.api.getDashboard(this.state.selectedSeasonId).subscribe({
          next: (data) => {
            this.state.applyDashboard(data);
            this.openEventDetail(created);
          },
          error: (e) => console.error(e)
        });
      }
    });
  }

  /** Copie de l'élément « À faire » (valeurs affichées, non fait, sans les commentaires), puis ouverture de sa fiche. */
  duplicateTodo(): void {
    const d = this.panel;
    if (d?.kind !== 'todo' || !d.draft.id || !this.state.canEditTodos || this.saving) {
      return;
    }
    const s = d.draft;
    this.saving = true;
    this.api.createTodo({ title: `${s.title.trim()} (copie)`, todoDate: todayIso(), dueDate: s.dueDate ?? null,
      eventId: s.eventId ?? null, responsible: s.responsible ?? null, responsiblePersonId: s.responsiblePersonId ?? null,
      status: TASK_TODO, done: false }).subscribe({
      error: (e: HttpErrorResponse) => {
        this.saving = false;
        this.todos.onTodoError(e);
      },
      next: (created) => {
        this.saving = false;
        this.closeDetail();
        this.state.showToast('Élément dupliqué');
        this.api.getTodos().subscribe({
          next: (items) => {
            this.todos.items = items;
            this.openTodoDetail(created);
          }
        });
      }
    });
  }

  /** Administrateurs : change le propriétaire de l'entrée ouverte (appliqué immédiatement). */
  changeOwner(username: string): void {
    const d = this.panel;
    if (d?.kind !== 'admin' || !d.draft.id || !this.state.isAdmin) {
      return;
    }
    const option = this.admin.ownerOptions.find((o) => o.username === username);
    this.api.changeAdminOwner(d.draft.id, { username, displayName: option?.displayName ?? '' }).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: (updated) => {
        d.draft.ownerUsername = updated.ownerUsername;
        d.draft.ownerName = updated.ownerName;
        this.state.loadDashboard();
        this.state.showToast(updated.ownerName ? `Propriétaire : ${updated.ownerName}` : 'Entrée sans propriétaire (bureau uniquement)');
      }
    });
  }

  /** Fiche d'un membre : nom modifiable (bureau) */
  memberNameDraft = '';

  /** Fiche d'un membre (bureau) : PUT /api/members/{id} avec le nouveau nom. */
  renameMember(m: MemberRow): void {
    const name = this.memberNameDraft.trim();
    if (!m.id || !name || name === m.name) {
      return;
    }
    this.api.updateMember(m.id, { name, category: m.category }).subscribe({
      error: (e: HttpErrorResponse) => this.state.onWriteError(e),
      next: () => {
        this.state.showToast(`« ${m.name} » renommé en « ${name} »`);
        this.state.loadDashboard();
      }
    });
  }

  // ===== Commentaires (CommentsComponent) =====

  /** Commentaires enregistrés dans la fiche : reportés sur la ligne du tableau (triangle rouge, infobulle). */
  onDetailComments(list: ItemComment[]): void {
    const d = this.panel;
    if (!d) {
      return;
    }
    switch (d.kind) {
      case 'task': {
        d.draft.comments = list;
        const t = this.state.dashboard?.tasks.find((x) => x.id === d.draft.id);
        if (t) t.comments = list;
        break;
      }
      case 'todo': {
        d.draft.comments = list;
        const t = this.todos.items.find((x) => x.id === d.draft.id);
        if (t) t.comments = list;
        break;
      }
      case 'admin': {
        d.draft.comments = list;
        const a = this.state.dashboard?.adminAccounts.find((x) => x.id === d.draft.id);
        if (a) a.comments = list;
        break;
      }
    }
  }

  /** Erreur renvoyée par CommentsComponent : message du serveur, sinon message adapté (403, 409). */
  onCommentError(e: HttpErrorResponse): void {
    this.state.showToast(this.state.serverMessage(e)
      || (e.status === 403 ? 'Action non autorisée pour ce commentaire'
      : e.status === 409 && e.error?.lockedBy ? 'Élément en cours de modification par une autre personne'
      : "Erreur lors de l'enregistrement du commentaire"));
  }

  // ===== « Mes tâches » : fiche ouverte depuis la fenêtre, puis retour à la liste =====

  /**
   * Ouvre la fiche de la tâche (en basculant si besoin sur la saison en cours) ; à sa fermeture
   * (enregistrement ou annulation), retour à la liste « Mes tâches ».
   */
  openMyTask(task: PlanningTask, returnToList = false): void {
    this.myTasks.showMyTasks = false;
    this.pendingMyTaskReturn = returnToList;
    const inDashboard = this.state.dashboard?.tasks.find((t) => t.id === task.id);
    if (inDashboard) {
      this.openTaskDetail(inDashboard);
      this.myTasksReturn = returnToList;
      return;
    }
    const current = this.state.seasons.find((s) => s.current);
    if (current && current.id !== this.state.dashboard?.season?.id) {
      this.pendingMyTaskId = task.id;
      this.state.selectSeason(current);
    } else if (returnToList) {
      this.myTasks.returnToMyTasks();
    }
  }

  /** Après le chargement d'une saison : ouvre la tâche demandée depuis « Mes tâches », s'il y en a une. */
  private openPendingMyTask(): void {
    const id = this.pendingMyTaskId;
    this.pendingMyTaskId = undefined;
    const task = id === undefined ? undefined : this.state.dashboard?.tasks.find((t) => t.id === id);
    if (task) {
      this.openTaskDetail(task);
      this.myTasksReturn = this.pendingMyTaskReturn;
    } else if (id !== undefined && this.pendingMyTaskReturn) {
      this.myTasks.returnToMyTasks();
    }
  }
}
