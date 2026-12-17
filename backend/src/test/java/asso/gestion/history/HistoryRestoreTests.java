package asso.gestion.history;

import asso.gestion.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class HistoryRestoreTests {

    private static final String RESTORE = "/api/changes/restore";
    private static final String PREVIEW = RESTORE + "/preview";
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private final LocalDateTime at = LocalDateTime.now(PARIS).minusDays(1).withHour(10).withNano(0);

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private ChangeLogService history;

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    private MockHttpServletRequestBuilder request(String path, LocalDateTime target, String token, boolean confirm) {
        return post(path).with(csrf()).contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("at", target, "token", token, "confirm", confirm)));
    }

    private JsonNode ok(MockHttpServletRequestBuilder request) throws Exception {
        return json.readTree(mvc.perform(request.with(admin())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode preview() throws Exception {
        return ok(request(PREVIEW, at, "", false));
    }

    private MockHttpServletRequestBuilder apply(String token) {
        return request(RESTORE, at, token, true).with(admin());
    }

    private long lastId() {
        return jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class);
    }

    private long create(String title) throws Exception {
        ok(post("/api/todos").with(csrf()).contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("title", title, "comment", "Commentaire"))));
        return jdbc.queryForObject("SELECT id FROM todo_items WHERE title = ?", Long.class, title);
    }

    private List<Map<String, Object>> state() {
        return jdbc.queryForList("SELECT t.*, c.id AS comment_id, c.body FROM todo_items t "
                + "LEFT JOIN comments c ON c.todo_id = t.id ORDER BY t.id, c.id");
    }

    @Test
    void replaysEveryChangeBackwardsIncludingUndosThenUndoesTheWholeRestoration() throws Exception {
        long edited = create("Conservé");
        long removed = create("Supprimé");
        long creation = lastId();
        var then = state();
        jdbc.update("UPDATE change_log SET created_at = ?", Timestamp.from(at.atZone(PARIS).toInstant()));

        ok(post("/api/changes/" + creation + "/undo").with(csrf()));
        long undo = lastId();
        for (String title : List.of("Intermédiaire", "Final")) {
            ok(put("/api/todos/" + edited).with(csrf()).contentType(APPLICATION_JSON)
                    .content(json.writeValueAsString(Map.of("title", title))));
        }
        create("Nouveau");
        long newEntry = lastId();
        create("Déjà annulé");
        long cancelled = lastId();
        ok(post("/api/changes/" + cancelled + "/undo").with(csrf()));
        long cancellation = lastId();
        jdbc.update("INSERT INTO change_log (created_at, username, label) VALUES (?, 'autre', 'Mention')",
                Timestamp.valueOf(LocalDateTime.now()));
        var now = state();
        long latest = lastId();

        JsonNode preview = preview();
        assertEquals(6, preview.get("actions").asInt());
        assertEquals(1, preview.get("mentions").asInt());
        assertEquals(2, preview.get("inserts").asInt());
        assertEquals(1, preview.get("updates").asInt());
        assertEquals(2, preview.get("deletes").asInt());
        assertEquals(now, state());
        assertEquals(latest, lastId(), "l'aperçu n'écrit rien");
        String token = preview.get("token").asText();
        mvc.perform(request(RESTORE, at, token, false).with(admin())).andExpect(status().isBadRequest());
        mvc.perform(apply("")).andExpect(status().isBadRequest());
        mvc.perform(request(RESTORE, at.minusMinutes(1), token, true).with(admin())).andExpect(status().isConflict());
        assertEquals(now, state());

        long restoration = ok(apply(token)).get("id").asLong();
        assertEquals(then, state());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM comments WHERE todo_id = ?", Integer.class, removed));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE id > ?", Integer.class, latest));
        assertEquals(undo, revertedBy(creation));
        assertEquals(cancellation, revertedBy(cancelled), "le lien de l'annulation d'origine est conservé");
        assertEquals(restoration, revertedBy(undo));
        assertEquals(restoration, revertedBy(newEntry));
        mvc.perform(apply(token)).andExpect(status().isConflict());
        mvc.perform(post("/api/changes/" + newEntry + "/undo").with(csrf()).with(admin())).andExpect(status().isConflict());
        mvc.perform(post("/api/my-changes/" + restoration + "/undo").with(csrf()).with(admin()))
                .andExpect(status().isBadRequest());
        assertEquals(then, state());
        JsonNode again = preview();
        assertEquals(0, again.get("inserts").asInt() + again.get("updates").asInt() + again.get("deletes").asInt());
        mvc.perform(apply(again.get("token").asText())).andExpect(status().isBadRequest());
        ok(post("/api/changes/" + restoration + "/undo").with(csrf()));
        assertEquals(now, state(), "une seule annulation rétablit tout le groupe");
        long ungrouped = lastId();
        assertNull(jdbc.queryForObject("SELECT reverted_by_id FROM change_log WHERE id = ?", Long.class, newEntry));
        assertEquals(cancellation, revertedBy(cancelled));
        ok(post("/api/changes/" + ungrouped + "/undo").with(csrf()));
        assertEquals(then, state());
        assertEquals(lastId(), revertedBy(newEntry));
        assertEquals(cancellation, revertedBy(cancelled));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"MEMBRE", "BUREAU", "ADMIN"})
    void undoRestorationCanReuseANameReleasedByALaterRow() throws Exception {
        jdbc.update("INSERT INTO stock_categories (name) VALUES ('Premier'), ('Deuxième')");
        history.record("Renommage", () -> jdbc.update("UPDATE stock_categories SET name = 'Troisième' WHERE name = 'Deuxième'"));
        history.record("Renommage", () -> jdbc.update("UPDATE stock_categories SET name = 'Deuxième' WHERE name = 'Premier'"));
        long restoration = ok(apply(preview().get("token").asText())).get("id").asLong();
        assertEquals(List.of("Premier", "Deuxième"), jdbc.queryForList("SELECT name FROM stock_categories ORDER BY id", String.class));
        ok(post("/api/changes/" + restoration + "/undo").with(csrf()));
        assertEquals(List.of("Deuxième", "Troisième"), jdbc.queryForList("SELECT name FROM stock_categories ORDER BY id", String.class));
    }

    @Test
    void restoredIdsStayReservedWhenAnImportResetsTheCounters() throws Exception {
        long previous = create("Ancienne action");
        jdbc.update("UPDATE change_log SET created_at = ?", Timestamp.from(at.atZone(PARIS).toInstant()));
        mvc.perform(delete("/api/todos/" + previous).with(admin()).with(csrf())).andExpect(status().isNoContent());
        var file = ok(post("/api/backup/export").with(csrf()));
        ok(post("/api/backup/import").with(csrf()).contentType(APPLICATION_JSON).content(file.toString()));
        ok(apply(preview().get("token").asText()));
        assertTrue(create("Action suivante") > previous);
        assertEquals(2, state().size());
    }

    private long revertedBy(long id) {
        return jdbc.queryForObject("SELECT reverted_by_id FROM change_log WHERE id = ?", Long.class, id);
    }

    @Test
    void restoresPreProgressTodosWithoutOverwritingANewerStatus() throws Exception {
        long id = create("Avant");
        jdbc.update("UPDATE change_log SET created_at = ?", Timestamp.from(at.atZone(PARIS).toInstant()));
        ok(put("/api/todos/" + id).with(csrf()).contentType(APPLICATION_JSON).content("{\"title\":\"Après\"}"));
        long change = lastId();
        for (String column : List.of("before_json", "after_json")) {
            ObjectNode old = (ObjectNode) json.readTree(jdbc.queryForObject("SELECT " + column
                    + " FROM change_log_row WHERE change_id = ? AND table_name = 'todo_items'", String.class, change));
            old.remove("in_progress");
            jdbc.update("UPDATE change_log_row SET " + column + " = ? WHERE change_id = ? AND table_name = 'todo_items'",
                    json.writeValueAsString(old), change);
        }
        String token = preview().get("token").asText();
        jdbc.update("UPDATE todo_items SET in_progress = TRUE WHERE id = ?", id);
        mvc.perform(apply(token)).andExpect(status().isConflict());
        jdbc.update("UPDATE todo_items SET in_progress = FALSE WHERE id = ?", id);
        ok(apply(preview().get("token").asText()));
        assertEquals("Avant", jdbc.queryForObject("SELECT title FROM todo_items WHERE id = ? AND in_progress = FALSE",
                String.class, id));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"MEMBRE", "BUREAU", "ADMIN"})
    void keepsMovedChildrenAndRefusesToCascadeOutsideHistory() throws Exception {
        long section = jdbc.queryForObject("SELECT MIN(id) FROM note_sections", Long.class);
        jdbc.update("INSERT INTO note_pages (section_id, title) VALUES (?, 'Page à déplacer')", section);
        history.record("Création de la section", () -> jdbc.update("INSERT INTO note_sections (name) VALUES ('Nouvelle')"));
        long added = jdbc.queryForObject("SELECT id FROM note_sections WHERE name = 'Nouvelle'", Long.class);
        history.record("Déplacement", () -> jdbc.update("UPDATE note_pages SET section_id = ? WHERE title = 'Page à déplacer'", added));
        history.record("Nouveau message", () -> jdbc.update("INSERT INTO user_messages (title) VALUES ('Test de fermeture')"));
        long message = jdbc.queryForObject("SELECT id FROM user_messages WHERE title = 'Test de fermeture'", Long.class);
        jdbc.update("INSERT INTO user_message_dismissals (message_id, username, kind) VALUES (?, 'autre', 'PIN')", message);
        mvc.perform(request(PREVIEW, at, "", false).with(admin())).andExpect(status().isConflict());
        assertEquals(1, jdbc.update("DELETE FROM user_message_dismissals WHERE message_id = ?", message));
        long restoration = ok(apply(preview().get("token").asText())).get("id").asLong();
        assertEquals(section, jdbc.queryForObject("SELECT section_id FROM note_pages WHERE title = 'Page à déplacer'", Long.class));
        ok(post("/api/changes/" + restoration + "/undo").with(csrf()));
        assertEquals(added, jdbc.queryForObject("SELECT section_id FROM note_pages WHERE title = 'Page à déplacer'", Long.class));
    }

    @Test
    void refusesStalePreviewAndNeverErasesUntrackedEditsOrChildren() throws Exception {
        long first = create("Première étape");
        String token = preview().get("token").asText();
        create("Une autre étape");
        mvc.perform(apply(token)).andExpect(status().isConflict());
        token = preview().get("token").asText();
        long latest = lastId();
        jdbc.update("UPDATE todo_items SET title = 'Autre valeur' WHERE id = ?", first);
        var now = state();
        mvc.perform(apply(token)).andExpect(status().isConflict());
        mvc.perform(request(PREVIEW, at, "", false).with(admin())).andExpect(status().isConflict());
        assertEquals(now, state());
        jdbc.update("UPDATE todo_items SET title = 'Première étape' WHERE id = ?", first);
        jdbc.update("INSERT INTO comments (todo_id, body, created_at) VALUES (?, 'Autre commentaire', CURRENT_TIMESTAMP)", first);
        now = state();
        mvc.perform(request(PREVIEW, at, "", false).with(admin())).andExpect(status().isConflict());
        assertEquals(now, state());
        assertEquals(latest, lastId());
    }

    @Test
    @WithMockUser(username = "admin", roles = {"MEMBRE", "BUREAU", "ADMIN"})
    void constraintConflictRollsBackEarlierDeletesAndTheJournal() throws Exception {
        jdbc.update("INSERT INTO stock_categories (name) VALUES ('Déjà pris')");
        history.record("Retrait de la catégorie", () -> jdbc.update("DELETE FROM stock_categories WHERE name = 'Déjà pris'"));
        jdbc.update("INSERT INTO stock_categories (name) VALUES ('Déjà pris')");
        create("Ne doit pas disparaître");
        long latest = lastId();
        var now = state();
        mvc.perform(apply(preview().get("token").asText())).andExpect(status().isConflict());
        assertEquals(now, state());
        assertEquals(latest, lastId());
        assertNull(jdbc.queryForObject("SELECT reverted_by_id FROM change_log WHERE id = ?", Long.class, latest));
    }

    @Test
    void requiresAdminCsrfAndACompleteRetainedPeriod() throws Exception {
        LocalDateTime thirtyDays = LocalDateTime.now(PARIS).minusDays(30).withNano(0);
        assertEquals(0, ok(request(PREVIEW, thirtyDays, "", false)).get("actions").asInt());
        // L'écran demande l'heure de Paris, mais un serveur lancé en UTC écrit son heure locale dans le journal.
        LocalDateTime winter = LocalDateTime.of(2026, 1, 15, 12, 30);
        LocalDateTime summer = winter.plusMonths(6);
        assertEquals(winter.minusHours(1), ChangeLogService.journalTime(winter, ZoneOffset.UTC));
        assertEquals(summer.minusHours(2), ChangeLogService.journalTime(summer, ZoneOffset.UTC));
        assertThrows(IllegalArgumentException.class,
                () -> ChangeLogService.journalTime(LocalDateTime.of(2026, 10, 25, 2, 30), ZoneOffset.UTC));
        assertThrows(IllegalArgumentException.class,
                () -> ChangeLogService.journalTime(LocalDateTime.of(2026, 3, 29, 2, 30), ZoneOffset.UTC));
        for (String path : List.of(PREVIEW, RESTORE)) {
            mvc.perform(request(path, at, "x", true)).andExpect(status().isUnauthorized());
            mvc.perform(post(path).with(admin()).contentType(APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
            mvc.perform(request(path, at, "x", true).with(user("membre").roles("MEMBRE"))).andExpect(status().isForbidden());
            mvc.perform(request(path, at, "x", true).with(user("bureau").roles("MEMBRE", "BUREAU")))
                    .andExpect(status().isForbidden());
            mvc.perform(request(path, at, "x", true).with(user("admin").authorities(
                    new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.VIEW_AS_PREFIX + "autre\nAutre"))))
                    .andExpect(status().isForbidden());
            mvc.perform(request(path, at.minusDays(30), "x", true).with(admin())).andExpect(status().isBadRequest());
            mvc.perform(request(path, at.plusDays(2), "x", true).with(admin())).andExpect(status().isBadRequest());
        }
        jdbc.batchUpdate("INSERT INTO change_log (created_at, username, label) VALUES (?, 'autre', 'Mention')",
                IntStream.range(0, ChangeLogService.HARD_MAX_ENTRIES_PER_USER)
                        .mapToObj(i -> new Object[]{Timestamp.from(at.plusHours(1).atZone(PARIS).toInstant())}).toList());
        mvc.perform(request(PREVIEW, at, "", false).with(admin())).andExpect(status().isConflict());
        assertEquals(0, ok(request(PREVIEW, at.plusHours(1), "", false)).get("actions").asInt());
    }
}
