package asso.gestion.config;

import org.springframework.boot.web.server.MimeMappings;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.server.ConfigurableServletWebServerFactory;
import org.springframework.context.annotation.Configuration;

/**
 * Manifeste de l'application installable (Android, ordinateur) servi avec son type MIME standard
 * ({@code application/manifest+json}, inconnu de la liste par défaut du serveur).
 */
@Configuration
public class PwaMimeConfig implements WebServerFactoryCustomizer<ConfigurableServletWebServerFactory> {

    @Override
    public void customize(ConfigurableServletWebServerFactory factory) {
        MimeMappings mappings = new MimeMappings(MimeMappings.DEFAULT);
        mappings.add("webmanifest", "application/manifest+json");
        factory.setMimeMappings(mappings);
    }
}
