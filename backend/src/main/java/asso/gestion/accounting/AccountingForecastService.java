package asso.gestion.accounting;

import asso.gestion.accounting.AccountingService.Book;
import asso.gestion.accounting.AccountingService.ForecastPayload;
import asso.gestion.crypto.PasswordCipher;
import asso.gestion.gym.GymActivityService;
import asso.gestion.gym.GymActivityService.ActivityDto;
import asso.gestion.history.ChangeLogService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;

/**
 * Historique chiffré des taux par activité Gym. Les séances viennent du calendrier de l'activité correspondante ;
 * l'ancienne ligne de tarif est synchronisée pour que les versions précédentes gardent leur estimation de Gym.
 */
@Service
public class AccountingForecastService {

    private static final String ELSEWHERE = "Le tarif par séance du professeur de Gym se règle là où la Gym est tenue : dans la "
            + "comptabilité de la Gym, sinon dans la principale";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private record StoredRate(long id, String encrypted) {}

    private record LegacyRate(long id, String encrypted) {}

    private final AccountingService accounting;
    private final GymActivityService activities;
    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final PasswordCipher cipher;

    public AccountingForecastService(AccountingService accounting, GymActivityService activities, JdbcTemplate jdbc,
                                     ChangeLogService changeLog, PasswordCipher cipher) {
        this.accounting = accounting;
        this.activities = activities;
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.cipher = cipher;
    }

    /** Enregistre ou remplace le taux applicable à partir de la date, sans exposer le montant à l'Historique. */
    public void setRate(Long bookId, ForecastPayload payload) {
        if (payload == null || payload.effectiveFrom() == null) {
            throw new IllegalArgumentException("La date d'effet du tarif est obligatoire");
        }
        Book book = accounting.book(bookId);
        ActivityDto activity = activities.resolve(payload.activityId());
        LocalDate effectiveFrom = payload.effectiveFrom();
        BigDecimal rate = rate(payload.sessionRate());
        if (effectiveFrom.isAfter(AccountingService.today())) {
            throw new IllegalArgumentException("La date d'effet du tarif ne peut pas être dans le futur");
        }
        changeLog.record(book.prefix() + "tarif par séance de « " + activity.name() + " » modifié à partir du "
                + effectiveFrom.format(DAY), () -> {
            requireGymBook(book);
            ActivityDto current = activities.resolve(activity.id());
            requireActive(current);
            List<StoredRate> rows = jdbc.query(
                    "SELECT id, session_rate_enc FROM accounting_gym_salary_rates WHERE activity_id = ? AND effective_from = ?",
                    (rs, i) -> new StoredRate(rs.getLong("id"), rs.getString("session_rate_enc")),
                    current.id(), Date.valueOf(effectiveFrom));
            String stored = cipher.encryptRequired(rate.toPlainString());
            if (rows.isEmpty()) {
                jdbc.update("INSERT INTO accounting_gym_salary_rates "
                                + "(activity_id, effective_from, session_rate_enc, updated_at, updated_by) VALUES (?, ?, ?, ?, ?)",
                        current.id(), Date.valueOf(effectiveFrom), stored, AccountingService.now(), accounting.actor());
            } else {
                StoredRate existing = rows.getFirst();
                if (accounting.money(existing.encrypted()).compareTo(rate) == 0) {
                    return;
                }
                jdbc.update("UPDATE accounting_gym_salary_rates SET session_rate_enc = ?, updated_at = ?, updated_by = ? WHERE id = ?",
                        stored, AccountingService.now(), accounting.actor(), existing.id());
            }
            synchronizeLegacyRate(current);
        });
    }

    /** Supprime un taux daté ; les taux antérieurs continuent de s'appliquer après cette date. */
    public void removeRate(Long bookId, long activityId, LocalDate effectiveFrom) {
        if (effectiveFrom == null) {
            throw new IllegalArgumentException("La date d'effet du tarif est obligatoire");
        }
        Book book = accounting.book(bookId);
        ActivityDto activity = activities.resolve(activityId);
        if (effectiveFrom.isAfter(AccountingService.today())) {
            throw new IllegalArgumentException("La date d'effet du tarif ne peut pas être dans le futur");
        }
        changeLog.record(book.prefix() + "tarif par séance de « " + activity.name() + " » supprimé à partir du "
                + effectiveFrom.format(DAY), () -> {
            requireGymBook(book);
            ActivityDto current = activities.resolve(activity.id());
            requireActive(current);
            jdbc.update("DELETE FROM accounting_gym_salary_rates WHERE activity_id = ? AND effective_from = ?",
                    current.id(), Date.valueOf(effectiveFrom));
            synchronizeLegacyRate(current);
        });
    }

    private void requireGymBook(Book book) {
        if (!accounting.keepsGym(book)) {
            throw new IllegalArgumentException(ELSEWHERE);
        }
    }

    private static void requireActive(ActivityDto activity) {
        if (!activity.active()) {
            throw new IllegalArgumentException("Une activité archivée est en consultation seule");
        }
    }

    private void synchronizeLegacyRate(ActivityDto activity) {
        if (!activity.legacyStorage()) {
            return;
        }
        List<String> rates = jdbc.query(
                "SELECT session_rate_enc FROM accounting_gym_salary_rates WHERE activity_id = ? AND effective_from <= ? "
                        + "ORDER BY effective_from DESC",
                (rs, i) -> rs.getString(1), activity.id(), Date.valueOf(AccountingService.today()));
        String current = rates.isEmpty() ? null : rates.getFirst();
        List<LegacyRate> legacyRows = jdbc.query("SELECT id, session_rate_enc FROM accounting_gym_forecast ORDER BY id",
                (rs, i) -> new LegacyRate(rs.getLong("id"), rs.getString("session_rate_enc")));
        if (legacyRows.isEmpty()) {
            if (current != null) {
                jdbc.update("INSERT INTO accounting_gym_forecast (id, session_rate_enc, updated_at, updated_by) VALUES (1, ?, ?, ?)",
                        current, AccountingService.now(), accounting.actor());
            }
            return;
        }
        LegacyRate legacy = legacyRows.getFirst();
        if (!Objects.equals(legacy.encrypted(), current)) {
            jdbc.update("UPDATE accounting_gym_forecast SET session_rate_enc = ?, updated_at = ?, updated_by = ? WHERE id = ?",
                    current, AccountingService.now(), accounting.actor(), legacy.id());
        }
    }

    private static BigDecimal rate(BigDecimal raw) {
        if (raw == null || raw.signum() <= 0 || raw.stripTrailingZeros().scale() > 2
                || raw.compareTo(AccountingService.MAX_AMOUNT) > 0) {
            throw new IllegalArgumentException("Tarif par séance incorrect : supérieur à zéro, deux décimales au plus, "
                    + AccountingService.MAX_AMOUNT.toPlainString() + " au plus");
        }
        return raw.setScale(2);
    }
}
