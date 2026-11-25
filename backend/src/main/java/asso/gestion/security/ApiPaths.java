package asso.gestion.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.util.UrlPathHelper;

/** Chemin demandé, tel que le voient Spring MVC et les règles de SecurityConfig. */
public final class ApiPaths {

    /** Attribut de requête posé par un filtre dont le refus est attendu pour tout le monde (lecture seule, « Vue comme ») : il n'est pas compté comme suspect. */
    public static final String EXPECTED_REFUSAL = "asso.refus.attendu";


    private ApiPaths() {
    }

    /**
     * Chemin décodé de la requête, sans le contexte : « /%61pi/todos » donne « /api/todos ». Les filtres doivent
     * utiliser ce chemin et non l'adresse brute, sinon une adresse encodée atteint le contrôleur sans passer par eux.
     */
    public static String of(HttpServletRequest request) {
        return UrlPathHelper.defaultInstance.getPathWithinApplication(request);
    }
}
