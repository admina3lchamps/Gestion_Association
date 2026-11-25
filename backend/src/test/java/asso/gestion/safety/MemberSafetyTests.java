package asso.gestion.safety;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import asso.gestion.CleanDatabaseTestConfig;
import asso.gestion.mail.MailSender;
import asso.gestion.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
@Import({CleanDatabaseTestConfig.class, MemberSafetyTests.MailConfig.class})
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

        // Le bureau n'est pas surveillé
        for (int i = 12; i < 24; i++) {
            send(delete("/api/tasks/" + tasks.get(i)), bureau(), null).andExpect(status().is2xxSuccessful());
        }
        Thread.sleep(300);
        assertEquals(1, alerts("Suppressions", 1).size());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM member_activity WHERE username = 'bureau'", Integer.class));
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
}
