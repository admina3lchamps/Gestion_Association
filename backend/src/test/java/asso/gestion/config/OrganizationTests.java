package asso.gestion.config;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.resource.ResourceResolverChain;
import org.springframework.web.servlet.resource.ResourceTransformerChain;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Identité de l'association ({@link Organization}) et pages servies sans Angular ({@link OrganizationPages}), sans
 * contexte Spring : valeurs par défaut (« Mon association », « Asso »), valeurs vides, et contenu inchangé tant que rien n'est configuré.
 */
class OrganizationTests {

    private static final Organization CLUB = new Organization("Club nautique de l'Étang", "CNE", "", "2004",
            "contact@cne.example", "cne.example");

    @Test
    void anEmptyOrMissingValueTakesTheNeutralDefault() {
        for (Organization byDefault : new Organization[]{Organization.defaults(), new Organization("", "  ", null, "", "", null)}) {
            assertEquals("Mon association", byDefault.name());
            assertEquals("Asso", byDefault.shortName());
            assertEquals("Asso", byDefault.appName());
            assertNull(byDefault.since(), "pas d'année de création par défaut");
            assertEquals("Mon association. Bienvenue !", byDefault.welcome());
            // Boîte d'envoi et domaine des comptes : propres à l'installation, aucune valeur par défaut
            assertEquals("", byDefault.mailSender());
            assertEquals("", byDefault.tenantDomain());
            assertEquals("Asso", byDefault.fileLabel());
        }

        // Nom de l'application : le sigle tant qu'il n'est pas donné
        assertEquals("Club nautique de l'Étang", CLUB.name());
        assertEquals("CNE", CLUB.appName());
        assertEquals("Régates", new Organization("Club", "CNE", " Régates ", "", "", "").appName());
        assertEquals(new Organization.View("Club nautique de l'Étang", "CNE", "CNE", 2004, "contact@cne.example",
                "cne.example"), CLUB.view());

        // Année de création : vide = non affichée ; une valeur qui n'est pas une année ne l'est pas non plus
        assertEquals(2004, new Organization("", "", "", " 2004 ", "", "").since());
        for (String none : new String[]{"", " ", null, "abc", "20044", "-5", "0", "86"}) {
            assertNull(new Organization("", "", "", none, "", "").since(), "année « " + none + " »");
        }

        // Texte de configuration sur une ligne ; sigle utilisable dans un nom de fichier
        Organization odd = new Organization("Club\n nautique\t de  X ", " C/N:E ", "", "", "", "");
        assertEquals("Club nautique de X", odd.name());
        assertEquals("C/N:E", odd.shortName());
        assertEquals("C-N-E", odd.fileLabel());
    }

