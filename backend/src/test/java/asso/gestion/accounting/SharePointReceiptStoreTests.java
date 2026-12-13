package asso.gestion.accounting;

import asso.gestion.config.AppEnvironment;
import asso.gestion.config.GraphAppTokenProvider;
import asso.gestion.sharepoint.SharePointBackupFolder;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ce que la comptabilité range dans SharePoint — justificatifs, et export hebdomadaire ({@link ExportHebdomadaire}) :
 * Microsoft Graph est simulé par un serveur HTTP local qui tient un petit arbre de dossiers et de fichiers. Tout se
 * fait au nom de l'application, sous le dossier réservé ; rien n'est lu ailleurs.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(SharePointReceiptStoreTests.Config.class)
class SharePointReceiptStoreTests {

    private record Call(String method, String path, String authorization) {}

    /** Élément du lecteur simulé ; « root » est la racine de la bibliothèque. */
    private static final class Node {
        final String id;
        final String name;
        final String parent;
        final boolean folder;
        byte[] bytes = new byte[0];

        Node(String id, String name, String parent, boolean folder) {
            this.id = id;
            this.name = name;
            this.parent = parent;
            this.folder = folder;
        }
    }

    /** Jeton d'application simulé : gardé en mémoire comme le vrai, remplacé par {@link #next} quand il est oublié. */
    static class TestTokens implements GraphAppTokenProvider {
        volatile String token = "jeton-application";
        volatile String next;
        volatile int forgotten;

        @Override
        public String accessToken() {
            return token;
        }

        @Override
        public void forget() {
            forgotten++;
            if (next != null) {
                token = next;
            }
        }
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        TestTokens applicationToken() {
            return new TestTokens();
        }
    }

    private static final Map<String, Node> nodes = new LinkedHashMap<>();
    private static final Map<String, ByteArrayOutputStream> sessions = new LinkedHashMap<>();
    private static final List<Call> calls = new CopyOnWriteArrayList<>();
    /** En-têtes Authorization que Graph refuse (403) : jetons sans permission sur les fichiers */
    private static final Set<String> refused = ConcurrentHashMap.newKeySet();
    /** Statut répondu à toutes les demandes (0 : fonctionnement normal) */
    private static volatile int failWith;
    private static int sequence;
    private static final HttpServer graph = startGraph();

