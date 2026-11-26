package asso.gestion.mytasks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import asso.gestion.security.CurrentUserService.CurrentUser;
import asso.gestion.security.CurrentUserService.Profile;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** « Mes tâches » : membre deviné à partir du nom, ou lien fixé par un administrateur. */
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

    private static CurrentUser user(String login, String displayName) {
        return new CurrentUser(login, displayName, true, false, false, false, Profile.MEMBRE);
    }

    @Test
    void memberIsGuessedFromDisplayNameOrLogin() {
        List<String> members = List.of("Patrice", "Monique", "Pierre-Yves", "Anne-Laure", "Maëlle", "Violette");
        assertEquals(Optional.of("Monique"), MyTasksService.guess(user("monique.dupont@asso.example", "Monique Dupont"), members));
        assertEquals(Optional.of("Pierre-Yves"), MyTasksService.guess(user("py@asso.example", "Pierre-Yves Durand"), members));
        assertEquals(Optional.of("Anne-Laure"), MyTasksService.guess(user("x@asso.example", "ANNE-LAURE Petit"), members));
        assertEquals(Optional.of("Maëlle"), MyTasksService.guess(user("maelle.masson@asso.example", "M. Masson"), members),
                "identifiant de connexion, sans accents");
        assertEquals(Optional.empty(), MyTasksService.guess(user("president@asso.example", "Président Asso"), members));
        // « Anne » seul ne correspond à aucun membre (« Anne-Laure » demande le nom complet)
        assertEquals(Optional.empty(), MyTasksService.guess(user("anne@asso.example", "Anne Dupuis"), members));
        // Identifiant sans lettre ni chiffre (faute de frappe à l'ajout d'un compte) : rien à deviner, sans erreur
        for (String login : List.of("__", "@", "._", ".", "_@")) {
            assertEquals(Optional.empty(), MyTasksService.guess(user(login, login), members), login);
        }
    }

    @Test
    void openTasksOfTheLinkedMemberAreListedAndTheLinkCanBeCorrected() throws Exception {
        RequestPostProcessor monique = person("monique.dupont@association.example", "Monique Dupont");
        JsonNode mine = tasks(monique);
        assertEquals("Monique", mine.get("memberName").asText(), "deviné à partir du nom affiché");
        assertFalse(mine.get("confirmed").asBoolean());
        assertTrue(mine.get("members").toString().contains("Patrice"));
        assertFalse(mine.get("members").toString().contains("Delphine"), "bénévoles exclus (comme la colonne Responsable)");

        Integer expected = jdbc.queryForObject("SELECT COUNT(*) FROM planning_tasks t JOIN association_events e ON e.id = t.event_id "
                + "WHERE e.season_id = 1 AND LOWER(t.responsible) = 'monique' AND t.status <> 'Fait'", Integer.class);
        assertTrue(expected > 0);
        assertEquals(expected, mine.get("tasks").size());
        String previous = "";
        for (JsonNode t : mine.get("tasks")) {
            assertEquals("Monique", t.get("responsible").asText());
            assertNotEquals("Fait", t.get("status").asText());
            assertTrue(previous.compareTo(t.get("taskDate").asText()) <= 0, "triées par date");
            previous = t.get("taskDate").asText();
        }

        // Le choix « Je suis : … » n'existe plus : le lien se fait par un administrateur
        mvc.perform(put("/api/me/member").with(monique).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"memberName\":\"patrice\"}")).andExpect(status().is4xxClientError());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM user_member_links", Integer.class));
        assertEquals("Monique", tasks(monique).get("memberName").asText());

        RequestPostProcessor admin = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"));
        String link = "/api/member-links/monique.dupont@association.example";
        mvc.perform(put(link).with(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"memberName\":\"patrice\"}")).andExpect(status().isOk());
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
                .content("{\"memberName\":null}")).andExpect(status().isOk());
        mine = tasks(monique);
        assertTrue(mine.get("memberName").isNull());
        assertTrue(mine.get("confirmed").asBoolean());
        assertEquals(0, mine.get("tasks").size());
        mvc.perform(put(link).with(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"memberName\":\"Inconnu\"}")).andExpect(status().isBadRequest());

        // Fenêtre « Mes tâches à venir » à l'ouverture de l'application : réglage des administrateurs
        assertTrue(mine.get("startupWindow").asBoolean());
        mvc.perform(put("/api/settings").with(monique).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"myTasksStartup\":false}")).andExpect(status().isForbidden());
        assertTrue(tasks(monique).get("startupWindow").asBoolean());
        mvc.perform(put("/api/settings").with(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"myTasksStartup\":false}")).andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.myTasksStartup").value(false));
        assertFalse(tasks(monique).get("startupWindow").asBoolean());
        mvc.perform(put("/api/settings").with(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"readOnlyMode\":false}")).andExpect(status().isOk());
        assertFalse(tasks(monique).get("startupWindow").asBoolean(), "réglage absent de la demande : inchangé");
    }

    @Test
    void adminConfirmsTheLink() throws Exception {
        RequestPostProcessor monique = person("monique.dupont@association.example", "Monique Dupont");
        RequestPostProcessor admin = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"));
        // Le compte qui ouvre l'application est proposé aux administrateurs, avec le membre deviné
        mvc.perform(get("/api/me").with(monique)).andExpect(status().isOk());
        mvc.perform(get("/api/member-links").with(monique)).andExpect(status().isForbidden());
        JsonNode account = find(json.readTree(mvc.perform(get("/api/member-links").with(admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()), "monique.dupont@association.example");
        assertEquals("Monique Dupont", account.get("displayName").asText());
        assertEquals("guess", account.get("status").asText());
        assertEquals("Monique", account.get("guess").asText());

        // Confirmation par l'administrateur : plus de choix « Je suis » pour l'utilisateur
        JsonNode links = json.readTree(mvc.perform(put("/api/member-links/monique.dupont@association.example").with(admin).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"memberName\":\"patrice\"}"))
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
                        .contentType(MediaType.APPLICATION_JSON).content("{\"memberName\":\"Capucine\",\"displayName\":\"Capucine Masson\"}"))
                .andExpect(status().isOk());
        links = json.readTree(mvc.perform(delete("/api/member-links/monique.dupont@association.example").with(admin).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("guess", find(links, "monique.dupont@association.example").get("status").asText());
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
        assertEquals("guess", find(links, "monique.dupont@association.example").get("status").asText());

        // Compte ajouté à la main avec un identifiant sans lettre ni chiffre : la liste reste lisible, il peut être retiré
        String member = links.get("members").get(0).asText();
        links = json.readTree(mvc.perform(put("/api/member-links/__").with(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("memberName", member, "displayName", "Essai"))))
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
