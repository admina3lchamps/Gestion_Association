package asso.gestion.config;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Migrations de la base au démarrage : ce que le retour à la version précédente, une version d'essai retirée et les
 * rappels propres à l'installation attendent de la configuration de Flyway.
 */
@SpringBootTest
@ActiveProfiles("test")
class FlywayRollbackTests {

    @Autowired private Flyway flyway;
    @Autowired private JdbcTemplate jdbc;

    private static final String APPLIED = "INSERT INTO \"flyway_schema_history\" (\"installed_rank\", \"version\", \"description\", "
            + "\"type\", \"script\", \"checksum\", \"installed_by\", \"execution_time\", \"success\") VALUES (?, ?, ?, 'SQL', ?, 42, 'test', 1, TRUE)";

    /**
     * Retour à la version précédente de l'application : la base porte alors une migration que ce code ne connaît pas
     * (appliquée par la version plus récente). Le démarrage doit rester possible — c'est ce qui permet de redéployer
     * l'image précédente sans toucher à la base (scripts/azure/rollback.sh).
     */
    @Test
    void futureMigrationInTheDatabaseDoesNotPreventStartup() {
        int rank = jdbc.queryForObject("SELECT MAX(\"installed_rank\") FROM \"flyway_schema_history\"", Integer.class) + 1;
        jdbc.update(APPLIED, rank, "9999", "version suivante", "V9999__version_suivante.sql");
        try {
            assertDoesNotThrow(() -> flyway.migrate());
        } finally {
            jdbc.update("DELETE FROM \"flyway_schema_history\" WHERE \"version\" = '9999'");
        }
    }

    /**
     * Version d'essai déployée puis retirée (branche supprimée) : la base garde les migrations et les tables de l'essai,
     * que ce code ne connaît pas — ici deux migrations, de numéros que le dépôt n'emploie pas, appliquées après V68,
     * avant les migrations suivantes du dépôt. Le démarrage reste possible, ces migrations suivantes s'appliquent, et
     * le rejeu des rappels après un import ({@code InstallationReminders}) n'est pas bloqué. Rien de l'essai n'est
     * retiré. Tout autre écart reste refusé : empreinte d'une migration connue, migration du dépôt que la base n'a pas
     * reçue à son rang.
     */
    @Test
    void migrationsLeftByAWithdrawnTrialVersionDoNotPreventStartup() {
        DriverManagerDataSource source = new DriverManagerDataSource(
                "jdbc:h2:mem:essai_retire_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate base = new JdbcTemplate(source);
        try {
            // La base telle que l'essai l'a laissée : migrations du dépôt jusqu'à V68, puis les deux de l'essai et sa table
            Flyway.configure().dataSource(source).locations("classpath:db/migration").target("68").load().migrate();
            base.execute("CREATE TABLE essai_retire (id BIGINT PRIMARY KEY, member_id BIGINT NOT NULL REFERENCES members (id))");
            base.update("INSERT INTO essai_retire (id, member_id) VALUES (1, 1)");
            int last = base.queryForObject("SELECT MAX(\"installed_rank\") FROM \"flyway_schema_history\"", Integer.class);
            base.update(APPLIED, last + 1, "69", "essai retire un", "V69__essai_retire_un.sql");
            base.update(APPLIED, last + 2, "70", "essai retire deux", "V70__essai_retire_deux.sql");
            // Les migrations du dépôt, validées comme l'application les valide (ses motifs d'écarts ignorés)
            Flyway application = Flyway.configure().dataSource(source).locations("classpath:db/migration")
                    .ignoreMigrationPatterns(flyway.getConfiguration().getIgnoreMigrationPatterns()).load();

            application.migrate();

            assertEquals(0, application.info().pending().length, "les migrations suivantes du dépôt sont appliquées");
            assertEquals(List.of("69", "70", "71"), base.queryForList("SELECT \"version\" FROM \"flyway_schema_history\" "
                    + "WHERE \"installed_rank\" BETWEEN ? AND ? ORDER BY \"installed_rank\"", String.class, last + 1, last + 3));
            assertEquals(1, base.queryForObject("SELECT COUNT(*) FROM essai_retire", Integer.class), "rien de l'essai n'est retiré");
            assertEquals(0, application.migrate().migrationsExecuted, "rejeu après un import : rien à appliquer, aucun refus");

            base.update("UPDATE \"flyway_schema_history\" SET \"checksum\" = \"checksum\" + 1 WHERE \"version\" = '68'");
            assertThrows(FlywayValidateException.class, application::migrate, "empreinte d'une migration connue : toujours vérifiée");
            base.update("DELETE FROM \"flyway_schema_history\" WHERE \"version\" = '68'");
            assertThrows(FlywayValidateException.class, application::migrate, "migration du dépôt non reçue à son rang : toujours refusée");
        } finally {
            base.execute("DROP ALL OBJECTS");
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
        String vendor = jdbc.execute((ConnectionCallback<String>) c -> c.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT));
        assertEquals(List.of("classpath:db/installation/" + vendor, "classpath:db/migration"),
                Arrays.stream(flyway.getConfiguration().getLocations()).map(String::valueOf).sorted().toList());
    }
}
