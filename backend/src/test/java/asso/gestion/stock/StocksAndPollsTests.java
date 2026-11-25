package asso.gestion.stock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import asso.gestion.CleanDatabaseTestConfig;
import asso.gestion.history.ChangeLogService;
import asso.gestion.mail.BureauMailService;
import asso.gestion.mail.MailSender;
import asso.gestion.poll.PollService;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import asso.gestion.security.CurrentUserService.Profile;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@Import(CleanDatabaseTestConfig.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class StocksAndPollsTests {

    @Autowired private asso.gestion.safety.ActivityMonitor activityMonitor;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ChangeLogService changeLog;
    @Autowired private BureauMailService bureauMailService;
    @Autowired private asso.gestion.service.SeasonService seasonService;

    private static RequestPostProcessor membre(String name) {
        return user(name).roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    @Test
    void stocksCrudStepLoanPermissionsAndUndoWork() throws Exception {
        // Articles initiaux créés par V24 (dont un en alerte stock bas)
        JsonNode initial = json.readTree(mvc.perform(get("/api/stocks").with(membre("alice")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertTrue(initial.size() >= 4);
        boolean hasLowStock = false;
        for (JsonNode n : initial) {
            if ("Serviettes en papier".equals(n.get("name").asText())) {
                hasLowStock = n.get("lowStock").asBoolean();
            }
        }
        assertTrue(hasLowStock, "Serviettes en papier (2 <= 4) doit être marqué lowStock");

        // Création par un membre
        JsonNode created = json.readTree(mvc.perform(post("/api/stocks").with(membre("alice")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Jus de pomme artisanal","category":"Boissons","subcategory":"Boissons non alcoolisées","quantity":6,"unit":"bouteilles","minQuantity":5,"location":"Cave école"}
                                """))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long id = created.get("id").asLong();
        assertEquals(6, created.get("quantity").asInt());
        assertEquals("Boissons non alcoolisées", created.get("subcategory").asText());
        // V28 : articles de départ reclassés dans les nouvelles catégories
        assertEquals("Appareils de cuisine",
                jdbc.queryForObject("SELECT category FROM stock_items WHERE name = 'Crêpière électrique'", String.class));
        assertFalse(created.get("lowStock").asBoolean());

        // Quantité ramenée à 4 (<= seuil 5 => lowStock = true), puis à 0
        JsonNode lowered = json.readTree(mvc.perform(put("/api/stocks/" + id).with(membre("alice")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":4}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(4, lowered.get("quantity").asInt());
        assertTrue(lowered.get("lowStock").asBoolean());
        mvc.perform(put("/api/stocks/" + id).with(membre("alice")).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":0}")).andExpect(status().isOk());
        // L'ajustement rapide (− / +) n'existe plus : la quantité se modifie dans la fiche
        mvc.perform(post("/api/stocks/" + id + "/step").with(membre("alice")).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"delta\":1}")).andExpect(status().is4xxClientError());
        assertEquals(0, jdbc.queryForObject("SELECT quantity FROM stock_items WHERE id = ?", Integer.class, id));

        // Prêt du matériel puis retour (borrowedBy renseigné => borrowedSince auto, puis remis à vide => null)
        JsonNode loaned = json.readTree(mvc.perform(put("/api/stocks/" + id).with(membre("alice")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"borrowedBy\":\"Nadège\",\"quantity\":3}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("Nadège", loaned.get("borrowedBy").asText());
        assertFalse(loaned.get("borrowedSince").isNull());

        JsonNode returned = json.readTree(mvc.perform(put("/api/stocks/" + id).with(membre("alice")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"borrowedBy\":\"\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("", returned.get("borrowedBy").asText());
        assertTrue(returned.get("borrowedSince").isNull());

        // Suppression interdite à un simple membre, autorisée au bureau
        mvc.perform(delete("/api/stocks/" + id).with(membre("alice")).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/stocks/" + id).with(bureau()).with(csrf()))
                .andExpect(status().isNoContent());

        // Annulation via l'historique (admin) restaure l'article supprimé
        JsonNode history = json.readTree(mvc.perform(get("/api/changes").with(admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long deleteChangeId = history.get(0).get("id").asLong();
        assertTrue(history.get(0).get("label").asText().startsWith("Stocks : suppression"));
        mvc.perform(post("/api/changes/" + deleteChangeId + "/undo").with(admin()).with(csrf()))
                .andExpect(status().isOk());

        JsonNode afterUndo = json.readTree(mvc.perform(get("/api/stocks").with(membre("alice")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        boolean restored = false;
        for (JsonNode n : afterUndo) {
            if (n.get("id").asLong() == id) {
                restored = true;
            }
        }
        assertTrue(restored, "L'annulation dans l'historique doit restaurer l'article supprimé");
    }

    @Test
    void pollsDateAndChoiceVotingPermissionsClosureAndBackupWork() throws Exception {
        // Création d'un sondage de dates par alice
        JsonNode poll = json.readTree(mvc.perform(post("/api/polls").with(membre("alice")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "title":"Date de la prochaine réunion bureau",
                                  "description":"Salle de la mairie à 20h30",
                                  "pollType":"DATE",
                                  "allowMultiple":true,
                                  "options":[
                                    {"label":"Mardi 12 mai — 20h30","optionDate":"2026-05-12"},
                                    {"label":"Jeudi 14 mai — 20h30","optionDate":"2026-05-14"}
                                  ]
                                }
                                """))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long pollId = poll.get("id").asLong();
        long opt1 = poll.get("options").get(0).get("id").asLong();
        long opt2 = poll.get("options").get(1).get("id").asLong();
        assertTrue(poll.get("canManage").asBoolean());

        // Votes d'alice (YES sur opt1, MAYBE sur opt2) et de bob (YES sur opt1)
        mvc.perform(post("/api/polls/" + pollId + "/vote").with(membre("alice")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"optionId\":" + opt1 + ",\"voteValue\":\"YES\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/polls/" + pollId + "/vote").with(membre("alice")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"optionId\":" + opt2 + ",\"voteValue\":\"MAYBE\"}"))
                .andExpect(status().isOk());
        JsonNode afterBob = json.readTree(mvc.perform(post("/api/polls/" + pollId + "/vote").with(membre("bob")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"optionId\":" + opt1 + ",\"voteValue\":\"YES\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(2, afterBob.get("totalVoters").asInt());
        assertEquals(2, afterBob.get("options").get(0).get("yesCount").asInt());
        assertEquals(1, afterBob.get("options").get(1).get("maybeCount").asInt());
        assertFalse(afterBob.get("canManage").asBoolean(), "bob n'est ni l'auteur ni du bureau");

        // bob ne peut ni clôturer ni supprimer le sondage d'alice
        mvc.perform(put("/api/polls/" + pollId + "/status").with(membre("bob")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"closed\":true,\"winningOptionId\":" + opt1 + "}"))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/polls/" + pollId).with(membre("bob")).with(csrf()))
                .andExpect(status().isForbidden());

        // alice (créatrice) clôture en retenant opt1 ; tout nouveau vote est refusé
        JsonNode closed = json.readTree(mvc.perform(put("/api/polls/" + pollId + "/status").with(membre("alice")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"closed\":true,\"winningOptionId\":" + opt1 + "}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertTrue(closed.get("closed").asBoolean());
        assertEquals(opt1, closed.get("winningOptionId").asLong());

        mvc.perform(post("/api/polls/" + pollId + "/vote").with(membre("bob")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"optionId\":" + opt2 + ",\"voteValue\":\"YES\"}"))
                .andExpect(status().isBadRequest());

        // Sondage à choix unique (CHOICE, allowMultiple = false)
        JsonNode choicePoll = json.readTree(mvc.perform(post("/api/polls").with(membre("bob")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "title":"Repas de la Fête des Familles",
                                  "pollType":"CHOICE",
                                  "allowMultiple":false,
                                  "options":[{"label":"Aligot-saucisse"},{"label":"Paëlla"}]
                                }
                                """))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long choiceId = choicePoll.get("id").asLong();
        long cOpt1 = choicePoll.get("options").get(0).get("id").asLong();
        long cOpt2 = choicePoll.get("options").get(1).get("id").asLong();

        // MAYBE refusé sur un sondage CHOICE
        mvc.perform(post("/api/polls/" + choiceId + "/vote").with(membre("alice")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"optionId\":" + cOpt1 + ",\"voteValue\":\"MAYBE\"}"))
                .andExpect(status().isBadRequest());

        // Vote sur cOpt1 puis bascule sur cOpt2 : le vote sur cOpt1 est remplacé automatiquement
        mvc.perform(post("/api/polls/" + choiceId + "/vote").with(membre("alice")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"optionId\":" + cOpt1 + ",\"voteValue\":\"YES\"}"))
                .andExpect(status().isOk());
        JsonNode switched = json.readTree(mvc.perform(post("/api/polls/" + choiceId + "/vote").with(membre("alice")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"optionId\":" + cOpt2 + ",\"voteValue\":\"YES\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(0, switched.get("options").get(0).get("yesCount").asInt());
        assertEquals(1, switched.get("options").get(1).get("yesCount").asInt());

        // Export et ré-import de la sauvegarde complète conservent stocks et sondages
        String backupJson = mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode backupNode = json.readTree(backupJson);
        assertTrue(backupNode.get("tables").has("stock_items"));
        assertTrue(backupNode.get("tables").has("polls"));
        assertTrue(backupNode.get("tables").has("poll_votes"));

        mvc.perform(post("/api/backup/import").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(backupJson))
                .andExpect(status().isOk());

        JsonNode pollsAfterImport = json.readTree(mvc.perform(get("/api/polls").with(membre("alice")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(2, pollsAfterImport.size());
    }

    @Test
    void welcomeNoteOfTheSampleDataPointsToNoExternalNotebook() throws Exception {
        JsonNode notes = json.readTree(mvc.perform(get("/api/notes").with(membre("alice")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertTrue(notes.toString().contains("Bienvenue dans le bloc-notes"), notes.toString());
        assertFalse(notes.toString().contains("OneNote"));
    }

    @Test
    void pollSendByEmailChecksPermissionsAndIncludesDirectPollLink() throws Exception {
        jdbc.update("INSERT INTO app_users (username, display_name, external_email, external_email_source, mail_frequency) "
                + "VALUES ('claire@association.example', 'Claire', 'claire@courriel.example', 'admin', 'WEEKLY')");

        JsonNode poll = json.readTree(mvc.perform(post("/api/polls").with(membre("alice")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "title":"Réunion bilan Fête des Familles",
                                  "description":"Salle associative",
                                  "pollType":"DATE",
                                  "allowMultiple":true,
                                  "options":[
                                    {"label":"Lundi 8 juin — 20h30","optionDate":"2026-06-08"},
                                    {"label":"Mercredi 10 juin — 20h30","optionDate":"2026-06-10"}
                                  ]
                                }
                                """))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long pollId = poll.get("id").asLong();

        // Compteur de destinataires accessible
        JsonNode recips = json.readTree(mvc.perform(get("/api/polls/email-recipients").with(membre("alice")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(1, recips.get("count").asInt());

        // Un membre qui n'est ni l'auteur ni du bureau ne peut pas déclencher l'envoi par e-mail
        mvc.perform(post("/api/polls/" + pollId + "/email").with(membre("bob")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Merci de voter !\"}"))
                .andExpect(status().isForbidden());

        // Vérification complète du contenu HTML envoyé par PollService
        List<String> subjects = new ArrayList<>();
        List<String> bodies = new ArrayList<>();
        List<List<String>> bccLists = new ArrayList<>();
        List<String> tests = new ArrayList<>();
        MailSender fakeSender = new MailSender() {
            @Override
            public void send(String to, String subject, String htmlBody) {
                tests.add(to + " | " + subject + " | " + htmlBody);
            }

            @Override
            public void sendToMany(List<String> bcc, String subject, String htmlBody, String replyTo, List<Attachment> attachments) {
                bccLists.add(bcc);
                subjects.add(subject);
                bodies.add(htmlBody);
            }
        };
        CurrentUserService current = mock(CurrentUserService.class);
        when(current.current()).thenReturn(new CurrentUser("alice", "Alice", true, false, false, false, Profile.MEMBRE));

        PollService customPollService = new PollService(jdbc, changeLog, current, fakeSender, bureauMailService, seasonService, "https://association.example", activityMonitor);
        PollService.PollEmailResult res = customPollService.sendEmail(pollId, new PollService.PollEmailPayload("Merci de répondre avant vendredi !"));
        assertEquals(1, res.sent());
        assertEquals(List.of("claire@courriel.example"), bccLists.get(0));
        assertTrue(subjects.get(0).contains("Réunion bilan Fête des Familles"));
        assertTrue(bodies.get(0).contains("Merci de répondre avant vendredi !"));
        assertTrue(bodies.get(0).contains("Lundi 8 juin — 20h30"));
        assertTrue(bodies.get(0).contains("https://association.example/?ouvrir=sondages&amp;id=" + pollId)
                || bodies.get(0).contains("https://association.example/?ouvrir=sondages&id=" + pollId));
        assertTrue(bodies.get(0).contains(">Mon association</span>") && bodies.get(0).contains("cid:org-logo"), "en-tête : nom et logo");

        // Simple membre : un seul envoi par sondage et par heure ; le bureau n'est pas limité
        IllegalArgumentException tooSoon = assertThrows(IllegalArgumentException.class,
                () -> customPollService.sendEmail(pollId, new PollService.PollEmailPayload("Relance")));
        assertTrue(tooSoon.getMessage().contains("moins d'une heure"), tooSoon.getMessage());
        assertEquals(1, bccLists.size(), "second envoi refusé");
        when(current.current()).thenReturn(new CurrentUser("bureau", "Bureau", true, true, false, false, Profile.BUREAU));
        customPollService.sendEmail(pollId, new PollService.PollEmailPayload("Relance du bureau"));
        customPollService.sendEmail(pollId, new PollService.PollEmailPayload("Seconde relance du bureau"));
        assertEquals(3, bccLists.size());
        when(current.current()).thenReturn(new CurrentUser("alice", "Alice", true, false, false, false, Profile.MEMBRE));
        bccLists.subList(1, 3).clear();

        // Mail de test : uniquement à l'adresse personnelle de la personne connectée, réservé au bureau
        assertThrows(IllegalArgumentException.class, () -> customPollService.sendTestEmail(pollId, null));
        jdbc.update("DELETE FROM app_users WHERE username = 'alice'");
        jdbc.update("INSERT INTO app_users (username, display_name, external_email) VALUES ('alice', 'Alice', 'alice@perso.example')");
        assertEquals("alice@perso.example", customPollService.sendTestEmail(pollId, new PollService.PollEmailPayload("Essai")).sentTo());
        assertEquals(1, tests.size());
        assertTrue(tests.get(0).startsWith("alice@perso.example | [Test] [Asso Sondage] "), tests.get(0));
        assertTrue(tests.get(0).contains("Essai"));
        assertEquals(1, bccLists.size(), "le test n'est pas envoyé aux membres");
        mvc.perform(post("/api/polls/" + pollId + "/email/test").with(membre("alice")).with(csrf()))
                .andExpect(status().isForbidden());

        // Stocks : ordre choisi par glisser-déposer
        JsonNode stockList = json.readTree(mvc.perform(get("/api/stocks").with(membre("alice")))
                .andReturn().getResponse().getContentAsString());
        long lastId = stockList.get(stockList.size() - 1).get("id").asLong();
        StringBuilder ids = new StringBuilder(String.valueOf(lastId));
        for (int i = 0; i < stockList.size() - 1; i++) {
            ids.append(',').append(stockList.get(i).get("id").asLong());
        }
        JsonNode reordered = json.readTree(mvc.perform(put("/api/stocks/order").with(membre("alice")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[" + ids + "]}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(lastId, reordered.get(0).get("id").asLong());
        assertEquals(1, reordered.get(0).get("displayOrder").asInt());
    }
}
