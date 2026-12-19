package asso.gestion.security;

import asso.gestion.mytasks.MyTasksService;
import asso.gestion.config.AppEnvironment;
import asso.gestion.config.Organization;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.WebUtils;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import asso.gestion.message.UserMessageService.DismissKind;
import asso.gestion.settings.UserAppearanceService;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Identité de l'utilisateur connecté et pages liées à la connexion.
 * <ul>
 *   <li>{@code GET /api/me} : identité et droits effectifs, lus par l'interface au démarrage ; note aussi l'ouverture
 *       de l'application (table {@code app_users} et {@code app_access}) ;</li>
 *   <li>{@code /api/me/view-as} : changement de profil de visualisation (administrateurs, cf. SecurityConfig) ;</li>
 *   <li>{@code /connexion-erreur} et {@code /acces-refuse} : pages HTML simples (hors application Angular).</li>
 * </ul>
 */
@RestController
public class AuthController {

    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");

    /** Une ouverture de l'application est notée au plus une fois par période (rapport hebdomadaire aux administrateurs). */
    private static final long ACCESS_INTERVAL_MINUTES = 30;

    /** Attribut de session : la connexion précédente a déjà été notée pour cette session. */
    private static final String LOGIN_NOTED_ATTRIBUTE = "org.loginNoted";

    private static final String ACCOUNT_CHANGED = "Le compte ou la vue a changé dans un autre onglet. Rechargez la page.";

    /** Agent utilisateur de l'application Android : « OrgAppAndroid/<version> ». */
    private static final String ANDROID_APP_AGENT = "OrgAppAndroid";

    private final CurrentUserService currentUserService;
    private final OrgSecurityProperties properties;
    private final UserAppearanceService userAppearance;
    private final AccountSwitchService accountSwitch;
    private final SecurityContextRepository securityContextRepository = new HttpSessionSecurityContextRepository();

    private final JdbcTemplate jdbc;
    private final AppEnvironment environment;
    private final Organization organization;
    private final MyTasksService myTasks;

    public AuthController(CurrentUserService currentUserService, OrgSecurityProperties properties,
                          UserAppearanceService userAppearance, AccountSwitchService accountSwitch, JdbcTemplate jdbc,
                          AppEnvironment environment, Organization organization, MyTasksService myTasks) {
        this.myTasks = myTasks;
        this.organization = organization;
        this.environment = environment;
        this.jdbc = jdbc;
        this.currentUserService = currentUserService;
        this.properties = properties;
        this.userAppearance = userAppearance;
        this.accountSwitch = accountSwitch;
    }

    /** Deux onglets partagent la session : une bascule doit être terminée avant tout retrait ou mémorisation. */
    private <T> T withCurrentAccount(HttpServletRequest request, Supplier<T> action) {
        synchronized (WebUtils.getSessionMutex(request.getSession())) {
            Authentication active = securityContextRepository.loadDeferredContext(request).get().getAuthentication();
            if (!Objects.equals(active, SecurityContextHolder.getContext().getAuthentication())) {
                throw new IllegalArgumentException(ACCOUNT_CHANGED);
            }
            return action.get();
        }
    }

    /**
     * Identité et droits effectifs de l'utilisateur. Hors « vue comme », enregistre aussi le compte (nom Microsoft,
     * adresse personnelle), le lie à l'appareil (changement rapide de compte) et note l'ouverture de l'application.
     */
    @GetMapping("/api/me")
    public Map<String, Object> me(HttpServletRequest request, HttpServletResponse response,
                                  @RequestParam(name = "startup", defaultValue = "false") boolean startup,
                                  @RequestParam(name = "device", required = false) String device) {
        return withCurrentAccount(request, () -> currentProfile(request, response, startup, device));
    }

    private Map<String, Object> currentProfile(HttpServletRequest request, HttpServletResponse response,
                                               boolean startup, String device) {
        HttpSession session = request.getSession();
        CurrentUserService.CurrentUser u = currentUserService.current();
        String[] viewAs = currentUserService.viewAs();
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (viewAs == null) {
            notePreviousLogin(session, u, startup);
            rememberAccount(u);
            accountSwitch.rememberCurrent(u, auth, request, response);
            noteAccess(u, resolveDeviceType(device, request));
        }
        UserAppearanceService.UserAppearances appearances = userAppearance.load(u.username());
        List<AccountSwitchService.ConnectedAccount> accounts =
                accountSwitch.listAccounts(request, currentUserService.authenticatedUsername());
        Map<String, Object> me = new LinkedHashMap<>();
        me.put("username", u.username());
        me.put("displayName", u.displayName());
        me.put("member", u.member());
        me.put("bureau", u.bureau());
        me.put("admin", u.admin());
        me.put("adminAccount", u.adminAccount());
        me.put("profile", u.profile());
        me.put("viewAsUser", viewAs == null ? null : Map.of("username", viewAs[0], "displayName", viewAs[1]));
        me.put("desktopAppearance", appearances.desktop());
        me.put("mobileAppearance", appearances.mobile());
        me.put("accounts", accounts);
        return me;
    }

