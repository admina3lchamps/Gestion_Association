import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { Title } from '@angular/platform-browser';
import { Observable, Subject, finalize, tap } from 'rxjs';
import { PlanningApiService } from './planning-api.service';
import { AppearanceService } from './appearance.service';
import {
  AppSettings,
  CurrentUser,
  DashboardResponse,
  EditLock,
  EventColumn,
  ItemComment,
  LockType,
  MailNotifications,
  MemberRow,
  Organization,
  PersonChoice,
  PlanningTask,
  PresenceThresholdOverride,
  AssociationEvent,
  Season,
  SharePointConfig,
  UserProfile,
  ViewAsUser,
  AccountingExportFrequency
} from '../models/planning.models';
import { computeTaskDate, relativeDayLabel, todayIso } from '../utils/dates';
import { NBSP, keepUnits } from '../utils/typography';
import { isTaskClosed } from '../utils/task-status';
import { formatUrl, initialsOf } from '../utils/text';
import { localPrefs } from '../utils/storage';

/** Choix « À définir » et « All » des listes de responsables : sans personne. */
const UNASSIGNED_CHOICE: PersonChoice = { name: 'À définir', personId: null };
const EVERYONE_CHOICE: PersonChoice = { name: 'All', personId: null };

/**
 * Onglet de la comptabilité (Espace bureau › Comptabilité). Son affichage dans « Menus et onglets » règle aussi son
 * accès : affiché sur un appareil au moins, elle est ouverte au bureau ; masqué sur ordinateur et sur smartphone, elle
 * lui est fermée (les administrateurs la gardent). Le serveur applique la même règle.
 */
export const ACCOUNTING_TAB = 'bureau:accounting';

/** Identifiants des onglets (attribut data-tab des boutons d'onglet). */
export type TabId = 'planning' | 'upcoming' | 'todo' | 'members' | 'adherents' | 'events' | 'admin' | 'stocks' | 'polls' | 'cr' | 'notes' | 'gym' | 'history' | 'security';

/**
 * État commun de l'application, partagé par tous les composants (injecté sous le nom `state`).
 *
 * Contenu (dans l'ordre du fichier) :
 *  - utilisateur connecté et droits du profil affiché (isAdmin, isBureau, canEditSeason…) — GET /api/me ;
 *  - paramètres communs du serveur (applySettings) — GET/PUT /api/settings ;
 *  - onglets visibles et onglet affiché (activeTab) ;
 *  - saisons et données de la saison affichée (dashboard), listes dérivées (responsables, membres, présences) —
 *    GET /api/seasons, GET /api/dashboard ;
 *  - menus et fenêtre « Paramètres » ouverts, profil (image) et préférences d'e-mail de l'utilisateur ;
 *  - verrous d'édition des autres personnes (lockedBy) — GET /api/locks ;
 *  - messages temporaires (showToast) et erreurs d'enregistrement (onWriteError) ;
 *  - petites fonctions d'affichage communes (isUnassigned, commentTip…).
 *
 * Les services des onglets (TasksService, TodosService, AdherentsService…) écoutent quelques événements de ce service
 * plutôt que d'être appelés directement (ce service ne les connaît pas, pour éviter les dépendances circulaires) :
 * dashboardApplied, dashboardLoaded, seasonSelected et locksReleased.
 */
/** Appareil auquel s'applique un réglage de navigation (ordre et masquage des menus et onglets). */
export type NavDevice = 'desktop' | 'mobile';

@Injectable({ providedIn: 'root' })
export class AppStateService {
  /** Données de la saison appliquées (applyDashboard) : le Planning recalcule ses listes */
  readonly dashboardApplied = new Subject<DashboardResponse>();
  /** Rechargement des données terminé (loadDashboard) : ouverture d'une tâche demandée depuis « Mes tâches » */
  readonly dashboardLoaded = new Subject<void>();
  /** Autre saison choisie (selectSeason) : filtres du Planning vidés, adhérents relus */
  readonly seasonSelected = new Subject<Season>();
  /** Paramètres communs reçus ou modifiés (applySettings) : la navigation quitte une rubrique devenue masquée */
  readonly settingsApplied = new Subject<void>();
  /** Une autre personne a terminé son édition (refreshLocks) : listes relues */
  readonly locksReleased = new Subject<void>();


  constructor(
    private api: PlanningApiService,
    private title: Title,
    private appearance: AppearanceService
  ) {
    const stored = Number(localPrefs.get(AppStateService.SEASON_STORAGE_KEY));
    this.selectedSeasonId = stored > 0 ? stored : undefined;
  }

  // ===== État général =====

  /** Onglet affiché */
  activeTab: TabId = 'planning';
  /** Utilisateur connecté et droits du profil affiché (GET /api/me) ; undefined pendant le chargement */
  me?: CurrentUser;
  /** Données de la saison affichée (GET /api/dashboard) ; remplacées à chaque rechargement */
  dashboard?: DashboardResponse;
  /** Premier chargement des données en cours */
  loading = true;
  /** Erreur bloquante (serveur injoignable au premier chargement) */
  errorMessage = '';
  /** Message temporaire affiché en bas de l'écran (voir showToast) */
  toastMessage = '';
  /**
   * Administration › Sauvegarde : le dernier import est fait, mais la reprise propre à l'installation a échoué.
   * L'avertissement reste affiché, d'un écran à l'autre, jusqu'à ce qu'un administrateur le ferme.
   */
  importRemindersFailed = false;

  // ===== Utilisateur connecté, droits et profil affiché (« Vue : … ») =====

  /**
   * GET /api/me, au démarrage ; {@code then} est appelé ensuite, même en cas d'erreur (AppComponent y charge les messages
   * du bureau : la première lecture de /api/me d'une connexion fait réapparaître le message épinglé fermé lors d'une
   * connexion précédente).
   */
  loadMe(then?: () => void, startup = false): void {
    this.api.getMe(startup, this.appearance.activeDevice).subscribe({
      next: (me) => {
        this.applyMe(me);
        then?.();
      },
      error: (e) => {
        console.error(e);
        then?.();
      }
    });
  }

