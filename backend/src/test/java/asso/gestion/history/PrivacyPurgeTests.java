package asso.gestion.history;

import asso.gestion.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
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

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class PrivacyPurgeTests {

    private static final String PATH = "/api/admin/privacy-purge";
    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private ChangeLogService history;

    @TestConfiguration
    static class Config {
        @Bean
        Clock clock() {
            // 1er août à minuit à Paris : la saison 2000–2001 est close depuis trois années pleines.
            return Clock.fixed(Instant.parse("2004-07-31T22:00:00Z"), ZoneOffset.UTC);
        }
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    private JsonNode ok(MockHttpServletRequestBuilder request) throws Exception {
        return json.readTree(mvc.perform(request.with(admin())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
    }

    private MockHttpServletRequestBuilder purge(boolean confirm, String... tokens) {
        return post(PATH).contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("confirm", confirm, "tokens", tokens)));
    }

    private String restorePreview(LocalDateTime at) throws Exception {
        return ok(post("/api/changes/restore/preview").with(csrf()).contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("at", at)))).get("token").asText();
    }

    private MockHttpServletRequestBuilder restore(LocalDateTime at, String token) {
        return post("/api/changes/restore").with(csrf()).contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("at", at, "token", token, "confirm", true)));
    }

    private JsonNode proposal(JsonNode rows, String name) {
        return rows.valueStream().filter(row -> name.equals(row.get("name").asText())).findFirst()
                .orElseThrow(() -> new AssertionError("Fiche absente de l'aperçu : " + name));
    }

    private void seed() {
        jdbc.update("INSERT INTO seasons (id, start_year) VALUES (41, 2000), (42, 2001)");
        jdbc.update("""
                INSERT INTO adherents (id, season_id, last_name, email, fee_paid, fee_amount) VALUES
                (7, 41, 'Exemple', 'avant@association.example', TRUE, 15),
                (8, 41, 'Épargné', 'garder@association.example', FALSE, NULL),
                (9, 42, 'Exemple', 'récent@association.example', FALSE, NULL),
                (10, 41, 'Rien à effacer', NULL, TRUE, 18)
                """);
    }

    @Test
    @WithMockUser(username = "admin", roles = {"MEMBRE", "BUREAU", "ADMIN"})
    void clearsOnlyReviewedFieldsIncludingBothSidesOfHistoryAndKeepsPayments() throws Exception {
        seed();
        jdbc.update("INSERT INTO gym_activities (id, name, name_key, active) VALUES (51, 'Danse', 'danse', FALSE)");
        jdbc.update("""
                INSERT INTO gym_participants (id, season_id, last_name, birth_date, address, city, registration_form,
                    medical_certificate, certificate_date, fee_due, insurance_amount)
                VALUES (7, 41, 'Sport', '1988-03-03', 'Rue fictive', 'Ville fictive', TRUE, TRUE, '2000-10-10', 90, 5)
                """);
        jdbc.update("INSERT INTO gym_payments (participant_id, amount, mode) VALUES (7, 40, 'CHEQUE')");
        jdbc.update("INSERT INTO gym_activity_participants (id, activity_id, season_id, last_name, phone) "
                + "VALUES (7, 51, 41, 'Atelier', '0102030405')");
        history.record("Inscription", () -> {
            jdbc.update("UPDATE adherents SET email = 'nouveau@association.example', phone = '0504030201', "
                    + "comment = 'Ne pas garder', fee_amount = 25 WHERE id = 7");
            jdbc.update("UPDATE gym_participants SET comment = 'Note privée' WHERE id = 7");
            jdbc.update("UPDATE gym_activity_participants SET phone = NULL WHERE id = 7");
        });
        long change = jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class);

        JsonNode rows = ok(get(PATH));
        assertEquals(4, rows.size(), rows.toString());
        JsonNode member = proposal(rows, "Exemple");
        assertEquals("2000–2001", member.get("season").asText());
        assertTrue(member.get("categories").toString().contains("Commentaire"));
        JsonNode gym = proposal(rows, "Sport");
        assertEquals("Gym", gym.get("activity").asText());
        JsonNode dance = proposal(rows, "Atelier");
        assertEquals("Danse", dance.get("activity").asText());
        assertTrue(dance.get("historyOnly").asBoolean());
        String[] privateValues = {"@association.example", "0102030405", "0504030201", "1988-03-03", "2000-10-10",
                "fictive", "Ne pas garder", "Note privée"};
        for (String value : privateValues) assertFalse(rows.toString().contains(value));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM change_log", Integer.class));
        assertEquals("nouveau@association.example", jdbc.queryForObject("SELECT email FROM adherents WHERE id = 7", String.class));

        String[] selection = {member.get("token").asText(), gym.get("token").asText(), dance.get("token").asText()};
        assertEquals(3, ok(purge(true, selection).with(csrf())).get("purged").asInt());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM adherents WHERE id = 7 AND last_name = 'Exemple' "
                + "AND email IS NULL AND phone IS NULL AND comment IS NULL AND fee_paid AND fee_amount = 25", Integer.class));
        assertEquals(1, jdbc.queryForObject("""
                SELECT COUNT(*) FROM gym_participants WHERE id = 7 AND last_name = 'Sport' AND registration_form
                  AND birth_date IS NULL AND address IS NULL AND city IS NULL AND comment IS NULL
                  AND NOT medical_certificate AND certificate_date IS NULL AND fee_due = 90 AND insurance_amount = 5
                """, Integer.class));
        assertEquals(40, jdbc.queryForObject("SELECT amount FROM gym_payments WHERE participant_id = 7", Integer.class));
        assertEquals(List.of("garder@association.example", "récent@association.example"),
                jdbc.queryForList("SELECT email FROM adherents WHERE email IS NOT NULL ORDER BY id", String.class));
        String snapshots = jdbc.queryForList("SELECT before_json, after_json FROM change_log_row").toString();
        for (String value : privateValues) assertFalse(snapshots.contains(value), value);
        assertEquals(1, ok(get(PATH)).size());
        long note = jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class);
        String label = jdbc.queryForObject("SELECT label FROM change_log WHERE id = ?", String.class, note);
        assertTrue(label.contains("RGPD") && label.contains("3") && !label.contains("Exemple") && !label.contains("Sport"));
        mvc.perform(post("/api/changes/" + note + "/undo").with(admin()).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(purge(true, selection).with(admin()).with(csrf())).andExpect(status().isConflict());

        ok(post("/api/changes/" + change + "/undo").with(csrf()));
        assertEquals(15, jdbc.queryForObject("SELECT fee_amount FROM adherents WHERE id = 7", Integer.class));
        assertNull(jdbc.queryForObject("SELECT email FROM adherents WHERE id = 7", String.class));
        assertNull(jdbc.queryForObject("SELECT phone FROM gym_activity_participants WHERE id = 7", String.class));
        assertFalse(jdbc.queryForObject("SELECT medical_certificate FROM gym_participants WHERE id = 7", Boolean.class));
        assertEquals(1, ok(get(PATH)).size());
    }

    @Test
    @WithMockUser(username = "admin", roles = {"MEMBRE", "BUREAU", "ADMIN"})
    void handlesAnOldBackupWithoutTheActivityRegisterAndRestoresOnlyNonPurgedFields() throws Exception {
        seed();
        jdbc.update("DELETE FROM gym_activities");
        jdbc.update("INSERT INTO gym_participants (season_id, last_name, phone, fee_due) "
                + "VALUES (41, 'Ancienne', '0102030405', 25)");
        LocalDateTime at = LocalDateTime.now(ZoneId.of("Europe/Paris")).minusDays(1).withHour(10).withNano(0);
        history.record("Changement de cotisation", () ->
                jdbc.update("UPDATE gym_participants SET phone = '0504030201', fee_due = 40 WHERE season_id = 41"));
        String oldPreview = restorePreview(at);

        JsonNode row = proposal(ok(get(PATH)), "Ancienne");
        assertEquals("Gym", row.get("activity").asText());
        ok(purge(true, row.get("token").asText()).with(csrf()));
        mvc.perform(restore(at, oldPreview).with(admin())).andExpect(status().isConflict());
        ok(restore(at, restorePreview(at)));
        assertEquals(25, jdbc.queryForObject("SELECT fee_due FROM gym_participants WHERE season_id = 41", Integer.class));
        assertNull(jdbc.queryForObject("SELECT phone FROM gym_participants WHERE season_id = 41", String.class));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"MEMBRE", "BUREAU", "ADMIN"})
    void undoOfAnEarlierRestorationStillReplaysTheDifferencesLeftAfterPurge() throws Exception {
        seed();
        LocalDateTime at = LocalDateTime.now(ZoneId.of("Europe/Paris")).minusDays(1).withHour(10).withNano(0);
        history.record("Import des données", () -> {
            jdbc.update("UPDATE adherents SET email = 'apres@association.example' WHERE id = 7");
            jdbc.update("UPDATE adherents SET fee_amount = 20 WHERE id = 8");
        });
        long group = ok(restore(at, restorePreview(at))).get("id").asLong();
        assertNull(jdbc.queryForObject("SELECT fee_amount FROM adherents WHERE id = 8", Integer.class));

        ok(purge(true, proposal(ok(get(PATH)), "Exemple").get("token").asText()).with(csrf()));
        JsonNode undo = ok(post("/api/changes/" + group + "/undo").with(csrf()));
        assertEquals(1, undo.get("updates").asInt());
        assertEquals(20, jdbc.queryForObject("SELECT fee_amount FROM adherents WHERE id = 8", Integer.class));
        assertNull(jdbc.queryForObject("SELECT email FROM adherents WHERE id = 7", String.class));
        ok(post("/api/changes/" + undo.get("id").asLong() + "/undo").with(csrf()));
        assertNull(jdbc.queryForObject("SELECT fee_amount FROM adherents WHERE id = 8", Integer.class));
        assertNull(jdbc.queryForObject("SELECT email FROM adherents WHERE id = 7", String.class));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"MEMBRE", "BUREAU", "ADMIN"})
    void preservesTheOtherSeasonOrActivityWhenAnImportReusedTheSameId() throws Exception {
        seed();
        jdbc.update("UPDATE adherents SET season_id = 42 WHERE id = 7");
        jdbc.update("INSERT INTO gym_activities (id, name, name_key) VALUES (51, 'Danse', 'danse'), (52, 'Marche', 'marche')");
        jdbc.update("INSERT INTO gym_activity_participants (id, activity_id, season_id, last_name, phone) "
                + "VALUES (7, 51, 41, 'Atelier', '0102030405')");
        history.record("Import des données", () -> {
            jdbc.update("UPDATE adherents SET season_id = 41, email = 'ancien@association.example' WHERE id = 7");
            jdbc.update("UPDATE gym_activity_participants SET activity_id = 52, phone = '0504030201' WHERE id = 7");
        });
        long change = jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class);

        JsonNode rows = ok(get(PATH));
        assertEquals("Marche", proposal(rows, "Atelier").get("activity").asText());
        ok(purge(true, proposal(rows, "Exemple").get("token").asText(),
                proposal(rows, "Atelier").get("token").asText()).with(csrf()));
        assertNull(jdbc.queryForObject("SELECT email FROM adherents WHERE id = 7", String.class));
        assertNull(jdbc.queryForObject("SELECT phone FROM gym_activity_participants WHERE id = 7", String.class));
        ok(post("/api/changes/" + change + "/undo").with(csrf()));
        assertEquals("avant@association.example", jdbc.queryForObject("SELECT email FROM adherents WHERE id = 7", String.class));
        assertEquals("0102030405", jdbc.queryForObject("SELECT phone FROM gym_activity_participants WHERE id = 7", String.class));
    }

    @Test
    void refusesUnconfirmedStaleOrForeignSelectionsWithoutPartialErasure() throws Exception {
        seed();
        JsonNode rows = ok(get(PATH));
        String first = proposal(rows, "Exemple").get("token").asText();
        String second = proposal(rows, "Épargné").get("token").asText();
        for (var request : List.of(purge(false, first), purge(true), purge(true, first, first))) {
            mvc.perform(request.with(admin()).with(csrf())).andExpect(status().isBadRequest());
        }
        mvc.perform(purge(true, first).with(csrf()).with(user("autre").roles("MEMBRE", "BUREAU", "ADMIN")))
                .andExpect(status().isConflict());
        jdbc.update("UPDATE adherents SET email = 'changement@association.example' WHERE id = 8");
        mvc.perform(purge(true, first, second).with(admin()).with(csrf())).andExpect(status().isConflict());
        assertEquals("changement@association.example", jdbc.queryForObject("SELECT email FROM adherents WHERE id = 8", String.class));
        jdbc.update("INSERT INTO change_log (id, created_at, username, label) VALUES (80, CURRENT_TIMESTAMP, 'admin', 'Modification')");
        jdbc.update("INSERT INTO change_log_row (change_id, table_name, row_id, before_json) VALUES (80, 'adherents', 7, ?)",
                "{\"id\":7,\"season_id\":41,\"email\":\"autre@association.example\"}");
        mvc.perform(purge(true, first).with(admin()).with(csrf())).andExpect(status().isConflict());
        assertEquals("avant@association.example", jdbc.queryForObject("SELECT email FROM adherents WHERE id = 7", String.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM change_log", Integer.class));
    }

    @Test
    void requiresEffectiveAdministratorForPreviewAndConfirmationAndNeverOffersLatestSeason() throws Exception {
        seed();
        String token = proposal(ok(get(PATH)), "Exemple").get("token").asText();
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(purge(true, token).with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(purge(true, token).with(admin())).andExpect(status().isForbidden());
        for (RequestPostProcessor role : List.<RequestPostProcessor>of(user("membre").roles("MEMBRE"),
                user("bureau").roles("MEMBRE", "BUREAU"),
                user("admin").authorities(new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY)),
                user("admin").authorities(new SimpleGrantedAuthority("ROLE_ADMIN"),
                        new SimpleGrantedAuthority(Roles.VIEW_AS_PREFIX + "membre\nMembre")))) {
            mvc.perform(get(PATH).with(role)).andExpect(status().isForbidden());
            mvc.perform(purge(true, token).with(csrf()).with(role)).andExpect(status().isForbidden());
        }
        jdbc.update("UPDATE seasons SET start_year = start_year - 50 WHERE id <> 41");
        assertFalse(ok(get(PATH)).toString().contains("Épargné"), "la saison la plus récente reste modifiable");
        mvc.perform(purge(true, token).with(admin()).with(csrf())).andExpect(status().isConflict());
        assertEquals("avant@association.example", jdbc.queryForObject("SELECT email FROM adherents WHERE id = 7", String.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM change_log", Integer.class));
    }
}
