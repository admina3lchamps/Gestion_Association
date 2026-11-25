package asso.gestion.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Environnement de l'application (ORG_ENVIRONMENT) : « prod » par défaut, « dev », jamais une valeur devinée. */
class AppEnvironmentTests {

    @Test
    void environmentIsProdByDefaultAndDevWhateverTheCase() {
        assertEquals("prod", new AppEnvironment("prod").name());
        assertFalse(new AppEnvironment("").dev());
        assertFalse(new AppEnvironment(null).dev());
        assertTrue(new AppEnvironment(" DEV ").dev());
        assertEquals("dev", new AppEnvironment("Dev").name());
    }

    @Test
    void unknownEnvironmentPreventsStartupInsteadOfBehavingLikeProduction() {
        // Une faute de frappe sur l'application de dev ne doit pas lui donner en silence le comportement de la production
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> new AppEnvironment("developpement"));
        assertTrue(e.getMessage().contains("ORG_ENVIRONMENT"), e.getMessage());
        assertTrue(e.getMessage().contains("prod") && e.getMessage().contains("dev"), e.getMessage());
    }
}
