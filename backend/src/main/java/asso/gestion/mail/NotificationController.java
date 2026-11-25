package asso.gestion.mail;

import asso.gestion.mail.MailDigestService.Frequency;
import asso.gestion.mail.MailDigestService.RunResult;
import asso.gestion.safety.ActivityMonitor;
import asso.gestion.security.CurrentUserService.CurrentUser;
import asso.gestion.security.CurrentUserService;
import asso.gestion.settings.SettingsService;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Map;

/**
 * Notifications par mail : chacun choisit la fréquence du mail récapitulatif et son adresse personnelle ;
 * les administrateurs peuvent lancer l'envoi immédiatement.
 * <p>
 * {@code /api/me/notifications/**} : chaque membre pour son propre compte ; {@code /api/admin/mail/**} : administrateurs
 * uniquement (SecurityConfig). Préférences enregistrées dans la table {@code app_users}.
 */
@RestController
public class NotificationController {

    /**
     * @param externalEmailSource {@code entra} (compte Microsoft 365), {@code user}, {@code admin} ou null
     * @param mailEnabled         envoi des mails activé par les administrateurs (Paramètres)
     */
    public record NotificationsDto(String frequency, String externalEmail, String externalEmailSource, boolean mailEnabled,
                                   LocalDateTime lastDigestAt) {}

    /** Fréquence souhaitée pour l'envoi du récapitulatif (l'adresse e-mail n'est pas modifiable par l'utilisateur). */
    public record NotificationsPayload(String frequency) {}

    /** Mails de test d'un simple membre : type compté par {@link ActivityMonitor} et limite par heure. */
    private static final String TEST_MAIL = "MAIL_TEST";
    static final int MEMBER_TESTS_PER_HOUR = 5;

    private final JdbcTemplate jdbc;
    private final CurrentUserService currentUser;
    private final SettingsService settings;
    private final MailDigestService digests;
    private final ActivityMonitor monitor;

    public NotificationController(JdbcTemplate jdbc, CurrentUserService currentUser, SettingsService settings,
                                  MailDigestService digests, ActivityMonitor monitor) {
        this.monitor = monitor;
        this.jdbc = jdbc;
        this.currentUser = currentUser;
        this.settings = settings;
        this.digests = digests;
    }

    /** Préférences de l'utilisateur courant. */
    @GetMapping("/api/me/notifications")
    public NotificationsDto get() {
        return read(ensureAccount());
    }

    /** Modifie la fréquence du récapitulatif (l'adresse personnelle provient de Microsoft 365 ou d'un administrateur). */
    @PutMapping("/api/me/notifications")
    public NotificationsDto update(@RequestBody NotificationsPayload payload) {
        if (payload == null) {
            throw new IllegalArgumentException("Préférences manquantes");
        }
        String username = ensureAccount();
        if (payload.frequency() != null) {
            jdbc.update("UPDATE app_users SET mail_frequency = ? WHERE username = ?",
                    Frequency.parse(payload.frequency()).name(), username);
        }
        return read(username);
    }

    /** Envoie immédiatement le récapitulatif à l'utilisateur courant. */
    @PostMapping("/api/me/notifications/test")
    public Map<String, String> test() {
        String username = ensureAccount();
        CurrentUser user = currentUser.current();
        boolean limited = monitor.monitored(user);
        if (limited && monitor.count(username, TEST_MAIL, Duration.ofHours(1)) >= MEMBER_TESTS_PER_HOUR) {
            monitor.alert(username, ActivityMonitor.Signal.MAILS,
                    "limite de " + MEMBER_TESTS_PER_HOUR + " mails de test par heure atteinte");
            throw new IllegalArgumentException("Vous avez déjà demandé " + MEMBER_TESTS_PER_HOUR
                    + " mails de test en une heure : réessayez plus tard");
        }
        String sentTo = digests.sendTest(username);
        if (limited) {
            monitor.record(username, TEST_MAIL, 1);
        }
        return Map.of("sentTo", sentTo);
    }

    /** Lance immédiatement l'envoi des récapitulatifs prévus aujourd'hui (administrateurs). */
    @PostMapping("/api/admin/mail/run")
    public RunResult run() {
        if (!settings.mailEnabled()) {
            throw new IllegalArgumentException("L'envoi des mails est désactivé : activez-le dans les paramètres");
        }
        return digests.runDue();
    }

    private NotificationsDto read(String username) {
        return jdbc.queryForObject("SELECT mail_frequency, external_email, external_email_source, last_digest_at "
                        + "FROM app_users WHERE username = ?",
                (rs, i) -> new NotificationsDto(rs.getString("mail_frequency"), rs.getString("external_email"),
                        rs.getString("external_email_source"), settings.mailEnabled(),
                        rs.getTimestamp("last_digest_at") == null ? null : rs.getTimestamp("last_digest_at").toLocalDateTime()),
                username);
    }

    /** Compte courant, ajouté à app_users s'il n'y figure pas encore. */
    private String ensureAccount() {
        String username = currentUser.current().username();
        if (username == null || username.isBlank() || "anonyme".equalsIgnoreCase(username)) {
            throw new IllegalArgumentException("Compte inconnu");
        }
        String key = username.strip().toLowerCase(Locale.ROOT);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM app_users WHERE username = ?", Integer.class, key) == 0) {
            String name = currentUser.viewAs() == null ? currentUser.microsoftDisplayName() : currentUser.current().displayName();
            try {
                jdbc.update("INSERT INTO app_users (username, display_name, last_seen) VALUES (?, ?, NULL)", key,
                        name == null ? key : name);
            } catch (DataAccessException e) {
                // Ajouté entre-temps par une autre requête
            }
        }
        return key;
    }
}
