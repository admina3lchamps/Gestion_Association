package asso.gestion.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * Sert l'application Angular (fichiers de {@code classpath:/static/}, copiés depuis frontend/ au build).
 * Une adresse de l'application sans fichier correspondant (ex. {@code /planning}, rechargée par le navigateur) renvoie
 * {@code index.html} : c'est ensuite le routeur Angular qui affiche la bonne page. Les chemins de l'API, d'actuator et
 * ceux qui ressemblent à un fichier (avec un point) ne sont pas concernés (404 normal).
 * <p>
 * {@code index.html}, le manifeste, la page hors connexion et les images du logo sont servis à l'identité de
 * l'association ({@link OrganizationPages}), relue à chaque demande.
 * <p>
 * <b>Ce que l'appareil garde.</b> Les fichiers du programme dont le nom porte l'empreinte de leur contenu
 * ({@link #FINGERPRINTED}) sont gardés un an : un contenu différent porte un autre nom, que cite la page d'entrée de
 * la version suivante. Aucun autre fichier n'est gardé — la page d'entrée et les fichiers sans empreinte partent avec
 * le « ne rien garder » de Spring Security : une nouvelle version, ou une nouvelle identité de l'association, est
 * prise à l'ouverture suivante. (Les réponses de l'API ont leur propre règle : ce même « ne rien garder », sauf les
 * images dont l'adresse porte une version.) La compression ({@code server.compression}, {@code application.yml}) est
 * l'affaire de Tomcat. Vérifié sur le serveur réel par {@code StaticFilesDeliveryTests}.
 */
@Configuration
public class SpaWebConfig implements WebMvcConfigurer {

    /**
     * Fichiers du programme nommés d'après leur contenu par la construction Angular, à la racine seulement :
     * « main-HQCT44N4.js », « polyfills-….js », « chunk-Bm8Mfm4X.js » (écrans chargés à la demande), « styles-….css ».
     * Le motif est strict — préfixe connu, empreinte de huit caractères, extension — pour qu'un fichier sans empreinte
     * ajouté un jour (« styles-impression.css ») ne soit pas gardé un an par les appareils.
     */
    static final String[] FINGERPRINTED = {
            "/{file:(?:main|polyfills|chunk)-[A-Za-z0-9_-]{8}\\.js}",
            "/{file:styles-[A-Za-z0-9_-]{8}\\.css}"
    };

    private final Organization organization;
    private final OrganizationLogo logo;

    public SpaWebConfig(Organization organization, OrganizationLogo logo) {
        this.organization = organization;
        this.logo = logo;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // Fichiers à empreinte : gardés un an par l'appareil (« private » : jamais par un intermédiaire — ils ne sont
        // servis qu'à un membre connecté). L'en-tête n'est posé que sur un fichier trouvé : un nom que cette version
        // ne connaît pas répond 404 sans durée de garde (sinon l'appareil garderait un an « ce fichier n'existe pas »,
        // et un retour à la version précédente ne le lui rendrait pas). Comme ci-dessous, rien n'est gardé en mémoire
        // par le serveur (resourceChain(false)).
        registry.addResourceHandler(FINGERPRINTED)
                .addResourceLocations("classpath:/static/")
                .setCacheControl(CacheControl.maxAge(365, TimeUnit.DAYS).cachePrivate().immutable())
                .resourceChain(false);
        registry.addResourceHandler("/**")
                .addResourceLocations("classpath:/static/")
                // Rien n'est gardé en mémoire d'une demande à l'autre. Ni le contenu transformé : l'identité de
                // l'association peut changer sans redémarrage (OrganizationPages est appelé à chaque demande). Ni
                // l'emplacement des fichiers (CachingResourceResolver) : cette mémoire, sans borne, retient une entrée par
                // adresse demandée — adresses sans fichier rendues par index.html, même fichier écrit autrement
                // (« %69cons/… ») — y compris sans session sous /icons/ : n'importe qui pourrait la remplir.
                .resourceChain(false)
                .addResolver(new PathResourceResolver() {
                    @Override
                    protected Resource getResource(String resourcePath, Resource location) throws IOException {
                        Resource requested = location.createRelative(resourcePath);
                        if (requested.exists() && requested.isReadable()) {
                            return requested;
                        }
                        if (!resourcePath.startsWith("api/")
                                && !resourcePath.startsWith("actuator/")
                                && !resourcePath.startsWith("h2-console")
                                && !resourcePath.contains(".")) {
                            Resource index = new ClassPathResource("/static/index.html");
                            if (index.exists()) {
                                return index;
                            }
                        }
                        return null;
                    }
                })
                // Titre, manifeste, page hors connexion et images du logo à l'identité de l'association
                .addTransformer(new OrganizationPages(organization, logo));
    }
}
