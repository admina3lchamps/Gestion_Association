package asso.gestion.accounting;

import asso.gestion.history.ChangeLogService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;

/**
 * Modes de paiement ajoutés par le trésorier (chèque vacances, coupon sport…), à côté des six modes d'origine, qui ne
 * se renomment ni ne se suppriment (deux d'entre eux ont un rôle : chèque → remise à la banque, espèces → caisse).
 * La liste est <b>commune à toutes les comptabilités</b>. Une écriture porte le code « M » suivi de l'identifiant du
 * mode dans sa colonne {@code payment_mode} ; un mode ajouté n'a pas de rôle particulier.
 * La lecture est dans {@link AccountingService#overview} ; ici, les écritures.
 */
@Service
public class AccountingModeService {

    static final int MAX_MODES = 30;
    static final int MAX_MODE_NAME = 40;
    private static final String TAKEN = "Un mode de paiement porte déjà ce nom";

    private record Mode(long id, String name) {}

    private final AccountingService accounting;
    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;

    public AccountingModeService(AccountingService accounting, JdbcTemplate jdbc, ChangeLogService changeLog) {
        this.accounting = accounting;
        this.jdbc = jdbc;
        this.changeLog = changeLog;
    }

    public void create(String rawName) {
        String name = modeName(rawName);
        changeLog.record("Comptabilité : ajout du mode de paiement « " + name + " »", () -> {
            List<Mode> modes = added();
            if (modes.size() >= MAX_MODES) {
                throw new IllegalArgumentException("Trop de modes de paiement (" + MAX_MODES + " ajoutés au plus)");
            }
            AccountingService.requireFree(names(modes), name, null, TAKEN);
            jdbc.update("INSERT INTO accounting_payment_modes (name, created_at, created_by) VALUES (?, ?, ?)", name, AccountingService.now(),
                    accounting.actor());
        });
    }

    /** Les écritures gardent leur code : elles suivent le nouveau nom. */
    public void rename(long id, String rawName) {
        Mode existing = added(id);
        String name = modeName(rawName);
        changeLog.record("Comptabilité : mode de paiement « " + existing.name() + " » renommé en « " + name + " »", () -> {
            Mode current = added(id);
            AccountingService.requireFree(names(added()), name, current.name(), TAKEN);
            jdbc.update("UPDATE accounting_payment_modes SET name = ? WHERE id = ?", name, id);
        });
    }

    /** Seulement un mode qu'aucune écriture ne porte, quels que soient sa comptabilité et son exercice. */
    public void delete(long id) {
        Mode existing = added(id);
        changeLog.record("Comptabilité : suppression du mode de paiement « " + existing.name() + " »", () -> {
            Integer used = jdbc.queryForObject("SELECT COUNT(*) FROM accounting_entries WHERE payment_mode = ?", Integer.class, "M" + id);
            if (used != null && used > 0) {
                throw new IllegalArgumentException(used == 1 ? "Ce mode de paiement est porté par 1 écriture : changez-la d'abord"
                        : "Ce mode de paiement est porté par " + used + " écritures : changez-les d'abord");
            }
            jdbc.update("DELETE FROM accounting_payment_modes WHERE id = ?", id);
        });
    }

    private List<Mode> added() {
        return jdbc.query("SELECT id, name FROM accounting_payment_modes ORDER BY id", (rs, i) -> new Mode(rs.getLong("id"), rs.getString("name")));
    }

    private Mode added(long id) {
        return added().stream().filter(m -> m.id() == id).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Mode de paiement introuvable"));
    }

    /** Noms déjà pris : ceux des modes d'origine et ceux des modes ajoutés. */
    private static List<String> names(List<Mode> modes) {
        List<String> names = new ArrayList<>(AccountingService.PAYMENT_MODE_NAMES);
        modes.forEach(m -> names.add(m.name()));
        return names;
    }

    private static String modeName(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Le nom du mode de paiement est obligatoire");
        }
        String name = raw.strip();
        if (name.length() > MAX_MODE_NAME) {
            throw new IllegalArgumentException("Nom trop long (" + MAX_MODE_NAME + " caractères au plus)");
        }
        return name;
    }
}