    public record RemoveAccountPayload(String username, String currentUsername) {}

    @PostMapping("/api/me/accounts/remove")
    public List<AccountSwitchService.ConnectedAccount> removeAccount(@RequestBody RemoveAccountPayload payload,
                                                                    HttpServletRequest request) {
        return withCurrentAccount(request, () -> {
            // Si la bascule a précédé l'envoi, seule l'identité affichée dans l'onglet permet de la détecter.
            if (payload.currentUsername() != null && !payload.currentUsername().equalsIgnoreCase(currentUserService.authenticatedUsername())) {
                throw new IllegalArgumentException(ACCOUNT_CHANGED);
            }
            return accountSwitch.removeAccount(payload.username(), request);
        });
    }

    public record SwitchAccountPayload(String username) {}

    /**
     * Passe à un autre compte déjà connecté sur cet appareil (ou au compte suivant si {@code username} est absent).
     * Immédiat si ce compte s'est authentifié dans la session en cours ; sinon la réponse {@code {"redirect": …}} renvoie
     * l'interface vers Microsoft, qui reconnecte ce compte sans écran de choix et revalide ses droits.
     */
    @PostMapping("/api/me/accounts/switch")
    public Map<String, Object> switchAccount(@RequestBody(required = false) SwitchAccountPayload payload,
                                             HttpServletRequest request, HttpServletResponse response) {
        return withCurrentAccount(request, () -> switchAndRemember(payload, request, response));
    }

    private Map<String, Object> switchAndRemember(SwitchAccountPayload payload, HttpServletRequest request,
                                                   HttpServletResponse response) {
        String target = payload == null ? null : payload.username();
        AccountSwitchService.SwitchResult result = accountSwitch.switchAccount(
                target, currentUserService.authenticatedUsername(), request, response);
        if (result.authentication() == null) {
            return Map.of("redirect", "/oauth2/authorization/azure?compte="
                    + java.net.URLEncoder.encode(result.username(), java.nio.charset.StandardCharsets.UTF_8));
        }
        Authentication switched = result.authentication();
        // Nouvelle identité : nouvel identifiant de session
        request.changeSessionId();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(switched);
        SecurityContextHolder.setContext(context);
        securityContextRepository.saveContext(context, request, response);
        return currentProfile(request, response, false, null);
    }

    public record ViewAsUser(String username, String displayName, String memberName) {}

    /**
     * Personnes proposées dans « Vue : Membre › … » : comptes ayant ouvert l'application (non retirés de la liste), avec
     * le membre de la saison en cours relié au compte par un administrateur (identifiant de personne ; sinon aucun).
     */
    @GetMapping("/api/me/view-as/users")
    public List<ViewAsUser> viewAsUsers() {
        Map<String, MyTasksService.LinkedMember> linked = myTasks.linkedMembers();
        return jdbc.query("SELECT u.username, COALESCE(u.custom_name, u.display_name, u.username) AS name FROM app_users u "
                        + "WHERE u.hidden = FALSE ORDER BY LOWER(COALESCE(u.custom_name, u.display_name, u.username))",
                (rs, i) -> {
                    MyTasksService.LinkedMember member = linked.get(rs.getString("username").toLowerCase(Locale.ROOT));
                    return new ViewAsUser(rs.getString("username"), rs.getString("name"), member == null ? null : member.name());
                });
    }

