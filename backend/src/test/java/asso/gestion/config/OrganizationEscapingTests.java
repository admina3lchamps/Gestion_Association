package asso.gestion.config;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDate;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Le nom et le sigle de l'association sont du texte de configuration : placés dans du HTML (e-mails, pages), ils sont
 * toujours échappés ; ailleurs (objet d'un e-mail, JSON, nom de fichier) ils restent du texte.
 */
@SpringBootTest(properties = {
        "asso.org.name=Les <b>Amis</b> & \"Cie\"",
        "asso.org.short-name=L<A&C",
        "asso.org.since=",
        "asso.mail.sender=contact@amis.example",
        "asso.mail.app-url=https://amis.example",
        "asso.security.tenant-domain=amis.example",
        "asso.security.admins=admin@club.example"})
class OrganizationEscapingTests extends OrganizationScenario {

    private static final String NAME = "Les &lt;b&gt;Amis&lt;/b&gt; &amp; &quot;Cie&quot;";
    private static final String SHORT = "L&lt;A&amp;C";

    @Test
    void aNameWithHtmlCharactersIsEscapedInMailsAndPages() throws Exception {
        Texts t = produce();

        // Objets : texte brut
        assertEquals("[L<A&C Sondage] Sortie de printemps", t.poll().subject());
        assertTrue(t.report().subject().startsWith("L<A&C – Rapport hebdomadaire"), t.report().subject());
        assertTrue(t.alert().subject().startsWith("[L<A&C] Alerte de sûreté"), t.alert().subject());

        // Corps des e-mails : HTML échappé
        assertTrue(t.poll().html().contains("pour l'association " + NAME + "."), t.poll().html());
        assertTrue(t.poll().html().contains("dans " + SHORT + " App</a>") && t.poll().html().contains("alt=\"Logo " + SHORT + "\""), t.poll().html());
        assertTrue(t.bureau().html().contains("le bureau de l'association " + NAME + ","), t.bureau().html());
        assertTrue(t.bureau().html().contains("Ouvrir l'application " + SHORT + "</a>"), t.bureau().html());
        assertTrue(t.report().html().contains(">" + SHORT + " – Rapport hebdomadaire"), t.report().html());
        assertTrue(t.digest().html().contains(">" + SHORT + " – Récapitulatif du") && t.digest().html().contains("Ouvrir " + SHORT + " App</a>"), t.digest().html());
        assertTrue(t.alert().html().contains("de l'application " + SHORT + " :"), t.alert().html());

        // Pages
        assertTrue(t.accessDenied().contains("<title>Accès refusé - " + SHORT + "</title>"), t.accessDenied());
        assertTrue(t.loginError().contains("<title>Connexion impossible - " + SHORT + "</title>"), t.loginError());
        assertTrue(t.offline().contains("<title>" + SHORT + " – Pas de connexion</title>") && t.offline().contains("alt=\"" + SHORT + "\""), t.offline());
        assertTrue(t.index().contains("<title>" + SHORT + "</title>"), t.index());
        for (String html : new String[]{t.poll().html(), t.pollTest().html(), t.bureau().html(), t.report().html(), t.digest().html(),
                t.alert().html(), t.accessDenied(), t.loginError(), t.offline(), t.index()}) {
            assertFalse(html.contains("<b>Amis") || html.contains("L<A") || html.contains("\"Cie\""), html);
        }

        // JSON et nom de fichier : le texte tel quel, sans caractère interdit dans un nom de fichier
        JsonNode manifest = json.readTree(t.manifest());
        assertEquals("L<A&C – Les <b>Amis</b> & \"Cie\"", manifest.get("name").asText());
        assertEquals("L<A&C", manifest.get("short_name").asText());
        JsonNode org = t.memberSettings().get("organization");
        assertEquals("Les <b>Amis</b> & \"Cie\"", org.get("name").asText());
        assertEquals("L<A&C", org.get("appName").asText());
        assertTrue(org.get("since").isNull(), "année de création vide : non affichée");
        assertEquals("Photos L-A&C " + LocalDate.now(ZoneId.of("Europe/Paris")) + ".zip", t.zipName());
    }
}
