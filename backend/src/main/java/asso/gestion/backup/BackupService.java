package asso.gestion.backup;

import asso.gestion.member.ResponsiblePersonConversion;
import asso.gestion.mytasks.MemberLinkConversion;
import asso.gestion.config.JsonValues;
import asso.gestion.config.Organization;
import asso.gestion.config.OrganizationLogo;
import asso.gestion.config.OrganizationStore;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import asso.gestion.admin.AdminCategoryService;
import asso.gestion.crypto.PasswordCipher;
import asso.gestion.favorite.FavoriteService;
import asso.gestion.festival.FestivalAdminCategoryService;
import asso.gestion.history.AuthorAccountConversion;
import asso.gestion.history.ChangeLogService;
import asso.gestion.note.NoteHtmlSanitizer;
import asso.gestion.security.CurrentUserService;
import asso.gestion.service.SeasonService;
import asso.gestion.settings.SettingsService;
import asso.gestion.setup.InstallationReminders;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.ResultSetMetaData;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Sauvegarde complète des données (administrateurs) : un fichier JSON contenant toutes les tables métier
 * (saisons, événements, tâches et commentaires, membres, adhérents, présences, Administratif avec mots de passe,
 * messages et leur lecture, comptes rendus, À faire, Notes (sections, pages et sous-pages), Stocks, Sondages (propositions
 * et votes), Gym (participants, paiements, séances, compte), comptes Microsoft 365 (nom d'affichage, image, adresse e-mail personnelle, préférences d'e-mail, thèmes
 * Ordinateur / Smartphone), liens « Je suis : … » des comptes, paramètres de l'application, identité de l'association
 * réglée par les administrateurs : textes et logo).
 * <p>
 * L'import remplace toutes ces données par celles du fichier, dans une seule transaction (rien n'est modifié en
 * cas d'erreur), et est enregistré dans l'Historique : il peut donc être annulé. Les rappels Flyway propres à
 * l'installation sont ensuite rejoués ({@link InstallationReminders}) : une sauvegarde plus ancienne est réconciliée
 * sans attendre le démarrage suivant, de même que la conversion des liens compte → membre d'un fichier d'avant
 * l'identifiant de personne ({@link MemberLinkConversion}), celle des responsables d'un fichier d'avant l'identité de
 * leur personne ({@link ResponsiblePersonConversion}) et le compte de l'auteur des lignes qui n'en ont pas, retrouvé
 * dans l'Historique ({@link AuthorAccountConversion} : fichier d'avant V66). Les mots de passe « Administratif »,
 * chiffrés en base, figurent en clair dans le fichier (sauvegarde portable) et sont chiffrés de nouveau à l'import.
 * L'historique lui-même, le journal des ouvertures (rapport hebdomadaire), la messagerie (voulu), les notifications,
 * les appareils enregistrés, le suivi d'activité (limites et alertes), les verrous d'édition, le lien SharePoint
 * (configuration), l'état de la sauvegarde quotidienne dans SharePoint et le marqueur « base déjà mise en service »
 * ne font pas partie de la sauvegarde.
 * <p>
 * Une nouvelle table métier doit être ajoutée à {@link #TABLES} (et à {@link #OPTIONAL_TABLES} pour pouvoir encore
 * importer les anciens fichiers). Le fichier contient des mots de passe en clair : il doit être conservé en lieu sûr.
 */
@Service
public class BackupService {

    private static final Logger log = LoggerFactory.getLogger(BackupService.class);

    /** Longueur montrée du format d'un fichier refusé (au-delà : coupé, suivi de « … »). */
    private static final int SHOWN_FORMAT_LENGTH = 60;

    /** Version du format : un fichier d'une version plus récente est refusé. */
    static final int VERSION = 1;

    /** Ordre des clés étrangères : parents d'abord (insertion), enfants d'abord (suppression). */
    static final List<String> TABLES = List.of(
            "seasons", "association_events", "members", "adherents", "admin_categories", "admin_accounts", "planning_tasks",
            "member_attendances", "user_messages", "user_message_dismissals", "cr_links", "cr_pins", "cr_pin_dismissals",
            "todo_items", "comments",
            "task_attachments", "note_sections", "note_pages", "stock_categories", "stock_references", "stock_items",
            "festival_references", "festival_participants", "festival_stock_categories", "festival_stock_items",
            "festival_admin_categories", "festival_admin_entries", "polls", "poll_options", "poll_votes",
            "gym_activities", "gym_activity_participants", "gym_activity_payments", "gym_activity_sessions",
            "gym_participants", "gym_payments", "gym_sessions", "gym_ledger_entries",
            "accounting_books", "accounting_accounts", "accounting_categories", "accounting_scopes", "accounting_payment_modes",
            "accounting_exercises", "accounting_entries", "accounting_attachments", "accounting_gym_forecast",
            "accounting_gym_salary_rates",
            "photos", "photo_comments", "photo_reactions", "photo_favorites", "favorites",
            "app_users", "user_member_links", "app_settings", "org_logo");