    /**
     * Début d'une session (nouvelle connexion), une seule fois par session :
     * <ul>
     *   <li>« Mon compte » : connexion précédente = dernière ouverture avant cette session ;</li>
     *   <li>message épinglé : la fermeture du bandeau ne vaut que pour la session ; il est de nouveau affiché à chaque
     *       connexion tant qu'il est épinglé et en cours (les messages « Ne plus afficher » et effacés restent masqués).</li>
     * </ul>
     */
    private void notePreviousLogin(HttpSession session, CurrentUserService.CurrentUser u, boolean startup) {
        String username = u.username().toLowerCase(Locale.ROOT);
        if (session.getAttribute(LOGIN_NOTED_ATTRIBUTE) == null) {
            session.setAttribute(LOGIN_NOTED_ATTRIBUTE, Boolean.TRUE);
            jdbc.update("UPDATE app_users SET previous_seen = last_seen WHERE username = ?", username);
            jdbc.update("DELETE FROM user_message_dismissals WHERE LOWER(username) = ? AND kind = ?", username,
                    DismissKind.PINNED.name());
        } else if (startup) {
            // Application mobile / PWA (session conservée sur l'appareil) : chaque ouverture réaffiche le message épinglé
            jdbc.update("DELETE FROM user_message_dismissals WHERE LOWER(username) = ? AND kind = ?", username,
                    DismissKind.PINNED.name());
        }
    }

    /** Vrai pour un membre réellement connecté (ni anonyme, ni sans droit). */
    private static boolean isTrackedMember(CurrentUserService.CurrentUser u) {
        return u.member() && u.username() != null && !u.username().isBlank() && !"anonyme".equalsIgnoreCase(u.username());
    }

    /** Ouverture de l'application (rapport hebdomadaire aux administrateurs) : au plus une par demi-heure, personne et type d'appareil. */
    private void noteAccess(CurrentUserService.CurrentUser u, String deviceType) {
        if (!isTrackedMember(u)) {
            return;
        }
        String username = u.username().toLowerCase(Locale.ROOT);
        LocalDateTime now = LocalDateTime.now(PARIS).withNano(0);
        Integer recent = jdbc.queryForObject(
                "SELECT COUNT(*) FROM app_access WHERE username = ? AND accessed_at > ? AND COALESCE(device_type, '') = ?",
                Integer.class, username, Timestamp.valueOf(now.minusMinutes(ACCESS_INTERVAL_MINUTES)), deviceType);
        if (recent == null || recent == 0) {
            jdbc.update("INSERT INTO app_access (username, accessed_at, device_type) VALUES (?, ?, ?)",
                    username, Timestamp.valueOf(now), deviceType);
        }
    }

    /** Détermine le type d'appareil (« mobile » = smartphone, « desktop » = ordinateur). */
    private static String resolveDeviceType(String explicit, HttpServletRequest request) {
        if ("mobile".equalsIgnoreCase(explicit)) {
            return "mobile";
        }
        if ("desktop".equalsIgnoreCase(explicit)) {
            return "desktop";
        }
        String ua = request == null ? null : request.getHeader("User-Agent");
        if (ua != null && (ua.contains(ANDROID_APP_AGENT) || ua.contains("Mobile")
                || ua.contains("Android") || ua.contains("iPhone") || ua.contains("iPod"))) {
            return "mobile";
        }
        return "desktop";
    }

