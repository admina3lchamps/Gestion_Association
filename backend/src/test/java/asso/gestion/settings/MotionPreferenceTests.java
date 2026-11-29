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
 * (toujours jouées) ou « reduced » (toujours réduites) ; absent : réglage de départ, que l'interface décide (animations
 * jouées, sur ordinateur comme sur smartphone). « Automatique » (suivre le réglage de l'appareil) est un choix explicite,
 * gardé dans un champ à part, {@code motionAuto} : une version précédente de l'application, qui ne connaît de
 * {@code motion} que ces deux valeurs et lit son absence comme « Automatique », fonctionne encore sur ces préférences.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class MotionPreferenceTests {

    private static final String CAMILLE = "camille@association.example";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;

    /** Compte du test en cours : chaque test a le sien, ses préférences ne dépendent pas de l'ordre des tests */
    private RequestPostProcessor who = account(CAMILLE, "Camille D.");

    private static RequestPostProcessor account(String username, String name) {
        return oidcLogin().idToken(t -> t.claim("preferred_username", username).claim("name", name))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"));
    }

    private JsonNode me() throws Exception {
        return json.readTree(mvc.perform(get("/api/me").with(who)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private ResultActions choose(String device, String appearance) throws Exception {
        return mvc.perform(put("/api/me/appearance").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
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

        // Retour au réglage de départ : le champ est simplement absent ; les autres préférences restent
        choose("desktop", "{\"dark\":true}").andExpect(status().isOk()).andExpect(jsonPath("$.desktop.motion").doesNotExist());
        choose("mobile", "{\"motion\":null,\"subNav\":\"menu\"}").andExpect(status().isOk());
        me = me();
        assertFalse(me.get("desktopAppearance").has("motion"));
        assertTrue(me.get("desktopAppearance").get("dark").asBoolean());
        assertFalse(me.get("mobileAppearance").has("motion"));
        assertEquals("menu", me.get("mobileAppearance").get("subNav").asText());
    }

    @Test
    void automatiqueEstUnChoixExpliciteGardeDansUnChampAPart() throws Exception {
        who = account("marius@association.example", "Marius L.");
        // Sans « motion » ni « motionAuto », l'interface joue les animations ; « Automatique » se choisit, par appareil
        choose("desktop", "{\"dark\":true,\"motionAuto\":true}").andExpect(status().isOk())
                .andExpect(jsonPath("$.desktop.motionAuto").value(true))
                .andExpect(jsonPath("$.desktop.motion").doesNotExist())
                .andExpect(jsonPath("$.mobile.motionAuto").doesNotExist());
        choose("mobile", "{\"motionAuto\":true,\"subNav\":\"menu\"}").andExpect(status().isOk());
        JsonNode me = me();
        assertTrue(me.get("desktopAppearance").get("motionAuto").asBoolean());
        assertTrue(me.get("desktopAppearance").get("dark").asBoolean());
        assertTrue(me.get("mobileAppearance").get("motionAuto").asBoolean());
        assertEquals("menu", me.get("mobileAppearance").get("subNav").asText());

        // Un choix « Activées » ou « Réduites » l'emporte : « Automatique » n'est pas gardé avec lui
        choose("desktop", "{\"dark\":true,\"motion\":\"reduced\",\"motionAuto\":true}").andExpect(status().isOk())
                .andExpect(jsonPath("$.desktop.motion").value("reduced"))
                .andExpect(jsonPath("$.desktop.motionAuto").doesNotExist());

        // Autre chose que vrai ou faux : refusé avec un message, le choix enregistré ne change pas
        for (String refused : new String[] {"\"true\"", "\"auto\"", "1", "[true]", "{\"auto\":true}"}) {
            choose("mobile", "{\"motionAuto\":" + refused + ",\"subNav\":\"menu\"}").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(containsString("Animations")));
        }
        assertTrue(me().get("mobileAppearance").get("motionAuto").asBoolean());

        // Faux, nul ou absent : rien n'est gardé, l'interface revient à son réglage de départ
        choose("mobile", "{\"motionAuto\":false,\"subNav\":\"menu\"}").andExpect(status().isOk());
        assertFalse(me().get("mobileAppearance").has("motionAuto"));
        choose("mobile", "{\"motionAuto\":true,\"subNav\":\"menu\"}").andExpect(status().isOk());
        choose("mobile", "{\"motionAuto\":null,\"subNav\":\"menu\"}").andExpect(status().isOk());
        assertFalse(me().get("mobileAppearance").has("motionAuto"));
        choose("desktop", "{\"dark\":true}").andExpect(status().isOk());
        me = me();
        assertFalse(me.get("desktopAppearance").has("motionAuto"));
        assertFalse(me.get("desktopAppearance").has("motion"));
        assertTrue(me.get("desktopAppearance").get("dark").asBoolean());
    }
}
