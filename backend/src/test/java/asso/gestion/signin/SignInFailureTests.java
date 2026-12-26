package asso.gestion.signin;

import asso.gestion.security.AccountSwitchService;
import asso.gestion.security.EntraGroupsOidcUserService;
import asso.gestion.security.LoginFailureHandler;
import asso.gestion.security.LoginSuccessHandler;
import asso.gestion.security.OrgSecurityProperties;
import asso.gestion.signin.SignInTestConfig.TestClock;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;

import javax.sql.DataSource;
import java.net.InetAddress;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static asso.gestion.signin.SignInTestConfig.settled;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@Import(SignInTestConfig.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@ExtendWith(OutputCaptureExtension.class)
class SignInFailureTests {

    private static final String CALLBACK = "/login/oauth2/code/azure";
    private static final String ACCOUNT = "membre@association.example";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private DataSource database;
    @Autowired private SignInFailureLog failures;
    @Autowired private LoginSuccessHandler success;
    @Autowired private LoginFailureHandler failure;
    @Autowired private OrgSecurityProperties properties;
    @Autowired private ClientRegistrationRepository registrations;
    @Autowired private SlowDns dns;
    @Autowired private TestClock clock;

    static class SlowDns implements HostNames.Resolver {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        @Override
        public String lookup(InetAddress address) {
            if (!address.getHostAddress().equals("8.8.8.8")) return "pas un nom";
            started.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "machine.association.example.";
        }
    }

    @TestConfiguration
    static class Config {
        @Bean SlowDns dns() { return new SlowDns(); }
    }

    @Test
    void anErrorKeepsOnlyTheCodeAndTheDeviceAccountIsOnlyAHint(CapturedOutput output) throws Exception {
        Cookie device = mvc.perform(get("/api/me").with(oidcLogin()
                        .idToken(t -> t.claim("preferred_username", ACCOUNT))
                        .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"))))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(AccountSwitchService.COOKIE_NAME);
        assertThat(device).isNotNull();
        for (String error : List.of("access_denied", "invalid_nonce", "server_error", "motif non recevable")) {
            MockHttpSession session = new MockHttpSession();
            mvc.perform(get("/oauth2/authorization/azure").session(session).cookie(device))
                    .andExpect(status().is3xxRedirection());
            var saved = Collections.list(session.getAttributeNames()).stream().map(session::getAttribute)
                    .filter(OAuth2AuthorizationRequest.class::isInstance).map(OAuth2AuthorizationRequest.class::cast)
                    .findFirst().orElseThrow();
            mvc.perform(get(CALLBACK).session(session).cookie(device).param("state", saved.getState())
                            .param("error", error).param("error_description", error.equals("access_denied")
                                    ? "AADSTS65004: diagnostic-confidentiel" : "diagnostic-confidentiel")
                            .param("login_hint", "autre@association.example"))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl("/connexion-erreur?code=" + (error.contains(" ") ? "erreur" : error)));
        }
        settled(failures);
        // Si plus personne n'entre (certificat expiré…), le journal du serveur est le seul endroit où lire la cause
        assertThat(output.getAll()).doesNotContain("diagnostic-confidentiel").contains("access_denied (AADSTS65004)");
        assertThat(jdbc.queryForList("SELECT reason FROM sign_in_failure ORDER BY id", String.class))
                .containsExactly("DENIED", "INVALID", "OTHER");
        assertThat(jdbc.queryForList("SELECT DISTINCT username FROM sign_in_failure WHERE probable", String.class))
                .containsExactly(ACCOUNT);
        assertThat(jdbc.queryForObject("SELECT SUM(attempts) FROM sign_in_failure WHERE probable", Long.class)).isEqualTo(4L);
        assertThat(jdbc.queryForObject("SELECT code FROM sign_in_failure WHERE reason = 'DENIED'", String.class))
                .isEqualTo("AADSTS65004");
        assertThat(jdbc.queryForObject("SELECT code FROM sign_in_failure WHERE reason = 'INVALID'", String.class))
                .isEqualTo("invalid_nonce");
    }

    @Test
    void onlyTheFinalFailureIsCountedAndTheLogCannotPreventTheRedirect() throws Exception {
        MockHttpSession session = new MockHttpSession();
        expired(session, "/oauth2/authorization/azure");
        assertThat(size()).isZero();
        expired(session, "/connexion-erreur?code=authorization_request_not_found");
        assertThat(jdbc.queryForObject("SELECT reason FROM sign_in_failure WHERE username = '' AND NOT probable",
                String.class)).isEqualTo("EXPIRED");
        jdbc.execute("DROP TABLE sign_in_failure");
        expired(session, "/oauth2/authorization/azure");
        expired(session, "/connexion-erreur?code=authorization_request_not_found");
    }

    @Test
    void microsoftIdentityIsKeptWhenAccessIsMissingOrGroupsCannotBeRead() throws Exception {
        var request = request("127.0.0.1");
        var response = new MockHttpServletResponse();
        request.setRequestURI("/demandee");
        new HttpSessionRequestCache().saveRequest(request, response);
        success.onAuthenticationSuccess(request, response, new TestingAuthenticationToken(ACCOUNT, null, "ROLE_MEMBRE"));
        settled(failures);
        assertThat(response.getRedirectedUrl()).startsWith("http://localhost/demandee");
        assertThat(size()).isZero();
        success.onAuthenticationSuccess(request, new MockHttpServletResponse(),
                new TestingAuthenticationToken("Invite@association.example", null, "OIDC_USER"));

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer graph = MockRestServiceServer.bindTo(builder).build();
        graph.expect(r -> assertThat(r.getURI().getPath()).contains("transitiveMemberOf")).andRespond(withServerError());
        var service = new EntraGroupsOidcUserService(properties, builder.build());
        Instant now = Instant.now();
        var oidc = new OidcUserRequest(registrations.findByRegistrationId("azure"),
                new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "jeton-fictif", now, now.plusSeconds(60)),
                OidcIdToken.withTokenValue("identite-fictive").subject("abc").claim("preferred_username", ACCOUNT)
                        .issuedAt(now).expiresAt(now.plusSeconds(60)).build());
        var error = assertThrows(OAuth2AuthenticationException.class, () -> service.loadUser(oidc));
        failure.onAuthenticationFailure(request, new MockHttpServletResponse(), error);
        graph.verify();
        settled(failures);
        assertThat(jdbc.queryForList("SELECT reason || ':' || username FROM sign_in_failure WHERE NOT probable ORDER BY id",
                String.class)).containsExactly("NO_ACCESS:invite@association.example", "RIGHTS_UNREADABLE:" + ACCOUNT);
    }

    @Test
    void onlyAnInternalProxyCanProvideTheLastAddressAndDnsDoesNotHoldTheRequest() throws Exception {
        var external = request("8.8.8.8");
        external.addHeader("X-Forwarded-For", "1.1.1.1");
        var proxy = request("10.1.2.3");
        proxy.addHeader("X-Forwarded-For", "1.1.1.1");
        proxy.addHeader("X-Forwarded-For", "192.0.2.1, [2001:4860:4860::8888]:443");
        var wrapped = new HttpServletRequestWrapper(proxy) {
            @Override public String getRemoteAddr() { return "1.1.1.1"; }
        };
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
                failures.record(external, SignInReason.DENIED, "access_denied", null);
                assertThat(dns.started.await(1, TimeUnit.SECONDS)).isTrue();
                failures.record(wrapped, SignInReason.DENIED, "access_denied", null);
                failures.record(request("1.1.1.1"), SignInReason.DENIED, "access_denied", null);
                settled(failures);
            });
            assertThat(jdbc.queryForList("SELECT ip || ':' || country FROM sign_in_failure ORDER BY id", String.class))
                    .containsExactly("8.8.8.8:US", "2001:4860:4860::8888:US", "1.1.1.1:AU");
        } finally {
            dns.release.countDown();
        }
        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
            while (jdbc.queryForObject("SELECT COUNT(*) FROM sign_in_failure WHERE NOT host_checked", Integer.class) != 0) {
                Thread.sleep(20);
            }
        });
        assertThat(jdbc.queryForList("SELECT host FROM sign_in_failure ORDER BY id", String.class))
                .containsExactly("machine.association.example", "", "");
        var local = request("100.64.0.2");
        local.addHeader("X-Forwarded-For", "8.8.8.8, essai.association.example");
        assertThat(ClientAddress.of(local)).isEqualTo("100.64.0.2");
        assertThat(CountryLookup.countryOf("100.64.0.2")).isEmpty();
        assertThat(CountryLookup.countryOf("2001:db8::1")).isEmpty();
        assertThat(CountryLookup.countryOf("192.0.2.1")).isEmpty();
    }

    @Test
    void theTenMinuteWindowDoesNotSlideAndBothRowLimitsApplyEvenToABurst() {
        var local = request("127.0.0.1");
        IntStream.range(0, 8).parallel().forEach(i -> failures.record(request("127.0.0.1"),
                SignInReason.NO_ACCESS, "", ACCOUNT));
        clock.advance(Duration.ofMinutes(9));
        failures.record(local, SignInReason.NO_ACCESS, "", ACCOUNT);
        clock.advance(Duration.ofMinutes(1));
        failures.record(local, SignInReason.NO_ACCESS, "", ACCOUNT);
        settled(failures);
        assertThat(jdbc.queryForList("SELECT attempts FROM sign_in_failure ORDER BY id", Integer.class)).containsExactly(9, 1);
        assertThat(jdbc.queryForObject("SELECT MIN(first_at) FROM sign_in_failure", LocalDateTime.class))
                .isEqualTo(LocalDateTime.of(2026, 3, 2, 0, 30));
        for (int i = 1; i <= 30; i++) {
            failures.record(local, SignInReason.NO_ACCESS, "", i + "@association.example");
        }
        settled(failures);
        assertThat(size()).isEqualTo(31);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sign_in_failure WHERE username = '30@association.example'",
                Integer.class)).isZero();
        clock.advance(Duration.ofSeconds(61));
        failures.record(local, SignInReason.NO_ACCESS, "", "30@association.example");
        settled(failures);
        assertThat(size()).isEqualTo(32);
        // Plein : la ligne la plus ancienne laisse sa place, le journal ne devient jamais aveugle
        LocalDateTime yesterday = LocalDateTime.now(clock).minusDays(1);
        jdbc.batchUpdate("INSERT INTO sign_in_failure (first_at, last_at, reason, code, host_checked) VALUES (?, ?, 'OTHER', ?, TRUE)",
                IntStream.range(32, 2000).mapToObj(i -> new Object[]{yesterday.plusSeconds(i), yesterday.plusSeconds(i), "n" + i}).toList());
        failures.record(local, SignInReason.INVALID, "invalid_nonce", null);
        settled(failures);
        assertThat(size()).isEqualTo(2000);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sign_in_failure WHERE reason = 'INVALID'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT MIN(id) FROM sign_in_failure WHERE code = 'n32'", Long.class)).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sign_in_failure WHERE code = 'n33'", Integer.class)).isEqualTo(1);
        failures.record(local, SignInReason.NO_ACCESS, "", "30@association.example");
        settled(failures);
        assertThat(jdbc.queryForObject("SELECT attempts FROM sign_in_failure WHERE username = '30@association.example'",
                Integer.class)).isEqualTo(2);
    }

    @Test
    void neitherASlowDatabaseNorABurstHoldsASignIn() throws Exception {
        var local = request("127.0.0.1");
        failures.record(local, SignInReason.NO_ACCESS, "", ACCOUNT);
        settled(failures);
        try (var other = database.getConnection()) {
            other.setAutoCommit(false);
            other.createStatement().executeQuery("SELECT * FROM sign_in_failure FOR UPDATE");
            assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
                for (int i = 0; i < 1000; i++) failures.record(local, SignInReason.NO_ACCESS, "", ACCOUNT);
            });
            other.rollback();
        }
        settled(failures);
        // Notées : la première, celle qui attendait la base et les 200 de la file ; le reste de la rafale est abandonné
        assertThat(jdbc.queryForObject("SELECT attempts FROM sign_in_failure", Integer.class)).isBetween(2, 202);
    }

    private static MockHttpServletRequest request(String address) {
        var request = new MockHttpServletRequest("GET", CALLBACK);
        request.setRemoteAddr(address);
        return request;
    }

    private void expired(MockHttpSession session, String target) throws Exception {
        mvc.perform(get(CALLBACK).session(session).param("code", "code-confidentiel").param("state", "demande-expiree"))
                .andExpect(redirectedUrl(target));
        settled(failures);
    }

    private int size() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sign_in_failure", Integer.class);
    }
}
