package asso.gestion.security;

import org.springframework.security.web.csrf.CsrfException;
import asso.gestion.safety.ActivityMonitor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.access.RequestMatcherDelegatingAccessDeniedHandler;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.LinkedHashMap;

/**
 * Règles d'accès :
 * - groupe des membres (ROLE_MEMBRE) : consultation, modification du planning (tâches) et des présences ;
 * - groupe bureau@… (ROLE_BUREAU) : en plus, Événements, ajout/suppression de membres, suppression dans Administratif
 *   (où chacun peut créer une entrée et modifier les siennes), mots de passe, messages aux utilisateurs, comptes rendus ;
 * - administrateurs admin@… (ROLE_ADMIN) : en plus, préparation de la saison suivante, historique (et annulation),
 *   et choix du profil de visualisation (admin, bureau ou membre).
 * <p>
 * <b>Attention à l'ordre des règles</b> de {@code authorizeHttpRequests} : Spring Security applique la
 * <em>première</em> règle qui correspond à la requête. Les règles précises (ex. {@code PUT /api/settings} réservé aux
 * administrateurs) doivent donc rester <em>avant</em> les règles générales ({@code GET /api/**} pour les membres, puis
 * {@code /api/**} pour le bureau). Toute nouvelle route doit être placée au bon endroit, sinon elle hérite de la règle
 * générale qui la suit (souvent « bureau uniquement »).
 * <p>
 * Autres éléments configurés ici : jeton CSRF en cookie pour Angular, réponses 401/403 (sans redirection) pour l'API,
 * connexion Microsoft 365 (OIDC) avec authentification de l'application par certificat
 * ({@link EntraClientAuthenticationConfig}), calcul des rôles à partir des groupes ({@link EntraGroupsOidcUserService})
 * et politique de sécurité du contenu (CSP). Les filtres {@link ReadOnlyModeFilter} et {@link ViewAsReadOnlyFilter}
 * (composants Spring) complètent ces règles.
 */
