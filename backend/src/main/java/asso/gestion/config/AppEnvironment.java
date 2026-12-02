package asso.gestion.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * Environnement dans lequel tourne l'application ({@code asso.environment}, variable {@code ORG_ENVIRONMENT}) :
 * {@code prod} (par défaut) ou {@code dev} (application de développement sur Azure, voir
 * {@code docs/deploiement-azure.md}, « Environnement de développement »). En dev, aucun e-mail ne part vers les
 * membres ({@code MailEnvironmentGuard}) et l'interface affiche un bandeau ({@code GET /api/version}).
 * <p>
 * Une valeur inconnue empêche le démarrage : une faute de frappe sur l'application de dev ne doit pas lui donner en
 * silence le comportement de la production.
 */
@Component
public class AppEnvironment {

    private final boolean dev;

    public AppEnvironment(@Value("${asso.environment:prod}") String value) {
        String name = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        if (!name.isEmpty() && !name.equals("prod") && !name.equals("dev")) {
            throw new IllegalStateException("ORG_ENVIRONMENT : valeur « " + value + " » inconnue (valeurs acceptées : prod, dev)");
        }
        this.dev = name.equals("dev");
    }

    /** Application de développement : ses données ne sont pas celles de la production. */
    public boolean dev() {
        return dev;
    }

    /** « prod » ou « dev ». */
    public String name() {
        return dev ? "dev" : "prod";
    }
}
