package asso.gestion.note;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import asso.gestion.CleanDatabaseTestConfig;
import asso.gestion.mail.BureauMailService;
import asso.gestion.mail.MailSender;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import asso.gestion.security.CurrentUserService.Profile;
import asso.gestion.sharepoint.SharePointService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@Import(CleanDatabaseTestConfig.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class NotesAndTaskDatesTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    @Test
    void notesCrudPermissionsAndUndoWork() throws Exception {
        // Sections initiales créées par V23 ; aucun lien vers un carnet OneNote dans /api/settings
        JsonNode settings = json.readTree(mvc.perform(get("/api/settings").with(membre()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertFalse(settings.has("onenoteUrl"));

        JsonNode initial = json.readTree(mvc.perform(get("/api/notes").with(membre()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertTrue(initial.size() >= 3);

        // Tout membre peut créer et modifier une section et une page
        JsonNode sec = json.readTree(mvc.perform(post("/api/notes/sections").with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Recettes buvette\",\"color\":\"#059669\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long secId = sec.get("id").asLong();
        assertEquals("Recettes buvette", sec.get("name").asText());

        JsonNode page = json.readTree(mvc.perform(post("/api/notes/pages").with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sectionId\":" + secId + ",\"title\":\"Crêpes\",\"body\":\"[ ] Farine\\n[ ] Lait\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long pageId = page.get("id").asLong();
        assertEquals("Crêpes", page.get("title").asText());

        page = json.readTree(mvc.perform(put("/api/notes/pages/" + pageId).with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Crêpes de la fête\",\"body\":\"[x] Farine\\n[ ] Lait\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("Crêpes de la fête", page.get("title").asText());

        // Entités envoyées par l'éditeur (innerHTML) conservées telles quelles, sans être échappées une seconde fois ;
        // un « & » isolé et un « < » de texte restent échappés
        String typed = "<p>Pain &amp; vin&nbsp;: 3 &lt; 5 &eacute; &#233; R&D &lt;script&gt;alert(1)&lt;/script&gt;</p>";
        page = json.readTree(mvc.perform(put("/api/notes/pages/" + pageId).with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("title", "Crêpes de la fête", "body", typed))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("<p>Pain &amp; vin&nbsp;: 3 &lt; 5 &eacute; &#233; R&amp;D &lt;script&gt;alert(1)&lt;/script&gt;</p>", page.get("body").asText());
        page = json.readTree(mvc.perform(put("/api/notes/pages/" + pageId).with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("title", "Crêpes de la fête", "body", page.get("body").asText()))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("<p>Pain &amp; vin&nbsp;: 3 &lt; 5 &eacute; &#233; R&amp;D &lt;script&gt;alert(1)&lt;/script&gt;</p>", page.get("body").asText(),
                "un second enregistrement ne change rien");

        // Page volumineuse (photo incluse) : enregistrée, y compris dans l'Historique, puis renommée
        String big = "<p>" + "Texte de la recette. ".repeat(2500) + "</p>";
        page = json.readTree(mvc.perform(put("/api/notes/pages/" + pageId).with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("title", "Crêpes de la fête", "body", big))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(big.length(), page.get("body").asText().length());
        mvc.perform(put("/api/notes/pages/" + pageId).with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("title", "Crêpes de la fête", "body", "[x] Farine\n[ ] Lait"))))
                .andExpect(status().isOk());

        // Suppression réservée au bureau
        mvc.perform(delete("/api/notes/pages/" + pageId).with(membre()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/notes/sections/" + secId).with(membre()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/notes/pages/" + pageId).with(bureau()).with(csrf())).andExpect(status().isNoContent());

        // L'historique permet d'annuler la suppression
        JsonNode changes = json.readTree(mvc.perform(get("/api/changes").with(admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long lastId = changes.get(0).get("id").asLong();
        assertTrue(changes.get(0).get("label").asText().startsWith("Notes : suppression de la page"));
        mvc.perform(post("/api/changes/" + lastId + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());

        JsonNode afterUndo = json.readTree(mvc.perform(get("/api/notes").with(membre()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        boolean restored = false;
        for (JsonNode s : afterUndo) {
            if (s.get("id").asLong() == secId && s.get("pages").size() == 1) {
                restored = "Crêpes de la fête".equals(s.get("pages").get(0).get("title").asText());
            }
        }
        assertTrue(restored, "la page supprimée est restaurée par Annuler");
    }

    @Test
    void taskOffsetIsClampedToMinusNinePlusNineAndFixedDateWorks() throws Exception {
        // Décalage hors [-9, +9] ramené à [-9, +9]
        JsonNode created = json.readTree(mvc.perform(post("/api/tasks").with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":1,\"description\":\"Test bornes\",\"offsetValue\":-25,\"offsetUnit\":\"jours\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long taskId = created.get("id").asLong();
        assertEquals(-9, created.get("offsetValue").asInt());
        assertTrue(created.get("fixedDate").isNull());

        // Choix d'une date exacte au calendrier : fixedDate prime sur le décalage
        JsonNode fixed = json.readTree(mvc.perform(put("/api/tasks/" + taskId).with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":1,\"description\":\"Test bornes\",\"offsetValue\":99,\"offsetUnit\":\"jours\","
                                + "\"fixedDate\":\"2027-01-15\",\"status\":\"À faire\",\"responsible\":\"Monique\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(9, fixed.get("offsetValue").asInt());
        assertEquals("2027-01-15", fixed.get("fixedDate").asText());
        assertEquals("2027-01-15", fixed.get("taskDate").asText());

        // Modification partielle du statut : conserve la date fixe
        JsonNode statusOnly = json.readTree(mvc.perform(put("/api/tasks/" + taskId).with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"En cours\",\"responsible\":\"Monique\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("2027-01-15", statusOnly.get("fixedDate").asText());

        // Retour au mode décalage (clearFixedDate = true)
        JsonNode cleared = json.readTree(mvc.perform(put("/api/tasks/" + taskId).with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"offsetValue\":-3,\"offsetUnit\":\"jours\",\"clearFixedDate\":true,\"responsible\":\"Monique\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertTrue(cleared.get("fixedDate").isNull());
        assertEquals(-3, cleared.get("offsetValue").asInt());
    }

    @Test
    void bureauEmailAlwaysInsertsSharePointDocumentsAsLinksNeverAttachments() {
        jdbc.update("INSERT INTO app_users (username, display_name, external_email, external_email_source, mail_frequency) "
                + "VALUES ('monique@association.example', 'Monique', 'monique@courriel.example', 'admin', 'NEVER')");
        SharePointService sp = mock(SharePointService.class);
        when(sp.fileLink("sp-doc-1")).thenReturn(new SharePointService.FileLink(
                "Compte-rendu.pdf", "https://association.sharepoint.example/docs/Compte-rendu.pdf"));

        CurrentUserService current = mock(CurrentUserService.class);
        when(current.current()).thenReturn(new CurrentUser("bureau@association.example", "Bureau Asso",
                true, true, false, false, Profile.BUREAU));

        List<List<MailSender.Attachment>> capturedAttachments = new ArrayList<>();
        List<String> capturedHtml = new ArrayList<>();
        List<String> capturedReplyTo = new ArrayList<>();
        MailSender sender = new MailSender() {
            @Override
            public void send(String to, String subject, String htmlBody) {}

            @Override
            public void sendToMany(List<String> bcc, String subject, String htmlBody, String replyTo, List<Attachment> attachments) {
                capturedHtml.add(htmlBody);
                capturedReplyTo.add(replyTo);
                capturedAttachments.add(attachments);
            }
        };

        BureauMailService service = new BureauMailService(jdbc, sender, current, sp, "https://association.example");
        BureauMailService.SendResult res = service.send("Infos Asso", "Voici le document", List.of(), List.of("sp-doc-1"));

        assertEquals(1, res.sent());
        assertEquals(0, res.attachments(), "aucun fichier SharePoint ne doit être mis en pièce jointe");
        assertEquals(List.of("Compte-rendu.pdf"), res.linkedFiles());
        assertTrue(capturedAttachments.get(0).isEmpty());
        assertTrue(capturedHtml.get(0).contains("https://association.sharepoint.example/docs/Compte-rendu.pdf"));
        verify(sp, times(1)).fileLink("sp-doc-1");

        // Réponses : sans adresse personnelle, aucune adresse de réponse (boîte contact@association.example) ; sinon l'adresse personnelle
        assertNull(capturedReplyTo.get(0));
        jdbc.update("INSERT INTO app_users (username, display_name, external_email) VALUES ('bureau@association.example', 'Bureau Asso', 'bureau.perso@courriel.example')");
        // Message mis en forme : mise en forme conservée, script et image retirés ; un message sans texte est refusé
        service.send("Mise en forme", "<p>Bonjour <b>à tous</b></p><script>alert(1)</script><img src=\"data:image/png;base64,AAAA\">",
                true, List.of(), List.of());
        assertTrue(capturedHtml.get(1).contains("<p>Bonjour <b>à tous</b></p>"), capturedHtml.get(1));
        assertFalse(capturedHtml.get(1).contains("<script") || capturedHtml.get(1).contains("alert(1)") || capturedHtml.get(1).contains("data:image"));
        assertEquals("bureau.perso@courriel.example", capturedReplyTo.get(1));
        assertThrows(IllegalArgumentException.class, () -> service.send("Vide", "<p><br></p>", true, List.of(), List.of()));
        // Texte brut (ancien format) : toujours échappé
        service.send("Brut", "a <b> c", List.of(), List.of());
        assertTrue(capturedHtml.get(2).contains("a &lt;b&gt; c"));
    }

    @Test
    void subPagesRichHtmlSanitizationAndCascadeDeleteWork() throws Exception {
        JsonNode sec = json.readTree(mvc.perform(post("/api/notes/sections").with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Fête du Four\",\"color\":\"#2563eb\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long secId = sec.get("id").asLong();

        String dirtyHtml = "<h2>Organisation</h2>"
                + "<p><span style=\"color: #dc2626; background-color: #fef08a; font-family: Georgia, serif\"><strong>Urgent</strong></span></p>"
                + "<div class=\"note-check-item\" data-checked=\"true\">☑ Réserver la salle</div>"
                + "<script>alert('xss')</script>"
                + "<a href=\"javascript:alert(1)\" onclick=\"evil()\">Lien piège</a>"
                + "<a href=\"https://association.example\">Site Asso</a>";

        JsonNode parent = json.readTree(mvc.perform(post("/api/notes/pages").with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of(
                                "sectionId", secId,
                                "title", "Organisation générale",
                                "body", dirtyHtml))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long parentId = parent.get("id").asLong();
        String cleanBody = parent.get("body").asText();
        assertFalse(cleanBody.contains("<script"), "Les balises script doivent être supprimées");
        assertFalse(cleanBody.contains("javascript:"), "Les liens javascript: doivent être supprimés");
        assertFalse(cleanBody.contains("onclick"), "Les attributs d'événement doivent être supprimés");
        assertTrue(cleanBody.contains("background-color: #fef08a"), "Le surlignage autorisé doit être conservé");
        assertTrue(cleanBody.contains("font-family: Georgia, serif"), "La police choisie doit être conservée");
        assertTrue(cleanBody.contains("data-checked=\"true\""), "Les cases à cocher doivent être conservées");
        assertTrue(cleanBody.contains("https://association.example"), "Les liens https valides doivent être conservés");

        // Création d'une sous-page rattachée à parentId
        JsonNode sub = json.readTree(mvc.perform(post("/api/notes/pages").with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sectionId\":" + secId + ",\"parentPageId\":" + parentId + ",\"title\":\"Buvette\",\"body\":\"<p>Jus</p>\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long subId = sub.get("id").asLong();
        assertEquals(parentId, sub.get("parentPageId").asLong());

        // Interdiction des cycles (parent ne peut pas devenir sous-page de sa propre sous-page)
        mvc.perform(put("/api/notes/pages/" + parentId).with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"parentPageId\":" + subId + "}"))
                .andExpect(status().isBadRequest());

        // Suppression de la page parente par le bureau : supprime aussi ses sous-pages
        mvc.perform(delete("/api/notes/pages/" + parentId).with(bureau()).with(csrf()))
                .andExpect(status().isNoContent());

        JsonNode sectionsAfter = json.readTree(mvc.perform(get("/api/notes").with(membre()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        for (JsonNode s : sectionsAfter) {
            if (s.get("id").asLong() == secId) {
                assertEquals(0, s.get("pages").size(), "La page parente et sa sous-page doivent être supprimées");
            }
        }
    }

    @Test
    void perUserDesktopAndMobileAppearanceAreIndependent() throws Exception {
        // Thème Ordinateur pour « membre »
        mvc.perform(put("/api/me/appearance").with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"device\":\"desktop\",\"appearance\":{\"dark\":false,\"fontScale\":110,\"detailNav\":\"sides\"}}"))
                .andExpect(status().isOk());

        // Thème Smartphone distinct pour le même utilisateur « membre »
        mvc.perform(put("/api/me/appearance").with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"device\":\"mobile\",\"appearance\":{\"theme\":\"github\",\"icons\":\"lucide\",\"dark\":true,\"layout\":\"launcher\",\"density\":\"comfort\",\"detailSwipe\":true}}"))
                .andExpect(status().isOk());

        JsonNode me = json.readTree(mvc.perform(get("/api/me").with(membre()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertFalse(me.get("desktopAppearance").get("dark").asBoolean());
        assertEquals(110, me.get("desktopAppearance").get("fontScale").asInt());
        assertTrue(me.get("mobileAppearance").get("dark").asBoolean());
        assertEquals("comfort", me.get("mobileAppearance").get("density").asText());
        // Réglages retirés (thèmes de couleurs, packs d'icônes, disposition Launcher) : ignorés, jamais enregistrés
        assertFalse(me.get("mobileAppearance").has("theme"));
        assertFalse(me.get("mobileAppearance").has("icons"));
        assertFalse(me.get("mobileAppearance").has("layout"));
        assertTrue(me.get("mobileAppearance").get("detailSwipe").asBoolean());

        // Onglets d'une rubrique sur smartphone : barre défilante ou menu (☰), au choix de chacun ; pas sur ordinateur
        mvc.perform(put("/api/me/appearance").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"device\":\"mobile\",\"appearance\":{\"dark\":true,\"subNav\":\"menu\"}}")).andExpect(status().isOk());
        mvc.perform(put("/api/me/appearance").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"device\":\"mobile\",\"appearance\":{\"subNav\":\"autre\"}}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/me/appearance").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"device\":\"desktop\",\"appearance\":{\"dark\":false,\"subNav\":\"menu\"}}")).andExpect(status().isOk());
        me = json.readTree(mvc.perform(get("/api/me").with(membre()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("menu", me.get("mobileAppearance").get("subNav").asText());
        assertFalse(me.get("desktopAppearance").has("subNav"));

        // Un autre utilisateur ne voit pas ces préférences
        JsonNode other = json.readTree(mvc.perform(get("/api/me").with(bureau()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertTrue(other.get("desktopAppearance").isNull());
        assertTrue(other.get("mobileAppearance").isNull());

        // Valeurs invalides rejetées
        mvc.perform(put("/api/me/appearance").with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"device\":\"tablet\",\"appearance\":{\"dark\":true}}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/me/appearance").with(membre()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"device\":\"mobile\",\"appearance\":{\"density\":\"serré\"}}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void pagesAreReorderedAndMovedBetweenLevelsByDragAndDrop() throws Exception {
        long section = json.readTree(mvc.perform(post("/api/notes/sections").with(membre()).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Recettes\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
        long a = newPage(section, null, "A");
        long b = newPage(section, null, "B");
        long c = newPage(section, a, "C");

        // La sous-page C devient une page principale, entre B et A
        JsonNode pages = reorder(section, null, b, c, a, 200);
        assertEquals(b, pages.get(0).get("id").asLong());
        assertEquals(c, pages.get(1).get("id").asLong());
        assertTrue(pages.get(1).get("parentPageId").isNull());
        assertEquals(a, pages.get(2).get("id").asLong());

        // A devient une sous-page de C ; C ne peut alors pas passer sous A (cycle)
        reorder(section, c, a, null, null, 200);
        assertEquals(c, jdbc.queryForObject("SELECT parent_page_id FROM note_pages WHERE id = ?", Long.class, a));
        reorder(section, a, c, null, null, 400);
        assertNull(jdbc.queryForObject("SELECT parent_page_id FROM note_pages WHERE id = ?", Long.class, c));
    }

    private long newPage(long section, Long parent, String title) throws Exception {
        return json.readTree(mvc.perform(post("/api/notes/pages").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"sectionId\":" + section + ",\"parentPageId\":" + parent + ",\"title\":\"" + title + "\",\"body\":\"\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
    }

    /** PUT /api/notes/pages/order ; renvoie les pages de la section (ordre d'affichage). */
    private JsonNode reorder(long section, Long parent, Long first, Long second, Long third, int expectedStatus) throws Exception {
        String ids = java.util.stream.Stream.of(first, second, third).filter(java.util.Objects::nonNull)
                .map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        String response = mvc.perform(put("/api/notes/pages/order").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"sectionId\":" + section + ",\"parentPageId\":" + parent + ",\"pageIds\":[" + ids + "]}"))
                .andExpect(status().is(expectedStatus)).andReturn().getResponse().getContentAsString();
        if (expectedStatus != 200) {
            return null;
        }
        for (JsonNode s : json.readTree(response)) {
            if (s.get("id").asLong() == section) {
                return s.get("pages");
            }
        }
        return fail("section absente");
    }
}
