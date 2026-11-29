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
 * Disposition des blocs de l'Accueil : choix personnel gardé avec les préférences d'apparence de chacun, séparément
 * pour l'ordinateur et le smartphone ({@code PUT /api/me/appearance}, champ {@code homeLayout}) — deux listes
 * d'identifiants de blocs (colonne 1, colonne 2) ; absent : disposition d'origine. Le serveur n'accepte que les
 * identifiants qu'il connaît, sans doublon, dans deux colonnes au plus.
 * Nombre de lignes montrées dans chaque bloc (poignée du bas du bloc, champ {@code homeRows}) : gardé de la même
 * façon — bloc → nombre de 1 à 30, pour les seuls blocs qui portent une liste ; absent : nombre d'origine.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class HomeLayoutPreferenceTests {

    private static final String HUGUETTE = "huguette@association.example";
    private static final String RAYMOND = "raymond@association.example";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;

    private static RequestPostProcessor account(String username, String name) {
        return oidcLogin().idToken(t -> t.claim("preferred_username", username).claim("name", name))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"));
    }

    private static RequestPostProcessor huguette() {
        return account(HUGUETTE, "Huguette B.");
    }

    private JsonNode me(RequestPostProcessor who) throws Exception {
        return json.readTree(mvc.perform(get("/api/me").with(who)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private ResultActions choose(RequestPostProcessor who, String device, String appearance) throws Exception {
        return mvc.perform(put("/api/me/appearance").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"device\":\"" + device + "\",\"appearance\":" + appearance + "}"));
    }

    private static String layout(JsonNode appearance) {
        return appearance.get("homeLayout").toString();
    }

    @Test
    void chacunDisposeLesBlocsDeSonAccueilParAppareil() throws Exception {
        String desktop = "[[\"todos\",\"myTasks\"],[\"upcoming\",\"favorites\",\"bureau\",\"myEvents\",\"activity\"]]";
        String mobile = "[[\"upcoming\",\"myTasks\",\"todos\",\"bureau\",\"myEvents\",\"activity\"],[]]";

        // Une disposition par appareil, gardée avec les autres préférences, sans toucher à l'autre appareil
        choose(huguette(), "desktop", "{\"dark\":true,\"homeLayout\":" + desktop + "}").andExpect(status().isOk())
                .andExpect(jsonPath("$.desktop.homeLayout[0][0]").value("todos"))
                .andExpect(jsonPath("$.desktop.homeLayout[1][0]").value("upcoming"))
                .andExpect(jsonPath("$.mobile").doesNotExist());
        choose(huguette(), "mobile", "{\"homeLayout\":" + mobile + ",\"subNav\":\"menu\"}").andExpect(status().isOk());
        JsonNode me = me(huguette());
        assertEquals(desktop, layout(me.get("desktopAppearance")));
        assertTrue(me.get("desktopAppearance").get("dark").asBoolean());
        assertEquals(mobile, layout(me.get("mobileAppearance")));
        assertEquals("menu", me.get("mobileAppearance").get("subNav").asText());

        // Chacun ne règle que SA disposition : un autre compte n'a rien, et son choix ne change pas celui de Huguette
        RequestPostProcessor raymond = account(RAYMOND, "Raymond T.");
        assertTrue(me(raymond).get("desktopAppearance").isNull());
        choose(raymond, "desktop", "{\"homeLayout\":[[\"myTasks\"],[\"todos\"]]}").andExpect(status().isOk());
        assertEquals("[[\"myTasks\"],[\"todos\"]]", layout(me(raymond).get("desktopAppearance")));
        assertEquals(desktop, layout(me(huguette()).get("desktopAppearance")));

        // Disposition invalide : refusée avec un message, le choix enregistré ne change pas
        String[] refused = {
            "\"myTasks\"", "true", "1", "{\"left\":[\"myTasks\"]}", "[\"myTasks\",\"todos\"]",
            "[[\"myTasks\"],[\"todos\"],[\"bureau\"]]",                       // trois colonnes
            "[[\"myTasks\",\"inconnu\"],[]]", "[[\"MyTasks\"],[]]", "[[\"\"],[]]", // identifiant inconnu
            "[[\"myTasks\",\"myTasks\"],[]]", "[[\"todos\"],[\"todos\"]]",    // doublon, dans une colonne ou entre les deux
            "[[1],[]]", "[[null],[]]", "[[[\"myTasks\"]],[]]", "[null,[]]"    // autre chose qu'un identifiant
        };
        for (String value : refused) {
            choose(huguette(), "desktop", "{\"dark\":true,\"homeLayout\":" + value + "}").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(containsString("Accueil")));
        }
        assertEquals(desktop, layout(me(huguette()).get("desktopAppearance")));

        // « Rétablir la disposition » : le champ est simplement absent ; les autres préférences et l'autre appareil restent
        choose(huguette(), "desktop", "{\"dark\":true}").andExpect(status().isOk())
                .andExpect(jsonPath("$.desktop.homeLayout").doesNotExist());
        me = me(huguette());
        assertFalse(me.get("desktopAppearance").has("homeLayout"));
        assertTrue(me.get("desktopAppearance").get("dark").asBoolean());
        assertEquals(mobile, layout(me.get("mobileAppearance")));
        choose(huguette(), "mobile", "{\"homeLayout\":null,\"subNav\":\"menu\"}").andExpect(status().isOk());
        me = me(huguette());
        assertFalse(me.get("mobileAppearance").has("homeLayout"));
        assertEquals("menu", me.get("mobileAppearance").get("subNav").asText());
    }

    @Test
    void chacunRegleLeNombreDeLignesDeSesBlocsParAppareil() throws Exception {
        RequestPostProcessor odile = account("odile@association.example", "Odile M.");
        JsonNode desktop = json.readTree("{\"myTasks\":12,\"upcoming\":2}");
        JsonNode mobile = json.readTree("{\"todos\":1,\"activity\":30,\"favorites\":3,\"myEvents\":2}");

        // Un nombre de lignes par bloc et par appareil, gardé avec les autres préférences, sans toucher à l'autre appareil
        choose(odile, "desktop", "{\"dark\":true,\"homeRows\":" + desktop + "}").andExpect(status().isOk())
                .andExpect(jsonPath("$.desktop.homeRows.myTasks").value(12))
                .andExpect(jsonPath("$.desktop.homeRows.upcoming").value(2))
                .andExpect(jsonPath("$.mobile").doesNotExist());
        choose(odile, "mobile", "{\"homeRows\":" + mobile + ",\"subNav\":\"menu\"}").andExpect(status().isOk());
        JsonNode me = me(odile);
        assertEquals(desktop, me.get("desktopAppearance").get("homeRows"));
        assertTrue(me.get("desktopAppearance").get("dark").asBoolean());
        assertEquals(mobile, me.get("mobileAppearance").get("homeRows"));
        assertEquals("menu", me.get("mobileAppearance").get("subNav").asText());

        // Chacun ne règle que SES blocs : le choix d'un autre compte ne change pas celui d'Odile
        RequestPostProcessor gaston = account("gaston@association.example", "Gaston P.");
        choose(gaston, "desktop", "{\"homeRows\":{\"favorites\":3}}").andExpect(status().isOk());
        assertEquals(json.readTree("{\"favorites\":3}"), me(gaston).get("desktopAppearance").get("homeRows"));
        assertEquals(desktop, me(odile).get("desktopAppearance").get("homeRows"));

        // Refusé avec un message, le choix enregistré ne change pas
        String[] refused = {
            "\"myTasks\"", "true", "8", "[8]", "[[\"myTasks\",8]]",                               // autre chose qu'un objet
            "{\"inconnu\":5}", "{\"MyTasks\":5}", "{\"\":5}",                                     // bloc inconnu
            "{\"bureau\":5}",                                                                     // bloc sans lignes
            "{\"myTasks\":0}", "{\"myTasks\":-3}", "{\"myTasks\":31}", "{\"myTasks\":100000000000}", // hors de 1 à 30
            "{\"myTasks\":8.5}", "{\"myTasks\":\"8\"}", "{\"myTasks\":true}", "{\"myTasks\":null}", "{\"myTasks\":[8]}",
            "{\"myTasks\":8,\"todos\":0}"                                                         // un seul nombre invalide suffit
        };
        for (String value : refused) {
            choose(odile, "desktop", "{\"dark\":true,\"homeRows\":" + value + "}").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(containsString("Accueil")));
        }
        assertEquals(desktop, me(odile).get("desktopAppearance").get("homeRows"));

        // La disposition et le nombre de lignes s'enregistrent ensemble, sans se gêner
        choose(odile, "desktop", "{\"homeLayout\":[[\"todos\"],[\"myTasks\"]],\"homeRows\":{\"todos\":10}}").andExpect(status().isOk());
        me = me(odile);
        assertEquals("[[\"todos\"],[\"myTasks\"]]", layout(me.get("desktopAppearance")));
        assertEquals(json.readTree("{\"todos\":10}"), me.get("desktopAppearance").get("homeRows"));

        // « Rétablir la disposition » : le champ est simplement absent (ou vide) ; le reste et l'autre appareil demeurent
        choose(odile, "desktop", "{\"dark\":true}").andExpect(status().isOk())
                .andExpect(jsonPath("$.desktop.homeRows").doesNotExist());
        assertEquals(mobile, me(odile).get("mobileAppearance").get("homeRows"));
        choose(odile, "mobile", "{\"homeRows\":{},\"subNav\":\"menu\"}").andExpect(status().isOk());
        me = me(odile);
        assertFalse(me.get("mobileAppearance").has("homeRows"));
        assertEquals("menu", me.get("mobileAppearance").get("subNav").asText());
        choose(odile, "mobile", "{\"homeRows\":null,\"subNav\":\"menu\"}").andExpect(status().isOk());
        assertFalse(me(odile).get("mobileAppearance").has("homeRows"));
    }
}
