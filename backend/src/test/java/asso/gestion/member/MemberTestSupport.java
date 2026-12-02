package asso.gestion.member;

import asso.gestion.security.Roles;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Aides des tests des membres : comptes simulés, saison d'aujourd'hui, et de quoi poser un membre, un événement, une
 * tâche, un « À faire » et une présence par les routes de l'application, puis relire la base.
 */
abstract class MemberTestSupport {

    @Autowired protected MockMvc mvc;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected ObjectMapper json;

    /** Saison d'aujourd'hui */
    protected long season;

    protected static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    protected static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    protected static RequestPostProcessor admin() {
        return user("admin").authorities(
                new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
    }

    @BeforeEach
    void readSeason() throws Exception {
        season = dashboard().get("season").get("id").asLong();
    }

    protected JsonNode dashboard() throws Exception {
        return read(mvc.perform(get("/api/dashboard").with(membre())).andExpect(status().isOk()));
    }

    /** Écriture avec le jeton CSRF ; {@code body} absent : sans corps. */
    protected ResultActions send(AbstractMockHttpServletRequestBuilder<?> request, RequestPostProcessor who, String body) throws Exception {
        AbstractMockHttpServletRequestBuilder<?> r = request.with(who).with(csrf());
        return mvc.perform(body == null ? r : r.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    protected JsonNode read(ResultActions answer) throws Exception {
        String body = answer.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(body.isEmpty() ? "null" : body);
    }

    /** Message d'un refus (400, 409) tel que l'écran le reçoit. */
    protected String message(ResultActions answer) throws Exception {
        return read(answer).path("message").asText("");
    }

    protected long addMember(String name, String category) throws Exception {
        return read(send(post("/api/members"), bureau(), "{\"name\":\"" + name + "\",\"category\":\"" + category + "\"}")
                .andExpect(status().isOk())).get("id").asLong();
    }

    /** Événement suivi dans les présences, sans tâche de modèle ; {@code responsible} : responsable global. */
    protected long addEvent(String name, String responsible) throws Exception {
        return read(send(post("/api/events").param("template", "aucun"), bureau(), event(name, responsible))
                .andExpect(status().isOk())).get("id").asLong();
    }

    protected String event(String name, String responsible) {
        return "{\"name\":\"" + name + "\",\"dateJ\":\"" + LocalDate.now().plusDays(20) + "\",\"globalResponsible\":\"" + responsible
                + "\",\"trackAttendance\":true}";
    }

    protected long addTask(long event, String description, String responsible) throws Exception {
        return read(send(post("/api/tasks"), membre(), task(event, description, responsible, "À faire"))
                .andExpect(status().isOk())).get("id").asLong();
    }

    protected String task(long event, String description, String responsible, String status) {
        return "{\"eventId\":" + event + ",\"description\":\"" + description + "\",\"responsible\":\"" + responsible
                + "\",\"status\":\"" + status + "\"}";
    }

    protected long addTodo(String title, String responsible) throws Exception {
        return read(send(post("/api/todos"), membre(), todo(title, responsible, false)).andExpect(status().isOk())).get("id").asLong();
    }

    protected String todo(String title, String responsible, boolean done) {
        return "{\"title\":\"" + title + "\",\"responsible\":\"" + responsible + "\",\"done\":" + done + "}";
    }

    protected void attend(long member, long event, String status) throws Exception {
        send(put("/api/attendances"), membre(), "{\"memberId\":" + member + ",\"eventId\":" + event + ",\"status\":\"" + status + "\"}")
                .andExpect(status().isOk());
    }

    // ----- Lecture de la base

    protected String taskResponsible(long task) {
        return jdbc.queryForObject("SELECT responsible FROM planning_tasks WHERE id = ?", String.class, task);
    }

    protected String eventResponsible(long event) {
        return jdbc.queryForObject("SELECT global_responsible FROM association_events WHERE id = ?", String.class, event);
    }

    protected String todoResponsible(long todo) {
        return jdbc.queryForObject("SELECT responsible FROM todo_items WHERE id = ?", String.class, todo);
    }

    protected String attendance(long member, long event) {
        List<String> found = jdbc.queryForList("SELECT status FROM member_attendances WHERE member_id = ? AND event_id = ?",
                String.class, member, event);
        return found.isEmpty() ? null : found.get(0);
    }

    protected boolean inactive(long member) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT inactive FROM members WHERE id = ?", Boolean.class, member));
    }

    protected boolean exists(long member) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM members WHERE id = ?", Integer.class, member) == 1;
    }

    protected String memberName(long member) {
        return jdbc.queryForObject("SELECT name FROM members WHERE id = ?", String.class, member);
    }

    /** Actions inscrites dans l'Historique. */
    protected int changes() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM change_log", Integer.class);
    }

    protected String lastChangeLabel() {
        return jdbc.queryForObject("SELECT label FROM change_log WHERE id = (SELECT MAX(id) FROM change_log)", String.class);
    }

    /**
     * Ce que le lot ne doit jamais perdre ni mêler : membres, présences, responsables des tâches, des événements et des
     * « À faire », d'un bout à l'autre de la base (toutes saisons), dans un ordre stable.
     */
    protected List<String> state() {
        List<String> all = new ArrayList<>();
        all.addAll(jdbc.query("SELECT id, season_id, name, category, display_order, inactive FROM members ORDER BY id",
                (rs, n) -> "membre " + rs.getLong(1) + "|" + rs.getLong(2) + "|" + rs.getString(3) + "|" + rs.getString(4)
                        + "|" + rs.getObject(5) + "|" + rs.getBoolean(6)));
        all.addAll(jdbc.query("SELECT member_id, event_id, status FROM member_attendances ORDER BY member_id, event_id",
                (rs, n) -> "présence " + rs.getLong(1) + "|" + rs.getLong(2) + "|" + rs.getString(3)));
        all.addAll(jdbc.query("SELECT id, responsible, status FROM planning_tasks ORDER BY id",
                (rs, n) -> "tâche " + rs.getLong(1) + "|" + rs.getString(2) + "|" + rs.getString(3)));
        all.addAll(jdbc.query("SELECT id, global_responsible FROM association_events ORDER BY id",
                (rs, n) -> "événement " + rs.getLong(1) + "|" + rs.getString(2)));
        all.addAll(jdbc.query("SELECT id, responsible, done FROM todo_items ORDER BY id",
                (rs, n) -> "à faire " + rs.getLong(1) + "|" + rs.getString(2) + "|" + rs.getBoolean(3)));
        return all;
    }
}
