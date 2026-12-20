package asso.gestion.config;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Adresse du code source proposée à tous les utilisateurs dans « À propos » (licence AGPL-3.0, article 13) :
 * {@code ORG_SOURCE_URL}, par défaut le dépôt d'origine ; jamais une adresse qui ne serait pas en https://.
 * Le lien est affiché par défaut ; {@code ORG_SOURCE_LINK=false} le masque.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class SourceCodeTests {

    private static final String DEFAULT = "https://github.com/admina3lchamps/Gestion_Association";

    @Autowired private MockMvc mvc;

    private static RequestPostProcessor membre() { return user("membre").roles("MEMBRE"); }

    private static String projectAuthor() throws IOException {
        String prefix = "Application développée par ";
        String credit = Files.readAllLines(Path.of("../README.md")).stream()
                .filter(line -> line.startsWith(prefix)).findFirst().orElseThrow();
        return credit.substring(prefix.length(), credit.lastIndexOf('.'));
    }

    @Test
    void everyMemberIsOfferedTheSourceCodeOfTheOriginalRepositoryByDefault() throws Exception {
        // Sans réglage : le dépôt d'origine, lu par un simple membre avec la version
        mvc.perform(get("/api/version").with(membre())).andExpect(status().isOk())
                .andExpect(jsonPath("$.sourceUrl").value(DEFAULT))
                .andExpect(jsonPath("$.author").value(projectAuthor()))
                .andExpect(jsonPath("$.version").exists())
                .andExpect(jsonPath("$.environment").value("prod"));
        // Réservé aux personnes qui utilisent l'application : ni sans connexion, ni avec un compte sans droit
        mvc.perform(get("/api/version")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/version").with(user("invite"))).andExpect(status().isForbidden());

        // Vide, absente ou faite d'espaces : la valeur par défaut ; sinon l'adresse réglée, sans ses espaces
        assertEquals(DEFAULT, SourceCode.DEFAULT_URL);
        assertEquals(DEFAULT, new SourceCode(null).url());
        assertEquals(DEFAULT, new SourceCode("").url());
        assertEquals(DEFAULT, new SourceCode("   ").url());
        assertEquals("https://forge.asso.example/club/planning", new SourceCode(" https://forge.asso.example/club/planning ").url());
        assertEquals("https://forge.asso.example/planning?ref=v2#lisez-moi", new SourceCode("https://forge.asso.example/planning?ref=v2#lisez-moi").url());

        // La variable d'environnement ORG_SOURCE_URL alimente la propriété asso.org.source-url (application.yml)
        assertEquals("", environment(Map.of()).getProperty("asso.org.source-url"));
        assertEquals("https://forge.asso.example/planning",
                environment(Map.of("ORG_SOURCE_URL", "https://forge.asso.example/planning")).getProperty("asso.org.source-url"));
    }

    @Test
    void anAddressThatIsNotACompleteHttpsAddressPreventsStartup() {
        // Un lien montré à tous les membres : ni script, ni adresse relative, ni http, ni identifiants dans l'adresse.
        // Le démarrage est refusé plutôt que de proposer en silence un autre code source que celui voulu.
        List<String> invalid = List.of(
                "http://forge.asso.example/planning",
                "javascript:alert(1)",
                "data:text/html,<script>alert(1)</script>",
                "//forge.asso.example/planning",
                "/planning",
                "forge.asso.example/planning",
                "https://",
                "https:///planning",
                "https://github.com@pirate.example/planning",
                "https://forge.asso.example/plan ning",
                "https://forge.asso.example/\"onmouseover=\"alert(1)",
                "https://forge.asso.example/" + "a".repeat(1000));
        for (String value : invalid) {
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> new SourceCode(value), value);
            assertTrue(e.getMessage().contains("ORG_SOURCE_URL") && e.getMessage().contains("https://"), e.getMessage());
        }
    }

    @Test
    void anUnknownValueOfTheLinkSettingPreventsStartup() throws Exception {
        // Lien affiché sans réglage ; « true » et « false » se lisent sans égard à la casse ni aux espaces
        assertTrue(new SourceCode("").linkShown());
        assertTrue(new SourceCode("", null).linkShown());
        assertTrue(new SourceCode("", "").linkShown());
        assertTrue(new SourceCode("", "   ").linkShown());
        assertTrue(new SourceCode("", "true").linkShown());
        assertTrue(new SourceCode("", " TRUE ").linkShown());
        assertFalse(new SourceCode("", "false").linkShown());
        assertFalse(new SourceCode("", " False ").linkShown());
        // Masquer le lien ne change pas l'adresse réglée
        assertEquals("https://forge.asso.example/club/planning", new SourceCode("https://forge.asso.example/club/planning", "false").url());

        // Toute autre valeur empêche le démarrage : ni lien masqué en silence, ni lien affiché malgré le réglage
        for (String value : List.of("non", "oui", "0", "1", "faux", "true false")) {
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> new SourceCode("", value), value);
            assertTrue(e.getMessage().contains("ORG_SOURCE_LINK") && e.getMessage().contains("true")
                    && e.getMessage().contains("false"), e.getMessage());
        }

        // La variable d'environnement ORG_SOURCE_LINK alimente la propriété asso.org.source-link (application.yml)
        assertEquals("true", environment(Map.of()).getProperty("asso.org.source-link"));
        assertEquals("false", environment(Map.of("ORG_SOURCE_LINK", "false")).getProperty("asso.org.source-link"));
    }

    /** Association qui a modifié l'application : l'adresse de SON code source. */
    @Nested
    @TestPropertySource(properties = "asso.org.source-url= https://forge.asso.example/club/planning ")
    class AutreDepot {

        @Autowired private MockMvc mvc;

        @Test
        void theConfiguredAddressReplacesTheOriginalRepository() throws Exception {
            mvc.perform(get("/api/version").with(membre())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.sourceUrl").value("https://forge.asso.example/club/planning"));
        }
    }

    /** Association qui ne veut pas du lien dans « À propos » : {@code ORG_SOURCE_LINK=false}. */
    @Nested
    @TestPropertySource(properties = "asso.org.source-link=false")
    class LienMasque {

        @Autowired private MockMvc mvc;

        @Test
        void theSourceLinkCanBeHidden() throws Exception {
            // Sans le champ sourceUrl, « À propos » n'affiche pas le lien ; la version reste lue
            mvc.perform(get("/api/version").with(membre())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.author").value(projectAuthor()))
                    .andExpect(jsonPath("$.version").exists())
                    .andExpect(jsonPath("$.environment").value("prod"))
                    .andExpect(jsonPath("$.sourceUrl").doesNotExist());
        }
    }

    /** Environnement d'un conteneur qui porte ces variables, suivi d'application.yml. */
    private static StandardEnvironment environment(Map<String, String> variables) throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        MutablePropertySources sources = environment.getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        sources.replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, new LinkedHashMap<>(variables)));
        for (PropertySource<?> source : new YamlPropertySourceLoader().load("application.yml", new ClassPathResource("application.yml"))) {
            sources.addLast(source);
        }
        return environment;
    }
}
