package asso.gestion.backup;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import asso.gestion.config.AppEnvironment;
import asso.gestion.settings.SettingsService;
import asso.gestion.sharepoint.GraphFiles;
import asso.gestion.sharepoint.SharePointBackupFolder;
import asso.gestion.sharepoint.SharePointException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Sauvegarde quotidienne dans SharePoint : le fichier de {@link BackupService#export} (le même que « Exporter toutes
 * les données ») est déposé dans le dossier des sauvegardes ({@link SharePointBackupFolder}, à la racine de la
 * bibliothèque), sous le nom {@code <nom>-AAAA-MM-JJ.json} (date de Paris ; {@link BackupName}, par défaut
 * {@code gestion-association-AAAA-MM-JJ.json}) ; un second dépôt le même jour remplace le fichier. Après un dépôt
 * réussi, seules les {@code asso.backup.keep} sauvegardes les plus récentes sont gardées (30 par défaut) ; un fichier
 * qui ne porte pas exactement ce format de nom n'est jamais touché.
 * <p>
 * Le dépôt se fait au nom de l'application (permission d'application Microsoft Graph sur les fichiers) : la tâche
 * planifiée n'a pas d'utilisateur connecté. Le fichier contient les mots de passe de l'onglet Administratif en clair :
 * il n'est jamais écrit dans le journal, et le dossier doit être réservé aux administrateurs dans SharePoint.
 * <p>
 * {@link #runDaily} (chaque nuit, {@link BackupScheduler}) n'agit qu'en production, si SharePoint est configuré et si
 * le réglage est activé ; {@link #backupNow} (bouton « Sauvegarder maintenant ») fait le même dépôt à la demande, aussi
 * dans l'environnement de développement — sous un autre nom ({@code <nom>-dev-…}), car le dev utilise la
 * bibliothèque de la production : il n'y remplace ni n'y supprime jamais une sauvegarde de la production.
 * <p>
 * Dernière réussite et dernière erreur sont tenues dans les réglages ({@link SettingsService#backupState}) ; le message
 * d'erreur est une phrase de l'application, sans donnée confidentielle.
 */
@Service
public class SharePointBackupService {

    /** Sans sauvegarde réussie depuis plus de ce nombre de jours, le rapport hebdomadaire des administrateurs le signale. */
    public static final int LATE_AFTER_DAYS = 3;
    static final String NOT_CONFIGURED = "SharePoint n'est pas configuré sur ce serveur : la sauvegarde ne peut pas y être déposée";
    static final String ACCESS_DENIED = "Accès refusé par SharePoint : la permission d'application Microsoft Graph sur les fichiers "
            + "(Sites.Selected avec un droit d'écriture sur le site, ou Files.ReadWrite.All) n'est pas accordée à l'application";
    /** Permissions d'application Microsoft Graph qui donnent accès aux fichiers d'un site (Sites.Selected : après un droit sur le site) */
    private static final Set<String> FILE_ROLES = Set.of("Sites.Selected", "Files.ReadWrite.All", "Sites.ReadWrite.All",
            "Sites.Manage.All", "Sites.FullControl.All");
    private static final String SCHEDULED_AUTHOR = "Sauvegarde automatique";
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final Logger log = LoggerFactory.getLogger(SharePointBackupService.class);

    /**
     * État affiché dans Administration › Sauvegarde.
     *
     * @param configured   un site SharePoint est configuré sur ce serveur
     * @param daily        la sauvegarde planifiée existe dans cet environnement (jamais dans le dev)
     * @param keep         nombre de sauvegardes gardées dans le dossier
     * @param backupName   nom de sauvegarde de l'installation ({@link BackupName#value}), annoncé à l'écran : il nomme
     *                     les fichiers, y compris sans SharePoint
     * @param backupFormat format des fichiers de l'installation ({@link BackupName#format}) : l'écran refuse tout de
     *                     suite un fichier d'un autre format, sans le recomposer à partir du nom
     */
    public record Status(boolean configured, boolean daily, String folder, String library, int keep,
                         String lastSuccessAt, String lastFile, String lastErrorAt, String lastError,
                         String backupName, String backupFormat) {}

    /** Sauvegarde quotidienne en retard : dernière réussite (null : aucune) et erreur survenue depuis (null : aucune). */
    public record Late(LocalDateTime lastSuccessAt, String lastError) {}

    /** Dépôt impossible ; le message, écrit pour les administrateurs, est aussi enregistré comme dernière erreur. */
    public static class BackupFailedException extends RuntimeException {
        public BackupFailedException(String message) {
            super(message);
        }
    }

    private final BackupService backup;
    private final SharePointBackupFolder folder;
    private final SettingsService settings;
    private final AppEnvironment environment;
    private final ObjectMapper json;
    private final ObjectProvider<Clock> clockProvider;
    private final int keep;
    private final String filePrefix;
    private final Pattern fileNames;
    /** Un seul dépôt à la fois sur ce serveur (double clic, bouton pendant le passage planifié) */
    private final AtomicBoolean running = new AtomicBoolean();

    public SharePointBackupService(BackupService backup, SharePointBackupFolder folder, SettingsService settings,
                                   AppEnvironment environment, ObjectMapper json, ObjectProvider<Clock> clockProvider,
                                   @Value("${asso.backup.keep:30}") int keep) {
        this.backup = backup;
        this.folder = folder;
        this.settings = settings;
        this.environment = environment;
        this.json = json;
        this.clockProvider = clockProvider;
        this.keep = Math.max(1, keep);
        this.filePrefix = backup.name().filePrefix(environment.dev());
        this.fileNames = Pattern.compile(Pattern.quote(filePrefix) + "\\d{4}-\\d{2}-\\d{2}\\.json");
    }

    public Status status() {
        SettingsService.BackupState state = settings.backupState();
        return new Status(folder.enabled(), !environment.dev(), folder.name(), folder.library(), keep,
                text(state.lastSuccessAt()), state.lastFile(), text(state.lastErrorAt()), state.lastError(),
                backup.name().value(), backup.name().format());
    }

    /**
     * Dépôt demandé par un administrateur, que la sauvegarde quotidienne soit activée ou non.
     *
     * @throws IllegalArgumentException SharePoint non configuré, ou dépôt déjà en cours
     * @throws BackupFailedException    dépôt impossible (erreur enregistrée dans l'état)
     */
    public Status backupNow() {
        if (!folder.enabled()) {
            throw new IllegalArgumentException(NOT_CONFIGURED);
        }
        if (!running.compareAndSet(false, true)) {
            throw new IllegalArgumentException("Une sauvegarde dans SharePoint est déjà en cours");
        }
        try {
            store(null);
        } finally {
            running.set(false);
        }
        return status();
    }

    /**
     * Passage planifié : ne lève jamais d'exception (un échec est enregistré dans l'état et journalisé). Plusieurs
     * serveurs peuvent tourner : rien n'est fait si une sauvegarde a déjà réussi aujourd'hui, et un seul serveur prend
     * le passage du jour ({@link SettingsService#claimBackupRun}).
     */
    public void runDaily() {
        try {
            if (environment.dev() || !folder.enabled() || !settings.backupSharepointEnabled()) {
                return;
            }
            LocalDate today = now().toLocalDate();
            LocalDateTime lastSuccess = settings.backupState().lastSuccessAt();
            if (lastSuccess != null && !lastSuccess.toLocalDate().isBefore(today)) {
                return;
            }
            if (!settings.claimBackupRun(today) || !running.compareAndSet(false, true)) {
                return;
            }
            try {
                store(SCHEDULED_AUTHOR);
            } finally {
                running.set(false);
            }
        } catch (BackupFailedException e) {
            // déjà journalisé et enregistré dans l'état
        } catch (RuntimeException e) {
            log.error("Sauvegarde quotidienne dans SharePoint : erreur inattendue", e);
        }
    }

    /**
     * Pour le rapport hebdomadaire des administrateurs : la sauvegarde quotidienne est attendue (production, SharePoint
     * configuré, réglage activé) et aucune n'a réussi depuis plus de {@link #LATE_AFTER_DAYS} jours. Sinon {@code null}.
     */
    public Late late() {
        if (environment.dev() || !folder.enabled() || !settings.backupSharepointEnabled()) {
            return null;
        }
        SettingsService.BackupState state = settings.backupState();
        LocalDateTime success = state.lastSuccessAt();
        if (success != null && !success.isBefore(now().minusDays(LATE_AFTER_DAYS))) {
            return null;
        }
        boolean failedSince = state.lastErrorAt() != null && (success == null || state.lastErrorAt().isAfter(success));
        return new Late(success, failedSince ? state.lastError() : null);
    }

    // ------------------------------------------------------------------------------------------------

    /**
     * Dépose la sauvegarde du jour, puis fait le ménage ; un échec du dépôt est enregistré dans l'état.
     *
     * @param exportedBy auteur inscrit dans le fichier ; null : l'administrateur connecté
     */
    private void store(String exportedBy) {
        String file = fileName(now().toLocalDate());
        try {
            byte[] content = json.writeValueAsBytes(exportedBy == null ? backup.export() : backup.export(exportedBy));
            folder.put(file, "application/json", content);
            settings.recordBackupSuccess(now(), file);
            log.info("Sauvegarde « {} » déposée dans le dossier SharePoint « {} » ({} octets)", file, folder.name(), content.length);
        } catch (RuntimeException e) {
            String message = explain(e);
            recordError(message);
            throw new BackupFailedException(message);
        }
        prune();
    }

    /** Ne garde que les {@link #keep} sauvegardes les plus récentes (la date est dans le nom) ; un échec est sans conséquence. */
    private void prune() {
        try {
            List<GraphFiles.Entry> backups = folder.files().stream()
                    .filter(f -> f.name() != null && fileNames.matcher(f.name()).matches())
                    .sorted(Comparator.comparing(GraphFiles.Entry::name).reversed())
                    .toList();
            for (GraphFiles.Entry old : backups.subList(Math.min(keep, backups.size()), backups.size())) {
                try {
                    folder.delete(old);
                    log.info("Ancienne sauvegarde « {} » retirée du dossier SharePoint", old.name());
                } catch (RuntimeException e) {
                    log.warn("Ancienne sauvegarde « {} » non retirée de SharePoint : {}", old.name(), e.getMessage());
                }
            }
        } catch (RuntimeException e) {
            log.warn("Ménage des anciennes sauvegardes dans SharePoint impossible : {}", e.getMessage());
        }
    }

    /** Erreur → phrase affichable aux administrateurs (statuts de Microsoft Graph traduits, détail dans le journal). */
    private String explain(Exception e) {
        if (!(e instanceof SharePointException refused)) {
            log.error("Sauvegarde dans SharePoint : erreur inattendue", e);
            return "Erreur inattendue pendant la sauvegarde (détail dans le journal du serveur)";
        }
        log.warn("Sauvegarde dans SharePoint impossible ({}) : {}", refused.getStatus().value(), refused.getMessage());
        String message = switch (refused.getStatus()) {
            // Jeton refusé par Graph (le message « session expirée » s'adresse à un utilisateur connecté)
            case UNAUTHORIZED -> SharePointException.SESSION_EXPIRED.equals(refused.getMessage())
                    ? "Jeton d'application refusé par Microsoft Graph : vérifiez le certificat et l'inscription Entra ID de l'application"
                    : refused.getMessage();
            case FORBIDDEN -> accessDenied();
            case NOT_FOUND -> refused.getMessage() + " : vérifiez le site et la bibliothèque SharePoint configurés, "
                    + "et le droit donné à l'application sur ce site";
            default -> refused.getMessage();
        };
        return refused.getGraphDetail() == null ? message
                : message + " (réponse de Microsoft Graph à la requête " + refused.getGraphDetail() + ")";
    }

    /**
     * Refus (403) : la phrase dépend des permissions d'application que porte le jeton, pour dire où agir (Entra ID,
     * droit sur le site, ou SharePoint lui-même). Le jeton refusé a déjà été renouvelé par {@link SharePointBackupFolder}.
     */
    private String accessDenied() {
        List<String> roles = folder.applicationRoles();
        if (roles == null) {
            return ACCESS_DENIED;
        }
        List<String> onFiles = roles.stream().filter(FILE_ROLES::contains).toList();
        if (onFiles.isEmpty()) {
            return "Accès refusé par SharePoint : le jeton de l'application ne porte aucune permission sur les fichiers "
                    + "(permissions reçues : " + (roles.isEmpty() ? "aucune" : String.join(", ", roles)) + "). Dans Entra ID, ajoutez "
                    + "Sites.Selected ou Files.ReadWrite.All (autorisations de l'application) puis accordez le consentement "
                    + "d'administrateur ; la prise en compte par Microsoft peut demander quelques minutes";
        }
        if (onFiles.equals(List.of("Sites.Selected"))) {
            return "Accès refusé par SharePoint : la permission Sites.Selected est accordée, mais l'application n'a pas reçu "
                    + "le droit d'écrire sur le site des documents (à donner une fois, voir le README : « Sauvegarde quotidienne "
                    + "dans SharePoint »)";
        }
        return "Accès refusé par SharePoint alors que l'application porte " + String.join(", ", onFiles) + " : le refus vient "
                + "du site ou de la bibliothèque (bibliothèque en lecture seule, site verrouillé, stratégie d'accès du tenant…)";
    }

    private void recordError(String message) {
        try {
            settings.recordBackupError(now(), message);
        } catch (RuntimeException e) {
            log.error("État de la sauvegarde SharePoint non enregistré", e);
        }
    }

    private String fileName(LocalDate day) {
        return filePrefix + day + ".json";
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clockProvider.getIfUnique(() -> Clock.system(PARIS)).withZone(PARIS)).withNano(0);
    }

    /** Date et heure de Paris, toujours avec les secondes (« 2026-11-23T03:15:00 ») : comparables entre elles par l'interface. */
    private static String text(LocalDateTime value) {
        return value == null ? null : value.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
    }
}
