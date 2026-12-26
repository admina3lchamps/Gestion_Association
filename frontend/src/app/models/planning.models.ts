/**
 * Types échangés avec le serveur (JSON de l'API REST, voir services/planning-api.service.ts).
 *
 * Conventions : les dates sont des chaînes ISO « AAAA-MM-JJ » (dates/heures : « AAAA-MM-JJTHH:mm:ss »),
 * les champs facultatifs (`?`) peuvent être absents ou null. Les champs `id` sont absents tant que
 * l'élément n'a pas été créé par le serveur.
 */

/** Commentaire d'une tâche, d'un élément « À faire » ou d'une entrée administrative. */
export interface ItemComment {
  id: number;
  body: string;
  /** null : commentaire repris d'une ancienne version (auteur inconnu) */
  createdBy?: string | null;
  createdAt: string;
  /** Dernière modification du texte (null : jamais modifié) */
  updatedBy?: string | null;
  updatedAt?: string | null;
  /** Auteur, bureau ou administrateurs */
  editable: boolean;
  /** Clé de l'image de profil de l'auteur (`AvatarsService.urlFor`) */
  createdByKey?: string | null;
}

/** Type d'élément commenté : tâche du planning, élément « À faire » ou entrée « Administratif ». */
export type CommentTarget = 'task' | 'todo' | 'admin';

/** Seuils propres à un événement : deux valeurs nulles héritent des réglages globaux. */
export interface PresenceThresholdOverride {
  presenceWarnPct: number | null;
  presenceAlertPct: number | null;
}

/** Activité de l'association (« événement ») : regroupe des tâches datées par rapport à son Jour J. */
export interface AssociationEvent extends PresenceThresholdOverride {
  id?: number;
  name: string;
  /** Jour J de l'activité ; les dates des tâches en sont déduites (décalage) */
  dateJ: string;
  /** Période indicative en texte libre (ex. « Octobre ») */
  periodLabel: string;
  /** Couleur des tâches dans le Gantt et de l'étiquette de l'activité */
  taskColor: string;
  /** Couleur de la tâche du Jour J, calculée par le serveur à partir de taskColor (plus foncée) */
  dayJColor: string;
  /** Responsable de l'ensemble de l'activité (« À définir » si personne) */
  globalResponsible: string;
  /**
   * Personne du responsable global, choisi dans la liste (`PersonChoice.personId`) : la pastille montre l'image du
   * compte relié à cette personne. null : « À définir », ou nom seul (initiales) — jamais déduit du nom.
   */
  globalResponsiblePersonId?: number | null;
  /** Colonne affichée dans l'onglet Présences */
  trackAttendance?: boolean;
}

/** Tâche du planning, rattachée à une activité. */
/** Pièce jointe d'une tâche (photo, PDF, document), relue par GET /api/tasks/{id}/attachments. */
export interface TaskAttachment {
  id: number;
  name: string;
  contentType: string;
  size: number;
  createdAt: string | null;
  createdBy: string | null;
}

/** Pièces jointes d'une tâche ; `enabled` : le stockage (SharePoint) est configuré, sinon rien ne peut être ajouté. */
export interface TaskAttachments {
  enabled: boolean;
  attachments: TaskAttachment[];
}

export interface PlanningTask {
  id?: number;
  eventId: number;
  /** Copies des champs de l'activité (lecture seule, fournies par le serveur pour l'affichage) */
  eventName?: string;
  dateJ?: string;
  eventTaskColor?: string;
  description: string;
  /** Décalage par rapport au Jour J (négatif : avant, borné de -9 à +9) */
  offsetValue: number;
  /** « jours », « semaines » ou « mois » */
  offsetUnit: string;
  /** Date fixe choisie au calendrier lorsqu'elle sort de la plage -9..+9 (prioritaire sur le décalage) */
  fixedDate?: string | null;
  /** Date calculée par le serveur (date fixe, ou Jour J + décalage) ; voir utils/dates.ts › computeTaskDate */
  taskDate?: string;
  /** « À faire », « En cours », « Fait » ou « Annulé » (utils/task-status.ts) */
  status: string;
  /** Nom d'un membre, « À définir » (personne) ou « All » (tout le monde) */
  responsible: string;
  /** Personne du responsable, choisi dans la liste (pastille) ; null : « À définir », « All » ou nom seul */
  responsiblePersonId?: number | null;
  /** Catégorie dans l'événement (Finances, Achats…) ; vide : « Autres » (voir utils/task-categories.ts) */
  category?: string | null;
  /** Tâche du Jour J lui-même (★, couleur dayJColor dans le Gantt) */
  dayJTask?: boolean;
  /** Création uniquement : premier commentaire */
  comment?: string | null;
  /** Commentaires, du plus récent au plus ancien */
  comments?: ItemComment[];
  /** Nombre de pièces jointes (compteur des listes ; la liste elle-même est lue à l'ouverture de la fiche) */
  attachmentCount?: number;
}

/** Colonne du tableau des présences (activité suivie). */
export interface EventColumn extends PresenceThresholdOverride {
  id: number;
  name: string;
  dateJ: string;
}

/**
 * Responsable proposé dans une liste (tâche, événement, « À faire », référent de l'Administratif) : le nom affiché, et
 * l'identité de la personne du membre (`MemberRow.personId`), que l'écran envoie au serveur avec le choix — le serveur
 * enregistre le nom de ce membre. null : « À définir », « All », aucun.
 */
export interface PersonChoice {
  name: string;
  personId: number | null;
}

/** Ligne du tableau des présences : membre de l'association ou bénévole (participant supplémentaire). */
export interface MemberRow {
  id?: number;
  name: string;
  category: 'MEMBRE' | 'BENEVOLE';
  /**
   * Membre désactivé par un administrateur (parti, ou qui a changé de rôle) : il garde ce dont il a la charge, mais
   * n'est plus proposé comme responsable, ne compte plus dans les présences, et celles-ci ne se modifient plus.
   */
  inactive?: boolean;
  /** Présence par activité : « Présent », « Absent », « Peut-être » (absent de l'objet : non renseigné) */
  attendances: { [eventId: string]: string };
  /** Personne qu'est ce membre, stable d'une saison à l'autre (image de profil du compte relié) */
  personId?: number | null;
}

/** Administration › Comptes et bureau : un membre de la saison affichée, ses comptes et ce dont il a la charge. */
export interface AdminMember {
  id: number;
  name: string;
  inactive: boolean;
  /** Noms affichés des comptes reliés à ce membre par un administrateur (mêmes comptes que `linkedAccounts`) */
  accounts: string[];
  /** Tâches de la saison dont il est responsable, faites ou non ; `openTasks` : celles qui restent à faire */
  tasks: number;
  openTasks: number;
  /** Événements de la saison dont il est responsable global */
  events: number;
  /** « À faire » non faits dont il est responsable */
  todos: number;
  /** Présences notées (présent, absent, peut-être) */
  attendances: number;
  /** Identifiant de la personne, stable d'une saison à l'autre : c'est lui qui relie un compte à ce membre */
  personId: number;
  /** Membre du bureau de cette saison, et sa fonction (null : aucune) */
  bureau: boolean;
  bureauFunction: string | null;
  /** Comptes reliés à ce membre par un administrateur ; vide pour un membre du bureau : aucun droit comptable possible */
  linkedAccounts: LinkedAccount[];
}

/** Compte relié à un membre : identifiant (en minuscules) et nom affiché. */
export interface LinkedAccount {
  username: string;
  displayName: string;
}

/** Espace bureau › Suivi (GET /api/members/bureau) : membre du bureau de la saison, sans donnée de compte. */
export interface BureauMember {
  id: number;
  personId: number;
  name: string;
  function: string | null;
  inactive: boolean;
}

/**
 * Administration › Comptes et bureau : anciennes fonctions des fiches adhérents (statut « Bureau » d'avant), en rappel, en lecture
 * seule ; masqué (`dismissed`) : la liste est vide.
 */
