package asso.gestion.security;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Utilisateur connecté, tel que vu par l'application : identifiant, nom affiché et droits <em>effectifs</em>.
 * <p>
 * Point d'entrée unique pour les services et contrôleurs qui ont besoin de savoir « qui » fait la requête
 * (auteur d'une modification, vérification d'un droit…). Les droits tiennent compte du profil de visualisation choisi
 * par un administrateur ({@link Profile}) et de la « vue comme » une personne précise ({@link #viewAs()}).
 */
@Service
public class CurrentUserService {

    /** Noms d'affichage choisis par un administrateur (Administration › Comptes), mis en cache. */
    @Autowired(required = false)
    private JdbcTemplate jdbc;

    private final Map<String, Optional<String>> customNames = new ConcurrentHashMap<>();

    /** Profils de visualisation proposés à un administrateur. */
    public enum Profile { ADMIN, BUREAU, MEMBRE }

    /**
     * @param admin/bureau/member droits effectifs (selon le profil de visualisation choisi)
     * @param adminAccount         compte administrateur, quel que soit le profil affiché
     */
    public record CurrentUser(String username, String displayName, boolean member, boolean bureau, boolean admin,
                              boolean adminAccount, Profile profile) {}

    /** Utilisateur de la requête en cours (« anonyme » sans droits si personne n'est connecté). */
    public CurrentUser current() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return new CurrentUser("anonyme", "Anonyme", false, false, false, false, null);
        }
        boolean member = hasAuthority(auth, "ROLE_" + Roles.MEMBRE);
        boolean bureau = hasAuthority(auth, "ROLE_" + Roles.BUREAU);
        boolean admin = hasAuthority(auth, "ROLE_" + Roles.ADMIN);
        boolean adminAccount = hasAuthority(auth, Roles.ADMIN_ACCOUNT_AUTHORITY);
        Profile profile = admin ? Profile.ADMIN : bureau ? Profile.BUREAU : member ? Profile.MEMBRE : null;

        String username = auth.getName();
        String displayName = username;
        if (auth.getPrincipal() instanceof OidcUser oidc) {
            if (oidc.getPreferredUsername() != null) {
                username = oidc.getPreferredUsername();
            }
            displayName = oidc.getFullName() != null ? oidc.getFullName() : username;
        }
        // Vue comme une personne précise (administrateurs) : identité de cette personne, droits d'un membre
        String[] viewAs = viewAs(auth);
        if (viewAs != null) {
            username = viewAs[0];
            displayName = viewAs[1];
        } else {
            displayName = customName(username).orElse(displayName);
        }
        return new CurrentUser(username, displayName, member, bureau, admin, adminAccount, profile);
    }

    /**
     * Adresse personnelle (hors tenant) lue dans Microsoft Graph à la connexion (attribut
     * {@link EntraGroupsOidcUserService#EXTERNAL_EMAIL_ATTRIBUTE}), ou null.
     */
    public String externalEmailFromEntra() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof OidcUser oidc
                && oidc.getAttributes().get(EntraGroupsOidcUserService.EXTERNAL_EMAIL_ATTRIBUTE) instanceof String email
                && !email.isBlank()) {
            return email.strip().toLowerCase(Locale.ROOT);
        }
        return null;
    }

    /** Nom Microsoft 365 (sans le nom choisi par un administrateur), enregistré à chaque ouverture de l'application. */
    public String microsoftDisplayName() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof OidcUser oidc && oidc.getFullName() != null) {
            return oidc.getFullName();
        }
        return auth == null ? null : (auth.getPrincipal() instanceof OidcUser oidc && oidc.getPreferredUsername() != null
                ? oidc.getPreferredUsername() : auth.getName());
    }

    /** Identifiant réel du compte connecté (même lorsqu'un administrateur affiche « Vue comme… »). */
    public String authenticatedUsername() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return null;
        }
        if (auth.getPrincipal() instanceof OidcUser oidc && oidc.getPreferredUsername() != null) {
            return oidc.getPreferredUsername();
        }
        return auth.getName();
    }

    private Optional<String> customName(String username) {
        if (jdbc == null || username == null) {
            return Optional.empty();
        }
        return customNames.computeIfAbsent(username.toLowerCase(Locale.ROOT), key -> {
            try {
                return jdbc.queryForList("SELECT custom_name FROM app_users WHERE username = ? AND custom_name IS NOT NULL",
                        String.class, key).stream().findFirst();
            } catch (DataAccessException e) {
                return Optional.empty();
            }
        });
    }

    /** Nom d'affichage modifié par un administrateur : relu à la prochaine requête. */
    public void forgetCustomName(String username) {
        if (username != null) {
            customNames.remove(username.toLowerCase(Locale.ROOT));
        }
    }

    /** Personne affichée par un administrateur ({identifiant, nom}), ou null. */
    public String[] viewAs() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth == null ? null : viewAs(auth);
    }

    private static String[] viewAs(Authentication auth) {
        return auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(a -> a != null && a.startsWith(Roles.VIEW_AS_PREFIX))
                .findFirst()
                .map(a -> {
                    String[] parts = a.substring(Roles.VIEW_AS_PREFIX.length()).split("\n", 2);
                    return new String[]{parts[0], parts.length > 1 ? parts[1] : parts[0]};
                })
                .orElse(null);
    }

    private static boolean hasAuthority(Authentication auth, String authority) {
        return auth.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority()));
    }
}
