package asso.gestion.accounting;

import asso.gestion.history.ChangeLogService;
import asso.gestion.security.CurrentUserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Locale;

/**
 * Administration › Bureau : qui peut <b>modifier</b> la comptabilité. Le bureau la consulte seulement ; les comptes
 * désignés ici (colonne {@code app_users.accounting_editor}) et les administrateurs la modifient
 * ({@link AccountingService#canWrite()}). Administrateurs uniquement (SecurityConfig, {@code /api/accounting-editors}).
 * Désigner un compte qui n'est pas du bureau est sans effet : la comptabilité lui reste fermée.
 */
@RestController
@RequestMapping("/api/accounting-editors")
public class AccountingEditorsController {

    public record Account(String username, String displayName, boolean editor) {}

    public record EditorPayload(String username, Boolean editor) {}

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final CurrentUserService currentUser;

    public AccountingEditorsController(JdbcTemplate jdbc, ChangeLogService changeLog, CurrentUserService currentUser) {
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.currentUser = currentUser;
    }

    /** Comptes connus de l'application (hors comptes retirés de la liste), désignés en tête. */
    @GetMapping
    public List<Account> list() {
        return jdbc.query("SELECT username, COALESCE(custom_name, display_name, username) AS name, accounting_editor "
                        + "FROM app_users WHERE hidden = FALSE OR accounting_editor = TRUE",
                (rs, i) -> new Account(rs.getString("username"), rs.getString("name"), rs.getBoolean("accounting_editor"))).stream()
                .sorted((a, b) -> a.editor() != b.editor() ? (a.editor() ? -1 : 1)
                        : String.CASE_INSENSITIVE_ORDER.compare(a.displayName(), b.displayName()))
                .toList();
    }

    @PutMapping
    public List<Account> set(@RequestBody EditorPayload payload) {
        if (payload == null || payload.username() == null || payload.username().isBlank() || payload.editor() == null) {
            throw new IllegalArgumentException("Indiquez le compte et le droit");
        }
        String key = payload.username().strip().toLowerCase(Locale.ROOT);
        Account account = list().stream().filter(a -> a.username().equalsIgnoreCase(key)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Compte inconnu"));
        if (account.editor() != payload.editor()) {
            changeLog.note("Comptabilité : modification " + (payload.editor() ? "ouverte à" : "retirée à") + " « "
                    + account.displayName() + " » (par " + currentUser.current().displayName() + ")");
            jdbc.update("UPDATE app_users SET accounting_editor = ? WHERE username = ?", payload.editor(), account.username());
        }
        return list();
    }
}
