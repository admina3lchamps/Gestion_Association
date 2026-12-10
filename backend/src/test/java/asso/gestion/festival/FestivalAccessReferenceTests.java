package asso.gestion.festival;

import asso.gestion.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Espace fermé ouvert aux administrateurs ; associations et rôles des participants. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class FestivalAccessReferenceTests {
    private static final String FESTIVAL = "/api/festival";
    private final RequestPostProcessor member = user("membre").roles("MEMBRE");
    private final RequestPostProcessor bureau = user("bureau").roles("MEMBRE", "BUREAU");
    private final RequestPostProcessor admin = user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void closedSpaceStaysOpenToAdministratorsOnly() throws Exception {
        // Espace fermé (valeur par défaut) : l'administrateur prépare participants, stock et Administratif
        read(mvc.perform(get(FESTIVAL + "/participants").with(admin)));
        send(post(FESTIVAL + "/participants"), admin, "{\"name\":\"Camille Exemple\"}").andExpect(status().isOk());
        read(mvc.perform(get(FESTIVAL + "/stocks").with(admin)));
        send(post(FESTIVAL + "/stocks"), admin, "{\"name\":\"Nappes\",\"quantity\":3}").andExpect(status().isOk());
        read(mvc.perform(get(FESTIVAL + "/stocks/categories").with(admin)));
        read(mvc.perform(get(FESTIVAL + "/administrative").with(admin)));
        send(post(FESTIVAL + "/administrative"), admin, "{\"name\":\"Convention\"}").andExpect(status().isOk());
        read(mvc.perform(get(FESTIVAL + "/administrative/categories").with(admin)));
        send(post(FESTIVAL + "/organizations"), admin, "{\"name\":\"Comité partenaire\"}").andExpect(status().isOk());

        // Membre et bureau : introuvable, lecture comme écriture
        for (RequestPostProcessor who : List.of(member, bureau)) {
            mvc.perform(get(FESTIVAL + "/participants").with(who)).andExpect(status().isNotFound());
            mvc.perform(get(FESTIVAL + "/stocks").with(who)).andExpect(status().isNotFound());
            mvc.perform(get(FESTIVAL + "/administrative").with(who)).andExpect(status().isNotFound());
            mvc.perform(get(FESTIVAL + "/administrative/categories").with(who)).andExpect(status().isNotFound());
            mvc.perform(get(FESTIVAL + "/organizations").with(who)).andExpect(status().isNotFound());
            mvc.perform(get(FESTIVAL + "/roles").with(who)).andExpect(status().isNotFound());
        }
        send(post(FESTIVAL + "/participants"), bureau, "{\"name\":\"Autre\"}").andExpect(status().isNotFound());
        send(post(FESTIVAL + "/stocks"), member, "{\"name\":\"Verres\"}").andExpect(status().isNotFound());
        send(post(FESTIVAL + "/administrative"), bureau, "{\"name\":\"Assurance\"}").andExpect(status().isNotFound());
        send(post(FESTIVAL + "/roles"), bureau, "{\"name\":\"Accueil\"}").andExpect(status().isNotFound());

        // Administrateur en « Vue : Bureau » : il voit ce que voit le bureau
        MockHttpSession session = new MockHttpSession();
        var adminLogin = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        mvc.perform(get("/api/me").session(session).with(adminLogin)).andExpect(status().isOk());
        mvc.perform(post("/api/me/view-as").session(session).with(adminLogin).with(csrf())
                .contentType(APPLICATION_JSON).content("{\"profile\":\"BUREAU\"}")).andExpect(status().isOk());
        mvc.perform(get(FESTIVAL + "/participants").session(session)).andExpect(status().isNotFound());
        mvc.perform(get(FESTIVAL + "/stocks").session(session)).andExpect(status().isNotFound());
        mvc.perform(get(FESTIVAL + "/administrative").session(session)).andExpect(status().isNotFound());
    }

    @Test
    void organizationsAndRolesFollowTheParticipants() throws Exception {
        enable();
        // Ajout : bureau seulement ; doublon refusé sans tenir compte de la casse
        send(post(FESTIVAL + "/organizations"), member, "{\"name\":\"Comité partenaire\"}").andExpect(status().isForbidden());
        send(post(FESTIVAL + "/organizations"), bureau, "{\"name\":\"Comité partenaire\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$[0]").value("Comité partenaire"));
        send(post(FESTIVAL + "/organizations"), bureau, "{\"name\":\"comité PARTENAIRE\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Ce nom est déjà utilisé"));
        send(post(FESTIVAL + "/roles"), bureau, "{\"name\":\"Ligne 1\\nLigne 2\"}").andExpect(status().isBadRequest());
        send(post(FESTIVAL + "/roles"), bureau, "{\"name\":\"" + "r".repeat(161) + "\"}").andExpect(status().isBadRequest());

        // Liste : catalogue et valeurs déjà saisies sur un participant, triées, sans vide
        long camille = read(send(post(FESTIVAL + "/participants"), bureau,
                "{\"name\":\"Camille Exemple\",\"organization\":\"Amicale\",\"role\":\"Accueil\"}")).get("id").longValue();
        send(post(FESTIVAL + "/participants"), bureau, "{\"name\":\"Dominique Exemple\"}").andExpect(status().isOk());
        assertEquals(List.of("Amicale", "Comité partenaire"), names(mvc.perform(get(FESTIVAL + "/organizations").with(member))));
        assertEquals(List.of("Accueil"), names(mvc.perform(get(FESTIVAL + "/roles").with(member))));

        // Saison terminée : ses participants gardent leur texte et n'alimentent pas la liste
        long past = jdbc.queryForObject("SELECT MIN(start_year) FROM seasons", Integer.class) - 1;
        jdbc.update("INSERT INTO seasons (start_year) VALUES (?)", past);
        long pastSeason = jdbc.queryForObject("SELECT id FROM seasons WHERE start_year = ?", Long.class, past);
        jdbc.update("INSERT INTO festival_participants (season_id, name, organization, role_label) VALUES (?, ?, ?, ?)",
                pastSeason, "Ancien participant", "Amicale", "Ancien rôle");
        assertEquals(List.of("Accueil"), names(mvc.perform(get(FESTIVAL + "/roles").with(member))));

        // Renommage : saisons modifiables seulement
        send(put(FESTIVAL + "/organizations/rename"), member, "{\"from\":\"Amicale\",\"to\":\"Amicale laïque\"}")
                .andExpect(status().isForbidden());
        send(put(FESTIVAL + "/organizations/rename"), bureau, "{\"from\":\"Amicale\",\"to\":\"Comité Partenaire\"}")
                .andExpect(status().isBadRequest());
        assertEquals(List.of("Amicale laïque", "Comité partenaire"), names(send(put(FESTIVAL + "/organizations/rename"),
                bureau, "{\"from\":\"Amicale\",\"to\":\"Amicale laïque\"}")));
        assertEquals("Amicale laïque", column("organization", camille));
        assertEquals("Amicale", jdbc.queryForObject(
                "SELECT organization FROM festival_participants WHERE season_id = ?", String.class, pastSeason));

        // L'auteur annule lui-même son renommage
        long change = read(mvc.perform(get("/api/my-changes/last").with(bureau))).get("id").longValue();
        mvc.perform(post("/api/my-changes/{id}/undo", change).with(bureau).with(csrf())).andExpect(status().isOk());
        assertEquals("Amicale", column("organization", camille));
        assertEquals(List.of("Amicale", "Comité partenaire"), names(mvc.perform(get(FESTIVAL + "/organizations").with(member))));

        // Suppression refusée tant qu'un participant d'une saison modifiable porte la valeur
        names(send(put(FESTIVAL + "/roles/rename"), bureau, "{\"from\":\"Accueil\",\"to\":\"Buvette\"}"));
        assertEquals("Buvette", column("role_label", camille));
        mvc.perform(delete(FESTIVAL + "/roles").param("name", "Buvette").with(member).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(delete(FESTIVAL + "/roles").param("name", "Buvette").with(bureau).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Ce choix est porté par des participants. Réaffectez-les avant de le supprimer."));
        send(put(FESTIVAL + "/participants/{id}", camille), bureau, "{\"name\":\"Camille Exemple\",\"organization\":\"Amicale\"}")
                .andExpect(status().isOk());
        mvc.perform(delete(FESTIVAL + "/roles").param("name", "Buvette").with(bureau).with(csrf()))
                .andExpect(status().isNoContent());
        assertEquals(List.of(), names(mvc.perform(get(FESTIVAL + "/roles").with(member))));

        // Valeur portée seulement dans une saison terminée : absente de la liste, elle se retire du catalogue
        assertEquals(List.of("Ancien rôle"), names(send(post(FESTIVAL + "/roles"), bureau, "{\"name\":\"Ancien rôle\"}")));
        mvc.perform(delete(FESTIVAL + "/roles").param("name", "Ancien rôle").with(bureau).with(csrf()))
                .andExpect(status().isNoContent());
        assertEquals(List.of(), names(mvc.perform(get(FESTIVAL + "/roles").with(member))));
        assertEquals("Ancien rôle", jdbc.queryForObject(
                "SELECT role_label FROM festival_participants WHERE season_id = ?", String.class, pastSeason));
        mvc.perform(delete(FESTIVAL + "/organizations").param("name", "Comité partenaire").with(bureau).with(csrf()))
                .andExpect(status().isNoContent());
        assertEquals(List.of("Amicale"), names(mvc.perform(get(FESTIVAL + "/organizations").with(member))));
    }

    private String column(String column, long participant) {
        return jdbc.queryForObject("SELECT " + column + " FROM festival_participants WHERE id = ?", String.class, participant);
    }

    private void enable() throws Exception {
        send(put("/api/settings"), admin, "{\"festivalEnabled\":true}").andExpect(status().isOk());
    }

    private ResultActions send(MockHttpServletRequestBuilder request, RequestPostProcessor who, String body) throws Exception {
        return mvc.perform(request.with(who).with(csrf()).contentType(APPLICATION_JSON).content(body));
    }

    private JsonNode read(ResultActions actions) throws Exception {
        return json.readTree(actions.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }

    private List<String> names(ResultActions actions) throws Exception {
        List<String> names = new ArrayList<>();
        read(actions).forEach(node -> names.add(node.stringValue()));
        return names;
    }
}
