package asso.gestion;

import asso.gestion.security.AuthController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Tâches créées avec un événement, duplication, mode lecture seule et image du compte. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class EventTemplatesAndAccountTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private AuthController auth;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    private List<String> tasksOf(long eventId) {
        return jdbc.queryForList("SELECT description || '|' || offset_value || ' ' || offset_unit || '|' || responsible "
                + "FROM planning_tasks WHERE event_id = ? ORDER BY display_order, id", String.class, eventId);
    }

    private long createEvent(String name, String template) throws Exception {
        return json.readTree(mvc.perform(post("/api/events" + (template == null ? "" : "?template=" + template)).with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + name + "\",\"dateJ\":\"2027-03-06\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
    }

    @Test
    void newEventsGetTemplateTasksAndCanBeDuplicated() throws Exception {
        long reunion = createEvent("Réunion de bureau", null);
        assertEquals(List.of("Réservation salle|-5 semaines|À définir", "★ JOUR J - Réunion de bureau|0 jours|All",
                "Compte rendu|1 semaines|À définir"), tasksOf(reunion));

        long tombola = createEvent("Tombola", null);
        List<String> tombolaTasks = tasksOf(tombola);
        assertEquals(11, tombolaTasks.size());
        assertTrue(tombolaTasks.contains("★ JOUR J - Tombola|0 jours|All"));
        assertTrue(tombolaTasks.contains("Déposer chèques à la banque|2 semaines|À définir"));
        assertEquals(0, tasksOf(createEvent("Divers", "aucun")).size());
        mvc.perform(post("/api/events?template=xyz").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"X\"}")).andExpect(status().isBadRequest());

        // Duplication : copie des tâches (statut « À faire », qu'elles soient faites ou annulées), Jour J renommé ; réservée au bureau
        jdbc.update("UPDATE planning_tasks SET status = CASE WHEN MOD(id, 2) = 0 THEN 'Annulé' ELSE 'Fait' END WHERE event_id = ?", tombola);
        assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM planning_tasks WHERE event_id = ? AND status = 'Annulé' AND dayjtask = FALSE",
                Integer.class, tombola) > 0);
        mvc.perform(post("/api/events/" + tombola + "/duplicate").with(membre()).with(csrf())).andExpect(status().isForbidden());
        JsonNode copy = json.readTree(mvc.perform(post("/api/events/" + tombola + "/duplicate").with(bureau()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("Tombola (copie)", copy.get("name").asText());
        // Seconde duplication : le nom « Tombola (copie) » est pris
        JsonNode second = json.readTree(mvc.perform(post("/api/events/" + tombola + "/duplicate").with(bureau()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("Tombola (copie 2)", second.get("name").asText());
        mvc.perform(delete("/api/events/" + second.get("id").asLong()).with(bureau()).with(csrf())).andExpect(status().is2xxSuccessful());
        List<String> copied = tasksOf(copy.get("id").asLong());
        assertEquals(11, copied.size());
        assertTrue(copied.contains("★ JOUR J - Tombola (copie)|0 jours|All"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM planning_tasks WHERE event_id = ? AND status <> 'À faire' AND dayjtask = FALSE",
                Integer.class, copy.get("id").asLong()));
    }

    @Test
    void readOnlyModeBlocksChangesExceptForAdmins() throws Exception {
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"readOnlyMode\":true}")).andExpect(status().isOk()).andExpect(jsonPath("$.readOnlyMode").value(true));
        mvc.perform(post("/api/todos").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"x\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("lecture seule")));
        mvc.perform(post("/api/events").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Y\"}")).andExpect(status().isForbidden());
        // Adresse encodée (« %61 » = « a ») : même chemin pour Spring MVC, donc même blocage
        mvc.perform(post(java.net.URI.create("/%61pi/todos")).with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"x\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("lecture seule")));
        mvc.perform(post("/api/todos").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"x\"}")).andExpect(status().isOk());
        // Préférences personnelles toujours modifiables
        mvc.perform(put("/api/me/avatar").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"image\":\"data:image/png;base64,iVBORw0KGgo=\"}")).andExpect(status().isOk());
    }

    @Test
    void accountProfileAndAvatar() throws Exception {
        mvc.perform(get("/api/version").with(membre())).andExpect(status().isOk()).andExpect(jsonPath("$.version").exists())
                .andExpect(jsonPath("$.environment").value("prod"));
        mvc.perform(put("/api/me/avatar").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"image\":\"javascript:alert(1)\"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/me/avatar").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"image\":\"data:image/jpeg;base64,/9j/4AAQ\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.avatar").value("data:image/jpeg;base64,/9j/4AAQ"))
                .andExpect(jsonPath("$.role").value("Membre"));
        mvc.perform(delete("/api/me/avatar").with(membre()).with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.avatar").doesNotExist());
    }

    @Test
    void removalStartedBeforeASwitchCannotForgetTheNewlyActiveAccount() throws Exception {
        var session = new MockHttpSession();
        var phone = mvc.perform(get("/api/me").session(session).with(admin())).andExpect(status().isOk())
                .andReturn().getResponse().getCookie("ORG_ACCOUNTS");
        mvc.perform(get("/api/me").session(session).cookie(phone).with(membre())).andExpect(status().isOk());
        mvc.perform(get("/api/me").session(session).cookie(phone).with(admin())).andExpect(status().isOk());

        // Un onglet a déjà passé le contrôle des droits quand l'autre termine sa bascule.
        var pending = new MockHttpServletRequest();
        pending.setSession(session);
        pending.setCookies(phone);
        var previous = (SecurityContext) session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        mvc.perform(post("/api/me/accounts/switch").session(session).cookie(phone).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.username").value("membre"));
        try {
            SecurityContextHolder.setContext(previous);
            assertThrows(IllegalArgumentException.class,
                    () -> auth.removeAccount(new AuthController.RemoveAccountPayload("membre", "admin"), pending));
        } finally {
            SecurityContextHolder.clearContext();
        }
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM device_accounts", Integer.class));
    }

    @Test
    void removalFromAStaleTabDoesNotActAsAnotherAdministrator() throws Exception {
        var phone = mvc.perform(get("/api/me").with(membre())).andExpect(status().isOk())
                .andReturn().getResponse().getCookie("ORG_ACCOUNTS");
        var session = new MockHttpSession();
        mvc.perform(get("/api/me").session(session).cookie(phone).with(admin())).andExpect(status().isOk());
        mvc.perform(get("/api/me").session(session).cookie(phone).with(user("autre").roles("MEMBRE", "BUREAU", "ADMIN")))
                .andExpect(status().isOk());
        mvc.perform(post("/api/me/accounts/switch").session(session).cookie(phone).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"admin\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.username").value("admin"));

        // Dans l'onglet resté sur « autre », le retrait n'est envoyé qu'après la bascule.
        mvc.perform(post("/api/me/accounts/remove").session(session).cookie(phone).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"membre\",\"currentUsername\":\"autre\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/me").session(session).cookie(phone)).andExpect(jsonPath("$.accounts.length()").value(3))
                .andExpect(jsonPath("$.accounts[0].username").value("membre"));
    }

    @Test
    void aMemberCanDisconnectAnotherAccountWithoutLeavingTheirOwn() throws Exception {
        var session = new MockHttpSession();
        var phone = mvc.perform(get("/api/me").session(session).with(admin())).andExpect(status().isOk())
                .andReturn().getResponse().getCookie("ORG_ACCOUNTS");
        mvc.perform(get("/api/me").session(session).cookie(phone).with(membre()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accounts.length()").value(2));

        String remove = "/api/me/accounts/remove";
        String target = "{\"username\":\"admin\",\"currentUsername\":\"membre\"}";
        mvc.perform(post(remove).session(session).cookie(phone).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(target))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].username").value("membre")).andExpect(jsonPath("$[0].current").value(true));
        mvc.perform(post("/api/me/accounts/switch").session(session).cookie(phone).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"admin\"}")).andExpect(status().isBadRequest());
        mvc.perform(post(remove).session(session).cookie(phone).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"membre\",\"currentUsername\":\"membre\"}")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/me").session(session).cookie(phone)).andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("membre")).andExpect(jsonPath("$.admin").value(false))
                .andExpect(jsonPath("$.accounts.length()").value(1));
    }

    @Test
    void forgettingAnotherAccountRequiresMembershipOnTheSameDevice() throws Exception {
        var session = new MockHttpSession();
        var phone = mvc.perform(get("/api/me").session(session).with(admin())).andExpect(status().isOk())
                .andReturn().getResponse().getCookie("ORG_ACCOUNTS");
        var other = mvc.perform(get("/api/me").with(membre())).andExpect(status().isOk())
                .andReturn().getResponse().getCookie("ORG_ACCOUNTS");
        mvc.perform(get("/api/me").session(session).cookie(phone).with(membre())).andExpect(status().isOk());
        mvc.perform(get("/api/me").session(session).cookie(phone).with(admin())).andExpect(status().isOk());

        String remove = "/api/me/accounts/remove";
        String target = "{\"username\":\" MEMBRE \"}";
        mvc.perform(post(remove).cookie(phone).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(target))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(remove).cookie(phone).with(admin()).contentType(MediaType.APPLICATION_JSON).content(target))
                .andExpect(status().isForbidden());
        for (var who : List.of(user("admin").roles(), bureau(), user("autre").roles("MEMBRE", "BUREAU", "ADMIN"))) {
            mvc.perform(post(remove).cookie(phone).with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(target))
                    .andExpect(status().isForbidden());
        }
        // L'administrateur n'est pas encore mémorisé sur l'autre appareil.
        mvc.perform(post(remove).cookie(other).with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(target))
                .andExpect(status().isForbidden());
        for (String username : List.of(" ADMIN ", "", "absent")) {
            mvc.perform(post(remove).cookie(phone).with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"username\":\"" + username + "\"}")).andExpect(status().isBadRequest());
        }
        mvc.perform(post(remove).session(session).cookie(phone).with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(target))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].username").value("admin")).andExpect(jsonPath("$[0].current").value(true));
        mvc.perform(post("/api/me/accounts/switch").session(session).cookie(phone).with(admin()).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(target)).andExpect(status().isBadRequest());

        // Sur l'autre appareil, le membre était le premier compte. Seul l'administrateur a ouvert la nouvelle session.
        var newSession = new MockHttpSession();
        mvc.perform(get("/api/me").session(newSession).cookie(other).with(admin()))
                .andExpect(jsonPath("$.accounts.length()").value(2))
                .andExpect(jsonPath("$.accounts[0].username").value("membre"));
        mvc.perform(post(remove).session(newSession).cookie(other).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"membre\",\"currentUsername\":\"admin\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].username").value("admin")).andExpect(jsonPath("$[0].current").value(true));
        mvc.perform(get("/api/me").session(newSession).cookie(other)).andExpect(jsonPath("$.accounts.length()").value(1));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM app_users WHERE username = 'membre'", Integer.class));

        // Reconnexion dans une autre session : l'ancienne ne dispose plus de la bascule immédiate.
        mvc.perform(get("/api/me").cookie(phone).with(membre())).andExpect(status().isOk());
        mvc.perform(post("/api/me/accounts/switch").session(session).cookie(phone).with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(target))
                .andExpect(status().isOk()).andExpect(jsonPath("$.redirect").exists());
    }

    @Test
    void deviceSwitchesOnlyBetweenAccountsAuthenticatedInTheSessionOtherwiseGoesBackToMicrosoft() throws Exception {
        var session = new org.springframework.mock.web.MockHttpSession();
        var moniqueLogin = org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin()
                .idToken(t -> t.claim("preferred_username", "monique@association.example").claim("name", "Monique"))
                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_MEMBRE"));
        var adminLogin = org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_MEMBRE"),
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_BUREAU"),
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"),
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("ADMIN_ACCOUNT"));

        // 1. Premier compte ouvert sur l'appareil : cookie HttpOnly déposé (empreinte seule en base)
        var firstRes = mvc.perform(get("/api/me").session(session).with(moniqueLogin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accounts.length()").value(1))
                .andExpect(jsonPath("$.accounts[0].username").value("monique@association.example"))
                .andExpect(jsonPath("$.accounts[0].current").value(true))
                .andReturn().getResponse();
        jakarta.servlet.http.Cookie cookie = firstRes.getCookie("ORG_ACCOUNTS");
        assertNotNull(cookie);
        assertTrue(cookie.isHttpOnly());
        // Cookie propre à l'hôte (aucun attribut Domain), gardé 180 jours, jamais envoyé depuis un autre site
        assertNull(cookie.getDomain());
        assertEquals("/", cookie.getPath());
        assertEquals(java.time.Duration.ofDays(180).toSeconds(), cookie.getMaxAge());
        assertEquals("Lax", ((org.springframework.mock.web.MockCookie) cookie).getSameSite());
        assertEquals(1, java.util.Arrays.stream(firstRes.getCookies()).filter(c -> c.getName().endsWith("_ACCOUNTS")).count(),
                "un seul cookie de comptes mémorisés");
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM device_accounts WHERE switcher_hash = ?",
                Integer.class, cookie.getValue()));

        // Un seul compte sur l'appareil : le basculement direct refuse sans rediriger vers Microsoft
        mvc.perform(post("/api/me/accounts/switch").session(session).cookie(cookie).with(moniqueLogin).with(csrf()))
                .andExpect(status().isBadRequest());

        // 2. Second compte ouvert une fois sur le même appareil
        mvc.perform(get("/api/me").session(session).cookie(cookie).with(adminLogin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accounts.length()").value(2));

        // 3. Nouvelle session HTTP où seul l'admin s'est authentifié : la liste mémorisée ne donne aucun droit, le passage à
        //    Monique renvoie vers Microsoft (login_hint = Monique) et la session reste celle de l'admin
        var newSession = new org.springframework.mock.web.MockHttpSession();
        mvc.perform(get("/api/me").session(newSession).cookie(cookie).with(adminLogin)).andExpect(status().isOk());
        mvc.perform(post("/api/me/accounts/switch").session(newSession).cookie(cookie).with(adminLogin).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.redirect").value("/oauth2/authorization/azure?compte=monique%40association.example"))
                .andExpect(jsonPath("$.username").doesNotExist());
        mvc.perform(get("/oauth2/authorization/azure").param("compte", "monique@association.example").cookie(cookie))
                .andExpect(status().is3xxRedirection())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Location", org.hamcrest.Matchers.containsString("login_hint=monique@association.example")));

        // Rôles périmés : même si la liste mémorisée dit « admin » pour Monique, basculer sur son propre compte ne lui donne
        // que les droits de son authentification Microsoft (membre)
        jdbc.update("UPDATE device_accounts SET admin = TRUE, bureau = TRUE WHERE username = 'monique@association.example'");
        var moniqueSession = new org.springframework.mock.web.MockHttpSession();
        mvc.perform(post("/api/me/accounts/switch").session(moniqueSession).cookie(cookie).with(moniqueLogin).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"monique@association.example\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.redirect").value("/oauth2/authorization/azure?compte=monique%40association.example"));
        // Un compte inconnu de l'appareil n'est jamais transmis à Microsoft
        mvc.perform(get("/oauth2/authorization/azure").param("compte", "intrus@exemple.test").cookie(cookie))
                .andExpect(status().is3xxRedirection())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Location", org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("intrus"))));
        mvc.perform(get("/api/changes").session(moniqueSession).cookie(cookie).with(moniqueLogin)).andExpect(status().isForbidden());

        // 4. Les deux comptes se sont authentifiés dans la même session : passage immédiat de l'un à l'autre
        mvc.perform(get("/api/me").session(newSession).cookie(cookie).with(moniqueLogin)).andExpect(status().isOk());
        mvc.perform(post("/api/me/accounts/switch").session(newSession).cookie(cookie).with(adminLogin).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"monique@association.example\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("monique@association.example"))
                .andExpect(jsonPath("$.admin").value(false));
        // La session porte désormais réellement l'identité de Monique (droits membre, pas admin)
        mvc.perform(get("/api/changes").session(newSession).cookie(cookie)).andExpect(status().isForbidden());
        mvc.perform(post("/api/me/accounts/switch").session(newSession).cookie(cookie).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"admin@association.example\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("admin@association.example"))
                .andExpect(jsonPath("$.admin").value(true));
        mvc.perform(get("/api/changes").session(newSession).cookie(cookie)).andExpect(status().isOk());

        // Cookie jamais émis par le serveur (planté dans le navigateur) : remplacé par un jeton neuf, jamais adopté
        var planted = new jakarta.servlet.http.Cookie("ORG_ACCOUNTS", "x".repeat(43));
        var fresh = mvc.perform(get("/api/me").session(new org.springframework.mock.web.MockHttpSession()).cookie(planted).with(adminLogin))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie("ORG_ACCOUNTS");
        assertNotNull(fresh);
        assertNotEquals(planted.getValue(), fresh.getValue());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM device_accounts WHERE switcher_hash = ?", Integer.class,
                java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                        .digest(planted.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8)))));

        // Agent utilisateur de l'application Android : ouverture comptée « smartphone »
        mvc.perform(get("/api/me").with(user("telephone").roles("MEMBRE"))
                .header("User-Agent", "Mozilla/5.0 (Linux; wv) AppleWebKit/537.36 Chrome/130.0 Safari/537.36 OrgAppAndroid/2.0")).andExpect(status().isOk());
        mvc.perform(get("/api/me").with(user("ordinateur").roles("MEMBRE"))
                .header("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/130.0 Safari/537.36")).andExpect(status().isOk());
        assertEquals("mobile", jdbc.queryForObject("SELECT device_type FROM app_access WHERE username = 'telephone'", String.class));
        assertEquals("desktop", jdbc.queryForObject("SELECT device_type FROM app_access WHERE username = 'ordinateur'", String.class));

        // Impossible de basculer vers un compte qui ne s'est jamais connecté sur cet appareil
        jdbc.update("INSERT INTO app_users (username, display_name) VALUES ('autre@association.example', 'Autre')");
        mvc.perform(post("/api/me/accounts/switch").session(newSession).cookie(cookie).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"autre@association.example\"}"))
                .andExpect(status().isBadRequest());

    }
}