    /** Tables apparues après les premières versions : absentes d'un ancien fichier = vides. */
    private static final Set<String> OPTIONAL_TABLES = Set.of("user_messages", "user_message_dismissals", "cr_links",
            "cr_pins", "cr_pin_dismissals",
            "todo_items", "comments", "task_attachments", "note_sections", "note_pages", "stock_categories", "stock_references", "stock_items",
            "festival_references", "festival_participants", "festival_stock_categories", "festival_stock_items",
            "festival_admin_categories", "festival_admin_entries",
            "polls", "poll_options", "poll_votes",
            "gym_activities", "gym_activity_participants", "gym_activity_payments", "gym_activity_sessions",
            "gym_participants", "gym_payments", "gym_sessions", "gym_ledger_entries",
            "accounting_books", "accounting_accounts", "accounting_categories", "accounting_scopes", "accounting_payment_modes",
            "accounting_exercises", "accounting_entries", "accounting_attachments", "accounting_gym_forecast",
            "accounting_gym_salary_rates",
            "photos", "photo_comments", "photo_reactions", "photo_favorites", "favorites",
            "user_member_links", "adherents", "app_users", "admin_categories", "org_logo");

    /** Tables avec un identifiant auto-incrémenté, à recaler après l'import. */
    private static final List<String> IDENTITY_TABLES = List.of(
            "seasons", "association_events", "members", "adherents", "admin_categories", "admin_accounts", "planning_tasks",
            "member_attendances", "user_messages", "cr_links", "cr_pins", "todo_items", "comments", "task_attachments", "note_sections",
            "note_pages", "stock_categories", "stock_references", "stock_items", "festival_references", "festival_participants",
            "festival_stock_categories", "festival_stock_items", "festival_admin_categories", "festival_admin_entries",
            "polls", "poll_options", "poll_votes",
            "gym_activities", "gym_activity_participants", "gym_activity_payments", "gym_activity_sessions",
            "gym_participants", "gym_payments", "gym_sessions", "gym_ledger_entries",
            "accounting_books", "accounting_accounts", "accounting_categories", "accounting_scopes", "accounting_payment_modes",
            "accounting_exercises", "accounting_entries", "accounting_attachments", "accounting_gym_forecast",
            "accounting_gym_salary_rates",
            "photos", "photo_comments");

    /**
     * Galerie photos : les fichiers sont dans SharePoint et ces tables ne sont pas suivies par l'Historique (l'annulation
     * d'un import ne les restaure pas). Une sauvegarde antérieure à la galerie ne les vide donc pas : l'index, les
     * commentaires, les réactions et les favoris actuels sont conservés.
     */
    private static final Set<String> GALLERY_TABLES = Set.of("photos", "photo_comments", "photo_reactions", "photo_favorites");

    /**
     * Logo de l'association choisi par les administrateurs : table non suivie par l'Historique. Une sauvegarde
     * antérieure à ce réglage (sans la table) laisse le logo en place ; une table présente mais vide rétablit le logo
     * d'origine. Les textes de l'identité (nom, sigle…) sont des paramètres ({@code app_settings}, clés {@code org_…}).
     */
    private static final String LOGO_TABLE = "org_logo";

    /**
     * Paramètres qui ne viennent pas du fichier : ancien lien SharePoint (désormais dans la configuration), état de la
     * sauvegarde quotidienne et de l'export hebdomadaire de la comptabilité dans SharePoint (dernière réussite,
     * dernière erreur), marqueur « base déjà mise en service » ({@link SettingsService#FIRST_START}), passage de la
     * conversion des liens compte → membre ({@link MemberLinkConversion#CONVERTED_AT}) et de celle des responsables
     * ({@link ResponsiblePersonConversion#CONVERTED_AT}, {@link ResponsiblePersonConversion#CONVERTED_IDS}), propres à
     * chaque serveur. Ils ne sont pas exportés, et un import ne les remplace pas.
     */
    private static final Set<String> IGNORED_SETTINGS = Stream.of(Stream.of("sharepoint_url", SettingsService.FIRST_START,
                            MemberLinkConversion.CONVERTED_AT, ResponsiblePersonConversion.CONVERTED_AT,
                            ResponsiblePersonConversion.CONVERTED_IDS),
                    SettingsService.BACKUP_STATE_KEYS.stream(), SettingsService.ACCOUNTING_EXPORT_STATE_KEYS.stream())
            .flatMap(keys -> keys).collect(Collectors.toUnmodifiableSet());

