package asso.gestion.backup;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import asso.gestion.config.AppEnvironment;
import asso.gestion.config.GraphAppTokenProvider;
import asso.gestion.mail.MailSender;
import asso.gestion.security.Roles;
import asso.gestion.settings.SettingsService;
import asso.gestion.sharepoint.SharePointBackupFolder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Sauvegarde quotidienne dans SharePoint : Microsoft Graph simulé par un serveur HTTP local, jeton d'application
 * simulé. Le dossier racine des documents est vide : le dossier des sauvegardes est donc dans l'arborescence de
 * Ressources › Documents, où il doit rester invisible et inaccessible.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(SharePointBackupTests.Config.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@ExtendWith(OutputCaptureExtension.class)
class SharePointBackupTests {

    private record Call(String method, String path, String rawUri, String authorization, String contentRange, byte[] body) {}

    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final String APP = "Bearer jeton-application";
    private static final String FOLDER = "/v1.0/drives/drive1/items/backupId";
    private static final String SHARE_URL = "https://contoso.sharepoint.com/:u:/s/association/Esauvegarde?e=x1";

    private static final List<Call> calls = new CopyOnWriteArrayList<>();
    /** Fichiers du dossier des sauvegardes (nom → contenu) ; l'identifiant d'un fichier est « f- » suivi de son nom. */
    private static final Map<String, byte[]> files = Collections.synchronizedMap(new LinkedHashMap<>());
    private static final Map<String, ByteArrayOutputStream> sessions = Collections.synchronizedMap(new LinkedHashMap<>());
    private static volatile boolean folderExists;
    /** Statut renvoyé par Graph à toutes les demandes (0 : fonctionnement normal) */
    private static volatile int failWith;
    /** En-têtes Authorization que Graph refuse (403 « accessDenied ») : jetons sans permission sur les fichiers */
    private static final Set<String> refused = ConcurrentHashMap.newKeySet();
    private static final HttpServer graph = startGraph();

    /** Horloge réglable (heure de Paris) : les passages planifiés des tests se font à des jours choisis. */
    static class TestClock extends Clock {
        volatile LocalDateTime now = LocalDateTime.of(2026, 11, 23, 3, 15);

        @Override public ZoneId getZone() { return PARIS; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now.atZone(PARIS).toInstant(); }
    }

    /** Jeton d'application simulé : gardé en mémoire comme le vrai, remplacé par {@link #next} quand il est oublié. */
    static class TestTokens implements GraphAppTokenProvider {
        volatile String token = "jeton-application";
        volatile String next;
        volatile int forgotten;

        @Override public String accessToken() { return token; }

        @Override
        public void forget() {
            forgotten++;
            if (next != null) {
                token = next;
            }
        }
    }

    /** Jeton d'application au format de Microsoft (JWT) portant ces permissions d'application (revendication « roles »). */
    private static String jwt(String... roles) {
        Base64.Encoder b64 = Base64.getUrlEncoder().withoutPadding();
        String claims = "{\"aud\":\"https://graph.microsoft.com\",\"roles\":[" + (roles.length == 0 ? ""
                : "\"" + String.join("\",\"", roles) + "\"") + "]}";
        return b64.encodeToString("{\"alg\":\"RS256\"}".getBytes(StandardCharsets.UTF_8)) + "."
                + b64.encodeToString(claims.getBytes(StandardCharsets.UTF_8)) + ".signature" + roles.length;
    }

    static class RecordingMailSender implements MailSender {
        final List<String> html = new CopyOnWriteArrayList<>();

        @Override
        public void send(String to, String subject, String body) {
            html.add(body);
        }

        @Override
        public void sendToMany(List<String> bcc, String subject, String body, String replyTo, List<Attachment> attachments) {
            html.add(body);
        }
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        TestTokens applicationToken() {
            return new TestTokens();
        }

        @Bean
        @Primary
        RecordingMailSender recordingMailSender() {
            return new RecordingMailSender();
        }

        @Bean
        TestClock testClock() {
            return new TestClock();
        }
    }

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SharePointBackupService backups;
    @Autowired private BackupService backup;
    @Autowired private SharePointBackupFolder folder;
    @Autowired private SettingsService settings;
    @Autowired private ObjectProvider<Clock> clocks;
    @Autowired private TestClock clock;
    @Autowired private RecordingMailSender mails;
    @Autowired private TestTokens tokens;
    @Autowired private OAuth2AuthorizedClientService authorizedClients;
    @Autowired private ClientRegistrationRepository registrations;

    @DynamicPropertySource
    static void sharePoint(DynamicPropertyRegistry registry) {
        registry.add("asso.sharepoint.graph-url", () -> base() + "/v1.0");
        registry.add("asso.sharepoint.site", () -> "contoso.sharepoint.com:/sites/association");
    }

    @AfterAll
    static void stopGraph() {
        graph.stop(0);
    }

    @BeforeEach
    void reset() {
        calls.clear();
        files.clear();
        sessions.clear();
        folderExists = false;
        failWith = 0;
        refused.clear();
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private String setting(String key) {
        return jdbc.queryForList("SELECT setting_value FROM app_settings WHERE setting_key = ?", String.class, key)
                .stream().findFirst().orElse(null);
    }

    private static List<Call> writes() {
        return calls.stream().filter(c -> !c.method().equals("GET")).toList();
    }

    @Test
    void nightlyBackupIsStoredInTheBackupFolderWithTheApplicationTokenAndOldFilesArePruned(CapturedOutput output) throws Exception {
        // Premier passage : le dossier n'existe pas encore, il est créé à la racine de la bibliothèque
        backups.runDaily();

        Call created = calls.stream().filter(c -> c.method().equals("POST")).findFirst().orElseThrow();
        assertEquals("/v1.0/drives/drive1/items/root/children", created.path());
        assertEquals("Sauvegardes_Application", json.readTree(created.body()).get("name").asText());
        Call put = calls.stream().filter(c -> c.method().equals("PUT")).findFirst().orElseThrow();
        assertEquals(FOLDER + ":/gestion-association-2026-11-23.json:/content", put.path());
        assertTrue(put.rawUri().contains("@microsoft.graph.conflictBehavior=replace"), put.rawUri());
        assertFalse(calls.isEmpty());
        assertTrue(calls.stream().allMatch(c -> APP.equals(c.authorization())), "jeton d'application, jamais un jeton délégué");

        // Contenu : la sauvegarde complète du menu des administrateurs, mots de passe compris
        JsonNode stored = json.readTree(files.get("gestion-association-2026-11-23.json"));
        assertEquals("gestion-association-backup", stored.get("format").asText());
        assertEquals("Sauvegarde automatique", stored.get("exportedBy").asText());
        assertEquals(json.readTree(json.writeValueAsBytes(backup.export("x"))).get("tables"), stored.get("tables"));
        assertTrue(stored.toString().contains("Exemple-MotDePasse"));
        assertFalse(output.getAll().contains("Exemple-MotDePasse"), "le contenu de la sauvegarde n'est jamais journalisé");

        // État : réussite enregistrée, visible des administrateurs
        mvc.perform(get("/api/backup/sharepoint").with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(true))
                .andExpect(jsonPath("$.daily").value(true))
                .andExpect(jsonPath("$.folder").value("Sauvegardes_Application"))
                .andExpect(jsonPath("$.library").value("Documents"))
                .andExpect(jsonPath("$.keep").value(30))
                .andExpect(jsonPath("$.lastSuccessAt").value("2026-11-23T03:15:00"))
                .andExpect(jsonPath("$.lastFile").value("gestion-association-2026-11-23.json"))
                .andExpect(jsonPath("$.lastError").doesNotExist());

        // Second passage planifié le même jour (autre serveur, redémarrage) : rien n'est refait
        calls.clear();
        backups.runDaily();
        assertTrue(calls.isEmpty(), calls.toString());

        // « Sauvegarder maintenant » le même jour : le fichier du jour est remplacé, sous le nom de l'administrateur
        clock.now = LocalDateTime.of(2026, 11, 23, 18, 0);
        mvc.perform(post("/api/backup/sharepoint").with(admin()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastSuccessAt").value("2026-11-23T18:00:00"))
                .andExpect(jsonPath("$.lastFile").value("gestion-association-2026-11-23.json"))
                .andExpect(jsonPath("$.backupName").value("gestion-association"))
                .andExpect(jsonPath("$.backupFormat").value("gestion-association-backup"));
        assertEquals(List.of("gestion-association-2026-11-23.json"), new ArrayList<>(files.keySet()));
        assertNotEquals("Sauvegarde automatique", json.readTree(files.get("gestion-association-2026-11-23.json")).get("exportedBy").asText());
        assertTrue(calls.stream().allMatch(c -> APP.equals(c.authorization())));

        // Conservation : 30 sauvegardes gardées. Avec celle du lendemain, la plus ancienne des 31 est retirée ; les
        // fichiers qui ne portent pas exactement le nom d'une sauvegarde quotidienne ne sont jamais touchés
        files.clear();
        for (int day = 1; day <= 30; day++) {
            files.put("gestion-association-" + LocalDate.of(2026, 10, day) + ".json", new byte[] {'{', '}'});
        }
        List<String> others = List.of("notes.txt", "gestion-association-20260901-1432.json", "gestion-association-dev-2026-09-01.json",
                "gestion-association-2026-09-01.json.bak", "GESTION-association-2026-09-01.JSON");
        others.forEach(name -> files.put(name, new byte[] {1}));
        clock.now = LocalDateTime.of(2026, 11, 24, 3, 15);
        calls.clear();
        backups.runDaily();
        List<Call> deleted = calls.stream().filter(c -> c.method().equals("DELETE")).toList();
        assertEquals(List.of("/v1.0/drives/drive1/items/f-gestion-association-2026-10-01.json"), deleted.stream().map(Call::path).toList());
        assertEquals(30 + others.size(), files.size());
        assertTrue(files.containsKey("gestion-association-2026-11-24.json") && files.containsKey("gestion-association-2026-10-02.json"));
        assertTrue(files.keySet().containsAll(others), files.keySet().toString());
        assertEquals("gestion-association-2026-11-24.json", settings.backupState().lastFile());

        // Sauvegarde de plus de 4 Mo (le bloc-notes contient des images) : session d'envoi, par morceaux
        Long section = jdbc.queryForObject("SELECT MIN(id) FROM note_sections", Long.class);
        jdbc.update("INSERT INTO note_pages (id, section_id, title, body) VALUES (9100, ?, 'Photos', ?)", section,
                "<p>" + "x".repeat(6 * 1024 * 1024) + "</p>");
        clock.now = LocalDateTime.of(2026, 11, 25, 3, 15);
        calls.clear();
        backups.runDaily();
        assertTrue(calls.stream().anyMatch(c -> c.path().equals(FOLDER + ":/gestion-association-2026-11-25.json:/createUploadSession")
                && new String(c.body(), StandardCharsets.UTF_8).contains("replace")), calls.toString());
        List<Call> chunks = calls.stream().filter(c -> c.path().equals("/upload/gestion-association-2026-11-25.json")).toList();
        assertEquals(2, chunks.size());
        assertTrue(chunks.stream().allMatch(c -> c.authorization() == null), "adresse pré-authentifiée : pas de jeton");
        assertTrue(chunks.get(0).contentRange().startsWith("bytes 0-"), chunks.get(0).contentRange());
        byte[] large = files.get("gestion-association-2026-11-25.json");
        assertTrue(large.length > 6 * 1024 * 1024);
        assertEquals("gestion-association-backup", json.readTree(large).get("format").asText());
        assertEquals("gestion-association-2026-11-25.json", settings.backupState().lastFile());
        assertFalse(output.getAll().contains("Exemple-MotDePasse"));
        assertNull(settings.backupState().lastError());

        // Environnement de développement (il utilise la bibliothèque de la production) : rien de planifié ; le bouton y
        // dépose un fichier d'un autre nom et ne retire jamais une sauvegarde de la production
        SharePointBackupService dev = new SharePointBackupService(backup, folder, settings, new AppEnvironment("dev"), json, clocks, 1);
        assertFalse(dev.status().daily());
        files.clear();
        files.put("gestion-association-2026-11-24.json", new byte[] {1});
        files.put("gestion-association-2026-11-25.json", new byte[] {1});
        files.put("gestion-association-dev-2026-11-01.json", new byte[] {1});
        clock.now = LocalDateTime.of(2026, 11, 26, 3, 15);
        calls.clear();
        dev.runDaily();
        assertTrue(calls.isEmpty(), calls.toString());
        dev.backupNow();
        assertEquals(List.of("gestion-association-2026-11-24.json", "gestion-association-2026-11-25.json", "gestion-association-dev-2026-11-26.json"),
                new ArrayList<>(files.keySet()));
    }

    @Test
    void graphErrorsAreTranslatedRecordedAndReportedWithoutBreakingTheScheduler(CapturedOutput output) throws Exception {
        // Permission d'application non accordée : le planificateur ne lève rien, l'erreur est enregistrée en clair
        failWith = 403;
        assertDoesNotThrow(() -> backups.runDaily());
        SettingsService.DepositState state = settings.backupState();
        assertNull(state.lastSuccessAt());
        assertEquals(LocalDateTime.of(2026, 11, 23, 3, 15), state.lastErrorAt());
        assertTrue(state.lastError().startsWith("Accès refusé par SharePoint : la permission d'application"), state.lastError());
        assertTrue(writes().isEmpty());
        // Le passage du jour est pris : un autre serveur ne recommence pas
        calls.clear();
        backups.runDaily();
        assertTrue(calls.isEmpty(), calls.toString());

        // Bouton : même traitement, erreur renvoyée à l'administrateur et enregistrée
        Map<Integer, String> expected = new LinkedHashMap<>();
        expected.put(403, "Accès refusé par SharePoint : la permission d'application");
        expected.put(401, "Jeton d'application refusé par Microsoft Graph");
        expected.put(404, "Site SharePoint introuvable : vérifiez le site et la bibliothèque");
        expected.put(500, "Erreur de SharePoint (code 500)");
        expected.put(503, "SharePoint est momentanément surchargé");
        for (Map.Entry<Integer, String> e : expected.entrySet()) {
            failWith = e.getKey();
            clock.now = clock.now.plusMinutes(1);
            String message = body(mvc.perform(post("/api/backup/sharepoint").with(admin()).with(csrf()))
                    .andExpect(status().isBadGateway())).get("message").asText();
            assertTrue(message.startsWith(e.getValue()), message);
            assertEquals(message, settings.backupState().lastError());
            assertEquals(clock.now, settings.backupState().lastErrorAt());
        }
        assertFalse(settings.backupState().lastError().contains("jeton-application"));
        assertFalse(output.getAll().contains("jeton-application"), "le jeton n'est jamais journalisé");

        // Rapport hebdomadaire des administrateurs : aucune sauvegarde réussie, la dernière erreur est rappelée
        mvc.perform(post("/api/admin/report/run").with(admin()).with(csrf())).andExpect(status().isOk());
        String report = mails.html.get(mails.html.size() - 1);
        assertTrue(report.contains("Sauvegarde quotidienne dans SharePoint"), report);
        assertTrue(report.contains("Aucune sauvegarde n&#39;a encore réussi") || report.contains("Aucune sauvegarde n'a encore réussi"), report);
        assertTrue(report.contains("SharePoint est momentanément surchargé"), report);

        // Le dépôt du ménage échoue : la sauvegarde reste réussie
        failWith = 0;
        folderExists = true;
        for (int day = 1; day <= 30; day++) {
            files.put("gestion-association-" + LocalDate.of(2026, 10, day) + ".json", new byte[] {1});
        }
        files.put("verrou-gestion-association-2026-10-01.json", new byte[] {1});
        clock.now = LocalDateTime.of(2026, 11, 24, 3, 15);
        assertDoesNotThrow(() -> backups.runDaily());
        assertEquals("gestion-association-2026-11-24.json", settings.backupState().lastFile());
        assertEquals(LocalDateTime.of(2026, 11, 24, 3, 15), settings.backupState().lastSuccessAt());
        assertTrue(files.containsKey("gestion-association-2026-10-01.json"), "suppression refusée par SharePoint (fichier verrouillé)");

        // Réussite récente : plus d'avertissement dans le rapport ; plus de trois jours sans réussite : il revient
        mails.html.clear();
        mvc.perform(post("/api/admin/report/run").with(admin()).with(csrf())).andExpect(status().isOk());
        assertFalse(mails.html.get(0).contains("Sauvegarde quotidienne dans SharePoint"), mails.html.get(0));
        clock.now = LocalDateTime.of(2026, 11, 27, 7, 30);
        mvc.perform(post("/api/admin/report/run").with(admin()).with(csrf())).andExpect(status().isOk());
        assertTrue(mails.html.get(1).contains("Sauvegarde quotidienne dans SharePoint"), mails.html.get(1));
        assertTrue(mails.html.get(1).contains("24/11/2026"), mails.html.get(1));
        assertFalse(mails.html.get(1).contains("momentanément surchargé"), "erreur antérieure à la dernière réussite");
        // Sauvegarde quotidienne désactivée : pas d'avertissement
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"backupSharepointEnabled\":false}")).andExpect(status().isOk());
        mvc.perform(post("/api/admin/report/run").with(admin()).with(csrf())).andExpect(status().isOk());
        assertFalse(mails.html.get(2).contains("Sauvegarde quotidienne dans SharePoint"), mails.html.get(2));
    }

    /**
     * Défaut constaté en production : la permission sur les fichiers est accordée dans Entra ID, et « Sauvegarder
     * maintenant » répond toujours « Accès refusé ». Le jeton d'application gardé en mémoire (environ une heure) avait
     * été délivré avant l'ajout de la permission : il ne la porte pas.
     */
    @Test
    void staleApplicationTokenIsRenewedAndARefusalSaysWhatTheTokenLacks(CapturedOutput output) throws Exception {
        String stale = jwt("Mail.Send");
        String granted = jwt("Mail.Send", "Files.ReadWrite.All");
        tokens.token = stale;
        tokens.next = granted;
        refused.add("Bearer " + stale);
        mvc.perform(post("/api/backup/sharepoint").with(admin()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastFile").value("gestion-association-2026-11-23.json"))
                .andExpect(jsonPath("$.lastError").doesNotExist());
        assertEquals(1, tokens.forgotten, "jeton refusé : oublié une fois, puis nouvel essai");
        assertTrue(files.containsKey("gestion-association-2026-11-23.json"));
        assertTrue(writes().stream().allMatch(c -> ("Bearer " + granted).equals(c.authorization())), calls.toString());

        // Permission réellement absente : un seul nouvel essai, et l'erreur dit ce que porte le jeton
        String without = jwt("Mail.Send", "User.Read.All", "Directory.Read.All");
        tokens.next = without;
        refused.add("Bearer " + granted);
        refused.add("Bearer " + without);
        clock.now = clock.now.plusMinutes(1);
        calls.clear();
        String message = body(mvc.perform(post("/api/backup/sharepoint").with(admin()).with(csrf()))
                .andExpect(status().isBadGateway())).get("message").asText();
        assertEquals(2, tokens.forgotten);
        assertEquals(2, calls.size(), "un essai avec le jeton en mémoire, un seul avec le nouveau : " + calls);
        assertTrue(message.startsWith("Accès refusé par SharePoint : le jeton de l'application ne porte aucune permission sur les fichiers"), message);
        assertTrue(message.contains("Mail.Send, User.Read.All, Directory.Read.All"), message);
        assertTrue(message.contains("accessDenied"), message);
        assertEquals(message, settings.backupState().lastError(), "message entier enregistré (moins de 1000 caractères)");

        // Sites.Selected seule : la permission est là, c'est le droit sur le site qui manque
        String selected = jwt("Mail.Send", "Sites.Selected");
        tokens.next = selected;
        refused.add("Bearer " + selected);
        clock.now = clock.now.plusMinutes(1);
        message = body(mvc.perform(post("/api/backup/sharepoint").with(admin()).with(csrf()))
                .andExpect(status().isBadGateway())).get("message").asText();
        assertTrue(message.startsWith("Accès refusé par SharePoint : la permission Sites.Selected est accordée"), message);
        assertTrue(message.contains("droit d'écrire sur le site"), message);

        // Permission portée par le jeton et refus quand même : la cause est dans SharePoint, pas dans Entra ID
        String full = jwt("Sites.ReadWrite.All", "Sites.Selected");
        tokens.next = full;
        refused.add("Bearer " + full);
        clock.now = clock.now.plusMinutes(1);
        message = body(mvc.perform(post("/api/backup/sharepoint").with(admin()).with(csrf()))
                .andExpect(status().isBadGateway())).get("message").asText();
        assertTrue(message.startsWith("Accès refusé par SharePoint alors que l'application porte Sites.ReadWrite.All"), message);

        // Le planificateur suit le même chemin, sans rien lever ; aucun jeton dans l'état ni dans le journal
        clock.now = LocalDateTime.of(2026, 11, 24, 3, 15);
        assertDoesNotThrow(() -> backups.runDaily());
        assertTrue(settings.backupState().lastError().startsWith("Accès refusé par SharePoint alors que"), settings.backupState().lastError());
        for (String secret : List.of(stale, granted, without, selected, full)) {
            assertFalse(settings.backupState().lastError().contains(secret));
            assertFalse(output.getAll().contains(secret), "le jeton n'est jamais journalisé");
        }
    }

    @Test
    void backupFolderIsHiddenAndUnreachableFromDocuments() throws Exception {
        folderExists = true;
        files.put("gestion-association-2026-11-22.json", new byte[] {1});
        Instant now = Instant.now();
        List<GrantedAuthority> roles = List.of(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"));
        OAuth2AuthenticationToken marieToken = new OAuth2AuthenticationToken(
                new DefaultOAuth2User(roles, Map.of("sub", "marie"), "sub"), roles, "azure");
        authorizedClients.saveAuthorizedClient(new OAuth2AuthorizedClient(registrations.findByRegistrationId("azure"), "marie",
                new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "jeton-marie", now, now.plusSeconds(3600))), marieToken);
        RequestPostProcessor marie = authentication(marieToken);

        // Liste de la racine : le dossier des sauvegardes n'y figure pas
        JsonNode listing = body(mvc.perform(get("/api/sharepoint/items").with(marie)).andExpect(status().isOk()));
        List<String> names = new ArrayList<>();
        listing.get("items").forEach(i -> names.add(i.get("name").asText()));
        assertEquals(List.of("Bureau", "abc.txt"), names);

        // Parcours, dépôt, création de dossier : refusés avant tout appel à SharePoint, quelle que soit la casse
        calls.clear();
        for (String path : List.of("Sauvegardes_Application", "sauvegardes_application", "SAUVEGARDES_APPLICATION/2026", " Sauvegardes_Application ", "Sauvegardes_Application.")) {
            mvc.perform(get("/api/sharepoint/items").param("path", path).with(marie))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.message").value("Dossier introuvable"));
            mvc.perform(multipart("/api/sharepoint/upload").file(new MockMultipartFile("file", "x.txt", "text/plain", new byte[] {1}))
                    .param("path", path).with(marie).with(csrf())).andExpect(status().isNotFound());
            mvc.perform(post("/api/sharepoint/folders").param("path", path).with(marie).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Nouveau\"}")).andExpect(status().isNotFound());
        }
        // Le nom lui-même est réservé à la racine (un membre ne crée pas le dossier à la place de l'application)
        mvc.perform(post("/api/sharepoint/folders").with(marie).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"sauvegardes_application\"}")).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/sharepoint/upload").file(new MockMultipartFile("file", "Sauvegardes_Application", "text/plain", new byte[] {1}))
                .with(marie).with(csrf())).andExpect(status().isBadRequest());
        assertTrue(calls.isEmpty(), calls.toString());

        // Recherche : ni le dossier, ni ses fichiers (chemin connu, ou seulement l'adresse)
        JsonNode found = body(mvc.perform(get("/api/sharepoint/search").param("q", "planning").with(marie)).andExpect(status().isOk()));
        assertEquals(1, found.get("items").size(), found.toString());
        assertEquals("Planning.xlsx", found.get("items").get(0).get("name").asText());

        // Lien de partage vers une sauvegarde : non résolu ; un autre lien l'est toujours
        mvc.perform(get("/api/sharepoint/resolve").param("url", SHARE_URL).with(marie))
                .andExpect(status().isOk()).andExpect(jsonPath("$.webUrl").doesNotExist());
        mvc.perform(get("/api/sharepoint/resolve").param("url", "https://contoso.sharepoint.com/:x:/s/association/Eplanning").with(marie))
                .andExpect(status().isOk()).andExpect(jsonPath("$.webUrl").value("https://contoso.sharepoint.com/sites/association/Shared%20Documents/Bureau/Planning.xlsx"));

        // E-mail groupé du bureau : une sauvegarde ne peut pas être jointe (lien), un autre document oui
        jdbc.update("INSERT INTO app_users (username, display_name, external_email) VALUES ('justine@asso.example', 'Justine', 'justine@perso.example')");
        mvc.perform(multipart("/api/messages/email").param("subject", "Objet").param("body", "Texte")
                        .param("sharePointIds", "f-gestion-association-2026-11-22.json").with(marie).with(csrf()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.message").value("Fichier SharePoint introuvable"));
        assertTrue(mails.html.isEmpty());
        mvc.perform(multipart("/api/messages/email").param("subject", "Objet").param("body", "Texte")
                .param("sharePointIds", "planningId").with(marie).with(csrf())).andExpect(status().isOk());
        assertEquals(1, mails.html.size());

        // Rien de tout cela n'a touché au dossier avec le jeton de la personne
        assertTrue(calls.stream().noneMatch(c -> c.path().startsWith(FOLDER) || c.path().contains("root:/Sauvegardes_Application")), calls.toString());
        assertTrue(calls.stream().allMatch(c -> "Bearer jeton-marie".equals(c.authorization())), calls.toString());
    }

    /**
     * L'état annonce à l'écran le nom de sauvegarde de l'installation et le format de ses fichiers (il refuse ainsi tout
     * de suite la sauvegarde d'une autre installation), avant tout dépôt. Autre nom : {@link AutreNom} ; sans
     * SharePoint : {@code SharePointBackupDisabledTests} ; réservé aux administrateurs : test suivant.
     */
    @Test
    void theBackupStatusAnnouncesTheNameAndFormatOfTheInstallation() throws Exception {
        mvc.perform(get("/api/backup/sharepoint").with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastSuccessAt").doesNotExist())
                .andExpect(jsonPath("$.backupName").value("gestion-association"))
                .andExpect(jsonPath("$.backupFormat").value("gestion-association-backup"));
        // Les deux champs sont ajoutés en fin de réponse : ceux d'avant gardent leur place
        JsonNode state = body(mvc.perform(get("/api/backup/sharepoint").with(admin())));
        assertEquals(List.of("configured", "daily", "folder", "library", "keep", "lastSuccessAt", "lastFile", "lastErrorAt",
                "lastError", "backupName", "backupFormat"), new ArrayList<>(state.propertyNames()));
    }

    @Test
    void routesAreForAdministratorsOnlyAndTheStateIsNeitherExportedNorReplacedByAnImport() throws Exception {
        // Droits : membre, bureau, sans connexion, sans jeton CSRF, « Vue comme »
        mvc.perform(get("/api/backup/sharepoint").with(membre())).andExpect(status().isForbidden());
        mvc.perform(get("/api/backup/sharepoint").with(bureau())).andExpect(status().isForbidden());
        mvc.perform(get("/api/backup/sharepoint")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/backup/sharepoint").with(membre()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/backup/sharepoint").with(bureau()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/backup/sharepoint").with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/backup/sharepoint").with(admin())).andExpect(status().isForbidden());
        mvc.perform(put("/api/settings").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"backupSharepointEnabled\":false}")).andExpect(status().isForbidden());
        MockHttpSession session = new MockHttpSession();
        var adminLogin = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        mvc.perform(get("/api/me").session(session).with(adminLogin)).andExpect(status().isOk());
        mvc.perform(post("/api/me/view-as").session(session).with(adminLogin).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"profile\":\"BUREAU\"}")).andExpect(status().isOk());
        mvc.perform(get("/api/backup/sharepoint").session(session)).andExpect(status().isForbidden());
        mvc.perform(post("/api/backup/sharepoint").session(session).with(csrf())).andExpect(status().isForbidden());
        assertTrue(calls.isEmpty(), calls.toString());
        assertNull(setting(SettingsService.BACKUP_LAST_ERROR), "un refus de droits n'est pas une erreur de sauvegarde");

        // Réglage désactivé par un administrateur : plus de passage planifié ; le bouton reste utilisable
        mvc.perform(get("/api/settings").with(membre())).andExpect(jsonPath("$.backupSharepointEnabled").value(true));
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"backupSharepointEnabled\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.backupSharepointEnabled").value(false));
        backups.runDaily();
        assertTrue(calls.isEmpty(), calls.toString());
        assertNull(setting(SettingsService.BACKUP_RUN_DAY));
        Integer changes = jdbc.queryForObject("SELECT COUNT(*) FROM change_log", Integer.class);
        mvc.perform(post("/api/backup/sharepoint").with(admin()).with(csrf())).andExpect(status().isOk());
        assertEquals("gestion-association-2026-11-23.json", setting(SettingsService.BACKUP_LAST_FILE));
        assertEquals(changes, jdbc.queryForObject("SELECT COUNT(*) FROM change_log", Integer.class), "rien dans l'Historique");

        // L'état n'est pas dans la sauvegarde (ni celle de SharePoint, ni celle du menu) ; le réglage, lui, y est
        failWith = 500;
        clock.now = clock.now.plusMinutes(5);
        mvc.perform(post("/api/backup/sharepoint").with(admin()).with(csrf())).andExpect(status().isBadGateway());
        failWith = 0;
        clock.now = clock.now.plusMinutes(5);
        mvc.perform(post("/api/backup/sharepoint").with(admin()).with(csrf())).andExpect(status().isOk());
        ObjectNode exported = (ObjectNode) json.readTree(mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        List<String> keys = new ArrayList<>();
        exported.get("tables").get("app_settings").forEach(row -> keys.add(row.get("setting_key").asText()));
        assertTrue(keys.contains("backup_sharepoint_enabled"), keys.toString());
        assertTrue(keys.stream().noneMatch(SettingsService.BACKUP_STATE_KEYS::contains), keys.toString());
        assertTrue(json.readTree(files.get("gestion-association-2026-11-23.json")).get("tables").get("app_settings").toString()
                .contains("backup_sharepoint_enabled"));
        assertFalse(new String(files.get("gestion-association-2026-11-23.json"), StandardCharsets.UTF_8).contains("backup_sharepoint_last"));

        // Import d'un fichier qui porte un autre état (modifié à la main, ou venu d'une version à venir) : l'état reste
        // celui de ce serveur ; le réglage est restauré comme les autres
        ArrayNode rows = (ArrayNode) exported.get("tables").get("app_settings");
        for (String key : SettingsService.BACKUP_STATE_KEYS) {
            rows.addObject().put("setting_key", key).put("setting_value", "2001-01-01T00:00:00");
        }
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"backupSharepointEnabled\":true}")).andExpect(status().isOk());
        Map<String, String> before = new LinkedHashMap<>();
        SettingsService.BACKUP_STATE_KEYS.forEach(key -> before.put(key, setting(key)));
        assertNotNull(before.get(SettingsService.BACKUP_LAST_SUCCESS_AT));
        assertNotNull(before.get(SettingsService.BACKUP_LAST_ERROR));
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(exported))).andExpect(status().isOk());
        SettingsService.BACKUP_STATE_KEYS.forEach(key -> assertEquals(before.get(key), setting(key), key));
        assertFalse(settings.backupSharepointEnabled(), "réglage restauré depuis le fichier");
    }

    // ---------------------------------------------------------------- Microsoft Graph simulé

    private static String base() {
        return "http://localhost:" + graph.getAddress().getPort();
    }

    /** Nom de la sauvegarde réglé ({@code ORG_BACKUP_NAME}) : le fichier déposé et la purge suivent ce nom, et lui seul. */
    @Nested
    @TestPropertySource(properties = "asso.backup.name=essai-club")
    class AutreNom {

        @Autowired private MockMvc mvc;
        @Autowired private ObjectMapper json;
        @Autowired private SharePointBackupService backups;
        @Autowired private BackupService backup;
        @Autowired private SharePointBackupFolder folder;
        @Autowired private SettingsService settings;
        @Autowired private ObjectProvider<Clock> clocks;
        @Autowired private TestClock clock;

        /** L'état annonce le nom réglé, à la lecture comme dans la réponse de « Sauvegarder maintenant ». */
        @Test
        void theBackupStatusAnnouncesTheNameAndFormatOfTheInstallation() throws Exception {
            mvc.perform(get("/api/backup/sharepoint").with(admin()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.backupName").value("essai-club"))
                    .andExpect(jsonPath("$.backupFormat").value("essai-club-backup"));
            mvc.perform(post("/api/backup/sharepoint").with(admin()).with(csrf()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.lastFile").value("essai-club-2026-11-23.json"))
                    .andExpect(jsonPath("$.backupName").value("essai-club"))
                    .andExpect(jsonPath("$.backupFormat").value("essai-club-backup"));
        }

        @Test
        void theConfiguredNameNamesTheStoredFilesAndThePruning() throws Exception {
            backups.runDaily();
            assertEquals(List.of("essai-club-2026-11-23.json"), new ArrayList<>(files.keySet()));
            assertEquals("essai-club-backup", json.readTree(files.get("essai-club-2026-11-23.json")).get("format").asText());
            assertEquals("essai-club-2026-11-23.json", settings.backupState().lastFile());

            // Conservation : 30 sauvegardes à ce nom ; celles d'un autre nom (ici celui par défaut) ne sont jamais retirées
            files.clear();
            for (int day = 1; day <= 30; day++) {
                files.put("essai-club-" + LocalDate.of(2026, 10, day) + ".json", new byte[] {'{', '}'});
            }
            List<String> others = List.of("gestion-association-2026-09-01.json", "essai-club-dev-2026-09-01.json",
                    "essai-club-2026-09-01.json.bak", "autre-essai-club-2026-09-01.json");
            others.forEach(name -> files.put(name, new byte[] {1}));
            clock.now = LocalDateTime.of(2026, 11, 24, 3, 15);
            calls.clear();
            backups.runDaily();
            List<Call> deleted = calls.stream().filter(c -> c.method().equals("DELETE")).toList();
            assertEquals(List.of("/v1.0/drives/drive1/items/f-essai-club-2026-10-01.json"), deleted.stream().map(Call::path).toList());
            assertEquals(30 + others.size(), files.size());
            assertTrue(files.containsKey("essai-club-2026-11-24.json") && files.containsKey("essai-club-2026-10-02.json"));
            assertTrue(files.keySet().containsAll(others), files.keySet().toString());

            // Environnement de développement : même nom, suivi de « dev- » ; les sauvegardes de la production restent
            SharePointBackupService dev = new SharePointBackupService(backup, folder, settings, new AppEnvironment("dev"), json, clocks, 1);
            files.clear();
            files.put("essai-club-2026-11-24.json", new byte[] {1});
            files.put("essai-club-dev-2026-11-01.json", new byte[] {1});
            files.put("gestion-association-dev-2026-11-01.json", new byte[] {1});
            clock.now = LocalDateTime.of(2026, 11, 26, 3, 15);
            dev.backupNow();
            assertEquals(List.of("essai-club-2026-11-24.json", "gestion-association-dev-2026-11-01.json", "essai-club-dev-2026-11-26.json"),
                    new ArrayList<>(files.keySet()));
        }
    }

    private static HttpServer startGraph() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", SharePointBackupTests::handle);
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void handle(HttpExchange ex) throws IOException {
        byte[] body = ex.getRequestBody().readAllBytes();
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getPath();
        String range = ex.getRequestHeaders().getFirst("Content-Range");
        calls.add(new Call(method, path, ex.getRequestURI().getRawPath()
                + (ex.getRequestURI().getRawQuery() == null ? "" : "?" + ex.getRequestURI().getRawQuery()),
                ex.getRequestHeaders().getFirst("Authorization"), range, body));
        if (failWith != 0) {
            reply(ex, failWith, "{\"error\":{\"code\":\"erreur\"}}");
            return;
        }
        if (refused.contains(String.valueOf(ex.getRequestHeaders().getFirst("Authorization")))) {
            reply(ex, 403, "{\"error\":{\"code\":\"accessDenied\",\"message\":\"Access denied\"}}");
            return;
        }
        String docs = "https://contoso.sharepoint.com/sites/association/Shared%20Documents";
        String key = method + " " + path;
        // Fichiers du dossier des sauvegardes : dépôt (simple ou par session), suppression
        if (path.startsWith(FOLDER + ":/") && folderExists) {
            String name = path.substring((FOLDER + ":/").length(), path.lastIndexOf(":/"));
            if (key.endsWith(":/content") && method.equals("PUT")) {
                files.put(name, body);
                reply(ex, 201, item(name, body.length));
                return;
            }
            if (key.endsWith(":/createUploadSession") && method.equals("POST")) {
                sessions.put(name, new ByteArrayOutputStream());
                reply(ex, 200, "{\"uploadUrl\":\"" + base() + "/upload/" + name + "\"}");
                return;
            }
        }
        if (method.equals("PUT") && path.startsWith("/upload/") && range != null) {
            String name = path.substring("/upload/".length());
            ByteArrayOutputStream received = sessions.get(name);
            received.write(body);
            long total = Long.parseLong(range.substring(range.indexOf('/') + 1));
            if (received.size() < total) {
                reply(ex, 202, "{\"nextExpectedRanges\":[\"" + received.size() + "-\"]}");
            } else {
                files.put(name, received.toByteArray());
                reply(ex, 201, item(name, received.size()));
            }
            return;
        }
        if (method.equals("DELETE") && path.startsWith("/v1.0/drives/drive1/items/f-")) {
            String name = path.substring("/v1.0/drives/drive1/items/f-".length());
            if (files.containsKey("verrou-" + name)) {
                reply(ex, 423, "{\"error\":{\"code\":\"resourceLocked\"}}");
            } else if (files.remove(name) == null) {
                reply(ex, 404, "{\"error\":{\"code\":\"itemNotFound\"}}");
            } else {
                reply(ex, 204, "");
            }
            return;
        }
        String backupLink = "u!" + Base64.getUrlEncoder().withoutPadding().encodeToString(SHARE_URL.getBytes(StandardCharsets.UTF_8));
        switch (key) {
            case "GET /v1.0/sites/contoso.sharepoint.com:/sites/association" -> reply(ex, 200, "{\"id\":\"contoso.sharepoint.com,s1,w1\"}");
            case "GET /v1.0/sites/contoso.sharepoint.com,s1,w1/drives" -> reply(ex, 200,
                    "{\"value\":[{\"id\":\"drive1\",\"name\":\"Documents\",\"webUrl\":\"" + docs + "\"}]}");
            case "GET /v1.0/drives/drive1/root:/Sauvegardes_Application" -> {
                if (folderExists) {
                    reply(ex, 200, "{\"id\":\"backupId\",\"folder\":{\"childCount\":" + files.size() + "}}");
                } else {
                    reply(ex, 404, "{\"error\":{\"code\":\"itemNotFound\"}}");
                }
            }
            case "POST /v1.0/drives/drive1/items/root/children" -> {
                folderExists = true;
                reply(ex, 201, "{\"id\":\"backupId\",\"name\":\"Sauvegardes_Application\",\"folder\":{\"childCount\":0}}");
            }
            case "GET /v1.0/drives/drive1/items/backupId/children" -> {
                StringBuilder value = new StringBuilder("{\"id\":\"archives\",\"name\":\"gestion-association-2020-01-01.json\",\"folder\":{}}");
                synchronized (files) {
                    files.forEach((name, content) -> value.append(',').append(item(name, content.length)));
                }
                reply(ex, 200, "{\"value\":[" + value + "]}");
            }
            // Ressources › Documents, au nom de la personne connectée
            case "GET /v1.0/drives/drive1/root/children" -> reply(ex, 200, """
                    {"value":[
                      {"id":"backupId","name":"Sauvegardes_Application","folder":{"childCount":3}},
                      {"id":"bureauId","name":"Bureau","folder":{"childCount":1}},
                      {"id":"abcId","name":"abc.txt","size":3,"file":{"mimeType":"text/plain"}}]}""");
            case "GET /v1.0/drives/drive1/root/search(q='planning')" -> reply(ex, 200, """
                    {"value":[
                      {"id":"backupId","name":"Sauvegardes_Application","folder":{},"parentReference":{"path":"/drives/drive1/root:"}},
                      {"id":"f1","name":"gestion-association-2026-11-22.json","file":{},"parentReference":{"path":"/drives/drive1/root:/sauvegardes_application"}},
                      {"id":"f2","name":"gestion-association-2026-11-21.json","file":{},"parentReference":{"driveId":"drive1"},
                       "webUrl":"%s/Sauvegardes_Application/gestion-association-2026-11-21.json"},
                      {"id":"planningId","name":"Planning.xlsx","file":{},"parentReference":{"path":"/drives/drive1/root:/Bureau"}}]}"""
                    .formatted(docs));
            case "GET /v1.0/drives/drive1/items/f-gestion-association-2026-11-22.json" -> reply(ex, 200, """
                    {"id":"f-gestion-association-2026-11-22.json","name":"gestion-association-2026-11-22.json","file":{},
                     "webUrl":"%s/Sauvegardes_Application/gestion-association-2026-11-22.json",
                     "parentReference":{"path":"/drives/drive1/root:/Sauvegardes_Application"}}""".formatted(docs));
            case "GET /v1.0/drives/drive1/items/planningId" -> reply(ex, 200, """
                    {"id":"planningId","name":"Planning.xlsx","file":{},"webUrl":"%s/Bureau/Planning.xlsx",
                     "parentReference":{"path":"/drives/drive1/root:/Bureau"}}""".formatted(docs));
            default -> {
                if (path.equals("/v1.0/shares/" + backupLink + "/driveItem")) {
                    reply(ex, 200, """
                            {"name":"gestion-association-2026-11-22.json","webUrl":"%s/Sauvegardes_Application/gestion-association-2026-11-22.json",
                             "parentReference":{"path":"/drives/drive1/root:/Sauvegardes_Application"}}""".formatted(docs));
                } else if (path.startsWith("/v1.0/shares/")) {
                    reply(ex, 200, "{\"name\":\"Planning.xlsx\",\"webUrl\":\"" + docs + "/Bureau/Planning.xlsx\","
                            + "\"parentReference\":{\"path\":\"/drives/drive1/root:/Bureau\"}}");
                } else {
                    reply(ex, 404, "{\"error\":{\"code\":\"itemNotFound\"}}");
                }
            }
        }
    }

    private static String item(String name, long size) {
        return "{\"id\":\"f-" + name + "\",\"name\":\"" + name + "\",\"size\":" + size + ",\"file\":{\"mimeType\":\"application/json\"}}";
    }

    private static void reply(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
