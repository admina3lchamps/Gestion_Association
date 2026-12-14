package asso.gestion.security;

import asso.gestion.settings.SettingsService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Set;

/**
 * Mode lecture seule (Paramètres, administrateurs) : toutes les modifications sont refusées, sauf pour les
 * administrateurs. Restent possibles : les préférences personnelles (/api/me/…), les messages lus ou masqués, les
 * verrous d'édition (consultation des fiches) et le téléchargement du classeur de la comptabilité.
 * <p>
 * Le réglage est lu dans {@link SettingsService#readOnlyMode()}. Le filtre ne concerne que l'API ({@code /api/…}) et les
 * méthodes d'écriture (POST, PUT, DELETE…) ; il répond directement 403 avec un message JSON affiché par l'interface.
 */
@Component
public class ReadOnlyModeFilter extends OncePerRequestFilter {

    private static final Set<String> READ_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    private final SettingsService settings;
    private final CurrentUserService currentUser;

    public ReadOnlyModeFilter(SettingsService settings, CurrentUserService currentUser) {
        this.settings = settings;
        this.currentUser = currentUser;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = ApiPaths.of(request);
        if (path.startsWith("/api/") && !READ_METHODS.contains(request.getMethod()) && !allowed(path)
                && settings.readOnlyMode() && !currentUser.current().admin()) {
            request.setAttribute(ApiPaths.EXPECTED_REFUSAL, Boolean.TRUE);
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding("UTF-8");
            response.getWriter().write("{\"message\":\"Application en lecture seule : les modifications sont "
                    + "temporairement désactivées par un administrateur\"}");
            return;
        }
        chain.doFilter(request, response);
    }

    /**
     * Chemins d'écriture toujours autorisés, même en lecture seule (préférences, notifications de l'appareil, verrous,
     * messages lus, bandeau du compte rendu épinglé fermé, messagerie) — et le classeur Excel de la comptabilité : il se
     * demande par POST pour qu'un simple lien ne suffise pas à le télécharger, mais ne modifie rien.
     */
    private static boolean allowed(String path) {
        return path.startsWith("/api/me/") || path.startsWith("/api/device/") || path.startsWith("/api/locks/") || path.startsWith("/api/chat/") || path.startsWith("/api/messages/inbox")
                || path.matches("/api/messages/\\d+/dismiss") || path.matches("/api/cr-links/pinned/\\d+/dismiss")
                || path.equals("/api/accounting/export");
    }
}
