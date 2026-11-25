package asso.gestion.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

import java.io.IOException;

/**
 * Sert l'application Angular (fichiers de {@code classpath:/static/}, copiés depuis frontend/ au build).
 * Une adresse de l'application sans fichier correspondant (ex. {@code /planning}, rechargée par le navigateur) renvoie
 * {@code index.html} : c'est ensuite le routeur Angular qui affiche la bonne page. Les chemins de l'API, d'actuator et
 * ceux qui ressemblent à un fichier (avec un point) ne sont pas concernés (404 normal).
 * <p>
 * {@code index.html}, le manifeste, la page hors connexion et les images du logo sont servis à l'identité de
 * l'association ({@link OrganizationPages}), relue à chaque demande.
 */
@Configuration
public class SpaWebConfig implements WebMvcConfigurer {

    private final Organization organization;
    private final OrganizationLogo logo;

    public SpaWebConfig(Organization organization, OrganizationLogo logo) {
        this.organization = organization;
        this.logo = logo;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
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
