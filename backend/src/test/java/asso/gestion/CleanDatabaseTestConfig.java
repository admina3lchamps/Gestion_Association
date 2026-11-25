package asso.gestion;

import org.springframework.boot.test.context.TestConfiguration;

/**
 * Importée par la plupart des classes de test (modèle du projet). <b>Elle ne déclare rien et ne vide pas la base</b> :
 * les tests jouent la migration ordinaire de Flyway, comme l'application. La base vierge de chaque contexte vient
 * d'ailleurs : une base H2 en mémoire par contexte ({@code application-test.yml}), un schéma par contexte sur
 * PostgreSQL ({@link TestDatabaseIsolation}).
 */
@TestConfiguration
public class CleanDatabaseTestConfig {
}
