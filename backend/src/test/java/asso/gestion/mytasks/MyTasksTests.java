package asso.gestion.mytasks;

import asso.gestion.security.Roles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** « Mes tâches » : membre relié au compte par un administrateur (identifiant de personne), jamais deviné. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class MyTasksTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor person(String login, String fullName) {
        return oidcLogin()
                .idToken(t -> t.claim("preferred_username", login).claim("name", fullName))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"));
    }

    /** Identité de personne du membre de la saison d'exemple (membre d'avant V63 : son identifiant). */
    private long person(String name) {
        return jdbc.queryForObject("SELECT COALESCE(person_id, id) FROM members WHERE season_id = 1 AND name = ?", Long.class, name);
    }

    @Test
    void openTasksOfTheLinkedMemberAreListedAndTheLinkCanBeCorrected() throws Exception {
        RequestPostProcessor monique = person("monique.dupont@association.example", "Monique Dupont");
        JsonNode mine = tasks(monique);
        assertTrue(mine.get("memberName").isNull(), "rien n'est deviné à partir du nom affiché");
        assertFalse(mine.get("confirmed").asBoolean());
        assertTrue(mine.get("members").toString().contains("Patrice"));
        assertFalse(mine.get("members").toString().contains("Delphine"), "bénévoles exclus (comme la colonne Responsable)");

        // Une tâche annulée n'est plus à faire : elle sort de « Mes tâches », comme une tâche faite
        long cancelled = jdbc.queryForObject("SELECT MIN(t.id) FROM planning_tasks t JOIN association_events e ON e.id = t.event_id "
                + "WHERE e.season_id = 1 AND LOWER(t.responsible) = 'monique' AND t.status <> 'Fait'", Long.class);
        jdbc.update("UPDATE planning_tasks SET status = 'Annulé' WHERE id = ?", cancelled);
        Integer expected = jdbc.queryForObject("SELECT COUNT(*) FROM planning_tasks t JOIN association_events e ON e.id = t.event_id "
                + "WHERE e.season_id = 1 AND LOWER(t.responsible) = 'monique' AND t.status NOT IN ('Fait', 'Annulé')", Integer.class);
        assertTrue(expected > 0);

        // Le choix « Je suis : … » n'existe plus : le lien se fait par un administrateur
        mvc.perform(put("/api/me/member").with(monique).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"memberName\":\"patrice\"}")).andExpect(status().is4xxClientError());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM user_member_links", Integer.class));
        assertTrue(tasks(monique).get("memberName").isNull());

        RequestPostProcessor admin = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"));
        String link = "/api/member-links/monique.dupont@association.example";
        mvc.perform(put(link).with(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"personId\":" + person("Monique") + "}")).andExpect(status().isOk());
        mine = tasks(monique);
        assertEquals("Monique", mine.get("memberName").asText());
        assertEquals(expected, mine.get("tasks").size());
        String previous = "";
        for (JsonNode t : mine.get("tasks")) {
            assertEquals("Monique", t.get("responsible").asText());
            assertNotEquals("Fait", t.get("status").asText());
            assertNotEquals("Annulé", t.get("status").asText());
            assertNotEquals(cancelled, t.get("id").asLong());
            assertTrue(previous.compareTo(t.get("taskDate").asText()) <= 0, "triées par date");
            previous = t.get("taskDate").asText();
        }

        mvc.perform(put(link).with(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"personId\":" + person("Patrice") + "}")).andExpect(status().isOk());
        mine = tasks(monique);
        assertEquals("Patrice", mine.get("memberName").asText());
        assertTrue(mine.get("confirmed").asBoolean());
        mine.get("tasks").forEach(t -> assertEquals("Patrice", t.get("responsible").asText()));

        // Membre renommé par le bureau : le lien suit le nouveau nom
        long patrice = jdbc.queryForObject("SELECT id FROM members WHERE season_id = 1 AND name = 'Patrice'", Long.class);
        for (String name : List.of("Patrice D.", "Patrice")) {
            mvc.perform(put("/api/members/" + patrice).with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user("bureau").roles("MEMBRE", "BUREAU")).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + name + "\",\"category\":\"MEMBRE\"}"))
                    .andExpect(status().isOk());
            assertEquals(name, tasks(monique).get("memberName").asText());
        }

        // « Pas membre de l'association » (administrateur) : plus de tâches proposées
        mvc.perform(put(link).with(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"personId\":null}")).andExpect(status().isOk());
        mine = tasks(monique);
        assertTrue(mine.get("memberName").isNull());
        assertTrue(mine.get("confirmed").asBoolean());
        assertEquals(0, mine.get("tasks").size());
        mvc.perform(put(link).with(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"personId\":999999}")).andExpect(status().isBadRequest());
    }

    @Test
    void startupWindowIsPersonalAndInheritsTheFormerSetting() throws Exception {
        String path = "/api/me/tasks/startup";
        var one = person("un@association.example", "Un");
        var two = person("deux@association.example", "Deux");
        mvc.perform(put(path).with(one).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}")).andExpect(status().isOk());
        assertFalse(tasks(one).get("startupWindow").asBoolean());
        assertTrue(tasks(two).get("startupWindow").asBoolean());
        jdbc.update("INSERT INTO app_settings (setting_key, setting_value) VALUES ('my_tasks_startup', 'false')");
        assertFalse(tasks(two).get("startupWindow").asBoolean());
        mvc.perform(put(path).with(one).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}")).andExpect(status().isOk());
        mvc.perform(put(path).with(one).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isBadRequest());
        mvc.perform(put(path).with(one).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}")).andExpect(status().isForbidden());
        mvc.perform(put(path).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}")).andExpect(status().isUnauthorized());
        assertTrue(tasks(one).get("startupWindow").asBoolean());
        assertFalse(tasks(two).get("startupWindow").asBoolean());

        var preview = oidcLogin().idToken(t -> t.claim("preferred_username", "admin@association.example"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"),
                        new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY),
                        new SimpleGrantedAuthority(Roles.VIEW_AS_PREFIX + "un@association.example\nUn"));
        assertFalse(tasks(preview).get("startupWindow").asBoolean());
        mvc.perform(put(path).with(preview).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}")).andExpect(status().isForbidden());
        assertTrue(tasks(one).get("startupWindow").asBoolean());
    }

    @Test
    void adminConfirmsTheLink() throws Exception {
        RequestPostProcessor monique = person("monique.dupont@association.example", "Monique Dupont");
        RequestPostProcessor admin = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"));
        // Le compte qui ouvre l'application est proposé aux administrateurs, sans lien (rien n'est deviné)
        mvc.perform(get("/api/me").with(monique)).andExpect(status().isOk());
        mvc.perform(get("/api/member-links").with(monique)).andExpect(status().isForbidden());
        JsonNode account = find(json.readTree(mvc.perform(get("/api/member-links").with(admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()), "monique.dupont@association.example");
        assertEquals("Monique Dupont", account.get("displayName").asText());
        assertEquals("none", account.get("status").asText());
        assertTrue(account.get("memberName").isNull());

        // Confirmation par l'administrateur : plus de choix « Je suis » pour l'utilisateur
        JsonNode links = json.readTree(mvc.perform(put("/api/member-links/monique.dupont@association.example").with(admin).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"personId\":" + person("Patrice") + "}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        account = find(links, "monique.dupont@association.example");
        assertEquals("admin", account.get("status").asText());
        assertEquals("Patrice", account.get("memberName").asText());
        JsonNode mine = tasks(monique);
        assertEquals("Patrice", mine.get("memberName").asText());
        assertTrue(mine.get("confirmed").asBoolean());
        assertTrue(mine.get("adminConfirmed").asBoolean());
        mvc.perform(put("/api/me/member").with(monique).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"memberName\":\"Monique\"}")).andExpect(status().is4xxClientError());
        assertEquals("Patrice", tasks(monique).get("memberName").asText());

        // Compte ajouté avant sa première connexion ; retrait d'un lien
        mvc.perform(put("/api/member-links/capucine.masson@association.example").with(admin).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"personId\":" + person("Capucine") + ",\"displayName\":\"Capucine Masson\"}"))
                .andExpect(status().isOk());
        links = json.readTree(mvc.perform(delete("/api/member-links/monique.dupont@association.example").with(admin).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("none", find(links, "monique.dupont@association.example").get("status").asText());
        assertEquals("Capucine Masson", find(links, "capucine.masson@association.example").get("displayName").asText());
        assertFalse(tasks(monique).get("adminConfirmed").asBoolean());

        // Nom d'affichage modifié par l'administrateur : conservé à la connexion suivante
        mvc.perform(put("/api/member-links/monique.dupont@association.example/name").with(admin).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"Monique D. (trésorier)\"}")).andExpect(status().isOk());
        mvc.perform(get("/api/me").with(monique)).andExpect(status().isOk());
        links = json.readTree(mvc.perform(get("/api/member-links").with(admin)).andReturn().getResponse().getContentAsString());
        assertEquals("Monique D. (trésorier)", find(links, "monique.dupont@association.example").get("displayName").asText());
        // Nom choisi par l'administrateur : affiché dans l'application (bandeau, historique)
        mvc.perform(get("/api/me").with(monique)).andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.displayName").value("Monique D. (trésorier)"));
        assertEquals("Monique Dupont", jdbc.queryForObject(
                "SELECT display_name FROM app_users WHERE username = 'monique.dupont@association.example'", String.class),
                "le nom Microsoft 365 reste enregistré");

        // Suppression du compte : retiré de la liste avec son lien, de retour à sa prochaine connexion
        links = json.readTree(mvc.perform(delete("/api/member-links/capucine.masson@association.example/account").with(admin).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertFalse(links.get("accounts").toString().contains("capucine.masson"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM user_member_links WHERE username = 'capucine.masson@association.example'", Integer.class));
        mvc.perform(delete("/api/member-links/monique.dupont@association.example/account").with(admin).with(csrf())).andExpect(status().isOk());
        mvc.perform(get("/api/me").with(monique)).andExpect(status().isOk());
        links = json.readTree(mvc.perform(get("/api/member-links").with(admin)).andReturn().getResponse().getContentAsString());
        assertEquals("none", find(links, "monique.dupont@association.example").get("status").asText());

        // Compte ajouté à la main avec un identifiant sans lettre ni chiffre : la liste reste lisible, il peut être retiré
        String member = links.get("choices").get(0).get("name").asText();
        links = json.readTree(mvc.perform(put("/api/member-links/__").with(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("personId", links.get("choices").get(0).get("personId").asLong(),
                                "displayName", "Essai"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(member, find(links, "__").get("memberName").asText());
        mvc.perform(get("/api/member-links").with(admin)).andExpect(status().isOk());
        links = json.readTree(mvc.perform(delete("/api/member-links/__/account").with(admin).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertFalse(links.get("accounts").toString().contains("\"__\""));
    }

    private static JsonNode find(JsonNode links, String username) {
        for (JsonNode a : links.get("accounts")) {
            if (a.get("username").asText().equals(username)) return a;
        }
        throw new AssertionError(username + " absent : " + links);
    }

    private JsonNode tasks(RequestPostProcessor who) throws Exception {
        return json.readTree(mvc.perform(get("/api/me/tasks").with(who))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }
}
