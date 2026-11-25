package asso.gestion.mail;

import com.fasterxml.jackson.databind.ObjectMapper;
import asso.gestion.CleanDatabaseTestConfig;
import asso.gestion.config.Organization;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * E-mail écrit par l'application puis mis en forme pour Microsoft Graph par le véritable {@link GraphMailSender} :
 * le logo choisi par un administrateur y est joint à la place du logo d'origine, qui revient avec le retour au logo
 * d'origine.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import({CleanDatabaseTestConfig.class, OrganizationLogoMailTests.FakeMailConfig.class})
@AutoConfigureMockMvc
class OrganizationLogoMailTests {

    /** Garde les e-mails écrits par l'application au lieu de les envoyer. */
    static class RecordingMailSender implements MailSender {
        final List<String> written = new ArrayList<>();

        @Override
        public void send(String to, String subject, String html) {
            written.add(html);
        }

        @Override
        public void sendToMany(List<String> bcc, String subject, String html, String replyTo, List<Attachment> attachments) {
            written.add(html);
        }
    }

    @TestConfiguration
    static class FakeMailConfig {
        @Bean
        @Primary
        RecordingMailSender logoMailSender() {
            return new RecordingMailSender();
        }
    }

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private RecordingMailSender mails;
    @Autowired private GraphMailSender graph;
    @Autowired private Organization organization;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN").authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"),
                new SimpleGrantedAuthority("ROLE_BUREAU"), new SimpleGrantedAuthority("ROLE_ADMIN"),
                new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
    }

    @Test
    void theChosenLogoIsAttachedToMailsInPlaceOfTheOriginalLogo() throws Exception {
        jdbc.update("INSERT INTO app_users (username, display_name, last_seen, external_email, external_email_source, "
                + "mail_frequency) VALUES ('mia@association.example', 'Mia', CURRENT_TIMESTAMP, 'mia@courriel.example', 'user', 'NEVER')");
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"mailEnabled\":true}"))
                .andExpect(status().isOk());

        // Logo d'origine : le logo de l'application est joint, le nom est écrit en texte
        assertEquals(List.of("org-logo"), contentIds(attachments(groupMail())));

        // Un administrateur choisit un logo
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB), "png", png);
        long version = json.readTree(mvc.perform(multipart("/api/settings/organization/logo")
                        .file(new MockMultipartFile("file", "logo.png", "image/png", png.toByteArray())).with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("identity").get("logoVersion").asLong();
        assertTrue(version > 0);
        byte[] served = mvc.perform(get("/logo.png").with(user("membre").roles("MEMBRE"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        // L'e-mail écrit ensuite montre ce logo et le nom en texte ; l'envoi joint le logo choisi, et lui seul
        String html = groupMail();
        assertTrue(html.contains("cid:org-choix-logo") && html.contains(">Mon association</span>"), html);
        assertFalse(html.contains("cid:org-logo\""), html);
        List<Map<String, Object>> files = attachments(html);
        assertEquals(List.of("org-choix-logo"), contentIds(files));
        assertEquals("image/png", files.get(0).get("contentType"));
        assertEquals(true, files.get(0).get("isInline"));
        assertArrayEquals(served, Base64.getDecoder().decode((String) files.get(0).get("contentBytes")),
                "l'image jointe est celle que sert l'application");

        // Logo retiré entre l'écriture de l'e-mail et son envoi : l'e-mail part quand même, sans image
        mvc.perform(delete("/api/settings/organization/logo").with(admin()).with(csrf())).andExpect(status().isOk());
        assertEquals(List.of(), contentIds(attachments(html)));

        // Retour au logo d'origine : les e-mails suivants retrouvent le logo de l'application
        String original = groupMail();
        assertTrue(original.contains("cid:org-logo\"") && original.contains(">Mon association</span>"), original);
        assertFalse(original.contains("cid:org-choix-logo"), original);
        assertEquals(List.of("org-logo"), contentIds(attachments(original)));
        assertEquals(0, organization.logoVersion());
    }

    /** E-mail groupé du bureau, tel que l'application l'écrit. */
    private String groupMail() throws Exception {
        mvc.perform(multipart("/api/messages/email").param("subject", "Assemblée générale").param("body", "Bonjour à tous")
                .with(admin()).with(csrf())).andExpect(status().isOk());
        return mails.written.get(mails.written.size() - 1);
    }

    /** Pièces jointes de la demande que le véritable envoi adresserait à Microsoft Graph pour cet e-mail. */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> attachments(String html) {
        Map<String, Object> request = graph.manyRequest(List.of("membre@messagerie.example"), "Objet", html, null, List.of());
        Map<String, Object> message = (Map<String, Object>) request.get("message");
        return message.containsKey("attachments") ? (List<Map<String, Object>>) message.get("attachments") : List.of();
    }

    private static List<Object> contentIds(List<Map<String, Object>> files) {
        return files.stream().map(f -> f.get("contentId")).toList();
    }
}
