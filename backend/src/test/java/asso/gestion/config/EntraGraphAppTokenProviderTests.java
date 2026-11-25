package asso.gestion.config;

import com.sun.net.httpserver.HttpServer;
import asso.gestion.security.EntraClientCertificate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Jeton d'application Microsoft Graph : gardé en mémoire tant qu'il est valide (environ une heure), et oubliable à la
 * demande. Un jeton délivré avant l'ajout d'une permission dans Entra ID ne la porte pas : sans cet oubli, la permission
 * accordée resterait sans effet jusqu'à l'expiration du jeton.
 */
class EntraGraphAppTokenProviderTests {

    private static <T> ObjectProvider<T> provider(T value) {
        return new ObjectProvider<>() {
            @Override public T getObject() { return value; }
            @Override public T getObject(Object... args) { return value; }
            @Override public T getIfAvailable() { return value; }
            @Override public T getIfUnique() { return value; }
        };
    }

    @Test
    void tokenIsCachedUntilForgotten() throws Exception {
        AtomicInteger issued = new AtomicInteger();
        HttpServer entra = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        entra.createContext("/token", ex -> {
            String form = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            boolean expected = form.contains("grant_type=client_credentials") && form.contains("client_assertion=")
                    && form.contains("scope=https%3A%2F%2Fgraph.microsoft.com%2F.default");
            byte[] reply = ("{\"access_token\":\"jeton-" + issued.incrementAndGet()
                    + "\",\"token_type\":\"Bearer\",\"expires_in\":3600}").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(expected ? 200 : 400, reply.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(reply);
            }
        });
        entra.start();
        try {
            YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
            yaml.setResources(new ClassPathResource("application-test.yml"));
            EntraClientCertificate certificate = EntraClientCertificate.load(yaml.getObject().getProperty("asso.security.client-certificate"));
            String endpoint = "http://localhost:" + entra.getAddress().getPort();
            ClientRegistrationRepository registrations = new InMemoryClientRegistrationRepository(
                    ClientRegistration.withRegistrationId("azure")
                            .clientId("client-id")
                            .clientAuthenticationMethod(ClientAuthenticationMethod.PRIVATE_KEY_JWT)
                            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                            .redirectUri("https://app.example/login/oauth2/code/azure")
                            .authorizationUri(endpoint + "/authorize")
                            .tokenUri(endpoint + "/token")
                            .build());
            EntraGraphAppTokenProvider tokens = new EntraGraphAppTokenProvider(provider(registrations), provider(certificate));

            // Rien à oublier avant la première demande
            assertDoesNotThrow(tokens::forget);
            assertEquals("jeton-1", tokens.accessToken());
            assertEquals("jeton-1", tokens.accessToken(), "jeton gardé en mémoire tant qu'il est valide");
            assertEquals(1, issued.get());

            tokens.forget();
            assertEquals("jeton-2", tokens.accessToken(), "nouveau jeton demandé à Entra ID après l'oubli");
            assertEquals("jeton-2", tokens.accessToken());
            assertEquals(2, issued.get());
        } finally {
            entra.stop(0);
        }
    }
}
