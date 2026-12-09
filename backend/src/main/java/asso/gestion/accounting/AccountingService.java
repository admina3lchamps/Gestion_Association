package asso.gestion.accounting;

import asso.gestion.crypto.PasswordCipher;
import asso.gestion.history.ChangeLogService;
import asso.gestion.model.Season;
import asso.gestion.security.CurrentUserService;
import asso.gestion.service.SeasonService;
import asso.gestion.settings.SettingsService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.ArgumentPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Comptabilité du bureau : comptes, natures, exercices, écritures, remises de chèques et lecture d'ensemble d'un
 * exercice (voir {@code package-info.java}). Toutes les écritures passent par {@code changeLog.record}, sous un libellé
 * qui ne porte ni montant ni texte saisi d'une écriture ; les colonnes {@code *_enc} sont chiffrées. Ce qui dépend de
 * l'état (exercice ouvert, compte existant, chèque déjà remis) est vérifié DANS {@code record}, sous son verrou.
 */
@Service
public class AccountingService {

    public static final List<String> ACCOUNT_KINDS = List.of("BANK", "SAVINGS", "SHARES", "CASH", "CHEQUES");
    public static final List<String> ENTRY_KINDS = List.of("INCOME", "EXPENSE", "TRANSFER");
    /** Modes de paiement d'origine (codes, puis noms dans le même ordre) ; « Autre » se range après les modes ajoutés */
    public static final List<String> PAYMENT_MODES = List.of("CHEQUE", "ESPECES", "VIREMENT", "CARTE", "PRELEVEMENT", "AUTRE");
    public static final List<String> PAYMENT_MODE_NAMES = List.of("Chèque", "Espèces", "Virement", "Carte", "Prélèvement", "Autre");
    /** Code d'un mode de paiement ajouté par le trésorier : « M » suivi de son identifiant (la colonne a 12 caractères) */
    private static final Pattern ADDED_MODE = Pattern.compile("M[1-9][0-9]{0,9}");
    /** États d'une dépense pas encore définitive (« en attente », « en cours ») : elle n'est alors comptée nulle part */
    public static final List<String> PENDING_STATES = List.of("ATTENTE", "EN_COURS");
    private static final String PENDING_POINTED = "Une dépense en attente ou en cours ne se pointe pas";
    private static final String FUTURE_DATE = "La date ne peut pas être dans le futur, sauf pour une dépense en attente ou en cours";
    /** Une dépense en attente ou en cours se date dans le futur jusqu'à ce nombre d'années : au-delà, c'est une année mal tapée */
    static final int MAX_PENDING_YEARS = 5;
    static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999.99");
    static final int MAX_NAME = 80;
    static final int MAX_EXERCISE_LABEL = 40;
    static final int MAX_LABEL = 200;
    static final int MAX_PARTY = 120;
    static final int MAX_REFERENCE = 60;
    static final int MAX_ACCOUNTS = 30;
    static final int MAX_CATEGORIES = 100;
    private static final String NO_GYM_SECTION = "La « Section Gym » n'existe que dans la comptabilité principale, tant qu'aucune "
            + "comptabilité n'est celle de la Gym : rattachez l'écriture au fonctionnement général ou à un événement";
    /** Caractères qu'un nom de dossier SharePoint n'admet pas : séparateurs remplacés, les autres retirés. */
    private static final Pattern FOLDER_SEPARATORS = Pattern.compile("[/\\\\]");
    private static final Pattern FOLDER_FORBIDDEN = Pattern.compile("[\"*:<>?|#%~$\\p{Cntrl}]");
    /** Comptabilités à part, au plus (en plus de la principale). */
    static final int MAX_BOOKS = 20;
    /** Nom de la comptabilité principale : celle qui existe sans ligne dans {@code accounting_books}. */
    public static final String MAIN_BOOK = "Principale";
    /** Écritures datées après la clôture du dernier exercice : elles attendent l'ouverture du suivant */
    static final String WAITING_PERIOD = "en attente d'exercice";
    /** Types de compte, tels que l'écran les nomme */
    static final Map<String, String> ACCOUNT_KIND_NAMES = Map.of("BANK", "Compte bancaire", "SAVINGS", "Épargne", "SHARES", "Parts sociales",
            "CASH", "Caisse (espèces)", "CHEQUES", "Chèques à déposer");
    /** Rattachements d'origine : leurs noms ne se donnent pas à un rattachement ajouté */
    public static final String GYM_SCOPE = "Section Gym";
    public static final String GENERAL_SCOPE = "Fonctionnement général";
    /** Lignes d'une comptabilité (comptes, natures, exercices) : la principale n'a pas de valeur, et vaut 0 ici. */
    private static final String IN_BOOK = "COALESCE(book_id, 0) = ?";
    /** Écritures d'une comptabilité : celles de ses comptes. */
    private static final String ENTRIES_IN_BOOK = "account_id IN (SELECT id FROM accounting_accounts WHERE " + IN_BOOK + ")";
    /** Chèques d'une même remise, au plus. */
    static final int MAX_DEPOSIT = 200;
    /**
     * Écritures modifiées ou supprimées d'un geste, au plus. C'est aussi le nombre de lignes que son auteur peut encore
     * annuler d'un coup par « Annuler » (au-delà — suppression d'écritures qui portent des justificatifs, remise et ses
     * chèques — l'annulation revient aux administrateurs, par l'Historique).
     */
    static final int MAX_BULK = 200;
    /** Rattachement désigné par sa clé, comme à l'écran : « scope:12 » (rattachement ajouté), « event:34 » (événement) */
    private static final Pattern SCOPE_KEY = Pattern.compile("(scope|event):([1-9][0-9]{0,17})");
    private static final int MAX_ORDERED = 500;
    private static final String CHEQUES = "CHEQUES";
    private static final String NO_CHEQUES_COUNTED = "Le compte des chèques à déposer ne peut ni être compté dans un autre compte, ni en recevoir un";
    private static final String INCOME = "INCOME";
    private static final String EXPENSE = "EXPENSE";
    private static final String TRANSFER = "TRANSFER";
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    /** Comptes de départ (nom, type), créés si la comptabilité est vide. */
    private static final List<String[]> DEFAULT_ACCOUNTS = List.of(new String[]{"Compte courant", "BANK"},
            new String[]{"Livret A", "SAVINGS"}, new String[]{"Parts sociales", "SHARES"}, new String[]{"Caisse", "CASH"},
            new String[]{"Chèques à déposer", CHEQUES});
    private static final List<String> DEFAULT_CATEGORIES = List.of("Cotisations", "Subventions", "Dons",
            "Ventes et recettes d'activité", "Achats", "Locations", "Assurance", "Frais bancaires", "Salaires et charges",
            "Intérêts", "Divers");

    /**
     * @param endDate  premier jour qui n'appartient plus à l'exercice (date de l'assemblée générale) ; absente : exercice
     *                 en cours, sans fin
     * @param closedAt date et auteur de la clôture, absents tant que l'exercice est ouvert
     */
    public record ExerciseDto(Long id, String label, LocalDate startDate, LocalDate endDate, boolean closed,
                              LocalDateTime closedAt, String closedBy) {}

    /**
     * @param openingBalance solde de départ du compte (au début du premier exercice)
     * @param entryCount     écritures qui le citent, tous exercices confondus (un compte utilisé ne se supprime pas)
     * @param opening        solde au début de l'exercice affiché ; {@code balance} : à sa fin (ou à ce jour)
     * @param transfers      mouvements reçus moins mouvements émis pendant l'exercice
     * @param countedInId    compte de la même comptabilité dans lequel celui-ci est « compté » (compte virtuel : une part
     *                       d'un vrai compte) ; absent : un compte ordinaire. Les chiffres d'un compte virtuel sont les
     *                       siens, solde de départ compris, et restent hors du total des comptes ; ceux du compte qui le
     *                       reçoit comptent en plus tout ce qui s'est passé sur lui — recettes, dépenses, mouvements —,
     *                       sauf son solde de départ
     */
    public record AccountDto(Long id, String name, String kind, int displayOrder, BigDecimal openingBalance, int entryCount,
                             BigDecimal opening, BigDecimal income, BigDecimal expense, BigDecimal transfers, BigDecimal balance,
                             Long countedInId) {}

    public record CategoryDto(Long id, String name, int displayOrder, int entryCount) {}

    /**
     * Rattachement ajouté par le trésorier, ou « Section Gym » ({@code gym} ; {@code id} absent tant que ses réglages
     * n'ont pas de ligne).
     *
     * @param entryCount     écritures qui le portent, tous exercices confondus (un rattachement porté ne se supprime pas)
     * @param tracked        son solde est suivi : solde de départ + recettes − dépenses rattachées, une part de l'argent
     *                       des comptes, jamais ajoutée à leur total
     * @param openingBalance solde de départ du solde suivi (avant la première écriture)
     * @param opening        solde au début de l'exercice affiché ; {@code balance} : à sa fin (ou à ce jour) ; absents
     *                       quand le solde n'est pas suivi
     * @param income         recettes de l'exercice affiché ; {@code expense} : ses dépenses
     */
    public record ScopeDto(Long id, String name, int displayOrder, boolean gym, int entryCount, boolean tracked,
                           BigDecimal openingBalance, BigDecimal opening, BigDecimal income, BigDecimal expense, BigDecimal balance) {}

    public record AttachmentDto(Long id, String name, String contentType, long size) {}

    /**
     * @param depositId   chèque reçu : la remise (mouvement vers la banque) dont il fait partie
     * @param chequeCount remise de chèques : nombre de chèques qu'elle porte, tous exercices confondus (son montant et
     *                    ses comptes ne se modifient pas) ; 0 pour toute autre écriture
     * @param scopeId     rattachement ajouté ; sans lui, sans événement et sans {@code gym} : fonctionnement général
     * @param pending     dépense pas encore définitive, comptée nulle part : ATTENTE ou EN_COURS ; absent : définitive
     */
    public record EntryDto(Long id, LocalDate date, String kind, Long accountId, Long toAccountId, Long categoryId, Long eventId,
                           boolean gym, String paymentMode, BigDecimal amount, String label, String party, String reference,
                           boolean reconciled, Long depositId, List<AttachmentDto> attachments, LocalDateTime updatedAt,
                           String updatedBy, int chequeCount, Long scopeId, String pending) {}

    public record Totals(BigDecimal income, BigDecimal expense) {}

    /** @param categoryId nature, ou null : écritures sans nature */
    public record CategoryTotals(Long categoryId, BigDecimal income, BigDecimal expense) {}

    public record EventTotals(Long eventId, BigDecimal income, BigDecimal expense) {}

    /** Recettes et dépenses de l'exercice (les mouvements entre comptes n'y comptent pas) : total, fonctionnement général, Gym, par nature, par événement. */
    public record Summary(Totals total, Totals general, Totals gym, List<CategoryTotals> byCategory, List<EventTotals> byEvent) {}

    /**
     * Pour mémoire : cotisations notées payées pendant l'exercice dans les onglets Adhérents et Gym. Un montant absent
     * n'est pas rappelé dans cette comptabilité : celles des adhérents le sont dans la principale, celles de la Gym dans
     * la comptabilité de la Gym — à défaut, dans la principale.
     */
    public record Reminders(BigDecimal adherentFees, BigDecimal gymPayments) {}

    /** La prévision des salaires va du début de la saison courante au mois courant plus ce nombre de mois, au plus. */
    static final int FORECAST_MONTHS = 24;

    /**
     * Une activité et ses taux datés, séances et montants estimés. Un montant est absent si au moins une séance n'a
     * aucun taux applicable.
     */
    public record GymForecastActivity(long activityId, String name, List<ForecastRate> rates, List<ForecastMonth> months,
                                      int sessions, int unknownRateSessions, BigDecimal total) {}

    /** @param effectiveFrom date d'effet inclusive */
    public record ForecastRate(LocalDate effectiveFrom, BigDecimal sessionRate) {}

    /** @param month mois (« 2027-01 ») ; montant nul si une séance n'a pas de taux applicable */
    public record ForecastMonth(String month, int sessions, BigDecimal amount, int unknownRateSessions) {}

    /** Prévision totale : total nul si au moins une séance comptée n'a pas de taux applicable. */
    public record GymForecast(LocalDate seasonStart, List<GymForecastActivity> activities, int sessions,
                              int unknownRateSessions, BigDecimal total) {}

    /** Taux par activité Gym et date d'effet inclusive. */
    public record ForecastPayload(long activityId, LocalDate effectiveFrom, BigDecimal sessionRate) {}

    /**
     * Mode de paiement : un des six modes d'origine, ou un mode ajouté par le trésorier ({@code custom}, code « M » suivi
     * de son identifiant), commun à toutes les comptabilités.
     *
     * @param entryCount écritures qui le portent, toutes comptabilités confondues (un mode porté ne se supprime pas)
     */
    public record PaymentModeDto(String code, String name, boolean custom, int entryCount) {}

    /** Événement proposé dans la fenêtre d'une écriture, ou cité par une écriture affichée. */
    public record EventRef(Long id, String name, LocalDate date, String season) {}

    /**
     * Comptabilité à part (la principale n'y figure pas : elle existe toujours).
     *
     * @param gym       comptabilité de la Gym
     * @param deletable aucune écriture : elle peut être supprimée, avec ses comptes, ses natures et ses exercices
     */
    public record BookDto(Long id, String name, boolean gym, boolean deletable) {}

    /**
     * Tout l'écran d'une comptabilité pour un exercice (renvoyé aussi après chaque écriture).
     *
     * @param exercises exercices, du plus récent au plus ancien
     * @param exercise  exercice affiché ; null tant qu'aucun n'a été ouvert
     * @param editable  l'exercice affiché est ouvert
     * @param canOpen   un exercice peut être ouvert (aucun, ou le dernier est clos) ; il commencerait à {@code nextStart}
     *                  (null : date libre, premier exercice) sous le nom proposé {@code nextLabel}
     * @param waiting   écritures datées après le dernier exercice clos, en attente de l'ouverture du suivant
     * @param receipts  les justificatifs peuvent être déposés (SharePoint configuré)
     * @param chequesToDeposit chèques reçus pas encore remis, exercices précédents compris ; {@code chequesIssued} : émis, non pointés
     * @param bookId    comptabilité affichée ; null : la principale. {@code books} : les comptabilités à part
     * @param gymSection une écriture peut être rattachée ici à la « Section Gym » : dans la principale, tant qu'aucune
     *                  comptabilité n'est celle de la Gym
     * @param scopes    rattachements ajoutés de cette comptabilité, dans l'ordre choisi
     * @param gymScope  la « Section Gym » (recettes, dépenses, solde suivi) : dans la principale seulement, sinon null
     * @param paymentModes modes de paiement proposés : ceux d'origine, les modes ajoutés, « Autre » en dernier
     * @param gymForecast prévision des salaires du professeur de Gym, là où la Gym est tenue ; ailleurs null
     */
    public record Overview(List<ExerciseDto> exercises, ExerciseDto exercise, boolean editable, boolean canOpen,
                           LocalDate nextStart, String nextLabel, int waiting, boolean receipts, List<AccountDto> accounts,
                           List<CategoryDto> categories, List<EntryDto> entries, List<EntryDto> chequesToDeposit,
                           List<EntryDto> chequesIssued, Summary summary, Reminders reminders, List<EventRef> events,
                           Long bookId, List<BookDto> books, boolean gymSection, List<ScopeDto> scopes, ScopeDto gymScope,
                           List<PaymentModeDto> paymentModes, GymForecast gymForecast, boolean canWrite) {}