  /** Applique l'utilisateur reçu (démarrage, changement de profil ou de compte) : image, thèmes par appareil, liste « Vue : … », onglets autorisés. */
  applyMe(me: CurrentUser): void {
    this.accountLeft = false;
    this.me = me;
    this.appearance.adminAccount = !!me.adminAccount;
    this.appearance.loadUserAppearances(me.desktopAppearance, me.mobileAppearance, !!me.viewAsUser);
    const currentAcc = me.accounts?.find((a) => a.current);
    if (currentAcc !== undefined && !me.viewAsUser) {
      this.profile = {
        username: me.username,
        displayName: me.displayName,
        microsoftName: me.displayName,
        role: currentAcc.role,
        avatar: currentAcc.avatar ?? null
      };
    }
    this.loadProfile();
    if (!me.viewAsUser) {
      if (this.realUsername && this.realUsername.toLowerCase() !== me.username.toLowerCase()) {
        this.viewAsUsersLoaded = false;
        this.viewAsUsers = [];
      }
      this.realUsername = me.username;
    }
    // Liste « Vue : … » complète dès l'affichage (et non au clic : la liste changerait pendant son ouverture)
    this.loadViewAsUsers();
    if (!me.admin && this.activeTab === 'history') {
      this.activeTab = 'planning';
    }
    if (!me.bureau && this.activeTab === 'gym') {
      this.activeTab = 'planning';
    }
  }

  /** Administrateur (selon le profil affiché) : saison suivante et historique. */
  get isAdmin(): boolean {
    return !!this.me?.admin;
  }

  /** Droits du bureau (selon le profil affiché) : Événements, membres, suppression et mots de passe dans Administratif, messages. */
  get isBureau(): boolean {
    return !!this.me?.bureau;
  }

  /**
   * Accès à la comptabilité (selon le profil affiché) : les administrateurs toujours, sur ordinateur comme sur
   * smartphone ; le bureau une fois qu'un administrateur la lui a ouverte en affichant son onglet (« Menus et
   * onglets »). Le serveur applique la même règle.
   */
  get accountingAccess(): boolean {
    return this.isAdmin || (this.isBureau && this.accountingEnabled);
  }

  /** Administrateur affichant l'application comme une personne précise : consultation seule. */
  get readOnlyView(): boolean {
    return !!this.me?.viewAsUser;
  }

  /** Mode lecture seule : modifications bloquées (sauf administrateurs) */
  get readOnlyBlocked(): boolean {
    return this.readOnlyMode && !this.isAdmin;
  }

  /** Profil affiché (badge du menu du compte). */
  get profileLabel(): string {
    switch (this.me?.profile) {
      case 'ADMIN': return 'Admin';
      case 'BUREAU': return 'Bureau';
      default: return 'Membre';
    }
  }

  /** Valeur de la liste « Vue : … » : profil, ou USER:<identifiant> pour une personne précise. */
  get profileValue(): string {
    return this.me?.viewAsUser ? 'USER:' + this.me.viewAsUser.username : this.me?.profile ?? 'MEMBRE';
  }

  /** Rôle affiché dans « Mon compte ». */
  roleLabel(): string {
    return this.me?.admin ? 'Admin' : this.me?.bureau ? 'Bureau' : 'Membre';
  }

  /** Personnes proposées dans « Vue : … » (comptes administrateurs), sauf soi-même */
  viewAsUsers: ViewAsUser[] = [];
  /** Liste « Vue : … » déjà demandée (chargée une seule fois) */
  private viewAsUsersLoaded = false;
  /** Identifiant du compte administrateur (hors vue comme une autre personne) */
  private realUsername?: string;

  /** GET /api/me/view-as/users, une seule fois et pour les comptes administrateurs uniquement. */
  loadViewAsUsers(): void {
    if (this.viewAsUsersLoaded || !this.me?.adminAccount) {
      return;
    }
    this.viewAsUsersLoaded = true;
    this.api.getViewAsUsers().subscribe({
      next: (users) => (this.viewAsUsers = users.filter((u) => u.username.toLowerCase() !== this.realUsername?.toLowerCase())),
      error: () => (this.viewAsUsersLoaded = false)
    });
  }

  /** La personne figure dans la liste « Vue : … » (sinon elle y est ajoutée pour rester sélectionnée). */
  hasViewAsUser(username: string): boolean {
    return this.viewAsUsers.some((u) => u.username === username);
  }

  // ===== Paramètres communs (serveur) : GET /api/settings, modifiés dans la fenêtre « Paramètres » =====

  /** Lien vers le SharePoint de l'association (fixé par la configuration du serveur) ; vide tant qu'il n'a pas été lu */
  sharepointUrl = '';
  /**
   * Identité de l'association (réglage des administrateurs ou configuration du serveur, jamais écrite en dur ici) :
   * vide tant que les paramètres n'ont pas été lus, sauf le sigle et le numéro du logo, repris de index.html que le
   * serveur rend déjà au nom et au logo de l'association.
   */
  org: Organization = {
    name: '',
    shortName: document.querySelector('meta[name="application-name"]')?.getAttribute('content')?.trim() ?? '',
    appName: '',
    since: null,
    mailSender: '',
    tenantDomain: '',
    welcome: '',
    logoVersion: Number(/[?&]v=(\d+)/.exec(document.querySelector('link[rel="icon"]')?.getAttribute('href') ?? '')?.[1] ?? 0)
  };

  /**
   * Adresse du logo de l'association (menu latéral, barre du haut) : le fichier d'origine, ou le logo choisi par les
   * administrateurs, servi à la même adresse avec son numéro pour que le navigateur le relise quand il change.
   */
  get logoUrl(): string {
    return this.org.logoVersion ? `logo.png?v=${this.org.logoVersion}` : 'logo.png';
  }

  /** Icône de l'onglet et de l'écran d'accueil : même numéro de logo que le reste de l'interface. */
  private applyLogo(): void {
    const suffix = this.org.logoVersion ? `?v=${this.org.logoVersion}` : '';
    for (const [selector, file] of [['link[rel="icon"]', 'favicon.png'], ['link[rel="apple-touch-icon"]', 'icons/apple-touch-icon.png']]) {
      const link = document.querySelector<HTMLLinkElement>(selector);
      if (link && link.getAttribute('href') !== file + suffix) {
        link.setAttribute('href', file + suffix);
      }
    }
  }
  /** Mode lecture seule : modifications bloquées pour tous sauf les administrateurs */
  readOnlyMode = false;
  /** Envoi des e-mails récapitulatifs activé */
  mailEnabled = false;
  /** Rapport hebdomadaire d'utilisation envoyé aux administrateurs */
  adminReportEnabled = false;
  /** Messagerie instantanée ouverte aux membres (Administration › Accès et affichage) */
  chatEnabled = false;
  /** Conversations à deux et groupes autorisés (sinon : fil commun seulement) */
  chatPrivateEnabled = true;
  boardFirst: Record<NavDevice, string[]> = { desktop: [], mobile: [] };
  /** Sauvegarde quotidienne dans SharePoint activée (Administration › Sauvegarde) */
  backupSharepointEnabled = true;
  /** Export planifié de la comptabilité dans SharePoint activé (Administration › Sauvegarde) */
  accountingExportEnabled = true;
  /** Fréquence de cet export, choisie par les administrateurs (sans choix : chaque semaine) */
  accountingExportFrequency: AccountingExportFrequency = 'WEEKLY';
  /** Connexions échouées : mois de conservation et alerte par e-mail (Administration › Sécurité) */
  signInRetentionMonths = 6;
  signInAlertEnabled = true;
  festivalEnabled = false;
  /**
   * Comptabilité ouverte au bureau : un administrateur a affiché son onglet sur un appareil au moins (« Menus et
   * onglets »). Fermée au départ, et dès que l'onglet est masqué partout : seuls les administrateurs y accèdent.
   */
  accountingEnabled = false;
  /** Dossier de la galerie photos dans SharePoint (réglage des administrateurs) */
  photosFolder = 'Photos';
  /** Présentation de la galerie choisie par les administrateurs : albums par activité, ou fil par jour */
  photoLayout: 'immich' | 'google' = 'immich';
  /** Taille des miniatures de la galerie sur smartphone (réglage des administrateurs) */
  photoThumbsMobile: 'small' | 'large' | 'xlarge' = 'large';
  /** Dernière lecture des paramètres communs (0 : jamais) */
  private settingsReadAt = 0;
  /** Paramètres reçus au moins une fois (onglets masqués connus) : attendu par le lien direct (DeepLinkService) */
  settingsLoaded = false;

