package asso.gestion.safety;

import asso.gestion.config.Organization;
import asso.gestion.mail.AdminReportService;
import asso.gestion.mail.MailSender;
import asso.gestion.security.CurrentUserService.CurrentUser;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.HtmlUtils;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Compteurs d'activité par compte et alertes aux administrateurs (voir {@code package-info}).
 * <p>
 * Les écritures se font dans leur propre transaction : un compteur ou une alerte restent enregistrés même si l'action
 * qui les a déclenchés est refusée et annulée (sinon chaque tentative refusée renverrait un e-mail).
 */
@Service
public class ActivityMonitor {

    private static final Logger log = LoggerFactory.getLogger(ActivityMonitor.class);

    /** Signaux remontés aux administrateurs ; le libellé figure dans l'objet de l'e-mail. */
    public enum Signal {
        DELETIONS("Suppressions en série"),
        WRITES("Modifications en série"),
        SURGE("Hausse inhabituelle de l'activité"),
        POLLS("Sondages ou e-mails de sondage en série"),
        NOTES("Notes : limite atteinte"),
        CHAT("Messagerie : envois en rafale"),
        LOCKS("Verrous d'édition en nombre"),
        PHOTOS("Photos : dépôts ou commentaires en rafale"),
        MAILS("Mails de test en rafale"),
        REFUSALS("Refus répétés");

        private final String label;