    /** @param countedInId compte dans lequel celui-ci est compté ; 0 : aucun ; absent : inchangé (ignoré à la création) */
    public record AccountPayload(String name, String kind, BigDecimal openingBalance, Long countedInId) {}

    public record NamePayload(String name) {}

    /** Comptabilité à part : champ absent, inchangé. */
    public record BookPayload(String name, Boolean gym) {}

    /** Glisser-déposer : identifiants dans l'ordre voulu. */
    public record OrderPayload(List<Long> ids) {}

    /** @param startDate début du premier exercice (ignorée pour les suivants : ils commencent à la clôture du précédent) */
    public record ExercisePayload(String label, LocalDate startDate) {}

    /** @param date date de l'assemblée générale : premier jour de l'exercice suivant */
    public record ClosePayload(LocalDate date) {}

    /**
     * @param categoryId nature ; {@code gym}, {@code eventId} et {@code scopeId} (rattachement ajouté) : un seul des
     *                   trois, ou aucun (fonctionnement général)
     * @param pending    dépense pas encore définitive : ATTENTE ou EN_COURS ; absent ou vide : définitive
     */
    public record EntryPayload(String kind, LocalDate date, Long accountId, Long toAccountId, Long categoryId, Long eventId,
                               Boolean gym, String paymentMode, BigDecimal amount, String label, String party, String reference,
                               Boolean reconciled, Long scopeId, String pending) {}

    public record ReconciledPayload(Boolean reconciled) {}

    /**
     * Ce qui classe une écriture, à changer pour plusieurs à la fois ; un champ absent ne change pas.
     *
     * @param ids         écritures choisies, de la comptabilité visée ({@value #MAX_BULK} au plus)
     * @param scope       rattachement : « general », « gym », « scope:&lt;id&gt; » (rattachement ajouté) ou « event:&lt;id&gt; »
     * @param categoryId  nature ; 0 : sans nature
     * @param paymentMode mode de paiement ; vide : aucun
     * @param accountId   compte
     * @param pending     état d'une dépense : ATTENTE ou EN_COURS ; vide : définitive
     * @param reconciled  pointage
     */
    public record BulkPayload(List<Long> ids, String scope, Long categoryId, String paymentMode, Long accountId, String pending,
                              Boolean reconciled) {}

    /** @param ids écritures à supprimer, de la comptabilité visée ({@value #MAX_BULK} au plus) */
    public record BulkDeletePayload(List<Long> ids) {}

    /** Remise à la banque des chèques cochés : un mouvement du total, du compte des chèques vers {@code toAccountId}. */
    public record DepositPayload(LocalDate date, Long toAccountId, List<Long> chequeIds, String reference) {}

    /** @param countedIn compte dans lequel celui-ci est compté, tel qu'enregistré (voir {@link #countedIn(List)}) */
    record Account(long id, String name, String kind, int order, BigDecimal opening, Long countedIn) {}

    record Category(long id, String name, int order) {}

    /** Rattachement en base : ajouté par le trésorier, ou ligne des réglages de la « Section Gym » ({@code gym}). */
    record Scope(long id, String name, int order, boolean gym, boolean tracked, BigDecimal opening) {}

    /**
     * Comptabilité où l'on travaille : la principale (identifiant 0, sans ligne en base) ou une comptabilité à part.
     * Chacune a ses comptes, ses natures et ses exercices ; une écriture appartient à celle de son compte.
     */
    record Book(long id, String name, boolean gym) {
        static final Book MAIN = new Book(0, MAIN_BOOK, false);

        /** Valeur de la colonne {@code book_id} : absente pour la principale. */
        Long column() {
            return id == 0 ? null : id;
        }

        /** Début des libellés de l'Historique : ceux de la principale ne la nomment pas. */
        String prefix() {
            return id == 0 ? "Comptabilité : " : "Comptabilité « " + name + " » : ";
        }
    }

    /** @param end premier jour hors de l'exercice ; null : sans fin */
    record Exercise(long id, String label, LocalDate start, LocalDate end, boolean closed, LocalDateTime updatedAt,
                            String updatedBy) {
        boolean holds(LocalDate date) {
            return !date.isBefore(start) && (end == null || date.isBefore(end));
        }

        Exercise endingAt(LocalDate nextStart) {
            return new Exercise(id, label, start, nextStart, closed, updatedAt, updatedBy);
        }

        ExerciseDto dto() {
            return new ExerciseDto(id, label, start, end, closed, closed ? updatedAt : null, closed ? updatedBy : null);
        }
    }

    /**
     * Écriture lue en base : montant déchiffré (les soldes de tous les exercices en ont besoin), textes encore chiffrés —
     * déchiffrés seulement pour les écritures affichées.
     */
    record Entry(long id, LocalDate date, String kind, long accountId, Long toAccountId, Long natureId, Long eventId,
                         boolean gym, String mode, BigDecimal amount, String labelEnc, String partyEnc, String referenceEnc,
                         boolean reconciled, Long depositId, LocalDateTime updatedAt, String updatedBy, Long scopeId, String pending) {}

    /** Écriture reçue, vérifiée et nettoyée ; {@code reconciled} absent : inchangé (faux à la création). */
    private record Clean(String kind, LocalDate date, long accountId, Long toAccountId, Long natureId, Long eventId, boolean gym,
                         String mode, BigDecimal amount, String label, String party, String reference, Boolean reconciled,
                         Long scopeId, String pending) {}

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final SettingsService settings;
    private final CurrentUserService currentUser;
    private final PasswordCipher cipher;
    private final ReceiptStore receipts;
    private final SeasonService seasons;

    public AccountingService(JdbcTemplate jdbc, ChangeLogService changeLog, SettingsService settings,
                             CurrentUserService currentUser, PasswordCipher cipher, ReceiptStore receipts, SeasonService seasons) {
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.settings = settings;
        this.currentUser = currentUser;
        this.cipher = cipher;
        this.receipts = receipts;
        this.seasons = seasons;
    }

    /**
     * Les administrateurs y entrent toujours, sur ordinateur comme sur smartphone (selon le profil affiché : en « Vue :
     * Bureau », ils voient ce que voit le bureau) ; le bureau, seulement une fois qu'un administrateur la lui a ouverte
     * en affichant son onglet dans « Menus et onglets » ({@code SettingsService.accountingEnabled} : fermée au départ,
     * et dès que l'onglet est masqué sur ordinateur et sur smartphone).
     */
    public boolean accessible() {
        return settings.accountingEnabled() || currentUser.current().admin();
    }

