package asso.gestion.config;

import asso.gestion.security.EntraClientCertificate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProvider;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.endpoint.OAuth2ClientCredentialsGrantRequest;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.stereotype.Component;

/**
 * Jeton d'application Microsoft Graph par le flux client_credentials (portée {@code .default} : toutes les permissions
 * d'application accordées à l'inscription Entra ID), obtenu avec le même certificat que la connexion Microsoft 365
 * (assertion client signée, {@code private_key_jwt}).
 * <p>
 * L'inscription « graph-app » est déduite de l'inscription de connexion « azure » (même identifiant d'application,
 * même point de terminaison de jeton). Elle n'est construite qu'à la première demande : une configuration incomplète
 * (tests, poste de développement) n'empêche pas le démarrage de l'application, la demande échoue alors avec un message.
 */
@Component
public class EntraGraphAppTokenProvider implements GraphAppTokenProvider {

    static final String REGISTRATION_ID = "graph-app";
    static final String GRAPH_SCOPE = "https://graph.microsoft.com/.default";
    private static final String LOGIN_REGISTRATION_ID = "azure";
    private static final String PRINCIPAL = "gestion-association";
    private static final Logger log = LoggerFactory.getLogger(EntraGraphAppTokenProvider.class);

    private final ObjectProvider<ClientRegistrationRepository> registrations;
    private final ObjectProvider<EntraClientCertificate> certificate;
    private volatile AuthorizedClientServiceOAuth2AuthorizedClientManager clientManager;
    /** Jetons gardés en mémoire par le gestionnaire (un seul : celui de l'application) */
    private volatile InMemoryOAuth2AuthorizedClientService clientService;

    public EntraGraphAppTokenProvider(ObjectProvider<ClientRegistrationRepository> registrations,
                                      ObjectProvider<EntraClientCertificate> certificate) {
        this.registrations = registrations;
        this.certificate = certificate;
    }

    /** Jeton applicatif Graph (mis en cache et renouvelé par le gestionnaire Spring Security). */
    @Override
    public String accessToken() {
        OAuth2AuthorizedClient client = manager().authorize(OAuth2AuthorizeRequest
                .withClientRegistrationId(REGISTRATION_ID)
                .principal(PRINCIPAL)
                .build());
        if (client == null) {
            throw new IllegalStateException("Jeton d'application Microsoft Graph non obtenu");
        }
        return client.getAccessToken().getTokenValue();
    }

    /**
     * Le jeton porte les permissions accordées au moment où il a été délivré : après l'ajout d'une permission dans
     * Entra ID, celui gardé en mémoire ne la porte pas. Oublié, il est redemandé au prochain {@link #accessToken()}.
     */
    @Override
    public void forget() {
        InMemoryOAuth2AuthorizedClientService service = clientService;
        if (service != null) {
            service.removeAuthorizedClient(REGISTRATION_ID, PRINCIPAL);
        }
    }

    private AuthorizedClientServiceOAuth2AuthorizedClientManager manager() {
        AuthorizedClientServiceOAuth2AuthorizedClientManager current = clientManager;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (clientManager == null) {
                clientManager = createManager();
            }
            return clientManager;
        }
    }

    /**
     * Construit l'inscription « graph-app » (client_credentials) à partir de l'inscription de connexion « azure »,
     * avec l'assertion client signée par le certificat.
     */
    private AuthorizedClientServiceOAuth2AuthorizedClientManager createManager() {
        ClientRegistrationRepository repository = registrations.getIfAvailable();
        ClientRegistration login = repository == null ? null : repository.findByRegistrationId(LOGIN_REGISTRATION_ID);
        EntraClientCertificate cert = certificate.getIfAvailable();
        if (login == null || cert == null || login.getClientId() == null || login.getClientId().isBlank()) {
            log.warn("Jeton d'application Microsoft Graph impossible : inscription Entra ID ou certificat client non configuré");
            throw new NotConfiguredException("Accès à Microsoft Graph non configuré (identifiant d'application ou certificat Entra ID manquant)");
        }
        ClientRegistration graphApp = ClientRegistration.withRegistrationId(REGISTRATION_ID)
                .clientId(login.getClientId())
                .clientAuthenticationMethod(login.getClientAuthenticationMethod())
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .scope(GRAPH_SCOPE)
                .tokenUri(login.getProviderDetails().getTokenUri())
                .build();

        RestClientClientCredentialsTokenResponseClient tokenClient = new RestClientClientCredentialsTokenResponseClient();
        tokenClient.addParametersConverter(cert.<OAuth2ClientCredentialsGrantRequest>clientAssertionConverter());
        OAuth2AuthorizedClientProvider provider = OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials(c -> c.accessTokenResponseClient(tokenClient))
                .build();
        InMemoryClientRegistrationRepository graphRegistrations = new InMemoryClientRegistrationRepository(graphApp);
        InMemoryOAuth2AuthorizedClientService service = new InMemoryOAuth2AuthorizedClientService(graphRegistrations);
        AuthorizedClientServiceOAuth2AuthorizedClientManager manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(
                graphRegistrations, service);
        manager.setAuthorizedClientProvider(provider);
        clientService = service;
        return manager;
    }
}
