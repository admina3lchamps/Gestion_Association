package asso.gestion.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Migrations de la base au démarrage : ce que le retour à la version précédente et les rappels propres à l'installation
 * attendent de la configuration de Flyway.
 */
@SpringBootTest
@ActiveProfiles("test")
class FlywayRollbackTests {

    @Autowired private Flyway flyway;
    @Autowired private JdbcTemplate jdbc;

    /**
     * Retour à la version précédente de l'application : la base porte alors une migration que ce code ne connaît pas
     * (appliquée par la version plus récente). Le démarrage doit rester possible — c'est ce qui permet de redéployer
     * l'image précédente sans toucher à la base (scripts/azure/rollback.sh).
     */
    @Test
    void futureMigrationInTheDatabaseDoesNotPreventStartup() {
        int rank = jdbc.queryForObject("SELECT MAX(\"installed_rank\") FROM \"flyway_schema_history\"", Integer.class) + 1;
        jdbc.update("INSERT INTO \"flyway_schema_history\" (\"installed_rank\", \"version\", \"description\", \"type\", \"script\", "
                + "\"checksum\", \"installed_by\", \"execution_time\", \"success\") "
                + "VALUES (?, '9999', 'version suivante', 'SQL', 'V9999__version_suivante.sql', 42, 'test', 1, TRUE)", rank);
        try {
            assertDoesNotThrow(() -> flyway.migrate());
        } finally {
            jdbc.update("DELETE FROM \"flyway_schema_history\" WHERE \"version\" = '9999'");
        }
    }

    /**
     * Emplacements lus par Flyway (application.yml, {@code spring.flyway.locations}) : les migrations du dépôt, PUIS les
     * rappels propres à l'installation et à sa base ({@code db/installation/<base>}, joints à l'image par
     * scripts/installation.sh). Sans le second emplacement, une installation qui a ses rappels démarrerait sans les jouer,
     * sans aucune erreur ; le test des rappels rejoués après un import remplace cette propriété : il ne la protège pas.
     */
    @Test
    void flywayReadsTheMigrationsThenTheRemindersOfTheInstallation() throws IOException {
        // La ligne écrite dans application.yml…
        List<Object> written = new YamlPropertySourceLoader().load("application.yml", new ClassPathResource("application.yml"))
                .stream().map((PropertySource<?> source) -> source.getProperty("spring.flyway.locations")).filter(Objects::nonNull).toList();
        assertEquals(List.of("classpath:db/migration,classpath:db/installation/{vendor}"), written.stream().map(String::valueOf).toList());
        // … et ce que Flyway en a reçu au démarrage ({vendor} : la base de cet essai ; Flyway range ses emplacements par nom)
        assertEquals(List.of("classpath:db/installation/h2", "classpath:db/migration"),
                Arrays.stream(flyway.getConfiguration().getLocations()).map(String::valueOf).sorted().toList());
    }
}
