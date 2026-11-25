package asso.gestion.security;

import asso.gestion.CleanDatabaseTestConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Accès refusé : l'API répond 403 sans passer par la page HTML « Accès refusé » (transmise à cette page, qui n'accepte
 * que GET, une écriture refusée répondait 405 sur le serveur réel) ; les autres adresses affichent la page.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(CleanDatabaseTestConfig.class)
@AutoConfigureMockMvc
class AccessDeniedTests {

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    @Test
    void apiRefusalsAnswer403WithoutTheHtmlPageAndOtherAddressesShowIt() throws Exception {
        // Rôle insuffisant : écritures et lecture de l'API
        mvc.perform(put("/api/settings").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"readOnlyMode\":true}"))
                .andExpect(status().isForbidden()).andExpect(forwardedUrl(null)).andExpect(redirectedUrl(null));
        mvc.perform(delete("/api/todos/1").with(membre()).with(csrf()))
                .andExpect(status().isForbidden()).andExpect(forwardedUrl(null)).andExpect(redirectedUrl(null));
        mvc.perform(post("/api/seasons/next").with(membre()).with(csrf()))
                .andExpect(status().isForbidden()).andExpect(forwardedUrl(null)).andExpect(redirectedUrl(null));
        mvc.perform(get("/api/changes").with(membre()))
                .andExpect(status().isForbidden()).andExpect(forwardedUrl(null)).andExpect(redirectedUrl(null));
        // Jeton CSRF absent sur une écriture pourtant autorisée
        mvc.perform(post("/api/todos").with(membre()).contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"x\"}"))
                .andExpect(status().isForbidden()).andExpect(forwardedUrl(null)).andExpect(redirectedUrl(null));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM app_settings WHERE setting_key = 'read_only_mode' AND setting_value = 'true'", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM todo_items WHERE title = 'x'", Integer.class));

        // Compte connecté sans aucun droit, hors API : page « Accès refusé » sur place (lecture) ou par redirection (formulaire)
        mvc.perform(get("/").with(user("invite").roles()))
                .andExpect(status().isForbidden()).andExpect(forwardedUrl("/acces-refuse"));
        mvc.perform(post("/logout").with(user("invite").roles()))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/acces-refuse"));
        // Sans connexion : 401 pour l'API
        mvc.perform(put("/api/settings").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
    }

    @Test
    void refusalPageSaysThatTheDevEnvironmentIsReservedToItsAdmins() {
        String dev = AuthController.accessDeniedReason(true, "membre@asso.example", "aucun-groupe@dev.invalid");
        org.junit.jupiter.api.Assertions.assertTrue(dev.contains("environnement de développement"), dev);
        org.junit.jupiter.api.Assertions.assertTrue(dev.contains("membre@asso.example"), dev);
        org.junit.jupiter.api.Assertions.assertTrue(dev.contains("ORG_DEV_ADMINS"), dev);
        org.junit.jupiter.api.Assertions.assertFalse(dev.contains("aucun-groupe"), dev);

        String prod = AuthController.accessDeniedReason(false, "<b>x", "membres@asso.example");
        org.junit.jupiter.api.Assertions.assertTrue(prod.contains("membres@asso.example") && prod.contains("&lt;b&gt;x"), prod);
        org.junit.jupiter.api.Assertions.assertFalse(prod.contains("ORG_DEV_ADMINS"), prod);
    }
}