  /** Version de l'application (« À propos ») ; vide tant qu'elle n'a pas été lue */
  appVersion = '';
  appAuthor = '';
  /** Environnement : « dev » = application de développement (bandeau permanent, titre « [DEV] ») */
  environment: 'prod' | 'dev' = 'prod';
  /**
   * Adresse https:// du code source de l'application (« À propos » : logiciel libre sous licence AGPL-3.0, réglage
   * ORG_SOURCE_URL du serveur) ; vide tant qu'elle n'a pas été lue, ou quand l'association a masqué le lien
   * (ORG_SOURCE_LINK=false : le serveur ne rend alors pas le champ sourceUrl) : le lien n'est alors pas affiché
   */
  sourceUrl = '';

  /**
   * Titre de l'onglet du navigateur : le sigle de l'association (« Asso »), précédé de « [DEV] » dans l'application de
   * développement. Sigle inconnu : le titre de index.html reste en place.
   */
  private applyTitle(): void {
    const name = this.org.shortName;
    if (name) {
      this.title.setTitle(this.environment === 'dev' ? `[DEV] ${name}` : name);
    }
  }

  /** GET /api/version : version, auteur, environnement et adresse du code source, au démarrage. */
  loadVersion(): void {
    this.api.getVersion().subscribe({
      next: (v) => {
        this.appVersion = v.version;
        this.appAuthor = v.author ?? '';
        this.environment = v.environment === 'dev' ? 'dev' : 'prod';
        // Le serveur ne rend qu'une adresse https:// ; toute autre valeur n'est pas proposée comme lien
        this.sourceUrl = /^https:\/\//i.test(v.sourceUrl ?? '') ? (v.sourceUrl ?? '') : '';
        this.applyTitle();
      },
      error: () => undefined
    });
  }

  /**
   * Relit les paramètres communs s'ils datent de plus de `maxAgeMs`. Une application restée ouverte (Android, autre
   * onglet) suit ainsi les réglages changés entre-temps par un administrateur : onglets masqués ou réaffichés, ordre
   * des menus, présentation de la galerie… Sans cela ils ne changeaient qu'en relançant l'application.
   */
  refreshSettings(maxAgeMs: number): void {
    if (this.settingsLoaded && Date.now() - this.settingsReadAt >= maxAgeMs) {
      // Une seule demande à la fois : la date est posée dès l'envoi
      this.settingsReadAt = Date.now();
      this.loadSettings();
    }
  }

  /** Augmente à chaque réglage modifié sur cet écran : la réponse d'une lecture partie avant est ignorée */
  private settingsEpoch = 0;

  /** Un réglage vient d'être modifié ici, avant la réponse du serveur (interrupteur, ordre) : voir {@link loadSettings}. */
  settingsEdited(): void {
    this.settingsEpoch++;
  }

  /** PUT /api/settings ; une lecture des paramètres encore en cours ne remplacera pas ce qui vient d'être enregistré. */
  saveSettings(settings: Partial<AppSettings>): Observable<AppSettings> {
    this.settingsEpoch++;
    return this.api.updateSettings(settings);
  }

  /**
   * GET /api/settings : paramètres communs, au démarrage puis au retour dans l'application et en changeant de rubrique.
   * La réponse est ignorée si un réglage a été modifié sur cet écran depuis l'envoi : elle daterait d'avant.
   */
  loadSettings(): void {
    const epoch = this.settingsEpoch;
    this.api.getSettings().subscribe({
      next: (settings) => {
        if (epoch === this.settingsEpoch) {
          this.applySettings(settings);
        }
      },
      error: (e) => console.error(e)
    });
  }

  /**
   * Applique les paramètres reçus du serveur (après lecture ou modification) : seuils, onglets et rubriques masqués,
   * apparence par défaut et options des administrateurs.
   */
  applySettings(settings: AppSettings): void {
    this.settingsLoaded = true;
    this.settingsReadAt = Date.now();
    this.sharepointUrl = settings.sharepointUrl;
    if (settings.organization) {
      this.org = { ...settings.organization, welcome: settings.organization.welcome ?? '', logoVersion: settings.organization.logoVersion ?? 0 };
      this.applyTitle();
      this.applyLogo();
    }
    this.thresholds = {
      membersWarnPct: settings.membersWarnPct,
      membersAlertPct: settings.membersAlertPct,
      fdfWarnPct: settings.fdfWarnPct,
      fdfAlertPct: settings.fdfAlertPct
    };
    // Comptabilité fermée au bureau : son onglet est tenu pour masqué sur les deux appareils, quoi que disent les listes
    // enregistrées (au départ, aucune ne le cite) — « Menus et onglets » le montre ainsi, et l'y afficher l'ouvre au bureau
    const masked = (keys: string[]): string[] =>
      settings.accountingEnabled || keys.includes(ACCOUNTING_TAB) ? keys : [...keys, ACCOUNTING_TAB];
    this.hiddenNavs = { desktop: masked(settings.hiddenNav ?? []), mobile: masked(settings.hiddenNavMobile ?? settings.hiddenNav ?? []) };
    this.navOrders = { desktop: settings.navOrder ?? [], mobile: settings.navOrderMobile ?? settings.navOrder ?? [] };
    this.navMoves = { desktop: settings.navMenus ?? {}, mobile: settings.navMenusMobile ?? {} };
    this.navLabels = settings.navLabels ?? {};
    this.appearance.appearanceDefaults = {
      density: settings.uiDensity ?? 'compact',
      closeMode: settings.uiCloseMode ?? 'both',
      fontScale: settings.uiFontScale ?? 100,
      detailNav: settings.uiDetailNav ?? 'top',
      detailSwipe: !!settings.uiDetailSwipe,
      subNav: 'tabs'
    };
    this.appearance.uiUserChoice = settings.uiUserChoice ?? true;
    this.readOnlyMode = !!settings.readOnlyMode;
    this.mailEnabled = !!settings.mailEnabled;
    this.adminReportEnabled = !!settings.adminReportEnabled;
    this.chatEnabled = !!settings.chatEnabled;
    this.chatPrivateEnabled = settings.chatPrivateEnabled !== false;
    this.boardFirst = { desktop: settings.boardFirst ?? [], mobile: settings.boardFirstMobile ?? [] };
    this.backupSharepointEnabled = settings.backupSharepointEnabled !== false;
    this.accountingExportEnabled = settings.accountingExportEnabled !== false;
    const frequency = settings.accountingExportFrequency;
    this.accountingExportFrequency = frequency === 'DAILY' || frequency === 'MONTHLY' ? frequency : 'WEEKLY';
    this.signInRetentionMonths = settings.signInRetentionMonths ?? 6;
    this.signInAlertEnabled = settings.signInAlertEnabled !== false;
    this.festivalEnabled = settings.festivalEnabled === true;
    this.accountingEnabled = !!settings.accountingEnabled;
    this.photosFolder = settings.photosFolder || 'Photos';
    this.photoLayout = settings.photoLayout === 'google' ? 'google' : 'immich';
    this.photoThumbsMobile = settings.photoThumbsMobile === 'small' || settings.photoThumbsMobile === 'xlarge' ? settings.photoThumbsMobile : 'large';
    this.appearance.applyAppearance();
    this.computePresenceLevels();
    this.settingsApplied.next();
  }

