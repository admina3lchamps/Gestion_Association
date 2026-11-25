package asso.gestion.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/** Migrations de la base au démarrage : ce que le retour à la version précédente attend de la configuration de Flyway. */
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
}
