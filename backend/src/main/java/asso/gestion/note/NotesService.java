package asso.gestion.note;

import asso.gestion.safety.ActivityMonitor;
import asso.gestion.history.ChangeLogService;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/**
 * Bloc-notes collaboratif de l'association (sections colorées et pages, à la façon d'un carnet OneNote).
 * Lecture, création et modification sont ouvertes à tous les membres de l'association ; la suppression d'une section ou
 * d'une page est réservée au bureau (SecurityConfig), et chaque action est enregistrée dans {@link ChangeLogService}.
 */
@Service
public class NotesService {

    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final int MAX_SECTION_NAME = 120;
    private static final int MAX_PAGE_TITLE = 200;
    private static final int MAX_PAGE_BODY = 3_000_000;
    private static final String DEFAULT_COLOR = "#2563eb";
    /** Nombre de sections qu'un seul déplacement peut citer */
    private static final int MAX_ORDERED_SECTIONS = 500;

    public record NotePageDto(
            long id,
            long sectionId,
            Long parentPageId,
            String title,
            String body,
            int displayOrder,
            String updatedAt,
            String updatedBy
    ) {}

    public record NoteSectionDto(
            long id,
            String name,
            String color,
            int displayOrder,
            List<NotePageDto> pages
    ) {}

    public record SectionPayload(String name, String color, Integer displayOrder) {}

    public record PagePayload(Long sectionId, Long parentPageId, Boolean clearParent, String title, String body, Integer displayOrder) {}

    /**
     * Pages d'un même niveau dans l'ordre voulu (glisser-déposer) : {@code parentPageId} est leur page parente
     * ({@code null} : pages principales de la section).
     */
    public record PageOrderPayload(Long sectionId, Long parentPageId, List<Long> pageIds) {}

    /** Glisser-déposer des sections : identifiants dans l'ordre voulu. */
    public record SectionOrderPayload(List<Long> ids) {}

    private final JdbcTemplate jdbc;
    private final CurrentUserService currentUser;
    private final ChangeLogService changeLog;
    private final ActivityMonitor monitor;
    /** Volume total du bloc-notes (caractères, photos comprises) : au-delà, plus rien ne s'ajoute */
    private final long maxTotalChars;
    /** Pages créées en 24 heures par un simple membre */
    static final int MEMBER_PAGES_PER_DAY = 20;
    private static final String PAGE_CREATED = "NOTE_PAGE";

    public NotesService(JdbcTemplate jdbc, CurrentUserService currentUser, ChangeLogService changeLog, ActivityMonitor monitor,
                        @org.springframework.beans.factory.annotation.Value("${asso.limits.notes-total-chars:60000000}") long maxTotalChars) {
        this.monitor = monitor;
        this.maxTotalChars = maxTotalChars;
        this.jdbc = jdbc;
        this.currentUser = currentUser;
        this.changeLog = changeLog;
    }

    /** Toutes les sections dans l'ordre d'affichage, accompagnées de leurs pages. */
    @Transactional(readOnly = true)
    public List<NoteSectionDto> listAll() {
        List<NotePageDto> allPages = jdbc.query(
                "SELECT id, section_id, parent_page_id, title, body, display_order, updated_at, updated_by "
                        + "FROM note_pages ORDER BY display_order, id",
                (rs, i) -> new NotePageDto(
                        rs.getLong("id"),
                        rs.getLong("section_id"),
                        (Long) rs.getObject("parent_page_id", Long.class),
                        rs.getString("title"),
                        rs.getString("body") == null ? "" : rs.getString("body"),
                        rs.getInt("display_order"),
                        rs.getTimestamp("updated_at") == null ? null : rs.getTimestamp("updated_at").toLocalDateTime().toString(),
                        rs.getString("updated_by")));
        Map<Long, List<NotePageDto>> bySection = new HashMap<>();
        for (NotePageDto p : allPages) {
            bySection.computeIfAbsent(p.sectionId(), k -> new ArrayList<>()).add(p);
        }
        return jdbc.query(
                "SELECT id, name, color, display_order FROM note_sections ORDER BY display_order, id",
                (rs, i) -> {
                    long id = rs.getLong("id");
                    return new NoteSectionDto(
                            id,
                            rs.getString("name"),
                            rs.getString("color"),
                            rs.getInt("display_order"),
                            bySection.getOrDefault(id, List.of()));
                });
    }

