package asso.gestion.security;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.ArrayList;
import java.util.List;

/**
 * Noms des rôles et autorités Spring Security de l'application.
 * <p>
 * Les rôles sont cumulatifs ({@link #authoritiesFor}) : ADMIN ⊃ BUREAU ⊃ MEMBRE. Ils sont calculés à la connexion
 * par {@link EntraGroupsOidcUserService} et recalculés lors d'un changement de profil de visualisation
 * ({@code AuthController#viewAs}). Les règles d'accès par URL sont dans {@link SecurityConfig}.
 */
public final class Roles {

    /** Membres du groupe des membres (asso.security.members-group) : accès à l'application, modification du planning et des présences. */
    public static final String MEMBRE = "MEMBRE";

    /** Membres du groupe bureau@… : en plus, gestion des événements, de l'onglet Administratif, des membres et des messages. */
    public static final String BUREAU = "BUREAU";

    /** Administrateurs (admin@…) : en plus, préparation de la saison suivante, historique et changement de profil. */
    public static final String ADMIN = "ADMIN";

    /**
     * Marqueur permanent d'un compte administrateur : conservé quand l'admin choisit de voir l'application
     * comme un membre du bureau ou un membre, afin qu'il puisse revenir à son profil d'administrateur.
     */
    public static final String ADMIN_ACCOUNT_AUTHORITY = "ORG_ADMIN_ACCOUNT";

    /**
     * Administrateur affichant l'application comme une personne précise : {@code ORG_VIEW_AS:<identifiant>\n<nom>}.
     * Consultation seule (voir ViewAsReadOnlyFilter).
     */
    public static final String VIEW_AS_PREFIX = "ORG_VIEW_AS:";

    /** Rôles cumulatifs : un admin est aussi membre du bureau, un membre du bureau est aussi membre de l'association. */
    public static List<GrantedAuthority> authoritiesFor(boolean member, boolean bureau, boolean admin) {
        List<GrantedAuthority> roles = new ArrayList<>();
        if (member || bureau || admin) roles.add(new SimpleGrantedAuthority("ROLE_" + MEMBRE));
        if (bureau || admin) roles.add(new SimpleGrantedAuthority("ROLE_" + BUREAU));
        if (admin) roles.add(new SimpleGrantedAuthority("ROLE_" + ADMIN));
        return roles;
    }

    private Roles() {
    }
}