    /**
     * Les administrateurs modifient toujours la comptabilité ; le bureau la consulte seulement, sauf les comptes qu'un
     * administrateur a désignés (Administration › Bureau, colonne {@code app_users.accounting_editor}). En « Vue
     * comme », le profil affiché n'a que les droits de la personne vue : aucune écriture n'est de toute façon permise.
     */
    public boolean canWrite() {
        CurrentUserService.CurrentUser user = currentUser.current();
        if (user.admin()) {
            return true;
        }
        if (!user.bureau() || user.username() == null) {
            return false;
        }
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT COUNT(*) > 0 FROM app_users WHERE username = ? AND accounting_editor = TRUE",
                Boolean.class, user.username().toLowerCase(java.util.Locale.ROOT)));
    }

    public void requireWrite() {
        if (!canWrite()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "La comptabilité est en consultation seule pour votre compte");
        }
    }

    public void requireAccess() {
        if (!accessible()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "La comptabilité n'est pas ouverte au bureau");
        }
    }

    /**
     * Montants et textes ne s'enregistrent que chiffrés : sans clé de chiffrement sur ce serveur, la comptabilité ne
     * s'ouvre pas au bureau et ne se prépare pas (les mots de passe de l'onglet Administratif, eux, s'y enregistreraient
     * en clair).
     */
    public void requireKey() {
        cipher.requireKey();
    }

    /**
     * Comptes et natures de départ, seulement si la comptabilité est entièrement vide : à son ouverture au bureau, ou
     * à la demande de qui la trouve vide (un administrateur qui la prépare avant de l'ouvrir).
     */
    public void ensureDefaults(Long bookId) {
        Book book = book(bookId);
        changeLog.record(book.prefix() + "comptes et natures de départ", () -> {
            // Sans compte, elle n'a pas d'écriture non plus. Simple comptage : aucune valeur chiffrée n'est lue ici
            if (exists("SELECT COUNT(*) FROM accounting_accounts WHERE " + IN_BOOK, book.id())
                    || exists("SELECT COUNT(*) FROM accounting_categories WHERE " + IN_BOOK, book.id())) {
                return;
            }
            for (int i = 0; i < DEFAULT_ACCOUNTS.size(); i++) {
                jdbc.update("INSERT INTO accounting_accounts (name, kind, display_order, book_id) VALUES (?, ?, ?, ?)",
                        DEFAULT_ACCOUNTS.get(i)[0], DEFAULT_ACCOUNTS.get(i)[1], i + 1, book.column());
            }
            for (int i = 0; i < DEFAULT_CATEGORIES.size(); i++) {
                jdbc.update("INSERT INTO accounting_categories (name, display_order, book_id) VALUES (?, ?, ?)",
                        DEFAULT_CATEGORIES.get(i), i + 1, book.column());
            }
        });
    }

    /**
     * Rien à exporter : ni compte — donc aucune écriture —, ni comptabilité à part. Simple comptage : aucune valeur
     * chiffrée n'est lue, et personne n'a besoin d'être connecté (passage planifié).
     */
    boolean blank() {
        return !exists("SELECT COUNT(*) FROM accounting_accounts") && !exists("SELECT COUNT(*) FROM accounting_books");
    }

    // ===== Comptabilités à part =====

    /** Crée une comptabilité à part, vide, et rend son identifiant. */
    public long createBook(BookPayload payload) {
        String name = bookName(payload == null ? null : payload.name());
        boolean gym = payload != null && Boolean.TRUE.equals(payload.gym());
        return changeLog.record("Comptabilité : création de la comptabilité « " + name + " »", () -> {
            List<Book> books = books();
            if (books.size() >= MAX_BOOKS) {
                throw new IllegalArgumentException("Trop de comptabilités (" + MAX_BOOKS + " au plus, en plus de la principale)");
            }
            requireNoClash(books, null, name, gym);
            return insert("INSERT INTO accounting_books (name, gym, created_at, created_by) VALUES (?, ?, ?, ?)", name, gym, now(), actor());
        });
    }

    /** Champs absents : inchangés. */
    public void updateBook(long id, BookPayload payload) {
        Book existing = book(id);
        String name = payload == null || payload.name() == null ? existing.name() : bookName(payload.name());
        boolean gym = payload == null || payload.gym() == null ? existing.gym() : payload.gym();
        changeLog.record("Comptabilité : comptabilité « " + existing.name() + " » modifiée", () -> {
            requireNoClash(books(), id, name, gym);
            jdbc.update("UPDATE accounting_books SET name = ?, gym = ? WHERE id = ?", name, gym, id);
        });
    }

    private static void requireNoClash(List<Book> books, Long except, String name, boolean gym) {
        String clash = clash(books, except, name, gym);
        if (clash != null) {
            throw new IllegalArgumentException(clash);
        }
    }

    /**
     * Ce qui empêche une comptabilité à part de porter ce nom et cet état « Gym », ou null. Deux comptabilités n'ont
     * jamais le même nom (sans tenir compte de la casse), et une seule est celle de la Gym : le rappel des cotisations
     * de l'onglet Gym n'a qu'une place.
     *
     * @param except la comptabilité elle-même, quand elle existe déjà
     */
    private static String clash(List<Book> books, Long except, String name, boolean gym) {
        for (Book other : books) {
            if (except != null && other.id() == except) {
                continue;
            }
            if (other.name().equalsIgnoreCase(name)) {
                return "Une comptabilité porte déjà ce nom";
            }
            if (gym && other.gym()) {
                return "« " + other.name() + " » est déjà la comptabilité de la Gym";
            }
        }
        return null;
    }

    /** {@link #clash} pour une comptabilité existante, telle qu'elle est en base à cet instant (annulation par l'auteur). */
    String bookClash(long id, String name, boolean gym) {
        return clash(books(), id, name, gym);
    }

    /** Seulement une comptabilité sans aucune écriture : ses comptes, ses natures, ses rattachements et ses exercices partent avec elle. */
    public void deleteBook(long id) {
        Book existing = book(id);
        changeLog.record("Comptabilité : suppression de la comptabilité « " + existing.name() + " »", () -> {
            if (exists("SELECT COUNT(*) FROM accounting_entries WHERE " + ENTRIES_IN_BOOK, id)) {
                throw new IllegalArgumentException("Cette comptabilité a des écritures : elle ne peut pas être supprimée");
            }
            jdbc.update("DELETE FROM accounting_exercises WHERE book_id = ?", id);
            jdbc.update("DELETE FROM accounting_scopes WHERE book_id = ?", id);
            jdbc.update("DELETE FROM accounting_categories WHERE book_id = ?", id);
            jdbc.update("DELETE FROM accounting_accounts WHERE book_id = ?", id);
            jdbc.update("DELETE FROM accounting_books WHERE id = ?", id);
        });
    }

    private static String bookName(String raw) {
        String name = name(raw, "Le nom de la comptabilité est obligatoire");
        if (name.equalsIgnoreCase(MAIN_BOOK)) {
            throw new IllegalArgumentException("« " + MAIN_BOOK + " » est le nom de la comptabilité principale");
        }
        return name;
    }

    List<Book> books() {
        return jdbc.query("SELECT id, name, gym FROM accounting_books ORDER BY id",
                (rs, i) -> new Book(rs.getLong("id"), rs.getString("name"), rs.getBoolean("gym")));
    }

    /** @param bookId absent : la principale ; sinon une comptabilité à part, qui doit exister (404) */
    Book book(Long bookId) {
        if (bookId == null) {
            return Book.MAIN;
        }
        return books().stream().filter(b -> b.id() == bookId).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Comptabilité introuvable"));
    }

    private List<BookDto> bookDtos() {
        Set<Long> used = new HashSet<>(jdbc.queryForList("SELECT DISTINCT a.book_id FROM accounting_entries e "
                + "JOIN accounting_accounts a ON a.id = e.account_id WHERE a.book_id IS NOT NULL", Long.class));
        return books().stream().map(b -> new BookDto(b.id(), b.name(), b.gym(), !used.contains(b.id()))).toList();
    }

    // ===== Lecture d'ensemble =====

    /**
     * @param bookId     comptabilité à afficher ; absente : la principale
     * @param exerciseId exercice à afficher, qui doit être de cette comptabilité (404) ; absent : son exercice ouvert le
     *                   plus récent, sinon le dernier
     */
    public Overview overview(Long bookId, Long exerciseId) {
        Book book = book(bookId);
        List<Exercise> exercises = exercises(book);
        return overview(book, exercises, exerciseId == null ? current(exercises) : find(exercises, exerciseId));
    }

    /**
     * Ce qui attend l'ouverture d'un exercice, lu comme une période : les écritures datées du jour de la clôture du
     * dernier exercice ou après, avec les mêmes sommes que pour un exercice (soldes de début : ceux de la clôture).
     * Pour le classeur complet, qui donne ainsi la trésorerie « à ce jour ». Null quand rien n'attend.
     */
    Overview waiting(Long bookId) {
        Book book = book(bookId);
        List<Exercise> exercises = exercises(book);
        Exercise last = exercises.isEmpty() ? null : exercises.get(exercises.size() - 1);
        if (last == null || !last.closed() || last.end() == null) {
            return null;
        }
        Overview after = overview(book, exercises, new Exercise(0, WAITING_PERIOD, last.end(), null, false, null, null));
        return after.entries().isEmpty() ? null : after;
    }

    /**
     * Toutes les écritures d'une comptabilité, de la plus ancienne à la plus récente, telles que l'écran les montre
     * (textes déchiffrés, justificatifs, chèques d'une remise) — pour le classeur complet, qui n'en laisse aucune de
     * côté : pas même celle qu'aucun exercice ne couvre.
     */
    List<EntryDto> allEntries(Book book) {
        List<Entry> entries = entries(book).reversed();
        Map<Long, Integer> chequesOf = new HashMap<>();
        entries.stream().filter(e -> e.depositId() != null).forEach(e -> chequesOf.merge(e.depositId(), 1, Integer::sum));
        return dtos(entries, new Shown(attachments(), chequesOf));
    }

    /** Nom de chaque événement du planning, toutes saisons confondues : pour nommer le rattachement de n'importe quelle écriture. */
    Map<Long, String> eventNames() {
        Map<Long, String> names = new HashMap<>();
        jdbc.query("SELECT id, name FROM association_events", rs -> {
            names.put(rs.getLong("id"), rs.getString("name"));
        });
        return names;
    }

    /** @param shown période dont les écritures sont montrées et sommées : un exercice de la liste, ou null (aucun exercice) */
    private Overview overview(Book book, List<Exercise> exercises, Exercise shown) {
        Exercise last = exercises.isEmpty() ? null : exercises.get(exercises.size() - 1);
        List<Account> accounts = accounts(book);
        Set<Long> chequeAccounts = new HashSet<>();
        accounts.stream().filter(a -> CHEQUES.equals(a.kind())).forEach(a -> chequeAccounts.add(a.id()));

        Map<Long, BigDecimal[]> sums = new HashMap<>();   // compte → avant l'exercice, recettes, dépenses, mouvements
        Map<Long, Integer> accountUse = new HashMap<>();
        Map<Long, Integer> categoryUse = new HashMap<>();
        Map<Long, Integer> chequesOf = new HashMap<>();   // remise → nombre de ses chèques
        Map<Long, BigDecimal[]> byCategory = new LinkedHashMap<>();
        Map<Long, BigDecimal[]> byEvent = new LinkedHashMap<>();
        Map<Long, BigDecimal[]> byScope = new HashMap<>();
        // Soldes suivis : ce que chaque rattachement a reçu moins ce qu'il a dépensé avant l'exercice (0 : la « Section Gym »)
        Map<Long, BigDecimal> scopeBefore = new HashMap<>();
        Map<Long, Integer> scopeUse = new HashMap<>();
        BigDecimal[] total = zeros(2);
        BigDecimal[] general = zeros(2);
        BigDecimal[] gym = zeros(2);
        List<Entry> inside = new ArrayList<>();
        List<Entry> toDeposit = new ArrayList<>();
        List<Entry> issued = new ArrayList<>();
        int waiting = 0;
        for (Entry e : entries(book)) {
            accountUse.merge(e.accountId(), 1, Integer::sum);
            if (e.toAccountId() != null) {
                accountUse.merge(e.toAccountId(), 1, Integer::sum);
            }
            if (e.natureId() != null) {
                categoryUse.merge(e.natureId(), 1, Integer::sum);
            }
            if (e.depositId() != null) {
                chequesOf.merge(e.depositId(), 1, Integer::sum);
            }
            // Rattachement qui suit son solde : la « Section Gym » (0) ou un rattachement ajouté ; null : ni l'un ni l'autre
            Long share = TRANSFER.equals(e.kind()) ? null : e.gym() ? Long.valueOf(0) : e.scopeId();
            if (share != null) {
                scopeUse.merge(share, 1, Integer::sum);
            }
            if (last != null && last.closed() && last.end() != null && !e.date().isBefore(last.end())) {
                waiting++;
            }
            // Dépense en attente ou en cours : dans le Journal, mais dans aucune somme tant qu'elle n'est pas définitive
            boolean counted = e.pending() == null;
            boolean before = shown != null && e.date().isBefore(shown.start());
            boolean during = shown != null && !before && shown.holds(e.date());
            if (during) {
                inside.add(e);
            }
            if (counted && before) {
                // Avant l'exercice : tout entre, avec son signe, dans le solde de début
                if (TRANSFER.equals(e.kind())) {
                    add(sums, e.accountId(), 0, e.amount().negate());
                    add(sums, e.toAccountId(), 0, e.amount());
                } else {
                    BigDecimal signed = INCOME.equals(e.kind()) ? e.amount() : e.amount().negate();
                    add(sums, e.accountId(), 0, signed);
                    if (share != null) {
                        scopeBefore.merge(share, signed, BigDecimal::add);
                    }
                }
            } else if (counted && during) {
                if (TRANSFER.equals(e.kind())) {
                    add(sums, e.accountId(), 3, e.amount().negate());
                    add(sums, e.toAccountId(), 3, e.amount());
                } else {
                    int side = INCOME.equals(e.kind()) ? 0 : 1;
                    add(sums, e.accountId(), side + 1, e.amount());
                    total[side] = total[side].add(e.amount());
                    BigDecimal[] part = e.gym() ? gym : e.scopeId() != null ? byScope.computeIfAbsent(e.scopeId(), k -> zeros(2))
                            : e.eventId() == null ? general : byEvent.computeIfAbsent(e.eventId(), k -> zeros(2));
                    part[side] = part[side].add(e.amount());
                    BigDecimal[] nature = byCategory.computeIfAbsent(e.natureId(), k -> zeros(2));
                    nature[side] = nature[side].add(e.amount());
                }
            }
            // Chèques en attente : jusqu'à la fin de l'exercice affiché (donc tous, tant qu'il est en cours)
            if (shown == null || shown.end() == null || e.date().isBefore(shown.end())) {
                if (INCOME.equals(e.kind()) && e.depositId() == null && chequeAccounts.contains(e.accountId())) {
                    toDeposit.add(e);
                } else if (counted && EXPENSE.equals(e.kind()) && "CHEQUE".equals(e.mode()) && !e.reconciled()) {
                    issued.add(e);
                }
            }
        }

        // Comptes « comptés dans » un autre : tout ce qui s'y est passé — avant l'exercice comme pendant — entre aussi
        // dans les chiffres du compte qui les reçoit ; leur solde de départ, non. Eux gardent leurs propres chiffres.
        Map<Long, Long> countedIn = countedIn(accounts);
        Map<Long, BigDecimal[]> shownSums = new HashMap<>();
        accounts.forEach(a -> shownSums.put(a.id(), sums.getOrDefault(a.id(), zeros(4)).clone()));
        countedIn.forEach((account, receiver) -> {
            BigDecimal[] own = sums.getOrDefault(account, zeros(4));
            BigDecimal[] received = shownSums.get(receiver);
            for (int i = 0; i < own.length; i++) {
                received[i] = received[i].add(own[i]);
            }
        });
        List<AccountDto> accountDtos = accounts.stream().map(a -> {
            BigDecimal[] s = shownSums.get(a.id());
            BigDecimal opening = a.opening().add(s[0]);
            return new AccountDto(a.id(), a.name(), a.kind(), a.order(), a.opening(), accountUse.getOrDefault(a.id(), 0),
                    opening, s[1], s[2], s[3], opening.add(s[1]).subtract(s[2]).add(s[3]), countedIn.get(a.id()));
        }).toList();
        List<CategoryDto> categoryDtos = categories(book).stream()
                .map(c -> new CategoryDto(c.id(), c.name(), c.order(), categoryUse.getOrDefault(c.id(), 0))).toList();
        Map<Long, List<AttachmentDto>> attachments = attachments();
        Shown with = new Shown(attachments, chequesOf);
        Summary summary = new Summary(totals(total), totals(general), totals(gym),
                byCategory.entrySet().stream().map(x -> new CategoryTotals(x.getKey(), x.getValue()[0], x.getValue()[1])).toList(),
                byEvent.entrySet().stream().map(x -> new EventTotals(x.getKey(), x.getValue()[0], x.getValue()[1])).toList());
        boolean canOpen = last == null || last.closed();
        LocalDate nextStart = last != null && last.closed() ? last.end() : null;
        boolean gymSection = gymSection(book);
        List<Scope> scopes = scopes(book);
        List<ScopeDto> scopeDtos = scopes.stream().filter(x -> !x.gym())
                .map(x -> scopeDto(x.id(), x, scopeUse.getOrDefault(x.id(), 0), scopeBefore.get(x.id()), byScope.getOrDefault(x.id(), zeros(2)))).toList();
        // « Section Gym » : dans la principale seulement ; ses réglages (solde suivi) ont une ligne dès qu'on les a touchés
        Scope gymRow = scopes.stream().filter(Scope::gym).findFirst().orElse(new Scope(0, GYM_SCOPE, 0, true, false, BigDecimal.ZERO.setScale(2)));
        ScopeDto gymScope = book.id() != 0 ? null
                : scopeDto(gymRow.id() == 0 ? null : gymRow.id(), gymRow, scopeUse.getOrDefault(0L, 0), scopeBefore.get(0L), gym);
        return new Overview(exercises.reversed().stream().map(Exercise::dto).toList(), shown == null ? null : shown.dto(),
                shown != null && !shown.closed(), canOpen, nextStart,
                canOpen ? suggestedLabel(nextStart == null ? today() : nextStart) : null, canOpen ? waiting : 0, receipts.enabled(),
                accountDtos, categoryDtos, dtos(inside, with), dtos(toDeposit, with), dtos(issued, with),
                summary, reminders(book, shown, gymSection), events(shown, List.of(inside, toDeposit, issued)), book.column(), bookDtos(),
                gymSection, scopeDtos, gymScope, paymentModes(), gymForecast(book.gym() || gymSection), canWrite());
    }

    private record GymActivityInfo(long id, String name, boolean legacyStorage) {}

    private static final class ForecastMonthSums {
        private int sessions;
        private int unknownRateSessions;
        private BigDecimal amount = BigDecimal.ZERO.setScale(2);
    }

    /**
     * Prévision des salaires, là où la Gym est tenue ({@code kept}, voir {@link #keepsGym} ; ailleurs : null). Elle
     * couvre la saison courante jusqu'à l'horizon de vingt-quatre mois calculé depuis le mois actuel.
     */
    private GymForecast gymForecast(boolean kept) {
        if (!kept) {
            return null;
        }
        LocalDate seasonStart = LocalDate.of(seasons.resolve(null).getStartYear(), 8, 1);
        YearMonth firstMonth = YearMonth.from(seasonStart);
        LocalDate horizonEnd = YearMonth.from(today()).plusMonths(FORECAST_MONTHS).atDay(1);
        List<GymActivityInfo> activities = jdbc.query(
                "SELECT id, name, legacy_storage FROM gym_activities ORDER BY display_order, id",
                (rs, i) -> new GymActivityInfo(rs.getLong("id"), rs.getString("name"), rs.getBoolean("legacy_storage")));
        Map<Long, List<LocalDate>> sessionsByActivity = new LinkedHashMap<>();
        YearMonth lastMonth = null;
        int totalSessions = 0;
        for (GymActivityInfo activity : activities) {
            List<LocalDate> dates = forecastSessions(activity, seasonStart, horizonEnd);
            sessionsByActivity.put(activity.id(), dates);
            totalSessions += dates.size();
            for (LocalDate date : dates) {
                YearMonth month = YearMonth.from(date);
                if (lastMonth == null || month.isAfter(lastMonth)) {
                    lastMonth = month;
                }
            }
        }

        List<GymForecastActivity> forecasts = new ArrayList<>();
        int unknownSessions = 0;
        BigDecimal knownAmount = BigDecimal.ZERO.setScale(2);
        for (GymActivityInfo activity : activities) {
            List<ForecastRate> rates = jdbc.query(
                    "SELECT effective_from, session_rate_enc FROM accounting_gym_salary_rates "
                            + "WHERE activity_id = ? ORDER BY effective_from",
                    (rs, i) -> new ForecastRate(rs.getDate("effective_from").toLocalDate(), money(rs.getString("session_rate_enc"))),
                    activity.id());
            Map<YearMonth, ForecastMonthSums> monthly = new TreeMap<>();
            int activityUnknown = 0;
            BigDecimal activityAmount = BigDecimal.ZERO.setScale(2);
            int rateIndex = 0;
            BigDecimal currentRate = null;
            for (LocalDate date : sessionsByActivity.get(activity.id())) {
                while (rateIndex < rates.size() && !rates.get(rateIndex).effectiveFrom().isAfter(date)) {
                    currentRate = rates.get(rateIndex++).sessionRate();
                }
                ForecastMonthSums sums = monthly.computeIfAbsent(YearMonth.from(date), key -> new ForecastMonthSums());
                sums.sessions++;
                if (currentRate == null) {
                    sums.unknownRateSessions++;
                    activityUnknown++;
                } else {
                    sums.amount = sums.amount.add(currentRate);
                    activityAmount = activityAmount.add(currentRate);
                }
            }
            List<ForecastMonth> months = new ArrayList<>();
            if (lastMonth != null) {
                for (YearMonth month = firstMonth; !month.isAfter(lastMonth); month = month.plusMonths(1)) {
                    ForecastMonthSums sums = monthly.getOrDefault(month, new ForecastMonthSums());
                    months.add(new ForecastMonth(month.toString(), sums.sessions,
                            sums.unknownRateSessions == 0 ? sums.amount : null, sums.unknownRateSessions));
                }
            }
            unknownSessions += activityUnknown;
            knownAmount = knownAmount.add(activityAmount);
            forecasts.add(new GymForecastActivity(activity.id(), activity.name(), rates, months,
                    sessionsByActivity.get(activity.id()).size(), activityUnknown,
                    activityUnknown == 0 ? activityAmount : null));
        }
        return new GymForecast(seasonStart, forecasts, totalSessions, unknownSessions,
                unknownSessions == 0 ? knownAmount : null);
    }

    private List<LocalDate> forecastSessions(GymActivityInfo activity, LocalDate start, LocalDate end) {
        String table = activity.legacyStorage() ? "gym_sessions" : "gym_activity_sessions";
        String activityFilter = activity.legacyStorage() ? "" : " AND activity_id = ?";
        Object[] args = activity.legacyStorage()
                ? new Object[]{Date.valueOf(start), Date.valueOf(end)}
                : new Object[]{activity.id(), Date.valueOf(start), Date.valueOf(end)};
        return jdbc.query("SELECT session_date FROM " + table
                        + " WHERE cancelled = FALSE" + activityFilter + " AND session_date >= ? AND session_date < ? "
                        + "ORDER BY session_date",
                (rs, i) -> rs.getDate(1).toLocalDate(), args);
    }

    /**
     * La Gym est tenue dans cette comptabilité : c'est la sienne, ou c'est la principale tant qu'aucune ne l'est. Elle y
     * a le rappel de ses cotisations et la prévision des salaires de son professeur.
     */
    boolean keepsGym(Book book) {
        return book.gym() || gymSection(book);
    }

    /** Modes de paiement proposés, avec le nombre d'écritures qui portent chacun (toutes comptabilités confondues). */
    private List<PaymentModeDto> paymentModes() {
        Map<String, Integer> use = new HashMap<>();
        jdbc.query("SELECT payment_mode, COUNT(*) AS carried FROM accounting_entries WHERE payment_mode IS NOT NULL GROUP BY payment_mode",
                rs -> {
                    use.put(rs.getString("payment_mode"), rs.getInt("carried"));
                });
        List<PaymentModeDto> modes = new ArrayList<>();
        int last = PAYMENT_MODES.size() - 1;
        for (int i = 0; i < last; i++) {
            modes.add(new PaymentModeDto(PAYMENT_MODES.get(i), PAYMENT_MODE_NAMES.get(i), false, use.getOrDefault(PAYMENT_MODES.get(i), 0)));
        }
        jdbc.query("SELECT id, name FROM accounting_payment_modes ORDER BY id", rs -> {
            String code = "M" + rs.getLong("id");
            modes.add(new PaymentModeDto(code, rs.getString("name"), true, use.getOrDefault(code, 0)));
        });
        modes.add(new PaymentModeDto(PAYMENT_MODES.get(last), PAYMENT_MODE_NAMES.get(last), false, use.getOrDefault(PAYMENT_MODES.get(last), 0)));
        return modes;
    }

    /**
     * @param before recettes moins dépenses rattachées avant l'exercice affiché (null : aucune)
     * @param inside recettes et dépenses rattachées pendant l'exercice
     */
    private static ScopeDto scopeDto(Long id, Scope scope, int use, BigDecimal before, BigDecimal[] inside) {
        BigDecimal opening = !scope.tracked() ? null : before == null ? scope.opening() : scope.opening().add(before);
        return new ScopeDto(id, scope.gym() ? GYM_SCOPE : scope.name(), scope.order(), scope.gym(), use, scope.tracked(), scope.opening(), opening,
                inside[0], inside[1], opening == null ? null : opening.add(inside[0]).subtract(inside[1]));
    }

    /** Nom proposé pour un exercice qui commence à cette date : « 2026–2027 ». */
    static String suggestedLabel(LocalDate start) {
        return start.getYear() + "–" + (start.getYear() + 1);
    }

    /** Exercice ouvert le plus récent, sinon le dernier ; null s'il n'y en a aucun. */
    private static Exercise current(List<Exercise> exercises) {
        return exercises.reversed().stream().filter(x -> !x.closed()).findFirst()
                .orElse(exercises.isEmpty() ? null : exercises.get(exercises.size() - 1));
    }

    private static Exercise find(List<Exercise> exercises, long id) {
        return exercises.stream().filter(x -> x.id() == id).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Exercice introuvable"));
    }

    private Reminders reminders(Book book, Exercise shown, boolean gymSection) {
        boolean members = book.id() == 0;
        boolean gym = book.gym() || gymSection;
        if (shown == null) {
            return new Reminders(members ? BigDecimal.ZERO : null, gym ? BigDecimal.ZERO : null);
        }
        return new Reminders(
                members ? paidDuring("SELECT COALESCE(SUM(fee_amount), 0) FROM adherents WHERE fee_paid = TRUE", "fee_paid_at", shown) : null,
                gym ? paidDuring("SELECT COALESCE(SUM(amount), 0) FROM gym_payments WHERE paid_on IS NOT NULL", "paid_on", shown) : null);
    }

    /**
     * La « Section Gym » (rattachement d'une écriture) existe dans la principale tant qu'aucune comptabilité n'est celle
     * de la Gym. Les écritures qui y sont déjà rattachées le restent dans tous les cas : rien n'est reclassé.
     */
    boolean gymSection(Book book) {
        return book.id() == 0 && !exists("SELECT COUNT(*) FROM accounting_books WHERE gym = TRUE");
    }

    /** Somme des paiements datés dans l'exercice (requête et colonne : constantes de cette classe). */
    private BigDecimal paidDuring(String select, String dateColumn, Exercise shown) {
        List<Object> args = new ArrayList<>(List.of(Date.valueOf(shown.start())));
        String sql = select + " AND " + dateColumn + " >= ?";
        if (shown.end() != null) {
            sql += " AND " + dateColumn + " < ?";
            args.add(Date.valueOf(shown.end()));
        }
        BigDecimal sum = jdbc.queryForObject(sql, BigDecimal.class, args.toArray());
        return sum == null ? BigDecimal.ZERO : sum;
    }

    /**
     * Événements des saisons qui recoupent l'exercice, un an avant et un an après (facture tardive, acompte), et ceux
     * que citent les écritures affichées — celles de l'exercice, les chèques en attente d'exercices précédents ; triés
     * ici (le tri des dates absentes diffère d'une base à l'autre).
     */
    private List<EventRef> events(Exercise shown, List<List<Entry>> displayed) {
        LocalDate from = (shown == null ? today() : shown.start()).minusYears(1);
        LocalDate to = (shown == null || shown.end() == null ? today() : shown.end()).plusYears(1);
        Set<Long> cited = new HashSet<>();
        displayed.forEach(entries -> entries.stream().filter(e -> e.eventId() != null).forEach(e -> cited.add(e.eventId())));
        record Row(EventRef event, Season season) {}
        List<Row> rows = jdbc.query("SELECT e.id, e.name, e.datej, s.start_year FROM association_events e "
                + "JOIN seasons s ON s.id = e.season_id", (rs, i) -> {
            Season season = new Season(rs.getInt("start_year"));
            return new Row(new EventRef(rs.getLong("id"), rs.getString("name"), day(rs.getDate("datej")), season.getLabel()), season);
        });
        return rows.stream()
                .filter(r -> cited.contains(r.event().id())
                        || (!r.season().getEndDate().isBefore(from) && !r.season().getStartDate().isAfter(to)))
                .sorted(Comparator.comparing((Row r) -> r.season().getStartYear()).reversed()
                        .thenComparing(r -> r.event().date(), Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(r -> r.event().name()).thenComparing(r -> r.event().id()))
                .map(Row::event).toList();
    }

    // ===== Comptes =====

    public void createAccount(Long bookId, AccountPayload payload) {
        Book book = book(bookId);
        String name = name(payload == null ? null : payload.name(), "Le nom du compte est obligatoire");
        String kind = accountKind(payload.kind(), "BANK");
        BigDecimal opening = balance(payload.openingBalance(), BigDecimal.ZERO);
        changeLog.record(book.prefix() + "ajout du compte « " + name + " »", () -> {
            List<Account> accounts = soundAccounts(book);
            if (accounts.size() >= MAX_ACCOUNTS) {
                throw new IllegalArgumentException("Trop de comptes (" + MAX_ACCOUNTS + " au plus)");
            }
            requireFree(accounts.stream().map(Account::name).toList(), name, null, "Un compte porte déjà ce nom");
            if (opening.signum() != 0) {
                requireOpeningsFree(book, "L'exercice « %s » est clos : un nouveau compte commence à zéro. Créez-le sans solde de départ, "
                        + "puis enregistrez un mouvement depuis un autre compte, ou une recette");
            }
            jdbc.update("INSERT INTO accounting_accounts (name, kind, opening_enc, display_order, book_id) VALUES (?, ?, ?, ?, ?)",
                    name, kind, cipher.encryptRequired(opening.toPlainString()), nextOrder("accounting_accounts", book), book.column());
        });
    }

    /**
     * Champs absents : inchangés. Le solde de départ ne change plus dès qu'un exercice est clos (ses soldes en dépendent) ;
     * de même le compte dans lequel celui-ci est « compté » ({@code countedInId} ; 0 : aucun).
     */
    public void updateAccount(Long bookId, long id, AccountPayload payload) {
        Book book = book(bookId);
        Account existing = account(book, id);
        String name = payload == null || payload.name() == null ? existing.name() : name(payload.name(), "Le nom du compte est obligatoire");
        String kind = accountKind(payload == null ? null : payload.kind(), existing.kind());
        BigDecimal opening = balance(payload == null ? null : payload.openingBalance(), existing.opening());
        Long asked = payload == null ? null : payload.countedInId();
        changeLog.record(book.prefix() + "compte « " + existing.name() + " » modifié", () -> {
            List<Account> accounts = soundAccounts(book);
            requireFree(accounts.stream().map(Account::name).toList(), name, existing.name(), "Un compte porte déjà ce nom");
            // Relu sous le verrou : « compté dans » dépend de ce que sont, à cet instant, les autres comptes
            Account current = accounts.stream().filter(a -> a.id() == id).findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            Long countedIn = asked == null ? current.countedIn() : asked == 0 ? null : asked;
            boolean moved = !Objects.equals(countedIn, current.countedIn());
            checkCountedIn(accounts, current, kind, countedIn, moved);
            jdbc.update("UPDATE accounting_accounts SET name = ?, kind = ? WHERE id = ?", name, kind, id);
            // Rechiffré seulement s'il change : un chiffrement donne chaque fois une autre valeur, que l'Historique
            // prendrait pour une modification du solde
            if (opening.compareTo(existing.opening()) != 0) {
                requireOpeningsFree(book, "Le solde de départ ne se modifie plus : l'exercice « %s » est clos");
                jdbc.update("UPDATE accounting_accounts SET opening_enc = ? WHERE id = ?", cipher.encryptRequired(opening.toPlainString()), id);
            }
            if (moved) {
                requireOpeningsFree(book, "« Compté dans » entre dans les soldes de tous les exercices : il ne se modifie plus, "
                        + "l'exercice « %s » est clos");
                jdbc.update("UPDATE accounting_accounts SET counted_in_id = ? WHERE id = ?", countedIn, id);
            }
        });
    }

    /**
     * Un compte « compté dans » un autre — un compte virtuel, part d'un vrai compte : le compte désigné est un autre
     * compte de la même comptabilité, lui-même ordinaire (pas de chaîne), et le compte des chèques à déposer, dont les
     * chèques attendent leur remise, ne se compte dans aucun autre ni n'en reçoit.
     *
     * @param kind      type que le compte aura
     * @param countedIn compte désigné (null : aucun) ; {@code moved} : il change
     */
    private static void checkCountedIn(List<Account> accounts, Account account, String kind, Long countedIn, boolean moved) {
        List<String> received = accounts.stream().filter(a -> a.id() != account.id() && Long.valueOf(account.id()).equals(a.countedIn()))
                .map(Account::name).toList();
        if (CHEQUES.equals(kind) && (countedIn != null || !received.isEmpty())) {
            throw new IllegalArgumentException(NO_CHEQUES_COUNTED);
        }
        if (!moved || countedIn == null) {
            return;
        }
        if (countedIn == account.id()) {
            throw new IllegalArgumentException("Un compte ne peut pas être compté dans lui-même");
        }
        Account receiver = accounts.stream().filter(a -> a.id() == countedIn).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Le compte choisi n'existe pas dans cette comptabilité"));
        if (CHEQUES.equals(receiver.kind())) {
            throw new IllegalArgumentException(NO_CHEQUES_COUNTED);
        }
        if (receiver.countedIn() != null) {
            throw new IllegalArgumentException("« " + receiver.name() + " » est lui-même compté dans un autre compte : choisissez un compte ordinaire");
        }
        if (!received.isEmpty()) {
            throw new IllegalArgumentException("« " + String.join(" », « ", received) + " » " + (received.size() == 1 ? "est compté" : "sont comptés")
                    + " dans ce compte : il ne peut pas être lui-même compté dans un autre");
        }
    }

    /**
     * Comptes « comptés dans » un autre, parmi ceux d'une comptabilité : compte → compte qui le reçoit. Une référence
     * qui ne tient pas — compte disparu ou d'une autre comptabilité (fichier importé), compte des chèques, chaîne — est
     * ignorée : le compte est alors un compte ordinaire, et rien n'est compté deux fois.
     */
    static Map<Long, Long> countedIn(List<Account> accounts) {
        Map<Long, Account> byId = new HashMap<>();
        accounts.forEach(a -> byId.put(a.id(), a));
        Map<Long, Long> links = new LinkedHashMap<>();
        for (Account a : accounts) {
            Account receiver = a.countedIn() == null ? null : byId.get(a.countedIn());
            if (receiver != null && receiver.id() != a.id() && !CHEQUES.equals(a.kind()) && !CHEQUES.equals(receiver.kind())) {
                links.put(a.id(), receiver.id());
            }
        }
        // Pas de chaîne : un compte qui en reçoit un autre n'est pas lui-même compté ailleurs
        Set<Long> receivers = new HashSet<>(links.values());
        links.keySet().removeIf(receivers::contains);
        return links;
    }

    /**
     * Comptes d'une comptabilité, avant une écriture qui les concerne : une référence « compté dans » qui ne tient pas —
     * ignorée à la lecture ({@link #countedIn(List)}) — est d'abord effacée. Elle n'a d'effet sur aucun chiffre, et ne
     * doit pas en prendre un plus tard sans que personne l'ait demandé : compte créé sous le numéro d'un compte disparu
     * (les compteurs sont recalés à la reprise d'une sauvegarde), compte des chèques qui change de type, chaîne dont
     * on retire un maillon. À appeler dans {@code changeLog.record} : ce que la saisie enregistre ensuite est alors ce
     * que la lecture applique.
     */
    private List<Account> soundAccounts(Book book) {
        List<Account> accounts = accounts(book);
        Map<Long, Long> links = countedIn(accounts);
        List<Long> stray = accounts.stream().filter(a -> a.countedIn() != null && !links.containsKey(a.id())).map(Account::id).toList();
        if (stray.isEmpty()) {
            return accounts;
        }
        stray.forEach(id -> jdbc.update("UPDATE accounting_accounts SET counted_in_id = NULL WHERE id = ?", id));
        return accounts(book);
    }

    /**
     * « Annuler » remettrait un compte dans un état d'avant (ou le supprimerait, en défaisant sa création) : les règles
     * de « Compté dans » tiennent-elles encore, avec les AUTRES comptes tels qu'ils sont à cet instant ? Ce sont celles
     * de la saisie ({@link #checkCountedIn}, {@link #deleteAccount}) : le compte désigné existe dans la comptabilité,
     * n'est ni le compte des chèques ni lui-même compté ; un compte qui en reçoit un autre n'est ni supprimé, ni
     * compté, ni le compte des chèques.
     *
     * @param kind      type que le compte retrouverait ; null : il serait supprimé
     * @param countedIn compte dans lequel il serait de nouveau compté (null : aucun)
     */
    boolean countedInHolds(Long bookId, long id, String kind, Long countedIn) {
        List<Account> others = accounts(book(bookId)).stream().filter(a -> a.id() != id).toList();
        boolean receives = others.stream().anyMatch(a -> Long.valueOf(id).equals(a.countedIn()));
        if (kind == null) {
            return !receives;
        }
        if (countedIn == null) {
            return !(receives && CHEQUES.equals(kind));
        }
        Account receiver = others.stream().filter(a -> a.id() == countedIn).findFirst().orElse(null);
        return receiver != null && !receives && receiver.countedIn() == null && !CHEQUES.equals(kind) && !CHEQUES.equals(receiver.kind());
    }

    /**
     * Le solde de départ des comptes entre dans les soldes de tous les exercices de leur comptabilité : il ne bouge plus
     * dès que l'un d'eux est clos, ni par une modification, ni par l'ajout ou la suppression d'un compte qui en porte un.
     *
     * @param message refus, où « %s » reçoit le nom de l'exercice clos
     */
    void requireOpeningsFree(Book book, String message) {
        exercises(book).stream().filter(Exercise::closed).findFirst().ifPresent(x -> {
            throw new AccountingClosedException(String.format(message, x.label()));
        });
    }

    public void reorderAccounts(Long bookId, List<Long> ids) {
        Book book = book(bookId);
        List<Long> wanted = order(ids, accounts(book).stream().map(Account::id).toList(), "Ordre des comptes incorrect");
        changeLog.record(book.prefix() + "nouvel ordre des comptes", () -> renumber("accounting_accounts", wanted));
    }

    /** Seulement un compte qu'aucune écriture ne cite. */
    public void deleteAccount(Long bookId, long id) {
        Book book = book(bookId);
        Account existing = account(book, id);
        changeLog.record(book.prefix() + "suppression du compte « " + existing.name() + " »", () -> {
            Integer used = jdbc.queryForObject("SELECT COUNT(*) FROM accounting_entries WHERE account_id = ? OR to_account_id = ?",
                    Integer.class, id, id);
            if (used != null && used > 0) {
                throw new IllegalArgumentException("Ce compte a des écritures : il ne peut pas être supprimé");
            }
            List<String> received = soundAccounts(book).stream().filter(a -> Long.valueOf(id).equals(a.countedIn())).map(Account::name).toList();
            if (!received.isEmpty()) {
                throw new IllegalArgumentException("« " + String.join(" », « ", received) + " » " + (received.size() == 1 ? "est compté" : "sont comptés")
                        + " dans ce compte : retirez d'abord ce réglage (« Compté dans »)");
            }
            if (existing.opening().signum() != 0) {
                requireOpeningsFree(book, "Ce compte a un solde de départ, compté dans l'exercice clos « %s » : il ne se supprime plus");
            }
            jdbc.update("DELETE FROM accounting_accounts WHERE id = ?", id);
        });
    }

    // ===== Natures =====

    public void createCategory(Long bookId, String rawName) {
        Book book = book(bookId);
        String name = name(rawName, "Le nom de la nature est obligatoire");
        changeLog.record(book.prefix() + "ajout de la nature « " + name + " »", () -> {
            List<Category> categories = categories(book);
            if (categories.size() >= MAX_CATEGORIES) {
                throw new IllegalArgumentException("Trop de natures (" + MAX_CATEGORIES + " au plus)");
            }
            requireFree(categories.stream().map(Category::name).toList(), name, null, "Une nature porte déjà ce nom");
            jdbc.update("INSERT INTO accounting_categories (name, display_order, book_id) VALUES (?, ?, ?)",
                    name, nextOrder("accounting_categories", book), book.column());
        });
    }

    public void renameCategory(Long bookId, long id, String rawName) {
        Book book = book(bookId);
        Category existing = category(book, id);
        String name = name(rawName, "Le nom de la nature est obligatoire");
        changeLog.record(book.prefix() + "nature « " + existing.name() + " » renommée en « " + name + " »", () -> {
            requireFree(categories(book).stream().map(Category::name).toList(), name, existing.name(), "Une nature porte déjà ce nom");
            jdbc.update("UPDATE accounting_categories SET name = ? WHERE id = ?", name, id);
        });
    }

    public void reorderCategories(Long bookId, List<Long> ids) {
        Book book = book(bookId);
        List<Long> wanted = order(ids, categories(book).stream().map(Category::id).toList(), "Ordre des natures incorrect");
        changeLog.record(book.prefix() + "nouvel ordre des natures", () -> renumber("accounting_categories", wanted));
    }

    /** Seulement une nature qu'aucune écriture ne porte. */
    public void deleteCategory(Long bookId, long id) {
        Book book = book(bookId);
        Category existing = category(book, id);
        changeLog.record(book.prefix() + "suppression de la nature « " + existing.name() + " »", () -> {
            Integer used = jdbc.queryForObject("SELECT COUNT(*) FROM accounting_entries WHERE nature_id = ?", Integer.class, id);
            if (used != null && used > 0) {
                throw new IllegalArgumentException(used == 1 ? "Cette nature est portée par 1 écriture : changez-la d'abord"
                        : "Cette nature est portée par " + used + " écritures : changez-les d'abord");
            }
            jdbc.update("DELETE FROM accounting_categories WHERE id = ?", id);
        });
    }

    // ===== Exercices =====

    /** Ouvre un exercice et rend son identifiant : le premier à la date choisie, chaque suivant à la clôture du précédent. */
    public long openExercise(Long bookId, ExercisePayload payload) {
        Book book = book(bookId);
        String label = exerciseLabel(payload == null ? null : payload.label(), suggestedLabel(nextStart(exercises(book), payload)));
        return changeLog.record(book.prefix() + "ouverture de l'exercice « " + label + " »", () -> {
            LocalDate start = nextStart(exercises(book), payload);
            Timestamp now = now();
            String actor = actor();
            return insert("INSERT INTO accounting_exercises (label, start_date, closed, created_at, created_by, updated_at, updated_by, book_id) "
                    + "VALUES (?, ?, FALSE, ?, ?, ?, ?, ?)", label, Date.valueOf(start), now, actor, now, actor, book.column());
        });
    }

    /** Début de l'exercice à ouvrir, ou le refus : un seul exercice se saisit à la fois. */
    private static LocalDate nextStart(List<Exercise> exercises, ExercisePayload payload) {
        if (exercises.isEmpty()) {
            LocalDate start = payload == null ? null : payload.startDate();
            if (start == null) {
                throw new IllegalArgumentException("La date de début de l'exercice est obligatoire");
            }
            if (start.isAfter(today())) {
                throw new IllegalArgumentException("Un exercice ne peut pas commencer dans le futur");
            }
            return start;
        }
        Exercise last = exercises.get(exercises.size() - 1);
        if (!last.closed() || last.end() == null) {
            throw new IllegalArgumentException("Clôturez d'abord l'exercice « " + last.label() + " »");
        }
        return last.end();
    }

    /**
     * Nom, et date de début du premier exercice tant qu'il est ouvert (jamais après sa première écriture). La date et
     * l'auteur de la ligne ne changent pas : ce sont ceux de la clôture.
     */
    public void updateExercise(Long bookId, long id, ExercisePayload payload) {
        Book book = book(bookId);
        Exercise existing = find(exercises(book), id);
        String label = payload == null || payload.label() == null ? existing.label() : exerciseLabel(payload.label(), null);
        LocalDate start = payload == null || payload.startDate() == null ? existing.start() : payload.startDate();
        changeLog.record(book.prefix() + "exercice « " + existing.label() + " » modifié", () -> {
            List<Exercise> exercises = exercises(book);
            Exercise current = find(exercises, id);
            if (!start.equals(current.start())) {
                if (exercises.get(0).id() != id) {
                    throw new IllegalArgumentException("Cet exercice commence à la clôture du précédent : sa date de début ne se choisit pas");
                }
                if (current.closed()) {
                    throw new AccountingClosedException("L'exercice « " + current.label() + " » est clos : sa date de début ne se modifie plus");
                }
                if (start.isAfter(today()) || (current.end() != null && !start.isBefore(current.end()))) {
                    throw new IllegalArgumentException("Un exercice ne peut pas commencer dans le futur, ni après sa clôture");
                }
                Date earliest = jdbc.queryForObject("SELECT MIN(entry_date) FROM accounting_entries WHERE " + ENTRIES_IN_BOOK,
                        Date.class, book.id());
                if (earliest != null && start.isAfter(earliest.toLocalDate())) {
                    throw new IllegalArgumentException("Une écriture est datée du " + DAY.format(earliest.toLocalDate())
                            + " : l'exercice ne peut pas commencer après elle");
                }
            }
            jdbc.update("UPDATE accounting_exercises SET label = ?, start_date = ? WHERE id = ?", label, Date.valueOf(start), id);
        });
    }

    /**
     * Clôt l'exercice à la date de l'assemblée générale : ses écritures sont figées, celles datées de ce jour ou après
     * attendent l'exercice suivant. Les exercices clos forment toujours le début de la liste (les reports d'un exercice
     * clos ne bougent plus) : un exercice ne se clôt pas avant ceux qui le précèdent.
     */
    public void closeExercise(Long bookId, long id, ClosePayload payload) {
        Book book = book(bookId);
        Exercise existing = find(exercises(book), id);
        changeLog.record(book.prefix() + "clôture de l'exercice « " + existing.label() + " »", () -> {
            List<Exercise> exercises = exercises(book);
            Exercise current = find(exercises, id);
            if (current.closed()) {
                throw new IllegalArgumentException("Cet exercice est déjà clos");
            }
            exercises.stream().filter(x -> x.start().isBefore(current.start()) && !x.closed()).findFirst().ifPresent(x -> {
                throw new IllegalArgumentException("Clôturez d'abord l'exercice « " + x.label() + " »");
            });
            // Rouvert alors que l'exercice suivant existe : il s'arrête toujours où commence le suivant
            LocalDate end = current.end();
            if (end == null) {
                end = payload == null ? null : payload.date();
                if (end == null) {
                    throw new IllegalArgumentException("La date de l'assemblée générale est obligatoire");
                }
                if (!end.isAfter(current.start())) {
                    throw new IllegalArgumentException("La clôture doit suivre le début de l'exercice (" + DAY.format(current.start()) + ")");
                }
                if (end.isAfter(today())) {
                    throw new IllegalArgumentException("Un exercice ne se clôt pas à une date future");
                }
            }
            // Une dépense pas encore définitive n'est comptée nulle part : elle ne peut pas rester dans un exercice clos
            int pending = pendingBetween(book.column(), current.start(), end);
            if (pending > 0) {
                throw new IllegalArgumentException(pending == 1
                        ? "Cet exercice contient 1 dépense en attente ou en cours : rendez-la définitive, supprimez-la ou changez sa date"
                        : "Cet exercice contient " + pending + " dépenses en attente ou en cours : rendez-les définitives, supprimez-les ou "
                        + "changez leur date");
            }
            jdbc.update("UPDATE accounting_exercises SET end_date = ?, closed = TRUE, updated_at = ?, updated_by = ? WHERE id = ?",
                    Date.valueOf(end), now(), actor(), id);
        });
    }

    /** Rouvre le dernier exercice clos (administrateurs : règle de SecurityConfig). Sans exercice suivant, il redevient sans fin. */
    public void reopenExercise(Long bookId, long id) {
        Book book = book(bookId);
        Exercise existing = find(exercises(book), id);
        changeLog.record(book.prefix() + "réouverture de l'exercice « " + existing.label() + " »", () -> {
            List<Exercise> exercises = exercises(book);
            Exercise current = find(exercises, id);
            if (!current.closed()) {
                throw new IllegalArgumentException("Cet exercice n'est pas clos");
            }
            List<Exercise> later = exercises.stream().filter(x -> x.start().isAfter(current.start())).toList();
            if (later.stream().anyMatch(Exercise::closed)) {
                throw new IllegalArgumentException("Seul le dernier exercice clos peut être rouvert");
            }
            jdbc.update("UPDATE accounting_exercises SET closed = FALSE, end_date = ?, updated_at = ?, updated_by = ? WHERE id = ?",
                    later.isEmpty() ? null : Date.valueOf(current.end()), now(), actor(), id);
        });
    }

    /** Supprime le dernier exercice, s'il est ouvert et sans écriture (ouvert par erreur). */
    public void deleteExercise(Long bookId, long id) {
        Book book = book(bookId);
        Exercise existing = find(exercises(book), id);
        changeLog.record(book.prefix() + "suppression de l'exercice « " + existing.label() + " »", () -> {
            List<Exercise> exercises = exercises(book);
            Exercise current = find(exercises, id);
            if (exercises.get(exercises.size() - 1).id() != id) {
                throw new IllegalArgumentException("Seul le dernier exercice peut être supprimé");
            }
            if (current.closed()) {
                throw new IllegalArgumentException("Un exercice clos ne se supprime pas");
            }
            if (hasEntriesFrom(book.column(), current.start())) {
                throw new IllegalArgumentException("Cet exercice a des écritures : il ne peut pas être supprimé");
            }
            jdbc.update("DELETE FROM accounting_exercises WHERE id = ?", id);
        });
    }

    /** Écriture d'un exercice ouvert : sa date, et les dossiers où ranger un justificatif (du plus large au plus précis). */
    record Editable(LocalDate date, List<String> folders) {}

    /**
     * L'écriture existe dans cette comptabilité (404) et son exercice est ouvert (409) : condition pour lui ajouter ou
     * lui retirer un justificatif.
     */
    Editable editable(Long bookId, long entryId) {
        Book book = book(bookId);
        Entry entry = entry(book, entryId);
        String exercise = "Exercice du " + requireOpen(exercises(book), entry.date()).start();
        return new Editable(entry.date(), book.id() == 0 ? List.of(exercise) : List.of(folder(book), exercise));
    }

    /**
     * Dossier des justificatifs d'une comptabilité à part : son nom, débarrassé de ce que SharePoint refuse, suivi de
     * son identifiant — deux noms peuvent se ressembler une fois nettoyés, et aucun ne peut plus être un nom réservé.
     * Renommée, ses nouveaux justificatifs vont dans le dossier du nouveau nom ; les anciens ne bougent pas.
     */
    private static String folder(Book book) {
        String name = FOLDER_SEPARATORS.matcher(book.name()).replaceAll("_");
        name = FOLDER_FORBIDDEN.matcher(name).replaceAll("").replaceAll("\\s+", " ").strip().replaceAll("^[. ]+", "");
        return (name.isEmpty() ? "Comptabilité" : name) + " (" + book.id() + ")";
    }

    /** Début des libellés de l'Historique pour cette comptabilité (absente : la principale), qui doit exister (404). */
    String prefix(Long bookId) {
        return book(bookId).prefix();
    }

    /** La comptabilité existe : toujours la principale (sans identifiant), une comptabilité à part tant qu'elle n'est pas supprimée. */
    boolean bookExists(Long bookId) {
        return bookId == null || exists("SELECT COUNT(*) FROM accounting_books WHERE id = ?", bookId);
    }

    /** Le compte existe encore (il a pu partir avec sa comptabilité). */
    boolean accountExists(long accountId) {
        return exists("SELECT COUNT(*) FROM accounting_accounts WHERE id = ?", accountId);
    }

    boolean categoryExists(long categoryId) {
        return exists("SELECT COUNT(*) FROM accounting_categories WHERE id = ?", categoryId);
    }

    boolean eventExists(long eventId) {
        return exists("SELECT COUNT(*) FROM association_events WHERE id = ?", eventId);
    }

    boolean scopeExists(long scopeId) {
        return exists("SELECT COUNT(*) FROM accounting_scopes WHERE id = ?", scopeId);
    }

    /** Ce code est celui d'un mode de paiement d'origine, ou d'un mode ajouté qui existe encore. */
    boolean modeExists(String code) {
        return PAYMENT_MODES.contains(code) || (code != null && ADDED_MODE.matcher(code).matches()
                && exists("SELECT COUNT(*) FROM accounting_payment_modes WHERE id = ?", Long.parseLong(code.substring(1))));
    }

    /** Une écriture au moins, de n'importe quelle comptabilité, porte ce mode de paiement ajouté. */
    boolean modeUsed(long modeId) {
        return exists("SELECT COUNT(*) FROM accounting_entries WHERE payment_mode = ?", "M" + modeId);
    }

    /** Comptabilité d'un compte ; null : la principale, ou compte inconnu (voir {@link #accountExists}). */
    Long bookOfAccount(long accountId) {
        return jdbc.query("SELECT book_id FROM accounting_accounts WHERE id = ?", (rs, i) -> rs.getObject("book_id", Long.class), accountId)
                .stream().filter(Objects::nonNull).findFirst().orElse(null);
    }

    /** Comptabilité d'une écriture (celle de son compte) ; null : la principale, ou écriture inconnue. */
    Long bookOfEntry(long entryId) {
        return jdbc.query("SELECT a.book_id FROM accounting_entries e JOIN accounting_accounts a ON a.id = e.account_id WHERE e.id = ?",
                (rs, i) -> rs.getObject("book_id", Long.class), entryId).stream().filter(Objects::nonNull).findFirst().orElse(null);
    }

    /** Une écriture à cette date peut être saisie ou modifiée : un exercice ouvert la contient. */
    static boolean writable(List<Exercise> exercises, LocalDate date) {
        try {
            requireOpen(exercises, date);
            return true;
        } catch (AccountingClosedException | IllegalArgumentException e) {
            return false;
        }
    }

    /** Date d'une écriture ; null si elle n'existe pas. */
    LocalDate entryDate(long entryId) {
        return day(jdbc.queryForObject("SELECT MAX(entry_date) FROM accounting_entries WHERE id = ?", Date.class, entryId));
    }

    /** Une écriture au moins de cette comptabilité (absente : la principale) est datée de ce jour ou après. */
    boolean hasEntriesFrom(Long bookId, LocalDate start) {
        return exists("SELECT COUNT(*) FROM accounting_entries WHERE entry_date >= ? AND " + ENTRIES_IN_BOOK,
                Date.valueOf(start), bookId == null ? 0L : bookId);
    }

    /**
     * Dépenses en attente ou en cours de cette comptabilité (absente : la principale) datées de cette période, fin
     * exclue : celles qu'un exercice clos ne peut pas garder.
     */
    int pendingBetween(Long bookId, LocalDate start, LocalDate end) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM accounting_entries WHERE pending IS NOT NULL AND entry_date >= ? "
                + "AND entry_date < ? AND " + ENTRIES_IN_BOOK, Integer.class, Date.valueOf(start), Date.valueOf(end), bookId == null ? 0L : bookId);
        return n == null ? 0 : n;
    }

    /** Deux soldes de départ tels qu'ils sont en base (chiffrés, ou absents : zéro) portent le même montant. */
    boolean sameOpening(String stored, String other) {
        return money(stored).compareTo(money(other)) == 0;
    }

    /** Exercice ouvert qui contient cette date ; sinon le refus, qui dit quoi faire. */
    private static Exercise requireOpen(List<Exercise> exercises, LocalDate date) {
        if (exercises.isEmpty()) {
            throw new AccountingClosedException("Ouvrez d'abord un exercice pour saisir des écritures");
        }
        Exercise first = exercises.get(0);
        if (date.isBefore(first.start())) {
            throw new IllegalArgumentException("Cette date précède le premier exercice, qui commence le " + DAY.format(first.start()));
        }
        Exercise last = exercises.get(exercises.size() - 1);
        Exercise holder = exercises.stream().filter(x -> x.holds(date)).findFirst().orElse(null);
        if (holder == null) {
            throw new AccountingClosedException("L'exercice « " + last.label() + " » est clos depuis le " + DAY.format(last.end())
                    + " : ouvrez l'exercice suivant pour saisir à cette date");
        }
        if (holder.closed()) {
            throw new AccountingClosedException("L'exercice « " + holder.label() + " » est clos : ses écritures ne se modifient plus");
        }
        return holder;
    }

    // ===== Écritures =====

    public void createEntry(Long bookId, EntryPayload payload) {
        Book book = book(bookId);
        Clean c = clean(payload);
        changeLog.record(book.prefix() + "ajout " + noun(c.kind()), () -> {
            requireOpen(exercises(book), c.date());
            requireReferences(book, c);
            if (c.gym() && !gymSection(book)) {
                throw new IllegalArgumentException(NO_GYM_SECTION);
            }
            insertEntry(c);
        });
    }

    /**
     * Remplace l'écriture. Son exercice d'origine et celui de sa nouvelle date doivent être ouverts. Un chèque remis et
     * une remise gardent leur montant, leurs comptes et leur type (le total de la remise est celui de ses chèques).
     */
    public void updateEntry(Long bookId, long id, EntryPayload payload) {
        Book book = book(bookId);
        Entry existing = entry(book, id);
        Clean c = clean(payload);
        changeLog.record(book.prefix() + "modification " + noun(existing.kind()), () -> {
            Entry current = entry(book, id);
            List<Exercise> exercises = exercises(book);
            requireOpen(exercises, current.date());
            requireOpen(exercises, c.date());
            requireReferences(book, c);
            // Une écriture déjà rattachée à la « Section Gym » le reste tant qu'on ne l'en détache pas
            if (c.gym() && !current.gym() && !gymSection(book)) {
                throw new IllegalArgumentException(NO_GYM_SECTION);
            }
            Date lastCheque = jdbc.queryForObject("SELECT MAX(entry_date) FROM accounting_entries WHERE deposit_id = ?", Date.class, id);
            boolean sameMoney = c.kind().equals(current.kind()) && c.accountId() == current.accountId()
                    && Objects.equals(c.toAccountId(), current.toAccountId()) && c.amount().compareTo(current.amount()) == 0;
            if (current.depositId() != null) {
                if (!sameMoney) {
                    throw new IllegalArgumentException("Ce chèque fait partie d'une remise : son montant, son compte et son type ne se modifient plus");
                }
                Date deposited = jdbc.queryForObject("SELECT MAX(entry_date) FROM accounting_entries WHERE id = ?", Date.class, current.depositId());
                if (deposited != null && c.date().isAfter(deposited.toLocalDate())) {
                    throw new IllegalArgumentException("Ce chèque a été remis le " + DAY.format(deposited.toLocalDate()) + " : il ne peut pas être daté après");
                }
            }
            if (lastCheque != null) {
                if (!sameMoney) {
                    throw new IllegalArgumentException("Le montant et les comptes d'une remise de chèques ne se modifient pas : supprimez-la pour la refaire");
                }
                if (c.date().isBefore(lastCheque.toLocalDate())) {
                    throw new IllegalArgumentException("Une remise ne peut pas précéder la réception d'un de ses chèques");
                }
            }
            boolean reconciled = c.reconciled() == null ? current.reconciled() : c.reconciled();
            if (c.pending() != null && reconciled) {
                throw new IllegalArgumentException(PENDING_POINTED);
            }
            jdbc.update("UPDATE accounting_entries SET entry_date = ?, kind = ?, account_id = ?, to_account_id = ?, nature_id = ?, event_id = ?, "
                    + "gym = ?, scope_id = ?, payment_mode = ?, pending = ?, reconciled = ?, updated_at = ?, updated_by = ? WHERE id = ?",
                    Date.valueOf(c.date()), c.kind(), c.accountId(), c.toAccountId(), c.natureId(), c.eventId(), c.gym(), c.scopeId(), c.mode(),
                    c.pending(), reconciled, now(), actor(), id);
            // Seules les valeurs qui changent sont rechiffrées : un chiffrement donne chaque fois une autre valeur, que
            // l'Historique prendrait pour une modification
            if (c.amount().compareTo(current.amount()) != 0) {
                encrypt(id, "amount_enc", c.amount().toPlainString());
            }
            if (!Objects.equals(c.label(), clear(current.labelEnc()))) {
                encrypt(id, "label_enc", c.label());
            }
            if (!Objects.equals(c.party(), clear(current.partyEnc()))) {
                encrypt(id, "party_enc", c.party());
            }
            if (!Objects.equals(c.reference(), clear(current.referenceEnc()))) {
                encrypt(id, "reference_enc", c.reference());
            }
        });
    }

    /** @param column colonne chiffrée d'une écriture (constante de cette classe) */
    private void encrypt(long entryId, String column, String clear) {
        jdbc.update("UPDATE accounting_entries SET " + column + " = ? WHERE id = ?", cipher.encryptRequired(clear), entryId);
    }

    /** Pointage (la ligne figure sur le relevé) : permis même dans un exercice clos ; jamais pour une dépense en attente. */
    public void setReconciled(Long bookId, long id, Boolean reconciled) {
        Book book = book(bookId);
        entry(book, id);
        if (reconciled == null) {
            throw new IllegalArgumentException("Pointage incorrect");
        }
        changeLog.record(book.prefix() + (reconciled ? "écriture pointée" : "pointage retiré"), () -> {
            if (reconciled && entry(book, id).pending() != null) {
                throw new IllegalArgumentException(PENDING_POINTED);
            }
            jdbc.update("UPDATE accounting_entries SET reconciled = ? WHERE id = ?", reconciled, id);
        });
    }

    /** Supprime une écriture d'un exercice ouvert. Un chèque remis ne se supprime pas ; supprimer une remise libère ses chèques. */
    public void deleteEntry(Long bookId, long id) {
        Book book = book(bookId);
        Entry existing = entry(book, id);
        boolean deposit = isDeposit(id);
        changeLog.record(book.prefix() + (deposit ? "suppression d'une remise de chèques" : "suppression " + noun(existing.kind())), () -> {
            Entry current = entry(book, id);
            requireOpen(exercises(book), current.date());
            if (current.depositId() != null) {
                throw new IllegalArgumentException("Ce chèque a été remis à la banque : supprimez d'abord la remise");
            }
            // Les chèques redeviennent « à déposer », même ceux d'un exercice clos (seul leur lien change)
            jdbc.update("UPDATE accounting_entries SET deposit_id = NULL WHERE deposit_id = ?", id);
            jdbc.update("DELETE FROM accounting_entries WHERE id = ?", id);
        });
    }

    // ===== Plusieurs écritures d'un geste =====

    /** Rattachement demandé pour un lot : la Gym, un événement, un rattachement ajouté — ou aucun (fonctionnement général). */
    private record Rescope(boolean gym, Long eventId, Long scopeId) {}

    /**
     * Change, pour plusieurs écritures à la fois, ce qui les classe : rattachement, nature, mode de paiement, compte,
     * état, pointage. Date, montant, libellé, tiers et référence restent propres à chacune. <b>Tout ou rien</b> : les
     * contrôles sont ceux de la modification d'une écriture, refaits pour chacune sous le verrou de l'Historique, et le
     * refus nomme celle qui l'a causé. Une seule action de l'Historique ; seules les écritures dont une valeur change
     * sont réécrites.
     * <ul>
     *   <li>un mouvement entre comptes n'accepte en lot que le pointage ;</li>
     *   <li>hors d'un exercice ouvert, seul le pointage se modifie ;</li>
     *   <li>un chèque remis à la banque garde son compte ; seule une dépense peut être en attente ou en cours, et elle
     *       ne se pointe pas.</li>
     * </ul>
     */
    public void updateEntries(Long bookId, BulkPayload payload) {
        Book book = book(bookId);
        List<Long> ids = bulkIds(payload == null ? null : payload.ids());
        Rescope scope = payload.scope() == null ? null : rescope(payload.scope());
        boolean natureGiven = payload.categoryId() != null;
        if (natureGiven && payload.categoryId() < 0) {
            throw new IllegalArgumentException("Nature inconnue dans cette comptabilité");
        }
        Long nature = natureGiven && payload.categoryId() != 0 ? payload.categoryId() : null;
        boolean modeGiven = payload.paymentMode() != null;
        String mode = modeGiven && !payload.paymentMode().isBlank() ? payload.paymentMode() : null;
        if (mode != null && !PAYMENT_MODES.contains(mode) && !ADDED_MODE.matcher(mode).matches()) {
            throw new IllegalArgumentException("Mode de paiement inconnu");
        }
        boolean pendingGiven = payload.pending() != null;
        String pending = pendingGiven && !payload.pending().isBlank() ? payload.pending() : null;
        if (pending != null && !PENDING_STATES.contains(pending)) {
            throw new IllegalArgumentException("État inconnu");
        }
        Boolean point = payload.reconciled();
        if (pending != null && Boolean.TRUE.equals(point)) {
            throw new IllegalArgumentException(PENDING_POINTED);
        }
        Long account = payload.accountId();
        boolean classifies = scope != null || natureGiven || modeGiven || account != null || pendingGiven;
        if (!classifies && point == null) {
            throw new IllegalArgumentException("Aucun changement demandé");
        }
        changeLog.record(book.prefix() + (ids.size() == 1 ? "modification d'une écriture" : "modification de " + ids.size() + " écritures"), () -> {
            // Ce que le lot cite : de cette comptabilité, et existant — vérifié une fois, sous le verrou
            if (account != null && !exists("SELECT COUNT(*) FROM accounting_accounts WHERE id = ? AND " + IN_BOOK, account, book.id())) {
                throw new IllegalArgumentException("Compte inconnu dans cette comptabilité");
            }
            if (nature != null && !exists("SELECT COUNT(*) FROM accounting_categories WHERE id = ? AND " + IN_BOOK, nature, book.id())) {
                throw new IllegalArgumentException("Nature inconnue dans cette comptabilité");
            }
            if (scope != null && scope.eventId() != null && !eventExists(scope.eventId())) {
                throw new IllegalArgumentException("Événement inconnu");
            }
            if (scope != null && scope.scopeId() != null
                    && !exists("SELECT COUNT(*) FROM accounting_scopes WHERE id = ? AND gym = FALSE AND " + IN_BOOK, scope.scopeId(), book.id())) {
                throw new IllegalArgumentException("Rattachement inconnu dans cette comptabilité");
            }
            if (mode != null && !modeExists(mode)) {
                throw new IllegalArgumentException("Mode de paiement inconnu");
            }
            Map<Long, Entry> known = known(book);
            List<Exercise> exercises = exercises(book);
            boolean gymSection = gymSection(book);
            Timestamp now = now();
            String actor = actor();
            LocalDate today = today();
            for (Long id : ids) {
                Entry current = chosen(known, id);
                try {
                    if (classifies) {
                        if (TRANSFER.equals(current.kind())) {
                            throw new IllegalArgumentException("Un mouvement entre comptes ne se modifie pas en lot, sauf son pointage");
                        }
                        requireOpen(exercises, current.date());
                    }
                    boolean gym = scope == null ? current.gym() : scope.gym();
                    // Une écriture déjà rattachée à la « Section Gym » le reste tant qu'on ne l'en détache pas
                    if (gym && !current.gym() && !gymSection) {
                        throw new IllegalArgumentException(NO_GYM_SECTION);
                    }
                    Long eventId = scope == null ? current.eventId() : scope.eventId();
                    Long scopeId = scope == null ? current.scopeId() : scope.scopeId();
                    Long natureId = natureGiven ? nature : current.natureId();
                    String newMode = modeGiven ? mode : current.mode();
                    long accountId = account == null ? current.accountId() : account;
                    if (accountId != current.accountId() && current.depositId() != null) {
                        throw new IllegalArgumentException("Ce chèque a été remis à la banque : son compte ne se modifie plus");
                    }
                    if (pending != null && !EXPENSE.equals(current.kind())) {
                        throw new IllegalArgumentException("Seule une dépense peut être en attente ou en cours");
                    }
                    // « Définitive » demandée pour une recette : elle l'est déjà
                    String newPending = pendingGiven ? pending : current.pending();
                    // Seule une dépense pas encore définitive se date dans le futur (requireDatable) ; le lot ne change pas les dates
                    if (newPending == null && current.pending() != null && current.date().isAfter(today)) {
                        throw new IllegalArgumentException("Datée dans le futur, elle ne peut pas devenir définitive (changez d'abord sa date)");
                    }
                    boolean reconciled = point == null ? current.reconciled() : point;
                    if (newPending != null && reconciled) {
                        throw new IllegalArgumentException(Boolean.TRUE.equals(point) ? PENDING_POINTED
                                : "Cette dépense est pointée : retirez son pointage pour la mettre en attente ou en cours");
                    }
                    boolean changed = gym != current.gym() || !Objects.equals(eventId, current.eventId()) || !Objects.equals(scopeId, current.scopeId())
                            || !Objects.equals(natureId, current.natureId()) || !Objects.equals(newMode, current.mode())
                            || accountId != current.accountId() || !Objects.equals(newPending, current.pending());
                    if (changed) {
                        jdbc.update("UPDATE accounting_entries SET account_id = ?, nature_id = ?, event_id = ?, gym = ?, scope_id = ?, payment_mode = ?, "
                                + "pending = ?, reconciled = ?, updated_at = ?, updated_by = ? WHERE id = ?", accountId, natureId, eventId, gym, scopeId,
                                newMode, newPending, reconciled, now, actor, id);
                    } else if (reconciled != current.reconciled()) {
                        // Pointage seul : comme pour une écriture, il ne touche à rien d'autre (il se défait même dans un exercice clos)
                        jdbc.update("UPDATE accounting_entries SET reconciled = ? WHERE id = ?", reconciled, id);
                    }
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException(refusal(current, e.getMessage(), "modifié"));
                } catch (AccountingClosedException e) {
                    throw new AccountingClosedException(refusal(current, e.getMessage(), "modifié"));
                }
            }
        });
    }

    /**
     * Supprime plusieurs écritures d'exercices ouverts, <b>toutes ou aucune</b>, en une action de l'Historique. Une
     * remise libère ses chèques, comme à l'unité ; un chèque remis ne part qu'avec sa remise (elle est alors supprimée
     * d'abord). Les justificatifs partent avec leur écriture (les fichiers restent dans leur dossier).
     */
    public void deleteEntries(Long bookId, List<Long> requested) {
        Book book = book(bookId);
        List<Long> ids = bulkIds(requested);
        changeLog.record(book.prefix() + (ids.size() == 1 ? "suppression d'une écriture" : "suppression de " + ids.size() + " écritures"), () -> {
            Map<Long, Entry> known = known(book);
            List<Exercise> exercises = exercises(book);
            Set<Long> chosen = new HashSet<>(ids);
            for (Long id : ids) {
                Entry current = chosen(known, id);
                try {
                    requireOpen(exercises, current.date());
                    if (current.depositId() != null && !chosen.contains(current.depositId())) {
                        throw new IllegalArgumentException("Ce chèque a été remis à la banque : cochez aussi sa remise, ou supprimez-la d'abord");
                    }
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException(refusal(current, e.getMessage(), "supprimé"));
                } catch (AccountingClosedException e) {
                    throw new AccountingClosedException(refusal(current, e.getMessage(), "supprimé"));
                }
            }
            // Les chèques d'une remise supprimée redeviennent « à déposer », même ceux d'un exercice clos (seul leur lien change)
            for (Long id : ids) {
                jdbc.update("UPDATE accounting_entries SET deposit_id = NULL WHERE deposit_id = ?", id);
            }
            for (Long id : ids) {
                jdbc.update("DELETE FROM accounting_entries WHERE id = ?", id);
            }
        });
    }

    /** Écritures d'un lot : au moins une, {@value #MAX_BULK} au plus, chacune citée une fois. */
    private static List<Long> bulkIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new IllegalArgumentException("Aucune écriture choisie");
        }
        if (ids.size() > MAX_BULK) {
            throw new IllegalArgumentException("Trop d'écritures à la fois (" + MAX_BULK + " au plus)");
        }
        if (ids.contains(null) || new HashSet<>(ids).size() != ids.size()) {
            throw new IllegalArgumentException("Liste d'écritures incorrecte");
        }
        return List.copyOf(ids);
    }

    private static Rescope rescope(String key) {
        if ("general".equals(key)) {
            return new Rescope(false, null, null);
        }
        if ("gym".equals(key)) {
            return new Rescope(true, null, null);
        }
        Matcher parts = SCOPE_KEY.matcher(key);
        if (!parts.matches()) {
            throw new IllegalArgumentException("Rattachement inconnu");
        }
        long id = Long.parseLong(parts.group(2));
        return "scope".equals(parts.group(1)) ? new Rescope(false, null, id) : new Rescope(false, id, null);
    }

    /** Écritures de cette comptabilité, par identifiant : lues une fois pour tout un lot. */
    private Map<Long, Entry> known(Book book) {
        Map<Long, Entry> known = new HashMap<>();
        entries(book).forEach(e -> known.put(e.id(), e));
        return known;
    }

    /** Écriture d'un lot ; celle d'une autre comptabilité est introuvable, comme à l'unité. */
    private static Entry chosen(Map<Long, Entry> known, Long id) {
        Entry entry = known.get(id);
        if (entry == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Écriture introuvable");
        }
        return entry;
    }

    /**
     * Refus d'un lot : il nomme l'écriture en cause — par sa date et son libellé, dit à qui tient la comptabilité, dans
     * la seule réponse à sa demande (jamais dans l'Historique ni dans un journal) — et dit que rien n'a été fait.
     *
     * @param done « modifié » ou « supprimé »
     */
    private String refusal(Entry entry, String reason, String done) {
        String label = clear(entry.labelEnc());
        String shown = label == null ? "" : label.codePointCount(0, label.length()) <= 60 ? label
                : label.substring(0, label.offsetByCodePoints(0, 60)) + "…";
        String why = reason == null || reason.isEmpty() ? "" : Character.toLowerCase(reason.charAt(0)) + reason.substring(1);
        return "Écriture du " + DAY.format(entry.date()) + " « " + shown + " » : " + (why.endsWith(".") ? why.substring(0, why.length() - 1) : why)
                + ". Rien n'a été " + done + ".";
    }

    /**
     * Remise de chèques à la banque : un mouvement du total, daté dans un exercice ouvert, du compte des chèques vers
     * le compte choisi ; chaque chèque y est lié — y compris un chèque d'un exercice clos, dont rien d'autre ne change.
     * Chèques et compte d'arrivée sont de la comptabilité de la remise.
     */
    public void deposit(Long bookId, DepositPayload payload) {
        Book book = book(bookId);
        if (payload == null || payload.date() == null) {
            throw new IllegalArgumentException("La date de la remise est obligatoire");
        }
        if (payload.date().isAfter(today())) {
            throw new IllegalArgumentException("La date ne peut pas être dans le futur");
        }
        if (payload.toAccountId() == null) {
            throw new IllegalArgumentException("Choisissez le compte qui reçoit la remise");
        }
        List<Long> ids = payload.chequeIds();
        if (ids == null || ids.isEmpty() || ids.size() > MAX_DEPOSIT || ids.contains(null) || new HashSet<>(ids).size() != ids.size()) {
            throw new IllegalArgumentException("Choisissez les chèques à remettre (" + MAX_DEPOSIT + " au plus)");
        }
        String reference = text(payload.reference(), MAX_REFERENCE, "La référence", false);
        changeLog.record(book.prefix() + "remise de chèques", () -> {
            requireOpen(exercises(book), payload.date());
            Map<Long, Account> accounts = new HashMap<>();
            accounts(book).forEach(a -> accounts.put(a.id(), a));
            Account to = accounts.get(payload.toAccountId());
            if (to == null || CHEQUES.equals(to.kind())) {
                throw new IllegalArgumentException("Une remise se fait vers un compte de la banque");
            }
            List<Entry> cheques = entries(book).stream().filter(e -> ids.contains(e.id())).toList();
            if (cheques.size() != ids.size()) {
                throw new IllegalArgumentException("Chèque introuvable");
            }
            BigDecimal total = BigDecimal.ZERO;
            for (Entry cheque : cheques) {
                Account from = accounts.get(cheque.accountId());
                if (!INCOME.equals(cheque.kind()) || from == null || !CHEQUES.equals(from.kind())) {
                    throw new IllegalArgumentException("Cette écriture n'est pas un chèque à déposer");
                }
                if (cheque.depositId() != null) {
                    throw new IllegalArgumentException("Ce chèque a déjà été remis");
                }
                if (cheque.accountId() != cheques.get(0).accountId()) {
                    throw new IllegalArgumentException("Les chèques d'une remise viennent du même compte");
                }
                if (cheque.date().isAfter(payload.date())) {
                    throw new IllegalArgumentException("Une remise ne peut pas précéder la réception d'un de ses chèques");
                }
                total = total.add(cheque.amount());
            }
            long deposit = insertEntry(new Clean(TRANSFER, payload.date(), cheques.get(0).accountId(), to.id(), null, null, false, "CHEQUE",
                    total, cheques.size() == 1 ? "Remise de 1 chèque" : "Remise de " + cheques.size() + " chèques", null, reference, null,
                    null, null));
            for (Entry cheque : cheques) {
                jdbc.update("UPDATE accounting_entries SET deposit_id = ? WHERE id = ?", deposit, cheque.id());
            }
        });
    }

    /** Mouvement auquel des chèques sont liés. */
    private boolean isDeposit(long id) {
        return exists("SELECT COUNT(*) FROM accounting_entries WHERE deposit_id = ?", id);
    }

    private static String noun(String kind) {
        return TRANSFER.equals(kind) ? "d'un mouvement entre comptes" : INCOME.equals(kind) ? "d'une recette" : "d'une dépense";
    }

    /** Vérifie et nettoie une écriture reçue ; ce qui dépend de la base (comptes, nature, événement) : {@link #requireReferences}. */
    private static Clean clean(EntryPayload p) {
        if (p == null || p.kind() == null || !ENTRY_KINDS.contains(p.kind())) {
            throw new IllegalArgumentException("Type d'écriture inconnu");
        }
        if (p.date() == null) {
            throw new IllegalArgumentException("La date est obligatoire");
        }
        if (p.accountId() == null) {
            throw new IllegalArgumentException("Le compte est obligatoire");
        }
        BigDecimal amount = p.amount();
        if (amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 2 || amount.compareTo(MAX_AMOUNT) > 0) {
            throw new IllegalArgumentException("Montant incorrect : plus de zéro, deux décimales au plus, " + MAX_AMOUNT.toPlainString() + " au plus");
        }
        String mode = p.paymentMode() == null || p.paymentMode().isBlank() ? null : p.paymentMode();
        if (mode != null && !PAYMENT_MODES.contains(mode) && !ADDED_MODE.matcher(mode).matches()) {
            throw new IllegalArgumentException("Mode de paiement inconnu");
        }
        boolean transfer = TRANSFER.equals(p.kind());
        if (transfer && (p.toAccountId() == null || p.toAccountId().equals(p.accountId()))) {
            throw new IllegalArgumentException("Un mouvement se fait entre deux comptes différents");
        }
        // Un mouvement entre comptes n'est ni une recette ni une dépense : ni nature, ni rattachement
        boolean gym = !transfer && Boolean.TRUE.equals(p.gym());
        Long event = transfer ? null : p.eventId();
        Long scope = transfer ? null : p.scopeId();
        if (gym && event != null) {
            throw new IllegalArgumentException("Une écriture concerne la Gym ou un événement, pas les deux");
        }
        if (scope != null && (gym || event != null)) {
            throw new IllegalArgumentException("Une écriture a un seul rattachement : la Gym, un événement ou un rattachement ajouté");
        }
        // Pas encore définitive : seulement une dépense, qui ne figure alors sur aucun relevé
        String pending = p.pending() == null || p.pending().isBlank() ? null : p.pending();
        if (pending != null && !PENDING_STATES.contains(pending)) {
            throw new IllegalArgumentException("État inconnu");
        }
        if (pending != null && !EXPENSE.equals(p.kind())) {
            throw new IllegalArgumentException("Seule une dépense peut être en attente ou en cours");
        }
        if (pending != null && Boolean.TRUE.equals(p.reconciled())) {
            throw new IllegalArgumentException(PENDING_POINTED);
        }
        requireDatable(p.date(), pending);
        return new Clean(p.kind(), p.date(), p.accountId(), transfer ? p.toAccountId() : null, transfer ? null : p.categoryId(), event, gym,
                mode, amount.setScale(2), text(p.label(), MAX_LABEL, "Le libellé", true), text(p.party(), MAX_PARTY, "Le tiers", false),
                text(p.reference(), MAX_REFERENCE, "La référence", false), p.reconciled(), scope, pending);
    }

    /**
     * Aucune date future — sauf pour une dépense pas encore définitive (devis accepté, commande en route) : elle n'est
     * comptée nulle part, et un exercice ne se clôt qu'à une date passée, donc jamais sur elle. Pas au-delà de
     * {@link #MAX_PENDING_YEARS} ans : les dates restent bornées des deux côtés (le premier exercice, cette limite).
     */
    private static void requireDatable(LocalDate date, String pending) {
        LocalDate today = today();
        if (!date.isAfter(today)) {
            return;
        }
        if (pending == null) {
            throw new IllegalArgumentException(FUTURE_DATE);
        }
        LocalDate limit = today.plusYears(MAX_PENDING_YEARS);
        if (date.isAfter(limit)) {
            throw new IllegalArgumentException("Une dépense en attente ou en cours ne se date pas à plus de cinq ans : le " + DAY.format(limit)
                    + " au plus tard");
        }
    }

    /** Comptes, nature et rattachement ajouté d'une écriture : ceux de sa comptabilité, jamais ceux d'une autre ; mode de paiement : connu. */
    private void requireReferences(Book book, Clean c) {
        Set<Long> accounts = new HashSet<>(jdbc.queryForList("SELECT id FROM accounting_accounts WHERE " + IN_BOOK, Long.class, book.id()));
        if (!accounts.contains(c.accountId()) || (c.toAccountId() != null && !accounts.contains(c.toAccountId()))) {
            throw new IllegalArgumentException("Compte inconnu dans cette comptabilité");
        }
        if (c.natureId() != null && !exists("SELECT COUNT(*) FROM accounting_categories WHERE id = ? AND " + IN_BOOK, c.natureId(), book.id())) {
            throw new IllegalArgumentException("Nature inconnue dans cette comptabilité");
        }
        if (c.eventId() != null && !exists("SELECT COUNT(*) FROM association_events WHERE id = ?", c.eventId())) {
            throw new IllegalArgumentException("Événement inconnu");
        }
        if (c.mode() != null && !modeExists(c.mode())) {
            throw new IllegalArgumentException("Mode de paiement inconnu");
        }
        // La ligne des réglages de la « Section Gym » ne se choisit pas : ses écritures portent la marque « gym »
        if (c.scopeId() != null
                && !exists("SELECT COUNT(*) FROM accounting_scopes WHERE id = ? AND gym = FALSE AND " + IN_BOOK, c.scopeId(), book.id())) {
            throw new IllegalArgumentException("Rattachement inconnu dans cette comptabilité");
        }
    }

    private long insertEntry(Clean c) {
        Timestamp now = now();
        String actor = actor();
        return insert("INSERT INTO accounting_entries (entry_date, kind, account_id, to_account_id, nature_id, event_id, gym, scope_id, payment_mode, "
                + "pending, amount_enc, label_enc, party_enc, reference_enc, reconciled, created_at, created_by, updated_at, updated_by) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", Date.valueOf(c.date()), c.kind(), c.accountId(), c.toAccountId(),
                c.natureId(), c.eventId(), c.gym(), c.scopeId(), c.mode(), c.pending(), cipher.encryptRequired(c.amount().toPlainString()),
                cipher.encryptRequired(c.label()), cipher.encryptRequired(c.party()), cipher.encryptRequired(c.reference()),
                Boolean.TRUE.equals(c.reconciled()), now, actor, now, actor);
    }

    // ===== Lectures en base =====

    List<Account> accounts(Book book) {
        return jdbc.query("SELECT id, name, kind, opening_enc, display_order, counted_in_id FROM accounting_accounts WHERE " + IN_BOOK
                        + " ORDER BY display_order, id",
                (rs, i) -> {
                    // (wasNull() vaut pour la dernière colonne lue : à interroger aussitôt)
                    long stored = rs.getLong("counted_in_id");
                    Long countedIn = rs.wasNull() ? null : stored;
                    return new Account(rs.getLong("id"), rs.getString("name"), rs.getString("kind"), rs.getInt("display_order"),
                            money(rs.getString("opening_enc")), countedIn);
                }, book.id());
    }

    /** Compte de cette comptabilité ; celui d'une autre est introuvable. */
    private Account account(Book book, long id) {
        return accounts(book).stream().filter(a -> a.id() == id).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Compte introuvable"));
    }

    List<Category> categories(Book book) {
        return jdbc.query("SELECT id, name, display_order FROM accounting_categories WHERE " + IN_BOOK + " ORDER BY display_order, id",
                (rs, i) -> new Category(rs.getLong("id"), rs.getString("name"), rs.getInt("display_order")), book.id());
    }

    private Category category(Book book, long id) {
        return categories(book).stream().filter(c -> c.id() == id).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Nature introuvable"));
    }

    /** Rattachements d'une comptabilité, dans l'ordre choisi ; dans la principale, la ligne de la « Section Gym » en fait partie. */
    List<Scope> scopes(Book book) {
        return jdbc.query("SELECT id, name, display_order, gym, tracked, opening_enc FROM accounting_scopes WHERE " + IN_BOOK
                        + " ORDER BY display_order, id",
                (rs, i) -> new Scope(rs.getLong("id"), rs.getString("name"), rs.getInt("display_order"), rs.getBoolean("gym"),
                        rs.getBoolean("tracked"), money(rs.getString("opening_enc"))), book.id());
    }

    private List<Exercise> exercises(Book book) {
        return exercises(book.column());
    }

    /**
     * Exercices d'une comptabilité (absente : la principale), du plus ancien au plus récent. Un exercice s'arrête où
     * commence le suivant : c'est cette date qui est rendue comme sa fin, quoi que porte sa ligne (une annulation dans
     * l'Historique peut la laisser vide) — deux exercices d'une comptabilité ne se chevauchent donc jamais, et chaque
     * écriture n'appartient qu'à un seul. Le dernier n'a de fin que s'il est clos.
     */
    List<Exercise> exercises(Long bookId) {
        List<Exercise> stored = jdbc.query("SELECT id, label, start_date, end_date, closed, updated_at, updated_by FROM accounting_exercises "
                + "WHERE " + IN_BOOK + " ORDER BY start_date, id", (rs, i) -> new Exercise(rs.getLong("id"), rs.getString("label"),
                rs.getDate("start_date").toLocalDate(), day(rs.getDate("end_date")), rs.getBoolean("closed"),
                time(rs.getTimestamp("updated_at")), rs.getString("updated_by")), bookId == null ? 0L : bookId);
        List<Exercise> exercises = new ArrayList<>();
        for (int i = 0; i < stored.size(); i++) {
            Exercise x = stored.get(i);
            // Le dernier, s'il est ouvert, n'a pas de fin (rouvert, puis l'exercice qui le suivait supprimé)
            exercises.add(i + 1 < stored.size() ? x.endingAt(stored.get(i + 1).start()) : x.closed() ? x : x.endingAt(null));
        }
        return exercises;
    }

    private static final String ENTRY_COLUMNS = "id, entry_date, kind, account_id, to_account_id, nature_id, event_id, gym, payment_mode, "
            + "amount_enc, label_enc, party_enc, reference_enc, reconciled, deposit_id, updated_at, updated_by, scope_id, pending";

    /** Toutes les écritures d'une comptabilité, de la plus récente à la plus ancienne. */
    List<Entry> entries(Book book) {
        return jdbc.query("SELECT " + ENTRY_COLUMNS + " FROM accounting_entries WHERE " + ENTRIES_IN_BOOK
                + " ORDER BY entry_date DESC, id DESC", this::entryOf, book.id());
    }

    /** Écriture de cette comptabilité ; celle d'une autre est introuvable. */
    private Entry entry(Book book, long id) {
        return jdbc.query("SELECT " + ENTRY_COLUMNS + " FROM accounting_entries WHERE id = ? AND " + ENTRIES_IN_BOOK,
                        this::entryOf, id, book.id()).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Écriture introuvable"));
    }

    private Entry entryOf(ResultSet rs, int row) throws SQLException {
        return new Entry(rs.getLong("id"), rs.getDate("entry_date").toLocalDate(), rs.getString("kind"), rs.getLong("account_id"),
                rs.getObject("to_account_id", Long.class), rs.getObject("nature_id", Long.class), rs.getObject("event_id", Long.class),
                rs.getBoolean("gym"), rs.getString("payment_mode"), money(rs.getString("amount_enc")),
                rs.getString("label_enc"), rs.getString("party_enc"), rs.getString("reference_enc"),
                rs.getBoolean("reconciled"), rs.getObject("deposit_id", Long.class),
                time(rs.getTimestamp("updated_at")), rs.getString("updated_by"), rs.getObject("scope_id", Long.class), rs.getString("pending"));
    }

    /** Justificatifs de chaque écriture. */
    private Map<Long, List<AttachmentDto>> attachments() {
        Map<Long, List<AttachmentDto>> byEntry = new HashMap<>();
        jdbc.query("SELECT id, entry_id, file_name, content_type, file_size FROM accounting_attachments ORDER BY id", rs -> {
            byEntry.computeIfAbsent(rs.getLong("entry_id"), k -> new ArrayList<>()).add(new AttachmentDto(rs.getLong("id"),
                    rs.getString("file_name"), rs.getString("content_type"), rs.getLong("file_size")));
        });
        return byEntry;
    }

    /** Ce qui accompagne les écritures affichées : justificatifs de chacune, nombre de chèques de chaque remise. */
    private record Shown(Map<Long, List<AttachmentDto>> attachments, Map<Long, Integer> cheques) {}

    /** Écritures à afficher : leurs textes sont déchiffrés ici. */
    private List<EntryDto> dtos(List<Entry> entries, Shown with) {
        return entries.stream().map(e -> new EntryDto(e.id(), e.date(), e.kind(), e.accountId(), e.toAccountId(), e.natureId(),
                e.eventId(), e.gym(), e.mode(), e.amount(), clear(e.labelEnc()), clear(e.partyEnc()), clear(e.referenceEnc()),
                e.reconciled(), e.depositId(), with.attachments().getOrDefault(e.id(), List.of()), e.updatedAt(), e.updatedBy(),
                with.cheques().getOrDefault(e.id(), 0), e.scopeId(), e.pending())).toList();
    }

    // ===== Outils =====

    boolean exists(String countQuery, Object... values) {
        Integer n = jdbc.queryForObject(countQuery, Integer.class, values);
        return n != null && n > 0;
    }

    /** Insère une ligne et rend son identifiant. */
    long insert(String sql, Object... args) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(sql, new String[]{"id"});
            new ArgumentPreparedStatementSetter(args).setValues(statement);
            return statement;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    /** Rang suivant dans une comptabilité (table : constante de cette classe). */
    int nextOrder(String table, Book book) {
        Integer max = jdbc.queryForObject("SELECT MAX(display_order) FROM " + table + " WHERE " + IN_BOOK, Integer.class, book.id());
        return (max == null ? 0 : max) + 1;
    }

    /** Les identifiants cités d'abord, dans l'ordre donné ; les autres suivent dans leur ordre ; un inconnu est ignoré. */
    static List<Long> order(List<Long> ids, List<Long> current, String error) {
        if (ids == null || ids.isEmpty() || ids.size() > MAX_ORDERED || ids.contains(null) || new HashSet<>(ids).size() != ids.size()) {
            throw new IllegalArgumentException(error);
        }
        List<Long> wanted = new ArrayList<>(ids.stream().filter(current::contains).toList());
        current.stream().filter(id -> !wanted.contains(id)).forEach(wanted::add);
        return wanted;
    }

    /** Rangs 1, 2, 3… : seules les lignes réellement déplacées sont écrites. */
    void renumber(String table, List<Long> ids) {
        for (int i = 0; i < ids.size(); i++) {
            jdbc.update("UPDATE " + table + " SET display_order = ? WHERE id = ? AND display_order <> ?", i + 1, ids.get(i), i + 1);
        }
    }

    static String name(String raw, String missing) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(missing);
        }
        String name = raw.strip();
        if (name.length() > MAX_NAME) {
            throw new IllegalArgumentException("Nom trop long (" + MAX_NAME + " caractères au plus)");
        }
        return name;
    }

    /** Nom d'un exercice ; vide : le nom proposé, ou un refus s'il n'y en a pas. */
    private static String exerciseLabel(String raw, String suggested) {
        if (raw == null || raw.isBlank()) {
            if (suggested == null) {
                throw new IllegalArgumentException("Le nom de l'exercice est obligatoire");
            }
            return suggested;
        }
        if (raw.strip().length() > MAX_EXERCISE_LABEL) {
            throw new IllegalArgumentException("Nom trop long (" + MAX_EXERCISE_LABEL + " caractères au plus)");
        }
        return raw.strip();
    }

    /** Texte d'une écriture, nettoyé ; vide : null, ou un refus s'il est obligatoire. */
    private static String text(String raw, int max, String what, boolean required) {
        if (raw == null || raw.isBlank()) {
            if (required) {
                throw new IllegalArgumentException(what + " est obligatoire");
            }
            return null;
        }
        String value = raw.strip();
        if (value.length() > max) {
            throw new IllegalArgumentException(what + " est trop long (" + max + " caractères au plus)");
        }
        // Un texte qui se présente comme une valeur chiffrée serait pris pour telle à la relecture d'une sauvegarde
        if (PasswordCipher.isEncrypted(value)) {
            throw new IllegalArgumentException(what + " ne peut pas commencer par « " + PasswordCipher.PREFIX + " »");
        }
        return value;
    }

    /** Nom déjà porté, sans tenir compte de la casse, par un autre que {@code except}. */
    static void requireFree(List<String> names, String name, String except, String error) {
        if (names.stream().anyMatch(n -> !n.equals(except) && n.equalsIgnoreCase(name))) {
            throw new IllegalArgumentException(error);
        }
    }

    private static String accountKind(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        if (!ACCOUNT_KINDS.contains(raw)) {
            throw new IllegalArgumentException("Type de compte inconnu");
        }
        return raw;
    }

    /** Solde de départ : deux décimales au plus, négatif permis (découvert). */
    static BigDecimal balance(BigDecimal raw, BigDecimal fallback) {
        if (raw == null) {
            return fallback;
        }
        if (raw.stripTrailingZeros().scale() > 2 || raw.abs().compareTo(MAX_AMOUNT) > 0) {
            throw new IllegalArgumentException("Solde incorrect (deux décimales au plus, " + MAX_AMOUNT.toPlainString() + " au plus)");
        }
        return raw.setScale(2);
    }

    /** Montant déchiffré ; valeur absente : zéro. */
    BigDecimal money(String stored) {
        String clear = clear(stored);
        try {
            return clear == null || clear.isBlank() ? BigDecimal.ZERO.setScale(2) : new BigDecimal(clear).setScale(2);
        } catch (ArithmeticException | NumberFormatException e) {
            throw unreadable();
        }
    }

    /**
     * Valeur déchiffrée. Illisible — clé de chiffrement du serveur remplacée, valeur altérée — : un message qui le dit
     * à l'écran, plutôt qu'une erreur muette ou des montants à zéro.
     */
    private String clear(String stored) {
        try {
            return cipher.decrypt(stored);
        } catch (IllegalStateException e) {
            throw unreadable();
        }
    }

    private static IllegalArgumentException unreadable() {
        return new IllegalArgumentException("Comptabilité illisible : ses données ont été chiffrées avec une autre clé que celle de "
                + "ce serveur, ou ont été altérées. Un administrateur peut les rétablir en important une sauvegarde.");
    }

    private static BigDecimal[] zeros(int n) {
        BigDecimal[] values = new BigDecimal[n];
        Arrays.fill(values, BigDecimal.ZERO.setScale(2));
        return values;
    }

    private static void add(Map<Long, BigDecimal[]> sums, Long account, int slot, BigDecimal value) {
        BigDecimal[] s = sums.computeIfAbsent(account, k -> zeros(4));
        s[slot] = s[slot].add(value);
    }

    private static Totals totals(BigDecimal[] values) {
        return new Totals(values[0], values[1]);
    }

    static LocalDate today() {
        return LocalDate.now(PARIS);
    }

    static Timestamp now() {
        return Timestamp.valueOf(LocalDateTime.now(PARIS).withNano(0));
    }

    String actor() {
        return currentUser.current().displayName();
    }

    private static LocalDate day(Date date) {
        return date == null ? null : date.toLocalDate();
    }

    private static LocalDateTime time(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }
}
