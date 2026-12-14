package asso.gestion.attachment;

import asso.gestion.accounting.ReceiptStore;
import asso.gestion.accounting.ReceiptStore.Area;
import asso.gestion.history.ChangeLogService;
import asso.gestion.lock.EditLock.Type;
import asso.gestion.lock.EditLockService;
import asso.gestion.safety.ActivityMonitor;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import asso.gestion.service.SeasonService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.text.Normalizer;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pièces jointes d'une tâche du planning : photo (tableau blanc, plan, affiche), PDF ou document (devis en Word,
 * tableau Excel…). Types, limites et stockage communs avec les justificatifs de la comptabilité ({@link AttachmentFiles}) :
 * le fichier est dans le {@link ReceiptStore}, sous « Taches/Saison AAAA-AAAA », la base n'en garde que l'index
 * ({@code task_attachments}). Une route ne reçoit jamais un identifiant du stockage, seulement celui d'une ligne de
 * l'index, qui doit appartenir à la tâche de l'adresse.
 *
 * <p>Droits : tout membre qui voit la tâche lit ses pièces jointes ; les ajouter ou les retirer suit les droits de
 * modification de la tâche (tout membre — SecurityConfig, {@code /api/tasks/**} —, saison non terminée, tâche qu'un
 * autre n'est pas en train de modifier). Un simple membre dépose au plus {@value #MEMBER_FILES_PER_DAY} fichiers en
 * 24 heures ({@link ActivityMonitor}) : chaque envoi est compté avant le dépôt, même s'il échoue ensuite. Ajout et
 * retrait sont inscrits dans l'Historique, donc annulables.
 *
 * <p>Comme pour les justificatifs : fichier d'abord (hors du verrou de l'Historique), index ensuite. Avant le dépôt,
 * la place sur la tâche et l'envoi dans la limite du jour sont réservés sous un verrou ({@link #reserve}) : des envois
 * simultanés ne passent pas tous les contrôles. Un fichier déposé dont l'index n'est pas écrit est retiré du stockage
 * ({@link AttachmentFiles#putIndexed}) ; un fichier indexé n'est jamais supprimé — retirer une pièce jointe, supprimer
 * la tâche ou son événement n'en retire que la ligne. Dupliquer une tâche ou un événement, ou préparer la saison
 * suivante, ne copie pas les pièces jointes.
 */
@Service
public class TaskAttachmentService {

    /** Compteur d'activité des simples membres ({@code member_activity.kind}). */
    static final String ACTIVITY = "TASK_ATTACHMENT";
    static final int MEMBER_FILES_PER_DAY = 30;
    /** Longueur gardée du nom d'origine, extension non comprise. */
    private static final int MAX_NAME_LENGTH = 80;
    private static final String DEFAULT_NAME = "Pièce jointe";

    public record TaskAttachmentDto(long id, String name, String contentType, long size, LocalDateTime createdAt, String createdBy) {}

    /** Pièces jointes d'une tâche ; {@code enabled} : le stockage est configuré (sinon, rien ne peut être ajouté). */
    public record TaskAttachments(boolean enabled, List<TaskAttachmentDto> attachments) {}

    private record TaskInfo(long seasonId, int startYear, String label) {}

    private record Indexed(String itemId, String name, String contentType) {}

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final AttachmentFiles files;
    private final SeasonService seasons;
    private final EditLockService locks;
    private final CurrentUserService currentUser;
    private final ActivityMonitor monitor;
    /** Envois en cours par tâche (réservés, pas encore indexés) ; verrou des réservations. */
    private final Map<Long, Integer> sending = new HashMap<>();

    public TaskAttachmentService(JdbcTemplate jdbc, ChangeLogService changeLog, AttachmentFiles files, SeasonService seasons,
                                 EditLockService locks, CurrentUserService currentUser, ActivityMonitor monitor) {
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.files = files;
        this.seasons = seasons;
        this.locks = locks;
        this.currentUser = currentUser;
        this.monitor = monitor;
    }

    public TaskAttachments list(long taskId) {
        task(taskId);
        List<TaskAttachmentDto> attachments = jdbc.query("SELECT id, file_name, content_type, file_size, created_at, created_by "
                + "FROM task_attachments WHERE task_id = ? ORDER BY id", (rs, i) -> new TaskAttachmentDto(rs.getLong("id"),
                rs.getString("file_name"), AttachmentType.ofContentType(rs.getString("content_type")).map(AttachmentType::contentType)
                .orElse("application/octet-stream"), rs.getLong("file_size"),
                rs.getTimestamp("created_at") == null ? null : rs.getTimestamp("created_at").toLocalDateTime(), rs.getString("created_by")), taskId);
        return new TaskAttachments(files.enabled(), attachments);
    }

    /**
     * Nombre de pièces jointes de chaque tâche d'une saison (compteur des listes de tâches), en une seule requête :
     * tâche → nombre ; une tâche sans pièce jointe n'y figure pas. Mêmes lecteurs que les tâches elles-mêmes.
     */
    public Map<Long, Integer> countsBySeason(long seasonId) {
        Map<Long, Integer> counts = new HashMap<>();
        jdbc.query("SELECT a.task_id, COUNT(*) AS n FROM task_attachments a JOIN planning_tasks t ON t.id = a.task_id "
                + "JOIN association_events e ON e.id = t.event_id WHERE e.season_id = ? GROUP BY a.task_id",
                rs -> {
                    counts.put(rs.getLong("task_id"), rs.getInt("n"));
                }, seasonId);
        return counts;
    }

    /** Nombre de pièces jointes d'une tâche. */
    public int countOf(long taskId) {
        return count(taskId);
    }

    /** Ajoute un fichier à une tâche ; {@code originalName} : nom choisi sur l'appareil (seule sa base est gardée). */
    public void add(long taskId, String originalName, byte[] content) {
        TaskInfo task = writable(taskId);
        CurrentUser author = currentUser.current();
        boolean limited = monitor.monitored(author);
        if (limited) {
            requireDailyRoom(author);
        }
        files.requireEnabled();
        AttachmentType type = AttachmentFiles.check(content);
        String name = displayName(originalName, type);
        reserve(taskId, author, limited);
        try {
            files.putIndexed(Area.TASKS, List.of("Saison " + task.startYear() + "-" + (task.startYear() + 1)), "t" + taskId + "_" + name,
                    type, content, stored -> changeLog.record("Ajout de la pièce jointe « " + name + " » à la tâche " + task.label(), () -> {
                        // Pendant l'envoi, la tâche a pu être supprimée, sa saison terminée, d'autres fichiers ajoutés
                        writable(taskId);
                        requireRoom(count(taskId));
                        jdbc.update("INSERT INTO task_attachments (task_id, item_id, file_name, content_type, file_size, created_at, "
                                + "created_by) VALUES (?, ?, ?, ?, ?, ?, ?)", taskId, stored.itemId(), name, type.contentType(),
                                content.length, Timestamp.valueOf(LocalDateTime.now(ZoneId.of("Europe/Paris")).withNano(0)),
                                author.displayName());
                    }), this::indexed);
        } finally {
            release(taskId);
        }
    }

    /**
     * Réserve, sous un verrou et avant le dépôt, la place du fichier sur la tâche (lignes de l'index et envois en cours)
     * et le compte dans la limite du jour d'un simple membre : des envois simultanés ne passent pas tous les contrôles
     * avant que l'un d'eux soit compté. Un envoi compté le reste, même si le dépôt ou l'index échoue ensuite.
     */
    private void reserve(long taskId, CurrentUser author, boolean limited) {
        synchronized (sending) {
            if (limited) {
                requireDailyRoom(author);
            }
            requireRoom(count(taskId) + sending.getOrDefault(taskId, 0));
            if (limited) {
                monitor.record(author.username(), ACTIVITY, 1);
            }
            sending.merge(taskId, 1, Integer::sum);
        }
    }

    private void release(long taskId) {
        synchronized (sending) {
            sending.computeIfPresent(taskId, (id, n) -> n > 1 ? n - 1 : null);
        }
    }

    private void requireDailyRoom(CurrentUser author) {
        if (monitor.count(author.username(), ACTIVITY, Duration.ofHours(24)) >= MEMBER_FILES_PER_DAY) {
            monitor.alert(author.username(), ActivityMonitor.Signal.WRITES,
                    "limite de " + MEMBER_FILES_PER_DAY + " pièces jointes de tâches déposées en 24 heures atteinte");
            throw new IllegalArgumentException("Vous avez déjà joint " + MEMBER_FILES_PER_DAY + " fichiers aux tâches en 24 heures : réessayez demain");
        }
    }

    /** Retire une pièce jointe de la tâche ; le fichier reste dans le stockage. */
    public void remove(long taskId, long id) {
        TaskInfo task = writable(taskId);
        Indexed indexed = indexed(taskId, id);
        changeLog.record("Retrait de la pièce jointe « " + indexed.name() + " » de la tâche " + task.label(), () -> {
            writable(taskId);
            if (jdbc.update("DELETE FROM task_attachments WHERE id = ? AND task_id = ?", id, taskId) == 0) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Pièce jointe introuvable");
            }
        });
    }

    /** Fichier d'une pièce jointe de la tâche (lecture permise aussi dans une saison terminée). */
    public AttachmentFiles.Content read(long taskId, long id) {
        task(taskId);
        Indexed indexed = indexed(taskId, id);
        return files.read(Area.TASKS, indexed.itemId(), indexed.name(), indexed.contentType());
    }

    /** Nom montré : base du nom d'origine, sans chemin ni caractère que SharePoint refuse, et l'extension du type reconnu. */
    static String displayName(String originalName, AttachmentType type) {
        String base = originalName == null ? "" : Normalizer.normalize(originalName, Normalizer.Form.NFC).replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1);
        int dot = base.lastIndexOf('.');
        if (dot >= 0) {
            base = base.substring(0, dot);
        }
        base = base.replaceAll("[^\\p{L}\\p{N} _.,()'+&-]+", "_").replaceAll("\\s+", " ").strip().replaceAll("^[.\\s]+|[.\\s]+$", "");
        if (base.length() > MAX_NAME_LENGTH) {
            base = base.substring(0, MAX_NAME_LENGTH).strip();
        }
        return (base.isEmpty() ? DEFAULT_NAME : base) + type.extension();
    }

    /** Tâche existante (404 sinon) : saison, année de début, libellé pour l'Historique. */
    private TaskInfo task(long taskId) {
        return jdbc.query("SELECT e.season_id, s.start_year, t.description, e.name FROM planning_tasks t "
                        + "JOIN association_events e ON e.id = t.event_id JOIN seasons s ON s.id = e.season_id WHERE t.id = ?",
                        (rs, i) -> new TaskInfo(rs.getLong("season_id"), rs.getInt("start_year"),
                                "« " + rs.getString("description") + " » (" + rs.getString("name") + ")"), taskId)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tâche introuvable"));
    }

    /** Tâche modifiable : saison non terminée (409), et personne d'autre n'est en train de la modifier (409). */
    private TaskInfo writable(long taskId) {
        TaskInfo task = task(taskId);
        seasons.requireEditable(task.seasonId());
        locks.checkNotLockedByOther(Type.TASK, taskId);
        return task;
    }

    private Indexed indexed(long taskId, long id) {
        return jdbc.query("SELECT item_id, file_name, content_type FROM task_attachments WHERE id = ? AND task_id = ?",
                        (rs, i) -> new Indexed(rs.getString("item_id"), rs.getString("file_name"), rs.getString("content_type")), id, taskId)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Pièce jointe introuvable"));
    }

    /** Une ligne de l'index désigne ce fichier du stockage. */
    private boolean indexed(String itemId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM task_attachments WHERE item_id = ?", Integer.class, itemId);
        return n != null && n > 0;
    }

    private int count(long taskId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM task_attachments WHERE task_id = ?", Integer.class, taskId);
        return n == null ? 0 : n;
    }

    private static void requireRoom(int already) {
        AttachmentFiles.requireRoom(already, "Une tâche porte", "pièces jointes");
    }
}
