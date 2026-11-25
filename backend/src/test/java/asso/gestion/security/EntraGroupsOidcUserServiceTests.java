package asso.gestion.security;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;

import java.time.Instant;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** Chargement de l'utilisateur après la connexion Microsoft 365 (Microsoft Graph simulé). */
class EntraGroupsOidcUserServiceTests {

    private static final String USER_INFO_URI = "https://graph.microsoft.com/oidc/userinfo";

    /** Réponse userinfo réelle de Microsoft : pas de preferred_username (uniquement dans le jeton d'identité). */
    @Test
    void loadsUserWhenUserInfoHasNoPreferredUsername() {
        RestTemplate userInfoRest = new RestTemplate();
        MockRestServiceServer userInfoServer = MockRestServiceServer.bindTo(userInfoRest).build();
        userInfoServer.expect(requestTo(USER_INFO_URI)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"sub":"abc123","name":"Marie Dupont","given_name":"Marie","family_name":"Dupont",
                         "email":"marie@association.example"}""", MediaType.APPLICATION_JSON));

        RestClient.Builder graphBuilder = RestClient.builder();
        MockRestServiceServer graphServer = MockRestServiceServer.bindTo(graphBuilder).build();
        graphServer.expect(request -> assertThat(request.getURI().toString())
                        .startsWith("https://graph.microsoft.com/v1.0/me/transitiveMemberOf/microsoft.graph.group"))
                .andRespond(withSuccess("""
                        {"value":[{"id":"1","mail":"Bureau@association.example","displayName":"Bureau"}]}""",
                        MediaType.APPLICATION_JSON));
        // Adresse personnelle : première « autre adresse » hors du tenant
        graphServer.expect(requestTo("https://graph.microsoft.com/v1.0/me?$select=mail,otherMails"))
                .andRespond(withSuccess("""
                        {"mail":"marie@association.example",
                         "otherMails":["marie@association.example","Marie.Dupont@Courriel.example"]}""",
                        MediaType.APPLICATION_JSON));

        DefaultOAuth2UserService userInfoService = new DefaultOAuth2UserService();
        userInfoService.setRestOperations(userInfoRest);
        // Groupes de l'installation : aucune valeur par défaut, la configuration les donne
        OrgSecurityProperties properties = new OrgSecurityProperties();
        properties.setTenantDomain("association.example");
        properties.setMembersGroup("membres@association.example");
        properties.setBureauGroup("bureau@association.example");
        properties.setAdmins(java.util.List.of("admin@association.example"));
        EntraGroupsOidcUserService service = new EntraGroupsOidcUserService(properties, graphBuilder.build());
        service.setOauth2UserService(userInfoService);

        OidcUser user = service.loadUser(request());

        assertThat(user.getName()).isEqualTo("marie@association.example");
        assertThat(user.getAuthorities()).extracting(Object::toString)
                .contains("ROLE_" + Roles.MEMBRE, "ROLE_" + Roles.BUREAU)
                .doesNotContain("ROLE_" + Roles.ADMIN);
        assertThat(user.<String>getAttribute(EntraGroupsOidcUserService.EXTERNAL_EMAIL_ATTRIBUTE))
                .isEqualTo("marie.dupont@courriel.example");
        userInfoServer.verify();
        graphServer.verify();
    }

    /**
     * Liste des administrateurs avec une entrée vide (« a@x,,b@x », virgule finale) : un compte sans adresse e-mail ou
     * sans identifiant ne doit pas devenir administrateur pour autant.
     */
    @Test
    void emptyAdminEntryNeverMakesAnAccountAdministrator() {
        java.util.List<String> configured = java.util.List.of("Chef@ASSO.example", "", "  ", "admins@asso.example");
        assertThat(EntraGroupsOidcUserService.isAdmin(configured, "membre@asso.example", "", Set.of())).isFalse();
        assertThat(EntraGroupsOidcUserService.isAdmin(configured, "", "", Set.of())).isFalse();
        assertThat(EntraGroupsOidcUserService.isAdmin(configured, "membre@asso.example", "membre@asso.example", Set.of("", "membres@asso.example"))).isFalse();
        assertThat(EntraGroupsOidcUserService.isAdmin(configured, "chef@asso.example", "", Set.of())).isTrue();
        assertThat(EntraGroupsOidcUserService.isAdmin(configured, "x@asso.example", "chef@asso.example", Set.of())).isTrue();
        assertThat(EntraGroupsOidcUserService.isAdmin(configured, "x@asso.example", "", Set.of("admins@asso.example"))).isTrue();
        assertThat(EntraGroupsOidcUserService.isAdmin(java.util.List.of(), "x@asso.example", "", Set.of())).isFalse();
    }

    private static OidcUserRequest request() {
        ClientRegistration registration = ClientRegistration.withRegistrationId("azure")
                .clientId("client-id")
                .clientAuthenticationMethod(ClientAuthenticationMethod.PRIVATE_KEY_JWT)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("https://app.example/login/oauth2/code/azure")
                .scope("openid", "profile", "email", "User.Read", "GroupMember.Read.All")
                .authorizationUri("https://login.microsoftonline.com/tenant/oauth2/v2.0/authorize")
                .tokenUri("https://login.microsoftonline.com/tenant/oauth2/v2.0/token")
                .jwkSetUri("https://login.microsoftonline.com/tenant/discovery/v2.0/keys")
                .userInfoUri(USER_INFO_URI)
                .userNameAttributeName("sub")
                .build();
        Instant now = Instant.now();
        OAuth2AccessToken accessToken = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access-token",
                now, now.plusSeconds(3600), Set.of("openid", "profile", "email", "User.Read", "GroupMember.Read.All"));
        OidcIdToken idToken = OidcIdToken.withTokenValue("id-token")
                .issuedAt(now).expiresAt(now.plusSeconds(3600))
                .subject("abc123")
                .claim("preferred_username", "marie@association.example")
                .claim("name", "Marie Dupont")
                .build();
        return new OidcUserRequest(registration, accessToken, idToken);
    }
}