  // ===== Onglets visibles (onglets masqués et ordre définis par les administrateurs) =====

  /**
   * Sous-rubriques masquées par les administrateurs (clés « rubrique:sous-rubrique », paramètre commun), séparément
   * pour l'ordinateur et le smartphone : invisibles pour tous sauf eux, qui les voient grisées (NavService.visibleSubs).
   */
  hiddenNavs: { [device in NavDevice]: string[] } = { desktop: [], mobile: [] };

  /** Appareil dont les réglages de navigation s'appliquent à cet écran. */
  get navDevice(): NavDevice {
    return this.appearance.isMobile ? 'mobile' : 'desktop';
  }

  // ===== Saisons (du 1er août au 31 juillet ; saison choisie mémorisée sur l'appareil) =====

  /** Toutes les saisons (choix de l'année dans le bandeau) */
  seasons: Season[] = [];
  /** Saison choisie (mémorisée sur l'appareil) ; undefined : saison en cours */
  selectedSeasonId?: number;
  static readonly SEASON_STORAGE_KEY = 'planning.seasonId';
  /** Choix de l'année : menu ouvert en cliquant sur la saison affichée dans le bandeau */
  showSeasonMenu = false;
  /** « 2027–2028 » : saison que les administrateurs peuvent préparer ('' si aucune) */
  nextSeasonLabel = '';
  /**
   * Ordre des menus et onglets défini par les administrateurs (clés « rubrique » et « rubrique:sous-rubrique »),
   * séparément pour l'ordinateur et le smartphone
   */
  navOrders: { [device in NavDevice]: string[] } = { desktop: [], mobile: [] };
  /**
   * Onglets que les administrateurs affichent dans un autre menu que le leur (clé « rubrique:sous-rubrique » de
   * l'onglet → menu), séparément pour l'ordinateur et le smartphone. L'onglet garde sa clé, son adresse et ses droits.
   */
  navMoves: { [device in NavDevice]: { [tabKey: string]: string } } = { desktop: {}, mobile: {} };
  /** Libellés choisis par les administrateurs (clé de menu ou d'onglet → libellé), communs aux deux appareils */
  navLabels: { [key: string]: string } = {};

  /** Saison affichée. */
  get season(): Season | undefined {
    return this.dashboard?.season;
  }

  /** « 2026–2027 » */
  get seasonLabel(): string {
    return this.dashboard?.season?.label ?? '';
  }

  /**
   * Saison en abrégé (« 26–27 » pour « 2026–2027 ») : barre du haut du smartphone, où la place manque pour le nom de
   * l'écran. Un libellé d'une autre forme reste entier.
   */
  get seasonShortLabel(): string {
    const label = this.seasonLabel;
    if (label !== this.shortLabelOf) {
      const years = /^\s*(?:19|20)(\d\d)\s*[-–—/]\s*(?:19|20)(\d\d)\s*$/.exec(label);
      this.shortLabelOf = label;
      this.shortLabel = years ? `${years[1]}–${years[2]}` : label;
    }
    return this.shortLabel;
  }

  private shortLabelOf?: string;
  private shortLabel = '';

  /** Saison non terminée : planning et présences modifiables. */
  get canEditSeason(): boolean {
    return !!this.dashboard?.season?.editable && !this.readOnlyView && !this.readOnlyBlocked;
  }

  /** Activités et membres de la saison : réservé au bureau, sur une saison non terminée. */
  get canEditSeasonBureau(): boolean {
    return this.isBureau && this.canEditSeason;
  }

  /** GET /api/seasons ; calcule aussi le libellé de la saison suivante (Administration › Saison et seuils). */
  loadSeasons(): void {
    this.api.getSeasons().subscribe({
      next: (seasons) => {
        this.seasons = seasons;
        const latest = seasons.find((s) => s.latest);
        this.nextSeasonLabel = latest ? `${latest.startYear + 1}–${latest.startYear + 2}` : '';
      },
      error: (e) => console.error(e)
    });
  }

  /**
   * Affiche une autre saison, mémorisée sur l'appareil sauf `remember = false` (saison montrée le temps d'un lien
   * direct) ; le filtre « Événement » est vidé.
   */
  selectSeason(season: Season, remember = true): void {
    this.showSeasonMenu = false;
    if (season.id === this.season?.id && !this.dashboardSeasonChanging) {
      return;
    }
    this.selectedSeasonId = season.id;
    if (remember) {
      localPrefs.set(AppStateService.SEASON_STORAGE_KEY, String(season.id));
    }
    this.loadDashboard();
    this.seasonSelected.next(season);
  }

  // ===== Menu du compte, profil et fenêtre « Paramètres » =====

  /** Menu du compte ouvert */
  showUserMenu = false;
  /** Profil de l'utilisateur (image, dernière connexion) : GET /api/me/profile */
  profile?: UserProfile;

