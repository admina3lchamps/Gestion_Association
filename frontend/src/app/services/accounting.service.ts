import { Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { Observable } from 'rxjs';
import { PlanningApiService } from './planning-api.service';
import { AppStateService } from './app-state.service';
import { UndoService } from './undo.service';
import {
  AccountingAccount, AccountingAccountKind, AccountingAt, AccountingAttachment, AccountingBook, AccountingCategory, AccountingEntry,
  AccountingEntryKind, AccountingEntryPayload, AccountingEventRef, AccountingExercise, AccountingGymForecast,
  AccountingGymForecastActivity, AccountingMergePlan, AccountingOverview,
  AccountingPaymentMode, AccountingPaymentModeInfo, AccountingPending, AccountingScope, AccountingTotals
} from '../models/planning.models';
import { todayIso } from '../utils/dates';
import { NBSP, plural } from '../utils/typography';
import { normalizeForSearch } from '../utils/text';
import { downloadBlob } from '../utils/csv';
import { saveAndroidBlob } from '../utils/android';
import { LatestWrite } from '../utils/latest-write';
import { shrinkReceipt } from '../utils/receipt-image';
import { formatAmount, parseAmount } from '../utils/french-amount';
import { MultiChoiceOption } from '../components/multi-choice.component';
import { screenRefresh } from '../utils/screen-refresh';

export type AccountingView = 'journal' | 'cheques' | 'scopes' | 'gym' | 'summary';

/** Ligne d'une écriture, avec ce que l'écran en montre (textes déjà composés : rien n'est recalculé à l'affichage). */
export interface EntryRow {
  entry: AccountingEntry;
  /** Date de l'écriture, JJ/MM/AAAA */
  day: string;
  /** Seconde ligne : tiers, rattachement, nature, compte, mode, référence */
  sub: string;
  /** Montant avec son signe : « + » recette, « − » dépense, rien pour un mouvement */
  amount: string;
  /** Dépense pas encore définitive : « En attente » ou « En cours » ; vide sinon */
  state: string;
  /** Texte de recherche, sans accents ni majuscules */
  text: string;
}

/** Une ligne de la prévision des salaires du professeur de Gym : un mois (ou le total), ses séances, leur montant déjà écrit. */
export interface ForecastRow {
  key: string;
  label: string;
  /** Sous le nom du mois : repère de saison ou taux manquant */
  sub: string;
  sessions: number;
  unknownRateSessions: number;
  /** Montant formaté, ou état explicite si le montant est inconnu */
  amount: string;
}

export interface ForecastRateRow {
  key: string;
  effectiveFrom: string;
  effectiveLabel: string;
  sessionRate: string;
}

export interface ForecastActivityRow {
  activityId: number;
  activityName: string;
  rates: ForecastRateRow[];
  months: ForecastRow[];
  sessions: number;
  unknownRateSessions: number;
  total: string;
  effectiveFrom: string;
  rateText: string;
}

interface ForecastRateDraft {
  effectiveFrom: string;
  rateText: string;
}

/** Recettes et dépenses d'un rattachement (fonctionnement général, Gym, rattachement ajouté, événement) ou d'une nature. */
export interface TotalsRow {
  key: string;
  label: string;
  sub: string;
  income: number;
  expense: number;
  /** Recettes moins dépenses */
  result: number;
  /** Rattachement dont le solde est suivi : solde au début de l'exercice et à sa fin ; null sinon */
  opening: number | null;
  balance: number | null;
}

/** Solde suivi d'un rattachement, montré après le total des comptes : une part de cet argent, jamais ajoutée au total. */
export interface Share {
  /** Clé du rattachement dans les filtres : « gym » ou « scope:<id> » */
  key: string;
  label: string;
  balance: number;
}

/**
 * Réponse d'un enregistrement. `current` faux : il avait été demandé lors d'une visite passée de l'écran (écran quitté,
 * autre compte) — rien ne s'en affiche, mais qui l'attendait est toujours prévenu.
 */
type Answer<T> = { current: true; value: T } | { current: false };

/** Ordre demandé pour les comptes ou les natures, avec la comptabilité et l'exercice affichés quand il l'a été. */
interface Order {
  at: AccountingAt;
  ids: number[];
}

/**
 * Enregistrements d'ordre d'une liste (comptes, ou natures), une suite par comptabilité (clé absente : la principale) :
 * l'ordre resté en attente dans l'une n'est pas remplacé par celui qu'on demande ensuite dans une autre.
 */
type OrderWrites = Map<number | undefined, LatestWrite<Order, Answer<AccountingOverview>>>;

/** Justificatif prêt à l'envoi (photo déjà réduite, PDF ou document). */
export interface Receipt {
  name: string;
  blob: Blob;
}

/** Écriture en cours de saisie ; `scope` : « general », « gym », « scope:<id> » (rattachement ajouté) ou « event:<id> ». */
export interface EntryDraft {
  kind: AccountingEntryKind;
  date: string;
  amount: number | null;
  label: string;
  party: string;
  reference: string;
  paymentMode: AccountingPaymentMode | '';
  accountId: number | null;
  toAccountId: number | null;
  categoryId: number | null;
  scope: string;
  reconciled: boolean;
  /** Dépense pas encore définitive ; vide : définitive */
  pending: AccountingPending | '';
}

const MONEY = new Intl.NumberFormat('fr-FR', { style: 'currency', currency: 'EUR' });
const DAY = new Intl.DateTimeFormat('fr-FR', { day: '2-digit', month: '2-digit', year: 'numeric' });
const LONG_DAY = new Intl.DateTimeFormat('fr-FR', { day: 'numeric', month: 'long', year: 'numeric' });
const MONTH = new Intl.DateTimeFormat('fr-FR', { month: 'long', year: 'numeric' });
const MAX_RECEIPTS = 5;
const MAX_RECEIPT_BYTES = 10 * 1024 * 1024;
const CASH_DEPOSIT = 'Dépôt d\'espèces à la banque';
const CASH_WITHDRAWAL = 'Retrait d\'espèces';
const NO_ROWS: EntryRow[] = [];
const NO_BOOKS: AccountingBook[] = [];
const NO_SCOPES: AccountingScope[] = [];
const NO_MODES: AccountingPaymentModeInfo[] = [];
const NO_ACCOUNT: AccountingAccount[] = [];
const PENDING_LABELS: Record<AccountingPending, string> = { ATTENTE: 'En attente', EN_COURS: 'En cours' };
/** Nom du rattachement « Gym » : il ne doit pas se confondre avec un événement qui porterait ce nom */
const GYM_SCOPE = 'Section Gym';
/** Nom de la comptabilité principale : celle qui existe toujours, et que le serveur ne liste pas */
const MAIN_BOOK = 'Principale';
const GYM_SALARY = 'Salaire du professeur de gym';
const GYM_CHARGES = 'Charges sociales du professeur de gym';
/** Modification en lot : valeur d'une liste laissée sur « Ne pas changer » */
const KEEP = '=';
/** Écritures modifiées ou supprimées à la fois, au plus (le serveur applique la même limite) */
const MAX_BULK = 200;
/** Lignes qu'une action peut toucher pour que son auteur la défasse encore par la flèche « Annuler » (limite du serveur) */
const UNDO_MAX_ROWS = 200;

/** Fenêtre « Modifier N écritures » : une valeur par liste ; KEEP : ne pas changer */
export interface BulkDraft {
  /** « general », « gym », « scope:<id> », « event:<id> » */
  scope: string;
  /** Identifiant d'une nature ; « 0 » : sans nature */
  category: string;
  /** Code d'un mode de paiement ; vide : aucun */
  mode: string;
  account: string;
  /** « final » (définitive), « ATTENTE », « EN_COURS » */
  pending: string;
  /** « yes », « no » */
  reconciled: string;
}

/**
 * Comptabilité du bureau (Espace bureau › Comptabilité) : comptes, recettes, dépenses et mouvements, chèques et remises,
 * justificatifs, bilan d'un exercice. Les exercices vont d'une assemblée générale à l'autre et s'ouvrent et se
 * clôturent à la main ; ils ne suivent pas la saison de la barre du haut. Chaque écriture renvoie l'écran entier
 * (AccountingOverview). Chargé à la demande avec l'écran : la coquille n'y fait pas référence.
 *
 * Comptabilités à part (Gym, fête dont l'association tient les comptes…) : chacune a ses comptes, ses natures, ses
 * exercices et son bilan. L'écran en montre une à la fois (`bookId` ; absent : la principale) et chaque demande dit
 * laquelle elle vise (`at`) : rien ne passe de l'une à l'autre.
 */
@Injectable({ providedIn: 'root' })
export class AccountingService {
  readonly accountKinds: { value: AccountingAccountKind; label: string }[] = [
    { value: 'BANK', label: 'Compte bancaire' },
    { value: 'SAVINGS', label: 'Épargne' },
    { value: 'SHARES', label: 'Parts sociales' },
    { value: 'CASH', label: 'Caisse (espèces)' },
    { value: 'CHEQUES', label: 'Chèques à déposer' }
  ];
  overview?: AccountingOverview;
  loading = false;
  /** La dernière lecture a échoué : l'écran le dit — avec le message du serveur, s'il en donne un — et propose de réessayer */
  failed = false;
  failure = '';
  view: AccountingView = 'journal';

  // ----- Filtres du Journal (remis à zéro à chaque arrivée sur l'écran). Chacun porte plusieurs choix, qui s'ajoutent
  // (OU) ; les filtres, eux, se combinent (ET), et avec la recherche. Un nouveau tableau à chaque changement.
  search = '';
  /** Vide : tous les comptes */
  accountFilters: number[] = [];
  /** Vide : toutes les natures ; -1 : sans nature */
  categoryFilters: number[] = [];
  /** Vide : tous ; clés « general », « gym », « scope:<id> », « event:<id> » */
  scopeFilters: string[] = [];
  /** Vide : tous ; « final » : écritures définitives ; « pending » : dépenses en attente ou en cours */
  stateFilters: ('final' | 'pending')[] = [];

  // ----- Fenêtre d'une écriture
  entryOpen = false;
  editing?: AccountingEntry;
  draft: EntryDraft = this.emptyDraft('EXPENSE');
  /** Justificatifs choisis avant le premier enregistrement : envoyés aussitôt l'écriture créée */
  pendingReceipts: Receipt[] = [];
  /** Justificatif en cours d'envoi */
  sending?: Receipt;
  /** Le compte a été choisi à la main : il ne suit plus le mode de paiement */
  private accountChosen = false;
  /** Saisie telle qu'à l'ouverture de la fenêtre : dit si elle a été touchée */
  private openedDraft = '';
  /** La fenêtre montre la copie d'une écriture (« Dupliquer ») : une nouvelle écriture préremplie, pas encore enregistrée */
  copying = false;
  /**
   * Montant tel qu'il est tapé (« 1.234,5 », « 5,1 »…) ; `draft.amount` en est la lecture — absent tant que la saisie
   * est vide ou n'est pas comprise : l'écriture ne s'enregistre pas.
   */
  amountText = '';
  /** Pourquoi le montant tapé n'est pas compris ; vide s'il l'est */
  amountError = '';
  private openedAmount = '';
  /**
   * Nature, rattachement ou mode de paiement en cours d'ajout depuis la fenêtre d'une écriture (« + Ajouter… » en fin
   * de liste) : la liste laisse place à un champ de nom ; créé, il est choisi.
   */
  adding: '' | 'category' | 'scope' | 'mode' = '';
  addingName = '';
  /** Écriture tout juste créée avec des justificatifs : message à dire, fenêtre à fermer, une fois ceux-ci envoyés */
  private createdMessage?: string;

  // ----- Autres fenêtres
  accountsOpen = false;
  /** `opening` : solde de départ tel qu'il est tapé */
  newAccount: { name: string; kind: AccountingAccountKind; opening: string } = { name: '', kind: 'BANK', opening: '' };
  categoriesOpen = false;
  newCategoryName = '';
  /** Fenêtre « Rattachements » : la « Section Gym », puis ceux qu'ajoute le trésorier (nom, ordre, solde suivi, suppression) */
  scopesOpen = false;
  newScopeName = '';
  /** Fenêtre « Modes de paiement » : les six modes d'origine, puis ceux qu'ajoute le trésorier */
  modesOpen = false;
  newModeName = '';
  /** Fenêtre « Comptabilités » : la principale, puis les comptabilités à part (ajout, nom, case « Gym », réunion, suppression) */
  booksOpen = false;
  newBookName = '';
  /** Fenêtre « Réunir avec la principale » : ce que ferait la réunion, et les choix faits (rattachement, compte de chaque compte) */
  mergePlan?: AccountingMergePlan;
  mergeDraft: { scope: string; accounts: Record<number, number | null> } = { scope: '', accounts: {} };
  /** L'aperçu d'une réunion est en cours de lecture */
  mergeLoading = false;
  /** Chèques cochés pour la prochaine remise */
  readonly chequeSelection = new Set<number>();
  depositOpen = false;
  /** Journal : mode « sélection » — une case par écriture, pour en modifier ou en supprimer plusieurs à la fois */
  selecting = false;
  /** Écritures cochées dans le Journal : toujours des écritures affichées (un filtre changé vide la sélection) */
  readonly picked = new Set<number>();
  /** Fenêtre « Modifier N écritures » : ses choix, et le refus du serveur — elle reste alors ouverte */
  bulkOpen = false;
  bulkDraft: BulkDraft = emptyBulk();
  bulkRefusal = '';
  /** Refus d'une suppression en lot : dit dans la barre de sélection */
  bulkError = '';
  /** Choix « Ne pas changer » des listes de la fenêtre « Modifier N écritures » */
  readonly keep = KEEP;
  depositDraft = { date: '', toAccountId: null as number | null, reference: '' };
  /** Ouvrir, clôturer ou renommer un exercice */
  exerciseDialog?: { mode: 'open' | 'close' | 'rename'; label: string; date: string };
  /** Justificatif affiché en grand (image) : adresse locale de ses octets, libérée à la fermeture */
  viewer?: { attachment: AccountingAttachment; url: string; blob: Blob };
  /** Justificatif en cours de lecture */
  openingAttachment?: number;

  // ----- Listes gardées (mêmes tableaux tant que rien ne change : lignes non recréées)
  rows: EntryRow[] = [];
  chequeRows: EntryRow[] = [];
  issuedRows: EntryRow[] = [];
  /** Remises de chèques de l'exercice */
  depositRows: EntryRow[] = [];
  /** Comptes qui peuvent recevoir une remise : tous, sauf les comptes de chèques */
  depositAccounts: AccountingAccount[] = [];
  gymRows: EntryRow[] = [];
  /**
   * La rubrique « Gym » et la ligne « Section Gym » sont montrées : la section existe ici (principale, tant qu'aucune
   * comptabilité n'est celle de la Gym), ou l'exercice affiché porte encore des écritures qui y ont été rattachées.
   */
  showGym = false;
  /**
   * La rubrique de la Gym existe ici : la « Section Gym » y est montrée ({@link showGym}), ou la Gym y est tenue et y a
   * sa prévision des salaires (comptabilité de la Gym : la rubrique ne porte alors que la prévision, et s'appelle ainsi).
   */
  gymTab = false;
  gymTabLabel = 'Gym';
  /** Prévision des salaires : historique et mois par activité */
  forecastActivities: ForecastActivityRow[] = [];
  forecastTotal: ForecastRow | null = null;
  /** La prévision se replie à chaque arrivée sur la rubrique de la Gym */
  gymForecastOpen = false;
  private readonly forecastRateDrafts = new Map<number, ForecastRateDraft>();
  scopeRows: TotalsRow[] = [];
  /** Un des rattachements a son solde suivi : les autres lignes réservent la place de Début et de Solde */
  scopeRowsTracked = false;
  categoryRows: TotalsRow[] = [];
  eventGroups: { season: string; events: AccountingEventRef[] }[] = [];
  accountIds: string[] = [];
  categoryIds: string[] = [];
  scopeIds: string[] = [];
  /** Comptes ordinaires, dans l'ordre : ceux dont les soldes s'additionnent (avant le total) */
  realAccounts: AccountingAccount[] = [];
  /**
   * Comptes « comptés dans » un autre (comptes virtuels) : hors du total, et sans case parmi les soldes du Journal — leur
   * propre solde, solde de départ compris, n'est l'argent d'aucun compte ; leur détail est au Bilan, après le total
   */
  countedAccounts: AccountingAccount[] = [];
  /** Soldes suivis (« dont Section Gym »…), montrés après le total des comptes */
  shares: Share[] = [];
  /** Choix des quatre listes de filtres du Journal, composés dans rebuild() : mêmes tableaux tant que l'écran ne change pas */
  accountOptions: MultiChoiceOption[] = [];
  /** Les natures, puis « Sans nature » (-1) */
  categoryOptions: MultiChoiceOption[] = [];
  /** Fonctionnement général, « Section Gym », rattachements ajoutés, puis les événements groupés par saison */
  scopeOptions: MultiChoiceOption[] = [];
  readonly stateOptions: MultiChoiceOption[] = [{ value: 'final', label: 'Définitives' }, { value: 'pending', label: 'En attente ou en cours' }];
  /** « 2 dépenses en attente ou en cours, 350,00 €, non comptées » : celles de l'exercice (Bilan) ; vide s'il n'y en a pas */
  pendingMemo = '';
  private cachedVisible: EntryRow[] = [];
  private cachedTotals: AccountingTotals = { income: 0, expense: 0 };
  private cachedPendingNote = '';
  private dirty = true;
  private cachedDeposit?: { id: number; rows: EntryRow[]; cheques: EntryRow[] };

  /** Total des comptes : la trésorerie de l'association au début et à la fin de l'exercice */
  totals = { opening: 0, income: 0, expense: 0, transfers: 0, balance: 0 };

  /**
   * Comptabilité demandée (absente : la principale). C'est celle qui est affichée, sauf le temps de lire celle qui
   * vient d'être choisie (`switching`) ; elle ne change que par `selectBook`, par l'écran reçu, ou quand elle n'existe plus.
   */
  bookId?: number;
  private exerciseId?: number;
  /** Numéro de la dernière lecture demandée : seule sa réponse s'applique */
  private reads = 0;
  /** Une écriture est en route ; celles demandées entre-temps attendent leur tour */
  private writing = false;
  private readonly waitingWrites: (() => void)[] = [];
  private exporting = false;
  /** L'écran est affiché : les relectures demandées d'ailleurs (annulation, retour au premier plan) ne valent qu'alors */
  private active = false;
  /** Numéro de la visite de l'écran (arrivée, départ, changement de compte) : une réponse d'une visite passée n'y entre plus */
  private visit = 0;
  /**
   * Comptabilité et exercice quittés par un choix (puce, liste des exercices), tant que ce qui est demandé n'est pas
   * affiché : on y revient si sa lecture échoue
   */
  private leaving?: { bookId: number | undefined; id: number | undefined };
  /**
   * La réponse d'un enregistrement fait dans ce qui est encore affiché a été écartée (une autre comptabilité ou un
   * autre exercice était demandé) : si l'on y reste finalement — retour à sa puce, lecture en échec —, cet écran n'est
   * plus à jour et doit être relu, sans quoi une écriture rouverte reprendrait son état d'avant l'enregistrement.
   * Levée à l'arrivée d'un écran, ou après une relecture tentée à la suite d'un échec (une seule : pas de boucle).
   */
  private missed = false;
  /** Numéro de la fenêtre d'écriture ouverte : un fichier choisi dans une fenêtre ne va jamais à la suivante */
  private entryWindow = 0;
  /** Compte et vue pour lesquels l'écran a été lu */
  private seenProfile = '';
  private accountsById = new Map<number, AccountingAccount>();
  /** Comptes dans lesquels chaque compte peut être compté (fenêtre « Comptes ») ; aucun : la liste n'est pas proposée */
  private receivers = new Map<number, AccountingAccount[]>();
  /** Ce que la ligne d'un compte dit de plus que son type : « compté dans … », ou les comptes qu'il reçoit */
  private accountNotes = new Map<number, string>();
  /** Comptes que choisit un clic sur le solde d'un compte qui en reçoit d'autres : lui et eux (les autres : eux seuls) */
  private accountSets = new Map<number, number[]>();
  /** Info-bulle du solde d'un compte qui en reçoit d'autres : « Afficher les écritures de ce compte et de … » */
  private accountTips = new Map<number, string>();
  private categoriesById = new Map<number, AccountingCategory>();
  private eventsById = new Map<number, AccountingEventRef>();
  private scopesById = new Map<number, AccountingScope>();
  private modesByCode = new Map<string, AccountingPaymentModeInfo>();

  constructor(
    private api: PlanningApiService,
    private state: AppStateService,
    undo: UndoService
  ) {
    // Action défaite par le bouton « Annuler » de la barre du haut : l'écran affiché est relu
    undo.undone.subscribe(() => this.refresh());
    // Écran actualisé (tiré vers le bas, « Actualiser » du menu du compte) : de même ; une lecture restée en échec est retentée
    screenRefresh.subscribe(() => {
      if (this.failed && !this.loading) {
        this.load();
      } else {
        this.refresh();
      }
    });
  }

  get uploading(): boolean {
    return !!this.sending;
  }

  /** Une autre comptabilité ou un autre exercice a été demandé et n'est pas encore affiché : ce que l'écran montre encore ne se touche plus. */
  get switching(): boolean {
    return !!this.leaving;
  }

  /** C'est une autre comptabilité qui a été demandée : la liste des exercices encore affichée n'est pas la sienne. */
  get switchingBook(): boolean {
    return !!this.leaving && this.leaving.bookId !== this.bookId;
  }

  /** Ce que vise une demande : la comptabilité et l'exercice de l'écran. */
  private get at(): AccountingAt {
    return { bookId: this.bookId, exerciseId: this.exerciseId };
  }

  /** La comptabilité de l'écran, sans exercice : pour ce qui désigne lui-même son exercice (ouvrir, clôturer, renommer…). */
  private get here(): AccountingAt {
    return { bookId: this.bookId };
  }

  /** Un enregistrement est en route (ou attend son tour), ou le classeur Excel se prépare. */
  get saving(): boolean {
    return this.writing || this.exporting;
  }

  // ===== Droits =====

  /**
   * Bureau, hors « Vue comme une personne » et hors lecture seule : comptes, natures, exercices, pointage. Le bureau
   * ne modifie que si un administrateur l'y a autorisé (`overview.canWrite`, que le serveur impose de toute façon).
   */
  get canEdit(): boolean {
    return this.state.isBureau && !this.state.readOnlyView && !this.state.readOnlyBlocked && this.overview?.canWrite !== false;
  }

  /** L'exercice affiché est ouvert : on y saisit des écritures. */
  get canWrite(): boolean {
    return this.canEdit && !!this.overview?.editable;
  }

  get isAdmin(): boolean {
    return this.state.isAdmin;
  }

  /** Pas ouverte au bureau (son onglet est masqué partout) : seuls les administrateurs la voient — l'écran le leur rappelle. */
  get reserved(): boolean {
    return this.state.isAdmin && !this.state.accountingEnabled;
  }

  /** Ni compte ni nature (donc aucune écriture) : les comptes et natures de départ sont proposés. */
  get empty(): boolean {
    return !!this.overview && this.overview.accounts.length === 0 && this.overview.categories.length === 0;
  }

  // ===== Lecture =====

  /**
   * Arrivée sur l'écran (ou changement de compte) : filtres remis à zéro, exercice en cours relu. On retrouve la
   * comptabilité affichée en dernier ; compte ou « Vue » changés : la principale.
   */
  open(): void {
    this.active = true;
    this.pendingCopy = undefined;
    this.gymForecastOpen = false;
    this.forecastRateDrafts.clear();
    this.visit++;
    const profile = this.profile();
    if (profile !== this.seenProfile) {
      this.bookId = undefined;
    }
    this.seenProfile = profile;
    this.view = 'journal';
    this.resetFilters();
    this.closeWindows();
    this.exerciseId = undefined;
    this.overview = undefined;
    this.missed = false;
    this.failed = false;
    this.failure = '';
    this.rebuild();
    this.load();
  }

  /** Départ de l'écran : rien de la comptabilité ne reste en mémoire, sinon laquelle était affichée (`bookId`). */
  leave(): void {
    this.active = false;
    this.pendingCopy = undefined;
    this.gymForecastOpen = false;
    this.forecastRateDrafts.clear();
    this.visit++;
    this.reads++;
    this.loading = false;
    this.overview = undefined;
    this.closeWindows();
    this.draft = this.emptyDraft('EXPENSE');
    this.rebuild();
    // Les lignes affichées, leurs totaux et leur rappel sont recalculés aussitôt, sur l'écran vidé : eux non plus ne restent pas
    this.recompute();
  }

  /**
   * Appelé à chaque passe de l'écran. Compte ou vue changés pendant qu'il est affiché : rien n'est gardé de ce qui
   * était montré au précédent ; écran pas encore lu : il l'est dès que le rôle et les réglages sont connus.
   */
  follow(): void {
    if (!this.active) {
      return;
    }
    if (this.selecting && !this.canEdit) {
      // Lecture seule activée entre-temps : plus rien ne se coche
      this.endSelecting();
    }
    if (this.profile() !== this.seenProfile) {
      this.open();
    } else if (!this.overview && !this.loading && !this.failed) {
      // Page rechargée sur cet écran : le rôle ou les réglages n'étaient pas encore connus à sa création
      this.load();
    }
  }

  /** Relit l'écran s'il est affiché et qu'aucune saisie n'est en cours (annulation, retour au premier plan). */
  refresh(): void {
    if (this.active && this.overview && !this.windowOpen && !this.saving && !this.uploading) {
      this.load();
    }
  }

  private profile(): string {
    const me = this.state.me;
    return me ? `${me.username}|${me.profile}|${me.viewAsUser?.username ?? ''}` : '';
  }

  /** Une fenêtre de l'écran est ouverte : une saisie est peut-être en cours. */
  private get windowOpen(): boolean {
    return this.entryOpen || this.accountsOpen || this.categoriesOpen || this.scopesOpen || this.modesOpen || this.booksOpen
      || !!this.mergePlan || this.depositOpen || !!this.exerciseDialog || !!this.viewer || this.bulkOpen;
  }

  /** Lit l'écran de la comptabilité et de l'exercice demandés ; en cas d'échec, l'écran garde ce qu'il montrait. */
  load(): void {
    if (!this.active || !this.state.accountingAccess) {
      return;
    }
    const read = ++this.reads;
    this.loading = true;
    this.api.accounting('GET', '', this.at).subscribe({
      next: (o) => {
        if (read === this.reads) {
          this.loading = false;
          this.failed = false;
          this.apply(o);
        }
      },
      error: (e: HttpErrorResponse) => {
        if (read !== this.reads) {
          return;
        }
        this.loading = false;
        // (l'exercice où devait s'ouvrir une copie n'a pas pu être lu : elle n'aura pas lieu)
        this.pendingCopy = undefined;
        if (e.status === 404 && this.exerciseId != null) {
          // Exercice supprimé entre-temps (ou sa comptabilité : la lecture suivante le dira) : retour à l'exercice en cours
          this.exerciseId = undefined;
          this.leaving = undefined;
          this.load();
          return;
        }
        if (e.status === 404 && this.bookId != null) {
          this.bookGone();
          return;
        }
        if (this.leaving) {
          // Ce qui était demandé n'a pas pu être lu : la comptabilité et l'exercice affichés restent ceux de l'écran
          this.bookId = this.leaving.bookId;
          this.exerciseId = this.leaving.id;
          if (this.missed && e.status !== 403) {
            // … mais la réponse d'un enregistrement fait ici a été écartée entre-temps : l'écran où l'on reste est relu,
            // une fois (il reste inerte jusque-là) ; l'échec de la lecture demandée est dit quand même
            this.missed = false;
            this.state.onReadError(e);
            this.load();
            return;
          }
          this.leaving = undefined;
        }
        this.failed = true;
        this.failure = e.status === 0 ? 'Pas de connexion internet.' : this.state.serverMessage(e);
        if (e.status === 403) {
          // Comptabilité refermée au bureau entre-temps par un administrateur : les réglages relus font quitter l'écran
          this.state.refreshSettings(0);
        } else {
          this.state.onReadError(e);
        }
      }
    });
  }

  /**
   * La comptabilité demandée n'existe plus (supprimée d'un autre poste, création défaite par « Annuler ») : retour à
   * celle qui est encore affichée si c'en est une autre, sinon à la principale. Une fenêtre ouverte y saisissait : elle
   * est fermée.
   */
  private bookGone(): void {
    const gone = this.bookId;
    const back = this.leaving && this.leaving.bookId !== gone ? this.leaving : undefined;
    this.closeWindows();
    this.bookId = back?.bookId;
    this.exerciseId = back?.id;
    this.state.showToast('Cette comptabilité n\'existe plus', AppStateService.ERROR_TOAST_MS);
    this.load();
  }

  /**
   * Exercice choisi dans la liste. Tant qu'il n'est pas affiché, l'écran ne se touche plus (`switching`) ; si sa
   * lecture échoue, l'exercice affiché reste celui de l'écran.
   */
  selectExercise(id: number | string): void {
    const wanted = Number(id);
    if (!this.overview || !Number.isFinite(wanted) || wanted === this.exerciseId || this.switchingBook) {
      return;
    }
    this.pendingCopy = undefined;
    this.leaving ??= { bookId: this.bookId, id: this.exercise?.id };
    this.exerciseId = wanted;
    this.chequeSelection.clear();
    this.endSelecting();
    this.resetFilters();
    this.load();
  }

  /**
   * Comptabilité choisie par sa puce (sans identifiant : la principale). Comme pour un exercice : tant qu'elle n'est
   * pas affichée, l'écran ne se touche plus ; si sa lecture échoue, on reste dans celle qui est affichée. On y arrive
   * sur son exercice en cours, filtres remis à zéro ; la rubrique affichée (Journal, Bilan…) est gardée. Les puces
   * restent utilisables entre-temps : on peut en choisir une autre, ou revenir à celle d'où l'on vient.
   */
  selectBook(id?: number): void {
    // Fenêtre ouverte : ce qui s'y saisit est de la comptabilité affichée — on n'en change pas dessous
    if (!this.overview || id === this.bookId || this.windowOpen) {
      return;
    }
    this.pendingCopy = undefined;
    if (this.leaving && id === this.leaving.bookId) {
      // Retour, avant sa lecture, à la comptabilité encore affichée : rien ne change (ni l'exercice affiché), et la
      // lecture devenue inutile ne s'appliquera pas
      this.bookId = this.leaving.bookId;
      this.exerciseId = this.leaving.id;
      if (this.missed) {
        // … sauf si la réponse d'un enregistrement fait ici a été écartée entre-temps : cet écran est relu (il reste
        // inerte jusque-là). La marque n'est levée qu'à l'arrivée d'un écran (`apply`) : un second aller-retour avant
        // la fin de cette relecture relit encore
        this.load();
        return;
      }
      this.leaving = undefined;
      this.reads++;
      this.loading = false;
      return;
    }
    this.leaving ??= { bookId: this.overview.bookId ?? undefined, id: this.exercise?.id };
    this.bookId = id;
    this.exerciseId = undefined;
    this.chequeSelection.clear();
    this.endSelecting();
    this.resetFilters();
    this.load();
  }

  resetFilters(): void {
    this.search = '';
    this.resetChoices();
  }

  /**
   * Un filtre a changé : la liste affichée est à recalculer, et plus rien n'y est coché — jamais une écriture que
   * l'on ne voit plus n'est modifiée en lot. Le mode « sélection » reste.
   */
  private filtersChanged(): void {
    this.dirty = true;
    this.unpick();
  }

  /** Rubrique affichée (Journal, Chèques, Rattachements, Gym, Bilan) ; en changer termine le mode « sélection » du Journal. */
  setView(view: AccountingView): void {
    if (view !== this.view) {
      this.view = view;
      this.gymForecastOpen = false;
      this.endSelecting();
    }
  }

  /** Un compte, une nature, un rattachement ou un état est choisi (les listes de filtres sont alors montrées, même sur smartphone). */
  get narrowed(): boolean {
    return this.accountFilters.length > 0 || this.categoryFilters.length > 0 || this.scopeFilters.length > 0 || this.stateFilters.length > 0;
  }

  /** Retire ces choix ; la recherche reste. */
  resetChoices(): void {
    this.accountFilters = [];
    this.categoryFilters = [];
    this.scopeFilters = [];
    this.stateFilters = [];
    this.filtersChanged();
  }

  get filtered(): boolean {
    return !!this.search.trim() || this.narrowed;
  }

  setSearch(value: string): void {
    this.search = value;
    this.filtersChanged();
  }

  /** Comptes choisis dans la liste du filtre (vide : tous). */
  setAccountFilters(values: (string | number)[]): void {
    this.accountFilters = values.map(Number).filter((id) => Number.isFinite(id));
    this.filtersChanged();
  }

  setCategoryFilters(values: (string | number)[]): void {
    this.categoryFilters = values.map(Number).filter((id) => Number.isFinite(id));
    this.filtersChanged();
  }

  setScopeFilters(values: (string | number)[]): void {
    this.scopeFilters = values.map(String);
    this.filtersChanged();
  }

  /** N'accepte que « final » et « pending ». */
  setStateFilters(values: (string | number)[]): void {
    this.stateFilters = values.filter((v): v is 'final' | 'pending' => v === 'final' || v === 'pending');
    this.filtersChanged();
  }

  /** Le compte est parmi ceux choisis (case de son solde marquée). */
  accountOn(id: number): boolean {
    return this.accountFilters.includes(id);
  }

  /** Le rattachement est parmi ceux choisis (case « dont … » marquée). */
  scopeOn(key: string): boolean {
    return this.scopeFilters.includes(key);
  }

  /**
   * Journal réduit à un compte (clic sur son solde) — et, s'il en reçoit, aux comptes « comptés » en lui, dont son
   * solde compte les écritures : chacun est coché dans le filtre, rien n'est montré sans être dit. Un second clic — ce
   * choix est déjà celui du filtre — retire le filtre.
   */
  showAccount(account: AccountingAccount): void {
    this.accountFilters = this.accountAlone(account) && this.view === 'journal' ? [] : [...this.shownWith(account)];
    this.setView('journal');
    this.filtersChanged();
  }

  /** Le filtre des comptes est exactement celui que pose un clic sur ce solde : un second clic le retire. */
  accountAlone(account: AccountingAccount): boolean {
    const wanted = this.shownWith(account);
    return this.accountFilters.length === wanted.length && wanted.every((id) => this.accountFilters.includes(id));
  }

  /** Ce que fera un clic sur le solde d'un compte (info-bulle). */
  accountTip(account: AccountingAccount): string {
    return this.accountAlone(account) ? 'Afficher toutes les écritures' : this.accountTips.get(account.id) ?? 'Afficher les écritures de ce compte';
  }

  /** Le rattachement d'un solde suivi est le seul choisi : un second clic sur « dont … » retire le filtre. */
  shareAlone(share: Share): boolean {
    return this.scopeFilters.length === 1 && this.scopeFilters[0] === share.key;
  }

  /** Comptes que montre un clic sur le solde d'un compte, dans l'ordre affiché : lui, puis ceux qui sont comptés en lui. */
  private shownWith(account: AccountingAccount): number[] {
    return this.accountSets.get(account.id) ?? [account.id];
  }

  /** Journal réduit à un rattachement (clic sur sa ligne dans « Rattachements »). */
  showScope(key: string): void {
    this.resetFilters();
    this.scopeFilters = [key];
    this.setView('journal');
  }

  /**
   * Journal réduit au rattachement d'un solde suivi (clic sur « dont … ») ; un second clic — ce rattachement est déjà
   * le seul choisi — retire le filtre.
   */
  showShare(share: Share): void {
    this.scopeFilters = this.shareAlone(share) && this.view === 'journal' ? [] : [share.key];
    this.setView('journal');
    this.filtersChanged();
  }

  // ===== Ce que l'écran affiche =====

  get exercise(): AccountingExercise | null {
    return this.overview?.exercise ?? null;
  }

  get exercises(): AccountingExercise[] {
    return this.overview?.exercises ?? [];
  }

  get accounts(): AccountingAccount[] {
    return this.overview?.accounts ?? [];
  }

  get categories(): AccountingCategory[] {
    return this.overview?.categories ?? [];
  }

  /** Rattachements ajoutés de la comptabilité affichée, dans l'ordre choisi. */
  get scopes(): AccountingScope[] {
    return this.overview?.scopes ?? NO_SCOPES;
  }

  /** La « Section Gym », telle que la fenêtre « Rattachements » la montre : là où la rubrique « Gym » existe. */
  get gymShare(): AccountingScope | null {
    return this.showGym ? this.overview?.gymScope ?? null : null;
  }

  /** Modes de paiement proposés : ceux d'origine, les modes ajoutés, « Autre » en dernier. */
  get modeOptions(): AccountingPaymentModeInfo[] {
    return this.overview?.paymentModes ?? NO_MODES;
  }

  /** Comptabilités à part, dans l'ordre de leur création (même tableau tant que l'écran ne change pas). */
  get books(): AccountingBook[] {
    return this.overview?.books ?? NO_BOOKS;
  }

  /** Il existe au moins une comptabilité à part : l'écran dit alors toujours laquelle il montre. */
  get multi(): boolean {
    return this.books.length > 0;
  }

  /** Comptabilité à part affichée ; aucune : c'est la principale. */
  get book(): AccountingBook | undefined {
    const id = this.overview?.bookId;
    return id == null ? undefined : this.books.find((b) => b.id === id);
  }

  get bookName(): string {
    return this.book?.name ?? MAIN_BOOK;
  }

  /** Fin du titre d'une fenêtre de saisie : dès qu'il y a plusieurs comptabilités, elle nomme celle où l'on écrit. */
  get titleSuffix(): string {
    return this.multi ? ` — ${this.bookName}` : '';
  }

  /** La comptabilité affichée est celle de la Gym. */
  get gymBook(): boolean {
    return !!this.book?.gym;
  }

  /**
   * Le rattachement « Section Gym » est proposé dans la fenêtre d'une écriture : la section existe ici, ou l'écriture
   * ouverte y est déjà rattachée (elle le reste tant qu'on ne l'en détache pas).
   */
  get gymScopeOffered(): boolean {
    return !!this.overview?.gymSection || !!this.editing?.gym || this.draft.scope === 'gym';
  }

  /** Nouvelle dépense de la comptabilité de la Gym : le salaire du professeur et ses charges se remplissent d'un geste. */
  get gymPresets(): boolean {
    return this.gymBook && !this.editing && this.draft.kind === 'EXPENSE' && !this.entryLocked;
  }

  /** Un exercice est clos : le solde de départ des comptes ne se modifie plus. */
  get openingsFrozen(): boolean {
    return this.exercises.some((x) => x.closed);
  }

  /** L'exercice affiché est le dernier : c'est lui qui se clôt, se rouvre ou se supprime. */
  get isLastExercise(): boolean {
    return !!this.exercise && this.exercises[0]?.id === this.exercise.id;
  }

  /** Dernier exercice clos : le seul qu'un administrateur peut rouvrir. */
  get canReopen(): boolean {
    const x = this.exercise;
    return this.isAdmin && this.canEdit && !!x && x.closed && !this.exercises.some((other) => other.closed && other.startDate > x.startDate);
  }

  /** L'exercice affiché peut être clos : il est ouvert, et ceux qui le précèdent sont clos. */
  get canClose(): boolean {
    const x = this.exercise;
    return this.canWrite && !!x && !this.exercises.some((other) => !other.closed && other.startDate < x.startDate);
  }

  /** Exercice resté ouvert avant celui affiché (rouvert par un administrateur) : à clore en premier. */
  get openBefore(): AccountingExercise | undefined {
    const x = this.exercise;
    return x ? [...this.exercises].reverse().find((other) => !other.closed && other.startDate < x.startDate) : undefined;
  }

  /** Dernier exercice, ouvert et sans écriture : il peut être supprimé (ouvert par erreur). */
  get canDeleteExercise(): boolean {
    return this.canWrite && this.isLastExercise && this.rows.length === 0 && (this.overview?.waiting ?? 0) === 0;
  }

  get visibleRows(): EntryRow[] {
    this.recompute();
    return this.cachedVisible;
  }

  /** Recettes et dépenses des écritures affichées dans le Journal ; une dépense en attente ou en cours n'y compte pas. */
  get visibleTotals(): AccountingTotals {
    this.recompute();
    return this.cachedTotals;
  }

  /** Dépenses en attente ou en cours parmi les écritures affichées : combien, pour quel montant ; vide s'il n'y en a pas. */
  get pendingNote(): string {
    this.recompute();
    return this.cachedPendingNote;
  }

  get selectedChequeTotal(): number {
    return round(this.chequeRows.filter((r) => this.chequeSelection.has(r.entry.id)).reduce((sum, r) => sum + r.entry.amount, 0));
  }

  /** Recettes moins dépenses de l'exercice. */
  get result(): number {
    const t = this.overview?.summary.total;
    return t ? round(t.income - t.expense) : 0;
  }

  get gymResult(): number {
    const t = this.overview?.summary.gym;
    return t ? round(t.income - t.expense) : 0;
  }

  /** Lignes de prévision composées pour l'écran, sans calculs dans le gabarit. */
  private buildForecast(f: AccountingGymForecast | null): void {
    const amount = (value: number | null, unknown: number): string =>
      value == null ? (unknown > 0 ? 'Taux manquant' : '—') : this.money(value);
    this.forecastActivities = (f?.activities ?? []).map((activity: AccountingGymForecastActivity) => {
      const draft = this.forecastRateDraft(activity.activityId);
      const months = activity.months.map((month, index) => {
        const [year, monthNumber] = month.month.split('-').map(Number);
        const label = MONTH.format(new Date(year, monthNumber - 1, 1));
        return {
          key: `${activity.activityId}-${month.month}`,
          label: label.charAt(0).toUpperCase() + label.slice(1),
          sub: month.unknownRateSessions > 0 ? `${plural(month.unknownRateSessions, 'séance')} sans taux applicable`
            : index === 0 ? 'Mois en cours, séances déjà passées comprises' : '',
          sessions: month.sessions,
          unknownRateSessions: month.unknownRateSessions,
          amount: amount(month.amount, month.unknownRateSessions)
        };
      });
      return {
        activityId: activity.activityId,
        activityName: activity.name,
        rates: activity.rates.map((rate) => ({
          key: rate.effectiveFrom,
          effectiveFrom: rate.effectiveFrom,
          effectiveLabel: this.day(rate.effectiveFrom),
          sessionRate: formatAmount(rate.sessionRate)
        })),
        months,
        sessions: activity.sessions,
        unknownRateSessions: activity.unknownRateSessions,
        total: amount(activity.total, activity.unknownRateSessions),
        effectiveFrom: draft.effectiveFrom,
        rateText: draft.rateText
      };
    });
    this.forecastTotal = f && f.sessions > 0 ? {
      key: 'total',
      label: 'Total de toutes les activités',
      sub: f.unknownRateSessions > 0 ? `${plural(f.unknownRateSessions, 'séance')} sans taux applicable` : '',
      sessions: f.sessions,
      unknownRateSessions: f.unknownRateSessions,
      amount: amount(f.total, f.unknownRateSessions)
    } : null;
  }

  get latestForecastRateDate(): string {
    return todayIso();
  }

  setForecastRateDate(activityId: number, effectiveFrom: string): void {
    this.forecastRateDraft(activityId).effectiveFrom = effectiveFrom;
    this.refreshForecastDraft(activityId);
  }

  setForecastRateText(activityId: number, rateText: string): void {
    this.forecastRateDraft(activityId).rateText = rateText;
    this.refreshForecastDraft(activityId);
  }

  saveForecastRate(activityId: number, effectiveFrom: string, input: HTMLInputElement): void {
    const parsed = parseAmount(input.value);
    if (parsed.error) {
      this.state.showToast(`Tarif par séance — ${lowerFirst(parsed.error)}`, AppStateService.ERROR_TOAST_MS);
      return;
    }
    if (parsed.value == null || parsed.value <= 0) {
      this.state.showToast('Saisissez un tarif supérieur à zéro.', AppStateService.ERROR_TOAST_MS);
      return;
    }
    this.setSessionRate(activityId, effectiveFrom, parsed.value);
  }

  setSessionRate(activityId: number, effectiveFrom: string, rate: number): void {
    if (!this.canEdit) {
      return;
    }
    if (!effectiveFrom) {
      this.state.showToast('La date d’effet du tarif est obligatoire.', AppStateService.ERROR_TOAST_MS);
      return;
    }
    if (effectiveFrom > todayIso()) {
      this.state.showToast('La date d’effet du tarif ne peut pas être dans le futur.', AppStateService.ERROR_TOAST_MS);
      return;
    }
    if (!Number.isFinite(rate) || rate <= 0) {
      this.state.showToast('Saisissez un tarif supérieur à zéro.', AppStateService.ERROR_TOAST_MS);
      return;
    }
    const current = this.overview?.gymForecast?.activities
      .find((activity) => activity.activityId === activityId)?.rates
      .find((item) => item.effectiveFrom === effectiveFrom);
    if (current?.sessionRate === rate) {
      this.resetForecastRateDraft(activityId);
      this.buildForecast(this.overview?.gymForecast ?? null);
      return;
    }
    this.write(this.api.setAccountingGymRate(this.at, activityId, effectiveFrom, rate), (o) => {
      this.resetForecastRateDraft(activityId);
      this.buildForecast(o.gymForecast ?? null);
      this.state.showToast('Tarif enregistré');
    });
  }

  removeSessionRate(activityId: number, effectiveFrom: string): void {
    const activity = this.overview?.gymForecast?.activities.find((item) => item.activityId === activityId);
    const rate = activity?.rates.find((item) => item.effectiveFrom === effectiveFrom);
    if (!this.canEdit || !activity || !rate
        || !window.confirm(`Supprimer le taux de ${activity.name} du ${this.day(effectiveFrom)} ? Des séances peuvent alors ne plus avoir de montant estimé.`)) {
      return;
    }
    this.write(this.api.removeAccountingGymRate(this.at, activityId, effectiveFrom), () => {
      this.state.showToast('Taux supprimé');
    });
  }

  private forecastRateDraft(activityId: number): ForecastRateDraft {
    let draft = this.forecastRateDrafts.get(activityId);
    if (!draft) {
      draft = { effectiveFrom: todayIso(), rateText: '' };
      this.forecastRateDrafts.set(activityId, draft);
    }
    return draft;
  }

  private refreshForecastDraft(activityId: number): void {
    const draft = this.forecastRateDraft(activityId);
    this.forecastActivities = this.forecastActivities.map((activity) => activity.activityId === activityId
      ? { ...activity, effectiveFrom: draft.effectiveFrom, rateText: draft.rateText } : activity);
  }

  private resetForecastRateDraft(activityId: number): void {
    this.forecastRateDrafts.set(activityId, { effectiveFrom: todayIso(), rateText: '' });
  }

  /** Montant en euros ; négatif : avec le signe « − » du Journal, pas un trait d'union. */
  money(value: number | null | undefined): string {
    return MONEY.format(value ?? 0).replace(/^-/, '−');
  }

  /** Montant d'une écriture avec son signe : « + » recette, « − » dépense, rien pour un mouvement. */
  signed(e: AccountingEntry): string {
    return (e.kind === 'INCOME' ? `+${NBSP}` : e.kind === 'EXPENSE' ? `−${NBSP}` : '') + MONEY.format(e.amount);
  }

  day(iso: string | null | undefined): string {
    return iso ? DAY.format(new Date(iso.slice(0, 10) + 'T12:00:00')) : '';
  }

  longDay(iso: string | null | undefined): string {
    return iso ? LONG_DAY.format(new Date(iso.slice(0, 10) + 'T12:00:00')) : '';
  }

  /** « du 17 octobre 2025 à l'assemblée générale du 16 octobre 2026 », ou « depuis le … ». */
  period(x: AccountingExercise): string {
    return x.endDate ? `du ${this.longDay(x.startDate)} à l'assemblée générale du ${this.longDay(x.endDate)}`
      : `depuis le ${this.longDay(x.startDate)}`;
  }

  kindLabel(kind: AccountingEntryKind): string {
    return kind === 'INCOME' ? 'Recette' : kind === 'EXPENSE' ? 'Dépense' : 'Mouvement entre comptes';
  }

  accountKindLabel(kind: string): string {
    return this.accountKinds.find((k) => k.value === kind)?.label ?? kind;
  }

  modeLabel(mode: string | null): string {
    return mode == null ? '' : this.modesByCode.get(mode)?.name ?? '';
  }

  accountName(id: number | null): string {
    return id == null ? '' : this.accountsById.get(id)?.name ?? 'Compte supprimé';
  }

  isImage(a: AccountingAttachment): boolean {
    return a.contentType.startsWith('image/');
  }

  /** État de l'exercice affiché, dit en peu de mots à côté de son nom. */
  get exerciseState(): string {
    const x = this.exercise;
    return !x ? '' : x.closed ? `clos — assemblée générale du ${this.day(x.endDate)}` : `en cours depuis le ${this.longDay(x.startDate)}`;
  }

  /** Une caisse et un compte bancaire existent : dépôt et retrait d'espèces se remplissent d'un geste. */
  get cashPresets(): boolean {
    return this.firstOf('CASH') != null && this.firstOf('BANK') != null;
  }

  /** Chèques de la remise ouverte que l'exercice affiché contient (ceux d'un exercice précédent n'y sont pas). */
  get depositCheques(): EntryRow[] {
    const id = this.editing?.chequeCount ? this.editing.id : undefined;
    if (id == null) {
      return NO_ROWS;
    }
    if (this.cachedDeposit?.id !== id || this.cachedDeposit.rows !== this.rows) {
      this.cachedDeposit = { id, rows: this.rows, cheques: this.rows.filter((r) => r.entry.depositId === id) };
    }
    return this.cachedDeposit.cheques;
  }

  readonly accountLabel = (id: string): string => this.accountName(Number(id));
  readonly categoryLabel = (id: string): string => this.categoriesById.get(Number(id))?.name ?? '';
  readonly scopeLabel = (id: string): string => this.scopesById.get(Number(id))?.name ?? '';

  // ===== Écritures =====

  /** Nouvelle recette, dépense ou mouvement ; `preset` : valeurs proposées (boutons de la Gym, dépôt d'espèces…). */
  openNew(kind: AccountingEntryKind, preset: Partial<EntryDraft> = {}): void {
    if (!this.canWrite || this.switching) {
      return;
    }
    this.editing = undefined;
    this.copying = false;
    this.pendingReceipts = [];
    this.createdMessage = undefined;
    this.accountChosen = preset.accountId != null;
    this.draft = { ...this.emptyDraft(kind), ...preset };
    if (this.draft.accountId == null) {
      this.draft.accountId = this.suggestedAccount();
    }
    if (kind === 'TRANSFER' && this.draft.toAccountId == null) {
      this.draft.toAccountId = this.accounts.find((a) => a.id !== this.draft.accountId && a.kind === 'BANK')?.id
        ?? this.accounts.find((a) => a.id !== this.draft.accountId)?.id ?? null;
    }
    this.opened();
  }

  /** La fenêtre d'une écriture s'ouvre sur le brouillon qui vient d'être préparé : c'est l'état auquel on compare la saisie. */
  private opened(): void {
    this.amountText = this.draft.amount == null ? '' : formatAmount(this.draft.amount);
    this.amountError = '';
    this.openedAmount = this.amountText;
    this.adding = '';
    this.addingName = '';
    this.openedDraft = JSON.stringify(this.draft);
    this.entryWindow++;
    this.entryOpen = true;
  }

  /** Mouvement courant rempli d'un geste : dépôt d'espèces à la banque, ou retrait d'espèces. */
  presetTransfer(what: 'deposit' | 'withdrawal'): void {
    const cash = this.firstOf('CASH');
    const bank = this.firstOf('BANK');
    this.draft.accountId = what === 'deposit' ? cash : bank;
    this.draft.toAccountId = what === 'deposit' ? bank : cash;
    this.draft.paymentMode = 'ESPECES';
    const label = this.draft.label.trim();
    if (!label || label === CASH_DEPOSIT || label === CASH_WITHDRAWAL) {
      this.draft.label = what === 'deposit' ? CASH_DEPOSIT : CASH_WITHDRAWAL;
    }
    this.accountChosen = true;
  }

  /** Recette, dépense ou mouvement : se corrige dans la fenêtre (touche de trop sur le mauvais bouton). */
  setKind(kind: AccountingEntryKind): void {
    if (kind === this.draft.kind || this.entryLocked || this.moneyLocked) {
      return;
    }
    this.draft.kind = kind;
    if (kind !== 'EXPENSE') {
      // Seule une dépense peut être en attente ou en cours
      this.draft.pending = '';
    }
    if (kind === 'TRANSFER') {
      if (this.draft.toAccountId == null || this.draft.toAccountId === this.draft.accountId) {
        this.draft.toAccountId = this.accounts.find((a) => a.id !== this.draft.accountId && a.kind === 'BANK')?.id
          ?? this.accounts.find((a) => a.id !== this.draft.accountId)?.id ?? null;
      }
    } else if (!this.editing && !this.accountChosen) {
      this.draft.accountId = this.suggestedAccount();
    }
  }

  /** Dépense de la section Gym déjà remplie : salaire du professeur ou charges sociales. */
  openGymExpense(what: 'salary' | 'charges'): void {
    this.openNew('EXPENSE', { scope: 'gym', ...this.gymExpense(what) });
  }

  /**
   * Comptabilité de la Gym : la dépense ouverte est remplie d'un geste (salaire du professeur, charges sociales) —
   * les raccourcis de la rubrique « Gym » de la principale, sans le rattachement à une section. Un libellé déjà saisi
   * est gardé.
   */
  presetGymExpense(what: 'salary' | 'charges'): void {
    const preset = this.gymExpense(what);
    const label = this.draft.label.trim();
    if (!label || label.startsWith(GYM_SALARY) || label === GYM_CHARGES) {
      this.draft.label = preset.label;
    }
    this.draft.paymentMode = preset.paymentMode;
    if (preset.categoryId != null) {
      this.draft.categoryId = preset.categoryId;
    }
    if (!this.accountChosen) {
      this.draft.accountId = this.suggestedAccount();
    }
  }

  /** Ce qu'un salaire du professeur de gym, ou ses charges sociales, remplit d'une dépense. */
  private gymExpense(what: 'salary' | 'charges'): { categoryId: number | null; label: string; paymentMode: AccountingPaymentMode } {
    return {
      categoryId: this.categories.find((c) => normalizeForSearch(c.name).startsWith('salaire'))?.id ?? null,
      label: what === 'salary' ? `${GYM_SALARY} — ${MONTH.format(new Date())}` : GYM_CHARGES,
      paymentMode: what === 'salary' ? 'VIREMENT' : 'PRELEVEMENT'
    };
  }

  openEntry(e: AccountingEntry): void {
    if (this.switching) {
      return;
    }
    this.editing = e;
    this.copying = false;
    this.pendingReceipts = [];
    this.createdMessage = undefined;
    this.accountChosen = true;
    this.draft = {
      kind: e.kind, date: e.date, amount: e.amount, label: e.label, party: e.party ?? '', reference: e.reference ?? '',
      paymentMode: e.paymentMode ?? '', accountId: e.accountId, toAccountId: e.toAccountId, categoryId: e.categoryId,
      scope: this.scopeOf(e), reconciled: e.reconciled, pending: e.pending ?? ''
    };
    this.opened();
  }

  /**
   * Exercice où va une copie datée du jour quand l'exercice affiché est clos : l'exercice en cours — le plus récent,
   * s'il est ouvert. Aucun (dernier exercice clos, pas encore de suivant) : la copie n'aurait pas d'exercice où aller.
   */
  private get copyTarget(): AccountingExercise | undefined {
    const latest = this.exercises.reduce<AccountingExercise | undefined>((a, b) => (!a || b.startDate > a.startDate ? b : a), undefined);
    return latest && !latest.closed && latest.id !== this.exercise?.id ? latest : undefined;
  }

  /** Copie demandée depuis un exercice clos : elle s'ouvre une fois affiché l'exercice en cours (`apply`) */
  private pendingCopy?: { exerciseId: number; kind: AccountingEntryKind; preset: Partial<EntryDraft>; told: string };

  /**
   * « Dupliquer » est proposé : une écriture enregistrée est ouverte, et sa copie — datée du jour — a un exercice où
   * aller : l'exercice affiché s'il est ouvert, sinon l'exercice en cours (une écriture d'un exercice clos se duplique :
   * c'est là que sont, au lendemain d'une assemblée générale, le loyer et l'assurance à refaire). Pas en consultation
   * seule, ni pour une remise de chèques : son total est celui de ses chèques, elle se refait par « Déposer à la banque… ».
   */
  get canDuplicate(): boolean {
    const e = this.editing;
    return !!e && !e.chequeCount && (this.canWrite || (this.canEdit && !!this.copyTarget));
  }

  /** Ce que fera « Dupliquer », dit dans son info-bulle. */
  get duplicateTip(): string {
    return this.canWrite ? 'Ouvrir une copie de cette écriture, à la date du jour : rien n\'est enregistré avant « Ajouter »'
      : 'Ouvrir une copie de cette écriture dans l\'exercice en cours, à la date du jour : rien n\'est enregistré avant « Ajouter »';
  }

  /** La fenêtre a été touchée depuis son ouverture : une saisie y est en cours. */
  private get entryTouched(): boolean {
    return JSON.stringify(this.draft) !== this.openedDraft || this.amountText.trim() !== this.openedAmount || !!this.addingName.trim();
  }

  /**
   * « Dupliquer » : la fenêtre passe à une copie de l'écriture ouverte — une NOUVELLE écriture, avec les valeurs
   * affichées, à la date du jour, sans ce qui est propre à un paiement précis : numéro de pièce, pointage,
   * justificatifs. Rien n'est écrit : la copie se vérifie, puis s'ajoute comme toute nouvelle écriture. L'écriture
   * d'origine n'est modifiée que par « Enregistrer » : une saisie en cours dans sa fenêtre ne lui serait pas
   * enregistrée — elle irait dans la copie, sauf la date, le numéro de pièce et le pointage, que la copie ne reprend
   * pas. On le demande d'abord, en le disant. Exercice affiché clos : la copie s'ouvre dans l'exercice en cours, une
   * fois celui-ci affiché. Rend vrai si la fenêtre montre maintenant la copie.
   */
  duplicateEntry(): boolean {
    // (des justificatifs choisis pour l'écriture d'origine et pas encore envoyés seraient perdus avec sa fenêtre)
    if (!this.canDuplicate || this.switching || this.saving || this.uploading || this.pendingReceipts.length > 0) {
      return false;
    }
    if (!this.entryLocked && this.entryTouched && !window.confirm('Les modifications de cette écriture ne sont pas enregistrées : '
        + 'l\'écriture d\'origine restera telle qu\'elle est.\nLa copie reprend ce qui est affiché, sauf la date, le numéro de pièce '
        + 'et le pointage.\n\nDupliquer quand même ?')) {
      return false;
    }
    const d = this.draft;
    // La « Section Gym » n'accepte plus de nouvelle écriture ici (la Gym a sa comptabilité) : la copie passe en
    // fonctionnement général, en le disant — au lieu d'être refusée à « Ajouter »
    const noGym = d.scope === 'gym' && !this.overview?.gymSection;
    const preset: Partial<EntryDraft> = { amount: d.amount, label: d.label, party: d.party, paymentMode: d.paymentMode, accountId: d.accountId,
      toAccountId: d.toAccountId, categoryId: d.categoryId, scope: noGym ? 'general' : d.scope, pending: d.pending };
    const what = 'Copie à la date du jour' + (noGym ? ', sans la « Section Gym » (elle n\'existe plus ici)' : '');
    if (this.canWrite) {
      return this.openCopy(d.kind, preset, `${what} : vérifiez-la, puis choisissez « Ajouter »`);
    }
    const target = this.copyTarget;
    if (!target) {
      return false;
    }
    this.closeEntry();
    this.selectExercise(target.id);
    this.pendingCopy = { exerciseId: target.id, kind: d.kind, preset,
      told: `${what}, dans l'exercice « ${target.label} » : vérifiez-la, puis choisissez « Ajouter »` };
    return false;
  }

  /** Ouvre la copie préparée par « Dupliquer » ; faux si la fenêtre n'a pas pu s'ouvrir. */
  private openCopy(kind: AccountingEntryKind, preset: Partial<EntryDraft>, told: string): boolean {
    this.openNew(kind, preset);
    if (!this.entryOpen || this.editing) {
      return false;
    }
    this.copying = true;
    this.state.showToast(told);
    return true;
  }

  /**
   * Clic à côté de la fenêtre : elle ne se ferme que si rien n'a été saisi (une saisie en cours ne se perd pas ainsi).
   * Une copie est une saisie à vérifier : elle ne se ferme pas ainsi non plus — ni par le second clic d'un double-clic
   * sur « Dupliquer », qui tombe à côté de la fenêtre quand la copie est plus courte que l'écriture d'origine.
   */
  dismissEntry(): void {
    const untouched = !this.entryTouched && this.pendingReceipts.length === 0 && !(this.copying && !this.editing);
    if (this.entryLocked || untouched) {
      this.closeEntry();
    }
  }

  /** Ferme la fenêtre ; des justificatifs d'une écriture enregistrée pas encore envoyés : on le demande d'abord. */
  closeEntry(): void {
    if (this.editing && this.pendingReceipts.length > 0
        && !window.confirm('Des justificatifs n\'ont pas encore été envoyés.\n\nFermer quand même ?')) {
      return;
    }
    this.entryOpen = false;
    this.entryWindow++;
    this.editing = undefined;
    this.copying = false;
    this.pendingReceipts = [];
    this.createdMessage = undefined;
    this.adding = '';
    this.addingName = '';
  }

  /** L'écriture ouverte ne se modifie pas : exercice clos, lecture seule, ou écriture d'un exercice antérieur. */
  get entryLocked(): boolean {
    if (!this.canWrite) {
      return true;
    }
    const e = this.editing;
    const x = this.exercise;
    return !!e && !!x && (e.date < x.startDate || (x.endDate != null && e.date >= x.endDate));
  }

  /**
   * Montant, comptes et type figés : chèque déjà remis à la banque, ou remise de chèques (son total est celui de ses
   * chèques — pour la corriger, on la supprime et on la refait).
   */
  get moneyLocked(): boolean {
    const e = this.editing;
    return !!e && (e.depositId != null || e.chequeCount > 0);
  }

  /** Pourquoi l'écriture ouverte ne se modifie pas, ou pourquoi son montant est figé ; vide si tout se modifie. */
  get lockReason(): string {
    const e = this.editing;
    const x = this.exercise;
    if (this.entryLocked) {
      return !this.canEdit ? 'Consultation seule.'
        : x?.closed ? `L'exercice « ${x.label} » est clos : cette écriture ne se modifie plus. Seul son pointage peut changer.`
          : 'Cette écriture est d\'un exercice précédent : elle ne se modifie plus. Seul son pointage peut changer.';
    }
    if (e?.chequeCount) {
      return 'Le montant d\'une remise est le total de ses chèques. Pour la corriger, supprimez-la — ses chèques '
        + 'redeviennent « à déposer » — puis refaites-la.';
    }
    return e?.depositId != null
      ? 'Ce chèque a été remis à la banque : son montant et son compte ne se modifient plus. Pour le corriger, supprimez d\'abord la remise.'
      : '';
  }

  /** Titre de la fenêtre d'une écriture ; il nomme la comptabilité dès qu'il y en a plusieurs. */
  get entryTitle(): string {
    const kind = this.kindLabel(this.draft.kind);
    const title = this.editing?.chequeCount ? 'Remise de chèques' : this.editing || this.draft.kind === 'TRANSFER' ? kind : `Nouvelle ${kind.toLowerCase()}`;
    return title + (this.copying && !this.editing ? ' (copie)' : '') + this.titleSuffix;
  }

  /** Événements proposés, et celui de l'écriture ouverte s'il n'en fait plus partie. */
  get draftEventMissing(): boolean {
    return this.draft.scope.startsWith('event:') && !this.eventsById.has(Number(this.draft.scope.slice(6)));
  }

  /** Montant en cours de frappe : compris aussitôt (le point comme la virgule, les milliers), sans être réécrit sous les doigts. */
  setAmountText(text: string): void {
    this.amountText = text;
    const parsed = parseAmount(text);
    this.draft.amount = parsed.value;
    this.amountError = parsed.error;
  }

  /** Champ du montant quitté : ce qui a été compris est réécrit comme il se lit (« 1 234,50 »). */
  tidyAmount(): void {
    if (this.draft.amount != null && !this.amountError) {
      this.amountText = formatAmount(this.draft.amount);
    }
  }

  /** « Compris : 1 234,00 € », tant que la saisie ne s'écrit pas déjà ainsi : c'est là que « 1.234 » se lit mille deux cent trente-quatre. */
  get amountHint(): string {
    const amount = this.draft.amount;
    // (le montant ne se coupe pas : ni entre ses groupes de chiffres, ni avant son « € »)
    return amount == null || this.amountError || this.amountText.trim() === formatAmount(amount) ? ''
      : `Compris : ${formatAmount(amount).replace(/ /g, NBSP)}${NBSP}€`;
  }

  /** Montant tel qu'un champ le montre : « 1 234,50 ». */
  amount(value: number | null | undefined): string {
    return formatAmount(value ?? 0);
  }

  /** Dernière ligne des listes Nature, Rattachement et Mode de paiement de la fenêtre d'une écriture : « + Ajouter… » */
  readonly addOption = '+';
  readonly addCategoryOption = -1;

  onModeChange(mode: AccountingPaymentMode | ''): void {
    if (mode === this.addOption) {
      this.startAdding('mode');
      return;
    }
    this.draft.paymentMode = mode;
    if (!this.editing && !this.accountChosen && this.draft.kind !== 'TRANSFER') {
      this.draft.accountId = this.suggestedAccount();
    }
  }

  onScopeChange(scope: string): void {
    if (scope === this.addOption) {
      this.startAdding('scope');
    } else {
      this.draft.scope = scope;
    }
  }

  onCategoryChange(id: number | null): void {
    if (id === this.addCategoryOption) {
      this.startAdding('category');
    } else {
      this.draft.categoryId = id;
    }
  }

  /** « + Ajouter… » choisi dans une liste : elle laisse place au champ du nom (le choix d'avant est gardé si l'on renonce). */
  startAdding(what: 'category' | 'scope' | 'mode'): void {
    if (this.entryLocked || !this.canEdit) {
      return;
    }
    this.adding = what;
    this.addingName = '';
  }

  cancelAdding(): void {
    this.adding = '';
    this.addingName = '';
  }

  /**
   * Crée la nature, le rattachement ou le mode de paiement nommé, puis le choisit pour l'écriture ouverte, sans la
   * quitter. Refus du serveur (nom déjà porté, limite atteinte) : il est dit, le nom saisi est gardé.
   */
  confirmAdding(): void {
    const what = this.adding;
    const name = this.addingName.trim();
    const o = this.overview;
    if (!what || !name || !o || this.saving || this.entryLocked || !this.canEdit) {
      return;
    }
    const entryWindow = this.entryWindow;
    const known = new Set<number | string | null>(what === 'category' ? o.categories.map((c) => c.id)
      : what === 'scope' ? o.scopes.map((x) => x.id) : o.paymentModes.map((m) => m.code));
    const path = what === 'category' ? '/categories' : what === 'scope' ? '/scopes' : '/payment-modes';
    this.write(this.api.accounting('POST', path, this.at, { name }), (answer) => {
      if (entryWindow !== this.entryWindow || this.adding !== what) {
        // Fenêtre fermée, ou ajout abandonné, avant la réponse : ce qui est créé reste dans la liste, rien n'est choisi
        return;
      }
      if (what === 'category') {
        this.draft.categoryId = answer.categories.find((c) => !known.has(c.id))?.id ?? this.draft.categoryId;
      } else if (what === 'scope') {
        const created = answer.scopes.find((x) => !known.has(x.id));
        this.draft.scope = created?.id != null ? `scope:${created.id}` : this.draft.scope;
      } else {
        const created = answer.paymentModes.find((m) => !known.has(m.code));
        if (created) {
          this.onModeChange(created.code);
        }
      }
      this.cancelAdding();
    });
  }

  /** État d'une dépense : en attente ou en cours, elle ne figure sur aucun relevé — son pointage est retiré. */
  onPendingChange(): void {
    if (this.draft.pending) {
      this.draft.reconciled = false;
    }
  }

  /**
   * Écriture datée dans le futur : ce qu'en dira le serveur — permise (dépense en attente ou en cours), refusée (toute
   * autre écriture), ou trop lointaine (plus de cinq ans, la limite du serveur : c'est une année mal tapée, « 62 » lu
   * 2062). Un rappel, d'après l'horloge de l'appareil : rien n'est empêché ici, le serveur décide.
   */
  private get futureState(): '' | 'allowed' | 'refused' | 'far' {
    const d = this.draft;
    const today = todayIso();
    if (this.entryLocked || !d.date || d.date <= today) {
      return '';
    }
    if (d.kind !== 'EXPENSE' || !d.pending) {
      return 'refused';
    }
    return d.date > String(Number(today.slice(0, 4)) + 5) + today.slice(4) ? 'far' : 'allowed';
  }

  /** La règle de la date future, dite sous la date (textes courts : sur ordinateur ils partagent une ligne avec la note du montant). */
  get futureNote(): string {
    switch (this.futureState) {
      case 'allowed': return 'Date future : permise tant que la dépense est en attente ou en cours.';
      case 'refused': return 'Date future : refusée, sauf pour une dépense en attente ou en cours.';
      case 'far': return 'Date à plus de cinq ans : vérifiez l\'année.';
      default: return '';
    }
  }

  /** La note de la date annonce un refus : elle est montrée comme une erreur, pas comme un simple rappel. */
  get futureRefused(): boolean {
    return this.futureState === 'refused' || this.futureState === 'far';
  }

  onAccountChange(id: number | string | null): void {
    this.draft.accountId = id == null || id === '' ? null : Number(id);
    this.accountChosen = true;
  }

  get entryValid(): boolean {
    const d = this.draft;
    return !!d.date && !this.amountError && d.amount != null && d.amount > 0 && !!d.label.trim() && d.accountId != null
      && !this.adding && (d.kind !== 'TRANSFER' || (d.toAccountId != null && d.toAccountId !== d.accountId));
  }

  saveEntry(): void {
    if (!this.entryValid || this.entryLocked || this.saving || this.uploading) {
      return;
    }
    const payload = this.payload();
    const editing = this.editing;
    if (editing) {
      this.write(this.api.accounting('PUT', `/entries/${editing.id}`, this.at, payload), () => {
        this.closeEntry();
        this.state.showToast('Écriture enregistrée');
      });
      return;
    }
    const known = new Set((this.overview?.entries ?? []).map((e) => e.id));
    this.write(this.api.accounting('POST', '/entries', this.at, payload), (o) => {
      const saved = payload.kind === 'TRANSFER' ? 'Mouvement enregistré' : `${this.kindLabel(payload.kind)} enregistrée`;
      if (this.pendingReceipts.length === 0) {
        this.closeEntry();
        this.state.showToast(saved);
        return;
      }
      // L'écriture créée : la plus récente des nouvelles qui porte ce qui vient d'être saisi
      const created = o.entries.filter((e) => !known.has(e.id) && e.kind === payload.kind && e.date === payload.date
        && e.label === payload.label && e.amount === payload.amount).sort((a, b) => b.id - a.id)[0];
      if (created) {
        // La fenêtre passe en modification pendant l'envoi de ses justificatifs, puis se ferme
        this.editing = created;
        this.createdMessage = saved;
        this.uploadPending(created.id);
      } else {
        // Datée hors de l'exercice affiché : elle est enregistrée, mais n'est pas dans cet écran
        this.pendingReceipts = [];
        this.closeEntry();
        this.state.showToast(`${saved} dans un autre exercice : ouvrez-la pour y joindre ses justificatifs`, AppStateService.ERROR_TOAST_MS);
      }
    });
  }

  deleteEntry(): void {
    const e = this.editing;
    const question = e?.chequeCount
      ? `Supprimer cette remise du ${this.day(e.date)} (${this.money(e.amount)}) ?\n\nSes chèques redeviendront « à déposer ».`
      : `Supprimer cette écriture du ${this.day(e?.date)} (${this.money(e?.amount)}) ?`;
    if (!e || this.entryLocked || !window.confirm(question)) {
      return;
    }
    this.write(this.api.accounting('DELETE', `/entries/${e.id}`, this.at), () => {
      // Les justificatifs en attente d'envoi partent avec l'écriture : rien à demander avant de fermer
      this.pendingReceipts = [];
      this.closeEntry();
      this.state.showToast(e.chequeCount ? 'Remise supprimée' : 'Écriture supprimée');
    });
  }

  /**
   * Pointage (la ligne figure sur le relevé) : permis même dans un exercice clos. Plusieurs cases cochées à la suite
   * s'enregistrent une à une, dans l'ordre ; la case revient à son état si le serveur refuse.
   */
  toggleReconciled(e: AccountingEntry, box: HTMLInputElement): void {
    const reconciled = box.checked;
    const revert = (): void => {
      box.checked = this.known(e.id)?.reconciled ?? e.reconciled;
    };
    if (!this.canEdit || this.switching) {
      revert();
      return;
    }
    this.write(this.api.accounting('PUT', `/entries/${e.id}/reconciled`, this.at, { reconciled }), () => {
      if (this.editing?.id === e.id) {
        this.draft.reconciled = reconciled;
        this.followEditing();
      }
    }, revert);
  }

  // ===== Justificatifs =====

  /** Encore de la place pour un justificatif sur l'écriture ouverte (cinq au plus). */
  get receiptRoom(): number {
    return MAX_RECEIPTS - (this.editing?.attachments.length ?? 0) - this.pendingReceipts.length;
  }

  /** Photo, PDF ou document choisi (appareil photo, galerie, fichiers) : réduit s'il s'agit d'une photo, puis envoyé ou mis en attente. */
  async addReceipts(input: HTMLInputElement): Promise<void> {
    const files = Array.from(input.files ?? []);
    input.value = '';
    if (this.entryLocked || !this.overview?.receipts) {
      return;
    }
    const opened = this.entryWindow;
    for (const file of files) {
      if (this.receiptRoom <= 0) {
        this.state.showToast(`Une écriture porte ${MAX_RECEIPTS} justificatifs au plus`);
        break;
      }
      const receipt = await shrinkReceipt(file);
      if (opened !== this.entryWindow) {
        // Fenêtre fermée (ou une autre ouverte) pendant la réduction de la photo : le fichier n'est joint à rien
        return;
      }
      if (receipt.blob.size > MAX_RECEIPT_BYTES) {
        this.state.showToast(`« ${file.name} » dépasse 10${NBSP}Mo : il n'a pas été ajouté`);
        continue;
      }
      this.pendingReceipts = [...this.pendingReceipts, receipt];
    }
    this.sendReceipts();
  }

  /** Envoie les justificatifs en attente de l'écriture ouverte (après leur choix, ou pour réessayer après un échec). */
  sendReceipts(): void {
    if (this.editing && !this.uploading && this.pendingReceipts.length > 0) {
      this.uploadPending(this.editing.id);
    }
  }

  /** Affiche une image en grand, ou enregistre un PDF ou un document : le fichier est lu par l'application, jamais ouvert par une adresse. */
  openAttachment(a: AccountingAttachment): void {
    if (this.openingAttachment != null) {
      return;
    }
    this.openingAttachment = a.id;
    const visit = this.visit;
    this.api.getAccountingAttachment(a.id).subscribe({
      next: (blob) => {
        if (visit !== this.visit) {
          // Écran quitté (ou autre compte) entre-temps : rien n'est montré
          return;
        }
        this.openingAttachment = undefined;
        if (this.isImage(a)) {
          this.closeViewer();
          this.viewer = { attachment: a, url: URL.createObjectURL(blob), blob };
        } else {
          this.downloadReceipt(a.name, blob);
        }
      },
      error: (e: HttpErrorResponse) => {
        if (visit !== this.visit) {
          return;
        }
        this.openingAttachment = undefined;
        this.tellFileError(e, e.status === 404 ? 'Ce justificatif est introuvable dans SharePoint'
          : 'Le justificatif n\'a pas pu être lu : réessayez dans un instant');
      }
    });
  }

  downloadViewed(): void {
    if (this.viewer) {
      this.downloadReceipt(this.viewer.attachment.name, this.viewer.blob);
    }
  }

  private downloadReceipt(name: string, blob: Blob): void {
    const visit = this.visit;
    const stillCurrent = () => visit === this.visit;
    const androidSave = saveAndroidBlob(name, blob, stillCurrent);
    if (!androidSave) {
      downloadBlob(name, blob);
      return;
    }
    androidSave.catch(() => {
      if (stillCurrent()) {
        this.state.showToast('Le justificatif n’a pas pu être téléchargé : réessayez dans un instant', AppStateService.ERROR_TOAST_MS);
      }
    });
  }

  closeViewer(): void {
    if (this.viewer) {
      URL.revokeObjectURL(this.viewer.url);
      this.viewer = undefined;
    }
  }

  removePending(receipt: Receipt): void {
    if (receipt !== this.sending) {
      this.pendingReceipts = this.pendingReceipts.filter((r) => r !== receipt);
    }
  }

  removeAttachment(a: AccountingAttachment): void {
    if (this.entryLocked || !window.confirm('Retirer ce justificatif de l\'écriture ?\n\nLe fichier reste dans le dossier de la comptabilité.')) {
      return;
    }
    this.write(this.api.accounting('DELETE', `/attachments/${a.id}`, this.at), () => this.followEditing());
  }

  /** Envoie un à un les justificatifs en attente ; au premier échec, les suivants restent en attente dans la fenêtre. */
  private uploadPending(entryId: number): void {
    const next = this.pendingReceipts[0];
    if (!next) {
      this.sending = undefined;
      return;
    }
    this.sending = next;
    this.inOrder(this.api.addAccountingAttachment(entryId, next.blob, next.name, this.at)).subscribe({
      next: (answer) => {
        if (!answer.current) {
          // Écran quitté pendant l'envoi : le justificatif est déposé, la fenêtre d'alors n'existe plus
          this.outdated();
          return;
        }
        this.sending = undefined;
        this.pendingReceipts = this.pendingReceipts.filter((r) => r !== next);
        this.written(answer.value);
        this.followEditing();
        // Fenêtre fermée puis rouverte sur une autre écriture pendant l'envoi : les fichiers en attente sont les siens
        if (this.editing && this.pendingReceipts.length > 0) {
          this.uploadPending(this.editing.id);
          return;
        }
        const created = this.createdMessage;
        if (created && this.editing?.id === entryId) {
          this.closeEntry();
          this.state.showToast(`${created}, avec ses justificatifs`);
        } else {
          this.state.showToast('Justificatif ajouté');
        }
      },
      error: (e: HttpErrorResponse) => {
        // Les justificatifs restants attendent dans la fenêtre, qui reste ouverte : « Réessayer l'envoi » les renvoie
        // (l'échec d'un envoi d'une visite passée de l'écran ne touche pas à celui qui est en route)
        if (this.sending === next) {
          this.sending = undefined;
          this.createdMessage = undefined;
        }
        this.state.onWriteError(e);
        this.afterFailure(e);
      }
    });
  }

  /** L'écriture ouverte suit sa version relue (justificatifs ajoutés ou retirés, pointage). */
  private followEditing(): void {
    const id = this.editing?.id;
    if (id != null) {
      this.editing = this.known(id) ?? this.editing;
    }
  }

  /** Écriture affichée (dans l'exercice, ou chèque en attente d'un exercice précédent), dans sa dernière version reçue. */
  private known(id: number): AccountingEntry | undefined {
    const o = this.overview;
    return o?.entries.find((e) => e.id === id) ?? o?.chequesToDeposit.find((e) => e.id === id) ?? o?.chequesIssued.find((e) => e.id === id);
  }

  // ===== Chèques : remise à la banque =====

  toggleCheque(id: number, checked: boolean): void {
    if (checked) {
      this.chequeSelection.add(id);
    } else {
      this.chequeSelection.delete(id);
    }
  }

  selectAllCheques(checked: boolean): void {
    this.chequeSelection.clear();
    if (checked) {
      this.chequeRows.forEach((r) => this.chequeSelection.add(r.entry.id));
    }
  }

  openDeposit(): void {
    if (!this.canWrite || this.switching || this.chequeSelection.size === 0) {
      return;
    }
    this.depositDraft = { date: todayIso(), toAccountId: this.firstOf('BANK') ?? this.depositAccounts[0]?.id ?? null, reference: '' };
    this.depositOpen = true;
  }

  saveDeposit(): void {
    const d = this.depositDraft;
    if (!d.date || d.toAccountId == null || this.chequeSelection.size === 0 || this.saving) {
      return;
    }
    const count = this.chequeSelection.size;
    this.write(this.api.accounting('POST', '/deposits', this.at,
      { date: d.date, toAccountId: d.toAccountId, chequeIds: [...this.chequeSelection], reference: d.reference.trim() || null }), () => {
      this.depositOpen = false;
      this.chequeSelection.clear();
      this.state.showToast(count === 1 ? 'Remise de 1 chèque enregistrée' : `Remise de ${count} chèques enregistrée`);
    });
  }

  // ===== Journal : plusieurs écritures à la fois =====

  /** Entre dans le mode « sélection » du Journal (une case par écriture, la barre de sélection), ou en sort. */
  toggleSelecting(): void {
    if (this.selecting) {
      this.endSelecting();
    } else if (this.canEdit && !this.switching) {
      this.selecting = true;
    }
  }

  /** Fin du mode « sélection » : plus rien n'est coché, la fenêtre « Modifier N écritures » se ferme. */
  private endSelecting(): void {
    this.selecting = false;
    this.bulkOpen = false;
    this.bulkRefusal = '';
    this.unpick();
  }

  /** Plus rien de coché (filtre changé, sélection terminée) : le refus affiché dans la barre ne vaut plus. */
  private unpick(): void {
    this.picked.clear();
    this.bulkError = '';
  }

  togglePicked(id: number): void {
    if (!this.selecting) {
      return;
    }
    if (!this.picked.delete(id)) {
      this.picked.add(id);
    }
    this.bulkError = '';
  }

  /** « Tout cocher » : les écritures affichées seulement — les filtres servent à choisir. */
  pickAll(checked: boolean): void {
    this.unpick();
    if (checked) {
      this.visibleRows.forEach((r) => this.picked.add(r.entry.id));
    }
  }

  /** Toutes les écritures affichées sont cochées (une écriture cochée est toujours affichée). */
  get pickedAll(): boolean {
    return this.picked.size > 0 && this.picked.size === this.visibleRows.length;
  }

  get pickedSome(): boolean {
    return this.picked.size > 0 && this.picked.size < this.visibleRows.length;
  }

  /** Trop d'écritures cochées pour un seul enregistrement. */
  get bulkTooMany(): boolean {
    return this.picked.size > MAX_BULK;
  }

  get bulkReady(): boolean {
    return this.picked.size > 0 && !this.bulkTooMany && !this.saving && !this.switching;
  }

  /** Ce que dit la barre de sélection : combien d'écritures sont cochées, et pourquoi rien ne se fait au-delà de la limite. */
  get bulkNote(): string {
    const n = this.picked.size;
    return n === 0 ? 'Cochez les écritures à modifier' : n === 1 ? '1 écriture cochée'
      : `${n} écritures cochées` + (this.bulkTooMany ? ` — ${MAX_BULK} au plus à la fois : affinez avec les filtres` : '');
  }

  openBulk(): void {
    if (!this.selecting || !this.canEdit || !this.bulkReady) {
      return;
    }
    this.bulkDraft = emptyBulk();
    this.bulkRefusal = '';
    this.bulkOpen = true;
  }

  closeBulk(): void {
    this.bulkOpen = false;
    this.bulkRefusal = '';
  }

  get bulkTitle(): string {
    return (this.picked.size === 1 ? 'Modifier 1 écriture' : `Modifier ${this.picked.size} écritures`) + this.titleSuffix;
  }

  /** Mouvements entre comptes parmi les écritures cochées : ils n'acceptent en lot que le pointage — dit avant d'essayer. */
  get bulkMovesNote(): string {
    const moves = this.rows.filter((r) => r.entry.kind === 'TRANSFER' && this.picked.has(r.entry.id)).length;
    return moves === 0 ? '' : (moves === 1 ? 'Dont 1 mouvement entre comptes : seul son pointage' : `Dont ${moves} mouvements entre comptes : seul leur pointage`)
      + ' se modifie ici. Un autre choix serait refusé, pour toutes les écritures cochées.';
  }

  /** « En attente » ou « En cours » demandé : une telle dépense n'est jamais pointée — la liste « Pointé » le montre, figée. */
  get bulkUnreconciled(): boolean {
    return this.bulkDraft.pending === 'ATTENTE' || this.bulkDraft.pending === 'EN_COURS';
  }

  /** Ce que montre la liste « Pointé » : le choix fait, ou « Non pointé » tant que l'état demandé l'impose. */
  get bulkReconciled(): string {
    return this.bulkUnreconciled ? 'no' : this.bulkDraft.reconciled;
  }

  /** Un choix de la fenêtre ; le refus affiché, qui portait sur les choix d'avant, s'efface. */
  setBulk(field: keyof BulkDraft, value: string): void {
    this.bulkDraft[field] = value;
    this.bulkRefusal = '';
  }

  /** Au moins une liste a quitté « Ne pas changer ». */
  get bulkChanged(): boolean {
    return Object.values(this.bulkDraft).some((value) => value !== KEEP);
  }

  /**
   * Enregistre les choix pour toutes les écritures cochées — tout ou rien : si l'une d'elles ne peut pas les recevoir,
   * le serveur ne modifie rien et dit laquelle et pourquoi. Une seule action dans l'Historique.
   */
  saveBulk(): void {
    if (!this.bulkOpen || !this.bulkChanged || !this.bulkReady) {
      return;
    }
    const d = this.bulkDraft;
    const ids = [...this.picked];
    const body: Record<string, unknown> = { ids };
    if (d.scope !== KEEP) {
      body['scope'] = d.scope;
    }
    if (d.category !== KEEP) {
      body['categoryId'] = Number(d.category);
    }
    if (d.mode !== KEEP) {
      body['paymentMode'] = d.mode;
    }
    if (d.account !== KEEP) {
      body['accountId'] = Number(d.account);
    }
    if (d.pending !== KEEP) {
      body['pending'] = d.pending === 'final' ? '' : d.pending;
    }
    if (this.bulkReconciled !== KEEP) {
      body['reconciled'] = this.bulkReconciled === 'yes';
    }
    this.write(this.api.accounting('PUT', '/entries/bulk', this.at, body), () => {
      this.endSelecting();
      this.state.showToast(ids.length === 1 ? '1 écriture modifiée' : `${ids.length} écritures modifiées`);
    }, (e) => this.bulkRefused(e, 'modifié'));
  }

  /** Supprime les écritures cochées, après une confirmation qui dit combien ; tout ou rien, comme la modification. */
  deletePicked(): void {
    if (!this.selecting || !this.canWrite || !this.bulkReady) {
      return;
    }
    const ids = [...this.picked];
    const chosen = this.rows.filter((r) => this.picked.has(r.entry.id)).map((r) => r.entry);
    const deposits = chosen.filter((e) => e.chequeCount > 0);
    // Lignes touchées : les écritures, leurs justificatifs, et les chèques que libère une remise supprimée sans eux
    const touched = chosen.length + chosen.reduce((sum, e) => sum + e.attachments.length, 0)
      + deposits.reduce((sum, d) => sum + d.chequeCount - chosen.filter((e) => e.depositId === d.id).length, 0);
    const question = (ids.length === 1 ? 'Supprimer l\'écriture cochée ?' : `Supprimer les ${ids.length} écritures cochées ?`)
      + (deposits.length > 0 ? '\n\nLes chèques d\'une remise supprimée redeviennent « à déposer », sauf ceux qui sont cochés aussi.' : '')
      + (touched <= UNDO_MAX_ROWS ? '\n\nVous pourrez l\'annuler par la flèche « Annuler », en haut de l\'écran.'
        : `\n\nAttention : avec leurs justificatifs et les chèques de leurs remises, cette suppression touche plus de ${UNDO_MAX_ROWS} lignes. `
          + 'Elle ne s\'annulera pas par la flèche « Annuler » : seul un administrateur pourra la défaire, dans l\'Historique.');
    if (!window.confirm(question)) {
      return;
    }
    this.bulkError = '';
    this.write(this.api.accounting('POST', '/entries/bulk-delete', this.at, { ids }), () => {
      this.endSelecting();
      this.state.showToast(ids.length === 1 ? '1 écriture supprimée' : `${ids.length} écritures supprimées`);
    }, (e) => this.bulkRefused(e, 'supprimé'));
  }

  /**
   * Refus d'une modification ou d'une suppression en lot : rien n'a été fait. La raison que donne le serveur est
   * montrée là où le geste a été fait — dans la fenêtre, qui reste ouverte avec ses choix, ou dans la barre de
   * sélection — et non dans un message passager. Une écriture cochée n'existe plus (supprimée d'un autre poste) : la
   * liste est relue, et seules celles qui existent encore restent cochées.
   *
   * @return vrai si le refus a été dit ici
   */
  private bulkRefused(e: HttpErrorResponse, done: string): boolean {
    if (e.status === 404) {
      this.closeBulk();
      this.state.showToast(`Une écriture cochée n'existe plus : la liste a été relue. Rien n'a été ${done}.`, AppStateService.ERROR_TOAST_MS);
      return true;
    }
    const message = e.status === 400 || e.status === 409 ? this.state.serverMessage(e) : '';
    if (!message) {
      return false;
    }
    if (this.bulkOpen) {
      this.bulkRefusal = message;
    } else {
      this.bulkError = message;
    }
    return true;
  }

  // ===== Exercices =====

  openExerciseDialog(mode: 'open' | 'close' | 'rename'): void {
    const o = this.overview;
    if (!o || !this.canEdit || this.switching) {
      return;
    }
    this.exerciseDialog = mode === 'open' ? { mode, label: o.nextLabel ?? '', date: o.nextStart ?? '' }
      : mode === 'close' ? { mode, label: o.exercise?.label ?? '', date: o.exercise?.endDate ?? todayIso() }
        : { mode, label: o.exercise?.label ?? '', date: o.exercise?.startDate ?? '' };
  }

  /** Premier exercice : sa date de début se choisit (et se corrige tant qu'il est ouvert et le seul). */
  get startDateEditable(): boolean {
    const d = this.exerciseDialog;
    if (!d) {
      return false;
    }
    return d.mode === 'open' ? !this.overview?.nextStart
      : d.mode === 'rename' && this.exercises.length === 1 && !this.exercise?.closed;
  }

  /** Exercice rouvert alors que le suivant existe : il se clôt à la date déjà connue. */
  get closeDateKnown(): boolean {
    return this.exerciseDialog?.mode === 'close' && !!this.exercise?.endDate;
  }

  /** La fenêtre de l'exercice porte ce qu'il faut pour être enregistrée. */
  get exerciseReady(): boolean {
    const d = this.exerciseDialog;
    return !!d && (d.mode === 'open' ? !!this.overview?.nextStart || !!d.date : d.mode === 'close' ? !!d.date : !!d.label.trim());
  }

  saveExercise(): void {
    const d = this.exerciseDialog;
    const x = this.exercise;
    if (!d || this.saving || !this.exerciseReady) {
      return;
    }
    const label = d.label.trim();
    if (d.mode === 'open') {
      this.write(this.api.accounting('POST', '/exercises', this.here, { label: label || null, startDate: d.date || null }), () => {
        this.exerciseDialog = undefined;
        this.state.showToast('Exercice ouvert');
      }, undefined, true);
    } else if (x && d.mode === 'close') {
      this.write(this.api.accounting('POST', `/exercises/${x.id}/close`, this.here, { date: d.date }), () => {
        this.exerciseDialog = undefined;
        this.setView('summary');
        this.state.showToast('Exercice clos : voici son bilan');
      });
    } else if (x && label) {
      this.write(this.api.accounting('PUT', `/exercises/${x.id}`, this.here,
        { label, startDate: this.startDateEditable && d.date ? d.date : null }), () => {
        this.exerciseDialog = undefined;
      });
    }
  }

  reopenExercise(): void {
    const x = this.exercise;
    if (!x || !this.canReopen || !window.confirm(`Rouvrir l'exercice « ${x.label} » ?\n\nSes écritures pourront de nouveau être modifiées.`)) {
      return;
    }
    this.write(this.api.accounting('POST', `/exercises/${x.id}/reopen`, this.here), () => this.state.showToast('Exercice rouvert'));
  }

  deleteExercise(): void {
    const x = this.exercise;
    if (!x || !this.canDeleteExercise || !window.confirm(`Supprimer l'exercice « ${x.label} », ouvert par erreur ?`)) {
      return;
    }
    this.write(this.api.accounting('DELETE', `/exercises/${x.id}`, this.here), () => {
      this.exerciseDialog = undefined;
      this.state.showToast('Exercice supprimé');
    }, undefined, true);
  }

  /** Classeur de toutes les comptabilités et de tous leurs exercices : la copie qui sert quand l'application ne répond pas. */
  exportAll(): void {
    this.exportExcel(true);
  }

  /** Classeur de l'exercice affiché ; `all` : le classeur complet. */
  exportExcel(all = false): void {
    if (this.saving) {
      return;
    }
    this.exporting = true;
    this.api.exportAccounting(this.at, all).subscribe({
      next: (response) => {
        this.exporting = false;
        const name = /filename="([^"]+)"/.exec(response.headers.get('Content-Disposition') ?? '')?.[1]
          ?? (all ? 'comptabilite-complete.xlsx' : 'comptabilite.xlsx');
        if (response.body) {
          downloadBlob(name, response.body);
        }
      },
      error: (e: HttpErrorResponse) => {
        this.exporting = false;
        this.tellFileError(e, 'Le classeur n\'a pas pu être préparé : réessayez dans un instant');
      }
    });
  }

  // ===== Comptes et natures =====

  /**
   * Comptabilité entièrement vide : comptes et natures de départ (un administrateur qui la prépare avant de l'ouvrir
   * au bureau ; ouverte au bureau alors qu'elle est vide, le serveur les crée de lui-même).
   */
  createDefaults(): void {
    if (!this.canEdit || !this.empty || this.saving) {
      return;
    }
    this.write(this.api.accounting('POST', '/defaults', this.at), () => this.state.showToast('Comptes et natures de départ créés'));
  }

  addAccount(): void {
    const name = this.newAccount.name.trim();
    if (!name || !this.canEdit || this.saving) {
      return;
    }
    const opening = parseAmount(this.newAccount.opening, true);
    if (opening.error) {
      this.state.showToast(`Solde de départ — ${lowerFirst(opening.error)}`, AppStateService.ERROR_TOAST_MS);
      return;
    }
    this.write(this.api.accounting('POST', '/accounts', this.at,
      { name, kind: this.newAccount.kind, openingBalance: opening.value ?? 0 }), () => {
      this.newAccount = { name: '', kind: 'BANK', opening: '' };
    });
  }

  renameAccount(a: AccountingAccount, input: HTMLInputElement): void {
    const name = input.value.trim();
    if (!name || name === a.name || !this.canEdit) {
      input.value = a.name;
      return;
    }
    this.write(this.api.accounting('PUT', `/accounts/${a.id}`, this.at, { name }), undefined, () => input.value = a.name);
  }

  setAccountKind(a: AccountingAccount, select: HTMLSelectElement): void {
    const kind = select.value;
    if (kind === a.kind) {
      return;
    }
    if (!this.canEdit) {
      select.value = a.kind;
      return;
    }
    this.write(this.api.accounting('PUT', `/accounts/${a.id}`, this.at, { kind }), undefined, () => select.value = a.kind);
  }

  /** Comptes dans lesquels ce compte peut être compté : les comptes ordinaires de la comptabilité, hors chèques à déposer. */
  receiversOf(a: AccountingAccount): AccountingAccount[] {
    return this.receivers.get(a.id) ?? NO_ACCOUNT;
  }

  /** D'autres comptes sont « comptés » dans ce compte : il ne se supprime pas tant qu'ils le sont. */
  receives(a: AccountingAccount): boolean {
    return this.accountSets.has(a.id);
  }

  /** « Compté dans Compte courant — hors total », « Avec Compte Gym », ou rien. */
  accountNote(a: AccountingAccount): string {
    return this.accountNotes.get(a.id) ?? '';
  }

  /**
   * « Compté dans » : ce compte devient une part d'un autre (compte virtuel) — tout ce qui s'y passe compte aussi dans
   * cet autre compte, sauf son solde de départ. Valeur 0 : un compte ordinaire. Figé dès qu'un exercice est clos.
   */
  setCountedIn(a: AccountingAccount, select: HTMLSelectElement): void {
    const current = a.countedInId ?? 0;
    const wanted = Number(select.value) || 0;
    if (wanted === current) {
      return;
    }
    if (!this.canEdit) {
      select.value = String(current);
      return;
    }
    this.write(this.api.accounting('PUT', `/accounts/${a.id}`, this.at, { countedInId: wanted }), undefined, () => select.value = String(current));
  }

  /** Solde de départ d'un compte : son solde au début du premier exercice (figé dès qu'un exercice est clos). */
  setOpening(a: AccountingAccount, input: HTMLInputElement): void {
    const value = this.typedOpening(input, a.openingBalance);
    if (value !== undefined) {
      this.write(this.api.accounting('PUT', `/accounts/${a.id}`, this.at, { openingBalance: value }), undefined,
        () => input.value = formatAmount(a.openingBalance));
    }
  }

  /**
   * Solde de départ tapé dans un champ (négatif permis) : le montant à enregistrer, ou rien — saisie vide de sens
   * (elle est dite, et le champ reprend le solde enregistré), solde inchangé (le champ est réécrit comme il se lit),
   * ou consultation seule.
   */
  private typedOpening(input: HTMLInputElement, current: number): number | undefined {
    const parsed = parseAmount(input.value, true);
    if (parsed.error) {
      this.state.showToast(`Solde de départ — ${lowerFirst(parsed.error)}`, AppStateService.ERROR_TOAST_MS);
    }
    const value = parsed.value ?? 0;
    if (!this.canEdit || parsed.error || value === current) {
      input.value = formatAmount(current);
      return undefined;
    }
    return value;
  }

  deleteAccount(a: AccountingAccount): void {
    if (!this.canEdit || a.entryCount > 0 || this.receives(a) || !window.confirm(`Supprimer le compte « ${a.name} » ?`)) {
      return;
    }
    this.write(this.api.accounting('DELETE', `/accounts/${a.id}`, this.at));
  }

  reorderAccounts(order: string[]): void {
    if (!this.canEdit || !this.overview) {
      return;
    }
    const byId = new Map(this.overview.accounts.map((a) => [String(a.id), a]));
    this.overview.accounts = order.map((id) => byId.get(id)).filter((a): a is AccountingAccount => !!a);
    this.accountIds = order;
    this.splitAccounts();
    this.orderWrite(this.accountOrders, '/accounts/order').push({ at: this.at, ids: order.map(Number) });
  }

  addCategory(): void {
    const name = this.newCategoryName.trim();
    if (!name || !this.canEdit || this.saving) {
      return;
    }
    this.write(this.api.accounting('POST', '/categories', this.at, { name }), () => this.newCategoryName = '');
  }

  renameCategory(c: AccountingCategory, input: HTMLInputElement): void {
    const name = input.value.trim();
    if (!name || name === c.name || !this.canEdit) {
      input.value = c.name;
      return;
    }
    this.write(this.api.accounting('PUT', `/categories/${c.id}`, this.at, { name }), undefined, () => input.value = c.name);
  }

  deleteCategory(c: AccountingCategory): void {
    if (!this.canEdit || c.entryCount > 0 || !window.confirm(`Supprimer la nature « ${c.name} » ?`)) {
      return;
    }
    this.write(this.api.accounting('DELETE', `/categories/${c.id}`, this.at));
  }

  reorderCategories(order: string[]): void {
    if (!this.canEdit || !this.overview) {
      return;
    }
    const byId = new Map(this.overview.categories.map((c) => [String(c.id), c]));
    this.overview.categories = order.map((id) => byId.get(id)).filter((c): c is AccountingCategory => !!c);
    this.categoryIds = order;
    this.orderWrite(this.categoryOrders, '/categories/order').push({ at: this.at, ids: order.map(Number) });
  }

  // ===== Rattachements ajoutés, solde suivi =====

  addScope(): void {
    const name = this.newScopeName.trim();
    if (!name || !this.canEdit || this.saving) {
      return;
    }
    this.write(this.api.accounting('POST', '/scopes', this.at, { name }), () => this.newScopeName = '');
  }

  renameScope(s: AccountingScope, input: HTMLInputElement): void {
    const name = input.value.trim();
    if (!name || name === s.name || !this.canEdit) {
      input.value = s.name;
      return;
    }
    this.write(this.api.accounting('PUT', `/scopes/${s.id}`, this.at, { name }), undefined, () => input.value = s.name);
  }

  /**
   * Suivre le solde d'un rattachement, ou de la « Section Gym » : solde de départ + recettes − dépenses rattachées,
   * montré après le total des comptes sans s'y ajouter. La case revient à son état si le serveur refuse.
   */
  setScopeTracked(s: AccountingScope, box: HTMLInputElement): void {
    const tracked = box.checked;
    if (!this.canEdit) {
      box.checked = s.tracked;
      return;
    }
    this.write(this.api.accounting('PUT', this.scopePath(s), this.at, { tracked }), undefined, () => box.checked = s.tracked);
  }

  /** Solde de départ d'un solde suivi : comme celui d'un compte, figé dès qu'un exercice est clos. */
  setScopeOpening(s: AccountingScope, input: HTMLInputElement): void {
    const value = this.typedOpening(input, s.openingBalance);
    if (value !== undefined) {
      this.write(this.api.accounting('PUT', this.scopePath(s), this.at, { openingBalance: value }), undefined,
        () => input.value = formatAmount(s.openingBalance));
    }
  }

  deleteScope(s: AccountingScope): void {
    if (!this.canEdit || s.gym || s.entryCount > 0 || !window.confirm(`Supprimer le rattachement « ${s.name} » ?`)) {
      return;
    }
    this.write(this.api.accounting('DELETE', `/scopes/${s.id}`, this.at));
  }

  reorderScopes(order: string[]): void {
    if (!this.canEdit || !this.overview) {
      return;
    }
    const byId = new Map(this.overview.scopes.map((s) => [String(s.id), s]));
    this.overview.scopes = order.map((id) => byId.get(id)).filter((s): s is AccountingScope => !!s);
    this.scopeIds = order;
    this.orderWrite(this.scopeOrders, '/scopes/order').push({ at: this.at, ids: order.map(Number) });
  }

  /** Route d'un rattachement : la « Section Gym » a la sienne (ses réglages n'ont de ligne qu'une fois touchés). */
  private scopePath(s: AccountingScope): string {
    return s.gym ? '/scopes/gym' : `/scopes/${s.id}`;
  }

  // ===== Modes de paiement ajoutés (communs à toutes les comptabilités) =====

  addMode(): void {
    const name = this.newModeName.trim();
    if (!name || !this.canEdit || this.saving) {
      return;
    }
    this.write(this.api.accounting('POST', '/payment-modes', this.at, { name }), () => this.newModeName = '');
  }

  renameMode(m: AccountingPaymentModeInfo, input: HTMLInputElement): void {
    const name = input.value.trim();
    if (!name || name === m.name || !this.canEdit || !m.custom) {
      input.value = m.name;
      return;
    }
    this.write(this.api.accounting('PUT', `/payment-modes/${m.code.slice(1)}`, this.at, { name }), undefined, () => input.value = m.name);
  }

  deleteMode(m: AccountingPaymentModeInfo): void {
    if (!this.canEdit || !m.custom || m.entryCount > 0 || !window.confirm(`Supprimer le mode de paiement « ${m.name} » ?`)) {
      return;
    }
    this.write(this.api.accounting('DELETE', `/payment-modes/${m.code.slice(1)}`, this.at));
  }

  // ===== Comptabilités à part =====

  /** Fenêtre « Comptabilités » : ouverte par « Réglages ». */
  openBooks(): void {
    if (!this.canEdit || this.switching) {
      return;
    }
    this.booksOpen = true;
  }

  /**
   * Réunir une comptabilité à part avec la principale : la fenêtre montre d'abord ce qui va se passer (rattachement
   * que recevront ses écritures, compte de la principale pour chacun de ses comptes, solde de départ gardé avec le
   * rattachement sans rien afficher à part, ce qui l'empêche). Rien n'est fait avant la confirmation.
   */
  openMerge(b: AccountingBook): void {
    if (!this.canEdit || this.switching || this.mergeLoading) {
      return;
    }
    this.mergeLoading = true;
    const visit = this.visit;
    this.api.accountingMergePlan(b.id).subscribe({
      next: (plan) => {
        this.mergeLoading = false;
        if (visit !== this.visit) {
          return;
        }
        const kept = this.mergePlan?.bookId === plan.bookId ? this.mergeDraft : undefined;
        this.mergePlan = plan;
        // Fenêtre relue après un refus : les choix encore possibles sont gardés
        const scope = kept && plan.scopes.some((c) => c.key === kept.scope) ? kept.scope : plan.suggestedScope;
        const accounts: Record<number, number | null> = {};
        for (const a of plan.accounts) {
          const chosen = kept?.accounts[a.id];
          accounts[a.id] = chosen != null && a.targets.some((t) => t.id === chosen) ? chosen : a.suggested;
        }
        this.mergeDraft = { scope, accounts };
      },
      error: (e: HttpErrorResponse) => {
        this.mergeLoading = false;
        this.state.onReadError(e);
        if (e.status === 404) {
          // Comptabilité supprimée ou déjà réunie d'un autre poste
          this.mergePlan = undefined;
          this.load();
        }
      }
    });
  }

  closeMerge(): void {
    this.mergePlan = undefined;
  }

  /** Rattachement choisi pour la réunion, tel que la fenêtre le propose. */
  get mergeChoice(): AccountingMergePlan['scopes'][number] | undefined {
    return this.mergePlan?.scopes.find((c) => c.key === this.mergeDraft.scope);
  }

  /** Deux comptes de la comptabilité à réunir sont envoyés vers le même compte de la principale. */
  get mergeClash(): boolean {
    const targets = (this.mergePlan?.accounts ?? []).map((a) => this.mergeDraft.accounts[a.id]).filter((t) => t != null);
    return new Set(targets).size !== targets.length;
  }

  /** Rien n'empêche la réunion : rattachement possible, chaque compte a le sien dans la principale. */
  get mergeReady(): boolean {
    const plan = this.mergePlan;
    return !!plan && plan.blockers.length === 0 && !!this.mergeChoice && !this.mergeChoice.refusal
      && plan.accounts.every((a) => this.mergeDraft.accounts[a.id] != null) && !this.mergeClash;
  }

  setMergeAccount(accountId: number, target: number | string | null): void {
    this.mergeDraft.accounts[accountId] = target == null || target === '' ? null : Number(target);
  }

  /** Confirme la réunion : l'écran montre ensuite la principale, où sont passées les écritures. */
  confirmMerge(): void {
    const plan = this.mergePlan;
    if (!plan || !this.mergeReady || !this.canEdit || this.saving) {
      return;
    }
    const book = this.books.find((b) => b.id === plan.bookId);
    this.write(this.api.accounting('POST', `/books/${plan.bookId}/merge`, undefined, { scope: this.mergeDraft.scope, accounts: this.mergeDraft.accounts }),
      () => {
        this.mergePlan = undefined;
        this.booksOpen = false;
        this.state.showToast(`Comptabilité « ${plan.name} » réunie avec la principale`);
      }, () => {
        // Refusée : ce qui l'empêche a pu changer depuis l'aperçu — il est relu
        if (book) {
          this.openMerge(book);
        }
      }, true);
  }

  /**
   * Nouvelle comptabilité à part : elle s'affiche aussitôt, vide (comptes de départ proposés). La fenêtre reste
   * ouverte : on y coche « Gym », ou on en ajoute une autre.
   */
  addBook(): void {
    const name = this.newBookName.trim();
    if (!name || !this.canEdit || this.saving) {
      return;
    }
    this.write(this.api.accounting('POST', '/books', undefined, { name }), () => {
      this.newBookName = '';
      this.state.showToast(`Comptabilité « ${name} » créée`);
    }, undefined, true);
  }

  renameBook(b: AccountingBook, input: HTMLInputElement): void {
    const name = input.value.trim();
    if (!name || name === b.name || !this.canEdit) {
      input.value = b.name;
      return;
    }
    this.write(this.api.accounting('PUT', `/books/${b.id}`, this.at, { name }), undefined, () => input.value = b.name);
  }

  /**
   * Case « Gym » : cette comptabilité est celle de la Gym (une seule peut l'être). Son bilan rappelle alors les
   * cotisations de l'onglet Gym, et la principale ne propose plus la « Section Gym ». La case revient à son état si le
   * serveur refuse.
   */
  setBookGym(b: AccountingBook, box: HTMLInputElement): void {
    const gym = box.checked;
    if (!this.canEdit) {
      box.checked = b.gym;
      return;
    }
    this.write(this.api.accounting('PUT', `/books/${b.id}`, this.at, { gym }),
      () => this.state.showToast(gym ? `« ${b.name} » est la comptabilité de la Gym` : `« ${b.name} » n'est plus la comptabilité de la Gym`),
      () => box.checked = b.gym);
  }

  /** Seule une comptabilité sans écriture se supprime ; ses comptes, ses natures et ses exercices partent avec elle. */
  deleteBook(b: AccountingBook): void {
    if (!this.canEdit || !b.deletable
        || !window.confirm(`Supprimer la comptabilité « ${b.name} » ?\n\nSes comptes, ses natures et ses exercices sont supprimés avec elle.`)) {
      return;
    }
    // Supprimée alors qu'elle est affichée : le serveur rend la principale, qui prend sa place à l'écran
    const shown = this.overview?.bookId === b.id;
    this.write(this.api.accounting('DELETE', `/books/${b.id}`, this.at), () => this.state.showToast(`Comptabilité « ${b.name} » supprimée`),
      undefined, shown);
  }

  private readonly accountOrders: OrderWrites = new Map();
  private readonly categoryOrders: OrderWrites = new Map();
  private readonly scopeOrders: OrderWrites = new Map();

  /**
   * Suite des enregistrements d'ordre de la comptabilité affichée. Un enregistrement d'ordre à la fois par liste ;
   * flèche tenue enfoncée : seul le dernier ordre demandé part ensuite.
   */
  private orderWrite(orders: OrderWrites, path: string): LatestWrite<Order, Answer<AccountingOverview>> {
    let writes = orders.get(this.bookId);
    if (!writes) {
      writes = new LatestWrite<Order, Answer<AccountingOverview>>(
        (order) => this.inOrder(this.api.accounting('PUT', path, order.at, { ids: order.ids })),
        (answer) => this.orderSaved(answer),
        (e) => {
          this.state.onWriteError(e as HttpErrorResponse);
          this.afterFailure(e as HttpErrorResponse);
        }
      );
      orders.set(this.bookId, writes);
    }
    return writes;
  }

  // ===== Détails =====

  /**
   * Enregistre ; la réponse est l'écran à jour. Refus : le message du serveur est affiché et l'écran relu.
   *
   * @param refused ce qui remet le champ ou la case à son état enregistré ; s'il rend vrai, il a dit lui-même le refus
   * @param moves l'enregistrement change ce qui est affiché : exercice ouvert ou supprimé, comptabilité ajoutée, ou
   *              supprimée alors qu'elle était affichée
   */
  private write(request: Observable<AccountingOverview>, done?: (o: AccountingOverview) => void,
                refused?: (e: HttpErrorResponse) => unknown, moves = false): void {
    // Ce que l'écran visait quand l'enregistrement a été demandé : si une autre comptabilité ou un autre exercice a été
    // choisi depuis (fenêtre fermée avant la réponse), c'est ce dernier choix qui reste affiché
    const asked = this.at;
    this.inOrder(request).subscribe({
      next: (answer) => {
        if (!answer.current) {
          this.outdated();
          return;
        }
        this.written(answer.value, moves && asked.bookId === this.bookId && asked.exerciseId === this.exerciseId);
        done?.(answer.value);
      },
      error: (e: HttpErrorResponse) => {
        if (refused?.(e) !== true) {
          this.state.onWriteError(e);
        }
        this.afterFailure(e);
      }
    });
  }

  /**
   * Réponse d'un enregistrement d'une visite passée de l'écran : rien n'en est affiché. L'écran, s'il est de nouveau
   * là, est relu — sauf fenêtre ouverte : une saisie y est peut-être en cours.
   */
  private outdated(): void {
    if (!this.windowOpen) {
      this.load();
    }
  }

  /** Ordre des comptes ou des natures enregistré. */
  private orderSaved(answer: Answer<AccountingOverview>): void {
    if (answer.current) {
      this.written(answer.value);
    } else {
      this.outdated();
    }
  }

  /**
   * Échec d'une demande de fichier (justificatif, classeur) : la réponse attendue étant un fichier, le message du
   * serveur arrive lui aussi sous cette forme ; il est lu avant d'être dit. À défaut de message : `fallback`.
   */
  private tellFileError(e: HttpErrorResponse, fallback: string): void {
    const tell = (message: string): void => this.state.showToast(message || fallback, AppStateService.ERROR_TOAST_MS);
    if (e.status === 401) {
      // Session expirée : la reconnexion s'en charge
      return;
    }
    if (e.status === 0) {
      tell('Pas de connexion internet');
    } else if (e.error instanceof Blob) {
      e.error.text().then((text) => {
        let body: unknown;
        try {
          body = JSON.parse(text);
        } catch {
          body = undefined;
        }
        tell(this.state.serverMessage(new HttpErrorResponse({ error: body, status: e.status })));
      }, () => tell(''));
    } else {
      tell(this.state.serverMessage(e));
    }
  }

  /**
   * Après un enregistrement refusé, l'écran est relu. Hors connexion, rien n'a été enregistré et relire échouerait
   * aussi : l'écran reste tel quel — sauf si un autre exercice était demandé, ce que la lecture en échec dénoue.
   */
  private afterFailure(e: HttpErrorResponse): void {
    if (e.status !== 0 || this.leaving) {
      this.load();
    }
  }

  /**
   * Réponse d'un enregistrement : l'écran à jour. Si une autre comptabilité ou un autre exercice a été choisi pendant
   * qu'il s'enregistrait, sa réponse porte l'écran d'avant : elle n'est pas affichée, et ce qui a été choisi est relu
   * (l'enregistrement peut s'y voir : chèque en attente pointé).
   */
  private written(o: AccountingOverview, moves = false): void {
    const elsewhere = (o.bookId ?? undefined) !== this.bookId || (this.exerciseId != null && o.exercise?.id !== this.exerciseId);
    if (!moves && elsewhere) {
      this.missed = true;
      this.load();
    } else {
      this.apply(o);
    }
  }

  /**
   * Les écritures partent une à une, dans l'ordre où elles ont été demandées (cases « Pointé » cochées à la suite,
   * champ quitté pour le suivant, justificatifs) : chaque réponse étant l'écran entier, elles s'appliquent dans cet
   * ordre et la dernière fait foi. Une lecture partie avant une écriture ne s'applique plus.
   *
   * Qui s'abonne reçoit toujours une réponse ou une erreur (LatestWrite attend l'une ou l'autre pour envoyer la
   * suite) : celle d'un enregistrement demandé lors d'une visite passée de l'écran est marquée comme telle. Un
   * enregistrement encore en attente quand le compte ou la vue changent ne part pas : il ne doit pas être fait sous
   * une autre identité.
   */
  private inOrder<T>(request: Observable<T>): Observable<Answer<T>> {
    const visit = this.visit;
    const asked = this.profile();
    return new Observable<Answer<T>>((subscriber) => {
      const start = (): void => {
        if (asked !== this.profile()) {
          this.state.showToast('Compte changé : une modification en attente n\'a pas été enregistrée', AppStateService.ERROR_TOAST_MS);
          subscriber.next({ current: false });
          subscriber.complete();
          this.release();
          return;
        }
        this.reads++;
        this.loading = false;
        request.subscribe({
          next: (value) => subscriber.next(visit === this.visit ? { current: true, value } : { current: false }),
          error: (e: unknown) => {
            subscriber.error(e);
            this.release();
          },
          complete: () => {
            subscriber.complete();
            this.release();
          }
        });
      };
      if (this.writing) {
        this.waitingWrites.push(start);
      } else {
        this.writing = true;
        start();
      }
    });
  }

  private release(): void {
    const next = this.waitingWrites.shift();
    if (next) {
      next();
    } else {
      this.writing = false;
    }
  }

  private apply(o: AccountingOverview): void {
    if (!this.active) {
      // Écran quitté entre-temps : rien de la comptabilité n'est gardé
      return;
    }
    this.leaving = undefined;
    const shown = this.overview;
    const book = o.bookId ?? undefined;
    const sameBook = !!shown && (shown.bookId ?? undefined) === book;
    // Ordre en cours d'enregistrement dans cette comptabilité : la liste affichée est en avance sur cette réponse — si
    // c'est bien la sienne : les comptes d'une comptabilité ne s'affichent jamais dans une autre
    if (shown && sameBook && this.accountOrders.get(book)?.pending) {
      o.accounts = shown.accounts.map((old) => o.accounts.find((a) => a.id === old.id) ?? old);
    }
    if (shown && sameBook && this.categoryOrders.get(book)?.pending) {
      o.categories = shown.categories.map((old) => o.categories.find((c) => c.id === old.id) ?? old);
    }
    if (shown && sameBook && this.scopeOrders.get(book)?.pending) {
      o.scopes = shown.scopes.map((old) => o.scopes.find((c) => c.id === old.id) ?? old);
    }
    if (shown && !sameBook) {
      // Autre comptabilité que celle d'avant (ajoutée, supprimée, disparue) : ses filtres et ses chèques cochés ne valent pas ici
      this.chequeSelection.clear();
      this.resetFilters();
    }
    this.overview = o;
    this.missed = false;
    this.bookId = o.bookId ?? undefined;
    this.exerciseId = o.exercise?.id;
    this.loading = false;
    this.failed = false;
    this.failure = '';
    this.rebuild();
    if (!o.exercise || (this.view === 'gym' && !this.gymTab)) {
      // Pas d'exercice (ses rubriques ne sont pas montrées), ou rubrique de la Gym absente d'ici : le Journal
      this.view = 'journal';
    }
    this.dropGoneChoices();
    // Rattachement ou mode de paiement supprimé d'un autre poste pendant qu'une écriture le montre choisi : la saisie
    // est gardée, ce choix seul est retiré
    if (this.entryOpen && this.scopeGone(this.draft.scope)) {
      this.draft.scope = 'general';
    }
    if (this.entryOpen && this.draft.paymentMode && !this.modesByCode.has(this.draft.paymentMode)) {
      this.draft.paymentMode = '';
    }
    // Copie demandée depuis un exercice clos : l'exercice en cours est affiché, elle s'y ouvre
    const copy = this.pendingCopy;
    this.pendingCopy = undefined;
    if (copy && o.exercise?.id === copy.exerciseId && this.canWrite && !this.entryOpen) {
      this.openCopy(copy.kind, copy.preset, copy.told);
    }
  }

  /**
   * Un choix de filtre qui n'est plus proposé — rattachement, compte ou nature supprimé d'un autre poste, « Section
   * Gym » qui n'existe plus ici — est retiré ; le reste du choix est gardé.
   */
  private dropGoneChoices(): void {
    const accounts = offered(this.accountFilters, this.accountOptions);
    const categories = offered(this.categoryFilters, this.categoryOptions);
    const scopes = offered(this.scopeFilters, this.scopeOptions);
    if (accounts.length !== this.accountFilters.length || categories.length !== this.categoryFilters.length
        || scopes.length !== this.scopeFilters.length) {
      this.accountFilters = accounts;
      this.categoryFilters = categories;
      this.scopeFilters = scopes;
      this.filtersChanged();
    }
  }

  /** Cette clé désigne un rattachement ajouté qui n'est plus dans la comptabilité affichée. */
  private scopeGone(key: string): boolean {
    return key.startsWith('scope:') && !this.scopesById.has(Number(key.slice(6)));
  }

  /**
   * Comptes ordinaires et comptes « comptés dans » un autre, dans l'ordre affiché, avec ce que la fenêtre « Comptes »
   * en dit. Refait à chaque écran reçu, et dès que l'ordre des comptes change (il s'affiche avant la réponse du serveur).
   */
  private splitAccounts(): void {
    const accounts = this.overview?.accounts ?? [];
    this.realAccounts = accounts.filter((a) => a.countedInId == null);
    this.countedAccounts = accounts.filter((a) => a.countedInId != null);
    const received = new Map<number, AccountingAccount[]>();
    for (const a of this.countedAccounts) {
      received.set(a.countedInId as number, [...(received.get(a.countedInId as number) ?? []), a]);
    }
    this.receivers = new Map(accounts.map((a) => [a.id, a.kind === 'CHEQUES' || received.has(a.id) ? []
      : accounts.filter((p) => p.id !== a.id && p.kind !== 'CHEQUES' && p.countedInId == null)]));
    this.accountNotes = new Map(accounts.map((a) => [a.id, a.countedInId != null
      ? `Compté dans ${this.accountsById.get(a.countedInId)?.name ?? ''} — hors total`
      : received.has(a.id) ? `Avec ${(received.get(a.id) ?? []).map((c) => c.name).join(', ')}` : '']));
    // Un clic sur le solde d'un compte qui en reçoit d'autres montre ses écritures et les leurs : son solde les compte
    this.accountSets = new Map([...received.keys()].map((id) =>
      [id, accounts.filter((a) => a.id === id || a.countedInId === id).map((a) => a.id)]));
    this.accountTips = new Map([...received.entries()].map(([id, counted]) =>
      [id, `Afficher les écritures de ce compte et de ${counted.map((c) => c.name).join(', ')}`]));
  }

  /** Recalcule les listes gardées à partir de l'écran reçu. */
  private rebuild(): void {
    const o = this.overview;
    this.accountsById = new Map((o?.accounts ?? []).map((a) => [a.id, a]));
    this.categoriesById = new Map((o?.categories ?? []).map((c) => [c.id, c]));
    this.eventsById = new Map((o?.events ?? []).map((e) => [e.id, e]));
    this.scopesById = new Map((o?.scopes ?? []).map((s) => [s.id as number, s]));
    this.modesByCode = new Map((o?.paymentModes ?? []).map((m) => [m.code, m]));
    this.accountIds = (o?.accounts ?? []).map((a) => String(a.id));
    this.categoryIds = (o?.categories ?? []).map((c) => String(c.id));
    this.scopeIds = (o?.scopes ?? []).map((s) => String(s.id));
    this.rows = (o?.entries ?? []).map((e) => this.row(e));
    this.chequeRows = (o?.chequesToDeposit ?? []).map((e) => this.row(e));
    this.issuedRows = (o?.chequesIssued ?? []).map((e) => this.row(e));
    this.depositRows = this.rows.filter((r) => r.entry.chequeCount > 0);
    this.depositAccounts = (o?.accounts ?? []).filter((a) => a.kind !== 'CHEQUES');
    this.gymRows = this.rows.filter((r) => r.entry.gym);
    this.showGym = !!o && (o.gymSection || this.gymRows.length > 0);
    this.buildForecast(o?.gymForecast ?? null);
    this.gymTab = this.showGym || !!o?.gymForecast;
    this.gymTabLabel = this.showGym ? 'Gym' : 'Prévision';
    // Comptes « comptés dans » un autre : hors du total (ce qui s'y passe est déjà dans les chiffres du compte qui les
    // reçoit, et leur solde de départ n'est l'argent d'aucun compte)
    this.splitAccounts();
    const sum = (pick: (a: AccountingAccount) => number): number => round(this.realAccounts.reduce((total, a) => total + pick(a), 0));
    this.totals = { opening: sum((a) => a.opening), income: sum((a) => a.income), expense: sum((a) => a.expense),
      transfers: sum((a) => a.transfers), balance: sum((a) => a.balance) };
    const pending = new Set(this.chequeRows.map((r) => r.entry.id));
    [...this.chequeSelection].filter((id) => !pending.has(id)).forEach((id) => this.chequeSelection.delete(id));

    const groups = new Map<string, AccountingEventRef[]>();
    for (const event of o?.events ?? []) {
      groups.set(event.season, [...(groups.get(event.season) ?? []), event]);
    }
    this.eventGroups = [...groups.entries()].map(([season, events]) => ({ season, events }));
    this.accountOptions = (o?.accounts ?? []).map((a) => ({ value: a.id, label: a.name }));
    this.categoryOptions = o ? [...o.categories.map((c) => ({ value: c.id, label: c.name })), { value: -1, label: 'Sans nature' }] : [];
    this.scopeOptions = o ? [
      { value: 'general', label: 'Fonctionnement général' },
      ...(this.showGym ? [{ value: 'gym', label: GYM_SCOPE }] : []),
      ...o.scopes.map((x) => ({ value: `scope:${x.id}`, label: x.name })),
      ...this.eventGroups.flatMap((g) => g.events.map((e) => ({ value: `event:${e.id}`, label: e.name, group: `Événements ${g.season}` })))
    ] : [];

    const s = o?.summary;
    const totals = (key: string, label: string, sub: string, t: AccountingTotals, share?: AccountingScope | null): TotalsRow =>
      ({ key, label, sub, income: t.income, expense: t.expense, result: round(t.income - t.expense),
        opening: share?.tracked ? share.opening : null, balance: share?.tracked ? share.balance : null });
    // Soldes suivis, dans l'ordre des rattachements : la « Section Gym », puis les rattachements ajoutés
    const tracked = [...(this.showGym && o?.gymScope?.tracked ? [o.gymScope] : []), ...(o?.scopes ?? []).filter((x) => x.tracked)];
    this.shares = tracked.map((x) => ({ key: x.gym ? 'gym' : `scope:${x.id}`, label: x.gym ? GYM_SCOPE : x.name, balance: x.balance ?? 0 }));
    const waiting = (o?.entries ?? []).filter((e) => e.pending != null);
    this.pendingMemo = pendingText(waiting.length, waiting.reduce((sum, e) => sum + e.amount, 0));
    this.scopeRows = !s || !o ? [] : [
      totals('general', 'Fonctionnement général', '', s.general),
      ...(this.showGym ? [totals('gym', GYM_SCOPE, '', s.gym, o.gymScope)] : []),
      ...o.scopes.map((x) => totals(`scope:${x.id}`, x.name, '', x, x)),
      ...s.byEvent.map((t) => {
        const event = this.eventsById.get(t.eventId);
        return totals(`event:${t.eventId}`, event?.name ?? 'Événement', event ? this.eventSub(event) : '', t);
      }).sort((a, b) => a.label.localeCompare(b.label, 'fr'))
    ];
    this.scopeRowsTracked = this.scopeRows.some((r) => r.balance != null);
    const order = new Map((o?.categories ?? []).map((c, i) => [c.id, i]));
    this.categoryRows = !s ? [] : [...s.byCategory]
      .sort((a, b) => (a.categoryId == null ? 1e9 : order.get(a.categoryId) ?? 1e8) - (b.categoryId == null ? 1e9 : order.get(b.categoryId) ?? 1e8))
      .map((t) => totals(String(t.categoryId ?? 'none'),
        t.categoryId == null ? 'Sans nature' : this.categoriesById.get(t.categoryId)?.name ?? 'Nature', '', t));
    this.dirty = true;
    if (this.selecting && this.rows.length === 0) {
      // Plus aucune écriture (ni exercice) : rien à cocher
      this.endSelecting();
    } else if (this.picked.size > 0) {
      // Écriture cochée qui n'existe plus, ou n'est plus affichée (modifiée d'un autre poste) : elle n'est plus cochée
      const shown = new Set(this.visibleRows.map((r) => r.entry.id));
      [...this.picked].filter((id) => !shown.has(id)).forEach((id) => this.picked.delete(id));
    }
  }

  private row(e: AccountingEntry): EntryRow {
    const account = this.accountName(e.accountId);
    const category = e.categoryId == null ? '' : this.categoriesById.get(e.categoryId)?.name ?? '';
    const scope = e.gym ? GYM_SCOPE : e.scopeId != null ? this.scopesById.get(e.scopeId)?.name ?? 'Rattachement'
      : e.eventId == null ? '' : this.eventsById.get(e.eventId)?.name ?? 'Événement';
    const sub = [e.party, scope, category, e.kind === 'TRANSFER' ? `${account} → ${this.accountName(e.toAccountId)}` : account,
      this.modeLabel(e.paymentMode), e.reference ? `n° ${e.reference}` : ''].filter(Boolean).join(' · ');
    const state = e.pending ? PENDING_LABELS[e.pending] ?? '' : '';
    return { entry: e, day: this.day(e.date), sub, amount: this.signed(e), state,
      text: normalizeForSearch([e.label, sub, state, this.day(e.date), String(e.amount), MONEY.format(e.amount)].join(' ')) };
  }

  private eventSub(event: AccountingEventRef): string {
    return event.date ? this.day(event.date) : event.season;
  }

  private recompute(): void {
    if (!this.dirty) {
      return;
    }
    this.dirty = false;
    const words = normalizeForSearch(this.search).split(/\s+/).filter(Boolean);
    const categories = this.categoryFilters;
    const scopes = this.scopeFilters;
    const states = this.stateFilters;
    // Dans un filtre, les choix s'ajoutent ; un mouvement n'a ni nature (il n'est pas « sans nature ») ni rattachement
    this.cachedVisible = this.rows.filter((r) => {
      const e = r.entry;
      return this.accountMatches(e)
        && (categories.length === 0 || (e.categoryId == null ? e.kind !== 'TRANSFER' && categories.includes(-1) : categories.includes(e.categoryId)))
        && (scopes.length === 0 || (e.kind !== 'TRANSFER' && scopes.includes(this.scopeOf(e))))
        && (states.length === 0 || states.includes(e.pending != null ? 'pending' : 'final'))
        && words.every((w) => r.text.includes(w));
    });
    // Une dépense en attente ou en cours n'est comptée nulle part : ni dans ces totaux
    const waiting = this.cachedVisible.filter((r) => r.entry.pending != null);
    this.cachedTotals = {
      income: round(this.cachedVisible.reduce((sum, r) => sum + (r.entry.kind === 'INCOME' ? r.entry.amount : 0), 0)),
      expense: round(this.cachedVisible.reduce((sum, r) => sum + (r.entry.kind === 'EXPENSE' && r.entry.pending == null ? r.entry.amount : 0), 0))
    };
    this.cachedPendingNote = pendingText(waiting.length, waiting.reduce((sum, r) => sum + r.entry.amount, 0));
  }

  /**
   * L'écriture passe le filtre des comptes : son compte, ou le compte d'arrivée d'un mouvement, est parmi ceux choisis
   * (aucun choisi : tous). Seule fonction à en décider.
   */
  private accountMatches(e: AccountingEntry): boolean {
    const chosen = this.accountFilters;
    return chosen.length === 0 || chosen.includes(e.accountId) || (e.toAccountId != null && chosen.includes(e.toAccountId));
  }

  /** Clé du rattachement d'une écriture : « gym », « scope:<id> », « event:<id> », sinon « general ». */
  private scopeOf(e: AccountingEntry): string {
    return e.gym ? 'gym' : e.scopeId != null ? `scope:${e.scopeId}` : e.eventId != null ? `event:${e.eventId}` : 'general';
  }

  private payload(): AccountingEntryPayload {
    const d = this.draft;
    const transfer = d.kind === 'TRANSFER';
    return {
      kind: d.kind, date: d.date, accountId: d.accountId!, toAccountId: transfer ? d.toAccountId : null,
      categoryId: transfer ? null : d.categoryId, eventId: !transfer && d.scope.startsWith('event:') ? Number(d.scope.slice(6)) : null,
      gym: !transfer && d.scope === 'gym', paymentMode: d.paymentMode || null, amount: round(d.amount ?? 0),
      label: d.label.trim(), party: d.party.trim() || null, reference: d.reference.trim() || null,
      // En attente ou en cours : seulement une dépense, qui n'est alors jamais pointée
      reconciled: d.reconciled && !(d.kind === 'EXPENSE' && d.pending),
      scopeId: !transfer && d.scope.startsWith('scope:') ? Number(d.scope.slice(6)) : null,
      pending: d.kind === 'EXPENSE' && d.pending ? d.pending : null
    };
  }

  private emptyDraft(kind: AccountingEntryKind): EntryDraft {
    return { kind, date: todayIso(), amount: null, label: '', party: '', reference: '', paymentMode: '', accountId: null,
      toAccountId: null, categoryId: null, scope: 'general', reconciled: false, pending: '' };
  }

  /** Compte proposé d'après le mode de paiement : chèque reçu → chèques à déposer, espèces → caisse, sinon la banque. */
  private suggestedAccount(): number | null {
    const d = this.draft;
    const kind: AccountingAccountKind = d.paymentMode === 'ESPECES' ? 'CASH'
      : d.paymentMode === 'CHEQUE' && d.kind === 'INCOME' ? 'CHEQUES' : 'BANK';
    return this.firstOf(kind) ?? this.firstOf('BANK') ?? this.accounts[0]?.id ?? null;
  }

  private firstOf(kind: AccountingAccountKind): number | null {
    return this.accounts.find((a) => a.kind === kind)?.id ?? null;
  }

  private closeWindows(): void {
    this.entryOpen = false;
    this.editing = undefined;
    this.copying = false;
    this.pendingReceipts = [];
    this.amountText = '';
    this.amountError = '';
    this.adding = '';
    this.addingName = '';
    this.accountsOpen = false;
    this.newAccount = { name: '', kind: 'BANK', opening: '' };
    this.categoriesOpen = false;
    this.scopesOpen = false;
    this.newScopeName = '';
    this.modesOpen = false;
    this.newModeName = '';
    this.booksOpen = false;
    this.newBookName = '';
    this.mergePlan = undefined;
    this.mergeLoading = false;
    this.depositOpen = false;
    this.exerciseDialog = undefined;
    this.openingAttachment = undefined;
    this.sending = undefined;
    this.createdMessage = undefined;
    this.leaving = undefined;
    this.entryWindow++;
    this.closeViewer();
    this.chequeSelection.clear();
    this.endSelecting();
  }
}

/** Valeurs choisies dans un filtre qui figurent encore parmi les choix proposés. */
function offered<T extends string | number>(values: T[], options: MultiChoiceOption[]): T[] {
  return values.filter((v) => options.some((o) => o.value === v));
}

function emptyBulk(): BulkDraft {
  return { scope: KEEP, category: KEEP, mode: KEEP, account: KEEP, pending: KEEP, reconciled: KEEP };
}

/** « 2 dépenses en attente ou en cours, 350,00 €, non comptées » ; vide s'il n'y en a aucune. */
function pendingText(count: number, amount: number): string {
  return count === 0 ? '' : count === 1 ? `1 dépense en attente ou en cours, ${MONEY.format(round(amount))}, non comptée`
    : `${count} dépenses en attente ou en cours, ${MONEY.format(round(amount))}, non comptées`;
}

/** Montant ramené à deux décimales (les sommes de nombres à virgule en traînent davantage) ; jamais « −0 ». */
function round(value: number): number {
  const rounded = Math.round(value * 100) / 100;
  return rounded === 0 ? 0 : rounded;
}

/** Message placé à la suite d'un intitulé : sa première lettre en minuscule. */
function lowerFirst(text: string): string {
  return text.charAt(0).toLowerCase() + text.slice(1);
}
