package asso.gestion.sharepoint;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import asso.gestion.CleanDatabaseTestConfig;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Documents SharePoint : Microsoft Graph simulé par un serveur HTTP local, jeton délégué de l'utilisateur connecté. */
@SpringBootTest
@ActiveProfiles("test")
@Import(CleanDatabaseTestConfig.class)
@AutoConfigureMockMvc
class SharePointTests {

    private record Call(String method, String path, String rawUri, String authorization, String contentRange, byte[] body) {}

    private static final List<Call> calls = new CopyOnWriteArrayList<>();
    /** Le fichier « Stocks.xlsx » est ouvert par quelqu'un (verrouillé) */
    private static volatile boolean locked;
    /** État du dossier « Stocks » : « present », « absent », « fichier » (un fichier porte ce nom) ou « invisible » */
    private static volatile String stocksFolder = "present";
    private static final HttpServer graph = startGraph();

    @Autowired private MockMvc mvc;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private OAuth2AuthorizedClientService authorizedClients;
    @Autowired private ClientRegistrationRepository registrations;

    @DynamicPropertySource
    static void sharePoint(DynamicPropertyRegistry registry) {
        registry.add("asso.sharepoint.graph-url", () -> base() + "/v1.0");
        registry.add("asso.sharepoint.site", () -> "contoso.sharepoint.com:/sites/association");
        registry.add("asso.sharepoint.root-folder", () -> "Partage");
    }

    @AfterAll
    static void stopGraph() {
        graph.stop(0);
    }

