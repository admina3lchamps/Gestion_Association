package asso.gestion.settings;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Interrupteur « Couleurs des événements » (menu du compte et Paramètres › Apparence) : choix personnel gardé avec
 * les préférences d'apparence de chacun, séparément pour l'ordinateur et le smartphone ({@code PUT /api/me/appearance},
 * champ {@code eventColors}). Seul « couleurs retirées » se garde ({@code false}) ; absent : couleurs affichées, comme
 * avant l'interrupteur — une version précédente de l'application, qui ignore ce champ, garde donc son affichage.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class EventColorsPreferenceTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;

    private final RequestPostProcessor who = oidcLogin()
            .idToken(t -> t.claim("preferred_username", "noemie@association.example").claim("name", "Noémie R."))
            .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"));

    private JsonNode me() throws Exception {
        return json.readTree(mvc.perform(get("/api/me").with(who)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private ResultActions choose(String device, String appearance) throws Exception {
        return mvc.perform(put("/api/me/appearance").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"device\":\"" + device + "\",\"appearance\":" + appearance + "}"));
    }

    @Test
    void chacunRetireLesCouleursDesEvenementsParAppareil() throws Exception {
        // Couleurs retirées sur l'ordinateur seulement, gardées avec les autres préférences
        choose("desktop", "{\"dark\":true,\"density\":\"comfort\",\"eventColors\":false}").andExpect(status().isOk())
                .andExpect(jsonPath("$.desktop.eventColors").value(false))
                .andExpect(jsonPath("$.mobile").doesNotExist());
        choose("mobile", "{\"subNav\":\"menu\"}").andExpect(status().isOk());
        JsonNode me = me();
        assertFalse(me.get("desktopAppearance").get("eventColors").asBoolean(true));
        assertEquals("comfort", me.get("desktopAppearance").get("density").asText());
        assertFalse(me.get("mobileAppearance").has("eventColors"));

        // Autre chose que vrai ou faux : refusé avec un message, le choix enregistré ne change pas
        for (String refused : new String[] {"\"false\"", "\"non\"", "0", "[false]", "{\"on\":false}"}) {
            choose("desktop", "{\"dark\":true,\"eventColors\":" + refused + "}").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(containsString("Couleurs des événements")));
        }
        assertFalse(me().get("desktopAppearance").get("eventColors").asBoolean(true));

        // Vrai, nul ou absent : couleurs affichées, rien n'est gardé ; les autres préférences restent
        choose("desktop", "{\"dark\":true,\"eventColors\":true}").andExpect(status().isOk())
                .andExpect(jsonPath("$.desktop.eventColors").doesNotExist());
        choose("mobile", "{\"subNav\":\"menu\",\"eventColors\":false}").andExpect(status().isOk());
        choose("mobile", "{\"subNav\":\"menu\",\"eventColors\":null}").andExpect(status().isOk());
        me = me();
        assertFalse(me.get("desktopAppearance").has("eventColors"));
        assertTrue(me.get("desktopAppearance").get("dark").asBoolean());
        assertFalse(me.get("mobileAppearance").has("eventColors"));
        assertEquals("menu", me.get("mobileAppearance").get("subNav").asText());
    }
}
