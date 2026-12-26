package asso.gestion.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.URI;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Après la connexion Microsoft 365, interroge Microsoft Graph pour connaître les groupes
 * (directs et imbriqués) de l'utilisateur, puis les traduit en rôles applicatifs.
 * Permission déléguée requise : GroupMember.Read.All (consentement administrateur),
 * sans laquelle Graph ne renvoie pas l'adresse mail des groupes.
 * <p>
 * Lit aussi l'adresse personnelle de l'utilisateur (hors tenant), utilisée pour le mail récapitulatif.
 * Instancié par {@link SecurityConfig} (pas un composant Spring).
 */
public class EntraGroupsOidcUserService extends OidcUserService {

    private static final Logger log = LoggerFactory.getLogger(EntraGroupsOidcUserService.class);
    /** Attribut de l'utilisateur connecté : adresse personnelle (hors tenant), destinataire du mail récapitulatif. */
    public static final String EXTERNAL_EMAIL_ATTRIBUTE = "org_external_email";
    private static final String PROFILE_URL = "https://graph.microsoft.com/v1.0/me?$select=mail,otherMails";
    private static final String MEMBER_OF_URL =
            "https://graph.microsoft.com/v1.0/me/transitiveMemberOf/microsoft.graph.group?$select=id,mail,displayName&$top=999";

    private final OrgSecurityProperties properties;
    private final RestClient restClient;

    public EntraGroupsOidcUserService(OrgSecurityProperties properties, RestClient restClient) {
        this.properties = properties;
        this.restClient = restClient;
    }

    @Override
    public OidcUser loadUser(OidcUserRequest userRequest) throws OAuth2AuthenticationException {
        OidcUser user = super.loadUser(userRequest);
        Set<String> groupMails = fetchGroupMails(userRequest.getAccessToken().getTokenValue(), user.getPreferredUsername());

        String upn = user.getPreferredUsername() == null ? "" : user.getPreferredUsername().toLowerCase(Locale.ROOT);
        String email = user.getEmail() == null ? "" : user.getEmail().toLowerCase(Locale.ROOT);
        boolean admin = isAdmin(properties.getAdmins(), upn, email, groupMails);
        boolean bureau = admin || groupMails.contains(properties.getBureauGroup().toLowerCase(Locale.ROOT));
        boolean member = bureau || groupMails.contains(properties.getMembersGroup().toLowerCase(Locale.ROOT));

        Set<GrantedAuthority> authorities = new HashSet<>(user.getAuthorities());
        authorities.addAll(Roles.authoritiesFor(member, bureau, admin));
        if (admin) {
            authorities.add(new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        }
        log.info("Connexion de {} (membre={}, bureau={}, admin={})", user.getPreferredUsername(), member, bureau, admin);
        return new DefaultOidcUser(authorities, user.getIdToken(),
                withExternalEmail(user.getUserInfo(), fetchExternalEmail(userRequest.getAccessToken().getTokenValue())),
                "preferred_username");
    }

    /**
     * Compte administrateur : son identifiant, son adresse ou l'un de ses groupes figure dans la liste configurée
     * ({@code asso.security.admins}). Une entrée vide de cette liste (virgule en trop) est ignorée : sans cela, un compte
     * sans adresse e-mail — donc comparé à une chaîne vide — deviendrait administrateur.
     */
    static boolean isAdmin(java.util.Collection<String> configured, String upn, String email, Set<String> groupMails) {
        Set<String> admins = configured.stream().filter(java.util.Objects::nonNull)
                .map(a -> a.trim().toLowerCase(Locale.ROOT)).filter(a -> !a.isEmpty())
                .collect(Collectors.toSet());
        return Stream.concat(Stream.of(upn, email), groupMails.stream())
                .filter(value -> value != null && !value.isBlank())
                .anyMatch(value -> admins.contains(value.trim().toLowerCase(Locale.ROOT)));
    }

    private static OidcUserInfo withExternalEmail(OidcUserInfo userInfo, String externalEmail) {
        if (externalEmail == null) {
            return userInfo;
        }
        Map<String, Object> claims = new HashMap<>(userInfo == null ? Map.of() : userInfo.getClaims());
        claims.put(EXTERNAL_EMAIL_ATTRIBUTE, externalEmail);
        return new OidcUserInfo(claims);
    }

    /**
     * Première « autre adresse » du compte Microsoft 365 hors du domaine du tenant (permission déléguée User.Read).
     * Un échec n'empêche pas la connexion.
     */
    @SuppressWarnings("unchecked")
    private String fetchExternalEmail(String accessToken) {
        try {
            Map<String, Object> me = restClient.get()
                    .uri(URI.create(PROFILE_URL))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .retrieve()
                    .body(Map.class);
            if (me == null || !(me.get("otherMails") instanceof List<?> otherMails)) {
                return null;
            }
            String tenant = properties.getTenantDomain() == null ? "" : properties.getTenantDomain().toLowerCase(Locale.ROOT);
            for (Object o : otherMails) {
                if (o instanceof String mail && mail.contains("@")) {
                    String value = mail.strip().toLowerCase(Locale.ROOT);
                    if (!value.endsWith(".onmicrosoft.com") && (tenant.isEmpty() || !value.endsWith("@" + tenant))) {
                        return value;
                    }
                }
            }
        } catch (RuntimeException e) {
            log.warn("Impossible de lire les autres adresses mail de l'utilisateur via Microsoft Graph : {}", e.getMessage());
        }
        return null;
    }

    /** Microsoft a déjà identifié le compte : son nom accompagne l'erreur, pour le journal des connexions échouées. */
    static final class GroupsUnavailable extends OAuth2AuthenticationException {
        final String username;

        GroupsUnavailable(String username, RestClientException cause) {
            super(new OAuth2Error("graph_groups_error",
                    "Impossible de vérifier l'appartenance aux groupes Microsoft 365", null), cause);
            this.username = username;
        }
    }

    /** Adresses mail (en minuscules) des groupes de l'utilisateur, en suivant la pagination Graph. */
    @SuppressWarnings("unchecked")
    private Set<String> fetchGroupMails(String accessToken, String username) {
        Set<String> mails = new HashSet<>();
        String next = MEMBER_OF_URL;
        try {
            while (next != null) {
                Map<String, Object> page = restClient.get()
                        .uri(URI.create(next))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .retrieve()
                        .body(Map.class);
                if (page == null) {
                    break;
                }
                List<Map<String, Object>> groups = (List<Map<String, Object>>) page.getOrDefault("value", List.of());
                for (Map<String, Object> g : groups) {
                    Object mail = g.get("mail");
                    if (mail instanceof String m && !m.isBlank()) {
                        mails.add(m.toLowerCase(Locale.ROOT));
                    }
                }
                next = (String) page.get("@odata.nextLink");
            }
        } catch (RestClientException e) {
            log.error("Impossible de lire les groupes Microsoft 365 de l'utilisateur via Microsoft Graph", e);
            throw new GroupsUnavailable(username, e);
        }
        return mails;
    }
}
