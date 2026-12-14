package asso.gestion.cr;

import asso.gestion.history.ChangeLogService;
import asso.gestion.security.AvatarController;
import asso.gestion.security.CurrentUserService;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

/**
 * Onglet « CR » : liens vers les comptes rendus (SharePoint, OneDrive…), rangés par saison (consultation seule
 * sur une saison terminée).
 * Lecture par tous les membres ; ajout, modification (titre, date, lien) et suppression par le bureau et les
 * administrateurs (règles d'accès HTTP), enregistrés dans l'Historique. L'auteur est gardé par son compte
 * ({@code created_by_username}) en plus de son nom affiché : la pastille retrouve son image par la clé du compte
 * ({@code createdByKey}), jamais par le nom. Le compte rendu épinglé par le bureau ({@link CrPinController}) vient en
 * tête de la liste de sa saison ({@code pinned}).
 * <p>
 * Pas de service ni d'entité JPA : accès direct à la table {@code cr_links} par JdbcTemplate (fonction simple).
 */
@RestController
@RequestMapping("/api/cr-links")
public class CrLinkController {

    /**
     * @param createdByKey clé de l'image de profil de l'auteur ({@link AvatarController#keyOf} ; null : compte inconnu)
     * @param pinned       compte rendu épinglé par le bureau (en tête de la liste)
     */
    public record CrLink(Long id, String title, String url, LocalDate meetingDate, String createdBy, String createdByKey,
                         LocalDateTime createdAt, Long seasonId, boolean pinned) {}

    public record CrLinkPayload(String title, String url, LocalDate meetingDate) {}

    /** Longueurs maximales (colonnes title et url de cr_links). */
    private static final int MAX_TITLE_LENGTH = 255;
    private static final int MAX_URL_LENGTH = 1000;

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final CurrentUserService currentUser;
    private final asso.gestion.service.SeasonService seasons;

    public CrLinkController(JdbcTemplate jdbc, ChangeLogService changeLog, CurrentUserService currentUser,
                            asso.gestion.service.SeasonService seasons) {
        this.seasons = seasons;
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.currentUser = currentUser;
    }

    /**
     * Comptes rendus de la saison demandée (par défaut la saison en cours), du plus récent au plus ancien. Un compte rendu
     * sans saison appartient à la saison en cours.
     */
    @GetMapping
    public List<CrLink> list(@RequestParam(required = false) Long seasonId) {
        long season = seasons.resolve(seasonId).getId();
        long current = seasons.resolve(null).getId();
        return list().stream().filter(l -> (l.seasonId() == null ? current : l.seasonId()) == season).toList();
    }

    /**
     * Tous les comptes rendus : l'épinglé d'abord, puis du plus récent au plus ancien (date de réunion, puis date
     * d'ajout). Seule l'épingle la plus récente compte : « Annuler » dans l'Historique peut en remettre une plus ancienne.
     */
    private List<CrLink> list() {
        return jdbc.query("SELECT c.id, c.title, c.url, c.meeting_date, c.created_by, c.created_by_username, c.created_at, "
                        + "c.season_id, p.id AS pin_id FROM cr_links c "
                        + "LEFT JOIN cr_pins p ON p.cr_link_id = c.id AND p.id = (SELECT MAX(id) FROM cr_pins) "
                        + "ORDER BY CASE WHEN p.id IS NULL THEN 1 ELSE 0 END, CASE WHEN c.meeting_date IS NULL THEN 1 ELSE 0 END, "
                        + "c.meeting_date DESC, c.id DESC",
                (rs, i) -> new CrLink(rs.getLong("id"), rs.getString("title"), rs.getString("url"),
                        rs.getObject("meeting_date", LocalDate.class), rs.getString("created_by"),
                        AvatarController.keyOf(rs.getString("created_by_username")),
                        rs.getTimestamp("created_at").toLocalDateTime(), rs.getObject("season_id", Long.class),
                        rs.getObject("pin_id", Long.class) != null));
    }

