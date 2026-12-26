package asso.gestion.settings;

import asso.gestion.config.Organization;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Paramètres généraux de l'application, communs à tous les utilisateurs (rubrique Administration) :
 * <ul>
 *   <li>seuils de présence (couleurs de la matrice des présences) ;</li>
 *   <li>ordre des menus, onglets affichés dans un autre menu et onglets masqués, par appareil ; libellés des menus
 *       et des onglets ({@link NavCatalog}, {@link NavLayout}) ;</li>
 *   <li>apparence par défaut (densité, taille du texte, flèches des fiches, fermeture des fenêtres) ;</li>
 *   <li>messagerie, ordre des vues Liste et Tableau, galerie photos (dossier, présentation, miniatures) ;</li>
 *   <li>interrupteurs : lecture seule ({@code ReadOnlyModeFilter}), mails récapitulatifs, rapport hebdomadaire,
 *       sauvegarde quotidienne dans SharePoint (et son état : dernière réussite, dernière erreur) ;</li>
 *   <li>lien SharePoint (lecture seule : défini uniquement dans la configuration, {@code asso.sharepoint-url}) ;</li>
 *   <li>identité de l'association ({@link Organization} : configuration {@code asso.org.*}, ou réglage des
 *       administrateurs enregistré par {@link OrganizationSettingsService}), jointe à la réponse pour l'interface.</li>
 * </ul>
 * Stockage : table clé / valeur {@code app_settings} (valeurs texte ; listes séparées par des virgules). Une clé absente
 * prend sa valeur par défaut. Modification : administrateurs uniquement (SecurityConfig, {@code PUT /api/settings}).
 */
@Service
public class SettingsService {

    // Clés de la table app_settings
    static final String MEMBERS_WARN = "members_warn_pct";
    static final String MEMBERS_ALERT = "members_alert_pct";
    static final String FDF_WARN = "fdf_warn_pct";
    static final String FDF_ALERT = "fdf_alert_pct";
    static final String UI_USER_CHOICE = "ui_user_choice";
    static final String UI_DENSITY = "ui_density";
    static final String UI_CLOSE_MODE = "ui_close_mode";
    static final String UI_FONT_SCALE = "ui_font_scale";
    static final String UI_DETAIL_NAV = "ui_detail_nav";
    static final String UI_DETAIL_SWIPE = "ui_detail_swipe";

    /** Densité de l'affichage : compacte (défaut) ou confort (plus d'espace) */
    public static final List<String> DENSITIES = List.of("compact", "comfort");
    /** Fermeture des fenêtres sur smartphone : croix en bas et glissement, croix seule, glissement seul */
    public static final List<String> CLOSE_MODES = List.of("both", "cross", "swipe");
    /** Tailles du texte (ordinateur et smartphone), en % de la taille normale (la première est la valeur par défaut) */
    /** Fiches : flèches précédent / suivant en haut (défaut), sur les côtés de la fenêtre, ou masquées */
    public static final List<String> DETAIL_NAVS = List.of("top", "sides", "none");
    /** Fiches : passage à l'élément précédent / suivant par glissement gauche / droite (défaut : non) */
    public static final List<String> DETAIL_SWIPES = List.of("off", "on");
    public static final List<String> FONT_SCALES = List.of("100", "85", "110", "120", "135", "150");
    static final String READ_ONLY = "read_only_mode";
    static final String MAIL_ENABLED = "mail_enabled";
    static final String ADMIN_REPORT = "admin_report_enabled";
    static final String CHAT_ENABLED = "chat_enabled";
    static final String CHAT_PRIVATE = "chat_private_enabled";
    static final String MY_TASKS_STARTUP = "my_tasks_startup";
    private static final List<String> BOARDS = List.of("board:todo", "board:upcoming");
    /**
     * Rappel des anciennes fonctions au bureau (fiches adhérents, rôle « Bureau ») masqué par un administrateur dans
     * Administration › Bureau ; absent : affiché ({@code member.MemberAdminService#bureauLegacy}).
     */
    static final String BUREAU_LEGACY_DISMISSED = "bureau_legacy_dismissed";
    /**
     * Comptabilité (Espace bureau › Comptabilité) ouverte au bureau ; absent : fermée (réglage de départ). Il n'a pas
     * d'interrupteur à lui : c'est l'affichage de l'onglet dans « Menus et onglets » qui le règle ({@link #updateNavMask}).
     */
    static final String ACCOUNTING_ENABLED = "accounting_enabled";
    /** Onglet de la comptabilité : affiché sur un appareil, elle est ouverte au bureau ; masqué sur les deux, fermée */
    public static final String ACCOUNTING_TAB = "bureau:accounting";
    /** Dossier de la galerie photos dans SharePoint, sous le dossier racine des documents */
    static final String PHOTOS_FOLDER = "photos_folder";
    /** Présentation de la galerie : albums par activité (« immich ») ou fil par jour (« google ») */
    static final String PHOTO_LAYOUT = "photo_layout";
    static final List<String> PHOTO_LAYOUTS = List.of("immich", "google");
    /** Taille des miniatures de la galerie sur smartphone */
    static final String PHOTO_THUMBS_MOBILE = "photo_thumbs_mobile";
    static final List<String> PHOTO_THUMB_SIZES = List.of("large", "small", "xlarge");
    private static final int MAX_PHOTOS_FOLDER = 200;
    private static final int MAX_PHOTOS_FOLDER_DEPTH = 4;
    /** Sauvegarde quotidienne dans SharePoint activée (par défaut) */
    static final String BACKUP_SHAREPOINT = "backup_sharepoint_enabled";
    /**
     * État de la sauvegarde quotidienne dans SharePoint, tenu par l'application : dernière réussite (date, fichier),
     * dernière erreur (date, message) et jour du dernier passage planifié. Ce ne sont pas des réglages : ils ne sont ni
     * exportés ni remplacés par l'import d'une sauvegarde ({@code BackupService}).
     */
    public static final String BACKUP_LAST_SUCCESS_AT = "backup_sharepoint_last_success_at";
    public static final String BACKUP_LAST_FILE = "backup_sharepoint_last_file";
    public static final String BACKUP_LAST_ERROR_AT = "backup_sharepoint_last_error_at";
    public static final String BACKUP_LAST_ERROR = "backup_sharepoint_last_error";
    public static final String BACKUP_RUN_DAY = "backup_sharepoint_run_day";
    public static final Set<String> BACKUP_STATE_KEYS = Set.of(BACKUP_LAST_SUCCESS_AT, BACKUP_LAST_FILE, BACKUP_LAST_ERROR_AT,
            BACKUP_LAST_ERROR, BACKUP_RUN_DAY);
    /** Export planifié de la comptabilité dans SharePoint activé (par défaut) */
    static final String ACCOUNTING_EXPORT = "accounting_export_sharepoint_enabled";
    /** Fréquence de cet export : chaque semaine (sans choix enregistré), chaque jour ou chaque mois */
    static final String ACCOUNTING_EXPORT_FREQUENCY = "accounting_export_frequency";
    public static final List<String> ACCOUNTING_EXPORT_FREQUENCIES = List.of("WEEKLY", "DAILY", "MONTHLY");
    private static final String SIGN_IN_RETENTION = "sign_in_retention_months";
    private static final String SIGN_IN_ALERT = "sign_in_alert_enabled";
    private static final Set<Integer> RETENTION_MONTHS = Set.of(1, 3, 6, 12);
    private static final String FESTIVAL_ENABLED = "festival_enabled";
    /**
     * État de l'export planifié de la comptabilité dans SharePoint, tenu par l'application comme celui de la
     * sauvegarde quotidienne : ni exporté, ni remplacé par l'import d'une sauvegarde ({@code BackupService}).
     */
    public static final String ACCOUNTING_EXPORT_LAST_SUCCESS_AT = "accounting_export_last_success_at";
    public static final String ACCOUNTING_EXPORT_LAST_FILE = "accounting_export_last_file";
    public static final String ACCOUNTING_EXPORT_LAST_ERROR_AT = "accounting_export_last_error_at";
    public static final String ACCOUNTING_EXPORT_LAST_ERROR = "accounting_export_last_error";
    public static final String ACCOUNTING_EXPORT_RUN_DAY = "accounting_export_run_day";
    public static final Set<String> ACCOUNTING_EXPORT_STATE_KEYS = Set.of(ACCOUNTING_EXPORT_LAST_SUCCESS_AT,
            ACCOUNTING_EXPORT_LAST_FILE, ACCOUNTING_EXPORT_LAST_ERROR_AT, ACCOUNTING_EXPORT_LAST_ERROR, ACCOUNTING_EXPORT_RUN_DAY);
    /** Clés de l'état d'un dépôt planifié dans SharePoint : sauvegarde quotidienne, export de la comptabilité. */
    private record DepositKeys(String successAt, String file, String errorAt, String error, String runDay) {}
    private static final DepositKeys BACKUP_DEPOSIT = new DepositKeys(BACKUP_LAST_SUCCESS_AT, BACKUP_LAST_FILE,
            BACKUP_LAST_ERROR_AT, BACKUP_LAST_ERROR, BACKUP_RUN_DAY);
    private static final DepositKeys ACCOUNTING_EXPORT_DEPOSIT = new DepositKeys(ACCOUNTING_EXPORT_LAST_SUCCESS_AT,
            ACCOUNTING_EXPORT_LAST_FILE, ACCOUNTING_EXPORT_LAST_ERROR_AT, ACCOUNTING_EXPORT_LAST_ERROR, ACCOUNTING_EXPORT_RUN_DAY);
    /**
     * Marqueur « base déjà mise en service », posé une seule fois au premier démarrage sur une base
     * ({@code setup.FirstStart}) : tant qu'il existe, {@code ORG_START_EMPTY} n'a plus aucun effet. Ce n'est pas un
     * réglage : il n'est ni affiché, ni exporté, ni remplacé par l'import d'une sauvegarde ({@code BackupService}).
     */
    public static final String FIRST_START = "first_start";
    /** Longueur maximale d'une valeur de la table app_settings */
    private static final int MAX_VALUE_LENGTH = 1000;

