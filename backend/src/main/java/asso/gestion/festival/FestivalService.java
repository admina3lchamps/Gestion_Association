package asso.gestion.festival;

import asso.gestion.crypto.PasswordCipher;
import asso.gestion.history.ChangeLogService;
import asso.gestion.model.Member;
import asso.gestion.repository.MemberRepository;
import asso.gestion.service.SeasonService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Objects;

@Service
public class FestivalService {
    public record Participant(Long id, Long memberId, String name, String organization, String role) {}
    public record MemberChoice(Long id, String name) {}
    public record Edition(long seasonId, boolean editable, List<Participant> participants, List<MemberChoice> members) {}
    public record Administrative(Long id, String name, String contact, String notes) {}

    /** Catégories d'origine de l'Administratif de la fête (V62), dans leur ordre. */
    public static final List<String> DEFAULT_ADMIN_CATEGORIES = List.of("Contacts", "Administratif");

    private static final String PARTICIPANTS = """
            SELECT p.id, p.member_id, COALESCE(m.name, p.name) AS name, p.organization, p.role_label
            FROM festival_participants p LEFT JOIN members m ON m.id = p.member_id
            """;
    private static final RowMapper<Participant> PERSON = (rs, row) -> new Participant(rs.getLong("id"),
            rs.getObject("member_id", Long.class), rs.getString("name"), rs.getString("organization"), rs.getString("role_label"));
    private final JdbcTemplate jdbc;
    private final ChangeLogService history;
    private final SeasonService seasons;
    private final MemberRepository members;
    private final PasswordCipher cipher;

    public FestivalService(JdbcTemplate jdbc, ChangeLogService history, SeasonService seasons, MemberRepository members,
                           PasswordCipher cipher) {
        this.jdbc = jdbc;
        this.history = history;
        this.seasons = seasons;
        this.members = members;
        this.cipher = cipher;
    }

    /** Recrée les catégories d'origine de l'Administratif de la fête (import d'une sauvegarde qui n'en contient pas). */
    public static void insertDefaultAdminCategories(JdbcTemplate jdbc) {
        for (int i = 0; i < DEFAULT_ADMIN_CATEGORIES.size(); i++) {
            jdbc.update("INSERT INTO festival_admin_categories (name, display_order) VALUES (?, ?)",
                    DEFAULT_ADMIN_CATEGORIES.get(i), i + 1);
        }
    }

    public Edition edition(Long requestedSeason, boolean bureau) {
        long season = seasons.resolve(requestedSeason).getId();
        return new Edition(season, seasons.isEditable(season),
                jdbc.query(PARTICIPANTS + " WHERE p.season_id = ? ORDER BY LOWER(COALESCE(m.name, p.name)), p.id", PERSON, season),
                bureau ? members.findBySeasonIdOrderByDisplayOrderAscIdAsc(season).stream()
                        .filter(member -> !member.isInactive())
                        .map(member -> new MemberChoice(member.getId(), member.getName())).toList() : List.of());
    }

    public Participant saveParticipant(Long requestedSeason, Long id, Participant payload) {
        return history.record(id == null ? "Fête : ajout d'un participant" : "Fête : modification d'un participant", () -> {
            long season = seasons.resolve(requestedSeason).getId();
            seasons.requireEditable(season);
            Participant existing = id == null ? null : participant(season, id);
            Long memberId = payload.memberId();
            String name;
            if (memberId == null) {
                name = required(payload.name(), 160, "Le nom du participant est obligatoire");
            } else {
                Member member = members.findById(memberId).filter(m -> m.getSeasonId().equals(season)
                        && (!m.isInactive() || existing != null && memberId.equals(existing.memberId())))
                        .orElseThrow(() -> new IllegalArgumentException("Choisissez un membre actif de cette saison"));
                name = member.getName();
                if (jdbc.queryForList("SELECT id FROM festival_participants WHERE season_id = ? AND member_id = ?",
                        Long.class, season, memberId).stream().anyMatch(found -> !found.equals(id))) {
                    throw new IllegalArgumentException("Ce membre est déjà inscrit pour cette édition");
                }
            }
            String organization = text(payload.organization(), 160);
            String role = text(payload.role(), 160);
            long savedId;
            if (id == null) {
                savedId = insert("""
                        INSERT INTO festival_participants(season_id, member_id, name, organization, role_label)
                        VALUES (?, ?, ?, ?, ?)
                        """, season, memberId, name, organization, role);
            } else {
                jdbc.update("""
                        UPDATE festival_participants SET member_id = ?, name = ?, organization = ?, role_label = ?
                        WHERE id = ? AND season_id = ?
                        """, memberId, name, organization, role, id, season);
                savedId = id;
            }
            return participant(season, savedId);
        });
    }

