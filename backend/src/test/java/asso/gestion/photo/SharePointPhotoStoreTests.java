package asso.gestion.photo;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import asso.gestion.CleanDatabaseTestConfig;

/**
 * Photos dans SharePoint : Microsoft Graph est simulé par un serveur HTTP local qui tient un petit arbre de dossiers et
 * de fichiers (dépôt simple ou par session, vignettes, remplacement, déplacement, suppression, relecture, erreurs).
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(CleanDatabaseTestConfig.class)
class SharePointPhotoStoreTests {

    private record Call(String method, String path, String authorization) {}

    /** Élément du lecteur simulé. */
    private static final class Node {
        final String id;
        String name;
        String parent;
        final boolean folder;
        byte[] bytes = new byte[0];

        Node(String id, String name, String parent, boolean folder) {
            this.id = id;
            this.name = name;
            this.parent = parent;
            this.folder = folder;
        }
    }

    private static final Map<String, Node> nodes = new LinkedHashMap<>();
    private static final Map<String, ByteArrayOutputStream> sessions = new LinkedHashMap<>();
    private static final List<Call> calls = new CopyOnWriteArrayList<>();
    private static int sequence;
    /** Statut répondu une fois à la prochaine requête sur un élément du lecteur (0 : aucun). */
    private static volatile int failNext;
    /** Le faux SharePoint ignore l'en-tête Range (il renvoie alors le fichier entier). */
    private static volatile boolean ignoreRange;
    private static volatile String lastRange;
    private static final HttpServer graph = startGraph();

    @Autowired private SharePointPhotoStore store;
    @Autowired private asso.gestion.settings.SettingsService settings;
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
        synchronized (nodes) {
            nodes.clear();
            sessions.clear();
            sequence = 0;
            nodes.put("rootId", new Node("rootId", "Partage", null, true));
            // Un dossier voisin, hors de la galerie : il ne doit jamais être lu
            nodes.put("comptaId", new Node("comptaId", "Compta", "rootId", true));
        }
        calls.clear();
        failNext = 0;
        List<GrantedAuthority> roles = List.of(new SimpleGrantedAuthority("ROLE_MEMBRE"));
        OAuth2AuthenticationToken marie = new OAuth2AuthenticationToken(new DefaultOAuth2User(roles, Map.of("sub", "marie"), "sub"), roles, "azure");
        Instant now = Instant.now();
        authorizedClients.saveAuthorizedClient(new OAuth2AuthorizedClient(registrations.findByRegistrationId("azure"), "marie",
                new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "jeton-marie", now, now.plusSeconds(3600))), marie);
        SecurityContextHolder.getContext().setAuthentication(marie);
    }

    @AfterEach
    void disconnect() {
        SecurityContextHolder.clearContext();
    }

    private static byte[] bytes(int length, int seed) {
        byte[] data = new byte[length];
        for (int i = 0; i < length; i++) {
            data[i] = (byte) (i * 31 + seed);
        }
        return data;
    }

    private static Node byName(String name) {
        synchronized (nodes) {
            return nodes.values().stream().filter(n -> n.name.equals(name)).findFirst().orElse(null);
        }
    }

    private static String pathOf(Node node) {
        synchronized (nodes) {
            List<String> parts = new ArrayList<>();
            for (Node n = node; n != null; n = n.parent == null ? null : nodes.get(n.parent)) {
                parts.add(0, n.name);
            }
            return String.join("/", parts);
        }
    }

    @Test
    void depotVignetteRemplacementDeplacementSuppression() throws Exception {
        assertTrue(store.enabled());

        // Dépôt simple : les dossiers Photos / saison / album sont créés sous le dossier racine
        byte[] small = bytes(1_000_000, 1);
        PhotoStore.Stored first = store.put(List.of("2026-2027", "Fête des fleurs"), "plage.jpg", "image/jpeg",
                new ByteArrayInputStream(small), small.length);
        assertEquals("plage.jpg", first.name());
        assertEquals(small.length, first.size());
        Node file = nodes.get(first.itemId());
        assertEquals("Partage/Photos/2026-2027/Fête des fleurs/plage.jpg", pathOf(file));
        assertArrayEquals(small, file.bytes);
        assertTrue(calls.stream().filter(c -> c.path().startsWith("/v1.0/")).allMatch(c -> "Bearer jeton-marie".equals(c.authorization())),
                "Graph est appelé avec le jeton du membre");

        // Même nom dans le même dossier : renommé par SharePoint ; dossiers déjà présents : aucun n'est recréé
        calls.clear();
        PhotoStore.Stored renamed = store.put(List.of("2026-2027", "Fête des fleurs"), "plage.jpg", "image/jpeg",
                new ByteArrayInputStream(bytes(10, 2)), 10);
        assertEquals("plage 1.jpg", renamed.name());
        assertEquals(0, calls.stream().filter(c -> c.method().equals("POST")).count());

        // Gros fichier : session d'envoi par morceaux, sans jeton sur l'adresse pré-authentifiée
        calls.clear();
        byte[] big = bytes(6_000_000, 3);
        PhotoStore.Stored large = store.put(List.of("2026-2027", "Marche"), "grande.png", "image/png", new ByteArrayInputStream(big), big.length);
        assertArrayEquals(big, nodes.get(large.itemId()).bytes);
        assertEquals("Partage/Photos/2026-2027/Marche/grande.png", pathOf(nodes.get(large.itemId())));
        List<Call> chunks = calls.stream().filter(c -> c.path().startsWith("/upload/")).toList();
        assertEquals(2, chunks.size());
        assertTrue(chunks.stream().allMatch(c -> c.authorization() == null));

        // Vignettes et original, lus par une adresse pré-authentifiée (sans jeton)
        calls.clear();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        store.thumbnail(first.itemId(), PhotoStore.ThumbSize.SMALL, out);
        assertEquals("vignette c400x400 " + first.itemId(), out.toString(StandardCharsets.UTF_8));
        out.reset();
        store.thumbnail(first.itemId(), PhotoStore.ThumbSize.LARGE, out);
        assertEquals("vignette c1600x1600 " + first.itemId(), out.toString(StandardCharsets.UTF_8));
        out.reset();
        store.content(large.itemId(), out);
        assertArrayEquals(big, out.toByteArray());
        // Plage d'octets (lecture d'une vidéo) : servie par SharePoint, ou découpée ici s'il l'ignore
        ByteArrayOutputStream part = new ByteArrayOutputStream();
        store.content(large.itemId(), 1_000, 1_999L, part);
        assertArrayEquals(java.util.Arrays.copyOfRange(big, 1_000, 2_000), part.toByteArray());
        assertEquals("bytes=1000-1999", lastRange);
        part.reset();
        store.content(large.itemId(), big.length - 10, null, part);
        assertArrayEquals(java.util.Arrays.copyOfRange(big, big.length - 10, big.length), part.toByteArray());
        ignoreRange = true;
        part.reset();
        store.content(large.itemId(), 10, 19L, part);
        assertArrayEquals(java.util.Arrays.copyOfRange(big, 10, 20), part.toByteArray());
        part.reset();
        store.content(large.itemId(), big.length - 7, null, part);
        assertArrayEquals(java.util.Arrays.copyOfRange(big, big.length - 7, big.length), part.toByteArray());
        ignoreRange = false;
        assertTrue(calls.stream().filter(c -> c.path().startsWith("/thumb/") || c.path().startsWith("/download/"))
                .allMatch(c -> c.authorization() == null));

        // Remplacement du contenu (retouche) : même élément, petit puis gros fichier
        byte[] edited = bytes(2_000, 4);
        PhotoStore.Stored replaced = store.replace(first.itemId(), "image/jpeg", new ByteArrayInputStream(edited), edited.length);
        assertEquals(first.itemId(), replaced.itemId());
        assertEquals(edited.length, replaced.size());
        assertArrayEquals(edited, file.bytes);
        byte[] editedBig = bytes(5_500_000, 5);
        store.replace(first.itemId(), "image/jpeg", new ByteArrayInputStream(editedBig), editedBig.length);
        assertArrayEquals(editedBig, file.bytes);
        assertEquals("plage.jpg", file.name);

        // Renommage (l'extension suit le contenu après une retouche)
        assertEquals("plage.png", store.rename(first.itemId(), "plage.png"));
        assertEquals("plage.png", file.name);
        assertEquals("plage.jpg", store.rename(first.itemId(), "plage.jpg"));

        // Déplacement vers un autre album (créé au besoin)
        calls.clear();
        assertEquals("plage.jpg", store.move(first.itemId(), List.of("2025-2026", "Loto")));
        assertEquals("Partage/Photos/2025-2026/Loto/plage.jpg", pathOf(file));
        assertEquals(1, calls.stream().filter(c -> c.method().equals("PATCH")).count());
        assertEquals("plage.jpg", file.name);

        // Déplacement ou renommage vers un nom déjà pris (deux téléphones nomment leurs photos de la même façon) : le
        // fichier reçoit un nom libre au lieu d'être refusé
        PhotoStore.Stored twin = store.put(List.of("2024-2025", "Bal"), "plage.jpg", "image/jpeg", new ByteArrayInputStream(bytes(10, 9)), 10);
        assertEquals("plage (1).jpg", store.move(twin.itemId(), List.of("2025-2026", "Loto")));
        assertEquals("Partage/Photos/2025-2026/Loto/plage (1).jpg", pathOf(nodes.get(twin.itemId())));
        assertEquals("plage (1).jpg", store.rename(twin.itemId(), "plage.jpg"), "le premier nom libre");
        assertEquals("plage.jpg", store.move(first.itemId(), List.of("2025-2026", "Loto")), "déjà dans ce dossier : rien ne change");

        // Suppression ; un fichier déjà absent n'est pas une erreur
        store.delete(first.itemId());
        assertNull(nodes.get(first.itemId()));
        store.delete(first.itemId());
        store.delete("jamais-vu");

        // Présence d'un fichier (la relecture ne retire de la galerie que les fichiers réellement absents)
        assertTrue(store.exists(large.itemId()));
        assertFalse(store.exists(first.itemId()));
        assertFalse(store.exists("jamais-vu"));

        // Dossier des photos choisi par les administrateurs : les dépôts suivants y vont
        settings.updatePhotosFolder("Médias/Galerie");
        PhotoStore.Stored elsewhere = store.put(List.of("2026-2027", "Loto"), "ailleurs.jpg", "image/jpeg", new ByteArrayInputStream(bytes(10, 7)), 10);
        assertEquals("Partage/Médias/Galerie/2026-2027/Loto/ailleurs.jpg", pathOf(nodes.get(elsewhere.itemId())));
        assertEquals(List.of("ailleurs.jpg"), store.scan(100).stream().map(PhotoStore.Found::name).toList(), "la relecture lit le nouveau dossier");
        settings.updatePhotosFolder("");

        // Rien n'est lu ni écrit hors du dossier des photos
        assertNotNull(byName("Compta"));
        assertTrue(calls.stream().noneMatch(c -> c.path().contains("comptaId") || c.path().contains("Compta")));
    }

    @Test
    void relectureEtErreurs() throws Exception {
        // Dossier des photos absent : la relecture ne trouve rien et ne crée rien
        assertEquals(List.of(), store.scan(100));
        assertNull(byName("Photos"));

        PhotoStore.Stored a = store.put(List.of("2026-2027", "Loto"), "a.jpg", "image/jpeg", new ByteArrayInputStream(bytes(10, 1)), 10);
        store.put(List.of("2026-2027", "Loto"), "b.PNG", "image/png", new ByteArrayInputStream(bytes(20, 2)), 20);
        synchronized (nodes) {
            String photos = byName("Photos").id;
            nodes.put("x1", new Node("x1", "racine.webp", photos, false));
            nodes.put("x2", new Node("x2", "notes.docx", byName("Loto").id, false));
            nodes.put("x3", new Node("x3", "film.mp4", byName("Loto").id, false));
            nodes.put("x4", new Node("x4", "ailleurs.jpg", "comptaId", false));
        }
        List<PhotoStore.Found> found = store.scan(100);
        // Images et vidéos ; ni les autres documents, ni ce qui est hors du dossier des photos
        assertEquals(List.of("a.jpg", "b.PNG", "film.mp4", "racine.webp"), found.stream().map(PhotoStore.Found::name).sorted().toList());
        PhotoStore.Found first = found.stream().filter(f -> f.name().equals("a.jpg")).findFirst().orElseThrow();
        assertEquals(a.itemId(), first.itemId());
        assertEquals(List.of("2026-2027", "Loto"), first.folders());
        assertEquals(10, first.size());
        assertEquals("Marie Curie", first.modifiedBy());
        assertEquals(Instant.parse("2026-10-01T10:00:00Z"), first.modifiedAt());
        assertEquals(List.of(), found.stream().filter(f -> f.name().equals("racine.webp")).findFirst().orElseThrow().folders());
        assertEquals(2, store.scan(2).size(), "la relecture est bornée");

        // Erreurs de Graph → motif
        assertEquals(PhotoStoreException.Reason.NOT_FOUND, assertThrows(PhotoStoreException.class,
                () -> store.content("inconnu", new ByteArrayOutputStream())).getReason());
        assertEquals(PhotoStoreException.Reason.NOT_FOUND, assertThrows(PhotoStoreException.class,
                () -> store.thumbnail("inconnu", PhotoStore.ThumbSize.SMALL, new ByteArrayOutputStream())).getReason());
        assertEquals(PhotoStoreException.Reason.NOT_FOUND, assertThrows(PhotoStoreException.class,
                () -> store.replace("inconnu", "image/jpeg", new ByteArrayInputStream(bytes(5, 1)), 5)).getReason());
        failNext = 403;
        assertEquals(PhotoStoreException.Reason.DENIED, assertThrows(PhotoStoreException.class,
                () -> store.thumbnail(a.itemId(), PhotoStore.ThumbSize.SMALL, new ByteArrayOutputStream())).getReason());
        failNext = 403;
        assertEquals(PhotoStoreException.Reason.DENIED, assertThrows(PhotoStoreException.class,
                () -> store.delete(a.itemId())).getReason());
        failNext = 401;
        assertEquals(PhotoStoreException.Reason.SIGNED_OUT, assertThrows(PhotoStoreException.class,
                () -> store.content(a.itemId(), new ByteArrayOutputStream())).getReason());
        failNext = 500;
        assertEquals(PhotoStoreException.Reason.UNAVAILABLE, assertThrows(PhotoStoreException.class,
                () -> store.move(a.itemId(), List.of("2026-2027", "Loto"))).getReason());
        failNext = 423;
        assertEquals(PhotoStoreException.Reason.UNAVAILABLE, assertThrows(PhotoStoreException.class,
                () -> store.replace(a.itemId(), "image/jpeg", new ByteArrayInputStream(bytes(5, 1)), 5)).getReason());

        // Sans session Microsoft : le membre doit se reconnecter
        SecurityContextHolder.clearContext();
        assertEquals(PhotoStoreException.Reason.SIGNED_OUT, assertThrows(PhotoStoreException.class,
                () -> store.scan(10)).getReason());
    }

    // ---------------------------------------------------------------- Microsoft Graph simulé

    private static String base() {
        return "http://localhost:" + graph.getAddress().getPort();
    }

    private static HttpServer startGraph() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", ex -> {
                try {
                    synchronized (nodes) {
                        handle(ex);
                    }
                } catch (RuntimeException e) {
                    reply(ex, 500, "{\"error\":{\"code\":\"" + e + "\"}}");
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final Pattern BY_PATH = Pattern.compile("/v1\\.0/drives/drive1/root:/(.+)");
    private static final Pattern ITEM = Pattern.compile("/v1\\.0/drives/drive1/items/([^/:]+)(.*)");
    private static final Pattern RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");

    private static void handle(HttpExchange ex) throws IOException {
        byte[] body = ex.getRequestBody().readAllBytes();
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getPath();
        String query = ex.getRequestURI().getQuery() == null ? "" : ex.getRequestURI().getQuery();
        calls.add(new Call(method, path, ex.getRequestHeaders().getFirst("Authorization")));
        String text = new String(body, StandardCharsets.UTF_8);

        if (path.equals("/v1.0/sites/contoso.sharepoint.com:/sites/association")) {
            reply(ex, 200, "{\"id\":\"site1\"}");
            return;
        }
        if (path.equals("/v1.0/sites/site1/drives")) {
            reply(ex, 200, "{\"value\":[{\"id\":\"drive1\",\"name\":\"Documents\",\"webUrl\":\"https://contoso.sharepoint.com/sites/association/Docs\"}]}");
            return;
        }
        if (path.startsWith("/thumb/")) {
            String[] parts = path.split("/");
            replyBytes(ex, 200, ("vignette " + parts[3] + " " + parts[2]).getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (path.startsWith("/download/")) {
            Node node = nodes.get(path.substring("/download/".length()));
            String asked = ex.getRequestHeaders().getFirst("Range");
            lastRange = asked;
            Matcher wanted = asked == null || ignoreRange || node == null ? null : Pattern.compile("bytes=(\\d+)-(\\d*)").matcher(asked);
            if (wanted != null && wanted.matches()) {
                int from = Integer.parseInt(wanted.group(1));
                int to = wanted.group(2).isEmpty() ? node.bytes.length - 1 : Math.min(Integer.parseInt(wanted.group(2)), node.bytes.length - 1);
                ex.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + node.bytes.length);
                replyBytes(ex, 206, java.util.Arrays.copyOfRange(node.bytes, from, to + 1));
                return;
            }
            replyBytes(ex, node == null ? 404 : 200, node == null ? new byte[0] : node.bytes);
            return;
        }
        if (path.startsWith("/upload/")) {
            Matcher range = RANGE.matcher(String.valueOf(ex.getRequestHeaders().getFirst("Content-Range")));
            ByteArrayOutputStream buffer = sessions.get(path);
            if (!range.matches() || buffer == null || Long.parseLong(range.group(1)) != buffer.size()) {
                reply(ex, 400, "{\"error\":{\"code\":\"invalidRange\"}}");
                return;
            }
            buffer.write(body);
            if (buffer.size() < Long.parseLong(range.group(3))) {
                reply(ex, 202, "{\"nextExpectedRanges\":[\"" + buffer.size() + "-\"]}");
                return;
            }
            sessions.remove(path);
            String[] parts = path.split("/", 5);
            Node node = parts[2].equals("replace") ? nodes.get(parts[3]) : create(parts[3], parts[4], false);
            node.bytes = buffer.toByteArray();
            reply(ex, 201, json(node));
            return;
        }
        Matcher byPath = BY_PATH.matcher(path);
        if (byPath.matches() && method.equals("GET")) {
            Node node = nodes.get("rootId");
            String[] names = byPath.group(1).split("/");
            for (int i = 0; i < names.length && node != null; i++) {
                String name = names[i];
                String parent = node.id;
                node = i == 0 ? (name.equals("Partage") ? node : null)
                        : nodes.values().stream().filter(n -> parent.equals(n.parent) && n.name.equals(name)).findFirst().orElse(null);
            }
            reply(ex, node == null ? 404 : 200, node == null ? "{\"error\":{\"code\":\"itemNotFound\"}}" : json(node));
            return;
        }
        Matcher item = ITEM.matcher(path);
        if (!item.matches()) {
            reply(ex, 404, "{\"error\":{\"code\":\"inconnu\"}}");
            return;
        }
        if (failNext != 0) {
            int status = failNext;
            failNext = 0;
            reply(ex, status, "{\"error\":{\"code\":\"simulé\"}}");
            return;
        }
        Node node = nodes.get(item.group(1));
        String rest = item.group(2);
        if (node == null) {
            reply(ex, 404, "{\"error\":{\"code\":\"itemNotFound\"}}");
            return;
        }
        String key = method + " " + rest;
        if (key.equals("GET ")) {
            reply(ex, 200, json(node));
        } else if (key.equals("GET /children")) {
            List<String> children = nodes.values().stream().filter(n -> node.id.equals(n.parent)).map(SharePointPhotoStoreTests::json).toList();
            reply(ex, 200, "{\"value\":[" + String.join(",", children) + "]}");
        } else if (key.equals("POST /children")) {
            Matcher name = Pattern.compile("\"name\":\"([^\"]+)\"").matcher(text);
            name.find();
            boolean taken = nodes.values().stream().anyMatch(n -> node.id.equals(n.parent) && n.name.equalsIgnoreCase(name.group(1)));
            reply(ex, taken ? 409 : 201, taken ? "{\"error\":{\"code\":\"nameAlreadyExists\"}}" : json(create(node.id, name.group(1), true)));
        } else if (key.equals("GET /thumbnails")) {
            String spec = query.substring(query.indexOf('=') + 1);
            reply(ex, 200, "{\"value\":[{\"id\":\"0\",\"" + spec + "\":{\"url\":\"" + base() + "/thumb/" + node.id + "/" + spec + "\"}}]}");
        } else if (key.equals("PUT /content")) {
            node.bytes = body;
            reply(ex, 200, json(node));
        } else if (key.equals("POST /createUploadSession")) {
            String url = "/upload/replace/" + node.id;
            sessions.put(url, new ByteArrayOutputStream());
            reply(ex, 200, "{\"uploadUrl\":\"" + base() + url + "\"}");
        } else if (key.equals("PATCH ")) {
            Matcher parent = Pattern.compile("\"id\":\"([^\"]+)\"").matcher(text);
            Matcher name = Pattern.compile("\"name\":\"([^\"]+)\"").matcher(text);
            String newParent = parent.find() ? parent.group(1) : node.parent;
            String newName = name.find() ? name.group(1) : node.name;
            // Comme SharePoint : un déplacement ou un renommage vers un nom déjà pris est refusé
            boolean taken = nodes.values().stream().anyMatch(n -> n != node && newParent.equals(n.parent) && n.name.equalsIgnoreCase(newName));
            if (taken) {
                reply(ex, 409, "{\"error\":{\"code\":\"nameAlreadyExists\"}}");
            } else {
                node.parent = newParent;
                node.name = newName;
                reply(ex, 200, json(node));
            }
        } else if (key.equals("DELETE ")) {
            nodes.remove(node.id);
            replyBytes(ex, 204, new byte[0]);
        } else if (method.equals("PUT") && rest.startsWith(":/") && rest.endsWith(":/content")) {
            Node created = create(node.id, rest.substring(2, rest.length() - ":/content".length()), false);
            created.bytes = body;
            reply(ex, 201, json(created));
        } else if (method.equals("POST") && rest.startsWith(":/") && rest.endsWith(":/createUploadSession")) {
            String url = "/upload/new/" + node.id + "/" + rest.substring(2, rest.length() - ":/createUploadSession".length());
            sessions.put(url, new ByteArrayOutputStream());
            reply(ex, 200, "{\"uploadUrl\":\"" + base() + url.replace(" ", "%20") + "\"}");
        } else {
            reply(ex, 404, "{\"error\":{\"code\":\"inconnu\"}}");
        }
    }

    /** Nouvel élément ; un nom déjà pris dans le dossier est renommé (« plage 1.jpg »), comme le fait SharePoint. */
    private static Node create(String parent, String name, boolean folder) {
        String free = name;
        for (int n = 1; ; n++) {
            String candidate = free;
            if (nodes.values().stream().noneMatch(x -> parent.equals(x.parent) && x.name.equalsIgnoreCase(candidate))) {
                break;
            }
            int dot = name.lastIndexOf('.');
            free = dot < 0 ? name + " " + n : name.substring(0, dot) + " " + n + name.substring(dot);
        }
        Node node = new Node((folder ? "d" : "f") + ++sequence, free, parent, folder);
        nodes.put(node.id, node);
        return node;
    }

    private static String json(Node node) {
        String kind = node.folder ? "\"folder\":{\"childCount\":0}" : "\"file\":{\"mimeType\":\"" + mime(node.name) + "\"}";
        return "{\"id\":\"" + node.id + "\",\"name\":\"" + node.name + "\",\"size\":" + node.bytes.length + "," + kind
                + ",\"lastModifiedDateTime\":\"2026-10-01T10:00:00Z\",\"lastModifiedBy\":{\"user\":{\"displayName\":\"Marie Curie\"}}"
                + ",\"@microsoft.graph.downloadUrl\":\"" + base() + "/download/" + node.id + "\"}";
    }

    private static String mime(String name) {
        String lower = name.toLowerCase();
        return lower.endsWith(".docx") ? "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                : lower.endsWith(".mp4") ? "video/mp4" : lower.endsWith(".png") ? "image/png"
                : lower.endsWith(".webp") ? "image/webp" : "image/jpeg";
    }

    private static void reply(HttpExchange ex, int status, String body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "application/json");
        replyBytes(ex, status, body.getBytes(StandardCharsets.UTF_8));
    }

    private static void replyBytes(HttpExchange ex, int status, byte[] body) throws IOException {
        ex.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        }
        ex.close();
    }
}
