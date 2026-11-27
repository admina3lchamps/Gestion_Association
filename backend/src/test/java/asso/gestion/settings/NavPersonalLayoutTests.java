package asso.gestion.settings;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Menu latéral rangé par chacun (ordinateur) : l'organisation personnelle est gardée avec les préférences d'apparence
 * de l'ORDINATEUR ({@code PUT /api/me/appearance}, champ {@code navLayout} : {@code order}, liste à plat de clés de
 * menus et d'onglets, et {@code moves}, onglet → menu d'affichage — la forme du réglage des administrateurs). Le
 * serveur la valide avec le même catalogue ({@link NavCatalog}) ; elle ne change ni les réglages des administrateurs,
 * ni le menu des autres comptes, ni celui du smartphone ; absente : le menu suit l'organisation des administrateurs.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class NavPersonalLayoutTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor membre(String prenom) {
        return oidcLogin().idToken(t -> t.claim("preferred_username", prenom + "@association.example").claim("name", prenom))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"));
    }

    private JsonNode me(String prenom) throws Exception {
        return json.readTree(mvc.perform(get("/api/me").with(membre(prenom))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private ResultActions ranger(String prenom, String device, String appearance) throws Exception {
        return mvc.perform(put("/api/me/appearance").with(membre(prenom)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"device\":\"" + device + "\",\"appearance\":" + appearance + "}"));
    }

    @Test
    void chacunRangeSonMenuSurOrdinateur() throws Exception {
        String reglagesAvant = mvc.perform(get("/api/settings").with(membre("odette"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // Rubriques réordonnées, un onglet dans une autre rubrique : gardé tel quel, avec les autres préférences
        String rangement = "{\"order\":[\"home\",\"people\",\"planning\",\"planning:todo\",\"planning:list\",\"comms\",\"comms:polls\",\"resources:stocks\"],"
                + "\"moves\":{\"resources:stocks\":\"comms\"}}";
        ranger("odette", "desktop", "{\"dark\":true,\"navLayout\":" + rangement + "}").andExpect(status().isOk())
                .andExpect(jsonPath("$.desktop.navLayout.order[1]").value("people"))
                .andExpect(jsonPath("$.desktop.navLayout.moves['resources:stocks']").value("comms"))
                .andExpect(jsonPath("$.mobile").doesNotExist());
        JsonNode odette = me("odette");
        assertEquals(json.readTree(rangement), odette.get("desktopAppearance").get("navLayout"));
        assertTrue(odette.get("desktopAppearance").get("dark").asBoolean());

        // Sur ordinateur seulement : ignoré dans les préférences du smartphone, dont le reste est gardé
        ranger("odette", "mobile", "{\"subNav\":\"menu\",\"navLayout\":" + rangement + "}").andExpect(status().isOk())
                .andExpect(jsonPath("$.mobile.navLayout").doesNotExist());
        odette = me("odette");
        assertFalse(odette.get("mobileAppearance").has("navLayout"));
        assertEquals("menu", odette.get("mobileAppearance").get("subNav").asText());

        // Personnel : ni le menu d'un autre compte, ni l'organisation réglée par les administrateurs ne changent
        JsonNode josette = me("josette");
        assertTrue(josette.get("desktopAppearance") == null || josette.get("desktopAppearance").isNull()
                || !josette.get("desktopAppearance").has("navLayout"));
        assertEquals(reglagesAvant, mvc.perform(get("/api/settings").with(membre("odette"))).andReturn().getResponse().getContentAsString());

        // Mêmes règles que l'organisation des administrateurs : tout ce qui est incohérent est refusé, rien n'est écrit
        String[] refuses = {
                "\"planning,people\"", "[\"planning\"]", "true", "{\"order\":\"planning\"}", "{\"order\":[1,2]}",
                "{\"order\":[\"planning\"],\"moves\":[]}", "{\"order\":[\"planning\"],\"moves\":{\"resources:stocks\":1}}",
                // Clé inconnue, doublon
                "{\"order\":[\"planning\",\"inconnu\"]}", "{\"order\":[\"planning:inconnu\"]}", "{\"order\":[\"people\",\"planning\",\"people\"]}",
                // Paramètres n'est pas dans le menu : ni lui ni ses onglets ne se rangent
                "{\"order\":[\"settings\"]}", "{\"order\":[\"settings:appearance\"]}",
                "{\"moves\":{\"settings:appearance\":\"planning\"}}", "{\"moves\":{\"planning:todo\":\"settings\"}}",
                // L'Accueil ne reçoit pas d'onglet ; « Accès et affichage » ne quitte pas Administration
                "{\"moves\":{\"planning:todo\":\"home\"}}", "{\"moves\":{\"admin:access\":\"planning\"}}",
                // Onglet ou menu inconnu, onglet « déplacé » dans sa propre rubrique
                "{\"moves\":{\"planning:inconnu\":\"comms\"}}", "{\"moves\":{\"planning:todo\":\"inconnu\"}}",
                "{\"moves\":{\"planning:todo\":\"planning\"}}",
                // Taille bornée
                "{\"order\":[" + "\"planning\",".repeat(200) + "\"people\"]}"
        };
        for (String refuse : refuses) {
            ranger("odette", "desktop", "{\"dark\":true,\"navLayout\":" + refuse + "}").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(containsString("menu")));
        }
        assertEquals(json.readTree(rangement), me("odette").get("desktopAppearance").get("navLayout"));

        // Un onglet réservé se range comme les autres (cela ne donne aucun droit) ; l'ordre seul, ou les déplacements seuls
        ranger("odette", "desktop", "{\"navLayout\":{\"order\":[\"admin\",\"bureau\",\"admin:access\",\"admin:overview\"],"
                + "\"moves\":{\"bureau:gym\":\"planning\"}}}").andExpect(status().isOk())
                .andExpect(jsonPath("$.desktop.navLayout.moves['bureau:gym']").value("planning"));
        mvc.perform(post("/api/admin/report/run").with(membre("odette")).with(csrf())).andExpect(status().isForbidden());
        ranger("odette", "desktop", "{\"navLayout\":{\"moves\":{\"bureau:gym\":\"planning\"}}}").andExpect(status().isOk())
                .andExpect(jsonPath("$.desktop.navLayout.order").isEmpty());

        // Écran retiré de l'application après coup : ce qui n'est plus valable est écarté à la lecture, sans erreur
        jdbc.update("UPDATE app_users SET desktop_appearance = ? WHERE username = ?",
                "{\"dark\":true,\"navLayout\":{\"order\":[\"people\",\"ancien\",\"planning\",\"ancien:onglet\",\"people\"],"
                        + "\"moves\":{\"ancien:onglet\":\"planning\",\"resources:stocks\":\"ancien\",\"bureau:gym\":\"comms\"}}}",
                "odette@association.example");
        assertEquals(json.readTree("{\"order\":[\"people\",\"planning\"],\"moves\":{\"bureau:gym\":\"comms\"}}"),
                me("odette").get("desktopAppearance").get("navLayout"));
        jdbc.update("UPDATE app_users SET desktop_appearance = ? WHERE username = ?",
                "{\"dark\":true,\"navLayout\":{\"order\":[\"ancien\"],\"moves\":\"?\"}}", "odette@association.example");
        assertFalse(me("odette").get("desktopAppearance").has("navLayout"));

        // « Rétablir mon menu » : champ absent (ou vide) → plus d'organisation personnelle, les autres préférences restent
        ranger("odette", "desktop", "{\"dark\":true,\"navLayout\":{\"order\":[],\"moves\":{}}}").andExpect(status().isOk())
                .andExpect(jsonPath("$.desktop.navLayout").doesNotExist());
        ranger("odette", "desktop", "{\"dark\":true,\"navLayout\":" + rangement + "}").andExpect(status().isOk());
        ranger("odette", "desktop", "{\"dark\":true}").andExpect(status().isOk());
        odette = me("odette");
        assertFalse(odette.get("desktopAppearance").has("navLayout"));
        assertTrue(odette.get("desktopAppearance").get("dark").asBoolean());
    }
}
