package asso.gestion.config;

import asso.gestion.DevUiApplication;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.test.context.ActiveProfiles;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ce que le serveur réel (Tomcat, sans MockMvc) envoie à l'ouverture de l'application, sur un téléphone :
 * <ul>
 *   <li>ce qui est textuel — programme, styles, pages, réponses de l'API — part <b>compressé</b> quand le navigateur
 *       le demande ;</li>
 *   <li>les fichiers du programme dont le nom porte l'empreinte du contenu ({@code main-….js}, {@code chunk-….js},
 *       {@code polyfills-….js}, {@code styles-….css}) sont <b>gardés un an</b> par l'appareil : leur nom change à
 *       chaque version ;</li>
 *   <li>la page d'entrée, les fichiers sans empreinte et les données de l'API ne sont <b>jamais gardés</b> : une
 *       nouvelle version, ou une nouvelle identité de l'association, est prise à l'ouverture suivante. Un nom à
 *       empreinte que cette version ne connaît pas non plus : garder un an « ce fichier n'existe pas » priverait
 *       l'appareil du fichier après un retour à la version précédente.</li>
 * </ul>
 * Session simulée par {@code /dev-login} ({@link DevUiApplication.DevLogin}) : la configuration de sécurité réelle
 * reste appliquée.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(DevUiApplication.DevLogin.class)
class StaticFilesDeliveryTests {

    private static final String ONE_YEAR = "max-age=31536000, private, immutable";

