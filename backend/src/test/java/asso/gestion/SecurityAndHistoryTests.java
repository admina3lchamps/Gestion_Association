package asso.gestion;

import asso.gestion.member.MemberIdentity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import asso.gestion.model.AssociationEvent;
import asso.gestion.model.Member;
import asso.gestion.model.Season;
import asso.gestion.model.PlanningTask;
import asso.gestion.repository.AssociationEventRepository;
import asso.gestion.repository.MemberRepository;
import asso.gestion.repository.PlanningTaskRepository;
import asso.gestion.repository.SeasonRepository;
import asso.gestion.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Règles d'accès par rôle (SecurityConfig), profils de visualisation, historique des modifications et annulation. */
@SpringBootTest(properties = "asso.sharepoint-url=https://association.sharepoint.example/")
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class SecurityAndHistoryTests {

    @Autowired private MockMvc mvc;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;
    @Autowired private ObjectMapper json;
    @Autowired private PlanningTaskRepository taskRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private AssociationEventRepository eventRepository;
    @Autowired private SeasonRepository seasonRepository;

    /** Session créée il y a `hours` heures. */
    private static MockHttpSession sessionAged(int hours) {
        long created = System.currentTimeMillis() - java.time.Duration.ofHours(hours).toMillis();
        return new MockHttpSession() {
            @Override
            public long getCreationTime() {
                return created;
            }
        };
    }

    @Test
    void sessionOlderThanTheMaximumIsClosed() throws Exception {
        // 24 heures au plus (asso.security.session-max-hours) : la session est fermée avant toute lecture de l'identité,
        // la personne repasse par Microsoft et ses rôles sont relus
        MockHttpSession recent = sessionAged(23);
        mvc.perform(get("/api/settings").session(recent).with(membre())).andExpect(status().isOk());
        assertFalse(recent.isInvalid());
        MockHttpSession old = sessionAged(25);
        mvc.perform(get("/api/settings").session(old));
        assertTrue(old.isInvalid(), "session de plus de 24 heures fermée");
        // Sans session (application Android en arrière-plan) : rien n'est créé
        assertNull(mvc.perform(get("/api/device/notifications")).andReturn().getRequest().getSession(false));
    }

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

    private static RequestPostProcessor invite() {
        return user("invite").roles();
    }

    @Test
    void accessRulesFollowMicrosoft365Groups() throws Exception {
        mvc.perform(get("/api/dashboard")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/dashboard").with(invite())).andExpect(status().isForbidden());
        mvc.perform(get("/api/dashboard").with(membre())).andExpect(status().isOk());

        String event = json.writeValueAsString(Map.of("name", "AG", "dateJ", "2026-09-19", "globalResponsible", "Patrice"));
        mvc.perform(put("/api/events/1").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(event))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/members").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Nouveau\"}"))
                .andExpect(status().isForbidden());
        // Administratif : un membre peut créer une entrée, mais pas en supprimer
        mvc.perform(post("/api/admin-accounts").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"X\"}"))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/admin-accounts/1").with(membre()).with(csrf()))
                .andExpect(status().isForbidden());

        mvc.perform(put("/api/events/1").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(event))
                .andExpect(status().isOk());
        assertEquals("2026-09-19", eventRepository.findById(1L).orElseThrow().getDateJ().toString());

        // Sans jeton CSRF, toute modification est refusée
        mvc.perform(put("/api/events/1").with(bureau()).contentType(MediaType.APPLICATION_JSON).content(event))
                .andExpect(status().isForbidden());

    }

    @Test
    void installableAppFilesAreReadableWithoutSession() throws Exception {
        // Le navigateur charge le manifeste sans cookie : il ne doit pas être redirigé vers la connexion Microsoft
        for (String path : java.util.List.of("/manifest.webmanifest", "/icons/icon-512.png", "/sw.js", "/offline.html")) {
            mvc.perform(get(path)).andExpect(status().isOk())
                    // Politique de sécurité du contenu : aucun script en ligne ni venant d'un autre site
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .string("Content-Security-Policy", org.hamcrest.Matchers.containsString("script-src 'self';")));
        }
        mvc.perform(get("/api/dashboard")).andExpect(status().isUnauthorized());
    }

    @Test
    void loginIsDelegatedToMicrosoftWithTenantHint() throws Exception {
        // Navigateur non connecté : redirection directe vers la connexion Microsoft (pas de formulaire local)
        mvc.perform(get("/").accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection())
                // Adresse relative depuis Spring Security 7 ; le serveur réel la complète (security/RedirectionsTests)
                .andExpect(redirectedUrl("/oauth2/authorization/azure"));
        String location = mvc.perform(get("/oauth2/authorization/azure"))
                .andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getRedirectedUrl();
        assertNotNull(location);
        assertTrue(location.contains("domain_hint=association.example"), location);
        // Preuve PKCE (security/ProofKeyTests) : le reste de la demande est celui d'avant
        assertTrue(location.contains("&code_challenge_method=S256"), location);
        assertTrue(location.contains("&code_challenge="), location);
        assertTrue(location.startsWith("https://login.example.test/authorize?response_type=code&client_id=test-client&scope=openid"), location);
        assertTrue(location.contains("&redirect_uri=http://localhost/login/oauth2/code/azure&nonce="), location);
    }

    @Test
    void memberCanEditTaskAndUndoIt() throws Exception {
        PlanningTask original = taskRepository.findById(1L).orElseThrow();
        String originalStatus = original.getStatus();
        String originalResponsible = original.getResponsible();

        updateTask(1L, "En cours", "Monique", membre());
        assertEquals("En cours", taskRepository.findById(1L).orElseThrow().getStatus());

        // Historique réservé aux administrateurs
        mvc.perform(get("/api/changes").with(membre())).andExpect(status().isForbidden());
        mvc.perform(get("/api/changes").with(bureau())).andExpect(status().isForbidden());

        JsonNode last = lastChange(admin());
        assertTrue(last.get("label").asText().startsWith("Modification de la tâche"));
        assertEquals("membre", last.get("username").asText());
        assertFalse(last.get("requiresBureau").asBoolean());

        mvc.perform(post("/api/changes/" + last.get("id").asLong() + "/undo").with(membre()).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/changes/" + last.get("id").asLong() + "/undo").with(admin()).with(csrf()))
                .andExpect(status().isOk());
        PlanningTask restored = taskRepository.findById(1L).orElseThrow();
        assertEquals(originalStatus, restored.getStatus());
        assertEquals(originalResponsible, restored.getResponsible());

        // Une modification ne peut être annulée qu'une fois
        mvc.perform(post("/api/changes/" + last.get("id").asLong() + "/undo").with(admin()).with(csrf()))
                .andExpect(status().isConflict());

        // L'annulation est elle-même annulable
        JsonNode undoEntry = lastChange(admin());
        assertEquals(last.get("id").asLong(), undoEntry.get("revertOfId").asLong());
        mvc.perform(post("/api/changes/" + undoEntry.get("id").asLong() + "/undo").with(admin()).with(csrf()))
                .andExpect(status().isOk());
        assertEquals("En cours", taskRepository.findById(1L).orElseThrow().getStatus());
    }

    @Test
    void undoDetectsLaterChangesUnlessForced() throws Exception {
        updateTask(2L, "En cours", "Monique", membre());
        long first = lastChange(admin()).get("id").asLong();
        updateTask(2L, "Fait", "Grégory", membre());

        mvc.perform(post("/api/changes/" + first + "/undo").with(admin()).with(csrf()))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/changes/" + first + "/undo").param("force", "true").with(admin()).with(csrf()))
                .andExpect(status().isOk());
    }

    /**
     * Retrait d'un participant supplémentaire : au bureau, et annulable en entier. Un membre, lui, ne se retire plus par
     * cette route (ses tâches repasseraient à « À définir ») : voir {@code member.MemberRulesTests}.
     */
    @Test
    void removingAParticipantIsBureauOnlyAndFullyUndoable() throws Exception {
        Member capucine = memberRepository.findBySeasonIdAndNameIgnoreCase(1L, "Capucine").orElseThrow();
        Member member = memberRepository.findBySeasonIdOrderByDisplayOrderAscIdAsc(1L).stream()
                .filter(m -> "MEMBRE".equals(m.getCategory()) && !m.getId().equals(capucine.getId())).findFirst().orElseThrow();
        mvc.perform(delete("/api/members/" + member.getId()).with(bureau()).with(csrf())).andExpect(status().isBadRequest());
        assertTrue(memberRepository.findById(member.getId()).isPresent());
        jdbcTemplate.update("UPDATE members SET category = 'BENEVOLE' WHERE id = ?", capucine.getId());
        jdbcTemplate.update("UPDATE planning_tasks SET responsible = 'Capucine' WHERE id IN (3, 40)");
        jdbcTemplate.update("DELETE FROM member_attendances WHERE member_id = ?", capucine.getId());
        jdbcTemplate.update("INSERT INTO member_attendances (member_id, event_id, status) VALUES (?, 4, 'Présent')", capucine.getId());
        jdbcTemplate.update("INSERT INTO member_attendances (member_id, event_id, status) VALUES (?, 5, 'Absent')", capucine.getId());
        long tasksBefore = taskRepository.findAll().stream().filter(t -> "Capucine".equals(t.getResponsible())).count();
        long attendancesBefore = attendancesOf(capucine.getId());
        assertTrue(tasksBefore == 2 && attendancesBefore == 2);

        mvc.perform(delete("/api/members/" + capucine.getId()).with(membre()).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/members/" + capucine.getId()).with(bureau()).with(csrf()))
                .andExpect(status().isNoContent());
        assertTrue(memberRepository.findById(capucine.getId()).isEmpty());

        JsonNode change = lastChange(admin());
        assertTrue(change.get("requiresBureau").asBoolean());

        // Seuls les administrateurs annulent une modification
        mvc.perform(post("/api/changes/" + change.get("id").asLong() + "/undo").with(bureau()).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/changes/" + change.get("id").asLong() + "/undo").with(admin()).with(csrf()))
                .andExpect(status().isOk());

        assertEquals("Capucine", memberRepository.findById(capucine.getId()).orElseThrow().getName());
        assertEquals(tasksBefore, taskRepository.findAll().stream().filter(t -> "Capucine".equals(t.getResponsible())).count());
        assertEquals(attendancesBefore, attendancesOf(capucine.getId()));
    }

    private long attendancesOf(long memberId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM member_attendances WHERE member_id = ?", Long.class, memberId);
    }

    /**
     * Le nom enregistré avec le lien d'un compte (lu par la version précédente) suit le renommage du membre relié — par
     * son identifiant de personne —, son annulation et son rétablissement.
     */
    @Test
    void undoingAMemberRenameAlsoRestoresTheAccountLink() throws Exception {
        long season = dashboard(null).get("season").get("id").asLong();
        List<Member> members = memberRepository.findBySeasonIdOrderByDisplayOrderAscIdAsc(season);
        Member member = members.get(0);
        String oldName = member.getName();
        String otherName = members.get(1).getName();
        long person = MemberIdentity.personOf(member);
        long otherPerson = MemberIdentity.personOf(members.get(1));
        jdbcTemplate.update("INSERT INTO user_member_links (username, member_name, person_id, admin_confirmed) VALUES ('compte', ?, ?, TRUE)",
                oldName, person);
        jdbcTemplate.update("INSERT INTO user_member_links (username, member_name, person_id, admin_confirmed) VALUES ('autre', ?, ?, TRUE)",
                otherName, otherPerson);

        mvc.perform(put("/api/members/" + member.getId()).with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Renommé Test\"}"))
                .andExpect(status().isOk());
        assertEquals("Renommé Test", memberLink("compte"));

        // Annulation : le membre retrouve son nom, et le compte reste relié à lui
        long rename = lastChange(admin()).get("id").asLong();
        mvc.perform(post("/api/changes/" + rename + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        assertEquals(oldName, memberRepository.findById(member.getId()).orElseThrow().getName());
        assertEquals(oldName, memberLink("compte"));
        assertEquals(otherName, memberLink("autre"));

        // L'annulation annulée : le nouveau nom revient, le lien aussi
        long undo = lastChange(admin()).get("id").asLong();
        mvc.perform(post("/api/changes/" + undo + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        assertEquals("Renommé Test", memberRepository.findById(member.getId()).orElseThrow().getName());
        assertEquals("Renommé Test", memberLink("compte"));

        // Un compte relié entre-temps à quelqu'un d'autre n'est pas touché
        jdbcTemplate.update("UPDATE user_member_links SET member_name = ?, person_id = ? WHERE username = 'compte'", otherName, otherPerson);
        long redo = lastChange(admin()).get("id").asLong();
        mvc.perform(post("/api/changes/" + redo + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        assertEquals(oldName, memberRepository.findById(member.getId()).orElseThrow().getName());
        assertEquals(otherName, memberLink("compte"));
        assertEquals(otherName, memberLink("autre"));

        // Annulation forcée d'un renommage ancien, dont le nom a été repris depuis par un autre membre : le lien qui
        // désigne cet autre membre n'est pas touché
        renameMember(member.getId(), "Nom repris");
        long first = lastChange(admin()).get("id").asLong();
        renameMember(member.getId(), "Nom suivant");
        renameMember(members.get(1).getId(), "Nom repris");
        assertEquals("Nom repris", memberLink("autre"));
        mvc.perform(post("/api/changes/" + first + "/undo").with(admin()).with(csrf())).andExpect(status().isConflict());
        mvc.perform(post("/api/changes/" + first + "/undo").param("force", "true").with(admin()).with(csrf()))
                .andExpect(status().isOk());
        assertEquals(oldName, memberRepository.findById(member.getId()).orElseThrow().getName());
        assertEquals("Nom repris", memberLink("autre"));
    }

    private void renameMember(long id, String name) throws Exception {
        mvc.perform(put("/api/members/" + id).with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isOk());
    }

    private String memberLink(String username) {
        return jdbcTemplate.queryForObject("SELECT member_name FROM user_member_links WHERE username = ?", String.class, username);
    }

    @Test
    void tasksAreSortedByTaskDateAndEventsByDateJ() throws Exception {
        JsonNode dashboard = dashboard(null);
        List<String> eventDates = new ArrayList<>();
        dashboard.get("events").forEach(e -> eventDates.add(e.get("dateJ").asText()));
        assertEquals(eventDates.stream().sorted().toList(), eventDates, "Activités triées par date J");
        assertTasksSortedWithinEvents(dashboard);

        // Une nouvelle tâche s'insère à sa date, pas à la fin de l'activité
        String body = json.writeValueAsString(Map.of("eventId", 1, "description", "Nouvelle tâche test",
                "offsetValue", -2, "offsetUnit", "semaines", "status", "À faire", "responsible", "À définir"));
        mvc.perform(post("/api/tasks").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        JsonNode after = dashboard(null);
        assertTasksSortedWithinEvents(after);
        List<String> agTasks = new ArrayList<>();
        after.get("tasks").forEach(t -> { if (t.get("eventId").asLong() == 1) agTasks.add(t.get("description").asText()); });
        assertNotEquals("Nouvelle tâche test", agTasks.get(agTasks.size() - 1));
    }

    @Test
    void sharepointLinkComesFromConfigurationAndThresholdsAreEditableByAdminsOnly() throws Exception {
        String body = mvc.perform(get("/api/settings").with(membre()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        // Lien de la configuration (ORG_SHAREPOINT_URL) ; sans lui ni site des documents, aucun lien : SharePointLinkTests
        assertEquals("https://association.sharepoint.example/", json.readTree(body).get("sharepointUrl").asText());

        // Le lien SharePoint n'est pas modifiable dans l'application (configuration asso.sharepoint-url)
        String update = "{\"sharepointUrl\":\"https://association.sharepoint.example/sites/association\"}";
        mvc.perform(put("/api/settings").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isOk());
        body = mvc.perform(get("/api/settings").with(bureau()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertEquals("https://association.sharepoint.example/", json.readTree(body).get("sharepointUrl").asText());
        // Seuils par défaut inchangés par une modification partielle
        assertEquals(75, json.readTree(body).get("membersWarnPct").asInt());
        assertEquals(50, json.readTree(body).get("membersAlertPct").asInt());
        assertEquals(85, json.readTree(body).get("fdfWarnPct").asInt());
        assertEquals(75, json.readTree(body).get("fdfAlertPct").asInt());

        // Seuils de présence : bornes 0-100 et seuil rouge <= seuil orange
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"membersWarnPct\":40,\"membersAlertPct\":60}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/settings").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fdfWarnPct\":90}"))
                .andExpect(status().isForbidden());
        body = mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"membersWarnPct\":70,\"membersAlertPct\":40,\"fdfWarnPct\":90,\"fdfAlertPct\":80}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertEquals(80, json.readTree(body).get("fdfAlertPct").asInt());
        assertEquals("https://association.sharepoint.example/", json.readTree(body).get("sharepointUrl").asText());

        // Apparence par défaut (administrateurs), valeurs contrôlées : densité et fermeture des fenêtres (smartphone)
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"uiDensity\":\"serré\"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/settings").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"uiDensity\":\"comfort\"}")).andExpect(status().isForbidden());
        body = mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"uiUserChoice\":true}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(json.readTree(body).get("uiUserChoice").asBoolean());
        assertEquals("compact", json.readTree(body).get("uiDensity").asText());
        assertEquals("both", json.readTree(body).get("uiCloseMode").asText());
        body = mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"uiDensity\":\"comfort\",\"uiCloseMode\":\"swipe\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertEquals("comfort", json.readTree(body).get("uiDensity").asText());
        assertEquals("swipe", json.readTree(body).get("uiCloseMode").asText());
        assertEquals(100, json.readTree(body).get("uiFontScale").asInt(), "taille du texte par défaut");
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"uiFontScale\":95}")).andExpect(status().isBadRequest());
        body = mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"uiFontScale\":120}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertEquals(120, json.readTree(body).get("uiFontScale").asInt());
        assertEquals("top", json.readTree(body).get("uiDetailNav").asText());
        assertFalse(json.readTree(body).get("uiDetailSwipe").asBoolean());
        body = mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"uiDetailNav\":\"none\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertEquals("none", json.readTree(body).get("uiDetailNav").asText());
        body = mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"uiDetailNav\":\"sides\",\"uiDetailSwipe\":true}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertEquals("sides", json.readTree(body).get("uiDetailNav").asText());
        assertTrue(json.readTree(body).get("uiDetailSwipe").asBoolean());

        assertEquals(80, json.readTree(body).get("fdfAlertPct").asInt());
    }

    @Test
    void nextSeasonCopiesActivitiesWithResetAndKeepsPreviousYear() throws Exception {
        long taskCount = taskRepository.count();
        // Une tâche annulée repart, comme les autres, à « À faire » dans la saison suivante
        jdbcTemplate.update("UPDATE planning_tasks SET status = 'Annulé' WHERE id = (SELECT MIN(id) FROM planning_tasks WHERE dayjtask = FALSE)");
        // Préparation de la saison suivante : administrateurs uniquement
        mvc.perform(post("/api/seasons/next").with(membre()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/seasons/next").with(bureau()).with(csrf())).andExpect(status().isForbidden());
        String created = mvc.perform(post("/api/seasons/next").with(admin()).with(csrf()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode season = json.readTree(created);
        assertEquals("2027–2028", season.get("label").asText());
        long newSeasonId = season.get("id").asLong();

        JsonNode next = dashboard(newSeasonId);
        assertEquals(13, next.get("events").size());
        assertEquals(taskCount, next.get("tasks").size());
        assertEquals(24, next.get("memberMatrix").get("rows").size());
        assertEquals("2027-08-01", next.get("season").get("startDate").asText());
        next.get("tasks").forEach(t -> {
            // La tâche Jour J n'a pas de statut : elle reste « Fait »
            assertEquals(t.get("dayJTask").asBoolean() ? "Fait" : "À faire", t.get("status").asText());
            assertTrue(List.of("À définir", "All").contains(t.get("responsible").asText()));
        });
        next.get("memberMatrix").get("rows").forEach(r -> r.get("attendances").forEach(a -> assertEquals("", a.asText())));
        // Dates J décalées d'un an en conservant le jour de la semaine
        for (AssociationEvent old : eventRepository.findBySeasonIdOrderByDateJAscDisplayOrderAscIdAsc(1L)) {
            AssociationEvent copy = eventRepository.findBySeasonIdOrderByDateJAscDisplayOrderAscIdAsc(newSeasonId).stream()
                    .filter(e -> e.getName().equals(old.getName())).findFirst().orElseThrow();
            assertEquals(old.getDateJ().getDayOfWeek(), copy.getDateJ().getDayOfWeek());
            assertTrue(Math.abs(copy.getDateJ().toEpochDay() - old.getDateJ().plusYears(1).toEpochDay()) <= 3);
        }

        // L'année précédente reste intacte et consultable
        JsonNode previous = dashboard(1L);
        assertEquals("2026–2027", previous.get("season").get("label").asText());
        assertTrue(previous.get("tasks").findValuesAsString("status").contains("Fait"));
        assertTrue(previous.get("tasks").findValuesAsString("status").contains("Annulé"));

        // La création de saison est annulable (bureau)
        long changeId = lastChange(admin()).get("id").asLong();
        mvc.perform(post("/api/changes/" + changeId + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        assertTrue(seasonRepository.findById(newSeasonId).isEmpty());
        assertEquals(taskCount, taskRepository.count());
    }

    @Test
    void finishedSeasonIsReadOnly() throws Exception {
        Season old = seasonRepository.save(new Season(2020));
        AssociationEvent ev = new AssociationEvent("Ancienne fête", LocalDate.of(2021, 4, 10), "", "#FFFFFF", "#000000",
                "À définir", 1, true);
        ev.setSeasonId(old.getId());
        ev = eventRepository.save(ev);

        String body = json.writeValueAsString(Map.of("eventId", ev.getId(), "description", "Tâche",
                "offsetValue", 0, "offsetUnit", "jours"));
        mvc.perform(post("/api/tasks").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict());
        assertFalse(dashboard(old.getId()).get("season").get("editable").asBoolean());
        assertEquals(DayOfWeek.SATURDAY, ev.getDateJ().getDayOfWeek());
    }

    @Test
    void adminCanViewApplicationAsBureauOrMember() throws Exception {
        MockHttpSession session = new MockHttpSession();
        // Connexion OIDC simulée d'un administrateur, enregistrée dans la session
        mvc.perform(get("/api/me").session(session).with(oidcLogin()
                        .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                        .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                                new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY))))
                .andExpect(status().isOk());
        String body = mvc.perform(post("/api/me/view-as").session(session).with(oidcLogin()
                        .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                        .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                                new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"profile\":\"MEMBRE\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode me = json.readTree(body);
        assertEquals("MEMBRE", me.get("profile").asText());
        assertFalse(me.get("bureau").asBoolean());
        assertTrue(me.get("adminAccount").asBoolean());

        // Les droits effectifs sont ceux d'un membre (session conservée, sans réauthentification)
        mvc.perform(get("/api/dashboard").session(session)).andExpect(status().isOk());
        mvc.perform(get("/api/changes").session(session)).andExpect(status().isForbidden());
        mvc.perform(post("/api/seasons/next").session(session).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/admin-accounts/1").session(session).with(csrf())).andExpect(status().isForbidden());

        // Vue « bureau » : historique toujours masqué
        mvc.perform(post("/api/me/view-as").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"profile\":\"BUREAU\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/changes").session(session)).andExpect(status().isForbidden());

        // Retour au profil administrateur
        mvc.perform(post("/api/me/view-as").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"profile\":\"ADMIN\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/changes").session(session)).andExpect(status().isOk());

        // Un membre du bureau ne peut pas changer de profil
        mvc.perform(post("/api/me/view-as").with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"profile\":\"ADMIN\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminCanViewApplicationAsASpecificPersonReadOnly() throws Exception {
        // Compte ayant déjà ouvert l'application
        mvc.perform(get("/api/me").with(oidcLogin()
                .idToken(t -> t.claim("preferred_username", "patrice@association.example").claim("name", "Patrice D."))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE")))).andExpect(status().isOk());

        MockHttpSession session = new MockHttpSession();
        var adminLogin = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        mvc.perform(get("/api/me").session(session).with(adminLogin)).andExpect(status().isOk());
        JsonNode users = json.readTree(mvc.perform(get("/api/me/view-as/users").session(session).with(adminLogin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertTrue(users.toString().contains("patrice@association.example"), users.toString());
        mvc.perform(get("/api/me/view-as/users").with(bureau())).andExpect(status().isForbidden());

        JsonNode me = json.readTree(mvc.perform(post("/api/me/view-as").session(session).with(adminLogin).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"profile\":\"MEMBRE\",\"username\":\"patrice@association.example\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("patrice@association.example", me.get("username").asText());
        assertEquals("Patrice D.", me.get("displayName").asText());
        assertEquals("MEMBRE", me.get("profile").asText());
        assertEquals("Patrice D.", me.get("viewAsUser").get("displayName").asText());

        // Consultation comme cette personne (ses tâches), aucune modification possible en son nom
        mvc.perform(get("/api/me/tasks").session(session)).andExpect(status().isOk());
        mvc.perform(put("/api/me/appearance").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"device\":\"desktop\",\"appearance\":{}}"))
                .andExpect(status().isForbidden())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.message").value(org.hamcrest.Matchers.containsString("consultation seule")));
        // Adresse encodée (« %61 » = « a ») : même chemin pour Spring MVC, donc consultation seule aussi
        mvc.perform(put(java.net.URI.create("/%61pi/me/appearance")).session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"device\":\"desktop\",\"appearance\":{}}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/me").session(session)).andExpect(status().isOk());
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM app_users WHERE username = 'admin@association.example'", Integer.class));

        // Retour à la vue Admin : identité et modifications de l'administrateur
        me = json.readTree(mvc.perform(post("/api/me/view-as").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"profile\":\"ADMIN\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("admin@association.example", me.get("username").asText());
        assertTrue(me.get("viewAsUser").isNull());
        mvc.perform(delete("/api/me/avatar").session(session).with(csrf())).andExpect(status().isOk());
    }

    @Test
    void failedMicrosoftLoginShowsAnExplanationInsteadOfInvalidCredentials() throws Exception {
        MockHttpSession session = new MockHttpSession();
        // Connexion commencée dans un autre onglet ou expirée : nouvel essai automatique, puis page d'explication
        mvc.perform(get("/login/oauth2/code/azure").session(session).param("code", "x").param("state", "y"))
                .andExpect(status().is3xxRedirection())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl("/oauth2/authorization/azure"));
        mvc.perform(get("/login/oauth2/code/azure").session(session).param("code", "x").param("state", "y"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl(
                        "/connexion-erreur?code=authorization_request_not_found"));
        mvc.perform(get("/connexion-erreur").param("code", "authorization_request_not_found"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(org.hamcrest.Matchers.containsString("Choisir un autre compte")));
        // « Choisir un autre compte » : liste des comptes Microsoft
        mvc.perform(get("/oauth2/authorization/azure").param("choix-compte", ""))
                .andExpect(status().is3xxRedirection())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Location", org.hamcrest.Matchers.containsString("prompt=select_account")));
    }

    private JsonNode dashboard(Long seasonId) throws Exception {
        var request = get("/api/dashboard").with(membre());
        if (seasonId != null) {
            request = request.param("seasonId", String.valueOf(seasonId));
        }
        return json.readTree(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private static void assertTasksSortedWithinEvents(JsonNode dashboard) {
        Map<Long, String> lastDateByEvent = new java.util.HashMap<>();
        dashboard.get("tasks").forEach(t -> {
            long eventId = t.get("eventId").asLong();
            String date = t.get("taskDate").asText();
            String previous = lastDateByEvent.put(eventId, date);
            assertTrue(previous == null || previous.compareTo(date) <= 0,
                    "Tâches non triées par date dans l'activité " + eventId + " : " + previous + " > " + date);
        });
    }

    private void updateTask(long id, String status, String responsible, RequestPostProcessor who) throws Exception {
        PlanningTask t = taskRepository.findById(id).orElseThrow();
        String body = json.writeValueAsString(Map.of(
                "eventId", t.getEvent().getId(),
                "description", t.getDescription(),
                "offsetValue", t.getOffsetValue(),
                "offsetUnit", t.getOffsetUnit(),
                "status", status,
                "responsible", responsible));
        mvc.perform(put("/api/tasks/" + id).with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
    }

    private JsonNode lastChange(RequestPostProcessor who) throws Exception {
        String body = mvc.perform(get("/api/changes").param("limit", "1").with(who))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body).get(0);
    }
}
