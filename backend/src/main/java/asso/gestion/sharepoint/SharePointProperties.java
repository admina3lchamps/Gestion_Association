package asso.gestion.sharepoint;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Bibliothèque de documents SharePoint consultée dans l'application, au nom de l'utilisateur connecté
 * (permissions déléguées Microsoft Graph : chacun ne voit que ce à quoi il a accès dans SharePoint).
 */
@ConfigurationProperties(prefix = "asso.sharepoint")
public class SharePointProperties {

    /**
     * Site SharePoint, sous la forme attendue par Graph {@code {nom d'hôte}:/{chemin du site}}
     * (ex. {@code association.sharepoint.example:/sites/association}) ou adresse https:// du site. Vide = fonctionnalité désactivée.
     */
    private String site = "";

    /** Nom affiché de la bibliothèque de documents (lecteur Graph). */
    private String library = "Documents";

    /** Dossier racine dans la bibliothèque (ex. {@code Planning/Partage}) ; vide = racine de la bibliothèque. */
    private String rootFolder = "";

    /** Adresse de base de Microsoft Graph (modifiable pour les tests). */
    private String graphUrl = "https://graph.microsoft.com/v1.0";

    public boolean isEnabled() {
        return site != null && !site.isBlank();
    }

    public String getSite() { return site; }
    public void setSite(String site) { this.site = site; }

    public String getLibrary() { return library; }
    public void setLibrary(String library) { this.library = library; }

    public String getRootFolder() { return rootFolder; }
    public void setRootFolder(String rootFolder) { this.rootFolder = rootFolder; }

    public String getGraphUrl() { return graphUrl; }
    public void setGraphUrl(String graphUrl) { this.graphUrl = graphUrl; }
}