    /** Ajout (bureau) : renvoie le compte rendu créé. */
    @PostMapping
    public CrLink create(@RequestParam(required = false) Long seasonId, @RequestBody CrLinkPayload payload) {
        long season = seasons.resolve(seasonId).getId();
        seasons.requireEditable(season);
        String title = validateTitle(payload.title());
        String url = validateUrl(payload.url());
        CurrentUserService.CurrentUser author = currentUser.current();
        Long id = changeLog.record("Ajout du compte rendu « " + title + " »", () -> {
            GeneratedKeyHolder keys = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO cr_links (title, url, meeting_date, created_by, created_by_username, created_at, season_id) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                        new String[]{"id"});
                ps.setString(1, title);
                ps.setString(2, url);
                ps.setObject(3, payload.meetingDate() == null ? null : Date.valueOf(payload.meetingDate()));
                ps.setString(4, author.displayName());
                ps.setString(5, author.username());
                ps.setTimestamp(6, Timestamp.valueOf(LocalDateTime.now(ZoneId.of("Europe/Paris")).withNano(0)));
                ps.setLong(7, season);
                return ps;
            }, keys);
            return keys.getKeyList().get(0).entrySet().stream()
                    .filter(e -> e.getKey().equalsIgnoreCase("id"))
                    .map(e -> ((Number) e.getValue()).longValue())
                    .findFirst().orElseThrow();
        });
        return list().stream().filter(l -> l.id().equals(id)).findFirst().orElseThrow();
    }

    /**
     * Modification du titre, du lien et de la date (bureau). Un lien {@code http://} enregistré par une version
     * précédente reste accepté tant qu'il n'est pas changé : son titre et sa date se corrigent.
     */
    @PutMapping("/{id}")
    public CrLink update(@PathVariable Long id, @RequestBody CrLinkPayload payload) {
        String title = validateTitle(payload.title());
        String submitted = payload.url() == null ? "" : payload.url().strip();
        String url = submitted.equals(urlOf(id)) ? submitted : validateUrl(submitted);
        requireEditableSeason(id);
        String previous = titleOf(id);
        changeLog.record("Modification du compte rendu « " + previous + " »", () -> {
            int updated = jdbc.update("UPDATE cr_links SET title = ?, url = ?, meeting_date = ? WHERE id = ?", title, url,
                    payload.meetingDate() == null ? null : Date.valueOf(payload.meetingDate()), id);
            if (updated == 0) {
                throw new IllegalArgumentException("Compte rendu introuvable : " + id);
            }
        });
        return list().stream().filter(l -> l.id().equals(id)).findFirst().orElseThrow();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        requireEditableSeason(id);
        String title = titleOf(id);
        changeLog.record("Suppression du compte rendu « " + title + " »", () -> jdbc.update("DELETE FROM cr_links WHERE id = ?", id));
        return ResponseEntity.noContent().build();
    }

    /** Saison terminée : ses comptes rendus sont en consultation seule (sans saison : saison en cours). */
    private void requireEditableSeason(Long id) {
        Long season = jdbc.query("SELECT season_id FROM cr_links WHERE id = ?",
                rs -> rs.next() ? rs.getObject(1, Long.class) : null, id);
        seasons.requireEditable(season);
    }

    private String titleOf(Long id) {
        return jdbc.queryForList("SELECT title FROM cr_links WHERE id = ?", String.class, id).stream()
                .findFirst().orElse("#" + id);
    }

    private String urlOf(Long id) {
        return jdbc.query("SELECT url FROM cr_links WHERE id = ?", rs -> rs.next() ? rs.getString(1) : null, id);
    }

    private static String validateTitle(String value) {
        String title = value == null ? "" : value.strip();
        if (title.isEmpty() || title.length() > MAX_TITLE_LENGTH) {
            throw new IllegalArgumentException("Le titre est obligatoire (255 caractères au maximum)");
        }
        return title;
    }

    /** Liens https:// uniquement (pas de http:, de javascript: ni de lien relatif). */
    static String validateUrl(String url) {
        String value = url == null ? "" : url.strip();
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            if (scheme == null || !scheme.equalsIgnoreCase("https")
                    || uri.getHost() == null || value.length() > MAX_URL_LENGTH) {
                throw new IllegalArgumentException();
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("Le lien doit être une adresse https:// valide (ex. lien de partage SharePoint)");
        }
        return value;
    }
}