  /** Initiale du prénom (ou des deux parties d'un prénom composé : Anne-Sophie → AS). */
  get initials(): string {
    return initialsOf(this.me?.displayName);
  }

  /** Initiales pour un nom quelconque (comptes secondaires du menu utilisateur). */
  initialsFor(name?: string): string {
    return initialsOf(name);
  }

  /** Autres comptes déjà ouverts sur cet appareil (changement instantané sans repasser par Microsoft). */
  get otherAccounts(): { username: string; displayName: string; role: string; avatar?: string | null; current: boolean }[] {
    return (this.me?.accounts ?? []).filter((a) => !a.current);
  }

  /** Tout membre peut retirer un autre compte de l'appareil, même si ce compte n'est plus connecté. */
  get canRemoveAccount(): boolean {
    return !!this.me?.member && !this.readOnlyView;
  }

  /** Pour l'ajout, le profil en cours et le premier compte mémorisé doivent être administrateurs. */
  get canAddAccount(): boolean {
    const first = this.me?.accounts?.[0];
    return this.isAdmin && !this.readOnlyView && (!first || first.role === 'Admin');
  }

  /** Met immédiatement à jour l'avatar et l'identité visibles avant même la réponse réseau (changement ultra-rapide). */
  previewAccountSwitch(username?: string): void {
    const accounts = this.me?.accounts ?? [];
    const others = accounts.filter((a) => !a.current);
    const next = username
      ? others.find((a) => a.username.toLowerCase() === username.toLowerCase())
      : others[0];
    if (!next || !this.me) {
      return;
    }
    const isAdmin = next.role === 'Admin';
    const isBureau = isAdmin || next.role === 'Bureau';
    this.me = {
      ...this.me,
      username: next.username,
      displayName: next.displayName,
      admin: isAdmin,
      adminAccount: isAdmin,
      bureau: isBureau,
      profile: isAdmin ? 'ADMIN' : isBureau ? 'BUREAU' : 'MEMBRE',
      viewAsUser: null,
      accounts: accounts.map((a) => ({ ...a, current: a.username === next.username }))
    };
    this.profile = {
      username: next.username,
      displayName: next.displayName,
      microsoftName: next.displayName,
      role: next.role,
      avatar: next.avatar ?? null
    };
    // Rien de personnel du compte quitté ne s'applique à celui qui s'affiche (le sien arrive avec la réponse)
    this.leaveAccount();
  }

  /** Le compte affiché est en train de changer ({@link leaveAccount}) ; faux dès que le compte suivant est connu ({@link applyMe}) */
  accountLeft = false;

  /**
   * Le compte affiché change — autre compte de l'appareil (dès l'aperçu, avant la réponse du serveur), ajout d'un
   * compte, déconnexion : RIEN de personnel du compte quitté ne doit être montré au suivant ni gardé pour lui dans le
   * navigateur. Un seul endroit pour les trois : le menu rangé et les blocs de l'Accueil (`AppearanceService.leaveAccount`),
   * les favoris et les étoiles (`FavoritesService`, qui lit {@link accountLeft} : oubliés, et relus seulement une fois
   * le compte suivant connu — une lecture lancée pendant la bascule peut être servie pour le compte quitté).
   * Toute nouvelle façon de changer de compte doit l'appeler.
   */
  leaveAccount(): void {
    this.accountLeft = true;
    this.appearance.leaveAccount();
  }

  /** Image du compte (pas en vue « comme une autre personne ») ; null : initiales. */
  get avatarImage(): string | null {
    return this.me?.viewAsUser ? null : this.profile?.avatar ?? null;
  }

  /** GET /api/me/profile (image du compte), puis configuration SharePoint. */
  loadProfile(): void {
    this.api.getProfile().subscribe({ next: (p) => (this.profile = p), error: () => undefined });
    this.loadSharePointConfig();
  }

  // ===== Préférences d'e-mail de l'utilisateur (Paramètres › E-mails, Mon compte) =====

  /** Préférences d'e-mail enregistrées, et copie modifiable du formulaire */
  notif?: MailNotifications;
  notifDraft: { frequency: string; externalEmail: string } = { frequency: 'NEVER', externalEmail: '' };

  /** GET /api/me/notifications. */
  loadNotifications(): void {
    this.api.getNotifications().subscribe({
      next: (n) => {
        this.notif = n;
        this.notifDraft = { frequency: n.frequency, externalEmail: n.externalEmail ?? '' };
      },
      error: () => undefined
    });
  }

  // ===== Données de la saison (tableau de bord) : GET /api/dashboard, relu après chaque modification =====

  /** Listes « Responsable » (calculées dans applyDashboard) */
  private responsibleOptionsCache: string[] = ['À définir', 'All'];
  private globalResponsibleOptionsCache: string[] = ['À définir'];
  private responsibleChoicesCache: PersonChoice[] = [UNASSIGNED_CHOICE, EVERYONE_CHOICE];
  private globalResponsibleChoicesCache: PersonChoice[] = [UNASSIGNED_CHOICE];

  private dashboardRequest = 0;
  private displayedSeasonRequest?: number;

  /** Ce qui est encore affiché ne correspond pas à la saison demandée. */
  get dashboardSeasonChanging(): boolean {
    return this.selectedSeasonId !== this.displayedSeasonRequest
      || (this.selectedSeasonId != null && this.selectedSeasonId !== this.season?.id);
  }

  /**
   * GET /api/dashboard pour la saison choisie ; appelé au démarrage et après chaque modification.
   * Saison mémorisée disparue (erreur 400) : retour à la saison en cours.
   */
  loadDashboard(): void {
    if (!this.dashboard) {
      this.loading = true;
    }
    this.errorMessage = '';
    // Numéro de la demande : seule la dernière partie compte (une réponse plus ancienne, arrivée après, n'écrase rien —
    // présences saisies à la suite, changement de saison)
    const request = ++this.dashboardRequest;
    const seasonId = this.selectedSeasonId;
    this.api.getDashboard(seasonId).subscribe({
      next: (data) => {
        if (request !== this.dashboardRequest) {
          return;
        }
        this.displayedSeasonRequest = seasonId;
        this.applyDashboard(data);
        this.dashboardLoaded.next();
      },
      error: (err: HttpErrorResponse) => {
        if (request !== this.dashboardRequest) {
          return;
        }
        if (err.status === 400 && this.selectedSeasonId) {
          // Saison mémorisée qui n'existe plus : retour à la saison en cours
          this.selectedSeasonId = undefined;
          localPrefs.remove(AppStateService.SEASON_STORAGE_KEY);
          this.loadDashboard();
          return;
        }
        console.error(err);
        const offline = err.status === 0;
        if (!this.dashboard) {
          this.errorMessage = offline
            ? "Connexion impossible : vérifiez votre connexion internet, puis réessayez."
            : AppStateService.unreachable(err) || err.status < 500
              ? "Le serveur ne répond pas pour le moment. Réessayez dans quelques instants."
              : "Erreur du serveur : les données n'ont pas pu être chargées. Si elle se reproduit, signalez-la à un administrateur.";
        }
        this.showToast(offline ? 'Pas de connexion internet : données non actualisées' : 'Les données n\'ont pas pu être chargées',
          AppStateService.ERROR_TOAST_MS);
        this.loading = false;
      }
    });
  }