export interface BureauLegacy {
  dismissed: boolean;
  members: { adherentId: number; name: string; function: string | null }[];
}

/** Administration › Comptes et bureau, « Membres » : les membres d'une saison (celle d'aujourd'hui par défaut), actifs d'abord. */
export interface AdminMembers {
  seasonId: number;
  seasonLabel: string;
  members: AdminMember[];
}

/** Onglet Présences : activités suivies (colonnes) et membres (lignes), avec les totaux par activité. */
export interface MemberMatrix {
  events: EventColumn[];
  rows: MemberRow[];
  /** Membres (hors bénévoles) « Présent » par activité ; comparé aux seuils de présence */
  totalMembersPresentByEvent: { [eventId: string]: number };
  /** Membres et bénévoles « Présent » par activité */
  totalAllPresentByEvent: { [eventId: string]: number };
}

/** Entrée de l'onglet « Administratif » (compte en ligne, portail ou contact). */
export interface AdminAccount {
  id?: number;
  name: string;
  contactPerson?: string | null;
  email?: string | null;
  phone?: string | null;
  website?: string | null;
  identifier?: string | null;
  /** Transmis uniquement au bureau et aux administrateurs */
  password?: string | null;
  administrator?: string | null;
  /** Personne du référent, choisi dans la liste (pastille) ; null : aucun référent, ou nom seul */
  administratorPersonId?: number | null;
  /** Création uniquement : premier commentaire */
  comment?: string | null;
  /** Commentaires, du plus récent au plus ancien */
  comments?: ItemComment[];
  /** Propriétaire (créateur) : peut modifier l'entrée même s'il n'est que membre */
  ownerUsername?: string | null;
  ownerName?: string | null;
  /** Clé de l'image de profil du propriétaire */
  ownerKey?: string | null;
  /** L'utilisateur courant peut modifier l'entrée (calculé par le serveur) */
  editable?: boolean;
  /** Dernière modification (ISO, heure de Paris) ; null pour les entrées jamais modifiées dans l'application */
  updatedAt?: string | null;
  /** Catégorie (sous-onglet) ; le serveur renvoie toujours une catégorie (« Administratif » par défaut) */
  categoryId?: number | null;
  categoryName?: string | null;
}

/** Catégorie (sous-onglet) de l'onglet « Administratif » : Contacts, Administratif, IT, Gestion association… */
export interface AdminCategory {
  id: number;
  name: string;
}

/** Onglet « À faire » : décision à prendre ou chose à faire, avec ou sans lien avec un événement. */
export interface TodoItem {
  id?: number;
  title: string;
  /** Date de création de l'élément (modifiable) */
  todoDate?: string | null;
  /** Échéance : élément en retard si elle est dépassée et qu'il n'est pas fait */
  dueDate?: string | null;
  /** Activité liée (éventuellement d'une autre saison) */
  eventId?: number | null;
  eventName?: string | null;
  eventColor?: string | null;
  responsible?: string | null;
  /** Personne du responsable, choisi dans la liste (pastille) ; null : « À définir », aucun ou nom seul */
  responsiblePersonId?: number | null;
  /** « À faire », « En cours » ou « Fait » (affiché « Terminée »). */
  status: string;
  /** Conservé pour les anciennes versions : vrai uniquement pour « Fait ». */
  done: boolean;
  /** Création uniquement : premier commentaire */
  comment?: string | null;
  /** Commentaires, du plus récent au plus ancien */
  comments?: ItemComment[];
  createdBy?: string;
  /** Clé de l'image de profil de l'auteur (`AvatarsService.urlFor`) ; absente : ses initiales */
  createdByKey?: string | null;
  updatedAt?: string;
}

/** Lien vers un compte rendu (onglet « CR »). */
export interface CrLink {
  id?: number;
  title: string;
  /** Lien https:// (en général un lien de partage SharePoint) */
  url: string;
  /** Date de la réunion (tri et affichage) */
  meetingDate?: string | null;
  createdBy?: string;
  /** Clé de l'image de profil de l'auteur (`AvatarsService.urlFor`) ; absente : ses initiales */
  createdByKey?: string | null;
  createdAt?: string;
  /** Saison du compte rendu (absente : saison en cours) */
  seasonId?: number | null;
  /** Compte rendu épinglé par le bureau : en tête de la liste et en haut de l'Accueil */
  pinned?: boolean;
}

/** Compte rendu épinglé (GET /api/cr-links/pinned), tel que le voit la personne connectée. */
export interface PinnedCr {
  /** Épingle : une nouvelle à chaque épinglage (le bandeau fermé ne vaut que pour elle) */
  pinId: number;
  /** Le compte rendu */
  id: number;
  title: string;
  url: string;
  meetingDate?: string | null;
  /** Saison du compte rendu (absente : saison en cours) */
  seasonId?: number | null;
  /** Les membres ont été prévenus en l'épinglant (téléphone et cloche) */
  notified: boolean;
  /** Épinglé par la personne connectée : ni annonce ni notification pour elle */
  pinnedByMe: boolean;
  /** Bandeau de l'Accueil fermé par la personne connectée */
  dismissed: boolean;
}

/** Page du bloc-notes partagé (onglet « Notes »). */
export interface NotePage {
  id: number;
  sectionId: number;
  parentPageId?: number | null;
  title: string;
  body: string;
  updatedAt?: string | null;
  updatedBy?: string | null;
}

/** Section du bloc-notes partagé (onglet « Notes »), contenant ses pages. */
export interface NoteSection {
  id: number;
  name: string;
  color: string;
  pages: NotePage[];
}

/** Résultat d'un import : nombre de lignes importées par table. */
export interface ImportSummary {
  rows: { [table: string]: number };
}

/** Sauvegarde quotidienne dans SharePoint : dossier, dernière réussite, dernière erreur (administrateurs). */
export interface SharePointBackupStatus {
  /** Un site SharePoint est configuré sur le serveur */
  configured: boolean;
  /** La sauvegarde planifiée existe dans cet environnement (jamais dans celui de développement) */
  daily: boolean;
  /** Dossier des sauvegardes, à la racine de la bibliothèque `library` */
  folder: string;
  library: string;
  /** Nombre de sauvegardes gardées dans le dossier */
  keep: number;
  /** Date et heure de Paris (« 2026-11-23T03:15:00 ») */
  lastSuccessAt?: string | null;
  lastFile?: string | null;
  lastErrorAt?: string | null;
  /** Phrase écrite par le serveur, sans donnée confidentielle */
  lastError?: string | null;
  /** Nom de sauvegarde de l'installation (réglage `ORG_BACKUP_NAME` du serveur) : il nomme ses fichiers */
  backupName: string;
  /** Format de ses fichiers de sauvegarde, exigé à l'import ; donné par le serveur, jamais recomposé à partir du nom */
  backupFormat: string;
}

/**
 * Fréquence de l'export planifié de la comptabilité dans SharePoint, choisie par les administrateurs : chaque jour,
 * chaque semaine (le samedi : réglage de départ) ou chaque mois (le 1er).
 */
export type AccountingExportFrequency = 'DAILY' | 'WEEKLY' | 'MONTHLY';

/** Export planifié de la comptabilité dans SharePoint : fréquence, dossier, dernier export, dernière erreur (administrateurs). */
export interface AccountingExportStatus {
  /** Un site SharePoint est configuré sur le serveur */
  configured: boolean;
  /** L'export planifié existe dans cet environnement (jamais dans celui de développement) */
  weekly: boolean;
  /** Fréquence de l'export planifié */
  frequency: AccountingExportFrequency;
  /** Chemin du dossier des exports, depuis la racine de la bibliothèque `library` */
  folder: string;
  library: string;
  /** Nombre de classeurs gardés dans le dossier, à cette fréquence */
  keep: number;
  /** Date et heure de Paris (« 2026-12-05T01:00:00 ») */
  lastSuccessAt?: string | null;
  lastFile?: string | null;
  lastErrorAt?: string | null;
  /** Phrase écrite par le serveur, sans montant ni libellé */
  lastError?: string | null;
}

