package asso.gestion.security;

import asso.gestion.signin.SignInFailureLog;
import asso.gestion.signin.SignInReason;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;

/** Microsoft a authentifié le compte, ce qui ne lui donne pas nécessairement accès à l'application. */
@Component
public class LoginSuccessHandler extends SavedRequestAwareAuthenticationSuccessHandler {

    private final SignInFailureLog failures;

    public LoginSuccessHandler(SignInFailureLog failures) {
        this.failures = failures;
    }

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response, Authentication auth)
            throws ServletException, IOException {
        var session = request.getSession(false);
        if (session != null) session.removeAttribute(LoginFailureHandler.RETRIED);
        if (auth.getAuthorities().stream().noneMatch(a -> ("ROLE_" + Roles.MEMBRE).equals(a.getAuthority()))) {
            failures.record(request, SignInReason.NO_ACCESS, "", auth.getName());
        }
        super.onAuthenticationSuccess(request, response, auth);
    }
}