    /** Nombre de lignes importées par table. */
    public record ImportSummary(Map<String, Integer> rows) {}

    /**
     * Données importées, mais reprise propre à l'installation en échec (ses rappels Flyway n'ont pas pu être rejoués).
     * Le message, écrit pour les administrateurs, dit de NE PAS redémarrer l'application : les rappels sont exécutés à
     * chaque démarrage, sur les mêmes données — s'ils échouent encore, l'application ne démarre plus, et il n'y a plus
     * d'écran pour importer. Le geste sûr : importer, application en marche, la sauvegarde d'avant cet import (un import
     * rejoue les rappels ; réimporter le même fichier échouerait de nouveau).
     */
    public static class RemindersFailedException extends RuntimeException {
        public RemindersFailedException(Throwable cause) {
            super("Les données sont importées, mais la reprise propre à l'installation a échoué. "
                    + "Ne redémarrez pas l'application (elle pourrait ne plus démarrer) : importez la sauvegarde d'avant cet "
                    + "import ; si l'erreur persiste, lisez le journal du serveur avant tout redémarrage. D'ici là, certains "
                    + "réglages (les rubriques masquées, par exemple) peuvent ne pas être appliqués.", cause);
        }
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final ChangeLogService changeLog;
    private final CurrentUserService currentUser;
    private final PasswordCipher cipher;
    private final Organization organization;
    private final OrganizationStore organizationStore;
    private final OrganizationLogo organizationLogo;
    private final BackupName name;
    private final InstallationReminders reminders;
    private final SeasonService seasons;
    private final MemberLinkConversion memberLinks;
    private final ResponsiblePersonConversion responsiblePersons;
    private final AuthorAccountConversion authors;

    public BackupService(JdbcTemplate jdbc, ObjectMapper json, ChangeLogService changeLog, CurrentUserService currentUser,
                         PasswordCipher cipher, Organization organization, OrganizationStore organizationStore,
                         OrganizationLogo organizationLogo, BackupName name, InstallationReminders reminders,
                         SeasonService seasons, MemberLinkConversion memberLinks,
                         ResponsiblePersonConversion responsiblePersons, AuthorAccountConversion authors) {
        this.memberLinks = memberLinks;
        this.responsiblePersons = responsiblePersons;
        this.authors = authors;
        this.reminders = reminders;
        this.name = name;
        this.seasons = seasons;
        this.organization = organization;
        this.organizationStore = organizationStore;
        this.organizationLogo = organizationLogo;
        this.cipher = cipher;
        this.jdbc = jdbc;
        this.json = json;
        this.changeLog = changeLog;
        this.currentUser = currentUser;
    }

    /** Nom de la sauvegarde : format du fichier ({@code <nom>-backup}), nom des fichiers exportés et déposés. */
    public BackupName name() {
        return name;
    }

    /** Toutes les tables de {@link #TABLES} (mots de passe déchiffrés), avec la date et l'auteur de l'export. */
    public ObjectNode export() {
        return export(currentUser.current().displayName());
    }

    /** @param exportedBy auteur inscrit dans le fichier (la sauvegarde planifiée n'a pas d'utilisateur connecté) */
    public ObjectNode export(String exportedBy) {
        ObjectNode root = json.createObjectNode();
        root.put("format", name.format());
        root.put("version", VERSION);
        root.put("exportedAt", LocalDateTime.now(ZoneId.of("Europe/Paris")).withNano(0).toString());
        root.put("exportedBy", exportedBy);
        ObjectNode tables = root.putObject("tables");
        for (String table : TABLES) {
            ArrayNode rows = tables.putArray(table);
            for (Map<String, Object> raw : jdbc.queryForList("SELECT * FROM " + table + orderBy(table))) {
                Map<String, Object> values = new TreeMap<>(lowerKeys(raw));
                if (table.equals("app_settings") && IGNORED_SETTINGS.contains(String.valueOf(values.get("setting_key")))) {
                    continue;
                }
                // Valeurs chiffrées en base : en clair dans le fichier, qui se relit ainsi sur un serveur d'une autre clé
                for (Map.Entry<String, Object> value : values.entrySet()) {
                    if (encryptedColumn(table, value.getKey()) && value.getValue() instanceof String encrypted) {
                        value.setValue(cipher.decrypt(encrypted));
                    }
                }
                ObjectNode row = rows.addObject();
                values.forEach((k, v) -> row.set(k, json.valueToTree(exportValue(v))));
            }
        }
        return root;
    }

