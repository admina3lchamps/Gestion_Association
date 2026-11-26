package asso.gestion.mail;

import asso.gestion.notification.DeviceNotificationService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Envoi quotidien des mails récapitulatifs, à 7 h (heure de Paris), sans effet si l'envoi des mails est désactivé
 * dans les paramètres de l'application. Planifie aussi le rapport hebdomadaire aux administrateurs et les tâches des
 * notifications Android (création quotidienne à 8 h, ménage, renvoi chaque minute des signaux « push » en attente).
 * Désactivable par configuration ({@code asso.mail.scheduler-enabled=false}) : cela arrête les mails programmés ET
 * ces tâches des notifications Android.
 * Les heures sont réglables ({@code asso.mail.cron}, {@code asso.mail.admin-report-cron}, {@code asso.notifications.cron}).
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "asso.mail.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class MailDigestScheduler {

    private final MailDigestService digests;
    private final AdminReportService reports;
    private final DeviceNotificationService notifications;

    public MailDigestScheduler(MailDigestService digests, AdminReportService reports, DeviceNotificationService notifications) {
        this.digests = digests;
        this.reports = reports;
        this.notifications = notifications;
    }

    /** Notifications de l'application Android : tâches à faire dans les sept jours, chaque jour à 8 h. */
    @Scheduled(cron = "${asso.notifications.cron:0 0 8 * * *}", zone = "Europe/Paris")
    public void createDailyNotifications() {
        notifications.runDaily();
        notifications.dispatchPending();
    }

    /**
     * Signal de réveil « push » des notifications arrivées à échéance (« Me le rappeler demain ») ou dont l'envoi
     * avait échoué : chaque minute. Les nouvelles notifications sont signalées immédiatement après l'écriture.
     */
    @Scheduled(fixedDelayString = "${asso.push.dispatch-delay-ms:60000}", initialDelayString = "${asso.push.dispatch-delay-ms:60000}")
    public void dispatchPushSignals() {
        notifications.dispatchPending();
    }

    /** Rapport aux administrateurs : le lundi à 7 h 30 (sans effet s'il est désactivé dans les paramètres). */
    @Scheduled(cron = "${asso.mail.admin-report-cron:0 30 7 * * MON}", zone = "Europe/Paris")
    public void sendAdminReport() {
        reports.runWeekly();
    }

    /** Récapitulatifs du jour : chaque jour à 7 h (chacun selon sa fréquence, voir MailDigestService#isDue). */
    @Scheduled(cron = "${asso.mail.cron:0 0 7 * * *}", zone = "Europe/Paris")
    public void sendDueDigests() {
        digests.runDue();
    }
}
