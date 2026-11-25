package asso.gestion.safety;

import asso.gestion.security.ApiPaths;
import asso.gestion.security.CurrentUserService;
import asso.gestion.settings.SettingsService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Une rubrique masquée par un administrateur (Administration › Accès et affichage) sur ordinateur <b>et</b> sur
 * smartphone refuse aussi les écritures par l'API, sauf aux administrateurs : masquer n'est pas qu'un affichage. Masquée
 * sur un seul appareil, elle reste utilisable sur l'autre : le serveur l'accepte. Les lectures restent permises (certaines données
 * servent à d'autres écrans).
 * <p>
 * Seules les rubriques dont les routes ne servent à aucun autre écran sont concernées ({@link #ROUTES}) : « À faire » et
 * les Présences se modifient aussi depuis l'accueil et les fiches, la messagerie a son propre réglage.
 */
@Component
public class HiddenNavFilter extends OncePerRequestFilter {

    private static final Set<String> READ_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    /** Sous-rubrique masquée → préfixes des routes qui lui sont propres. */
    static final Map<String, List<String>> ROUTES = Map.of(
            "comms:polls", List.of("/api/polls"),
            "resources:stocks", List.of("/api/stocks"),
            "resources:notes", List.of("/api/notes"),
            "resources:admin", List.of("/api/admin-accounts", "/api/admin-categories"),
            "resources:cr", List.of("/api/cr-links"),
            "resources:docs", List.of("/api/sharepoint"),
            "comms:photos", List.of("/api/photos"),
            "bureau:gym", List.of("/api/gym"),
            "bureau:email", List.of("/api/messages/email"));

    private final SettingsService settings;
    private final CurrentUserService currentUser;

    public HiddenNavFilter(SettingsService settings, CurrentUserService currentUser) {
        this.settings = settings;
        this.currentUser = currentUser;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = ApiPaths.of(request);
        if (path.startsWith("/api/") && !READ_METHODS.contains(request.getMethod()) && masked(path)
                && !currentUser.current().admin()) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding("UTF-8");
            response.getWriter().write("{\"message\":\"Rubrique masquée par un administrateur : action indisponible\"}");
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean masked(String path) {
        boolean concerned = ROUTES.values().stream().flatMap(List::stream).anyMatch(prefix -> under(path, prefix));
        if (!concerned) {
            return false;
        }
        // Masquée sur ordinateur et sur smartphone : la rubrique n'est plus proposée nulle part
        List<String> mobile = settings.hiddenNavMobile();
        return settings.hiddenNav().stream().filter(mobile::contains)
                .anyMatch(key -> ROUTES.getOrDefault(key, List.of()).stream().anyMatch(prefix -> under(path, prefix)));
    }

    private static boolean under(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }
}
