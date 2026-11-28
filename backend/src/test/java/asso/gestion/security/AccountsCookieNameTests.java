package asso.gestion.security;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Nom du cookie des comptes mémorisés réglé par ORG_ACCOUNTS_COOKIE (sans réglage : EventTemplatesAndAccountTests). */
@SpringBootTest(properties = "asso.security.accounts-cookie=ANCIENS_COMPTES")
@ActiveProfiles("test")
@AutoConfigureMockMvc
class AccountsCookieNameTests {

    @Autowired private MockMvc mvc;

    private static RequestPostProcessor login(String username) {
        return oidcLogin().idToken(t -> t.claim("preferred_username", username).claim("name", username))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"));
    }

    @Test
    void theCookieIsIssuedAndReadUnderTheConfiguredNameOnly() throws Exception {
        var first = mvc.perform(get("/api/me").session(new MockHttpSession()).with(login("monique@association.example")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accounts.length()").value(1))
                .andReturn().getResponse();
        Cookie cookie = first.getCookie("ANCIENS_COMPTES");
        assertNotNull(cookie, "cookie émis sous le nom réglé");
        assertTrue(cookie.isHttpOnly());
        assertNull(first.getCookie(AccountSwitchService.COOKIE_NAME), "rien sous le nom par défaut");
        assertEquals(1, Arrays.stream(first.getCookies()).filter(c -> c.getValue().equals(cookie.getValue())).count());

        // Le jeton présenté sous le nom réglé est reconnu : le second compte rejoint le premier, sans jeton neuf
        var second = mvc.perform(get("/api/me").session(new MockHttpSession()).cookie(cookie).with(login("paul@association.example")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accounts.length()").value(2))
                .andReturn().getResponse();
        assertNull(second.getCookie("ANCIENS_COMPTES"), "jeton connu : aucun cookie récrit");

        // Le même jeton présenté sous le nom par défaut est ignoré : appareil inconnu, jeton neuf sous le nom réglé
        var ignored = mvc.perform(get("/api/me").session(new MockHttpSession())
                        .cookie(new Cookie(AccountSwitchService.COOKIE_NAME, cookie.getValue())).with(login("paul@association.example")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accounts.length()").value(1))
                .andReturn().getResponse();
        assertNotNull(ignored.getCookie("ANCIENS_COMPTES"));
        assertNotEquals(cookie.getValue(), ignored.getCookie("ANCIENS_COMPTES").getValue());
        assertNull(ignored.getCookie(AccountSwitchService.COOKIE_NAME));
    }

    @Test
    void aMalformedOrReservedNameStopsTheStartup() {
        for (String refused : new String[] {"JSESSIONID", "xsrf-token", "nom avec espace", "nom;autre", "1COMPTES", "A".repeat(65)}) {
            assertThrows(IllegalStateException.class, () -> new AccountSwitchService(null, null, refused), refused);
        }
        assertDoesNotThrow(() -> new AccountSwitchService(null, null, ""));
        assertDoesNotThrow(() -> new AccountSwitchService(null, null, " ANCIENS_COMPTES "));
    }
}
