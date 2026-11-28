package asso.gestion.config;

import asso.gestion.security.OrgSecurityProperties;
import asso.gestion.sharepoint.SharePointProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Variables d'environnement : chaque réglage se lit par sa variable {@code ORG_…} et, sans elle, prend la valeur par
 * défaut attendue ; ce qui est propre à une installation n'en a pas, et le démarrage le réclame en nommant la variable
 * ({@link RequiredSettings}). Sans contexte Spring pour les deux premiers tests : les fichiers de configuration sont
 * lus tels quels et résolus avec un environnement simulé, qui a les règles de nommage du vrai.
 */
class OrgEnvironmentVariablesTests {

    /** Variable lue par un fichier de configuration : {@code ${NOM} } ou {@code ${NOM:défaut} }, en majuscules. */
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{([A-Z][A-Z0-9_]*)[:}]");

    /** Variable (sans son préfixe ORG_), propriété qui la lit, valeur sans variable (null : non comparée). */
    private record Setting(String suffix, String property, String byDefault) {}

    private static final List<Setting> SETTINGS = List.of(
            new Setting("ENTRA_TENANT_ID", "asso.security.tenant-id", ""),
            new Setting("ENTRA_CLIENT_ID", "spring.security.oauth2.client.registration.azure.client-id", ""),
            new Setting("ENTRA_CLIENT_CERTIFICATE", "asso.security.client-certificate", ""),
            new Setting("TENANT_DOMAIN", "asso.security.tenant-domain", ""),
            new Setting("ACCOUNTS_COOKIE", "asso.security.accounts-cookie", ""),
            new Setting("MEMBERS_GROUP", "asso.security.members-group", ""),
            new Setting("BUREAU_GROUP", "asso.security.bureau-group", ""),
            new Setting("ADMINS", "asso.security.admins", ""),
            new Setting("NAME", "asso.org.name", ""),
            new Setting("SHORT_NAME", "asso.org.short-name", ""),
            new Setting("APP_NAME", "asso.org.app-name", ""),
            new Setting("SINCE", "asso.org.since", ""),
            new Setting("WELCOME", "asso.org.welcome", ""),
            new Setting("START_EMPTY", "asso.org.start-empty", "false"),
            new Setting("SOURCE_URL", "asso.org.source-url", ""),
            new Setting("SOURCE_LINK", "asso.org.source-link", "true"),
            new Setting("SHAREPOINT_SITE", "asso.sharepoint.site", ""),
            new Setting("SHAREPOINT_LIBRARY", "asso.sharepoint.library", "Documents"),
            new Setting("SHAREPOINT_ROOT_FOLDER", "asso.sharepoint.root-folder", ""),
            new Setting("SHAREPOINT_PHOTOS_FOLDER", "asso.sharepoint.photos-folder", "Photos"),
            new Setting("SHAREPOINT_URL", "asso.sharepoint-url", ""),
            new Setting("BACKUP_SHAREPOINT_FOLDER", "asso.backup.sharepoint-folder", "Sauvegardes_Application"),
            new Setting("BACKUP_NAME", "asso.backup.name", "gestion-association"),
            new Setting("MAIL_SENDER", "asso.mail.sender", ""),
            new Setting("APP_URL", "asso.mail.app-url", ""),
            new Setting("KEY_VAULT_URI", "asso.secrets.key-vault-uri", ""),
            new Setting("PASSWORD_KEY", "asso.secrets.password-key", ""),
            new Setting("PASSWORD_KEY_SECRET", "asso.secrets.password-key-secret", "admin-passwords-key"),
            new Setting("FCM_SERVICE_ACCOUNT", "asso.push.fcm-service-account", ""),
            new Setting("ENVIRONMENT", "asso.environment", "prod"),
            new Setting("DEV_MAIL_TO", "asso.dev.mail-to", ""),
            new Setting("VERSION", "asso.version", "dev"));

    /** Les seules variables sans préfixe ORG_ : base de données, identité managée, port d'écoute. */
    private static final Set<String> OTHER_VARIABLES = Set.of("SPRING_DATASOURCE_URL", "SPRING_DATASOURCE_USERNAME",
            "SPRING_DATASOURCE_PASSWORD", "AZURE_CLIENT_ID", "PORT");