export type SignInReason = 'NO_ACCESS' | 'DENIED' | 'EXPIRED' | 'INVALID' | 'RIGHTS_UNREADABLE' | 'OTHER';

/** Connexion échouée vue par l'application ; les tentatives rapprochées d'une même origine font une seule ligne. */
export interface SignInFailure {
  id: number;
  /** Dates et heures de Paris (« 2026-12-05T01:00:00 ») */
  firstAt: string;
  lastAt: string;
  attempts: number;
  reason: SignInReason;
  reasonLabel: string;
  /** Code d'erreur, de Microsoft si possible (« AADSTS65004 ») */
  code: string;
  /** Vide : inconnu. `probable` : Microsoft ne l'a pas dit, c'est le dernier compte utilisé sur l'appareil */
  username: string;
  probable: boolean;
  ip: string;
  /** Code du pays estimé (« FR ») ; vide : inconnu */
  country: string;
  /** `hostChecked` faux : nom DNS pas encore cherché */
  host: string;
  hostChecked: boolean;
}

/** Propriétaire possible d'une entrée administrative (choix par un administrateur). */
export interface OwnerOption {
  username: string;
  displayName: string;
}

/** Message du bureau tel qu'affiché à l'utilisateur courant. */
export interface ActiveMessage {
  id: number;
  title: string;
  body?: string | null;
  startDate?: string | null;
  endDate?: string | null;
  /** Épinglé sous le bandeau (en plus de la fenêtre à l'ouverture) */
  pinned: boolean;
  /** « Ne plus afficher » coché par l'utilisateur : plus de fenêtre à l'ouverture */
  popupDismissed: boolean;
  /** Message épinglé fermé par l'utilisateur */
  pinDismissed: boolean;
  /** Dans ses dates d'affichage aujourd'hui (sinon : terminé, conservé dans l'historique) */
  current: boolean;
}

/** Message du bureau (gestion). */
export interface UserMessage {
  id?: number;
  title: string;
  body?: string | null;
  startDate?: string | null;
  endDate?: string | null;
  pinned: boolean;
  createdBy?: string;
  /** Clé de l'image de profil de l'auteur (`AvatarsService.urlFor`) ; absente : ses initiales */
  createdByKey?: string | null;
  createdAt?: string;
  /** ACTIVE (affiché aujourd'hui), UPCOMING (à venir) ou EXPIRED (terminé) */
  state?: 'ACTIVE' | 'UPCOMING' | 'EXPIRED';
}

/** Réponse de GET /api/dashboard : toutes les données d'une saison, rechargées après chaque modification. */
export interface DashboardResponse {
  season: Season;
  events: AssociationEvent[];
  tasks: PlanningTask[];
  memberMatrix: MemberMatrix;
  adminAccounts: AdminAccount[];
}

/** Profil de visualisation (un administrateur peut voir l'application comme le bureau ou un membre). */
export type Profile = 'ADMIN' | 'BUREAU' | 'MEMBRE';

/** Galerie photos : taille des vignettes, de la plus petite à la plus grande */
export type PhotoSize = 'xsmall' | 'small' | 'large' | 'xlarge';

/** Préférences d'apparence propres à un type d'appareil (ordinateur ou smartphone) pour un utilisateur. */
export interface DeviceAppearance {
  dark?: boolean;
  /** Couleurs des événements : `false` les remplace par les gris du thème (classe `no-event-colors` sur <html>) ; absent : affichées */
  eventColors?: boolean;
  density?: UiDensity;
  closeMode?: UiCloseMode;
  fontScale?: number;
  detailNav?: UiDetailNav;
  detailSwipe?: boolean;
  /** Smartphone : onglets d'une rubrique en barre défilante ou en menu (bouton ☰) */
  subNav?: UiSubNav;
  /** Galerie photos : taille des vignettes choisie dans l'écran Photos (absente : taille par défaut) */
  photoSize?: PhotoSize;
  /** Animations : « on » (toujours jouées) ou « reduced » (toujours réduites) ; absent : réglage de départ, « Activées » — sauf `motionAuto` (`utils/motion.ts`) */
  motion?: UiMotion;
  /** Animations : « Automatique » choisi par la personne (suit le réglage de l'appareil) ; n'accompagne jamais `motion` */
  motionAuto?: boolean;
  /** Accueil : blocs de la colonne 1 puis de la colonne 2 (identifiants de `utils/home-layout.ts`) ; absent : disposition d'origine */
  homeLayout?: string[][];
  /** Accueil : nombre de lignes montrées dans un bloc (identifiant → 1 à 30, `utils/home-layout.ts`) ; bloc absent : nombre d'origine */
  homeRows?: { [block: string]: number };
  /** Ordinateur seulement : menu latéral rangé par la personne (absent : organisation réglée par les administrateurs) ; `utils/nav-personal.ts` */
  navLayout?: { order: string[]; moves: { [tabKey: string]: string } };
}

/** Compte déjà connecté sur cet appareil (basculement instantané sans repasser par Microsoft). */
export interface ConnectedAccount {
  username: string;
  displayName: string;
  role: string;
  avatar?: string | null;
  current: boolean;
}

/** Utilisateur connecté (GET /api/me). */
export interface CurrentUser {
  username: string;
  displayName: string;
  /** Droits effectifs, selon le profil de visualisation choisi */
  member: boolean;
  bureau: boolean;
  admin: boolean;
  /** Compte administrateur (admin@…), quel que soit le profil affiché */
  adminAccount: boolean;
  profile: Profile | null;
  /** Administrateur affichant l'application comme cette personne (consultation seule) */
  viewAsUser?: { username: string; displayName: string } | null;
  /** Thème personnel enregistré pour Ordinateur */
  desktopAppearance?: DeviceAppearance | null;
  /** Thème personnel enregistré pour Smartphone */
  mobileAppearance?: DeviceAppearance | null;
  /** Comptes connectés sur cet appareil */
  accounts?: ConnectedAccount[];
}

/** Personne proposée dans « Vue : Membre › … » (administrateurs) */
export interface ViewAsUser {
  username: string;
  displayName: string;
  memberName?: string | null;
}

/** Modification enregistrée dans l'historique (onglet Historique, administrateurs). */
export interface ChangeEntry {
  id: number;
  createdAt: string;
  username: string;
  displayName: string;
  /** Clé de l'image de profil du compte */
  avatarKey?: string | null;
  /** Libellé (« Modification de la tâche … ») ; l'onglet d'origine en est déduit (utils/change-tabs.ts) */
  label: string;
  /** Modification déjà annulée (identifiant de l'annulation) */
  revertedById?: number | null;
  /** Cette entrée est l'annulation de la modification indiquée */
  revertOfId?: number | null;
  /** Annulation réservée au bureau */
  requiresBureau: boolean;
  /** Nombre de lignes ajoutées, modifiées et supprimées en base */
  inserts: number;
  updates: number;
  deletes: number;
  /** Détail lisible des changements (affiché en dépliant la ligne) */
  details: string[];
}

/** Ancienne fiche proposée à la purge : nature des champs à effacer, jamais leur contenu. */
export interface PrivacyPurgeProposal {
  token: string;
  id: number;
  season: string;
  name: string;
  personId?: number | null;
  /** Sans activité : adhérent de l'association. */
  activity?: string | null;
  categories: string[];
  historyOnly: boolean;
}

/** Saison du planning : du 1er août de startYear au 31 juillet de l'année suivante. */
export interface Season {
  id: number;
  startYear: number;
  label: string;
  startDate: string;
  endDate: string;
  /** false : saison terminée, conservée en consultation seule */
  editable: boolean;
  /** Dernière saison créée (base de la préparation de la saison suivante) */
  latest: boolean;
  /** saison contenant la date du jour */
  current: boolean;
}

