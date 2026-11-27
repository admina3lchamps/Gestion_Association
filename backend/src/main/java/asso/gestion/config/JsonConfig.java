package asso.gestion.config;

import org.springframework.boot.jackson.autoconfigure.JsonFactoryBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Écriture du JSON (réponses de l'API, fichier de sauvegarde) comme avec Jackson 2 : la propriété
 * {@code spring.jackson.use-jackson2-defaults} règle la conversion des objets, cette configuration règle la fabrique
 * qui écrit les octets. Sans elle, Jackson 3 écrirait un émoji en UTF-8 direct là où Jackson 2 l'écrivait par ses
 * deux demi-codes ({@code \uD83D\uDC4D}) : même valeur une fois relue, mais des réponses et un fichier de sauvegarde
 * différents à l'octet près.
 */
@Configuration
public class JsonConfig {

    @Bean
    JsonFactoryBuilderCustomizer jackson2JsonFactory() {
        return builder -> builder.configureForJackson2();
    }
}
