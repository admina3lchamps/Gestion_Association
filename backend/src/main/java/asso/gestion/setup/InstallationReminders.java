package asso.gestion.setup;

import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Rappels Flyway propres à l'installation (second emplacement de {@code spring.flyway.locations}) : du SQL que Flyway
 * exécute après chaque migration, donc à chaque démarrage, pour réconcilier les données avec ce que l'installation
 * attend. {@link #replay()} les exécute de nouveau sans redémarrer, quand les données viennent d'être remplacées
 * (import d'une sauvegarde : {@code backup.BackupService#importAll}).
 */
@Component
public class InstallationReminders {

    private final ObjectProvider<Flyway> flyway;

    public InstallationReminders(ObjectProvider<Flyway> flyway) {
        this.flyway = flyway;
    }

    /**
     * Rejoue les rappels : {@code Flyway.migrate()} — sans migration en attente (elles ont été appliquées au démarrage),
     * Flyway valide son historique puis exécute les rappels de tous les emplacements configurés, rien d'autre. Sans
     * Flyway ({@code spring.flyway.enabled=false}) : ne fait rien.
     *
     * @throws org.flywaydb.core.api.FlywayException rappel en erreur ou historique invalide
     */
    public void replay() {
        flyway.ifAvailable(Flyway::migrate);
    }
}