    /**
     * Seuils de présence en % du nombre de membres : en dessous de {@code warn} fond orange,
     * en dessous de {@code alert} fond rouge. La FDF a ses propres seuils.
     * {@code hiddenNav} : sous-rubriques (« planning:todo », « bureau:gym ») masquées par les administrateurs (toujours
     * visibles pour eux).
     * {@code uiDensity}, {@code uiFontScale}… : apparence par défaut ; {@code uiUserChoice} : chacun peut choisir
     * la sienne (sinon, choix réservé aux administrateurs).
     * {@code navLabels} : libellés choisis pour des menus et des onglets (clé → libellé ; absent : libellé d'origine) ;
     * {@code navMenus}, {@code navMenusMobile} : onglets affichés dans un autre menu que le leur (clé de l'onglet → menu),
     * par appareil (voir {@link NavLayout}).
     * <p>
     * Valeurs par défaut des seuils : membres 75 % / 50 %, FDF 85 % / 75 %.
     */
    /** Réponse de {@code GET /api/settings} (noms des composants = champs JSON lus par l'interface). */
    public record Settings(String sharepointUrl, int membersWarnPct, int membersAlertPct, int fdfWarnPct, int fdfAlertPct,
                           boolean uiUserChoice,
                           boolean readOnlyMode, boolean mailEnabled, String uiDensity,
                           String uiCloseMode, boolean adminReportEnabled, int uiFontScale,
                           String uiDetailNav, boolean uiDetailSwipe, List<String> navOrder,
                           boolean chatEnabled, boolean chatPrivateEnabled, List<String> hiddenNav,
                           List<String> navOrderMobile, List<String> hiddenNavMobile,
                           List<String> boardFirst, List<String> boardFirstMobile,
                           String photosFolder, String photoLayout, String photoThumbsMobile,
                           boolean backupSharepointEnabled, Organization.View organization,
                           Map<String, String> navLabels, Map<String, String> navMenus, Map<String, String> navMenusMobile,
                           boolean accountingEnabled, boolean accountingExportEnabled, String accountingExportFrequency,
                           boolean festivalEnabled, int signInRetentionMonths, boolean signInAlertEnabled) {}

    /**
     * Dernier dépôt réussi dans SharePoint et dernière erreur (valeurs absentes : null) : sauvegarde quotidienne
     * ({@link #backupState}), export planifié de la comptabilité ({@link #accountingExportState}).
     */
    public record DepositState(LocalDateTime lastSuccessAt, String lastFile, LocalDateTime lastErrorAt, String lastError) {}

