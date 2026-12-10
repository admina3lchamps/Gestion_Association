package asso.gestion.festival;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class FestivalTests {
    private static final String FESTIVAL = "/api/festival";
    private static final String PERSON = "{\"name\":\"Camille Exemple\",\"organization\":\"Comité partenaire\",\"role\":\"Accueil\"}";
    private final RequestPostProcessor member = user("membre").roles("MEMBRE");
    private final RequestPostProcessor bureau = user("bureau").roles("MEMBRE", "BUREAU");
    private final RequestPostProcessor admin = user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void whenEnabledMembersConsultButOnlyTheBureauManagesParticipants() throws Exception {
        mvc.perform(get(FESTIVAL + "/participants").with(member)).andExpect(status().isNotFound());
        send(put("/api/settings"), bureau, "{\"festivalEnabled\":true}").andExpect(status().isForbidden());
        enable();
        mvc.perform(get(FESTIVAL + "/participants").with(member)).andExpect(status().isOk())
                .andExpect(jsonPath("$.participants").isEmpty());
        send(post(FESTIVAL + "/participants"), member, PERSON).andExpect(status().isForbidden());
        long id = read(send(post(FESTIVAL + "/participants"), bureau, PERSON)).get("id").longValue();
        mvc.perform(get(FESTIVAL + "/participants").with(member)).andExpect(status().isOk())
                .andExpect(jsonPath("$.participants[0].name").value("Camille Exemple"))
                .andExpect(jsonPath("$.participants[0].organization").value("Comité partenaire"));
        send(put(FESTIVAL + "/participants/{id}", id), bureau, PERSON.replace("Accueil", "Installation"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("Installation"));
        mvc.perform(delete(FESTIVAL + "/participants/{id}", id).with(member).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete(FESTIVAL + "/participants/{id}", id).with(bureau).with(csrf())).andExpect(status().isNoContent());
    }

    @Test
    void isolatesStockAndRestrictsAdministrativeEntries() throws Exception {
        enable();
        String article = "{\"name\":\"Banderole de test\",\"category\":\"Matériel\",\"quantity\":2}";
        // Comme le stock général, celui de la fête s'alimente par les membres (FestivalStockTests)
        read(send(post(FESTIVAL + "/stocks"), member, article));
        mvc.perform(get(FESTIVAL + "/stocks").with(member)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("Banderole de test"));
        mvc.perform(get("/api/stocks").with(member)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", not(hasItem("Banderole de test"))));
        send(post(FESTIVAL + "/administrative"), bureau, "{\"name\":\"Convention\",\"notes\":\"À préparer\"}")
                .andExpect(status().isOk());
        assertFalse(jdbc.queryForMap("SELECT * FROM festival_admin_entries").containsValue("À préparer"));
        assertTrue(jdbc.queryForObject("SELECT notes_enc FROM festival_admin_entries", String.class).startsWith("enc:v1:"));
        mvc.perform(get(FESTIVAL + "/administrative").with(member)).andExpect(status().isForbidden());
        mvc.perform(get(FESTIVAL + "/administrative").with(bureau)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("Convention"))
                .andExpect(jsonPath("$[0].notes").value("À préparer"));
        // Comme les mots de passe et la comptabilité : en clair dans le fichier, qui se relit avec une autre clé
        var backup = read(send(post("/api/backup/export"), admin, ""));
        assertEquals("À préparer", backup.path("tables").path("festival_admin_entries").get(0).path("notes_enc").stringValue());
        send(post("/api/backup/import"), admin, backup.toString()).andExpect(status().isOk());
        assertTrue(jdbc.queryForObject("SELECT notes_enc FROM festival_admin_entries", String.class).startsWith("enc:v1:"));
        mvc.perform(get(FESTIVAL + "/administrative").with(bureau)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].notes").value("À préparer"));
        mvc.perform(get("/api/admin-accounts").with(bureau)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", not(hasItem("Convention"))));
        send(put("/api/settings"), admin, "{\"festivalEnabled\":false}").andExpect(status().isOk());
        mvc.perform(get(FESTIVAL + "/stocks").with(member)).andExpect(status().isNotFound());
        enable();
        mvc.perform(get(FESTIVAL + "/administrative").with(bureau)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("Convention"));
    }

    private void enable() throws Exception {
        send(put("/api/settings"), admin, "{\"festivalEnabled\":true}").andExpect(status().isOk())
                .andExpect(jsonPath("$.festivalEnabled").value(true));
    }

    private ResultActions send(MockHttpServletRequestBuilder request, RequestPostProcessor who, String body) throws Exception {
        return mvc.perform(request.with(who).with(csrf()).contentType(APPLICATION_JSON).content(body));
    }

    private JsonNode read(ResultActions actions) throws Exception {
        return json.readTree(actions.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }
}
