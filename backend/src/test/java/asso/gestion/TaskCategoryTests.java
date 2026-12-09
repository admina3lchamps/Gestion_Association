package asso.gestion;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Catégories de tâches du planning : classement initial (V32), choix dans la fiche, création réservée au bureau. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class TaskCategoryTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private String categoryOf(String description) {
        List<String> found = jdbc.queryForList("SELECT DISTINCT COALESCE(category, '-') FROM planning_tasks WHERE description = ?",
                String.class, description);
        assertEquals(1, found.size(), description + " : " + found);
        return found.getFirst();
    }

    private String categoryOf(long taskId) {
        return jdbc.queryForObject("SELECT category FROM planning_tasks WHERE id = ?", String.class, taskId);
    }

    /** Modifie la tâche comme le fait l'interface (tous les champs renvoyés), avec la catégorie indiquée (absente si null). */
    private ResultActions update(long taskId, String category, RequestPostProcessor who) throws Exception {
        Map<String, Object> t = jdbc.queryForMap("SELECT event_id, description, offset_value, offset_unit, status, responsible FROM planning_tasks WHERE id = ?", taskId);
        var body = json.createObjectNode().put("eventId", ((Number) t.get("EVENT_ID")).longValue())
                .put("description", (String) t.get("DESCRIPTION")).put("offsetValue", ((Number) t.get("OFFSET_VALUE")).intValue())
                .put("offsetUnit", (String) t.get("OFFSET_UNIT")).put("status", (String) t.get("STATUS"))
                .put("responsible", (String) t.get("RESPONSIBLE"));
        if (category != null) {
            body.put("category", category);
        }
        return mvc.perform(put("/api/tasks/" + taskId).with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body.toString()));
    }

    @Test
    void existingTasksAreClassifiedByKeywords() {
        assertEquals("Déclarations", categoryOf("Demande d'autorisation de buvette"));
        assertEquals("Communication", categoryOf("Création de l'affiche"));
        assertEquals("Communication", categoryOf("Distribution des flyers"));
        assertEquals("Achats", categoryOf("Commander les galettes"));
        assertEquals("Finances", categoryOf("Faire le bilan financier"));
        assertEquals("Finances", categoryOf("Préparer le fond de caisse"), "la première règle qui correspond l'emporte");
        assertEquals("Préparation", categoryOf("Réserver la salle"));
        assertEquals("Animation", categoryOf("Chercher un groupe de musiciens"));
        // Le Jour J reste hors catégorie (affiché en tête de l'événement)
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM planning_tasks WHERE dayjtask = TRUE AND category IS NOT NULL", Integer.class));
        int total = jdbc.queryForObject("SELECT COUNT(*) FROM planning_tasks WHERE dayjtask = FALSE", Integer.class);
        List<String> others = jdbc.queryForList("SELECT DISTINCT description FROM planning_tasks WHERE dayjtask = FALSE AND category IS NULL ORDER BY 1", String.class);
        int unclassified = jdbc.queryForObject("SELECT COUNT(*) FROM planning_tasks WHERE dayjtask = FALSE AND category IS NULL", Integer.class);
        assertTrue(unclassified * 5 < total, "moins d'une tâche sur cinq reste dans « Autres » : " + others);
    }

    @Test
    void categoryIsChosenInTheTaskAndOnlyBureauCreatesNewOnes() throws Exception {
        long taskId = jdbc.queryForObject("SELECT MIN(id) FROM planning_tasks WHERE description = 'Réserver la salle'", Long.class);

        // Modification sans catégorie (statut changé dans le tableau) : catégorie conservée
        update(taskId, null, membre()).andExpect(status().isOk());
        assertEquals("Préparation", categoryOf(taskId));

        // Catégorie proposée : orthographe de référence, quelle que soit la casse saisie
        JsonNode updated = json.readTree(update(taskId, "achats", membre()).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("Achats", updated.get("category").asText());

        // « Autres » ou vide : sans catégorie
        update(taskId, "Autres", membre()).andExpect(status().isOk());
        assertNull(categoryOf(taskId));

        // Nouvelle catégorie : bureau uniquement ; elle est ensuite proposée à tous
        update(taskId, "Logistique", membre()).andExpect(status().isBadRequest());
        assertNull(categoryOf(taskId));
        update(taskId, "  Logistique ", bureau()).andExpect(status().isOk());
        assertEquals("Logistique", categoryOf(taskId));
        long other = jdbc.queryForObject("SELECT MAX(id) FROM planning_tasks WHERE description = 'Réserver la salle'", Long.class);
        update(other, "logistique", membre()).andExpect(status().isOk());
        assertEquals("Logistique", categoryOf(other));
        update(taskId, "x".repeat(61), bureau()).andExpect(status().isBadRequest());
    }

    @Test
    void templateTasksAndCopiesKeepTheirCategory() throws Exception {
        long eventId = json.readTree(mvc.perform(post("/api/events?template=evenement").with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Tombola\",\"dateJ\":\"2027-03-06\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
        String sql = "SELECT description || '=' || COALESCE(category, '-') FROM planning_tasks WHERE event_id = ? ORDER BY display_order, id";
        List<String> tasks = jdbc.queryForList(sql, String.class, eventId);
        assertTrue(tasks.containsAll(List.of("Réservation salle=Préparation", "Création flyer=Communication",
                "Faire bilan financier=Finances", "★ JOUR J - Tombola=-")), tasks.toString());

        long copyId = json.readTree(mvc.perform(post("/api/events/" + eventId + "/duplicate").with(bureau()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
        List<String> copies = jdbc.queryForList(sql, String.class, copyId);
        assertTrue(copies.containsAll(List.of("Réservation salle=Préparation", "Faire bilan financier=Finances")), copies.toString());

        // Tâche ajoutée avec une catégorie
        JsonNode created = json.readTree(mvc.perform(post("/api/tasks").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":" + eventId + ",\"description\":\"Trouver des lots\",\"category\":\"Animation\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("Animation", created.get("category").asText());
    }

    @Test
    void dayJTaskHasNeitherStatusNorResponsible() throws Exception {
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM planning_tasks WHERE dayjtask = TRUE AND (status <> 'Fait' OR responsible <> 'All')", Integer.class));
        long eventId = jdbc.queryForObject("SELECT MIN(id) FROM association_events", Long.class);
        var body = json.createObjectNode().put("eventId", eventId).put("description", "★ JOUR J - Essai").put("offsetValue", 0)
                .put("offsetUnit", "jours").put("status", "À faire").put("responsible", "Quelqu'un").put("dayJTask", true);
        long id = json.readTree(mvc.perform(post("/api/tasks").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(body.toString())).andReturn().getResponse().getContentAsString()).get("id").asLong();
        assertEquals("Fait", jdbc.queryForObject("SELECT status FROM planning_tasks WHERE id = ?", String.class, id));
        assertEquals("All", jdbc.queryForObject("SELECT responsible FROM planning_tasks WHERE id = ?", String.class, id));
        body.put("status", "En cours").put("responsible", "Autre");
        mvc.perform(put("/api/tasks/" + id).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body.toString()))
                .andExpect(status().isOk());
        assertEquals("Fait", jdbc.queryForObject("SELECT status FROM planning_tasks WHERE id = ?", String.class, id));
        assertEquals("All", jdbc.queryForObject("SELECT responsible FROM planning_tasks WHERE id = ?", String.class, id));
    }
}