  /**
   * Applique les données reçues : listes « Responsable », membres et bénévoles, niveaux de présence ; puis
   * dashboardApplied : le Planning (TasksService) recalcule ses filtres
   * à l'affichage d'une saison.
   */
  applyDashboard(data: DashboardResponse): void {
    this.dashboard = data;
    // Listes « Responsable » : uniquement les membres actifs de l'association (ni les bénévoles, ni un membre désactivé)
    const members = data.memberMatrix.rows.filter((r) => r.category === 'MEMBRE');
    const memberNames = members.filter((r) => !r.inactive).map((r) => r.name);
    this.responsibleOptionsCache = ['À définir', 'All', ...memberNames];
    this.globalResponsibleOptionsCache = ['À définir', ...memberNames];
    // Mêmes listes, chaque membre avec l'identité de sa personne : un choix envoie cette identité, jamais un nom à rapprocher
    const memberChoices: PersonChoice[] = members.filter((r) => !r.inactive).map((r) => ({ name: r.name, personId: r.personId ?? null }));
    this.responsibleChoicesCache = [UNASSIGNED_CHOICE, EVERYONE_CHOICE, ...memberChoices];
    this.globalResponsibleChoicesCache = [UNASSIGNED_CHOICE, ...memberChoices];
    this.regularMembersCache = members.filter((r) => !r.inactive);
    this.inactiveMembersCache = members.filter((r) => r.inactive);
    this.inactiveKeys = new Set(this.inactiveMembersCache.map((r) => memberKey(r.name)));
    this.volunteerMembersCache = data.memberMatrix.rows.filter((r) => r.category !== 'MEMBRE');
    this.computePresenceLevels();
    this.loading = false;
    // Listes du Planning et filtres (TasksService)
    this.dashboardApplied.next(data);
  }

  /** Responsable d'une tâche : « À définir », « All » et les membres actifs (ni les bénévoles, ni un membre désactivé). */
  get responsibleOptions(): string[] {
    return this.responsibleOptionsCache;
  }

  /** Responsable global d'une activité : « À définir » et les membres actifs. */
  get globalResponsibleOptions(): string[] {
    return this.globalResponsibleOptionsCache;
  }

  /**
   * Choix d'une liste « Responsable » d'une tâche ou d'un « À faire » : les mêmes que `responsibleOptions`, chaque membre
   * avec l'identité de sa personne (tableau gardé tant que la saison affichée ne change pas).
   */
  get responsibleChoices(): PersonChoice[] {
    return this.responsibleChoicesCache;
  }

  /** Choix du responsable global d'une activité ou du référent d'une entrée administrative (« À définir » et membres). */
  get globalResponsibleChoices(): PersonChoice[] {
    return this.globalResponsibleChoicesCache;
  }

  /**
   * Clé d'un responsable dans une liste native : la personne quand elle est connue (`p12`), sinon le nom seul
   * (`nÀ définir` ; `n` : aucun). Deux choix n'ont la même clé que s'ils désignent la même personne, ou le même nom
   * sans personne.
   */
  choiceKey(name: string | null | undefined, personId: number | null | undefined): string {
    return personId != null ? `p${personId}` : `n${name ?? ''}`;
  }

  /**
   * Le responsable enregistré figure parmi les choix (même personne, ou même nom sans personne) ; sinon, une option de
   * secours le montre (membre désactivé, d'une autre saison, nom seul).
   */
  offersChoice(choices: PersonChoice[], name: string | null | undefined, personId: number | null | undefined): boolean {
    const key = this.choiceKey(name, personId);
    return choices.some((c) => this.choiceKey(c.name, c.personId) === key);
  }

  /** Choix d'une liste native retrouvé par sa clé ; l'option de secours (clé non proposée) rend le responsable enregistré. */
  choiceOf(choices: PersonChoice[], key: string, current: PersonChoice): PersonChoice {
    return choices.find((c) => this.choiceKey(c.name, c.personId) === key) ?? current;
  }

  /** trackBy des choix de responsable */
  readonly trackChoice = (_index: number, c: PersonChoice): string => this.choiceKey(c.name, c.personId);

  /** trackBy des *ngFor : les lignes existantes (et une saisie en cours) sont conservées lors d'un rechargement. */
  trackById(_index: number, item: { id?: number }): number | undefined {
    return item.id;
  }

  // ===== Fonctions d'affichage communes (tâches, dates, responsables) =====

  /** Activité d'une tâche. */
  eventOf(task: PlanningTask): AssociationEvent | undefined {
    return this.dashboard?.events.find((e) => e.id === task.eventId);
  }

  /**
   * Date de la tâche recalculée pendant la saisie (comme le serveur) : date fixe si une date exacte a été choisie, sinon
   * Jour J + décalage en jours, semaines ou mois (mois : même jour, ou dernier jour du mois s'il n'existe pas).
   */
  computeTaskDate(task: Partial<PlanningTask>): string | null {
    if (task.fixedDate) {
      return task.fixedDate;
    }
    const dateJ = this.dashboard?.events.find((e) => e.id === task.eventId)?.dateJ;
    return dateJ ? computeTaskDate(dateJ, task.offsetValue, task.offsetUnit) : task.taskDate ?? null;
  }

  /** Responsable non défini (mis en évidence). */
  isUnassigned(responsible?: string): boolean {
    return !responsible || responsible.trim() === '' || responsible.trim().toLowerCase() === 'à définir';
  }

  /** Date de la tâche dépassée (une tâche faite ou annulée n'est jamais en retard). */
  isLate(task: PlanningTask): boolean {
    return !isTaskClosed(task) && !!task.taskDate && task.taskDate < todayIso();
  }

  /** « Aujourd'hui », « Demain », « Dans 5 j » */
  relativeDay(date: string): string {
    return relativeDayLabel(date, todayIso());
  }

  /** Tous les utilisateurs connectés sont membres de l'association : ajout et modification pour tous. */
  get canEditTodos(): boolean {
    return !!this.me && !this.readOnlyView && !this.readOnlyBlocked;
  }

  // ===== Présences : membres, bénévoles et seuils de couleur =====