/**
 * Identité de l'association qui utilise l'application : réglage des administrateurs (Administration › Identité), sinon
 * configuration du serveur (ORG_NAME, ORG_SHORT_NAME…). Nom complet, sigle, nom de l'application, année de création
 * (null : non affichée), boîte d'envoi des e-mails, domaine des comptes Microsoft 365, texte d'accueil et numéro du
 * logo choisi par les administrateurs (0 : logo d'origine ; paramètre « v » des adresses d'images).
 */
export interface Organization {
  name: string;
  shortName: string;
  appName: string;
  since: number | null;
  mailSender: string;
  tenantDomain: string;
  welcome: string;
  logoVersion: number;
}

/** Textes de l'identité réglés par les administrateurs (vide : pas de réglage, la configuration s'applique). */
export interface OrganizationCustom {
  name: string;
  shortName: string;
  appName: string;
  since: string;
  /** Année de création masquée dans « À propos » */
  sinceHidden: boolean;
  welcome: string;
}

/**
 * Formulaire « Identité de l'association » (GET /api/settings/organization, administrateurs) : réglages enregistrés,
 * valeurs de la configuration — celles d'un champ laissé vide ; appName et welcome vides : ils suivent le sigle et le
 * nom — et numéro du logo choisi.
 */
export interface OrganizationIdentity {
  custom: OrganizationCustom;
  configured: { name: string; shortName: string; appName: string; since: number | null; welcome: string };
  logoVersion: number;
}

/** Réponse d'une modification de l'identité : formulaire à jour et réglages communs à appliquer. */
export interface OrganizationIdentityResult {
  identity: OrganizationIdentity;
  settings: AppSettings;
}

/** Paramètres généraux de l'application */
export interface AppSettings {
  sharepointUrl: string;
  /** Identité de l'association (ignorée par PUT /api/settings : elle se règle par /api/settings/organization) */
  organization?: Organization;
  /** Total membres présents < membersWarnPct % → orange ; < membersAlertPct % → rouge */
  membersWarnPct: number;
  membersAlertPct: number;
  /** Seuils propres à la FDF */
  fdfWarnPct: number;
  fdfAlertPct: number;
  /** Sous-rubriques (« planning:todo », « bureau:gym ») masquées par les administrateurs (toujours visibles pour eux) */
  hiddenNav?: string[];
  /** Sous-rubriques masquées sur smartphone (celles de l'ordinateur tant que ce réglage n'a pas été fait) */
  hiddenNavMobile?: string[];
  /** Chacun peut choisir son apparence (sinon : administrateurs uniquement) */
  uiUserChoice?: boolean;
  /** Modifications bloquées pour tous sauf les administrateurs */
  readOnlyMode?: boolean;
  /** Envoi des e-mails récapitulatifs activé */
  mailEnabled?: boolean;
  /** Densité de l'affichage et fermeture des fenêtres sur smartphone (par défaut pour tous) */
  uiDensity?: UiDensity;
  uiCloseMode?: UiCloseMode;
  /** Taille du texte, en % (100 = normale) */
  uiFontScale?: number;
  /** Fiches : flèches précédent / suivant en haut, sur les côtés de la fenêtre, ou aucune flèche */
  uiDetailNav?: UiDetailNav;
  /** Fiches : passage à l'élément précédent / suivant par glissement gauche / droite */
  uiDetailSwipe?: boolean;
  /** Ordre des rubriques (« planning ») et sous-rubriques (« planning:board ») choisi par les administrateurs */
  navOrder?: string[];
  /** Ordre des menus et onglets sur smartphone (celui de l'ordinateur tant que ce réglage n'a pas été fait) */
  navOrderMobile?: string[];
  /** Rapport hebdomadaire d'utilisation envoyé aux administrateurs */
  adminReportEnabled?: boolean;
  /** Messagerie instantanée ouverte aux membres (désactivable par les administrateurs) */
  chatEnabled?: boolean;
  /** Conversations à deux et groupes autorisés (sinon : fil commun « Association » seulement) */
  chatPrivateEnabled?: boolean;
  /** Onglets présentant le tableau avant la liste, par appareil. */
  boardFirst?: string[];
  boardFirstMobile?: string[];
  boardOrder?: { device: 'desktop' | 'mobile'; key: string; first: boolean };
  /** Dossier de la galerie photos dans SharePoint, sous le dossier racine des documents (« Photos », « Médias/Photos ») */
  photosFolder?: string;
  /** Présentation de la galerie : albums par activité (« immich ») ou fil par jour (« google ») */
  photoLayout?: 'immich' | 'google';
  /** Taille des miniatures de la galerie sur smartphone */
  photoThumbsMobile?: 'small' | 'large' | 'xlarge';
  /** Sauvegarde quotidienne dans SharePoint activée (Administration › Sauvegarde) */
  backupSharepointEnabled?: boolean;
  /** Export planifié de la comptabilité dans SharePoint activé (Administration › Sauvegarde) */
  accountingExportEnabled?: boolean;
  /** Fréquence de cet export (absente : chaque semaine) */
  accountingExportFrequency?: AccountingExportFrequency;
  /** Connexions échouées (Administration › Sécurité) : durée de conservation, en mois, et alerte par e-mail */
  signInRetentionMonths?: number;
  signInAlertEnabled?: boolean;
  festivalEnabled?: boolean;
  /**
   * Lecture seulement : comptabilité (Espace bureau › Comptabilité) ouverte au bureau — son onglet est affiché sur un
   * appareil au moins ; fermée : administrateurs seuls. Elle se règle par `navMask` sur l'onglet « bureau:accounting ».
   */
  accountingEnabled?: boolean;
  /** Écriture seulement : un onglet masqué ou réaffiché sur un appareil (le serveur part de sa liste, pas de celle de l'écran) */
  navMask?: { device: 'desktop' | 'mobile'; key: string; hidden: boolean };
  /** Libellés choisis par les administrateurs pour des menus (« planning ») et des onglets (« resources:stocks ») */
  navLabels?: { [key: string]: string };
  /** Onglets affichés dans un autre menu que le leur (clé de l'onglet → menu), sur ordinateur puis sur smartphone */
  navMenus?: { [tabKey: string]: string };
  navMenusMobile?: { [tabKey: string]: string };
  /** Écriture seulement : libellé d'un menu ou d'un onglet (vide : libellé d'origine) */
  navLabel?: { key: string; label: string };
  /**
   * Écriture seulement : un menu déplacé dans son groupe, ou un onglet déplacé dans un menu (`menu`), devant `before`
   * (null : à la fin). Un changement à la fois : le serveur l'applique à l'organisation enregistrée.
   */
  navMove?: { device: 'desktop' | 'mobile'; key: string; menu: string | null; before: string | null };
  /** Écriture seulement : organisation d'origine des menus d'un appareil */
  navReset?: { device: 'desktop' | 'mobile' };
}

/** Un choix dans le catalogue des liens internes, sans le contenu de la fiche. */
export interface ChatLinkTarget {
  id: number;
  label: string;
  sub: string | null;
  seasonId: number | null;
}

/** Messagerie : pièce jointe d'un message. */
export interface ChatAttachment {
  /** PHOTOS : photos de la galerie, `text` = leurs identifiants séparés par des virgules, `title` = « 3 photos » */
  kind: 'POLL' | 'MESSAGE' | 'FILE' | 'PHOTOS' | 'LINK';
  /** Type de la fiche liée (LINK) */
  target?: FavoriteKind | null;
  /** Sondage, message du bureau ou fiche partagée */
  id?: number | null;
  /** Titre du sondage ou du message, nom du document */
  title: string;
  /** Texte du message du bureau */
  text?: string | null;
  /** Adresse du document (https://…) */
  url?: string | null;
}

/** Messagerie : pièce jointe à l'envoi (le serveur relit le titre du sondage ou du message). */
export interface ChatAttachmentRequest {
  kind: ChatAttachment['kind'];
  target?: FavoriteKind;
  id?: number;
  /** Photos de la galerie partagées (1 à 10) */
  ids?: number[];
  name?: string;
  url?: string;
}

