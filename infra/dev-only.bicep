// Infrastructure de l'environnement de développement SEULE : scripts/azure/deploy.sh --infra-dev
// (docs/deploiement-azure.md, « Environnement de développement »).
//
// Ce gabarit ne DÉCLARE que ce qui appartient au dev : la base gestion_association_dev et l'application de dev (module
// dev-app.bicep, le même que celui de resources.bicep). Tout ce que le dev partage avec la production — identité
// managée, registre, coffre de clés, serveur PostgreSQL, environnement Container Apps — est seulement RÉFÉRENCÉ
// (« existing ») : Azure n'écrit que les ressources déclarées, celles-ci sont lues. L'application et la base de
// production n'y figurent pas du tout. Ne rien y déclarer d'autre : ni rôle, ni règle de pare-feu, ni administrateur
// PostgreSQL, même à l'identique (c'est le travail de main.bicep, par deploy.sh --infra).
//
// Il se déploie à l'échelle du groupe de ressources, en mode incrémental (« az deployment group create », jamais
// « --mode Complete », qui supprimerait tout ce qui n'est pas déclaré ici, production comprise). Si une ressource
// partagée n'existe pas, le déploiement échoue sans rien créer : la première création reste deploy.sh --infra.
//
// Les noms, les paramètres et leurs valeurs par défaut sont ceux de main.bicep et de resources.bicep, à garder
// identiques : scripts/azure/tests/infra-bicep.sh compile les deux gabarits et vérifie que celui-ci demande pour le
// dev exactement ce que demande main.bicep, et ne déclare rien d'autre.
targetScope = 'resourceGroup'

@minLength(1)
@maxLength(64)
@description('Nom de l\'environnement (AZURE_ENV_NAME, ex: prod) : celui du déploiement complet, dont dépend le nom des ressources')
param environmentName string

@minLength(1)
@description('Région Azure du déploiement complet (AZURE_LOCATION), dont dépend le nom des ressources')
param location string = 'francecentral'

@minLength(1)
@maxLength(7)
@description('Préfixe des noms de l\'application, de l\'application de dev et du coffre de clés (ca-<préfixe>-<jeton>, ca-<préfixe>-dev-<jeton>, kv-<préfixe>-<jeton> ; variable ORG_RESOURCE_PREFIX). À ne plus changer une fois l\'installation créée : Azure créerait une seconde installation.')
param resourcePrefix string = 'asso'

@description('Nom de la base de données de l\'environnement de développement (variable ORG_POSTGRES_DEV_DATABASE). À ne plus changer une fois le dev créé : une seconde base, vide, serait créée.')
param devDatabaseName string = 'gestion_association_dev'

@description('Nom du serveur PostgreSQL utilisé par la production ; vide = nom habituel (psql-<jeton>). Le même que pour le déploiement complet (ORG_POSTGRES_SERVER_NAME).')
param postgresServerName string = ''

@minLength(1)
@description('Identifiant (GUID) du tenant Microsoft 365 de l\'association (variable ORG_ENTRA_TENANT_ID)')
param entraTenantId string

@minLength(1)
@description('Domaine du tenant Microsoft 365 (variable ORG_TENANT_DOMAIN)')
param tenantDomain string

@description('Application (client) ID de l\'inscription d\'application Entra ID (celle de la production)')
param entraClientId string

@secure()
@description('Certificat de l\'inscription d\'application Entra ID (clé privée + certificat PEM encodés en Base64)')
param entraClientCertificate string

@minLength(1)
@description('Administrateurs de la production (variable ORG_ADMINS) : ceux du dev quand devAdmins est vide')
param admins string

@description('Administrateurs du dev (seuls comptes qui y ont accès) ; vide = ceux de la production')
param devAdmins string = ''

@description('Seule adresse qui reçoit les e-mails du dev ; vide = aucun e-mail envoyé')
param devMailTo string = ''

@minLength(1)
@description('Boîte expéditrice (Microsoft Graph, permission d\'application Mail.Send ; variable ORG_MAIL_SENDER)')
param mailSender string

@description('Site SharePoint de la production, utilisé seulement si un dossier d\'essai est indiqué')
param sharePointSite string = ''

@description('Nom de la bibliothèque de documents SharePoint')
param sharePointLibrary string = 'Documents'

