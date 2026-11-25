package asso.gestion.sharepoint;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Instant;

/**
 * Jeton délégué de la connexion Microsoft 365 (inscription « azure »), renouvelé automatiquement à l'expiration.
 * Si le renouvellement échoue, l'utilisateur doit se reconnecter (erreur 401 « Session Microsoft expirée »).
 * Remplacé par un faux fournisseur dans les tests.
 */
@Component
public class AuthorizedClientGraphTokenProvider implements GraphTokenProvider {

    static final String REGISTRATION_ID = "azure";
    private static final Logger log = LoggerFactory.getLogger(AuthorizedClientGraphTokenProvider.class);

    private final OAuth2AuthorizedClientManager manager;

    public AuthorizedClientGraphTokenProvider(OAuth2AuthorizedClientManager graphAuthorizedClientManager) {
        this.manager = graphAuthorizedClientManager;
    }

    @Override
    public String accessToken() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            throw SharePointException.sessionExpired();
        }
        OAuth2AuthorizeRequest.Builder request = OAuth2AuthorizeRequest.withClientRegistrationId(REGISTRATION_ID).principal(auth);
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            request.attribute(HttpServletRequest.class.getName(), attrs.getRequest());
            if (attrs.getResponse() != null) {
                request.attribute(HttpServletResponse.class.getName(), attrs.getResponse());
            }
        }
        OAuth2AuthorizedClient client;
        try {
            client = authorizeWithRetry(request.build());
        } catch (OAuth2AuthorizationException e) {
            log.info("Renouvellement du jeton Microsoft Graph impossible pour {} : {}", auth.getName(), e.getError().getErrorCode());
            throw SharePointException.sessionExpired();
        }
        if (client == null || client.getAccessToken() == null
                || (client.getAccessToken().getExpiresAt() != null && client.getAccessToken().getExpiresAt().isBefore(Instant.now()))) {
            throw SharePointException.sessionExpired();
        }
        return client.getAccessToken().getTokenValue();
    }

    /**
     * Jeton (renouvelé si besoin). Après une longue inactivité, le premier appel au serveur de jetons de Microsoft peut
     * échouer pour une raison réseau (réponse illisible) : un second essai est fait avant de conclure à une session
     * expirée. Un refus réel (ex. « invalid_grant ») n'est pas retenté.
     */
    private OAuth2AuthorizedClient authorizeWithRetry(OAuth2AuthorizeRequest request) {
        try {
            return manager.authorize(request);
        } catch (OAuth2AuthorizationException e) {
            if ("invalid_grant".equals(e.getError().getErrorCode())) {
                throw e;
            }
            log.info("Renouvellement du jeton Microsoft Graph interrompu ({}), nouvel essai", e.getError().getErrorCode());
            return manager.authorize(request);
        }
    }
}
