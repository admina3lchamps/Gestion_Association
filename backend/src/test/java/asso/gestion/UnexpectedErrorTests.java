package asso.gestion;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Erreur imprévue d'une route d'API (issue #24) : journalisée avec sa pile d'appels et une référence, réponse JSON
 * affichable par l'interface, sans rien de la cause ; les erreurs que Spring sait traduire gardent leur code.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class UnexpectedErrorTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor bureau() {
        return SecurityMockMvcRequestPostProcessors.user("bureau").roles("MEMBRE", "BUREAU");
    }

    @Test
    void unexpectedErrorIsLoggedWithItsStackAndAnsweredWithAReference(CapturedOutput output) throws Exception {
        // Base incohérente : l'activité historique de la Gym a disparu (IllegalStateException imprévue)
        jdbc.update("DELETE FROM gym_activities WHERE legacy_storage = TRUE");

        JsonNode body = json.readTree(mvc.perform(get("/api/gym").with(bureau()))
                .andExpect(status().isInternalServerError()).andReturn().getResponse().getContentAsString());
        String reference = body.get("reference").asText();
        assertTrue(reference.matches("[0-9A-F]{8}"), reference);
        assertEquals("Erreur du serveur : l'opération n'a pas abouti. Si elle se reproduit, signalez-la à un "
                + "administrateur (référence " + reference + ").", body.get("message").asText());
        assertFalse(body.toString().contains("historique"), "la cause n'est pas transmise au navigateur");

        assertTrue(output.getOut().contains("Erreur inattendue (réf. " + reference + ") : GET /api/gym"), output.getOut());
        assertTrue(output.getOut().contains("java.lang.IllegalStateException: L'activité historique est absente"),
                "pile d'appels journalisée");
    }

    @Test
    void errorsTranslatedBySpringKeepTheirStatus() throws Exception {
        mvc.perform(put("/api/gym/participants/1").with(bureau()).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"lastName\":")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/gym/participants/abc").with(bureau()).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"lastName\":\"Durand\"}")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/route-inconnue").with(bureau())).andExpect(status().isNotFound());
        mvc.perform(get("/api/gym").with(SecurityMockMvcRequestPostProcessors.user("alice").roles("MEMBRE")))
                .andExpect(status().isForbidden());
    }
}