    /**
     * Remplace toutes les données par celles du fichier (une seule transaction, enregistrée dans l'historique).
     * Un fichier sans la table
     * {@code photos} laisse la galerie telle qu'elle est ({@link #GALLERY_TABLES}), un fichier sans la table du logo
     * laisse le logo en place. Une fois la transaction validée, les rappels propres à l'installation sont rejoués
     * (jamais si l'import échoue) ; l'identité de l'association (textes et logo du fichier, tels que les rappels les
     * laissent) s'applique aussitôt.
     *
     * @throws RemindersFailedException rappels en erreur : l'import reste fait
     */
    public ImportSummary importAll(JsonNode file) {
        Map<String, List<JsonNode>> data = validate(file);
        JsonNode photos = file.path("tables").get("photos");
        if (photos == null || photos.isNull()) {
            data.keySet().removeAll(GALLERY_TABLES);
        }
        JsonNode logo = file.path("tables").get(LOGO_TABLE);
        if (logo == null || logo.isNull()) {
            data.remove(LOGO_TABLE);
        }
        String label = "Import des données (sauvegarde du "
                + Optional.ofNullable(file.get("exportedAt")).map(JsonValues::text).map(s -> s.replace('T', ' ')).orElse("?")
                + ")";
        JsonNode salaryRates = file.path("tables").get("accounting_gym_salary_rates");
        boolean oldSalaryHistory = salaryRates == null || salaryRates.isNull();
        Map<String, Long> previousMaxIds = maxIds();
        List<String> legacyLinks = legacyMemberLinks(data);
        Map<String, List<Long>> legacyResponsibles = legacyResponsibles(data);
        ImportSummary summary;
        RuntimeException remindersFailure = null;
        try {
            summary = changeLog.record(label, () -> replaceAll(data, oldSalaryHistory));
            // Transaction validée. Les compteurs d'identifiants sont recalés avant le rejeu : un rappel qui insère ne
            // reçoit pas l'identifiant d'une ligne importée
            resetIdentities(previousMaxIds);
            // Flyway, qui travaille sur sa propre connexion, voit les données importées
            try {
                reminders.replay();
            } catch (RuntimeException e) {
                log.error("Import des données : la reprise propre à l'installation a échoué (rappels Flyway non rejoués)", e);
                remindersFailure = e;
            }
            // Liens compte → membre d'un fichier d'avant l'identifiant de personne : convertis, une fois ; un fichier récent
            // ne convertit rien (une erreur est seulement journalisée : l'import reste fait)
            memberLinks.afterImport(legacyLinks);
            // Responsables d'un fichier d'avant l'identité de leur personne (V67) : convertis, une fois ; de même
            responsiblePersons.afterImport(legacyResponsibles);
            // Lignes sans le compte de leur auteur (fichier d'avant V66) : retrouvé dans l'Historique s'il ne laisse
            // aucun doute — jamais pour ce que l'import vient de créer (une erreur est seulement journalisée)
            authors.afterImport();
        } finally {
            // Identité de l'association : relue tout de suite, que l'import ait abouti ou non
            organizationLogo.forget();
            organization.refresh();
        }
        if (remindersFailure != null) {
            throw new RemindersFailedException(remindersFailure);
        }
        return summary;
    }

    /**
     * Comptes des liens compte → membre d'un fichier d'avant V63 (lignes sans la clé {@code person_id}) ; vide pour un
     * fichier récent ou sans lien.
     */
    private static List<String> legacyMemberLinks(Map<String, List<JsonNode>> data) {
        List<JsonNode> rows = data.getOrDefault("user_member_links", List.of());
        if (rows.stream().allMatch(row -> row.has("person_id"))) {
            return List.of();
        }
        return rows.stream().filter(row -> !row.has("person_id")).map(row -> JsonValues.text(row.path("username"), ""))
                .filter(u -> !u.isBlank()).toList();
    }

    /**
     * Lignes des responsables d'un fichier d'avant V67, par table : identifiants des lignes sans la colonne de l'identité
     * de la personne ({@link ResponsiblePersonConversion#PERSON_COLUMNS}) ; vide pour un fichier récent.
     */
    private static Map<String, List<Long>> legacyResponsibles(Map<String, List<JsonNode>> data) {
        Map<String, List<Long>> legacy = new HashMap<>();
        ResponsiblePersonConversion.PERSON_COLUMNS.forEach((table, column) -> {
            List<Long> ids = data.getOrDefault(table, List.of()).stream().filter(row -> !row.has(column))
                    .map(row -> JsonValues.asLong(row.path("id"), 0)).filter(id -> id > 0).toList();
            if (!ids.isEmpty()) {
                legacy.put(table, ids);
            }
        });
        return legacy;
    }