    /** Variables propres à une installation : sans valeur par défaut, exigées au démarrage. */
    private static final List<String> REQUIRED = List.of("ORG_ENTRA_TENANT_ID", "ORG_TENANT_DOMAIN", "ORG_MEMBERS_GROUP",
            "ORG_BUREAU_GROUP", "ORG_ADMINS", "ORG_MAIL_SENDER");

    @Test
    void theConfigurationFilesReadOnlyTheKnownVariables() throws IOException {
        Set<String> seen = new TreeSet<>();
        for (String file : List.of("application.yml", "application-test.yml")) {
            for (PropertySource<?> source : new YamlPropertySourceLoader().load(file, new ClassPathResource(file))) {
                for (String name : ((EnumerablePropertySource<?>) source).getPropertyNames()) {
                    Matcher variable = VARIABLE.matcher(String.valueOf(source.getProperty(name)));
                    while (variable.find()) {
                        seen.add(variable.group(1));
                    }
                }
            }
        }
        Set<String> known = new TreeSet<>(OTHER_VARIABLES);
        SETTINGS.forEach(setting -> known.add("ORG_" + setting.suffix()));
        // Aucune variable de la liste n'a disparu d'application.yml, et le test connaît toutes celles des fichiers
        assertEquals(List.of(), known.stream().filter(name -> !seen.contains(name)).toList(), "variables absentes d'application.yml");
        known.addAll(List.of("ORG_TEST_DB_URL", "ORG_TEST_DB_USER", "ORG_TEST_DB_PASSWORD"));
        assertEquals(List.of(), seen.stream().filter(name -> !known.contains(name)).toList(), "variables à ajouter à ce test");
        assertEquals(REQUIRED, RequiredSettings.SETTINGS.stream().map(RequiredSettings.Setting::variable).toList());
    }

    @Test
    void eachSettingReadsItsVariableAndOtherwiseItsDefault() throws IOException {
        ConfigurableEnvironment bare = environment(Map.of());
        for (Setting setting : SETTINGS) {
            String variable = "ORG_" + setting.suffix();
            assertEquals(setting.byDefault(), bare.getProperty(setting.property()), setting.property() + " par défaut");
            assertEquals("valeur-org", environment(Map.of(variable, "valeur-org")).getProperty(setting.property()), variable);
        }
        // Ce qui est propre à une installation n'a pas de valeur par défaut
        for (RequiredSettings.Setting required : RequiredSettings.SETTINGS) {
            assertEquals("", bare.getProperty(required.property()), required.variable() + " sans valeur par défaut");
        }
        // L'émetteur des jetons se déduit du tenant
        assertEquals("https://login.microsoftonline.com/11111111-2222-3333-4444-555555555555/v2.0",
                environment(Map.of("ORG_ENTRA_TENANT_ID", "11111111-2222-3333-4444-555555555555"))
                        .getProperty("spring.security.oauth2.client.provider.azure.issuer-uri"));
        // Identité managée d'Azure : repli de l'inscription d'application, et lecture du coffre de clés
        ConfigurableEnvironment azure = environment(Map.of("AZURE_CLIENT_ID", "client-azure"));
        assertEquals("client-azure", azure.getProperty("spring.security.oauth2.client.registration.azure.client-id"));
        assertEquals("client-azure", azure.getProperty("asso.secrets.managed-identity-client-id"));
        assertEquals("client-entra", environment(Map.of("AZURE_CLIENT_ID", "client-azure", "ORG_ENTRA_CLIENT_ID", "client-entra"))
                .getProperty("spring.security.oauth2.client.registration.azure.client-id"));
        // Une variable définie mais vide l'emporte sur la valeur par défaut
        assertEquals("", environment(Map.of("ORG_SHAREPOINT_LIBRARY", "")).getProperty("asso.sharepoint.library"));
    }