/** Messagerie : personne à qui écrire, ou participant d'une conversation. */
export interface ChatPerson {
  username: string;
  name: string;
  /** Clé de l'image de profil du compte */
  key?: string | null;
}

/** Messagerie : message d'une conversation (`image` : une photo est jointe, servie par /api/chat/messages/{id}/image). */
export interface ChatMessage {
  id: number;
  sender: string;
  senderName: string;
  /** Clé de l'image de profil de l'expéditeur */
  senderKey?: string | null;
  body: string;
  image: boolean;
  createdAt: string;
  mine: boolean;
  attachment?: ChatAttachment | null;
}

/** Messagerie : fil commun (GENERAL), conversation à deux (DIRECT) ou groupe (GROUP). */
export interface ChatConversation {
  id: number;
  kind: 'GENERAL' | 'DIRECT' | 'GROUP';
  title: string;
  members: ChatPerson[];
  /** Groupe géré par la personne connectée (nom, participants, suppression) */
  canManage: boolean;
  last?: ChatMessage | null;
  unread: number;
  activityAt: string;
}

/** Messagerie : messages d'une conversation (page, ou nouveaux messages d'une relève). */
export interface ChatMessagePage {
  messages: ChatMessage[];
  hasMore: boolean;
  /** Messages supprimés parmi ceux déjà affichés */
  deletedIds: number[];
  /** Dernier message lu par tous les autres participants (absent pour le fil commun) */
  seenUpTo?: number | null;
}

/** Disposition des flèches précédent / suivant dans les fiches */
export type UiDetailNav = 'top' | 'sides' | 'none';

/** Informations sur le logiciel dans « À propos ». */
export interface AppVersion {
  version: string;
  environment?: string;
  author?: string;
  sourceUrl?: string;
}

/** Menu « Mon compte » */
export interface UserProfile {
  username: string;
  displayName: string;
  /** Nom du compte Microsoft 365 (affiché dans « Mon compte » s'il diffère du nom choisi par un administrateur) */
  microsoftName?: string | null;
  role: string;
  /** Image du compte (data URL) ; null : initiales affichées */
  avatar?: string | null;
  /** Connexion précédente et dernière activité (date/heure ISO) */
  previousLogin?: string | null;
  lastSeen?: string | null;
}

/** Notifications par e-mail (récapitulatif) */
export type MailFrequency = 'NEVER' | 'DAILY' | 'WEEKLY' | 'MONTHLY';

/** Préférences d'e-mail récapitulatif de l'utilisateur connecté (Paramètres › E-mails). */
export interface MailNotifications {
  frequency: MailFrequency;
  /** Adresse d'envoi : Microsoft 365 (entra), saisie par la personne (user) ou par un administrateur (admin) */
  externalEmail: string | null;
  externalEmailSource: 'entra' | 'user' | 'admin' | null;
  /** Envoi des e-mails activé par les administrateurs (sinon aucun e-mail n'est envoyé) */
  mailEnabled: boolean;
}

/** Densité de l'affichage : compacte, ou « confort » (plus d'espace autour des éléments) */
export type UiDensity = 'compact' | 'comfort';
/** Réglage « Animations » de Paramètres › Apparence, quand il ne suit pas le système (`utils/motion.ts`) */
export type UiMotion = 'on' | 'reduced';
/** Smartphone : fermeture des fenêtres par la croix en bas de l'écran, par glissement, ou les deux */
export type UiCloseMode = 'both' | 'cross' | 'swipe';
/** Smartphone, onglets d'une rubrique : barre défilante (« tabs ») ou bouton ☰ qui déroule leur liste (« menu ») */
export type UiSubNav = 'tabs' | 'menu';

/** Ligne verrouillable (fiche détaillée ouverte). */
export type LockType = 'task' | 'event' | 'member' | 'admin' | 'todo' | 'adherent' | 'festival_admin';

/** Verrou d'édition : « En cours d'édition par … ». */
export interface EditLock {
  type: LockType;
  id: number;
  /** Personne qui édite la ligne */
  displayName: string;
  /** Verrou posé par l'utilisateur connecté (fiche ouverte sur cet appareil ou un autre) */
  mine: boolean;
}

/** « Mes tâches » : tâches non terminées (saison en cours) du membre relié au compte connecté. */
export interface MyTasks {
  /** Nom de membre relié au compte (null : inconnu ou « pas dans la liste ») */
  memberName: string | null;
  /** Personne de ce membre (`AvatarsService.urlFor`), null sans membre relié */
  memberPersonId?: number | null;
  /** Fenêtre « Mes tâches à venir » à l'ouverture de l'application (choix du compte). */
  startupWindow?: boolean;
  tasks: PlanningTask[];
}

/** Paramètres › Comptes et membres : lien entre un compte Microsoft 365 et un membre de l'association. */
export interface AccountLink {
  username: string;
  displayName: string;
  /** Clé de l'image de profil du compte */
  key?: string | null;
  lastSeen?: string | null;
  /**
   * Membre de la saison en cours relié au compte ; à relier de nouveau (`needsRelink`) : dernier nom enregistré ;
   * null avec un lien confirmé : « pas membre de l'association »
   */
  memberName?: string | null;
  /** Personne reliée (identifiant enregistré : `MemberChoice.personId`) */
  personId?: number | null;
  /** Un lien est enregistré, quel qu'il soit */
  linked: boolean;
  /** Lien confirmé qui ne désigne plus aucun membre de la saison en cours : à relier de nouveau */
  needsRelink?: boolean;
  /**
   * admin : confirmé par un administrateur ; user : ancien choix de la personne, jamais confirmé — sans effet, affiché
   * comme non relié ; none : aucun lien
   */
  status: 'admin' | 'user' | 'none';
  confirmedBy?: string | null;
  externalEmail?: string | null;
  externalEmailSource?: 'entra' | 'user' | 'admin' | null;
  mailFrequency?: MailFrequency;
}

/** Paramètres › Comptes et membres : membres de la saison en cours et comptes connus. */
export interface MemberLinks {
  members: string[];
  /** Membres de la saison en cours qu'un compte peut désigner : `personId` est la valeur envoyée pour le relier */
  choices: MemberChoice[];
  accounts: AccountLink[];
}

/** Membre de la saison en cours proposé dans « Comptes et membres ». */
export interface MemberChoice {
  personId: number;
  memberId: number;
  name: string;
  inactive: boolean;
}

/** Bibliothèque SharePoint de l'association (sinon : simple lien vers le site SharePoint). */
export interface SharePointConfig {
  /** Bibliothèque configurée sur le serveur : navigateur de documents intégré */
  enabled: boolean;
  rootLabel?: string | null;
  webUrl?: string | null;
}

/** Fichier ou dossier SharePoint. */
export interface SharePointItem {
  id: string;
  name: string;
  folder: boolean;
  size?: number | null;
  lastModified?: string | null;
  lastModifiedBy?: string | null;
  webUrl?: string | null;
  childCount?: number | null;
  /** Résultats de recherche uniquement : dossier parent (chemin depuis la racine de la bibliothèque) */
  path?: string | null;
}

/** Contenu d'un dossier SharePoint ; `breadcrumb` : fil d'Ariane de la racine jusqu'au dossier. */
export interface SharePointFolder {
  path: string;
  breadcrumb: { name: string; path: string }[];
  items: SharePointItem[];
}

/**
 * Adhérent de l'association pour une saison (onglet Adhérents), avec sa cotisation.
 * Coordonnées, cotisation et commentaire : visibles et modifiables par le bureau uniquement (null pour les autres membres).
 */
