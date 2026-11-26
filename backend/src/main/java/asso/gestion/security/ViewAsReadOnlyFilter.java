package asso.gestion.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;
import java.util.Set;

/**
 * Vue comme une personne précise (administrateurs) : consultation seule. Aucune modification n'est enregistrée au nom
 * de cette personne ; seul le changement de vue reste possible.
 * <p>
 * La personne affichée est portée par l'autorité {@link Roles#VIEW_AS_PREFIX} (voir {@code AuthController#viewAs}).
 * Toute requête d'écriture vers l'API reçoit une réponse 403 avec un message JSON, sauf {@code /api/me/view-as}.
 */
@Component
public class ViewAsReadOnlyFilter extends OncePerRequestFilter {

    private static final Set<String> READ_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    private final CurrentUserService currentUser;
    private final ObjectMapper json;

    public ViewAsReadOnlyFilter(CurrentUserService currentUser, ObjectMapper json) {
        this.currentUser = currentUser;
        this.json = json;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = ApiPaths.of(request);
        if (path.startsWith("/api/") && !READ_METHODS.contains(request.getMethod())
                && !path.startsWith("/api/me/view-as") && !path.startsWith("/api/me/accounts")
                && currentUser.viewAs() != null) {
            request.setAttribute(ApiPaths.EXPECTED_REFUSAL, Boolean.TRUE);
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding("UTF-8");
            response.getWriter().write(json.writeValueAsString(Map.of("message", "Vue comme " + currentUser.viewAs()[1]
                    + " : consultation seule (revenez à « Vue : Admin » pour modifier)")));
            return;
        }
        chain.doFilter(request, response);
    }
}