  /** Membres actifs, membres désactivés et bénévoles de la saison (calculés dans applyDashboard) */
  private regularMembersCache: MemberRow[] = [];
  private inactiveMembersCache: MemberRow[] = [];
  private volunteerMembersCache: MemberRow[] = [];
  /** Noms des membres désactivés de la saison affichée, tels qu'ils se comparent (sans la casse ni les espaces de bord) */
  private inactiveKeys = new Set<string>();
  /** Seuils de présence (% du nombre de membres), modifiables par les administrateurs */
  thresholds = { membersWarnPct: 75, membersAlertPct: 50, fdfWarnPct: 85, fdfAlertPct: 75 };
  /** Niveau de couleur de « Total Membres présents » par événement : '' | 'warn' | 'alert' */
  presenceLevels: { [eventId: number]: '' | 'warn' | 'alert' } = {};
  private readonly eventThresholdWrites = new Set<number>();

  /**
   * Même règle pour le tableau des présences et les réglages : une surcharge complète prime, sinon la FDF
   * se reconnaît à son nom seul, sans tenir compte de la casse ni des espaces de bord.
   */
  effectivePresenceThresholds(event: Pick<EventColumn, 'name' | keyof PresenceThresholdOverride>):
    { warn: number; alert: number; source: 'event' | 'fdf' | 'default' } {
    if (event.presenceWarnPct != null && event.presenceAlertPct != null) {
      return { warn: event.presenceWarnPct, alert: event.presenceAlertPct, source: 'event' };
    }
    return event.name.trim().toUpperCase() === 'FDF'
      ? { warn: this.thresholds.fdfWarnPct, alert: this.thresholds.fdfAlertPct, source: 'fdf' }
      : { warn: this.thresholds.membersWarnPct, alert: this.thresholds.membersAlertPct, source: 'default' };
  }

  canEditEventPresenceThresholds(eventId: number): boolean {
    return this.isAdmin && !this.accountLeft && this.canEditSeason && !this.dashboardSeasonChanging
      && !this.eventThresholdWrites.has(eventId);
  }

  saveEventPresenceThresholds(eventId: number, thresholds: PresenceThresholdOverride): Observable<EventColumn> | undefined {
    const seasonId = this.season?.id;
    if (!this.canEditEventPresenceThresholds(eventId) || !this.dashboard?.events.some((event) => event.id === eventId)) {
      return;
    }
    const username = this.me?.username;
    this.eventThresholdWrites.add(eventId);
    return this.api.updateEventPresenceThresholds(eventId, thresholds).pipe(
      tap((event) => {
        if (this.accountLeft || this.me?.username !== username || this.readOnlyView) {
          return;
        }
        const dashboard = this.dashboard;
        if (!this.dashboardSeasonChanging && dashboard?.season?.id === seasonId && dashboard) {
          const apply = <T extends PresenceThresholdOverride & { id?: number }>(entry: T): T => entry.id === event.id
            ? { ...entry, presenceWarnPct: event.presenceWarnPct, presenceAlertPct: event.presenceAlertPct }
            : entry;
          this.applyDashboard({
            ...dashboard,
            events: dashboard.events.map(apply),
            memberMatrix: { ...dashboard.memberMatrix, events: dashboard.memberMatrix.events.map(apply) }
          });
        }
        // Relit la saison demandée (pas forcément celle de l'écriture) et périme les lectures parties avant le PUT.
        this.loadDashboard();
      }),
      finalize(() => this.eventThresholdWrites.delete(eventId))
    );
  }

  /** Membres actifs de l'association (lignes du haut du tableau des présences) : eux seuls font l'effectif des seuils. */
  get regularMembers(): MemberRow[] {
    return this.regularMembersCache;
  }

  /** Membres désactivés (tout en bas du tableau des présences : lisibles, plus modifiables, plus comptés). */
  get inactiveMembers(): MemberRow[] {
    return this.inactiveMembersCache;
  }

  /**
   * Ce nom est celui d'un membre désactivé de la saison affichée : là où il est encore responsable, son nom reste,
   * suivi de « (désactivé) » — à l'écran seulement.
   */
  isInactiveMember(name?: string | null): boolean {
    return this.inactiveKeys.size > 0 && this.inactiveKeys.has(memberKey(name));
  }

  /** Nom d'un responsable dans une liste native : « Alix (désactivé) » pour un membre désactivé. */
  personLabel(name?: string | null): string {
    return this.isInactiveMember(name) ? `${name} (désactivé)` : name ?? '';
  }

  /** Bénévoles (participants supplémentaires, en bas du tableau des présences). */
  get volunteerMembers(): MemberRow[] {
    return this.volunteerMembersCache;
  }

  /** Total membres présents < seuil orange → orange ; < seuil rouge → rouge (seuils propres à la FDF). */
  private computePresenceLevels(): void {
    const levels: { [eventId: number]: '' | 'warn' | 'alert' } = {};
    const total = this.regularMembersCache.length;
    for (const ev of this.dashboard?.memberMatrix.events ?? []) {
      if (total === 0) {
        levels[ev.id] = '';
        continue;
      }
      const pct = ((this.dashboard!.memberMatrix.totalMembersPresentByEvent[ev.id] || 0) / total) * 100;
      const { warn, alert } = this.effectivePresenceThresholds(ev);
      levels[ev.id] = pct < alert ? 'alert' : pct < warn ? 'warn' : '';
    }
    this.presenceLevels = levels;
  }

  /** Infobulle du total des présences : « 12 / 20 membres (60 %) ». */
  presenceTitle(event: EventColumn): string {
    const total = this.regularMembersCache.length;
    const present = this.dashboard?.memberMatrix.totalMembersPresentByEvent[event.id] || 0;
    const pct = total ? Math.round((present / total) * 100) : 0;
    const { source } = this.effectivePresenceThresholds(event);
    return `${present} / ${total} membres (${pct}${NBSP}%)`
      + (source === 'event' ? ' — seuils personnalisés' : source === 'fdf' ? ' — seuils FDF' : '');
  }

  /** Lien cliquable vers le site d'une entrée (voir utils/text.ts). */
  formatUrl(url?: string | null): string {
    return formatUrl(url);
  }

  // ===== Documents SharePoint (navigateur de documents si la bibliothèque est configurée, sinon simple lien) =====

  /** Configuration de la bibliothèque SharePoint (null : non configurée ou indisponible) */
  sharePointConfig: SharePointConfig | null = null;

  /** GET /api/sharepoint/config. */
  loadSharePointConfig(): void {
    this.api.getSharePointConfig().subscribe({
      next: (c) => (this.sharePointConfig = c),
      error: () => (this.sharePointConfig = null)
    });
  }

  // ===== Commentaires (tâches, « À faire », Administratif) =====

  /** Longueur maximale d'un commentaire de tâche (identique au serveur) */
  readonly maxCommentLength = 4000;

