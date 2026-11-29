package asso.gestion.note;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Notes : les sections se rangent en les glissant ({@code PUT /api/notes/sections/order}). Un déplacement est UNE
 * action de l'Historique, que son auteur annule d'un seul geste.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class NoteSectionOrderTests {

    private static final String LABEL = "Notes : nouvel ordre des sections";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    @Test
    void aMemberReordersTheSectionsInOneUndoableAction() throws Exception {
        List<Long> initial = sectionIds();
        assertEquals(3, initial.size(), "les trois sections d'exemple");
        List<Long> wanted = List.of(initial.get(2), initial.get(0), initial.get(1));

        JsonNode answer = json.readTree(order("{\"ids\":" + wanted + "}", membre())
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(wanted, ids(answer), "la réponse rend les sections dans le nouvel ordre");
        assertEquals(wanted, sectionIds(), "la lecture suivante aussi");

        // Une seule action dans l'Historique, proposée à son auteur par le bouton « Annuler »
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE label = ?", Integer.class, LABEL));
        JsonNode last = json.readTree(mvc.perform(get("/api/my-changes/last").with(membre()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(LABEL, last.get("label").asText());
        mvc.perform(post("/api/my-changes/" + last.get("id").asLong() + "/undo").with(membre()).with(csrf()))
                .andExpect(status().isOk());
        assertEquals(initial, sectionIds(), "l'annulation rend l'ordre d'avant");

        // Charges refusées : rien n'est écrit
        order("{}", membre()).andExpect(status().isBadRequest());
        order("{\"ids\":[]}", membre()).andExpect(status().isBadRequest());
        order("{\"ids\":[" + initial.get(0) + "," + initial.get(0) + "]}", membre()).andExpect(status().isBadRequest());
        order("{\"ids\":[" + initial.get(0) + ",null]}", membre()).andExpect(status().isBadRequest());
        assertEquals(initial, sectionIds());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE label = ?", Integer.class, LABEL));

        // Sans connexion : refusé
        mvc.perform(put("/api/notes/sections/order").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"ids\":" + wanted + "}")).andExpect(status().isUnauthorized());
        assertEquals(initial, sectionIds());
    }

    private org.springframework.test.web.servlet.ResultActions order(String body, RequestPostProcessor who) throws Exception {
        return mvc.perform(put("/api/notes/sections/order").with(who).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private List<Long> sectionIds() throws Exception {
        return ids(json.readTree(mvc.perform(get("/api/notes").with(membre()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()));
    }

    private static List<Long> ids(JsonNode sections) {
        List<Long> ids = new ArrayList<>();
        sections.forEach(s -> ids.add(s.get("id").asLong()));
        return ids;
    }
}
