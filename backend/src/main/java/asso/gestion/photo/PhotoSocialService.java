package asso.gestion.photo;

import asso.gestion.security.AvatarController;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import asso.gestion.notification.DeviceNotificationService;
import asso.gestion.safety.ActivityMonitor;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;

/**
 * Commentaires et réactions des photos. Tout membre commente et réagit (une réaction par membre et par photo, parmi
 * {@link PhotoService#EMOJIS}) ; un commentaire est supprimé par son auteur ou par le bureau. Le déposant est prévenu
 * sur son téléphone, par une seule notification par photo, sans le texte du commentaire.
 */
@Service
public class PhotoSocialService {

    public record Comment(long id, String author, String authorName, String body, LocalDateTime createdAt, boolean deletable) {
    /** Clé de l'image de profil de l'auteur du commentaire ({@link AvatarController#keyOf}) : la pastille la retrouve par le compte. */
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public String authorKey() {
        return AvatarController.keyOf(author);
    }
    }

    public record Reaction(String username, String name, String emoji) {}

    public record Detail(PhotoService.Photo photo, List<Comment> comments, List<Reaction> reactions) {}

    static final int MAX_COMMENT = 1000;
    /** Commentaires par simple membre et par heure. */
    static final int MEMBER_COMMENTS_PER_HOUR = 60;
    static final String COMMENT = "PHOTO_COMMENT";
    /** Réactions posées par un simple membre (chacune prévient le déposant) */
    static final int MEMBER_REACTIONS_PER_HOUR = 120;
    static final String REACTION = "PHOTO_REACTION";

    private final JdbcTemplate jdbc;
    private final PhotoService photos;
    private final CurrentUserService currentUser;
    private final DeviceNotificationService notifications;
    private final ActivityMonitor monitor;

    public PhotoSocialService(JdbcTemplate jdbc, PhotoService photos, CurrentUserService currentUser,
                              DeviceNotificationService notifications, ActivityMonitor monitor) {
        this.monitor = monitor;
        this.jdbc = jdbc;
        this.photos = photos;
        this.currentUser = currentUser;
        this.notifications = notifications;
    }

    public Detail detail(long photoId) {
        PhotoService.Photo photo = photos.get(photoId);
        CurrentUser me = currentUser.current();
        String username = PhotoService.username(me);
        Map<String, String> names = names();
        List<Comment> comments = jdbc.query("SELECT id, author, body, created_at FROM photo_comments WHERE photo_id = ? ORDER BY id",
                (rs, n) -> new Comment(rs.getLong("id"), rs.getString("author"), names.getOrDefault(rs.getString("author"), rs.getString("author")),
                        rs.getString("body"), rs.getTimestamp("created_at").toLocalDateTime(),
                        me.bureau() || rs.getString("author").equals(username)), photoId);
        List<Reaction> reactions = jdbc.query("SELECT username, emoji FROM photo_reactions WHERE photo_id = ? ORDER BY created_at, username",
                (rs, n) -> new Reaction(rs.getString("username"), names.getOrDefault(rs.getString("username"), rs.getString("username")),
                        rs.getString("emoji")), photoId);
        return new Detail(photo, comments, reactions);
    }

    public Detail comment(long photoId, String body) {
        PhotoService.Row photo = photos.require(photoId);
        String text = body == null ? "" : body.strip();
        if (text.isEmpty() || text.length() > MAX_COMMENT) {
            throw new IllegalArgumentException("Commentaire : 1 à " + MAX_COMMENT + " caractères");
        }
        CurrentUser author = currentUser.current();
        String me = PhotoService.username(author);
        boolean limited = monitor.monitored(author);
        if (limited && monitor.count(me, COMMENT, Duration.ofHours(1)) >= MEMBER_COMMENTS_PER_HOUR) {
            monitor.alert(me, ActivityMonitor.Signal.PHOTOS, "limite de " + MEMBER_COMMENTS_PER_HOUR + " commentaires de photos en une heure atteinte");
            throw new IllegalArgumentException("Trop de commentaires en une heure : patientez un peu");
        }
        jdbc.update("INSERT INTO photo_comments (photo_id, author, body, created_at) VALUES (?, ?, ?, ?)", photoId, me, text,
                Timestamp.valueOf(PhotoService.now()));
        if (limited) {
            monitor.record(me, COMMENT, 1);
        }
        notifyOwner(photo, me);
        return detail(photoId);
    }

    /** @return la fiche de la photo, sans le commentaire supprimé */
    public Detail deleteComment(long commentId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT photo_id, author FROM photo_comments WHERE id = ?", commentId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Commentaire introuvable");
        }
        CurrentUser me = currentUser.current();
        if (!me.bureau() && !rows.get(0).get("author").equals(PhotoService.username(me))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Seuls l'auteur et le bureau suppriment un commentaire");
        }
        jdbc.update("DELETE FROM photo_comments WHERE id = ?", commentId);
        return detail(((Number) rows.get(0).get("photo_id")).longValue());
    }

    /** Pose la réaction, remplace la précédente, ou la retire si c'est la même (ou si {@code emoji} est vide). */
    public Detail react(long photoId, String emoji) {
        PhotoService.Row photo = photos.require(photoId);
        String value = emoji == null ? "" : emoji.strip();
        if (!value.isEmpty() && !PhotoService.EMOJIS.contains(value)) {
            throw new IllegalArgumentException("Réaction inconnue");
        }
        CurrentUser author = currentUser.current();
        String me = PhotoService.username(author);
        List<String> current = jdbc.queryForList("SELECT emoji FROM photo_reactions WHERE photo_id = ? AND username = ?", String.class, photoId, me);
        boolean adding = !value.isEmpty() && !current.contains(value);
        boolean limited = monitor.monitored(author);
        // Retirer sa réaction reste toujours possible ; en poser une est borné, comme les commentaires
        if (adding && limited && monitor.count(me, REACTION, Duration.ofHours(1)) >= MEMBER_REACTIONS_PER_HOUR) {
            monitor.alert(me, ActivityMonitor.Signal.PHOTOS, "limite de " + MEMBER_REACTIONS_PER_HOUR + " réactions aux photos en une heure atteinte");
            throw new IllegalArgumentException("Trop de réactions en une heure : patientez un peu");
        }
        jdbc.update("DELETE FROM photo_reactions WHERE photo_id = ? AND username = ?", photoId, me);
        if (adding) {
            if (limited) {
                monitor.record(me, REACTION, 1);
            }
            // Deux demandes simultanées du même membre : la seconde insertion est sans effet
            jdbc.update("INSERT INTO photo_reactions (photo_id, username, emoji, created_at) SELECT ?, ?, ?, ? FROM (VALUES (1)) AS one(x) "
                    + "WHERE NOT EXISTS (SELECT 1 FROM photo_reactions WHERE photo_id = ? AND username = ?)",
                    photoId, me, value, Timestamp.valueOf(PhotoService.now()), photoId, me);
            notifyOwner(photo, me);
        }
        return detail(photoId);
    }

    private void notifyOwner(PhotoService.Row photo, String actor) {
        if (photo.uploadedBy() != null && !photo.uploadedBy().equals(actor)) {
            notifications.photoActivity(photo.id(), photo.uploadedBy(), photo.album());
        }
    }

    private Map<String, String> names() {
        Map<String, String> names = new HashMap<>();
        jdbc.query("SELECT username, display_name FROM app_users", rs -> {
            String name = rs.getString("display_name");
            if (name != null && !name.isBlank()) {
                names.put(rs.getString("username"), name);
            }
        });
        return names;
    }
}
