package asso.gestion.config;

import tools.jackson.core.io.JsonStringEncoder;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.resource.ResourceTransformer;
import org.springframework.web.servlet.resource.ResourceTransformerChain;
import org.springframework.web.servlet.resource.TransformedResource;
import org.springframework.web.util.HtmlUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pages servies sans Angular — {@code index.html} (titre de l'onglet, nom de l'application installée, icônes),
 * {@code manifest.webmanifest}, {@code offline.html} et {@code sw.js} — et images du logo, avec le sigle, le nom et le
 * logo de l'association ({@link Organization} : réglage des administrateurs, sinon configuration).
 * <p>
 * Ces fichiers de {@code classpath:/static/} portent les valeurs par défaut (« Asso », « Mon association »). Ils continuent d'être servis par le
 * gestionnaire de fichiers statiques ({@link SpaWebConfig}) : mêmes adresses, mêmes règles d'accès, mêmes en-têtes ;
 * seul leur contenu est remplacé au passage, à chaque demande (l'identité peut changer sans redémarrage), et il part
 * sans en-tête « Last-Modified » :
 * <ul>
 *   <li>nom ou sigle différents : uniquement les textes listés ici (jamais un nom de fichier ni un script) ;</li>
 *   <li>logo choisi par les administrateurs : {@code logo.png}, {@code favicon.png} et les icônes sont remplacés par
 *       les images tirées de ce logo ({@link OrganizationLogo}), et leurs adresses dans {@code index.html} et le
 *       manifeste reçoivent le numéro du logo ({@code ?v=…}) pour que les navigateurs les relisent ;</li>
 *   <li>sigle ou logo réglés par les administrateurs : le cache du service worker change de nom, ce qui lui fait
 *       relire la page hors connexion et son icône (elles ne sont lues qu'à son installation).</li>
 * </ul>
 * L'icône du navigateur reçoit aussi un fond contrasté quand elle vient des fichiers de l'installation.
 */
public class OrganizationPages implements ResourceTransformer {

    private static final Logger log = LoggerFactory.getLogger(OrganizationPages.class);

    /** Sigle écrit dans les fichiers statiques. */
    private static final String DEFAULT_SIGLE = Organization.DEFAULT_SHORT_NAME;

    private final Organization organization;
    /** Images du logo choisi ; null : aucun logo ne peut être choisi (identité de configuration seule). */
    private final OrganizationLogo logo;
    private volatile byte[] originalFavicon;

    public OrganizationPages(Organization organization) {
        this(organization, null);
    }

    public OrganizationPages(Organization organization, OrganizationLogo logo) {
        this.organization = organization;
        this.logo = logo;
    }

    @Override
    public Resource transform(HttpServletRequest request, Resource resource, ResourceTransformerChain chain) throws IOException {
        Resource result = chain.transform(request, resource);
        String fileName = result.getFilename();
        Organization.View view = organization.view();
        Organization.Custom custom = organization.custom();
        boolean named = !(view.name().equals(Organization.DEFAULT_NAME) && view.shortName().equals(Organization.DEFAULT_SHORT_NAME));
        long version = logo == null ? 0 : view.logoVersion();
        if (version == 0 && "favicon.png".equals(fileName)) {
            if (originalFavicon == null) {
                originalFavicon = OrganizationLogo.favicon(result.getContentAsByteArray());
            }
            return served(result, originalFavicon);
        }
        if (fileName == null || !named && version == 0) {
            return result;
        }
        byte[] image = version == 0 ? null : logo.file(fileName, version);
        if (image != null) {
            return served(result, image);
        }
        Map<String, String> texts = texts(fileName, view, named, version, !custom.shortName().isEmpty() || version != 0);
        if (texts.isEmpty()) {
            return result;
        }
        String content = result.getContentAsString(StandardCharsets.UTF_8);
        for (Map.Entry<String, String> text : texts.entrySet()) {
            if (!content.contains(text.getKey())) {
                log.warn("{} : texte « {} » introuvable, l'identité de l'association n'y est pas appliquée", fileName, text.getKey());
            }
            content = content.replace(text.getKey(), text.getValue());
        }
        return served(result, content.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Contenu remplacé, servi sans date de modification : il dépend des réglages et non du fichier. Avec une date, le
     * navigateur qui garde une page de l'association s'entendrait répondre « inchangé » (304) au retour à l'identité
     * par défaut, le fichier étant plus ancien que sa copie.
     */
    private static Resource served(Resource original, byte[] content) {
        return new TransformedResource(original, content) {
            @Override
            public long lastModified() {
                return -1;
            }
        };
    }

    /**
     * Textes du fichier (valeurs par défaut, telles qu'écrites dans frontend/) et ce qui les remplace.
     *
     * @param named   nom ou sigle différents de ceux par défaut
     * @param version numéro du logo choisi (0 : logo par défaut)
     * @param renew   sigle ou logo réglés par les administrateurs : la page hors connexion gardée par le navigateur est à relire
     */
    private static Map<String, String> texts(String fileName, Organization.View view, boolean named, long version, boolean renew) {
        Map<String, String> texts = new LinkedHashMap<>();
        String sigle = HtmlUtils.htmlEscape(view.shortName(), "UTF-8");
        switch (fileName) {
            case "index.html" -> {
                if (named) {
                    texts.put("<title>" + DEFAULT_SIGLE + "</title>", "<title>" + sigle + "</title>");
                    texts.put("<meta name=\"apple-mobile-web-app-title\" content=\"" + DEFAULT_SIGLE + "\">",
                            "<meta name=\"apple-mobile-web-app-title\" content=\"" + sigle + "\">");
                    texts.put("<meta name=\"application-name\" content=\"" + DEFAULT_SIGLE + "\">",
                            "<meta name=\"application-name\" content=\"" + sigle + "\">");
                }
                if (version != 0) {
                    for (String icon : new String[]{"favicon.png", "icons/apple-touch-icon.png"}) {
                        texts.put("href=\"" + icon + "\"", "href=\"" + icon + "?v=" + version + "\"");
                    }
                }
            }
            case "offline.html" -> {
                // L'adresse de l'icône ne change pas : c'est celle que le service worker garde pour cette page
                if (named) {
                    texts.put("<title>" + DEFAULT_SIGLE + " – Pas de connexion</title>", "<title>" + sigle + " – Pas de connexion</title>");
                    texts.put("alt=\"" + DEFAULT_SIGLE + "\"", "alt=\"" + sigle + "\"");
                    texts.put("L'application " + DEFAULT_SIGLE + " a besoin", "L'application " + sigle + " a besoin");
                }
            }
            case "manifest.webmanifest" -> {
                if (named) {
                    String name = json(view.name());
                    String shortName = json(view.shortName());
                    texts.put("\"name\": \"" + DEFAULT_SIGLE + " – " + Organization.DEFAULT_NAME + "\"", "\"name\": \"" + shortName + " – " + name + "\"");
                    texts.put("\"short_name\": \"" + DEFAULT_SIGLE + "\"", "\"short_name\": \"" + shortName + "\"");
                    texts.put("documents de l'association\"", "documents de l'association " + name + "\"");
                }
                if (version != 0) {
                    for (String icon : new String[]{"icon-192", "icon-512", "icon-maskable-192", "icon-maskable-512"}) {
                        texts.put("\"/icons/" + icon + ".png\"", "\"/icons/" + icon + ".png?v=" + version + "\"");
                    }
                }
            }
            case "sw.js" -> {
                if (renew) {
                    texts.put("const CACHE = 'org-offline-v2';", "const CACHE = 'org-offline-v2-" + revision(view) + "';");
                }
            }
            default -> {
                // Autre fichier : servi tel quel
            }
        }
        return texts;
    }

    /** Empreinte courte de ce que montre la page hors connexion (sigle, logo) : elle change quand ils changent. */
    private static String revision(Organization.View view) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest((view.shortName() + "\n" + view.logoVersion()).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 4);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Contenu d'une chaîne JSON (guillemets, barres obliques inverses et caractères de contrôle échappés). */
    private static String json(String value) {
        return new String(JsonStringEncoder.getInstance().quoteAsCharArray(value));
    }
}
