package asso.gestion.accounting;

import asso.gestion.history.ChangeLogService;
import asso.gestion.mytasks.MyTasksService;
import asso.gestion.security.CurrentUserService;
import asso.gestion.service.SeasonService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Administration › Comptes et bureau : qui peut <b>modifier</b> la comptabilité. Le bureau la consulte seulement ; les comptes
 * désignés ici (colonne {@code app_users.accounting_editor}) et les administrateurs la modifient
 * ({@link AccountingService#canWrite()}). Administrateurs uniquement (SecurityConfig, {@code /api/accounting-editors}).
 * Désigner un compte qui n'est pas du bureau est sans effet : la comptabilité lui reste fermée.
 * <p>
 * Le droit se règle sur le <b>compte relié</b> au membre du bureau de la saison demandée : lien fixé par un
 * administrateur vers la personne du membre ({@code user_member_links.person_id}, {@link MyTasksService#linkedMembers(long)}),
 * jamais deviné — ni par le nom, ni par l'adresse. Seul un tel compte reçoit le droit ; un droit déjà accordé à un
 * autre compte reste visible (en tête de liste) et se retire toujours. Un membre du bureau sans compte relié n'est
 * porté par aucun compte ici : la liste des membres le signale ({@code MemberLine.linkedAccounts} vide).
 */
@RestController
@RequestMapping("/api/accounting-editors")
public class AccountingEditorsController {

    /**
     * @param memberName nom du membre de la saison demandée relié au compte ({@code null} : relié à personne dans
     *                   cette saison)
     * @param memberId   ce membre, s'il fait partie du bureau de la saison demandée : le droit se règle sur sa ligne ;
     *                   {@code null} sinon — le droit ne peut pas être ouvert à ce compte, seulement retiré
     */
    public record Account(String username, String displayName, boolean editor, String memberName, Long memberId) {}

    private record Row(String username, String name, boolean editor) {}

    public record EditorPayload(String username, Boolean editor) {}

    private static final String CATEGORY_MEMBER = "MEMBRE";

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final CurrentUserService currentUser;
    private final SeasonService seasons;
    private final MyTasksService myTasks;

    public AccountingEditorsController(JdbcTemplate jdbc, ChangeLogService changeLog, CurrentUserService currentUser,
                                       SeasonService seasons, MyTasksService myTasks) {
        this.jdbc = jdbc;
        this.seasons = seasons;
        this.changeLog = changeLog;
        this.currentUser = currentUser;
        this.myTasks = myTasks;
    }

    /** Comptes connus de l'application (hors comptes retirés de la liste, sauf s'ils ont le droit), désignés en tête. */
    @GetMapping
    public List<Account> list(@RequestParam(required = false) Long seasonId) {
        long season = seasons.resolve(seasonId).getId();
        List<Row> rows = jdbc.query("SELECT username, COALESCE(custom_name, display_name, username) AS name, accounting_editor "
                        + "FROM app_users WHERE hidden = FALSE OR accounting_editor = TRUE",
                (rs, i) -> new Row(rs.getString("username"), rs.getString("name"), rs.getBoolean("accounting_editor")));
        Map<String, MyTasksService.LinkedMember> linked = myTasks.linkedMembers(season);
        Set<Long> bureau = new HashSet<>(jdbc.queryForList(
                "SELECT id FROM members WHERE season_id = ? AND category = ? AND bureau = TRUE", Long.class, season, CATEGORY_MEMBER));
        return rows.stream()
                .map(r -> {
                    MyTasksService.LinkedMember member = linked.get(r.username().toLowerCase(Locale.ROOT));
                    return new Account(r.username(), r.name(), r.editor(), member == null ? null : member.name(),
                            member != null && bureau.contains(member.memberId()) ? member.memberId() : null);
                })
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
        if (payload.editor() && !account.editor() && account.memberId() == null) {
            throw new IllegalArgumentException("« " + account.displayName() + " » n'est relié à aucun membre du bureau de cette saison : "
                    + "reliez son compte au membre (Administration › Comptes et bureau) avant de lui ouvrir la comptabilité");
        }
        if (account.editor() != payload.editor()) {
            changeLog.note("Comptabilité : modification " + (payload.editor() ? "ouverte à" : "retirée à") + " « "
                    + account.displayName() + " » (par " + currentUser.current().displayName() + ")");
            jdbc.update("UPDATE app_users SET accounting_editor = ? WHERE username = ?", payload.editor(), account.username());
        }
        return list(seasonId);
    }
}
