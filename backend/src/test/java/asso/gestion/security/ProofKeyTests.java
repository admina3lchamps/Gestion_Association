package asso.gestion.security;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationExchange;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationResponse;
import org.springframework.security.oauth2.core.endpoint.PkceParameterNames;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Preuve PKCE de la connexion Microsoft (RFC 7636) : la demande d'autorisation porte {@code code_challenge} (S256),
 * et l'échange du code envoie le {@code code_verifier} correspondant, en plus de l'assertion signée par le certificat
 * de l'application. Un code d'autorisation intercepté est ainsi inutilisable sans le secret gardé dans la session.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class ProofKeyTests {

    @Autowired private MockMvc mvc;
    @Autowired private ClientRegistrationRepository registrations;
    @Autowired private OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> tokenClient;

    @Test
    void laDemandePorteLaPreuveEtLEchangeDuCodeEnvoieSonSecret() throws Exception {
        // 1. Demande d'autorisation : code_challenge = SHA-256 du secret gardé dans la session, jamais le secret
        MockHttpSession session = new MockHttpSession();
        MvcResult result = mvc.perform(get("/oauth2/authorization/azure").session(session))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        String location = result.getResponse().getRedirectedUrl();
        assertNotNull(location);
        Map<String, String> query = UriComponentsBuilder.fromUriString(location).build().getQueryParams().toSingleValueMap();
        assertEquals("S256", query.get(PkceParameterNames.CODE_CHALLENGE_METHOD), location);
        String challenge = query.get(PkceParameterNames.CODE_CHALLENGE);
        assertNotNull(challenge, location);

        OAuth2AuthorizationRequest saved = savedRequest(session);
        String verifier = saved.getAttribute(PkceParameterNames.CODE_VERIFIER);
        assertNotNull(verifier, "secret PKCE gardé dans la session");
        assertTrue(verifier.length() >= 43, "secret d'au moins 43 caractères (RFC 7636)");
        assertFalse(location.contains(verifier), "le secret ne part pas dans la demande");
        String expected = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        assertEquals(expected, challenge);
        // Le reste de la demande ne change pas : domaine du tenant, état, nonce
        assertNotNull(query.get("domain_hint"), location);
        assertNotNull(query.get("state"), location);
        assertNotNull(query.get("nonce"), location);

        // 2. Échange du code : le secret est envoyé avec l'assertion signée par le certificat, sans secret client
        AtomicReference<String> body = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/token", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] json = "{\"access_token\":\"jeton\",\"token_type\":\"Bearer\",\"expires_in\":3600}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, json.length);
            exchange.getResponseBody().write(json);
            exchange.close();
        });
        server.start();
        try {
            ClientRegistration azure = registrations.findByRegistrationId("azure");
            ClientRegistration registration = ClientRegistration.withClientRegistration(azure)
                    .scope(azure.getScopes())
                    .tokenUri("http://localhost:" + server.getAddress().getPort() + "/token")
                    .build();
            OAuth2AuthorizationResponse response = OAuth2AuthorizationResponse.success("code-recu")
                    .redirectUri(saved.getRedirectUri()).state(saved.getState()).build();
            OAuth2AccessTokenResponse token = tokenClient.getTokenResponse(
                    new OAuth2AuthorizationCodeGrantRequest(registration, new OAuth2AuthorizationExchange(saved, response)));
            assertEquals("jeton", token.getAccessToken().getTokenValue());
        } finally {
            server.stop(0);
        }
        Map<String, String> form = form(body.get());
        assertEquals("authorization_code", form.get("grant_type"));
        assertEquals("code-recu", form.get("code"));
        assertEquals(verifier, form.get(PkceParameterNames.CODE_VERIFIER));
        assertEquals("urn:ietf:params:oauth:client-assertion-type:jwt-bearer", form.get("client_assertion_type"));
        assertNotNull(form.get("client_assertion"));
        assertFalse(form.containsKey("client_secret"));
    }

    /** Demande d'autorisation que Spring Security a rangée dans la session (une seule, sous sa clé habituelle). */
    private static OAuth2AuthorizationRequest savedRequest(MockHttpSession session) {
        String prefix = HttpSessionOAuth2AuthorizationRequestRepository.class.getName();
        for (String name : Collections.list(session.getAttributeNames())) {
            if (name.startsWith(prefix) && session.getAttribute(name) instanceof OAuth2AuthorizationRequest request) {
                return request;
            }
        }
        throw new AssertionError("aucune demande d'autorisation dans la session : " + Collections.list(session.getAttributeNames()));
    }

    private static Map<String, String> form(String body) {
        assertNotNull(body, "le point d'échange du code n'a pas été appelé");
        Map<String, String> values = new HashMap<>();
        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            values.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return values;
    }
}
