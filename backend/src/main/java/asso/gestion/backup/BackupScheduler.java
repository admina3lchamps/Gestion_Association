package asso.gestion.backup;

import jakarta.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Sauvegarde quotidienne dans SharePoint, chaque nuit à 3 h 15 (heure de Paris ; réglable par {@code asso.backup.cron}).
 * Désactivable par configuration ({@code asso.backup.scheduler-enabled=false}) ; sans effet hors production, sans
 * SharePoint configuré ou si le réglage est désactivé (voir {@link SharePointBackupService#runDaily}).
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "asso.backup.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class BackupScheduler {

    private final SharePointBackupService backups;
    /** Fil propre à la sauvegarde : un SharePoint lent ne retarde pas les autres tâches planifiées (notifications, e-mails). */
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "org-sauvegarde");
        t.setDaemon(true);
        return t;
    });

    public BackupScheduler(SharePointBackupService backups) {
        this.backups = backups;
    }

    @Scheduled(cron = "${asso.backup.cron:0 15 3 * * *}", zone = "Europe/Paris")
    public void backupToSharePoint() {
        executor.execute(backups::runDaily);
    }

    @PreDestroy
    void stop() {
        executor.shutdown();
    }
}
