package asso.gestion.settings;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Lien « SharePoint » du menu Microsoft : sans adresse réglée (ORG_SHAREPOINT_URL), il se déduit du site des documents
 * (ORG_SHAREPOINT_SITE) ; sans site non plus, il n'y a pas de lien — jamais celui d'une autre association.
 */
class SharePointLinkTests {

    @Test
    void linkIsTheConfiguredAddressElseTheHostOfTheDocumentSiteElseNone() {
        // Adresse réglée : elle l'emporte sur le site des documents
        assertEquals("https://asso.sharepoint.example/sites/accueil",
                SettingsService.sharepointLink(" https://asso.sharepoint.example/sites/accueil ", "autre.sharepoint.example"));
        assertThrows(IllegalArgumentException.class, () -> SettingsService.sharepointLink("javascript:alert(1)", ""));
        assertThrows(IllegalArgumentException.class, () -> SettingsService.sharepointLink("http://asso.sharepoint.example/", ""));

        // Sans adresse : l'hôte du site des documents, sous ses trois écritures
        assertEquals("https://asso.sharepoint.example/", SettingsService.sharepointLink("", "asso.sharepoint.example:/sites/asso"));
        assertEquals("https://asso.sharepoint.example/", SettingsService.sharepointLink(null, " asso.sharepoint.example "));
        assertEquals("https://asso.sharepoint.example/", SettingsService.sharepointLink("", "https://Asso.SharePoint.example/sites/asso/"));

        // Ni adresse ni site : aucun lien
        assertEquals("", SettingsService.sharepointLink("", ""));
        assertEquals("", SettingsService.sharepointLink(null, null));
        // Site illisible : jamais d'adresse fabriquée à partir d'un texte douteux
        assertEquals("", SettingsService.sharepointLink("", "pas un hôte/x"));
        assertEquals("", SettingsService.sharepointLink("", "evil.example/@asso.sharepoint.example"));
    }
}