    public NoteSectionDto createSection(SectionPayload payload) {
        String name = requireText(payload == null ? null : payload.name(), "Nom de la section", MAX_SECTION_NAME);
        String color = normalizeColor(payload.color());
        return changeLog.record("Notes : ajout de la section « " + name + " »", () -> doCreateSection(name, color, payload.displayOrder()));
    }

    private NoteSectionDto doCreateSection(String name, String color, Integer order) {
        CurrentUser u = currentUser.current();
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(PARIS).withNano(0));
        int nextOrder = order != null ? order : nextOrder("note_sections", null);
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO note_sections (name, color, display_order, created_at, updated_at, updated_by) VALUES (?, ?, ?, ?, ?, ?)",
                    new String[]{"id"});
            ps.setString(1, name);
            ps.setString(2, color);
            ps.setInt(3, nextOrder);
            ps.setTimestamp(4, now);
            ps.setTimestamp(5, now);
            ps.setString(6, u.displayName());
            return ps;
        }, keys);
        long id = Objects.requireNonNull(keys.getKey()).longValue();
        return sectionById(id);
    }

    public NoteSectionDto updateSection(long id, SectionPayload payload) {
        String existingName = sectionName(id);
        String name = requireText(payload == null ? null : payload.name(), "Nom de la section", MAX_SECTION_NAME);
        String color = normalizeColor(payload.color());
        return changeLog.record("Notes : modification de la section « " + existingName + " »", () -> {
            CurrentUser u = currentUser.current();
            Timestamp now = Timestamp.valueOf(LocalDateTime.now(PARIS).withNano(0));
            int updated = payload.displayOrder() != null
                    ? jdbc.update("UPDATE note_sections SET name = ?, color = ?, display_order = ?, updated_at = ?, updated_by = ? WHERE id = ?",
                            name, color, payload.displayOrder(), now, u.displayName(), id)
                    : jdbc.update("UPDATE note_sections SET name = ?, color = ?, updated_at = ?, updated_by = ? WHERE id = ?",
                            name, color, now, u.displayName(), id);
            if (updated == 0) {
                throw new IllegalArgumentException("Section introuvable : " + id);
            }
            return sectionById(id);
        });
    }

    /**
     * Glisser-déposer d'une section : les sections citées prennent l'ordre de la liste, en UNE action de l'Historique
     * (annulée d'un seul geste par son auteur). Une section non citée garde son rang.
     */
    public List<NoteSectionDto> reorderSections(SectionOrderPayload payload) {
        List<Long> ids = payload == null ? null : payload.ids();
        if (ids == null || ids.isEmpty() || ids.size() > MAX_ORDERED_SECTIONS || ids.contains(null)
                || new HashSet<>(ids).size() != ids.size()) {
            throw new IllegalArgumentException("Ordre des sections incorrect");
        }
        changeLog.record("Notes : nouvel ordre des sections", () -> {
            for (int i = 0; i < ids.size(); i++) {
                jdbc.update("UPDATE note_sections SET display_order = ? WHERE id = ?", i + 1, ids.get(i));
            }
            return null;
        });
        return listAll();
    }

    public void deleteSection(long id) {
        String name = sectionName(id);
        changeLog.record("Notes : suppression de la section « " + name + " » et de ses pages", () -> {
            int deleted = jdbc.update("DELETE FROM note_sections WHERE id = ?", id);
            if (deleted == 0) {
                throw new IllegalArgumentException("Section introuvable : " + id);
            }
        });
    }

    public NotePageDto createPage(PagePayload payload) {
        if (payload == null || payload.sectionId() == null) {
            throw new IllegalArgumentException("Section manquante");
        }
        String secName = sectionName(payload.sectionId());
        Long parentPageId = payload.parentPageId();
        if (parentPageId != null) {
            validateParentPage(null, payload.sectionId(), parentPageId);
        }
        String title = requireText(payload.title(), "Titre de la page", MAX_PAGE_TITLE);
        String body = normalizeBody(payload.body());
        CurrentUser author = currentUser.current();
        boolean limited = monitor.monitored(author);
        if (limited && monitor.count(author.username(), PAGE_CREATED, java.time.Duration.ofHours(24)) >= MEMBER_PAGES_PER_DAY) {
            monitor.alert(author.username(), ActivityMonitor.Signal.NOTES, "limite de " + MEMBER_PAGES_PER_DAY + " pages créées en 24 heures atteinte");
            throw new IllegalArgumentException("Vous avez déjà créé " + MEMBER_PAGES_PER_DAY + " pages en 24 heures : réessayez demain");
        }
        requireRoom(body.length(), author);
        String kind = parentPageId != null ? "sous-page" : "page";
        NotePageDto created = changeLog.record("Notes : ajout de la " + kind + " « " + title + " » (" + secName + ")",
                () -> doCreatePage(payload.sectionId(), parentPageId, title, body, payload.displayOrder()));
        if (limited) {
            monitor.record(author.username(), PAGE_CREATED, 1);
        }
        return created;
    }

    private NotePageDto doCreatePage(long sectionId, Long parentPageId, String title, String body, Integer order) {
        CurrentUser u = currentUser.current();
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(PARIS).withNano(0));
        int nextOrder = order != null ? order : nextOrder("note_pages", sectionId);
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO note_pages (section_id, parent_page_id, title, body, display_order, created_at, updated_at, updated_by, updated_by_username) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[]{"id"});
            ps.setLong(1, sectionId);
            if (parentPageId == null) {
                ps.setNull(2, java.sql.Types.BIGINT);
            } else {
                ps.setLong(2, parentPageId);
            }
            ps.setString(3, title);
            ps.setString(4, body);
            ps.setInt(5, nextOrder);
            ps.setTimestamp(6, now);
            ps.setTimestamp(7, now);
            ps.setString(8, u.displayName());
            ps.setString(9, u.username());
            return ps;
        }, keys);
        long id = Objects.requireNonNull(keys.getKey()).longValue();
        return pageById(id);
    }

    /** Refuse un ajout qui ferait dépasser le volume total du bloc-notes (chaque écriture de l'application le relit). */
    private void requireRoom(int added, CurrentUser author) {
        Long total = jdbc.queryForObject("SELECT COALESCE(SUM(LENGTH(body)), 0) FROM note_pages", Long.class);
        if ((total == null ? 0 : total) + added > maxTotalChars) {
            if (monitor.monitored(author)) {
                monitor.alert(author.username(), ActivityMonitor.Signal.NOTES, "le bloc-notes a atteint son volume maximal");
            }
            throw new IllegalArgumentException("Bloc-notes plein : supprimez des pages ou des photos avant d'en ajouter");
        }
    }

    public NotePageDto updatePage(long id, PagePayload payload) {
        NotePageDto existing = pageById(id);
        long targetSection = payload != null && payload.sectionId() != null ? payload.sectionId() : existing.sectionId();
        sectionName(targetSection);
        boolean sectionChanged = targetSection != existing.sectionId();
        Long parentPageId;
        if (payload != null && Boolean.TRUE.equals(payload.clearParent())) {
            parentPageId = null;
        } else if (payload != null && payload.parentPageId() != null) {
            parentPageId = payload.parentPageId();
        } else {
            parentPageId = sectionChanged ? null : existing.parentPageId();
        }
        if (parentPageId != null) {
            validateParentPage(id, targetSection, parentPageId);
        }
        String title = payload != null && payload.title() != null
                ? requireText(payload.title(), "Titre de la page", MAX_PAGE_TITLE)
                : existing.title();
        String body = payload != null && payload.body() != null ? normalizeBody(payload.body()) : existing.body();
        int order = payload != null && payload.displayOrder() != null ? payload.displayOrder() : existing.displayOrder();
        int growth = body.length() - (existing.body() == null ? 0 : existing.body().length());
        if (growth > 0) {
            requireRoom(growth, currentUser.current());
        }
        return changeLog.record("Notes : modification de la page « " + existing.title() + " »", () -> {
            CurrentUser u = currentUser.current();
            Timestamp now = Timestamp.valueOf(LocalDateTime.now(PARIS).withNano(0));
            jdbc.update("UPDATE note_pages SET section_id = ?, parent_page_id = ?, title = ?, body = ?, display_order = ?, updated_at = ?, "
                            + "updated_by = ?, updated_by_username = ? WHERE id = ?",
                    targetSection, parentPageId, title, body, order, now, u.displayName(), u.username(), id);
            if (sectionChanged) {
                for (long childId : collectDescendantIds(id)) {
                    jdbc.update("UPDATE note_pages SET section_id = ? WHERE id = ?", targetSection, childId);
                }
            }
            return pageById(id);
        });
    }

    /**
     * Glisser-déposer d'une page : les pages citées deviennent, dans cet ordre, les pages du niveau indiqué. Une page
     * venue d'un autre niveau y est déplacée avec ses sous-pages ; elle ne peut pas aller sous l'une d'elles.
     */
    public List<NoteSectionDto> reorderPages(PageOrderPayload payload) {
        if (payload == null || payload.sectionId() == null || payload.pageIds() == null || payload.pageIds().isEmpty()
                || payload.pageIds().contains(null) || new HashSet<>(payload.pageIds()).size() != payload.pageIds().size()) {
            throw new IllegalArgumentException("Ordre des pages incorrect");
        }
        long sectionId = payload.sectionId();
        Long parentPageId = payload.parentPageId();
        String secName = sectionName(sectionId);
        if (parentPageId != null && payload.pageIds().contains(parentPageId)) {
            throw new IllegalArgumentException("Une page ne peut pas être sa propre sous-page");
        }
        for (long id : payload.pageIds()) {
            NotePageDto page = pageById(id);
            if (page.sectionId() != sectionId) {
                throw new IllegalArgumentException("Les pages doivent appartenir à la même section");
            }
            if (parentPageId != null && !parentPageId.equals(page.parentPageId())) {
                validateParentPage(id, sectionId, parentPageId);
            }
        }
        changeLog.record("Notes : nouvel ordre des pages (" + secName + ")", () -> {
            for (int i = 0; i < payload.pageIds().size(); i++) {
                jdbc.update("UPDATE note_pages SET parent_page_id = ?, display_order = ? WHERE id = ?",
                        parentPageId, i + 1, payload.pageIds().get(i));
            }
            return null;
        });
        return listAll();
    }

    public void deletePage(long id) {
        NotePageDto existing = pageById(id);
        List<Long> descendants = collectDescendantIds(id);
        String label = descendants.isEmpty()
                ? "Notes : suppression de la page « " + existing.title() + " »"
                : "Notes : suppression de la page « " + existing.title() + " » et de ses sous-pages";
        changeLog.record(label, () -> {
            for (int i = descendants.size() - 1; i >= 0; i--) {
                jdbc.update("DELETE FROM note_pages WHERE id = ?", descendants.get(i));
            }
            return jdbc.update("DELETE FROM note_pages WHERE id = ?", id);
        });
    }

    private void validateParentPage(Long pageId, long sectionId, long parentPageId) {
        if (pageId != null && pageId == parentPageId) {
            throw new IllegalArgumentException("Une page ne peut pas être sa propre sous-page");
        }
        NotePageDto parent = pageById(parentPageId);
        if (parent.sectionId() != sectionId) {
            throw new IllegalArgumentException("La page parente doit appartenir à la même section");
        }
        if (pageId != null && collectDescendantIds(pageId).contains(parentPageId)) {
            throw new IllegalArgumentException("Impossible de déplacer une page sous l'une de ses propres sous-pages");
        }
    }

    private List<Long> collectDescendantIds(long rootId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, parent_page_id FROM note_pages");
        Map<Long, List<Long>> childrenByParent = new HashMap<>();
        for (Map<String, Object> r : rows) {
            Object parentObj = r.get("parent_page_id");
            if (parentObj instanceof Number p) {
                long childId = ((Number) r.get("id")).longValue();
                childrenByParent.computeIfAbsent(p.longValue(), k -> new ArrayList<>()).add(childId);
            }
        }
        List<Long> descendants = new ArrayList<>();
        Deque<Long> queue = new ArrayDeque<>(childrenByParent.getOrDefault(rootId, List.of()));
        Set<Long> visited = new HashSet<>();
        visited.add(rootId);
        while (!queue.isEmpty()) {
            long curr = queue.removeFirst();
            if (visited.add(curr)) {
                descendants.add(curr);
                queue.addAll(childrenByParent.getOrDefault(curr, List.of()));
            }
        }
        return descendants;
    }

    private NoteSectionDto sectionById(long id) {
        return listAll().stream()
                .filter(s -> s.id() == id)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Section introuvable : " + id));
    }

    private String sectionName(long id) {
        List<String> names = jdbc.queryForList("SELECT name FROM note_sections WHERE id = ?", String.class, id);
        if (names.isEmpty()) {
            throw new IllegalArgumentException("Section introuvable : " + id);
        }
        return names.get(0);
    }

    private NotePageDto pageById(long id) {
        List<NotePageDto> rows = jdbc.query(
                "SELECT id, section_id, parent_page_id, title, body, display_order, updated_at, updated_by FROM note_pages WHERE id = ?",
                (rs, i) -> new NotePageDto(
                        rs.getLong("id"),
                        rs.getLong("section_id"),
                        (Long) rs.getObject("parent_page_id", Long.class),
                        rs.getString("title"),
                        rs.getString("body") == null ? "" : rs.getString("body"),
                        rs.getInt("display_order"),
                        rs.getTimestamp("updated_at") == null ? null : rs.getTimestamp("updated_at").toLocalDateTime().toString(),
                        rs.getString("updated_by")),
                id);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Page introuvable : " + id);
        }
        return rows.get(0);
    }

    private int nextOrder(String table, Long sectionId) {
        Integer max = sectionId == null
                ? jdbc.queryForObject("SELECT COALESCE(MAX(display_order), 0) FROM " + table, Integer.class)
                : jdbc.queryForObject("SELECT COALESCE(MAX(display_order), 0) FROM " + table + " WHERE section_id = ?", Integer.class, sectionId);
        return (max == null ? 0 : max) + 1;
    }

    private static String requireText(String raw, String field, int maxLength) {
        String s = raw == null ? "" : raw.strip();
        if (s.isEmpty()) {
            throw new IllegalArgumentException(field + " obligatoire");
        }
        if (s.length() > maxLength) {
            throw new IllegalArgumentException(field + " trop long (maximum " + maxLength + " caractères)");
        }
        return s;
    }

    private static String normalizeBody(String raw) {
        if (raw == null) {
            return "";
        }
        if (raw.length() > MAX_PAGE_BODY) {
            throw new IllegalArgumentException("Contenu de la page trop volumineux (maximum " + MAX_PAGE_BODY + " caractères)");
        }
        String sanitized = NoteHtmlSanitizer.sanitize(raw);
        if (sanitized.length() > MAX_PAGE_BODY) {
            throw new IllegalArgumentException("Contenu de la page trop volumineux (maximum " + MAX_PAGE_BODY + " caractères)");
        }
        return sanitized;
    }

    private static String normalizeColor(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_COLOR;
        }
        String c = raw.strip().toLowerCase(Locale.ROOT);
        if (c.matches("#[0-9a-f]{6}")) {
            return c;
        }
        return DEFAULT_COLOR;
    }
}
