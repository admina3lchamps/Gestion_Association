package asso.gestion.mail;

import tools.jackson.databind.ObjectMapper;
import asso.gestion.config.Organization;
import asso.gestion.security.Roles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ClassPathResource;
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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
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
 * d'origine. En-tête d'une installation qui apporte ses propres images ({@code static/logo.png},
 * {@code static/banniere.png}) : la bannière y remplace le nom tant que ni logo ni autre nom ne sont choisis.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(OrganizationLogoMailTests.FakeMailConfig.class)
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

    /** Les tests partagent leur base : chacun la rend avec le nom et le logo d'origine, même s'il échoue en route. */
    @AfterEach
    void restoreTheOriginalIdentity() throws Exception {
        mvc.perform(put("/api/settings/organization").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"\"}")).andExpect(status().isOk());
        mvc.perform(delete("/api/settings/organization/logo").with(admin()).with(csrf())).andExpect(status().isOk());
    }

    @Test
    void theChosenLogoIsAttachedToMailsInPlaceOfTheOriginalLogo() throws Exception {
        jdbc.update("INSERT INTO app_users (username, display_name, last_seen, external_email, external_email_source, "
                + "mail_frequency) VALUES ('mia@association.example', 'Mia', CURRENT_TIMESTAMP, 'mia@courriel.example', 'admin', 'NEVER')");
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

    @Test
    void theBannerReplacesTheNameOnlyWhileNeitherLogoNorNameIsChosen() throws Exception {
        byte[] logo = png(256, 208);
        byte[] banner = png(200, 57);
        MailLayout.Images withBanner = MailLayout.Images.of(logo, banner);
        String nameAsText = ">Mon association</span>";

        // Rien de choisi en base : la bannière tient lieu de nom, le logo garde ses proportions
        String header = MailLayout.header(organization, withBanner);
        String bannerTag = img(header, "org-banniere");
        assertTrue(bannerTag.contains(" alt=\"Mon association\" ") && bannerTag.contains(" width=\"154\" height=\"44\" "), header);
        assertTrue(img(header, "org-logo").contains(" width=\"64\" height=\"52\" "), header);
        assertFalse(header.contains(nameAsText), header);
        List<MailLayout.InlineImage> joined = MailLayout.inlineImages(header, () -> null, withBanner);
        assertEquals(List.of("org-banniere", "org-logo"), joined.stream().map(MailLayout.InlineImage::contentId).toList());
        assertArrayEquals(banner, joined.get(0).content());
        assertArrayEquals(logo, joined.get(1).content());

        // Installation sans bannière : le nom est écrit en texte
        MailLayout.Images withoutBanner = MailLayout.Images.of(logo, null);
        String plain = MailLayout.header(organization, withoutBanner);
        assertTrue(plain.contains(nameAsText) && img(plain, "org-logo").contains(" width=\"64\" height=\"52\" "), plain);
        assertFalse(plain.contains("cid:org-banniere"), plain);
        assertEquals(List.of("org-logo"), MailLayout.inlineImages(plain, () -> null, withoutBanner).stream()
                .map(MailLayout.InlineImage::contentId).toList());

        // Un administrateur saisit un nom : la bannière, dessinée pour un autre nom, n'est plus montrée
        mvc.perform(put("/api/settings/organization").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Les Voiles\"}")).andExpect(status().isOk());
        String named = MailLayout.header(organization, withBanner);
        assertTrue(named.contains(">Les Voiles</span>") && named.contains("cid:org-logo\""), named);
        assertFalse(named.contains("cid:org-banniere"), named);
        mvc.perform(put("/api/settings/organization").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"\"}")).andExpect(status().isOk());
        assertEquals(header, MailLayout.header(organization, withBanner), "nom d'origine : la bannière revient");

        // Un administrateur choisit un logo : ni bannière ni logo de l'installation, le nom est écrit en texte
        mvc.perform(multipart("/api/settings/organization/logo").file(new MockMultipartFile("file", "logo.png", "image/png", png(200, 100)))
                .with(admin()).with(csrf())).andExpect(status().isOk());
        String chosen = MailLayout.header(organization, withBanner);
        assertTrue(chosen.contains("cid:org-choix-logo") && chosen.contains(nameAsText), chosen);
        assertFalse(chosen.contains("cid:org-banniere") || chosen.contains("cid:org-logo\""), chosen);
        mvc.perform(delete("/api/settings/organization/logo").with(admin()).with(csrf())).andExpect(status().isOk());
        assertEquals(header, MailLayout.header(organization, withBanner), "logo d'origine : la bannière revient");

        // Logo neutre du dépôt (256 × 226), sans bannière : l'en-tête d'avant, au caractère près
        byte[] neutral = new ClassPathResource("static/logo.png").getContentAsByteArray();
        String original = MailLayout.header(organization, MailLayout.Images.of(neutral, null));
        assertEquals("<img src=\"cid:org-logo\" alt=\"Logo Asso\" width=\"59\" height=\"52\" style=\"display:inline-block;border:0\">",
                img(original, "org-logo"));
        assertTrue(original.contains(nameAsText), original);
        assertEquals(original, MailLayout.header(organization), "le dépôt n'apporte pas de bannière");
    }

    @Test
    void theBannerStaysWhileTheChosenNameIsTheConfiguredName() throws Exception {
        MailLayout.Images withBanner = MailLayout.Images.of(png(256, 208), png(200, 57));
        String nameAsText = ">Mon association</span>";
        String header = MailLayout.header(organization, withBanner);
        assertTrue(header.contains("cid:org-banniere") && !header.contains(nameAsText), header);

        // Nom saisi égal à celui de la configuration, avec ou sans espaces de bord : c'est toujours le nom de la bannière
        for (String same : List.of("Mon association", "  Mon association \t")) {
            chooseName(same);
            assertEquals("Mon association", organization.custom().name(), "le nom saisi est bien enregistré");
            assertEquals(header, MailLayout.header(organization, withBanner), "nom saisi « " + same + " »");
        }

        // … mais un logo choisi la retire, comme avec un nom laissé vide
        mvc.perform(multipart("/api/settings/organization/logo").file(new MockMultipartFile("file", "logo.png", "image/png", png(200, 100)))
                .with(admin()).with(csrf())).andExpect(status().isOk());
        String chosen = MailLayout.header(organization, withBanner);
        assertTrue(chosen.contains("cid:org-choix-logo") && chosen.contains(nameAsText), chosen);
        assertFalse(chosen.contains("cid:org-banniere"), chosen);
        mvc.perform(delete("/api/settings/organization/logo").with(admin()).with(csrf())).andExpect(status().isOk());
        assertEquals(header, MailLayout.header(organization, withBanner), "logo d'origine : la bannière revient");

        // Nom saisi différent : pas de bannière, le nom est écrit en texte
        chooseName("Mon association sportive");
        String named = MailLayout.header(organization, withBanner);
        assertTrue(named.contains(">Mon association sportive</span>") && named.contains("cid:org-logo\""), named);
        assertFalse(named.contains("cid:org-banniere"), named);

        // Nom vidé : la bannière revient
        chooseName("");
        assertEquals(header, MailLayout.header(organization, withBanner), "nom laissé vide");

        // Installation qui donne son nom par la configuration (ORG_NAME) : c'est à ce nom-là que le nom lu en base est comparé
        String[] stored = {""};
        Organization.Source source = () -> new Organization.Custom(stored[0], "", "", "", false, "", 0, 0, 0);
        Organization club = new Organization("Club des Dunes", "", "", "", "", "", "", source);
        String clubHeader = MailLayout.header(club, withBanner);
        assertTrue(img(clubHeader, "org-banniere").contains(" alt=\"Club des Dunes\" "), clubHeader);
        assertFalse(clubHeader.contains(">Club des Dunes</span>"), clubHeader);
        for (String same : List.of("Club des Dunes", " Club des Dunes  ")) {
            stored[0] = same;
            club.refresh();
            assertEquals(clubHeader, MailLayout.header(club, withBanner), "nom en base « " + same + " »");
        }
        stored[0] = "Mon association";
        club.refresh();
        String other = MailLayout.header(club, withBanner);
        assertTrue(other.contains(nameAsText), other);
        assertFalse(other.contains("cid:org-banniere"), other);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void anUnreadableImageNeverBreaksTheHeader(CapturedOutput output) throws Exception {
        byte[] notAnImage = "ceci n'est pas une image".getBytes(StandardCharsets.UTF_8);
        byte[] cutShort = Arrays.copyOf(png(256, 208), 40);
        String nameAsText = ">Mon association</span>";
        String defaultLogo = "<img src=\"cid:org-logo\" alt=\"Logo Asso\" width=\"59\" height=\"52\" style=\"display:inline-block;border:0\">";

        for (byte[] unreadable : List.of(notAnImage, cutShort)) {
            // Logo illisible : il est joint tel quel, à la largeur d'avant
            MailLayout.Images badLogo = MailLayout.Images.of(unreadable, null);
            String header = MailLayout.header(organization, badLogo);
            assertEquals(defaultLogo, img(header, "org-logo"));
            assertTrue(header.contains(nameAsText), header);
            List<MailLayout.InlineImage> joined = MailLayout.inlineImages(header, () -> null, badLogo);
            assertEquals(List.of("org-logo"), joined.stream().map(MailLayout.InlineImage::contentId).toList());
            assertArrayEquals(unreadable, joined.get(0).content());

            // Bannière illisible : comme si l'installation n'en apportait pas
            MailLayout.Images badBanner = MailLayout.Images.of(png(256, 208), unreadable);
            header = MailLayout.header(organization, badBanner);
            assertTrue(header.contains(nameAsText) && img(header, "org-logo").contains(" width=\"64\" height=\"52\" "), header);
            assertFalse(header.contains("cid:org-banniere"), header);
            assertEquals(List.of("org-logo"), MailLayout.inlineImages(header, () -> null, badBanner).stream()
                    .map(MailLayout.InlineImage::contentId).toList());

            // Les deux à la fois
            header = MailLayout.header(organization, MailLayout.Images.of(unreadable, unreadable));
            assertEquals(defaultLogo, img(header, "org-logo"));
            assertTrue(header.contains(nameAsText), header);
            assertFalse(header.contains("cid:org-banniere"), header);
        }

        // Le journal le dit, sans rien d'autre que le nom du fichier
        assertTrue(output.getOut().lines().anyMatch(l -> l.contains("WARN") && l.contains("static/logo.png") && l.contains("illisible")),
                "avertissement pour le logo");
        assertTrue(output.getOut().lines().anyMatch(l -> l.contains("WARN") && l.contains("static/banniere.png") && l.contains("illisible")),
                "avertissement pour la bannière");
        assertFalse(output.getOut().contains("Mon association"), "pas de nom d'association au journal");
    }

    /** Nom complet saisi par un administrateur dans Administration › Identité (vide : retour à la configuration). */
    private void chooseName(String name) throws Exception {
        mvc.perform(put("/api/settings/organization").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("name", name)))).andExpect(status().isOk());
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

    private static byte[] png(int width, int height) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", out);
        return out.toByteArray();
    }

    /** Balise de l'image de l'en-tête jointe sous cet identifiant. */
    private static String img(String header, String contentId) {
        int start = header.indexOf("<img src=\"cid:" + contentId + "\"");
        assertTrue(start >= 0, "image " + contentId + " absente : " + header);
        return header.substring(start, header.indexOf('>', start) + 1);
    }
}
