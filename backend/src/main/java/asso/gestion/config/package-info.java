/**
 * Configuration web : service de l'application Angular (fichiers statiques et redirection des adresses de
 * l'application vers {@code index.html}, {@link asso.gestion.config.SpaWebConfig}) et type MIME du manifeste de
 * l'application installable ({@link asso.gestion.config.PwaMimeConfig}).
 * <p>
 * {@link asso.gestion.config.Organization} : identité de l'association (nom, sigle, nom de l'application, année de
 * création, texte d'accueil, logo ; par défaut « Mon association », « Asso »), reprise dans les e-mails, les pages et l'interface : réglage
 * des administrateurs ({@link asso.gestion.config.OrganizationStore} : textes dans {@code app_settings}, logo dans
 * {@code org_logo}), sinon configuration, relue sans redémarrage ;
 * {@link asso.gestion.config.OrganizationLogo} valide le logo reçu et en tire les icônes ;
 * {@link asso.gestion.config.OrganizationPages} applique l'identité à {@code index.html}, au manifeste, à la page
 * hors connexion et aux images du logo. Les administrateurs la règlent par
 * {@link asso.gestion.settings.OrganizationSettingsService}. {@link asso.gestion.config.RequiredSettings} : variables
 * d'environnement propres à l'installation ({@code ORG_TENANT_DOMAIN}, groupes, administrateurs, boîte d'envoi…), sans
 * valeur par défaut et exigées au démarrage.
 * <p>
 * {@link asso.gestion.config.SourceCode} : adresse du code source proposée dans « À propos » (licence AGPL-3.0),
 * lien que l'association peut masquer ({@code ORG_SOURCE_LINK}).
 * <p>
 * {@link asso.gestion.config.AppEnvironment} : environnement de l'application ({@code prod} ou {@code dev}) ;
 * {@link asso.gestion.config.GraphAppTokenProvider} : jeton d'application Microsoft Graph (sans utilisateur
 * connecté), partagé par l'envoi des e-mails et la sauvegarde quotidienne dans SharePoint.
 * <p>
 * {@link asso.gestion.config.JsonConfig} et {@link asso.gestion.config.JsonValues} : JSON écrit et relu comme
 * avant le passage à Jackson 3 (réponses de l'API, sauvegarde, réponses de Microsoft Graph).
 * <p>
 * La configuration de sécurité est dans {@link asso.gestion.security}.
 */
package asso.gestion.config;
