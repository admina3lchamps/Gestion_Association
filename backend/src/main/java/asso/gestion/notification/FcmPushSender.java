package asso.gestion.notification;

import asso.gestion.config.JsonValues;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ssl.pem.PemContent;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Map;

/**
 * Signal de réveil envoyé par Firebase Cloud Messaging (API HTTP v1) avec le compte de service du projet Firebase
 * ({@code asso.push.fcm-service-account} : fichier JSON du compte de service, directement ou encodé en Base64).
 * <p>
 * Le jeton d'accès Google est obtenu par une assertion JWT signée avec la clé privée du compte de service (RS256), puis
 * conservé jusqu'à son expiration. Le message ne contient aucune donnée de l'association : priorité haute (réveille
 * l'appareil en veille) et clé de regroupement (un seul signal conservé pour un appareil hors ligne).
 * Sans compte de service, ou s'il est illisible, le push est simplement inactif (aucune erreur au démarrage).
 */
@Component
public class FcmPushSender implements PushSender {

    private static final String SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
    private static final String DEFAULT_TOKEN_URI = "https://oauth2.googleapis.com/token";
    private static final Logger log = LoggerFactory.getLogger(FcmPushSender.class);
    /** Donnée du signal : la clé {@code org}. L'application Android ne la lit pas (tout signal reçu lui fait interroger le serveur). */
    private static final Map<String, String> SIGNAL = Map.of("org", "sync");
    /** Clé de regroupement : gérée par Firebase seul, jamais lue par l'application. */
    private static final String COLLAPSE_KEY = "org-sync";

    private record Account(String projectId, String clientEmail, String keyId, PrivateKey privateKey, String tokenUri) {}

    private final Account account;
    private final String fcmUrl;
    private final ObjectMapper json;
    private final RestClient restClient;
    private String accessToken;
    private Instant accessTokenExpiry = Instant.EPOCH;

    public FcmPushSender(@Value("${asso.push.fcm-service-account:}") String serviceAccount,
                         @Value("${asso.push.fcm-url:https://fcm.googleapis.com}") String fcmUrl, ObjectMapper json) {
        this.json = json;
        this.fcmUrl = fcmUrl.replaceAll("/+$", "");
        this.account = load(serviceAccount);
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(10));
        this.restClient = RestClient.builder().requestFactory(factory).build();
        if (account != null) {
            log.info("Notifications push : Firebase Cloud Messaging activé (projet {})", account.projectId());
        }
    }

    @Override
    public boolean configured() {
        return account != null;
    }

    @Override
    public Result wake(String pushToken) {
        if (account == null) {
            return Result.FAILED;
        }
        try {
            restClient.post()
                    .uri(fcmUrl + "/v1/projects/{project}/messages:send", account.projectId())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("message", Map.of(
                            "token", pushToken,
                            "data", SIGNAL,
                            "android", Map.of("priority", "HIGH", "collapse_key", COLLAPSE_KEY, "ttl", "86400s"))))
                    .retrieve()
                    .toBodilessEntity();
            return Result.SENT;
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            String body = e.getResponseBodyAsString();
            if (status == 404 || body.contains("UNREGISTERED") || body.contains("SENDER_ID_MISMATCH")
                    || (status == 400 && body.contains("registration token"))) {
                return Result.UNREGISTERED;
            }
            if (status == 401) {
                invalidateAccessToken();
            }
            log.warn("Notification push refusée par Firebase (HTTP {}) : {}", status, body.length() > 300 ? body.substring(0, 300) : body);
            return Result.FAILED;
        } catch (RestClientException | IllegalStateException e) {
            log.warn("Notification push non envoyée : {}", e.getMessage());
            return Result.FAILED;
        }
    }

    private synchronized void invalidateAccessToken() {
        accessTokenExpiry = Instant.EPOCH;
    }

    /** Jeton d'accès Google (valable une heure), renouvelé une minute avant son expiration. */
    private synchronized String accessToken() {
        Instant now = Instant.now();
        if (accessToken != null && now.isBefore(accessTokenExpiry)) {
            return accessToken;
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "urn:ietf:params:oauth:grant-type:jwt-bearer");
        form.add("assertion", assertion(now));
        JsonNode response = restClient.post()
                .uri(account.tokenUri())
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(JsonNode.class);
        String token = response == null ? null : JsonValues.text(response.path("access_token"), null);
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("Jeton d'accès Firebase absent de la réponse de Google");
        }
        accessToken = token;
        accessTokenExpiry = now.plusSeconds(Math.max(60, JsonValues.asLong(response.path("expires_in"), 3600) - 60));
        return token;
    }

    private String assertion(Instant now) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .issuer(account.clientEmail())
                    .audience(account.tokenUri())
                    .claim("scope", SCOPE)
                    .issueTime(Date.from(now))
                    .expirationTime(Date.from(now.plusSeconds(3600)))
                    .build();
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT)
                    .keyID(account.keyId()).build(), claims);
            jwt.sign(new RSASSASigner(account.privateKey()));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("Signature de l'assertion Firebase impossible", e);
        }
    }

    /** Compte de service (JSON ou JSON encodé en Base64) ; {@code null} s'il est absent ou illisible. */
    private Account load(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            String text = value.strip();
            if (!text.startsWith("{")) {
                text = new String(Base64.getMimeDecoder().decode(text), StandardCharsets.UTF_8);
            }
            JsonNode node = json.readTree(text);
            String projectId = JsonValues.text(node.path("project_id"), "");
            String clientEmail = JsonValues.text(node.path("client_email"), "");
            PrivateKey key = PemContent.of(JsonValues.text(node.path("private_key"), "")).getPrivateKey();
            if (projectId.isBlank() || clientEmail.isBlank() || key == null) {
                throw new IllegalArgumentException("project_id, client_email ou private_key manquant");
            }
            String tokenUri = JsonValues.text(node.path("token_uri"), "");
            return new Account(projectId, clientEmail, JsonValues.text(node.path("private_key_id"), null), key,
                    tokenUri.isBlank() ? DEFAULT_TOKEN_URI : tokenUri);
        } catch (Exception e) {
            log.error("Notifications push désactivées : compte de service Firebase (ORG_FCM_SERVICE_ACCOUNT) illisible : {}", e.getMessage());
            return null;
        }
    }
}
