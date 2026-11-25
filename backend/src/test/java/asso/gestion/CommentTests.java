package asso.gestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import asso.gestion.comment.CommentService;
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

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Commentaires multiples : auteur, modification, droits, historique et annulation. */
@SpringBootTest
@ActiveProfiles("test")
@Import(CleanDatabaseTestConfig.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class CommentTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor marie() {
        return user("marie").roles("MEMBRE");
    }

    private static RequestPostProcessor justine() {
        return user("justine").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    private JsonNode add(RequestPostProcessor who, String type, long id, String body) throws Exception {
        return json.readTree(mvc.perform(post("/api/comments").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("targetType", type, "targetId", id, "body", body))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    @Test
    void severalCommentsPerTaskWithAuthorAndRights() throws Exception {
        add(marie(), "task", 1, "Salle réservée");
        JsonNode list = add(justine(), "task", 1, "Clés à récupérer le vendredi");
        assertEquals(2, list.size());
        assertEquals("Clés à récupérer le vendredi", list.get(0).get("body").asText(), "le plus récent d'abord");
        assertEquals("justine", list.get(0).get("createdBy").asText());
        assertTrue(list.get(0).get("editable").asBoolean());
        assertFalse(list.get(1).get("editable").asBoolean(), "commentaire d'une autre personne");
        long marieComment = list.get(1).get("id").asLong();

        // Le tableau de bord renvoie les commentaires de la tâche
        JsonNode dashboard = json.readTree(mvc.perform(get("/api/dashboard").with(marie())).andReturn().getResponse().getContentAsString());
        for (JsonNode t : dashboard.get("tasks")) {
            assertEquals(t.get("id").asLong() == 1 ? 2 : 0, t.get("comments").size());
        }

        // Seuls l'auteur, le bureau et les administrateurs modifient ou suppriment un commentaire
        mvc.perform(put("/api/comments/" + marieComment).with(justine()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"body\":\"Piraté\"}")).andExpect(status().isForbidden());
        mvc.perform(delete("/api/comments/" + marieComment).with(justine()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(put("/api/comments/" + marieComment).with(marie()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Salle réservée (confirmé)\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[1].body").value("Salle réservée (confirmé)"))
                .andExpect(jsonPath("$[1].updatedBy").value("marie"))
                .andExpect(jsonPath("$[1].createdBy").value("marie"));
        mvc.perform(put("/api/comments/" + marieComment).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"body\":\"" + "x".repeat(CommentService.MAX_LENGTH + 1) + "\"}")).andExpect(status().isBadRequest());

        // Suppression par le bureau, enregistrée dans l'Historique (onglet Planning) et annulable
        mvc.perform(delete("/api/comments/" + marieComment).with(bureau()).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        JsonNode last = json.readTree(mvc.perform(get("/api/changes").param("limit", "1").with(admin()))
                .andReturn().getResponse().getContentAsString()).get(0);
        assertTrue(last.get("label").asText().startsWith("Modification de la tâche"), last.toString());
        assertTrue(last.get("label").asText().endsWith(": commentaire supprimé"), last.toString());
        mvc.perform(post("/api/changes/" + last.get("id").asLong() + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM comments WHERE task_id = 1", Integer.class));

        // Supprimer la tâche supprime ses commentaires
        mvc.perform(delete("/api/tasks/1").with(marie()).with(csrf())).andExpect(status().isNoContent());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM comments WHERE task_id IS NOT NULL", Integer.class));
    }

    @Test
    void initialCommentAtCreationAndRightsOnAdminEntries() throws Exception {
        mvc.perform(post("/api/tasks").with(marie()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":1,\"description\":\"Louer la sono\",\"comment\":\"Voir Bruno\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.comments[0].body").value("Voir Bruno"))
                .andExpect(jsonPath("$.comments[0].createdBy").value("marie"));
        mvc.perform(post("/api/todos").with(justine()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Achat d'un pétrin\",\"comment\":\"Deux devis\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.comments[0].body").value("Deux devis"));

        // Entrée administrative sans propriétaire : commentaires réservés au bureau
        mvc.perform(post("/api/comments").with(marie()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"targetType\":\"admin\",\"targetId\":1,\"body\":\"x\"}")).andExpect(status().isForbidden());
        add(bureau(), "admin", 1, "Mot de passe changé");
        mvc.perform(post("/api/comments").with(marie()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"targetType\":\"task\",\"targetId\":1,\"body\":\"  \"}")).andExpect(status().isBadRequest());
    }
}
