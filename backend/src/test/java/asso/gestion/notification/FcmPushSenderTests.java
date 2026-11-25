package asso.gestion.notification;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** Envoi du signal de réveil par Firebase Cloud Messaging, face à un faux serveur Google local. */
class FcmPushSenderTests {

    private final ObjectMapper json = new ObjectMapper();
    private final List<String> assertions = new CopyOnWriteArrayList<>();
    private final List<JsonNode> messages = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private KeyPair keys;
    private String base;

    @BeforeEach
    void startFakeGoogle() throws Exception {
        keys = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> {
            String form = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            for (String pair : form.split("&")) {
                if (pair.startsWith("assertion=")) {
                    assertions.add(URLDecoder.decode(pair.substring("assertion=".length()), StandardCharsets.UTF_8));
                }
            }
            reply(exchange, 200, "{\"access_token\":\"jeton-google-" + assertions.size() + "\",\"expires_in\":3600}");
        });
        server.createContext("/v1/projects/asso-test/messages:send", exchange -> {
            JsonNode message = json.readTree(exchange.getRequestBody()).path("message");
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            String token = message.path("token").asText();
            if (auth == null || !auth.startsWith("Bearer jeton-google-")) {
                reply(exchange, 401, "{\"error\":{\"status\":\"UNAUTHENTICATED\"}}");
            } else if (token.startsWith("inconnu")) {
                reply(exchange, 404, "{\"error\":{\"code\":404,\"status\":\"NOT_FOUND\",\"details\":[{\"errorCode\":\"UNREGISTERED\"}]}}");
            } else if (token.startsWith("panne")) {
                reply(exchange, 503, "{\"error\":{\"status\":\"UNAVAILABLE\"}}");
            } else {
                messages.add(message);
                reply(exchange, 200, "{\"name\":\"projects/asso-test/messages/1\"}");
            }
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopFakeGoogle() {
        server.stop(0);
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private String serviceAccount() throws Exception {
        String pem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8)).encodeToString(keys.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
        return json.writeValueAsString(Map.of("type", "service_account", "project_id", "asso-test", "private_key_id", "cle-1",
                "private_key", pem, "client_email", "push@asso-test.iam.gserviceaccount.com", "token_uri", base + "/token"));
    }

    @Test
    void sendsAContentFreeHighPrioritySignalWithAServiceAccountToken() throws Exception {
        // Compte de service encodé en Base64, comme dans la variable ORG_FCM_SERVICE_ACCOUNT
        FcmPushSender sender = new FcmPushSender(Base64.getEncoder().encodeToString(serviceAccount().getBytes(StandardCharsets.UTF_8)), base, json);
        assertTrue(sender.configured());

        assertEquals(PushSender.Result.SENT, sender.wake("jeton-appareil-1"));
        assertEquals(PushSender.Result.SENT, sender.wake("jeton-appareil-2"));
        assertEquals(PushSender.Result.UNREGISTERED, sender.wake("inconnu-1"));
        assertEquals(PushSender.Result.FAILED, sender.wake("panne-1"));

        // Une seule demande de jeton Google (conservé), signée par la clé du compte de service
        assertEquals(1, assertions.size());
        SignedJWT jwt = SignedJWT.parse(assertions.getFirst());
        assertTrue(jwt.verify(new RSASSAVerifier((RSAPublicKey) keys.getPublic())));
        assertEquals("push@asso-test.iam.gserviceaccount.com", jwt.getJWTClaimsSet().getIssuer());
        assertEquals(List.of(base + "/token"), jwt.getJWTClaimsSet().getAudience());
        assertEquals("https://www.googleapis.com/auth/firebase.messaging", jwt.getJWTClaimsSet().getStringClaim("scope"));

        // Message sans contenu de l'association : uniquement le signal, en priorité haute
        assertEquals(2, messages.size());
        JsonNode message = messages.getFirst();
        assertEquals("jeton-appareil-1", message.get("token").asText());
        assertEquals(Map.of("org", "sync"), json.convertValue(message.get("data"), Map.class));
        assertEquals("HIGH", message.get("android").get("priority").asText());
        assertEquals("org-sync", message.get("android").get("collapse_key").asText());
        assertEquals("86400s", message.get("android").get("ttl").asText());
        assertFalse(message.has("notification"));
    }

    @Test
    void missingOrUnreadableServiceAccountDisablesPushWithoutFailing() throws Exception {
        assertFalse(new FcmPushSender("", base, json).configured());
        assertFalse(new FcmPushSender("pas du json", base, json).configured());
        assertFalse(new FcmPushSender("{\"project_id\":\"asso-test\"}", base, json).configured());
        assertEquals(PushSender.Result.FAILED, new FcmPushSender("", base, json).wake("jeton-appareil-1"));
    }
}
