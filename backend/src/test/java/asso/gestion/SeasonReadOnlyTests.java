package asso.gestion;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import asso.gestion.attachment.SampleFiles;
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
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Une saison terminée est en consultation seule : chaque route d'écriture qui touche une donnée rattachée à une saison
 * (activités, tâches et leurs commentaires, membres, présences, adhérents et cotisations, composition du bureau, Gym,
 * comptes rendus, sondages, verrous d'édition) est refusée par le serveur pour un membre, le bureau et un
 * administrateur, sans rien changer en base. La saison en cours reste modifiable, et les opérations des
 * administrateurs (saison suivante, annulation depuis l'Historique, import d'une sauvegarde, suppression d'une saison)
 * continuent de fonctionner.
 * <p>
 * La saison de départ est remplie par l'API tant qu'elle est en cours, puis datée de l'an dernier ; « Préparer la
 * saison suivante » crée alors la saison en cours, comme le ferait un administrateur à la rentrée.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(SeasonReadOnlyTests.MailConfig.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class SeasonReadOnlyTests {

    /** E-mails qui seraient partis (aucun envoi réel pendant les tests). */
    static class Recorder implements MailSender {
        final List<String> sent = new CopyOnWriteArrayList<>();

        @Override
        public void send(String to, String subject, String html) {
            sent.add(to + " | " + subject);
        }

        @Override
        public void sendToMany(List<String> bcc, String subject, String html, String replyTo, List<Attachment> attachments) {
            sent.add(bcc + " | " + subject);
        }
    }

    @TestConfiguration
    static class MailConfig {
        @Bean
        @Primary
        Recorder seasonMailRecorder() {
            return new Recorder();
        }
    }

    /** Tables dont chaque ligne appartient à une saison (directement ou par son activité, son participant, son sondage). */
    private static final List<String> SEASON_TABLES = List.of("seasons", "association_events", "planning_tasks", "comments", "task_attachments",
            "members", "member_attendances", "adherents", "gym_participants", "gym_payments", "gym_sessions",
            "gym_ledger_entries", "cr_links", "polls", "poll_options", "poll_votes");

    private static final int MEMBRE = 0;
    private static final int BUREAU = 1;
    private static final int ADMIN = 2;
    private static final List<String> ROLE_NAMES = List.of("membre", "bureau", "administrateur");

    /** Écriture tentée sur la saison terminée ; {@code minRole} : rôle exigé par SecurityConfig (en dessous : 403). */
    private record Attempt(String label, int minRole, Supplier<AbstractMockHttpServletRequestBuilder<?>> request) {}

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private Recorder mails;

    private long past;
    private long current;
    private long pastEvent;
    private long pastTask;
    private long pastMember;
    private long pastOtherMember;
    private long pastComment;
    private long pastAttachment;
    private long pastAdherent;
    private long pastParticipant;
    private long pastPayment;
    private long pastSession;
    private long pastCr;
    private long pastPoll;
    private long pastOption;
    private long currentEvent;
    private long currentTask;
    private long currentMember;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").authorities(
                new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
    }

    private static RequestPostProcessor as(int role) {
        return role == MEMBRE ? membre() : role == BUREAU ? bureau() : admin();
    }

    @Test
    void finishedSeasonRefusesEveryWriteForEveryRole() throws Exception {
        fillSeasonThenFinishIt();
        assertFalse(dashboard(past).get("season").get("editable").asBoolean(), "la saison précédente est terminée");
        assertTrue(dashboard(current).get("season").get("editable").asBoolean());
        assertTrue(dashboard(null).get("season").get("current").asBoolean(), "la saison affichée par défaut est celle en cours");
        assertEquals(current, dashboard(null).get("season").get("id").asLong());

        // Tous les écarts sont relevés avant de conclure : la liste complète des trous, pas seulement le premier
        List<String> holes = new ArrayList<>();
        String before = snapshot();
        int history = history();
        for (Attempt attempt : attempts()) {
            // Sans connexion : 401, avant toute autre vérification
            mvc.perform(attempt.request().get().with(csrf())).andExpect(status().isUnauthorized());
            for (int role = MEMBRE; role <= ADMIN; role++) {
                String who = attempt.label() + " (" + ROLE_NAMES.get(role) + ")";
                MvcResult result = mvc.perform(attempt.request().get().with(as(role)).with(csrf())).andReturn();
                int code = result.getResponse().getStatus();
                String response = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
                if (role < attempt.minRole()) {
                    if (code != 403) {
                        holes.add(who + " : 403 attendu (rôle insuffisant), reçu " + code);
                    }
                } else if (code != 409) {
                    holes.add(who + " : 409 attendu (saison terminée), reçu " + code + " " + response);
                } else {
                    String message = json.readTree(response).path("message").asText();
                    if (!message.contains("est terminée") || !message.contains("consultation seule")) {
                        holes.add(who + " : message inattendu « " + message + " »");
                    }
                }
                String after = snapshot();
                if (!before.equals(after) || history != history()) {
                    holes.add(who + " : la base ou l'Historique ont changé");
                    before = after;
                    history = history();
                }
                for (JsonNode lock : json.readTree(mvc.perform(get("/api/locks").with(membre())).andReturn().getResponse().getContentAsString())) {
                    holes.add(who + " : un verrou d'édition a été posé");
                    mvc.perform(delete("/api/locks/" + lock.get("type").asText() + "/" + lock.get("id").asLong()).with(as(role)).with(csrf()));
                }
            }
        }
        assertEquals(List.of(), holes, "écritures acceptées sur une saison terminée");
        // (les 403 répétés du simple membre déclenchent, eux, l'alerte de sûreté « Refus répétés » : elle est attendue)
        assertEquals(List.of(), mails.sent.stream().filter(m -> m.contains("Sondage")).toList(),
                "aucun e-mail envoyé pour un sondage d'une saison terminée");

        // D'une saison à l'autre : une tâche ou une présence ne passe pas la frontière (400, rien ne change)
        for (int role = MEMBRE; role <= ADMIN; role++) {
            mvc.perform(put("/api/tasks/" + currentTask).with(as(role)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"eventId\":" + pastEvent + ",\"responsible\":\"À définir\"}")).andExpect(status().isBadRequest());
            mvc.perform(put("/api/attendances").with(as(role)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"memberId\":" + currentMember + ",\"eventId\":" + pastEvent + ",\"status\":\"Présent\"}"))
                    .andExpect(status().isBadRequest());
            mvc.perform(put("/api/attendances").with(as(role)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"memberId\":" + pastMember + ",\"eventId\":" + currentEvent + ",\"status\":\"Présent\"}"))
                    .andExpect(status().isBadRequest());
            assertEquals(before, snapshot(), "d'une saison à l'autre (" + ROLE_NAMES.get(role) + ")");
        }

        // Administrateur en « Vue : Membre » : les droits d'un membre, et la saison terminée reste en consultation seule
        MockHttpSession session = new MockHttpSession();
        mvc.perform(get("/api/me").session(session).with(oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY))))
                .andExpect(status().isOk());
        mvc.perform(post("/api/me/view-as").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"MEMBRE\"}")).andExpect(status().isOk());
        mvc.perform(put("/api/events/" + pastEvent).session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Renommé\"}")).andExpect(status().isForbidden());
        mvc.perform(put("/api/tasks/" + pastTask).session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"Fait\",\"responsible\":\"À définir\"}")).andExpect(status().isConflict());
        // « Vue comme une personne » : toute écriture est refusée, quelle que soit la saison
        mvc.perform(post("/api/me/view-as").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"MEMBRE\",\"username\":\"claire\"}")).andExpect(status().isOk());
        mvc.perform(put("/api/tasks/" + pastTask).session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"Fait\",\"responsible\":\"À définir\"}")).andExpect(status().isForbidden());
        assertEquals(before, snapshot(), "« Vue comme »");
    }

    @Test
    void currentSeasonStaysWritableAndAdministratorOperationsStillWork() throws Exception {
        fillSeasonThenFinishIt();
        String pastBefore = snapshot(past);

        // --- La saison en cours reste modifiable (membre, puis bureau) ---
        ok(post("/api/tasks").with(membre()), "{\"eventId\":" + currentEvent + ",\"description\":\"Nouvelle tâche\"}");
        ok(put("/api/tasks/" + currentTask).with(membre()), "{\"status\":\"En cours\",\"responsible\":\"À définir\"}");
        ok(post("/api/comments").with(membre()), "{\"targetType\":\"TASK\",\"targetId\":" + currentTask + ",\"body\":\"C'est parti\"}");
        ok(put("/api/attendances").with(membre()),
                "{\"memberId\":" + currentMember + ",\"eventId\":" + currentEvent + ",\"status\":\"Présent\"}");
        ok(put("/api/locks/task/" + currentTask).with(membre()), null);
        ok(put("/api/locks/event/" + currentEvent).with(bureau()), null);
        mvc.perform(delete("/api/locks/task/" + currentTask).with(membre()).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(delete("/api/locks/event/" + currentEvent).with(bureau()).with(csrf())).andExpect(status().isNoContent());
        JsonNode poll = ok(post("/api/polls").with(membre()),
                "{\"title\":\"Date du loto\",\"pollType\":\"CHOICE\",\"options\":[{\"label\":\"A\"},{\"label\":\"B\"}]}");
        ok(post("/api/polls/" + poll.get("id").asLong() + "/vote").with(membre()),
                "{\"optionId\":" + poll.get("options").get(0).get("id").asLong() + ",\"voteValue\":\"YES\"}");
        ok(post("/api/polls/" + poll.get("id").asLong() + "/email").with(membre()), "{\"message\":\"Merci de voter\"}");
        assertEquals(1, mails.sent.stream().filter(m -> m.contains("Sondage] Date du loto")).count(),
                "l'e-mail d'un sondage de la saison en cours part toujours");
        ok(post("/api/events").with(bureau()), "{\"name\":\"Loto de printemps\"}");
        ok(put("/api/events/" + currentEvent).with(bureau()), "{\"name\":\"Activité renommée\",\"globalResponsible\":\"À définir\"}");
        ok(post("/api/members").with(bureau()), "{\"name\":\"Nouvelle bénévole\",\"category\":\"BENEVOLE\"}");
        JsonNode adherent = ok(post("/api/adherents").with(bureau()), "{\"lastName\":\"Petit\",\"firstName\":\"Luc\"}");
        ok(put("/api/adherents/" + adherent.get("id").asLong() + "/fee").with(bureau()), "{\"paid\":true}");
        ok(post("/api/adherents/import").with(bureau()), "{\"adherents\":[{\"lastName\":\"Roux\",\"firstName\":\"Anne\"}]}");
        ok(post("/api/gym/participants").with(bureau()), "{\"lastName\":\"Blanc\",\"firstName\":\"Zoé\"}");
        ok(post("/api/gym/sessions").with(bureau()), "{\"sessionDate\":\"" + LocalDate.now() + "\",\"label\":\"Séance\"}");
        ok(post("/api/cr-links").with(bureau()), "{\"title\":\"CR de rentrée\",\"url\":\"https://exemple.test/rentree\"}");
        // Sans saison dans la demande, tout est allé dans la saison en cours
        assertEquals(current, jdbc.queryForObject("SELECT season_id FROM association_events WHERE name = 'Loto de printemps'", Long.class));
        assertEquals(current, jdbc.queryForObject("SELECT season_id FROM members WHERE name = 'Nouvelle bénévole'", Long.class));
        assertEquals(current, jdbc.queryForObject("SELECT season_id FROM adherents WHERE last_name = 'Roux'", Long.class));
        assertEquals(current, jdbc.queryForObject("SELECT season_id FROM gym_participants WHERE last_name = 'Blanc'", Long.class));
        assertEquals(current, jdbc.queryForObject("SELECT season_id FROM cr_links WHERE title = 'CR de rentrée'", Long.class));
        assertEquals(current, jdbc.queryForObject("SELECT season_id FROM polls WHERE title = 'Date du loto'", Long.class));

        // Écritures qui retrouvent une ligne par son NOM : « Préparer la saison suivante » a recopié membres, adhérents
        // et participants, la saison en cours porte donc les mêmes noms que la saison terminée
        String namesake = jdbc.queryForObject("SELECT MIN(m.name) FROM members m WHERE m.season_id = ? AND EXISTS "
                + "(SELECT 1 FROM planning_tasks t JOIN association_events e ON e.id = t.event_id "
                + "WHERE e.season_id = m.season_id AND LOWER(t.responsible) = LOWER(m.name))", String.class, past);
        assertNotNull(namesake, "un membre de la saison terminée y est responsable d'au moins une tâche");
        long currentNamesake = jdbc.queryForObject("SELECT id FROM members WHERE season_id = ? AND name = ?", Long.class, current, namesake);
        ok(put("/api/members/" + currentNamesake).with(bureau()), "{\"name\":\"" + namesake + " (renommé)\"}");
        // Le bureau ne retire plus un membre (member.MemberRulesTests)
        mvc.perform(delete("/api/members/" + currentNamesake).with(bureau()).with(csrf())).andExpect(status().isBadRequest());
        JsonNode imported = ok(post("/api/adherents/import").with(bureau()),
                "{\"adherents\":[{\"lastName\":\"Durand\",\"firstName\":\"Léa\",\"comment\":\"Import de la rentrée\"}]}");
        assertEquals(1, imported.get("updated").asInt(), "l'import complète l'adhérente recopiée dans la saison en cours");
        JsonNode gymImport = ok(multipart("/api/gym/import").file(new MockMultipartFile("file", "gym.csv", "text/csv",
                "Nom;Prénom;Total payé;Mode PMT\nDURAND;Léa;40;CHQ\n".getBytes(StandardCharsets.UTF_8))).with(bureau()), null);
        assertEquals(1, gymImport.get("updated").asInt(), "l'import complète la participante recopiée dans la saison en cours");
        assertEquals(1, gymImport.get("payments").asInt());

        // « À faire » est commun à toutes les saisons : une action peut citer une activité d'une saison terminée
        ok(post("/api/todos").with(membre()), "{\"title\":\"Rendre la sono\",\"eventId\":" + pastEvent + "}");
        assertEquals(pastBefore, snapshot(past), "aucune de ces écritures n'a touché la saison terminée");

        // --- Historique (administrateurs) : annuler une modification faite quand la saison était en cours ---
        long feeChange = jdbc.queryForObject("SELECT MAX(id) FROM change_log WHERE label LIKE 'Adhérents : cotisation de%Durand%'", Long.class);
        mvc.perform(post("/api/changes/" + feeChange + "/undo").with(bureau()).with(csrf())).andExpect(status().isForbidden());
        assertTrue(jdbc.queryForObject("SELECT fee_paid FROM adherents WHERE id = ?", Boolean.class, pastAdherent));
        mvc.perform(post("/api/changes/" + feeChange + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        assertFalse(jdbc.queryForObject("SELECT fee_paid FROM adherents WHERE id = ?", Boolean.class, pastAdherent),
                "l'annulation d'un administrateur s'applique aussi à une saison terminée");
        // … et l'annulation s'annule : la saison terminée retrouve exactement son état
        long undo = jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class);
        mvc.perform(post("/api/changes/" + undo + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        assertEquals(pastBefore, snapshot(past));

        // --- Sauvegarde (administrateurs) : l'import remplace tout, saisons terminées comprises ---
        mvc.perform(post("/api/backup/export").with(bureau()).with(csrf())).andExpect(status().isForbidden());
        String file = mvc.perform(post("/api/backup/export").with(admin()).with(csrf())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String all = snapshot();
        jdbc.update("UPDATE adherents SET comment = 'modifié après la sauvegarde' WHERE id = ?", pastAdherent);
        mvc.perform(post("/api/backup/import").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(file))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(file))
                .andExpect(status().isOk());
        assertEquals(all, snapshot(), "l'import rétablit la saison terminée telle qu'elle était dans le fichier");
        assertFalse(dashboard(past).get("season").get("editable").asBoolean());

        // --- Saison suivante (administrateurs) : elle se prépare sans rien changer aux précédentes ---
        JsonNode next = json.readTree(mvc.perform(post("/api/seasons/next").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertTrue(next.get("editable").asBoolean() && next.get("latest").asBoolean());
        assertEquals(pastBefore, snapshot(past));
        assertTrue(dashboard(current).get("season").get("editable").asBoolean(), "la saison en cours reste modifiable");
        assertFalse(dashboard(past).get("season").get("editable").asBoolean());

        // --- Suppression d'une saison terminée (administrateurs, nom à saisir), annulable depuis l'Historique ---
        String label = jdbc.queryForObject("SELECT start_year FROM seasons WHERE id = ?", Integer.class, past) + "-"
                + (jdbc.queryForObject("SELECT start_year FROM seasons WHERE id = ?", Integer.class, past) + 1);
        mvc.perform(delete("/api/seasons/" + past).param("confirm", label).with(bureau()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/seasons/" + past).param("confirm", label).with(admin()).with(csrf())).andExpect(status().isOk());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM association_events WHERE season_id = ?", Integer.class, past));
        long deletion = jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class);
        mvc.perform(post("/api/changes/" + deletion + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        assertEquals(pastBefore, snapshot(past), "la saison supprimée par erreur revient entière");
    }

    // ------------------------------------------------------------------------------------------------

    /** Toutes les écritures tentées sur la saison terminée, avec des demandes valides (seule la saison les fait refuser). */
    private List<Attempt> attempts() {
        List<Attempt> list = new ArrayList<>();
        String p = String.valueOf(past);

        // Activités (bureau)
        list.add(new Attempt("activité : ajout (saison dans l'adresse)", BUREAU,
                () -> body(post("/api/events").param("seasonId", p), "{\"name\":\"Fête ajoutée\"}")));
        list.add(new Attempt("activité : ajout (saison dans la fiche)", BUREAU,
                () -> body(post("/api/events"), "{\"name\":\"Fête ajoutée\",\"seasonId\":" + p + "}")));
        list.add(new Attempt("activité : ajout depuis un modèle", BUREAU,
                () -> body(post("/api/events").param("seasonId", p).param("template", "evenement"), "{\"name\":\"Fête modèle\"}")));
        list.add(new Attempt("activité : duplication", BUREAU, () -> post("/api/events/" + pastEvent + "/duplicate")));
        list.add(new Attempt("activité : modification", BUREAU,
                () -> body(put("/api/events/" + pastEvent), "{\"name\":\"Renommée\",\"globalResponsible\":\"Justine\",\"dateJ\":\"2030-01-01\"}")));
        list.add(new Attempt("activité : seuils de présence", ADMIN,
                () -> body(put("/api/events/" + pastEvent + "/presence-thresholds"), "{\"presenceWarnPct\":80,\"presenceAlertPct\":60}")));
        list.add(new Attempt("activité : suppression", BUREAU, () -> delete("/api/events/" + pastEvent)));

        // Tâches et commentaires (membres)
        list.add(new Attempt("tâche : ajout", MEMBRE,
                () -> body(post("/api/tasks"), "{\"eventId\":" + pastEvent + ",\"description\":\"Tâche ajoutée\",\"comment\":\"Avec un commentaire\"}")));
        list.add(new Attempt("tâche : statut, responsable et date", MEMBRE,
                () -> body(put("/api/tasks/" + pastTask), "{\"status\":\"Fait\",\"responsible\":\"Justine\",\"fixedDate\":\"2030-01-01\"}")));
        list.add(new Attempt("tâche : déplacement vers la saison en cours", MEMBRE,
                () -> body(put("/api/tasks/" + pastTask), "{\"eventId\":" + currentEvent + ",\"responsible\":\"À définir\"}")));
        list.add(new Attempt("tâche : suppression", MEMBRE, () -> delete("/api/tasks/" + pastTask)));
        list.add(new Attempt("commentaire d'une tâche : ajout", MEMBRE,
                () -> body(post("/api/comments"), "{\"targetType\":\"TASK\",\"targetId\":" + pastTask + ",\"body\":\"Après coup\"}")));
        list.add(new Attempt("commentaire d'une tâche : modification", MEMBRE,
                () -> body(put("/api/comments/" + pastComment), "{\"body\":\"Récrit\"}")));
        list.add(new Attempt("commentaire d'une tâche : suppression", MEMBRE, () -> delete("/api/comments/" + pastComment)));
        list.add(new Attempt("pièce jointe d'une tâche : ajout", MEMBRE, () -> multipart("/api/tasks/" + pastTask + "/attachments")
                .file(new MockMultipartFile("file", "devis.pdf", "application/pdf", SampleFiles.pdf()))));
        list.add(new Attempt("pièce jointe d'une tâche : retrait", MEMBRE,
                () -> delete("/api/tasks/" + pastTask + "/attachments/" + pastAttachment)));

        // Membres (bureau) et présences (membres)
        list.add(new Attempt("membre : ajout", BUREAU,
                () -> body(post("/api/members").param("seasonId", p), "{\"name\":\"Ajouté\"}")));
        list.add(new Attempt("membre : ajout (saison dans la fiche)", BUREAU,
                () -> body(post("/api/members"), "{\"name\":\"Ajouté\",\"seasonId\":" + p + "}")));
        list.add(new Attempt("membre : modification", BUREAU,
                () -> body(put("/api/members/" + pastMember), "{\"name\":\"Renommé\",\"category\":\"BENEVOLE\"}")));
        list.add(new Attempt("membre : retrait", BUREAU, () -> delete("/api/members/" + pastMember)));
        // Administration › Comptes, « Membres » (administrateurs) : un membre d'une saison terminée ne se touche plus
        list.add(new Attempt("membre : désactivation", ADMIN,
                () -> body(put("/api/admin/members/" + pastMember + "/inactive"), "{\"inactive\":true}")));
        list.add(new Attempt("membre : réactivation", ADMIN,
                () -> body(put("/api/admin/members/" + pastMember + "/inactive"), "{\"inactive\":false}")));
        list.add(new Attempt("membre : transfert de sa charge", ADMIN,
                () -> body(post("/api/admin/members/" + pastMember + "/transfer"), "{\"toMemberId\":" + pastOtherMember + "}")));
        list.add(new Attempt("membre : remplacement", ADMIN,
                () -> body(post("/api/admin/members/" + pastMember + "/replace"), "{\"name\":\"Nouvel arrivant\"}")));
        list.add(new Attempt("membre : suppression", ADMIN, () -> delete("/api/admin/members/" + pastMember)));
        list.add(new Attempt("membre : entrée au bureau", ADMIN,
                () -> body(put("/api/admin/members/" + pastMember + "/bureau"), "{\"bureau\":true,\"function\":\"Trésorière\"}")));
        list.add(new Attempt("membre : sortie du bureau", ADMIN,
                () -> body(put("/api/admin/members/" + pastMember + "/bureau"), "{\"bureau\":false,\"function\":null}")));
        list.add(new Attempt("présence", MEMBRE, () -> body(put("/api/attendances"),
                "{\"memberId\":" + pastMember + ",\"eventId\":" + pastEvent + ",\"status\":\"Absent\"}")));

        // Adhérents et cotisations (bureau), composition du bureau (administrateurs)
        list.add(new Attempt("adhérent : ajout", BUREAU,
                () -> body(post("/api/adherents"), "{\"seasonId\":" + p + ",\"lastName\":\"Masson\"}")));
        list.add(new Attempt("adhérents : import d'un fichier", BUREAU, () -> body(post("/api/adherents/import"),
                "{\"seasonId\":" + p + ",\"adherents\":[{\"lastName\":\"Durand\",\"firstName\":\"Léa\",\"feePaid\":false},{\"lastName\":\"Masson\"}]}")));
        list.add(new Attempt("adhérent : modification", BUREAU,
                () -> body(put("/api/adherents/" + pastAdherent), "{\"lastName\":\"Durand\",\"firstName\":\"Léa\",\"comment\":\"Modifiée\"}")));
        list.add(new Attempt("adhérent : cotisation", BUREAU,
                () -> body(put("/api/adherents/" + pastAdherent + "/fee"), "{\"paid\":false}")));
        list.add(new Attempt("adhérent : composition du bureau", ADMIN,
                () -> body(put("/api/adherents/" + pastAdherent + "/bureau"), "{\"member\":true,\"function\":\"Trésorière\"}")));
        list.add(new Attempt("adhérent : suppression", BUREAU, () -> delete("/api/adherents/" + pastAdherent)));

        // Gym (bureau)
        list.add(new Attempt("Gym : ajout d'un participant", BUREAU,
                () -> body(post("/api/gym/participants"), "{\"seasonId\":" + p + ",\"lastName\":\"Blanc\",\"firstName\":\"Zoé\"}")));
        list.add(new Attempt("Gym : modification d'un participant", BUREAU,
                () -> body(put("/api/gym/participants/" + pastParticipant), "{\"lastName\":\"Durand\",\"firstName\":\"Léa\",\"feeDue\":10}")));
        list.add(new Attempt("Gym : suppression d'un participant", BUREAU, () -> delete("/api/gym/participants/" + pastParticipant)));
        list.add(new Attempt("Gym : paiement", BUREAU,
                () -> body(post("/api/gym/participants/" + pastParticipant + "/payments"), "{\"amount\":20,\"mode\":\"ESPECES\"}")));
        list.add(new Attempt("Gym : suppression d'un paiement", BUREAU, () -> delete("/api/gym/payments/" + pastPayment)));
        list.add(new Attempt("Gym : ajout d'une séance", BUREAU,
                () -> body(post("/api/gym/sessions"), "{\"seasonId\":" + p + ",\"sessionDate\":\"2026-09-22\",\"label\":\"Séance\"}")));
        list.add(new Attempt("Gym : série de séances", BUREAU,
                () -> body(post("/api/gym/sessions/series"), "{\"seasonId\":" + p + ",\"from\":\"2026-10-06\",\"to\":\"2026-10-27\"}")));
        list.add(new Attempt("Gym : modification d'une séance", BUREAU,
                () -> body(put("/api/gym/sessions/" + pastSession), "{\"sessionDate\":\"2026-09-15\",\"label\":\"Séance\",\"cancelled\":true}")));
        list.add(new Attempt("Gym : suppression d'une séance", BUREAU, () -> delete("/api/gym/sessions/" + pastSession)));
        list.add(new Attempt("Gym : import d'un fichier", BUREAU, () -> multipart("/api/gym/import")
                .file(new MockMultipartFile("file", "gym.csv", "text/csv",
                        "Nom;Prénom;Total payé;Mode PMT\nBLANC;Zoé;80;CHQ\nDURAND;Léa;40;CHQ\n".getBytes(StandardCharsets.UTF_8)))
                .param("seasonId", p)));

        // Comptes rendus (bureau)
        list.add(new Attempt("compte rendu : ajout", BUREAU,
                () -> body(post("/api/cr-links").param("seasonId", p), "{\"title\":\"CR ajouté\",\"url\":\"https://exemple.test/cr2\"}")));
        list.add(new Attempt("compte rendu : modification", BUREAU,
                () -> body(put("/api/cr-links/" + pastCr), "{\"title\":\"CR récrit\",\"url\":\"https://exemple.test/cr3\"}")));
        list.add(new Attempt("compte rendu : suppression", BUREAU, () -> delete("/api/cr-links/" + pastCr)));

        // Sondages (membres ; « membre » est l'auteur du sondage)
        list.add(new Attempt("sondage : création", MEMBRE, () -> body(post("/api/polls").param("seasonId", p),
                "{\"title\":\"Après coup\",\"pollType\":\"CHOICE\",\"options\":[{\"label\":\"A\"},{\"label\":\"B\"}]}")));
        list.add(new Attempt("sondage : modification", MEMBRE,
                () -> body(put("/api/polls/" + pastPoll), "{\"title\":\"Récrit\",\"newOptions\":[{\"label\":\"C\"}]}")));
        list.add(new Attempt("sondage : vote", MEMBRE,
                () -> body(post("/api/polls/" + pastPoll + "/vote"), "{\"optionId\":" + pastOption + ",\"voteValue\":\"NO\"}")));
        list.add(new Attempt("sondage : clôture", MEMBRE, () -> body(put("/api/polls/" + pastPoll + "/status"), "{\"closed\":true}")));
        list.add(new Attempt("sondage : envoi par e-mail", MEMBRE,
                () -> body(post("/api/polls/" + pastPoll + "/email"), "{\"message\":\"Votez !\"}")));
        list.add(new Attempt("sondage : e-mail de test", BUREAU,
                () -> body(post("/api/polls/" + pastPoll + "/email/test"), "{\"message\":\"Essai\"}")));
        list.add(new Attempt("sondage : suppression", MEMBRE, () -> delete("/api/polls/" + pastPoll)));

        // Verrous d'édition : ouvrir une fiche « pour la modifier »
        list.add(new Attempt("verrou d'une tâche", MEMBRE, () -> put("/api/locks/task/" + pastTask)));
        list.add(new Attempt("verrou d'un membre", MEMBRE, () -> put("/api/locks/member/" + pastMember)));
        list.add(new Attempt("verrou d'une activité", BUREAU, () -> put("/api/locks/event/" + pastEvent)));
        list.add(new Attempt("verrou d'un adhérent", BUREAU, () -> put("/api/locks/adherent/" + pastAdherent)));
        return list;
    }

    /**
     * Remplit la saison de départ par l'API (elle est alors modifiable), la date de l'an dernier, puis prépare la saison
     * suivante : la saison de départ devient « terminée », la nouvelle est la saison en cours.
     */
    private void fillSeasonThenFinishIt() throws Exception {
        past = jdbc.queryForObject("SELECT id FROM seasons", Long.class);
        pastEvent = jdbc.queryForObject("SELECT MIN(id) FROM association_events WHERE season_id = ?", Long.class, past);
        pastTask = jdbc.queryForObject("SELECT MIN(id) FROM planning_tasks WHERE event_id = ?", Long.class, pastEvent);
        pastMember = jdbc.queryForObject("SELECT MIN(id) FROM members WHERE season_id = ?", Long.class, past);
        pastOtherMember = jdbc.queryForObject("SELECT MAX(id) FROM members WHERE season_id = ? AND category = 'MEMBRE'", Long.class, past);
        // Destinataires des e-mails de sondage, et adresse personnelle du bureau pour l'e-mail de test
        jdbc.update("DELETE FROM app_users WHERE username IN ('claire', 'bureau', 'admin')");
        jdbc.update("INSERT INTO app_users (username, display_name, external_email) VALUES ('claire', 'Claire', 'claire@courriel.example'), "
                + "('bureau', 'Bureau', 'bureau@courriel.example'), ('admin', 'Admin', 'admin@courriel.example')");

        ok(post("/api/comments").with(membre()), "{\"targetType\":\"TASK\",\"targetId\":" + pastTask + ",\"body\":\"Commentaire d'époque\"}");
        pastComment = jdbc.queryForObject("SELECT id FROM comments WHERE task_id = ?", Long.class, pastTask);
        jdbc.update("INSERT INTO task_attachments (task_id, item_id, file_name, content_type, file_size) "
                + "VALUES (?, 'fichier-ancien', 'Devis.pdf', 'application/pdf', 10)", pastTask);
        pastAttachment = jdbc.queryForObject("SELECT id FROM task_attachments WHERE task_id = ?", Long.class, pastTask);
        ok(put("/api/attendances").with(membre()), "{\"memberId\":" + pastMember + ",\"eventId\":" + pastEvent + ",\"status\":\"Présent\"}");
        pastAdherent = ok(post("/api/adherents").with(bureau()), "{\"lastName\":\"Durand\",\"firstName\":\"Léa\"}").get("id").asLong();
        ok(put("/api/adherents/" + pastAdherent + "/fee").with(bureau()), "{\"paid\":true}");
        ok(post("/api/gym/participants").with(bureau()), "{\"lastName\":\"Durand\",\"firstName\":\"Léa\",\"feeDue\":80}");
        pastParticipant = jdbc.queryForObject("SELECT id FROM gym_participants", Long.class);
        ok(post("/api/gym/participants/" + pastParticipant + "/payments").with(bureau()), "{\"amount\":80,\"mode\":\"CHEQUE\"}");
        pastPayment = jdbc.queryForObject("SELECT id FROM gym_payments", Long.class);
        ok(post("/api/gym/sessions").with(bureau()), "{\"sessionDate\":\"2026-09-15\",\"label\":\"Séance\"}");
        pastSession = jdbc.queryForObject("SELECT id FROM gym_sessions", Long.class);
        pastCr = ok(post("/api/cr-links").with(bureau()), "{\"title\":\"CR de l'AG\",\"url\":\"https://exemple.test/cr\"}").get("id").asLong();
        JsonNode poll = ok(post("/api/polls").with(membre()),
                "{\"title\":\"Date de l'AG\",\"pollType\":\"CHOICE\",\"options\":[{\"label\":\"A\"},{\"label\":\"B\"}]}");
        pastPoll = poll.get("id").asLong();
        pastOption = poll.get("options").get(0).get("id").asLong();
        ok(post("/api/polls/" + pastPoll + "/vote").with(membre()), "{\"optionId\":" + pastOption + ",\"voteValue\":\"YES\"}");

        // La saison de départ devient celle de l'an dernier (août → juillet), donc terminée
        LocalDate today = LocalDate.now();
        int currentStart = today.getMonthValue() >= 8 ? today.getYear() : today.getYear() - 1;
        jdbc.update("UPDATE seasons SET start_year = ? WHERE id = ?", currentStart - 1, past);
        // Seule saison de la base : elle reste modifiable tant que la suivante n'est pas préparée
        assertTrue(dashboard(past).get("season").get("editable").asBoolean(), "la saison la plus récente reste modifiable");
        mvc.perform(post("/api/seasons/next").with(bureau()).with(csrf())).andExpect(status().isForbidden());
        JsonNode next = json.readTree(mvc.perform(post("/api/seasons/next").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(currentStart, next.get("startYear").asInt());
        current = next.get("id").asLong();
        currentEvent = jdbc.queryForObject("SELECT MIN(id) FROM association_events WHERE season_id = ?", Long.class, current);
        currentTask = jdbc.queryForObject("SELECT MIN(id) FROM planning_tasks WHERE event_id = ?", Long.class, currentEvent);
        currentMember = jdbc.queryForObject("SELECT MIN(id) FROM members WHERE season_id = ?", Long.class, current);
    }

    private static AbstractMockHttpServletRequestBuilder<?> body(AbstractMockHttpServletRequestBuilder<?> request, String content) {
        return request.contentType(MediaType.APPLICATION_JSON).content(content);
    }

    /** Écriture attendue réussie (200) ; rend la réponse. */
    private JsonNode ok(AbstractMockHttpServletRequestBuilder<?> request, String content) throws Exception {
        AbstractMockHttpServletRequestBuilder<?> r = content == null ? request : body(request, content);
        String response = mvc.perform(r.with(csrf())).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(response.isEmpty() ? "null" : response);
    }

    private JsonNode dashboard(Long seasonId) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/dashboard").with(membre());
        if (seasonId != null) {
            request = request.param("seasonId", String.valueOf(seasonId));
        }
        return json.readTree(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    /** Contenu de toutes les tables rattachées à une saison. */
    private String snapshot() {
        Map<String, Object> content = new LinkedHashMap<>();
        for (String table : SEASON_TABLES) {
            content.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        }
        return content.toString();
    }

    /** Nombre d'entrées de l'Historique : une écriture refusée n'en ajoute aucune. */
    private int history() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM change_log", Integer.class);
    }

    /** Contenu d'une saison : ses lignes dans chaque table rattachée à une saison. */
    private String snapshot(long season) {
        String events = "(SELECT id FROM association_events WHERE season_id = " + season + ")";
        String tasks = "(SELECT id FROM planning_tasks WHERE event_id IN " + events + ")";
        String participants = "(SELECT id FROM gym_participants WHERE season_id = " + season + ")";
        String polls = "(SELECT id FROM polls WHERE season_id = " + season + ")";
        Map<String, String> filters = new LinkedHashMap<>();
        filters.put("seasons", "id = " + season);
        for (String table : List.of("association_events", "members", "adherents", "gym_participants", "gym_sessions",
                "gym_ledger_entries", "cr_links", "polls")) {
            filters.put(table, "season_id = " + season);
        }
        filters.put("planning_tasks", "event_id IN " + events);
        filters.put("comments", "task_id IN " + tasks);
        filters.put("task_attachments", "task_id IN " + tasks);
        filters.put("member_attendances", "event_id IN " + events);
        filters.put("gym_payments", "participant_id IN " + participants);
        filters.put("poll_options", "poll_id IN " + polls);
        filters.put("poll_votes", "option_id IN (SELECT id FROM poll_options WHERE poll_id IN " + polls + ")");
        Map<String, Object> content = new LinkedHashMap<>();
        filters.forEach((table, where) -> content.put(table, jdbc.queryForList("SELECT * FROM " + table + " WHERE " + where + " ORDER BY id")));
        return content.toString();
    }
}