    /**
     * Démarrage réel de Spring Boot (sans aucun composant de l'application) : application.yml et le contrôle des
     * variables obligatoires sont chargés comme en service, et les propriétés sont lues comme le font {@code @Value}
     * et {@code @ConfigurationProperties}.
     */
    @Test
    void startupRequiresTheSettingsOfTheInstallationAndNamesTheMissingVariables() {
        Map<String, String> container = new LinkedHashMap<>();
        container.put("PORT", "8080");
        container.put("ORG_ENTRA_TENANT_ID", "11111111-2222-3333-4444-555555555555");
        container.put("ORG_ENTRA_CLIENT_ID", "client-entra");
        container.put("ORG_ENTRA_CLIENT_CERTIFICATE", "certificat");
        container.put("ORG_TENANT_DOMAIN", "cne.example");
        container.put("ORG_MEMBERS_GROUP", "adherents@cne.example");
        container.put("ORG_BUREAU_GROUP", "bureau@cne.example");
        container.put("ORG_ADMINS", "chef@cne.example,admins@cne.example");
        container.put("ORG_SHAREPOINT_SITE", "cne.sharepoint.example:/sites/club");
        container.put("ORG_SHAREPOINT_LIBRARY", "Partage");
        container.put("ORG_SHAREPOINT_ROOT_FOLDER", "Planning/Partage");
        container.put("ORG_MAIL_SENDER", "contact@cne.example");
        container.put("ORG_APP_URL", "https://planning.cne.example");
        container.put("SPRING_DATASOURCE_URL", "jdbc:postgresql://serveur:5432/base");
        container.put("SPRING_DATASOURCE_USERNAME", "identite");
        container.put("SPRING_DATASOURCE_PASSWORD", "");
        container.put("ORG_KEY_VAULT_URI", "https://coffre.example/");
        container.put("AZURE_CLIENT_ID", "identite-managee");
        container.put("ORG_FCM_SERVICE_ACCOUNT", "compte-firebase");
        container.put("ORG_ENVIRONMENT", "dev");
        container.put("ORG_DEV_MAIL_TO", "essais@cne.example");
        container.put("ORG_PASSWORD_KEY_SECRET", "cle-dev");
        container.put("ORG_VERSION", "0.1.64");
        container.put("ORG_NAME", "Club nautique de l'Étang");

        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("server.port", "8080");
        expected.put("spring.application.name", "gestion-association");
        expected.put("spring.security.oauth2.client.provider.azure.issuer-uri",
                "https://login.microsoftonline.com/11111111-2222-3333-4444-555555555555/v2.0");
        expected.put("spring.security.oauth2.client.registration.azure.client-id", "client-entra");
        expected.put("asso.security.client-certificate", "certificat");
        expected.put("asso.sharepoint.photos-folder", "Photos");
        expected.put("asso.sharepoint-url", "");
        expected.put("asso.backup.sharepoint-folder", "Sauvegardes_Application");
        expected.put("asso.mail.sender", "contact@cne.example");
        expected.put("asso.mail.app-url", "https://planning.cne.example");
        expected.put("spring.datasource.url", "jdbc:postgresql://serveur:5432/base");
        expected.put("spring.datasource.username", "identite");
        expected.put("spring.datasource.password", "");
        expected.put("asso.secrets.key-vault-uri", "https://coffre.example/");
        expected.put("asso.secrets.password-key", "");
        expected.put("asso.secrets.password-key-secret", "cle-dev");
        expected.put("asso.secrets.managed-identity-client-id", "identite-managee");
        expected.put("asso.push.fcm-service-account", "compte-firebase");
        expected.put("asso.environment", "dev");
        expected.put("asso.dev.mail-to", "essais@cne.example");
        expected.put("asso.version", "0.1.64");
        expected.put("asso.org.name", "Club nautique de l'Étang");
        // Identité de l'association : sans variable, les valeurs par défaut de l'application (config/Organization)
        expected.put("asso.org.short-name", "");
        expected.put("asso.org.app-name", "");
        expected.put("asso.org.since", "");
        expected.put("asso.org.welcome", "");
        expected.put("asso.org.start-empty", "false");
        expected.put("asso.org.source-url", "");

        try (ConfigurableApplicationContext context = start(container)) {
            ConfigurableEnvironment environment = context.getEnvironment();
            expected.forEach((property, value) -> assertEquals(value, environment.getProperty(property), property));
            OrgSecurityProperties security = Binder.get(environment).bind("asso.security", OrgSecurityProperties.class).get();
            assertEquals("cne.example", security.getTenantDomain());
            assertEquals("adherents@cne.example", security.getMembersGroup());
            assertEquals("bureau@cne.example", security.getBureauGroup());
            assertEquals(List.of("chef@cne.example", "admins@cne.example"), security.getAdmins());
            assertEquals("certificat", security.getClientCertificate());
            SharePointProperties sharePoint = Binder.get(environment).bind("asso.sharepoint", SharePointProperties.class).get();
            assertEquals("cne.sharepoint.example:/sites/club", sharePoint.getSite());
            assertEquals("Partage", sharePoint.getLibrary());
            assertEquals("Planning/Partage", sharePoint.getRootFolder());
        }

        // Les documents SharePoint sont facultatifs : sans site, l'application démarre
        Map<String, String> withoutSharePoint = new LinkedHashMap<>(container);
        withoutSharePoint.remove("ORG_SHAREPOINT_SITE");
        try (ConfigurableApplicationContext context = start(withoutSharePoint)) {
            assertEquals("", context.getEnvironment().getProperty("asso.sharepoint.site"));
        }

        // Une variable obligatoire absente, ou vide : démarrage refusé, la variable est nommée (et elle seule)
        for (String variable : REQUIRED) {
            for (boolean blank : new boolean[]{false, true}) {
                Map<String, String> incomplete = new LinkedHashMap<>(container);
                if (blank) {
                    incomplete.put(variable, "  ");
                } else {
                    incomplete.remove(variable);
                }
                RequiredSettings.MissingException refused = assertThrows(RequiredSettings.MissingException.class,
                        () -> start(incomplete).close(), variable + (blank ? " vide" : " absente"));
                assertEquals(List.of(variable), refused.variables());
                assertTrue(refused.getMessage().startsWith("Démarrage refusé : une variable d'environnement obligatoire est absente ou vide.\n  - "
                        + variable + " : "), refused.getMessage());
                for (String other : REQUIRED) {
                    assertEquals(other.equals(variable), refused.getMessage().contains(other), refused.getMessage());
                }
            }
        }

        // Rien de défini : toutes les variables obligatoires sont nommées, d'un coup, avec la marche à suivre
        RequiredSettings.MissingException refused = assertThrows(RequiredSettings.MissingException.class, () -> start(Map.of()).close());
        assertEquals(REQUIRED, refused.variables());
        assertTrue(refused.getMessage().startsWith("Démarrage refusé : 6 variables d'environnement obligatoires sont absentes ou vides."),
                refused.getMessage());
        assertTrue(refused.getMessage().contains("\n  - ORG_TENANT_DOMAIN : domaine des comptes Microsoft 365, ex. association.example"),
                refused.getMessage());
        List<String> lines = new ArrayList<>(refused.getMessage().lines().toList());
        assertEquals(7, lines.size(), refused.getMessage());
        var analysis = new RequiredSettings.Analyzer().analyze(new IllegalStateException("démarrage", refused));
        assertEquals(refused.getMessage(), analysis.getDescription());
        assertEquals("Définir " + String.join(", ", REQUIRED) + " dans l'environnement de l'application, puis la relancer.",
                analysis.getAction());
    }

    /** Aucun composant : seul l'environnement est préparé (application.yml, post-processeurs de spring.factories). */
    private static final class NoBeans {}

    private static ConfigurableApplicationContext start(Map<String, String> variables) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, new LinkedHashMap<>(variables)));
        return new SpringApplicationBuilder(NoBeans.class).web(WebApplicationType.NONE).environment(environment)
                .bannerMode(Banner.Mode.OFF).logStartupInfo(false).run();
    }

    /**
     * Environnement d'un conteneur qui porte ces variables : variables d'environnement (avec leurs règles de nommage),
     * puis application.yml.
     */
    private static ConfigurableEnvironment environment(Map<String, String> variables) throws IOException {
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