    /**
     * Priorité de chaque champ : réglage d'un administrateur, sinon configuration ({@code ORG_…}), sinon valeur par défaut
     * ou valeur qui découle du sigle et du nom. Un champ vidé retombe sur le niveau suivant.
     */
    @Test
    void theAdministratorsChoiceComesBeforeTheConfigurationThenTheDefault() {
        Organization.Custom[] chosen = {Organization.Custom.NONE};
        Organization.Source source = () -> chosen[0];
        Organization byDefault = new Organization("", "", "", "", "", "contact@association.example", "association.example", source);
        Organization club = new Organization("Club nautique de l'Étang", "CNE", "CNE Planning", "2004", "Bon vent !",
                "contact@cne.example", "cne.example", source);
        Organization bare = new Organization("Club nautique de l'Étang", "CNE", "", "", "", "contact@cne.example", "cne.example", source);

        // Sans réglage : la configuration, sinon les valeurs par défaut ; nom de l'application et texte d'accueil suivent le sigle et le nom
        assertEquals(new Organization.View("Mon association", "Asso", "Asso", null, "contact@association.example",
                "association.example", "Mon association. Bienvenue !", 0), byDefault.view());
        assertEquals(new Organization.View("Club nautique de l'Étang", "CNE", "CNE Planning", 2004, "contact@cne.example",
                "cne.example", "Bon vent !", 0), club.view());
        assertEquals(new Organization.View("Club nautique de l'Étang", "CNE", "CNE", null, "contact@cne.example",
                "cne.example", "Club nautique de l'Étang. Bienvenue !", 0), bare.view());

        // Tout est réglé par un administrateur : son choix l'emporte partout, quelle que soit la configuration
        chosen[0] = new Organization.Custom("Les Voiles", "LV", "Régates", "1999", false, "Hissez haut !", 7, 300, 150);
        for (Organization o : new Organization[]{byDefault, club, bare}) {
            o.refresh();
            assertEquals("Les Voiles|LV|Régates|1999|Hissez haut !|7", o.name() + "|" + o.shortName() + "|" + o.appName() + "|"
                    + o.since() + "|" + o.welcome() + "|" + o.logoVersion());
        }

        // Un seul champ réglé : les autres gardent la configuration ; ce qui découle du nom et du sigle les suit
        chosen[0] = new Organization.Custom("Les Voiles", "", "", "", false, "", 0, 0, 0);
        club.refresh();
        bare.refresh();
        byDefault.refresh();
        assertEquals("Les Voiles|CNE|CNE Planning|2004|Bon vent !", club.name() + "|" + club.shortName() + "|" + club.appName() + "|"
                + club.since() + "|" + club.welcome());
        assertEquals("Les Voiles|CNE|CNE|null|Les Voiles. Bienvenue !", bare.name() + "|" + bare.shortName() + "|" + bare.appName() + "|"
                + bare.since() + "|" + bare.welcome());
        assertEquals("Les Voiles|Asso|Asso|null|Les Voiles. Bienvenue !", byDefault.name() + "|" + byDefault.shortName() + "|"
                + byDefault.appName() + "|" + byDefault.since() + "|" + byDefault.welcome());
        chosen[0] = new Organization.Custom("", "LV", "", "1999", false, "", 0, 0, 0);
        club.refresh();
        bare.refresh();
        assertEquals("Club nautique de l'Étang|LV|CNE Planning|1999", club.name() + "|" + club.shortName() + "|" + club.appName() + "|" + club.since());
        assertEquals("Club nautique de l'Étang|LV|LV|1999", bare.name() + "|" + bare.shortName() + "|" + bare.appName() + "|" + bare.since());

        // Année masquée par un administrateur : non affichée, qu'elle vienne de son réglage ou de la configuration
        chosen[0] = new Organization.Custom("", "", "", "1999", true, "", 0, 0, 0);
        club.refresh();
        assertNull(club.since());
        chosen[0] = new Organization.Custom("", "", "", "", true, "", 0, 0, 0);
        club.refresh();
        assertNull(club.since());

        // Logo choisi seul : le nom et le sigle restent ceux par défaut
        chosen[0] = new Organization.Custom("", "", "", "", false, "", 3, 64, 64);
        byDefault.refresh();
        assertEquals("Mon association|Asso", byDefault.name() + "|" + byDefault.shortName());
        assertEquals(3, byDefault.logoVersion());

        // Tout est vidé : retour exact à la configuration, sinon aux valeurs par défaut
        chosen[0] = Organization.Custom.NONE;
        for (Organization o : new Organization[]{byDefault, club, bare}) {
            o.refresh();
        }
        assertEquals("Mon association. Bienvenue !", byDefault.welcome());
        assertEquals(new Organization.View("Club nautique de l'Étang", "CNE", "CNE Planning", 2004, "contact@cne.example",
                "cne.example", "Bon vent !", 0), club.view());
        assertNull(bare.since());

        // Valeurs lues en base hors des bornes de la saisie (écrites à la main) : une ligne, coupées, année ignorée
        chosen[0] = new Organization.Custom("Club\nnautique " + "x".repeat(300), "s".repeat(80), "", "<b>1999</b>", false, "w".repeat(400), 0, 0, 0);
        club.refresh();
        assertTrue(club.name().startsWith("Club nautique xxx") && club.name().length() == Organization.MAX_NAME, club.name());
        assertEquals(Organization.MAX_SHORT_NAME, club.shortName().length());
        assertEquals(Organization.MAX_WELCOME, club.welcome().length());
        assertEquals(2004, club.since());

        // Base inaccessible : les derniers réglages lus restent en vigueur ; jamais lus : la configuration
        chosen[0] = new Organization.Custom("Les Voiles", "", "", "", false, "", 0, 0, 0);
        club.refresh();
        Organization.Source broken = () -> {
            throw new IllegalStateException("base arrêtée");
        };
        boolean[] down = {true};
        Organization fragile = new Organization("Club", "CNE", "", "2004", "", "", "", () -> down[0] ? broken.read() : chosen[0]);
        assertEquals("Club", fragile.name());
        down[0] = false;
        fragile.refresh();
        assertEquals("Les Voiles", fragile.name());
        down[0] = true;
        fragile.refresh();
        assertEquals("Les Voiles", fragile.name());
    }

