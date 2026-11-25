package asso.gestion.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import asso.gestion.CleanDatabaseTestConfig;
import asso.gestion.mail.BureauMailController;
import asso.gestion.mail.MailSender;
import asso.gestion.photo.InMemoryPhotoStore;
import asso.gestion.safety.ActivityMonitor;
import asso.gestion.security.Roles;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.client.RestClientException;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Scénario commun aux tests d'une association qui a son nom et son sigle : produit tout ce que l'application écrit en son nom
 * (e-mails, pages servies sans Angular, nom de fichier, messages d'erreur, réglages lus par l'interface) avec la
 * configuration de la classe de test, qui fixe les propriétés {@code asso.org.*}.
 */
@ActiveProfiles("test")
@Import({CleanDatabaseTestConfig.class, InMemoryPhotoStore.Config.class, OrganizationScenario.FakeMailConfig.class})
@AutoConfigureMockMvc
abstract class OrganizationScenario {

    /** E-mail envoyé : destinataire unique ({@code to}) ou envoi groupé en copie cachée ({@code to} nul). */
    record Mail(String to, String subject, String html) {}

    static class RecordingMailSender implements MailSender {
        final List<Mail> sent = new CopyOnWriteArrayList<>();

        @Override
        public void send(String to, String subject, String html) {
            sent.add(new Mail(to, subject, html));
        }

        @Override
        public void sendToMany(List<String> bcc, String subject, String html, String replyTo, List<Attachment> attachments) {
            sent.add(new Mail(null, subject, html));
        }
    }

    @TestConfiguration
    static class FakeMailConfig {
        @Bean
        @Primary
        RecordingMailSender organizationMailSender() {
            return new RecordingMailSender();
        }
    }

    /** Tout ce qui a été produit, par nature. */
    record Texts(Mail poll, Mail pollTest, Mail bureau, Mail report, Mail digest, Mail alert, String zipName,
                 String accessDenied, String loginError, String manifest, String offline, String index, String spaPage,
                 JsonNode settings, JsonNode memberSettings, String importError, String accountError, String graphError,
                 String backup) {

        /** Tous les textes montrés à quelqu'un (objets et corps des e-mails, pages, nom de fichier, messages). */
        List<String> shown() {
            List<String> all = new ArrayList<>();
            for (Mail mail : List.of(poll, pollTest, bureau, report, digest, alert)) {
                all.add(mail.subject());
                all.add(mail.html());
            }
            all.addAll(List.of(zipName, accessDenied, loginError, manifest, offline, index.substring(0, index.indexOf("</head>")),
                    settings.get("organization").toString(), importError, accountError, graphError));
            return all;
        }
    }

    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper json;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected RecordingMailSender mails;
    @Autowired private ActivityMonitor monitor;
    @Autowired private BureauMailController bureauMailController;

    protected static RequestPostProcessor membre() {
        return user("mia@club.example").roles("MEMBRE");
    }

    protected static RequestPostProcessor bureau() {
        return user("lea@club.example").roles("MEMBRE", "BUREAU");
    }

    protected static RequestPostProcessor admin() {
        return user("admin@club.example").roles("MEMBRE", "BUREAU", "ADMIN").authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"),
                new SimpleGrantedAuthority("ROLE_BUREAU"), new SimpleGrantedAuthority("ROLE_ADMIN"),
                new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
    }

