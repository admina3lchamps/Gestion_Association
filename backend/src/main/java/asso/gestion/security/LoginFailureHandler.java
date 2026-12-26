package asso.gestion.security;

import asso.gestion.signin.SignInFailureLog;
import asso.gestion.signin.SignInReason;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Échec de connexion Microsoft 365 (au lieu de la page « Invalid credentials ») :
 * - connexion commencée dans un autre onglet ou expirée ({@code authorization_request_not_found}) : nouvel essai
 *   automatique (une fois) ;
 * - sinon : page /connexion-erreur avec « Réessayer » et « Choisir un autre compte » (cas de plusieurs comptes Microsoft),
 *   et une ligne dans Administration › Sécurité ({@link SignInFailureLog}).
 * Le journal du serveur garde les codes d'erreur, jamais la description : elle nomme le compte, et le visiteur peut
 * l'écrire lui-même dans l'adresse de retour.
 */
@Component
public class LoginFailureHandler implements AuthenticationFailureHandler {

    private static final Logger log = LoggerFactory.getLogger(LoginFailureHandler.class);
    static final String RETRIED = LoginFailureHandler.class.getName() + ".retried";
    private final SignInFailureLog failures;

    public LoginFailureHandler(SignInFailureLog failures) {
        this.failures = failures;
    }

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException {
        String code = "erreur", detail = exception.getClass().getSimpleName();
        if (exception instanceof OAuth2AuthenticationException oauth) {
            code = SignInReason.safeCode(oauth.getError().getErrorCode());
            detail = SignInReason.microsoftCode(oauth.getError().getDescription());
        }
        log.warn("Échec de connexion Microsoft 365 : {}{}", code, detail.isEmpty() ? "" : " (" + detail + ")");

        HttpSession session = request.getSession();
        if ("authorization_request_not_found".equals(code) && session.getAttribute(RETRIED) == null) {
            session.setAttribute(RETRIED, Boolean.TRUE);
            response.sendRedirect(request.getContextPath() + "/oauth2/authorization/azure");
            return;
        }
        session.removeAttribute(RETRIED);
        String username = exception instanceof EntraGroupsOidcUserService.GroupsUnavailable e ? e.username : null;
        failures.record(request, SignInReason.fromCode(code), detail.isEmpty() ? code : detail, username);
        response.sendRedirect(request.getContextPath() + "/connexion-erreur?code=" + URLEncoder.encode(code, StandardCharsets.UTF_8));
    }
}
