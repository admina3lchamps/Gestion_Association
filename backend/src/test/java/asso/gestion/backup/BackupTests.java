package asso.gestion.backup;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import asso.gestion.CleanDatabaseTestConfig;
import asso.gestion.repository.AdminAccountRepository;
import asso.gestion.repository.PlanningTaskRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Export / import de toutes les données : aller-retour, annulation de l'import, ancien format et fichier invalide. */
@SpringBootTest
@ActiveProfiles("test")
@Import(CleanDatabaseTestConfig.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class BackupTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlanningTaskRepository tasks;
    @Autowired private AdminAccountRepository adminAccounts;

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    @Test
    void exportThenImportRestoresAllDataAndCanBeUndone() throws Exception {
        mvc.perform(post("/api/backup/export").with(bureau()).with(csrf())).andExpect(status().isForbidden());
        // Un simple lien (GET) ou une requête sans jeton CSRF ne télécharge pas les données, même pour un administrateur
        mvc.perform(get("/api/backup/export").with(admin())).andExpect(status().isMethodNotAllowed());
        mvc.perform(post("/api/backup/export").with(admin())).andExpect(status().isForbidden());

        // Données variées : commentaire de tâche, message, compte rendu
        mvc.perform(post("/api/messages").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"AG\",\"body\":\"Le 12/12\",\"startDate\":\"2026-11-01\",\"pinned\":true}")).andExpect(status().isOk());
        mvc.perform(post("/api/cr-links").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"CR AG\",\"url\":\"https://association.sharepoint.example/cr\",\"meetingDate\":\"2026-09-24\"}")).andExpect(status().isOk());
        jdbc.update("INSERT INTO comments (task_id, body, created_by, created_at) VALUES (1, 'Commentaire sauvegardé', 'Marie', CURRENT_TIMESTAMP)");
        jdbc.update("INSERT INTO adherents (season_id, last_name, first_name, fee_paid) VALUES (1, 'Masson', 'Marie', TRUE)");
        jdbc.update("INSERT INTO app_users (username, display_name, custom_name, external_email, mail_frequency) "
                + "VALUES ('marie@asso.example', 'Marie Masson', 'Marie', 'marie@perso.example', 'WEEKLY')");

        long taskCount = tasks.count();
        long entryCount = adminAccounts.count();
        String firstEntry = adminAccounts.findById(1L).orElseThrow().getName();
        assertTrue(taskCount > 100 && entryCount > 1, "données de démonstration chargées");
        String exported = mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment; filename=\"gestion-association-")))
                .andReturn().getResponse().getContentAsString();
        JsonNode backup = json.readTree(exported);
        assertEquals("gestion-association-backup", backup.get("format").asText());
        assertEquals(taskCount, backup.get("tables").get("planning_tasks").size());
        assertEquals(entryCount, backup.get("tables").get("admin_accounts").size());
        assertEquals("Exemple-MotDePasse", findByName(backup.get("tables").get("admin_accounts"), "Assureur").get("password").asText(),
                "mots de passe inclus dans la sauvegarde");
        assertTrue(exported.contains("Commentaire sauvegardé"));
        assertTrue(exported.contains("\"datej\":\"2026-"), "dates au format ISO");

        // Les données changent après la sauvegarde…
        jdbc.update("DELETE FROM planning_tasks WHERE id > 100");
        jdbc.update("UPDATE admin_accounts SET name = 'Renommé' WHERE id = 1");
        jdbc.update("DELETE FROM cr_links");
        jdbc.update("DELETE FROM adherents");
        jdbc.update("UPDATE app_users SET external_email = NULL, mail_frequency = 'NEVER'");

        // … l'import les remet exactement comme dans le fichier
        JsonNode summary = json.readTree(mvc.perform(post("/api/backup/import").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(exported))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(taskCount, summary.get("rows").get("planning_tasks").asInt());
        assertEquals(taskCount, tasks.count());
        assertEquals("Commentaire sauvegardé", jdbc.queryForObject("SELECT body FROM comments WHERE task_id = 1", String.class));
        assertEquals(firstEntry, adminAccounts.findById(1L).orElseThrow().getName());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM cr_links", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM user_messages", Integer.class));
        assertEquals("Masson", jdbc.queryForObject("SELECT last_name FROM adherents", String.class), "adhérents sauvegardés");
        assertEquals("marie@perso.example", jdbc.queryForObject("SELECT external_email FROM app_users WHERE username = 'marie@asso.example'",
                String.class), "comptes (adresse personnelle, préférences d'e-mail) sauvegardés");
        String assureur = jdbc.queryForObject("SELECT password FROM admin_accounts WHERE name = 'Assureur'", String.class);
        assertTrue(assureur.startsWith("enc:v1:"), "mot de passe importé chiffré en base : " + assureur);
        assertEquals(json.readTree(exported).get("tables"), json.readTree(
                mvc.perform(post("/api/backup/export").with(admin()).with(csrf())).andReturn().getResponse().getContentAsString()).get("tables"),
                "export après import identique au fichier importé");

        // Les identifiants continuent après les données importées (pas de collision à la création)
        mvc.perform(post("/api/admin-accounts").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Nouvelle entrée\"}")).andExpect(status().isOk());

        // L'import est dans l'Historique et peut être annulé
        JsonNode changes = json.readTree(mvc.perform(get("/api/changes").param("limit", "5").with(admin()))
                .andReturn().getResponse().getContentAsString());
        JsonNode importChange = null;
        for (JsonNode c : changes) {
            if (c.get("label").asText().startsWith("Import des données")) importChange = c;
        }
        assertNotNull(importChange, changes.toString());
        mvc.perform(post("/api/changes/" + importChange.get("id").asLong() + "/undo").param("force", "true").with(admin()).with(csrf()))
                .andExpect(status().isOk());
        assertEquals("Renommé", adminAccounts.findById(1L).orElseThrow().getName());
        assertEquals(100, tasks.count());
    }

    @Test
    void notesStocksAndThemesAreRestoredAndImportedNoteHtmlIsSanitized() throws Exception {
        mvc.perform(post("/api/stocks").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Jus de pomme\",\"category\":\"Boissons\",\"subcategory\":\"Boissons non alcoolisées\",\"quantity\":6}"))
                .andExpect(status().isOk());
        Long sectionId = jdbc.queryForObject("SELECT MIN(id) FROM note_sections", Long.class);
        // Sous-page d'identifiant inférieur à celui de sa page parente : l'ordre d'insertion ne doit pas compter
        jdbc.update("INSERT INTO note_pages (id, section_id, title, body, parent_page_id) VALUES (9001, ?, 'Pâte', '<p>Farine</p>', 9002)", sectionId);
        jdbc.update("INSERT INTO note_pages (id, section_id, title, body) VALUES (9002, ?, 'Recettes', '<p><b>Crêpes</b></p>')", sectionId);
        jdbc.update("INSERT INTO app_users (username, display_name, desktop_appearance, mobile_appearance) "
                + "VALUES ('marie@asso.example', 'Marie Masson', '{\"theme\":\"azure\"}', '{\"dark\":true}')");

        ObjectNode file = (ObjectNode) json.readTree(mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andReturn().getResponse().getContentAsString());
        // Fichier modifié à la main : le HTML dangereux ne doit pas entrer en base
        for (JsonNode page : file.get("tables").get("note_pages")) {
            if (page.get("id").asLong() == 9002) {
                ((ObjectNode) page).put("body", "<p><b>Crêpes</b></p><script>alert(1)</script><img src=x onerror=alert(2)>");
            }
        }

        jdbc.update("DELETE FROM stock_items");
        jdbc.update("DELETE FROM note_pages WHERE id IN (9001, 9002)");
        jdbc.update("UPDATE app_users SET desktop_appearance = NULL, mobile_appearance = NULL");

        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(file))).andExpect(status().isOk());

        assertEquals("Boissons non alcoolisées",
                jdbc.queryForObject("SELECT subcategory FROM stock_items WHERE name = 'Jus de pomme'", String.class));
        assertEquals(9002L, jdbc.queryForObject("SELECT parent_page_id FROM note_pages WHERE id = 9001", Long.class));
        String body = jdbc.queryForObject("SELECT body FROM note_pages WHERE id = 9002", String.class);
        assertTrue(body.contains("<b>Crêpes</b>"), body);
        assertFalse(body.contains("script") || body.contains("onerror") || body.contains("<img"), body);
        assertEquals("{\"theme\":\"azure\"}",
                jdbc.queryForObject("SELECT desktop_appearance FROM app_users WHERE username = 'marie@asso.example'", String.class));
        assertEquals("{\"dark\":true}",
                jdbc.queryForObject("SELECT mobile_appearance FROM app_users WHERE username = 'marie@asso.example'", String.class));
    }

    @Test
    void invalidFileIsRejectedWithoutChangingAnything() throws Exception {
        long before = tasks.count();
        long entriesBefore = adminAccounts.count();
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"hello\":\"world\"}")).andExpect(status().isBadRequest());

        ObjectNode file = (ObjectNode) json.readTree(mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andReturn().getResponse().getContentAsString());
        // Tâche rattachée à un événement inexistant : rejet complet, aucune donnée modifiée
        ArrayNode taskRows = (ArrayNode) file.get("tables").get("planning_tasks");
        ((ObjectNode) taskRows.get(0)).put("event_id", 999999);
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(file))).andExpect(status().isBadRequest());
        assertEquals(before, tasks.count());
        assertEquals(entriesBefore, adminAccounts.count());

        mvc.perform(post("/api/backup/import").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("format", "gestion-association-backup")))).andExpect(status().isForbidden());
    }

    private static JsonNode findByName(JsonNode rows, String name) {
        for (JsonNode r : rows) {
            if (name.equals(r.get("name").asText())) return r;
        }
        throw new AssertionError(name);
    }
}
