package asso.gestion.accounting;

import asso.gestion.accounting.AccountingService.Book;
import asso.gestion.accounting.AccountingService.ForecastPayload;
import asso.gestion.crypto.PasswordCipher;
import asso.gestion.history.ChangeLogService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;

/**
 * Prévision des salaires du professeur de Gym : son <b>tarif par séance</b>, saisi une fois par le trésorier
 * ({@code accounting_gym_forecast} : une ligne au plus, créée à la première saisie). Les séances, elles, ne sont pas
 * saisies ici : ce sont celles du calendrier de l'onglet Gym ({@code gym_sessions}, non annulées), comptées mois par
 * mois à la lecture ({@link AccountingService#overview}, champ {@code gymForecast}). Rien n'est écrit dans les
 * comptes : la prévision est une estimation, qui n'entre dans aucune somme.
 * <p>
 * Le tarif est celui de la Gym, où qu'elle soit tenue : il se règle là où elle l'est — sa comptabilité, sinon la
 * principale ({@link AccountingService#keepsGym}) —, et la suit si elle change de place. Chiffré en base comme tout
 * montant de la comptabilité ; l'Historique ne le montre pas.
 */
@Service
public class AccountingForecastService {

    private static final String ELSEWHERE = "Le tarif par séance du professeur de Gym se règle là où la Gym est tenue : dans la "
            + "comptabilité de la Gym, sinon dans la principale";

    /** Identifiant de la ligne unique de la table (une ligne déjà en place sous un autre identifiant est gardée telle quelle) */
    private static final long SINGLE_ROW = 1;

    private record Row(long id, BigDecimal rate) {}

    private final AccountingService accounting;
    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final PasswordCipher cipher;

    public AccountingForecastService(AccountingService accounting, JdbcTemplate jdbc, ChangeLogService changeLog, PasswordCipher cipher) {
        this.accounting = accounting;
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.cipher = cipher;
    }

    /** Tarif par séance ; absent ou nul : aucun (la prévision ne montre alors que les séances). */
    public void setRate(Long bookId, ForecastPayload payload) {
        Book book = accounting.book(bookId);
        BigDecimal rate = rate(payload == null ? null : payload.sessionRate());
        changeLog.record(book.prefix() + "tarif par séance du professeur de Gym modifié", () -> {
            if (!accounting.keepsGym(book)) {
                throw new IllegalArgumentException(ELSEWHERE);
            }
            List<Row> rows = jdbc.query("SELECT id, session_rate_enc FROM accounting_gym_forecast ORDER BY id",
                    (rs, i) -> new Row(rs.getLong("id"), rs.getString("session_rate_enc") == null ? null : accounting.money(rs.getString("session_rate_enc"))));
            BigDecimal current = rows.isEmpty() ? null : rows.get(0).rate();
            // Rechiffré seulement s'il change : un chiffrement donne chaque fois une autre valeur, que l'Historique
            // prendrait pour une modification
            if (current == null ? rate == null : rate != null && current.compareTo(rate) == 0) {
                return;
            }
            String stored = rate == null ? null : cipher.encryptRequired(rate.toPlainString());
            if (rows.isEmpty()) {
                // Toujours la même ligne : l'Historique compare les lignes par leur identifiant. Tarif saisi, saisie
                // défaite par un administrateur (ligne supprimée), tarif saisi de nouveau : sous un autre identifiant,
                // défaire cette annulation remettait la première ligne sans voir de conflit — deux lignes, et la plus
                // ancienne l'emportait sans rien dire. Sous le même, le conflit est vu et dit.
                jdbc.update("INSERT INTO accounting_gym_forecast (id, session_rate_enc, updated_at, updated_by) VALUES (?, ?, ?, ?)",
                        SINGLE_ROW, stored, AccountingService.now(), accounting.actor());
            } else {
                jdbc.update("UPDATE accounting_gym_forecast SET session_rate_enc = ?, updated_at = ?, updated_by = ? WHERE id = ?",
                        stored, AccountingService.now(), accounting.actor(), rows.get(0).id());
            }
        });
    }

    /** Tarif reçu : deux décimales au plus, jamais négatif ; absent ou nul : aucun tarif. */
    private static BigDecimal rate(BigDecimal raw) {
        if (raw == null || raw.signum() == 0) {
            return null;
        }
        if (raw.signum() < 0 || raw.stripTrailingZeros().scale() > 2 || raw.compareTo(AccountingService.MAX_AMOUNT) > 0) {
            throw new IllegalArgumentException("Tarif par séance incorrect : deux décimales au plus, "
                    + AccountingService.MAX_AMOUNT.toPlainString() + " au plus");
        }
        return raw.setScale(2);
    }
}
