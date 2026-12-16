package asso.gestion.history;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import asso.gestion.model.PlanningTask;
import asso.gestion.model.Season;
import asso.gestion.repository.MemberRepository;
import asso.gestion.repository.PlanningTaskRepository;
import asso.gestion.repository.SeasonRepository;
import asso.gestion.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Bouton « Annuler » de la barre du haut : chacun annule ses propres actions des 24 dernières heures
 * ({@code /api/my-changes}), jamais celles d'un autre, et jamais au-delà de ce que ses droits permettent.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class OwnUndoTests {

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private PlanningTaskRepository taskRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SeasonRepository seasonRepository;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor autre() {
        return user("autre").roles("MEMBRE");
    }

    private static RequestPostProcessor admin() {
        return user("admin").authorities(
                new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
    }

    @Test
    void memberUndoesTheirOwnLastActionsOneByOne() throws Exception {
        String status1 = statusOf(1L);
        String status2 = statusOf(2L);

        mvc.perform(get("/api/my-changes/last")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/my-changes/last").with(membre())).andExpect(status().isNoContent());

        setStatus(1L, "En cours", membre());
        long first = lastChangeId();
        setStatus(2L, "En cours", membre());
        long second = lastChangeId();

        JsonNode last = last(membre());
        assertEquals(second, last.get("id").asLong(), "la dernière action de la personne connectée");
        assertTrue(last.get("label").asText().startsWith("Modification de la tâche"), last.toString());
        assertNotNull(last.get("createdAt"));

        // L'action d'un autre n'existe pas pour moi : ni proposée, ni annulable
        mvc.perform(get("/api/my-changes/last").with(autre())).andExpect(status().isNoContent());
        mvc.perform(post("/api/my-changes/" + second + "/undo").with(autre()).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(post("/api/my-changes/" + second + "/undo").with(csrf())).andExpect(status().isUnauthorized());
        assertEquals("En cours", statusOf(2L));

        JsonNode undone = undo(second, membre());
        assertEquals(second, undone.get("undone").get("id").asLong());
        assertEquals(first, undone.get("next").get("id").asLong(), "l'appui suivant annulera l'action d'avant");
        assertEquals(status2, statusOf(2L));
        assertEquals("En cours", statusOf(1L));
        long annulation = lastChangeId();
        assertEquals("membre", jdbc.queryForObject("SELECT username FROM change_log WHERE id = ? AND revert_of_id = ?",
                String.class, annulation, second), "l'annulation est inscrite dans l'Historique, au nom de son auteur");

        // Ni l'action déjà annulée ni l'annulation elle-même ne sont proposées ou acceptées
        assertEquals(first, last(membre()).get("id").asLong());
        mvc.perform(post("/api/my-changes/" + second + "/undo").with(membre()).with(csrf())).andExpect(status().isConflict());
        mvc.perform(post("/api/my-changes/" + annulation + "/undo").with(membre()).with(csrf())).andExpect(status().isBadRequest());
        assertEquals(status2, statusOf(2L));

        JsonNode end = undo(first, membre());
        assertTrue(end.path("next").isNull() || end.path("next").isMissingNode(), end.toString());
        assertEquals(status1, statusOf(1L));
        mvc.perform(get("/api/my-changes/last").with(membre())).andExpect(status().isNoContent());
    }

    @Test
    void memberChoosesOneOfTheirTenMostRecentUndoableChanges() throws Exception {
        mvc.perform(get("/api/my-changes/recent")).andExpect(status().isUnauthorized());
        assertTrue(recent(membre()).isEmpty());

        long[] ids = new long[11];
        for (int i = 0; i < ids.length; i++) {
            send(post("/api/todos"), membre(), "{\"title\":\"Préparation " + i + "\"}").andExpect(status().isOk());
            ids[i] = lastChangeId();
        }
        assertTrue(recent(autre()).isEmpty());
        // Les mentions sans données à restaurer (messages supprimés) ne doivent pas masquer les vrais choix.
        for (int i = 0; i < 30; i++) {
            jdbc.update("INSERT INTO change_log (created_at, username, label) VALUES (?, 'membre', 'Message supprimé')",
                    Timestamp.valueOf(LocalDateTime.now()));
        }
        // Ni l'action devenue impossible à défaire ni celle d'un autre ne prennent une place dans les dix.
        setStatus(1L, "En cours", membre());
        setStatus(1L, "À faire", autre());
        JsonNode choices = recent(membre());
        assertEquals(10, choices.size());
        for (int i = 0; i < 10; i++) {
            assertEquals(ids[10 - i], choices.get(i).get("id").asLong());
        }
        JsonNode selected = choices.get(4);
        assertTrue(selected.get("label").asText().contains("Préparation 6"));
        assertNotNull(selected.get("createdAt"));
        assertEquals(3, selected.size(), "aucun détail de l'Historique");

        undo(selected.get("id").asLong(), membre());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM todo_items WHERE title = 'Préparation 6'", Integer.class));
        assertEquals(10, jdbc.queryForObject("SELECT COUNT(*) FROM todo_items WHERE title LIKE 'Préparation %'", Integer.class));
        assertEquals(ids[10], last(membre()).get("id").asLong());
        JsonNode remaining = recent(membre());
        assertEquals(10, remaining.size());
        assertEquals(ids[5], remaining.get(4).get("id").asLong());
        assertEquals(ids[0], remaining.get(9).get("id").asLong());
    }

    @Test
    void actionsChangedSinceTooOldOrNoLongerPermittedAreNeverOffered() throws Exception {
        String status2 = statusOf(2L);

        // Donnée modifiée depuis par quelqu'un d'autre : l'action est sautée, et refusée en appel direct
        setStatus(1L, "En cours", membre());
        long first = lastChangeId();
        setStatus(2L, "En cours", membre());
        long second = lastChangeId();
        setStatus(2L, "À faire", autre());
        assertEquals(first, last(membre()).get("id").asLong(), "l'action en conflit est sautée");
        mvc.perform(post("/api/my-changes/" + second + "/undo").with(membre()).with(csrf())).andExpect(status().isConflict());
        assertEquals("À faire", statusOf(2L), "rien n'est écrasé");
        assertNotEquals(status2, statusOf(2L));

        // Plus de 24 heures : ni proposée, ni acceptée
        jdbc.update("UPDATE change_log SET created_at = ? WHERE id = ?", Timestamp.valueOf(LocalDateTime.now().minusHours(25)), first);
        mvc.perform(get("/api/my-changes/last").with(membre())).andExpect(status().isNoContent());
        assertTrue(recent(membre()).isEmpty());
        String refusal = mvc.perform(post("/api/my-changes/" + first + "/undo").with(membre()).with(csrf()))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertTrue(refusal.contains("24 heures"), refusal);
        assertEquals("En cours", statusOf(1L));

        // Lecture seule : l'annulation est une écriture comme une autre
        setStatus(1L, "Fait", membre());
        long third = lastChangeId();
        send(put("/api/settings"), admin(), "{\"readOnlyMode\":true}").andExpect(status().isOk());
        mvc.perform(post("/api/my-changes/" + third + "/undo").with(membre()).with(csrf())).andExpect(status().isForbidden());
        assertEquals("Fait", statusOf(1L));
        send(put("/api/settings"), admin(), "{\"readOnlyMode\":false}").andExpect(status().isOk());

        // Action réservée au bureau, faite quand la personne en était : plus proposée ni permise une fois simple membre
        long member = memberRepository.findAll().get(0).getId();
        String name = memberRepository.findById(member).orElseThrow().getName();
        send(put("/api/members/" + member), user("chef").roles("MEMBRE", "BUREAU"), "{\"name\":\"" + name + " (renommé)\"}")
                .andExpect(status().isOk());
        long rename = lastChangeId();
        assertEquals(rename, last(user("chef").roles("MEMBRE", "BUREAU")).get("id").asLong());
        mvc.perform(get("/api/my-changes/last").with(user("chef").roles("MEMBRE"))).andExpect(status().isNoContent());
        mvc.perform(post("/api/my-changes/" + rename + "/undo").with(user("chef").roles("MEMBRE")).with(csrf()))
                .andExpect(status().isForbidden());
        undo(rename, user("chef").roles("MEMBRE", "BUREAU"));
        assertEquals(name, memberRepository.findById(member).orElseThrow().getName());

        // Saison terminée entre-temps : consultation seule, annulation comprise
        assertEquals(third, last(membre()).get("id").asLong());
        Season season = seasonRepository.findById(taskRepository.findById(1L).orElseThrow().getEvent().getSeasonId()).orElseThrow();
        jdbc.update("UPDATE seasons SET start_year = 2019 WHERE id = ?", season.getId());
        seasonRepository.save(new Season(season.getStartYear() + 1));
        mvc.perform(get("/api/my-changes/last").with(membre())).andExpect(status().isNoContent());
        mvc.perform(post("/api/my-changes/" + third + "/undo").with(membre()).with(csrf())).andExpect(status().isConflict());
        assertEquals("Fait", statusOf(1L));
    }

    @Test
    void undoingACreationNeverTakesAwayWhatOthersAddedToIt() throws Exception {
        send(post("/api/todos"), membre(), "{\"title\":\"Rendre la sono\"}").andExpect(status().isOk());
        long todo = jdbc.queryForObject("SELECT MAX(id) FROM todo_items", Long.class);
        long creation = lastChangeId();
        assertEquals(creation, last(membre()).get("id").asLong());
        send(post("/api/comments"), autre(), "{\"targetType\":\"todo\",\"targetId\":" + todo + ",\"body\":\"Je m'en occupe\"}")
                .andExpect(status().isOk());
        long comment = lastChangeId();

        // Annuler la création emporterait le commentaire d'un autre (suppression en cascade) : ni proposée, ni acceptée
        mvc.perform(get("/api/my-changes/last").with(membre())).andExpect(status().isNoContent());
        mvc.perform(post("/api/my-changes/" + creation + "/undo").with(membre()).with(csrf())).andExpect(status().isConflict());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM todo_items WHERE id = ?", Integer.class, todo));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM comments WHERE todo_id = ?", Integer.class, todo));

        // Le commentaire annulé par son auteur, la création s'annule de nouveau
        undo(comment, autre());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM comments WHERE todo_id = ?", Integer.class, todo));
        assertEquals(creation, last(membre()).get("id").asLong());
        undo(creation, membre());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM todo_items WHERE id = ?", Integer.class, todo));
    }

    @Test
    void massActionsAreLeftToTheAdministrators() throws Exception {
        setStatus(1L, "En cours", membre());
        long mass = lastChangeId();
        assertEquals(mass, last(membre()).get("id").asLong());
        // La même action, grossie au-delà de 200 lignes (import, suppression d'une activité entière…)
        for (int i = 1; i <= 200; i++) {
            jdbc.update("INSERT INTO change_log_row (change_id, table_name, row_id, before_json, after_json) VALUES (?, 'planning_tasks', ?, NULL, NULL)",
                    mass, 100000 + i);
        }
        mvc.perform(get("/api/my-changes/last").with(membre())).andExpect(status().isNoContent());
        mvc.perform(post("/api/my-changes/" + mass + "/undo").with(membre()).with(csrf())).andExpect(status().isConflict());
        assertEquals("En cours", statusOf(1L));
    }

    @Test
    void viewingAsAPersonNeitherShowsNorUndoesTheirActions() throws Exception {
        var patrice = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "patrice@association.example").claim("name", "Patrice D."))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"));
        mvc.perform(get("/api/me").with(patrice)).andExpect(status().isOk());
        setStatus(1L, "En cours", patrice);
        long change = lastChangeId();
        assertEquals(change, last(patrice).get("id").asLong());

        MockHttpSession session = new MockHttpSession();
        var adminLogin = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        mvc.perform(get("/api/me").session(session).with(adminLogin)).andExpect(status().isOk());
        mvc.perform(post("/api/me/view-as").session(session).with(adminLogin).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"profile\":\"MEMBRE\",\"username\":\"patrice@association.example\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/my-changes/last").session(session)).andExpect(status().isNoContent());
        assertTrue(json.readTree(mvc.perform(get("/api/my-changes/recent").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).isEmpty());
        mvc.perform(post("/api/my-changes/" + change + "/undo").session(session).with(csrf())).andExpect(status().isForbidden());
        assertEquals("En cours", statusOf(1L));
        assertEquals(change, last(patrice).get("id").asLong(), "la personne elle-même garde son annulation");
    }

    private String statusOf(long task) {
        return taskRepository.findById(task).orElseThrow().getStatus();
    }

    private long lastChangeId() {
        return jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class);
    }

    private void setStatus(long id, String status, RequestPostProcessor who) throws Exception {
        PlanningTask t = taskRepository.findById(id).orElseThrow();
        String body = json.writeValueAsString(Map.of(
                "eventId", t.getEvent().getId(),
                "description", t.getDescription(),
                "offsetValue", t.getOffsetValue(),
                "offsetUnit", t.getOffsetUnit(),
                "status", status,
                "responsible", t.getResponsible()));
        send(put("/api/tasks/" + id), who, body).andExpect(status().isOk());
    }

    private org.springframework.test.web.servlet.ResultActions send(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
            RequestPostProcessor who, String body) throws Exception {
        return mvc.perform(request.with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private JsonNode recent(RequestPostProcessor who) throws Exception {
        return json.readTree(mvc.perform(get("/api/my-changes/recent").with(who)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode last(RequestPostProcessor who) throws Exception {
        return json.readTree(mvc.perform(get("/api/my-changes/last").with(who)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode undo(long id, RequestPostProcessor who) throws Exception {
        return json.readTree(mvc.perform(post("/api/my-changes/" + id + "/undo").with(who).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }
}
