package asso.gestion.notification;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import asso.gestion.service.PlanningService;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.io.ByteArrayInputStream;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Notifications de l'application Android (jeton d'appareil, création, rappel, fin) et export Excel du stock. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class DeviceNotificationTests {

    private static final String TOKEN = "appareil-de-monique-0123456789-abcdefghijklmnopqrstuvwxyz";
    private static final String DEVICE = DeviceNotificationController.DEVICE_HEADER;
    private static final String PUSH_TOKEN = "fcm-jeton:APA91b-monique_0123456789";

    /** Faux service de push : note les signaux de réveil envoyés, avec le résultat choisi par le test. */
    static class RecordingPushSender implements PushSender {
        final List<String> woken = new CopyOnWriteArrayList<>();
        volatile boolean configured = true;
        volatile Result result = Result.SENT;

        @Override
        public boolean configured() {
            return configured;
        }

        @Override
        public Result wake(String pushToken) {
            woken.add(pushToken);
            return result;
        }
    }

    @TestConfiguration
    static class FakePushConfig {
        @Bean
        @Primary
        RecordingPushSender recordingPushSender() {
            return new RecordingPushSender();
        }
    }

    @Autowired private RecordingPushSender push;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private DeviceNotificationService notifications;
    /** Le vrai tableau de bord, sauf quand un test simule sa panne. */
    @MockitoSpyBean private PlanningService planning;

    private static RequestPostProcessor monique() {
        return user("monique").roles("MEMBRE");
    }

    /** Le compte « monique » est relié par un administrateur à la personne du membre Monique (rien n'est deviné au nom). */
    @BeforeEach
    void linkMonique() {
        jdbc.update("INSERT INTO user_member_links (username, member_name, person_id, updated_at, admin_confirmed, confirmed_by) "
                + "SELECT ?, m.name, COALESCE(m.person_id, m.id), CURRENT_TIMESTAMP, TRUE, 'Admin' FROM members m "
                + "WHERE m.name = ? AND m.season_id = (SELECT MAX(season_id) FROM members WHERE name = ?)", "monique", "Monique", "Monique");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    @Test
    void removedAccountOrDeviceNotRegisteredAgainNoLongerReceivesNotifications() throws Exception {
        String device = "{\"token\":\"" + TOKEN + "\"}";
        call(post("/api/me/notifications/devices"), monique(), device);
        assertEquals(0, feed().size());

        // Un appareil qui se contente d'interroger le serveur ne prolonge pas son enregistrement : au bout de 180 jours
        // sans ouverture de l'application par une session connectée, son jeton est refusé
        Timestamp registered = jdbc.queryForObject("SELECT last_seen_at FROM user_devices", Timestamp.class);
        mvc.perform(put("/api/device/push-token").header(DEVICE, TOKEN).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + PUSH_TOKEN + "\"}")).andExpect(status().isOk());
        assertEquals(registered, jdbc.queryForObject("SELECT last_seen_at FROM user_devices", Timestamp.class));
        jdbc.update("UPDATE user_devices SET last_seen_at = ?", Timestamp.valueOf(java.time.LocalDateTime.now().minusDays(181)));
        mvc.perform(get("/api/device/notifications").header(DEVICE, TOKEN)).andExpect(status().isUnauthorized());
        call(post("/api/me/notifications/devices"), monique(), device);
        assertEquals(0, feed().size());

        // Compte retiré par un administrateur : appareils et notifications oubliés, jeton refusé, plus rien n'est créé
        long taskId = jdbc.queryForObject("SELECT MIN(id) FROM planning_tasks WHERE responsible NOT IN ('Monique', 'Patrice')", Long.class);
        assign(taskId, "Monique", bureau());
        assertEquals(1, feed().size());
        mvc.perform(delete("/api/member-links/monique/account").with(bureau()).with(csrf())).andExpect(status().isForbidden());
        assertEquals(1, count("SELECT COUNT(*) FROM user_devices"));
        mvc.perform(delete("/api/member-links/monique/account").with(admin()).with(csrf())).andExpect(status().isOk());
        assertEquals(0, count("SELECT COUNT(*) FROM user_devices"));
        assertEquals(0, count("SELECT COUNT(*) FROM user_notifications"));
        mvc.perform(get("/api/device/notifications").header(DEVICE, TOKEN)).andExpect(status().isUnauthorized());

        // Appareil resté enregistré pour un compte retiré (enregistrement antérieur) : ni lecture ni nouvelle notification
        jdbc.update("INSERT INTO user_devices (username, token_hash, created_at, last_seen_at) VALUES ('monique', 'x', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
        assign(taskId, "Patrice", bureau());
        assign(taskId, "Monique", bureau());
        assertEquals(0, count("SELECT COUNT(*) FROM user_notifications"));
    }

    @Test
    void renamingAMemberDoesNotNotifyTheirTasksAsNewlyAssigned() throws Exception {
        call(post("/api/me/notifications/devices"), monique(), "{\"token\":\"" + TOKEN + "\"}");
        long season = jdbc.queryForObject("SELECT MAX(season_id) FROM members WHERE name = 'Monique'", Long.class);
        long memberId = jdbc.queryForObject("SELECT id FROM members WHERE name = 'Monique' AND season_id = ?", Long.class, season);
        assertTrue(count("SELECT COUNT(*) FROM planning_tasks WHERE responsible = 'Monique' AND status <> 'Fait'") > 0);

        call(put("/api/members/" + memberId), bureau(), "{\"name\":\"Monique D\"}");
        assertTrue(count("SELECT COUNT(*) FROM planning_tasks WHERE responsible = 'Monique D'") > 0);
        assertEquals(0, count("SELECT COUNT(*) FROM user_notifications"), "un renommage n'est pas une attribution");

        // Une vraie attribution reste signalée, sous le nouveau nom
        long taskId = jdbc.queryForObject("SELECT MIN(id) FROM planning_tasks WHERE responsible NOT IN ('Monique D', 'Patrice')", Long.class);
        assign(taskId, "Monique D", bureau());
        assertEquals(1, count("SELECT COUNT(*) FROM user_notifications WHERE kind = 'TASK_ASSIGNED'"));
    }

    private JsonNode call(MockHttpServletRequestBuilder request, RequestPostProcessor who, String body) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return json.readTree(mvc.perform(request.with(who).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    /** Notifications affichées maintenant par l'appareil (appel sans session, authentifié par le jeton). */
    private JsonNode feed() throws Exception {
        return json.readTree(mvc.perform(get("/api/device/notifications").header(DEVICE, TOKEN))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private void assign(long taskId, String responsible, RequestPostProcessor who) throws Exception {
        Map<String, Object> t = jdbc.queryForMap("SELECT event_id, description, offset_value, offset_unit, status FROM planning_tasks WHERE id = ?", taskId);
        call(put("/api/tasks/" + taskId), who, json.writeValueAsString(Map.of("eventId", t.get("EVENT_ID"), "description", t.get("DESCRIPTION"),
                "offsetValue", t.get("OFFSET_VALUE"), "offsetUnit", t.get("OFFSET_UNIT"), "status", "À faire", "responsible", responsible)));
    }

    @Test
    void deviceReceivesNotificationsAndCanSnoozeOrDismissThem() throws Exception {
        // Sans appareil enregistré : jeton inconnu refusé, et aucune notification n'est créée
        mvc.perform(get("/api/device/notifications")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/device/notifications").header(DEVICE, TOKEN)).andExpect(status().isUnauthorized());
        long taskId = jdbc.queryForObject("SELECT MIN(id) FROM planning_tasks WHERE responsible NOT IN ('Monique', 'Patrice')", Long.class);
        assign(taskId, "Monique", bureau());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM user_notifications", Integer.class));
        assign(taskId, "Patrice", bureau());

        // Monique enregistre son appareil (le jeton n'est conservé que sous forme d'empreinte)
        mvc.perform(post("/api/me/notifications/devices").with(monique()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"court\"}")).andExpect(status().isBadRequest());
        JsonNode prefs = call(post("/api/me/notifications/devices"), monique(), "{\"token\":\"" + TOKEN + "\",\"label\":\"Pixel 8\"}");
        assertEquals(1, prefs.get("devices").asInt());
        assertEquals(10, prefs.get("kinds").size());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM user_devices WHERE token_hash = ?", Integer.class, TOKEN));
        assertEquals(0, feed().size());

        // Tâche attribuée par quelqu'un d'autre : notification avec le lien direct vers la fiche
        assign(taskId, "Monique", bureau());
        JsonNode items = feed();
        assertEquals(1, items.size(), items.toString());
        assertEquals("TASK_ASSIGNED", items.get(0).get("kind").asText());
        assertEquals("ouvrir=tache&id=" + taskId, items.get(0).get("link").asText());
        long id = items.get(0).get("id").asLong();

        // « Me le rappeler demain » : plus rien aujourd'hui, de nouveau affichée le lendemain à 9 h
        mvc.perform(post("/api/device/notifications/" + id + "/snooze")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/device/notifications/" + id + "/snooze").header(DEVICE, TOKEN)).andExpect(status().isOk());
        assertEquals(0, feed().size());
        LocalDateTime remindAt = jdbc.queryForObject("SELECT remind_at FROM user_notifications WHERE id = ?", Timestamp.class, id).toLocalDateTime();
        assertEquals(LocalDate.now(ZoneId.of("Europe/Paris")).plusDays(1).atTime(9, 0), remindAt);
        jdbc.update("UPDATE user_notifications SET remind_at = ? WHERE id = ?", Timestamp.valueOf(LocalDateTime.now().minusMinutes(1)), id);
        assertEquals(1, feed().size());

        // « Ne plus me le rappeler »
        mvc.perform(post("/api/device/notifications/" + id + "/dismiss").header(DEVICE, TOKEN)).andExpect(status().isOk());
        assertEquals(0, feed().size());

        // Tâche prise par soi-même : pas de notification ; tâche réattribuée puis rendue : notification de nouveau
        assign(taskId, "Patrice", bureau());
        assign(taskId, "Monique", monique());
        assertEquals(0, feed().size());
        assign(taskId, "Patrice", bureau());
        assign(taskId, "Monique", bureau());
        assertEquals(1, feed().size());
        // Tâche réattribuée à quelqu'un d'autre : la notification n'a plus d'objet
        assign(taskId, "Patrice", bureau());
        assertEquals(0, feed().size());

        // Responsable global d'un événement, nouveau sondage, nouveau message du bureau
        call(put("/api/events/1"), bureau(), json.writeValueAsString(Map.of("name", "AG", "dateJ", "2026-09-19", "globalResponsible", "Monique")));
        JsonNode poll = call(post("/api/polls"), bureau(),
                "{\"title\":\"Date de la réunion\",\"pollType\":\"CHOICE\",\"allowMultiple\":false,\"options\":[{\"label\":\"Lundi\"},{\"label\":\"Mardi\"}]}");
        call(post("/api/messages"), bureau(), "{\"title\":\"Assemblée générale\",\"body\":\"Le 12/12\",\"pinned\":false}");
        items = feed();
        assertEquals(3, items.size(), items.toString());
        assertEquals("EVENT_RESPONSIBLE", items.get(0).get("kind").asText());
        assertEquals("POLL_NEW", items.get(1).get("kind").asText());
        assertEquals("ouvrir=sondages&id=" + poll.get("id").asLong(), items.get(1).get("link").asText());
        assertEquals("MESSAGE_NEW", items.get(2).get("kind").asText());
        assertEquals("Assemblée générale", items.get(2).get("body").asText());

        // Sondage clos : sans objet. Type désactivé dans les réglages : plus affiché ni créé
        call(put("/api/polls/" + poll.get("id").asLong() + "/status"), bureau(), "{\"closed\":true}");
        assertEquals(2, feed().size());
        mvc.perform(put("/api/me/notifications/push").with(monique()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"disabledKinds\":[\"INCONNU\"]}")).andExpect(status().isBadRequest());
        prefs = call(put("/api/me/notifications/push"), monique(), "{\"disabledKinds\":[\"MESSAGE_NEW\",\"POLL_NEW\"]}");
        assertFalse(prefs.get("kinds").get(5).get("enabled").asBoolean());
        call(post("/api/polls"), bureau(), "{\"title\":\"Autre\",\"pollType\":\"CHOICE\",\"allowMultiple\":false,\"options\":[{\"label\":\"A\"},{\"label\":\"B\"}]}");
        items = feed();
        assertEquals(1, items.size(), items.toString());
        assertEquals("EVENT_RESPONSIBLE", items.get(0).get("kind").asText());

        // Commentaire d'une autre personne sur une de mes tâches (pas le mien) ; nouveau compte rendu
        assign(taskId, "Monique", monique());
        call(post("/api/comments"), monique(), "{\"targetType\":\"task\",\"targetId\":" + taskId + ",\"body\":\"Mon propre commentaire\"}");
        call(post("/api/comments"), bureau(), "{\"targetType\":\"task\",\"targetId\":" + taskId + ",\"body\":\"Salle confirmée\"}");
        call(post("/api/cr-links"), bureau(), "{\"title\":\"CR du bureau\",\"url\":\"https://association.sharepoint.example/cr\",\"meetingDate\":\"2026-11-10\"}");
        items = feed();
        assertEquals(3, items.size(), items.toString());
        assertEquals("COMMENT_NEW", items.get(1).get("kind").asText());
        assertTrue(items.get(1).get("body").asText().endsWith("» : Salle confirmée"), items.toString());
        assertEquals("ouvrir=tache&id=" + taskId, items.get(1).get("link").asText());
        assertEquals("CR_NEW", items.get(2).get("kind").asText());
        assertEquals("CR du bureau (réunion du 10/11/2026)", items.get(2).get("body").asText());
        assertEquals("ouvrir=cr", items.get(2).get("link").asText());

        // Appareil retiré : le jeton ne donne plus accès à rien
        prefs = call(post("/api/me/notifications/devices/unregister"), monique(), "{\"token\":\"" + TOKEN + "\"}");
        assertEquals(0, prefs.get("devices").asInt());
        mvc.perform(get("/api/device/notifications").header(DEVICE, TOKEN)).andExpect(status().isUnauthorized());
    }

    @Test
    void pushWakesTheDeviceAsSoonAsANotificationIsDue() throws Exception {
        call(post("/api/me/notifications/devices"), monique(), "{\"token\":\"" + TOKEN + "\"}");
        long taskId = jdbc.queryForObject("SELECT MIN(id) FROM planning_tasks WHERE responsible NOT IN ('Monique', 'Patrice')", Long.class);

        // Appareil sans jeton de push : aucun signal (il interroge le serveur périodiquement)
        assign(taskId, "Monique", bureau());
        assertTrue(push.woken.isEmpty());
        assertFalse(call(get("/api/me/notifications/push"), monique(), null).get("instant").asBoolean());
        assign(taskId, "Patrice", bureau());

        // L'application transmet son jeton de push, authentifiée par le jeton de l'appareil
        String body = "{\"token\":\"" + PUSH_TOKEN + "\"}";
        mvc.perform(put("/api/device/push-token").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/device/push-token").header(DEVICE, TOKEN).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"jeton incorrect !\"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/device/push-token").header(DEVICE, TOKEN).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        assertTrue(call(get("/api/me/notifications/push"), monique(), null).get("instant").asBoolean());

        // Tâche attribuée : signal de réveil envoyé dès l'écriture validée, une seule fois
        assign(taskId, "Monique", bureau());
        assertEquals(List.of(PUSH_TOKEN), push.woken);
        assertEquals(1, feed().size(), "la notification est lisible par l'appareil au moment du signal");
        notifications.dispatchPending();
        assertEquals(1, push.woken.size());

        // « Me le rappeler demain » : nouveau signal seulement quand le rappel arrive à échéance
        long id = feed().get(0).get("id").asLong();
        mvc.perform(post("/api/device/notifications/" + id + "/snooze").header(DEVICE, TOKEN)).andExpect(status().isOk());
        notifications.dispatchPending();
        assertEquals(1, push.woken.size());
        jdbc.update("UPDATE user_notifications SET remind_at = ? WHERE id = ?", Timestamp.valueOf(LocalDateTime.now(ZoneId.of("Europe/Paris")).minusMinutes(1)), id);
        notifications.dispatchPending();
        assertEquals(2, push.woken.size());

        // Échec passager : réessayé au passage suivant
        mvc.perform(post("/api/device/notifications/" + id + "/snooze").header(DEVICE, TOKEN)).andExpect(status().isOk());
        jdbc.update("UPDATE user_notifications SET remind_at = ? WHERE id = ?", Timestamp.valueOf(LocalDateTime.now(ZoneId.of("Europe/Paris")).minusMinutes(1)), id);
        push.result = PushSender.Result.FAILED;
        notifications.dispatchPending();
        assertEquals(3, push.woken.size());
        assertNull(jdbc.queryForObject("SELECT pushed_at FROM user_notifications WHERE id = ?", Timestamp.class, id));
        push.result = PushSender.Result.SENT;
        notifications.dispatchPending();
        assertEquals(4, push.woken.size());
        assertNotNull(jdbc.queryForObject("SELECT pushed_at FROM user_notifications WHERE id = ?", Timestamp.class, id));

        // Jeton refusé par le service de push (application désinstallée) : oublié, l'appareil reste enregistré
        push.result = PushSender.Result.UNREGISTERED;
        assign(taskId, "Patrice", bureau());
        assign(taskId, "Monique", bureau());
        assertEquals(5, push.woken.size());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM user_devices WHERE push_token IS NOT NULL", Integer.class));
        JsonNode prefs = call(get("/api/me/notifications/push"), monique(), null);
        assertEquals(1, prefs.get("devices").asInt());
        assertTrue(prefs.get("pushAvailable").asBoolean());
        assertFalse(prefs.get("instant").asBoolean());

        // Push non configuré sur le serveur : aucun envoi
        push.configured = false;
        mvc.perform(put("/api/device/push-token").header(DEVICE, TOKEN).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        assign(taskId, "Patrice", bureau());
        assign(taskId, "Monique", bureau());
        assertEquals(5, push.woken.size());
        prefs = call(get("/api/me/notifications/push"), monique(), null);
        assertFalse(prefs.get("instant").asBoolean());
        assertFalse(prefs.get("pushAvailable").asBoolean());
    }

    @Test
    void tasksDueWithinSevenDaysAreNotifiedOncePerDate() throws Exception {
        call(post("/api/me/notifications/devices"), monique(), "{\"token\":\"" + TOKEN + "\"}");
        LocalDate today = LocalDate.now(ZoneId.of("Europe/Paris"));
        long soon = jdbc.queryForObject("SELECT MIN(id) FROM planning_tasks WHERE status <> 'Fait'", Long.class);
        long later = jdbc.queryForObject("SELECT MAX(id) FROM planning_tasks WHERE status <> 'Fait'", Long.class);
        jdbc.update("UPDATE planning_tasks SET responsible = 'Monique', status = 'À faire', fixed_date = ? WHERE id = ?", Date.valueOf(today.plusDays(3)), soon);
        jdbc.update("UPDATE planning_tasks SET responsible = 'Monique', status = 'À faire', fixed_date = ? WHERE id = ?", Date.valueOf(today.plusDays(20)), later);
        jdbc.update("UPDATE planning_tasks SET fixed_date = ? WHERE id NOT IN (?, ?) AND responsible = 'Monique'", Date.valueOf(today.plusDays(60)), soon, later);

        notifications.runDaily();
        JsonNode items = feed();
        assertEquals(1, items.size(), items.toString());
        assertEquals("TASK_DUE", items.get(0).get("kind").asText());
        assertEquals("ouvrir=tache&id=" + soon, items.get(0).get("link").asText());

        // Terminée par « Ne plus me le rappeler » : le passage du lendemain ne la recrée pas
        mvc.perform(post("/api/device/notifications/" + items.get(0).get("id").asLong() + "/dismiss").header(DEVICE, TOKEN))
                .andExpect(status().isOk());
        notifications.runDaily();
        assertEquals(0, feed().size());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM user_notifications WHERE kind = 'TASK_DUE'", Integer.class));
    }

    @Test
    void deviceIsRegisteredEvenWhenDueTaskNotificationsFail() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("Europe/Paris"));
        long soon = jdbc.queryForObject("SELECT MIN(id) FROM planning_tasks WHERE status <> 'Fait'", Long.class);
        jdbc.update("UPDATE planning_tasks SET responsible = 'Monique', status = 'À faire', fixed_date = ? WHERE id = ?", Date.valueOf(today.plusDays(3)), soon);
        jdbc.update("UPDATE planning_tasks SET fixed_date = ? WHERE id <> ? AND responsible = 'Monique'", Date.valueOf(today.plusDays(60)), soon);

        // Tableau de bord en panne : les rappels d'échéance ne sont pas créés, l'appareil est enregistré quand même
        doThrow(new IllegalStateException("panne simulée du tableau de bord")).when(planning).getFullDashboard(any());
        JsonNode preferences = call(post("/api/me/notifications/devices"), monique(), "{\"token\":\"" + TOKEN + "\"}");
        assertEquals(1, preferences.get("devices").asInt());
        assertEquals(1, count("SELECT COUNT(*) FROM user_devices WHERE username = 'monique'"));
        assertEquals(0, feed().size());

        // Panne passée : l'ouverture suivante de l'application crée le rappel
        reset(planning);
        call(post("/api/me/notifications/devices"), monique(), "{\"token\":\"" + TOKEN + "\"}");
        assertEquals(1, count("SELECT COUNT(*) FROM user_devices"));
        JsonNode items = feed();
        assertEquals(1, items.size(), items.toString());
        assertEquals("TASK_DUE", items.get(0).get("kind").asText());
    }

    @Test
    void todoItemsReachingTheirDueDateAreNotifiedToTheirResponsible() throws Exception {
        call(post("/api/me/notifications/devices"), monique(), "{\"token\":\"" + TOKEN + "\"}");
        LocalDate today = LocalDate.now(ZoneId.of("Europe/Paris"));
        jdbc.update("UPDATE planning_tasks SET fixed_date = ? WHERE responsible = 'Monique'", Date.valueOf(today.plusDays(60)));
        String insert = "INSERT INTO todo_items (title, due_date, responsible, done) VALUES (?, ?, ?, ?)";
        jdbc.update(insert, "Acheter un pétrin", Date.valueOf(today), "Monique", false);
        jdbc.update(insert, "En retard", Date.valueOf(today.minusDays(3)), "Monique", false);
        jdbc.update(insert, "Pas encore", Date.valueOf(today.plusDays(1)), "Monique", false);
        jdbc.update(insert, "Déjà fait", Date.valueOf(today.minusDays(1)), "Monique", true);
        jdbc.update(insert, "D'une autre personne", Date.valueOf(today), "Patrice", false);
        jdbc.update(insert, "Sans responsable", Date.valueOf(today), null, false);

        notifications.runDaily();
        JsonNode items = feed();
        assertEquals(2, items.size(), items.toString());
        assertEquals("TODO_DUE", items.get(0).get("kind").asText());
        assertEquals("ouvrir=a-faire", items.get(0).get("link").asText());
        assertEquals(List.of("« Acheter un pétrin »", "« En retard »"),
                List.of(items.get(0).get("body").asText(), items.get(1).get("body").asText()).stream().sorted().toList());

        // Élément fait : sa notification n'a plus d'objet ; le passage du lendemain ne la recrée pas
        jdbc.update("UPDATE todo_items SET done = TRUE WHERE title = 'En retard'");
        notifications.runDaily();
        items = feed();
        assertEquals(1, items.size(), items.toString());
        assertEquals("« Acheter un pétrin »", items.get(0).get("body").asText());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM user_notifications WHERE kind = 'TODO_DUE'", Integer.class));

        // Échéance repoussée : la notification n'a plus d'objet
        jdbc.update("UPDATE todo_items SET due_date = ? WHERE title = 'Acheter un pétrin'", Date.valueOf(today.plusDays(10)));
        assertEquals(0, feed().size());

        // Échéance dépassée depuis longtemps : jamais (re)créée — le ménage efface les notifications terminées depuis
        // 30 jours, elle reviendrait sinon tous les mois après « Ne plus me le rappeler »
        jdbc.update("DELETE FROM user_notifications");
        jdbc.update("UPDATE todo_items SET done = FALSE, due_date = ? WHERE title = 'En retard'", Date.valueOf(today.minusDays(40)));
        notifications.runDaily();
        assertEquals(0, count("SELECT COUNT(*) FROM user_notifications WHERE kind = 'TODO_DUE'"));
    }

    @Test
    void stockExcelExportIsReservedToBureau() throws Exception {
        mvc.perform(get("/api/stocks/export").with(monique())).andExpect(status().isForbidden());
        mvc.perform(post("/api/stocks/export/sharepoint").with(monique()).with(csrf())).andExpect(status().isForbidden());
        var response = mvc.perform(get("/api/stocks/export").with(bureau())).andExpect(status().isOk()).andReturn().getResponse();
        assertTrue(response.getHeader("Content-Disposition").matches("attachment; filename=\"stocks-\\d{4}-\\d{2}-\\d{2}\\.xlsx\""));
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(response.getContentAsByteArray()))) {
            Sheet sheet = workbook.getSheet("Stocks");
            assertEquals("Catégorie", sheet.getRow(0).getCell(0).getStringCellValue());
            assertEquals("Article", sheet.getRow(0).getCell(2).getStringCellValue());
            assertEquals(jdbc.queryForObject("SELECT COUNT(*) FROM stock_items", Integer.class), sheet.getLastRowNum());
            boolean found = false;
            for (int r = 1; r <= sheet.getLastRowNum(); r++) {
                if ("Serviettes en papier".equals(sheet.getRow(r).getCell(2).getStringCellValue())) {
                    found = true;
                    assertEquals(2, sheet.getRow(r).getCell(3).getNumericCellValue());
                    assertEquals("Oui", sheet.getRow(r).getCell(6).getStringCellValue(), "sous le seuil : à racheter");
                }
            }
            assertTrue(found);
        }
    }
}
