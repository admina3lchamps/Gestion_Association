package asso.gestion.mail;

import asso.gestion.config.AppEnvironment;
import asso.gestion.mail.MailEnvironmentGuard.Routed;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Environnement de développement : aucun e-mail ne part vers un membre. */
class MailEnvironmentGuardTests {

    private static final AppEnvironment PROD = new AppEnvironment("prod");
    private static final AppEnvironment DEV = new AppEnvironment("dev");

    @Test
    void productionMailIsLeftUntouched() {
        MailEnvironmentGuard prod = new MailEnvironmentGuard(PROD, "dev@messagerie.example");
        assertEquals(new Routed(List.of("a@x.example", "b@x.example"), "Objet", "<p>Texte</p>"),
                prod.route(List.of("a@x.example", "b@x.example"), "Objet", "<p>Texte</p>"));
    }

    @Test
    void devMailWithoutRedirectAddressIsNotSent() {
        assertNull(new MailEnvironmentGuard(DEV, " ").route(List.of("a@x.example"), "Objet", "<p>T</p>"));
        assertNull(new MailEnvironmentGuard(DEV, null).route(List.of("a@x.example"), "Objet", "<p>T</p>"));
    }

    @Test
    void devMailGoesOnlyToTheRedirectAddressAndRecallsItsRecipients() {
        MailEnvironmentGuard dev = new MailEnvironmentGuard(DEV, " dev@messagerie.example ");
        Routed r = dev.route(List.of("a@x.example", "<b>@x.example"), "Objet", "<p>Texte</p>");
        assertEquals(List.of("dev@messagerie.example"), r.recipients());
        assertEquals("[DEV] Objet", r.subject());
        assertTrue(r.html().contains("a@x.example"), r.html());
        assertTrue(r.html().contains("&lt;b&gt;@x.example"), r.html());
        assertFalse(r.html().contains("<b>@x.example"), "adresse échappée");
        assertTrue(r.html().endsWith("<p>Texte</p>"), "rappel des destinataires en tête, message d'origine ensuite");

        // Liste d'origine vide, message vide : pas d'erreur
        Routed empty = dev.route(List.of(), "Objet", "");
        assertEquals(List.of("dev@messagerie.example"), empty.recipients());
        assertEquals("[DEV] Objet", empty.subject());
    }
}