export interface Adherent {
  id?: number;
  seasonId?: number;
  lastName: string;
  firstName?: string | null;
  email?: string | null;
  phone?: string | null;
  /** Cotisation de la saison payée */
  feePaid?: boolean | null;
  /** Date du paiement (AAAA-MM-JJ), mise automatiquement quand la cotisation est cochée */
  feePaidAt?: string | null;
  /** Montant payé en euros */
  feeAmount?: number | null;
  comment?: string | null;
  updatedAt?: string | null;
  updatedBy?: string | null;
  /** Statut : simple adhérent, membre actif ou membre du bureau (visible de tous les membres) */
  role?: AdherentRole | null;
  /** Fonction au bureau (« Président·e », « Trésorier·e »…), uniquement pour le statut BUREAU */
  bureauFunction?: string | null;
  /**
   * Membre de l'association auquel le bureau a relié l'adhérent (identité de sa personne, `MemberRow.personId`) : la
   * pastille montre l'image du compte relié à cette personne par un administrateur. Jamais déduit du nom ni de
   * l'adresse. null : aucun lien (initiales).
   */
  personId?: number | null;
  /** Nom de ce membre (lu par le serveur, par l'identité de la personne) ; seulement en lecture */
  personName?: string | null;
}

/** Statut d'un adhérent dans l'association */
export type AdherentRole = 'ADHERENT' | 'MEMBRE' | 'BUREAU';

/** Article de l'onglet « Stocks » (quantités, seuil d'alerte et suivi des prêts). */
export type StockReferenceKind = 'locations' | 'units';

export interface FestivalParticipant {
  id: number;
  memberId: number | null;
  name: string;
  organization: string;
  role: string;
}

export interface FestivalEdition {
  seasonId: number;
  editable: boolean;
  participants: FestivalParticipant[];
  members: { id: number; name: string }[];
}

/** Listes de choix des participants de la fête (Fête patronale › Participants), gérées par le bureau. */
export type FestivalReferenceKind = 'organizations' | 'roles';

/**
 * Fiche de l'Administratif de la fête (mêmes champs que l'Administratif, `comment` simple au lieu des commentaires) ;
 * `password` n'est transmis qu'au bureau et aux administrateurs.
 */
export interface FestivalAdminEntry {
  id?: number;
  name: string;
  contactPerson?: string | null;
  email?: string | null;
  phone?: string | null;
  website?: string | null;
  identifier?: string | null;
  password?: string | null;
  administrator?: string | null;
  /** Personne du référent, choisi dans la liste (pastille) ; null : aucun référent, ou nom seul */
  administratorPersonId?: number | null;
  comment?: string | null;
  displayOrder?: number | null;
  ownerUsername?: string | null;
  ownerName?: string | null;
  /** Clé de l'image de profil du propriétaire */
  ownerKey?: string | null;
  updatedAt?: string | null;
  /** L'utilisateur courant peut modifier la fiche (calculé par le serveur) */
  editable?: boolean;
  categoryId?: number | null;
  categoryName?: string | null;
}

/** Catégorie de l'Administratif de la fête (nombre de fiches calculé par le serveur). */
export interface FestivalAdminCategory {
  id: number;
  name: string;
  displayOrder?: number;
  entryCount?: number;
}

export interface StockItem {
  id: number;
  name: string;
  category: string;
  /** Sous-catégorie facultative (ex. « Boissons alcoolisées » dans « Boissons ») */
  subcategory: string;
  quantity: number;
  unit: string;
  minQuantity: number;
  location: string;
  borrowedBy: string;
  borrowedSince?: string | null;
  notes: string;
  updatedAt?: string | null;
  updatedBy?: string | null;
  lowStock: boolean;
  /** Place choisie par glisser-déposer (absente : ordre par catégorie puis nom) */
  displayOrder?: number | null;
}

export interface StockItemPayload {
  name?: string;
  category?: string;
  subcategory?: string;
  quantity?: number;
  unit?: string;
  minQuantity?: number;
  location?: string;
  borrowedBy?: string;
  borrowedSince?: string | null;
  notes?: string;
}

/** Notifications de l'application Android : types activés par la personne et nombre d'appareils enregistrés. */
export interface PushPreferences {
  kinds: { id: string; label: string; enabled: boolean }[];
  devices: number;
  /** Le serveur peut envoyer le signal « push » (Firebase configuré) */
  pushAvailable: boolean;
  /** Au moins un appareil de la personne reçoit les notifications immédiatement (push) */
  instant: boolean;
}

/** Mode de paiement d'une cotisation de la Gym */
export type GymPaymentMode = 'CHEQUE' | 'VIREMENT' | 'CHEQUE_VACANCES' | 'ESPECES' | 'AUTRE';

export interface GymActivity {
  id: number;
  name: string;
  displayOrder: number;
  active: boolean;
  legacyStorage: boolean;
}

export interface GymActivityPayload {
  name?: string;
  displayOrder?: number;
  active?: boolean;
}

export interface GymPayment {
  id: number;
  paidOn?: string | null;
  amount: number;
  mode: GymPaymentMode;
  note?: string | null;
}

/** Participant de la Gym pour une saison (onglet « Gym », réservé au bureau). */
export interface GymParticipant {
  id: number;
  lastName: string;
  firstName: string;
  phone?: string | null;
  email?: string | null;
  address?: string | null;
  city?: string | null;
  birthDate?: string | null;
  /** Bulletin d'adhésion reçu */
  registrationForm: boolean;
  medicalCertificate: boolean;
  certificateDate?: string | null;
  /** Cotisation due pour la saison */
  feeDue: number;
  /** Part d'assurance / licence (UFOLEP) */
  insuranceAmount: number;
  /** Animateur : aucune cotisation attendue */
  coach: boolean;
  comment?: string | null;
  updatedAt?: string | null;
  updatedBy?: string | null;
  totalPaid: number;
  payments: GymPayment[];
}

export interface GymParticipantPayload {
  seasonId?: number;
  lastName: string;
  firstName: string;
  phone: string;
  email: string;
  address: string;
  city: string;
  birthDate: string | null;
  registrationForm: boolean;
  medicalCertificate: boolean;
  certificateDate: string | null;
  feeDue: number;
  insuranceAmount: number;
  coach: boolean;
  comment: string;
}

export interface GymSession {
  id: number;
  sessionDate: string;
  label: string;
  cancelled: boolean;
  note?: string | null;
}

export interface GymOverview {
  seasonId: number;
  activityId: number;
  activities: GymActivity[];
  editable: boolean;
  participants: GymParticipant[];
  sessions: GymSession[];
}

export interface GymImportResult {
  created: number;
  updated: number;
  payments: number;
  warnings: string[];
  overview: GymOverview;
}

/** Sondage rapide (onglet « Sondages » : choix d'une date ou vote d'équipe). */
export type PollType = 'DATE' | 'CHOICE';
export type PollVoteValue = 'YES' | 'MAYBE';

export interface PollVote {
  voterName: string;
  voteValue: PollVoteValue;
}

export interface PollOption {
  id: number;
  label: string;
  optionDate?: string | null;
  yesCount: number;
  maybeCount: number;
  myVote?: PollVoteValue | null;
  votes: PollVote[];
}

export interface Poll {
  id: number;
  title: string;
  description: string;
  pollType: PollType;
  allowMultiple: boolean;
  closed: boolean;
  winningOptionId?: number | null;
  createdBy?: string | null;
  /** Clé de l'image de profil de l'auteur */
  createdByKey?: string | null;
  createdAt?: string | null;
  updatedAt?: string | null;
  canManage: boolean;
  totalVoters: number;
  options: PollOption[];
}

export interface PollEmailRecipients {
  count: number;
  withoutEmail: string[];
}

export interface PollEmailResult {
  sent: number;
  withoutEmail: string[];
}


// ===== Galerie photos (Échanges › Photos) =====

