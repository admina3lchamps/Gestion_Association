package asso.gestion.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import asso.gestion.CleanDatabaseTestConfig;
import asso.gestion.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Taille des vignettes de la galerie photos : choix personnel, gardé avec les préférences d'apparence de chacun,
 * séparément pour l'ordinateur et le smartphone ({@code PUT /api/me/appearance}, champ {@code photoSize}).
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(CleanDatabaseTestConfig.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class PhotoSizePreferenceTests {

    private static final String PATRICE = "patrice@association.example";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor patrice() {
        return oidcLogin().idToken(t -> t.claim("preferred_username", PATRICE).claim("name", "Patrice D."))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"));
    }

    private JsonNode me(RequestPostProcessor who) throws Exception {
        return json.readTree(mvc.perform(get("/api/me").with(who)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private org.springframework.test.web.servlet.ResultActions choose(RequestPostProcessor who, String device, String appearance)
            throws Exception {
        return mvc.perform(put("/api/me/appearance").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"device\":\"" + device + "\",\"appearance\":" + appearance + "}"));
    }

    @Test
    void chacunChoisitLaTailleDesVignettesParAppareil() throws Exception {
        // Sans choix personnel : rien d'enregistré (l'écran garde la taille par défaut, réglage des administrateurs)
        JsonNode me = me(patrice());
        assertTrue(me.get("desktopAppearance").isNull());
        assertTrue(me.get("mobileAppearance").isNull());

        // Un choix par appareil, sans toucher aux autres préférences ni à l'autre appareil
        choose(patrice(), "desktop", "{\"dark\":true,\"photoSize\":\"xlarge\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.desktop.photoSize").value("xlarge"))
                .andExpect(jsonPath("$.mobile").doesNotExist());
        choose(patrice(), "mobile", "{\"photoSize\":\"xsmall\",\"subNav\":\"menu\"}").andExpect(status().isOk());
        me = me(patrice());
        assertEquals("xlarge", me.get("desktopAppearance").get("photoSize").asText());
        assertTrue(me.get("desktopAppearance").get("dark").asBoolean());
        assertEquals("xsmall", me.get("mobileAppearance").get("photoSize").asText());
        assertEquals("menu", me.get("mobileAppearance").get("subNav").asText());
        // Toutes les tailles proposées sont acceptées
        for (String size : new String[] {"xsmall", "small", "large", "xlarge"}) {
            choose(patrice(), "mobile", "{\"photoSize\":\"" + size + "\"}").andExpect(status().isOk())
                    .andExpect(jsonPath("$.mobile.photoSize").value(size));
        }

        // Valeur hors de la liste : refusée avec un message, le choix enregistré ne change pas
        for (String refused : new String[] {"\"énorme\"", "\"medium\"", "\"XLARGE\"", "\" large\"", "\"\"", "12", "400", "true", "{\"px\":900}", "[\"large\"]"}) {
            choose(patrice(), "desktop", "{\"photoSize\":" + refused + "}").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Taille des vignettes")));
        }
        assertEquals("xlarge", me(patrice()).get("desktopAppearance").get("photoSize").asText());
        assertTrue(jdbc.queryForObject("SELECT desktop_appearance FROM app_users WHERE username = ?", String.class, PATRICE)
                .contains("\"photoSize\":\"xlarge\""));

        // Personnel : rien pour un autre membre ; sans connexion ou sans jeton CSRF, rien n'est enregistré
        JsonNode other = me(membre());
        assertTrue(other.get("desktopAppearance").isNull());
        assertTrue(other.get("mobileAppearance").isNull());
        mvc.perform(put("/api/me/appearance").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"device\":\"desktop\",\"appearance\":{\"photoSize\":\"small\"}}")).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/me/appearance").with(patrice()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"device\":\"desktop\",\"appearance\":{\"photoSize\":\"small\"}}")).andExpect(status().isForbidden());
        assertEquals("xlarge", me(patrice()).get("desktopAppearance").get("photoSize").asText());

        // « Vue comme » Patrice : l'administrateur voit ses tailles, sans pouvoir les changer ni y mêler les siennes
        MockHttpSession session = new MockHttpSession();
        var adminLogin = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        mvc.perform(get("/api/me").session(session).with(adminLogin)).andExpect(status().isOk());
        mvc.perform(put("/api/me/appearance").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"device\":\"desktop\",\"appearance\":{\"photoSize\":\"small\"}}")).andExpect(status().isOk());
        JsonNode viewed = json.readTree(mvc.perform(post("/api/me/view-as").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"profile\":\"MEMBRE\",\"username\":\"" + PATRICE + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("xlarge", viewed.get("desktopAppearance").get("photoSize").asText());
        mvc.perform(put("/api/me/appearance").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"device\":\"desktop\",\"appearance\":{\"photoSize\":\"large\"}}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("consultation seule")));
        assertEquals("xlarge", me(patrice()).get("desktopAppearance").get("photoSize").asText());
        assertTrue(jdbc.queryForObject("SELECT desktop_appearance FROM app_users WHERE username = 'admin@association.example'",
                String.class).contains("\"photoSize\":\"small\""));

        // Retour à la taille par défaut : la préférence disparaît, les autres restent
        choose(patrice(), "desktop", "{\"dark\":true}").andExpect(status().isOk());
        me = me(patrice());
        assertFalse(me.get("desktopAppearance").has("photoSize"));
        assertTrue(me.get("desktopAppearance").get("dark").asBoolean());
        choose(patrice(), "mobile", "{}").andExpect(status().isOk());
        assertTrue(me(patrice()).get("mobileAppearance").isNull());
        assertNull(jdbc.queryForObject("SELECT mobile_appearance FROM app_users WHERE username = ?", String.class, PATRICE));
    }
}
