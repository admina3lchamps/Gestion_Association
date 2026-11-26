package asso.gestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import asso.gestion.repository.AssociationEventRepository;
import asso.gestion.service.EventColors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Couleur Jour J calculée, onglet CR et tri alphabétique de l'onglet Administratif. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class EventColorsCrAndAdminSortTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private AssociationEventRepository events;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    @Test
    void dayJColorIsADarkerShadeOfTheTaskColor() throws Exception {
        // Même teinte que dans le classeur d'origine (#9DC3E6 → #2E75B6), à quelques unités près
        assertEquals("#2F77B9", EventColors.dayJColor("#9dc3e6"));
        assertEquals("#808080", EventColors.dayJColor("#D5D5D5"), "un gris reste gris, plus foncé");
        assertThrows(IllegalArgumentException.class, () -> EventColors.dayJColor("rouge"));

        // Modification de la couleur des tâches : couleur Jour J recalculée (la valeur envoyée est ignorée)
        var ev = events.findById(1L).orElseThrow();
        Map<String, Object> body = new HashMap<>(Map.of("name", ev.getName(), "dateJ", ev.getDateJ().toString(),
                "globalResponsible", ev.getGlobalResponsible(), "taskColor", "#F4B183", "dayJColor", "#000000"));
        mvc.perform(put("/api/events/1").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.taskColor").value("#F4B183"))
                .andExpect(jsonPath("$.dayJColor").value(EventColors.dayJColor("#F4B183")));
        assertNotEquals("#000000", events.findById(1L).orElseThrow().getDayJColor());

        body.put("taskColor", "javascript:alert(1)");
        mvc.perform(put("/api/events/1").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body))).andExpect(status().isBadRequest());

        // Création : couleur Jour J calculée aussi
        mvc.perform(post("/api/events").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Tombola\",\"dateJ\":\"2027-03-06\",\"taskColor\":\"#A9D18E\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dayJColor").value(EventColors.dayJColor("#A9D18E")));
    }

    @Test
    void crLinksAreReadByEveryoneAndManagedByTheBureau() throws Exception {
        String link = "{\"title\":\"CR AG 2026\",\"url\":\"https://association.sharepoint.example/:w:/s/association/CR-AG\",\"meetingDate\":\"2026-09-24\"}";
        mvc.perform(post("/api/cr-links").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(link))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/cr-links").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"X\",\"url\":\"javascript:alert(1)\"}")).andExpect(status().isBadRequest());
        // Liens saisis : https:// uniquement
        mvc.perform(post("/api/cr-links").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"X\",\"url\":\"http://exemple.test/cr\"}")).andExpect(status().isBadRequest());
        long id = json.readTree(mvc.perform(post("/api/cr-links").with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(link))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.createdBy").value("bureau"))
                .andReturn().getResponse().getContentAsString()).get("id").asLong();
        mvc.perform(post("/api/cr-links").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"CR réunion loto\",\"url\":\"https://association.sharepoint.example/x\",\"meetingDate\":\"2026-10-08\"}"))
                .andExpect(status().isOk());

        JsonNode list = json.readTree(mvc.perform(get("/api/cr-links").with(membre()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(2, list.size());
        assertEquals("CR réunion loto", list.get(0).get("title").asText(), "du plus récent au plus ancien");

        // Modification (titre, date, lien) : bureau uniquement
        String edit = "{\"title\":\"CR AG 2026 (définitif)\",\"url\":\"https://association.sharepoint.example/cr-ag-v2\",\"meetingDate\":\"2026-09-19\"}";
        mvc.perform(put("/api/cr-links/" + id).with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(edit))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/cr-links/" + id).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"X\",\"url\":\"ftp://x\"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/cr-links/" + id).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"X\",\"url\":\"http://exemple.test/cr\"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/cr-links/" + id).with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(edit))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("CR AG 2026 (définitif)"))
                .andExpect(jsonPath("$.url").value("https://association.sharepoint.example/cr-ag-v2"))
                .andExpect(jsonPath("$.meetingDate").value("2026-09-19"));
        mvc.perform(put("/api/cr-links/999999").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(edit))
                .andExpect(status().isBadRequest());

        mvc.perform(delete("/api/cr-links/" + id).with(membre()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/cr-links/" + id).with(bureau()).with(csrf())).andExpect(status().isNoContent());

        // Ajout / suppression dans l'Historique, annulable
        JsonNode last = json.readTree(mvc.perform(get("/api/changes").param("limit", "1").with(admin()))
                .andReturn().getResponse().getContentAsString()).get(0);
        assertTrue(last.get("label").asText().startsWith("Suppression du compte rendu"), last.toString());
        mvc.perform(post("/api/changes/" + last.get("id").asLong() + "/undo").with(admin()).with(csrf()))
                .andExpect(status().isOk());
        assertEquals(2, json.readTree(mvc.perform(get("/api/cr-links").with(membre()))
                .andReturn().getResponse().getContentAsString()).size());

        // Un lien http:// enregistré par une version précédente reste lu, son titre et sa date se modifient (seule une
        // nouvelle adresse http:// est refusée), et il se supprime
        jdbc.update("INSERT INTO cr_links (title, url, created_by, created_at) "
                + "VALUES ('Ancien CR', 'http://exemple.test/ancien', 'bureau', CURRENT_TIMESTAMP)");
        long old = jdbc.queryForObject("SELECT id FROM cr_links WHERE title = 'Ancien CR'", Long.class);
        mvc.perform(get("/api/cr-links").with(membre())).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + old + ")].url").value("http://exemple.test/ancien"));
        mvc.perform(put("/api/cr-links/" + old).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Ancien CR (relu)\",\"url\":\"http://exemple.test/ancien\",\"meetingDate\":\"2026-01-10\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Ancien CR (relu)"))
                .andExpect(jsonPath("$.meetingDate").value("2026-01-10"))
                .andExpect(jsonPath("$.url").value("http://exemple.test/ancien"));
        mvc.perform(put("/api/cr-links/" + old).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"Ancien CR\",\"url\":\"http://exemple.test/autre\"}")).andExpect(status().isBadRequest());
        mvc.perform(delete("/api/cr-links/" + old).with(bureau()).with(csrf())).andExpect(status().isNoContent());
    }

    @Test
    void adminEntriesAreSortedAlphabeticallyWithAnUpdateDate() throws Exception {
        JsonNode created = json.readTree(mvc.perform(post("/api/admin-accounts").with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"élagage Masson\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertFalse(created.get("updatedAt").isNull(), "date de mise à jour renseignée");
        mvc.perform(post("/api/admin-accounts").with(membre()).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Fanfare\"}")).andExpect(status().isOk());

        JsonNode entries = json.readTree(mvc.perform(get("/api/dashboard").with(membre()))
                .andReturn().getResponse().getContentAsString()).get("adminAccounts");
        List<String> names = new ArrayList<>();
        entries.forEach(e -> names.add(e.get("name").asText()));
        List<String> sorted = new ArrayList<>(names);
        java.text.Collator collator = java.text.Collator.getInstance(java.util.Locale.FRENCH);
        collator.setStrength(java.text.Collator.PRIMARY);
        sorted.sort(collator);
        assertEquals(sorted, names);
        assertTrue(names.indexOf("élagage Masson") < names.indexOf("Fanfare"), "accents ignorés : " + names);
    }
}
