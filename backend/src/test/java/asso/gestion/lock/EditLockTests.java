package asso.gestion.lock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import asso.gestion.CleanDatabaseTestConfig;
import asso.gestion.model.PlanningTask;
import asso.gestion.repository.PlanningTaskRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Verrous d'édition par l'API : droits selon le type de ligne et refus des modifications concurrentes (409). */
@SpringBootTest
@ActiveProfiles("test")
@Import(CleanDatabaseTestConfig.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class EditLockTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private PlanningTaskRepository taskRepository;

    private static RequestPostProcessor person(String login, String fullName, String... roles) {
        return oidcLogin()
                .idToken(t -> t.claim("preferred_username", login).claim("name", fullName))
                .authorities(java.util.Arrays.stream(roles)
                        .<org.springframework.security.core.GrantedAuthority>map(r ->
                                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + r))
                        .toList());
    }

    private static RequestPostProcessor marie() {
        return person("marie@association.example", "Marie Dupont", "MEMBRE");
    }

    private static RequestPostProcessor justine() {
        return person("justine@association.example", "Justine Masson", "MEMBRE", "BUREAU");
    }

    @Test
    void lockedRowShowsEditorAndRejectsOtherPeoplesChanges() throws Exception {
        mvc.perform(put("/api/locks/task/1").with(marie()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Marie Dupont"))
                .andExpect(jsonPath("$.mine").value(true));

        // Les autres voient qui édite la ligne
        JsonNode locks = json.readTree(mvc.perform(get("/api/locks").with(justine()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(1, locks.size());
        assertEquals("task", locks.get(0).get("type").asText());
        assertEquals(1, locks.get(0).get("id").asLong());
        assertEquals("Marie Dupont", locks.get(0).get("displayName").asText());
        assertFalse(locks.get(0).get("mine").asBoolean());

        // Verrou refusé et modification refusée pour une autre personne
        mvc.perform(put("/api/locks/task/1").with(justine()).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.lockedBy").value("Marie Dupont"));
        mvc.perform(put("/api/tasks/1").with(justine()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(taskBody(1L, "Fait")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Marie Dupont")));
        mvc.perform(delete("/api/tasks/1").with(justine()).with(csrf())).andExpect(status().isConflict());

        // La personne qui édite peut enregistrer ; une autre ligne reste modifiable par les autres
        mvc.perform(put("/api/tasks/1").with(marie()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(taskBody(1L, "En cours")))
                .andExpect(status().isOk());
        assertEquals("En cours", taskRepository.findById(1L).orElseThrow().getStatus());
        mvc.perform(put("/api/tasks/2").with(justine()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(taskBody(2L, "Fait")))
                .andExpect(status().isOk());

        // Une autre personne ne peut pas libérer le verrou ; après libération, la ligne est de nouveau modifiable
        mvc.perform(delete("/api/locks/task/1").with(justine()).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(put("/api/tasks/1").with(justine()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(taskBody(1L, "Fait")))
                .andExpect(status().isConflict());
        mvc.perform(delete("/api/locks/task/1").with(marie()).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(put("/api/tasks/1").with(justine()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(taskBody(1L, "Fait")))
                .andExpect(status().isOk());
        assertTrue(json.readTree(mvc.perform(get("/api/locks").with(justine())).andReturn().getResponse().getContentAsString()).isEmpty());
    }

    @Test
    void memberLockProtectsAttendancesAndBureauRowsNeedBureauRights() throws Exception {
        mvc.perform(put("/api/locks/member/1").with(justine()).with(csrf())).andExpect(status().isOk());
        String attendance = json.writeValueAsString(Map.of("memberId", 1, "eventId", 1, "status", "Présent"));
        mvc.perform(put("/api/attendances").with(marie()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(attendance))
                .andExpect(status().isConflict());

        // Événements et entrées administratives sans propriétaire : verrou réservé au bureau (mêmes droits que la modification)
        mvc.perform(put("/api/locks/event/1").with(marie()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(put("/api/locks/admin/1").with(marie()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(put("/api/locks/admin/1").with(justine()).with(csrf())).andExpect(status().isOk());
        mvc.perform(put("/api/locks/contact/1").with(justine()).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(put("/api/locks/inconnu/1").with(justine()).with(csrf())).andExpect(status().isBadRequest());
    }

    private String taskBody(long id, String status) throws Exception {
        PlanningTask t = taskRepository.findById(id).orElseThrow();
        return json.writeValueAsString(Map.of(
                "eventId", t.getEvent().getId(),
                "description", t.getDescription(),
                "offsetValue", t.getOffsetValue(),
                "offsetUnit", t.getOffsetUnit(),
                "status", status,
                "responsible", t.getResponsible()));
    }
}
