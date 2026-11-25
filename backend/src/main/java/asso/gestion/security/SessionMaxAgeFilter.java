package asso.gestion.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;

/**
 * Durée maximale d'une session ({@code asso.security.session-max-hours}) : une session plus ancienne est fermée avant
 * toute lecture de l'identité. La requête se poursuit alors sans connexion : l'API répond 401 (l'interface recharge la
 * page) et une page redirige vers Microsoft, qui reconnecte la personne — sans écran si sa session Microsoft est encore
 * ouverte — et relit ses groupes. Un rôle retiré dans Microsoft 365 cesse ainsi de s'appliquer au plus tard après ce délai.
 */
class SessionMaxAgeFilter extends OncePerRequestFilter {

    private final long maxAgeMillis;

    SessionMaxAgeFilter(Duration maxAge) {
        this.maxAgeMillis = maxAge.toMillis();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        HttpSession session = request.getSession(false);
        if (session != null && System.currentTimeMillis() - session.getCreationTime() > maxAgeMillis) {
            session.invalidate();
        }
        filterChain.doFilter(request, response);
    }
}