    /** Compte ayant ouvert l'application : proposé aux administrateurs pour le relier à un membre. */
    private void rememberAccount(CurrentUserService.CurrentUser u) {
        if (!isTrackedMember(u)) {
            return;
        }
        String username = u.username().toLowerCase(Locale.ROOT);
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(PARIS).withNano(0));
        try {
            String microsoftName = currentUserService.microsoftDisplayName();
            if (jdbc.update("UPDATE app_users SET display_name = ?, last_seen = ?, hidden = FALSE WHERE username = ?", microsoftName, now, username) == 0) {
                jdbc.update("INSERT INTO app_users (username, display_name, last_seen) VALUES (?, ?, ?)", username, microsoftName, now);
            }
            // Adresse personnelle du compte Microsoft 365 (mail récapitulatif) : une adresse saisie reste prioritaire
            String externalEmail = currentUserService.externalEmailFromEntra();
            if (externalEmail != null) {
                jdbc.update("UPDATE app_users SET external_email = ?, external_email_source = 'entra' WHERE username = ? "
                        + "AND (external_email_source IS NULL OR external_email_source = 'entra')", externalEmail, username);
            }
        } catch (DataAccessException e) {
            // Deux ouvertures simultanées : la première a déjà enregistré le compte
        }
    }

    /** {@code username} : vue comme cette personne précise (droits d'un membre, consultation seule). */
    public record ViewAsPayload(CurrentUserService.Profile profile, String username) {}

    /**
     * Un administrateur choisit de voir (et d'utiliser) l'application comme un administrateur, un membre du bureau
     * ou un membre de l'association. Les droits effectifs sont réellement réduits côté serveur ; le marqueur
     * de compte administrateur est conservé pour pouvoir revenir au profil d'administrateur.
     * <p>
     * Administrateurs uniquement (SecurityConfig). Le nouveau contexte de sécurité est enregistré dans la session.
     */
    @PostMapping("/api/me/view-as")
    public Map<String, Object> viewAs(@RequestBody ViewAsPayload payload, HttpServletRequest request,
                                      HttpServletResponse response) {
        return withCurrentAccount(request, () -> changeView(payload, request, response));
    }

    private Map<String, Object> changeView(ViewAsPayload payload, HttpServletRequest request, HttpServletResponse response) {
        if (payload == null || payload.profile() == null) {
            throw new IllegalArgumentException("Profil manquant");
        }
        Authentication current = SecurityContextHolder.getContext().getAuthentication();
        List<GrantedAuthority> authorities = withoutRoles(current);
        String viewAsUser = payload.username() == null ? "" : payload.username().strip().toLowerCase(Locale.ROOT);
        if (!viewAsUser.isEmpty()) {
            authorities.add(new SimpleGrantedAuthority(Roles.VIEW_AS_PREFIX + viewAsUser + "\n" + accountName(viewAsUser)));
        }
        // Vue comme une personne précise : toujours avec les droits d'un simple membre
        authorities.addAll(switch (viewAsUser.isEmpty() ? payload.profile() : CurrentUserService.Profile.MEMBRE) {
            case ADMIN -> Roles.authoritiesFor(true, true, true);
            case BUREAU -> Roles.authoritiesFor(true, true, false);
            case MEMBRE -> Roles.authoritiesFor(true, false, false);
        });

        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(withAuthorities(current, authorities));
        SecurityContextHolder.setContext(context);
        securityContextRepository.saveContext(context, request, response);
        return currentProfile(request, response, false, null);
    }

    /**
     * Autorités actuelles sans les rôles ({@code ROLE_…}) ni la « vue comme » : il reste notamment le marqueur
     * {@link Roles#ADMIN_ACCOUNT_AUTHORITY}, qui permet de revenir au profil administrateur.
     */
    private static List<GrantedAuthority> withoutRoles(Authentication current) {
        return new ArrayList<>(current.getAuthorities().stream()
                .filter(a -> a.getAuthority() == null
                        || !(a.getAuthority().startsWith("ROLE_") || a.getAuthority().startsWith(Roles.VIEW_AS_PREFIX)))
                .toList());
    }

    /** Nom affiché d'un compte connu (table app_users) ; erreur 400 si le compte est inconnu. */
    private String accountName(String username) {
        return jdbc.queryForList("SELECT COALESCE(custom_name, display_name, username) FROM app_users WHERE username = ?",
                        String.class, username).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Compte inconnu : " + username));
    }

    /** Même authentification (même utilisateur Microsoft 365), avec de nouvelles autorités. */
    private static Authentication withAuthorities(Authentication current, List<GrantedAuthority> authorities) {
        if (current instanceof OAuth2AuthenticationToken token && token.getPrincipal() instanceof OidcUser oidc) {
            DefaultOidcUser principal = new DefaultOidcUser(authorities, oidc.getIdToken(), oidc.getUserInfo(),
                    "preferred_username");
            return new OAuth2AuthenticationToken(principal, authorities, token.getAuthorizedClientRegistrationId());
        }
        return UsernamePasswordAuthenticationToken.authenticated(current.getPrincipal(), null, authorities);
    }

    /** Avant l'ouverture de l'application, les deux pages reprennent les couleurs de styles.css selon le thème du système. */
    private static final String LOGIN_STYLE = """
            <style>
            body { margin:0; font-family:system-ui,sans-serif; background:#f5f7fb; color:#161a26;
                   display:flex; justify-content:center; padding:10vh 1rem 1rem }
            .card { background:#fff; border:1px solid #e2e6ee; border-radius:16px; padding:clamp(1rem,5vw,2rem);
                    max-width:35rem; overflow-wrap:anywhere }
            h1 { margin:0; font-size:1.5rem }
            a { color:#1d4ed8 }
            button, .btn { display:inline-block; margin:.3rem .5rem .3rem 0; padding:.6rem 1rem; border:0; border-radius:8px;
                           font:inherit; font-weight:600; background:#2563eb; color:#fff; text-decoration:none; cursor:pointer }
            .btn.outline { color:#1d4ed8; border:1px solid currentColor; background:transparent }
            small { color:#5b6375 }
            @media (prefers-color-scheme: dark) {
              body { background:#0d1117; color:#e7ebf3 }
              .card { background:#151a23; border-color:#2a3140 }
              button, .btn { background:#5b8cff; color:#0b1020 }
              a, .btn.outline { color:#8fb0ff }
              small { color:#a1a9ba }
            }
            </style>
            """;

    /** Échec de la connexion Microsoft 365 (voir LoginFailureHandler) : explications et nouvel essai. */
    @GetMapping(value = "/connexion-erreur", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> loginError(@RequestParam(defaultValue = "") String code) {
        String html = """
                <!doctype html>
                <html lang="fr"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
                <title>Connexion impossible - %s</title>
                %s</head>
                <body><main class="card">
                <h1>Connexion impossible</h1>
                <p>La connexion avec Microsoft 365 n'a pas abouti. C'est souvent le cas lorsque plusieurs comptes Microsoft
                sont ouverts dans le navigateur (compte personnel, compte d'une autre organisation…) : choisissez votre compte
                <strong>@%s</strong>.</p>
                <p><a class="btn" href="/oauth2/authorization/azure?choix-compte">Choisir un autre compte</a>
                <a class="btn outline" href="/oauth2/authorization/azure">Réessayer</a></p>
                <p><small>Si le problème persiste, ouvrez une fenêtre de navigation privée. Code : %s</small></p>
                </main></body></html>
                """.formatted(HtmlUtils.htmlEscape(organization.appName(), "UTF-8"), LOGIN_STYLE, HtmlUtils.htmlEscape(properties.getTenantDomain()),
                HtmlUtils.htmlEscape(code.isBlank() ? "inconnu" : code));
        return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(html);
    }

    /**
     * Explication de la page « Accès refusé » (HTML). L'environnement de développement n'admet que ses administrateurs
     * (aucun groupe n'y donne accès) : le dire, plutôt que de nommer un groupe qui n'existe pas.
     */
    static String accessDeniedReason(boolean dev, String username, String membersGroup) {
        String account = HtmlUtils.htmlEscape(username == null ? "" : username);
        if (dev) {
            return """
                    <p>Cet <strong>environnement de développement</strong> est réservé à ses administrateurs : le compte
                    <strong>%s</strong> n'en fait pas partie. Les membres utilisent l'application habituelle de l'association.</p>
                    <p>Pour autoriser ce compte : l'ajouter à <code>ORG_DEV_ADMINS</code> dans <code>.env.azure</code>
                    (comptes séparés par des virgules), lancer <code>./scripts/azure/deploy.sh --infra-dev</code>, puis se reconnecter.</p>
                    """.formatted(account);
        }
        return """
                <p>Le compte <strong>%s</strong> n'est pas membre du groupe Microsoft 365 <strong>%s</strong>.</p>
                <p>Demandez à un membre du bureau de vous ajouter au groupe, puis reconnectez-vous.</p>
                """.formatted(account, HtmlUtils.htmlEscape(membersGroup == null ? "" : membersGroup));
    }

    /**
     * Page affichée aux personnes connectées qui ne sont ni dans le groupe des membres ni dans le groupe du bureau.
     */
    @GetMapping(value = "/acces-refuse", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> accessDenied(CsrfToken csrfToken) {
        CurrentUserService.CurrentUser u = currentUserService.current();
        String html = """
                <!doctype html>
                <html lang="fr"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
                <title>Accès refusé - %s</title>
                %s</head>
                <body><main class="card">
                <h1>Accès refusé</h1>
                %s
                <p><a href="/oauth2/authorization/azure?choix-compte">Choisir un autre compte Microsoft</a></p>
                <form method="post" action="/logout"><input type="hidden" name="%s" value="%s"><button type="submit">Se déconnecter</button></form>
                </main></body></html>
                """.formatted(
                HtmlUtils.htmlEscape(organization.appName(), "UTF-8"), LOGIN_STYLE,
                accessDeniedReason(environment.dev(), u.username(), properties.getMembersGroup()),
                HtmlUtils.htmlEscape(csrfToken.getParameterName()),
                HtmlUtils.htmlEscape(csrfToken.getToken()));
        return ResponseEntity.status(403).contentType(MediaType.TEXT_HTML).body(html);
    }
}
