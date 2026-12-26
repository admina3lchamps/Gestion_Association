package asso.gestion.signin;

import asso.gestion.security.AccountSwitchService;
import asso.gestion.settings.SettingsService;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Une connexion n'attend jamais le journal et n'échoue jamais à cause de lui : l'écriture se fait sur un fil à part,
 * même si la base tarde ou si un inconnu provoque des échecs en rafale. File pleine : la tentative n'est pas notée.
 * Planification activée ici aussi : la purge ne dépend pas de celle de la sauvegarde ou des e-mails.
 */
@Service
@EnableScheduling
public class SignInFailureLog {

    static final int MAX_ROWS = 2_000;
    private static final int NEW_ROWS_PER_MINUTE = 30;
    private static final int MAX_WAITING = 200;
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final Logger log = LoggerFactory.getLogger(SignInFailureLog.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate ownTransaction;
    private final Clock clock;
    private final AccountSwitchService accounts;
    private final HostNames hosts;
    private final SettingsService settings;
    private final SignInAlert alerts;
    /** Un seul fil, un seul serveur : regroupement, plafonds et prise d'alerte se décident sans concurrence. */
    final ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(MAX_WAITING), Thread.ofPlatform().daemon().name("org-connexions").factory(),
            new ThreadPoolExecutor.DiscardPolicy());

    SignInFailureLog(JdbcTemplate jdbc, PlatformTransactionManager transactions, ObjectProvider<Clock> clocks,
                     AccountSwitchService accounts, HostNames hosts, SettingsService settings, SignInAlert alerts) {
        this.jdbc = jdbc;
        this.ownTransaction = new TransactionTemplate(transactions);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.ownTransaction.setTimeout(3);
        this.clock = clocks.getIfUnique(() -> Clock.system(PARIS)).withZone(PARIS);
        this.accounts = accounts;
        this.hosts = hosts;
        this.settings = settings;
        this.alerts = alerts;
    }

    public void record(HttpServletRequest request, SignInReason reason, String code, String username) {
        // Lus tout de suite : la requête n'existe plus quand l'écriture se fait
        LocalDateTime now = LocalDateTime.now(clock).withNano(0);
        String ip = ClientAddress.of(request);
        Optional<String> device = accounts.deviceHash(request);
        writer.execute(() -> write(now, reason, code, ip, username, device));
    }

    private void write(LocalDateTime now, SignInReason reason, String code, String ip, String username, Optional<String> device) {
        try {
            boolean known = username != null && !username.isBlank();
            String found = (known ? username : device.flatMap(accounts::lastUsername).orElse("")).strip().toLowerCase(Locale.ROOT);
            String account = found.length() > 320 || found.chars().anyMatch(Character::isISOControl) ? "" : found;
            FollowUp pending = ownTransaction.execute(status -> store(now, reason, code, ip, account, !known && !account.isEmpty()));
            if (pending != null && pending.resolve()) hosts.wake();
            if (pending != null && pending.alert()) alerts.send();
        } catch (RuntimeException e) {
            log.warn("Échec de connexion non enregistré : {}", e.getClass().getSimpleName());
        }
    }

    private record FollowUp(boolean resolve, boolean alert) {}
    private record Group(long id, LocalDateTime firstAt, String recent) {}

    private FollowUp store(LocalDateTime now, SignInReason reason, String code, String ip, String name, boolean probable) {
        purgeBefore(now);
        var groups = jdbc.query("""
                SELECT id, first_at, recent_seconds FROM sign_in_failure
                WHERE ip = ? AND username = ? AND reason = ? AND first_at > ? AND first_at <= ?
                ORDER BY first_at DESC LIMIT 1 FOR UPDATE
                """, (rs, i) -> new Group(rs.getLong(1), rs.getObject(2, LocalDateTime.class), rs.getString(3)),
                ip, name, reason.name(), now.minusMinutes(10), now);
        if (groups.isEmpty() && jdbc.queryForObject("SELECT COUNT(*) FROM sign_in_failure WHERE first_at > ?", Integer.class,
                now.minusMinutes(1)) >= NEW_ROWS_PER_MINUTE) return null;

        var alert = settings.signInAlertEnabled() ? alerts.forNextAttempt(now, ip, name) : SignInAlert.Decision.NONE;
        if (!groups.isEmpty()) {
            Group group = groups.getFirst();
            String recent = SignInAlert.append(group.recent(), Duration.between(group.firstAt(), now).toSeconds());
            jdbc.update("""
                    UPDATE sign_in_failure SET attempts = attempts + 1, last_at = ?, probable = probable AND ?,
                        recent_seconds = ?, ip_alert_at = COALESCE(?, ip_alert_at),
                        account_alert_at = COALESCE(?, account_alert_at)
                    WHERE id = ?
                    """, now, probable, recent, alert.ipAt(), alert.accountAt(), group.id());
            return new FollowUp(false, alert.send());
        }

        // Plein : la ligne la plus ancienne laisse sa place. Un journal arrêté resterait aveugle jusqu'à ce qu'on le vide.
        jdbc.update("DELETE FROM sign_in_failure WHERE id IN (SELECT id FROM sign_in_failure "
                + "ORDER BY last_at DESC, id DESC OFFSET ? ROWS)", MAX_ROWS - 1);
        InetAddress address = ClientAddress.literal(ip);
        boolean resolve = address != null && !ClientAddress.internal(address);
        jdbc.update("""
                INSERT INTO sign_in_failure (first_at, last_at, reason, code, username, probable, ip, country, host_checked,
                                             ip_alert_at, account_alert_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, now, now, reason.name(), reason == SignInReason.NO_ACCESS ? "" : SignInReason.safeCode(code),
                name, probable, ip, CountryLookup.countryOf(ip), !resolve, alert.ipAt(), alert.accountAt());
        return new FollowUp(resolve, alert.send());
    }

    @Scheduled(cron = "0 45 3 * * *", zone = "Europe/Paris")
    void purge() {
        purgeBefore(LocalDateTime.now(clock));
    }

    private void purgeBefore(LocalDateTime now) {
        jdbc.update("DELETE FROM sign_in_failure WHERE last_at < ?", now.minusMonths(settings.signInRetentionMonths()));
    }

    @PreDestroy
    void stop() {
        writer.shutdown();
    }
}
