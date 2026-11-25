package asso.gestion.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;

import java.time.Duration;
import java.time.Instant;

/**
 * Authentification de l'application auprès de Microsoft Entra ID par certificat (assertion client signée,
 * méthode {@code private_key_jwt}) lors de l'échange du code d'autorisation contre les jetons.
 * <p>
 * Le client de jetons déclaré ici est utilisé par {@link SecurityConfig} ({@code tokenEndpoint}). Un avertissement est
 * journalisé au démarrage si le certificat expire dans moins de 30 jours.
 */
@Configuration
public class EntraClientAuthenticationConfig {

    private static final Logger log = LoggerFactory.getLogger(EntraClientAuthenticationConfig.class);
    /** Délai avant expiration du certificat à partir duquel un avertissement est journalisé au démarrage. */
    private static final Duration EXPIRY_WARNING = Duration.ofDays(30);

    @Bean
    EntraClientCertificate entraClientCertificate(OrgSecurityProperties properties) {
        EntraClientCertificate certificate = EntraClientCertificate.load(properties.getClientCertificate());
        Instant notAfter = certificate.notAfter();
        if (Instant.now().plus(EXPIRY_WARNING).isAfter(notAfter)) {
            log.warn("Le certificat client Entra ID (x5t={}) expire le {} : renouvelez-le (scripts/azure/entra-app.sh)",
                    certificate.sha1Thumbprint(), notAfter);
        } else {
            log.info("Certificat client Entra ID chargé (x5t={}, valide jusqu'au {})", certificate.sha1Thumbprint(), notAfter);
        }
        return certificate;
    }

    @Bean
    OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> authorizationCodeTokenResponseClient(
            EntraClientCertificate certificate) {
        RestClientAuthorizationCodeTokenResponseClient client = new RestClientAuthorizationCodeTokenResponseClient();
        client.addParametersConverter(certificate.clientAssertionConverter());
        return client;
    }
}
