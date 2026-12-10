package asso.gestion.setup;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import asso.gestion.setup.FirstStart.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code ORG_START_EMPTY=true} au tout premier démarrage sur une base neuve : les données d'exemple de l'association
 * d'origine sont retirées, le paramétrage reste, la saison en cours existe et l'application s'utilise normalement.
 */
@SpringBootTest(properties = "asso.org.start-empty=true")
@ActiveProfiles("test")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class FirstStartEmptyTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private FirstStart firstStart;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    private Map<String, Integer> rows() {
        Map<String, Integer> rows = new LinkedHashMap<>();
        for (String table : MigrationData.tables(jdbc)) {
            int count = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
            if (count > 0) {
                rows.put(table, count);
            }
        }
        return rows;
    }

    private JsonNode read(String url, RequestPostProcessor who) throws Exception {
        return json.readTree(mvc.perform(get(url).with(who)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private JsonNode create(String url, RequestPostProcessor who, String body) throws Exception {
        return json.readTree(mvc.perform(post(url).with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    @Test
    void aNewBaseStartsEmptyAndUsable(CapturedOutput output) throws Exception {
        // (a) Le socle nécessaire, le paramétrage et la saison en cours, vide
        assertEquals(Map.of("seasons", 1, "admin_categories", 4, "app_settings", 5, "chat_conversations", 1,
                "gym_activities", 1, "festival_admin_categories", 2), rows());
        LocalDate today = LocalDate.now(ZoneId.of("Europe/Paris"));
        int year = today.getMonthValue() >= 8 ? today.getYear() : today.getYear() - 1;
        assertEquals(year, jdbc.queryForObject("SELECT start_year FROM seasons", Integer.class));
        assertEquals(List.of("Contacts", "Administratif", "IT", "Gestion association"),
                jdbc.queryForList("SELECT name FROM admin_categories ORDER BY display_order", String.class));
        assertEquals(List.of("Contacts", "Administratif"),
                jdbc.queryForList("SELECT name FROM festival_admin_categories ORDER BY display_order", String.class));
        assertEquals(List.of("fdf_alert_pct=75", "fdf_warn_pct=85", "members_alert_pct=50", "members_warn_pct=75"),
                jdbc.queryForList("SELECT setting_key || '=' || setting_value FROM app_settings "
                        + "WHERE setting_key <> 'first_start' ORDER BY setting_key", String.class));
        assertEquals("GENERAL", jdbc.queryForObject("SELECT kind FROM chat_conversations", String.class));
        String marker = jdbc.queryForObject("SELECT setting_value FROM app_settings WHERE setting_key = 'first_start'", String.class);
        assertTrue(marker.startsWith("emptied "), marker);
        assertTrue(output.getAll().contains("ORG_START_EMPTY=true : base neuve vidée de ses données d'exemple (279 ligne(s) retirée(s), saison "
                + year + "–" + (year + 1) + " créée)"), "message journalisé");

        // L'application s'ouvre : saison en cours modifiable, écrans vides, réglages par défaut
        JsonNode seasons = read("/api/seasons", membre());
        assertEquals(1, seasons.size());
        assertTrue(seasons.get(0).get("current").asBoolean() && seasons.get(0).get("editable").asBoolean());
        JsonNode dashboard = read("/api/dashboard", membre());
        assertEquals(year + "–" + (year + 1), dashboard.get("season").get("label").asText());
        assertEquals(0, dashboard.get("events").size());
        assertEquals(0, dashboard.get("tasks").size());
        assertEquals(0, dashboard.get("memberMatrix").get("rows").size());
        assertEquals(0, dashboard.get("adminAccounts").size());
        JsonNode settings = read("/api/settings", membre());
        assertEquals(75, settings.get("membersWarnPct").asInt());
        assertFalse(settings.toString().contains("emptied"), "le marqueur n'est pas un réglage");
        for (String url : List.of("/api/todos", "/api/notes", "/api/stocks", "/api/polls", "/api/cr-links", "/api/adherents",
                "/api/messages/active", "/api/messages/inbox", "/api/admin-accounts", "/api/admin-categories", "/api/me/tasks",
                "/api/chat/conversations", "/api/photos", "/api/gym")) {
            String body = mvc.perform(get(url).with(bureau())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertFalse(body.contains("banque.example") || body.contains("IDENTIFIANT-EXEMPLE") || body.contains("Bienvenue dans le bloc-notes"),
                    url + " : " + body);
        }
        assertEquals(1, read("/api/chat/conversations", membre()).size(), "le fil commun de la messagerie existe");
        assertEquals(4, read("/api/admin-categories", membre()).size());

        // Parcours minimal : le bureau crée une activité, une tâche, un membre, une entrée administrative, une note
        mvc.perform(post("/api/events?template=aucun").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Régate\"}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/events?template=aucun").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Régate\"}")).andExpect(status().isForbidden());
        LocalDate dayJ = LocalDate.of(year + 1, 5, 15);
        long event = create("/api/events?template=aucun", bureau(), "{\"name\":\"Régate de printemps\",\"dateJ\":\"" + dayJ + "\"}").get("id").asLong();
        create("/api/tasks", bureau(), json.writeValueAsString(Map.of("eventId", event, "description", "Réserver le ponton",
                "offsetValue", 2, "offsetUnit", "semaines")));
        create("/api/members", bureau(), "{\"name\":\"Camille Durand\"}");
        create("/api/admin-accounts", bureau(), "{\"name\":\"Assurance du club\"}");
        long section = create("/api/notes/sections", bureau(), "{\"name\":\"Général\"}").get("id").asLong();
        create("/api/notes/pages", bureau(), json.writeValueAsString(Map.of("sectionId", section, "title", "Bienvenue", "body", "<p>Bonjour</p>")));
        dashboard = read("/api/dashboard", membre());
        assertEquals("Régate de printemps", dashboard.get("events").get(0).get("name").asText());
        assertEquals("Réserver le ponton", dashboard.get("tasks").get(0).get("description").asText());
        assertEquals("Camille Durand", dashboard.get("memberMatrix").get("rows").get(0).get("name").asText());
        assertEquals("Assurance du club", dashboard.get("adminAccounts").get(0).get("name").asText());

        // L'Historique ne contient que ces créations : le vidage n'y figure pas
        JsonNode changes = read("/api/changes", admin());
        assertEquals(6, changes.size());
        assertFalse(changes.toString().contains("first_start") || changes.toString().contains("exemple"), changes.toString());

        // La sauvegarde ignore le marqueur, et s'importe ensuite normalement
        String exported = mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertFalse(exported.contains("first_start"));
        jdbc.update("DELETE FROM planning_tasks");
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(exported))
                .andExpect(status().isOk());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM planning_tasks", Integer.class));
        assertEquals(marker, jdbc.queryForObject("SELECT setting_value FROM app_settings WHERE setting_key = 'first_start'", String.class));

        // Démarrage suivant, la variable toujours à true : plus aucun effet, les données créées restent
        Map<String, Integer> before = rows();
        assertEquals(Outcome.ALREADY_IN_SERVICE, firstStart.run(true).outcome());
        firstStart.afterSingletonsInstantiated();
        assertEquals(before, rows());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM association_events", Integer.class));

        // Le marqueur vient à manquer (retour à la version précédente puis import : elle remplace tous les réglages) alors
        // que la variable est restée à true : la base vidée puis utilisée n'est plus une base neuve, rien n'est supprimé
        jdbc.update("DELETE FROM app_settings WHERE setting_key = 'first_start'");
        firstStart.afterSingletonsInstantiated();
        String again = jdbc.queryForObject("SELECT setting_value FROM app_settings WHERE setting_key = 'first_start'", String.class);
        assertTrue(again.startsWith("refused "), again);
        assertEquals(before, rows(), "rien n'est supprimé");
        assertTrue(output.getAll().contains("ORG_START_EMPTY=true ignoré, aucune donnée n'a été supprimée : cette base n'est pas neuve ("),
                "refus journalisé");
        assertFalse(output.getAll().contains("Camille") || output.getAll().contains("Régate"), "aucune donnée dans le journal");

        // Même sans aucune trace d'usage (comptes, Historique et données créées retirés à la main), une base déjà vidée
        // ne repasse pas pour neuve : les données d'exemple n'y sont plus
        for (String table : List.of("change_log_row", "change_log", "chat_members", "member_activity", "note_pages", "note_sections",
                "admin_accounts", "members", "planning_tasks", "association_events")) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("DELETE FROM app_settings WHERE setting_key = 'first_start'");
        Map<String, Integer> emptied = rows();
        assertEquals(Map.of("seasons", 1, "admin_categories", 4, "app_settings", 4, "chat_conversations", 1,
                "gym_activities", 1, "festival_admin_categories", 2), emptied);
        FirstStart.Result unused = firstStart.run(true);
        assertEquals(Outcome.REFUSED, unused.outcome());
        assertTrue(unused.detail().startsWith("admin_accounts : 0 ligne(s) au lieu de 18 ; association_events : 0 ligne(s) au lieu de 13"),
                unused.detail());
        emptied.merge("app_settings", 1, Integer::sum);
        assertEquals(emptied, rows(), "le socle nécessaire, la saison en cours et le paramétrage restent");
    }
}
