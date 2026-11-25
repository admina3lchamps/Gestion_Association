package asso.gestion;

import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ContextConfigurationAttributes;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.ContextCustomizerFactory;
import org.springframework.test.context.MergedContextConfiguration;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

/**
 * Une base vierge par contexte Spring de test, aussi sur PostgreSQL.
 * <p>
 * Sur H2 (cas habituel), chaque contexte a déjà sa propre base en mémoire ({@code jdbc:h2:mem:asso_${random.uuid}}) :
 * cette classe ne fait alors rien. Quand {@code ORG_TEST_DB_URL} désigne un PostgreSQL, tous les contextes
 * partageraient la même base — ceux que Spring garde en cache d'une classe à l'autre compris — et les tests se
 * marcheraient dessus. Chaque contexte reçoit donc son propre <b>schéma</b> ({@code test_…}, créé vide ici, désigné
 * par le paramètre {@code currentSchema} de l'adresse JDBC) : Flyway y applique toutes les migrations, comme sur une
 * base neuve, et le schéma est supprimé à la fermeture du contexte. Le schéma {@code public} de la base désignée
 * n'est ni lu ni modifié.
 * <p>
 * Enregistrée dans {@code src/test/resources/META-INF/spring.factories} : elle ne s'applique qu'aux contextes chargés
 * par les tests JUnit, jamais au lanceur local {@code DevUiApplication}, qui travaille dans la base qu'on lui donne.
 */
public class TestDatabaseIsolation implements ContextCustomizerFactory {

    private static final String URL = "spring.datasource.url";

    @Override
    public ContextCustomizer createContextCustomizer(Class<?> testClass, List<ContextConfigurationAttributes> configAttributes) {
        return new SchemaPerContext();
    }

    /** Sans état : tous égaux, pour ne rien changer aux contextes que Spring réutilise d'une classe à l'autre. */
    private static final class SchemaPerContext implements ContextCustomizer {

        @Override
        public void customizeContext(ConfigurableApplicationContext context, MergedContextConfiguration mergedConfig) {
            Environment environment = context.getEnvironment();
            String url = environment.getProperty(URL, "");
            if (!url.startsWith("jdbc:postgresql:")) {
                return;
            }
            String user = environment.getProperty("spring.datasource.username");
            String password = environment.getProperty("spring.datasource.password");
            String schema = "test_" + UUID.randomUUID().toString().replace("-", "");
            execute(url, user, password, "CREATE SCHEMA " + schema);
            TestPropertyValues.of(URL + "=" + url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema).applyTo(context);
            context.addApplicationListener(new ApplicationListener<ContextClosedEvent>() {
                @Override
                public void onApplicationEvent(ContextClosedEvent event) {
                    if (event.getApplicationContext() != context) {
                        return;
                    }
                    try {
                        // Délai borné : une tâche de fond encore en cours ne doit pas bloquer la fin des tests
                        execute(url, user, password, "SET lock_timeout = '5s'", "DROP SCHEMA IF EXISTS " + schema + " CASCADE");
                    } catch (RuntimeException e) {
                        // Schéma laissé en place : sans effet sur les autres contextes
                    }
                }
            });
        }

        private static void execute(String url, String user, String password, String... statements) {
            try (Connection connection = DriverManager.getConnection(url, user, password);
                 Statement statement = connection.createStatement()) {
                for (String sql : statements) {
                    statement.execute(sql);
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Schéma de test PostgreSQL : " + e.getMessage(), e);
            }
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof SchemaPerContext;
        }

        @Override
        public int hashCode() {
            return SchemaPerContext.class.hashCode();
        }
    }
}
