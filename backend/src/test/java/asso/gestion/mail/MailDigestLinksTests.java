package asso.gestion.mail;

import asso.gestion.CleanDatabaseTestConfig;
import asso.gestion.settings.SettingsService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.savedrequest.SavedRequest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.sql.Date;
import java.sql.Timestamp;

import static asso.gestion.mail.MailDigestTests.NOW;
import static asso.gestion.mail.MailDigestTests.TODAY;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Liens du mail récapitulatif vers les écrans de l'application (asso.mail.app-url renseigné) et conservation du
 * paramètre « ouvrir » pendant la connexion Microsoft.
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "asso.mail.app-url=https://planning.association.example/")
@Import({CleanDatabaseTestConfig.class, MailDigestTests.FakeMailConfig.class})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class MailDigestLinksTests {

    private static final String APP = "https://planning.association.example/";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MailDigestTests.RecordingMailSender mails;
    @Autowired private MailDigestService digests;
    @Autowired private SettingsService settings;

    @Test
    void sectionTitlesAndTasksLinkToTheirScreen() {
        settings.updateFlags(null, true, null);
        jdbc.update("INSERT INTO app_users (username, display_name, external_email, external_email_source, mail_frequency, "
                + "last_digest_at) VALUES ('monique.dupont@association.example', 'Monique Dupont', 'monique@courriel.example', "
                + "'user', 'DAILY', ?)", Timestamp.valueOf(NOW.minusDays(1)));
        jdbc.update("INSERT INTO association_events (season_id, name, datej, display_order, track_attendance) VALUES (1, 'Tombola', ?, 99, TRUE)",
                Date.valueOf(TODAY.plusDays(3)));
        long eventId = jdbc.queryForObject("SELECT MAX(id) FROM association_events", Long.class);
        jdbc.update("INSERT INTO planning_tasks (event_id, description, offset_value, offset_unit, status, responsible) "
                + "VALUES (?, 'Réserver la salle', 0, 'jours', 'À faire', 'Monique')", eventId);
        long taskId = jdbc.queryForObject("SELECT MAX(id) FROM planning_tasks", Long.class);
        jdbc.update("INSERT INTO comments (task_id, body, created_by, created_by_username, created_at) VALUES (?, 'Salle confirmée', 'b', 'b', ?)",
                taskId, Timestamp.valueOf(NOW.minusHours(1)));
        jdbc.update("INSERT INTO todo_items (title, responsible, done) VALUES ('Acheter un pétrin', 'Monique', FALSE)");
        jdbc.update("INSERT INTO user_messages (title, body, start_date, end_date, pinned) VALUES ('AG', 'Venez', ?, ?, FALSE)",
                Date.valueOf(TODAY.minusDays(1)), Date.valueOf(TODAY.plusDays(1)));
        jdbc.update("INSERT INTO cr_links (title, url, meeting_date) VALUES ('CR', 'https://exemple.example/cr', ?)", Date.valueOf(TODAY));

        assertEquals(1, digests.runDue().sent());
        String html = mails.sent.get(0).html();
        for (String screen : new String[]{"a-venir", "a-faire", "presences", "evenements", "messages", "cr", "planning"}) {
            assertTrue(html.contains("href=\"" + APP + "?ouvrir=" + screen + "\""), "lien vers " + screen);
        }
        // Tâche et commentaire de la tâche : fiche de la tâche (« & » échappé dans l'attribut HTML)
        assertTrue(html.contains("href=\"" + APP + "?ouvrir=emails\" style=\"color:#1d4ed8\">Modifiez ici</a>"),
                "lien direct vers Paramètres › Notifications");
        String taskLink = "href=\"" + APP + "?ouvrir=tache&amp;id=" + taskId + "\"";
        assertEquals(2, html.split(java.util.regex.Pattern.quote(taskLink), -1).length - 1);
        assertTrue(html.contains("href=\"" + APP + "\""), "bouton « Ouvrir Asso App »");
        assertTrue(html.contains(">Ouvrir Asso App</a>"), "libellé du bouton mis à jour");
        assertFalse(html.contains("Ouvrir Asso Planning"));
    }

    /**
     * Lien ouvert sans être connecté : Spring Security mémorise la page demandée (avec ses paramètres) avant la
     * redirection vers Microsoft, puis y revient après la connexion (comportement par défaut de oauth2Login).
     */
    @Test
    void openParameterSurvivesTheMicrosoftLogin() throws Exception {
        MvcResult result = mvc.perform(get("/?ouvrir=tache&id=12").accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("**/oauth2/authorization/azure"))
                .andReturn();
        SavedRequest saved = (SavedRequest) result.getRequest().getSession().getAttribute("SPRING_SECURITY_SAVED_REQUEST");
        assertNotNull(saved);
        assertTrue(saved.getRedirectUrl().contains("/?ouvrir=tache&id=12"), saved.getRedirectUrl());

        // Retour de Microsoft : le gestionnaire par défaut renvoie vers la page mémorisée (Spring y ajoute « &continue »)
        MockHttpServletRequest callback = new MockHttpServletRequest("GET", "/login/oauth2/code/azure");
        callback.setSession(result.getRequest().getSession());
        MockHttpServletResponse response = new MockHttpServletResponse();
        new SavedRequestAwareAuthenticationSuccessHandler().onAuthenticationSuccess(callback, response,
                new TestingAuthenticationToken("monique", null));
        assertNotNull(response.getRedirectedUrl());
        assertTrue(response.getRedirectedUrl().contains("/?ouvrir=tache&id=12"), response.getRedirectedUrl());
    }
}