    @Autowired private SharePointReceiptStore store;
    @Autowired private SharePointBackupFolder reserved;
    @Autowired private TestTokens tokens;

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
        synchronized (nodes) {
            nodes.clear();
            sessions.clear();
            sequence = 0;
            nodes.put("root", new Node("root", "", null, true));
        }
        calls.clear();
        refused.clear();
        failWith = 0;
        // Le jeton simulé est partagé par les tests de la classe : chacun repart du jeton d'origine
        tokens.token = "jeton-application";
        tokens.next = null;
        tokens.forgotten = 0;
    }

    private static String base() {
        return "http://localhost:" + graph.getAddress().getPort();
    }

    private static byte[] bytes(int length, int seed) {
        byte[] data = new byte[length];
        for (int i = 0; i < length; i++) {
            data[i] = (byte) (i * 31 + seed);
        }
        return data;
    }

    private static String pathOf(Node node) {
        List<String> parts = new ArrayList<>();
        for (Node n = node; n != null && n.parent != null; n = nodes.get(n.parent)) {
            parts.add(0, n.name);
        }
        return String.join("/", parts);
    }

    /** Élément posé directement dans le lecteur simulé, dossiers parents compris. */
    private static Node put(String path, byte[] bytes) {
        synchronized (nodes) {
            String[] names = path.split("/");
            Node parent = nodes.get("root");
            for (int i = 0; i < names.length; i++) {
                String name = names[i];
                String parentId = parent.id;
                Node found = nodes.values().stream().filter(n -> parentId.equals(n.parent) && n.name.equals(name)).findFirst().orElse(null);
                parent = found != null ? found : create(parentId, name, i < names.length - 1);
            }
            parent.bytes = bytes;
            return parent;
        }
    }

    /** Élément du lecteur simulé qui se trouve à ce chemin. */
    private static Node at(String path) {
        synchronized (nodes) {
            return nodes.values().stream().filter(n -> n.parent != null && pathOf(n).equals(path)).findFirst()
                    .orElseThrow(() -> new AssertionError("« " + path + " » absent du lecteur"));
        }
    }

    private byte[] read(String itemId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        store.content(itemId, out);
        return out.toByteArray();
    }

    private ReceiptStoreException.Reason refusal(Runnable action) {
        return assertThrows(ReceiptStoreException.class, action::run).getReason();
    }

    @Test
    void depotEtLectureAuNomDeLApplicationSousLeDossierReserve() {
        assertTrue(store.enabled());
        List<String> folder = List.of("Exercice du 2025-10-17");
        byte[] ticket = bytes(1000, 1);
        ReceiptStore.Stored stored = store.put(folder, "2026-01-05_e7_1.jpg", "image/jpeg", ticket);
        Node node = nodes.get(stored.itemId());
        assertEquals("Sauvegardes_Application/Comptabilite/Exercice du 2025-10-17/2026-01-05_e7_1.jpg", pathOf(node));
        assertEquals("2026-01-05_e7_1.jpg", stored.name());
        assertArrayEquals(ticket, node.bytes);
        assertTrue(calls.stream().allMatch(c -> c.authorization() == null || c.authorization().equals("Bearer jeton-application")),
                "au nom de l'application : " + calls);
        assertTrue(calls.stream().anyMatch(c -> "Bearer jeton-application".equals(c.authorization())));

        // Nom déjà pris : numéroté par SharePoint ; fichier de plus de 4 Mo : envoi par session
        assertEquals("2026-01-05_e7_1 1.jpg", store.put(folder, "2026-01-05_e7_1.jpg", "image/jpeg", bytes(10, 2)).name());
        byte[] invoice = bytes(5 * 1024 * 1024, 3);
        ReceiptStore.Stored big = store.put(folder, "2026-01-06_e8_1.pdf", "application/pdf", invoice);
        assertArrayEquals(invoice, nodes.get(big.itemId()).bytes);
        assertEquals(1, nodes.values().stream().filter(n -> n.name.equals("Comptabilite")).count(), "dossiers créés une seule fois");

        // Lecture
        assertArrayEquals(ticket, read(stored.itemId()));
        assertArrayEquals(invoice, read(big.itemId()));

        // Rien n'est lu hors du dossier de la comptabilité, même avec l'identifiant du fichier : ni les sauvegardes
        // (elles contiennent des mots de passe), ni un document des membres, ni un dossier, ni un identifiant inventé
        Node backup = put("Sauvegardes_Application/gestion-association-2026-11-22.json", bytes(20, 4));
        Node document = put("Bureau/Planning.xlsx", bytes(20, 5));
        Node lookalike = put("Sauvegardes_Application/Comptabilite-autre/secret.txt", bytes(20, 6));
        Node folderNode = nodes.values().stream().filter(n -> n.name.equals("Comptabilite")).findFirst().orElseThrow();
        for (String id : List.of(backup.id, document.id, lookalike.id, folderNode.id, "inconnu", "../root", "")) {
            assertEquals(ReceiptStoreException.Reason.NOT_FOUND, refusal(() -> read(id)), "identifiant " + id);
        }
        Node inside = put("Sauvegardes_Application/Comptabilite/Exercice du 2024-10-12/ancien.pdf", bytes(20, 7));
        assertArrayEquals(inside.bytes, read(inside.id));

        // Environnement de développement (il partage la bibliothèque de la production) : ses essais vont sous « dev »,
        // sans se mêler aux justificatifs réels ; chacun relit ceux de l'autre (données de production importées en dev)
        SharePointReceiptStore dev = new SharePointReceiptStore(reserved, new AppEnvironment("dev"));
        ReceiptStore.Stored trial = dev.put(folder, "essai.jpg", "image/jpeg", bytes(10, 9));
        assertEquals("Sauvegardes_Application/Comptabilite/dev/Exercice du 2025-10-17/essai.jpg", pathOf(nodes.get(trial.itemId())));
        assertArrayEquals(bytes(10, 9), read(trial.itemId()));
        ByteArrayOutputStream fromDev = new ByteArrayOutputStream();
        dev.content(stored.itemId(), fromDev);
        assertArrayEquals(ticket, fromDev.toByteArray());

        // Pièces jointes des tâches : sous « Taches » du même dossier réservé ; chaque dossier ne lit que ses fichiers
        String docx = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        ReceiptStore.Stored task = store.put(ReceiptStore.Area.TASKS, List.of("Saison 2025-2026"), "t12_Devis.docx", docx, bytes(30, 8));
        assertEquals("Sauvegardes_Application/Taches/Saison 2025-2026/t12_Devis.docx", pathOf(nodes.get(task.itemId())));
        ByteArrayOutputStream taskFile = new ByteArrayOutputStream();
        store.content(ReceiptStore.Area.TASKS, task.itemId(), taskFile);
        assertArrayEquals(bytes(30, 8), taskFile.toByteArray());
        assertEquals(ReceiptStoreException.Reason.NOT_FOUND, refusal(() -> read(task.itemId())), "fichier d'une tâche lu comme justificatif");
        assertEquals(ReceiptStoreException.Reason.NOT_FOUND, refusal(() -> store.content(ReceiptStore.Area.TASKS, stored.itemId(),
                new ByteArrayOutputStream())), "justificatif lu comme fichier d'une tâche");
        ReceiptStore.Stored devTask = dev.put(ReceiptStore.Area.TASKS, List.of("Saison 2025-2026"), "t12_essai.txt", "text/plain", bytes(5, 1));
        assertEquals("Sauvegardes_Application/Taches/dev/Saison 2025-2026/t12_essai.txt", pathOf(nodes.get(devTask.itemId())));
    }

    @Test
    void retraitDUnFichierNonIndexeSeulementDansSonDossier() {
        ReceiptStore.Stored task = store.put(ReceiptStore.Area.TASKS, List.of("Saison 2025-2026"), "t12_devis.pdf", "application/pdf", bytes(30, 1));
        ReceiptStore.Stored receipt = store.put(List.of("Exercice du 2025-10-17"), "ticket.jpg", "image/jpeg", bytes(30, 2));
        SharePointReceiptStore dev = new SharePointReceiptStore(reserved, new AppEnvironment("dev"));
        ReceiptStore.Stored devTask = dev.put(ReceiptStore.Area.TASKS, List.of("Saison 2025-2026"), "t12_essai.pdf", "application/pdf", bytes(5, 3));

        // Rien n'est retiré hors du dossier demandé : ni une sauvegarde, ni un document des membres, ni un justificatif
        // désigné comme fichier d'une tâche, ni un dossier, ni un identifiant inventé
        Node backup = put("Sauvegardes_Application/gestion-association-2026-11-22.json", bytes(20, 4));
        Node document = put("Bureau/Planning.xlsx", bytes(20, 5));
        Node folderNode = at("Sauvegardes_Application/Taches/Saison 2025-2026");
        int before = nodes.size();
        for (String id : List.of(backup.id, document.id, receipt.itemId(), folderNode.id, "inconnu", "")) {
            assertEquals(ReceiptStoreException.Reason.NOT_FOUND, refusal(() -> store.delete(ReceiptStore.Area.TASKS, id)), "identifiant " + id);
        }
        assertEquals(before, nodes.size());
        assertTrue(calls.stream().noneMatch(c -> c.method().equals("DELETE")), calls.toString());

        // Fichier de son dossier : retiré, au nom de l'application
        store.delete(ReceiptStore.Area.TASKS, task.itemId());
        dev.delete(ReceiptStore.Area.TASKS, devTask.itemId());
        store.delete(ReceiptStore.Area.ACCOUNTING, receipt.itemId());
        assertFalse(nodes.containsKey(task.itemId()));
        assertFalse(nodes.containsKey(devTask.itemId()));
        assertFalse(nodes.containsKey(receipt.itemId()));
        assertEquals(before - 3, nodes.size());
        assertTrue(calls.stream().allMatch(c -> c.authorization() == null || c.authorization().equals("Bearer jeton-application")),
                "au nom de l'application : " + calls);

        // Graph en panne : indisponible, jamais un refus
        ReceiptStore.Stored other = store.put(ReceiptStore.Area.TASKS, List.of("Saison 2025-2026"), "t13.pdf", "application/pdf", bytes(5, 4));
        failWith = 503;
        assertEquals(ReceiptStoreException.Reason.UNAVAILABLE, refusal(() -> store.delete(ReceiptStore.Area.TASKS, other.itemId())));
        failWith = 0;
        assertTrue(nodes.containsKey(other.itemId()));
    }

    @Test
    void jetonPerimeRenouveleEtPannesSansRefus() {
        List<String> folder = List.of("Exercice du 2025-10-17");
        // Jeton délivré avant l'ajout de la permission sur les fichiers : refusé, oublié, redemandé une fois
        refused.add("Bearer jeton-application");
        tokens.next = "jeton-neuf";
        ReceiptStore.Stored stored = store.put(folder, "ticket.jpg", "image/jpeg", bytes(100, 1));
        assertEquals(1, tokens.forgotten);
        assertArrayEquals(bytes(100, 1), nodes.get(stored.itemId()).bytes);

        // Refus qui dure (permission absente) : indisponible, à régler par un administrateur — jamais un refus (403)
        refused.add("Bearer jeton-neuf");
        assertEquals(ReceiptStoreException.Reason.UNAVAILABLE, refusal(() -> store.put(folder, "ticket.jpg", "image/jpeg", bytes(100, 2))));
        assertEquals(ReceiptStoreException.Reason.UNAVAILABLE, refusal(() -> read(stored.itemId())));
        refused.clear();

        // Graph en panne
        failWith = 503;
        assertEquals(ReceiptStoreException.Reason.UNAVAILABLE, refusal(() -> store.put(folder, "ticket.jpg", "image/jpeg", bytes(100, 3))));
        assertEquals(ReceiptStoreException.Reason.UNAVAILABLE, refusal(() -> read(stored.itemId())));
        failWith = 0;
        assertArrayEquals(bytes(100, 1), read(stored.itemId()));
        // Nom de dossier refusé par SharePoint : erreur du stockage, pas une exception inattendue
        assertEquals(ReceiptStoreException.Reason.UNAVAILABLE, refusal(() -> store.put(List.of("a/b"), "ticket.jpg", "image/jpeg", bytes(1, 1))));
    }

    /**
     * Export hebdomadaire de la comptabilité ({@link SharePointExportArchive}) : le classeur complet va sous
     * « Comptabilite/Exports » du même dossier réservé, au nom de l'application.
     */
    @Nested
    class ExportHebdomadaire {

        private static final String FILE = "comptabilite-complete-2026-12-05.xlsx";
        private static final String FOLDER = "Sauvegardes_Application/Comptabilite/Exports";

        @Autowired private SharePointExportArchive archive;

        private static List<String> names(List<ExportArchive.Stored> files) {
            return files.stream().map(ExportArchive.Stored::name).sorted().toList();
        }

        @Test
        void leClasseurEstDeposeRemplaceListeEtRetireSousLeDossierReserve() {
            assertTrue(archive.enabled());
            assertEquals(FOLDER, archive.folder());
            assertEquals("Documents", archive.library());
            // Avant le premier dépôt : aucun fichier, et lire la liste ne crée rien
            assertEquals(List.of(), archive.files());
            assertTrue(calls.stream().allMatch(c -> c.method().equals("GET")), calls.toString());
            assertEquals(1, nodes.size(), "la racine seule");

            // Dépôt : dossiers créés au besoin ; un second dépôt du même jour remplace le fichier, sans le numéroter
            archive.put(FILE, bytes(2000, 1));
            assertArrayEquals(bytes(2000, 1), at(FOLDER + "/" + FILE).bytes);
            archive.put(FILE, bytes(3000, 2));
            assertArrayEquals(bytes(3000, 2), at(FOLDER + "/" + FILE).bytes);
            assertEquals(List.of(FILE), names(archive.files()));
            assertTrue(calls.stream().allMatch(c -> "Bearer jeton-application".equals(c.authorization())), "au nom de l'application : " + calls);

            // La liste est celle de ce dossier, sans ses sous-dossiers : ni justificatif, ni sauvegarde
            put("Sauvegardes_Application/gestion-association-2026-12-04.json", bytes(20, 3));
            put("Sauvegardes_Application/Comptabilite/Exercice du 2025-10-17/ticket.jpg", bytes(20, 4));
            put(FOLDER + "/Archives/comptabilite-complete-2025-01-04.xlsx", bytes(20, 5));
            put(FOLDER + "/comptabilite-complete-2026-11-28.xlsx", bytes(20, 6));
            put(FOLDER + "/notes.txt", bytes(20, 7));
            assertEquals(List.of("comptabilite-complete-2026-11-28.xlsx", FILE, "notes.txt"), names(archive.files()));

            // Retrait d'un fichier de la liste : lui seul part
            ExportArchive.Stored old = archive.files().stream().filter(f -> f.name().equals("comptabilite-complete-2026-11-28.xlsx"))
                    .findFirst().orElseThrow();
            int before = nodes.size();
            archive.delete(old);
            assertEquals(before - 1, nodes.size());
            assertEquals(List.of(FILE, "notes.txt"), names(archive.files()));

            // Environnement de développement (il partage la bibliothèque de la production) : son propre dossier, il ne
            // voit ni ne remplace les exports de la production
            SharePointExportArchive dev = new SharePointExportArchive(reserved, new AppEnvironment("dev"));
            assertEquals("Sauvegardes_Application/Comptabilite/dev/Exports", dev.folder());
            assertEquals(List.of(), dev.files());
            dev.put(FILE, bytes(10, 8));
            assertArrayEquals(bytes(10, 8), at("Sauvegardes_Application/Comptabilite/dev/Exports/" + FILE).bytes);
            assertArrayEquals(bytes(3000, 2), at(FOLDER + "/" + FILE).bytes);
            assertEquals(List.of(FILE), names(dev.files()));
            assertEquals(List.of(FILE, "notes.txt"), names(archive.files()));
        }

        @Test
        void unRefusOuUnePanneDevientUnePhrasePourLesAdministrateurs() {
            // Jeton délivré avant l'ajout de la permission sur les fichiers : refusé, oublié, redemandé une fois
            refused.add("Bearer jeton-application");
            tokens.next = "jeton-neuf";
            archive.put(FILE, bytes(100, 1));
            assertEquals(1, tokens.forgotten);
            assertArrayEquals(bytes(100, 1), at(FOLDER + "/" + FILE).bytes);

            // Refus qui dure : la phrase dit où agir, sans le jeton
            refused.add("Bearer jeton-neuf");
            String denied = assertThrows(ExportArchiveException.class, () -> archive.put(FILE, bytes(100, 2))).getMessage();
            assertTrue(denied.startsWith("Accès refusé par SharePoint : la permission d'application"), denied);
            assertFalse(denied.contains("jeton-neuf"), denied);
            assertTrue(assertThrows(ExportArchiveException.class, archive::files).getMessage().startsWith("Accès refusé par SharePoint"));
            refused.clear();
            assertArrayEquals(bytes(100, 1), at(FOLDER + "/" + FILE).bytes);

            // Graph en panne : dépôt, liste et retrait
            ExportArchive.Stored stored = archive.files().get(0);
            failWith = 503;
            String down = assertThrows(ExportArchiveException.class, () -> archive.put(FILE, bytes(100, 3))).getMessage();
            assertTrue(down.startsWith("SharePoint est momentanément surchargé"), down);
            assertThrows(ExportArchiveException.class, archive::files);
            assertThrows(ExportArchiveException.class, () -> archive.delete(stored));
            failWith = 0;
            assertEquals(List.of(FILE), names(archive.files()));
        }
    }

    // ---------------------------------------------------------------- Microsoft Graph simulé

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
        String authorization = ex.getRequestHeaders().getFirst("Authorization");
        calls.add(new Call(method, path, authorization));
        if (failWith != 0) {
            reply(ex, failWith, "{\"error\":{\"code\":\"serviceNotAvailable\"}}");
            return;
        }
        // Adresses pré-authentifiées données par Graph : sans jeton
        if (path.startsWith("/download/")) {
            Node node = nodes.get(path.substring("/download/".length()));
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
            String[] parts = path.split("/", 4);
            Node node = create(parts[2], parts[3], false);
            node.bytes = buffer.toByteArray();
            reply(ex, 201, json(node));
            return;
        }
        if (refused.contains(String.valueOf(authorization))) {
            reply(ex, 403, "{\"error\":{\"code\":\"accessDenied\",\"message\":\"Access denied\"}}");
            return;
        }
        if (path.equals("/v1.0/sites/contoso.sharepoint.com:/sites/association")) {
            reply(ex, 200, "{\"id\":\"site1\"}");
            return;
        }
        if (path.equals("/v1.0/sites/site1/drives")) {
            reply(ex, 200, "{\"value\":[{\"id\":\"drive1\",\"name\":\"Documents\",\"webUrl\":\"https://contoso.sharepoint.com/sites/association/Docs\"}]}");
            return;
        }
        Matcher byPath = BY_PATH.matcher(path);
        if (byPath.matches() && method.equals("GET")) {
            Node node = nodes.get("root");
            for (String name : byPath.group(1).split("/")) {
                String parent = node == null ? null : node.id;
                node = node == null ? null
                        : nodes.values().stream().filter(n -> parent.equals(n.parent) && n.name.equalsIgnoreCase(name)).findFirst().orElse(null);
            }
            reply(ex, node == null ? 404 : 200, node == null ? "{\"error\":{\"code\":\"itemNotFound\"}}" : json(node));
            return;
        }
        Matcher item = ITEM.matcher(path);
        Node node = item.matches() ? nodes.get(item.group(1)) : null;
        if (node == null) {
            reply(ex, 404, "{\"error\":{\"code\":\"itemNotFound\"}}");
            return;
        }
        String rest = item.group(2);
        String text = new String(body, StandardCharsets.UTF_8);
        boolean replace = String.valueOf(ex.getRequestURI().getRawQuery()).contains("conflictBehavior=replace");
        if (method.equals("GET") && rest.isEmpty()) {
            reply(ex, 200, json(node));
        } else if (method.equals("GET") && rest.equals("/children")) {
            List<String> children = nodes.values().stream().filter(n -> node.id.equals(n.parent)).map(SharePointReceiptStoreTests::json).toList();
            reply(ex, 200, "{\"value\":[" + String.join(",", children) + "]}");
        } else if (method.equals("DELETE") && rest.isEmpty()) {
            nodes.remove(node.id);
            replyBytes(ex, 204, new byte[0]);
        } else if (method.equals("PUT") && rest.startsWith(":/") && rest.endsWith(":/content") && replace && child(node, rest) != null) {
            // Nom déjà pris et remplacement demandé : même élément, nouveau contenu
            Node existing = child(node, rest);
            existing.bytes = body;
            reply(ex, 200, json(existing));
        } else if (method.equals("POST") && rest.equals("/children")) {
            Matcher name = Pattern.compile("\"name\":\"([^\"]+)\"").matcher(text);
            name.find();
            boolean taken = nodes.values().stream().anyMatch(n -> node.id.equals(n.parent) && n.name.equalsIgnoreCase(name.group(1)));
            reply(ex, taken ? 409 : 201, taken ? "{\"error\":{\"code\":\"nameAlreadyExists\"}}" : json(create(node.id, name.group(1), true)));
        } else if (method.equals("PUT") && rest.startsWith(":/") && rest.endsWith(":/content")) {
            Node created = create(node.id, rest.substring(2, rest.length() - ":/content".length()), false);
            created.bytes = body;
            reply(ex, 201, json(created));
        } else if (method.equals("POST") && rest.startsWith(":/") && rest.endsWith(":/createUploadSession")) {
            String url = "/upload/" + node.id + "/" + rest.substring(2, rest.length() - ":/createUploadSession".length());
            sessions.put(url, new ByteArrayOutputStream());
            reply(ex, 200, "{\"uploadUrl\":\"" + base() + url.replace(" ", "%20") + "\"}");
        } else {
            reply(ex, 404, "{\"error\":{\"code\":\"inconnu\"}}");
        }
    }

    /** Fichier de ce dossier que désigne une adresse « :/nom:/content » ; null s'il n'existe pas. */
    private static Node child(Node folder, String rest) {
        String name = rest.substring(2, rest.length() - ":/content".length());
        return nodes.values().stream().filter(n -> folder.id.equals(n.parent) && !n.folder && n.name.equalsIgnoreCase(name)).findFirst().orElse(null);
    }

    /** Nouvel élément ; un nom de fichier déjà pris dans le dossier est numéroté (« ticket 1.jpg »), comme le fait SharePoint. */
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
        Node parent = node.parent == null ? null : nodes.get(node.parent);
        String parentPath = parent == null ? "" : pathOf(parent);
        return "{\"id\":\"" + node.id + "\",\"name\":\"" + node.name + "\",\"size\":" + node.bytes.length + ","
                + (node.folder ? "\"folder\":{\"childCount\":0}" : "\"file\":{\"mimeType\":\"application/octet-stream\"}")
                + ",\"parentReference\":{\"driveId\":\"drive1\",\"path\":\"/drives/drive1/root:"
                + (parentPath.isEmpty() ? "" : "/" + parentPath.replace(" ", "%20")) + "\"}"
                + (node.folder ? "" : ",\"@microsoft.graph.downloadUrl\":\"" + base() + "/download/" + node.id + "\"") + "}";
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
