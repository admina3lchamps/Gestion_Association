package asso.gestion.safety;

import asso.gestion.history.ChangeLogService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import asso.gestion.mail.MailSender;
import asso.gestion.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Sûreté : ce qu'un simple membre ne doit pas pouvoir faire (effacer ses traces, envoyer des e-mails en série, se faire
 * passer pour un autre, saturer le serveur, bloquer les autres, utiliser une rubrique masquée), et l'alerte envoyée aux
 * administrateurs quand un compte dépasse un seuil.
 */
@SpringBootTest(properties = "asso.limits.notes-total-chars=20000")
@ActiveProfiles("test")
@Import(MemberSafetyTests.MailConfig.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class MemberSafetyTests {

    record Mail(String to, String subject, String html) {}

    static class Recorder implements MailSender {
        final List<Mail> sent = new CopyOnWriteArrayList<>();
        final List<String> bulk = new CopyOnWriteArrayList<>();

        @Override
        public void send(String to, String subject, String html) {
            sent.add(new Mail(to, subject, html));
        }

        @Override
        public void sendToMany(List<String> bcc, String subject, String html, String replyTo, List<Attachment> attachments) {
            bulk.add(subject);
        }
    }

    @TestConfiguration
    static class MailConfig {
        @Bean
        @Primary
        Recorder recorder() {
            return new Recorder();
        }
    }

    private static final String JPEG = "data:image/jpeg;base64,"
            + Base64.getEncoder().encodeToString(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3, 4});

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private Recorder mails;
    @Autowired private ChangeLogService history;

    private static RequestPostProcessor membre(String login) {
        return user(login).roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
    }

    private ResultActions send(MockHttpServletRequestBuilder request, RequestPostProcessor who, String body) throws Exception {
        MockHttpServletRequestBuilder r = request.with(who).with(csrf());
        return mvc.perform(body == null ? r : r.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** Alertes reçues par les administrateurs dont l'objet contient ce texte (l'envoi se fait en arrière-plan). */
    private List<Mail> alerts(String subjectPart, int expected) throws InterruptedException {
        List<Mail> found = List.of();
        for (int i = 0; i < 40; i++) {
            found = mails.sent.stream().filter(m -> m.subject().contains("Alerte") && m.subject().contains(subjectPart)).toList();
            if (found.size() >= Math.max(expected, 1)) {
                break;
            }
            Thread.sleep(expected == 0 ? 20 : 100);
        }
        return found;
    }

    @Test
    void memberCannotEraseItsHistoryAndMassDeletionsAlertTheAdmins() throws Exception {
        List<Long> tasks = jdbc.queryForList("SELECT id FROM planning_tasks ORDER BY id LIMIT 24", Long.class);
        long stock = jdbc.queryForObject("SELECT MIN(id) FROM stock_items", Long.class);

        // Une suppression, puis plus de cent petites écritures : la suppression reste dans l'Historique (annulable)
        send(delete("/api/tasks/" + tasks.get(0)), membre("membre"), null).andExpect(status().is2xxSuccessful());
        long deletion = jdbc.queryForObject("SELECT MAX(id) FROM change_log WHERE username = 'membre'", Long.class);
        for (int i = 0; i < 105; i++) {
            send(put("/api/stocks/" + stock), membre("membre"), "{\"quantity\":" + (50 + i) + "}").andExpect(status().isOk());
        }
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE id = ?", Integer.class, deletion));
        assertEquals(106, jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE username = 'membre'", Integer.class));
        assertEquals(0, alerts("Suppressions", 0).size(), "une suppression isolée n'alerte personne");

        // Suppressions en série par un simple membre : une seule alerte aux administrateurs, sans contenu des tâches
        String description = jdbc.queryForObject("SELECT description FROM planning_tasks WHERE id = ?", String.class, tasks.get(5));
        for (int i = 1; i < 12; i++) {
            send(delete("/api/tasks/" + tasks.get(i)), membre("membre"), null).andExpect(status().is2xxSuccessful());
        }
        List<Mail> alerts = alerts("Suppressions", 1);
        assertEquals(1, alerts.size(), mails.sent.toString());
        assertTrue(alerts.get(0).html().contains("membre"), alerts.get(0).html());
        assertFalse(alerts.get(0).html().contains(description), "aucun contenu dans l'alerte");
        assertFalse(alerts.get(0).to().isBlank());

        // Ces douze suppressions restent sous le seuil du bureau, mais comptent pour la suite.
        for (int i = 12; i < 24; i++) {
            send(delete("/api/tasks/" + tasks.get(i)), bureau(), null).andExpect(status().is2xxSuccessful());
        }
        Thread.sleep(300);
        assertEquals(1, alerts("Suppressions", 1).size());
        assertEquals(12, jdbc.queryForObject("SELECT SUM(amount) FROM member_activity WHERE username = 'bureau' AND kind = 'WRITE'", Integer.class));
        assertEquals(12, jdbc.queryForObject("SELECT SUM(amount) FROM member_activity WHERE username = 'bureau' AND kind = 'DELETE'", Integer.class));
    }

    private void activity(String login, String kind, int amount, int hoursAgo) {
        jdbc.update("INSERT INTO member_activity (username, kind, amount, created_at) VALUES (?, ?, ?, ?)",
                login, kind, amount, Timestamp.valueOf(LocalDateTime.now().minusHours(hoursAgo)));
    }

    @Test
    void aBurstRollsBackTheWriteAndItsHistoryIncludingAnUndo() throws Exception {
        long stock = jdbc.queryForObject("SELECT MIN(id) FROM stock_items", Long.class);
        String url = "/api/stocks/" + stock;
        activity("alice", "WRITE", 199, 0);
        send(put(url), membre("alice"), "{\"quantity\":42}").andExpect(status().isOk());
        long change = jdbc.queryForObject("SELECT MAX(id) FROM change_log WHERE username = 'alice'", Long.class);
        send(post("/api/my-changes/" + change + "/undo"), membre("alice"), null).andExpect(status().isBadRequest());
        send(put(url), membre("ALICE"), "{\"quantity\":43}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").exists());
        // La dixième suppression est elle aussi refusée : ne pas l'annoncer comme faite.
        activity("alice", "DELETE", 9, 0);
        send(delete("/api/tasks/1"), membre("alice"), null).andExpect(status().isBadRequest());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM member_activity WHERE kind = 'ALERT:DELETIONS'", Integer.class));
        assertEquals(42, jdbc.queryForObject("SELECT quantity FROM stock_items WHERE id = ?", Integer.class, stock));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE reverted_by_id IS NULL", Integer.class));
        assertEquals(200, jdbc.queryForObject("SELECT SUM(amount) FROM member_activity WHERE username = 'alice' AND kind = 'WRITE'", Integer.class));

        // Les 24 h restent bornées même sans rafale dans les dix dernières minutes.
        activity("bob", "WRITE", 800, 2);
        send(put(url), membre("bob"), "{\"quantity\":44}").andExpect(status().isBadRequest());
        activity("admin", "WRITE", 2000, 0);
        send(put(url), admin(), "{\"quantity\":45}").andExpect(status().isOk());
        assertEquals(1, alerts("Modifications en série (alice)", 1).size());
    }

    @Test
    void aRefusedDeletionLeavesNoTraceExceptOneAlertForTheAdmins() throws Exception {
        String title = "Ne pas reprendre ce titre";
        long id = jdbc.queryForObject("SELECT MIN(id) FROM planning_tasks", Long.class);
        jdbc.update("UPDATE planning_tasks SET description = ? WHERE id = ?", title, id);
        jdbc.update("INSERT INTO comments (task_id, body, created_at) VALUES (?, ?, CURRENT_TIMESTAMP)", id, title);
        String url = "/api/tasks/" + id;
        // Il ne reste à chacun qu'une suppression : la tâche emporterait aussi son commentaire.
        activity("alice", "DELETE", 29, 0);
        activity("bureau", "DELETE", 99, 0);
        for (RequestPostProcessor who : List.of(membre("alice"), bureau(), bureau())) {
            send(delete(url), who, null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").exists());
        }
        assertEquals(title, jdbc.queryForObject("SELECT description FROM planning_tasks WHERE id = ?", String.class, id));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM comments WHERE task_id = ? AND body = ?", Integer.class, id, title));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM change_log", Integer.class));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM member_activity WHERE kind = 'ALERT:DELETIONS'", Integer.class));
        List<Mail> sent = alerts("Suppressions", 2);
        assertEquals(2, sent.size());
        assertTrue(sent.stream().allMatch(m -> m.to().equals("admin@association.example") && !m.toString().contains(title)));
        activity("admin", "DELETE", 500, 0);
        send(delete(url), admin(), null).andExpect(status().is2xxSuccessful());
    }

    @Test
    @WithMockUser(username = "bureau", roles = {"MEMBRE", "BUREAU"})
    void aBatchCountsEachUpdatedRowButNotAnImportAReorderingOrAReconciliation() throws Exception {
        activity("bureau", "WRITE", 395, 0);
        history.record("Ordre", () -> jdbc.update("UPDATE stock_items SET display_order = id"));
        jdbc.update("INSERT INTO accounting_accounts (name) VALUES ('Compte')");
        for (int i = 0; i < 2; i++) {
            jdbc.update("INSERT INTO accounting_entries (entry_date, kind, account_id, amount_enc, label_enc) "
                    + "SELECT CURRENT_DATE, 'INCOME', MIN(id), 'x', 'y' FROM accounting_accounts");
        }
        history.record("Pointage", () -> jdbc.update("UPDATE accounting_entries SET reconciled = TRUE"));
        int before = jdbc.queryForObject("SELECT SUM(quantity) FROM stock_items", Integer.class);
        assertThrows(IllegalArgumentException.class, () -> history.record("Lot",
                () -> jdbc.update("UPDATE stock_items SET quantity = quantity + 1")));
        assertEquals(before, jdbc.queryForObject("SELECT SUM(quantity) FROM stock_items", Integer.class));
        history.record("Une ligne", () -> jdbc.update("UPDATE stock_items SET quantity = quantity + 1 WHERE id = (SELECT MIN(id) FROM stock_items)"));
        String records = """
                {"adherents":[{"lastName":"Exemple","feePaid":false},{"lastName":"Essai","feePaid":false}]}""";
        send(post("/api/adherents/import"), bureau(), records).andExpect(status().isOk());
        send(post("/api/adherents/import"), bureau(), records.replace("false", "true")).andExpect(status().isOk());
    }

    @Test
    void aRiseIsComparedOnlyWithTheAccountsPastAndDoesNotBlockTheWrite() throws Exception {
        for (int hours : List.of(36, 60, 84)) {
            activity("bureau", "WRITE", 10, hours);
            activity("habitue", "WRITE", 50, hours);
        }
        for (String login : List.of("nouveau", "habitue", "bureau")) {
            activity(login, "WRITE", 49, 2);
            send(post("/api/todos"), login.equals("bureau") ? bureau() : membre(login),
                    "{\"title\":\"Texte privé\"}").andExpect(status().isOk());
        }
        List<Mail> sent = alerts("Hausse", 1);
        assertEquals(1, sent.size());
        assertTrue(sent.getFirst().subject().contains("bureau"));
        assertFalse(sent.getFirst().html().contains("Texte privé"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM member_activity WHERE kind LIKE 'ALERT:%'", Integer.class));
    }

    @Test
    void pollEmailsAreLimitedPerMemberAndAMemberCannotLinkItselfToAName() throws Exception {
        jdbc.update("INSERT INTO app_users (username, display_name, external_email) VALUES ('claire', 'Claire', 'claire@courriel.example')");
        String poll = "{\"title\":\"Sondage %d\",\"pollType\":\"CHOICE\",\"options\":[{\"label\":\"Oui\"},{\"label\":\"Non\"}]}";
        long[] ids = new long[5];
        for (int i = 0; i < 5; i++) {
            ids[i] = json.readTree(send(post("/api/polls"), membre("alice"), poll.formatted(i)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString()).get("id").asLong();
        }
        // Sixième sondage du jour pour un simple membre : refusé
        send(post("/api/polls"), membre("alice"), poll.formatted(6)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").exists());
        assertEquals(5, jdbc.queryForObject("SELECT COUNT(*) FROM polls WHERE created_by_username = 'alice'", Integer.class));

        // Un e-mail de sondage par heure et par membre, quel que soit le sondage
        send(post("/api/polls/" + ids[0] + "/email"), membre("alice"), "{\"message\":\"Merci\"}").andExpect(status().isOk());
        send(post("/api/polls/" + ids[1] + "/email"), membre("alice"), "{\"message\":\"Encore\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("moins d'une heure")));
        assertEquals(1, mails.bulk.size());
        assertEquals(1, alerts("Sondages", 1).size(), mails.sent.toString());
        // Le bureau n'est pas limité
        send(post("/api/polls/" + ids[1] + "/email"), bureau(), "{}").andExpect(status().isOk());
        send(post("/api/polls/" + ids[1] + "/email"), bureau(), "{}").andExpect(status().isOk());
        send(post("/api/polls"), bureau(), poll.formatted(7)).andExpect(status().isOk());
        assertEquals(3, mails.bulk.size());

        // « Je suis : … » n'existe plus : un membre ne se relie pas lui-même à un nom (votes et e-mails signés de ce nom)
        send(put("/api/me/member"), membre("bob"), "{\"memberName\":\"Patrice\"}").andExpect(status().is4xxClientError());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM user_member_links", Integer.class));

        // Compte sans nom affiché (colonne facultative, ex. sauvegarde importée) : même refus, et l'alerte part quand même
        jdbc.update("INSERT INTO app_users (username, display_name) VALUES ('zoe', NULL)");
        for (int i = 0; i < 5; i++) {
            send(post("/api/polls"), membre("zoe"), poll.formatted(10 + i)).andExpect(status().isOk());
        }
        send(post("/api/polls"), membre("zoe"), poll.formatted(16)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").exists());
        List<Mail> alerts = alerts("(zoe)", 1);
        assertEquals(1, alerts.size(), mails.sent.toString());
        assertTrue(alerts.get(0).html().contains("<strong>zoe</strong>"), alerts.get(0).html());
    }

    @Test
    void notesAndChatAreBoundedInVolume() throws Exception {
        long section = jdbc.queryForObject("SELECT MIN(id) FROM note_sections", Long.class);
        String page = "{\"sectionId\":" + section + ",\"title\":\"Page %d\",\"body\":\"%s\"}";
        String big = "a".repeat(15000);
        // Volume total du bloc-notes (limite abaissée à 20 000 caractères pour ce test)
        long first = json.readTree(send(post("/api/notes/pages"), membre("alice"), page.formatted(0, big)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).get("id").asLong();
        send(post("/api/notes/pages"), membre("alice"), page.formatted(1, big)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("plein")));
        send(put("/api/notes/pages/" + first), membre("alice"), "{\"body\":\"" + big + big + "\"}").andExpect(status().isBadRequest());
        send(put("/api/notes/pages/" + first), membre("alice"), "{\"body\":\"court\"}").andExpect(status().isOk());
        // Vingt pages créées par jour pour un simple membre
        for (int i = 2; i <= 20; i++) {
            send(post("/api/notes/pages"), membre("alice"), page.formatted(i, "x")).andExpect(status().isOk());
        }
        send(post("/api/notes/pages"), membre("alice"), page.formatted(21, "x")).andExpect(status().isBadRequest());
        send(post("/api/notes/pages"), bureau(), page.formatted(22, "x")).andExpect(status().isOk());
        assertEquals(1, alerts("Notes", 1).size(), mails.sent.toString());

        // Messagerie : dix photos par dix minutes et trente messages par minute, par expéditeur
        jdbc.update("INSERT INTO app_users (username, display_name, last_seen) VALUES ('alice', 'Alice A.', CURRENT_TIMESTAMP)");
        jdbc.update("INSERT INTO app_users (username, display_name, last_seen) VALUES ('bob', 'Bob B.', CURRENT_TIMESTAMP)");
        long conversation = json.readTree(send(post("/api/chat/conversations"), membre("alice"), "{\"kind\":\"DIRECT\",\"members\":[\"bob\"]}")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
        String url = "/api/chat/conversations/" + conversation + "/messages";
        String photo = json.writeValueAsString(Map.of("body", "", "image", JPEG));
        for (int i = 0; i < 10; i++) {
            send(post(url), membre("alice"), photo).andExpect(status().isOk());
        }
        send(post(url), membre("alice"), photo).andExpect(status().isBadRequest());
        for (int i = 0; i < 20; i++) {
            send(post(url), membre("alice"), "{\"body\":\"message " + i + "\"}").andExpect(status().isOk());
        }
        send(post(url), membre("alice"), "{\"body\":\"de trop\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").exists());
        assertEquals(30, jdbc.queryForObject("SELECT COUNT(*) FROM chat_messages WHERE sender = 'alice'", Integer.class));
        send(post(url), membre("bob"), "{\"body\":\"réponse\"}").andExpect(status().isOk());
        assertEquals(1, alerts("Messagerie", 1).size(), mails.sent.toString());
    }

    @Test
    void locksAreCappedMaskedTabsRefuseWritesAndRepeatedRefusalsAlertTheAdmins() throws Exception {
        // Cinq fiches ouvertes au plus par compte
        List<Long> tasks = jdbc.queryForList("SELECT id FROM planning_tasks ORDER BY id LIMIT 6", Long.class);
        for (int i = 0; i < 5; i++) {
            send(put("/api/locks/task/" + tasks.get(i)), membre("justine"), null).andExpect(status().isOk());
        }
        send(put("/api/locks/task/" + tasks.get(5)), membre("justine"), null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").exists());
        send(put("/api/locks/task/" + tasks.get(0)), membre("justine"), null).andExpect(status().isOk());
        send(delete("/api/locks/task/" + tasks.get(0)), membre("justine"), null).andExpect(status().is2xxSuccessful());
        send(put("/api/locks/task/" + tasks.get(5)), membre("justine"), null).andExpect(status().isOk());
        assertEquals(1, alerts("Verrous", 1).size(), mails.sent.toString());

        // Rubrique masquée par un administrateur : écritures refusées par le serveur, sauf aux administrateurs
        String poll = "{\"title\":\"Sondage\",\"pollType\":\"CHOICE\",\"options\":[{\"label\":\"Oui\"},{\"label\":\"Non\"}]}";
        long stock = jdbc.queryForObject("SELECT MIN(id) FROM stock_items", Long.class);
        send(post("/api/polls"), membre("alice"), poll).andExpect(status().isOk());
        send(put("/api/settings"), admin(), "{\"hiddenNav\":[\"comms:polls\",\"resources:stocks\"],\"hiddenNavMobile\":[\"comms:polls\",\"resources:stocks\"]}").andExpect(status().isOk());
        send(post("/api/polls"), membre("alice"), poll).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("masquée")));
        send(put("/api/stocks/" + stock), bureau(), "{\"notes\":\"essai " + System.nanoTime() + "\"}").andExpect(status().isForbidden());
        send(post("/api/todos"), membre("alice"), "{\"title\":\"Acheter du pain\"}").andExpect(status().isOk());
        mvc.perform(get("/api/polls").with(membre("alice"))).andExpect(status().isOk());
        send(post("/api/polls"), admin(), poll).andExpect(status().isOk());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM polls", Integer.class));
        send(put("/api/settings"), admin(), "{\"hiddenNav\":[],\"hiddenNavMobile\":[]}").andExpect(status().isOk());
        send(post("/api/polls"), membre("alice"), poll).andExpect(status().isOk());

        // Masquage par appareil. Installation existante (réglage d'avant les deux blocs) : le smartphone suit l'ordinateur
        jdbc.update("DELETE FROM app_settings WHERE setting_key IN ('hidden_nav', 'hidden_nav_mobile')");
        jdbc.update("INSERT INTO app_settings (setting_key, setting_value) VALUES ('hidden_nav', 'resources:stocks')");
        mvc.perform(get("/api/settings").with(membre("alice"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.hiddenNav[0]").value("resources:stocks"))
                .andExpect(jsonPath("$.hiddenNavMobile[0]").value("resources:stocks"));
        send(put("/api/stocks/" + stock), membre("alice"), "{\"notes\":\"essai " + System.nanoTime() + "\"}").andExpect(status().isForbidden());
        // Modifier le bloc Ordinateur ne change pas le bloc Smartphone, et inversement
        send(put("/api/settings"), admin(), "{\"hiddenNav\":[\"comms:polls\"]}").andExpect(status().isOk())
                .andExpect(jsonPath("$.hiddenNav[0]").value("comms:polls"))
                .andExpect(jsonPath("$.hiddenNavMobile[0]").value("resources:stocks"));
        // Masqué sur un seul appareil : la rubrique reste utilisable sur l'autre, le serveur accepte
        send(put("/api/stocks/" + stock), membre("alice"), "{\"notes\":\"essai " + System.nanoTime() + "\"}").andExpect(status().isOk());
        send(post("/api/polls"), membre("alice"), poll).andExpect(status().isOk());
        // Masqué sur les deux : refusé
        send(put("/api/settings"), admin(), "{\"hiddenNavMobile\":[\"resources:stocks\",\"comms:polls\"]}").andExpect(status().isOk())
                .andExpect(jsonPath("$.hiddenNav.length()").value(1));
        send(post("/api/polls"), membre("alice"), poll).andExpect(status().isForbidden());
        send(put("/api/stocks/" + stock), membre("alice"), "{\"notes\":\"essai " + System.nanoTime() + "\"}").andExpect(status().isOk());
        send(put("/api/settings"), membre("alice"), "{\"hiddenNavMobile\":[]}").andExpect(status().isForbidden());
        send(put("/api/settings"), admin(), "{\"hiddenNavMobile\":[\"planning\"]}").andExpect(status().isBadRequest());
        send(put("/api/settings"), admin(), "{\"hiddenNav\":[],\"hiddenNavMobile\":[]}").andExpect(status().isOk())
                .andExpect(jsonPath("$.hiddenNavMobile").isEmpty());

        // Un interrupteur n'envoie que son changement (appareil, onglet, masqué ou non) : la liste périmée d'un écran
        // d'administration resté ouvert ne ramène pas un onglet réaffiché entre-temps
        String mask = "{\"navMask\":{\"device\":\"%s\",\"key\":\"%s\",\"hidden\":%s}}";
        send(put("/api/settings"), admin(), mask.formatted("desktop", "comms:photos", true)).andExpect(status().isOk())
                .andExpect(jsonPath("$.hiddenNav[0]").value("comms:photos")).andExpect(jsonPath("$.hiddenNavMobile").isEmpty());
        send(put("/api/settings"), admin(), mask.formatted("mobile", "comms:polls", true)).andExpect(status().isOk())
                .andExpect(jsonPath("$.hiddenNav.length()").value(1)).andExpect(jsonPath("$.hiddenNavMobile[0]").value("comms:polls"));
        send(put("/api/settings"), admin(), mask.formatted("mobile", "comms:photos", true)).andExpect(status().isOk());
        send(put("/api/settings"), admin(), mask.formatted("mobile", "comms:photos", true)).andExpect(status().isOk())
                .andExpect(jsonPath("$.hiddenNavMobile.length()").value(2));
        send(put("/api/settings"), admin(), mask.formatted("desktop", "comms:photos", false)).andExpect(status().isOk())
                .andExpect(jsonPath("$.hiddenNav").isEmpty()).andExpect(jsonPath("$.hiddenNavMobile.length()").value(2));
        send(put("/api/settings"), admin(), mask.formatted("mobile", "comms:photos", false)).andExpect(status().isOk())
                .andExpect(jsonPath("$.hiddenNavMobile.length()").value(1)).andExpect(jsonPath("$.hiddenNavMobile[0]").value("comms:polls"));
        send(put("/api/settings"), admin(), mask.formatted("tablette", "comms:photos", true)).andExpect(status().isBadRequest());
        send(put("/api/settings"), admin(), mask.formatted("mobile", "planning", true)).andExpect(status().isBadRequest());
        send(put("/api/settings"), admin(), "{\"navMask\":{\"device\":\"mobile\",\"key\":\"comms:polls\"}}").andExpect(status().isBadRequest());
        send(put("/api/settings"), bureau(), mask.formatted("mobile", "comms:polls", false)).andExpect(status().isForbidden());
        mvc.perform(get("/api/settings").with(membre("alice"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.hiddenNavMobile[0]").value("comms:polls"));
        send(put("/api/settings"), admin(), "{\"hiddenNav\":[],\"hiddenNavMobile\":[]}").andExpect(status().isOk());

        // Refus répétés (routes réservées) : alerte au dixième en dix minutes, une seule fois
        for (int i = 0; i < 12; i++) {
            send(put("/api/settings"), membre("zoe"), "{\"readOnlyMode\":true}").andExpect(status().isForbidden());
        }
        List<Mail> alerts = alerts("Refus", 1);
        assertEquals(1, alerts.size(), mails.sent.toString());
        assertTrue(alerts.get(0).html().contains("zoe"));
        // Les refus de la lecture seule (attendus pour tout le monde) ne comptent pas
        send(put("/api/settings"), admin(), "{\"readOnlyMode\":true}").andExpect(status().isOk());
        for (int i = 0; i < 12; i++) {
            send(post("/api/todos"), membre("yann"), "{\"title\":\"x\"}").andExpect(status().isForbidden());
        }
        Thread.sleep(300);
        assertTrue(mails.sent.stream().noneMatch(m -> m.html().contains("yann")), mails.sent.toString());
    }

    /** Appels de l'interface pour un fichier « depuis l'appareil » : POST /api/sharepoint/folders?path= puis /upload?path=. */
    private ResultActions sharePointFolder(RequestPostProcessor who, String path, String name) throws Exception {
        return mvc.perform(post("/api/sharepoint/folders").queryParam("path", path).with(who).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("name", name))));
    }

    private ResultActions sharePointUpload(RequestPostProcessor who, String path) throws Exception {
        return mvc.perform(multipart("/api/sharepoint/upload")
                .file(new MockMultipartFile("file", "essai.txt", "text/plain", "essai".getBytes(StandardCharsets.UTF_8)))
                .queryParam("path", path).with(who).with(csrf()));
    }

    @Test
    void hiddenDocumentsStillAcceptTheFilesOfTheChatAndOfTheMinutes() throws Exception {
        // La demande atteint le service (bibliothèque absente des tests) ou est arrêtée par le filtre des rubriques masquées
        ResultMatcher reached = jsonPath("$.message").value(org.hamcrest.Matchers.containsString("non configurée"));
        ResultMatcher masked = jsonPath("$.message").value(org.hamcrest.Matchers.containsString("masquée"));
        String mask = "{\"navMask\":{\"device\":\"%s\",\"key\":\"%s\",\"hidden\":%s}}";
        sharePointFolder(membre("alice"), "Dossier", "Sous-dossier").andExpect(reached);

        send(put("/api/settings"), admin(), mask.formatted("desktop", "resources:docs", true)).andExpect(status().isOk());
        send(put("/api/settings"), admin(), mask.formatted("mobile", "resources:docs", true)).andExpect(status().isOk());

        // Messagerie affichée : son fichier joint (dossier « Messagerie » de la racine) n'est pas une écriture de Documents
        sharePointFolder(membre("alice"), "", "Messagerie").andExpect(reached);
        sharePointUpload(membre("alice"), "Messagerie").andExpect(reached);
        // Comptes rendus affichés : le fichier d'un compte rendu (dossier « Comptes rendus »), pour qui peut en ajouter un
        sharePointFolder(bureau(), "", "Comptes rendus").andExpect(reached);
        sharePointUpload(bureau(), "Comptes rendus").andExpect(reached);
        sharePointUpload(membre("alice"), "Comptes rendus").andExpect(status().isForbidden()).andExpect(masked);

        // L'onglet masqué reste refusé : tout autre dossier, tout autre dépôt
        sharePointFolder(membre("alice"), "", "Autre").andExpect(status().isForbidden()).andExpect(masked);
        sharePointFolder(membre("alice"), "Messagerie", "Messagerie").andExpect(status().isForbidden()).andExpect(masked);
        sharePointFolder(bureau(), "Dossier", "Sous-dossier").andExpect(status().isForbidden()).andExpect(masked);
        sharePointUpload(membre("alice"), "").andExpect(status().isForbidden()).andExpect(masked);
        sharePointUpload(membre("bob"), "Messagerie/Sous-dossier").andExpect(status().isForbidden()).andExpect(masked);
        sharePointUpload(bureau(), "Autre").andExpect(status().isForbidden()).andExpect(masked);
        mvc.perform(post("/api/sharepoint/folders").with(membre("bob")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Messagerie\",\"suite\":\"" + "x".repeat(5000) + "\"}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/sharepoint/folders").with(membre("bob")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("Messagerie")).andExpect(status().isForbidden());
        sharePointFolder(admin(), "Dossier", "Sous-dossier").andExpect(reached);

        // Ces écrans masqués à leur tour (ou messagerie désactivée) : plus rien n'appelle ces routes, tout est refusé
        send(put("/api/settings"), admin(), "{\"chatEnabled\":false}").andExpect(status().isOk());
        sharePointUpload(membre("chloe"), "Messagerie").andExpect(status().isForbidden()).andExpect(masked);
        send(put("/api/settings"), admin(), "{\"chatEnabled\":true}").andExpect(status().isOk());
        sharePointUpload(membre("chloe"), "Messagerie").andExpect(reached);
        for (String key : List.of("comms:chat", "resources:cr")) {
            send(put("/api/settings"), admin(), mask.formatted("desktop", key, true)).andExpect(status().isOk());
            send(put("/api/settings"), admin(), mask.formatted("mobile", key, true)).andExpect(status().isOk());
        }
        sharePointFolder(membre("chloe"), "", "Messagerie").andExpect(status().isForbidden()).andExpect(masked);
        sharePointUpload(membre("chloe"), "Messagerie").andExpect(status().isForbidden()).andExpect(masked);
        sharePointUpload(bureau(), "Comptes rendus").andExpect(status().isForbidden()).andExpect(masked);

        // Documents réaffiché sur un appareil : plus aucun refus
        send(put("/api/settings"), admin(), mask.formatted("mobile", "resources:docs", false)).andExpect(status().isOk());
        sharePointFolder(membre("chloe"), "Dossier", "Sous-dossier").andExpect(reached);
        sharePointUpload(membre("chloe"), "Autre").andExpect(reached);
    }
}