    private final JdbcTemplate jdbc;
    private final String sharepointUrl;
    private final String defaultPhotosFolder;
    private final Organization organization;

    public SettingsService(JdbcTemplate jdbc, Organization organization,
                           @Value("${asso.sharepoint-url:}") String sharepointUrl,
                           @Value("${asso.sharepoint.site:}") String sharepointSite,
                           @Value("${asso.sharepoint.photos-folder:Photos}") String defaultPhotosFolder) {
        this.jdbc = jdbc;
        this.organization = organization;
        this.sharepointUrl = sharepointLink(sharepointUrl, sharepointSite);
        this.defaultPhotosFolder = photosFolderPath(defaultPhotosFolder == null || defaultPhotosFolder.isBlank() ? "Photos" : defaultPhotosFolder);
    }

    /** Tous les paramètres (valeurs enregistrées, ou valeurs par défaut). */
    public Settings get() {
        return new Settings(
                sharepointUrl,
                readInt(MEMBERS_WARN, 75),
                readInt(MEMBERS_ALERT, 50),
                readInt(FDF_WARN, 85),
                readInt(FDF_ALERT, 75),
                Boolean.parseBoolean(read(UI_USER_CHOICE, "true")),
                Boolean.parseBoolean(read(READ_ONLY, "false")),
                Boolean.parseBoolean(read(MAIL_ENABLED, "false")),
                readChoice(UI_DENSITY, DENSITIES),
                readChoice(UI_CLOSE_MODE, CLOSE_MODES),
                adminReportEnabled(),
                Integer.parseInt(readChoice(UI_FONT_SCALE, FONT_SCALES)),
                readChoice(UI_DETAIL_NAV, DETAIL_NAVS),
                "on".equals(readChoice(UI_DETAIL_SWIPE, DETAIL_SWIPES)),
                readNavOrder(),
                chatEnabled(),
                chatPrivateEnabled(),
                readHiddenNav(),
                readNavOrderMobile(),
                hiddenNavMobile(),
                boardFirst(false),
                boardFirst(true),
                photosFolder(),
                readChoice(PHOTO_LAYOUT, PHOTO_LAYOUTS),
                readChoice(PHOTO_THUMBS_MOBILE, PHOTO_THUMB_SIZES),
                backupSharepointEnabled(),
                organization.view(),
                navLabels(),
                navMenus(false),
                navMenus(true),
                accountingEnabled(),
                accountingExportEnabled(),
                accountingExportFrequency(),
                festivalEnabled(),
                signInRetentionMonths(),
                signInAlertEnabled());
    }

    public int signInRetentionMonths() {
        int months = readInt(SIGN_IN_RETENTION, 6);
        return RETENTION_MONTHS.contains(months) ? months : 6;
    }

    public boolean signInAlertEnabled() {
        return Boolean.parseBoolean(read(SIGN_IN_ALERT, "true"));
    }

    @Transactional
    public void updateSignInFailures(Integer months, Boolean alert) {
        if (months != null) {
            if (!RETENTION_MONTHS.contains(months)) {
                throw new IllegalArgumentException("Choisissez une durée de conservation de 1, 3, 6 ou 12 mois");
            }
            write(SIGN_IN_RETENTION, months.toString());
        }
        if (alert != null) write(SIGN_IN_ALERT, alert.toString());
    }

    public boolean festivalEnabled() {
        return Boolean.parseBoolean(read(FESTIVAL_ENABLED, "false"));
    }

    @Transactional
    public void updateFestivalEnabled(boolean enabled) {
        write(FESTIVAL_ENABLED, String.valueOf(enabled));
    }

    /**
     * Comptabilité ouverte au bureau : un administrateur a affiché son onglet (« Menus et onglets ») sur un appareil au
     * moins. Fermée — réglage de départ, ou onglet masqué sur ordinateur ET sur smartphone — : l'onglet n'existe que
     * pour les administrateurs, et les routes {@code /api/accounting} sont refusées au bureau, lecture comprise ; rien
     * n'est supprimé.
     */
    public boolean accountingEnabled() {
        return Boolean.parseBoolean(read(ACCOUNTING_ENABLED, "false"))
                && !(readHiddenNav().contains(ACCOUNTING_TAB) && hiddenNavMobile().contains(ACCOUNTING_TAB));
    }

    /** Mode lecture seule (toutes les modifications bloquées sauf pour les administrateurs). */
    public boolean readOnlyMode() {
        return Boolean.parseBoolean(read(READ_ONLY, "false"));
    }

    /** Envoi des mails récapitulatifs activé par un administrateur. */
    public boolean mailEnabled() {
        return Boolean.parseBoolean(read(MAIL_ENABLED, "false"));
    }

    /** Rapport hebdomadaire aux administrateurs (comptes inactifs, connexions par semaine) activé. */
    public boolean adminReportEnabled() {
        return Boolean.parseBoolean(read(ADMIN_REPORT, "false"));
    }

    /** Messagerie instantanée ouverte aux membres (activée par défaut, désactivable par les administrateurs). */
    public boolean chatEnabled() {
        return Boolean.parseBoolean(read(CHAT_ENABLED, "true"));
    }

    @Transactional
    public void updateChatEnabled(boolean enabled) {
        write(CHAT_ENABLED, String.valueOf(enabled));
    }

    /**
     * Conversations à deux et groupes autorisés (par défaut). Désactivé par un administrateur : seul le fil commun
     * « Association » reste utilisable, les autres conversations sont conservées mais inaccessibles.
     */
    public boolean chatPrivateEnabled() {
        return Boolean.parseBoolean(read(CHAT_PRIVATE, "true"));
    }

    @Transactional
    public void updateChatPrivateEnabled(boolean enabled) {
        write(CHAT_PRIVATE, String.valueOf(enabled));
    }

    /**
     * Ancien réglage des administrateurs de la fenêtre « Mes tâches à venir » : ce n'est plus qu'une valeur par défaut,
     * pour les comptes qui n'ont pas fait leur propre choix (Paramètres › Notifications ; {@code app_users.my_tasks_startup}).
     */
    public boolean myTasksStartupDefault() {
        return Boolean.parseBoolean(read(MY_TASKS_STARTUP, "true"));
    }

