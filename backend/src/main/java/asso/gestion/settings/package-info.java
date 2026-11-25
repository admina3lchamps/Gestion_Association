/**
 * Paramètres généraux de l'application (rubrique Administration) : seuils de présence, ordre des menus et onglets
 * masqués, apparence par défaut, lecture seule, messagerie, galerie photos, activation des mails et du rapport hebdomadaire.
 * <p>
 * {@link asso.gestion.settings.SettingsService} lit et écrit la table clé / valeur {@code app_settings} ;
 * {@link asso.gestion.settings.SettingsController} ({@code /api/settings}) : lecture par tous, modification par
 * les administrateurs.
 * <p>
 * {@link asso.gestion.settings.OrganizationSettingsService} et
 * {@link asso.gestion.settings.OrganizationSettingsController} ({@code /api/settings/organization}, administrateurs
 * seulement) : identité de l'association réglée dans Administration › Identité — nom, sigle, nom de l'application, année
 * de création, texte d'accueil et logo, au-dessus de la configuration ({@link asso.gestion.config.Organization}).
 * <p>
 * Menus : {@link asso.gestion.settings.NavCatalog} décrit les menus et les onglets de l'interface (identifiants,
 * libellés d'origine, ce qui se déplace) ; {@link asso.gestion.settings.NavLayout} calcule l'organisation d'un
 * appareil à partir des réglages enregistrés (ordre, onglets affichés dans un autre menu) et y applique un changement
 * à la fois. L'identité d'un onglet reste sa clé « rubrique:sous-rubrique » : droits, masquage
 * ({@code HiddenNavFilter}) et liens n'en dépendent pas.
 */
package asso.gestion.settings;
