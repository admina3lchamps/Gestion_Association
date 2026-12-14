package asso.gestion.security;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Image de profil montrée aux autres membres : annuaire « compte, personne → image » ({@code GET /api/avatars}, sans
 * aucun nom : une image ne se retrouve jamais par un nom affiché) et image servie à part, sous un identifiant qui ne
 * dit pas le compte ({@code GET /api/avatars/{id}}).
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AvatarDirectoryTests {

    private static final String PNG_1 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==";
    private static final String PNG_2 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+ip1sAAAAASUVORK5CYII=";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor autre() {
        return user("autre").roles("MEMBRE");
    }

    @Test
    void imageChosenByAMemberIsShownToTheOtherMembersWithoutAnyName() throws Exception {
        mvc.perform(get("/api/avatars")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/avatars").with(user("invite").roles())).andExpect(status().isForbidden());
        assertEquals(0, directory(autre()).size(), "personne n'a encore choisi d'image");

        setAvatar(PNG_1);
        String microsoftName = jdbc.queryForObject("SELECT display_name FROM app_users WHERE username = 'membre'", String.class);
        jdbc.update("UPDATE app_users SET custom_name = 'Momo' WHERE username = 'membre'");
        jdbc.update("INSERT INTO user_member_links (username, member_name, person_id, admin_confirmed) "
                + "SELECT 'membre', m.name, COALESCE(m.person_id, m.id), TRUE FROM members m WHERE m.season_id = 1 AND m.name = 'Odile'");

        JsonNode entry = onlyEntry(autre());
        String id = entry.get("id").asText();
        String version = entry.get("v").asText();
        assertTrue(id.matches("[0-9a-f]{20}"), id);
        assertFalse(id.contains("membre"), "l'identifiant ne dit pas le compte");
        // Issue #26 : aucun nom dans l'annuaire (ni nom du compte, ni nom choisi, ni nom du membre relié)
        List<String> fields = new ArrayList<>();
        entry.propertyNames().forEach(fields::add);
        assertEquals(List.of("id", "v", "person"), fields, entry.toString());
        for (String name : List.of(microsoftName, "Momo", "Odile")) {
            assertFalse(entry.toString().contains(name), name + " : " + entry);
        }
        long odile = jdbc.queryForObject("SELECT COALESCE(person_id, id) FROM members WHERE season_id = 1 AND name = 'Odile'", Long.class);
        assertEquals(odile, entry.get("person").asLong(), "la personne reliée, par son identifiant");
        assertFalse(entry.toString().contains("base64"), "l'annuaire ne porte pas les images");

        MockHttpServletResponse image = mvc.perform(get("/api/avatars/" + id).param("v", version).with(autre()))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertEquals(MediaType.IMAGE_PNG_VALUE, image.getContentType());
        assertArrayEquals(Base64.getDecoder().decode(PNG_1), image.getContentAsByteArray());
        String cache = image.getHeader("Cache-Control");
        assertTrue(cache != null && cache.contains("private") && cache.contains("immutable"), cache);
        mvc.perform(get("/api/avatars/" + id)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/avatars/0123456789abcdef0123").with(autre())).andExpect(status().isNotFound());

        // Nouvelle image : même identifiant, autre version (l'adresse change, le cache du navigateur est contourné)
        setAvatar(PNG_2);
        JsonNode changed = onlyEntry(autre());
        assertEquals(id, changed.get("id").asText());
        assertNotEquals(version, changed.get("v").asText());
        assertArrayEquals(Base64.getDecoder().decode(PNG_2), mvc.perform(get("/api/avatars/" + id).with(autre()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());

        // Compte retiré de la liste par un administrateur : plus d'image pour les autres
        jdbc.update("UPDATE app_users SET hidden = TRUE WHERE username = 'membre'");
        assertEquals(0, directory(autre()).size());
        mvc.perform(get("/api/avatars/" + id).with(autre())).andExpect(status().isNotFound());
        jdbc.update("UPDATE app_users SET hidden = FALSE WHERE username = 'membre'");
        assertEquals(1, directory(autre()).size());

        // Image retirée par son propriétaire : les initiales reviennent pour tous
        mvc.perform(delete("/api/me/avatar").with(membre()).with(csrf())).andExpect(status().isOk());
        assertEquals(0, directory(autre()).size());
        mvc.perform(get("/api/avatars/" + id).with(autre())).andExpect(status().isNotFound());

        // Compte sans lien enregistré, dont l'identifiant est le nom d'un membre : aucun membre n'est deviné
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(DISTINCT name) FROM members WHERE name = 'Christophe'", Integer.class));
        mvc.perform(put("/api/me/avatar").with(user("christophe").roles("MEMBRE")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"image\":\"data:image/png;base64," + PNG_1 + "\"}")).andExpect(status().isOk());
        JsonNode christophe = onlyEntry(autre());
        assertTrue(christophe.get("person").isNull(), christophe.toString());
        assertEquals(AvatarController.keyOf("christophe"), christophe.get("id").asText());

        // Contenu qui n'est pas une image, enregistré sur la seule foi de son en-tête : jamais servi aux autres
        mvc.perform(put("/api/me/avatar").with(autre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"image\":\"data:image/png;base64,PGh0bWw+PC9odG1sPg==\"}")).andExpect(status().isOk());
        String fake = AvatarController.keyOf("autre");
        boolean listed = false;
        for (JsonNode e : directory(membre())) {
            listed |= fake.equals(e.get("id").asText());
        }
        assertTrue(listed);
        mvc.perform(get("/api/avatars/" + fake).with(membre())).andExpect(status().isNotFound());
    }

    /**
     * L'image se retrouve par le compte et par la personne, pas seulement par le nom affiché : l'annuaire dit la
     * personne reliée à chaque compte, et les réponses qui nomment un compte portent la clé de son image.
     */
    @Test
    void imageIsFoundByAccountAndPersonWhateverTheDisplayedName() throws Exception {
        long odile = jdbc.queryForObject("SELECT COALESCE(person_id, id) FROM members WHERE season_id = 1 AND name = 'Odile'", Long.class);
        jdbc.update("INSERT INTO app_users (username, display_name, last_seen) VALUES ('membre', 'Prénom Sans Rapport', CURRENT_TIMESTAMP)");
        setAvatar(PNG_1);
        jdbc.update("INSERT INTO user_member_links (username, member_name, person_id, admin_confirmed) VALUES ('membre', 'Odile', ?, TRUE)", odile);

        JsonNode entry = onlyEntry(autre());
        String key = entry.get("id").asText();
        assertEquals(odile, entry.get("person").asLong(), entry.toString());
        assertEquals(key, AvatarController.keyOf(" Membre "), "la clé ne dépend ni de la casse ni des espaces");

        // Deux comptes de la même personne, chacun avec son image : celui ouvert le plus récemment est le premier
        jdbc.update("INSERT INTO app_users (username, display_name, last_seen) VALUES ('membre2', 'Odile bis', TIMESTAMP '2020-01-01 00:00:00')");
        mvc.perform(put("/api/me/avatar").with(user("membre2").roles("MEMBRE")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"image\":\"data:image/png;base64," + PNG_2 + "\"}")).andExpect(status().isOk());
        jdbc.update("UPDATE app_users SET last_seen = TIMESTAMP '2020-01-01 00:00:00' WHERE username = 'membre2'");
        jdbc.update("INSERT INTO user_member_links (username, member_name, person_id, admin_confirmed) VALUES ('membre2', 'Odile', ?, TRUE)", odile);
        JsonNode both = directory(autre());
        assertEquals(2, both.size());
        assertEquals(key, both.get(0).get("id").asText(), both.toString());
        assertEquals(odile, both.get(1).get("person").asLong());
        // Lien non confirmé par un administrateur : aucune personne
        jdbc.update("UPDATE user_member_links SET admin_confirmed = FALSE WHERE username = 'membre2'");
        assertTrue(directory(autre()).get(1).get("person").isNull());

        // Commentaire : la clé de l'image de son auteur
        JsonNode comments = json.readTree(mvc.perform(post("/api/comments").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetType\":\"task\",\"targetId\":1,\"body\":\"Salle réservée\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(key, comments.get(0).get("createdByKey").asText(), comments.toString());

        // Historique : la clé du compte qui a fait la modification
        JsonNode changes = json.readTree(mvc.perform(get("/api/changes").with(user("admin").roles("MEMBRE", "BUREAU", "ADMIN")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        JsonNode change = null;
        for (JsonNode c : changes) {
            if ("membre".equals(c.get("username").asText())) {
                change = c;
            }
        }
        assertNotNull(change, changes.toString());
        assertEquals(key, change.get("avatarKey").asText());

        // Présences : chaque ligne porte la personne du membre
        JsonNode rows = json.readTree(mvc.perform(get("/api/dashboard").with(autre())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).get("memberMatrix").get("rows");
        boolean found = false;
        for (JsonNode row : rows) {
            assertTrue(row.hasNonNull("personId"), row.toString());
            if ("Odile".equals(row.get("name").asText())) {
                found = odile == row.get("personId").asLong();
            }
        }
        assertTrue(found, rows.toString());

        // Comptes et membres (administrateurs) : la clé de chaque compte
        JsonNode accounts = json.readTree(mvc.perform(get("/api/member-links").with(user("admin").roles("MEMBRE", "BUREAU", "ADMIN")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("accounts");
        boolean linked = false;
        for (JsonNode a : accounts) {
            assertEquals(AvatarController.keyOf(a.get("username").asText()), a.get("key").asText());
            linked |= "membre".equals(a.get("username").asText());
        }
        assertTrue(linked, accounts.toString());

        // Messagerie : la clé de l'expéditeur et de chaque personne
        long general = jdbc.queryForObject("SELECT id FROM chat_conversations WHERE kind = 'GENERAL'", Long.class);
        JsonNode sent = json.readTree(mvc.perform(post("/api/chat/conversations/" + general + "/messages").with(membre()).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"Bonjour\"}")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(key, sent.get("senderKey").asText(), sent.toString());
        JsonNode page = json.readTree(mvc.perform(get("/api/chat/conversations/" + general + "/messages").with(autre()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(key, page.get("messages").get(0).get("senderKey").asText(), page.toString());
        JsonNode people = json.readTree(mvc.perform(get("/api/chat/users").with(autre())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        for (JsonNode p : people) {
            assertEquals(AvatarController.keyOf(p.get("username").asText()), p.get("key").asText(), p.toString());
        }

        // Sondage : la clé de son auteur
        JsonNode poll = json.readTree(mvc.perform(post("/api/polls").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Date\",\"description\":\"\",\"pollType\":\"CHOICE\",\"allowMultiple\":false,"
                                + "\"options\":[{\"label\":\"A\"},{\"label\":\"B\"}]}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(key, poll.get("createdByKey").asText(), poll.toString());
    }

    private void setAvatar(String base64) throws Exception {
        mvc.perform(put("/api/me/avatar").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"image\":\"data:image/png;base64," + base64 + "\"}")).andExpect(status().isOk());
    }

    private JsonNode directory(RequestPostProcessor who) throws Exception {
        return json.readTree(mvc.perform(get("/api/avatars").with(who)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode onlyEntry(RequestPostProcessor who) throws Exception {
        JsonNode all = directory(who);
        assertEquals(1, all.size(), all.toString());
        return all.get(0);
    }
}
