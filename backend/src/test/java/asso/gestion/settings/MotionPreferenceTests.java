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
 * Réglage « Animations » de Paramètres › Apparence : choix personnel gardé avec les préférences d'apparence de chacun,
 * séparément pour l'ordinateur et le smartphone ({@code PUT /api/me/appearance}, champ {@code motion}) — « on »
 * (toujours jouées) ou « reduced » (toujours réduites) ; absent : « Automatique », l'application suit le système.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class MotionPreferenceTests {

    private static final String CAMILLE = "camille@association.example";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;

    private static RequestPostProcessor camille() {
        return oidcLogin().idToken(t -> t.claim("preferred_username", CAMILLE).claim("name", "Camille D."))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"));
    }

    private JsonNode me() throws Exception {
        return json.readTree(mvc.perform(get("/api/me").with(camille())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private ResultActions choose(String device, String appearance) throws Exception {
        return mvc.perform(put("/api/me/appearance").with(camille()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"device\":\"" + device + "\",\"appearance\":" + appearance + "}"));
    }

    @Test
    void chacunRegleLesAnimationsParAppareil() throws Exception {
        // Un choix par appareil, gardé avec les autres préférences, sans toucher à l'autre appareil
        choose("desktop", "{\"dark\":true,\"motion\":\"on\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.desktop.motion").value("on"))
                .andExpect(jsonPath("$.mobile").doesNotExist());
        choose("mobile", "{\"motion\":\"reduced\",\"subNav\":\"menu\"}").andExpect(status().isOk());
        JsonNode me = me();
        assertEquals("on", me.get("desktopAppearance").get("motion").asText());
        assertTrue(me.get("desktopAppearance").get("dark").asBoolean());
        assertEquals("reduced", me.get("mobileAppearance").get("motion").asText());
        assertEquals("menu", me.get("mobileAppearance").get("subNav").asText());

        // Valeur inconnue : refusée avec un message, le choix enregistré ne change pas
        for (String refused : new String[] {"\"auto\"", "\"vite\"", "\"ON\"", "\"\"", "true", "1", "{\"mode\":\"on\"}", "[\"on\"]"}) {
            choose("desktop", "{\"motion\":" + refused + "}").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(containsString("Animations")));
        }
        assertEquals("on", me().get("desktopAppearance").get("motion").asText());

        // « Automatique » : le champ est simplement absent ; les autres préférences restent
        choose("desktop", "{\"dark\":true}").andExpect(status().isOk()).andExpect(jsonPath("$.desktop.motion").doesNotExist());
        choose("mobile", "{\"motion\":null,\"subNav\":\"menu\"}").andExpect(status().isOk());
        me = me();
        assertFalse(me.get("desktopAppearance").has("motion"));
        assertTrue(me.get("desktopAppearance").get("dark").asBoolean());
        assertFalse(me.get("mobileAppearance").has("motion"));
        assertEquals("menu", me.get("mobileAppearance").get("subNav").asText());
    }
}