    public void deleteParticipant(Long requestedSeason, long id) {
        history.record("Fête : retrait d'un participant", () -> {
            long season = seasons.resolve(requestedSeason).getId();
            seasons.requireEditable(season);
            if (jdbc.update("DELETE FROM festival_participants WHERE id = ? AND season_id = ?", id, season) == 0) {
                throw notFound();
            }
        });
    }

    private Participant participant(long season, long id) {
        return jdbc.query(PARTICIPANTS + " WHERE p.season_id = ? AND p.id = ?", PERSON, season, id)
                .stream().findFirst().orElseThrow(FestivalService::notFound);
    }

    public List<Administrative> administrativeEntries() {
        return jdbc.query("""
                SELECT id, name, contact_enc, notes_enc FROM festival_admin_entries ORDER BY LOWER(name), id
                """, (rs, row) -> new Administrative(rs.getLong("id"), rs.getString("name"),
                clear(rs.getString("contact_enc")), clear(rs.getString("notes_enc"))));
    }

    public Administrative saveAdministrative(Long id, Administrative payload) {
        String name = required(payload.name(), 160, "Le titre de la fiche est obligatoire");
        String contact = text(payload.contact(), 160);
        String notes = text(payload.notes(), 2000);
        return history.record(id == null ? "Fête : ajout d'une fiche administrative" : "Fête : modification d'une fiche administrative", () -> {
            if (id == null) {
                long inserted = insert("INSERT INTO festival_admin_entries(name, contact_enc, notes_enc) VALUES (?, ?, ?)",
                        name, secured(null, contact), secured(null, notes));
                return new Administrative(inserted, name, contact, notes);
            }
            String[] previous = jdbc.query("SELECT contact_enc, notes_enc FROM festival_admin_entries WHERE id = ?",
                    (rs, row) -> new String[]{rs.getString(1), rs.getString(2)}, id)
                    .stream().findFirst().orElseThrow(FestivalService::notFound);
            jdbc.update("UPDATE festival_admin_entries SET name = ?, contact_enc = ?, notes_enc = ? WHERE id = ?",
                    name, secured(previous[0], contact), secured(previous[1], notes), id);
            return new Administrative(id, name, contact, notes);
        });
    }

    private String clear(String value) {
        return value == null ? "" : cipher.decrypt(value);
    }

    private String secured(String previous, String next) {
        return next.isEmpty() ? null : next.equals(clear(previous)) ? previous : cipher.encryptRequired(next);
    }

    public void deleteAdministrative(long id) {
        history.record("Fête : suppression d'une fiche administrative", () -> {
            if (jdbc.update("DELETE FROM festival_admin_entries WHERE id = ?", id) == 0) throw notFound();
        });
    }

    private long insert(String statement, Object... args) {
        var key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement(statement, new String[]{"id"});
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            return ps;
        }, key);
        return Objects.requireNonNull(key.getKey(), "Identifiant de la fiche absent").longValue();
    }

    private static String text(String value, int maxLength) {
        String cleaned = value == null ? "" : value.strip();
        if (cleaned.length() > maxLength) {
            throw new IllegalArgumentException("Le texte ne peut pas dépasser " + maxLength + " caractères");
        }
        return cleaned;
    }

    private static String required(String value, int maxLength, String message) {
        String cleaned = text(value, maxLength);
        if (cleaned.isEmpty()) throw new IllegalArgumentException(message);
        return cleaned;
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