    @Value("${local.server.port}")
    private int port;

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER).build();
    /** Cookies de la session d'un membre */
    private String session;

    @BeforeEach
    void signIn() throws Exception {
        HttpResponse<byte[]> login = http.send(HttpRequest.newBuilder(uri("/dev-login?as=membre")).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        List<String> cookies = new ArrayList<>();
        login.headers().allValues("set-cookie").forEach(cookie -> cookies.add(cookie.split(";", 2)[0]));
        assertFalse(cookies.isEmpty(), "la connexion simulée ouvre une session");
        session = String.join("; ", cookies);
    }

    @Test
    void theProgramIsCompressedAndKeptOneYear() throws Exception {
        String main = named("(main-[A-Za-z0-9_-]{8}\\.js)");
        byte[] file = file(main);

        HttpResponse<byte[]> compressed = get("/" + main, true, "Accept-Encoding", "gzip");
        assertEquals(200, compressed.statusCode());
        assertEquals("gzip", header(compressed, "content-encoding"));
        assertTrue(compressed.body().length < file.length / 2,
                "le programme part compressé : " + compressed.body().length + " octets pour " + file.length);
        assertArrayEquals(file, gunzip(compressed.body()), "décompressé, c'est le fichier");
        assertTrue(header(compressed, "vary").toLowerCase().contains("accept-encoding"), header(compressed, "vary"));
        keptOneYear(compressed);

        // Navigateur qui ne demande pas de compression : le fichier tel quel, gardé de même
        HttpResponse<byte[]> plain = get("/" + main, true);
        assertEquals(200, plain.statusCode());
        assertEquals("", header(plain, "content-encoding"));
        assertArrayEquals(file, plain.body());
        keptOneYear(plain);

        // Tous les fichiers chargés à la demande sont gardés, même ceux sous le seuil de compression de Tomcat.
        String chunk = null;
        for (Resource other : chunks()) {
            String path = "/" + other.getFilename();
            keptOneYear(get(path, true));
            if (chunk == null && other.contentLength() >= 2_048) {
                chunk = path;
            }
        }
        assertNotNull(chunk, "un fichier chargé à la demande atteint le seuil de compression de 2 ko");

        // Les autres fichiers à empreinte : styles, compléments du navigateur, écran chargé à la demande
        for (String path : List.of("/" + named("(styles-[A-Za-z0-9_-]{8}\\.css)"), "/" + named("(polyfills-[A-Za-z0-9_-]{8}\\.js)"), chunk)) {
            HttpResponse<byte[]> answer = get(path, true, "Accept-Encoding", "gzip");
            assertEquals(200, answer.statusCode(), path);
            assertEquals("gzip", header(answer, "content-encoding"), path);
            assertArrayEquals(file(path.substring(1)), gunzip(answer.body()), path);
            keptOneYear(answer);
        }
    }

    @Test
    void whatHasNoFingerprintIsNeverKept() throws Exception {
        for (String path : List.of("/", "/index.html", "/planning", "/boot.js", "/installation.js", "/sw.js", "/logo.png", "/favicon.png",
                "/manifest.webmanifest", "/offline.html", "/icons/icon-192.png", "/3rdpartylicenses.txt", "/api/me", "/api/settings")) {
            HttpResponse<byte[]> answer = get(path, true, "Accept-Encoding", "gzip");
            assertEquals(200, answer.statusCode(), path);
            neverKept(answer, path);
        }
        // La page d'entrée est compressée comme le reste, et nomme les fichiers à empreinte de cette version
        HttpResponse<byte[]> index = get("/", true, "Accept-Encoding", "gzip");
        String page = "gzip".equals(header(index, "content-encoding")) ? new String(gunzip(index.body()), StandardCharsets.UTF_8)
                : new String(index.body(), StandardCharsets.UTF_8);
        assertTrue(page.contains(named("(main-[A-Za-z0-9_-]{8}\\.js)")), page);
    }

    @Test
    void aFingerprintedNameThisVersionDoesNotKnowIsNotKept() throws Exception {
        for (String path : List.of("/main-AAAAAAAA.js", "/chunk-AAAAAAAA.js", "/polyfills-AAAAAAAA.js", "/styles-AAAAAAAA.css")) {
            HttpResponse<byte[]> answer = get(path, true, "Accept-Encoding", "gzip");
            assertEquals(404, answer.statusCode(), path);
            neverKept(answer, path);
        }
        // Le nom d'un fichier du programme, ailleurs qu'à la racine ou suivi d'autre chose : rien n'y répond, rien n'est gardé
        String main = named("(main-[A-Za-z0-9_-]{8}\\.js)");
        for (String path : List.of("/" + main + ".map", "/icons/" + main, "/api/" + main)) {
            HttpResponse<byte[]> answer = get(path, true);
            assertEquals(404, answer.statusCode(), path);
            neverKept(answer, path);
        }
    }

    @Test
    void withoutASessionTheProgramIsNeitherServedNorKept() throws Exception {
        HttpResponse<byte[]> answer = get("/" + named("(main-[A-Za-z0-9_-]{8}\\.js)"), false, "Accept-Encoding", "gzip");
        assertNotEquals(200, answer.statusCode());
        neverKept(answer, "sans session");
        assertTrue(answer.body().length < 5_000, "aucun programme dans la réponse : " + answer.body().length + " octets");
    }

    @Test
    void apiAnswersAreCompressedButNeverKept() throws Exception {
        HttpResponse<byte[]> plain = get("/api/dashboard", true);
        assertEquals(200, plain.statusCode());
        assertTrue(plain.body().length > 4_096, "réponse d'essai assez longue pour être compressée : " + plain.body().length);

        HttpResponse<byte[]> compressed = get("/api/dashboard", true, "Accept-Encoding", "gzip");
        assertEquals(200, compressed.statusCode());
        assertEquals("gzip", header(compressed, "content-encoding"));
        assertTrue(compressed.body().length < plain.body().length / 2, compressed.body().length + " octets pour " + plain.body().length);
        assertTrue(new String(gunzip(compressed.body()), StandardCharsets.UTF_8).startsWith("{"));
        neverKept(compressed, "/api/dashboard");
        neverKept(plain, "/api/dashboard");
    }

    private static void keptOneYear(HttpResponse<byte[]> answer) {
        String path = answer.uri().getPath();
        assertEquals(200, answer.statusCode(), path);
        assertEquals(ONE_YEAR, header(answer, "cache-control"), path);
        // Ni l'un ni l'autre : ils contrediraient la durée de garde pour un navigateur ancien
        assertEquals("", header(answer, "pragma"), path);
        assertEquals("", header(answer, "expires"), path);
    }

    private static void neverKept(HttpResponse<byte[]> answer, String path) {
        String cache = header(answer, "cache-control");
        assertTrue(cache.contains("no-store"), path + " : " + cache);
        assertFalse(cache.contains("31536000") || cache.contains("immutable"), path + " : " + cache);
    }

    private HttpResponse<byte[]> get(String path, boolean signedIn, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).GET();
        if (signedIn) {
            request.header("Cookie", session);
        }
        for (int i = 0; i + 1 < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private static String header(HttpResponse<?> answer, String name) {
        return String.join(", ", answer.headers().allValues(name));
    }

    /** Nom d'un fichier à empreinte, tel que la page d'entrée de cette construction le cite. */
    private static String named(String pattern) throws IOException {
        Matcher found = Pattern.compile(pattern).matcher(new String(file("index.html"), StandardCharsets.UTF_8));
        assertTrue(found.find(), "la page d'entrée cite " + pattern);
        return found.group(1);
    }

    private static Resource[] chunks() throws IOException {
        Resource[] chunks = new PathMatchingResourcePatternResolver().getResources("classpath:/static/chunk-*.js");
        assertTrue(chunks.length > 0, "la construction compte des fichiers chargés à la demande");
        return chunks;
    }

    private static byte[] file(String name) throws IOException {
        return new ClassPathResource("static/" + name).getContentAsByteArray();
    }

    private static byte[] gunzip(byte[] bytes) throws IOException {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            return in.readAllBytes();
        }
    }
}