@description('Dossier d\'essai SharePoint du dev ; vide = Documents désactivés dans le dev')
param devSharePointRootFolder string = ''

@description('Image déjà déployée dans l\'application de dev (renseignée par scripts/azure/deploy.sh) ; vide = image provisoire')
param devImageName string = ''

@description('Nom complet de l\'association (menu, « À propos », pied des e-mails) ; vide = valeur par défaut de l\'application')
param orgName string = ''

@description('Sigle de l\'association (titre de l\'onglet, objet des e-mails, icône installée) ; vide = valeur par défaut de l\'application')
param orgShortName string = ''

@description('Nom de l\'application (« À propos », pages de connexion) ; vide = le sigle')
param orgAppName string = ''

@description('Année de création de l\'association, affichée dans « À propos » ; vide = année non affichée')
param orgSince string = ''

@description('Texte d\'accueil affiché à l\'ouverture de l\'application ; vide = « <nom de l\'association>. Bienvenue ! »')
param orgWelcome string = ''

@description('Base neuve sans les données d\'exemple (« true » / « false ») : dans le dev, n\'a d\'effet qu\'au premier démarrage sur une base vide (après dev-reset.sh)')
@allowed([
  'true'
  'false'
])
param orgStartEmpty string = 'false'

@description('Adresse du code source de l\'application, proposée aux utilisateurs dans « À propos » (licence AGPL-3.0) ; vide = celle du projet Gestion Association, connue de l\'application')
param orgSourceUrl string = ''

@description('Lien « Code source » de la fenêtre « À propos » : « false » le masque (permis à qui met en service l\'application sans la modifier, ou propose le code de sa version par un autre moyen : article 13 de la licence AGPL-3.0) ; « true » ou vide = lien affiché. Chaîne, et non booléen, pour qu\'une variable d\'environnement non réglée (ORG_SOURCE_LINK vide) reste distincte de « true » ; scripts/azure/deploy.sh vérifie la valeur et la transmet normalisée (minuscules, sans espaces autour).')
@allowed([
  ''
  'true'
  'false'
])
param orgSourceLink string = ''

@description('Adresse https:// du lien « SharePoint » du menu Microsoft ; vide = accueil du SharePoint qui héberge le site des documents')
param sharePointUrl string = ''

@description('Dossier des sauvegardes de l\'application, à la racine de la bibliothèque SharePoint ; vide = valeur par défaut de l\'application')
param backupSharePointFolder string = ''

@description('Nom de la sauvegarde : format du fichier (<nom>-backup, exigé à l\'import), nom du fichier exporté et des fichiers déposés dans SharePoint (<nom>-AAAA-MM-JJ.json, donc de ceux que la purge retire) ; minuscules, chiffres et tirets ; vide = valeur par défaut de l\'application (gestion-association)')
param backupName string = ''

@description('Dossier des photos dans SharePoint tant que les administrateurs n\'en ont pas choisi un autre dans l\'application ; vide = « Photos »')
param sharePointPhotosFolder string = ''

@description('Nom du cookie des comptes mémorisés sur l\'appareil (ORG_ACCOUNTS_COOKIE) : une lettre, puis lettres, chiffres, « _ » et « - », 64 caractères au plus, hors JSESSIONID et XSRF-TOKEN ; utile quand plusieurs installations partagent un même hôte, ou pour garder le nom d\'une installation existante ; vide = valeur par défaut de l\'application (ORG_ACCOUNTS)')
param accountsCookie string = ''

// Mêmes expressions que main.bicep (resourceToken, tags) et resources.bicep (orgEnv)
var resourceToken = toLower(uniqueString(subscription().id, environmentName, location))
var tags = {
  'azd-env-name': environmentName
  application: 'Gestion-Association'
}

// ------------------------------------------------------------------------------------------------
// Ressources partagées avec la production : RÉFÉRENCÉES seulement, sous les noms que leur donne resources.bicep
// ------------------------------------------------------------------------------------------------
resource userIdentity 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' existing = {
  name: 'id-${resourceToken}'
}

resource acr 'Microsoft.ContainerRegistry/registries@2023-11-01-preview' existing = {
  name: 'acr${resourceToken}'
}

resource keyVault 'Microsoft.KeyVault/vaults@2023-07-01' existing = {
  name: 'kv-${resourcePrefix}-${resourceToken}'
}