        Signal(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** Demandes refusées en dix minutes à partir desquelles les administrateurs sont prévenus. */
    static final int REFUSALS_THRESHOLD = 10;
    private static final Duration ALERT_INTERVAL = Duration.ofHours(1);
    /** Garde-fou : au-delà, les alertes ne sont plus que journalisées. */
    private static final int MAX_ALERTS_PER_HOUR = 30;
    private static final Duration RETENTION = Duration.ofDays(8);
    private static final String ALERT_PREFIX = "ALERT:";
    private static final String REFUSAL = "REFUSAL";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate ownTransaction;
    private final MailSender mailSender;
    private final AdminReportService adminReport;
    private final String appUrl;
    private final Organization organization;
    private final ExecutorService mailExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "org-alertes");
        t.setDaemon(true);
        return t;
    });
    private final AtomicReference<LocalDateTime> lastPurge = new AtomicReference<>(LocalDateTime.MIN);

    public ActivityMonitor(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, MailSender mailSender,
                           AdminReportService adminReport, @Value("${asso.mail.app-url:}") String appUrl,
                           Organization organization) {
        this.organization = organization;
        this.jdbc = jdbc;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.mailSender = mailSender;
        this.adminReport = adminReport;
        this.appUrl = appUrl == null ? "" : appUrl.strip().replaceAll("/+$", "");
    }

    @PreDestroy
    void stop() {
        mailExecutor.shutdown();
    }

    /** Compte surveillé : simple membre (ni bureau, ni administrateur, quel que soit le profil affiché). */
    public boolean monitored(CurrentUser user) {
        return user != null && user.username() != null && !user.bureau() && !user.adminAccount();
    }

    /** Compte {@code amount} unités d'une action du compte. */
    public void record(String username, String kind, int amount) {
        if (username == null || username.isBlank() || amount <= 0) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        ownTransaction.executeWithoutResult(status -> {
            jdbc.update("INSERT INTO member_activity (username, kind, amount, created_at) VALUES (?, ?, ?, ?)",
                    key(username), kind, amount, Timestamp.valueOf(now));
            LocalDateTime previous = lastPurge.get();
            if (previous.isBefore(now.minusHours(1)) && lastPurge.compareAndSet(previous, now)) {
                jdbc.update("DELETE FROM member_activity WHERE created_at < ?", Timestamp.valueOf(now.minus(RETENTION)));
            }
        });
    }

    /** Unités d'une action du compte sur la période écoulée. */
    public int count(String username, String kind, Duration window) {
        if (username == null || username.isBlank()) {
            return 0;
        }
        Integer total = jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM member_activity WHERE username = ? "
                + "AND kind = ? AND created_at > ?", Integer.class, key(username), kind,
                Timestamp.valueOf(LocalDateTime.now().minus(window)));
        return total == null ? 0 : total;
    }

    record Reference(long total, int activeDays) {}

    /** Les sept jours précédant les dernières 24 h : la hausse en cours ne relève pas sa propre référence. */
    Reference previousWeek(String username, String kind) {
        LocalDateTime end = LocalDateTime.now().minusHours(24);
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(amount), 0), COUNT(DISTINCT CAST(created_at AS DATE))
                FROM member_activity WHERE username = ? AND kind = ? AND created_at > ? AND created_at <= ?
                """, (rs, i) -> new Reference(rs.getLong(1), rs.getInt(2)), key(username), kind,
                Timestamp.valueOf(end.minusDays(7)), Timestamp.valueOf(end));
    }

    /** Demande refusée à ce compte (hors administrateurs) ; prévient les administrateurs quand elles se répètent. */
    public void refusal(CurrentUser user) {
        if (user == null || user.username() == null || user.username().isBlank() || user.adminAccount()) {
            return;
        }
        record(user.username(), REFUSAL, 1);
        int refused = count(user.username(), REFUSAL, Duration.ofMinutes(10));
        if (refused >= REFUSALS_THRESHOLD) {
            alert(user.username(), Signal.REFUSALS, refused + " demandes refusées par le serveur en dix minutes "
                    + "(action réservée, rubrique masquée ou donnée d'une autre personne)");
        }
    }

    /**
     * Prévient les administrateurs par e-mail, au plus une fois par compte, par signal et par heure.
     *
     * @param detail phrase écrite par l'application (nombres, noms de rubrique) : jamais de contenu saisi par le compte
     */
    public void alert(String username, Signal signal, String detail) {
        if (username == null || username.isBlank()) {
            return;
        }
        String account = key(username);
        String kind = ALERT_PREFIX + signal.name();
        LocalDateTime now = LocalDateTime.now();
        Timestamp since = Timestamp.valueOf(now.minus(ALERT_INTERVAL));
        Boolean send = ownTransaction.execute(status -> {
            Integer same = jdbc.queryForObject("SELECT COUNT(*) FROM member_activity WHERE username = ? AND kind = ? "
                    + "AND created_at > ?", Integer.class, account, kind, since);
            if (same != null && same > 0) {
                return false;
            }
            Integer all = jdbc.queryForObject("SELECT COUNT(*) FROM member_activity WHERE kind LIKE 'ALERT:%' "
                    + "AND created_at > ?", Integer.class, since);
            jdbc.update("INSERT INTO member_activity (username, kind, amount, created_at) VALUES (?, ?, 1, ?)",
                    account, kind, Timestamp.valueOf(now));
            return all == null || all < MAX_ALERTS_PER_HOUR;
        });
        log.warn("Alerte de sûreté — {} : compte {} — {}{}", signal.label(), account, detail,
                Boolean.TRUE.equals(send) ? "" : " (e-mail non renvoyé)");
        if (!Boolean.TRUE.equals(send)) {
            return;
        }
        String subject = "[" + organization.shortName() + "] Alerte de sûreté : " + signal.label() + " (" + account + ")";
        String html = html(account, signal, detail, now);
        mailExecutor.execute(() -> {
            try {
                List<String> to = adminReport.recipients();
                for (String address : to) {
                    try {
                        mailSender.send(address, subject, html);
                    } catch (RuntimeException e) {
                        log.error("Alerte de sûreté : échec de l'envoi à {}", address, e);
                    }
                }
            } catch (RuntimeException e) {
                log.error("Alerte de sûreté : envoi impossible", e);
            }
        });
    }

    private String html(String account, Signal signal, String detail, LocalDateTime when) {
        String name = jdbc.queryForList("SELECT display_name FROM app_users WHERE LOWER(username) = ?", String.class, account)
                .stream().filter(n -> n != null).findFirst().orElse("");
        String history = appUrl.isEmpty() ? "Administration › Historique"
                : "<a href=\"" + HtmlUtils.htmlEscape(appUrl) + "/?ouvrir=historique\">Administration › Historique</a>";
        return "<h2>Alerte de sûreté</h2>"
                + "<p><strong>" + HtmlUtils.htmlEscape(signal.label()) + "</strong></p>"
                + "<p>Compte : <strong>" + HtmlUtils.htmlEscape(name.isBlank() ? account : name + " (" + account + ")") + "</strong><br>"
                + "Constat : " + HtmlUtils.htmlEscape(detail) + "<br>"
                + "Date : " + when.format(DateTimeFormatter.ofPattern("dd/MM/yyyy 'à' HH:mm")) + "</p>"
                + "<p>À vérifier : " + history + " (les modifications y sont annulables), puis auprès de la personne.<br>"
                + "En cas d'abus : passer l'application en lecture seule (Administration › Accès et affichage), masquer la "
                + "rubrique concernée, et retirer le compte du groupe Microsoft 365 (effet sous 24 heures).</p>"
                + "<p><small>Message automatique de l'application " + HtmlUtils.htmlEscape(organization.appName(), "UTF-8") + " : au plus une alerte par compte, par signal et par heure. "
                + "Une alerte signale une activité inhabituelle, pas nécessairement un abus.</small></p>";
    }

    private static String key(String username) {
        return username.strip().toLowerCase(Locale.ROOT);
    }
}
