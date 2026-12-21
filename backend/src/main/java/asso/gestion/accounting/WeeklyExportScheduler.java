package asso.gestion.accounting;

import jakarta.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Export planifié de la comptabilité dans SharePoint : passage chaque nuit à 1 h (heure de Paris ; réglable par
 * {@code asso.backup.accounting-export-cron}). C'est le service qui ne dépose que les jours de la fréquence choisie
 * par les administrateurs (le samedi sans choix, chaque jour, ou le 1er du mois : {@link ExportFrequency}) — une
 * planification qui ne passerait pas chaque nuit en manquerait. Désactivable par configuration avec la sauvegarde
 * quotidienne ({@code asso.backup.scheduler-enabled=false}) ; sans effet hors production, sans SharePoint configuré,
 * si le réglage est désactivé ou si la comptabilité est vide (voir {@link WeeklyExportService#runScheduled}).
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "asso.backup.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class WeeklyExportScheduler {

    private final WeeklyExportService exports;
    /** Fil propre à l'export : un SharePoint lent ne retarde pas les autres tâches planifiées (notifications, e-mails). */
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "org-export-compta");
        t.setDaemon(true);
        return t;
    });

    public WeeklyExportScheduler(WeeklyExportService exports) {
        this.exports = exports;
    }

    @Scheduled(cron = "${asso.backup.accounting-export-cron:0 0 1 * * *}", zone = "Europe/Paris")
    public void exportToSharePoint() {
        executor.execute(exports::runScheduled);
    }

    @PreDestroy
    void stop() {
        executor.shutdown();
    }
}