resource postgres 'Microsoft.DBforPostgreSQL/flexibleServers@2024-08-01' existing = {
  name: empty(postgresServerName) ? 'psql-${resourceToken}' : postgresServerName
}

resource containerAppsEnv 'Microsoft.App/managedEnvironments@2024-03-01' existing = {
  name: 'cae-${resourceToken}'
}

// ------------------------------------------------------------------------------------------------
// Ressources du dev : les SEULES déclarées
// ------------------------------------------------------------------------------------------------

// Base de l'environnement de développement : même serveur que la production, base distincte
resource postgresDatabaseDev 'Microsoft.DBforPostgreSQL/flexibleServers/databases@2024-08-01' = {
  parent: postgres
  name: devDatabaseName
  properties: {
    charset: 'UTF8'
    collation: 'en_US.utf8'
  }
}

// Variables propres à l'association, posées seulement si elles sont réglées (voir orgEnv dans resources.bicep)
var orgEnv = concat(
  empty(orgName) ? [] : [
    {
      name: 'ORG_NAME'
      value: orgName
    }
  ],
  empty(orgShortName) ? [] : [
    {
      name: 'ORG_SHORT_NAME'
      value: orgShortName
    }
  ],
  empty(orgAppName) ? [] : [
    {
      name: 'ORG_APP_NAME'
      value: orgAppName
    }
  ],
  empty(orgSince) ? [] : [
    {
      name: 'ORG_SINCE'
      value: orgSince
    }
  ],
  empty(orgWelcome) ? [] : [
    {
      name: 'ORG_WELCOME'
      value: orgWelcome
    }
  ],
  orgStartEmpty == 'true' ? [
    {
      name: 'ORG_START_EMPTY'
      value: orgStartEmpty
    }
  ] : [],
  empty(orgSourceUrl) ? [] : [
    {
      name: 'ORG_SOURCE_URL'
      value: orgSourceUrl
    }
  ],
  empty(orgSourceLink) ? [] : [
    {
      name: 'ORG_SOURCE_LINK'
      value: orgSourceLink
    }
  ],
  empty(sharePointUrl) ? [] : [
    {
      name: 'ORG_SHAREPOINT_URL'
      value: sharePointUrl
    }
  ],
  empty(backupSharePointFolder) ? [] : [
    {
      name: 'ORG_BACKUP_SHAREPOINT_FOLDER'
      value: backupSharePointFolder
    }
  ],
  empty(backupName) ? [] : [
    {
      name: 'ORG_BACKUP_NAME'
      value: backupName
    }
  ],
  empty(sharePointPhotosFolder) ? [] : [
    {
      name: 'ORG_SHAREPOINT_PHOTOS_FOLDER'
      value: sharePointPhotosFolder
    }
  ],
  empty(accountsCookie) ? [] : [
    {
      name: 'ORG_ACCOUNTS_COOKIE'
      value: accountsCookie
    }
  ]
)

// Application de développement : mêmes paramètres que dans resources.bicep
module devApp 'dev-app.bicep' = {
  name: 'dev-app-seule'
  params: {
    location: location
    tags: tags
    name: 'ca-${resourcePrefix}-dev-${resourceToken}'
    managedEnvironmentId: containerAppsEnv.id
    identityId: userIdentity.id
    identityClientId: userIdentity.properties.clientId
    identityName: userIdentity.name
    acrLoginServer: acr.properties.loginServer
    imageName: devImageName
    postgresFqdn: postgres.properties.fullyQualifiedDomainName
    databaseName: devDatabaseName
    keyVaultUri: keyVault.properties.vaultUri
    entraTenantId: entraTenantId
    tenantDomain: tenantDomain
    entraClientId: entraClientId
    entraClientCertificate: entraClientCertificate
    admins: empty(devAdmins) ? admins : devAdmins
    mailTo: devMailTo
    mailSender: mailSender
    sharePointSite: sharePointSite
    sharePointLibrary: sharePointLibrary
    sharePointRootFolder: devSharePointRootFolder
    orgEnv: orgEnv
  }
  dependsOn: [
    postgresDatabaseDev
  ]
}

output AZURE_CONTAINER_APP_DEV_NAME string = devApp.outputs.name
output DEV_WEB_URI string = devApp.outputs.uri
output POSTGRES_DATABASE_DEV string = postgresDatabaseDev.name
output AZURE_KEY_VAULT_NAME string = keyVault.name
