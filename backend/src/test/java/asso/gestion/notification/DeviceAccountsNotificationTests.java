package asso.gestion.notification;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import asso.gestion.notification.DeviceNotificationTests.RecordingPushSender;
import asso.gestion.security.Roles;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Un appareil reçoit les notifications de tous les comptes ouverts sur lui (comptes mémorisés du menu du compte, cookie
 * ORG_ACCOUNTS), quel que soit le compte affiché — et de ces comptes seulement.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(DeviceNotificationTests.FakePushConfig.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class DeviceAccountsNotificationTests {

    private static final String TOKEN = "telephone-de-monique-0123456789-abcdefghijklmnopqrstuvwxyz";
    private static final String OTHER_TOKEN = "telephone-de-patrice-0123456789-abcdefghijklmnopqrstuv";
    private static final String DEVICE = DeviceNotificationController.DEVICE_HEADER;
    private static final String PUSH_TOKEN = "fcm-jeton:APA91b-monique_0123456789";
    private static final String MENTION = " — compte de Monique Dupont";

    @Autowired private RecordingPushSender push;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private DeviceNotificationService notifications;

    /** Compte personnel, relié au membre « Monique ». */
    private static RequestPostProcessor monique() {
        return user("monique").roles("MEMBRE");
    }

    /** Second compte de la même personne, ouvert sur le même téléphone. */
    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    private static RequestPostProcessor chef() {
        return user("chef").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    /** Autre personne, jamais connectée sur le téléphone de Monique ; reliée au membre « Patrice ». */
    private static RequestPostProcessor patrice() {
        return user("patrice").roles("MEMBRE");
    }

    @Test
    void forgettingTheRegisteredOwnerOnlyStopsTheirNotificationsOnThisPhone() throws Exception {
        Cookie phone = open(null, bureau());
        open(phone, monique());
        register(monique(), phone, TOKEN);
        Cookie other = open(null, monique());
        register(monique(), other, OTHER_TOKEN);
        assertEquals(List.of("bureau", "monique"), notifications.device(TOKEN).orElseThrow().accounts());
        mvc.perform(post("/api/me/accounts/remove").cookie(phone).with(bureau()).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"monique\",\"currentUsername\":\"bureau\"}"))
                .andExpect(status().isOk());
        assertEquals(List.of("bureau"), notifications.device(TOKEN).orElseThrow().accounts());
        assertEquals(List.of("monique"), notifications.device(OTHER_TOKEN).orElseThrow().accounts());
    }

    @Test
    void deviceReceivesTheNotificationsOfEveryAccountOpenedOnItWhateverTheDisplayedAccount() throws Exception {
        Cookie phone = phoneOfMoniqueDisplayingAdmin();
        // Un appareil, dont le dernier compte affiché est le propriétaire ; seule l'empreinte du cookie est conservée
        assertEquals(1, count("SELECT COUNT(*) FROM user_devices"));
        assertEquals("admin", jdbc.queryForObject("SELECT username FROM user_devices", String.class));
        assertEquals(DeviceNotificationService.hash(phone.getValue()), jdbc.queryForObject("SELECT switcher_hash FROM user_devices", String.class));
        mvc.perform(put("/api/device/push-token").header(DEVICE, TOKEN).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + PUSH_TOKEN + "\"}")).andExpect(status().isOk());
        // Le compte personnel, mémorisé sur l'appareil sans en être le propriétaire, « a un appareil »
        JsonNode prefs = call(get("/api/me/notifications/push"), monique(), null);
        assertEquals(1, prefs.get("devices").asInt());
        assertTrue(prefs.get("instant").asBoolean());
        assertEquals(1, call(get("/api/me/notifications/push"), admin(), null).get("devices").asInt());
        assertEquals(0, call(get("/api/me/notifications/push"), patrice(), null).get("devices").asInt());

        // Tâche attribuée au membre du compte personnel alors que l'appareil affiche l'autre compte : notification
        // reçue, avec la mention du compte, et appareil réveillé par push
        long taskId = jdbc.queryForObject("SELECT MIN(id) FROM planning_tasks WHERE responsible NOT IN ('Monique', 'Patrice')", Long.class);
        assign(taskId, "Monique");
        JsonNode items = feed(TOKEN);
        assertEquals(1, items.size(), items.toString());
        assertEquals("TASK_ASSIGNED", items.get(0).get("kind").asText());
        assertEquals("ouvrir=tache&id=" + taskId, items.get(0).get("link").asText());
        assertTrue(items.get(0).get("body").asText().endsWith(MENTION), items.toString());
        assertEquals(6, items.get(0).size(), "aucune autre donnée n'est ajoutée à la notification");
        assertEquals(List.of(PUSH_TOKEN), push.woken);
        long id = items.get(0).get("id").asLong();
        assertEquals("monique", jdbc.queryForObject("SELECT username FROM user_notifications WHERE id = ?", String.class, id));
        assertFalse(jdbc.queryForObject("SELECT body FROM user_notifications WHERE id = ?", String.class, id).contains("compte de"));

        // Texte au plus long : la mention tient dans la longueur maximale
        String body = jdbc.queryForObject("SELECT body FROM user_notifications WHERE id = ?", String.class, id);
        jdbc.update("UPDATE user_notifications SET body = ? WHERE id = ?", "x".repeat(500), id);
        String longBody = feed(TOKEN).get(0).get("body").asText();
        assertEquals(500, longBody.length());
        assertTrue(longBody.endsWith("…" + MENTION), longBody);
        jdbc.update("UPDATE user_notifications SET body = ? WHERE id = ?", body, id);

        // « Me le rappeler demain » puis « Ne plus me le rappeler », depuis l'appareil qui affiche l'autre compte
        mvc.perform(post("/api/device/notifications/" + id + "/snooze").header(DEVICE, TOKEN)).andExpect(status().isOk());
        assertEquals(0, feed(TOKEN).size());
        jdbc.update("UPDATE user_notifications SET remind_at = ? WHERE id = ?", Timestamp.valueOf(LocalDateTime.now(ZoneId.of("Europe/Paris")).minusMinutes(1)), id);
        notifications.dispatchPending();
        assertEquals(2, push.woken.size());
        assertEquals(1, feed(TOKEN).size());
        assertTrue(json.readTree(mvc.perform(post("/api/device/notifications/" + id + "/dismiss").header(DEVICE, TOKEN))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("done").asBoolean());
        assertEquals(0, feed(TOKEN).size());
        assertEquals(1, count("SELECT COUNT(*) FROM user_notifications WHERE id = ? AND dismissed_at IS NOT NULL", id));

        // Message du bureau, reçu par les deux comptes : affiché une seule fois sur l'appareil, sans mention (le compte
        // affiché le reçoit aussi), un seul signal de réveil ; terminé pour les deux comptes de l'appareil
        call(post("/api/messages"), bureau(), "{\"title\":\"Assemblée générale\",\"body\":\"Le 12/12\",\"pinned\":false}");
        assertEquals(2, count("SELECT COUNT(*) FROM user_notifications WHERE kind = 'MESSAGE_NEW'"));
        items = feed(TOKEN);
        assertEquals(1, items.size(), items.toString());
        assertEquals("Assemblée générale", items.get(0).get("body").asText());
        assertEquals(3, push.woken.size());
        mvc.perform(post("/api/device/notifications/" + items.get(0).get("id").asLong() + "/dismiss").header(DEVICE, TOKEN)).andExpect(status().isOk());
        assertEquals(0, feed(TOKEN).size());
        assertEquals(0, count("SELECT COUNT(*) FROM user_notifications WHERE kind = 'MESSAGE_NEW' AND dismissed_at IS NULL"));

        // Chaque compte garde ses réglages : sondages désactivés pour le compte affiché, comptes rendus pour le compte
        // personnel. Le sondage arrive pour le compte personnel (mention), le compte rendu pour le compte affiché
        call(put("/api/me/notifications/push"), admin(), "{\"disabledKinds\":[\"POLL_NEW\"]}");
        call(put("/api/me/notifications/push"), monique(), "{\"disabledKinds\":[\"CR_NEW\"]}");
        call(post("/api/polls"), bureau(), "{\"title\":\"Date de la réunion\",\"pollType\":\"CHOICE\",\"allowMultiple\":false,\"options\":[{\"label\":\"Lundi\"},{\"label\":\"Mardi\"}]}");
        call(post("/api/cr-links"), bureau(), "{\"title\":\"CR du bureau\",\"url\":\"https://association.sharepoint.example/cr\",\"meetingDate\":\"2026-11-10\"}");
        assertEquals(List.of("monique"), jdbc.queryForList("SELECT username FROM user_notifications WHERE kind = 'POLL_NEW'", String.class));
        assertEquals(List.of("admin"), jdbc.queryForList("SELECT username FROM user_notifications WHERE kind = 'CR_NEW'", String.class));
        items = feed(TOKEN);
        assertEquals(2, items.size(), items.toString());
        assertEquals("POLL_NEW", items.get(0).get("kind").asText());
        assertEquals("« Date de la réunion » : donnez votre avis" + MENTION, items.get(0).get("body").asText());
        assertEquals("CR_NEW", items.get(1).get("kind").asText());
        assertEquals("CR du bureau (réunion du 10/11/2026)", items.get(1).get("body").asText());
        // Type désactivé après coup par le compte de la notification : plus affichée, même si l'autre compte le garde
        call(put("/api/me/notifications/push"), monique(), "{\"disabledKinds\":[\"CR_NEW\",\"POLL_NEW\"]}");
        assertEquals(List.of("CR_NEW"), feed(TOKEN).findValuesAsString("kind"));
        call(put("/api/me/notifications/push"), monique(), "{\"disabledKinds\":[\"CR_NEW\"]}");

        // Le compte personnel redevient le compte affiché : la mention passe sur les notifications de l'autre compte
        register(monique(), phone, TOKEN);
        assertEquals(1, count("SELECT COUNT(*) FROM user_devices"));
        items = feed(TOKEN);
        assertEquals(2, items.size(), items.toString());
        assertEquals("« Date de la réunion » : donnez votre avis", items.get(0).get("body").asText());
        assertEquals("CR du bureau (réunion du 10/11/2026) — compte de admin", items.get(1).get("body").asText());

        // Jeton de push refusé alors que la notification est celle d'un compte mémorisé : oublié, comme pour le propriétaire
        register(admin(), phone, TOKEN);
        push.result = PushSender.Result.UNREGISTERED;
        assign(taskId, "Patrice");
        assign(taskId, "Monique");
        assertEquals(0, count("SELECT COUNT(*) FROM user_devices WHERE push_token IS NOT NULL"));
        assertFalse(call(get("/api/me/notifications/push"), monique(), null).get("instant").asBoolean());
    }

    @Test
    void accountsNeverOpenedOnTheDeviceForgedCookiesAndViewAsGetNothing() throws Exception {
        Cookie phone = phoneOfMoniqueDisplayingAdmin();
        long taskId = jdbc.queryForObject("SELECT MIN(id) FROM planning_tasks WHERE responsible NOT IN ('Monique', 'Patrice')", Long.class);
        long otherTaskId = jdbc.queryForObject("SELECT MAX(id) FROM planning_tasks WHERE responsible NOT IN ('Monique', 'Patrice')", Long.class);
        assign(taskId, "Monique");

        // Patrice a son propre téléphone : chaque appareil ne lit que les notifications de ses comptes
        Cookie otherPhone = open(null, patrice());
        register(patrice(), otherPhone, OTHER_TOKEN);
        assign(otherTaskId, "Patrice");
        assertEquals(List.of("ouvrir=tache&id=" + taskId), feed(TOKEN).findValuesAsString("link"));
        JsonNode hers = feed(OTHER_TOKEN);
        assertEquals(List.of("ouvrir=tache&id=" + otherTaskId), hers.findValuesAsString("link"));
        assertFalse(hers.get(0).get("body").asText().contains("compte de"), hers.toString());

        // Identifiant d'une notification d'un compte étranger à l'appareil : rien n'est modifié
        long hersId = hers.get(0).get("id").asLong();
        Timestamp remindAt = jdbc.queryForObject("SELECT remind_at FROM user_notifications WHERE id = ?", Timestamp.class, hersId);
        for (String action : List.of("dismiss", "snooze")) {
            assertFalse(json.readTree(mvc.perform(post("/api/device/notifications/" + hersId + "/" + action).header(DEVICE, TOKEN))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("done").asBoolean());
        }
        assertEquals(1, count("SELECT COUNT(*) FROM user_notifications WHERE id = ? AND dismissed_at IS NULL", hersId));
        assertEquals(remindAt, jdbc.queryForObject("SELECT remind_at FROM user_notifications WHERE id = ?", Timestamp.class, hersId));
        // Elle ne peut pas non plus retirer un appareil dont elle ne fait pas partie
        call(post("/api/me/notifications/devices/unregister"), patrice(), "{\"token\":\"" + TOKEN + "\"}");
        assertEquals(2, count("SELECT COUNT(*) FROM user_devices"));
        assertEquals(1, feed(TOKEN).size());

        // Cookie connu du serveur mais présenté par un compte qui n'y est pas mémorisé, puis cookie forgé : l'appareil
        // n'est relié à aucun autre compte
        register(patrice(), phone, OTHER_TOKEN);
        assertNull(jdbc.queryForObject("SELECT switcher_hash FROM user_devices WHERE username = 'patrice'", String.class));
        assertEquals(List.of("ouvrir=tache&id=" + otherTaskId), feed(OTHER_TOKEN).findValuesAsString("link"));
        register(patrice(), otherPhone, OTHER_TOKEN);
        assertNotNull(jdbc.queryForObject("SELECT switcher_hash FROM user_devices WHERE username = 'patrice'", String.class));
        register(patrice(), new Cookie("ORG_ACCOUNTS", "x".repeat(43)), OTHER_TOKEN);
        assertNull(jdbc.queryForObject("SELECT switcher_hash FROM user_devices WHERE username = 'patrice'", String.class));
        // Empreinte posée en base sans compte mémorisé correspondant : elle ne relie rien non plus
        jdbc.update("UPDATE user_devices SET switcher_hash = ? WHERE username = 'patrice'", DeviceNotificationService.hash("x".repeat(43)));
        assertEquals(1, feed(OTHER_TOKEN).size());
        assertEquals(1, feed(TOKEN).size());

        // « Vue comme une autre personne » : aucun enregistrement, l'appareil ne change ni de compte ni de cookie
        MockHttpSession session = new MockHttpSession();
        var adminLogin = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        Cookie adminPhone = mvc.perform(get("/api/me").session(session).with(adminLogin)).andExpect(status().isOk())
                .andReturn().getResponse().getCookie("ORG_ACCOUNTS");
        mvc.perform(post("/api/me/view-as").session(session).with(adminLogin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"MEMBRE\",\"username\":\"patrice\"}")).andExpect(status().isOk());
        List<Map<String, Object>> before = jdbc.queryForList("SELECT * FROM user_devices ORDER BY id");
        mvc.perform(post("/api/me/accounts/remove").session(session).cookie(adminPhone).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"patrice\"}")).andExpect(status().isForbidden());
        for (String path : List.of("/api/me/notifications/devices", "/api/me/notifications/devices/unregister")) {
            mvc.perform(post(path).session(session).cookie(adminPhone).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"token\":\"" + OTHER_TOKEN + "\"}")).andExpect(status().is4xxClientError());
        }
        assertEquals(before, jdbc.queryForList("SELECT * FROM user_devices ORDER BY id"));

        // Limite globale et ordre de rappel, tous comptes de l'appareil confondus
        jdbc.update("DELETE FROM user_notifications");
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Europe/Paris")).withNano(0);
        for (int i = 0; i < 24; i++) {
            jdbc.update("INSERT INTO user_notifications (username, kind, dedupe_key, title, body, created_at, remind_at) "
                    + "VALUES (?, 'MESSAGE_NEW', ?, 'Message du bureau', ?, ?, ?)", i % 2 == 0 ? "admin" : "monique", "essai:" + i, "n" + i,
                    Timestamp.valueOf(now), Timestamp.valueOf(now.minusMinutes(i + 1)));
        }
        List<String> bodies = feed(TOKEN).findValuesAsString("body");
        assertEquals(20, bodies.size());
        assertEquals(List.of("n23 — compte de Monique Dupont", "n22", "n21 — compte de Monique Dupont"), bodies.subList(0, 3));
        assertEquals("n4", bodies.get(19));

        // Appareil non enregistré de nouveau depuis 180 jours : oublié, même avec des comptes mémorisés
        jdbc.update("UPDATE user_devices SET last_seen_at = ? WHERE username = 'admin'", Timestamp.valueOf(LocalDateTime.now().minusDays(181)));
        mvc.perform(get("/api/device/notifications").header(DEVICE, TOKEN)).andExpect(status().isUnauthorized());
    }

    @Test
    void unregisterRemovedAccountAndLogoutKeepTheOtherAccountsOfTheDeviceOnly() throws Exception {
        Cookie phone = phoneOfMoniqueDisplayingAdmin();
        long taskId = jdbc.queryForObject("SELECT MIN(id) FROM planning_tasks WHERE responsible NOT IN ('Monique', 'Patrice')", Long.class);
        assign(taskId, "Monique");
        assertEquals(1, feed(TOKEN).size());

        // « Désactiver sur cet appareil » vaut pour l'appareil entier, depuis n'importe lequel de ses comptes
        JsonNode prefs = call(post("/api/me/notifications/devices/unregister"), monique(), "{\"token\":\"" + TOKEN + "\"}");
        assertEquals(0, prefs.get("devices").asInt());
        assertEquals(0, count("SELECT COUNT(*) FROM user_devices"));
        mvc.perform(get("/api/device/notifications").header(DEVICE, TOKEN)).andExpect(status().isUnauthorized());
        register(admin(), phone, TOKEN);
        assertEquals(1, feed(TOKEN).size());

        // Compte mémorisé retiré par un administrateur : ses notifications sont oubliées, plus rien n'est créé pour lui ;
        // l'appareil reste celui de l'autre compte
        call(post("/api/messages"), bureau(), "{\"title\":\"Premier message\",\"body\":\"…\",\"pinned\":false}");
        mvc.perform(delete("/api/member-links/monique/account").with(chef()).with(csrf())).andExpect(status().isOk());
        assertEquals(0, count("SELECT COUNT(*) FROM user_notifications WHERE username = 'monique'"));
        assign(taskId, "Patrice");
        assign(taskId, "Monique");
        assertEquals(0, count("SELECT COUNT(*) FROM user_notifications WHERE username = 'monique'"));
        assertEquals(0, call(get("/api/me/notifications/push"), monique(), null).get("devices").asInt());
        assertEquals(List.of("Premier message"), feed(TOKEN).findValuesAsString("body"));
        // Notification restée en base pour le compte retiré (écriture antérieure) : jamais rendue à l'appareil
        jdbc.update("INSERT INTO user_notifications (username, kind, dedupe_key, title, body, created_at, remind_at) "
                + "VALUES ('monique', 'MESSAGE_NEW', 'ancienne', 'Message du bureau', 'Ancien', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
        assertEquals(List.of("Premier message"), feed(TOKEN).findValuesAsString("body"));
        long stale = jdbc.queryForObject("SELECT id FROM user_notifications WHERE dedupe_key = 'ancienne'", Long.class);
        mvc.perform(post("/api/device/notifications/" + stale + "/dismiss").header(DEVICE, TOKEN)).andExpect(status().isOk());
        assertEquals(1, count("SELECT COUNT(*) FROM user_notifications WHERE id = ? AND dismissed_at IS NULL", stale));
        jdbc.update("DELETE FROM user_notifications WHERE id = ?", stale);

        // Il ouvre de nouveau l'application sur ce téléphone : il réapparaît, sans lien (le retrait l'a supprimé, rien
        // n'est deviné) ; un administrateur le relie de nouveau, et il reçoit de nouveau ses notifications
        open(phone, monique());
        linkToMember("monique", "Monique");
        assign(taskId, "Patrice");
        assign(taskId, "Monique");
        assertEquals(2, feed(TOKEN).size());

        // Propriétaire de l'appareil retiré : ses notifications sont oubliées, l'appareil reste à l'autre compte mémorisé
        mvc.perform(delete("/api/member-links/admin/account").with(chef()).with(csrf())).andExpect(status().isOk());
        assertEquals(0, count("SELECT COUNT(*) FROM user_notifications WHERE username = 'admin'"));
        assertEquals("monique", jdbc.queryForObject("SELECT username FROM user_devices", String.class));
        JsonNode items = feed(TOKEN);
        assertEquals(List.of("TASK_ASSIGNED"), items.findValuesAsString("kind"));
        assertFalse(items.get(0).get("body").asText().contains("compte de"), items.toString());
        call(post("/api/messages"), bureau(), "{\"title\":\"Deuxième message\",\"body\":\"…\",\"pinned\":false}");
        assertEquals(List.of("monique"), jdbc.queryForList("SELECT username FROM user_notifications WHERE kind = 'MESSAGE_NEW'", String.class));
        assertEquals(0, call(get("/api/me/notifications/push"), admin(), null).get("devices").asInt());

        // « Se déconnecter » oublie les comptes de l'appareil : seul le dernier compte qui l'a enregistré reçoit encore
        open(phone, admin());
        register(admin(), phone, TOKEN);
        assertEquals(List.of("monique", "monique"), jdbc.queryForList("SELECT username FROM user_notifications WHERE dismissed_at IS NULL", String.class));
        assertEquals(2, feed(TOKEN).size());
        mvc.perform(post("/logout").with(admin()).cookie(phone).with(csrf())).andExpect(status().is3xxRedirection());
        assertEquals(0, count("SELECT COUNT(*) FROM device_accounts"));
        assertEquals(0, feed(TOKEN).size());
        assertEquals(0, call(get("/api/me/notifications/push"), monique(), null).get("devices").asInt());

        // Une autre personne se connecte sur ce téléphone : dès l'enregistrement, les anciens comptes ne reçoivent plus rien
        Cookie newPhone = open(null, patrice());
        assertNotEquals(phone.getValue(), newPhone.getValue());
        register(patrice(), newPhone, TOKEN);
        assertEquals(1, count("SELECT COUNT(*) FROM user_devices"));
        assertEquals("patrice", jdbc.queryForObject("SELECT username FROM user_devices", String.class));
        call(post("/api/messages"), bureau(), "{\"title\":\"Troisième message\",\"body\":\"…\",\"pinned\":false}");
        assertEquals(List.of("Troisième message"), feed(TOKEN).findValuesAsString("body"));
        assertEquals(1, count("SELECT COUNT(*) FROM user_notifications WHERE kind = 'MESSAGE_NEW' AND body = 'Troisième message'"));
        assertEquals(0, call(get("/api/me/notifications/push"), admin(), null).get("devices").asInt());
        // L'ancien cookie, rejoué, ne relie plus l'appareil à personne
        register(patrice(), phone, TOKEN);
        assertNull(jdbc.queryForObject("SELECT switcher_hash FROM user_devices", String.class));
    }

    // ------------------------------------------------------------------------------------------------

    /**
     * Téléphone sur lequel le compte personnel puis le second compte ont été ouverts (même cookie) ; l'appareil est
     * enregistré à chaque ouverture : le compte affiché, donc son propriétaire, est le second.
     */
    private Cookie phoneOfMoniqueDisplayingAdmin() throws Exception {
        // Aucune tâche à faire dans les sept jours : l'enregistrement d'un appareil ne crée pas de rappel d'échéance
        jdbc.update("UPDATE planning_tasks SET fixed_date = ?", java.sql.Date.valueOf(LocalDate.now(ZoneId.of("Europe/Paris")).plusDays(60)));
        Cookie phone = open(null, monique());
        // Comptes reliés par un administrateur à la personne de chaque membre (identifiant, jamais le nom)
        linkToMember("monique", "Monique");
        linkToMember("patrice", "Patrice");
        jdbc.update("UPDATE app_users SET custom_name = 'Monique Dupont' WHERE username = 'monique'");
        register(monique(), phone, TOKEN);
        open(phone, admin());
        register(admin(), phone, TOKEN);
        return phone;
    }

    /** Lien fixé par un administrateur entre le compte et la personne du membre (rien n'est deviné au nom du compte). */
    private void linkToMember(String username, String member) {
        jdbc.update("INSERT INTO user_member_links (username, member_name, person_id, updated_at, admin_confirmed, confirmed_by) "
                + "SELECT ?, m.name, COALESCE(m.person_id, m.id), CURRENT_TIMESTAMP, TRUE, 'Admin' FROM members m "
                + "WHERE m.name = ? AND m.season_id = (SELECT MAX(season_id) FROM members WHERE name = ?)", username, member, member);
    }

    /** Ouverture de l'application (GET /api/me) : le compte est mémorisé sur l'appareil ; rend le cookie de l'appareil. */
    private Cookie open(Cookie phone, RequestPostProcessor who) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/me").with(who);
        Cookie issued = mvc.perform(phone == null ? request : request.cookie(phone)).andExpect(status().isOk())
                .andReturn().getResponse().getCookie("ORG_ACCOUNTS");
        assertTrue(phone != null || issued != null);
        return phone == null ? issued : phone;
    }

    private void register(RequestPostProcessor who, Cookie phone, String token) throws Exception {
        mvc.perform(post("/api/me/notifications/devices").with(who).cookie(phone).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"token\":\"" + token + "\"}")).andExpect(status().isOk());
    }

    private JsonNode call(MockHttpServletRequestBuilder request, RequestPostProcessor who, String body) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return json.readTree(mvc.perform(request.with(who).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private JsonNode feed(String token) throws Exception {
        return json.readTree(mvc.perform(get("/api/device/notifications").header(DEVICE, token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private void assign(long taskId, String responsible) throws Exception {
        Map<String, Object> t = jdbc.queryForMap("SELECT event_id, description, offset_value, offset_unit, status FROM planning_tasks WHERE id = ?", taskId);
        call(put("/api/tasks/" + taskId), bureau(), json.writeValueAsString(Map.of("eventId", t.get("EVENT_ID"), "description", t.get("DESCRIPTION"),
                "offsetValue", t.get("OFFSET_VALUE"), "offsetUnit", t.get("OFFSET_UNIT"), "status", "À faire", "responsible", responsible)));
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }
}