    // ------------------------------------------------------------------------------------------------

    /**
     * Suite du message de refus quand le fichier porte un autre format — la sauvegarde d'une autre installation (autre
     * {@code ORG_BACKUP_NAME}) : format reçu et format attendu. Le format reçu vient d'un fichier quelconque : il est
     * coupé à {@link #SHOWN_FORMAT_LENGTH} caractères (sans séparer les deux moitiés d'un caractère) et n'entre que dans
     * ce message. Vide dans les autres cas (pas de format, format qui n'est pas un texte, format attendu sans tables).
     */
    private String otherFormat(JsonNode file) {
        JsonNode format = file == null ? null : file.get("format");
        if (format == null || !format.isString() || format.stringValue().isEmpty() || name.format().equals(format.stringValue())) {
            return "";
        }
        String received = format.stringValue();
        if (received.length() > SHOWN_FORMAT_LENGTH) {
            int cut = Character.isHighSurrogate(received.charAt(SHOWN_FORMAT_LENGTH - 1)) ? SHOWN_FORMAT_LENGTH - 1 : SHOWN_FORMAT_LENGTH;
            received = received.substring(0, cut) + "…";
        }
        return " (format « " + received + " » ; attendu : « " + name.format() + " »)";
    }

    /** Vérifie le format et renvoie les lignes de chaque table (table optionnelle absente = liste vide). */
    private Map<String, List<JsonNode>> validate(JsonNode file) {
        if (file == null || !name.format().equals(JsonValues.text(file.path("format"))) || !file.path("tables").isObject()) {
            throw new IllegalArgumentException("Ce fichier n'est pas une sauvegarde " + organization.appName() + otherFormat(file));
        }
        if (JsonValues.asInt(file.path("version")) > VERSION) {
            throw new IllegalArgumentException("Sauvegarde produite par une version plus récente de l'application");
        }
        Map<String, List<JsonNode>> data = new LinkedHashMap<>();
        for (String table : TABLES) {
            JsonNode rows = file.path("tables").get(table);
            if (rows == null || rows.isNull()) {
                if (!OPTIONAL_TABLES.contains(table)) {
                    throw new IllegalArgumentException("Sauvegarde incomplète : table « " + table + " » absente");
                }
                data.put(table, List.of());
                continue;
            }
            if (!rows.isArray()) {
                throw new IllegalArgumentException("Sauvegarde invalide : « " + table + " » doit être une liste");
            }
            List<JsonNode> list = new ArrayList<>();
            rows.forEach(list::add);
            data.put(table, list);
        }
        if (data.get("seasons").isEmpty()) {
            throw new IllegalArgumentException("Sauvegarde invalide : aucune saison");
        }
        return data;
    }

    /**
     * Vide les tables puis insère les lignes du fichier. Une erreur SQL devient un message affichable ; la transaction
     * ouverte par {@code changeLog.record} est alors annulée (rien n'est modifié).
     */
    private ImportSummary replaceAll(Map<String, List<JsonNode>> data, boolean oldSalaryHistory) {
        try {
            // Galerie conservée : supprimer les activités détache ses photos (clé étrangère « SET NULL ») ; le lien est
            // rétabli pour les activités que le fichier ramène
            List<Map<String, Object>> photoEvents = data.containsKey("photos") ? List.of()
                    : jdbc.queryForList("SELECT id, event_id FROM photos WHERE event_id IS NOT NULL");
            deleteAll(data.keySet());
            ImportSummary summary = new ImportSummary(insertAll(data));
            if (oldSalaryHistory) {
                restoreLegacySalaryRate();
            }
            // Favoris personnels : pas de clé étrangère vers leurs éléments ; ceux dont l'élément n'est pas dans le
            // fichier sont retirés (les compteurs d'identifiants vont être recalés)
            FavoriteService.purgeOrphans(jdbc);
            for (Map<String, Object> photo : photoEvents) {
                jdbc.update("UPDATE photos SET event_id = ? WHERE id = ? AND EXISTS (SELECT 1 FROM association_events e WHERE e.id = ?)",
                        photo.get("event_id"), photo.get("id"), photo.get("event_id"));
            }
            return summary;
        } catch (DataAccessException e) {
            Throwable root = e.getMostSpecificCause();
            throw new IllegalArgumentException("Import impossible, aucune donnée n'a été modifiée : "
                    + (root.getMessage() == null ? e.getMessage() : root.getMessage().lines().findFirst().orElse("")), e);
        }
    }