    @BeforeEach
    void connectMarie() {
        calls.clear();
        Instant now = Instant.now();
        authorizedClients.saveAuthorizedClient(new OAuth2AuthorizedClient(registrations.findByRegistrationId("azure"), "marie",
                new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "jeton-marie", now, now.plusSeconds(3600))), marieToken());
    }

    private static OAuth2AuthenticationToken marieToken() {
        List<GrantedAuthority> roles = List.of(new SimpleGrantedAuthority("ROLE_MEMBRE"));
        return new OAuth2AuthenticationToken(new DefaultOAuth2User(roles, Map.of("sub", "marie"), "sub"), roles, "azure");
    }

    private static RequestPostProcessor marie() {
        return authentication(marieToken());
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    @Test
    void configExposesLibraryAndRootFolderUrl() throws Exception {
        mvc.perform(get("/api/sharepoint/config").with(marie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.libraryName").value("Documents"))
                .andExpect(jsonPath("$.rootLabel").value("Partage"))
                .andExpect(jsonPath("$.webUrl").value("https://contoso.sharepoint.com/sites/association/Shared%20Documents/Partage"));
    }

    @Test
    void sharingLinksResolveToTheDocumentAddress() throws Exception {
        mvc.perform(get("/api/sharepoint/resolve").param("url", "https://contoso.sharepoint.com/:w:/s/association/EabcDEF?e=x1").with(marie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.webUrl").value("https://contoso.sharepoint.com/sites/association/_layouts/15/Doc.aspx?sourcedoc=1"));
        // Lien inconnu de SharePoint, ou hors SharePoint (jamais transmis à Graph) : pas d'adresse, le lien d'origine sert
        mvc.perform(get("/api/sharepoint/resolve").param("url", "https://contoso.sharepoint.com/:w:/s/association/inconnu").with(marie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.webUrl").doesNotExist());
        int before = calls.size();
        mvc.perform(get("/api/sharepoint/resolve").param("url", "https://exemple.example/cr.pdf").with(marie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.webUrl").doesNotExist());
        assertEquals(before, calls.size());
    }

    @Test
    void listsFoldersFirstThenFilesAlphabetically() throws Exception {
        JsonNode listing = body(mvc.perform(get("/api/sharepoint/items").param("path", "").with(marie())).andExpect(status().isOk()));
        List<String> names = new ArrayList<>();
        listing.get("items").forEach(i -> names.add(i.get("name").asText()));
        assertEquals(List.of("Bureau", "Été", "abc.txt", "Compte rendu.docx", "zèbre.pdf"), names);
        JsonNode ete = listing.get("items").get(1);
        assertTrue(ete.get("folder").asBoolean());
        assertEquals(3, ete.get("childCount").asInt());
        assertTrue(ete.get("mimeType").isNull());
        JsonNode pdf = listing.get("items").get(4);
        assertEquals(1234, pdf.get("size").asLong());
        assertEquals("application/pdf", pdf.get("mimeType").asText());
        assertEquals("Justine Masson", pdf.get("lastModifiedBy").asText());
        assertEquals("2026-10-01T10:00:00Z", pdf.get("lastModified").asText());
        assertEquals("Partage", listing.get("breadcrumb").get(0).get("name").asText());
        assertTrue(calls.stream().allMatch(c -> "Bearer jeton-marie".equals(c.authorization())), "jeton délégué de l'utilisateur");
        assertTrue(calls.stream().anyMatch(c -> c.rawUri().startsWith("/v1.0/drives/drive1/root:/Partage:/children")));

        JsonNode sub = body(mvc.perform(get("/api/sharepoint/items").param("path", "Été/2026").with(marie())).andExpect(status().isOk()));
        assertEquals("Été/2026", sub.get("path").asText());
        assertEquals(3, sub.get("breadcrumb").size());
        assertEquals("Été/2026", sub.get("breadcrumb").get(2).get("path").asText());
        assertTrue(calls.stream().anyMatch(c -> c.rawUri().startsWith("/v1.0/drives/drive1/root:/Partage/%C3%89t%C3%A9/2026:/children")));
    }

    @Test
    void pathsCannotEscapeRootFolder() throws Exception {
        for (String path : List.of("..", "../Autre", "Été/../../Autre", "/Partage", "Été\\..", "a//b", "a:b")) {
            mvc.perform(get("/api/sharepoint/items").param("path", path).with(marie()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("Chemin invalide"));
        }
        mvc.perform(post("/api/sharepoint/folders").param("path", "../x").with(marie()).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Nouveau\"}")).andExpect(status().isBadRequest());
        assertTrue(calls.isEmpty(), "aucun appel à Graph");
    }

    @Test
    void graphErrorsAreTranslated() throws Exception {
        String refusals = "SELECT COUNT(*) FROM member_activity WHERE kind = 'REFUSAL'";
        Integer before = jdbc.queryForObject(refusals, Integer.class);
        mvc.perform(get("/api/sharepoint/items").param("path", "Inconnu").with(marie()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.message").value("Dossier introuvable"));
        mvc.perform(get("/api/sharepoint/items").param("path", "Secret").with(marie()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value("Accès refusé dans SharePoint"));
        mvc.perform(get("/api/sharepoint/items").param("path", "Panne").with(marie()))
                .andExpect(status().isBadGateway());
        // Un refus de SharePoint (droits du dossier) n'est pas une tentative d'accès à une action réservée :
        // il ne compte pas dans les « refus répétés » signalés aux administrateurs.
        assertEquals(before, jdbc.queryForObject(refusals, Integer.class));
    }

    @Test
    void searchIsLimitedToRootFolder() throws Exception {
        JsonNode result = body(mvc.perform(get("/api/sharepoint/search").param("q", "l'été").with(marie())).andExpect(status().isOk()));
        JsonNode items = result.get("items");
        assertEquals(1, items.size(), "ni le dossier racine, ni les éléments hors du dossier racine");
        assertEquals("Planning de l'été.xlsx", items.get(0).get("name").asText());
        assertEquals("Été", items.get(0).get("path").asText());
        assertTrue(calls.stream().anyMatch(c -> c.path().equals("/v1.0/drives/drive1/items/rootId/search(q='l''été')")),
                "guillemets doublés : " + calls);

        mvc.perform(get("/api/sharepoint/search").param("q", " ").with(marie())).andExpect(status().isBadRequest());
    }

    @Test
    void uploadsSmallFileIntoFolder() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "notes.txt", "text/plain", "Bonjour".getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/sharepoint/upload").file(file).param("path", "Été").with(marie()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("notes.txt"))
                .andExpect(jsonPath("$.folder").value(false))
                .andExpect(jsonPath("$.path").value("Été"));
        Call put = calls.stream().filter(c -> c.method().equals("PUT")).findFirst().orElseThrow();
        assertEquals("/v1.0/drives/drive1/items/eteId:/notes.txt:/content", put.path());
        assertTrue(put.rawUri().contains("@microsoft.graph.conflictBehavior=rename"));
        assertEquals("Bonjour", new String(put.body(), StandardCharsets.UTF_8));
    }

    @Test
    void stockExportReplacesTheFileOfTheStocksFolder() throws Exception {
        mvc.perform(post("/api/stocks/export/sharepoint").with(marie()).with(csrf())).andExpect(status().isForbidden());
        List<GrantedAuthority> roles = List.of(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"));
        RequestPostProcessor bureau = authentication(new OAuth2AuthenticationToken(
                new DefaultOAuth2User(roles, Map.of("sub", "marie"), "sub"), roles, "azure"));

        mvc.perform(post("/api/stocks/export/sharepoint").with(bureau).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Stocks.xlsx"))
                .andExpect(jsonPath("$.folder").value("Stocks"));
        // Nom fixe et remplacement : pas de « Stocks 1.xlsx » à chaque export
        Call put = calls.stream().filter(c -> c.method().equals("PUT")).findFirst().orElseThrow();
        assertEquals("/v1.0/drives/drive1/items/stocksId:/Stocks.xlsx:/content", put.path());
        assertTrue(put.rawUri().contains("@microsoft.graph.conflictBehavior=replace"), put.rawUri());
        assertEquals("PK", new String(put.body(), 0, 2, StandardCharsets.ISO_8859_1));

        // Fichier ouvert dans Excel : message explicite
        locked = true;
        try {
            JsonNode error = body(mvc.perform(post("/api/stocks/export/sharepoint").with(bureau).with(csrf())).andExpect(status().isConflict()));
            assertTrue(error.get("message").asText().contains("Stocks.xlsx"), error.toString());
        } finally {
            locked = false;
        }

        try {
            // Dossier absent : créé, puis le fichier y est déposé
            stocksFolder = "absent";
            calls.clear();
            mvc.perform(post("/api/stocks/export/sharepoint").with(bureau).with(csrf())).andExpect(status().isOk());
            assertTrue(calls.stream().anyMatch(c -> c.method().equals("POST") && new String(c.body(), StandardCharsets.UTF_8).contains("\"Stocks\"")));
            assertTrue(calls.stream().anyMatch(c -> c.path().equals("/v1.0/drives/drive1/items/nouveauStocksId:/Stocks.xlsx:/content")));

            // Un fichier porte le nom du dossier : rien n'est créé, message explicite
            stocksFolder = "fichier";
            calls.clear();
            JsonNode error = body(mvc.perform(post("/api/stocks/export/sharepoint").with(bureau).with(csrf())).andExpect(status().isConflict()));
            assertTrue(error.get("message").asText().contains("Un fichier nommé « Stocks »"), error.toString());
            assertTrue(calls.stream().noneMatch(c -> c.method().equals("POST") || c.method().equals("PUT")));

            // Dossier existant mais invisible pour la personne (SharePoint : introuvable à la lecture, nom pris à la création)
            stocksFolder = "invisible";
            error = body(mvc.perform(post("/api/stocks/export/sharepoint").with(bureau).with(csrf())).andExpect(status().isConflict()));
            assertTrue(error.get("message").asText().contains("votre compte ne le voit pas"), error.toString());
        } finally {
            stocksFolder = "present";
        }
    }

    @Test
    void uploadsLargeFileWithUploadSession() throws Exception {
        byte[] content = new byte[(int) SharePointService.SIMPLE_UPLOAD_MAX + 1000];
        Arrays.fill(content, (byte) 'x');
        mvc.perform(multipart("/api/sharepoint/upload").file(new MockMultipartFile("file", "video.mp4", "video/mp4", content))
                        .with(marie()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("video.mp4"));
        assertTrue(calls.stream().anyMatch(c -> c.path().equals("/v1.0/drives/drive1/items/rootId:/video.mp4:/createUploadSession")));
        Call chunk = calls.stream().filter(c -> c.path().equals("/upload/session1")).findFirst().orElseThrow();
        assertNull(chunk.authorization(), "adresse pré-authentifiée : pas de jeton");
        assertEquals("bytes 0-" + (content.length - 1) + "/" + content.length, chunk.contentRange());
        assertEquals(content.length, chunk.body().length);
    }

    @Test
    void rejectsInvalidUploads() throws Exception {
        for (MockMultipartFile file : List.of(
                new MockMultipartFile("file", "vide.txt", "text/plain", new byte[0]),
                new MockMultipartFile("file", "a:b.txt", "text/plain", new byte[]{1}),
                new MockMultipartFile("file", "quoi?.txt", "text/plain", new byte[]{1}),
                new MockMultipartFile("file", "~$rapport.docx", "application/octet-stream", new byte[]{1}))) {
            mvc.perform(multipart("/api/sharepoint/upload").file(file).with(marie()).with(csrf()))
                    .andExpect(status().isBadRequest());
        }
        assertTrue(calls.isEmpty());
    }

    @Test
    void createsFolderAndReportsConflicts() throws Exception {
        mvc.perform(post("/api/sharepoint/folders").with(marie()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Nouveau\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Nouveau"))
                .andExpect(jsonPath("$.folder").value(true));
        Call create = calls.stream().filter(c -> c.method().equals("POST")).findFirst().orElseThrow();
        JsonNode sent = json.readTree(create.body());
        assertEquals("fail", sent.get("@microsoft.graph.conflictBehavior").asText());
        mvc.perform(post("/api/sharepoint/folders").with(marie()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Existant\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Un élément nommé « Existant » existe déjà dans ce dossier"));
    }

    @Test
    void withoutValidMicrosoftTokenAsksToSignInAgain() throws Exception {
        // Aucun jeton enregistré pour cette personne
        mvc.perform(get("/api/sharepoint/items").with(user("justine").roles("MEMBRE")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Session Microsoft expirée : reconnectez-vous"));
        // Jeton expiré sans jeton d'actualisation
        Instant past = Instant.now().minusSeconds(7200);
        authorizedClients.saveAuthorizedClient(new OAuth2AuthorizedClient(registrations.findByRegistrationId("azure"), "marie",
                new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "ancien", past, past.plusSeconds(3600))), marieToken());
        mvc.perform(get("/api/sharepoint/items").with(marie()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Session Microsoft expirée : reconnectez-vous"));
        mvc.perform(get("/api/sharepoint/config").with(marie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true));
        assertTrue(calls.stream().noneMatch(c -> "Bearer ancien".equals(c.authorization())));
    }

    @Test
    void requiresMemberRole() throws Exception {
        mvc.perform(post("/api/sharepoint/folders").with(user("x")).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Nouveau\"}")).andExpect(status().isForbidden());
        mvc.perform(get("/api/sharepoint/items").with(user("x"))).andExpect(status().isForbidden());
    }

    // ---------------------------------------------------------------- Microsoft Graph simulé

    private static String base() {
        return "http://localhost:" + graph.getAddress().getPort();
    }

    private static HttpServer startGraph() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", SharePointTests::handle);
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
        calls.add(new Call(method, path, ex.getRequestURI().getRawPath()
                + (ex.getRequestURI().getRawQuery() == null ? "" : "?" + ex.getRequestURI().getRawQuery()),
                ex.getRequestHeaders().getFirst("Authorization"), ex.getRequestHeaders().getFirst("Content-Range"), body));
        String b = base();
        String key = method + " " + path;
        // Dossier « Stocks » des exports, selon l'état choisi par le test
        if (!stocksFolder.equals("present")) {
            String text = new String(body, StandardCharsets.UTF_8);
            if (key.equals("GET /v1.0/drives/drive1/root:/Partage/Stocks")) {
                if (stocksFolder.equals("fichier")) {
                    reply(ex, 200, "{\"id\":\"fichierStocks\",\"file\":{}}");
                } else {
                    reply(ex, 404, "{\"error\":{\"code\":\"itemNotFound\"}}");
                }
                return;
            }
            if (key.equals("GET /v1.0/drives/drive1/root:/Partage:/children") && ex.getRequestURI().getRawQuery().contains("select=id,name,folder")) {
                reply(ex, 200, stocksFolder.equals("fichier")
                        ? "{\"value\":[{\"id\":\"2\",\"name\":\"Été\",\"folder\":{}},{\"id\":\"fichierStocks\",\"name\":\"Stocks\"}]}"
                        : "{\"value\":[{\"id\":\"2\",\"name\":\"Été\",\"folder\":{}}]}");
                return;
            }
            if (key.equals("POST /v1.0/drives/drive1/items/rootId/children") && text.contains("\"Stocks\"")) {
                if (stocksFolder.equals("invisible")) {
                    reply(ex, 409, "{\"error\":{\"code\":\"nameAlreadyExists\"}}");
                } else {
                    reply(ex, 201, "{\"id\":\"nouveauStocksId\",\"name\":\"Stocks\",\"folder\":{\"childCount\":0}}");
                }
                return;
            }
            if (key.equals("PUT /v1.0/drives/drive1/items/nouveauStocksId:/Stocks.xlsx:/content")) {
                reply(ex, 201, "{\"id\":\"41\",\"name\":\"Stocks.xlsx\",\"file\":{}}");
                return;
            }
        }
        switch (key) {
            case "GET /v1.0/sites/contoso.sharepoint.com:/sites/association" -> reply(ex, 200, "{\"id\":\"contoso.sharepoint.com,s1,w1\"}");
            case "GET /v1.0/sites/contoso.sharepoint.com,s1,w1/drives" -> reply(ex, 200, """
                    {"value":[{"id":"drive0","name":"Archives","webUrl":"https://contoso.sharepoint.com/sites/association/Archives"},
                    {"id":"drive1","name":"Documents","webUrl":"https://contoso.sharepoint.com/sites/association/Shared%20Documents"}]}""");
            case "GET /v1.0/drives/drive1/root:/Partage" -> reply(ex, 200,
                    "{\"id\":\"rootId\",\"folder\":{},\"webUrl\":\"https://contoso.sharepoint.com/sites/association/Shared%20Documents/Partage\"}");
            case "GET /v1.0/drives/drive1/root:/Partage/Été" -> reply(ex, 200, "{\"id\":\"eteId\",\"folder\":{\"childCount\":3}}");
            case "GET /v1.0/drives/drive1/root:/Partage:/children" -> reply(ex, 200, """
                    {"value":[
                      {"id":"1","name":"zèbre.pdf","size":1234,"lastModifiedDateTime":"2026-10-01T10:00:00Z",
                       "lastModifiedBy":{"user":{"displayName":"Justine Masson"}},"webUrl":"https://x/z.pdf","file":{"mimeType":"application/pdf"}},
                      {"id":"2","name":"Été","folder":{"childCount":3},"webUrl":"https://x/ete"},
                      {"id":"3","name":"abc.txt","size":3,"file":{"mimeType":"text/plain"}},
                      {"id":"4","name":"Bureau","folder":{"childCount":0}}],
                     "@odata.nextLink":"%s/v1.0/page2"}""".formatted(b));
            case "GET /v1.0/page2" -> reply(ex, 200, "{\"value\":[{\"id\":\"5\",\"name\":\"Compte rendu.docx\",\"size\":10,\"file\":{}}]}");
            case "GET /v1.0/drives/drive1/root:/Partage/Été/2026:/children" -> reply(ex, 200, "{\"value\":[]}");
            case "GET /v1.0/drives/drive1/root:/Partage/Secret:/children" -> reply(ex, 403, "{\"error\":{\"code\":\"accessDenied\"}}");
            case "GET /v1.0/drives/drive1/root:/Partage/Panne:/children" -> reply(ex, 500, "{\"error\":{\"code\":\"generalException\"}}");
            case "GET /v1.0/drives/drive1/items/rootId/search(q='l''été')" -> reply(ex, 200, """
                    {"value":[
                      {"id":"rootId","name":"Partage","folder":{},"parentReference":{"path":"/drives/drive1/root:"}},
                      {"id":"10","name":"Planning de l'été.xlsx","file":{},"parentReference":{"path":"/drives/drive1/root:/Partage/%C3%89t%C3%A9"}},
                      {"id":"11","name":"été ailleurs.docx","file":{},"parentReference":{"path":"/drives/drive1/root:/Autre"}}]}""");
            case "PUT /v1.0/drives/drive1/items/eteId:/notes.txt:/content" -> reply(ex, 201,
                    "{\"id\":\"20\",\"name\":\"notes.txt\",\"size\":7,\"file\":{\"mimeType\":\"text/plain\"}}");
            case "GET /v1.0/drives/drive1/root:/Partage/Stocks" -> reply(ex, 200, "{\"id\":\"stocksId\",\"folder\":{\"childCount\":1}}");
            case "PUT /v1.0/drives/drive1/items/stocksId:/Stocks.xlsx:/content" -> {
                if (locked) {
                    reply(ex, 423, "{\"error\":{\"code\":\"resourceLocked\"}}");
                } else {
                    reply(ex, 200, "{\"id\":\"40\",\"name\":\"Stocks.xlsx\",\"size\":4000,\"file\":{},\"webUrl\":\"https://x/Stocks.xlsx\"}");
                }
            }
            case "POST /v1.0/drives/drive1/items/rootId:/video.mp4:/createUploadSession" ->
                    reply(ex, 200, "{\"uploadUrl\":\"" + b + "/upload/session1\"}");
            case "PUT /upload/session1" -> reply(ex, 201, "{\"id\":\"21\",\"name\":\"video.mp4\",\"file\":{}}");
            case "POST /v1.0/drives/drive1/items/rootId/children" -> {
                if (new String(body, StandardCharsets.UTF_8).contains("Existant")) {
                    reply(ex, 409, "{\"error\":{\"code\":\"nameAlreadyExists\"}}");
                } else {
                    reply(ex, 201, "{\"id\":\"30\",\"name\":\"Nouveau\",\"folder\":{\"childCount\":0}}");
                }
            }
            default -> {
                // Lien de partage → document (API « shares » de Graph) : seul le lien connu est résolu
                String known = "u!" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                        "https://contoso.sharepoint.com/:w:/s/association/EabcDEF?e=x1".getBytes(StandardCharsets.UTF_8));
                if (path.equals("/v1.0/shares/" + known + "/driveItem")) {
                    reply(ex, 200, "{\"webUrl\":\"https://contoso.sharepoint.com/sites/association/_layouts/15/Doc.aspx?sourcedoc=1\"}");
                } else {
                    reply(ex, 404, "{\"error\":{\"code\":\"itemNotFound\"}}");
                }
            }
        }
    }

    private static void reply(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
