package asso.gestion.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Redirections sur le serveur réel (Tomcat, sans MockMvc) : l'en-tête {@code Location} porte une adresse complète,
 * construite avec l'adresse publique transmise par l'ingress ({@code X-Forwarded-Proto}, {@code X-Forwarded-Host}).
 * Depuis Spring Boot 4.2 et Spring Security 7, ces adresses seraient relatives sans les réglages
 * {@code server.tomcat.servlet.use-relative-redirects} et {@code server.request.header.forwarded.strategy}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class RedirectionsTests {

    @Value("${local.server.port}")
    private int port;

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @Test
    void lesRedirectionsPortentUneAdresseCompleteAvecLAdressePubliqueTransmise() throws Exception {
        String local = "http://localhost:" + port;

        // Navigateur non connecté, sans ingress : redirection vers la connexion Microsoft, à l'adresse du serveur
        HttpResponse<String> direct = get("/", "Accept", "text/html");
        assertEquals(302, direct.statusCode());
        assertEquals(local + "/oauth2/authorization/azure", location(direct));

        // Derrière l'ingress HTTPS : l'adresse publique, en https
        HttpResponse<String> proxied = get("/", "Accept", "text/html", "X-Forwarded-Proto", "https", "X-Forwarded-Host", "asso.example");
        assertEquals(302, proxied.statusCode());
        assertEquals("https://asso.example/oauth2/authorization/azure", location(proxied));

        // Demande d'autorisation : l'adresse de retour donnée à Microsoft est l'adresse publique
        HttpResponse<String> authorization = get("/oauth2/authorization/azure", "X-Forwarded-Proto", "https", "X-Forwarded-Host", "asso.example");
        assertEquals(302, authorization.statusCode());
        assertTrue(location(authorization).contains("&redirect_uri=https://asso.example/login/oauth2/code/azure&"), location(authorization));
        assertTrue(location(authorization).contains("&code_challenge_method=S256"), location(authorization));

        // Retour de Microsoft refusé : page d'erreur de connexion, en adresse complète elle aussi
        HttpResponse<String> failure = get("/login/oauth2/code/azure?error=access_denied&state=inconnu", "Accept", "text/html");
        assertEquals(302, failure.statusCode());
        assertTrue(location(failure).startsWith(local + "/"), location(failure));

        // L'API ne redirige jamais : 401
        assertEquals(401, get("/api/me", "Accept", "application/json").statusCode());
    }

    private HttpResponse<String> get(String path, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        for (int i = 0; i + 1 < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String location(HttpResponse<String> response) {
        return response.headers().firstValue("location").orElse("");
    }
}