    /**
     * Une sauvegarde antérieure à V57 ne contient que le taux courant de la Gym historique. Le reprendre dans
     * l'historique évite qu'un import accepté rende la nouvelle prévision sans tarif.
     */
    private void restoreLegacySalaryRate() {
        List<Map<String, Object>> rates = jdbc.queryForList(
                "SELECT session_rate_enc, updated_at, updated_by FROM accounting_gym_forecast "
                        + "WHERE session_rate_enc IS NOT NULL ORDER BY id");
        if (rates.isEmpty()) {
            return;
        }
        List<Long> activityIds = jdbc.query("SELECT id FROM gym_activities WHERE legacy_storage = TRUE",
                (rs, i) -> rs.getLong(1));
        if (activityIds.isEmpty()) {
            return;
        }
        Map<String, Object> rate = rates.getFirst();
        LocalDate seasonStart = seasons.resolve(null).getStartDate();
        jdbc.update("INSERT INTO accounting_gym_salary_rates "
                        + "(activity_id, effective_from, session_rate_enc, updated_at, updated_by) VALUES (?, ?, ?, ?, ?)",
                activityIds.getFirst(), java.sql.Date.valueOf(seasonStart), rate.get("session_rate_enc"),
                rate.get("updated_at"), rate.get("updated_by"));
    }

    /**
     * Les tables de la sauvegarde dans l'ordre où elles se vident sans heurter une clé étrangère : enfants d'abord.
     * Sert à l'import et au démarrage sur une base vide ({@code setup.FirstStart}).
     */
    public static List<String> tablesChildrenFirst() {
        List<String> reversed = new ArrayList<>(TABLES);
        Collections.reverse(reversed);
        return reversed;
    }

    /** Vide les tables à remplacer, enfants d'abord ; les paramètres ignorés ({@link #IGNORED_SETTINGS}) sont conservés. */
    private void deleteAll(Set<String> replaced) {
        for (String table : tablesChildrenFirst()) {
            if (!replaced.contains(table)) {
                continue;
            }
            if (table.equals("app_settings")) {
                jdbc.update("DELETE FROM app_settings WHERE setting_key NOT IN ("
                        + IGNORED_SETTINGS.stream().map(k -> "'" + k + "'").collect(Collectors.joining(", ")) + ")");
            } else {
                jdbc.update("DELETE FROM " + table);
            }
        }
    }

