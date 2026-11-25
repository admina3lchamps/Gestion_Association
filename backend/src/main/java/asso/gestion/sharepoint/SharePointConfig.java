package asso.gestion.sharepoint;

import asso.gestion.security.EntraClientCertificate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.OAuth2AuthorizationContext;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.endpoint.RestClientRefreshTokenTokenResponseClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;

import java.util.Map;

/**
 * Configuration de l'accès à Microsoft Graph au nom de l'utilisateur (documents SharePoint) : gestionnaire de jetons
 * utilisé par {@link AuthorizedClientGraphTokenProvider}.
 */
@Configuration
@EnableConfigurationProperties(SharePointProperties.class)
public class SharePointConfig {

    /**
     * Fournit le jeton Microsoft Graph de l'utilisateur obtenu à la connexion et le renouvelle avec le jeton
     * d'actualisation (portée offline_access), en authentifiant l'application par certificat comme à la connexion.
     */
    @Bean
    OAuth2AuthorizedClientManager graphAuthorizedClientManager(ClientRegistrationRepository registrations,
                                                               OAuth2AuthorizedClientRepository authorizedClients,
                                                               EntraClientCertificate certificate) {
        RestClientRefreshTokenTokenResponseClient refreshClient = new RestClientRefreshTokenTokenResponseClient();
        refreshClient.addParametersConverter(certificate.clientAssertionConverter());
        DefaultOAuth2AuthorizedClientManager manager = new DefaultOAuth2AuthorizedClientManager(registrations, authorizedClients);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .refreshToken(refresh -> refresh.accessTokenResponseClient(refreshClient))
                .build());
        // Entra ID attend les portées lors du renouvellement : celles demandées à la connexion
        manager.setContextAttributesMapper(request -> {
            ClientRegistration registration = registrations.findByRegistrationId(request.getClientRegistrationId());
            return registration == null || registration.getScopes().isEmpty() ? Map.of()
                    : Map.of(OAuth2AuthorizationContext.REQUEST_SCOPE_ATTRIBUTE_NAME,
                            registration.getScopes().toArray(String[]::new));
        });
        return manager;
    }
}
