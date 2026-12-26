package asso.gestion.signin;

import asso.gestion.config.Organization;
import asso.gestion.history.ChangeLogService;
import asso.gestion.security.CurrentUserService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

import static asso.gestion.signin.SignInFailureLog.MAX_ROWS;

/** Administration du journal. Les lignes effacées ne passent ni par la sauvegarde ni par l'Historique. */
@Service
public class SignInFailureService {

    public record Row(long id, LocalDateTime firstAt, LocalDateTime lastAt, int attempts, SignInReason reason,
                      String reasonLabel, String code, String username, boolean probable, String ip, String country,
                      String host, boolean hostChecked) {}

    private final JdbcTemplate jdbc;
    private final CurrentUserService user;
    private final ChangeLogService history;
    private final Organization organization;

    public SignInFailureService(JdbcTemplate jdbc, CurrentUserService user, ChangeLogService history,
                                Organization organization) {
        this.jdbc = jdbc;
        this.user = user;
        this.history = history;
        this.organization = organization;
    }

    private void requireAccess() {
        if (user.viewAs() != null || !user.current().admin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    public List<Row> journal() {
        requireAccess();
        return rows();
    }

    private List<Row> rows() {
        return jdbc.query("""
                SELECT id, first_at, last_at, attempts, reason, code, username, probable, ip, country, host, host_checked
                FROM sign_in_failure ORDER BY last_at DESC, id DESC LIMIT ?
                """, (rs, i) -> {
            SignInReason reason = SignInReason.stored(rs.getString("reason"));
            return new Row(rs.getLong("id"), rs.getObject("first_at", LocalDateTime.class),
                    rs.getObject("last_at", LocalDateTime.class), rs.getInt("attempts"), reason, reason.label,
                    rs.getString("code"), rs.getString("username"), rs.getBoolean("probable"), rs.getString("ip"),
                    rs.getString("country"), rs.getString("host"), rs.getBoolean("host_checked"));
        }, MAX_ROWS);
    }

    public byte[] export(List<Long> ids) {
        requireAccess();
        checkSelection(ids);
        var byId = rows().stream().collect(Collectors.toMap(Row::id, Function.identity()));
        if (!byId.keySet().containsAll(ids)) throw changed();
        return SignInFailureWorkbook.write(ids.stream().map(byId::get).toList(), organization.name());
    }

    /** Lignes citées seulement, même pour tout effacer : une tentative que l'écran n'a pas montrée reste au journal. */
    @Transactional
    public long delete(List<Long> ids) {
        requireAccess();
        checkSelection(ids);
        String chosen = " FROM sign_in_failure WHERE id IN (" + String.join(",", Collections.nCopies(ids.size(), "?")) + ")";
        // Verrouillées avant d'être comptées : la mention dit exactement ce qui est effacé
        var attempts = jdbc.queryForList("SELECT attempts" + chosen + " FOR UPDATE", Long.class, ids.toArray());
        if (attempts.size() != ids.size()) throw changed();
        jdbc.update("DELETE" + chosen, ids.toArray());
        long count = attempts.stream().mapToLong(Long::longValue).sum();
        history.note(count == 1 ? "1 tentative de connexion effacée" : count + " tentatives de connexion effacées");
        return count;
    }

    private static void checkSelection(List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > MAX_ROWS || ids.stream().anyMatch(id -> id == null || id < 1)
                || new HashSet<>(ids).size() != ids.size()) {
            throw new IllegalArgumentException("Sélectionnez des lignes du journal, une seule fois chacune");
        }
    }

    private static IllegalArgumentException changed() {
        return new IllegalArgumentException("Le journal a changé. Actualisez-le avant de refaire votre sélection");
    }
}
