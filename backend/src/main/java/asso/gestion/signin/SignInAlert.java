package asso.gestion.signin;

import asso.gestion.config.Organization;
import asso.gestion.mail.AdminReportService;
import asso.gestion.mail.MailSender;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import java.time.LocalDateTime;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Le seuil et la prise d'alerte se décident avec l'écriture ; le courriel part après validation, sans donnée du visiteur. */
@Component
final class SignInAlert {

    private static final Logger log = LoggerFactory.getLogger(SignInAlert.class);
    private static final int THRESHOLD = 10;
    /** Un inconnu qui change sans cesse d'adresse ne doit pas remplir la boîte des administrateurs. */
    private static final int MAX_ALERTS_PER_HOUR = 5;
    private final JdbcTemplate jdbc;
    private final AdminReportService admins;
    private final MailSender mail;
    private final Organization organization;
    private final String appUrl;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(30), Thread.ofPlatform().daemon().name("org-alertes-connexion").factory(),
            (task, pool) -> log.warn("Alerte de connexion non envoyée : file pleine ou serveur arrêté"));

    SignInAlert(JdbcTemplate jdbc, AdminReportService admins, MailSender mail, Organization organization,
                @Value("${asso.mail.app-url:}") String appUrl) {
        this.jdbc = jdbc;
        this.admins = admins;
        this.mail = mail;
        this.organization = organization;
        this.appUrl = appUrl.strip().replaceAll("/+$", "");
    }

    record Decision(LocalDateTime ipAt, LocalDateTime accountAt) {
        static final Decision NONE = new Decision(null, null);
        boolean send() { return ipAt != null || accountAt != null; }
    }

    /** Dix instants par ligne suffisent : au-delà, le seuil est de toute façon atteint. */
    static String append(String recent, long seconds) {
        if (recent.split(",").length >= THRESHOLD) recent = recent.substring(recent.indexOf(',') + 1);
        return recent + "," + seconds;
    }

    Decision forNextAttempt(LocalDateTime now, String ip, String account) {
        if (ip.isEmpty() && account.isEmpty()) return Decision.NONE;
        LocalDateTime since = now.minusHours(1);
        Decision decision = jdbc.query("""
                SELECT ip, username, first_at, recent_seconds, ip_alert_at, account_alert_at
                FROM sign_in_failure WHERE last_at > ? AND ((ip = ? AND ip <> '') OR (username = ? AND username <> ''))
                """, rs -> {
            int byIp = 0, byAccount = 0;
            boolean ipNotified = false, accountNotified = false;
            while (rs.next()) {
                LocalDateTime first = rs.getObject("first_at", LocalDateTime.class);
                int count = 0;
                for (String offset : rs.getString("recent_seconds").split(",")) {
                    if (first.plusSeconds(Integer.parseInt(offset)).isAfter(since)) count++;
                }
                if (!ip.isEmpty() && ip.equals(rs.getString("ip"))) {
                    byIp += count;
                    var previous = rs.getObject("ip_alert_at", LocalDateTime.class);
                    ipNotified |= previous != null && previous.isAfter(since);
                }
                if (!account.isEmpty() && account.equals(rs.getString("username"))) {
                    byAccount += count;
                    var previous = rs.getObject("account_alert_at", LocalDateTime.class);
                    accountNotified |= previous != null && previous.isAfter(since);
                }
            }
            return new Decision(!ipNotified && byIp + 1 >= THRESHOLD ? now : null,
                    !accountNotified && byAccount + 1 >= THRESHOLD ? now : null);
        }, since, ip, account);
        return decision.send() && jdbc.queryForObject("SELECT COUNT(*) FROM sign_in_failure WHERE ip_alert_at > ? "
                + "OR account_alert_at > ?", Integer.class, since, since) >= MAX_ALERTS_PER_HOUR ? Decision.NONE : decision;
    }

    void send() {
        worker.execute(() -> {
            try {
                String link = appUrl.isEmpty() ? "Administration › Sécurité"
                        : "<a href=\"" + HtmlUtils.htmlEscape(appUrl) + "/?ouvrir=securite\">Administration › Sécurité</a>";
                String subject = "[" + organization.shortName() + "] Alerte : connexions échouées";
                String html = "<h2>Connexions échouées</h2><p>Au moins " + THRESHOLD + " tentatives ont échoué en une heure "
                        + "pour une même adresse IP ou un même compte. Cela ne signifie pas nécessairement un abus.</p>"
                        + "<p>Consultez le journal dans " + link + " pour vérifier ces tentatives. Cette alerte s'y désactive aussi.</p>";
                for (String to : admins.recipients()) {
                    try {
                        mail.send(to, subject, html);
                    } catch (RuntimeException e) {
                        log.warn("Envoi de l'alerte de connexion impossible : {}", e.getClass().getSimpleName());
                    }
                }
            } catch (RuntimeException e) {
                log.warn("Préparation de l'alerte de connexion impossible : {}", e.getClass().getSimpleName());
            }
        });
    }

    @PreDestroy
    void stop() {
        worker.shutdown();
    }
}
