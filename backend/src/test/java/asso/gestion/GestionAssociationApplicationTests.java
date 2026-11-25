package asso.gestion;

import asso.gestion.dto.DashboardResponseDto;
import asso.gestion.service.EventColors;
import asso.gestion.service.PlanningService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.*;

/** Démarrage de l'application et données initiales chargées par les migrations Flyway. */
@SpringBootTest
@ActiveProfiles("test")
@Import(CleanDatabaseTestConfig.class)
class GestionAssociationApplicationTests {

    @Autowired
    private PlanningService planningService;

    @Test
    void initialDataIsLoadedByDatabaseMigrations() {
        DashboardResponseDto dashboard = planningService.getFullDashboard(null);
        assertEquals("2026–2027", dashboard.season().label());
        assertEquals(13, dashboard.events().size(), "13 événements chargés par les migrations Flyway");
        assertEquals(143, dashboard.tasks().size(), "143 tâches chargées par les migrations Flyway");
        assertEquals(24, dashboard.memberMatrix().rows().size(), "24 membres et bénévoles");
        assertEquals(18, dashboard.adminAccounts().size(), "11 comptes administratifs + 7 contacts fusionnés (V7)");
        var assureur = dashboard.adminAccounts().stream().filter(a -> a.name().equals("Assureur")).findFirst().orElseThrow();
        assertEquals("06 39 98 07 54", assureur.phone(), "contact repris dans Administratif");
        assertEquals("IDENTIFIANT-EXEMPLE", assureur.identifier());
        assertEquals("2026-08-01", dashboard.season().startDate().toString(), "saison d'août 2026 à juillet 2027");
        dashboard.events().forEach(e -> assertEquals(EventColors.dayJColor(e.getTaskColor()),
                e.getDayJColor(), "couleur Jour J recalculée par la migration V9 : " + e.getName()));
    }
}
