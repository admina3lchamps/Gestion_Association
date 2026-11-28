package asso.gestion.config;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * Adresse du code source de l'application, proposée à tous les utilisateurs dans la fenêtre « À propos »
 * ({@code GET /api/version}, champ {@code sourceUrl}).
 * <p>
 * L'application est un logiciel libre sous licence GNU AGPL version 3 (fichier {@code LICENSE}). Son article 13 impose
 * à qui met en service une version <em>modifiée</em> d'en proposer le code source à ses utilisateurs : une
 * association qui adapte le code indique ici l'adresse de SON dépôt ({@code asso.org.source-url}, variable
 * {@code ORG_SOURCE_URL}). Vide ou absente : le dépôt d'origine ({@link #DEFAULT_URL}), ce qui convient à une version
 * non modifiée.
 * <p>
 * Seule une adresse {@code https://} complète est acceptée (lien montré à tous les membres : ni {@code javascript:},
 * ni adresse relative, ni identifiants dans l'adresse). Une valeur invalide empêche le démarrage, comme pour
 * {@link AppEnvironment} et le lien SharePoint : retomber en silence sur le dépôt d'origine ferait croire à
 * l'association qu'elle propose son code modifié alors que le lien en montre un autre. Au déploiement, la version en
 * service reste alors en place et l'erreur est visible tout de suite.
 * <p>
 * Le lien est affiché par défaut. Une association peut le masquer ({@code asso.org.source-link}, variable
 * {@code ORG_SOURCE_LINK=false}) : {@code GET /api/version} ne rend alors pas le champ {@code sourceUrl}. Ce n'est
 * permis qu'à qui met en service l'application sans la modifier, ou propose le code de sa version à ses utilisateurs
 * par un autre moyen (article 13 de la licence). Seules {@code true} et {@code false} sont acceptées, sans égard à la
 * casse ni aux espaces ; vide ou absente : {@code true}. Toute autre valeur empêche le démarrage, pour la même
 * raison : ni lien masqué en silence, ni lien affiché malgré le réglage.
 */
@Component
public class SourceCode {

    /** Dépôt d'origine de l'application. */
    public static final String DEFAULT_URL = "https://github.com/admina3lchamps/Gestion_Association";

    private static final int MAX_LENGTH = 1000;

    private final String url;
    private final boolean linkShown;

    /** Adresse seule : le lien est affiché. */
    public SourceCode(String value) {
        this(value, "");
    }

    @Autowired
    public SourceCode(@Value("${asso.org.source-url:}") String value, @Value("${asso.org.source-link:}") String link) {
        String configured = value == null ? "" : value.strip();
        this.url = configured.isEmpty() ? DEFAULT_URL : validated(configured);
        this.linkShown = shown(link == null ? "" : link.strip());
    }

    /** Adresse {@code https://} du code source (jamais vide). */
    public String url() {
        return url;
    }

    /** Faux si l'association a masqué le lien « Code source » de la fenêtre « À propos ». */
    public boolean linkShown() {
        return linkShown;
    }

    private static boolean shown(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "", "true" -> true;
            case "false" -> false;
            default -> throw new IllegalStateException("ORG_SOURCE_LINK : « "
                    + (value.length() > 200 ? value.substring(0, 200) + "…" : value)
                    + " » n'est ni true ni false (true ou vide : lien « Code source » affiché dans « À propos » ; false : lien masqué)");
        };
    }

    private static String validated(String value) {
        try {
            URI uri = new URI(value);
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && !uri.getHost().isBlank()
                    && uri.getRawUserInfo() == null && value.length() <= MAX_LENGTH) {
                return value;
            }
        } catch (URISyntaxException e) {
            // Refusée ci-dessous, comme une adresse d'un autre type
        }
        throw new IllegalStateException("ORG_SOURCE_URL : « " + (value.length() > 200 ? value.substring(0, 200) + "…" : value)
                + " » n'est pas une adresse https:// complète (exemple : " + DEFAULT_URL + ")");
    }
}
