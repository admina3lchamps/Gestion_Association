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
 * Image de profil montrée aux autres membres : annuaire « noms → image » ({@code GET /api/avatars}) et image servie
 * à part, sous un identifiant qui ne dit pas le compte ({@code GET /api/avatars/{id}}).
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
    void imageChosenByAMemberIsShownToTheOtherMembersUnderEveryNameOfTheAccount() throws Exception {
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
        List<String> names = new ArrayList<>();
        entry.get("names").forEach(n -> names.add(n.asText()));
        assertTrue(names.containsAll(List.of(microsoftName, "Momo", "Odile")), names.toString());
        assertEquals(names.stream().distinct().count(), names.size(), "aucun nom en double");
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
        List<String> guessed = new ArrayList<>();
        onlyEntry(autre()).get("names").forEach(n -> guessed.add(n.asText()));
        assertFalse(guessed.contains("Christophe"), guessed.toString());

        // Contenu qui n'est pas une image, enregistré sur la seule foi de son en-tête : jamais servi aux autres
        mvc.perform(put("/api/me/avatar").with(autre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"image\":\"data:image/png;base64,PGh0bWw+PC9odG1sPg==\"}")).andExpect(status().isOk());
        String fake = null;
        for (JsonNode e : directory(membre())) {
            if (e.get("names").toString().contains("autre")) {
                fake = e.get("id").asText();
            }
        }
        assertNotNull(fake);
        mvc.perform(get("/api/avatars/" + fake).with(membre())).andExpect(status().isNotFound());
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
