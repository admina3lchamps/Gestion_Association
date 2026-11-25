package asso.gestion.safety;

import asso.gestion.security.ApiPaths;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Set;

/**
 * Compte les demandes d'API refusées à un compte : 403 (droit insuffisant, rubrique masquée, donnée d'autrui) et 404 sur
 * une écriture (identifiant d'une ressource d'autrui). Les refus attendus pour tout le monde (lecture seule, « Vue
 * comme ») sont marqués par {@link ApiPaths#EXPECTED_REFUSAL} et ne comptent pas. Les refus prononcés par les règles d'accès, avant ce
 * filtre, sont comptés par {@code SecurityConfig.accessDeniedHandler}.
 * <p>
 * Placé après la chaîne de sécurité (identité connue) et avant les filtres de lecture seule et de rubrique masquée.
 */
@Component
@Order(0)
public class RefusalMonitorFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RefusalMonitorFilter.class);
    private static final Set<String> READ_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    private final ActivityMonitor monitor;
    private final CurrentUserService currentUser;

    public RefusalMonitorFilter(ActivityMonitor monitor, CurrentUserService currentUser) {
        this.monitor = monitor;
        this.currentUser = currentUser;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = ApiPaths.of(request);
        if (!path.startsWith("/api/") || path.startsWith("/api/device/")) {
            chain.doFilter(request, response);
            return;
        }
        CurrentUser user = null;
        try {
            user = currentUser.current();
        } catch (RuntimeException e) {
            // Sans identité : rien à compter
        }
        try {
            chain.doFilter(request, response);
        } finally {
            int status = response.getStatus();
            boolean refused = status == HttpServletResponse.SC_FORBIDDEN
                    || (status == HttpServletResponse.SC_NOT_FOUND && !READ_METHODS.contains(request.getMethod()));
            if (refused && user != null && request.getAttribute(ApiPaths.EXPECTED_REFUSAL) == null) {
                try {
                    monitor.refusal(user);
                } catch (RuntimeException e) {
                    log.warn("Refus non compté", e);
                }
            }
        }
    }
}
