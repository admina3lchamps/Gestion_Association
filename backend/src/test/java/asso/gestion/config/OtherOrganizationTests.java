package asso.gestion.config;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Application configurée pour une autre association (variables {@code ORG_NAME}, {@code ORG_SHORT_NAME}… et celles de
 * la boîte d'envoi et du domaine) : plus aucun texte ne porte le nom ou le sigle par défaut, et l'interface reçoit l'identité à afficher.
 */
@SpringBootTest(properties = {
        "asso.org.name=Club nautique de l'Étang",
        "asso.org.short-name=CNE",
        "asso.org.app-name=CNE Planning",
        "asso.org.since=2004",
        "asso.mail.sender=contact@cne.example",
        "asso.mail.app-url=https://planning.cne.example",
        "asso.security.tenant-domain=cne.example",
        "asso.security.members-group=membres@cne.example",
        "asso.security.admins=admin@club.example"})
class OtherOrganizationTests extends OrganizationScenario {

    @Test
    void mailsPagesFilesAndSettingsCarryTheConfiguredOrganization() throws Exception {
        Texts t = produce();
        String today = LocalDate.now(ZoneId.of("Europe/Paris")).format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));

        // Sondage
        assertEquals("[CNE Sondage] Sortie de printemps", t.poll().subject());
        assertEquals("[Test] [CNE Sondage] Sortie de printemps", t.pollTest().subject());
        for (String html : new String[]{t.poll().html(), t.pollTest().html()}) {
            assertTrue(html.contains("Répondre au sondage dans CNE App</a>"), html);
            assertTrue(html.contains("Sondage partagé par lea@club.example pour l'association Club nautique de l&#39;Étang."), html);
            assertTrue(html.contains(">Ouvrir CNE App</a>"), html);
            // En-tête : le nom est écrit en texte, à côté du logo
            assertTrue(html.contains(">Club nautique de l&#39;Étang</span>") && html.contains("alt=\"Logo CNE\""), html);
        }
        // E-mail groupé du bureau
        assertEquals("Assemblée générale", t.bureau().subject());
        assertTrue(t.bureau().html().contains("Message de Léa pour le bureau de l'association Club nautique de l&#39;Étang, "
                + "envoyé à tous les membres."), t.bureau().html());
        assertTrue(t.bureau().html().contains(">Ouvrir l'application CNE</a>"), t.bureau().html());
        // Rapport hebdomadaire, récapitulatif, alerte de sûreté
        assertEquals("CNE – Rapport hebdomadaire d'utilisation du " + today, t.report().subject());
        assertTrue(t.report().html().contains(">Ouvrir l'application CNE</a>"), t.report().html());
        assertEquals("CNE – Récapitulatif du " + today, t.digest().subject());
        assertTrue(t.digest().html().contains(">Ouvrir CNE App</a>") && t.digest().html().contains("alt=\"Logo CNE\""), t.digest().html());
        assertTrue(t.alert().subject().startsWith("[CNE] Alerte de sûreté : "), t.alert().subject());
        assertTrue(t.alert().html().contains("Message automatique de l'application CNE Planning :"), t.alert().html());

        // Fichier, pages et messages
        assertEquals("Photos CNE " + LocalDate.now(ZoneId.of("Europe/Paris")) + ".zip", t.zipName());
        assertTrue(t.accessDenied().contains("<title>Accès refusé - CNE Planning</title>"), t.accessDenied());
        assertTrue(t.accessDenied().contains("membres@cne.example"), t.accessDenied());
        assertTrue(t.loginError().contains("<title>Connexion impossible - CNE Planning</title>"), t.loginError());
        assertTrue(t.loginError().contains("<strong>@cne.example</strong>"), t.loginError());
        // Le scénario importe un fichier d'un autre format (« autre ») : le refus nomme l'application, puis dit les deux formats
        assertEquals("Ce fichier n'est pas une sauvegarde CNE Planning (format « autre » ; attendu : « gestion-association-backup »)",
                t.importError());
        assertEquals("Identifiant de compte invalide (ex. prenom.nom@cne.example)", t.accountError());
        assertEquals("Envoi refusé par Microsoft 365 (boîte contact@cne.example et permission Mail.Send à vérifier)", t.graphError());

        // Pages servies sans Angular
        JsonNode manifest = json.readTree(t.manifest());
        assertEquals("CNE – Club nautique de l'Étang", manifest.get("name").asText());
        assertEquals("CNE", manifest.get("short_name").asText());
        assertEquals("/?source=app", manifest.get("start_url").asText());
        assertEquals(4, manifest.get("icons").size());
        assertTrue(t.offline().contains("<title>CNE – Pas de connexion</title>") && t.offline().contains("L'application CNE a besoin"), t.offline());
        assertTrue(t.index().contains("<title>CNE</title>") && t.index().contains("<meta name=\"application-name\" content=\"CNE\">"), t.index());
        assertTrue(t.index().contains("<script src=\"boot.js\"></script>") && t.index().contains("<app-root></app-root>"), t.index());
        OrganizationTests.assertInstallationScriptRunsFirst(t.index());
        assertEquals(t.index(), t.spaPage(), "une adresse de l'application rend la même page");

        // Réglages lus par l'interface au démarrage, pour un simple membre comme pour un administrateur
        JsonNode org = t.memberSettings().get("organization");
        assertEquals("{\"name\":\"Club nautique de l'Étang\",\"shortName\":\"CNE\",\"appName\":\"CNE Planning\",\"since\":2004,"
                + "\"mailSender\":\"contact@cne.example\",\"tenantDomain\":\"cne.example\",\"welcome\":\"Club nautique de l'Étang. Bienvenue !\",\"logoVersion\":0}", org.toString());
        assertEquals(org, t.settings().get("organization"));
        // … et absents de la sauvegarde
        assertFalse(t.backup().contains("Club nautique") || t.backup().contains("CNE"), "identité absente de la sauvegarde");

        for (String text : t.shown()) {
            assertFalse(text.contains("Mon association") || java.util.regex.Pattern.compile("\\bAsso\\b").matcher(text).find()
                    || text.contains("association.example"), text);
        }
    }
}