    /** Rappel des anciennes fonctions au bureau masqué (Administration › Bureau) ; par défaut, affiché. */
    public boolean bureauLegacyDismissed() {
        return Boolean.parseBoolean(read(BUREAU_LEGACY_DISMISSED, "false"));
    }

    @Transactional
    public void updateBureauLegacyDismissed(boolean dismissed) {
        write(BUREAU_LEGACY_DISMISSED, String.valueOf(dismissed));
    }

    /**
     * Dossier de la galerie photos, relatif au dossier racine des documents SharePoint (« Photos », « Médias/Photos »).
     * Valeur enregistrée par les administrateurs, sinon celle de la configuration ({@code asso.sharepoint.photos-folder}).
     */
    public String photosFolder() {
        String saved = read(PHOTOS_FOLDER, "");
        if (!saved.isBlank()) {
            try {
                return photosFolderPath(saved);
            } catch (IllegalArgumentException e) {
                // valeur enregistrée devenue invalide : dossier par défaut
            }
        }
        return defaultPhotosFolder;
    }

    /** Vide : retour au dossier par défaut. Les photos déjà dans la galerie ne sont pas déplacées. */
    @Transactional
    public void updatePhotosFolder(String folder) {
        write(PHOTOS_FOLDER, folder == null || folder.isBlank() ? "" : photosFolderPath(folder));
    }

    /** Présentation de la galerie et taille de ses miniatures sur smartphone ; une valeur absente (null) reste inchangée. */
    @Transactional
    public void updatePhotoDisplay(String layout, String thumbsMobile) {
        if (layout != null) {
            if (!PHOTO_LAYOUTS.contains(layout)) {
                throw new IllegalArgumentException("Présentation de la galerie inconnue : " + layout);
            }
            write(PHOTO_LAYOUT, layout);
        }
        if (thumbsMobile != null) {
            if (!PHOTO_THUMB_SIZES.contains(thumbsMobile)) {
                throw new IllegalArgumentException("Taille de miniatures inconnue : " + thumbsMobile);
            }
            write(PHOTO_THUMBS_MOBILE, thumbsMobile);
        }
    }

    /** Sauvegarde quotidienne dans le dossier SharePoint des sauvegardes (activée par défaut, désactivable par les administrateurs). */
    public boolean backupSharepointEnabled() {
        return Boolean.parseBoolean(read(BACKUP_SHAREPOINT, "true"));
    }

    @Transactional
    public void updateBackupSharepointEnabled(boolean enabled) {
        write(BACKUP_SHAREPOINT, String.valueOf(enabled));
    }

    public DepositState backupState() {
        return depositState(BACKUP_DEPOSIT);
    }

    @Transactional
    public void recordBackupSuccess(LocalDateTime at, String file) {
        recordSuccess(BACKUP_DEPOSIT, at, file);
    }

    /** @param message phrase écrite par l'application, sans donnée confidentielle (elle est affichée aux administrateurs) */
    @Transactional
    public void recordBackupError(LocalDateTime at, String message) {
        recordError(BACKUP_DEPOSIT, at, message);
    }

    /**
     * Réserve le passage planifié du jour à ce serveur : faux si un autre serveur l'a déjà pris (plusieurs instances de
     * l'application). Hors transaction : une insertion en double ne doit pas invalider une transaction PostgreSQL.
     */
    public boolean claimBackupRun(LocalDate day) {
        return claimRun(BACKUP_DEPOSIT, day);
    }

    /**
     * Export planifié de la comptabilité dans le dossier réservé de SharePoint (activé par défaut, désactivable
     * par les administrateurs) : voir {@code accounting.WeeklyExportService}.
     */
    public boolean accountingExportEnabled() {
        return Boolean.parseBoolean(read(ACCOUNTING_EXPORT, "true"));
    }

    @Transactional
    public void updateAccountingExportEnabled(boolean enabled) {
        write(ACCOUNTING_EXPORT, String.valueOf(enabled));
    }

    /**
     * Fréquence de cet export, choisie par les administrateurs : {@code WEEKLY} (sans choix enregistré, ou pour une
     * valeur illisible), {@code DAILY} ou {@code MONTHLY} — ce qu'elle entraîne : {@code accounting.ExportFrequency}.
     */
    public String accountingExportFrequency() {
        return readChoice(ACCOUNTING_EXPORT_FREQUENCY, ACCOUNTING_EXPORT_FREQUENCIES);
    }

    @Transactional
    public void updateAccountingExportFrequency(String frequency) {
        if (!ACCOUNTING_EXPORT_FREQUENCIES.contains(frequency)) {
            throw new IllegalArgumentException("Fréquence de l'export de la comptabilité inconnue : " + frequency);
        }
        write(ACCOUNTING_EXPORT_FREQUENCY, frequency);
    }

    public DepositState accountingExportState() {
        return depositState(ACCOUNTING_EXPORT_DEPOSIT);
    }

    @Transactional
    public void recordAccountingExportSuccess(LocalDateTime at, String file) {
        recordSuccess(ACCOUNTING_EXPORT_DEPOSIT, at, file);
    }

    /** @param message phrase écrite par l'application : ni montant, ni libellé (elle est affichée aux administrateurs) */
    @Transactional
    public void recordAccountingExportError(LocalDateTime at, String message) {
        recordError(ACCOUNTING_EXPORT_DEPOSIT, at, message);
    }

    /** Réserve le passage planifié du jour à ce serveur, comme {@link #claimBackupRun} (hors transaction, de même). */
    public boolean claimAccountingExportRun(LocalDate day) {
        return claimRun(ACCOUNTING_EXPORT_DEPOSIT, day);
    }

    private DepositState depositState(DepositKeys keys) {
        return new DepositState(readDateTime(keys.successAt()), read(keys.file(), null),
                readDateTime(keys.errorAt()), read(keys.error(), null));
    }

    private void recordSuccess(DepositKeys keys, LocalDateTime at, String file) {
        write(keys.successAt(), at.toString());
        write(keys.file(), file);
    }

    private void recordError(DepositKeys keys, LocalDateTime at, String message) {
        write(keys.errorAt(), at.toString());
        write(keys.error(), message.length() > MAX_VALUE_LENGTH ? message.substring(0, MAX_VALUE_LENGTH) : message);
    }

