import { AfterViewChecked, Component, HostListener, NgZone, OnInit, ViewEncapsulation, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { Subscription } from 'rxjs';
import { injectChat, injectGym, injectNotes, injectPhotos, injectStocks } from '../modules';
import { PlanningApiService } from './services/planning-api.service';
import { AppStateService, TabId } from './services/app-state.service';
import { AppearanceService } from './services/appearance.service';
import { NavService, PageId, SubDef } from './services/nav.service';
import { NotificationsService, AppNotification } from './services/notifications.service';
import { TasksService } from './services/tasks.service';
import { EventsService } from './services/events.service';
import { AdminAccountsService } from './services/admin-accounts.service';
import { MembersService } from './services/members.service';
import { TodosService } from './services/todos.service';
import { AdherentsService } from './services/adherents.service';
import { CrService } from './services/cr.service';
import { PollsService } from './services/polls.service';
import { AndroidNotificationsService } from './services/android-notifications.service';
import { ChangeHistoryService } from './services/change-history.service';
import { MessagesService } from './services/messages.service';
import { MyTasksService } from './services/my-tasks.service';
import { DetailService } from './services/detail.service';
import { DeepLinkService } from './services/deep-link.service';
import { FavoritesService } from './services/favorites.service';
import { UndoService } from './services/undo.service';
import { AvatarsService } from './services/avatars.service';
import { IconComponent } from './components/icon.component';
import { SwipeDownDirective } from './components/swipe-down.directive';
import { PullRefreshComponent } from './shell/pull-refresh.component';
import { failedReads, pendingReads, readsIdle, screenRefresh } from './utils/screen-refresh';
import { SettingsMenuComponent } from './shell/settings-menu.component';
import { CommandPaletteComponent } from './shell/command-palette.component';
import { HomePageComponent } from './pages/home-page.component';
import { DocsPageComponent } from './pages/docs-page.component';
import { MessagesPageComponent } from './pages/messages-page.component';
import { ModulePageComponent } from './shell/module-page.component';
import { MembersAdminComponent } from './shell/members-admin.component';
import { PollEditDialogComponent } from './dialogs/poll-edit-dialog.component';
import { AttachmentViewerDialogComponent } from './dialogs/attachment-viewer-dialog.component';
import { TaskAttachmentsService } from './services/task-attachments.service';
import { BureauOverviewComponent } from './pages/bureau-overview.component';
import { AdminOverviewComponent } from './pages/admin-overview.component';
import { PlanningTimelineComponent } from './tabs/planning-timeline.component';
import { PlanningBoardComponent } from './tabs/planning-board.component';
import { PlanningTabComponent } from './tabs/planning-tab.component';
import { UpcomingTabComponent } from './tabs/upcoming-tab.component';
import { TodoTabComponent } from './tabs/todo-tab.component';
import { MembersTabComponent } from './tabs/members-tab.component';
import { EventsTabComponent } from './tabs/events-tab.component';
import { AdminTabComponent } from './tabs/admin-tab.component';
import { AdherentsTabComponent } from './tabs/adherents-tab.component';
import { CrTabComponent } from './tabs/cr-tab.component';
import { FestivalTabComponent } from './tabs/festival-tab.component';
import { FestivalStocksTabComponent } from './tabs/festival-stocks-tab.component';
import { FestivalAdminTabComponent } from './tabs/festival-admin-tab.component';
import { PollsTabComponent } from './tabs/polls-tab.component';
import { HistoryTabComponent } from './tabs/history-tab.component';
import { AddTaskDialogComponent } from './dialogs/add-task-dialog.component';
import { AddEventDialogComponent } from './dialogs/add-event-dialog.component';
import { AddAdminDialogComponent } from './dialogs/add-admin-dialog.component';
import { DetailDialogComponent } from './dialogs/detail-dialog.component';
import { PopupMessageDialogComponent } from './dialogs/popup-message-dialog.component';
import { MemberLinksDialogComponent } from './dialogs/member-links-dialog.component';
import { AboutDialogComponent } from './dialogs/about-dialog.component';
import { HelpDialogComponent } from './dialogs/help-dialog.component';
import { AccountDialogComponent } from './dialogs/account-dialog.component';
import { AddMemberDialogComponent } from './dialogs/add-member-dialog.component';
import { AdherentDialogComponent } from './dialogs/adherent-dialog.component';
import { AddCrDialogComponent } from './dialogs/add-cr-dialog.component';
import { PinCrDialogComponent } from './dialogs/pin-cr-dialog.component';
import { MyTasksDialogComponent } from './dialogs/my-tasks-dialog.component';
import { ConnectedAccount, MemberLinks, Profile } from './models/planning.models';
import { linkFormLabels, makeTappableFocusable } from './utils/a11y';
import { onAndroidEvent } from './utils/android';
import { scrollBehavior } from './utils/motion';
import { SideReorderDirective } from './shell/side-reorder.directive';
import { localPrefs } from './utils/storage';

/** API standard CloseWatcher (Android / Chromium) : intercepte le geste retour sans manipuler l'historique */
interface BrowserCloseWatcher {
  oncancel: ((e: Event) => void) | null;
  onclose: (() => void) | null;
  destroy(): void;
}

/**
 * Composant racine : coquille de l'application (app.component.html) — barre latérale, barre supérieure, page de la
 * rubrique affichée, barre du bas et bouton flottant sur smartphone, emplacement des fenêtres.
 *
 *  - services/ : l'état et les appels au serveur, partagés par les composants (un service = un sujet) :
 *      app-state.service.ts (utilisateur, droits, paramètres, saison, données, verrous, message temporaire — « state ») ;
 *      nav.service.ts (rubriques, sous-rubriques, adresse #/rubrique/sous-rubrique) ; appearance.service.ts (thème
 *      clair / sombre / auto, densité, taille du texte) ; notifications.service.ts (cloche) ;
 *      un service par sujet : tasks (Planning), events, admin-accounts, members, todos, adherents, cr, stocks, polls…
 *      detail.service.ts (fiche détaillée) ; deep-link.service.ts (lien direct, ex. /?ouvrir=presences) ;
 *      planning-api.service.ts (un appel au serveur = une méthode, avec son URL) ;
 *  - pages/ : Accueil, Documents, Messages, vues d'ensemble du bureau et de l'administration ;
 *  - tabs/ : le contenu des sous-rubriques (Planning en liste, chronologie, tableau ; Adhérents ; Stocks…) ;
 *  - dialogs/ : les fenêtres (fiche détaillée, nouvelle tâche, Mon compte…) ;
 *  - shell/ : réglages (Administration, Paramètres) et recherche globale (Ctrl K) ;
 *  - components/ : petits composants réutilisables ; models/ : types ; utils/ : calculs sans état.
 *
 * Ce composant garde ce qui concerne toute l'application : démarrage, chargement des données d'une sous-rubrique
 * (loadFor), fenêtres et bouton / geste « retour » sur smartphone (classes .modal-backdrop, .modal-close,
 * .overlay-close, .user-pop, .notif-pop, .undo-pop, .palette-wrap), menus de la barre supérieure, changement de compte et de vue.
 *
 * Styles : styles.css (jetons de couleurs, thème sombre), app.component.css (composants d'origine) puis redesign.css
 * (coquille et composants de la refonte) ; encapsulation désactivée : ils s'appliquent aussi aux composants enfants.
 *
 * Principes à respecter :
 *  - toute modification est envoyée au serveur, puis les données sont relues (state.loadDashboard) ;
 *  - erreurs d'écriture : state.onWriteError ; confirmations : state.showToast ;
 *  - les getters utilisés par des *ngFor renvoient un tableau mis en cache ;
 *  - les droits affichés ici ne sont qu'une commodité : le serveur vérifie toujours les droits ;
 *  - choix mémorisés sur l'appareil : utils/storage (localStorage, clés « org.… »).
 */
@Component({
  selector: 'app-root',
  standalone: true,
  imports: [CommonModule, IconComponent, SwipeDownDirective, PullRefreshComponent, SideReorderDirective, SettingsMenuComponent, CommandPaletteComponent, HomePageComponent,
    DocsPageComponent, MessagesPageComponent, ModulePageComponent, MembersAdminComponent, BureauOverviewComponent, AdminOverviewComponent, PlanningTimelineComponent, PlanningBoardComponent,
    PlanningTabComponent, UpcomingTabComponent, TodoTabComponent, MembersTabComponent, EventsTabComponent, AdminTabComponent,
    AdherentsTabComponent, CrTabComponent, FestivalTabComponent, FestivalStocksTabComponent, FestivalAdminTabComponent, PollsTabComponent, HistoryTabComponent, AddTaskDialogComponent, AddEventDialogComponent,
    AddAdminDialogComponent, DetailDialogComponent, PopupMessageDialogComponent, MemberLinksDialogComponent,
    AboutDialogComponent, HelpDialogComponent, AccountDialogComponent, AddMemberDialogComponent, AdherentDialogComponent,
    AddCrDialogComponent, PinCrDialogComponent, MyTasksDialogComponent, PollEditDialogComponent, AttachmentViewerDialogComponent],
  templateUrl: './app.component.html',
  styleUrls: ['./app.component.css', './redesign.css'],
  // Styles globaux : app.component.css s'applique aussi aux composants enfants (tabs/, dialogs/, shell/)
  changeDetection: ChangeDetectionStrategy.Eager,
  encapsulation: ViewEncapsulation.None
})
export class AppComponent implements OnInit, AfterViewChecked {
  private readonly notes = injectNotes();
  private readonly stocks = injectStocks();
  private readonly gym = injectGym();
  protected readonly chat = injectChat();
  protected readonly photos = injectPhotos();

  constructor(
    private api: PlanningApiService,
    protected readonly state: AppStateService,
    protected readonly appearance: AppearanceService,
    protected readonly nav: NavService,
    protected readonly notifications: NotificationsService,
    protected readonly tasks: TasksService,
    protected readonly events: EventsService,
    protected readonly admin: AdminAccountsService,
    protected readonly members: MembersService,
    protected readonly todos: TodosService,
    protected readonly adherents: AdherentsService,
    protected readonly cr: CrService,
    protected readonly polls: PollsService,
    protected readonly taskFiles: TaskAttachmentsService,
    private readonly push: AndroidNotificationsService,
    protected readonly changeHistory: ChangeHistoryService,
    protected readonly messages: MessagesService,
    protected readonly myTasks: MyTasksService,
    protected readonly detail: DetailService,
    private readonly favorites: FavoritesService,
    protected readonly undo: UndoService,
    private readonly avatars: AvatarsService,
    private readonly deepLink: DeepLinkService,
    private readonly zone: NgZone
  ) {}

  /**
   * Accueil au démarrage : attend la première lecture des favoris (partie avec celle des données, deux secondes au
   * plus) pour s'afficher d'emblée à sa taille — sinon le bloc « Favoris » grandit et pousse les blocs placés dessous.
   */
  protected get homeWaiting(): boolean {
    return this.nav.page === 'home' && (this.favorites.starting || this.accountArriving);
  }

  /**
   * Changement de compte en cours (menu du compte) : l'Accueil n'est pas redessiné un instant dans la disposition
   * d'origine, favoris vides — rien du compte quitté ne s'applique plus, rien du compte d'arrivée n'est encore là. La
   * boîte de chargement le remplace jusqu'à la réponse (trois secondes au plus), puis jusqu'aux favoris du compte
   * d'arrivée (`FavoritesService.arrive`).
   */
  private accountArriving = false;
  private accountArrivingTimer?: ReturnType<typeof setTimeout>;

  // ===== Cycle de vie Angular : chargement initial (ngOnInit) et ajustements après chaque rendu =====

  /** Âge au-delà duquel les paramètres communs sont relus en changeant d'écran */
  private static readonly SETTINGS_MAX_AGE_MS = 15_000;
  /** Retour au premier plan, entrée dans l'Administration : relus aussitôt, sauf s'ils viennent de l'être */
  private static readonly SETTINGS_MIN_AGE_MS = 2_000;
  private lastPage = '';

  /**
   * Démarrage : hauteurs du bandeau et des onglets suivies (en-têtes figés sur smartphone), chargement initial
   * (utilisateur, paramètres, saisons, données, messages, « Mes tâches », verrous), relecture des verrous toutes les 15 s,
   * rechargement au retour dans l'application après 5 minutes (paramètres communs : à chaque retour et en changeant
   * d'écran), libération du verrou à la fermeture de la page.
   */
  ngOnInit(): void {
    this.nav.changed.subscribe(() => {
      // Réglages des administrateurs (onglets masqués…) : suivis sans relancer l'application. En entrant dans
      // l'Administration, ils sont relus aussitôt (l'administrateur part de l'état réel) ; pas d'un écran de
      // l'Administration à l'autre, pour ne pas croiser ses enregistrements.
      const enteringAdmin = this.nav.page === 'admin' && this.lastPage !== 'admin';
      if (this.nav.page !== 'admin' || enteringAdmin) {
        this.state.refreshSettings(enteringAdmin ? AppComponent.SETTINGS_MIN_AGE_MS : AppComponent.SETTINGS_MAX_AGE_MS);
      }
      this.lastPage = this.nav.page;
      this.showHelp = false;
      this.closeMenus();
      if (!this.nav.keepFilters) {
        this.resetFilters();
      }
      this.loadFor();
      window.scrollTo(0, 0);
      // Bouton « Annuler » et images de profil : suivis d'un écran à l'autre (action expirée, image changée)
      this.undo.refresh();
      this.avatars.refreshIfOld();
    });
    // Un menu masqué à distance ne doit pas rouvrir son panneau flottant quand il réapparaît.
    this.state.settingsApplied.subscribe(() => {
      if (!this.state.isAdmin && this.nav.microsoftMasked) {
        this.msOpen = false;
      }
    });
    // Action annulée : tout ce qui est affiché se relit
    this.undo.undone.subscribe(() => {
      this.state.loadDashboard();
      this.cr.loadPinned();
      if (this.stocks?.loaded) {
        this.stocks.loadStocks(false);
      }
      if (this.polls.loaded) {
        this.polls.loadPolls(false);
      }
      if (this.gym?.loaded) {
        this.gym.load();
      }
      this.loadFor();
    });
    this.loadFor();
    this.state.loadMe(() => {
      this.messages.loadActiveMessages(true);
      this.cr.loadPinned();
      // Application Android : autorisation des notifications et enregistrement de l'appareil
      this.push.start();
      // Rôle connu : écran d'arrivée (Administration › Vue d'ensemble pour un administrateur), si l'adresse n'en désigne aucun
      this.nav.arrive();
      this.nav.ensureAllowed();
      this.loadForRole();
      // Compte connu : images de profil des autres, et ma dernière action annulable
      this.avatars.load();
      this.undo.refresh();
    }, true);
    this.state.loadSettings();
    this.state.loadVersion();
    this.state.loadSeasons();
    this.state.loadDashboard();
    this.myTasks.loadMyTasks();
    this.favorites.start();
    this.state.refreshLocks();
    // Messagerie : relève des nouveaux messages (pastille des menus, fil affiché)
    this.chat?.start();
    // Lien direct (ex. mail récapitulatif : /?ouvrir=presences) : écran ouvert une fois les données chargées
    this.deepLink.start((tab) => this.nav.goTab(tab));
    setInterval(() => {
      if (!document.hidden) {
        this.state.refreshLocks();
      }
    }, AppStateService.LOCK_POLL_MS);
    // Application installée / Android : messages actifs mis à jour au retour au premier plan ;
    // tableau de bord rechargé après 5 minutes d'arrière-plan, sauf si une fenêtre est ouverte (saisie en cours)
    let hiddenSince = 0;
    document.addEventListener('visibilitychange', () => {
      if (document.hidden) {
        hiddenSince = Date.now();
      } else {
        this.messages.loadActiveMessages(false);
        this.cr.loadPinned();
        this.state.refreshSettings(AppComponent.SETTINGS_MIN_AGE_MS);
        this.undo.refresh();
        this.avatars.refreshIfOld();
        if (hiddenSince && Date.now() - hiddenSince > 5 * 60_000 && !document.querySelector('.modal-backdrop')) {
          this.state.loadDashboard();
          this.state.refreshLocks();
        }
      }
    });
    onAndroidEvent('resume', () => this.zone.run(() => {
      this.messages.loadActiveMessages(false);
      this.cr.loadPinned();
      this.state.refreshSettings(AppComponent.SETTINGS_MIN_AGE_MS);
    }));
    // Fermeture de l'onglet : libère le verrou de la fiche ouverte (sinon il expire après 90 s)
    window.addEventListener('pagehide', () => this.detail.releaseDetailLockOnExit());
  }

  /** Après chaque rendu : fenêtres ouvertes synchronisées avec le bouton « retour » (smartphone), focus, libellés. */
  ngAfterViewChecked(): void {
    this.syncOverlayHistory();
    this.markStackedOverlays();
    this.fitBottomNav();
    this.measureSubBar();
    this.revealActiveTab();
    linkFormLabels();
    makeTappableFocusable();
  }

  // ===== Navigation : données de la sous-rubrique affichée, raccourcis, bouton flottant =====

  /**
   * Arrivée sur un écran : tous les filtres, recherches et tris reviennent à leur valeur par défaut — rien n'est gardé
   * d'un écran à l'autre ni d'une ouverture de l'application à l'autre. Exception : les liens qui posent un filtre
   * (NavService.goFiltered).
   */
  private resetFilters(): void {
    this.tasks.clearQuickFilters();
    this.tasks.filtersOpen = false;
    this.todos.showDoneTodos = false;
    this.stocks?.resetFilters();
    this.admin.resetFilters();
    if (this.notes) this.notes.searchQuery = '';
    this.adherents.resetFilters();
    this.events.onlyWithoutLead = false;
    this.gym?.setFilter('all');
    this.gym?.onSearchChange('');
    this.polls.setFilter('open');
    this.changeHistory.clearChangeFilters();
    this.photos?.resetFilters();
  }

  /**
   * Charge les données de la sous-rubrique affichée (celles qui ne font pas partie du tableau de bord). `arriving`
   * faux : l'écran, déjà affiché, est seulement relu (`refreshNow`) — rien n'y est replié.
   */
  private loadFor(arriving = true): void {
    const key = `${this.nav.page}:${this.nav.sub}`;
    const tab: TabId | undefined = this.nav.currentSub?.tab;
    // Planning › Liste et Chronologie : tout est replié à chaque arrivée sur l'écran (ordinateur et smartphone)
    if (arriving && (key === 'planning:list' || key === 'planning:timeline')) {
      this.tasks.collapseAllOnOpen();
    }
    switch (tab) {
      case 'history': this.changeHistory.openHistory(); break;
      case 'cr': this.cr.loadCrLinks(); break;
      case 'notes': this.notes?.loadNotes(); break;
      // Relus à chaque arrivée : une liste périmée ferait écraser la quantité saisie entre-temps par quelqu'un d'autre
      case 'stocks': this.stocks?.loadStocks(false); break;
      case 'polls': this.polls.loadPolls(false); break;
      case 'gym': this.gym?.load(); break;
      case 'todo': this.todos.loadTodos(); break;
      case 'adherents': this.adherents.loadAdherents(); break;
    }
    if (key === 'comms:photos' && this.photos) {
      if (arriving) {
        this.photos.open();
      } else if (this.photos.refresh()) {
        // Le fil repart de sa première tranche : l'écran remonte à son début
        window.scrollTo({ top: 0, behavior: scrollBehavior() });
      }
    }
    if (key === 'bureau:overview') {
      this.adherents.loadAdherents();
      this.messages.loadMessages();
    } else if (key.startsWith('settings:') || key === 'admin:mail') {
      this.state.loadNotifications();
    }
  }

  /**
   * Au démarrage, l'écran affiché est créé avant la réponse de /api/me : ce qui dépend du rôle (Gym, gestion des
   * messages, activité récente) n'a pas pu se charger et se charge ici, une fois le rôle connu.
   */
  private loadForRole(): void {
    const key = `${this.nav.page}:${this.nav.sub}`;
    if (this.nav.currentSub?.tab === 'gym') {
      this.gym?.load();
    }
    if (key === 'bureau:messages' && this.state.isBureau) {
      this.messages.loadMessages();
    }
    if (this.nav.page === 'home' && this.state.isAdmin && this.changeHistory.changes.length === 0) {
      this.changeHistory.loadChanges();
    }
  }

  /** Recharge les données propres au profil après un changement de compte ou de vue. */
  private reloadForProfile(): void {
    this.showHelp = false;
    this.nav.ensureAllowed();
    this.undo.refresh();
    this.avatars.load();
    this.state.loadSeasons();
    this.state.loadDashboard();
    if (this.stocks?.loaded) {
      this.stocks.loadStocks(false);
    }
    if (this.polls.loaded) {
      this.polls.loadPolls(false);
    }
    // Messagerie : rien ne reste du compte ou de la vue précédente
    this.chat?.reset();
    this.photos?.reset();
    // Les données de la Gym ne restent pas en mémoire pour un profil hors bureau
    if (this.gym) this.gym.overview = undefined;
    this.loadFor();
  }

  // ===== Actualiser l'écran : tiré vers le bas (écran tactile), ou « Actualiser » du menu du compte =====

  /** L'écran se relit : la pastille tourne sous la barre du haut (shell/pull-refresh) */
  protected refreshing = false;
  /** Ce qui en est dit aux lecteurs d'écran */
  protected refreshStatus = '';
  private refreshWatch?: Subscription;
  private refreshSettle?: ReturnType<typeof setTimeout>;
  private refreshLimit?: ReturnType<typeof setTimeout>;
  /** La pastille tourne au moins ce temps (une lecture très rapide se voit quand même), et au plus celui-là */
  private static readonly REFRESH_MIN_MS = 500;
  private static readonly REFRESH_MAX_MS = 20_000;

  /**
   * Relit l'écran affiché sans recharger l'application : ce qu'une autre personne vient de modifier apparaît. Ce que la
   * coquille charge elle-même — tableau de bord, réglages, saisons, verrous, messages du bureau, action annulable,
   * images de profil, données de l'écran (`loadFor`) —, puis le signal `screenRefresh` pour ce que les écrans lisent
   * eux-mêmes. Rien n'est remis à zéro : ni l'écran, ni les filtres, ni ce qui est déplié ; une saisie en cours dans la
   * page est validée comme en quittant son champ (ce qui est relu la remplacerait). Sans effet tant qu'une fenêtre est
   * ouverte (saisie en cours) ou qu'une actualisation est déjà en route. Actualisation incomplète — lecture en échec,
   * serveur sans réponse — : UN message, le même sur tous les écrans ; l'écran garde ce qu'il montrait.
   */
  refreshNow(): void {
    this.closeMenus();
    if (this.refreshing || document.querySelector('.modal-backdrop')) {
      return;
    }
    const active = document.activeElement;
    if (active instanceof HTMLElement && active.matches('input, textarea, select, [contenteditable="true"]') && active.closest('main')) {
      active.blur();
    }
    this.refreshing = true;
    this.refreshStatus = 'Actualisation…';
    const started = Date.now();
    const before = failedReads();
    this.state.loadDashboard();
    this.state.loadSettings();
    this.state.loadSeasons();
    this.state.refreshLocks();
    this.messages.loadActiveMessages(false);
    this.cr.loadPinned();
    this.undo.refresh();
    this.avatars.load();
    this.loadFor(false);
    screenRefresh.next();
    const finish = (): void => {
      this.refreshWatch?.unsubscribe();
      clearTimeout(this.refreshSettle);
      clearTimeout(this.refreshLimit);
      this.refreshing = false;
      const now = failedReads();
      const offline = now.network !== before.network;
      const failed = offline || now.server !== before.server;
      const waiting = pendingReads() > 0;
      this.refreshStatus = failed || waiting ? 'Actualisation incomplète' : 'Écran actualisé';
      // Un seul message, quel que soit celui que la lecture en échec a pu afficher elle-même (chaque écran a le sien)
      if (offline) {
        this.state.showToast('Pas de connexion internet : données non actualisées', AppStateService.ERROR_TOAST_MS);
      } else if (failed) {
        this.state.showToast('Actualisation incomplète : des données n\'ont pas pu être relues', AppStateService.ERROR_TOAST_MS);
      } else if (waiting) {
        this.state.showToast('Actualisation incomplète : le serveur tarde à répondre', AppStateService.ERROR_TOAST_MS);
      }
    };
    // Terminé quand plus aucune lecture n'est en route : celles-ci, et celles qu'elles font suivre
    const settle = (): void => {
      clearTimeout(this.refreshSettle);
      this.refreshSettle = setTimeout(() => {
        if (pendingReads() === 0) {
          finish();
        }
      }, Math.max(100, AppComponent.REFRESH_MIN_MS - (Date.now() - started)));
    };
    this.refreshWatch = readsIdle.subscribe(settle);
    this.refreshLimit = setTimeout(finish, AppComponent.REFRESH_MAX_MS);
    if (pendingReads() === 0) {
      settle();
    }
  }

  /** Bouton « Haut de page », affiché après 600 px de défilement */
  showScrollTop = false;

  @HostListener('window:scroll')
  onWindowScroll(): void {
    const show = window.scrollY > 600;
    if (show !== this.showScrollTop) {
      this.showScrollTop = show;
    }
  }

  scrollToTop(): void {
    window.scrollTo({ top: 0, behavior: scrollBehavior() });
  }

  /** Glissement horizontal en cours sur la page (smartphone) */
  private subSwipe?: { x: number; y: number; time: number; scroller?: HTMLElement; scrollLeft: number };

  /**
   * Smartphone : glissement horizontal sur la page — sous-rubrique suivante (vers la gauche) ou précédente (vers la
   * droite). Ignoré sur ce qui défile horizontalement ou se fait glisser (tableaux, chronologie, tableau des tâches,
   * listes déroulantes, champs en cours de saisie, cartes déplaçables).
   */
  onPageSwipeStart(e: TouchEvent): void {
    const target = e.target as HTMLElement | null;
    const blocked = target?.closest('.sub-bar, .ms-panel, .multi-choice-list, .pick-menu, .note-rte-toolbar, .notes-section-tabs, .admin-cats, .tl-bar, .chat:not(.solo) .chat-thread, '
      + '.photo-scrub, .photo-memory-strip, '
      + 'textarea, input, select, [contenteditable="true"], .sp-crumbs');
    // Zone qui défile horizontalement (tableau, chronologie) : le geste ne change de sous-rubrique qu'arrivé au bord
    const scroller = target?.closest<HTMLElement>('.table-wrap, .table-scroll-container, .tl-scroll') ?? undefined;
    this.subSwipe = this.appearance.isMobile && e.touches.length === 1 && !blocked && this.openOverlays().length === 0
      ? { x: e.touches[0].clientX, y: e.touches[0].clientY, time: Date.now(), scroller, scrollLeft: scroller?.scrollLeft ?? 0 } : undefined;
  }

  onPageSwipeEnd(e: TouchEvent): void {
    const start = this.subSwipe;
    this.subSwipe = undefined;
    if (!start || e.changedTouches.length === 0 || this.notesPageOpen || this.chatThreadOpen) {
      return;
    }
    const dx = e.changedTouches[0].clientX - start.x;
    const dy = e.changedTouches[0].clientY - start.y;
    if (Math.abs(dx) < 70 || Math.abs(dx) < 2 * Math.abs(dy) || Date.now() - start.time > 800) {
      return;
    }
    const sc = start.scroller;
    if (sc && (sc.scrollLeft !== start.scrollLeft
        || (dx < 0 ? sc.scrollLeft + sc.clientWidth < sc.scrollWidth - 1 : sc.scrollLeft > 0))) {
      return;
    }
    // Onglets voisins dans le menu affiché : ils peuvent venir d'une autre rubrique
    const subs = this.nav.visibleSubs();
    const next = subs.findIndex((s) => this.nav.isCurrent(s)) + (dx < 0 ? 1 : -1);
    if (next >= 0 && next < subs.length) {
      this.nav.go(subs[next].page, subs[next].id);
      setTimeout(() => document.querySelector('.sub-tabs button.on')?.scrollIntoView({ inline: 'center', block: 'nearest' }));
    }
  }

  /** Rotation du téléphone, fenêtre redimensionnée : la barre du bas est mesurée de nouveau. */
  @HostListener('window:resize')
  onWindowResize(): void {
    this.fitBottomNav();
  }

  /** Mesure de la barre du bas déjà faite pour cette largeur, cette taille de texte et ces libellés */
  private bottomNavFit = '';

  /**
   * Smartphone : les libellés de la barre du bas sont réduits ensemble jusqu'à tenir dans leur colonne (grande taille de
   * texte de l'application ou du téléphone, écran étroit) ; sinon le plus long, « Ressources », dépasse et est coupé par
   * le bord de l'écran. Le facteur est posé dans la variable CSS --bnav-scale.
   */
  private fitBottomNav(): void {
    const bar = this.appearance.isMobile ? document.querySelector<HTMLElement>('.bnav') : null;
    if (!bar) {
      return;
    }
    const labels = Array.from(bar.querySelectorAll<HTMLElement>('.bnav-label'));
    const key = `${bar.clientWidth}|${this.appearance.fontScale}|${labels.map((l) => l.textContent).join('|')}`;
    if (key === this.bottomNavFit || labels.length === 0) {
      return;
    }
    this.bottomNavFit = key;
    const current = Number(bar.style.getPropertyValue('--bnav-scale')) || 1;
    // Largeur disponible / largeur du libellé à taille normale, pour le libellé le plus à l'étroit
    // (scrollWidth : largeur du texte entier, même quand un libellé trop long est coupé par « … »)
    const ratio = Math.min(...labels.map((l) => ((l.parentElement as HTMLElement).clientWidth - 6)
      / (Math.max(l.scrollWidth, l.getBoundingClientRect().width) / current)));
    const scale = Math.max(0.6, Math.min(1, Math.floor(ratio * 100) / 100));
    bar.style.setProperty('--bnav-scale', String(scale));
  }

  /** Mesure de la barre d'onglets déjà faite pour cet écran, cette taille de texte et cette largeur */
  private subBarKey = '';

  /**
   * Smartphone : hauteur de la barre d'onglets figée sous la barre du haut, posée dans la variable CSS --sub-bar-h (les
   * filtres figés d'« À venir » se placent juste dessous).
   */
  private measureSubBar(): void {
    if (!this.appearance.isMobile) {
      return;
    }
    const key = `${!!this.state.dashboard && !this.state.loading}|${this.nav.menu}|${this.nav.visibleSubs().length}|${this.appearance.fontScale}|${window.innerWidth}`;
    if (key !== this.subBarKey) {
      this.subBarKey = key;
      const height = document.querySelector<HTMLElement>('.main .sub-bar')?.offsetHeight ?? 0;
      document.documentElement.style.setProperty('--sub-bar-h', `${height}px`);
    }
  }

  /** Écran pour lequel l'onglet actif a déjà été amené en vue */
  private shownTabKey = '';

  /**
   * La barre d'onglets défile de gauche à droite quand ses onglets ne tiennent pas dans la largeur (smartphone, texte
   * agrandi) : à l'arrivée sur un écran, l'onglet actif y est amené en vue, sinon rien n'indique où l'on est. Une
   * seule fois par écran : on peut ensuite faire défiler la barre à sa guise.
   */
  private revealActiveTab(): void {
    const key = `${this.nav.page}:${this.nav.sub}|${this.nav.visibleSubs().length}|${window.innerWidth}`;
    if (key === this.shownTabKey) {
      return;
    }
    const tab = document.querySelector<HTMLElement>('.main .sub-bar .sub-tabs button.on');
    const bar = tab?.closest<HTMLElement>('.sub-bar');
    if (!tab || !bar) {
      // Barre pas encore affichée (chargement) : nouvel essai au prochain rendu
      return;
    }
    this.shownTabKey = key;
    if (bar.scrollWidth > bar.clientWidth) {
      const t = tab.getBoundingClientRect();
      const b = bar.getBoundingClientRect();
      if (t.left < b.left || t.right > b.right) {
        bar.scrollLeft += t.left + t.width / 2 - (b.left + b.width / 2);
      }
    }
  }

  /** Barre latérale réduite aux icônes (choix mémorisé sur l'appareil) */
  railCollapsed = localPrefs.get('rail') === '1';

  toggleRail(): void {
    this.railCollapsed = !this.railCollapsed;
    localPrefs.set('rail', this.railCollapsed ? '1' : '0');
    this.msOpen = false;
  }

  /** Menus du menu latéral dépliés par leur chevron (mémorisés sur l'appareil) ; celui de l'écran affiché (nav.menu) l'est toujours */
  private readonly sidePinned = new Set<string>(AppComponent.readSidePinned());
  /** Rubrique affichée repliée par son chevron (jusqu'au prochain changement de rubrique) */
  private sideCurrentClosed = false;
  private sidePage?: string;

  private static readSidePinned(): string[] {
    try {
      const saved = JSON.parse(localPrefs.get('sideOpen') ?? '[]');
      return Array.isArray(saved) ? saved.filter((k) => typeof k === 'string') : [];
    } catch {
      return [];
    }
  }

  /** Onglets d'une rubrique affichés dans le menu latéral : rubrique en cours, ou dépliée par son chevron. */
  isSideOpen(page: string): boolean {
    if (this.sidePage !== this.nav.menu) {
      this.sidePage = this.nav.menu;
      this.sideCurrentClosed = false;
    }
    return this.sidePinned.has(page) || (page === this.nav.menu && !this.sideCurrentClosed);
  }

  /**
   * Libellé d'une rubrique du menu latéral : ouvre la rubrique ; sur la rubrique déjà affichée, replie ou déplie ses
   * onglets sans changer d'écran (menu réduit aux icônes : les onglets sont en haut de la page, rien à replier).
   */
  sideItemClick(page: PageId): void {
    if (page === this.nav.menu && !this.railCollapsed && this.nav.visibleSubs(page).length > 1) {
      this.toggleSideGroup(page);
    } else {
      this.nav.go(page);
    }
  }

  /** Menu déplié pendant qu'on range le menu latéral (onglet glissé au-dessus, ou reçu au clavier). */
  openSideGroup(page: string): void {
    if (!this.isSideOpen(page)) {
      this.toggleSideGroup(page);
    }
  }

  /** Chevron d'une rubrique du menu latéral : déplie ou replie ses onglets, sans changer d'écran. */
  toggleSideGroup(page: string): void {
    const open = !this.isSideOpen(page);
    if (open) {
      this.sidePinned.add(page);
    } else {
      this.sidePinned.delete(page);
    }
    if (page === this.nav.menu) {
      this.sideCurrentClosed = !open;
    }
    localPrefs.set('sideOpen', JSON.stringify([...this.sidePinned]));
  }

  /**
   * Ligne sous le titre de la page : seuls Planning › Liste et Chronologie en ont une (saison, nombre d'activités et de
   * tâches) ; les autres écrans n'affichent que leur nom.
   */
  get pageSubtitle(): string {
    const d = this.state.dashboard;
    return d && this.nav.page === 'planning' && (this.nav.sub === 'list' || this.nav.sub === 'timeline')
      ? `Saison ${this.state.seasonLabel} · ${d.events.length} activités · ${d.tasks.length} tâches` : '';
  }

  /**
   * Menu réduit aux icônes : les onglets sont en haut de la page, sous le titre. Dans le menu qui affiche Planning ›
   * Liste ou Chronologie, la ligne du sous-titre est gardée (vide) sur les autres onglets, pour que la barre d'onglets
   * ne bouge pas en passant de l'un à l'autre.
   */
  get subtitleReserved(): boolean {
    return this.railMode && this.nav.visibleSubs().some((s) => s.key === 'planning:list' || s.key === 'planning:timeline');
  }

  /** Infobulle d'un onglet masqué (vu des administrateurs) : où le réafficher, avec les libellés en vigueur. */
  get maskedTip(): string {
    return `Masqué pour les autres utilisateurs (${this.nav.pathLabel('admin', 'access')})`;
  }

  switchBoard(show: boolean): void {
    if (this.nav.boardView === show) return;
    if (!show && this.nav.sub === 'upcoming') {
      // Les filtres propres au tableau ne doivent pas écarter des lignes sans commande pour les réafficher.
      this.tasks.filterStatuses = this.tasks.upcomingFilterStatuses;
      this.tasks.onlyLate = this.tasks.onlyUnassigned = this.tasks.onlyInactive = this.tasks.showDoneEvents = false;
    }
    this.nav.setBoard(show);
  }

  /** Smartphone : bouton flottant « + » selon l'écran affiché. */
  get fabAction(): { label: string; run: () => void } | null {
    if (this.state.readOnlyBlocked || this.state.readOnlyView || !this.state.dashboard?.season.editable) {
      return null;
    }
    const key = `${this.nav.page}:${this.nav.sub}`;
    if (key === 'planning:list' || key === 'planning:timeline' || (key === 'planning:upcoming' && this.nav.boardView)) {
      return { label: 'Nouvelle tâche', run: () => (this.tasks.showAddTaskModal = true) };
    }
    if (key === 'bureau:events') {
      return { label: 'Nouvel événement', run: () => this.events.openAddEventModal() };
    }
    if (key === 'bureau:messages') {
      return { label: 'Nouveau message', run: () => this.messages.newMessage() };
    }
    if (key === 'resources:admin') {
      return { label: 'Nouvelle entrée', run: () => this.admin.openAddAdminModal() };
    }
    return null;
  }

  // ===== Recherche globale (Ctrl K) et notifications =====

  showPalette = false;
  showNotifications = false;

  openPalette(): void {
    this.closeMenus();
    this.showPalette = true;
  }

  toggleNotifications(): void {
    const open = !this.showNotifications;
    this.closeMenus();
    this.showNotifications = open;
  }

  openNotification(n: AppNotification): void {
    this.notifications.markRead(n);
    this.closeMenus();
    n.open();
  }

  // ===== Menu latéral : liens Microsoft 365 =====

  /** Liens du menu « Microsoft » déplié */
  msOpen = false;
  /** Menu réduit : position verticale du menu flottant (celle de l'icône) */
  msTop = 0;
  private msLinks: { label: string; url: string }[] = [];
  private msLinksFor?: string;

  /** Menu latéral réduit aux icônes (bouton « Réduire le menu », ou écran étroit). */
  get railMode(): boolean {
    return this.railCollapsed || window.innerWidth <= 900;
  }

  /** SharePoint de l'association et applications Microsoft 365 en ligne (tableau stable pour *ngFor). */
  get microsoftLinks(): { label: string; url: string }[] {
    if (this.msLinksFor !== this.state.sharepointUrl) {
      this.msLinksFor = this.state.sharepointUrl;
      this.msLinks = [
        // Lien SharePoint : absent tant que les paramètres n'ont pas été lus
        ...(this.state.sharepointUrl ? [{ label: 'SharePoint', url: this.state.sharepointUrl }] : []),
        { label: 'Word', url: 'https://word.cloud.microsoft/' },
        { label: 'Excel', url: 'https://excel.cloud.microsoft/' },
        { label: 'PowerPoint', url: 'https://powerpoint.cloud.microsoft/' },
        { label: 'OneNote', url: 'https://www.office.com/launch/onenote' }
      ];
    }
    return this.msLinks;
  }

  toggleMicrosoft(event: Event): void {
    const open = !this.msOpen;
    this.closeMenus();
    this.msTop = Math.max(8, Math.min((event.currentTarget as HTMLElement).getBoundingClientRect().top, window.innerHeight - 250));
    this.msOpen = open;
  }

  /** Smartphone : onglets de la rubrique dans un menu ouvert par le bouton ☰ (choix de chacun, Paramètres › Apparence) */
  get subMenuMode(): boolean {
    return this.appearance.isMobile && this.appearance.subNav === 'menu';
  }

  /** Menu des onglets ouvert */
  subMenuOpen = false;

  toggleSubMenu(): void {
    const open = !this.subMenuOpen;
    this.closeMenus();
    this.subMenuOpen = open;
  }

  /** Choix d'un onglet dans le menu : l'ouvre (le menu se referme, y compris sur l'onglet déjà affiché). */
  pickSub(sub: SubDef): void {
    this.closeMenus();
    this.nav.go(sub.page, sub.id);
  }

  toggleUndoMenu(): void {
    const open = !this.undo.menu;
    this.closeMenus();
    if (open) this.undo.openMenu();
  }

  /** Ferme les menus de la barre supérieure et le menu des onglets. */
  closeMenus(): void {
    this.undo.closeMenu();
    this.subMenuOpen = false;
    // Menu réduit : les liens Microsoft sont un menu flottant ; menu déplié : ils restent dépliés d'un écran à l'autre
    if (this.railMode) {
      this.msOpen = false;
    }
    this.state.showSeasonMenu = false;
    this.state.showUserMenu = false;
    this.showNotifications = false;
  }

  /** Menu du compte › Se déconnecter : POST /logout (les comptes mémorisés sur l'appareil sont oubliés). */
  logout(): void {
    this.closeMenus();
    // Le compte suivant de ce navigateur ne doit rien voir, même un instant, de ce que celui qui part a rangé pour lui
    this.state.leaveAccount();
    this.api.logout().subscribe({
      next: () => window.location.assign('/'),
      error: () => window.location.assign('/')
    });
  }

  avatarSwitched = false;
  private switchingAccount = false;
  removingAccount = false;

  removeAccount(account: ConnectedAccount): void {
    const me = this.state.me;
    if (!me || !this.state.canRemoveAccount || account.current || this.removingAccount || this.switchingAccount) return;
    if (!window.confirm(`Retirer ${account.displayName} (${account.username}) de cet appareil ?\n\n`
      + 'Votre compte restera connecté. Le compte Microsoft et ses données seront conservés. '
      + 'Pour retrouver le compte retiré sur cet appareil, il faudra l’ajouter à nouveau.')) return;
    this.removingAccount = true;
    this.api.removeAccount(account.username, me.username).subscribe({
      next: accounts => {
        this.removingAccount = false;
        if (this.state.me !== me) return;
        me.accounts = accounts;
        this.state.showToast('Compte retiré de cet appareil.');
      },
      error: (e: HttpErrorResponse) => {
        this.removingAccount = false;
        this.state.onWriteError(e);
      }
    });
  }

  /**
   * Menu du compte › « Ajouter un (autre) compte » : ouvre une fois la sélection Microsoft pour connecter un compte
   * supplémentaire sur cet appareil.
   */
  addAccount(): void {
    this.state.leaveAccount();
    window.location.assign('/oauth2/authorization/azure?choix-compte');
  }

  /**
   * Bascule immédiatement vers un autre compte déjà connecté sur cet appareil (façon Google), sans message en bas
   * de l'écran ni passage par le choix de compte Microsoft.
   */
  switchToAccount(username?: string): void {
    if (this.switchingAccount || this.removingAccount) {
      return;
    }
    this.closeMenus();
    this.switchingAccount = true;
    this.detail.closeDetail();
    this.accountArriving = true;
    // Une seule minuterie : celle d'une bascule précédente ne coupe pas l'attente de celle-ci
    clearTimeout(this.accountArrivingTimer);
    this.accountArrivingTimer = setTimeout(() => (this.accountArriving = false), 3000);
    this.state.previewAccountSwitch(username);
    this.avatarSwitched = true;
    setTimeout(() => (this.avatarSwitched = false), 220);
    this.api.switchAccount(username).subscribe({
      next: (me) => {
        if (me.redirect) {
          // Compte non authentifié dans cette session : Microsoft le reconnecte (sans écran de choix) et revalide ses droits
          window.location.assign(me.redirect);
          return;
        }
        this.switchingAccount = false;
        this.state.applyMe(me);
        // L'Accueil du compte d'arrivée s'affiche d'emblée avec sa disposition et ses favoris
        this.favorites.arrive();
        this.accountArriving = false;
        // Application Android : l'appareil est enregistré de nouveau pour le compte désormais affiché
        this.push.start();
        this.myTasks.loadMyTasks();
        this.messages.loadActiveMessages(false);
        this.cr.loadPinned();
        // Autre compte : son écran d'arrivée, comme s'il ouvrait l'application
        this.nav.openArrival();
        this.reloadForProfile();
      },
      error: (e: HttpErrorResponse) => {
        this.switchingAccount = false;
        this.accountArriving = false;
        this.state.loadMe();
        this.state.onWriteError(e);
      }
    });
  }

  /** Smartphone : image du compte glissée vers le bas — passe immédiatement au compte suivant sans message ni écran Microsoft. */
  onAvatarSwipe(): void {
    if (this.state.otherAccounts.length === 0) {
      return;
    }
    this.switchToAccount();
  }

  // ===== Smartphone : fenêtres, bouton « retour » et glissement de fermeture =====

  /** Observateurs CloseWatcher actifs (un par niveau de fenêtre ouverte sur smartphone) */
  private closeWatchers: BrowserCloseWatcher[] = [];
  /** Nombre d'entrées d'historique ajoutées pour les fenêtres ouvertes (secours si CloseWatcher absent) */
  private overlayStates = 0;
  /** Prochain « popstate » provoqué par l'application elle-même (history.go) : à ignorer */
  private skipPop = false;
  /** Glissement de fermeture en cours */
  private closeSwipe?: { x: number; y: number; time: number };

  /** Fenêtres ouvertes (de la plus basse à la plus haute) : menu du compte, paramètres, fenêtres modales. */
  private openOverlays(): HTMLElement[] {
    return Array.from(document.querySelectorAll<HTMLElement>('.user-pop, .notif-pop, .undo-pop, .season-pop, .sub-pop, .side-ms-fly, .palette-wrap, .modal-backdrop'));
  }

  /**
   * Niveaux de « retour » : fenêtres ouvertes, niveaux déclarés par un élément (attribut data-back-depth : sous-dossiers
   * de l'explorateur SharePoint, photo en plein écran), page de Notes ou conversation ouverte.
   */
  private overlayDepth(): number {
    let spSteps = 0;
    document.querySelectorAll<HTMLElement>('[data-back-depth]')
      .forEach((sp) => (spSteps += Number(sp.getAttribute('data-back-depth') || 0)));
    return this.openOverlays().length + spSteps + (this.notesPageOpen || this.chatThreadOpen ? 1 : 0);
  }

  /**
   * Synchronise les fenêtres ouvertes avec le bouton / geste retour du téléphone :
   * - sur Android / Chromium (CloseWatcher disponible), intercepte directement le geste retour sans toucher à
   *   history.pushState, y compris pour la fenêtre « Mes tâches à venir » ouverte au démarrage avant tout clic ;
   * - sinon (ex. iOS), ajoute une entrée d'historique uniquement après une première interaction de l'utilisateur
   *   afin que le navigateur ne marque jamais l'entrée initiale comme contournable (ce qui quitterait l'application).
   */
  private syncOverlayHistory(): void {
    if (!this.appearance.isMobile) {
      while (this.closeWatchers.length > 0) {
        this.closeWatchers.pop()!.destroy();
      }
      return;
    }
    const depth = this.overlayDepth();
    const Watcher = (window as unknown as { CloseWatcher?: new () => BrowserCloseWatcher }).CloseWatcher;
    if (Watcher) {
      while (this.closeWatchers.length < depth) {
        try {
          const w = new Watcher();
          w.oncancel = (ev) => {
            if (ev.cancelable && document.querySelector('.ms-panel, .cp-panel')) {
              ev.preventDefault();
              this.zone.run(() => document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })));
            }
          };
          w.onclose = () => {
            const idx = this.closeWatchers.indexOf(w);
            if (idx >= 0) {
              this.closeWatchers.splice(idx, 1);
            }
            this.zone.run(() => this.closeTopOverlay());
          };
          this.closeWatchers.push(w);
        } catch {
          break;
        }
      }
      while (this.closeWatchers.length > depth) {
        this.closeWatchers.pop()!.destroy();
      }
      return;
    }
    // L'entrée d'historique de la fenêtre a été reprise par un changement d'écran (NavService.go) : la fenêtre ouverte
    // dans la foulée (fiche d'une notification, d'un résultat de recherche) reçoit la sienne, sinon « retour » la
    // fermerait en quittant aussi l'écran
    if (this.overlayStates > 0 && !this.skipPop && !(history.state as { orgOverlay?: boolean } | null)?.orgOverlay) {
      this.overlayStates = 0;
    }
    const ua = (navigator as Navigator & { userActivation?: { hasBeenActive: boolean } }).userActivation;
    const activated = !ua || ua.hasBeenActive;
    while (activated && this.overlayStates < depth) {
      history.pushState({ ...(history.state ?? {}), orgOverlay: true }, '');
      this.overlayStates++;
    }
    if (this.overlayStates > depth) {
      // Fenêtre fermée par un bouton ou un geste : retirer les entrées d'historique devenues inutiles
      const extra = this.overlayStates - depth;
      this.overlayStates = depth;
      if ((history.state as { orgOverlay?: boolean } | null)?.orgOverlay) {
        this.skipPop = true;
        history.go(-extra);
      }
      // Sinon : la fenêtre a ouvert un autre écran, qui a repris son entrée d'historique (NavService.go) ; revenir en
      // arrière quitterait cet écran
    }
  }

  /**
   * Fenêtres superposées : toutes sauf celle du dessus reçoivent la classe `overlay-under` (floutées, figées), et
   * `<html>` la classe `has-overlay` tant qu'une fenêtre est ouverte (la page derrière ne défile plus). Voir
   * app.component.css « Fenêtres superposées » et styles.css.
   */
  private markStackedOverlays(): void {
    const overlays = this.openOverlays();
    overlays.forEach((el, i) => el.classList.toggle('overlay-under', i < overlays.length - 1));
    this.moveFocusToTopOverlay(overlays);
    document.documentElement.classList.toggle('has-overlay', overlays.length > 0);
  }

  /** Ferme la fenêtre du dessus ; sans fenêtre : dossier parent de l'explorateur de documents, liste des pages de Notes. */
  private closeTopOverlay(): void {
    const top = this.openOverlays().pop();
    if (!top) {
      const spBack = document.querySelector<HTMLElement>('.main .sp-back-hook');
      if (spBack) {
        spBack.click();
      } else if (this.notesPageOpen) {
        this.notes?.closeMobilePage();
      } else if (this.chatThreadOpen) {
        this.chat?.closeThread();
      }
      return;
    }
    if (top.classList.contains('palette-wrap')) {
      this.showPalette = false;
    } else if (!top.classList.contains('modal-backdrop')) {
      this.closeMenus();
    } else {
      // SharePoint (choix d'un fichier) : depuis un sous-dossier, revient d'abord au dossier parent avant de fermer
      const spBack = top.querySelector<HTMLElement>('.sp-back-hook');
      if (spBack) {
        spBack.click();
        return;
      }
      top.querySelector<HTMLElement>('.modal-close, .overlay-close')?.click();
    }
  }

  /**
   * Début d'un glissement (smartphone) : mémorisé s'il peut fermer la fenêtre du dessus
   * (pas sur un champ, un tableau défilant, une liste ouverte ni la poignée d'une ligne à ordonner).
   */
  @HostListener('document:touchstart', ['$event'])
  onCloseSwipeStart(e: TouchEvent): void {
    const target = e.target as HTMLElement | null;
    const active = this.appearance.isMobile && this.appearance.closeMode !== 'cross' && e.touches.length === 1
      && this.openOverlays().length > 0;
    // Fiche avec glissement gauche / droite activé : le geste passe d'un élément à l'autre au lieu de fermer la fiche ;
    // de même sur la photo de la visionneuse (photo suivante) et sur les zones de retouche de la galerie
    const detailSwipeArea = this.appearance.detailSwipe && !!target?.closest('.detail-card');
    this.closeSwipe = active && !detailSwipeArea
      && !target?.closest('input, textarea, select, [contenteditable="true"], .note-rte-toolbar, .table-wrap, .table-scroll-container, .ms-panel, .ac-frame, .photo-stage, .photo-canvas, [data-sort-grip]')
      ? { x: e.touches[0].clientX, y: e.touches[0].clientY, time: Date.now() }
      : undefined;
  }

  /** Glissement de droite à gauche : ferme la fenêtre du dessus. */
  @HostListener('document:touchend', ['$event'])
  onCloseSwipeEnd(e: TouchEvent): void {
    const start = this.closeSwipe;
    this.closeSwipe = undefined;
    if (!start || e.changedTouches.length === 0) {
      return;
    }
    const dx = e.changedTouches[0].clientX - start.x;
    const dy = e.changedTouches[0].clientY - start.y;
    if (dx > -80 || Math.abs(dx) < 2 * Math.abs(dy) || Date.now() - start.time > 800) {
      return;
    }
    this.closeTopOverlay();
  }

  /** Smartphone : une page de Notes est affichée (écran qui suit la liste des pages). */
  private get notesPageOpen(): boolean {
    return this.appearance.isMobile && this.nav.page === 'resources' && this.nav.sub === 'notes' && !!this.notes?.mobilePageOpen;
  }

  /** Smartphone : une conversation de la messagerie est affichée en plein écran (écran qui suit la liste). */
  private get chatThreadOpen(): boolean {
    return this.appearance.isMobile && !!this.chat?.onPage && this.chat.activeId !== undefined && !this.chat.solo;
  }

  // ===== Clavier : Échap ferme la fenêtre du dessus, Entrée ouvre la ligne qui a le focus =====

  /** Échap : ferme la fenêtre du dessus (sauf si une liste déroulante de l'application est ouverte : elle se ferme d'abord). */
  @HostListener('document:keydown.escape')
  onEscapeKey(): void {
    if (this.closeWatchers.length > 0 || document.querySelector('.ms-panel, .cp-panel') || this.openOverlays().length === 0) {
      return;
    }
    this.closeTopOverlay();
  }

  /** Entrée ou Espace sur une ligne cliquable (classe tappable, rendue atteignable par Tab) : même effet qu'un clic. */
  @HostListener('document:keydown', ['$event'])
  onActivateKey(e: KeyboardEvent): void {
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
      // Ctrl K : recherche globale
      e.preventDefault();
      this.showPalette ? (this.showPalette = false) : this.openPalette();
      return;
    }
    const target = e.target as HTMLElement | null;
    if ((e.key === 'Enter' || e.key === ' ') && target?.classList.contains('tappable')
        && !target.matches('button, a, input, select, textarea')) {
      e.preventDefault();
      target.click();
    }
  }

  /** Fenêtre du dessus à laquelle le focus a été donné, et élément qui avait le focus avant son ouverture */
  private focusedOverlay?: HTMLElement;
  private readonly overlayOpeners = new WeakMap<HTMLElement, HTMLElement>();

  /**
   * Focus clavier : à l'ouverture d'une fenêtre, le focus passe dans la fenêtre (Tab parcourt alors ses champs, un
   * lecteur d'écran l'annonce) ; à sa fermeture, il revient sur l'élément qui l'avait ouverte.
   */
  private moveFocusToTopOverlay(overlays: HTMLElement[]): void {
    const top = overlays.at(-1);
    if (top === this.focusedOverlay) {
      return;
    }
    const previous = this.focusedOverlay;
    this.focusedOverlay = top;
    if (previous && !overlays.includes(previous)) {
      // Fenêtre fermée : retour sur l'élément qui l'avait ouverte, s'il est encore affiché et accessible
      const opener = this.overlayOpeners.get(previous);
      if (opener?.isConnected && (!top || top.contains(opener))) {
        opener.focus({ preventScroll: true });
        return;
      }
    }
    const active = document.activeElement as HTMLElement | null;
    if (top && !top.contains(active)) {
      if (active && active !== document.body) {
        this.overlayOpeners.set(top, active);
      }
      const field = top.querySelector<HTMLElement>('.palette-input input');
      const card = field ?? top.querySelector<HTMLElement>('.modal-card') ?? top;
      if (!field) {
        card.tabIndex = -1;
      }
      card.focus({ preventScroll: true });
    }
  }

  /** Tab ne sort pas d'une fenêtre ouverte : le focus qui en sortirait est ramené dans la fenêtre du dessus. */
  @HostListener('document:focusin', ['$event'])
  onFocusIn(e: FocusEvent): void {
    const top = this.openOverlays().at(-1);
    const target = e.target as HTMLElement | null;
    if (top?.classList.contains('modal-backdrop') && target && !top.contains(target) && !target.closest('.snackbar')) {
      (top.querySelector<HTMLElement>('.modal-card') ?? top).focus({ preventScroll: true });
    }
  }

  /** Bouton / geste « retour » du téléphone (sans CloseWatcher) : ferme la fenêtre du dessus. */
  @HostListener('window:popstate')
  onPopState(): void {
    if (this.skipPop) {
      this.skipPop = false;
      return;
    }
    if (this.overlayStates > 0) {
      this.overlayStates--;
      this.closeTopOverlay();
      return;
    }
  }

  // ===== Barre supérieure : choix de la saison, menu du compte, « Vue : … » =====

  /** Clic sur la saison du bandeau : ouvre ou ferme le choix de l'année (liste relue). */
  toggleSeasonMenu(): void {
    const open = !this.state.showSeasonMenu;
    this.closeMenus();
    this.state.showSeasonMenu = open;
    if (open) {
      this.state.loadSeasons();
    }
  }

  /** Pastille du compte : ouvre ou ferme le menu (et ferme les autres menus). */
  toggleUserMenu(): void {
    const open = !this.state.showUserMenu;
    this.closeMenus();
    this.state.showUserMenu = open;
  }

  /**
   * Liste « Vue : … » (comptes administrateurs) : POST /api/me/view-as, puis toutes les données sont relues
   * avec les droits du profil choisi.
   */
  changeProfile(value: string): void {
    this.closeMenus();
    const username = value.startsWith('USER:') ? value.substring('USER:'.length) : undefined;
    const profile = (username ? 'MEMBRE' : value) as Profile;
    this.api.setViewAs(profile, username).subscribe({
      next: (me) => {
        this.state.applyMe(me);
        this.state.showToast(me.viewAsUser ? `Vue comme ${me.viewAsUser.displayName} (consultation seule)` : `Affichage : profil ${this.state.profileLabel}`);
        this.detail.closeDetail();
        this.api.getMyTasks().subscribe({ next: (mine) => (this.myTasks.data = mine), error: () => undefined });
        this.reloadForProfile();
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }

  // ===== Fenêtres ouvertes depuis le menu du compte et les paramètres =====

  /** Fenêtres « À propos » et « Mon compte » */
  showAbout = false;
  showHelp = false;

  openHelp(): void {
    this.closeMenus();
    this.showHelp = true;
  }
  showAccount = false;
  /** Fenêtre « Comptes et membres » et ses données (lues avant l'ouverture, puis gérées par MemberLinksDialogComponent) */
  showMemberLinks = false;
  memberLinks?: MemberLinks;

  /** « À propos » (la version de l'application est lue par AboutDialogComponent). */
  openAbout(): void {
    this.closeMenus();
    this.showAbout = true;
  }

  /** « Mon compte » : profil et préférences d'e-mail relus. */
  openAccount(): void {
    this.closeMenus();
    this.showAccount = true;
    this.state.loadProfile();
    this.state.loadNotifications();
  }

  /** La fenêtre s'ouvre une fois la liste chargée (pas de petite fenêtre « Chargement… » avant la vraie). */
  openMemberLinks(): void {
    this.api.getMemberLinks().subscribe({
      next: (links) => {
        this.memberLinks = links;
        this.showMemberLinks = true;
      },
      error: (e: HttpErrorResponse) => this.state.onWriteError(e)
    });
  }
}
