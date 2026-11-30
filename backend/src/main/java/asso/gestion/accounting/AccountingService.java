package asso.gestion.accounting;

import asso.gestion.crypto.PasswordCipher;
import asso.gestion.history.ChangeLogService;
import asso.gestion.model.Season;
import asso.gestion.security.CurrentUserService;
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
    public static final List<String> PAYMENT_MODES = List.of("CHEQUE", "ESPECES", "VIREMENT", "CARTE", "PRELEVEMENT", "AUTRE");
    static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999.99");
    static final int MAX_NAME = 80;
    static final int MAX_EXERCISE_LABEL = 40;
    static final int MAX_LABEL = 200;
    static final int MAX_PARTY = 120;
    static final int MAX_REFERENCE = 60;
    static final int MAX_ACCOUNTS = 30;
    static final int MAX_CATEGORIES = 100;
    /** Chèques d'une même remise, au plus. */
    static final int MAX_DEPOSIT = 200;
    private static final int MAX_ORDERED = 500;
    private static final String CHEQUES = "CHEQUES";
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
     */
    public record AccountDto(Long id, String name, String kind, int displayOrder, BigDecimal openingBalance, int entryCount,
                             BigDecimal opening, BigDecimal income, BigDecimal expense, BigDecimal transfers, BigDecimal balance) {}

    public record CategoryDto(Long id, String name, int displayOrder, int entryCount) {}

    public record AttachmentDto(Long id, String name, String contentType, long size) {}

    /**
     * @param depositId   chèque reçu : la remise (mouvement vers la banque) dont il fait partie
     * @param chequeCount remise de chèques : nombre de chèques qu'elle porte, tous exercices confondus (son montant et
     *                    ses comptes ne se modifient pas) ; 0 pour toute autre écriture
     */
    public record EntryDto(Long id, LocalDate date, String kind, Long accountId, Long toAccountId, Long categoryId, Long eventId,
                           boolean gym, String paymentMode, BigDecimal amount, String label, String party, String reference,
                           boolean reconciled, Long depositId, List<AttachmentDto> attachments, LocalDateTime updatedAt,
                           String updatedBy, int chequeCount) {}

    public record Totals(BigDecimal income, BigDecimal expense) {}

    /** @param categoryId nature, ou null : écritures sans nature */
    public record CategoryTotals(Long categoryId, BigDecimal income, BigDecimal expense) {}

    public record EventTotals(Long eventId, BigDecimal income, BigDecimal expense) {}

    /** Recettes et dépenses de l'exercice (les mouvements entre comptes n'y comptent pas) : total, fonctionnement général, Gym, par nature, par événement. */
    public record Summary(Totals total, Totals general, Totals gym, List<CategoryTotals> byCategory, List<EventTotals> byEvent) {}

    /** Pour mémoire : cotisations notées payées pendant l'exercice dans les onglets Adhérents et Gym. */
    public record Reminders(BigDecimal adherentFees, BigDecimal gymPayments) {}

    /** Événement proposé dans la fenêtre d'une écriture, ou cité par une écriture affichée. */
    public record EventRef(Long id, String name, LocalDate date, String season) {}

    /**
     * Tout l'écran pour un exercice (renvoyé aussi après chaque écriture).
     *
     * @param exercises exercices, du plus récent au plus ancien
     * @param exercise  exercice affiché ; null tant qu'aucun n'a été ouvert
     * @param editable  l'exercice affiché est ouvert
     * @param canOpen   un exercice peut être ouvert (aucun, ou le dernier est clos) ; il commencerait à {@code nextStart}
     *                  (null : date libre, premier exercice) sous le nom proposé {@code nextLabel}
     * @param waiting   écritures datées après le dernier exercice clos, en attente de l'ouverture du suivant
     * @param receipts  les justificatifs peuvent être déposés (SharePoint configuré)
     * @param chequesToDeposit chèques reçus pas encore remis, exercices précédents compris ; {@code chequesIssued} : émis, non pointés
     */
    public record Overview(List<ExerciseDto> exercises, ExerciseDto exercise, boolean editable, boolean canOpen,
                           LocalDate nextStart, String nextLabel, int waiting, boolean receipts, List<AccountDto> accounts,
                           List<CategoryDto> categories, List<EntryDto> entries, List<EntryDto> chequesToDeposit,
                           List<EntryDto> chequesIssued, Summary summary, Reminders reminders, List<EventRef> events) {}

    public record AccountPayload(String name, String kind, BigDecimal openingBalance) {}

    public record NamePayload(String name) {}

    /** Glisser-déposer : identifiants dans l'ordre voulu. */
    public record OrderPayload(List<Long> ids) {}

    /** @param startDate début du premier exercice (ignorée pour les suivants : ils commencent à la clôture du précédent) */
    public record ExercisePayload(String label, LocalDate startDate) {}

    /** @param date date de l'assemblée générale : premier jour de l'exercice suivant */
    public record ClosePayload(LocalDate date) {}

    /** @param categoryId nature ; {@code gym} et {@code eventId} : l'un ou l'autre, ou aucun (fonctionnement général) */
    public record EntryPayload(String kind, LocalDate date, Long accountId, Long toAccountId, Long categoryId, Long eventId,
                               Boolean gym, String paymentMode, BigDecimal amount, String label, String party, String reference,
                               Boolean reconciled) {}

    public record ReconciledPayload(Boolean reconciled) {}

    /** Remise à la banque des chèques cochés : un mouvement du total, du compte des chèques vers {@code toAccountId}. */
    public record DepositPayload(LocalDate date, Long toAccountId, List<Long> chequeIds, String reference) {}

    private record Account(long id, String name, String kind, int order, BigDecimal opening) {}

    private record Category(long id, String name, int order) {}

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
    private record Entry(long id, LocalDate date, String kind, long accountId, Long toAccountId, Long natureId, Long eventId,
                         boolean gym, String mode, BigDecimal amount, String labelEnc, String partyEnc, String referenceEnc,
                         boolean reconciled, Long depositId, LocalDateTime updatedAt, String updatedBy) {}

    /** Écriture reçue, vérifiée et nettoyée ; {@code reconciled} absent : inchangé (faux à la création). */
    private record Clean(String kind, LocalDate date, long accountId, Long toAccountId, Long natureId, Long eventId, boolean gym,
                         String mode, BigDecimal amount, String label, String party, String reference, Boolean reconciled) {}

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final SettingsService settings;
    private final CurrentUserService currentUser;
    private final PasswordCipher cipher;
    private final ReceiptStore receipts;

    public AccountingService(JdbcTemplate jdbc, ChangeLogService changeLog, SettingsService settings,
                             CurrentUserService currentUser, PasswordCipher cipher, ReceiptStore receipts) {
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.settings = settings;
        this.currentUser = currentUser;
        this.cipher = cipher;
        this.receipts = receipts;
    }

    /**
     * Les administrateurs y entrent toujours (selon le profil affiché : en « Vue : Bureau », ils voient ce que voit le
     * bureau) ; le bureau, seulement une fois qu'un administrateur la lui a ouverte (réglage {@code accountingEnabled},
     * fermé au départ).
     */
    public boolean accessible() {
        return settings.accountingEnabled() || currentUser.current().admin();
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
    public void ensureDefaults() {
        changeLog.record("Comptabilité : comptes et natures de départ", () -> {
            if (count("accounting_accounts") + count("accounting_categories") + count("accounting_entries") > 0) {
                return;
            }
            for (int i = 0; i < DEFAULT_ACCOUNTS.size(); i++) {
                jdbc.update("INSERT INTO accounting_accounts (name, kind, display_order) VALUES (?, ?, ?)",
                        DEFAULT_ACCOUNTS.get(i)[0], DEFAULT_ACCOUNTS.get(i)[1], i + 1);
            }
            for (int i = 0; i < DEFAULT_CATEGORIES.size(); i++) {
                jdbc.update("INSERT INTO accounting_categories (name, display_order) VALUES (?, ?)", DEFAULT_CATEGORIES.get(i), i + 1);
            }
        });
    }

    // ===== Lecture d'ensemble =====

    /** @param exerciseId exercice à afficher ; absent : l'exercice ouvert le plus récent, sinon le dernier */
    public Overview overview(Long exerciseId) {
        List<Exercise> exercises = exercises();
        Exercise shown = exerciseId == null ? current(exercises) : find(exercises, exerciseId);
        Exercise last = exercises.isEmpty() ? null : exercises.get(exercises.size() - 1);
        List<Account> accounts = accounts();
        Set<Long> chequeAccounts = new HashSet<>();
        accounts.stream().filter(a -> CHEQUES.equals(a.kind())).forEach(a -> chequeAccounts.add(a.id()));

        Map<Long, BigDecimal[]> sums = new HashMap<>();   // compte → avant l'exercice, recettes, dépenses, mouvements
        Map<Long, Integer> accountUse = new HashMap<>();
        Map<Long, Integer> categoryUse = new HashMap<>();
        Map<Long, Integer> chequesOf = new HashMap<>();   // remise → nombre de ses chèques
        Map<Long, BigDecimal[]> byCategory = new LinkedHashMap<>();
        Map<Long, BigDecimal[]> byEvent = new LinkedHashMap<>();
        BigDecimal[] total = zeros(2);
        BigDecimal[] general = zeros(2);
        BigDecimal[] gym = zeros(2);
        List<Entry> inside = new ArrayList<>();
        List<Entry> toDeposit = new ArrayList<>();
        List<Entry> issued = new ArrayList<>();
        int waiting = 0;
        for (Entry e : entries()) {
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
            if (last != null && last.closed() && last.end() != null && !e.date().isBefore(last.end())) {
                waiting++;
            }
            if (shown != null && e.date().isBefore(shown.start())) {
                // Avant l'exercice : tout entre, avec son signe, dans le solde de début
                if (TRANSFER.equals(e.kind())) {
                    add(sums, e.accountId(), 0, e.amount().negate());
                    add(sums, e.toAccountId(), 0, e.amount());
                } else {
                    add(sums, e.accountId(), 0, INCOME.equals(e.kind()) ? e.amount() : e.amount().negate());
                }
            } else if (shown != null && shown.holds(e.date())) {
                inside.add(e);
                if (TRANSFER.equals(e.kind())) {
                    add(sums, e.accountId(), 3, e.amount().negate());
                    add(sums, e.toAccountId(), 3, e.amount());
                } else {
                    int side = INCOME.equals(e.kind()) ? 0 : 1;
                    add(sums, e.accountId(), side + 1, e.amount());
                    total[side] = total[side].add(e.amount());
                    BigDecimal[] part = e.gym() ? gym : e.eventId() == null ? general : byEvent.computeIfAbsent(e.eventId(), k -> zeros(2));
                    part[side] = part[side].add(e.amount());
                    BigDecimal[] nature = byCategory.computeIfAbsent(e.natureId(), k -> zeros(2));
                    nature[side] = nature[side].add(e.amount());
                }
            }
            // Chèques en attente : jusqu'à la fin de l'exercice affiché (donc tous, tant qu'il est en cours)
            if (shown == null || shown.end() == null || e.date().isBefore(shown.end())) {
                if (INCOME.equals(e.kind()) && e.depositId() == null && chequeAccounts.contains(e.accountId())) {
                    toDeposit.add(e);
                } else if (EXPENSE.equals(e.kind()) && "CHEQUE".equals(e.mode()) && !e.reconciled()) {
                    issued.add(e);
                }
            }
        }

        List<AccountDto> accountDtos = accounts.stream().map(a -> {
            BigDecimal[] s = sums.getOrDefault(a.id(), zeros(4));
            BigDecimal opening = a.opening().add(s[0]);
            return new AccountDto(a.id(), a.name(), a.kind(), a.order(), a.opening(), accountUse.getOrDefault(a.id(), 0),
                    opening, s[1], s[2], s[3], opening.add(s[1]).subtract(s[2]).add(s[3]));
        }).toList();
        List<CategoryDto> categoryDtos = categories().stream()
                .map(c -> new CategoryDto(c.id(), c.name(), c.order(), categoryUse.getOrDefault(c.id(), 0))).toList();
        Map<Long, List<AttachmentDto>> attachments = attachments();
        Shown with = new Shown(attachments, chequesOf);
        Summary summary = new Summary(totals(total), totals(general), totals(gym),
                byCategory.entrySet().stream().map(x -> new CategoryTotals(x.getKey(), x.getValue()[0], x.getValue()[1])).toList(),
                byEvent.entrySet().stream().map(x -> new EventTotals(x.getKey(), x.getValue()[0], x.getValue()[1])).toList());
        boolean canOpen = last == null || last.closed();
        LocalDate nextStart = last != null && last.closed() ? last.end() : null;
        return new Overview(exercises.reversed().stream().map(Exercise::dto).toList(), shown == null ? null : shown.dto(),
                shown != null && !shown.closed(), canOpen, nextStart,
                canOpen ? suggestedLabel(nextStart == null ? today() : nextStart) : null, canOpen ? waiting : 0, receipts.enabled(),
                accountDtos, categoryDtos, dtos(inside, with), dtos(toDeposit, with), dtos(issued, with),
                summary, reminders(shown), events(shown, List.of(inside, toDeposit, issued)));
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

    private Reminders reminders(Exercise shown) {
        if (shown == null) {
            return new Reminders(BigDecimal.ZERO, BigDecimal.ZERO);
        }
        return new Reminders(
                paidDuring("SELECT COALESCE(SUM(fee_amount), 0) FROM adherents WHERE fee_paid = TRUE", "fee_paid_at", shown),
                paidDuring("SELECT COALESCE(SUM(amount), 0) FROM gym_payments WHERE paid_on IS NOT NULL", "paid_on", shown));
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

    public void createAccount(AccountPayload payload) {
        String name = name(payload == null ? null : payload.name(), "Le nom du compte est obligatoire");
        String kind = accountKind(payload.kind(), "BANK");
        BigDecimal opening = balance(payload.openingBalance(), BigDecimal.ZERO);
        changeLog.record("Comptabilité : ajout du compte « " + name + " »", () -> {
            List<Account> accounts = accounts();
            if (accounts.size() >= MAX_ACCOUNTS) {
                throw new IllegalArgumentException("Trop de comptes (" + MAX_ACCOUNTS + " au plus)");
            }
            requireFree(accounts.stream().map(Account::name).toList(), name, null, "Un compte porte déjà ce nom");
            if (opening.signum() != 0) {
                requireOpeningsFree("L'exercice « %s » est clos : un nouveau compte commence à zéro. Créez-le sans solde de départ, "
                        + "puis enregistrez un mouvement depuis un autre compte, ou une recette");
            }
            jdbc.update("INSERT INTO accounting_accounts (name, kind, opening_enc, display_order) VALUES (?, ?, ?, ?)",
                    name, kind, cipher.encryptRequired(opening.toPlainString()), nextOrder("accounting_accounts"));
        });
    }

    /** Champs absents : inchangés. Le solde de départ ne change plus dès qu'un exercice est clos (ses soldes en dépendent). */
    public void updateAccount(long id, AccountPayload payload) {
        Account existing = account(id);
        String name = payload == null || payload.name() == null ? existing.name() : name(payload.name(), "Le nom du compte est obligatoire");
        String kind = accountKind(payload == null ? null : payload.kind(), existing.kind());
        BigDecimal opening = balance(payload == null ? null : payload.openingBalance(), existing.opening());
        changeLog.record("Comptabilité : compte « " + existing.name() + " » modifié", () -> {
            requireFree(accounts().stream().map(Account::name).toList(), name, existing.name(), "Un compte porte déjà ce nom");
            jdbc.update("UPDATE accounting_accounts SET name = ?, kind = ? WHERE id = ?", name, kind, id);
            // Rechiffré seulement s'il change : un chiffrement donne chaque fois une autre valeur, que l'Historique
            // prendrait pour une modification du solde
            if (opening.compareTo(existing.opening()) != 0) {
                requireOpeningsFree("Le solde de départ ne se modifie plus : l'exercice « %s » est clos");
                jdbc.update("UPDATE accounting_accounts SET opening_enc = ? WHERE id = ?", cipher.encryptRequired(opening.toPlainString()), id);
            }
        });
    }

    /**
     * Le solde de départ des comptes entre dans les soldes de tous les exercices : il ne bouge plus dès que l'un d'eux
     * est clos, ni par une modification, ni par l'ajout ou la suppression d'un compte qui en porte un.
     *
     * @param message refus, où « %s » reçoit le nom de l'exercice clos
     */
    private void requireOpeningsFree(String message) {
        exercises().stream().filter(Exercise::closed).findFirst().ifPresent(x -> {
            throw new AccountingClosedException(String.format(message, x.label()));
        });
    }

    public void reorderAccounts(List<Long> ids) {
        List<Long> wanted = order(ids, accounts().stream().map(Account::id).toList(), "Ordre des comptes incorrect");
        changeLog.record("Comptabilité : nouvel ordre des comptes", () -> renumber("accounting_accounts", wanted));
    }

    /** Seulement un compte qu'aucune écriture ne cite. */
    public void deleteAccount(long id) {
        Account existing = account(id);
        changeLog.record("Comptabilité : suppression du compte « " + existing.name() + " »", () -> {
            Integer used = jdbc.queryForObject("SELECT COUNT(*) FROM accounting_entries WHERE account_id = ? OR to_account_id = ?",
                    Integer.class, id, id);
            if (used != null && used > 0) {
                throw new IllegalArgumentException("Ce compte a des écritures : il ne peut pas être supprimé");
            }
            if (existing.opening().signum() != 0) {
                requireOpeningsFree("Ce compte a un solde de départ, compté dans l'exercice clos « %s » : il ne se supprime plus");
            }
            jdbc.update("DELETE FROM accounting_accounts WHERE id = ?", id);
        });
    }

    // ===== Natures =====

    public void createCategory(String rawName) {
        String name = name(rawName, "Le nom de la nature est obligatoire");
        changeLog.record("Comptabilité : ajout de la nature « " + name + " »", () -> {
            List<Category> categories = categories();
            if (categories.size() >= MAX_CATEGORIES) {
                throw new IllegalArgumentException("Trop de natures (" + MAX_CATEGORIES + " au plus)");
            }
            requireFree(categories.stream().map(Category::name).toList(), name, null, "Une nature porte déjà ce nom");
            jdbc.update("INSERT INTO accounting_categories (name, display_order) VALUES (?, ?)", name, nextOrder("accounting_categories"));
        });
    }

    public void renameCategory(long id, String rawName) {
        Category existing = category(id);
        String name = name(rawName, "Le nom de la nature est obligatoire");
        changeLog.record("Comptabilité : nature « " + existing.name() + " » renommée en « " + name + " »", () -> {
            requireFree(categories().stream().map(Category::name).toList(), name, existing.name(), "Une nature porte déjà ce nom");
            jdbc.update("UPDATE accounting_categories SET name = ? WHERE id = ?", name, id);
        });
    }

    public void reorderCategories(List<Long> ids) {
        List<Long> wanted = order(ids, categories().stream().map(Category::id).toList(), "Ordre des natures incorrect");
        changeLog.record("Comptabilité : nouvel ordre des natures", () -> renumber("accounting_categories", wanted));
    }

    /** Seulement une nature qu'aucune écriture ne porte. */
    public void deleteCategory(long id) {
        Category existing = category(id);
        changeLog.record("Comptabilité : suppression de la nature « " + existing.name() + " »", () -> {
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
    public long openExercise(ExercisePayload payload) {
        String label = exerciseLabel(payload == null ? null : payload.label(), suggestedLabel(nextStart(exercises(), payload)));
        return changeLog.record("Comptabilité : ouverture de l'exercice « " + label + " »", () -> {
            LocalDate start = nextStart(exercises(), payload);
            Timestamp now = now();
            String actor = actor();
            return insert("INSERT INTO accounting_exercises (label, start_date, closed, created_at, created_by, updated_at, updated_by) "
                    + "VALUES (?, ?, FALSE, ?, ?, ?, ?)", label, Date.valueOf(start), now, actor, now, actor);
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
    public void updateExercise(long id, ExercisePayload payload) {
        Exercise existing = find(exercises(), id);
        String label = payload == null || payload.label() == null ? existing.label() : exerciseLabel(payload.label(), null);
        LocalDate start = payload == null || payload.startDate() == null ? existing.start() : payload.startDate();
        changeLog.record("Comptabilité : exercice « " + existing.label() + " » modifié", () -> {
            List<Exercise> exercises = exercises();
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
                Date earliest = jdbc.queryForObject("SELECT MIN(entry_date) FROM accounting_entries", Date.class);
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
    public void closeExercise(long id, ClosePayload payload) {
        Exercise existing = find(exercises(), id);
        changeLog.record("Comptabilité : clôture de l'exercice « " + existing.label() + " »", () -> {
            List<Exercise> exercises = exercises();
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
            jdbc.update("UPDATE accounting_exercises SET end_date = ?, closed = TRUE, updated_at = ?, updated_by = ? WHERE id = ?",
                    Date.valueOf(end), now(), actor(), id);
        });
    }

    /** Rouvre le dernier exercice clos (administrateurs : règle de SecurityConfig). Sans exercice suivant, il redevient sans fin. */
    public void reopenExercise(long id) {
        Exercise existing = find(exercises(), id);
        changeLog.record("Comptabilité : réouverture de l'exercice « " + existing.label() + " »", () -> {
            List<Exercise> exercises = exercises();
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
    public void deleteExercise(long id) {
        Exercise existing = find(exercises(), id);
        changeLog.record("Comptabilité : suppression de l'exercice « " + existing.label() + " »", () -> {
            List<Exercise> exercises = exercises();
            Exercise current = find(exercises, id);
            if (exercises.get(exercises.size() - 1).id() != id) {
                throw new IllegalArgumentException("Seul le dernier exercice peut être supprimé");
            }
            if (current.closed()) {
                throw new IllegalArgumentException("Un exercice clos ne se supprime pas");
            }
            if (hasEntriesFrom(current.start())) {
                throw new IllegalArgumentException("Cet exercice a des écritures : il ne peut pas être supprimé");
            }
            jdbc.update("DELETE FROM accounting_exercises WHERE id = ?", id);
        });
    }

    /** Écriture d'un exercice ouvert : sa date et le début de son exercice (dossier où ranger un justificatif). */
    record Editable(LocalDate date, LocalDate exerciseStart) {}

    /** L'écriture existe (404) et son exercice est ouvert (409) : condition pour lui ajouter ou lui retirer un justificatif. */
    Editable editable(long entryId) {
        Entry entry = entry(entryId);
        return new Editable(entry.date(), requireOpen(exercises(), entry.date()).start());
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

    /** Une écriture au moins est datée de ce jour ou après. */
    boolean hasEntriesFrom(LocalDate start) {
        return exists("SELECT COUNT(*) FROM accounting_entries WHERE entry_date >= ?", Date.valueOf(start));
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

    public void createEntry(EntryPayload payload) {
        Clean c = clean(payload);
        changeLog.record("Comptabilité : ajout " + noun(c.kind()), () -> {
            requireOpen(exercises(), c.date());
            requireReferences(c);
            insertEntry(c);
        });
    }

    /**
     * Remplace l'écriture. Son exercice d'origine et celui de sa nouvelle date doivent être ouverts. Un chèque remis et
     * une remise gardent leur montant, leurs comptes et leur type (le total de la remise est celui de ses chèques).
     */
    public void updateEntry(long id, EntryPayload payload) {
        Entry existing = entry(id);
        Clean c = clean(payload);
        changeLog.record("Comptabilité : modification " + noun(existing.kind()), () -> {
            Entry current = entry(id);
            List<Exercise> exercises = exercises();
            requireOpen(exercises, current.date());
            requireOpen(exercises, c.date());
            requireReferences(c);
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
            jdbc.update("UPDATE accounting_entries SET entry_date = ?, kind = ?, account_id = ?, to_account_id = ?, nature_id = ?, event_id = ?, "
                    + "gym = ?, payment_mode = ?, reconciled = ?, updated_at = ?, updated_by = ? WHERE id = ?", Date.valueOf(c.date()), c.kind(),
                    c.accountId(), c.toAccountId(), c.natureId(), c.eventId(), c.gym(), c.mode(),
                    c.reconciled() == null ? current.reconciled() : c.reconciled(), now(), actor(), id);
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

    /** Pointage (la ligne figure sur le relevé) : permis même dans un exercice clos. */
    public void setReconciled(long id, Boolean reconciled) {
        entry(id);
        if (reconciled == null) {
            throw new IllegalArgumentException("Pointage incorrect");
        }
        changeLog.record(reconciled ? "Comptabilité : écriture pointée" : "Comptabilité : pointage retiré",
                () -> jdbc.update("UPDATE accounting_entries SET reconciled = ? WHERE id = ?", reconciled, id));
    }

    /** Supprime une écriture d'un exercice ouvert. Un chèque remis ne se supprime pas ; supprimer une remise libère ses chèques. */
    public void deleteEntry(long id) {
        Entry existing = entry(id);
        boolean deposit = isDeposit(id);
        changeLog.record(deposit ? "Comptabilité : suppression d'une remise de chèques" : "Comptabilité : suppression " + noun(existing.kind()), () -> {
            Entry current = entry(id);
            requireOpen(exercises(), current.date());
            if (current.depositId() != null) {
                throw new IllegalArgumentException("Ce chèque a été remis à la banque : supprimez d'abord la remise");
            }
            // Les chèques redeviennent « à déposer », même ceux d'un exercice clos (seul leur lien change)
            jdbc.update("UPDATE accounting_entries SET deposit_id = NULL WHERE deposit_id = ?", id);
            jdbc.update("DELETE FROM accounting_entries WHERE id = ?", id);
        });
    }

    /**
     * Remise de chèques à la banque : un mouvement du total, daté dans un exercice ouvert, du compte des chèques vers
     * le compte choisi ; chaque chèque y est lié — y compris un chèque d'un exercice clos, dont rien d'autre ne change.
     */
    public void deposit(DepositPayload payload) {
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
        changeLog.record("Comptabilité : remise de chèques", () -> {
            requireOpen(exercises(), payload.date());
            Map<Long, Account> accounts = new HashMap<>();
            accounts().forEach(a -> accounts.put(a.id(), a));
            Account to = accounts.get(payload.toAccountId());
            if (to == null || CHEQUES.equals(to.kind())) {
                throw new IllegalArgumentException("Une remise se fait vers un compte de la banque");
            }
            List<Entry> cheques = entries().stream().filter(e -> ids.contains(e.id())).toList();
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
                    total, cheques.size() == 1 ? "Remise de 1 chèque" : "Remise de " + cheques.size() + " chèques", null, reference, null));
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
        if (p.date().isAfter(today())) {
            throw new IllegalArgumentException("La date ne peut pas être dans le futur");
        }
        if (p.accountId() == null) {
            throw new IllegalArgumentException("Le compte est obligatoire");
        }
        BigDecimal amount = p.amount();
        if (amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 2 || amount.compareTo(MAX_AMOUNT) > 0) {
            throw new IllegalArgumentException("Montant incorrect : plus de zéro, deux décimales au plus, " + MAX_AMOUNT.toPlainString() + " au plus");
        }
        String mode = p.paymentMode() == null || p.paymentMode().isBlank() ? null : p.paymentMode();
        if (mode != null && !PAYMENT_MODES.contains(mode)) {
            throw new IllegalArgumentException("Mode de paiement inconnu");
        }
        boolean transfer = TRANSFER.equals(p.kind());
        if (transfer && (p.toAccountId() == null || p.toAccountId().equals(p.accountId()))) {
            throw new IllegalArgumentException("Un mouvement se fait entre deux comptes différents");
        }
        // Un mouvement entre comptes n'est ni une recette ni une dépense : ni nature, ni rattachement
        boolean gym = !transfer && Boolean.TRUE.equals(p.gym());
        Long event = transfer ? null : p.eventId();
        if (gym && event != null) {
            throw new IllegalArgumentException("Une écriture concerne la Gym ou un événement, pas les deux");
        }
        return new Clean(p.kind(), p.date(), p.accountId(), transfer ? p.toAccountId() : null, transfer ? null : p.categoryId(), event, gym,
                mode, amount.setScale(2), text(p.label(), MAX_LABEL, "Le libellé", true), text(p.party(), MAX_PARTY, "Le tiers", false),
                text(p.reference(), MAX_REFERENCE, "La référence", false), p.reconciled());
    }

    private void requireReferences(Clean c) {
        Set<Long> accounts = new HashSet<>(jdbc.queryForList("SELECT id FROM accounting_accounts", Long.class));
        if (!accounts.contains(c.accountId()) || (c.toAccountId() != null && !accounts.contains(c.toAccountId()))) {
            throw new IllegalArgumentException("Compte inconnu");
        }
        if (c.natureId() != null && !exists("SELECT COUNT(*) FROM accounting_categories WHERE id = ?", c.natureId())) {
            throw new IllegalArgumentException("Nature inconnue");
        }
        if (c.eventId() != null && !exists("SELECT COUNT(*) FROM association_events WHERE id = ?", c.eventId())) {
            throw new IllegalArgumentException("Événement inconnu");
        }
    }

    private long insertEntry(Clean c) {
        Timestamp now = now();
        String actor = actor();
        return insert("INSERT INTO accounting_entries (entry_date, kind, account_id, to_account_id, nature_id, event_id, gym, payment_mode, "
                + "amount_enc, label_enc, party_enc, reference_enc, reconciled, created_at, created_by, updated_at, updated_by) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", Date.valueOf(c.date()), c.kind(), c.accountId(), c.toAccountId(),
                c.natureId(), c.eventId(), c.gym(), c.mode(), cipher.encryptRequired(c.amount().toPlainString()), cipher.encryptRequired(c.label()),
                cipher.encryptRequired(c.party()), cipher.encryptRequired(c.reference()), Boolean.TRUE.equals(c.reconciled()), now, actor, now, actor);
    }

    // ===== Lectures en base =====

    private List<Account> accounts() {
        return jdbc.query("SELECT id, name, kind, opening_enc, display_order FROM accounting_accounts ORDER BY display_order, id",
                (rs, i) -> new Account(rs.getLong("id"), rs.getString("name"), rs.getString("kind"), rs.getInt("display_order"),
                        money(rs.getString("opening_enc"))));
    }

    private Account account(long id) {
        return accounts().stream().filter(a -> a.id() == id).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Compte introuvable"));
    }

    private List<Category> categories() {
        return jdbc.query("SELECT id, name, display_order FROM accounting_categories ORDER BY display_order, id",
                (rs, i) -> new Category(rs.getLong("id"), rs.getString("name"), rs.getInt("display_order")));
    }

    private Category category(long id) {
        return categories().stream().filter(c -> c.id() == id).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Nature introuvable"));
    }

    /**
     * Exercices, du plus ancien au plus récent. Un exercice s'arrête où commence le suivant : c'est cette date qui est
     * rendue comme sa fin, quoi que porte sa ligne (une annulation dans l'Historique peut la laisser vide) — deux
     * exercices ne se chevauchent donc jamais, et chaque écriture n'appartient qu'à un seul. Le dernier n'a de fin
     * que s'il est clos.
     */
    List<Exercise> exercises() {
        List<Exercise> stored = jdbc.query("SELECT id, label, start_date, end_date, closed, updated_at, updated_by FROM accounting_exercises "
                + "ORDER BY start_date, id", (rs, i) -> new Exercise(rs.getLong("id"), rs.getString("label"),
                rs.getDate("start_date").toLocalDate(), day(rs.getDate("end_date")), rs.getBoolean("closed"),
                time(rs.getTimestamp("updated_at")), rs.getString("updated_by")));
        List<Exercise> exercises = new ArrayList<>();
        for (int i = 0; i < stored.size(); i++) {
            Exercise x = stored.get(i);
            // Le dernier, s'il est ouvert, n'a pas de fin (rouvert, puis l'exercice qui le suivait supprimé)
            exercises.add(i + 1 < stored.size() ? x.endingAt(stored.get(i + 1).start()) : x.closed() ? x : x.endingAt(null));
        }
        return exercises;
    }

    private static final String ENTRY_COLUMNS = "id, entry_date, kind, account_id, to_account_id, nature_id, event_id, gym, payment_mode, "
            + "amount_enc, label_enc, party_enc, reference_enc, reconciled, deposit_id, updated_at, updated_by";

    /** Toutes les écritures, de la plus récente à la plus ancienne. */
    private List<Entry> entries() {
        return jdbc.query("SELECT " + ENTRY_COLUMNS + " FROM accounting_entries ORDER BY entry_date DESC, id DESC", this::entryOf);
    }

    private Entry entry(long id) {
        return jdbc.query("SELECT " + ENTRY_COLUMNS + " FROM accounting_entries WHERE id = ?", this::entryOf, id).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Écriture introuvable"));
    }

    private Entry entryOf(ResultSet rs, int row) throws SQLException {
        return new Entry(rs.getLong("id"), rs.getDate("entry_date").toLocalDate(), rs.getString("kind"), rs.getLong("account_id"),
                rs.getObject("to_account_id", Long.class), rs.getObject("nature_id", Long.class), rs.getObject("event_id", Long.class),
                rs.getBoolean("gym"), rs.getString("payment_mode"), money(rs.getString("amount_enc")),
                rs.getString("label_enc"), rs.getString("party_enc"), rs.getString("reference_enc"),
                rs.getBoolean("reconciled"), rs.getObject("deposit_id", Long.class),
                time(rs.getTimestamp("updated_at")), rs.getString("updated_by"));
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
                with.cheques().getOrDefault(e.id(), 0))).toList();
    }

    // ===== Outils =====

    /** Nombre de lignes d'une table (nom : constante de cette classe). */
    private int count(String table) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return n == null ? 0 : n;
    }

    private boolean exists(String countQuery, Object value) {
        Integer n = jdbc.queryForObject(countQuery, Integer.class, value);
        return n != null && n > 0;
    }

    /** Insère une ligne et rend son identifiant. */
    private long insert(String sql, Object... args) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(sql, new String[]{"id"});
            new ArgumentPreparedStatementSetter(args).setValues(statement);
            return statement;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    private int nextOrder(String table) {
        Integer max = jdbc.queryForObject("SELECT MAX(display_order) FROM " + table, Integer.class);
        return (max == null ? 0 : max) + 1;
    }

    /** Les identifiants cités d'abord, dans l'ordre donné ; les autres suivent dans leur ordre ; un inconnu est ignoré. */
    private static List<Long> order(List<Long> ids, List<Long> current, String error) {
        if (ids == null || ids.isEmpty() || ids.size() > MAX_ORDERED || ids.contains(null) || new HashSet<>(ids).size() != ids.size()) {
            throw new IllegalArgumentException(error);
        }
        List<Long> wanted = new ArrayList<>(ids.stream().filter(current::contains).toList());
        current.stream().filter(id -> !wanted.contains(id)).forEach(wanted::add);
        return wanted;
    }

    /** Rangs 1, 2, 3… : seules les lignes réellement déplacées sont écrites. */
    private void renumber(String table, List<Long> ids) {
        for (int i = 0; i < ids.size(); i++) {
            jdbc.update("UPDATE " + table + " SET display_order = ? WHERE id = ? AND display_order <> ?", i + 1, ids.get(i), i + 1);
        }
    }

    private static String name(String raw, String missing) {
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
    private static void requireFree(List<String> names, String name, String except, String error) {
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
    private static BigDecimal balance(BigDecimal raw, BigDecimal fallback) {
        if (raw == null) {
            return fallback;
        }
        if (raw.stripTrailingZeros().scale() > 2 || raw.abs().compareTo(MAX_AMOUNT) > 0) {
            throw new IllegalArgumentException("Solde incorrect (deux décimales au plus, " + MAX_AMOUNT.toPlainString() + " au plus)");
        }
        return raw.setScale(2);
    }

    /** Montant déchiffré ; valeur absente : zéro. */
    private BigDecimal money(String stored) {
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

    private static Timestamp now() {
        return Timestamp.valueOf(LocalDateTime.now(PARIS).withNano(0));
    }

    private String actor() {
        return currentUser.current().displayName();
    }

    private static LocalDate day(Date date) {
        return date == null ? null : date.toLocalDate();
    }

    private static LocalDateTime time(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }
}