  /** Infobulle : tous les commentaires, du plus récent au plus ancien, avec leur auteur. */
  commentTip(comments?: ItemComment[]): string | null {
    if (!comments?.length) {
      return null;
    }
    return comments.map((c) => {
      const body = c.body.length > 300 ? c.body.substring(0, 300) + '…' : c.body;
      return `${c.createdBy || 'Auteur inconnu'} (${new Date(c.createdAt).toLocaleDateString('fr-FR')}) : ${body}`;
    }).join('\n\n');
  }

  /** Compteur de commentaires d'une ligne, tel que le lit un lecteur d'écran : « 1 commentaire », « 3 commentaires ». */
  commentCountLabel(count?: number): string {
    return `${count ?? 0}${NBSP}commentaire${count === 1 ? '' : 's'}`;
  }

  /** Compteur de pièces jointes d'une tâche (texte lu et infobulle) : « 1 pièce jointe », « 3 pièces jointes ». */
  attachmentCountLabel(count?: number): string {
    return count === 1 ? `1${NBSP}pièce jointe` : `${count ?? 0}${NBSP}pièces jointes`;
  }

  // ===== Verrous d'édition des autres personnes =====

  /** Lignes en cours d'édition par d'autres personnes : « type:id » → nom affiché */
  otherLocks: { [key: string]: string } = {};
  /** Relecture des verrous des autres personnes */
  static readonly LOCK_POLL_MS = 15_000;
  /** Renouvellement du verrou de la fiche ouverte (sans renouvellement, il expire après 90 s) */
  static readonly LOCK_RENEW_MS = 30_000;

  /** Personne (autre que soi) qui édite la ligne, ou chaîne vide. */
  lockedBy(type: LockType, id?: number): string {
    return id === undefined ? '' : this.otherLocks[`${type}:${id}`] ?? '';
  }

  /** Relit les verrous ; quand une personne termine son édition, les données sont rechargées. */
  refreshLocks(): void {
    this.api.getLocks().subscribe({
      next: (locks: EditLock[]) => {
        const next: { [key: string]: string } = {};
        for (const l of locks) {
          if (!l.mine) {
            next[`${l.type}:${l.id}`] = l.displayName;
          }
        }
        const released = Object.keys(this.otherLocks).some((k) => !(k in next));
        const changed = released || Object.keys(next).some((k) => next[k] !== this.otherLocks[k]);
        if (changed) {
          this.otherLocks = next;
        }
        if (released && this.dashboard) {
          this.loadDashboard();
        }
        if (released) {
          // « À faire » relu si l'onglet est affiché (TodosService)
          this.locksReleased.next();
        }
      },
      error: () => undefined
    });
  }

  // ===== Erreurs et notifications (toast) =====

  /**
   * Message du serveur quand il explique le refus (lecture seule, fiche ouverte par quelqu'un d'autre, champ invalide…),
   * sinon ''. Un nombre n'y est pas séparé de son unité par un retour à la ligne (« 10 Mo au plus », « en 24 heures »).
   */
  serverMessage(e: HttpErrorResponse): string {
    return typeof e.error?.message === 'string' && !/^(forbidden|access denied|bad request)?$/i.test(e.error.message)
      ? keepUnits(e.error.message) : '';
  }

  /** Échec d'une lecture : rien n'était à enregistrer ; on le dit, sans relire le tableau de bord. */
  onReadError(e: HttpErrorResponse): void {
    if (e.status === 401) {
      return;
    }
    this.showToast(e.status === 0 ? 'Pas de connexion internet : données non actualisées'
      : this.serverMessage(e) || 'Les données n\'ont pas pu être chargées', AppStateService.ERROR_TOAST_MS);
  }

  /** En cas d'échec, on affiche la raison et on recharge les données pour annuler la saisie locale. */
  onWriteError(e: HttpErrorResponse): void {
    const serverMessage = this.serverMessage(e);
    if (e.status === 0) {
      // Réseau coupé : rien n'a été enregistré, et relire les données échouerait aussi
      this.showToast('Pas de connexion internet : la modification n\'a pas été enregistrée', AppStateService.ERROR_TOAST_MS);
      return;
    }
    if (serverMessage) {
      this.showToast(serverMessage, AppStateService.ERROR_TOAST_MS);
    } else if (e.status === 403) {
      this.showToast('Action réservée aux membres du bureau', AppStateService.ERROR_TOAST_MS);
    } else if (AppStateService.unreachable(e)) {
      this.showToast('Le serveur ne répond pas : la modification n\'a pas été enregistrée. Réessayez dans un instant.',
        AppStateService.ERROR_TOAST_MS);
    } else if (e.status >= 500) {
      this.showToast('Erreur du serveur : la modification n\'a pas été enregistrée. Si elle se reproduit, '
        + 'signalez-la à un administrateur.', AppStateService.ERROR_TOAST_MS);
    } else if (e.status !== 401) {
      this.showToast("La modification n'a pas pu être enregistrée", AppStateService.ERROR_TOAST_MS);
    }
    this.loadDashboard();
  }

  /**
   * Serveur injoignable ou trop lent : 502, 503 et 504 viennent du serveur d'entrée (application qui redémarre, en
   * cours de mise à jour ou qui n'a pas répondu à temps) — réessayer a un sens. Un 500, lui, est une réponse : une
   * erreur du serveur, qu'un nouvel essai reproduira sans doute.
   */
  private static unreachable(e: HttpErrorResponse): boolean {
    return e.status === 502 || e.status === 503 || e.status === 504;
  }

  /** Durée d'affichage d'un message d'erreur (plus longue : il faut avoir le temps de le lire) */
  static readonly ERROR_TOAST_MS = 6000;

  /** Minuteur du message temporaire affiché : un seul à la fois */
  private toastTimer?: ReturnType<typeof setTimeout>;

  /**
   * Affiche un message temporaire en bas de l'écran (3 s par défaut). Un message en remplace un autre, et son minuteur
   * avec lui : le même texte redit — un enregistrement refusé deux fois de suite — reste affiché sa durée entière, au
   * lieu d'être effacé par le minuteur du premier. Sur un smartphone le message tient sur plusieurs lignes : un nombre
   * n'y est jamais séparé de son unité.
   */
  showToast(msg: string, durationMs = 3000): void {
    clearTimeout(this.toastTimer);
    this.toastMessage = keepUnits(msg);
    this.toastTimer = setTimeout(() => {
      this.toastMessage = '';
    }, durationMs);
  }
}

/** Nom d'un membre tel qu'il se compare (le serveur fait de même, `MemberNames.key`) : sans la casse ni les espaces de bord. */
function memberKey(name?: string | null): string {
  return (name ?? '').trim().toLowerCase();
}