    private boolean claimRun(DepositKeys keys, LocalDate day) {
        String value = day.toString();
        if (jdbc.update("UPDATE app_settings SET setting_value = ? WHERE setting_key = ? AND setting_value <> ?",
                value, keys.runDay(), value) == 1) {
            return true;
        }
        if (read(keys.runDay(), null) != null) {
            return false;
        }
        try {
            jdbc.update("INSERT INTO app_settings (setting_key, setting_value) VALUES (?, ?)", keys.runDay(), value);
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    private LocalDateTime readDateTime(String key) {
        try {
            String value = read(key, null);
            return value == null || value.isBlank() ? null : LocalDateTime.parse(value);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** Chemin de dossiers relatif, sans « .. », ni barre initiale, ni caractère refusé par SharePoint. */
    static String photosFolderPath(String folder) {
        String value = folder == null ? "" : folder.strip();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1).strip();
        }
        List<String> segments;
        try {
            segments = asso.gestion.sharepoint.GraphFiles.path(value).stream().map(String::strip).toList();
        } catch (IllegalArgumentException e) {
            segments = List.of();
        }
        boolean valid = !segments.isEmpty() && segments.size() <= MAX_PHOTOS_FOLDER_DEPTH && value.length() <= MAX_PHOTOS_FOLDER
                && segments.stream().noneMatch(s -> s.isEmpty() || s.endsWith(".") || s.startsWith("~"));
        if (!valid) {
            throw new IllegalArgumentException("Dossier des photos invalide : un nom de dossier SharePoint, ou un chemin comme "
                    + "« Médias/Photos » (" + MAX_PHOTOS_FOLDER_DEPTH + " niveaux au plus, sans \" * : < > ? \\ | ni « .. »)");
        }
        return String.join("/", segments);
    }

    /** Interrupteurs (lecture seule, mails, rapport hebdomadaire) : valeurs absentes (null) inchangées. */
    @Transactional
    public Settings updateFlags(Boolean readOnlyMode, Boolean mailEnabled, Boolean adminReport) {
        if (adminReport != null) {
            write(ADMIN_REPORT, String.valueOf(adminReport));
        }
        return updateFlags(readOnlyMode, mailEnabled);
    }

    @Transactional
    public Settings updateFlags(Boolean readOnlyMode, Boolean mailEnabled) {
        if (readOnlyMode != null) {
            write(READ_ONLY, String.valueOf(readOnlyMode));
        }
        if (mailEnabled != null) {
            write(MAIL_ENABLED, String.valueOf(mailEnabled));
        }
        return get();
    }

    /** Valeur enregistrée si elle est autorisée, sinon la première valeur autorisée (valeur par défaut). */
    private String readChoice(String key, List<String> allowed) {
        String value = read(key, allowed.get(0));
        return allowed.contains(value) ? value : allowed.get(0);
    }

    /**
     * Apparence par défaut (densité, fermeture des fenêtres, taille du texte, navigation dans
     * les fiches : flèches en haut ou sur les côtés, glissement gauche / droite) : valeurs absentes (null) inchangées ;
     * valeur inconnue refusée.
     */
    @Transactional
    public Settings updateAppearance(Boolean userChoice, String density,
                                     String closeMode, Integer fontScale, String detailNav, Boolean detailSwipe) {
        writeChoice(UI_DETAIL_NAV, detailNav, DETAIL_NAVS, "Flèches des fiches");
        writeChoice(UI_DETAIL_SWIPE, detailSwipe == null ? null : (detailSwipe ? "on" : "off"), DETAIL_SWIPES, "Glissement");
        writeChoice(UI_FONT_SCALE, fontScale == null ? null : String.valueOf(fontScale), FONT_SCALES, "Taille du texte");
        writeChoice(UI_DENSITY, density, DENSITIES, "Densité");
        writeChoice(UI_CLOSE_MODE, closeMode, CLOSE_MODES, "Fermeture des fenêtres");
        if (userChoice != null) {
            write(UI_USER_CHOICE, String.valueOf(userChoice));
        }
        return get();
    }

    private void writeChoice(String key, String value, List<String> allowed, String label) {
        if (value == null) {
            return;
        }
        if (!allowed.contains(value)) {
            throw new IllegalArgumentException(label + " inconnu : " + value);
        }
        write(key, value);
    }

    static final String NAV_ORDER = "nav_order";
    private static final java.util.regex.Pattern NAV_KEY = java.util.regex.Pattern.compile("^[a-z]{1,20}(:[a-z]{1,20})?$");

    /** Ordre des rubriques (« planning ») et des sous-rubriques (« planning:board ») choisi par les administrateurs ; vide : ordre par défaut. */
    private List<String> readNavOrder() {
        return java.util.Arrays.stream(read(NAV_ORDER, "").split(",")).map(String::strip)
                .filter(k -> NAV_KEY.matcher(k).matches()).distinct().toList();
    }

    /**
     * Ordre propre au smartphone (barre du bas, onglets) ; tant qu'il n'a pas été réglé, celui de l'ordinateur.
     */
    static final String NAV_ORDER_MOBILE = "nav_order_mobile";

    private List<String> readNavOrderMobile() {
        String stored = read(NAV_ORDER_MOBILE, null);
        if (stored == null) {
            return readNavOrder();
        }
        return java.util.Arrays.stream(stored.split(",")).map(String::strip)
                .filter(k -> NAV_KEY.matcher(k).matches()).distinct().toList();
    }

    @Transactional
    public Settings updateNavOrderMobile(List<String> keys) {
        checkNavOrder(keys);
        write(NAV_ORDER_MOBILE, String.join(",", keys));
        return get();
    }

    private static void checkNavOrder(List<String> keys) {
        Set<String> seen = new HashSet<>();
        if (keys.size() > 100) {
            throw new IllegalArgumentException("Ordre des menus : trop d'éléments");
        }
        for (String key : keys) {
            if (key == null || !NAV_KEY.matcher(key).matches() || !seen.add(key)) {
                throw new IllegalArgumentException("Rubrique inconnue ou en double : " + key);
            }
        }
    }

    /**
     * Ordre des menus et onglets pour tous (administrateurs). L'interface place d'abord les éléments cités, dans cet ordre,
     * puis les autres dans leur ordre par défaut : une clé inconnue (rubrique retirée) est donc sans effet.
     */
    @Transactional
    public Settings updateNavOrder(List<String> keys) {
        checkNavOrder(keys);
        // Le smartphone suivait cet ordre faute de réglage propre : il garde celui qu'il avait
        if (read(NAV_ORDER_MOBILE, null) == null) {
            write(NAV_ORDER_MOBILE, String.join(",", readNavOrder()));
        }
        write(NAV_ORDER, String.join(",", keys));
        return get();
    }

    static final String HIDDEN_NAV = "hidden_nav";
    private static final java.util.regex.Pattern NAV_SUB_KEY = java.util.regex.Pattern.compile("^[a-z]{1,20}:[a-z]{1,20}$");
    private static final int MAX_HIDDEN_NAV = 60;

    /** Clés enregistrées → clés bien formées, sans doublon. */
    private static List<String> navKeys(String stored) {
        return java.util.Arrays.stream(stored.split(",")).map(String::strip).filter(k -> NAV_SUB_KEY.matcher(k).matches())
                .distinct().toList();
    }

    /** Sous-rubriques masquées (« rubrique:sous-rubrique ») sur ordinateur. */
    public List<String> hiddenNav() {
        return readHiddenNav();
    }

    /**
     * Sous-rubriques masquées sur smartphone ; tant que ce réglage n'a pas été fait, celles de l'ordinateur. Une
     * sous-rubrique masquée sur les deux appareils est aussi refusée par le serveur ({@code HiddenNavFilter}).
     */
    static final String HIDDEN_NAV_MOBILE = "hidden_nav_mobile";

    public List<String> hiddenNavMobile() {
        String stored = read(HIDDEN_NAV_MOBILE, null);
        if (stored == null) {
            return readHiddenNav();
        }
        return navKeys(stored);
    }

    @Transactional
    public Settings updateHiddenNavMobile(List<String> keys) {
        write(HIDDEN_NAV_MOBILE, checkHiddenNav(keys));
        return get();
    }

    /**
     * À appeler une fois les listes d'onglets masqués d'une demande enregistrées (jugées ensemble : deux listes qui
     * échangent l'appareil où l'onglet est masqué ne ferment rien). Les listes entières — ancienne forme de la demande —
     * peuvent fermer la comptabilité au bureau, son onglet masqué sur les deux appareils, jamais la lui ouvrir : fermée
     * ainsi, elle le reste quand ces listes cessent de citer l'onglet. Seul son affichage ({@link #updateNavMask})
     * l'ouvre, clé de chiffrement vérifiée.
     */
    @Transactional
    public void settleAccounting() {
        if (Boolean.parseBoolean(read(ACCOUNTING_ENABLED, "false")) && !accountingEnabled()) {
            write(ACCOUNTING_ENABLED, "false");
        }
    }

    private static String checkHiddenNav(List<String> keys) {
        Set<String> seen = new HashSet<>();
        if (keys.size() > MAX_HIDDEN_NAV) {
            throw new IllegalArgumentException("Onglets masqués : trop d'éléments");
        }
        for (String key : keys) {
            if (key == null || !NAV_SUB_KEY.matcher(key).matches() || !seen.add(key)) {
                throw new IllegalArgumentException("Onglet inconnu ou en double : " + key);
            }
        }
        String value = String.join(",", keys);
        if (value.length() > 1000) {
            throw new IllegalArgumentException("Onglets masqués : trop d'éléments");
        }
        return value;
    }

    private List<String> readHiddenNav() {
        return navKeys(read(HIDDEN_NAV, ""));
    }

    /**
     * Sous-rubriques masquées pour tous sauf les administrateurs. L'interface ignore une clé inconnue (rubrique retirée).
     */
    @Transactional
    public Settings updateHiddenNav(List<String> keys) {
        String value = checkHiddenNav(keys);
        // Le smartphone suivait ce réglage faute de réglage propre : il garde celui qu'il avait
        if (read(HIDDEN_NAV_MOBILE, null) == null) {
            write(HIDDEN_NAV_MOBILE, String.join(",", readHiddenNav()));
        }
        write(HIDDEN_NAV, value);
        return get();
    }

    /**
     * Masque ou réaffiche une seule sous-rubrique sur un appareil (« desktop » ou « mobile »), à partir de la liste
     * enregistrée : un écran d'administration resté ouvert avec une liste périmée ne défait pas les autres changements.
     */
    @Transactional
    public Settings updateNavMask(String device, String key, Boolean hidden) {
        boolean mobile = "mobile".equals(device);
        if (!mobile && !"desktop".equals(device) || hidden == null) {
            throw new IllegalArgumentException("Onglet masqué : appareil ou état manquant");
        }
        if (key == null || !NAV_SUB_KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("Onglet inconnu : " + key);
        }
        if (ACCOUNTING_TAB.equals(key)) {
            return updateAccountingMask(mobile, hidden);
        }
        List<String> keys = new ArrayList<>(mobile ? hiddenNavMobile() : readHiddenNav());
        keys.remove(key);
        if (hidden) {
            keys.add(key);
        }
        return mobile ? updateHiddenNavMobile(keys) : updateHiddenNav(keys);
    }

    /**
     * Onglet de la comptabilité affiché ou masqué sur un appareil : c'est ce qui l'ouvre ou la ferme au bureau.
     * Fermée, elle est tenue pour masquée sur les deux appareils, quoi que disent les listes (au départ, aucune ne la
     * cite) : l'afficher sur l'un la laisse donc masquée sur l'autre. Masquée sur les deux : elle est fermée, et les
     * listes restent telles quelles.
     * <p>
     * Le réglage {@link #ACCOUNTING_ENABLED} garde le sens qu'il a toujours eu : après un retour à la version
     * précédente de l'application, la comptabilité y est ouverte ou fermée comme ici.
     */
    private Settings updateAccountingMask(boolean mobile, boolean hidden) {
        boolean open = accountingEnabled();
        List<String> desktop = new ArrayList<>(readHiddenNav());
        List<String> phone = new ArrayList<>(hiddenNavMobile());
        boolean onDesktop = mobile ? !open || desktop.contains(ACCOUNTING_TAB) : hidden;
        boolean onPhone = mobile ? hidden : !open || phone.contains(ACCOUNTING_TAB);
        if (onDesktop && onPhone) {
            if (open) {
                write(ACCOUNTING_ENABLED, "false");
            }
            return get();
        }
        desktop.remove(ACCOUNTING_TAB);
        phone.remove(ACCOUNTING_TAB);
        if (onDesktop) {
            desktop.add(ACCOUNTING_TAB);
        }
        if (onPhone) {
            phone.add(ACCOUNTING_TAB);
        }
        // La liste du smartphone d'abord : tant qu'elle n'est pas enregistrée, il suit celle de l'ordinateur
        write(HIDDEN_NAV_MOBILE, checkHiddenNav(phone));
        write(HIDDEN_NAV, checkHiddenNav(desktop));
        write(ACCOUNTING_ENABLED, "true");
        return get();
    }

    // ===== Menus : libellés, ordre par glisser-déposer, onglet affiché dans un autre menu =====

    /** Onglets affichés dans un autre menu que le leur : « onglet=menu » séparés par des virgules (voir {@link NavLayout}). */
    static final String NAV_MENUS = "nav_menus";
    static final String NAV_MENUS_MOBILE = "nav_menus_mobile";
    /** Préfixe des libellés choisis : une ligne par menu ou onglet renommé (« nav_label:planning », « nav_label:resources:stocks »). */
    static final String NAV_LABEL_PREFIX = "nav_label:";
    /** Longueur maximale d'un libellé de menu ou d'onglet */
    static final int MAX_NAV_LABEL = 30;

    /** Libellés choisis par les administrateurs (clé de menu ou d'onglet → libellé), communs aux deux appareils. */
    public Map<String, String> navLabels() {
        Map<String, String> labels = new java.util.TreeMap<>();
        jdbc.query("SELECT setting_key, setting_value FROM app_settings WHERE setting_key LIKE ?", (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
            String key = rs.getString(1);
            String label = rs.getString(2);
            // Valeur modifiée à la main, ou menu retiré depuis : ignorée
            if (key.startsWith(NAV_LABEL_PREFIX) && NavCatalog.defaultLabel(key.substring(NAV_LABEL_PREFIX.length())) != null
                    && label != null && !label.isBlank() && navLabelProblem(label) == null) {
                labels.put(key.substring(NAV_LABEL_PREFIX.length()), label);
            }
        }, NAV_LABEL_PREFIX + "%");
        return labels;
    }

    /** Onglets affichés dans un autre menu sur un appareil (clé de l'onglet → menu) ; vide tant que rien n'a été déplacé. */
    public Map<String, String> navMenus(boolean mobile) {
        return NavLayout.parse(read(mobile ? NAV_MENUS_MOBILE : NAV_MENUS, ""));
    }

    /** Raison du refus d'un libellé (une ligne de texte brut, bornée) ; null s'il convient. */
    private static String navLabelProblem(String label) {
        if (label.codePointCount(0, label.length()) > MAX_NAV_LABEL) {
            return "Libellé trop long : " + MAX_NAV_LABEL + " caractères au plus";
        }
        boolean forbidden = label.codePoints().anyMatch(c -> Character.isISOControl(c) || c == 0x2028 || c == 0x2029
                // Marques de sens d'écriture : elles afficheraient un libellé autre que celui saisi
                || (c >= 0x202A && c <= 0x202E) || (c >= 0x2066 && c <= 0x2069));
        return forbidden ? "Libellé invalide : une seule ligne de texte, sans caractère de contrôle" : null;
    }

    /**
     * Libellé d'un menu ou d'un onglet, pour tous et sur les deux appareils. Vide, absent ou identique au libellé
     * d'origine : le libellé d'origine est rétabli (la ligne est retirée).
     *
     * @return phrase pour l'Historique
     */
    @Transactional
    public String updateNavLabel(String key, String label) {
        String origin = NavCatalog.defaultLabel(key);
        if (origin == null) {
            throw new IllegalArgumentException("Menu ou onglet inconnu : " + key);
        }
        String value = label == null ? "" : label.strip();
        String problem = navLabelProblem(value);
        if (problem != null) {
            throw new IllegalArgumentException(problem);
        }
        if (value.isEmpty() || value.equals(origin)) {
            jdbc.update("DELETE FROM app_settings WHERE setting_key = ?", NAV_LABEL_PREFIX + key);
            return "Menus : libellé d'origine rétabli pour « " + NavCatalog.describe(key) + " »";
        }
        write(NAV_LABEL_PREFIX + key, value);
        return "Menus : « " + NavCatalog.describe(key) + " » renommé « " + value + " »";
    }

    private List<String> boardFirst(boolean mobile) {
        List<String> keys = List.of(read(mobile ? "board_first_mobile" : "board_first", "").split(","));
        return BOARDS.stream().filter(keys::contains).toList();
    }

    @Transactional
    public String updateBoardOrder(String device, String key, Boolean first) {
        boolean mobile = navDevice(device);
        if (key == null || !BOARDS.contains(key) || first == null) {
            throw new IllegalArgumentException("Onglet ou ordre des vues incorrect");
        }
        List<String> keys = new ArrayList<>(boardFirst(mobile));
        if (keys.contains(key) == first) return null;
        if (first) keys.add(key);
        else keys.remove(key);
        write(mobile ? "board_first_mobile" : "board_first", String.join(",", keys));
        return navDeviceLabel(mobile) + " : " + ("board:todo".equals(key) ? "À faire" : "À venir")
                + " — " + (first ? "Tableau" : "Liste") + " en premier";
    }

    private static boolean navDevice(String device) {
        boolean mobile = "mobile".equals(device);
        if (!mobile && !"desktop".equals(device)) {
            throw new IllegalArgumentException("Menus : appareil inconnu (« desktop » ou « mobile »)");
        }
        return mobile;
    }

    private static String navDeviceLabel(boolean mobile) {
        return mobile ? "Menus (smartphone)" : "Menus (ordinateur)";
    }

    /**
     * Déplace un menu dans son groupe ou un onglet dans un menu, sur un appareil, à partir de l'organisation
     * enregistrée : l'écran d'un autre administrateur, resté sur un état plus ancien, ne défait rien d'autre.
     *
     * @param menu   menu d'arrivée d'un onglet (absent pour un menu)
     * @param before élément devant lequel le placer ; absent : à la fin
     * @return phrase pour l'Historique ; null si rien n'a changé
     */
    @Transactional
    public String updateNavMove(String device, String key, String menu, String before) {
        boolean mobile = navDevice(device);
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("Menus : élément à déplacer manquant");
        }
        NavLayout layout = NavLayout.of(mobile ? readNavOrderMobile() : readNavOrder(), navMenus(mobile));
        List<String> orderBefore = layout.order();
        Map<String, String> movesBefore = layout.moves();
        String menuBefore = layout.menuOf(key);
        layout.move(key, menu == null || menu.isBlank() ? null : menu, before == null || before.isBlank() ? null : before);
        if (layout.order().equals(orderBefore) && layout.moves().equals(movesBefore)) {
            return null;
        }
        writeNavLayout(mobile, layout.order(), layout.moves());
        if (NavCatalog.menu(key) != null) {
            return navDeviceLabel(mobile) + " : ordre des menus modifié";
        }
        String shown = NavCatalog.menu(layout.menuOf(key)).label();
        return layout.menuOf(key).equals(menuBefore)
                ? navDeviceLabel(mobile) + " : ordre des onglets de « " + shown + " » modifié"
                : navDeviceLabel(mobile) + " : « " + NavCatalog.describe(key) + " » déplacé dans « " + shown + " »";
    }

    /**
     * Organisation d'origine d'un appareil : ordre par défaut, chaque onglet dans sa rubrique. Les libellés et les
     * onglets masqués ne changent pas.
     *
     * @return phrase pour l'Historique
     */
    @Transactional
    public String resetNavLayout(String device) {
        boolean mobile = navDevice(device);
        writeNavLayout(mobile, List.of(), Map.of());
        return navDeviceLabel(mobile) + " : organisation d'origine rétablie";
    }

    private void writeNavLayout(boolean mobile, List<String> order, Map<String, String> moves) {
        String orderValue = String.join(",", order);
        String movesValue = NavLayout.format(moves);
        if (orderValue.length() > MAX_VALUE_LENGTH || movesValue.length() > MAX_VALUE_LENGTH) {
            throw new IllegalArgumentException("Menus : organisation trop longue pour être enregistrée");
        }
        if (mobile) {
            write(NAV_ORDER_MOBILE, orderValue);
        } else {
            // Le smartphone suivait cet ordre faute de réglage propre : il garde celui qu'il avait
            if (read(NAV_ORDER_MOBILE, null) == null) {
                write(NAV_ORDER_MOBILE, String.join(",", readNavOrder()));
            }
            write(NAV_ORDER, orderValue);
        }
        write(mobile ? NAV_MENUS_MOBILE : NAV_MENUS, movesValue);
    }

    /** Seuils de présence : les valeurs absentes (null) restent inchangées. */
    @Transactional
    public Settings update(Integer membersWarn, Integer membersAlert, Integer fdfWarn, Integer fdfAlert) {
        Settings current = get();
        int mWarn = membersWarn == null ? current.membersWarnPct() : membersWarn;
        int mAlert = membersAlert == null ? current.membersAlertPct() : membersAlert;
        int fWarn = fdfWarn == null ? current.fdfWarnPct() : fdfWarn;
        int fAlert = fdfAlert == null ? current.fdfAlertPct() : fdfAlert;
        validateThresholds(mWarn, mAlert, "membres");
        validateThresholds(fWarn, fAlert, "FDF");

        write(MEMBERS_WARN, String.valueOf(mWarn));
        write(MEMBERS_ALERT, String.valueOf(mAlert));
        write(FDF_WARN, String.valueOf(fWarn));
        write(FDF_ALERT, String.valueOf(fAlert));
        return get();
    }

    private static void validateThresholds(int warn, int alert, String label) {
        if (warn < 0 || warn > 100 || alert < 0 || alert > 100) {
            throw new IllegalArgumentException("Les seuils " + label + " doivent être compris entre 0 et 100 %");
        }
        if (alert > warn) {
            throw new IllegalArgumentException("Seuils " + label + " : le seuil rouge doit être inférieur ou égal au seuil orange");
        }
    }

    private String read(String key, String defaultValue) {
        List<String> values = jdbc.queryForList(
                "SELECT setting_value FROM app_settings WHERE setting_key = ?", String.class, key);
        return values.isEmpty() ? defaultValue : values.get(0);
    }

    private int readInt(String key, int defaultValue) {
        try {
            return Integer.parseInt(read(key, String.valueOf(defaultValue)).trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /** Enregistre une valeur (UPDATE, ou INSERT si la clé n'existe pas encore). */
    private void write(String key, String value) {
        int updated = jdbc.update("UPDATE app_settings SET setting_value = ? WHERE setting_key = ?", value, key);
        if (updated == 0) {
            jdbc.update("INSERT INTO app_settings (setting_key, setting_value) VALUES (?, ?)", key, value);
        }
    }

    private static final Pattern HOST = Pattern.compile("[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+");

    /**
     * Lien « SharePoint » du menu Microsoft : l'adresse réglée ({@code asso.sharepoint-url}), sinon l'accueil du
     * SharePoint qui héberge le site des documents ({@code asso.sharepoint.site} : « hôte », « hôte:/chemin » ou adresse
     * https://). Vide : aucun lien (association sans SharePoint).
     */
    static String sharepointLink(String configured, String site) {
        if (configured != null && !configured.isBlank()) {
            return validateHttpsUrl(configured);
        }
        String host = site == null ? "" : site.strip().toLowerCase(Locale.ROOT);
        if (host.startsWith("https://")) {
            host = host.substring("https://".length());
            int slash = host.indexOf('/');
            host = slash < 0 ? host : host.substring(0, slash);
        } else {
            int colon = host.indexOf(':');
            host = colon < 0 ? host : host.substring(0, colon);
        }
        if (HOST.matcher(host).matches() && host.length() <= 253) {
            return "https://" + host + "/";
        }
        return "";
    }

    /** Seules des adresses https:// complètes sont acceptées (évite tout lien javascript: ou relatif). */
    static String validateHttpsUrl(String url) {
        String value = url == null ? "" : url.trim();
        try {
            URI uri = new URI(value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || value.length() > 1000) {
                throw new IllegalArgumentException();
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("asso.sharepoint-url doit être une adresse https:// valide : " + url);
        }
        return value;
    }
}
