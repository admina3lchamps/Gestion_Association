package asso.gestion.cr;

import asso.gestion.history.ChangeLogService;
import asso.gestion.notification.DeviceNotificationService;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Compte rendu épinglé par le bureau, un seul à la fois (tables {@code cr_pins} et {@code cr_pin_dismissals}, V68) :
 * il vient en tête de la liste des comptes rendus de sa saison et en haut de l'Accueil de chacun, qui peut fermer ce
 * bandeau pour lui ; il revient pour tous s'il est épinglé de nouveau (nouvelle épingle).
 * <p>
 * Droits : lecture de l'épinglé par tous les membres (règle {@code GET /api/**} de SecurityConfig) ; épingler et
 * désépingler par le bureau et les administrateurs (règle générale {@code /api/**}) ; fermer le bandeau par chacun pour
 * lui ({@code POST /api/cr-links/pinned/{pinId}/dismiss}, membres).
 * <p>
 * Épingler et désépingler sont écrits dans l'Historique (« Annuler » remet l'épingle d'avant, sans prévenir
 * personne). L'épingle ne modifie pas le compte rendu : un compte rendu d'une saison terminée s'épingle aussi.
 * Supprimer le compte rendu retire son épingle (clé étrangère en cascade). « Prévenir les membres » fait réapparaître
 * la notification du compte rendu sur les téléphones ({@link DeviceNotificationService#crPinned}) et l'annonce de la
 * cloche du site (calculée par l'application d'après {@code notified}), jamais pour la personne qui épingle.
 * La personne qui a épinglé est reconnue par son compte, jamais par son nom.
 */
@RestController
@RequestMapping("/api/cr-links")
public class CrPinController {

    /**
     * Compte rendu épinglé, tel que le voit la personne connectée.
     *
     * @param pinId      épingle (une nouvelle à chaque épinglage : le bandeau fermé ne vaut que pour elle)
     * @param seasonId   saison du compte rendu (null : saison en cours)
     * @param notified   les membres ont été prévenus en l'épinglant
     * @param pinnedByMe épinglé par la personne connectée (ni annonce ni notification pour elle)
     * @param dismissed  bandeau de l'Accueil fermé par la personne connectée
     */
    public record PinnedCr(long pinId, long id, String title, String url, LocalDate meetingDate, Long seasonId,
                           boolean notified, boolean pinnedByMe, boolean dismissed) {}

    /** {@code notify} : prévenir les membres (absent : non). */
    public record PinPayload(@JsonProperty("notify") Boolean notifyMembers) {}

    private record Minutes(String title, LocalDate meetingDate) {}

    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final CurrentUserService currentUser;
    private final DeviceNotificationService notifications;

    public CrPinController(JdbcTemplate jdbc, ChangeLogService changeLog, CurrentUserService currentUser,
                           DeviceNotificationService notifications) {
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.currentUser = currentUser;
        this.notifications = notifications;
    }

    /** Compte rendu épinglé ; 204 s'il n'y en a pas. */
    @GetMapping("/pinned")
    public ResponseEntity<PinnedCr> pinned() {
        return current().map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    /** Épingle le compte rendu, à la place de celui qui l'était ; {@code notify} : prévenir les membres. */
    @PutMapping("/{id}/pin")
    public PinnedCr pin(@PathVariable long id, @RequestBody(required = false) PinPayload payload) {
        boolean notify = payload != null && Boolean.TRUE.equals(payload.notifyMembers());
        Minutes minutes = minutes(id);
        CurrentUser me = currentUser.current();
        changeLog.record("Compte rendu épinglé : « " + minutes.title() + " »", () -> {
            jdbc.update("DELETE FROM cr_pins");
            Timestamp now = now();
            jdbc.update("INSERT INTO cr_pins (cr_link_id, pinned_by, pinned_by_username, pinned_at, notified_at) "
                    + "VALUES (?, ?, ?, ?, ?)", id, me.displayName(), me.username(), now, notify ? now : null);
            if (notify) {
                notifications.crPinned(id, minutes.title(), minutes.meetingDate(), me.username());
            }
        });
        return current().orElseThrow();
    }

    /**
     * Retire l'épingle de ce compte rendu ; rien s'il n'est pas l'épinglé. Seule l'épingle la plus récente compte
     * (« Annuler » dans l'Historique peut en remettre une plus ancienne) : désépingler les retire toutes.
     */
    @DeleteMapping("/{id}/pin")
    public ResponseEntity<Void> unpin(@PathVariable long id) {
        List<String> titles = jdbc.queryForList("SELECT c.title FROM cr_pins p JOIN cr_links c ON c.id = p.cr_link_id "
                + "WHERE p.id = (SELECT MAX(id) FROM cr_pins) AND p.cr_link_id = ?", String.class, id);
        if (!titles.isEmpty()) {
            changeLog.record("Compte rendu désépinglé : « " + titles.getFirst() + " »",
                    () -> { jdbc.update("DELETE FROM cr_pins"); });
        }
        return ResponseEntity.noContent().build();
    }

    /**
     * Ferme le bandeau de l'Accueil pour la personne connectée, hors de l'Historique ; sans effet si c'est déjà fait ou
     * si l'épingle n'existe plus (remplacée entre-temps).
     */
    @PostMapping("/pinned/{pinId}/dismiss")
    public ResponseEntity<Void> dismiss(@PathVariable long pinId) {
        String me = account(currentUser.current());
        try {
            jdbc.update("INSERT INTO cr_pin_dismissals (pin_id, username, dismissed_at) SELECT p.id, ?, ? FROM cr_pins p "
                    + "WHERE p.id = ? AND NOT EXISTS (SELECT 1 FROM cr_pin_dismissals d WHERE d.pin_id = p.id AND d.username = ?)",
                    me, now(), pinId, me);
        } catch (DataIntegrityViolationException alreadyClosed) {
            // Deux fermetures en même temps : la première suffit
        }
        return ResponseEntity.noContent().build();
    }

    private Optional<PinnedCr> current() {
        String me = account(currentUser.current());
        return jdbc.query("SELECT p.id AS pin_id, c.id, c.title, c.url, c.meeting_date, c.season_id, p.notified_at, "
                        + "p.pinned_by_username, (SELECT COUNT(*) FROM cr_pin_dismissals d WHERE d.pin_id = p.id AND d.username = ?) "
                        + "AS closed FROM cr_pins p JOIN cr_links c ON c.id = p.cr_link_id ORDER BY p.id DESC",
                (rs, i) -> new PinnedCr(rs.getLong("pin_id"), rs.getLong("id"), rs.getString("title"), rs.getString("url"),
                        rs.getObject("meeting_date", LocalDate.class), rs.getObject("season_id", Long.class),
                        rs.getTimestamp("notified_at") != null, me.equals(account(rs.getString("pinned_by_username"))),
                        rs.getInt("closed") > 0), me).stream().findFirst();
    }

    private Minutes minutes(long id) {
        return jdbc.query("SELECT title, meeting_date FROM cr_links WHERE id = ?",
                        (rs, i) -> new Minutes(rs.getString("title"), rs.getObject("meeting_date", LocalDate.class)), id)
                .stream().findFirst().orElseThrow(() -> new IllegalArgumentException("Compte rendu introuvable : " + id));
    }

    /** Compte comparable (minuscules, sans espaces de bord) ; jamais le nom affiché. */
    private static String account(CurrentUser user) {
        return account(user.username());
    }

    private static String account(String username) {
        return username == null ? "" : username.strip().toLowerCase(Locale.ROOT);
    }

    private static Timestamp now() {
        return Timestamp.valueOf(LocalDateTime.now(PARIS).withNano(0));
    }
}
