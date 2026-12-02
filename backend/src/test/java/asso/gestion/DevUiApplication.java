package asso.gestion;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import asso.gestion.config.Organization;
import asso.gestion.accounting.InMemoryExportArchive;
import asso.gestion.accounting.InMemoryReceiptStore;
import asso.gestion.photo.InMemoryPhotoStore;
import asso.gestion.security.Roles;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Lanceur de DÉVELOPPEMENT (sources de test, jamais livré) pour essayer l'interface sans inscription Entra ID.
 * Il simule une session Microsoft 365 déjà ouverte ; la configuration de sécurité réelle reste appliquée.
 *
 * mvn spring-boot:test-run -Dspring-boot.run.main-class=asso.gestion.DevUiApplication -Dspring-boot.run.profiles=test
 * puis ouvrir http://localhost:8080/dev-login?as=admin (ou bureau, membre, invite).
 */
public class DevUiApplication {

    public static void main(String[] args) {
        // Galerie photos, justificatifs et exports de la comptabilité : stockage en mémoire à la place de SharePoint
        // (absent en local)
        SpringApplication.from(GestionAssociationApplication::main).with(DevLogin.class, InMemoryPhotoStore.Config.class,
                InMemoryReceiptStore.Config.class, InMemoryExportArchive.Config.class).run(args);
    }

    /** Connexion simulée ; importée aussi par les tests qui interrogent le serveur réel avec une session. */
    @TestConfiguration(proxyBeanMethods = false)
    public static class DevLogin {

        @Bean
        FilterRegistrationBean<OncePerRequestFilter> devLoginFilter(Organization organization) {
            OncePerRequestFilter filter = new OncePerRequestFilter() {
                @Override
                protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                        throws ServletException, IOException {
                    if (!"/dev-login".equals(request.getRequestURI())) {
                        chain.doFilter(request, response);
                        return;
                    }
                    String who = request.getParameter("as") == null ? "bureau" : request.getParameter("as");
                    List<GrantedAuthority> roles = new ArrayList<>(switch (who) {
                        case "admin" -> Roles.authoritiesFor(true, true, true);
                        case "bureau" -> Roles.authoritiesFor(true, true, false);
                        case "membre" -> Roles.authoritiesFor(true, false, false);
                        default -> List.<GrantedAuthority>of();
                    });
                    if ("admin".equals(who)) {
                        roles.add(new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
                    }
                    OidcIdToken idToken = new OidcIdToken("dev", Instant.now(), Instant.now().plusSeconds(3600), Map.of(
                            "sub", who, "iss", "https://login.example.test",
                            "preferred_username", who + "@" + organization.tenantDomain(),
                            "name", "Test " + who));
                    DefaultOidcUser user = new DefaultOidcUser(roles, idToken, "preferred_username");
                    request.getSession(true).setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
                            new SecurityContextImpl(new OAuth2AuthenticationToken(user, roles, "azure")));
                    response.sendRedirect("/");
                }
            };
            FilterRegistrationBean<OncePerRequestFilter> registration = new FilterRegistrationBean<>(filter);
            registration.setOrder(Integer.MIN_VALUE);
            return registration;
        }
    }
}
