package asso.gestion.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Échec de connexion Microsoft 365 (au lieu de la page « Invalid credentials ») : la cause est journalisée et
 * - connexion commencée dans un autre onglet ou expirée ({@code authorization_request_not_found}) : nouvel essai
 *   automatique (une fois) ;
 * - sinon : page /connexion-erreur avec « Réessayer » et « Choisir un autre compte » (cas de plusieurs comptes Microsoft).
 */
public class LoginFailureHandler implements AuthenticationFailureHandler {

    private static final Logger log = LoggerFactory.getLogger(LoginFailureHandler.class);
    static final String RETRIED = LoginFailureHandler.class.getName() + ".retried";

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException {
        String code = exception instanceof OAuth2AuthenticationException oauth ? oauth.getError().getErrorCode() : "erreur";
        String description = exception instanceof OAuth2AuthenticationException oauth ? oauth.getError().getDescription() : null;
        log.warn("Échec de connexion Microsoft 365 : {} ({})", code, description == null ? exception.getMessage() : description);

        HttpSession session = request.getSession();
        if ("authorization_request_not_found".equals(code) && session.getAttribute(RETRIED) == null) {
            session.setAttribute(RETRIED, Boolean.TRUE);
            response.sendRedirect(request.getContextPath() + "/oauth2/authorization/azure");
            return;
        }
        session.removeAttribute(RETRIED);
        response.sendRedirect(request.getContextPath() + "/connexion-erreur?code=" + URLEncoder.encode(code, StandardCharsets.UTF_8));
    }
}