    /** Insère les lignes du fichier, parents d'abord ; renvoie le nombre de lignes insérées par table. */
    private Map<String, Integer> insertAll(Map<String, List<JsonNode>> data) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String table : TABLES) {
            if (!data.containsKey(table)) {
                continue;
            }
            Map<String, Integer> types = columnTypes(table);
            int count = 0;
            for (JsonNode row : data.get(table)) {
                if (table.equals("app_settings") && IGNORED_SETTINGS.contains(JsonValues.text(row.path("setting_key")))) {
                    continue;
                }
                if (table.equals(LOGO_TABLE)) {
                    insertLogo(row);
                } else {
                    insert(table, row, types);
                }
                count++;
            }
            // Ancienne sauvegarde sans catégories « Administratif » : catégories par défaut (entrées → « Administratif »)
            if (table.equals("admin_categories") && count == 0) {
                AdminCategoryService.insertDefaults(jdbc);
            }
            // De même pour l'Administratif de la fête (sauvegarde d'avant V62) : ses fiches vont dans « Administratif »
            if (table.equals("festival_admin_categories") && count == 0) {
                FestivalAdminCategoryService.insertDefaults(jdbc);
            }
            counts.put(table, count);
        }
        return counts;
    }

    /**
     * Logo de l'association : le fichier peut avoir été modifié à la main, l'image est donc validée et ré-encodée comme
     * à son envoi (PNG ou JPEG reconnus par leur signature) ; une image invalide fait refuser tout l'import.
     */
    private void insertLogo(JsonNode row) {
        long version = JsonValues.asLong(row.path("version"), 0);
        if (!row.isObject() || version <= 0 || !row.path("content").isString()) {
            throw new IllegalArgumentException("Sauvegarde invalide : Logo de l'association incorrect");
        }
        LocalDateTime updatedAt;
        try {
            updatedAt = LocalDateTime.parse(JsonValues.text(row.path("updated_at")));
        } catch (RuntimeException e) {
            updatedAt = LocalDateTime.now();
        }
        String updatedBy = row.path("updated_by").isString() ? JsonValues.text(row.path("updated_by")) : null;
        organizationStore.restoreLogo(version, OrganizationLogo.normalizeBase64(JsonValues.text(row.path("content"))), updatedAt,
                updatedBy == null || updatedBy.length() <= 255 ? updatedBy : updatedBy.substring(0, 255));
    }

    /** Insère une ligne ; les mots de passe en clair sont chiffrés au passage. */
    private void insert(String table, JsonNode row, Map<String, Integer> types) {
        if (!row.isObject()) {
            throw new IllegalArgumentException("Sauvegarde invalide : ligne de « " + table + " » incorrecte");
        }
        List<String> columns = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        row.properties().forEach(f -> {
            String column = f.getKey().toLowerCase(Locale.ROOT);
            Integer type = types.get(column);
            // Colonnes inconnues (fichier d'une autre version) ignorées ; noms vérifiés contre le schéma
            if (type != null) {
                columns.add(column);
                Object value = toSqlValue(f.getValue(), type, table + "." + column);
                // Le fichier peut avoir été modifié à la main : le HTML des notes est assaini comme à la saisie
                if (table.equals("note_pages") && column.equals("body") && value instanceof String html) {
                    value = NoteHtmlSanitizer.sanitize(html);
                }
                if (encryptedColumn(table, column) && value instanceof String plain) {
                    value = table.startsWith(ACCOUNTING) ? accountingValue(table, column, plain)
                            : table.equals(FESTIVAL_ADMIN) && column.endsWith("_enc") ? festivalValue(plain)
                            : cipher.encryptIfNeeded(plain);
                }
                // Anciennes colonnes en clair de la fête (V60) : jamais écrites, rien n'y est repris d'un fichier
                if (table.equals(FESTIVAL_ADMIN) && (column.equals("contact") || column.equals("notes"))) {
                    value = "";
                }
                values.add(value);
            }
        });
        if (columns.isEmpty()) {
            throw new IllegalArgumentException("Sauvegarde invalide : ligne vide dans « " + table + " »");
        }
        jdbc.update("INSERT INTO " + table + " (" + String.join(", ", columns) + ") VALUES ("
                + columns.stream().map(c -> "?").collect(Collectors.joining(", ")) + ")", values.toArray());
    }

    private static final String ACCOUNTING = "accounting_";
    private static final String FESTIVAL_ADMIN = "festival_admin_entries";

    /**
     * Colonne chiffrée en base (voir PasswordCipher), en clair dans le fichier : mot de passe de l'Administratif
     * (général et de la fête), colonnes « *_enc » de la comptabilité (montant, libellé, tiers, référence, solde de
     * départ, tarif par séance) et des fiches administratives de la fête (interlocuteur, commentaire).
     */
    private static boolean encryptedColumn(String table, String column) {
        return ((table.equals("admin_accounts") || table.equals(FESTIVAL_ADMIN)) && column.equals("password"))
                || ((table.startsWith(ACCOUNTING) || table.equals(FESTIVAL_ADMIN)) && column.endsWith("_enc"));
    }

    /** Fiche de la fête : texte du fichier rechiffré, jamais enregistré en clair ; une valeur chiffrée illisible est refusée. */
    private String festivalValue(String text) {
        String clear;
        try {
            clear = cipher.decrypt(text);
        } catch (IllegalStateException e) {
            clear = null;
        }
        if (clear == null || PasswordCipher.isEncrypted(clear)) {
            throw new IllegalArgumentException("Sauvegarde invalide : fiche administrative de la fête illisible");
        }
        return cipher.encryptRequired(clear);
    }

    /**
     * Valeur de la comptabilité lue dans le fichier, rechiffrée. Le fichier a pu être modifié à la main : un montant doit
     * se relire, et un texte qui se présente comme une valeur chiffrée doit se déchiffrer ici — gardé tel quel, il
     * rendrait tout l'écran de la comptabilité illisible. Une valeur incorrecte fait refuser tout l'import.
     */
    private String accountingValue(String table, String column, String text) {
        String clear;
        try {
            clear = cipher.decrypt(text);
        } catch (IllegalStateException e) {
            clear = null;
        }
        String amount = column.equals("amount_enc") || column.equals("session_rate_enc") ? "\\d{1,7}(\\.\\d{1,2})?"
                : column.equals("opening_enc") ? "-?\\d{1,7}(\\.\\d{1,2})?" : null;
        if (clear == null || PasswordCipher.isEncrypted(clear) || (amount != null && !clear.matches(amount))) {
            throw new IllegalArgumentException("Sauvegarde invalide : valeur illisible dans la comptabilité (" + table + "." + column + ")");
        }
        // Jamais en clair en base : un serveur sans clé de chiffrement refuse l'import d'une comptabilité
        return cipher.encryptRequired(clear);
    }

    /** Colonnes de la table (minuscules) → type JDBC, lus dans le schéma réel. */
    private Map<String, Integer> columnTypes(String table) {
        return jdbc.query("SELECT * FROM " + table + " WHERE 1 = 0", rs -> {
            ResultSetMetaData md = rs.getMetaData();
            Map<String, Integer> types = new HashMap<>();
            for (int i = 1; i <= md.getColumnCount(); i++) {
                types.put(md.getColumnLabel(i).toLowerCase(Locale.ROOT), md.getColumnType(i));
            }
            return types;
        });
    }

    /** Valeur JSON convertie selon le type JDBC de la colonne ; IllegalArgumentException si elle est invalide. */
    private static Object toSqlValue(JsonNode v, int type, String column) {
        if (v == null || v.isNull()) {
            return null;
        }
        try {
            return switch (type) {
                case Types.BIGINT, Types.INTEGER, Types.SMALLINT, Types.TINYINT -> JsonValues.asLong(v);
                case Types.BOOLEAN, Types.BIT -> v.isBoolean() ? v.booleanValue() : Boolean.parseBoolean(JsonValues.text(v));
                case Types.DATE -> java.sql.Date.valueOf(LocalDate.parse(JsonValues.text(v)));
                case Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE -> Timestamp.valueOf(LocalDateTime.parse(JsonValues.text(v)));
                case Types.DECIMAL, Types.NUMERIC, Types.DOUBLE, Types.FLOAT, Types.REAL -> new BigDecimal(JsonValues.text(v));
                default -> v.isString() ? JsonValues.text(v) : v.toString();
            };
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Valeur invalide pour " + column + " : " + v);
        }
    }

    /** Valeur JDBC convertie en valeur JSON simple (dates au format ISO). */
    private static Object exportValue(Object v) {
        if (v == null) return null;
        if (v instanceof java.sql.Date d) return d.toLocalDate().toString();
        if (v instanceof Timestamp t) return t.toLocalDateTime().toString();
        if (v instanceof LocalDate || v instanceof LocalDateTime) return v.toString();
        if (v instanceof OffsetDateTime o) return o.toLocalDateTime().toString();
        if (v instanceof Number || v instanceof Boolean || v instanceof String) return v;
        return v.toString();
    }

    private static Map<String, Object> lowerKeys(Map<String, Object> raw) {
        Map<String, Object> row = new LinkedHashMap<>();
        raw.forEach((k, v) -> row.put(k.toLowerCase(Locale.ROOT), v));
        return row;
    }

    /** Ordre stable des lignes exportées (fichiers comparables d'un export à l'autre). */
    private static String orderBy(String table) {
        return switch (table) {
            case "user_message_dismissals" -> " ORDER BY message_id, username, kind";
            case "cr_pin_dismissals" -> " ORDER BY pin_id, username";
            case "user_member_links", "app_users" -> " ORDER BY username";
            case "app_settings" -> " ORDER BY setting_key";
            case "photo_reactions", "photo_favorites" -> " ORDER BY photo_id, username";
            case "favorites" -> " ORDER BY username, kind, item_id";
            default -> " ORDER BY id";
        };
    }

    /** Plus grand identifiant de chaque table auto-incrémentée (0 si vide). */
    private Map<String, Long> maxIds() {
        Map<String, Long> max = new HashMap<>();
        for (String table : IDENTITY_TABLES) {
            Long value = jdbc.queryForObject("SELECT MAX(id) FROM " + table, Long.class);
            max.put(table, value == null ? 0L : value);
        }
        return max;
    }

    /**
     * Les identifiants importés sont conservés : les compteurs sont recalés au-delà du plus grand identifiant importé
     * et de ceux d'avant l'import (qu'une annulation de l'import réinsère).
     */
    private void resetIdentities(Map<String, Long> previousMaxIds) {
        Map<String, Long> now = maxIds();
        // Même une ligne absente avant et après l'import peut revenir par une restauration à date.
        jdbc.query("SELECT table_name, MAX(row_id) FROM change_log_row GROUP BY table_name", rs -> {
            now.merge(rs.getString(1), rs.getLong(2), Math::max);
        });
        for (String table : IDENTITY_TABLES) {
            long next = Math.max(now.get(table), previousMaxIds.getOrDefault(table, 0L)) + 1;
            jdbc.execute("ALTER TABLE " + table + " ALTER COLUMN id RESTART WITH " + next);
        }
    }
}
