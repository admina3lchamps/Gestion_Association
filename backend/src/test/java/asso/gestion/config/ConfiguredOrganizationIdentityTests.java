package asso.gestion.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import asso.gestion.CleanDatabaseTestConfig;
import asso.gestion.mail.MailLayout;
import asso.gestion.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Identité réglée par les administrateurs sur une installation dont la configuration nomme une autre association
 * ({@code ORG_NAME}, {@code ORG_SHORT_NAME}, {@code ORG_APP_NAME}, {@code ORG_SINCE}, {@code ORG_WELCOME}) : le réglage
 * d'un administrateur passe avant la configuration, et un champ vidé retombe sur elle — jamais sur les valeurs par défaut.
 */
@SpringBootTest(properties = {
        "asso.org.name=Club nautique de l'Étang",
        "asso.org.short-name=CNE",
        "asso.org.app-name=CNE Planning",
        "asso.org.since=2004",
        "asso.org.welcome=Bon vent à tous !"})
@ActiveProfiles("test")
@Import(CleanDatabaseTestConfig.class)
@AutoConfigureMockMvc
class ConfiguredOrganizationIdentityTests {

    private static final String ROUTE = "/api/settings/organization";
    private static final String CLUB = "{\"name\":\"Club nautique de l'Étang\",\"shortName\":\"CNE\",\"appName\":\"CNE Planning\",\"since\":2004,"
            + "\"mailSender\":\"contact@association.example\",\"tenantDomain\":\"association.example\",\"welcome\":\"Bon vent à tous !\",\"logoVersion\":0}";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private Organization organization;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN").authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"),
                new SimpleGrantedAuthority("ROLE_BUREAU"), new SimpleGrantedAuthority("ROLE_ADMIN"),
                new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
    }

    @Test
    void anAdministratorsChoiceComesBeforeTheConfigurationAndAnEmptiedFieldFallsBackToIt() throws Exception {
        // Sans réglage : la configuration, texte d'accueil compris ; le formulaire la montre comme valeur d'un champ vide
        assertEquals(CLUB, organization().toString());
        JsonNode form = json.readTree(mvc.perform(get(ROUTE).with(admin())).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals("{\"name\":\"\",\"shortName\":\"\",\"appName\":\"\",\"since\":\"\",\"sinceHidden\":false,\"welcome\":\"\"}",
                form.get("custom").toString());
        assertEquals("{\"name\":\"Club nautique de l'Étang\",\"shortName\":\"CNE\",\"appName\":\"CNE Planning\",\"since\":2004,"
                + "\"welcome\":\"Bon vent à tous !\"}", form.get("configured").toString());
        assertTrue(page("/index.html").contains("<title>CNE</title>"));

        // Chaque champ réglé par un administrateur l'emporte sur la configuration
        JsonNode saved = update("{\"name\":\"Les Voiles\",\"shortName\":\"LV\",\"appName\":\"Régates\",\"since\":\"1999\",\"welcome\":\"Hissez haut !\"}");
        assertEquals("{\"name\":\"Les Voiles\",\"shortName\":\"LV\",\"appName\":\"Régates\",\"since\":1999,\"mailSender\":\"contact@association.example\","
                + "\"tenantDomain\":\"association.example\",\"welcome\":\"Hissez haut !\",\"logoVersion\":0}",
                saved.get("settings").get("organization").toString());
        assertEquals(saved.get("settings").get("organization"), organization());
        assertEquals("Club nautique de l'Étang", saved.get("identity").get("configured").get("name").asText(), "la configuration reste montrée");
        assertTrue(page("/index.html").contains("<title>LV</title>"));
        assertTrue(page("/manifest.webmanifest").contains("\"name\": \"LV – Les Voiles\""));
        assertTrue(MailLayout.header(organization).contains(">Les Voiles<"));

        // Champs vidés un à un : chacun retombe sur la configuration, les autres gardent le choix de l'administrateur
        update("{\"welcome\":\"\"}");
        assertEquals("Bon vent à tous !", organization().get("welcome").asText(), "ORG_WELCOME, et non « <nom>. Bienvenue ! »");
        assertEquals("Les Voiles", organization().get("name").asText());
        update("{\"appName\":\"\"}");
        assertEquals("CNE Planning", organization().get("appName").asText(), "ORG_APP_NAME, et non le sigle choisi");
        update("{\"since\":\"\"}");
        assertEquals(2004, organization().get("since").asInt(), "ORG_SINCE, et non 1986");
        update("{\"shortName\":\"\"}");
        assertEquals("CNE", organization().get("shortName").asText());
        assertEquals("Les Voiles", organization().get("name").asText());
        update("{\"name\":\"\"}");

        // Tout est vidé : exactement la configuration, jamais les valeurs par défaut ; pages et e-mails au nom configuré
        assertEquals(CLUB, organization().toString());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM app_settings WHERE setting_key LIKE 'org%' AND setting_value <> ''",
                Integer.class));
        String index = page("/index.html");
        assertTrue(index.contains("<title>CNE</title>") && !index.contains("Asso"), index.substring(0, index.indexOf("</head>")));
        assertTrue(page("/manifest.webmanifest").contains("\"name\": \"CNE – Club nautique de l'Étang\""));
        String header = MailLayout.header(organization);
        assertTrue(header.contains(">Club nautique de l&#39;Étang<") && header.contains("cid:org-logo"), header);

        // Année masquée par un administrateur, puis de nouveau affichée : celle de la configuration
        update("{\"sinceHidden\":true}");
        assertTrue(organization().get("since").isNull());
        update("{\"sinceHidden\":false}");
        assertEquals(CLUB, organization().toString());
    }

    private JsonNode organization() throws Exception {
        return json.readTree(page("/api/settings")).get("organization");
    }

    private String page(String path) throws Exception {
        return mvc.perform(get(path).with(membre())).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
    }

    private JsonNode update(String content) throws Exception {
        return json.readTree(mvc.perform(put(ROUTE).with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(content))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}