/** Photo de la galerie : le fichier est dans SharePoint, l'application en garde l'index. */
export interface Photo {
  id: number;
  name: string;
  /** Année de début de la saison (2026 pour 2026–2027) */
  seasonYear: number;
  eventId: number | null;
  /** Nom de l'activité au moment du dépôt, ou « Autre » */
  album: string;
  kind: 'PHOTO' | 'COLLAGE' | 'VIDEO';
  caption: string;
  uploadedByName: string;
  /** Date de prise de vue (ou du fichier, ou du dépôt) : ordonne le fil */
  takenAt: string;
  width: number | null;
  height: number | null;
  size: number;
  /** Augmente à chaque retouche : change l'adresse des images mises en cache */
  revision: number;
  comments: number;
  reactions: { [emoji: string]: number };
  myReaction: string | null;
  /** Déposant ou bureau : peut modifier, retoucher, supprimer */
  editable: boolean;
  /** Dans les favoris de la personne connectée (personnels) */
  favorite: boolean;
  /** Bureau ou administrateur : peut supprimer */
  deletable: boolean;
}

export interface PhotoComment {
  id: number;
  authorName: string;
  /** Clé de l'image de profil de l'auteur */
  authorKey?: string | null;
  body: string;
  createdAt: string;
  /** Auteur du commentaire ou bureau */
  deletable: boolean;
}

export interface PhotoReaction {
  username: string;
  name: string;
  emoji: string;
}

/** Fiche d'une photo : la photo, ses commentaires (du plus ancien au plus récent) et qui a réagi. */
export interface PhotoDetail {
  photo: Photo;
  comments: PhotoComment[];
  reactions: PhotoReaction[];
}

export interface PhotoPage {
  items: Photo[];
  total: number;
}

export interface PhotoAlbum {
  seasonYear: number;
  album: string;
  eventId: number | null;
  count: number;
}

export interface PhotoFacets {
  albums: PhotoAlbum[];
  uploaders: { username: string; name: string; count: number }[];
}

/** Mois « AAAA-MM » qui a des photos (frise des dates). */
export interface PhotoMonth {
  month: string;
  count: number;
}

/** Souvenir : photos prises ces jours-ci, il y a `yearsAgo` ans. */
export interface PhotoMemory {
  yearsAgo: number;
  photos: Photo[];
}

/** Saison et ses activités, proposées au dépôt. */
export interface PhotoTarget {
  seasonYear: number;
  events: { id: number; name: string }[];
}

export interface PhotoConfig {
  enabled: boolean;
  maxBytes: number;
  maxVideoBytes: number;
  emojis: string[];
}

export interface PhotoUploadResult {
  photo: Photo;
  /** Ce contenu était déjà dans la galerie : rien n'a été déposé */
  duplicate: boolean;
}

export interface PhotoFilters {
  season: number | null;
  album: string | null;
  uploader: string | null;
  kind: 'PHOTO' | 'COLLAGE' | 'VIDEO' | null;
  q: string;
  /** Seulement mes favoris */
  favorite: boolean;
  /** Mois « AAAA-MM » à partir duquel le fil commence, vers le passé (frise des dates) */
  until: string | null;
}

/** Type d'élément que chacun peut mettre en favori (étoile) — mêmes identifiants que le serveur (FavoriteService.Kind). */
export type FavoriteKind = 'task' | 'event' | 'todo' | 'admin' | 'note' | 'minutes' | 'stock' | 'poll';

/** Ligne du bloc « Favoris » de l'Accueil. */
export interface FavoriteItem {
  kind: FavoriteKind;
  id: number;
  label: string;
  /** Précision courte : événement, catégorie, section, quantité */
  sub: string | null;
  /** Échéance (tâche, « À faire »), date de l'événement ou de la réunion */
  date: string | null;
  /** Tâche ou élément fait, sondage clos */
  done: boolean;
  /** Tâche annulée (« Annulé ») : ni faite, ni à faire, jamais en retard */
  cancelled?: boolean;
}

/** GET /api/me/favorites : `keys` remplit les étoiles (toutes saisons), `items` est le bloc (saison en cours). */
export interface Favorites {
  keys: { [kind: string]: number[] };
  items: FavoriteItem[];
}

/** Image de profil d'un compte, telle que l'annuaire la désigne (GET /api/avatars) : identifiant et version de son adresse, sans aucun nom. */
export interface AvatarEntry {
  /** Identifiant de l'image, qui est aussi la clé du compte (`…Key` des autres réponses) */
  id: string;
  v: string;
  /** Personne reliée au compte par un administrateur (null : aucune) ; entrées rangées du compte ouvert le plus récemment au plus ancien */
  person?: number | null;
}

/** Une de mes actions encore annulable (bouton « Annuler », GET /api/my-changes/last et /recent). */
export interface OwnChange {
  id: number;
  createdAt: string;
  label: string;
}

// ===== Comptabilité (Espace bureau › Comptabilité ; administrateurs, et bureau une fois qu'ils la lui ont ouverte) =====

export type AccountingAccountKind = 'BANK' | 'SAVINGS' | 'SHARES' | 'CASH' | 'CHEQUES';
export type AccountingEntryKind = 'INCOME' | 'EXPENSE' | 'TRANSFER';
/** Code d'un mode de paiement : un des six modes d'origine (« CHEQUE », « ESPECES »…) ou un mode ajouté (« M » et son numéro). */
export type AccountingPaymentMode = string;
/** Dépense pas encore définitive : elle n'est alors comptée nulle part. */
export type AccountingPending = 'ATTENTE' | 'EN_COURS';

/** Exercice comptable, d'une assemblée générale à l'autre ; `endDate` : premier jour qui n'en fait plus partie. */
export interface AccountingExercise {
  id: number;
  label: string;
  startDate: string;
  endDate: string | null;
  closed: boolean;
  closedAt: string | null;
  closedBy: string | null;
}

export interface AccountingAccount {
  id: number;
  name: string;
  kind: AccountingAccountKind;
  displayOrder: number;
  /** Solde de départ du compte (au début du premier exercice) */
  openingBalance: number;
  /** Écritures qui le citent, tous exercices confondus : un compte utilisé ne se supprime pas */
  entryCount: number;
  /** Solde au début de l'exercice affiché ; `balance` : à sa fin (ou à ce jour) */
  opening: number;
  income: number;
  expense: number;
  /** Mouvements reçus moins mouvements émis pendant l'exercice */
  transfers: number;
  balance: number;
  /**
   * Compte de la même comptabilité dans lequel celui-ci est « compté » (compte virtuel : une part d'un vrai compte) ;
   * sans valeur : un compte ordinaire. Les chiffres d'un compte virtuel sont les siens, solde de départ compris, et
   * restent hors du total ; ceux du compte qui le reçoit comptent en plus tout ce qui s'y est passé, sauf ce solde.
   */
  countedInId?: number | null;
}

export interface AccountingCategory {
  id: number;
  name: string;
  displayOrder: number;
  entryCount: number;
}

/**
 * Rattachement ajouté par le trésorier (« Buvette », « Tournoi »…), propre à une comptabilité — ou la « Section Gym »
 * (`gym` ; `id` absent tant que ses réglages n'ont pas été touchés). Il peut suivre son solde : une part de l'argent
 * des comptes, jamais ajoutée à leur total.
 */
export interface AccountingScope {
  id: number | null;
  name: string;
  displayOrder: number;
  gym: boolean;
  /** Écritures qui le portent, tous exercices confondus : un rattachement porté ne se supprime pas */
  entryCount: number;
  /** Son solde est suivi : solde de départ + recettes − dépenses rattachées */
  tracked: boolean;
  /** Solde de départ du solde suivi (avant la première écriture) */
  openingBalance: number;
  /** Solde au début de l'exercice affiché ; `balance` : à sa fin (ou à ce jour) ; null quand le solde n'est pas suivi */
  opening: number | null;
  income: number;
  expense: number;
  balance: number | null;
}

/** Mode de paiement proposé : un des six modes d'origine, ou un mode ajouté par le trésorier (`custom`). */
export interface AccountingPaymentModeInfo {
  code: AccountingPaymentMode;
  name: string;
  custom: boolean;
  /** Écritures qui le portent, toutes comptabilités confondues : un mode porté ne se supprime pas */
  entryCount: number;
}

export interface AccountingAttachment {
  id: number;
  name: string;
  contentType: string;
  size: number;
}

