package asso.gestion.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

import java.util.ArrayList;
import java.util.List;

/**
 * Réglages propres à chaque installation, sans valeur par défaut : le tenant Microsoft 365 de l'association, le
 * domaine de ses comptes, ses groupes, ses administrateurs et sa boîte d'envoi. Tant que l'un d'eux manque,
 * l'application refuse de démarrer et nomme les variables d'environnement à définir — plutôt que de démarrer avec les
 * valeurs d'une autre association, ou d'échouer plus loin sur une erreur de Microsoft sans rapport apparent.
 * <p>
 * Déclaré dans {@code META-INF/spring.factories} : exécuté une fois les fichiers de configuration lus (application.yml
 * et celui du profil), avant la création des composants. Les tests et le serveur local reçoivent ces valeurs
 * d'{@code application-test.yml} (domaine réservé {@code association.example}).
 */
public class RequiredSettings implements EnvironmentPostProcessor, Ordered {

    /** Propriété lue, variable d'environnement qui la donne, ce qu'elle désigne (avec un exemple). */
    record Setting(String property, String variable, String meaning) {}

    static final List<Setting> SETTINGS = List.of(
            new Setting("asso.security.tenant-id", "ORG_ENTRA_TENANT_ID",
                    "identifiant (GUID) du tenant Microsoft 365 de l'association, ex. 00000000-0000-0000-0000-000000000000"),
            new Setting("asso.security.tenant-domain", "ORG_TENANT_DOMAIN",
                    "domaine des comptes Microsoft 365, ex. association.example"),
            new Setting("asso.security.members-group", "ORG_MEMBERS_GROUP",
                    "adresse du groupe Microsoft 365 des membres, ex. membres@association.example"),
            new Setting("asso.security.bureau-group", "ORG_BUREAU_GROUP",
                    "adresse du groupe Microsoft 365 du bureau, ex. bureau@association.example"),
            new Setting("asso.security.admins", "ORG_ADMINS",
                    "administrateurs (comptes ou groupes, séparés par des virgules), ex. admin@association.example"),
            new Setting("asso.mail.sender", "ORG_MAIL_SENDER",
                    "boîte d'envoi des e-mails de l'application, ex. contact@association.example"));

    /** Démarrage refusé : variables obligatoires absentes ou vides. */
    public static class MissingException extends IllegalStateException {

        private final List<Setting> missing;

        MissingException(List<Setting> missing) {
            super(describe(missing));
            this.missing = List.copyOf(missing);
        }

        /** Noms des variables à définir. */
        public List<String> variables() {
            return missing.stream().map(Setting::variable).toList();
        }

        private static String describe(List<Setting> missing) {
            StringBuilder text = new StringBuilder(missing.size() == 1
                    ? "Démarrage refusé : une variable d'environnement obligatoire est absente ou vide."
                    : "Démarrage refusé : " + missing.size() + " variables d'environnement obligatoires sont absentes ou vides.");
            for (Setting setting : missing) {
                text.append("\n  - ").append(setting.variable()).append(" : ").append(setting.meaning());
            }
            return text.toString();
        }
    }

    /** Message court au démarrage (« APPLICATION FAILED TO START ») à la place de la trace d'exception. */
    public static class Analyzer extends AbstractFailureAnalyzer<MissingException> {

        @Override
        protected FailureAnalysis analyze(Throwable rootFailure, MissingException cause) {
            return new FailureAnalysis(cause.getMessage(),
                    "Définir " + String.join(", ", cause.variables()) + " dans l'environnement de l'application, puis la relancer.", cause);
        }
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        List<Setting> missing = new ArrayList<>();
        for (Setting setting : SETTINGS) {
            String value = environment.getProperty(setting.property());
            if (value == null || value.isBlank()) {
                missing.add(setting);
            }
        }
        if (!missing.isEmpty()) {
            throw new MissingException(missing);
        }
    }

    /** Après la lecture des fichiers de configuration (application.yml, profil actif). */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
