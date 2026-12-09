package asso.gestion.accounting;

import asso.gestion.history.ChangeLogService;
import asso.gestion.security.CurrentUserService;
import asso.gestion.service.SeasonService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Administration › Bureau : qui peut <b>modifier</b> la comptabilité. Le bureau la consulte seulement ; les comptes
 * désignés ici (colonne {@code app_users.accounting_editor}) et les administrateurs la modifient
 * ({@link AccountingService#canWrite()}). Administrateurs uniquement (SecurityConfig, {@code /api/accounting-editors}).
 * Désigner un compte qui n'est pas du bureau est sans effet : la comptabilité lui reste fermée.
 * <p>
 * Chaque compte porte la fiche du membre du bureau de la saison demandée qui lui correspond ({@code adherentId},
 * {@link BureauAccountMatcher}) : l'écran règle le droit sur la ligne de cette fiche.
 */
@RestController
@RequestMapping("/api/accounting-editors")
public class AccountingEditorsController {

    public record Account(String username, String displayName, boolean editor, String memberName, Long adherentId) {}

    private record Row(String username, String name, String m365Name, boolean editor, String memberName) {}

    public record EditorPayload(String username, Boolean editor) {}

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final CurrentUserService currentUser;
    private final SeasonService seasons;

    public AccountingEditorsController(JdbcTemplate jdbc, ChangeLogService changeLog, CurrentUserService currentUser,
                                       SeasonService seasons) {
        this.jdbc = jdbc;
        this.seasons = seasons;
        this.changeLog = changeLog;
        this.currentUser = currentUser;
    }

    /** Comptes connus de l'application (hors comptes retirés de la liste), désignés en tête. */
    @GetMapping
    public List<Account> list(@RequestParam(required = false) Long seasonId) {
        List<Row> rows = jdbc.query("SELECT u.username, COALESCE(u.custom_name, u.display_name, u.username) AS name, "
                        + "u.display_name, u.accounting_editor, "
                        + "CASE WHEN l.admin_confirmed = TRUE THEN l.member_name ELSE NULL END AS member_name "
                        + "FROM app_users u LEFT JOIN user_member_links l ON l.username = u.username "
                        + "WHERE u.hidden = FALSE OR u.accounting_editor = TRUE",
                (rs, i) -> new Row(rs.getString("username"), rs.getString("name"), rs.getString("display_name"),
                        rs.getBoolean("accounting_editor"), rs.getString("member_name")));
        List<BureauAccountMatcher.Member> team = jdbc.query("SELECT id, first_name, last_name, email FROM adherents "
                        + "WHERE season_id = ? AND role = 'BUREAU'",
                (rs, i) -> new BureauAccountMatcher.Member(rs.getLong("id"), rs.getString("first_name"),
                        rs.getString("last_name"), rs.getString("email")),
                seasons.resolve(seasonId).getId());
        List<BureauAccountMatcher.AccountNames> names = new ArrayList<>();
        for (Row r : rows) {
            names.add(new BureauAccountMatcher.AccountNames(r.username(), r.memberName(),
                    Arrays.asList(r.name(), r.m365Name())));
        }
        Map<Long, String> matched = BureauAccountMatcher.match(team, names);
        return rows.stream()
                .map(r -> new Account(r.username(), r.name(), r.editor(), r.memberName(), matched.entrySet().stream()
                        .filter(e -> e.getValue().equals(r.username())).map(Map.Entry::getKey).findFirst().orElse(null)))
                .sorted((a, b) -> a.editor() != b.editor() ? (a.editor() ? -1 : 1)
                        : String.CASE_INSENSITIVE_ORDER.compare(a.displayName(), b.displayName()))
                .toList();
    }

    @PutMapping
    public List<Account> set(@RequestParam(required = false) Long seasonId, @RequestBody EditorPayload payload) {
        if (payload == null || payload.username() == null || payload.username().isBlank() || payload.editor() == null) {
            throw new IllegalArgumentException("Indiquez le compte et le droit");
        }
        String key = payload.username().strip().toLowerCase(Locale.ROOT);
        Account account = list(seasonId).stream().filter(a -> a.username().equalsIgnoreCase(key)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Compte inconnu"));
        if (account.editor() != payload.editor()) {
            changeLog.note("Comptabilité : modification " + (payload.editor() ? "ouverte à" : "retirée à") + " « "
                    + account.displayName() + " » (par " + currentUser.current().displayName() + ")");
            jdbc.update("UPDATE app_users SET accounting_editor = ? WHERE username = ?", payload.editor(), account.username());
        }
        return list(seasonId);
    }
}
