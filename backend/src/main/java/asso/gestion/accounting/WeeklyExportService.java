package asso.gestion.accounting;

import asso.gestion.config.AppEnvironment;
import asso.gestion.settings.SettingsService;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Export planifié de la comptabilité dans SharePoint : le classeur complet de
 * {@link AccountingExportService#exportAll} (toutes les comptabilités, tous leurs exercices — celui de « Tout
 * exporter ») est déposé dans le dossier des exports ({@link ExportArchive}), sous le nom
 * {@code comptabilite-complete-AAAA-MM-JJ.xlsx} (date de Paris) ; un second dépôt le même jour remplace le fichier.
 * Après un dépôt réussi, seuls les exports les plus récents sont gardés ({@link ExportFrequency#keep} : 12 par
 * défaut — {@code asso.backup.accounting-export-keep} —, 30 au moins quand l'export est quotidien) ; un fichier qui
 * ne porte pas exactement ce format de nom n'est jamais touché.
 * <p>
 * C'est une copie de secours lisible sans l'application, pour les <b>administrateurs</b> : le dossier leur est
 * réservé dans SharePoint, et l'export ne dépend pas de l'ouverture de la comptabilité au bureau. Le classeur porte
 * toute la comptabilité en clair : il n'est jamais écrit dans le journal.
 * <p>
 * {@link #runScheduled} (chaque nuit à 1 h, {@link WeeklyExportScheduler}) n'agit qu'en production, si SharePoint est
 * configuré, si le réglage est activé, si la comptabilité n'est pas vide et les jours de la fréquence choisie par
 * les administrateurs ({@link ExportFrequency} : le samedi sans choix, chaque jour, ou le 1er du mois — ce qui
 * laisse le nom de cette classe, d'avant ce réglage) ; {@link #exportNow} (bouton « Exporter
 * maintenant ») fait le même dépôt à la demande, aussi dans l'environnement de développement — qui a son propre
 * dossier ({@link SharePointExportArchive}).
 * <p>
 * Dernière réussite et dernière erreur sont tenues dans les réglages ({@link SettingsService#accountingExportState}) ;
 * le message d'erreur est une phrase de l'application, sans montant ni libellé.
 */
@Service
public class WeeklyExportService {

    static final String NOT_CONFIGURED = "SharePoint n'est pas configuré sur ce serveur : l'export de la comptabilité ne peut pas y être déposé";
    static final String NOTHING = "La comptabilité est vide : il n'y a rien à exporter";
    /** Nom d'un export ({@link AccountingExportService#fullName}) : le ménage ne retire que ces fichiers-là */
    private static final Pattern FILE_NAMES = Pattern.compile("comptabilite-complete-\\d{4}-\\d{2}-\\d{2}\\.xlsx");
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final Logger log = LoggerFactory.getLogger(WeeklyExportService.class);

    /**
     * État affiché dans Administration › Sauvegarde.
     *
     * @param configured un site SharePoint est configuré sur ce serveur
     * @param weekly     l'export planifié existe dans cet environnement (jamais dans le dev)
     * @param frequency  fréquence de l'export planifié ({@link ExportFrequency})
     * @param folder     chemin du dossier des exports, depuis la racine de la bibliothèque
     * @param keep       nombre d'exports gardés dans le dossier, à cette fréquence
     */
    public record Status(boolean configured, boolean weekly, String frequency, String folder, String library, int keep,
                         String lastSuccessAt, String lastFile, String lastErrorAt, String lastError) {}

    /**
     * Export planifié à signaler aux administrateurs : dernière réussite (null : aucun export n'a encore été
     * déposé), si elle date de plus de {@code afterDays} jours ({@link ExportFrequency#lateAfterDays} : un passage
     * manqué à la fréquence choisie), et erreur survenue depuis (null : aucune).
     */
    public record Late(LocalDateTime lastSuccessAt, boolean overdue, int afterDays, String lastError) {}

    /** Dépôt impossible ; le message, écrit pour les administrateurs, est aussi enregistré comme dernière erreur. */
    public static class ExportFailedException extends RuntimeException {
        public ExportFailedException(String message) {
            super(message);
        }
    }

    private final AccountingService accounting;
    private final AccountingExportService workbooks;
    private final ExportArchive archive;
    private final SettingsService settings;
    private final AppEnvironment environment;
    private final ObjectProvider<Clock> clockProvider;
    private final int keep;
    /** Un seul dépôt à la fois sur ce serveur (double clic, bouton pendant le passage planifié) */
    private final AtomicBoolean running = new AtomicBoolean();

    public WeeklyExportService(AccountingService accounting, AccountingExportService workbooks, ExportArchive archive,
                               SettingsService settings, AppEnvironment environment, ObjectProvider<Clock> clockProvider,
                               @Value("${asso.backup.accounting-export-keep:12}") int keep) {
        this.accounting = accounting;
        this.workbooks = workbooks;
        this.archive = archive;
        this.settings = settings;
        this.environment = environment;
        this.clockProvider = clockProvider;
        this.keep = Math.max(1, keep);
    }

    public Status status() {
        SettingsService.DepositState state = settings.accountingExportState();
        ExportFrequency frequency = frequency();
        return new Status(archive.enabled(), !environment.dev(), frequency.name(), archive.folder(), archive.library(),
                frequency.keep(keep),
                text(state.lastSuccessAt()), state.lastFile(), text(state.lastErrorAt()), state.lastError());
    }

    /**
     * Dépôt demandé par un administrateur, que l'export planifié soit activé ou non.
     *
     * @throws IllegalArgumentException SharePoint non configuré, comptabilité vide, ou dépôt déjà en cours
     * @throws ExportFailedException    dépôt impossible (erreur enregistrée dans l'état)
     */
    public Status exportNow() {
        if (!archive.enabled()) {
            throw new IllegalArgumentException(NOT_CONFIGURED);
        }
        if (accounting.blank()) {
            throw new IllegalArgumentException(NOTHING);
        }
        if (!running.compareAndSet(false, true)) {
            throw new IllegalArgumentException("Un export de la comptabilité dans SharePoint est déjà en cours");
        }
        try {
            store();
        } finally {
            running.set(false);
        }
        return status();
    }

    /**
     * Passage planifié de chaque nuit : ne lève jamais d'exception (un échec est enregistré dans l'état et
     * journalisé). Rien n'est fait — ni pris — un jour qui n'est pas dû à la fréquence choisie
     * ({@link ExportFrequency#due}). Plusieurs serveurs peuvent tourner : rien n'est fait si un export a déjà réussi
     * aujourd'hui, et un seul serveur prend le passage du jour ({@link SettingsService#claimAccountingExportRun}) —
     * un passage en échec n'est donc pas retenté le jour même.
     */
    public void runScheduled() {
        try {
            if (!expected()) {
                return;
            }
            LocalDate today = now().toLocalDate();
            if (!frequency().due(today)) {
                return;
            }
            LocalDateTime lastSuccess = settings.accountingExportState().lastSuccessAt();
            if (lastSuccess != null && !lastSuccess.toLocalDate().isBefore(today)) {
                return;
            }
            if (!settings.claimAccountingExportRun(today) || !running.compareAndSet(false, true)) {
                return;
            }
            try {
                store();
            } finally {
                running.set(false);
            }
        } catch (ExportFailedException e) {
            // déjà journalisé et enregistré dans l'état
        } catch (RuntimeException e) {
            log.error("Export planifié de la comptabilité dans SharePoint : erreur inattendue", e);
        }
    }

    /**
     * Pour le rapport hebdomadaire des administrateurs : l'export est attendu ({@link #expected}) et
     * <ul>
     *   <li>aucun dépôt n'a encore réussi — comme pour la sauvegarde quotidienne : un export attendu qui ne se ferait
     *       jamais (planification coupée sur le serveur, passage interrompu avant d'avoir rien enregistré) ne doit pas
     *       rester silencieux ; le rapport peut donc le dire avant le premier passage dû (une fois au plus en
     *       quotidien et en hebdomadaire, chaque lundi jusqu'au 1er en mensuel) ;</li>
     *   <li>ou le dernier essai a échoué (un samedi en panne se dit dès le lundi : en hebdomadaire, le suivant n'est
     *       tenté qu'une semaine plus tard) ;</li>
     *   <li>ou aucun dépôt n'a réussi depuis plus de {@link ExportFrequency#lateAfterDays} jours (un passage dû
     *       qui n'a pas eu lieu).</li>
     * </ul>
     * Sinon {@code null}.
     */
    public Late late() {
        if (!expected()) {
            return null;
        }
        SettingsService.DepositState state = settings.accountingExportState();
        LocalDateTime success = state.lastSuccessAt();
        boolean failedSince = state.lastErrorAt() != null && (success == null || state.lastErrorAt().isAfter(success));
        int afterDays = frequency().lateAfterDays();
        boolean overdue = success != null && success.isBefore(now().minusDays(afterDays));
        return success == null || failedSince || overdue
                ? new Late(success, overdue, afterDays, failedSince ? state.lastError() : null) : null;
    }

    // ------------------------------------------------------------------------------------------------

    /** Le passage planifié a lieu ici : production, SharePoint configuré, réglage activé, comptabilité non vide. */
    private boolean expected() {
        return !environment.dev() && archive.enabled() && settings.accountingExportEnabled() && !accounting.blank();
    }

    /** Fréquence choisie par les administrateurs, relue à chaque fois : un changement vaut dès le passage suivant. */
    private ExportFrequency frequency() {
        return ExportFrequency.of(settings.accountingExportFrequency());
    }

    /** Dépose le classeur du jour, puis fait le ménage ; un échec du dépôt est enregistré dans l'état. */
    private void store() {
        String file = AccountingExportService.fullName(now().toLocalDate());
        try {
            byte[] content = workbooks.exportAll().bytes();
            archive.put(file, content);
            settings.recordAccountingExportSuccess(now(), file);
            log.info("Export de la comptabilité « {} » déposé dans le dossier SharePoint « {} » ({} octets)", file, archive.folder(), content.length);
        } catch (RuntimeException e) {
            String message = explain(e);
            recordError(message);
            throw new ExportFailedException(message);
        }
        prune();
    }

    /**
     * Ne garde que les exports les plus récents (la date est dans le nom), au nombre de la fréquence choisie
     * ({@link ExportFrequency#keep}) ; un échec est sans conséquence.
     */
    private void prune() {
        try {
            int keep = frequency().keep(this.keep);
            List<ExportArchive.Stored> exports = archive.files().stream()
                    .filter(f -> f.name() != null && FILE_NAMES.matcher(f.name()).matches())
                    .sorted(Comparator.comparing(ExportArchive.Stored::name).reversed())
                    .toList();
            for (ExportArchive.Stored old : exports.subList(Math.min(keep, exports.size()), exports.size())) {
                try {
                    archive.delete(old);
                    log.info("Ancien export de la comptabilité « {} » retiré du dossier SharePoint", old.name());
                } catch (RuntimeException e) {
                    log.warn("Ancien export de la comptabilité « {} » non retiré de SharePoint : {}", old.name(), e.getMessage());
                }
            }
        } catch (RuntimeException e) {
            log.warn("Ménage des anciens exports de la comptabilité dans SharePoint impossible : {}", e.getMessage());
        }
    }

    /** Erreur → phrase affichable aux administrateurs : celle du dossier, sinon une phrase sans détail (il reste dans le journal). */
    private String explain(RuntimeException e) {
        if (e instanceof ExportArchiveException refused) {
            return refused.getMessage();
        }
        log.error("Export de la comptabilité dans SharePoint : erreur inattendue", e);
        return "Erreur inattendue pendant l'export de la comptabilité (détail dans le journal du serveur)";
    }

    private void recordError(String message) {
        try {
            settings.recordAccountingExportError(now(), message);
        } catch (RuntimeException e) {
            log.error("État de l'export de la comptabilité dans SharePoint non enregistré", e);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clockProvider.getIfUnique(() -> Clock.system(PARIS)).withZone(PARIS)).withNano(0);
    }

    /** Date et heure de Paris, toujours avec les secondes (« 2026-12-05T01:00:00 ») : comparables entre elles par l'interface. */
    private static String text(LocalDateTime value) {
        return value == null ? null : value.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
    }
}
