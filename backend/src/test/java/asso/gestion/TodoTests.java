package asso.gestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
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

/** Onglet « À faire » : droits, tri, lien avec un événement et historique. */
@SpringBootTest
@ActiveProfiles("test")
@Import(CleanDatabaseTestConfig.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class TodoTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    private long create(String body) throws Exception {
        return json.readTree(mvc.perform(post("/api/todos").with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
    }

    @Test
    void membersCreateAndUpdateBureauDeletes() throws Exception {
        long petrin = create("{\"title\":\"Achat d'un pétrin\",\"dueDate\":\"2027-01-15\",\"eventId\":1,\"responsible\":\"Patrice\"}");
        long later = create("{\"title\":\"Devis traiteur\",\"dueDate\":\"2027-03-01\"}");
        mvc.perform(post("/api/todos").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"title\":\" \"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/todos").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"x\",\"comment\":\"" + "a".repeat(4001) + "\"}")).andExpect(status().isBadRequest());

        // Lien avec l'événement (nom et couleur) et date du jour par défaut
        JsonNode list = json.readTree(mvc.perform(get("/api/todos").with(membre())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(petrin, list.get(0).get("id").asLong(), "trié par échéance");
        assertTrue(list.get(0).get("eventName").isTextual());
        assertTrue(list.get(0).get("todoDate").isTextual());
        assertTrue(list.get(1).get("eventId").isNull());

        // Fait : passe en fin de liste
        mvc.perform(put("/api/todos/" + petrin).with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Achat d'un pétrin\",\"todoDate\":\"" + list.get(0).get("todoDate").asText()
                                + "\",\"dueDate\":\"2027-01-15\",\"eventId\":1,\"responsible\":\"Patrice\",\"done\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.done").value(true));
        mvc.perform(get("/api/todos").with(membre())).andExpect(jsonPath("$[0].id").value(later)).andExpect(jsonPath("$[1].id").value(petrin));
        mvc.perform(get("/api/changes").with(admin()))
                .andExpect(jsonPath("$[0].label").value("À faire : « Achat d'un pétrin » fait"));

        // Suppression réservée au bureau
        mvc.perform(delete("/api/todos/" + later).with(membre()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/todos/" + later).with(bureau()).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get("/api/todos").with(membre())).andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void todoOpenedBySomeoneElseCannotBeChangedOrDeleted() throws Exception {
        long id = create("{\"title\":\"Devis\"}");
        mvc.perform(put("/api/locks/todo/" + id).with(user("marie").roles("MEMBRE")).with(csrf())).andExpect(status().isOk());
        mvc.perform(put("/api/todos/" + id).with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"Devis\",\"done\":true}")).andExpect(status().isConflict());
        mvc.perform(delete("/api/todos/" + id).with(bureau()).with(csrf())).andExpect(status().isConflict());
        // La personne qui a ouvert la fiche peut l'enregistrer
        mvc.perform(put("/api/todos/" + id).with(user("marie").roles("MEMBRE")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"Devis\",\"done\":true}")).andExpect(status().isOk());
    }

    @Test
    void membersReorderTheListByDragAndDrop() throws Exception {
        long first = create("{\"title\":\"Premier\",\"dueDate\":\"2027-01-15\"}");
        long second = create("{\"title\":\"Deuxième\",\"dueDate\":\"2027-03-01\"}");
        long third = create("{\"title\":\"Troisième\"}");
        JsonNode list = json.readTree(mvc.perform(put("/api/todos/order").with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[" + third + "," + first + "," + second + "]}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(third, list.get(0).get("id").asLong());
        assertEquals(first, list.get(1).get("id").asLong());
        assertEquals(second, list.get(2).get("id").asLong());
        // Un élément ajouté ensuite se place après ceux déjà ordonnés ; liste incorrecte refusée
        long added = create("{\"title\":\"Urgent\",\"dueDate\":\"2026-12-01\"}");
        list = json.readTree(mvc.perform(get("/api/todos").with(membre())).andReturn().getResponse().getContentAsString());
        assertEquals(added, list.get(3).get("id").asLong());
        mvc.perform(put("/api/todos/order").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"ids\":[" + first + "," + first + "]}")).andExpect(status().isBadRequest());
    }
}