    @Test
    void staticPagesAreUntouchedByDefaultAndCarryTheConfiguredNamesOtherwise() throws IOException {
        // Configuration par défaut : le fichier lui-même est servi (mêmes octets, mêmes en-têtes qu'avant)
        for (String file : new String[]{"index.html", "manifest.webmanifest", "offline.html", "sw.js", "boot.js", "installation.js"}) {
            Resource original = new ClassPathResource("static/" + file);
            assertSame(original, pages(Organization.defaults()).transform(null, original, CHAIN), file);
        }

        // Autre association : seuls les textes changent, jamais un nom de fichier ni un script
        Resource sw = new ClassPathResource("static/sw.js");
        assertSame(sw, pages(CLUB).transform(null, sw, CHAIN));
        Resource logo = new ClassPathResource("static/logo.png");
        assertSame(logo, pages(CLUB).transform(null, logo, CHAIN), "logo par défaut tant qu'aucun n'est choisi");

        String index = served(CLUB, "index.html");
        assertTrue(index.contains("<title>CNE</title>"), index);
        assertTrue(index.contains("<meta name=\"apple-mobile-web-app-title\" content=\"CNE\">"), index);
        assertTrue(index.contains("<meta name=\"application-name\" content=\"CNE\">"), index);
        assertEquals(text("index.html").replace(">Asso<", ">CNE<").replace("content=\"Asso\"", "content=\"CNE\""), index,
                "le reste de la page (scripts, styles, liens) est celui du fichier");

        // Script propre à l'installation : chargé par la page, par défaut comme pour une autre association, avant boot.js
        String defaultPage = text("index.html");
        assertInstallationScriptRunsFirst(defaultPage);
        assertInstallationScriptRunsFirst(index);
        // … et ce contrôle refuse une page où il serait retiré, différé, ou placé après le démarrage
        String tag = "<script src=\"installation.js\"></script>";
        String boot = "<script src=\"boot.js\"></script>";
        for (String broken : new String[]{defaultPage.replace(tag, ""), defaultPage.replace(tag, "<script src=\"installation.js\" defer></script>"),
                defaultPage.replace(tag, "<script src=\"installation.js\" async></script>"),
                defaultPage.replace(tag, "<script type=\"module\" src=\"installation.js\"></script>"),
                defaultPage.replace(tag, "").replace(boot, boot + tag)}) {
            assertThrows(AssertionError.class, () -> assertInstallationScriptRunsFirst(broken), broken);
        }

        JsonNode manifest = new ObjectMapper().readTree(served(CLUB, "manifest.webmanifest"));
        assertEquals("CNE – Club nautique de l'Étang", manifest.get("name").asText());
        assertEquals("CNE", manifest.get("short_name").asText());
        assertEquals("Planning, présences, tâches et documents de l'association Club nautique de l'Étang",
                manifest.get("description").asText());
        JsonNode source = new ObjectMapper().readTree(text("manifest.webmanifest"));
        assertEquals(source.get("icons"), manifest.get("icons"));
        assertEquals(source.get("start_url"), manifest.get("start_url"));
        assertEquals(source.get("id"), manifest.get("id"));

        String offline = served(CLUB, "offline.html");
        assertTrue(offline.contains("<title>CNE – Pas de connexion</title>"), offline);
        assertTrue(offline.contains("<img src=\"/icons/icon-192.png\" alt=\"CNE\">"), offline);
        assertTrue(offline.contains("<p>L'application CNE a besoin d'Internet"), offline);
        for (String page : new String[]{index.substring(0, index.indexOf("</head>")), manifest.toString(), offline}) {
            assertFalse(page.contains("Asso") || page.contains("Mon association"), page);
        }

        // Nom contenant du HTML ou des guillemets : échappé dans les pages, intact (et JSON valide) dans le manifeste
        Organization hostile = new Organization("Les <b>Amis</b> & \"Cie\"", "L<A&C", "", "", "", "");
        String hostileIndex = served(hostile, "index.html");
        assertTrue(hostileIndex.contains("<title>L&lt;A&amp;C</title>"), hostileIndex);
        assertTrue(hostileIndex.contains("content=\"L&lt;A&amp;C\""), hostileIndex);
        assertFalse(hostileIndex.contains("L<A"), hostileIndex);
        String hostileOffline = served(hostile, "offline.html");
        assertTrue(hostileOffline.contains("alt=\"L&lt;A&amp;C\"") && hostileOffline.contains("L'application L&lt;A&amp;C a besoin"), hostileOffline);
        assertFalse(hostileOffline.contains("L<A"), hostileOffline);
        JsonNode hostileManifest = new ObjectMapper().readTree(served(hostile, "manifest.webmanifest"));
        assertEquals("L<A&C – Les <b>Amis</b> & \"Cie\"", hostileManifest.get("name").asText());
        assertEquals("L<A&C", hostileManifest.get("short_name").asText());
        assertEquals(source.get("icons"), hostileManifest.get("icons"));
    }