@Configuration
@EnableWebSecurity
@EnableConfigurationProperties(OrgSecurityProperties.class)
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http,
                                            OrgSecurityProperties properties,
                                            AccountSwitchService accountSwitch,
                                            LoginFailureHandler failed, LoginSuccessHandler connected,
                                            ObjectProvider<ClientRegistrationRepository> clientRegistrations,
                                            OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> tokenResponseClient,
                                            ActivityMonitor activityMonitor, CurrentUserService currentUserService) throws Exception {
        RequestMatcher apiMatcher = PathPatternRequestMatcher.withDefaults().matcher("/api/**");

        http
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/actuator/health/**", "/acces-refuse", "/connexion-erreur", "/error", "/favicon.ico").permitAll()
                // Application installable : manifeste, icônes, page hors connexion et service worker lus sans session
                // (le navigateur charge le manifeste sans cookie)
                .requestMatchers("/manifest.webmanifest", "/icons/**", "/offline.html", "/sw.js", "/favicon.png").permitAll()
                // Application Android en arrière-plan : sans session, authentifiée par le jeton de l'appareil
                // (DeviceNotificationController) ; ne donne accès qu'aux notifications des comptes ouverts sur cet appareil
                .requestMatchers("/api/device/**").permitAll()
                // Changement de profil de visualisation : réservé aux comptes administrateurs (quel que soit le profil affiché)
                .requestMatchers("/api/me/view-as", "/api/me/view-as/**").hasAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY)
                .requestMatchers("/api/me").authenticated()
                // « Mon compte », thème personnel, changement de compte et retrait d'un autre compte de l'appareil
                .requestMatchers("/api/me/avatar", "/api/me/appearance", "/api/me/accounts/**").hasRole(Roles.MEMBRE)
                .requestMatchers(HttpMethod.PUT, "/api/me/tasks/startup").hasRole(Roles.MEMBRE)
                // Favoris personnels (étoile d'une tâche, d'une note… et bloc « Favoris » de l'Accueil) : chacun les siens
                .requestMatchers("/api/me/favorites", "/api/me/favorites/**").hasRole(Roles.MEMBRE)
                // Bouton « Annuler » : chacun annule ses propres actions récentes (auteur, délai, droits et saison
                // vérifiés par ChangeLogService) ; hors de /api/me/ : refusé en lecture seule
                .requestMatchers("/api/my-changes/**").hasRole(Roles.MEMBRE)
                // Mail récapitulatif : préférences de chacun ; envoi immédiat pour tous réservé aux administrateurs
                .requestMatchers("/api/me/notifications", "/api/me/notifications/**").hasRole(Roles.MEMBRE)
                .requestMatchers("/api/admin/mail/**", "/api/admin/report/**").hasRole(Roles.ADMIN)
                .requestMatchers("/api/admin/sign-in-failures", "/api/admin/sign-in-failures/**").hasRole(Roles.ADMIN)
                // Historique, préparation de la saison et purge des anciennes fiches (aperçu compris)
                .requestMatchers("/api/changes/**", "/api/seasons/next", "/api/admin/privacy-purge").hasRole(Roles.ADMIN)
                // Suppression d'une saison : administrateurs uniquement
                .requestMatchers(org.springframework.http.HttpMethod.DELETE, "/api/seasons/*").hasRole(Roles.ADMIN)
                // Export / import de toutes les données, leur dépôt quotidien dans SharePoint et l'export planifié de
                // la comptabilité (/api/backup/accounting-export) : administrateurs uniquement, lecture de l'état comprise
                .requestMatchers("/api/backup/**").hasRole(Roles.ADMIN)
                // Paramètres (lien SharePoint) : lecture par tous, modification par les administrateurs
                .requestMatchers(HttpMethod.PUT, "/api/settings").hasRole(Roles.ADMIN)
                .requestMatchers(HttpMethod.PUT, "/api/events/*/presence-thresholds").hasRole(Roles.ADMIN)
                // Identité de l'association (nom, sigle, logo…) : administrateurs uniquement, lecture du formulaire comprise
                .requestMatchers("/api/settings/organization", "/api/settings/organization/**").hasRole(Roles.ADMIN)
                // Administration › Comptes : administrateurs uniquement
                .requestMatchers("/api/member-links/**").hasRole(Roles.ADMIN)
                // Administration › Comptes, « Membres » : désactiver un membre, transférer ce dont il a la charge, le
                // remplacer, le supprimer ; poste au bureau et rappel des anciennes fonctions (Administration › Bureau) —
                // administrateurs uniquement, lecture comprise (MemberAdminController)
                .requestMatchers("/api/admin/members", "/api/admin/members/**").hasRole(Roles.ADMIN)
                // Membres du bureau de la saison (Espace bureau › Suivi) : lecture par le bureau, sans donnée de compte ;
                // la composition se règle par /api/admin/members/*/bureau (administrateurs, ci-dessus)
                .requestMatchers(HttpMethod.GET, "/api/members/bureau").hasRole(Roles.BUREAU)
                // Administratif : changement de propriétaire par les administrateurs
                .requestMatchers("/api/admin-accounts/owners", "/api/admin-accounts/*/owner").hasRole(Roles.ADMIN)
                .requestMatchers("/api/festival/administrative/owners", "/api/festival/administrative/*/owner").hasRole(Roles.ADMIN)
                // Messages aux utilisateurs : gestion par le bureau (lecture des messages actifs par tous)
                .requestMatchers(HttpMethod.GET, "/api/messages").hasRole(Roles.BUREAU)
                // Mail du bureau à tous les membres (destinataires et envoi) : bureau uniquement
                .requestMatchers("/api/messages/email", "/api/messages/email/**").hasRole(Roles.BUREAU)
                // Stocks (général et fête) : export Excel (appareil ou SharePoint) réservé au bureau
                .requestMatchers("/api/stocks/export", "/api/stocks/export/**").hasRole(Roles.BUREAU)
                .requestMatchers("/api/festival/stocks/export", "/api/festival/stocks/export/**").hasRole(Roles.BUREAU)
                // Gym : participants (données personnelles) et paiements réservés au bureau, lecture comprise
                .requestMatchers("/api/gym", "/api/gym/**").hasRole(Roles.BUREAU)
                // Comptabilité : réservée au bureau, lecture comprise (données confidentielles) ; rouvrir un exercice
                // clos : administrateurs. Tant qu'un administrateur ne l'a pas ouverte au bureau en affichant son onglet
                // (masqué sur ordinateur et sur smartphone : fermée), seuls les administrateurs y entrent (AccountingController)
                .requestMatchers(HttpMethod.POST, "/api/accounting/exercises/*/reopen").hasRole(Roles.ADMIN)
                .requestMatchers("/api/accounting", "/api/accounting/**").hasRole(Roles.BUREAU)
                // Qui peut modifier la comptabilité (Administration › Bureau) : administrateurs uniquement
                .requestMatchers("/api/accounting-editors", "/api/accounting-editors/**").hasRole(Roles.ADMIN)
                // Galerie photos : relecture de SharePoint (aperçu compris) réservée aux administrateurs
                .requestMatchers("/api/photos/rescan").hasRole(Roles.ADMIN)
                .requestMatchers(HttpMethod.GET, "/api/**").hasRole(Roles.MEMBRE)
                // Verrous d'édition : droits vérifiés selon le type de ligne (EditLockController)
                .requestMatchers("/api/locks/**").hasRole(Roles.MEMBRE)
                .requestMatchers("/api/tasks/**", "/api/attendances/**").hasRole(Roles.MEMBRE)
                // Administratif : création par tous les membres, modification par le propriétaire ou le bureau
                // (vérifiée par AdminEntryService) ; suppression réservée au bureau (règle générale ci-dessous)
                .requestMatchers(HttpMethod.POST, "/api/admin-accounts").hasRole(Roles.MEMBRE)
                .requestMatchers(HttpMethod.PUT, "/api/admin-accounts/*").hasRole(Roles.MEMBRE)
                // Administratif de la fête : mêmes droits (FestivalAdminService) ; catégories en écriture et
                // suppression réservées au bureau (règle générale ci-dessous)
                .requestMatchers(HttpMethod.POST, "/api/festival/administrative").hasRole(Roles.MEMBRE)
                .requestMatchers(HttpMethod.PUT, "/api/festival/administrative/*").hasRole(Roles.MEMBRE)
                .requestMatchers(HttpMethod.POST, "/api/messages/*/dismiss").hasRole(Roles.MEMBRE)
                // Compte rendu épinglé : chacun ferme le bandeau de l'Accueil pour lui (épingler : bureau, règle générale)
                .requestMatchers(HttpMethod.POST, "/api/cr-links/pinned/*/dismiss").hasRole(Roles.MEMBRE)
                // Historique personnel des messages : chacun efface les siens
                .requestMatchers(HttpMethod.DELETE, "/api/messages/inbox", "/api/messages/inbox/*").hasRole(Roles.MEMBRE)
                // « À faire » : ajout et modification par tous les membres, suppression par le bureau (ci-dessous)
                .requestMatchers(HttpMethod.POST, "/api/todos").hasRole(Roles.MEMBRE)
                // Notes : création et modification des sections et pages par tous les membres, suppression par le bureau
                .requestMatchers(HttpMethod.POST, "/api/notes/sections", "/api/notes/pages").hasRole(Roles.MEMBRE)
                .requestMatchers(HttpMethod.PUT, "/api/notes/sections/*", "/api/notes/pages/*").hasRole(Roles.MEMBRE)
                // Stocks : ajout, modification et ajustement rapide (− / +) par tous les membres ; suppression par le bureau.
                // Catégories (fenêtre « Catégories… ») : de même, ajout, renommage et ordre par tous les membres
                .requestMatchers(HttpMethod.POST, "/api/stocks", "/api/stocks/categories").hasRole(Roles.MEMBRE)
                .requestMatchers(HttpMethod.PUT, "/api/stocks/*", "/api/stocks/categories/*").hasRole(Roles.MEMBRE)
                // Stock de la fête : mêmes droits que le stock général (participants : bureau)
                .requestMatchers(HttpMethod.POST, "/api/festival/stocks", "/api/festival/stocks/categories").hasRole(Roles.MEMBRE)
                .requestMatchers(HttpMethod.PUT, "/api/festival/stocks/*", "/api/festival/stocks/categories/*").hasRole(Roles.MEMBRE)
                // Sondages : création et vote par tous les membres ; modification / clôture / e-mail / suppression vérifiées par PollService (auteur ou bureau)
                .requestMatchers(HttpMethod.POST, "/api/polls", "/api/polls/*/vote", "/api/polls/*/email").hasRole(Roles.MEMBRE)
                .requestMatchers(HttpMethod.PUT, "/api/polls/*", "/api/polls/*/status").hasRole(Roles.MEMBRE)
                .requestMatchers(HttpMethod.DELETE, "/api/polls/*").hasRole(Roles.MEMBRE)
                // Ancien statut « Bureau » et fonction d'une fiche adhérent : administrateurs. Sans effet sur la composition
                // du bureau ni sur la comptabilité, portées par les membres (/api/admin/members/*/bureau)
                .requestMatchers(HttpMethod.PUT, "/api/adherents/*/bureau").hasRole(Roles.ADMIN)
                // Messagerie : tous les membres ; participation à la conversation vérifiée par ChatService
                .requestMatchers("/api/chat/**").hasRole(Roles.MEMBRE)
                // Commentaires : droits vérifiés selon l'élément commenté et l'auteur (CommentController)
                .requestMatchers("/api/comments/**").hasRole(Roles.MEMBRE)
                .requestMatchers(HttpMethod.PUT, "/api/todos/*").hasRole(Roles.MEMBRE)
                // Documents SharePoint : envoi de fichiers et création de dossiers par tous les membres
                // (au nom de l'utilisateur, dans la limite de ses droits SharePoint)
                .requestMatchers(HttpMethod.POST, "/api/sharepoint/upload", "/api/sharepoint/folders").hasRole(Roles.MEMBRE)
                // Galerie photos : dépôt par tous les membres ; suppression par le bureau seulement (PhotoService)
                // et fiche (PhotoService) ; commentaires et réactions par tous, suppression d'un commentaire par son auteur
                // ou le bureau (PhotoSocialService)
                .requestMatchers(HttpMethod.POST, "/api/photos", "/api/photos/*/comments").hasRole(Roles.MEMBRE)
                .requestMatchers(HttpMethod.PUT, "/api/photos/*", "/api/photos/*/reaction", "/api/photos/*/content",
                        "/api/photos/*/favorite").hasRole(Roles.MEMBRE)
                .requestMatchers(HttpMethod.DELETE, "/api/photos/*", "/api/photos/comments/*").hasRole(Roles.MEMBRE)
                // Comptes rendus (onglet CR) : lecture par tous (GET ci-dessus), ajout / suppression par le bureau (ci-dessous)
                // Adhérents : lecture par tous (GET ci-dessus, données personnelles masquées par AdherentController),
                // ajout / modification / suppression / cotisation par le bureau (ci-dessous)
                .requestMatchers("/api/**").hasRole(Roles.BUREAU)
                .anyRequest().hasRole(Roles.MEMBRE))
            // Jeton CSRF dans un cookie lisible par Angular (en-tête X-XSRF-TOKEN renvoyé automatiquement par HttpClient)
            .csrf(csrf -> csrf
                .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                // Appels de l'application Android sans cookie de session : le jeton CSRF n'a pas d'objet
                .ignoringRequestMatchers("/api/device/**"))
            .addFilterAfter(new CsrfCookieFilter(), BasicAuthenticationFilter.class)
            .exceptionHandling(ex -> ex
                // L'API renvoie 401/403 au lieu d'une redirection HTML
                .defaultAuthenticationEntryPointFor(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED), apiMatcher)
                .accessDeniedHandler(accessDeniedHandler(apiMatcher, activityMonitor, currentUserService)));

        // Session trop ancienne : fermée avant la lecture de l'identité (rôles relus à la reconnexion)
        if (properties.getSessionMaxHours() > 0) {
            http.addFilterBefore(new SessionMaxAgeFilter(Duration.ofHours(properties.getSessionMaxHours())),
                    SecurityContextHolderFilter.class);
        }

        ClientRegistrationRepository registrations = clientRegistrations.getObject();

        // Connexion transparente : redirection directe vers Microsoft, avec le domaine du tenant
        // pour éviter l'écran de choix du compte / domaine (SSO si une session Microsoft 365 existe déjà).
        // La demande porte une preuve PKCE (code_challenge, S256 : réglage par défaut de Spring Security 7) ; le secret
        // correspondant reste dans la session et part avec l'échange du code (security/ProofKeyTests).
        DefaultOAuth2AuthorizationRequestResolver authorizationRequestResolver =
                new DefaultOAuth2AuthorizationRequestResolver(registrations,
                        OAuth2AuthorizationRequestRedirectFilter.DEFAULT_AUTHORIZATION_REQUEST_BASE_URI);
        authorizationRequestResolver.setAuthorizationRequestCustomizer(customizer -> customizer
                .additionalParameters(params -> params.put("domain_hint", properties.getTenantDomain())));
        // « Choisir un autre compte » (/oauth2/authorization/azure?choix-compte) : Microsoft affiche la liste des comptes ;
        // sinon, transmet en login_hint le dernier compte utilisé sur cet appareil pour éviter cet écran.
        OAuth2AuthorizationRequestResolver accountChoiceResolver = new OAuth2AuthorizationRequestResolver() {
            @Override
            public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
                return withAccountChoice(request, authorizationRequestResolver.resolve(request), accountSwitch);
            }

            @Override
            public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String registrationId) {
                return withAccountChoice(request, authorizationRequestResolver.resolve(request, registrationId), accountSwitch);
            }
        };

        OidcClientInitiatedLogoutSuccessHandler logoutHandler = new OidcClientInitiatedLogoutSuccessHandler(registrations);
        logoutHandler.setPostLogoutRedirectUri("{baseUrl}/");

        http.oauth2Login(oauth -> oauth
                .authorizationEndpoint(endpoint -> endpoint.authorizationRequestResolver(accountChoiceResolver))
                .failureHandler(failed)
                .successHandler(connected)
                // Authentification de l'application par certificat (assertion client signée) au lieu d'un secret
                .tokenEndpoint(token -> token.accessTokenResponseClient(tokenResponseClient))
                .userInfoEndpoint(userInfo -> userInfo
                    .oidcUserService(new EntraGroupsOidcUserService(properties, RestClient.create()))))
            .logout(logout -> logout
                .addLogoutHandler(accountSwitch::clearDeviceAccounts)
                .logoutSuccessHandler(logoutHandler))
            // Politique de sécurité du contenu (CSP) : filet de sécurité contre l'injection de script (XSS). Seuls les
            // fichiers de l'application sont exécutés (aucun script écrit dans la page, cf. frontend/public/boot.js) ;
            // styles en ligne autorisés (styles des composants Angular) ; images locales et data: (image du compte) ;
            // formulaires vers l'application et Microsoft (déconnexion) ; affichage dans un cadre interdit.
            .headers(headers -> headers.contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY)));
        return http.build();
    }

    /** Page HTML « Accès refusé » (AuthController), pour les adresses hors API */
    static final String ACCESS_DENIED_PAGE = "/acces-refuse";

    /** Directives CSP envoyées avec chaque réponse (voir le commentaire de {@code headers} ci-dessus). */
    static final String CONTENT_SECURITY_POLICY = "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
            + "img-src 'self' data: blob:; font-src 'self' data:; connect-src 'self'; worker-src 'self'; manifest-src 'self'; "
            + "object-src 'none'; base-uri 'self'; frame-ancestors 'none'; "
            + "form-action 'self' https://login.microsoftonline.com";

    /**
     * Ajoute {@code prompt=select_account} quand l'adresse contient {@code ?choix-compte} ; sinon renseigne
     * {@code login_hint} avec le dernier compte utilisé sur cet appareil pour éviter le choix de compte Microsoft.
     */
    private static OAuth2AuthorizationRequest withAccountChoice(HttpServletRequest request,
                                                                OAuth2AuthorizationRequest authorizationRequest,
                                                                AccountSwitchService accountSwitch) {
        if (authorizationRequest == null) {
            return null;
        }
        if (request.getParameter("choix-compte") != null) {
            return OAuth2AuthorizationRequest.from(authorizationRequest)
                    .additionalParameters(params -> params.put("prompt", "select_account"))
                    .build();
        }
        return accountSwitch.lastUsedUsername(request)
                .map(hint -> OAuth2AuthorizationRequest.from(authorizationRequest)
                        .additionalParameters(params -> params.put("login_hint", hint))
                        .build())
                .orElse(authorizationRequest);
    }

    /**
     * Accès refusé (droits insuffisants, jeton CSRF absent ou périmé) :
     * <ul>
     *   <li>{@code /api/**} : réponse 403, sans page (l'interface affiche son propre message) ;</li>
     *   <li>autres adresses : page « Accès refusé » ({@code /acces-refuse}), affichée sur place pour une lecture et par
     *       redirection pour un envoi de formulaire (cette page ne répond qu'à GET).</li>
     * </ul>
     * Ne pas remplacer par {@code accessDeniedPage(…)} : cette page s'appliquerait aussi à l'API, et une écriture
     * refusée, transmise telle quelle à une page qui n'accepte que GET, répondrait 405 au lieu de 403.
     */
    static AccessDeniedHandler accessDeniedHandler(RequestMatcher apiMatcher, ActivityMonitor activityMonitor,
                                                   CurrentUserService currentUserService) {
        AccessDeniedHandlerImpl page = new AccessDeniedHandlerImpl();
        page.setErrorPage(ACCESS_DENIED_PAGE);
        AccessDeniedHandler pages = (request, response, denied) -> {
            if (HttpMethod.GET.matches(request.getMethod()) || HttpMethod.HEAD.matches(request.getMethod())) {
                page.handle(request, response, denied);
            } else {
                response.sendRedirect(request.getContextPath() + ACCESS_DENIED_PAGE);
            }
        };
        LinkedHashMap<RequestMatcher, AccessDeniedHandler> handlers = new LinkedHashMap<>();
        AccessDeniedHandlerImpl api = new AccessDeniedHandlerImpl();
        handlers.put(apiMatcher, (request, response, denied) -> {
            // Refus répétés d'un même compte : les administrateurs sont prévenus (un jeton CSRF périmé n'a rien de suspect)
            if (!(denied instanceof CsrfException)) {
                try {
                    activityMonitor.refusal(currentUserService.current());
                } catch (RuntimeException e) {
                    // Le refus est prononcé même si son décompte échoue
                }
            }
            api.handle(request, response, denied);
        });
        return new RequestMatcherDelegatingAccessDeniedHandler(handlers, pages);
    }
}
