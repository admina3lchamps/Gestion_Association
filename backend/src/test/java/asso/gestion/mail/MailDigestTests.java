package asso.gestion.mail;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import asso.gestion.mail.MailDigestService.Frequency;
import asso.gestion.mail.MailDigestService.RunResult;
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
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.*;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.mock.web.MockMultipartFile;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Mails récapitulatifs, mail du bureau à tous les membres et rapport hebdomadaire, avec un faux expéditeur. */
@SpringBootTest
@ActiveProfiles("test")
@Import(MailDigestTests.FakeMailConfig.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class MailDigestTests {

    /** Mardi 10 novembre 2026, 7 h (heure de Paris). */
    static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 10, 7, 0);
    static final LocalDate TODAY = NOW.toLocalDate();
    static final String MONIQUE = "monique.dupont@association.example";

    record SentMail(String to, String subject, String html) {}

    static class RecordingMailSender implements MailSender {
        final List<SentMail> sent = new CopyOnWriteArrayList<>();

        @Override
        public void send(String to, String subject, String html) {
            if (to.startsWith("echec")) {
                throw new IllegalStateException("Boîte inexistante");
            }
            sent.add(new SentMail(to, subject, html));
        }

        record Bulk(List<String> bcc, String subject, String html, String replyTo, List<Attachment> attachments) {}

        final List<Bulk> bulk = new CopyOnWriteArrayList<>();

        @Override
        public void sendToMany(List<String> bcc, String subject, String html, String replyTo, List<Attachment> attachments) {
            bulk.add(new Bulk(bcc, subject, html, replyTo, attachments));
        }
    }

    @TestConfiguration
    static class FakeMailConfig {
        @Bean
        @Primary
        RecordingMailSender recordingMailSender() {
            return new RecordingMailSender();
        }

        @Bean
        Clock mailTestClock() {
            return Clock.fixed(NOW.atZone(ZoneId.of("Europe/Paris")).toInstant(), ZoneId.of("Europe/Paris"));
        }
    }

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private RecordingMailSender mails;
    @Autowired private org.springframework.context.ApplicationContext context;
    @Autowired private org.springframework.beans.factory.ObjectProvider<org.springframework.security.oauth2.client.registration.ClientRegistrationRepository> registrations;
    @Autowired private org.springframework.beans.factory.ObjectProvider<asso.gestion.security.EntraClientCertificate> certificate;

    /**
     * Environnement de développement : tout envoi réel passe par {@link GraphMailSender} (seule classe de l'application
     * qui implémente {@link MailSender}), et celui-ci n'envoie rien en dev sans adresse de redirection.
     */
    @Test
    void graphMailSenderIsTheOnlyRealSenderAndIsSilentInDev() {
        List<MailSender> real = context.getBeansOfType(MailSender.class).values().stream()
                .filter(s -> !(s instanceof RecordingMailSender)).toList();
        assertEquals(1, real.size(), real.toString());
        assertInstanceOf(GraphMailSender.class, real.get(0));

        MailSender.Attachment file = new MailSender.Attachment("a.txt", "text/plain", new byte[] {1});
        GraphMailSender dev = new GraphMailSender(new asso.gestion.config.EntraGraphAppTokenProvider(registrations, certificate), "contact@association.example",
                new MailEnvironmentGuard(new asso.gestion.config.AppEnvironment("dev"), ""));
        assertDoesNotThrow(() -> dev.send("membre@messagerie.example", "Objet", "<p>Texte</p>"));
        assertDoesNotThrow(() -> dev.sendToMany(List.of("a@messagerie.example", "b@messagerie.example"), "Objet", "<p>Texte</p>", "bureau@messagerie.example", List.of(file)));

        // Témoin : en production, le même appel tente réellement l'envoi (ici, il échoue faute de service de jetons)
        GraphMailSender prod = new GraphMailSender(new asso.gestion.config.EntraGraphAppTokenProvider(registrations, certificate), "contact@association.example",
                new MailEnvironmentGuard(new asso.gestion.config.AppEnvironment("prod"), ""));
        assertThrows(RuntimeException.class, () -> prod.send("membre@messagerie.example", "Objet", "<p>Texte</p>"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void groupMailRedirectedInDevReachesOnlyTheDevAddress() {
        asso.gestion.config.AppEnvironment devEnv = new asso.gestion.config.AppEnvironment("dev");
        GraphMailSender dev = new GraphMailSender(new asso.gestion.config.EntraGraphAppTokenProvider(registrations, certificate), "contact@association.example",
                new MailEnvironmentGuard(devEnv, "dev@messagerie.example"));
        java.util.Map<String, Object> request = dev.manyRequest(List.of("a@messagerie.example", "b@messagerie.example"), "Objet",
                "<p>Texte</p>", null, List.of());
        java.util.Map<String, Object> message = (java.util.Map<String, Object>) request.get("message");
        assertEquals(false, request.get("saveToSentItems"));
        assertEquals("[{emailAddress={address=dev@messagerie.example}}]", message.get("toRecipients").toString());
        assertFalse(message.containsKey("bccRecipients"));
        assertFalse(request.toString().contains("contact@association.example"), request.toString());

        // Témoin : en production, la boîte de l'association est le destinataire visible, les membres en copie cachée
        GraphMailSender prod = new GraphMailSender(new asso.gestion.config.EntraGraphAppTokenProvider(registrations, certificate), "contact@association.example",
                new MailEnvironmentGuard(new asso.gestion.config.AppEnvironment("prod"), "dev@messagerie.example"));
        request = prod.manyRequest(List.of("a@messagerie.example", "b@messagerie.example"), "Objet", "<p>Texte</p>", null, List.of());
        message = (java.util.Map<String, Object>) request.get("message");
        assertEquals(true, request.get("saveToSentItems"));
        assertEquals("[{emailAddress={address=contact@association.example}}]", message.get("toRecipients").toString());
        assertEquals(2, ((List<?>) message.get("bccRecipients")).size());
    }

    @Autowired private MailDigestService digests;

    private static RequestPostProcessor person(String login, String fullName) {
        return oidcLogin()
                .idToken(t -> t.claim("preferred_username", login).claim("name", fullName))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"));
    }

    private static RequestPostProcessor admin() {
        return oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private ResultActions putPrefs(RequestPostProcessor who, String content) throws Exception {
        return mvc.perform(put("/api/me/notifications").with(who).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(content));
    }

    private void account(String username, String name, String email, String frequency, LocalDateTime lastDigest) {
        jdbc.update("INSERT INTO app_users (username, display_name, last_seen, external_email, external_email_source, "
                        + "mail_frequency, last_digest_at) VALUES (?, ?, NULL, ?, 'admin', ?, ?)", username, name, email, frequency,
                lastDigest == null ? null : Timestamp.valueOf(lastDigest));
    }

    /** Lien fixé par un administrateur entre le compte et la personne du membre (rien n'est deviné au nom du compte). */
    private void linkToMember(String username, String member) {
        jdbc.update("INSERT INTO user_member_links (username, member_name, person_id, admin_confirmed) "
                + "SELECT ?, m.name, COALESCE(m.person_id, m.id), TRUE FROM members m WHERE m.season_id = 1 AND m.name = ?", username, member);
    }

    private long task(String description, LocalDate date, String responsible) {
        // Présence non suivie et responsable d'activité renseigné : l'activité de test ne pollue pas les tableaux récapitulatifs
        jdbc.update("INSERT INTO association_events (season_id, name, datej, global_responsible, display_order, track_attendance) "
                        + "VALUES (1, ?, ?, 'Monique', 99, FALSE)",
                "Activité " + description, Date.valueOf(date));
        Long eventId = jdbc.queryForObject("SELECT MAX(id) FROM association_events", Long.class);
        jdbc.update("INSERT INTO planning_tasks (event_id, description, offset_value, offset_unit, status, responsible) "
                + "VALUES (?, ?, 0, 'jours', 'À faire', ?)", eventId, description, responsible);
        return jdbc.queryForObject("SELECT MAX(id) FROM planning_tasks", Long.class);
    }

    private void comment(long taskId, String body, String author, LocalDateTime at) {
        jdbc.update("INSERT INTO comments (task_id, body, created_by, created_by_username, created_at) VALUES (?, ?, ?, ?, ?)",
                taskId, body, author, author, Timestamp.valueOf(at));
    }

    private void enableMail() throws Exception {
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"mailEnabled\":true}")).andExpect(status().isOk());
    }

    @Test
    void preferencesAreReadAndValidated() throws Exception {
        RequestPostProcessor monique = person(MONIQUE, "Monique Dupont");
        JsonNode prefs = body(mvc.perform(get("/api/me/notifications").with(monique)).andExpect(status().isOk()));
        assertEquals("NEVER", prefs.get("frequency").asText());
        assertTrue(prefs.get("externalEmail").isNull());
        assertTrue(prefs.get("externalEmailSource").isNull());
        assertFalse(prefs.get("mailEnabled").asBoolean());
        assertTrue(prefs.get("lastDigestAt").isNull());

        // L'utilisateur choisit la fréquence, mais ne peut pas modifier son adresse e-mail personnelle
        prefs = body(putPrefs(monique, "{\"frequency\":\"weekly\",\"externalEmail\":\" Monique@Courriel.example \"}")
                .andExpect(status().isOk()));
        assertEquals("WEEKLY", prefs.get("frequency").asText());
        assertTrue(prefs.get("externalEmail").isNull(), "l'adresse e-mail n'est pas modifiable par l'utilisateur");
        assertTrue(prefs.get("externalEmailSource").isNull());

        putPrefs(monique, "{\"frequency\":\"HOURLY\"}").andExpect(status().isBadRequest());

        // Seul un administrateur (ou Microsoft 365 à la connexion) renseigne l'adresse personnelle
        mvc.perform(put("/api/member-links/" + MONIQUE + "/email").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"externalEmail\":\"monique@courriel.example\"}"))
                .andExpect(status().isOk());

        // Une mise à jour des préférences par l'utilisateur laisse l'adresse intacte (même si externalEmail est envoyé)
        prefs = body(putPrefs(monique, "{\"frequency\":\"DAILY\",\"externalEmail\":\"\"}").andExpect(status().isOk()));
        assertEquals("DAILY", prefs.get("frequency").asText());
        assertEquals("monique@courriel.example", prefs.get("externalEmail").asText());
        assertEquals("admin", prefs.get("externalEmailSource").asText());

        // Mail de test : adresse obligatoire
        String sansMail = "sans.adresse@association.example";
        RequestPostProcessor noMailUser = person(sansMail, "Sans Adresse");
        mvc.perform(get("/api/me/notifications").with(noMailUser)).andExpect(status().isOk());
        mvc.perform(post("/api/me/notifications/test").with(noMailUser).with(csrf())).andExpect(status().isBadRequest());

        JsonNode sent = body(mvc.perform(post("/api/me/notifications/test").with(monique).with(csrf())).andExpect(status().isOk()));
        assertEquals("monique@courriel.example", sent.get("sentTo").asText());
        assertEquals(1, mails.sent.size());
        assertEquals("Asso – Récapitulatif du 10/11/2026", mails.sent.get(0).subject());

        // Simple membre : cinq mails de test par heure au plus (ils partent de la boîte de l'association)
        for (int i = 0; i < 4; i++) {
            mvc.perform(post("/api/me/notifications/test").with(monique).with(csrf())).andExpect(status().isOk());
        }
        mvc.perform(post("/api/me/notifications/test").with(monique).with(csrf())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("5 mails de test")));
        assertEquals(5, mails.sent.stream().filter(m -> m.subject().startsWith("Asso – Récapitulatif")).count());

        // Personne hors de l'association ; lancement de l'envoi réservé aux administrateurs
        mvc.perform(get("/api/me/notifications").with(oidcLogin().idToken(t -> t.claim("preferred_username", "x@asso.example"))))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/mail/run").with(monique).with(csrf())).andExpect(status().isForbidden());
    }

    @Test
    void adminSetsTheAddressAndEntraNoLongerReplacesIt() throws Exception {
        String login = "marie.masson@association.example";
        RequestPostProcessor marie = oidcLogin()
                .idToken(t -> t.claim("preferred_username", login).claim("name", "Marie Masson"))
                .userInfoToken(u -> u.claim("org_external_email", "marie@perso.example"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"));
        // Adresse lue dans Microsoft 365 à l'ouverture de l'application
        mvc.perform(get("/api/me").with(marie)).andExpect(status().isOk());
        JsonNode prefs = body(mvc.perform(get("/api/me/notifications").with(marie)).andExpect(status().isOk()));
        assertEquals("marie@perso.example", prefs.get("externalEmail").asText());
        assertEquals("entra", prefs.get("externalEmailSource").asText());

        mvc.perform(put("/api/member-links/" + login + "/email").with(marie).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"externalEmail\":\"x@y.example\"}")).andExpect(status().isForbidden());
        mvc.perform(put("/api/member-links/" + login + "/email").with(admin()).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"externalEmail\":\"bad\"}")).andExpect(status().isBadRequest());
        JsonNode links = body(mvc.perform(put("/api/member-links/" + login + "/email").with(admin()).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"externalEmail\":\"Marie.Masson@Asso.example\"}"))
                .andExpect(status().isOk()));
        JsonNode account = null;
        for (JsonNode a : links.get("accounts")) {
            if (login.equals(a.get("username").asText())) {
                account = a;
            }
        }
        assertNotNull(account);
        assertEquals("marie.masson@asso.example", account.get("externalEmail").asText());
        assertEquals("admin", account.get("externalEmailSource").asText());
        assertEquals("NEVER", account.get("mailFrequency").asText());

        // Nouvelle ouverture : l'adresse saisie par l'administrateur est conservée
        mvc.perform(get("/api/me").with(marie)).andExpect(status().isOk());
        prefs = body(mvc.perform(get("/api/me/notifications").with(marie)).andExpect(status().isOk()));
        assertEquals("marie.masson@asso.example", prefs.get("externalEmail").asText());
        assertEquals("admin", prefs.get("externalEmailSource").asText());

        // Effacée par l'administrateur : de nouveau reprise de Microsoft 365
        mvc.perform(put("/api/member-links/" + login + "/email").with(admin()).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"externalEmail\":\"\"}")).andExpect(status().isOk());
        mvc.perform(get("/api/me").with(marie)).andExpect(status().isOk());
        prefs = body(mvc.perform(get("/api/me/notifications").with(marie)).andExpect(status().isOk()));
        assertEquals("marie@perso.example", prefs.get("externalEmail").asText());
        assertEquals("entra", prefs.get("externalEmailSource").asText());
    }

    @Test
    void digestListsUpcomingTasksAndNewComments() throws Exception {
        account(MONIQUE, "Monique Dupont", "monique@courriel.example", "DAILY", NOW.minusDays(1));
        linkToMember(MONIQUE, "Monique");
        long soon = task("Réserver la salle", TODAY.plusDays(3), "Monique");
        task("Commander les sapins", TODAY.plusDays(10), "Monique");
        task("Tâche de Patrice", TODAY.plusDays(2), "Patrice");
        // Tâche annulée, même en retard : plus à faire, absente du récapitulatif
        jdbc.update("UPDATE planning_tasks SET status = 'Annulé' WHERE id = ?", task("Relancer le traiteur", TODAY.minusDays(2), "Monique"));
        comment(soon, "Salle confirmée par la mairie", "patrice@association.example", NOW.minusHours(2));
        comment(soon, "Mon propre commentaire", MONIQUE, NOW.minusHours(1));
        comment(soon, "Ancien commentaire", "patrice@association.example", NOW.minusDays(3));
        jdbc.update("INSERT INTO todo_items (title, due_date, responsible, done) VALUES ('Acheter un pétrin', ?, 'monique', FALSE)",
                Date.valueOf(TODAY.plusDays(20)));
        jdbc.update("INSERT INTO todo_items (title, responsible, done) VALUES ('Repeindre la banderole', 'Patrice', FALSE)");
        jdbc.update("INSERT INTO todo_items (title, responsible, done) VALUES ('Déjà fait', 'Monique', TRUE)");
        jdbc.update("INSERT INTO user_messages (title, body, start_date, end_date, pinned) VALUES ('Assemblée générale', 'Venez nombreux', ?, ?, FALSE)",
                Date.valueOf(TODAY.minusDays(1)), Date.valueOf(TODAY.plusDays(1)));
        jdbc.update("INSERT INTO cr_links (title, url, meeting_date) VALUES ('CR réunion d''octobre', 'https://exemple.example/cr-octobre', ?)",
                Date.valueOf(TODAY.minusDays(20)));
        jdbc.update("INSERT INTO association_events (season_id, name, datej, global_responsible, display_order, track_attendance) "
                + "VALUES (1, 'Kermesse', ?, 'À définir', 98, FALSE)", Date.valueOf(TODAY.plusDays(45)));
        enableMail();

        JsonNode result = body(mvc.perform(post("/api/admin/mail/run").with(admin()).with(csrf())).andExpect(status().isOk()));
        assertEquals(1, result.get("sent").asInt());
        assertEquals(0, result.get("errors").asInt());

        assertEquals(1, mails.sent.size());
        SentMail mail = mails.sent.get(0);
        assertEquals("monique@courriel.example", mail.to());
        assertEquals("Asso – Récapitulatif du 10/11/2026", mail.subject());
        String html = mail.html();
        // En-tête commun : nom en texte, logo joint au mail (affiché même si les images distantes sont bloquées)
        var logos = GraphMailSender.graphAttachments(html, List.of(), () -> null);
        assertEquals(List.of("org-logo"), logos.stream().map(a -> a.get("contentId")).toList());
        assertTrue(html.contains(">Mon association</span>") && html.contains("alt=\"Logo Asso\""), "nom et sigle par défaut dans l'en-tête");
        assertTrue(logos.stream().allMatch(a -> Boolean.TRUE.equals(a.get("isInline"))));
        assertTrue(GraphMailSender.graphAttachments("<p>sans en-tête</p>", List.of(), () -> null).isEmpty());
        assertTrue(html.contains("Réserver la salle"));
        assertTrue(html.contains("13/11/2026"));
        assertTrue(html.contains("Commander les sapins"), "au-delà de l'horizon, mais parmi les 5 prochaines tâches");
        assertFalse(html.contains("Tâche de Patrice"));
        assertFalse(html.contains("Relancer le traiteur"), "tâche annulée");
        assertTrue(html.contains("Salle confirmée par la mairie"));
        assertTrue(html.contains("Mon propre commentaire"));
        assertTrue(html.contains("Paramètres › Notifications"));
        assertFalse(html.contains("Ancien commentaire"), "commentaire antérieur au dernier récapitulatif");
        assertTrue(html.contains("Acheter un pétrin"));
        assertTrue(html.contains("Repeindre la banderole"), "toutes les actions non terminées de « À faire » sont listées");
        assertFalse(html.contains("Déjà fait"));
        assertTrue(html.contains("Assemblée générale"));
        assertTrue(html.contains("Événements sans responsable global"));
        assertTrue(html.contains("Kermesse"), "événement à venir sans responsable global");
        assertTrue(html.contains("https://exemple.example/cr-octobre"));

        // Ordre exact des rubriques demandé : Message du bureau -> Vos prochaines tâches -> À faire -> Commentaires -> Présences -> Événements sans responsable -> Dernier CR
        int pMsg = html.indexOf("Message du bureau");
        int pTasks = html.indexOf("Vos prochaines tâches");
        int pTodos = html.indexOf("Liste des actions dans « À faire »");
        int pComments = html.indexOf("Nouveaux commentaires");
        int pPres = html.indexOf("Présences");
        int pEvents = html.indexOf("Événements sans responsable global");
        int pCr = html.indexOf("Dernier compte rendu");
        assertTrue(pMsg > 0 && pMsg < pTasks && pTasks < pTodos && pTodos < pComments
                && pComments < pPres && pPres < pEvents && pEvents < pCr,
                "ordre des rubriques du récapitulatif");

        assertEquals(Timestamp.valueOf(NOW), jdbc.queryForObject("SELECT last_digest_at FROM app_users WHERE username = ?",
                Timestamp.class, MONIQUE));
        // Même jour : rien n'est renvoyé
        assertEquals(0, digests.runDue().sent());
        assertEquals(1, mails.sent.size());
    }

    @Test
    void firstDigestRemindsActiveMessagesAndFarTasks() throws Exception {
        account(MONIQUE, "Monique Dupont", "monique@courriel.example", "DAILY", null);
        linkToMember(MONIQUE, "Monique");
        task("Préparer le loto", TODAY.plusDays(60), "Monique");
        jdbc.update("INSERT INTO user_messages (title, body, start_date, end_date, pinned) VALUES ('Assemblée générale', 'Venez', ?, ?, FALSE)",
                Date.valueOf(TODAY.minusDays(1)), Date.valueOf(TODAY.plusDays(1)));
        enableMail();

        assertEquals(1, digests.runDue().sent());
        String html = mails.sent.get(0).html();
        assertTrue(html.contains("Préparer le loto"));
        assertTrue(html.contains("Assemblée générale"));
        assertFalse(html.contains("Rien de nouveau"));
        assertTrue(html.contains("Présences"), "activités suivies à venir, même lointaines : rubrique présente");
        assertFalse(html.contains("ouvrir="), "pas de liens sans asso.mail.app-url");
    }

    /** Activité suivie (présence) de la saison 1, à la date donnée ; renvoie son identifiant. */
    long trackedActivity(String name, LocalDate date, boolean tracked) {
        jdbc.update("INSERT INTO association_events (season_id, name, datej, global_responsible, display_order, track_attendance) "
                        + "VALUES (1, ?, ?, 'Monique', 99, ?)",
                name, Date.valueOf(date), tracked);
        return jdbc.queryForObject("SELECT MAX(id) FROM association_events", Long.class);
    }

    /** Réponse d'un membre (nom existant, ou nouveau bénévole) à une activité. */
    void answer(String member, long eventId, String status) {
        List<Long> ids = jdbc.queryForList("SELECT id FROM members WHERE season_id = 1 AND name = ?", Long.class, member);
        long memberId;
        if (ids.isEmpty()) {
            jdbc.update("INSERT INTO members (season_id, name, category, display_order) VALUES (1, ?, 'BENEVOLE', 99)", member);
            memberId = jdbc.queryForObject("SELECT MAX(id) FROM members", Long.class);
        } else {
            memberId = ids.get(0);
        }
        jdbc.update("INSERT INTO member_attendances (member_id, event_id, status) VALUES (?, ?, ?)", memberId, eventId, status);
    }

    /** Ligne du tableau contenant {@code text}, sans balises : « |cellule|cellule|… ». */
    static String row(String html, String text) {
        int at = html.indexOf(text);
        assertTrue(at >= 0, "ligne absente : " + text);
        String tr = html.substring(html.lastIndexOf("<tr>", at), html.indexOf("</tr>", at));
        return tr.replaceAll("<[^>]+>", "|").replaceAll("\\s*\\|[\\s|]*", "|");
    }

    @Test
    void digestSummarizesAttendanceOfNearbyActivities() throws Exception {
        account(MONIQUE, "Monique Dupont", "monique@courriel.example", "DAILY", NOW.minusDays(1));
        linkToMember(MONIQUE, "Monique");
        jdbc.update("INSERT INTO user_messages (title, body, start_date, end_date, pinned) VALUES ('Assemblée générale', 'Venez', ?, ?, FALSE)",
                Date.valueOf(TODAY.minusDays(1)), Date.valueOf(TODAY.plusDays(1)));
        int members = jdbc.queryForObject("SELECT COUNT(*) FROM members WHERE season_id = 1 AND category = 'MEMBRE'", Integer.class);
        long loto = trackedActivity("Loto d'hiver", TODAY.plusDays(3), true);
        answer("Patrice", loto, "Présent");
        answer("Odile", loto, "Présent");
        answer("Maëlle", loto, "Absent");
        answer("Karine", loto, "Peut-être");
        answer("Monique", loto, "Présent");
        answer("Bénévole Bruno", loto, "Présent");
        long marche = trackedActivity("Marché aux fleurs", TODAY.minusDays(3), true);
        answer("Patrice", marche, "Absent");
        trackedActivity("Activité trop ancienne", TODAY.minusDays(8), true);
        trackedActivity("Activité lointaine", TODAY.plusDays(120), true);
        trackedActivity("Gym sans présence", TODAY.plusDays(2), false);
        enableMail();

        assertEquals(1, digests.runDue().sent());
        String html = mails.sent.get(0).html();
        assertTrue(html.contains("Présences"));
        assertTrue(html.contains("Non renseigné"));
        // Activité, Présents, Absents, Peut-être, Non renseigné (membres seulement : pas le bénévole), Vous
        assertEquals("|Loto d&#39;hiver|13/11/2026|3|1|1|" + (members - 5) + "|Présent|", row(html, "Loto d&#39;hiver"));
        assertEquals("|Marché aux fleurs|07/11/2026 (passée)|0|1|0|" + (members - 1) + "|—|", row(html, "Marché aux fleurs"));
        assertTrue(html.indexOf("Marché aux fleurs") < html.indexOf("Loto d&#39;hiver"), "activités par date");
        assertFalse(html.contains("Activité trop ancienne"));
        assertTrue(html.contains("Activité lointaine"), "toutes les activités à venir, même au-delà de l'horizon");
        assertFalse(html.contains("Gym sans présence"));
    }

    @Test
    void bureauSendsAnEmailToAllMembersWithAttachments() throws Exception {
        account(MONIQUE, "Monique Dupont", "monique@courriel.example", "NEVER", null);
        account("marie@association.example", "Marie", "MARIE@courriel.example", "NEVER", null);
        account("sans.mail@association.example", "Sans Mail", null, "NEVER", null);
        account("invite@association.example", "Invité", "invite@courriel.example", "NEVER", null);
        jdbc.update("INSERT INTO user_member_links (username, member_name) VALUES ('invite@association.example', NULL)");
        account("retire@association.example", "Retiré", "retire@courriel.example", "NEVER", null);
        jdbc.update("UPDATE app_users SET hidden = TRUE WHERE username = 'retire@association.example'");

        JsonNode recipients = body(mvc.perform(get("/api/messages/email/recipients").with(admin())).andExpect(status().isOk()));
        assertEquals(2, recipients.get("count").asInt());
        assertEquals("[\"Sans Mail\"]", recipients.get("withoutEmail").toString());

        // Réservé au bureau
        mvc.perform(multipart("/api/messages/email").param("subject", "x").param("body", "y")
                .with(person(MONIQUE, "Monique Dupont")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(multipart("/api/messages/email").param("subject", " ").param("body", "y")
                .with(admin()).with(csrf())).andExpect(status().isBadRequest());
        // Pièces jointes : 3 Mo au total
        mvc.perform(multipart("/api/messages/email")
                        .file(new MockMultipartFile("files", "gros.pdf", "application/pdf", new byte[3 * 1024 * 1024 + 1]))
                        .param("subject", "AG").param("body", "Bonjour").with(admin()).with(csrf()))
                .andExpect(status().isBadRequest());

        JsonNode result = body(mvc.perform(multipart("/api/messages/email")
                        .file(new MockMultipartFile("files", "convocation.pdf", "application/pdf", "PDF".getBytes()))
                        .param("subject", "Assemblée générale").param("body", "Bonjour à tous,\n<b>venez</b> nombreux")
                        .with(admin()).with(csrf()))
                .andExpect(status().isOk()));
        assertEquals(2, result.get("sent").asInt());
        assertEquals(1, mails.bulk.size());
        RecordingMailSender.Bulk mail = mails.bulk.get(0);
        assertEquals(List.of("marie@courriel.example", "monique@courriel.example"), mail.bcc().stream().sorted().toList());
        assertEquals("Assemblée générale", mail.subject());
        assertTrue(mail.html().contains("Bonjour à tous,<br>&lt;b&gt;venez&lt;/b&gt; nombreux"), "texte échappé");
        // Expéditeur sans adresse personnelle : pas d'adresse de réponse, les réponses vont à la boîte contact@association.example
        assertNull(mail.replyTo());
        assertEquals("convocation.pdf", mail.attachments().get(0).name());
        assertTrue(mail.html().contains("Répondre à ce mail écrit à la boîte de l'association"), mail.html());
        assertFalse(mail.html().contains("écrit à Admin Asso"), mail.html());

        // Expéditeur avec une adresse personnelle : les réponses lui parviennent, et le pied de page le dit
        account("admin@association.example", "Admin Asso", "admin.perso@courriel.example", "NEVER", null);
        mvc.perform(multipart("/api/messages/email").param("subject", "Rappel").param("body", "À bientôt")
                .with(admin()).with(csrf())).andExpect(status().isOk());
        mail = mails.bulk.get(1);
        assertEquals("admin.perso@courriel.example", mail.replyTo());
        assertTrue(mail.html().contains("Répondre à ce mail écrit à Admin Asso."), mail.html());
        assertFalse(mail.html().contains("boîte de l'association"), mail.html());
    }

    @Autowired private AdminReportService reports;

    @Test
    void weeklyAdminReportListsInactiveAccountsAndAccessesPerWeek() throws Exception {
        account("admin@association.example", "Admin Asso", "admin.perso@courriel.example", "NEVER", null);
        account(MONIQUE, "Monique Dupont", "monique@courriel.example", "NEVER", null);
        account("ancien@association.example", "Ancien Membre", "ancien.perso@courriel.example", "WEEKLY", null);
        jdbc.update("UPDATE app_users SET last_seen = ? WHERE username = ?", Timestamp.valueOf(NOW.minusDays(2)), MONIQUE);
        jdbc.update("UPDATE app_users SET last_seen = ? WHERE username = 'admin@association.example'", Timestamp.valueOf(NOW));
        jdbc.update("UPDATE app_users SET last_seen = ? WHERE username = 'ancien@association.example'",
                Timestamp.valueOf(NOW.minusMonths(2)));
        // Semaine du lundi 2 novembre : Monique 3 fois (ordinateur + smartphone), l'administrateur 1 fois (ordinateur seul)
        jdbc.update("INSERT INTO app_access (username, accessed_at, device_type) VALUES (?, ?, 'desktop')",
                MONIQUE, Timestamp.valueOf(NOW.minusDays(8)));
        jdbc.update("INSERT INTO app_access (username, accessed_at, device_type) VALUES (?, ?, 'mobile')",
                MONIQUE, Timestamp.valueOf(NOW.minusDays(7)));
        jdbc.update("INSERT INTO app_access (username, accessed_at, device_type) VALUES (?, ?, 'mobile')",
                MONIQUE, Timestamp.valueOf(NOW.minusDays(6)));
        jdbc.update("INSERT INTO app_access (username, accessed_at) VALUES (?, ?)",
                MONIQUE, Timestamp.valueOf(NOW.minusDays(15)));
        jdbc.update("INSERT INTO app_access (username, accessed_at, device_type) VALUES ('admin@association.example', ?, 'desktop')",
                Timestamp.valueOf(NOW.minusDays(5)));

        // Vérifie aussi l'enregistrement du type d'appareil lors de GET /api/me
        mvc.perform(get("/api/me").param("device", "mobile").with(person(MONIQUE, "Monique Dupont"))).andExpect(status().isOk());
        assertEquals("mobile", jdbc.queryForObject(
                "SELECT device_type FROM app_access WHERE username = ? ORDER BY id DESC LIMIT 1", String.class, MONIQUE));

        // Désactivé : l'envoi programmé ne fait rien ; l'envoi immédiat (administrateurs) fonctionne
        assertTrue(reports.runWeekly().isEmpty());
        mvc.perform(post("/api/admin/report/run").with(person(MONIQUE, "Monique Dupont")).with(csrf())).andExpect(status().isForbidden());
        JsonNode result = body(mvc.perform(post("/api/admin/report/run").with(admin()).with(csrf())).andExpect(status().isOk()));
        assertEquals("[\"admin.perso@courriel.example\"]", result.get("sentTo").toString(), "adresse personnelle de l'administrateur");
        String html = mails.sent.get(0).html();
        assertTrue(html.contains("Ancien Membre") && html.contains(NOW.minusMonths(2).toLocalDate().format(
                java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))));
        assertTrue(html.contains("mois (1)"), "seul l'ancien membre est inactif");
        assertTrue(html.contains("reçoit encore des e-mails</strong> (ancien.perso@courriel.example)"), "compte inactif encore destinataire");
        assertTrue(html.contains("Appareils"), "colonne Appareils présente");
        assertEquals("|Admin Asso|Ordinateur|0|0|0|1|1|", row(html, "Admin Asso"));
        assertEquals("|Monique Dupont|Ordinateur, Smartphone|0|0|1|3|4|", row(html, "Monique Dupont"));
        assertTrue(html.contains("Sem. du 02/11"));
        assertTrue(html.contains("<td style=\"padding:6px 8px;border-bottom:1px solid #e2e8f0;vertical-align:top\">du 02/11 au 08/11</td>"
                + "<td style=\"padding:6px 8px;border-bottom:1px solid #e2e8f0;vertical-align:top\">2</td>"
                + "<td style=\"padding:6px 8px;border-bottom:1px solid #e2e8f0;vertical-align:top\">4</td>"), "2 personnes, 4 ouvertures");

        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"adminReportEnabled\":true}")).andExpect(status().isOk());
        assertEquals(List.of("admin.perso@courriel.example"), reports.runWeekly());
    }

    @Test
    void jobRespectsTheGlobalFlagAndEachFrequency() throws Exception {
        task("Réserver la salle", TODAY.plusDays(3), "Monique");
        account("monique.daily@association.example", "Monique Dupont", "daily@courriel.example", "DAILY", null);
        linkToMember("monique.daily@association.example", "Monique");
        account("monique.weekly@association.example", "Monique Dupont", "weekly@courriel.example", "WEEKLY", NOW.minusDays(3));
        linkToMember("monique.weekly@association.example", "Monique");
        account("monique.late@association.example", "Monique Dupont", "late@courriel.example", "WEEKLY", NOW.minusDays(8));
        linkToMember("monique.late@association.example", "Monique");
        account("monique.monthly@association.example", "Monique Dupont", "monthly@courriel.example", "MONTHLY", null);
        linkToMember("monique.monthly@association.example", "Monique");
        account("monique.never@association.example", "Monique Dupont", "never@courriel.example", "NEVER", null);
        linkToMember("monique.never@association.example", "Monique");
        account("monique.fail@association.example", "Monique Dupont", "echec@courriel.example", "DAILY", null);
        linkToMember("monique.fail@association.example", "Monique");
        account("president@association.example", "Président Asso", "president@courriel.example", "DAILY", null);

        // Envoi désactivé dans les paramètres : rien n'est envoyé
        assertEquals(new RunResult(0, 0, 0), digests.runDue());
        mvc.perform(post("/api/admin/mail/run").with(admin()).with(csrf())).andExpect(status().isBadRequest());
        assertTrue(mails.sent.isEmpty());

        enableMail();
        RunResult result = digests.runDue();
        assertEquals(List.of("daily@courriel.example", "late@courriel.example"), mails.sent.stream().map(SentMail::to).sorted().toList());
        assertEquals(new RunResult(2, 3, 1), result, "hebdomadaire et mensuel : pas le jour ; président : rien de nouveau");
        assertNull(jdbc.queryForObject("SELECT last_digest_at FROM app_users WHERE username = 'monique.fail@association.example'",
                Timestamp.class), "échec : sera retenté");
        assertNotNull(jdbc.queryForObject("SELECT last_digest_at FROM app_users WHERE username = 'monique.late@association.example'",
                Timestamp.class));

        // E-mail demandé par une personne réglée sur « Jamais » : ses tâches des 14 jours à venir, et un pied de page qui
        // ne prétend pas qu'elle reçoit le récapitulatif chaque semaine
        digests.sendTest("monique.never@association.example");
        String html = mails.sent.get(mails.sent.size() - 1).html();
        assertEquals("never@courriel.example", mails.sent.get(mails.sent.size() - 1).to());
        assertTrue(html.contains("Réserver la salle"), html);
        assertTrue(html.contains("Vous ne recevez pas ce récapitulatif automatiquement"), html);
        assertFalse(html.contains("Vous recevez ce récapitulatif"), html);
        digests.sendTest("monique.weekly@association.example");
        assertTrue(mails.sent.get(mails.sent.size() - 1).html().contains("Vous recevez ce récapitulatif chaque semaine à l'adresse weekly@courriel.example"));
    }

    @Test
    void sendingDaysDependOnTheFrequency() {
        LocalDate monday = LocalDate.of(2026, 11, 9);
        LocalDate first = LocalDate.of(2026, 12, 1);
        assertTrue(MailDigestService.isDue(Frequency.DAILY, null, TODAY));
        assertFalse(MailDigestService.isDue(Frequency.DAILY, TODAY.atTime(6, 0), TODAY), "déjà envoyé aujourd'hui");
        assertFalse(MailDigestService.isDue(Frequency.NEVER, null, monday));
        assertTrue(MailDigestService.isDue(Frequency.WEEKLY, null, monday));
        assertFalse(MailDigestService.isDue(Frequency.WEEKLY, null, TODAY));
        assertTrue(MailDigestService.isDue(Frequency.WEEKLY, monday.minusDays(1).atStartOfDay(), monday.plusDays(6)),
                "rattrapage : dernier envoi il y a plus d'une semaine");
        assertTrue(MailDigestService.isDue(Frequency.MONTHLY, null, first));
        assertFalse(MailDigestService.isDue(Frequency.MONTHLY, LocalDate.of(2026, 11, 1).atTime(7, 0), TODAY));
        assertTrue(MailDigestService.isDue(Frequency.MONTHLY, LocalDate.of(2026, 10, 1).atTime(7, 0), LocalDate.of(2026, 11, 2)));
    }
}
