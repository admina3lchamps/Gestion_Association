package asso.gestion.todo;

import asso.gestion.comment.CommentService;
import asso.gestion.comment.CommentService.CommentDto;
import asso.gestion.comment.CommentService.Target;
import asso.gestion.history.ChangeLogService;
import asso.gestion.member.InactiveMembers;
import asso.gestion.member.ResponsiblePersons;
import asso.gestion.member.ResponsiblePersons.Responsible;
import asso.gestion.lock.EditLock.Type;
import asso.gestion.lock.EditLockService;
import asso.gestion.model.TaskStatus;
import asso.gestion.security.AvatarController;
import asso.gestion.security.CurrentUserService;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.web.bind.annotation.*;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Onglet « À faire » : décisions à prendre et choses à faire (ex. « Achat d'un pétrin »), communes à toutes les saisons,
 * avec ou sans lien avec un événement. Ajout et modification par tous les membres ; suppression par le bureau et les
 * administrateurs (règles d'accès HTTP). Enregistré dans l'Historique. L'auteur est gardé par son compte
 * ({@code created_by_username}) en plus de son nom affiché : la pastille retrouve son image par la clé du compte
 * ({@code createdByKey}), jamais par le nom.
 * <p>
 * Pas de service ni d'entité JPA : accès direct à la table {@code todo_items} par JdbcTemplate. Les commentaires sont
 * gérés par {@link CommentService} (cible TODO). Responsable choisi dans la liste : identité d'un membre de la saison
 * d'aujourd'hui, dont le nom est enregistré ({@link ResponsiblePersons}) ; un nom seul n'est jamais rapproché d'un membre.
 */
@RestController
@RequestMapping("/api/todos")
public class TodoController {

    /**
     * @param responsiblePersonId personne du responsable choisi dans la liste (pastille) ; null : nom seul ou aucun
     * @param status statut du planning, sauf « Annulé » ; {@code done} reste vrai pour « Fait » et lui seul
     * @param createdByKey clé de l'image de profil de l'auteur ({@link AvatarController#keyOf} ; null : compte inconnu)
     */
    public record TodoItem(Long id, String title, LocalDate todoDate, LocalDate dueDate, Long eventId, String eventName,
                           String eventColor, String responsible, Long responsiblePersonId, boolean done, String status,
                           List<CommentDto> comments, String createdBy, String createdByKey, LocalDateTime updatedAt) {}

    /**
     * {@code responsiblePersonId} : personne du membre choisi dans la liste (le nom enregistré est alors le sien) ;
     * {@code comment} : création uniquement, premier commentaire (les suivants via /api/comments).
     */
    public record TodoPayload(String title, LocalDate todoDate, LocalDate dueDate, Long eventId, String responsible,
                              Long responsiblePersonId, Boolean done, String status, String comment) {}

    private static final String SELECT = "SELECT t.id, t.title, t.todo_date, t.due_date, t.event_id, e.name AS event_name, "
            + "e.task_color AS event_color, t.responsible, t.responsible_person_id, t.done, t.created_by, t.created_by_username, "
            + "t.in_progress, t.updated_at "
            + "FROM todo_items t LEFT JOIN association_events e ON e.id = t.event_id";

    /** Longueurs maximales (colonnes title et responsible de todo_items). */
    private static final int MAX_TITLE_LENGTH = 500;
    private static final int MAX_RESPONSIBLE_LENGTH = 255;

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final CurrentUserService currentUser;
    private final CommentService comments;
    private final EditLockService locks;
    private final InactiveMembers inactiveMembers;
    private final ResponsiblePersons responsibles;

    public TodoController(JdbcTemplate jdbc, ChangeLogService changeLog, CurrentUserService currentUser, CommentService comments,
                          EditLockService locks, InactiveMembers inactiveMembers, ResponsiblePersons responsibles) {
        this.inactiveMembers = inactiveMembers;
        this.responsibles = responsibles;
        this.locks = locks;
        this.comments = comments;
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.currentUser = currentUser;
    }

    /** À faire d'abord, dans l'ordre choisi par glisser-déposer, sinon par échéance (« à faire pour ») puis date ; les éléments faits à la fin. */
    @GetMapping
    public List<TodoItem> list() {
        return query(" ORDER BY t.done, CASE WHEN t.display_order IS NULL THEN 1 ELSE 0 END, t.display_order, "
                + "CASE WHEN t.due_date IS NULL THEN 1 ELSE 0 END, t.due_date, t.todo_date, t.id");
    }

    /** Nouvel ordre de la liste (glisser-déposer) : identifiants dans l'ordre voulu. */
    public record OrderPayload(List<Long> ids) {}

    /**
     * Ordre choisi par glisser-déposer, par tout membre : les éléments cités prennent l'ordre de la liste (les
     * éléments faits restent à la fin ; un élément ajouté ensuite se place après ceux déjà ordonnés).
     */
    @PutMapping("/order")
    public List<TodoItem> reorder(@RequestBody OrderPayload payload) {
        List<Long> ids = payload == null || payload.ids() == null ? List.of() : payload.ids();
        if (ids.isEmpty() || ids.size() > 5000 || ids.contains(null) || new java.util.HashSet<>(ids).size() != ids.size()) {
            throw new IllegalArgumentException("Ordre de la liste incorrect");
        }
        changeLog.record("À faire : nouvel ordre de la liste", () -> {
            for (int i = 0; i < ids.size(); i++) {
                jdbc.update("UPDATE todo_items SET display_order = ? WHERE id = ?", i + 1, ids.get(i));
            }
        });
        return list();
    }

    /** Ajout par tout membre (date du jour par défaut, premier commentaire facultatif). */
    @PostMapping
    public TodoItem create(@RequestBody TodoPayload payload) {
        TodoPayload p = validate(payload);
        String status = statusOf(p, null);
        CurrentUserService.CurrentUser author = currentUser.current();
        Long id = changeLog.record("À faire : ajout de « " + p.title() + " »", () -> {
            Responsible chosen = responsible(p, null);
            inactiveMembers.requireDesignableToday(chosen.name(), null);
            GeneratedKeyHolder keys = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement("INSERT INTO todo_items (title, todo_date, due_date, event_id, "
                        + "responsible, responsible_person_id, done, in_progress, created_by, created_by_username, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        new String[]{"id"});
                ps.setString(1, p.title());
                ps.setObject(2, sqlDate(p.todoDate() == null ? today() : p.todoDate()), Types.DATE);
                ps.setObject(3, sqlDate(p.dueDate()), Types.DATE);
                ps.setObject(4, p.eventId(), Types.BIGINT);
                ps.setString(5, chosen.name());
                ps.setObject(6, chosen.personId(), Types.BIGINT);
                ps.setBoolean(7, TaskStatus.DONE.equals(status));
                ps.setBoolean(8, TaskStatus.IN_PROGRESS.equals(status));
                ps.setString(9, author.displayName());
                ps.setString(10, author.username());
                ps.setTimestamp(11, now());
                return ps;
            }, keys);
            long newId = keys.getKeyList().get(0).entrySet().stream()
                    .filter(e -> e.getKey().equalsIgnoreCase("id"))
                    .map(e -> ((Number) e.getValue()).longValue())
                    .findFirst().orElseThrow();
            comments.add(Target.TODO, newId, p.comment());
            return newId;
        });
        return get(id);
    }

    /** Modification par tout membre. Le libellé de l'Historique précise le statut quand lui seul change. */
    @PutMapping("/{id}")
    public TodoItem update(@PathVariable Long id, @RequestBody TodoPayload payload) {
        TodoPayload p = validate(payload);
        TodoItem before = get(id);
        locks.checkNotLockedByOther(Type.TODO, id);
        String status = statusOf(p, before);
        String label = !before.status().equals(status) && sameExceptStatus(before, p)
                ? "À faire : « " + before.title() + " » " + switch (status) {
                    case TaskStatus.DONE -> "fait";
                    case TaskStatus.IN_PROGRESS -> "en cours";
                    default -> before.done() ? "à refaire" : "à faire";
                }
                : "À faire : modification de « " + before.title() + " »";
        changeLog.record(label, () -> {
            // La personne choisie est un membre de la saison ; un membre désactivé ne se désigne plus, l'élément qu'il porte
            // déjà s'enregistre encore
            Responsible chosen = responsible(p, new Responsible(before.responsible(), before.responsiblePersonId()));
            inactiveMembers.requireDesignableToday(chosen.name(), before.responsible());
            jdbc.update("UPDATE todo_items SET title = ?, todo_date = ?, due_date = ?, event_id = ?, "
                            + "responsible = ?, responsible_person_id = ?, done = ?, in_progress = ?, updated_at = ? WHERE id = ?",
                    p.title(), sqlDate(p.todoDate()), sqlDate(p.dueDate()), p.eventId(), chosen.name(),
                    new SqlParameterValue(Types.BIGINT, chosen.personId()), TaskStatus.DONE.equals(status),
                    TaskStatus.IN_PROGRESS.equals(status), now(), id);
        });
        return get(id);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        TodoItem item = get(id);
        locks.checkNotLockedByOther(Type.TODO, id);
        changeLog.record("À faire : suppression de « " + item.title() + " »",
                () -> jdbc.update("DELETE FROM todo_items WHERE id = ?", id));
        return ResponseEntity.noContent().build();
    }

    /** Élément par identifiant ({@code id} est un Long : sa concaténation dans le SQL est sans risque). */
    private TodoItem get(Long id) {
        return query(" WHERE t.id = " + id).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Élément « À faire » introuvable : " + id));
    }

    private List<TodoItem> query(String suffix) {
        Map<Long, List<CommentDto>> all = comments.all(Target.TODO);
        return jdbc.query(SELECT + suffix, (rs, i) -> {
            Timestamp updated = rs.getTimestamp("updated_at");
            long eventIdValue = rs.getLong("event_id");
            Long eventId = rs.wasNull() ? null : eventIdValue;
            boolean done = rs.getBoolean("done");
            String status = done ? TaskStatus.DONE : rs.getBoolean("in_progress") ? TaskStatus.IN_PROGRESS : TaskStatus.TODO;
            return new TodoItem(rs.getLong("id"), rs.getString("title"), rs.getObject("todo_date", LocalDate.class),
                    rs.getObject("due_date", LocalDate.class), eventId, rs.getString("event_name"),
                    rs.getString("event_color"), rs.getString("responsible"), rs.getObject("responsible_person_id", Long.class),
                    done, status, all.getOrDefault(rs.getLong("id"), List.of()), rs.getString("created_by"),
                    AvatarController.keyOf(rs.getString("created_by_username")), updated == null ? null : updated.toLocalDateTime());
        });
    }

    /**
     * L'ancienne interface recopie la ligne entière en changeant seulement {@code done}. Si le statut n'a pas
     * changé ou n'a pas été envoyé, seule une bascule de cette case modifie l'avancement.
     */
    private static String statusOf(TodoPayload p, TodoItem before) {
        if (p.status() != null && (before == null || !p.status().equals(before.status()))) {
            return p.status();
        }
        if (p.done() != null && (before == null || p.done() != before.done())) {
            return p.done() ? TaskStatus.DONE : TaskStatus.TODO;
        }
        return before == null ? TaskStatus.TODO : before.status();
    }

    private static boolean sameExceptStatus(TodoItem b, TodoPayload p) {
        return b.title().equals(p.title()) && Objects.equals(b.todoDate(), p.todoDate())
                && Objects.equals(b.dueDate(), p.dueDate()) && Objects.equals(b.eventId(), p.eventId())
                && Objects.equals(b.responsible(), p.responsible());
    }

    /** Saisie vérifiée et nettoyée (espaces retirés, responsable vide → null). */
    private TodoPayload validate(TodoPayload p) {
        if (p == null) {
            throw new IllegalArgumentException("Données manquantes");
        }
        String title = p.title() == null ? "" : p.title().strip();
        if (title.isEmpty() || title.length() > MAX_TITLE_LENGTH) {
            throw new IllegalArgumentException("L'intitulé est obligatoire (" + MAX_TITLE_LENGTH + " caractères au maximum)");
        }
        if (p.status() != null && !List.of(TaskStatus.TODO, TaskStatus.IN_PROGRESS, TaskStatus.DONE).contains(p.status())) {
            throw new IllegalArgumentException("Statut incorrect : choisissez « À faire », « En cours » ou « Terminée »");
        }
        String comment = CommentService.normalize(p.comment());
        String responsible = p.responsible() == null || p.responsible().isBlank() ? null : p.responsible().strip();
        if (responsible != null && responsible.length() > MAX_RESPONSIBLE_LENGTH) {
            throw new IllegalArgumentException("Responsable trop long");
        }
        if (p.eventId() != null && jdbc.queryForObject("SELECT COUNT(*) FROM association_events WHERE id = ?", Integer.class, p.eventId()) == 0) {
            throw new IllegalArgumentException("Événement introuvable : " + p.eventId());
        }
        return new TodoPayload(title, p.todoDate(), p.dueDate(), p.eventId(), responsible, p.responsiblePersonId(), p.done(),
                p.status(), comment);
    }

    /**
     * Responsable à enregistrer : membre de la saison d'aujourd'hui choisi dans la liste (son nom), sinon le nom seul,
     * jamais rapproché d'un membre ({@link ResponsiblePersons}).
     */
    private Responsible responsible(TodoPayload p, Responsible current) {
        return responsibles.chosenToday(p.responsiblePersonId(), p.responsible(), current);
    }

    private static Date sqlDate(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Europe/Paris"));
    }

    private static Timestamp now() {
        return Timestamp.valueOf(LocalDateTime.now(ZoneId.of("Europe/Paris")).withNano(0));
    }
}