    private static OrganizationPages pages(Organization organization) {
        return new OrganizationPages(organization);
    }

    /**
     * La page charge le script propre à l'installation ({@code installation.js}, vide par défaut) par une balise
     * simple — ni {@code defer}, ni {@code async}, ni module : il s'exécute tout de suite — placée AVANT {@code boot.js} :
     * c'est par lui qu'une installation reprend les réglages gardés par les appareils, avant le démarrage.
     */
    static void assertInstallationScriptRunsFirst(String page) {
        String tag = "<script src=\"installation.js\"></script>";
        Matcher scripts = Pattern.compile("<script\\b[^>]*installation\\.js[^>]*>").matcher(page);
        assertTrue(scripts.find(), "installation.js chargé par la page : " + page);
        assertEquals("<script src=\"installation.js\">", scripts.group(), "ni defer, ni async, ni module");
        assertFalse(scripts.find(), "une seule balise pour installation.js : " + page);
        int boot = page.indexOf("<script src=\"boot.js\"></script>");
        assertTrue(boot > page.indexOf(tag), "installation.js avant boot.js : " + page);
    }

    /** Contenu servi pour ce fichier ; le fichier d'origine n'est pas rendu tel quel. */
    private static String served(Organization organization, String file) throws IOException {
        Resource original = new ClassPathResource("static/" + file);
        Resource result = pages(organization).transform(null, original, CHAIN);
        assertNotSame(original, result, file);
        assertEquals(file, result.getFilename(), "même nom : même type de contenu");
        return result.getContentAsString(StandardCharsets.UTF_8);
    }

    private static String text(String file) throws IOException {
        return new ClassPathResource("static/" + file).getContentAsString(StandardCharsets.UTF_8);
    }

    /** Fin de la chaîne de transformation : la ressource telle quelle. */
    private static final ResourceTransformerChain CHAIN = new ResourceTransformerChain() {
        @Override
        public ResourceResolverChain getResolverChain() {
            return null;
        }

        @Override
        public Resource transform(HttpServletRequest request, Resource resource) {
            return resource;
        }
    };
}