    protected Texts produce() throws Exception {
        for (String[] a : new String[][]{{"mia@club.example", "Mia", "mia@courriel.example", "DAILY"},
                {"lea@club.example", "Léa", "lea@courriel.example", "NEVER"}, {"admin@club.example", "Admin", "admin@courriel.example", "NEVER"}}) {
            jdbc.update("INSERT INTO app_users (username, display_name, last_seen, external_email, external_email_source, "
                    + "mail_frequency) VALUES (?, ?, CURRENT_TIMESTAMP, ?, 'user', ?)", a[0], a[1], a[2], a[3]);
        }
        jdbc.update("INSERT INTO user_messages (title, body, start_date, end_date, pinned) VALUES ('Assemblée générale', "
                + "'Venez nombreux', ?, ?, FALSE)", Date.valueOf(LocalDate.now().minusDays(1)), Date.valueOf(LocalDate.now().plusDays(3)));

        // Réglages lus par l'interface : un simple membre les reçoit ; un administrateur ne peut pas les changer
        JsonNode memberSettings = body(mvc.perform(get("/api/settings").with(membre())).andExpect(status().isOk()).andReturn());
        JsonNode settings = body(send(put("/api/settings"), admin(), "{\"mailEnabled\":true,\"organization\":{\"name\":\"Pirates\","
                + "\"shortName\":\"PIR\",\"appName\":\"Pirates\",\"since\":1,\"mailSender\":\"pirate@example.org\","
                + "\"tenantDomain\":\"pirates.example\"},\"orgName\":\"Pirates\",\"shortName\":\"PIR\"}").andExpect(status().isOk()).andReturn());
        assertEquals(memberSettings.get("organization"), settings.get("organization"), "PUT /api/settings ne change pas l'identité");
        assertEquals(memberSettings.get("organization"),
                body(mvc.perform(get("/api/settings").with(membre())).andExpect(status().isOk()).andReturn()).get("organization"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM app_settings WHERE setting_value LIKE '%Pirate%' "
                + "OR LOWER(setting_key) LIKE '%org%'", Integer.class), "rien n'est enregistré dans app_settings");

        // Sondage : e-mail à tous les membres et e-mail de test
        long poll = body(send(post("/api/polls"), bureau(), "{\"title\":\"Sortie de printemps\",\"pollType\":\"CHOICE\","
                + "\"options\":[{\"label\":\"Oui\"},{\"label\":\"Non\"}]}").andExpect(status().isOk()).andReturn()).get("id").asLong();
        send(post("/api/polls/" + poll + "/email"), bureau(), "{\"message\":\"Merci de voter\"}").andExpect(status().isOk());
        Mail pollMail = last();
        send(post("/api/polls/" + poll + "/email/test"), bureau(), "{}").andExpect(status().isOk());
        Mail pollTest = last();

        // E-mail groupé du bureau
        mvc.perform(multipart("/api/messages/email").param("subject", "Assemblée générale").param("body", "Bonjour à tous")
                .with(bureau()).with(csrf())).andExpect(status().isOk());
        Mail bureauMail = last();

        // Rapport hebdomadaire aux administrateurs, puis récapitulatif des membres
        send(post("/api/admin/report/run"), admin(), null).andExpect(status().isOk());
        Mail report = last();
        send(post("/api/admin/mail/run"), admin(), null).andExpect(status().isOk());
        Mail digest = last();
        assertEquals("mia@courriel.example", digest.to(), "récapitulatif de la seule personne abonnée");

        // Alerte de sûreté (envoyée en arrière-plan)
        int before = mails.sent.size();
        monitor.alert("mia@club.example", ActivityMonitor.Signal.DELETIONS, "Douze suppressions en dix minutes");
        for (int i = 0; i < 100 && mails.sent.size() == before; i++) {
            Thread.sleep(50);
        }
        Mail alert = last();

        // Archive des photos
        int year = jdbc.queryForObject("SELECT MAX(start_year) FROM seasons", Integer.class);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB), "png", png);
        long photo = body(mvc.perform(multipart("/api/photos").file(new MockMultipartFile("file", "p.png", "image/png", png.toByteArray()))
                .param("seasonYear", String.valueOf(year)).with(membre()).with(csrf())).andExpect(status().isOk()).andReturn())
                .get("photo").get("id").asLong();
        String zipName = ContentDisposition.parse(mvc.perform(get("/api/photos/zip?ids=" + photo).with(membre()))
                .andExpect(status().isOk()).andReturn().getResponse().getHeader("Content-Disposition")).getFilename();

        // Pages servies sans Angular : mêmes règles d'accès qu'avant (manifeste et page hors connexion sans session)
        String accessDenied = text(mvc.perform(get("/acces-refuse").with(user("inconnu@ailleurs.example").roles()))
                .andExpect(status().isForbidden()).andReturn());
        String loginError = text(mvc.perform(get("/connexion-erreur").param("code", "x")).andExpect(status().isOk()).andReturn());
        String manifest = text(mvc.perform(get("/manifest.webmanifest")).andExpect(status().isOk()).andReturn());
        String offline = text(mvc.perform(get("/offline.html")).andExpect(status().isOk()).andReturn());
        mvc.perform(get("/index.html")).andExpect(status().isUnauthorized());
        mvc.perform(get("/index.html").with(user("inconnu@ailleurs.example").roles())).andExpect(status().isForbidden());
        String index = text(mvc.perform(get("/index.html").with(membre())).andExpect(status().isOk()).andReturn());
        String spaPage = text(mvc.perform(get("/planning").with(membre())).andExpect(status().isOk()).andReturn());

        // Messages d'erreur qui nomment l'application, le domaine des comptes ou la boîte d'envoi
        String importError = body(send(post("/api/backup/import"), admin(), "{\"format\":\"autre\"}")
                .andExpect(status().isBadRequest()).andReturn()).get("message").asText();
        String accountError = body(send(put("/api/member-links/a b"), admin(), "{}")
                .andExpect(status().isBadRequest()).andReturn()).get("message").asText();
        String graphError = String.valueOf(bureauMailController.graphError(new RestClientException("refus")).getBody().get("message"));

        String backup = text(send(post("/api/backup/export"), admin(), null).andExpect(status().isOk()).andReturn());
        return new Texts(pollMail, pollTest, bureauMail, report, digest, alert, zipName, accessDenied, loginError, manifest,
                offline, index, spaPage, settings, memberSettings, importError, accountError, graphError, backup);
    }

    private Mail last() {
        return mails.sent.get(mails.sent.size() - 1);
    }

    private org.springframework.test.web.servlet.ResultActions send(MockHttpServletRequestBuilder request, RequestPostProcessor who,
                                                                    String content) throws Exception {
        MockHttpServletRequestBuilder r = request.with(who).with(csrf());
        return mvc.perform(content == null ? r : r.contentType(MediaType.APPLICATION_JSON).content(content));
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(text(result));
    }

    private static String text(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }
}