export interface AccountingEntry {
  id: number;
  date: string;
  kind: AccountingEntryKind;
  accountId: number;
  /** Mouvement entre comptes : compte d'arrivée */
  toAccountId: number | null;
  categoryId: number | null;
  eventId: number | null;
  gym: boolean;
  paymentMode: AccountingPaymentMode | null;
  amount: number;
  label: string;
  party: string | null;
  reference: string | null;
  /** Pointé : la ligne figure sur le relevé du compte */
  reconciled: boolean;
  /** Chèque reçu : remise à la banque (mouvement) dont il fait partie */
  depositId: number | null;
  attachments: AccountingAttachment[];
  updatedAt: string | null;
  updatedBy: string | null;
  /** Remise de chèques : nombre de chèques qu'elle porte (son montant et ses comptes ne se modifient pas) ; sinon 0 */
  chequeCount: number;
  /** Rattachement ajouté ; sans lui, sans événement et sans `gym` : fonctionnement général */
  scopeId: number | null;
  /** Dépense en attente ou en cours : comptée nulle part ; null : définitive */
  pending: AccountingPending | null;
}

export interface AccountingTotals {
  income: number;
  expense: number;
}

export interface AccountingEventRef {
  id: number;
  name: string;
  date: string | null;
  season: string;
}

/**
 * Comptabilité à part (Gym, fête dont l'association tient les comptes…) : ses propres comptes, natures, exercices et
 * bilan. La principale — celle qui existe toujours — n'est pas dans la liste et n'a pas d'identifiant.
 */
export interface AccountingBook {
  id: number;
  name: string;
  /** C'est la comptabilité de la Gym : son bilan rappelle les cotisations de l'onglet Gym, et la principale n'a plus de « Section Gym » */
  gym: boolean;
  /** Aucune écriture : elle peut être supprimée */
  deletable: boolean;
}

/** Ce qu'une demande désigne : la comptabilité (absente : la principale) et l'exercice (absent : celui qui est en cours). */
export interface AccountingAt {
  bookId?: number;
  exerciseId?: number;
}

/** GET /api/accounting : tout l'écran d'un exercice d'une comptabilité, renvoyé aussi après chaque écriture. */
/** Compte que l'administrateur peut autoriser à modifier la comptabilité (Administration › Comptes et bureau) */
export interface AccountingEditor {
  username: string;
  displayName: string;
  editor: boolean;
  /** Membre de la saison demandée relié au compte par un administrateur ; null : aucun. */
  memberName: string | null;
  /** Ce membre (`AdminMember.id`), s'il est au bureau de la saison demandée ; null : le droit ne peut pas être ouvert. */
  memberId: number | null;
}

export interface AccountingOverview {
  /** Du plus récent au plus ancien */
  exercises: AccountingExercise[];
  /** Exercice affiché ; null tant qu'aucun n'a été ouvert */
  exercise: AccountingExercise | null;
  /** L'exercice affiché est ouvert : on y saisit */
  editable: boolean;
  /** Un exercice peut être ouvert (aucun encore, ou le dernier est clos) ; il commencerait à `nextStart` (null : date libre) */
  canOpen: boolean;
  nextStart: string | null;
  nextLabel: string | null;
  /** Écritures datées après le dernier exercice clos, en attente de l'ouverture du suivant */
  waiting: number;
  /** Les justificatifs peuvent être déposés (SharePoint configuré) */
  receipts: boolean;
  accounts: AccountingAccount[];
  categories: AccountingCategory[];
  entries: AccountingEntry[];
  /** Chèques reçus pas encore remis à la banque, exercices précédents compris */
  chequesToDeposit: AccountingEntry[];
  /** Chèques émis pas encore pointés */
  chequesIssued: AccountingEntry[];
  summary: {
    total: AccountingTotals;
    general: AccountingTotals;
    gym: AccountingTotals;
    byCategory: (AccountingTotals & { categoryId: number | null })[];
    byEvent: (AccountingTotals & { eventId: number })[];
  };
  /**
   * Pour mémoire : cotisations notées payées pendant l'exercice dans les onglets Adhérents et Gym. Un montant absent
   * (null) n'est pas à rappeler dans cette comptabilité : adhérents dans la principale, Gym dans celle de la Gym.
   */
  reminders: { adherentFees: number | null; gymPayments: number | null };
  events: AccountingEventRef[];
  /** Comptabilité affichée ; null : la principale */
  bookId: number | null;
  /** Comptabilités à part, dans l'ordre de leur création (aucune : l'association n'a que la principale) */
  books: AccountingBook[];
  /** Une écriture peut être rattachée ici à la « Section Gym » : dans la principale, tant qu'aucune comptabilité n'est celle de la Gym */
  gymSection: boolean;
  /** Rattachements ajoutés de cette comptabilité, dans l'ordre choisi */
  scopes: AccountingScope[];
  /** La « Section Gym » (recettes, dépenses, solde suivi) : dans la principale seulement, sinon null */
  gymScope: AccountingScope | null;
  /** Modes de paiement proposés : ceux d'origine, les modes ajoutés, « Autre » en dernier */
  paymentModes: AccountingPaymentModeInfo[];
  /** Prévision des salaires du professeur de Gym, là où la Gym est tenue (sa comptabilité, sinon la principale) ; ailleurs null */
  gymForecast?: AccountingGymForecast | null;
  /** Le compte peut modifier la comptabilité (administrateur, ou désigné dans Administration › Comptes et bureau) ; faux : consultation seule */
  canWrite?: boolean;
}

/** Taux datés et prévision saisonnière d'une activité Gym. */
export interface AccountingGymForecastActivity {
  activityId: number;
  name: string;
  rates: { effectiveFrom: string; sessionRate: number }[];
  months: { month: string; sessions: number; amount: number | null; unknownRateSessions: number }[];
  sessions: number;
  total: number | null;
  unknownRateSessions: number;
}

/**
 * Prévision des salaires par activité, du début de la saison aux séances futures. Un montant nul signifie qu'au moins
 * une séance n'a pas de taux applicable ; rien n'entre dans les écritures comptables.
 */
export interface AccountingGymForecast {
  seasonStart: string;
  activities: AccountingGymForecastActivity[];
  sessions: number;
  total: number | null;
  unknownRateSessions: number;
}

/**
 * GET /api/accounting/books/{id}/merge : ce que ferait la réunion d'une comptabilité à part avec la principale, et ce
 * qui l'empêche. Rien n'est modifié.
 */
export interface AccountingMergePlan {
  bookId: number;
  name: string;
  entryCount: number;
  /** Somme des soldes de départ de ses comptes : jamais ajoutée à un compte ; gardée avec le rattachement choisi, sans que son solde soit suivi */
  opening: number;
  /** Rattachements que peuvent recevoir les écritures qui n'en ont pas ; `refusal` : pourquoi ce choix est impossible */
  scopes: { key: string; label: string; refusal: string | null }[];
  suggestedScope: string;
  /** Comptes qui portent des écritures, et les comptes de la principale du même type qui peuvent les recevoir */
  accounts: { id: number; name: string; kind: AccountingAccountKind; entryCount: number; suggested: number | null; targets: { id: number; name: string }[] }[];
  /** Écritures déjà rattachées (événement, rattachement ajouté) : elles gardent leur rattachement ; `keptNet` : leurs recettes moins leurs dépenses */
  keptCount: number;
  keptNet: number;
  /** Natures et rattachements à créer dans la principale */
  newCategories: string[];
  newScopes: string[];
  /** Ce qui empêche la réunion, quel que soit le choix */
  blockers: string[];
}

export interface AccountingEntryPayload {
  kind: AccountingEntryKind;
  date: string;
  accountId: number;
  toAccountId: number | null;
  categoryId: number | null;
  eventId: number | null;
  gym: boolean;
  paymentMode: AccountingPaymentMode | null;
  amount: number;
  label: string;
  party: string | null;
  reference: string | null;
  reconciled: boolean;
  scopeId: number | null;
  pending: AccountingPending | null;
}
