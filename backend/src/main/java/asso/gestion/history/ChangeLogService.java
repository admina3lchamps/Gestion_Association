package asso.gestion.history;

import asso.gestion.member.MemberIdentity;
import asso.gestion.member.ResponsiblePersonConversion;
import asso.gestion.safety.HistoryWriteGuard;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import asso.gestion.security.CurrentUserService;
import asso.gestion.service.SeasonReadOnlyException;
import asso.gestion.service.SeasonService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Historique des modifications et annulation.
 *
 * Chaque action d'écriture est exécutée via {@link #record}. Les tables métier (quelques centaines de lignes)
 * sont photographiées avant et après l'action ; seules les lignes réellement modifiées sont conservées
 * (état avant / après en JSON). Cela couvre automatiquement les effets en cascade (suppression d'un membre,
 * création d'une saison, etc.). Annuler une modification consiste à restaurer l'état "avant" de ses lignes ;
 * l'annulation est elle-même enregistrée, et peut donc être annulée à son tour.
 * <p>
 * Utilisé par tous les services qui modifient des données métier ({@code PlanningService}, {@code AdminEntryService},
 * {@code CommentService}…), qui enveloppent leurs écritures dans {@code changeLog.record("Libellé", () -> …)}.
 * Une nouvelle table métier doit être ajoutée à {@link #TABLES} (dans l'ordre des clés étrangères) pour être suivie.
 * <p>
 * Tables de l'historique : {@code change_log} (une ligne par action : date, auteur, libellé, liens d'annulation) et
 * {@code change_log_row} (une ligne par ligne métier modifiée : JSON avant / après). La consultation et l'annulation
 * sont réservées aux administrateurs (SecurityConfig, {@code /api/changes/**}) ; chaque membre annule en plus ses
 * propres actions récentes ({@link #undoOwn}, {@code /api/my-changes/**}).
 */
@Service
public class ChangeLogService {

    private static final Logger log = LoggerFactory.getLogger(ChangeLogService.class);

    /** Tables métier, des tables "parents" vers les tables "enfants" (ordre des clés étrangères). */
    static final List<String> TABLES = List.of(
            "seasons", "association_events", "members", "adherents", "admin_categories", "admin_accounts", "planning_tasks",
            "member_attendances", "user_messages", "cr_links", "cr_pins", "todo_items", "comments", "task_attachments", "note_sections",
            "note_pages", "stock_categories", "stock_references", "stock_items", "festival_references", "festival_participants",
            "festival_stock_categories", "festival_stock_items", "festival_admin_categories", "festival_admin_entries",
            "polls", "poll_options", "poll_votes",
            "gym_activities", "gym_activity_participants", "gym_activity_payments", "gym_activity_sessions",
            "gym_participants", "gym_payments", "gym_sessions", "gym_ledger_entries",
            "accounting_books", "accounting_accounts", "accounting_categories", "accounting_scopes", "accounting_payment_modes",
            "accounting_exercises", "accounting_entries", "accounting_attachments", "accounting_gym_forecast",
            "accounting_gym_salary_rates");

    /** Tables dont la modification est réservée au groupe bureau. */
    static final Set<String> BUREAU_TABLES = Set.of("seasons", "association_events", "members", "adherents",
            "admin_categories", "admin_accounts", "user_messages", "cr_links", "cr_pins", "stock_references",
            "festival_references", "festival_participants", "festival_admin_categories", "festival_admin_entries",
            "gym_activities", "gym_activity_participants", "gym_activity_payments", "gym_activity_sessions",
            "gym_participants", "gym_payments", "gym_sessions", "gym_ledger_entries",
            "accounting_books", "accounting_accounts", "accounting_categories", "accounting_scopes", "accounting_payment_modes",
            "accounting_exercises", "accounting_entries", "accounting_attachments", "accounting_gym_forecast",
            "accounting_gym_salary_rates");
    /**
     * Tables dont les lignes citent un événement sans appartenir à sa saison : la comptabilité a ses propres exercices
     * (règle d'annulation : {@code accounting.AccountingUndoRule}).
     */
    private static final Set<String> OWN_CALENDAR_TABLES = Set.of("accounting_entries");
    /** Tables dont les lignes appartiennent à la saison de leur tâche (colonne task_id). */
    private static final Set<String> TASK_CHILD_TABLES = Set.of("task_attachments");
    private static final List<String> EVENT_THRESHOLD_COLUMNS = List.of("presence_warn_pct", "presence_alert_pct");
    /** Poste au bureau d'un membre : réglé par les administrateurs seuls, annulé de même. */
    private static final List<String> MEMBER_BUREAU_COLUMNS = List.of("bureau", "bureau_function");

    /** Colonnes techniques non détaillées dans l'historique (mais bien restaurées par « Annuler »). */
    private static final Set<String> HIDDEN_COLUMNS = Set.of("updated_at", "created_at", "created_by", "name_key", "legacy_storage",
            "activity_id", "responsible_person_id", "global_responsible_person_id", "administrator_person_id",
            "created_by_username", "updated_by", "updated_by_username", "task_id", "todo_id", "admin_id",
            "poll_id", "option_id", "voter_username", "participant_id");
    /** Colonnes dont la valeur n'est jamais affichée dans l'historique (remplacée par « •••• »). */
    private static final Set<String> SECRET_COLUMNS = Set.of("password_note", "password",
            // Comptabilité : valeurs chiffrées en base, dont l'Historique ne montre rien
            "amount_enc", "label_enc", "party_enc", "reference_enc", "opening_enc", "session_rate_enc",
            "contact_enc", "notes_enc");
    /** Nombre maximal de lignes détaillées par modification dans la liste (les suivantes sont résumées). */
    private static final int MAX_DETAILS = 40;
    /** Nombre maximal de modifications renvoyées par {@link #list(int)}. */
    private static final int MAX_LIST_LIMIT = 1000;
    /** Longueur maximale du libellé enregistré (colonne change_log.label). */
    private static final int MAX_LABEL_LENGTH = 1000;
    /** Longueur maximale d'une valeur (ou d'un commentaire) affichée dans le détail d'une modification. */
    private static final int MAX_VALUE_LENGTH = 200;
    private static final int MAX_COMMENT_PREVIEW_LENGTH = 60;

    private static final String HEADER_COLUMNS =
            "id, created_at, username, display_name, label, reverted_by_id, revert_of_id";
    private static final RowMapper<ChangeHeader> HEADER_MAPPER = (rs, i) -> new ChangeHeader(
            rs.getLong("id"),
            rs.getTimestamp("created_at").toLocalDateTime(),
            rs.getString("username"),
            rs.getString("display_name"),
            rs.getString("label"),
            (Long) rs.getObject("reverted_by_id", Long.class),
            (Long) rs.getObject("revert_of_id", Long.class));

    /** Historique conservé : les 100 dernières modifications de chaque personne. */
    static final int MAX_ENTRIES_PER_USER = 100;
    /** Une modification récente n'est jamais purgée : son auteur ne peut pas l'effacer en multipliant les écritures. */
    static final int KEEP_DAYS = 30;
    /** Plafond absolu par personne, quel que soit l'âge (volume de l'Historique borné). */
    static final int HARD_MAX_ENTRIES_PER_USER = 2000;

    private static final Map<String, String> TABLE_LABELS = Map.ofEntries(
            Map.entry("seasons", "Saison"),
            Map.entry("association_events", "Événement"),
            Map.entry("members", "Membre"),
            Map.entry("adherents", "Adhérent"),
            Map.entry("contacts", "Contact"),
            Map.entry("admin_accounts", "Entrée administrative"),
            Map.entry("admin_categories", "Catégorie administrative"),
            Map.entry("planning_tasks", "Tâche"),
            Map.entry("member_attendances", "Présence"),
            Map.entry("user_messages", "Message"),
            Map.entry("cr_links", "Compte rendu"),
            Map.entry("cr_pins", "Compte rendu épinglé"),
            Map.entry("todo_items", "À faire"),
            Map.entry("comments", "Commentaire"),
            Map.entry("task_attachments", "Pièce jointe d'une tâche"),
            Map.entry("note_sections", "Section de notes"),
            Map.entry("note_pages", "Page de notes"),
            Map.entry("stock_categories", "Catégorie des stocks"),
            Map.entry("stock_references", "Lieu ou unité des stocks"),
            Map.entry("festival_references", "Association ou rôle de la fête"),
            Map.entry("festival_participants", "Participant à la fête"),
            Map.entry("festival_stock_categories", "Catégorie des stocks de la fête"),
            Map.entry("festival_stock_items", "Article de stock de la fête"),
            Map.entry("festival_admin_categories", "Catégorie administrative de la fête"),
            Map.entry("festival_admin_entries", "Fiche administrative de la fête"),
            Map.entry("stock_items", "Article de stock"),
            Map.entry("polls", "Sondage"),
            Map.entry("poll_options", "Proposition de sondage"),
            Map.entry("poll_votes", "Vote de sondage"),
            Map.entry("gym_activities", "Activité Gym"),
            Map.entry("gym_activity_participants", "Participant d'activité Gym"),
            Map.entry("gym_activity_payments", "Paiement d'activité Gym"),
            Map.entry("gym_activity_sessions", "Séance d'activité Gym"),
            Map.entry("gym_participants", "Participant Gym"),
            Map.entry("gym_payments", "Paiement Gym"),
            Map.entry("gym_sessions", "Séance de Gym"),
            Map.entry("gym_ledger_entries", "Ligne du compte Gym"),
            Map.entry("accounting_books", "Comptabilité à part"),
            Map.entry("accounting_accounts", "Compte comptable"),
            Map.entry("accounting_categories", "Nature comptable"),
            Map.entry("accounting_scopes", "Rattachement comptable"),
            Map.entry("accounting_payment_modes", "Mode de paiement"),
            Map.entry("accounting_exercises", "Exercice comptable"),
            Map.entry("accounting_entries", "Écriture comptable"),
            Map.entry("accounting_attachments", "Justificatif"),
            Map.entry("accounting_gym_forecast", "Prévision des salaires de la Gym"),
            Map.entry("accounting_gym_salary_rates", "Tarif de séance Gym"));

    private static final Map<String, String> COLUMN_LABELS = Map.ofEntries(
            Map.entry("name", "nom"),
            Map.entry("datej", "date J"),
            Map.entry("period_label", "période"),
            Map.entry("task_color", "couleur tâches"),
            Map.entry("dayjcolor", "couleur jour J"),
            Map.entry("global_responsible", "responsable global"),
            Map.entry("display_order", "ordre"),
            Map.entry("track_attendance", "suivi présence"),
            Map.entry("presence_warn_pct", "Seuil orange de présence (%)"),
            Map.entry("presence_alert_pct", "Seuil rouge de présence (%)"),
            Map.entry("inactive", "désactivé"),
            Map.entry("category", "catégorie"),
            Map.entry("subcategory", "sous-catégorie"),
            Map.entry("effective_from", "date d'effet"),
            Map.entry("category_id", "catégorie"),
            Map.entry("contact_person", "interlocuteur"),
            Map.entry("email", "email"),
            Map.entry("phone", "téléphone"),
            Map.entry("login_id", "identifiant"),
            Map.entry("password_note", "mot de passe / note"),
            Map.entry("password", "mot de passe"),
            Map.entry("owner_username", "propriétaire"),
            Map.entry("owner_name", "nom du propriétaire"),
            Map.entry("website", "site internet"),
            Map.entry("identifier", "identifiant"),
            Map.entry("administrator", "administrateur"),
            Map.entry("comment", "commentaire"),
            Map.entry("event_id", "événement"),
            Map.entry("description", "description"),
            Map.entry("offset_value", "décalage"),
            Map.entry("offset_unit", "unité"),
            Map.entry("fixed_date", "date fixe"),
            Map.entry("section_id", "section"),
            Map.entry("parent_page_id", "page parente"),
            Map.entry("color", "couleur"),
            Map.entry("status", "statut"),
            Map.entry("responsible", "responsable"),
            Map.entry("dayjtask", "jour J"),
            Map.entry("member_id", "membre"),
            Map.entry("season_id", "saison"),
            Map.entry("start_year", "année de début"),
            Map.entry("title", "titre"),
            Map.entry("body", "texte"),
            Map.entry("start_date", "début d'affichage"),
            Map.entry("end_date", "fin d'affichage"),
            Map.entry("pinned", "épinglé"),
            Map.entry("url", "lien"),
            Map.entry("meeting_date", "date de réunion"),
            Map.entry("todo_date", "date"),
            Map.entry("due_date", "à faire pour"),
            Map.entry("quantity", "quantité"),
            Map.entry("unit", "unité"),
            Map.entry("min_quantity", "seuil d'alerte"),
            Map.entry("location", "rangement"),
            Map.entry("borrowed_by", "emprunté par"),
            Map.entry("borrowed_since", "emprunté le"),
            Map.entry("notes", "notes"),
            Map.entry("poll_type", "type"),
            Map.entry("allow_multiple", "choix multiples"),
            Map.entry("closed", "clôturé"),
            Map.entry("winning_option_id", "proposition retenue"),
            Map.entry("label", "libellé"),
            Map.entry("option_date", "date proposée"),
            Map.entry("voter_name", "votant"),
            Map.entry("vote_value", "réponse"),
            Map.entry("done", "fait"),
            Map.entry("in_progress", "en cours"),
            Map.entry("last_name", "nom"),
            Map.entry("first_name", "prénom"),
            Map.entry("fee_paid", "cotisation payée"),
            Map.entry("fee_paid_at", "date de paiement"),
            Map.entry("bureau", "membre du bureau"),
            Map.entry("bureau_function", "fonction au bureau"),
            Map.entry("role", "statut"),
            Map.entry("fee_amount", "montant"),
            Map.entry("address", "adresse"),
            Map.entry("city", "commune"),
            Map.entry("birth_date", "date de naissance"),
            Map.entry("registration_form", "bulletin d'adhésion"),
            Map.entry("medical_certificate", "certificat médical"),
            Map.entry("certificate_date", "date du certificat"),
            Map.entry("fee_due", "cotisation"),
            Map.entry("insurance_amount", "assurance"),
            Map.entry("coach", "animateur"),
            Map.entry("paid_on", "payé le"),
            Map.entry("amount", "montant"),
            Map.entry("mode", "mode de paiement"),
            Map.entry("note", "remarque"),
            Map.entry("session_date", "date de la séance"),
            Map.entry("cancelled", "annulée"),
            Map.entry("entry_date", "date"),
            Map.entry("credit", "crédit"),
            Map.entry("debit", "débit"),
            Map.entry("kind", "type"),
            Map.entry("opening_enc", "solde de départ"),
            Map.entry("account_id", "compte"),
            Map.entry("to_account_id", "vers le compte"),
            Map.entry("counted_in_id", "compté dans"),
            Map.entry("nature_id", "nature"),
            Map.entry("scope_id", "rattachement"),
            Map.entry("tracked", "solde suivi"),
            Map.entry("pending", "état"),
            Map.entry("book_id", "comptabilité"),
            Map.entry("gym", "Gym"),
            Map.entry("payment_mode", "mode de paiement"),
            Map.entry("amount_enc", "montant"),
            Map.entry("label_enc", "libellé"),
            Map.entry("party_enc", "tiers"),
            Map.entry("reference_enc", "référence"),
            Map.entry("session_rate_enc", "tarif par séance"),
            Map.entry("reconciled", "pointé"),
            Map.entry("deposit_id", "remise"),
            Map.entry("entry_id", "écriture"),
            Map.entry("item_id", "fichier"),
            Map.entry("file_name", "nom du fichier"),
            Map.entry("content_type", "type de fichier"),
            Map.entry("file_size", "taille"));

    /** Libellé d'une colonne propre à une table (« table.colonne »), quand le libellé commun ne convient pas. */
    private static final Map<String, String> TABLE_COLUMN_LABELS = Map.of(
            "adherents.person_id", "membre de l'association",
            "accounting_exercises.start_date", "début",
            "accounting_exercises.end_date", "fin (assemblée générale)",
            "accounting_books.gym", "comptabilité de la Gym");

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final CurrentUserService currentUserService;
    private final SeasonService seasonService;

    @PersistenceContext
    private EntityManager entityManager;

    // Les écritures sont sérialisées : l'application est utilisée par une petite association,
    // et cela garantit que chaque entrée d'historique ne contient que ses propres changements.
    private final ReentrantLock writeLock = new ReentrantLock(true);
    private final ObjectProvider<ChangeListener> listeners;
    private final ObjectProvider<OwnUndoRule> undoRules;
    private final ObjectProvider<HistoryWriteGuard> guard;

    public ChangeLogService(JdbcTemplate jdbc,
                            NamedParameterJdbcTemplate namedJdbc,
                            TransactionTemplate transactionTemplate,
                            ObjectMapper objectMapper,
                            CurrentUserService currentUserService,
                            SeasonService seasonService,
                            ObjectProvider<ChangeListener> listeners,
                            ObjectProvider<OwnUndoRule> undoRules,
                            ObjectProvider<HistoryWriteGuard> guard) {
        this.listeners = listeners;
        this.undoRules = undoRules;
        this.guard = guard;
        this.jdbc = jdbc;
        this.namedJdbc = namedJdbc;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.currentUserService = currentUserService;
        this.seasonService = seasonService;
    }

    /** Une ligne métier modifiée : état avant (null = création) et après (null = suppression). */
    record RowChange(String table, long rowId, Map<String, Object> before, Map<String, Object> after) {
        RowChange inverse() {
            return new RowChange(table, rowId, after, before);
        }

        ChangeListener.Row asRow() {
            return new ChangeListener.Row(table, rowId, before, after);
        }
    }

    /** Résultat de l'action et identifiant de l'entrée d'historique créée (null si rien n'a changé). */
    private record Recorded<T>(T result, Long changeId) {}

    /** Ligne de la table change_log. */
    private record ChangeHeader(long id, LocalDateTime createdAt, String username, String displayName,
                                String label, Long revertedById, Long revertOfId) {}

    /**
     * Exécute une action d'écriture dans une transaction et enregistre les lignes modifiées dans l'historique.
     * Aucune entrée n'est créée si l'action ne modifie rien. Les écritures sont exécutées l'une après l'autre.
     *
     * @param label libellé affiché dans l'historique (ex. « Modification de la tâche … »)
     */
    public <T> T record(String label, Supplier<T> action) {
        return inLockedTransaction(() -> recordInTransaction(label, null, null, action).result());
    }

    /** Variante de {@link #record(String, Supplier)} pour une action sans résultat. */
    public void record(String label, Runnable action) {
        record(label, () -> {
            action.run();
            return null;
        });
    }

    /**
     * Écriture hors de l'Historique dans une table suivie, sous le même verrou que {@link #record} : aucune action en
     * cours ne la compte parmi ses lignes, et elle ne s'annule pas (compte de l'auteur d'une ligne ancienne,
     * {@link AuthorAccountConversion}).
     */
    <T> T untracked(Supplier<T> action) {
        return inLockedTransaction(action);
    }

    private <T> T inLockedTransaction(Supplier<T> action) {
        writeLock.lock();
        try {
            return transactionTemplate.execute(status -> action.get());
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * Inscrit une simple mention dans l'historique (auteur, date, libellé), sans ligne métier : pour une action dont les
     * données ne sont pas suivies (message de la messagerie supprimé). Une mention ne s'annule pas.
     */
    public void note(String label) {
        writeLock.lock();
        try {
            transactionTemplate.executeWithoutResult(status -> {
                save(label, null, List.of());
                prune(currentUserService.current().username());
            });
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * Annule une modification en restaurant l'état "avant" des lignes qu'elle a touchées.
     * L'annulation d'une modification touchant une table « bureau » ({@link #BUREAU_TABLES}) est refusée aux autres.
     *
     * @param force restaurer même si des modifications plus récentes ont touché les mêmes lignes
     */
    public ChangeEntryDto undo(long changeId, boolean force) {
        writeLock.lock();
        try {
            Long newId = transactionTemplate.execute(status -> {
                ChangeHeader header = loadHeader(changeId)
                        .orElseThrow(() -> new IllegalArgumentException("Modification introuvable : " + changeId));
                if (header.revertedById() != null) {
                    throw new ChangeConflictException("Cette modification a déjà été annulée.", List.of());
                }
                List<RowChange> rows = loadRows(List.of(changeId)).getOrDefault(changeId, List.of());
                if (rows.isEmpty() && header.revertOfId() == null) {
                    throw new IllegalArgumentException("Cette entrée est une simple mention : il n'y a rien à annuler");
                }
                checkUndoAllowed(rows);

                boolean grouped = isRestoration(header.label());
                if (grouped) {
                    requireRestoreAccess();
                }
                List<String> conflicts = findConflicts(rows);
                if (!conflicts.isEmpty() && grouped) {
                    throw restoreConflict();
                }
                if (!conflicts.isEmpty() && !force) {
                    throw new ChangeConflictException(
                            "Des modifications plus récentes ont touché les mêmes données. "
                                    + "Annulez-les d'abord, ou forcez l'annulation pour les écraser.",
                            conflicts);
                }

                Recorded<Void> recorded = recordInTransaction("Annulation : " + header.label(), changeId, grouped ? rows : null, () -> {
                    restore(rows, grouped);
                    return null;
                });
                if (grouped) reverseGroupLinks(changeId, recorded.changeId());
                jdbc.update("UPDATE change_log SET reverted_by_id = ? WHERE id = ?", recorded.changeId(), changeId);
                return recorded.changeId();
            });
            return list(1).stream().filter(c -> c.id().equals(newId)).findFirst().orElse(null);
        } finally {
            writeLock.unlock();
        }
    }

    /** Refuse l'annulation des anciennes modifications « Contacts » ou une annulation sans le rôle nécessaire. */
    private void checkUndoAllowed(List<RowChange> rows) {
        if (rows.stream().anyMatch(r -> !TABLES.contains(r.table()))) {
            throw new ChangeConflictException("Cette modification concerne l'ancien onglet Contacts, fusionné dans "
                    + "Administratif : elle ne peut plus être annulée.", List.of());
        }
        if (requiresBureau(rows) && !currentUserService.current().bureau()) {
            throw new AccessDeniedException(
                    "L'annulation de cette modification est réservée aux membres du bureau.");
        }
        if (!currentUserService.current().admin() && rows.stream().anyMatch(ChangeLogService::changesEventThresholds)) {
            throw new AccessDeniedException(
                    "L'annulation d'une modification des seuils de présence est réservée aux administrateurs.");
        }
        if (!currentUserService.current().admin() && rows.stream().anyMatch(ChangeLogService::changesBureauPost)) {
            throw new AccessDeniedException(
                    "L'annulation d'un changement de la composition du bureau est réservée aux administrateurs.");
        }
    }

    private static boolean changesBureauPost(RowChange row) {
        // Comme pour les seuils : restaurer un membre supprimé restaure sa fiche entière, sans changer un poste existant.
        return "members".equals(row.table()) && row.before() != null && row.after() != null
                && MEMBER_BUREAU_COLUMNS.stream().anyMatch(column ->
                        !Objects.equals(row.before().get(column), row.after().get(column)));
    }

    private static boolean changesEventThresholds(RowChange row) {
        // Restaurer un événement supprimé restaure sa fiche entière, sans éditer les seuils d'un événement existant.
        return "association_events".equals(row.table()) && row.before() != null && row.after() != null
                && EVENT_THRESHOLD_COLUMNS.stream().anyMatch(column ->
                        !Objects.equals(row.before().get(column), row.after().get(column)));
    }

    /** Lignes modifiées depuis (état actuel ≠ état « après » enregistré), décrites pour l'utilisateur. */
    private List<String> findConflicts(List<RowChange> rows) {
        Map<String, Map<Long, String>> names = null;
        List<String> conflicts = new ArrayList<>();
        for (RowChange row : rows) {
            Map<String, Object> current = snapshotRow(row.table(), row.rowId());
            if (!matchesAfter(row, current)) {
                if (names == null) names = loadNames();
                conflicts.add(describe(new RowChange(row.table(), row.rowId(), row.after(), current), names));
            }
        }
        return conflicts;
    }

    private static boolean matchesAfter(RowChange row, Map<String, Object> current) {
        Map<String, Object> after = withDefaults(row.table(), row.after());
        return Objects.equals(comparable(row.table(), current, after), comparable(row.table(), after, after));
    }

    /** Seuils hérités avant V58 ; les « À faire » n'avaient pas d'état intermédiaire avant V71. */
    private static Map<String, Object> withDefaults(String table, Map<String, Object> row) {
        if (row == null) return null;
        if ("todo_items".equals(table) && !row.containsKey("in_progress")) {
            Map<String, Object> completed = new TreeMap<>(row);
            completed.put("in_progress", false);
            return completed;
        }
        if (!"association_events".equals(table)) return row;
        Map<String, Object> completed = new TreeMap<>(row);
        EVENT_THRESHOLD_COLUMNS.forEach(column -> completed.putIfAbsent(column, null));
        return completed;
    }

    /**
     * Ligne telle qu'elle se compare à l'état « après » enregistré ({@code recorded}) : sans le compte de l'auteur
     * ({@link #withoutAuthorAccount}), et sans l'identité du responsable si l'état enregistré est d'avant V67 (il ne la
     * porte pas : la conversion l'a posée depuis, hors de l'Historique — {@link ResponsiblePersonConversion}).
     * « Annuler » remet ensuite l'état d'avant, sans identité ({@link #withResponsiblePerson}).
     */
    private static Map<String, Object> comparable(String table, Map<String, Object> row, Map<String, Object> recorded) {
        Map<String, Object> compared = withoutAuthorAccount(row);
        String column = ResponsiblePersonConversion.PERSON_COLUMNS.get(table);
        if (compared == null || column == null || recorded == null || recorded.containsKey(column)) {
            return compared;
        }
        Map<String, Object> copy = new TreeMap<>(compared);
        copy.remove(column);
        return copy;
    }

    /**
     * Ligne sans le compte de son auteur : écrit à la création, ou plus tard hors de l'Historique pour une ligne qui
     * l'a précédé ({@link AuthorAccountConversion}), il ne dit jamais que la ligne a été modifiée depuis.
     */
    private static Map<String, Object> withoutAuthorAccount(Map<String, Object> row) {
        if (row == null || !row.containsKey(AuthorAccountConversion.ACCOUNT)) {
            return row;
        }
        Map<String, Object> copy = new TreeMap<>(row);
        copy.remove(AuthorAccountConversion.ACCOUNT);
        return copy;
    }

    // ---- Retour à une date (administrateurs) ------------------------------------------------------

    private static final String RESTORATION = "Annulation : restauration au ";
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final DateTimeFormatter RESTORE_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy 'à' HH:mm:ss");
    private static final int RESTORE_BATCH = 100;
    private final UUID previewKey = UUID.randomUUID();

    /** Un aperçu ne vaut que pour son auteur, sur cette instance et pour les données qu'il a examinées. */
    MessageDigest previewDigest(Object target) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(objectMapper.writeValueAsBytes(List.of(previewKey, currentUserService.current().username(), target)));
            return digest;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Effet net sur les données suivies, sans le contenu des lignes. Les mentions restent dans le journal. */
    public record RestorePreview(LocalDateTime at, int actions, int mentions, int inserts, int updates, int deletes,
                                 List<String> tables, String token) {}

    private record RestorePlan(RestorePreview preview, List<Long> ids, List<RowChange> rows) {}

    /** Une restauration inverse plusieurs actions : pas de « revert_of_id » désignant arbitrairement l'une d'elles. */
    private static boolean isRestoration(String label) {
        while (label.startsWith("Annulation : ")) {
            if (label.startsWith(RESTORATION)) return true;
            label = label.substring("Annulation : ".length());
        }
        return false;
    }

    private void requireRestoreAccess() {
        if (!currentUserService.current().admin() || currentUserService.viewAs() != null) {
            throw new AccessDeniedException("Restauration réservée aux administrateurs, hors « Vue comme ».");
        }
    }

    public RestorePreview previewRestore(LocalDateTime at) {
        requireRestoreAccess();
        return inLockedTransaction(() -> planRestore(at).preview());
    }

    /** La relecture, le contrôle de l'aperçu, la restauration et son inscription forment une seule transaction. */
    public ChangeEntryDto restoreTo(LocalDateTime at, String token, boolean confirm) {
        requireRestoreAccess();
        if (!confirm || token == null || token.isBlank()) {
            throw new IllegalArgumentException("Demandez un aperçu puis confirmez la restauration.");
        }
        return inLockedTransaction(() -> {
            RestorePlan plan = planRestore(at);
            if (!plan.preview().token().equals(token)) {
                throw new ChangeConflictException("Les données ou l'historique ont changé. Refaites l'aperçu "
                        + "et la sauvegarde avant de confirmer.", List.of());
            }
            if (plan.rows().isEmpty()) {
                throw new IllegalArgumentException("Rien à restaurer à cette date.");
            }
            String label = RESTORATION + RESTORE_DATE.format(at) + " (" + plan.ids().size()
                    + " action(s), de #" + plan.ids().getFirst() + " à #" + plan.ids().getLast() + ")";
            Recorded<Void> recorded = recordInTransaction(label, null, plan.rows(), () -> {
                restore(plan.rows(), true);
                return null;
            });
            // Ne jamais remplacer le lien entre une action et son annulation antérieure.
            jdbc.batchUpdate("UPDATE change_log SET reverted_by_id = ? WHERE id = ? AND reverted_by_id IS NULL",
                    plan.ids().stream().map(id -> new Object[]{recorded.changeId(), id}).toList());
            jdbc.update("INSERT INTO change_restore_links (group_id, source_id, reopened) "
                    + "SELECT ?, id, FALSE FROM change_log WHERE reverted_by_id = ?", recorded.changeId(), recorded.changeId());
            return toDto(loadHeader(recorded.changeId()).orElseThrow(),
                    plan.rows().stream().map(RowChange::inverse).toList(), loadNames());
        });
    }

    /** Seules les actions annulées par ce groupe redeviennent disponibles, pas celles déjà annulées avant lui. */
    private void reverseGroupLinks(long group, long inverse) {
        int expected = jdbc.update("INSERT INTO change_restore_links (group_id, source_id, reopened) "
                + "SELECT ?, source_id, NOT reopened FROM change_restore_links WHERE group_id = ?", inverse, group);
        int changed = jdbc.update("UPDATE change_log SET reverted_by_id = NULL WHERE reverted_by_id = ? "
                + "AND id IN (SELECT source_id FROM change_restore_links WHERE group_id = ? AND reopened = TRUE)", group, inverse);
        changed += jdbc.update("UPDATE change_log SET reverted_by_id = ? WHERE reverted_by_id IS NULL "
                + "AND id IN (SELECT source_id FROM change_restore_links WHERE group_id = ? AND reopened = FALSE)", inverse, inverse);
        if (changed != expected) throw restoreConflict();
    }

    /** Inclure le début de la journée limite : le temps de l'aperçu et de l'export ne périme pas « 30 jours ». */
    private static Timestamp retentionStart() {
        return Timestamp.from(LocalDate.now(PARIS).minusDays(KEEP_DAYS).atStartOfDay(PARIS).toInstant());
    }

    /** Le journal (TIMESTAMP sans fuseau) reçoit l'heure locale de la JVM dans save(), l'écran celle de Paris. */
    static LocalDateTime journalTime(LocalDateTime at, ZoneId server) {
        if (PARIS.getRules().getValidOffsets(at).size() != 1) {
            throw new IllegalArgumentException("Cette heure est absente ou ambiguë à Paris (changement d'heure).");
        }
        LocalDateTime local = at.atZone(PARIS).withZoneSameInstant(server).toLocalDateTime();
        if (server.getRules().getValidOffsets(local).size() != 1) {
            throw new IllegalArgumentException("Cette heure est ambiguë dans l'historique (changement d'heure).");
        }
        return local;
    }

    private Timestamp restoreCutoff(LocalDateTime at) {
        if (at == null) throw new IllegalArgumentException("Choisissez une date et une heure de restauration.");
        LocalDateTime local = journalTime(at, ZoneId.systemDefault());
        LocalDateTime now = LocalDateTime.now();
        if (!local.isBefore(now) || local.isBefore(retentionStart().toLocalDateTime())) {
            throw new IllegalArgumentException("Choisissez un instant passé des " + KEEP_DAYS + " derniers jours.");
        }
        // À son plafond, un seul compte peut avoir perdu des entrées même récentes. L'instant de sa première
        // action restante est la première borne sûre (celle-ci n'est pas elle-même à défaire).
        Timestamp floor = jdbc.queryForObject("SELECT MAX(created_at) FROM change_log WHERE id IN "
                + "(SELECT MIN(id) FROM change_log GROUP BY username HAVING COUNT(*) >= ?)", Timestamp.class,
                HARD_MAX_ENTRIES_PER_USER);
        if (floor != null && local.isBefore(floor.toLocalDateTime())) {
            throw new ChangeConflictException("Historique potentiellement incomplet : choisissez une date à partir du "
                    + RESTORE_DATE.format(floor.toInstant().atZone(PARIS)) + " (Paris).", List.of());
        }
        return Timestamp.valueOf(local);
    }

    /**
     * Remonte le journal en mémoire, dans l'ordre inverse des écritures, annulations comprises. Une même ligne peut
     * avoir été modifiée, supprimée puis rétablie : chaque état « après » doit retrouver son prédécesseur exact.
     * Seul l'écart final sera écrit, pour ne pas provoquer de suppressions intermédiaires en cascade.
     */
    private RestorePlan planRestore(LocalDateTime at) {
        Timestamp cutoff = restoreCutoff(at);
        List<ChangeHeader> headers = jdbc.query("SELECT " + HEADER_COLUMNS
                + " FROM change_log WHERE created_at > ? ORDER BY id DESC", HEADER_MAPPER, cutoff);
        if (!headers.isEmpty() && !jdbc.queryForList("SELECT id FROM change_log WHERE id > ? AND created_at <= ? LIMIT 1",
                Long.class, headers.getLast().id(), cutoff).isEmpty()) {
            throw new ChangeConflictException("L'ordre des dates de l'historique est incertain à cet instant.", List.of());
        }
        MessageDigest digest = previewDigest(at);
        var current = snapshotAll();
        Map<String, Map<Long, Map<String, Object>>> target = new LinkedHashMap<>();
        current.forEach((table, rows) -> {
            var copy = new TreeMap<>(rows);
            digest.update(objectMapper.writeValueAsBytes(copy));
            target.put(table, copy);
        });
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < headers.size(); i += RESTORE_BATCH) {
            List<ChangeHeader> batch = headers.subList(i, Math.min(i + RESTORE_BATCH, headers.size()));
            var rowsByChange = loadRows(batch.stream().map(ChangeHeader::id).toList());
            for (ChangeHeader header : batch) {
                List<RowChange> rows = rowsByChange.getOrDefault(header.id(), List.of());
                digest.update(objectMapper.writeValueAsBytes(List.of(header, rows)));
                if (rows.isEmpty()) continue;
                checkUndoAllowed(rows);
                ids.add(header.id());
                for (RowChange row : rows) {
                    rewind(target.get(row.table()), row);
                }
            }
        }
        List<RowChange> rows = diff(target, current);
        checkRelations(target, rows);
        int inserts = 0, deletes = 0;
        Set<String> tables = new LinkedHashSet<>();
        for (RowChange row : rows) {
            if (row.before() == null) deletes++;
            if (row.after() == null) inserts++;
            tables.add(TABLE_LABELS.get(row.table()));
        }
        RestorePreview preview = new RestorePreview(at, ids.size(), headers.size() - ids.size(), inserts,
                rows.size() - inserts - deletes, deletes, List.copyOf(tables), HexFormat.of().formatHex(digest.digest()));
        return new RestorePlan(preview, ids, rows);
    }

    private void rewind(Map<Long, Map<String, Object>> table, RowChange row) {
        Map<String, Object> current = table.get(row.rowId());
        String account = AuthorAccountConversion.ACCOUNT;
        if (!matchesAfter(row, current) || (row.before() == null && row.after() == null)
                || (row.after() != null && row.after().get(account) != null
                && !Objects.equals(row.after().get(account), current.get(account)))) {
            throw restoreConflict();
        }
        if (row.before() == null) {
            table.remove(row.rowId());
            return;
        }
        Map<String, Object> before = withResponsiblePerson(row.table(), withDefaults(row.table(), row.before()));
        // Une conversion d'auteur hors historique ne doit pas être effacée par une ancienne modification.
        if (before.get(account) == null && columnTypes(row.table()).containsKey(account)
                && (row.after() == null || row.after().get(account) == null)) {
            before = new TreeMap<>(before);
            before.put(account, current == null ? null : current.get(account));
        }
        if (!Objects.equals(row.rowId(), before.get("id")) || !before.keySet().equals(columnTypes(row.table()).keySet())) {
            throw new ChangeConflictException("L'historique contient une ancienne version des données "
                    + "qui ne peut plus être restaurée intégralement.", List.of());
        }
        table.put(row.rowId(), before);
    }

    private static ChangeConflictException restoreConflict() {
        return new ChangeConflictException("Les données ou leurs liens ne correspondent plus à l'historique. "
                + "Restauration refusée : rien n'a été modifié.", List.of());
    }

    // ---- Annulation par l'auteur lui-même (bouton « Annuler » de la barre du haut) ------------------------

    /** Chacun annule lui-même ses actions pendant ce nombre d'heures ; au-delà, seuls les administrateurs (Historique). */
    static final int OWN_UNDO_HOURS = 24;
    /**
     * Au-delà de ce nombre de lignes, une action (import, activité entière supprimée, saison préparée) ne s'annule
     * que par l'Historique des administrateurs : le bouton de chacun reste celui des petites erreurs, et la recherche
     * de la dernière action annulable, faite après chaque écriture, reste légère.
     */
    static final int OWN_UNDO_MAX_ROWS = 200;
    /** Nombre d'actions dont les lignes sont chargées à la fois. */
    private static final int OWN_UNDO_BATCH = 30;

    /** Pour afficher la flèche après chaque écriture, s'arrêter à la première action annulable. */
    public Optional<OwnChangeDto> lastUndoableOwn() {
        return undoableOwn(1).stream().findFirst();
    }

    /**
     * Actions de la personne connectée de moins de {@value #OWN_UNDO_HOURS} heures, de la plus récente à la plus
     * ancienne. Seules les actions encore annulables comptent dans la limite. Rien en « Vue comme une personne ».
     */
    List<OwnChangeDto> undoableOwn(int limit) {
        if (currentUserService.viewAs() != null) {
            return List.of();
        }
        String user = currentUserService.current().username();
        Timestamp since = Timestamp.valueOf(ownUndoLimit());
        List<OwnChangeDto> choices = new ArrayList<>();
        long before = Long.MAX_VALUE;
        while (choices.size() < limit) {
            List<ChangeHeader> headers = jdbc.query(
                    "SELECT " + HEADER_COLUMNS + " FROM change_log WHERE username = ? AND reverted_by_id IS NULL "
                            + "AND revert_of_id IS NULL AND created_at >= ? AND id < ? ORDER BY id DESC LIMIT ?",
                    HEADER_MAPPER, user, since, before, OWN_UNDO_BATCH);
            if (headers.isEmpty()) break;
            Map<Long, List<RowChange>> rowsByChange = loadRows(headers.stream().map(ChangeHeader::id).toList());
            for (ChangeHeader header : headers) {
                List<RowChange> rows = rowsByChange.get(header.id());
                if (rows != null && !isRestoration(header.label()) && ownUndoRefusal(rows) == null) {
                    choices.add(toOwn(header));
                    if (choices.size() == limit) return choices;
                }
            }
            if (headers.size() < OWN_UNDO_BATCH) break;
            before = headers.getLast().id();
        }
        return choices;
    }

    /**
     * Annule une action de la personne connectée, sans jamais forcer : introuvable (404) si elle n'est pas à elle,
     * refusée si c'est une annulation, si elle a plus de {@value #OWN_UNDO_HOURS} heures, si ses droits ou la saison
     * ne le permettent plus, ou si les mêmes données ont été modifiées depuis.
     */
    public OwnChangeDto undoOwn(long changeId) {
        writeLock.lock();
        try {
            String me = currentUserService.current().username();
            ChangeHeader header = loadHeader(changeId)
                    .filter(h -> h.username() != null && h.username().equalsIgnoreCase(me))
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            if (header.revertOfId() != null || isRestoration(header.label())) {
                throw new IllegalArgumentException("Une annulation ne se défait que par l'Historique, réservé aux administrateurs.");
            }
            if (header.createdAt().isBefore(ownUndoLimit())) {
                throw new IllegalArgumentException("Cette action a plus de " + OWN_UNDO_HOURS
                        + " heures : seul un administrateur peut encore l'annuler, par l'Historique.");
            }
            if (header.revertedById() == null) {
                RuntimeException refusal = ownUndoRefusal(loadRows(List.of(changeId)).getOrDefault(changeId, List.of()));
                if (refusal != null) {
                    throw refusal;
                }
            }
            undo(changeId, false);
            return toOwn(header);
        } finally {
            writeLock.unlock();
        }
    }

    private static LocalDateTime ownUndoLimit() {
        return LocalDateTime.now().minusHours(OWN_UNDO_HOURS);
    }

    private static OwnChangeDto toOwn(ChangeHeader h) {
        return new OwnChangeDto(h.id(), h.createdAt(), h.label());
    }

    /** Raison pour laquelle l'auteur ne peut pas, ou plus, annuler lui-même ces lignes ; null s'il le peut. */
    private RuntimeException ownUndoRefusal(List<RowChange> rows) {
        if (rows.isEmpty()) {
            return new IllegalArgumentException("Cette entrée est une simple mention : il n'y a rien à annuler");
        }
        if (rows.size() > OWN_UNDO_MAX_ROWS) {
            return new ChangeConflictException("Cette action a modifié trop d'éléments pour être annulée ici : "
                    + "un administrateur peut l'annuler par l'Historique.", List.of());
        }
        try {
            checkUndoAllowed(rows);
        } catch (RuntimeException e) {
            return e;
        }
        if (!seasonsOf(rows).stream().allMatch(this::seasonEditable)) {
            return new SeasonReadOnlyException("Cette action concerne une saison terminée, conservée en consultation seule.");
        }
        // Règles propres à un module (exercice comptable clos…)
        List<ChangeListener.Row> changed = rows.stream().map(RowChange::asRow).toList();
        for (OwnUndoRule rule : undoRules) {
            RuntimeException refusal = rule.refusal(changed);
            if (refusal != null) {
                return refusal;
            }
        }
        if (hasDependents(rows)) {
            return new ChangeConflictException("D'autres éléments ont été ajoutés depuis à ce que cette action a créé "
                    + "(un commentaire, par exemple) : elle ne peut plus être annulée ici.", List.of());
        }
        List<String> conflicts = findConflicts(rows);
        return conflicts.isEmpty() ? null : new ChangeConflictException(
                "Ces données ont été modifiées depuis : cette action ne peut plus être annulée.", conflicts);
    }

    /**
     * Annuler une création supprime la ligne créée, et avec elle ce qui en dépend (suppression en cascade : les
     * commentaires d'une tâche, les tâches d'un événement…). L'auteur ne peut donc plus annuler lui-même une création
     * à laquelle une autre action a rattaché des lignes : il emporterait le travail d'un autre. Une ligne rattachée
     * par cette même action (créée avec elle) ne compte pas.
     */
    private boolean hasDependents(List<RowChange> rows) {
        Set<String> own = rows.stream().map(r -> r.table() + ":" + r.rowId()).collect(Collectors.toSet());
        for (RowChange created : rows) {
            if (created.before() != null) {
                continue;
            }
            for (Reference reference : references().getOrDefault(created.table(), List.of())) {
                if (!TABLES.contains(reference.table())) continue;
                List<Long> children = jdbc.queryForList("SELECT id FROM " + checkTable(reference.table()) + " WHERE "
                        + reference.column() + " = ?", Long.class, created.rowId());
                if (children.stream().anyMatch(child -> !own.contains(reference.table() + ":" + child))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Colonne qui désigne une ligne d'une table suivie (clé étrangère). */
    private record Reference(String table, String column) {}

    /** Clés étrangères lues une fois dans la base : table désignée → colonnes qui la désignent. */
    private volatile Map<String, List<Reference>> references;

    private Map<String, List<Reference>> references() {
        Map<String, List<Reference>> known = references;
        if (known == null) {
            known = jdbc.execute((ConnectionCallback<Map<String, List<Reference>>>) connection -> {
                Map<String, List<Reference>> found = new HashMap<>();
                DatabaseMetaData meta = connection.getMetaData();
                for (String table : TABLES) {
                    String name = meta.storesUpperCaseIdentifiers() ? table.toUpperCase(Locale.ROOT) : table;
                    try (ResultSet keys = meta.getExportedKeys(connection.getCatalog(), connection.getSchema(), name)) {
                        while (keys.next()) {
                            String child = keys.getString("FKTABLE_NAME").toLowerCase(Locale.ROOT);
                            String column = keys.getString("FKCOLUMN_NAME").toLowerCase(Locale.ROOT);
                            if (child.matches("[a-z0-9_]+") && column.matches("[a-z0-9_]+")) {
                                found.computeIfAbsent(table, k -> new ArrayList<>()).add(new Reference(child, column));
                            }
                        }
                    }
                }
                return found;
            });
            references = known;
        }
        return known;
    }

    /** Ni orphelin dans la projection, ni perte d'une relation hors Historique (photo, bandeau fermé…). */
    private void checkRelations(Map<String, Map<Long, Map<String, Object>>> target, List<RowChange> rows) {
        references().forEach((parent, refs) -> {
            for (Reference ref : refs) {
                if (!target.containsKey(ref.table())) continue;
                for (Map<String, Object> child : target.get(ref.table()).values()) {
                    if (child.get(ref.column()) instanceof Long id && !target.get(parent).containsKey(id)) {
                        throw restoreConflict();
                    }
                }
            }
        });
        for (RowChange row : rows) {
            if (row.before() == null && referenced(row, true)) throw restoreConflict();
        }
    }

    private boolean referenced(RowChange row, boolean outsideOnly) {
        for (Reference ref : references().getOrDefault(row.table(), List.of())) {
            if (outsideOnly && TABLES.contains(ref.table())) continue;
            if (!jdbc.queryForList("SELECT 1 FROM " + ref.table() + " WHERE " + ref.column() + " = ? LIMIT 1",
                    Integer.class, row.rowId()).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Saisons auxquelles ces lignes sont rattachées : colonne season_id, saison de l'événement désigné par event_id,
     * ou, pour une pièce jointe, de l'événement de sa tâche (task_id).
     */
    private Set<Long> seasonsOf(List<RowChange> rows) {
        Set<Long> seasons = new LinkedHashSet<>();
        Set<Long> events = new LinkedHashSet<>();
        Set<Long> tasks = new LinkedHashSet<>();
        for (RowChange r : rows) {
            if (OWN_CALENDAR_TABLES.contains(r.table())) {
                continue;
            }
            for (Map<String, Object> state : Arrays.asList(r.before(), r.after())) {
                if (state == null) {
                    continue;
                }
                if (state.get("season_id") instanceof Number season) {
                    seasons.add(season.longValue());
                }
                if (state.get("event_id") instanceof Number event) {
                    events.add(event.longValue());
                }
                if (TASK_CHILD_TABLES.contains(r.table()) && state.get("task_id") instanceof Number task) {
                    tasks.add(task.longValue());
                }
            }
        }
        for (Long task : tasks) {
            seasons.addAll(jdbc.queryForList("SELECT e.season_id FROM planning_tasks t JOIN association_events e ON e.id = t.event_id "
                    + "WHERE t.id = ?", Long.class, task));
        }
        for (Long event : events) {
            seasons.addAll(jdbc.queryForList(
                    "SELECT season_id FROM association_events WHERE id = ? AND season_id IS NOT NULL", Long.class, event));
        }
        return seasons;
    }

    /** Saison encore modifiable ; une saison supprimée depuis ne l'est pas. */
    private boolean seasonEditable(Long seasonId) {
        Integer known = jdbc.queryForObject("SELECT COUNT(*) FROM seasons WHERE id = ?", Integer.class, seasonId);
        return known != null && known > 0 && seasonService.isEditable(seasonId);
    }

    /** Dernières modifications (de la plus récente à la plus ancienne), au plus {@value #MAX_LIST_LIMIT}. */
    public List<ChangeEntryDto> list(int limit) {
        List<ChangeHeader> headers = jdbc.query(
                "SELECT " + HEADER_COLUMNS + " FROM change_log ORDER BY id DESC LIMIT ?",
                HEADER_MAPPER,
                Math.max(1, Math.min(limit, MAX_LIST_LIMIT)));
        if (headers.isEmpty()) {
            return List.of();
        }
        Map<Long, List<RowChange>> rowsByChange = loadRows(headers.stream().map(ChangeHeader::id).toList());
        Map<String, Map<Long, String>> names = loadNames();

        List<ChangeEntryDto> result = new ArrayList<>();
        for (ChangeHeader h : headers) {
            result.add(toDto(h, rowsByChange.getOrDefault(h.id(), List.of()), names));
        }
        return result;
    }

    /** Entrée de la liste : nombre d'ajouts / modifications / suppressions et détail lisible des lignes. */
    private static ChangeEntryDto toDto(ChangeHeader h, List<RowChange> rows, Map<String, Map<Long, String>> names) {
        int inserts = 0, updates = 0, deletes = 0;
        List<String> details = new ArrayList<>();
        for (RowChange r : rows) {
            if (r.before() == null) inserts++;
            else if (r.after() == null) deletes++;
            else updates++;
            if (details.size() < MAX_DETAILS) {
                details.add(describe(r, names));
            }
        }
        if (rows.size() > MAX_DETAILS) {
            details.add("… et " + (rows.size() - MAX_DETAILS) + " autre(s) ligne(s)");
        }
        return new ChangeEntryDto(h.id(), h.createdAt(), h.username(), h.displayName(), h.label(),
                h.revertedById(), h.revertOfId(), requiresBureau(rows), inserts, updates, deletes, details);
    }

    // ------------------------------------------------------------------------------------------------

    /**
     * Photographie les tables, exécute l'action, photographie à nouveau et enregistre la différence.
     * {@code entityManager.flush()} force l'écriture des entités JPA avant la seconde photographie.
     */
    private <T> Recorded<T> recordInTransaction(String label, Long revertOf, List<RowChange> group, Supplier<T> action) {
        Map<String, Map<Long, Map<String, Object>>> before = snapshotAll();
        T result = action.get();
        entityManager.flush();
        Map<String, Map<Long, Map<String, Object>>> after = snapshotAll();
        List<RowChange> changes = diff(before, after);
        // Une restauration et ses annulations doivent produire exactement l'inverse prévu, sans effet de bord.
        if (group != null && !changes.equals(group.stream().map(RowChange::inverse).toList())) {
            throw restoreConflict();
        }
        Long changeId = null;
        if (!changes.isEmpty() || revertOf != null) {
            List<ChangeListener.Row> rows = changes.stream().map(RowChange::asRow).toList();
            guard.getObject().check(rows);
            changeId = save(label, revertOf, changes);
            prune(currentUserService.current().username());
            if (revertOf == null && group == null && !label.startsWith("Import")) {
                notifyListeners(label, rows);
            }
        }
        return new Recorded<>(result, changeId);
    }

    /** Signale l'écriture aux observateurs ({@link ChangeListener}) ; leurs erreurs sont journalisées, jamais propagées. */
    private void notifyListeners(String label, List<ChangeListener.Row> rows) {
        listeners.orderedStream().forEach(listener -> {
            try {
                listener.onChanges(label, rows);
            } catch (RuntimeException e) {
                log.warn("Observateur de l'historique en erreur pour « {} »", label, e);
            }
        });
    }

    /**
     * Purge l'historique de la personne : au-delà de ses {@value #MAX_ENTRIES_PER_USER} dernières modifications, celles
     * de plus de {@value #KEEP_DAYS} jours ; et tout ce qui dépasse {@value #HARD_MAX_ENTRIES_PER_USER} entrées.
     */
    void prune(String username) {
        java.util.Set<Long> old = new java.util.LinkedHashSet<>(jdbc.queryForList("SELECT id FROM (SELECT id, created_at FROM change_log "
                + "WHERE username = ? ORDER BY id DESC OFFSET " + MAX_ENTRIES_PER_USER + " ROWS) AS beyond WHERE created_at < ?",
                Long.class, username, retentionStart()));
        old.addAll(jdbc.queryForList("SELECT id FROM change_log WHERE username = ? ORDER BY id DESC OFFSET "
                + HARD_MAX_ENTRIES_PER_USER + " ROWS", Long.class, username));
        if (old.isEmpty()) {
            return;
        }
        Map<String, Object> ids = Map.of("ids", List.copyOf(old));
        namedJdbc.update("UPDATE change_log SET reverted_by_id = NULL WHERE reverted_by_id IN (:ids)", ids);
        namedJdbc.update("UPDATE change_log SET revert_of_id = NULL WHERE revert_of_id IN (:ids)", ids);
        namedJdbc.update("DELETE FROM change_log_row WHERE change_id IN (:ids)", ids);
        namedJdbc.update("DELETE FROM change_log WHERE id IN (:ids)", ids);
    }

    /** Au démarrage : historique déjà enregistré ramené à la même limite. */
    @EventListener(ApplicationReadyEvent.class)
    public void pruneAll() {
        writeLock.lock();
        try {
            transactionTemplate.executeWithoutResult(status ->
                    jdbc.queryForList("SELECT DISTINCT username FROM change_log", String.class).forEach(this::prune));
        } finally {
            writeLock.unlock();
        }
    }

    /** Contenu de toutes les tables suivies : table → (id → ligne normalisée). */
    private Map<String, Map<Long, Map<String, Object>>> snapshotAll() {
        Map<String, Map<Long, Map<String, Object>>> all = new LinkedHashMap<>();
        for (String table : TABLES) {
            Map<Long, Map<String, Object>> rows = new HashMap<>();
            for (Map<String, Object> raw : jdbc.queryForList("SELECT * FROM " + table)) {
                Map<String, Object> row = normalizeRow(raw);
                rows.put((Long) row.get("id"), row);
            }
            all.put(table, rows);
        }
        return all;
    }

    private Map<String, Object> snapshotRow(String table, long id) {
        checkTable(table);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM " + table + " WHERE id = ?", id);
        return rows.isEmpty() ? null : normalizeRow(rows.get(0));
    }

    /** Lignes différentes entre deux photographies, dans l'ordre de {@link #TABLES} puis des identifiants. */
    private static List<RowChange> diff(Map<String, Map<Long, Map<String, Object>>> before,
                                        Map<String, Map<Long, Map<String, Object>>> after) {
        List<RowChange> changes = new ArrayList<>();
        for (String table : TABLES) {
            Map<Long, Map<String, Object>> b = before.getOrDefault(table, Map.of());
            Map<Long, Map<String, Object>> a = after.getOrDefault(table, Map.of());
            TreeSet<Long> ids = new TreeSet<>(b.keySet());
            ids.addAll(a.keySet());
            for (Long id : ids) {
                Map<String, Object> rb = b.get(id);
                Map<String, Object> ra = a.get(id);
                if (!Objects.equals(rb, ra)) {
                    changes.add(new RowChange(table, id, rb, ra));
                }
            }
        }
        return changes;
    }

    private static final Set<String> UNIQUE_NAMES = Set.of("association_events", "members", "admin_categories",
            "stock_categories", "stock_references", "festival_references", "festival_stock_categories", "festival_admin_categories");

    /**
     * Restaure l'état "avant" des lignes : suppression des lignes créées (enfants d'abord),
     * puis réinsertion / mise à jour des autres (parents d'abord).
     */
    private void restore(List<RowChange> rows, boolean grouped) {
        Comparator<RowChange> parentsFirst = Comparator.comparingInt(r -> TABLES.indexOf(r.table()));

        // En groupe, une ligne conservée peut changer de parent. Attendre ce déplacement avant de retirer
        // l'ancien parent, sans jamais laisser la base supprimer ou détacher un enfant en cascade.
        List<RowChange> deferred = new ArrayList<>();
        for (RowChange row : rows.stream().filter(r -> r.before() == null).sorted(parentsFirst.reversed()).toList()) {
            if (grouped && references().containsKey(row.table())) {
                // Les données non suivies n'utilisent pas le verrou Java (par exemple une nouvelle photo).
                if (jdbc.queryForList("SELECT id FROM " + checkTable(row.table()) + " WHERE id = ? FOR UPDATE",
                        Long.class, row.rowId()).isEmpty()) throw restoreConflict();
                if (referenced(row, false)) {
                    deferred.add(row);
                    continue;
                }
            }
            deleteRow(row);
        }

        // Libérer dans la transaction les noms qui changent : ils peuvent avoir été échangés entre deux lignes.
        if (grouped) {
            for (RowChange row : rows) {
                if (row.before() != null && row.after() != null && UNIQUE_NAMES.contains(row.table())
                        && !Objects.equals(row.before().get("name"), row.after().get("name"))) {
                    jdbc.update("UPDATE " + checkTable(row.table()) + " SET name = ? WHERE id = ?",
                            UUID.randomUUID().toString(), row.rowId());
                }
            }
        }
        rows.stream()
                .filter(r -> r.before() != null)
                .sorted(grouped ? parentsFirst.thenComparing(r -> r.after() == null) : parentsFirst)
                .forEach(this::restoreRow);

        for (RowChange row : deferred) {
            if (referenced(row, false)) throw restoreConflict();
            deleteRow(row);
        }
        rows.forEach(this::restoreMemberLink);
    }

    private void deleteRow(RowChange row) {
        jdbc.update("DELETE FROM " + checkTable(row.table()) + " WHERE id = ?", row.rowId());
    }

    /**
     * Liens des comptes ({@code user_member_links}, sans colonne {@code id} : hors de {@link #TABLES}). Ils désignent la
     * personne par son identifiant ({@link MemberIdentity}) et la suivent d'eux-mêmes ; le nom enregistré avec eux
     * (lu par la version précédente de l'application) suit le renommage d'un membre de la saison en cours
     * ({@code PlanningService.updateMember}), et de même le nom restauré. Seuls les liens vers cette personne sont
     * touchés : ni un compte relié entre-temps à quelqu'un d'autre, ni un lien sans personne (rien ne se rapproche par
     * le nom).
     */
    private void restoreMemberLink(RowChange r) {
        if (!"members".equals(r.table()) || r.before() == null || r.after() == null) {
            return;
        }
        if (!(r.before().get("name") instanceof String restored) || !(r.after().get("name") instanceof String replaced)
                || restored.equalsIgnoreCase(replaced)) {
            return;
        }
        Long season = seasonService.resolve(null).getId();
        if (!Objects.equals(r.before().get("season_id"), season)) {
            return;
        }
        Long personId = r.before().get("person_id") instanceof Number p ? p.longValue() : null;
        jdbc.update("UPDATE user_member_links SET member_name = ? WHERE person_id = ?", restored,
                MemberIdentity.personOf(personId, r.rowId()));
    }

    /**
     * Remet une ligne dans son état « avant » : UPDATE si elle existe encore, sinon INSERT avec le même identifiant.
     * Les noms de colonnes viennent du JSON enregistré : seuls les noms simples ({@code [a-z_]+}) sont acceptés.
     */
    private void restoreRow(RowChange r) {
        String table = checkTable(r.table());
        // Ligne d'avant V67 : son responsable n'était qu'un nom, sans identité
        Map<String, Object> before = withResponsiblePerson(table, withDefaults(table, r.before()));
        List<String> columns = before.keySet().stream()
                .filter(c -> c.matches("[a-z_]+"))
                .toList();
        boolean exists = snapshotRow(table, r.rowId()) != null;
        Map<String, Integer> types = columnTypes(table);
        if (exists) {
            List<String> setCols = columns.stream().filter(c -> !c.equals("id")).toList();
            String sql = "UPDATE " + table + " SET "
                    + setCols.stream().map(c -> c + " = ?").collect(Collectors.joining(", "))
                    + " WHERE id = ?";
            List<Object> args = new ArrayList<>();
            setCols.forEach(c -> args.add(toSqlValue(types.get(c), before.get(c))));
            args.add(r.rowId());
            jdbc.update(sql, args.toArray());
        } else {
            String sql = "INSERT INTO " + table + " (" + String.join(", ", columns) + ") VALUES ("
                    + columns.stream().map(c -> "?").collect(Collectors.joining(", ")) + ")";
            jdbc.update(sql, columns.stream().map(c -> toSqlValue(types.get(c), before.get(c))).toArray());
        }
    }

    /** Types JDBC des colonnes de chaque table suivie (minuscules), lus une fois dans le schéma réel. */
    private final Map<String, Map<String, Integer>> columnTypes = new java.util.concurrent.ConcurrentHashMap<>();

    private Map<String, Integer> columnTypes(String table) {
        return columnTypes.computeIfAbsent(table, t -> jdbc.query("SELECT * FROM " + t + " WHERE 1 = 0", rs -> {
            java.sql.ResultSetMetaData md = rs.getMetaData();
            Map<String, Integer> types = new HashMap<>();
            for (int i = 1; i <= md.getColumnCount(); i++) {
                types.put(md.getColumnLabel(i).toLowerCase(Locale.ROOT), md.getColumnType(i));
            }
            return types;
        }));
    }

    /**
     * Ligne enregistrée avant V67, sans l'identité de la personne de son responsable
     * ({@link ResponsiblePersonConversion#PERSON_COLUMNS}) : la même, avec une identité absente — le responsable n'était
     * alors qu'un nom. Restaurer une telle ligne retire donc l'identité, qui n'irait pas avec ce nom. Toute autre ligne
     * telle quelle.
     */
    private static Map<String, Object> withResponsiblePerson(String table, Map<String, Object> row) {
        String column = ResponsiblePersonConversion.PERSON_COLUMNS.get(table);
        if (column == null || row == null || row.containsKey(column)) {
            return row;
        }
        Map<String, Object> completed = new TreeMap<>(row);
        completed.put(column, null);
        return completed;
    }

    /** Enregistre l'entrée change_log et ses lignes change_log_row ; renvoie l'identifiant de l'entrée. */
    private Long save(String label, Long revertOf, List<RowChange> changes) {
        CurrentUserService.CurrentUser user = currentUserService.current();
        GeneratedKeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO change_log (created_at, username, display_name, label, revert_of_id) VALUES (?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setTimestamp(1, Timestamp.valueOf(LocalDateTime.now()));
            ps.setString(2, user.username());
            ps.setString(3, user.displayName());
            ps.setString(4, truncate(label, MAX_LABEL_LENGTH));
            if (revertOf != null) ps.setLong(5, revertOf);
            else ps.setNull(5, Types.BIGINT);
            return ps;
        }, keyHolder);
        Map<String, Object> keys = keyHolder.getKeyList().get(0);
        long changeId = keys.entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase("id"))
                .map(e -> ((Number) e.getValue()).longValue())
                .findFirst()
                .orElseThrow();

        List<Object[]> batch = new ArrayList<>();
        for (RowChange c : changes) {
            batch.add(new Object[]{changeId, c.table(), c.rowId(), toJson(c.before()), toJson(c.after())});
        }
        if (!batch.isEmpty()) {
            jdbc.batchUpdate(
                    "INSERT INTO change_log_row (change_id, table_name, row_id, before_json, after_json) VALUES (?, ?, ?, ?, ?)",
                    batch);
        }
        return changeId;
    }

    private Optional<ChangeHeader> loadHeader(long id) {
        return jdbc.query("SELECT " + HEADER_COLUMNS + " FROM change_log WHERE id = ?", HEADER_MAPPER, id)
                .stream().findFirst();
    }

    private Map<Long, List<RowChange>> loadRows(List<Long> changeIds) {
        Map<Long, List<RowChange>> result = new HashMap<>();
        namedJdbc.query(
                "SELECT change_id, table_name, row_id, before_json, after_json FROM change_log_row "
                        + "WHERE change_id IN (:ids) ORDER BY id",
                new MapSqlParameterSource("ids", changeIds),
                rs -> {
                    var before = fromJson(rs.getString("before_json"));
                    var after = fromJson(rs.getString("after_json"));
                    // La purge peut effacer la seule différence. Comme dans diff(), ne pas rejouer une
                    // ligne identique : elle empêcherait d'annuler les autres lignes d'une restauration.
                    if (before != null && before.equals(after)) return;
                    result.computeIfAbsent(rs.getLong("change_id"), k -> new ArrayList<>()).add(new RowChange(
                            rs.getString("table_name"), rs.getLong("row_id"), before, after));
                });
        return result;
    }

    /**
     * Noms des événements, membres et saisons, pour afficher « « Loto » » plutôt que « 12 » dans l'historique.
     * Clé : nom de la colonne de référence (event_id, member_id, season_id), ou « table.colonne » pour une référence
     * propre à une table (adherents.person_id : personne d'un membre de l'association).
     */
    private Map<String, Map<Long, String>> loadNames() {
        Map<String, Map<Long, String>> names = new HashMap<>();
        Map<Long, String> events = new HashMap<>();
        jdbc.query("SELECT id, name FROM association_events", rs -> {
            events.put(rs.getLong("id"), rs.getString("name"));
        });
        Map<Long, String> members = new HashMap<>();
        jdbc.query("SELECT id, name FROM members", rs -> {
            members.put(rs.getLong("id"), rs.getString("name"));
        });
        Map<Long, String> seasons = new HashMap<>();
        jdbc.query("SELECT id, start_year FROM seasons", rs -> {
            int y = rs.getInt("start_year");
            seasons.put(rs.getLong("id"), y + "–" + (y + 1));
        });
        Map<Long, String> activities = new HashMap<>();
        jdbc.query("SELECT id, name FROM gym_activities", rs -> {
            activities.put(rs.getLong("id"), rs.getString("name"));
        });
        Map<Long, String> activityParticipants = new HashMap<>();
        jdbc.query("SELECT p.id, p.last_name, p.first_name, a.name AS activity_name "
                        + "FROM gym_activity_participants p JOIN gym_activities a ON a.id = p.activity_id",
                rs -> {
                    activityParticipants.put(rs.getLong("id"), (rs.getString("last_name") + " "
                            + rs.getString("first_name")).strip() + " — " + rs.getString("activity_name"));
                });
        Map<Long, String> accounts = new HashMap<>();
        jdbc.query("SELECT id, name FROM accounting_accounts", rs -> {
            accounts.put(rs.getLong("id"), rs.getString("name"));
        });
        Map<Long, String> natures = new HashMap<>();
        jdbc.query("SELECT id, name FROM accounting_categories", rs -> {
            natures.put(rs.getLong("id"), rs.getString("name"));
        });
        // Personne d'un membre (identité effective) → son nom dans la saison la plus récente où elle figure
        Map<Long, String> persons = new HashMap<>();
        jdbc.query("SELECT m.name, " + MemberIdentity.PERSON + " AS person FROM members m JOIN seasons s ON s.id = m.season_id "
                + "WHERE m.category = 'MEMBRE' ORDER BY s.start_year, m.id", rs -> {
            persons.put(rs.getLong("person"), rs.getString("name"));
        });
        names.put("adherents.person_id", persons);
        Map<Long, String> minutes = new HashMap<>();
        jdbc.query("SELECT id, title FROM cr_links", rs -> {
            minutes.put(rs.getLong("id"), rs.getString("title"));
        });
        names.put("cr_link_id", minutes);
        names.put("event_id", events);
        names.put("member_id", members);
        names.put("season_id", seasons);
        names.put("activity_id", activities);
        names.put("gym_activity_participant_id", activityParticipants);
        Map<Long, String> books = new HashMap<>();
        jdbc.query("SELECT id, name FROM accounting_books", rs -> {
            books.put(rs.getLong("id"), rs.getString("name"));
        });
        names.put("account_id", accounts);
        names.put("to_account_id", accounts);
        names.put("counted_in_id", accounts);
        names.put("nature_id", natures);
        Map<Long, String> scopes = new HashMap<>();
        jdbc.query("SELECT id, name FROM accounting_scopes", rs -> {
            scopes.put(rs.getLong("id"), rs.getString("name"));
        });
        names.put("scope_id", scopes);
        names.put("book_id", books);
        return names;
    }

    private static boolean requiresBureau(List<RowChange> rows) {
        return rows.stream().anyMatch(r -> BUREAU_TABLES.contains(r.table()));
    }

    // ---- Description lisible d'une ligne modifiée --------------------------------------------------

    private static String describe(RowChange r, Map<String, Map<Long, String>> names) {
        Map<String, Object> ref = r.after() != null ? r.after() : r.before();
        // (une ligne sans nom à citer — la prévision des salaires de la Gym n'en a qu'une — se dit par sa table seule)
        String entity = (TABLE_LABELS.getOrDefault(r.table(), r.table()) + " " + displayName(r.table(), ref, names)).strip();
        if (r.before() == null && r.after() == null) {
            return entity;
        }
        if (r.before() == null) {
            return "Ajout — " + entity;
        }
        if (r.after() == null) {
            return "Suppression — " + entity;
        }
        List<String> fields = new ArrayList<>();
        for (String col : r.after().keySet()) {
            if (col.equals("id") || HIDDEN_COLUMNS.contains(col)) continue;
            Object b = r.before().get(col);
            Object a = r.after().get(col);
            if (!Objects.equals(b, a)) {
                // Référence propre à une table (« adherents.person_id ») : nommée d'après sa propre liste
                String refColumn = names.containsKey(r.table() + "." + col) ? r.table() + "." + col : col;
                fields.add(TABLE_COLUMN_LABELS.getOrDefault(r.table() + "." + col, COLUMN_LABELS.getOrDefault(col, col)) + " : "
                        + formatValue(refColumn, b, names) + " → " + formatValue(refColumn, a, names));
            }
        }
        return "Modification — " + entity + (fields.isEmpty() ? "" : " (" + String.join(" ; ", fields) + ")");
    }

    private static String displayName(String table, Map<String, Object> row, Map<String, Map<Long, String>> names) {
        if (row == null) return "";
        return switch (table) {
            case "gym_activities" -> "« " + row.get("name") + " »";
            case "gym_activity_participants" -> "« " + row.get("last_name")
                    + (row.get("first_name") == null ? "" : " " + row.get("first_name")) + " » ("
                    + formatValue("activity_id", row.get("activity_id"), names) + ")";
            case "gym_activity_payments" -> "de " + row.get("amount") + " € pour "
                    + formatValue("gym_activity_participant_id", row.get("participant_id"), names);
            case "gym_activity_sessions" -> "du " + formatValue("session_date", row.get("session_date"), names)
                    + " (activité " + formatValue("activity_id", row.get("activity_id"), names) + ")";
            case "planning_tasks" -> "« " + row.get("description") + " » ("
                    + formatValue("event_id", row.get("event_id"), names).replace("« ", "").replace(" »", "") + ")";
            case "member_attendances" -> formatValue("member_id", row.get("member_id"), names)
                    + " à " + formatValue("event_id", row.get("event_id"), names);
            case "comments" -> row.get("body") instanceof String body
                    ? "« " + (body.length() > MAX_COMMENT_PREVIEW_LENGTH ? body.substring(0, MAX_COMMENT_PREVIEW_LENGTH) + "…" : body) + " »" : "";
            case "user_messages", "cr_links", "todo_items", "note_pages", "polls" -> "« " + row.get("title") + " »";
            case "poll_options", "accounting_exercises" -> "« " + row.get("label") + " »";
            // Comptabilité : jamais le libellé ni le montant d'une écriture, seulement sa date
            case "accounting_entries" -> "du " + formatValue("entry_date", row.get("entry_date"), names);
            case "accounting_attachments", "task_attachments" -> "« " + row.get("file_name") + " »";
            case "accounting_gym_forecast" -> "";
            case "accounting_gym_salary_rates" -> "à partir du " + formatValue("effective_from", row.get("effective_from"), names)
                    + " (activité " + formatValue("activity_id", row.get("activity_id"), names) + ")";
            case "poll_votes" -> "de « " + row.get("voter_name") + " »";
            case "gym_sessions" -> "du " + formatValue("session_date", row.get("session_date"), names);
            case "gym_payments" -> "de " + row.get("amount") + " €";
            case "gym_ledger_entries" -> "« " + row.get("label") + " »";
            case "adherents", "gym_participants" -> "« " + row.get("last_name")
                    + (row.get("first_name") == null ? "" : " " + row.get("first_name")) + " »";
            // Épingle d'un compte rendu : nommée par le titre de ce compte rendu
            case "cr_pins" -> formatValue("cr_link_id", row.get("cr_link_id"), names);
            case "seasons" -> row.get("start_year") instanceof Number y
                    ? "« " + y.longValue() + "–" + (y.longValue() + 1) + " »" : "";
            default -> "« " + row.get("name") + " »";
        };
    }

    private static String formatValue(String column, Object value, Map<String, Map<Long, String>> names) {
        if (value == null || (value instanceof String s && s.isBlank())) {
            return "(vide)";
        }
        if (SECRET_COLUMNS.contains(column)) {
            return "••••";
        }
        if (names.containsKey(column) && value instanceof Number n) {
            String name = names.get(column).get(n.longValue());
            return "« " + (name != null ? name : "#" + n) + " »";
        }
        if (value instanceof Boolean b) {
            return b ? "oui" : "non";
        }
        String text = value.toString();
        return "« " + (text.length() > MAX_VALUE_LENGTH ? text.substring(0, MAX_VALUE_LENGTH) + "…" : text) + " »";
    }

    // ---- Conversion des valeurs -------------------------------------------------------------------

    /**
     * Ligne comparable quelle que soit sa provenance (JDBC ou JSON) : noms de colonnes en minuscules, triés, et
     * valeurs ramenées à quelques types simples (nombres entiers en Long, dates en texte ISO…).
     */
    static Map<String, Object> normalizeRow(Map<String, Object> raw) {
        Map<String, Object> row = new TreeMap<>();
        raw.forEach((k, v) -> row.put(k.toLowerCase(Locale.ROOT), normalizeValue(v)));
        return row;
    }

    private static Object normalizeValue(Object v) {
        if (v == null) return null;
        if (v instanceof java.sql.Date d) return d.toLocalDate().toString();
        if (v instanceof LocalDate d) return d.toString();
        if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte) {
            return ((Number) v).longValue();
        }
        if (v instanceof BigInteger b) return b.longValue();
        if (v instanceof BigDecimal b) return b.scale() <= 0 ? b.longValue() : b.doubleValue();
        if (v instanceof Boolean || v instanceof String || v instanceof Double) return v;
        return v.toString();
    }

    /**
     * Valeur enregistrée en JSON, remise au type de sa colonne : une date ou une date-heure y est gardée en texte, que
     * PostgreSQL refuse dans une colonne DATE ou TIMESTAMP (H2, lui, convertit sans rien dire).
     */
    private static Object toSqlValue(Integer type, Object value) {
        if (value == null || type == null) {
            return value;
        }
        return switch (type) {
            case Types.DATE -> java.sql.Date.valueOf(value.toString());
            case Types.TIMESTAMP -> toTimestamp(value.toString());
            default -> value;
        };
    }

    /** « 2026-11-07 14:05:00.0 » (java.sql.Timestamp) ou « 2026-11-07T14:05 » (ISO) → Timestamp. */
    static Timestamp toTimestamp(String value) {
        String v = value.trim().replace('T', ' ');
        if (v.length() == 16) {
            v = v + ":00";
        }
        return Timestamp.valueOf(v);
    }

    /** Garde-fou : le nom de table est concaténé dans du SQL, il doit donc faire partie de {@link #TABLES}. */
    private static String checkTable(String table) {
        if (!TABLES.contains(table)) {
            throw new IllegalArgumentException("Table non gérée : " + table);
        }
        return table;
    }

    String toJson(Map<String, Object> row) {
        if (row == null) return null;
        try {
            return objectMapper.writeValueAsString(row);
        } catch (JacksonException e) {
            throw new IllegalStateException(e);
        }
    }

    Map<String, Object> fromJson(String json) {
        if (json == null) return null;
        try {
            Map<String, Object> raw = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
            return normalizeRow(raw);
        } catch (JacksonException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
