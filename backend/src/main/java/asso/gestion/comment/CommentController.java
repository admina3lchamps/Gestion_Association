package asso.gestion.comment;

import asso.gestion.admin.AdminEntryService;
import asso.gestion.comment.CommentService.CommentDto;
import asso.gestion.comment.CommentService.Existing;
import asso.gestion.comment.CommentService.Target;
import asso.gestion.history.ChangeLogService;
import asso.gestion.lock.EditLock.Type;
import asso.gestion.lock.EditLockService;
import asso.gestion.service.PlanningService;
import asso.gestion.service.SeasonService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Commentaires des tâches du planning, des éléments « À faire » et des entrées administratives. Chaque opération renvoie
 * la liste à jour des commentaires de l'élément et est enregistrée dans l'Historique (onglet de l'élément commenté).
 * <p>
 * Ajout : toute personne pouvant modifier l'élément (saison non terminée pour une tâche ; propriétaire, bureau ou
 * administrateurs pour une entrée administrative). Modification et suppression : l'auteur, le bureau et les administrateurs.
 * <p>
 * Ouvert à tous les membres dans SecurityConfig : ces droits sont donc vérifiés ici ({@link #requireCanEditTarget})
 * et dans {@link CommentService#requireCanChange}.
 */
@RestController
@RequestMapping("/api/comments")
public class CommentController {

    public record NewComment(String targetType, Long targetId, String body) {}

    public record CommentText(String body) {}

    private final CommentService comments;
    private final ChangeLogService changeLog;
    private final JdbcTemplate jdbc;
    private final PlanningService planning;
    private final SeasonService seasons;
    private final AdminEntryService adminEntries;
    private final EditLockService locks;

    public CommentController(CommentService comments, ChangeLogService changeLog, JdbcTemplate jdbc, PlanningService planning,
                             SeasonService seasons, AdminEntryService adminEntries, EditLockService locks) {
        this.comments = comments;
        this.changeLog = changeLog;
        this.jdbc = jdbc;
        this.planning = planning;
        this.seasons = seasons;
        this.adminEntries = adminEntries;
        this.locks = locks;
    }

    @PostMapping
    public List<CommentDto> add(@RequestBody NewComment payload) {
        if (payload.targetType() == null || payload.targetId() == null) {
            throw new IllegalArgumentException("Élément à commenter manquant");
        }
        Target target = Target.parse(payload.targetType());
        long id = payload.targetId();
        requireCanEditTarget(target, id);
        if (CommentService.normalize(payload.body()) == null) {
            throw new IllegalArgumentException("Le commentaire est vide");
        }
        changeLog.record(label(target, id, "commentaire ajouté"), () -> comments.add(target, id, payload.body()));
        return comments.of(target, id);
    }

    @PutMapping("/{id}")
    public List<CommentDto> update(@PathVariable long id, @RequestBody CommentText payload) {
        Existing existing = comments.find(id);
        requireCanEditTarget(existing.target(), existing.targetId());
        comments.requireCanChange(existing);
        changeLog.record(label(existing.target(), existing.targetId(), "commentaire modifié"),
                () -> comments.update(id, payload.body()));
        return comments.of(existing.target(), existing.targetId());
    }

    @DeleteMapping("/{id}")
    public List<CommentDto> delete(@PathVariable long id) {
        Existing existing = comments.find(id);
        requireCanEditTarget(existing.target(), existing.targetId());
        comments.requireCanChange(existing);
        changeLog.record(label(existing.target(), existing.targetId(), "commentaire supprimé"), () -> comments.delete(id));
        return comments.of(existing.target(), existing.targetId());
    }

    /** Mêmes droits que pour modifier l'élément commenté (et pas pendant qu'une autre personne le modifie). */
    private void requireCanEditTarget(Target target, long id) {
        switch (target) {
            case TASK -> {
                List<Long> season = jdbc.queryForList("SELECT e.season_id FROM planning_tasks t "
                        + "JOIN association_events e ON e.id = t.event_id WHERE t.id = ?", Long.class, id);
                if (season.isEmpty()) {
                    throw new IllegalArgumentException("Tâche introuvable : " + id);
                }
                seasons.requireEditable(season.get(0));
                locks.checkNotLockedByOther(Type.TASK, id);
            }
            case TODO -> {
                if (jdbc.queryForObject("SELECT COUNT(*) FROM todo_items WHERE id = ?", Integer.class, id) == 0) {
                    throw new IllegalArgumentException("Élément « À faire » introuvable : " + id);
                }
                locks.checkNotLockedByOther(Type.TODO, id);
            }
            case ADMIN -> {
                if (jdbc.queryForObject("SELECT COUNT(*) FROM admin_accounts WHERE id = ?", Integer.class, id) == 0) {
                    throw new IllegalArgumentException("Entrée administrative introuvable : " + id);
                }
                if (!adminEntries.canEdit(id)) {
                    throw new AccessDeniedException("Seuls le propriétaire de l'entrée, le bureau et les administrateurs peuvent la commenter");
                }
                locks.checkNotLockedByOther(Type.ADMIN, id);
            }
        }
    }

    /** Libellé d'historique rattaché à l'onglet de l'élément commenté. */
    private String label(Target target, long id, String action) {
        return switch (target) {
            case TASK -> "Modification de la tâche " + planning.taskLabel(id) + " : " + action;
            case TODO -> "À faire : " + action + " sur « " + jdbc.queryForList(
                    "SELECT title FROM todo_items WHERE id = ?", String.class, id).stream().findFirst().orElse("#" + id) + " »";
            case ADMIN -> "Modification de l'entrée administrative « " + adminEntries.name(id) + " » : " + action;
        };
    }
}
