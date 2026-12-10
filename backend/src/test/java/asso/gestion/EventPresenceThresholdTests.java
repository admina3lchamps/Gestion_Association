package asso.gestion;

import asso.gestion.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class EventPresenceThresholdTests {
    private static final String CUSTOM = """
            {"presenceWarnPct":80,"presenceAlertPct":60}""";
    private static final String INHERITED = """
            {"presenceWarnPct":null,"presenceAlertPct":null}""";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void matrixKeepsIndependentThresholdsAndDistinguishesZeroFromInheritance() throws Exception {
        JsonNode first = event("Atelier");
        long id = first.get("id").longValue();
        long other = event("Rencontre").get("id").longValue();
        JsonNode settings = read(mvc.perform(get("/api/settings").with(member())));

        JsonNode column = read(mvc.perform(thresholds(id, CUSTOM).with(admin()).with(csrf())));
        assertEquals(id, column.get("id").longValue());
        assertEquals("Atelier", column.get("name").stringValue());
        assertEquals(first.get("dateJ"), column.get("dateJ"));
        assertThresholds(column, 80, 60);
        assertThresholds(matrixColumn(id), 80, 60);
        assertThresholds(matrixColumn(other), null, null);

        read(mvc.perform(thresholds(other, """
                {"presenceWarnPct":0,"presenceAlertPct":0}""").with(admin()).with(csrf())));
        assertThresholds(matrixColumn(other), 0, 0);
        assertThresholds(read(mvc.perform(thresholds(other, INHERITED).with(admin()).with(csrf()))), null, null);
        assertThresholds(matrixColumn(other), null, null);
        assertThresholds(matrixColumn(id), 80, 60);
        assertEquals(settings, read(mvc.perform(get("/api/settings").with(member()))));
    }

    @Test
    void rejectsInvalidPairsWithoutChangingTheEventOrHistory() throws Exception {
        long id = event("Atelier").get("id").longValue();
        read(mvc.perform(thresholds(id, CUSTOM).with(admin()).with(csrf())));
        JsonNode lastChange = latestChange();
        for (String invalid : List.of("{}", "[]", "null", """
                {"presenceWarnPct":null}""", """
                {"presenceWarnPct":80}""", """
                {"presenceWarnPct":80,"presenceAlertPct":null}""", """
                {"presenceWarnPct":null,"presenceAlertPct":60}""", """
                {"presenceWarnPct":101,"presenceAlertPct":60}""", """
                {"presenceWarnPct":80,"presenceAlertPct":-1}""", """
                {"presenceWarnPct":60,"presenceAlertPct":80}""", """
                {"presenceWarnPct":80.0,"presenceAlertPct":60}""", """
                {"presenceWarnPct":80,"presenceAlertPct":60.5}""", """
                {"presenceWarnPct":"80","presenceAlertPct":60}""", """
                {"presenceWarnPct":true,"presenceAlertPct":0}""", """
                {"presenceWarnPct":4294967376,"presenceAlertPct":60}""")) {
            mvc.perform(thresholds(id, invalid).with(admin()).with(csrf()))
                    .andExpect(status().isBadRequest());
        }
        assertThresholds(matrixColumn(id), 80, 60);
        assertEquals(lastChange, latestChange());
    }

    @Test
    void showsThresholdsForAnUntrackedEventOnlyInTheFullDashboardList() throws Exception {
        JsonNode event = read(mvc.perform(post("/api/events").param("template", "aucun").with(bureau()).with(csrf())
                .contentType(APPLICATION_JSON).content("""
                        {"name":"Réunion sans suivi","trackAttendance":false}""")));
        long id = event.get("id").longValue();
        assertThresholds(read(mvc.perform(thresholds(id, CUSTOM).with(admin()).with(csrf()))), 80, 60);
        JsonNode dashboard = read(mvc.perform(get("/api/dashboard").with(member())));
        JsonNode untracked = findEvent(dashboard.get("events"), id);
        assertNotNull(untracked, "événement non suivi présent dans la liste complète");
        assertFalse(untracked.get("trackAttendance").booleanValue());
        assertThresholds(untracked, 80, 60);
        assertNull(findEvent(dashboard.get("memberMatrix").get("events"), id));
    }

    @Test
    void enforcesAdminRightsAndExistingEventLockWithoutChangingBureauRoutes() throws Exception {
        long id = event("Atelier").get("id").longValue();
        mvc.perform(thresholds(id, CUSTOM).with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(thresholds(id, CUSTOM).with(member()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(thresholds(id, CUSTOM).with(bureau()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(thresholds(id, CUSTOM).with(admin())).andExpect(status().isForbidden());

        mvc.perform(put("/api/locks/event/{id}", id).with(bureau()).with(csrf())).andExpect(status().isOk());
        mvc.perform(thresholds(id, CUSTOM).with(admin()).with(csrf())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.lockedBy").exists());
        assertThresholds(matrixColumn(id), null, null);
        mvc.perform(delete("/api/locks/event/{id}", id).with(bureau()).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(put("/api/locks/event/{id}", id).with(admin()).with(csrf())).andExpect(status().isOk());
        read(mvc.perform(thresholds(id, CUSTOM).with(admin()).with(csrf())));
        var ownChange = latestChange().get("id").longValue();
        mvc.perform(delete("/api/locks/event/{id}", id).with(admin()).with(csrf())).andExpect(status().isNoContent());

        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/me/view-as").session(session).with(oidcLogin()
                        .idToken(t -> t.claim("preferred_username", "admin@association.example"))
                        .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                                new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY)))
                .with(csrf()).contentType(APPLICATION_JSON).content("{\"profile\":\"BUREAU\"}")).andExpect(status().isOk());
        mvc.perform(thresholds(id, INHERITED).session(session).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/my-changes/{id}/undo", ownChange).session(session).with(csrf()))
                .andExpect(status().isForbidden());

        JsonNode created = read(mvc.perform(post("/api/events").param("template", "aucun").with(bureau())
                .with(csrf()).contentType(APPLICATION_JSON).content("""
                        {"name":"Réunion","presenceWarnPct":100,"presenceAlertPct":99}""")));
        assertThresholds(matrixColumn(created.get("id").longValue()), null, null);
        JsonNode updated = read(mvc.perform(put("/api/events/{id}", id).with(bureau()).with(csrf())
                .contentType(APPLICATION_JSON).content("""
                        {"name":"Atelier renommé","presenceWarnPct":100,"presenceAlertPct":99}""")));
        assertThresholds(updated, 80, 60);
        assertEquals("Atelier renommé", matrixColumn(id).get("name").stringValue());
        assertThresholds(matrixColumn(id), 80, 60);
        JsonNode duplicate = read(mvc.perform(post("/api/events/{id}/duplicate", id).with(bureau()).with(csrf())));
        assertThresholds(matrixColumn(duplicate.get("id").longValue()), null, null);
    }

    @Test
    void bureauCanUndoEventDeletionWithItsSavedThresholds() throws Exception {
        long id = event("Atelier").get("id").longValue();
        read(mvc.perform(thresholds(id, CUSTOM).with(admin()).with(csrf())));

        mvc.perform(delete("/api/events/{id}", id).with(bureau()).with(csrf()))
                .andExpect(status().isNoContent());
        long deletion = latestChange().get("id").longValue();
        mvc.perform(post("/api/my-changes/{id}/undo", deletion).with(bureau()).with(csrf()))
                .andExpect(status().isOk());

        assertThresholds(matrixColumn(id), 80, 60);
    }

    @Test
    void historyCanUndoThresholdChangesAndBackupsWithOrWithoutColumnsRestore() throws Exception {
        long id = event("Atelier").get("id").longValue();
        long oldChange = latestChange().get("id").longValue();
        // Simule une création enregistrée avant l'ajout des deux colonnes.
        String oldAfter = jdbc.queryForObject("SELECT after_json FROM change_log_row WHERE change_id = ? AND table_name = ?",
                String.class, oldChange, "association_events");
        ObjectNode oldRow = (ObjectNode) json.readTree(oldAfter);
        oldRow.remove(List.of("presence_warn_pct", "presence_alert_pct"));
        jdbc.update("UPDATE change_log_row SET after_json = ? WHERE change_id = ? AND table_name = ?",
                oldRow.toString(), oldChange, "association_events");
        assertEquals(oldChange, read(mvc.perform(get("/api/my-changes/last").with(bureau()))).get("id").longValue());

        read(mvc.perform(thresholds(id, CUSTOM).with(admin()).with(csrf())));
        JsonNode change = latestChange();
        assertTrue(change.get("label").stringValue().contains("Atelier"));
        assertEquals(1, change.get("updates").intValue());
        String details = change.get("details").get(0).stringValue();
        assertTrue(details.contains("Seuil orange") && details.contains("Seuil rouge"), details);
        ObjectNode backup = (ObjectNode) read(mvc.perform(post("/api/backup/export").with(admin()).with(csrf())));
        for (JsonNode row : backup.get("tables").get("association_events")) {
            if (row.get("id").longValue() == id) {
                assertEquals(80, row.get("presence_warn_pct").intValue());
                assertEquals(60, row.get("presence_alert_pct").intValue());
            }
        }

        read(mvc.perform(post("/api/changes/{id}/undo", change.get("id").longValue()).with(admin()).with(csrf())));
        assertThresholds(matrixColumn(id), null, null);
        restore(backup);
        assertThresholds(matrixColumn(id), 80, 60);
        read(mvc.perform(post("/api/backup/export").with(admin()).with(csrf())));
        backup.get("tables").get("association_events").forEach(row ->
                ((ObjectNode) row).remove(List.of("presence_warn_pct", "presence_alert_pct")));
        restore(backup);
        assertThresholds(matrixColumn(id), null, null);
    }

    private JsonNode event(String name) throws Exception {
        return read(mvc.perform(post("/api/events").param("template", "aucun").with(bureau()).with(csrf())
                .contentType(APPLICATION_JSON).content(json.writeValueAsString(Map.of("name", name)))));
    }

    private JsonNode latestChange() throws Exception {
        return read(mvc.perform(get("/api/changes").param("limit", "1").with(admin()))).get(0);
    }

    private void restore(JsonNode backup) throws Exception {
        read(mvc.perform(post("/api/backup/import").with(admin()).with(csrf())
                .contentType(APPLICATION_JSON).content(backup.toString())));
    }

    private JsonNode matrixColumn(long id) throws Exception {
        JsonNode matrix = read(mvc.perform(get("/api/dashboard").with(member()))).get("memberMatrix");
        JsonNode column = findEvent(matrix.get("events"), id);
        assertNotNull(column, "Colonne de matrice absente : " + id);
        return column;
    }

    private static JsonNode findEvent(JsonNode events, long id) {
        for (JsonNode event : events) {
            if (event.get("id").longValue() == id) return event;
        }
        return null;
    }

    private static void assertThresholds(JsonNode column, Integer warn, Integer alert) {
        assertThreshold(column, "presenceWarnPct", warn);
        assertThreshold(column, "presenceAlertPct", alert);
    }

    private static void assertThreshold(JsonNode column, String name, Integer expected) {
        JsonNode value = column.get(name);
        assertNotNull(value, name);
        if (expected == null) {
            assertTrue(value.isNull(), name);
        } else {
            assertTrue(value.isIntegralNumber(), name);
            assertEquals(expected.intValue(), value.intValue(), name);
        }
    }

    private JsonNode read(ResultActions result) throws Exception {
        return json.readTree(result.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }

    private static MockHttpServletRequestBuilder thresholds(long id, String body) {
        return put("/api/events/{id}/presence-thresholds", id).contentType(APPLICATION_JSON).content(body);
    }

    private static RequestPostProcessor member() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin@association.example").roles("MEMBRE", "BUREAU", "ADMIN");
    }
}
