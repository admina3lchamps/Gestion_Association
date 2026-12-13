package asso.gestion.comment;

import asso.gestion.security.AvatarController;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/**
 * Commentaires multiples des tâches du planning, des éléments « À faire » et des entrées administratives :
 * auteur et date de création, dernière modification. Chacun modifie ou supprime ses commentaires ; le bureau et les
 * administrateurs peuvent modifier ou supprimer tous les commentaires.
 * <p>
 * Table {@code comments} : une seule des colonnes task_id, todo_id ou admin_id est renseignée ({@link Target}).
 * Ce service n'enregistre pas l'historique lui-même : les appelants ({@link CommentController}, AdminEntryService…)
 * l'appellent à l'intérieur de {@code ChangeLogService.record}.
 */
@Service
public class CommentService {

    /** Longueur maximale d'un commentaire (en caractères). */
    public static final int MAX_LENGTH = 4000;

    /** Élément commenté et colonne correspondante de la table {@code comments}. */
    public enum Target {
        TASK("task_id"), TODO("todo_id"), ADMIN("admin_id");

        final String column;

        Target(String column) {
            this.column = column;
        }

        public static Target parse(String value) {
            try {
                return valueOf(value.trim().toUpperCase(Locale.ROOT));
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("Type d'élément inconnu : " + value);
            }
        }
    }

    /**
     * @param createdBy nom de l'auteur (null : commentaire repris d'une ancienne version, auteur inconnu)
     * @param editable  l'utilisateur courant peut modifier ou supprimer ce commentaire (auteur, bureau, administrateurs)
     * @param createdByKey clé de l'image de profil de l'auteur ({@link AvatarController#keyOf} ; null : auteur inconnu)
     */
    public record CommentDto(Long id, String body, String createdBy, LocalDateTime createdAt, String updatedBy,
                             LocalDateTime updatedAt, boolean editable, String createdByKey) {}

    /** Commentaire existant : élément commenté et auteur. */
    record Existing(long id, Target target, long targetId, String authorUsername) {}

    private final JdbcTemplate jdbc;
    private final CurrentUserService currentUser;

    public CommentService(JdbcTemplate jdbc, CurrentUserService currentUser) {
        this.jdbc = jdbc;
        this.currentUser = currentUser;
    }

    /** Tous les commentaires d'un type d'élément, par élément, du plus récent au plus ancien. */
    public Map<Long, List<CommentDto>> all(Target target) {
        CurrentUser user = currentUser.current();
        Map<Long, List<CommentDto>> result = new HashMap<>();
        jdbc.query("SELECT * FROM comments WHERE " + target.column + " IS NOT NULL ORDER BY created_at DESC, id DESC", rs -> {
            result.computeIfAbsent(rs.getLong(target.column), k -> new ArrayList<>()).add(toDto(rs, user));
        });
        return result;
    }

    /** Commentaires d'un élément, du plus récent au plus ancien. */
    public List<CommentDto> of(Target target, long targetId) {
        CurrentUser user = currentUser.current();
        return jdbc.query("SELECT * FROM comments WHERE " + target.column + " = ? ORDER BY created_at DESC, id DESC",
                (rs, i) -> toDto(rs, user), targetId);
    }

    /** Ajoute un commentaire (texte vide : rien n'est ajouté). */
    public void add(Target target, long targetId, String body) {
        String text = normalize(body);
        if (text == null) {
            return;
        }
        CurrentUser user = currentUser.current();
        jdbc.update("INSERT INTO comments (" + target.column + ", body, created_by, created_by_username, created_at) "
                + "VALUES (?, ?, ?, ?, ?)", targetId, text, user.displayName(), user.username(), now());
    }

    /** Remplace le texte (droits vérifiés au préalable par {@link #requireCanChange}). */
    public void update(long id, String body) {
        String text = normalize(body);
        if (text == null) {
            throw new IllegalArgumentException("Le commentaire est vide (pour le retirer, utilisez « Supprimer »)");
        }
        CurrentUser user = currentUser.current();
        jdbc.update("UPDATE comments SET body = ?, updated_by = ?, updated_by_username = ?, updated_at = ? WHERE id = ?",
                text, user.displayName(), user.username(), now(), id);
    }

    public void delete(long id) {
        jdbc.update("DELETE FROM comments WHERE id = ?", id);
    }

    /** Commentaire existant ; IllegalArgumentException (→ 400) s'il n'existe pas. */
    Existing find(long id) {
        return jdbc.query("SELECT id, task_id, todo_id, admin_id, created_by_username FROM comments WHERE id = ?", rs -> {
            if (!rs.next()) {
                throw new IllegalArgumentException("Commentaire introuvable : " + id);
            }
            for (Target t : Target.values()) {
                long targetId = rs.getLong(t.column);
                if (!rs.wasNull()) {
                    return new Existing(id, t, targetId, rs.getString("created_by_username"));
                }
            }
            throw new IllegalStateException("Commentaire sans élément : " + id);
        }, id);
    }

    /** Auteur du commentaire, bureau ou administrateurs. */
    void requireCanChange(Existing comment) {
        if (!canChange(comment.authorUsername(), currentUser.current())) {
            throw new AccessDeniedException("Seuls l'auteur du commentaire, le bureau et les administrateurs peuvent le modifier");
        }
    }

    private static boolean canChange(String authorUsername, CurrentUser user) {
        return user.bureau() || (authorUsername != null && authorUsername.equalsIgnoreCase(user.username()));
    }

    /** Texte sans espaces de début et de fin ; null si vide ; IllegalArgumentException s'il est trop long. */
    public static String normalize(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        String text = body.strip();
        if (text.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("Un commentaire est limité à " + MAX_LENGTH + " caractères");
        }
        return text;
    }

    private static CommentDto toDto(ResultSet rs, CurrentUser user) throws SQLException {
        Timestamp updated = rs.getTimestamp("updated_at");
        return new CommentDto(rs.getLong("id"), rs.getString("body"), rs.getString("created_by"),
                rs.getTimestamp("created_at").toLocalDateTime(), rs.getString("updated_by"),
                updated == null ? null : updated.toLocalDateTime(), canChange(rs.getString("created_by_username"), user),
                AvatarController.keyOf(rs.getString("created_by_username")));
    }

    private static Timestamp now() {
        return Timestamp.valueOf(LocalDateTime.now(ZoneId.of("Europe/Paris")).withNano(0));
    }
}
