targetScope = 'subscription'

@minLength(1)
@maxLength(64)
@description('Nom de l\'environnement (ex: prod) : utilisé pour le groupe de ressources rg-<nom>')
param environmentName string

@minLength(1)
@description('Région Azure principale pour le déploiement (ex: francecentral)')
param location string = 'francecentral'

@minLength(1)
@maxLength(7)
@description('Préfixe des noms de l\'application, de l\'application de dev et du coffre de clés (ca-<préfixe>-<jeton>, ca-<préfixe>-dev-<jeton>, kv-<préfixe>-<jeton> ; variable ORG_RESOURCE_PREFIX). À ne plus changer une fois l\'installation créée : Azure créerait une seconde installation.')
param resourcePrefix string = 'asso'

// Les six paramètres sans valeur par défaut ci-dessous (entraTenantId, tenantDomain, membersGroup, bureauGroup, admins,
// mailSender) sont propres à chaque association : scripts/azure/deploy.sh les exige avant tout appel à Azure.
@minLength(1)
@description('Identifiant (GUID) du tenant Microsoft 365 de l\'association (variable ORG_ENTRA_TENANT_ID)')
param entraTenantId string

@minLength(1)
@description('Domaine du tenant Microsoft 365 (variable ORG_TENANT_DOMAIN)')
param tenantDomain string

@description('Application (client) ID de l\'inscription d\'application Entra ID')
param entraClientId string

@secure()
@description('Certificat de l\'inscription d\'application Entra ID (clé privée + certificat PEM encodés en Base64)')
param entraClientCertificate string

@secure()
@description('Compte de service Firebase (fichier JSON encodé en Base64) pour les notifications push de l\'application Android ; vide = pas de push')
param fcmServiceAccount string = ''

@minLength(1)
@description('Groupe Microsoft 365 des membres, qui donne accès à l\'application (variable ORG_MEMBERS_GROUP)')
param membersGroup string

@minLength(1)
@description('Groupe Microsoft 365 autorisé à modifier Événements, Contacts, Administratif et Membres (variable ORG_BUREAU_GROUP)')
param bureauGroup string

@minLength(1)
@description('Administrateurs (identifiant de connexion ou adresse de groupe, séparés par des virgules ; variable ORG_ADMINS)')
param admins string

@description('Site SharePoint des documents (format Graph « hôte:/sites/nom », ex. association.sharepoint.example:/sites/documents) ; vide = onglet Documents désactivé')
param sharePointSite string = ''

@description('Nom de la bibliothèque de documents SharePoint')
param sharePointLibrary string = 'Documents'

@description('Dossier racine dans la bibliothèque SharePoint (vide = racine de la bibliothèque)')
param sharePointRootFolder string = ''

@minLength(1)
@description('Boîte expéditrice des mails récapitulatifs (Microsoft Graph, permission d\'application Mail.Send ; variable ORG_MAIL_SENDER)')
param mailSender string

@description('Adresse de l\'application (lien des mails récapitulatifs, ex. https://www.association.example) ; vide = pas de lien')
param appUrl string = ''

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

@description('Base neuve sans les données d\'exemple (« true » / « false »). N\'a d\'effet qu\'au tout premier démarrage sur une base vide : sans effet sur une installation en service. Chaîne, et non booléen, pour être transmise telle quelle depuis une variable d\'environnement (ORG_START_EMPTY).')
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

@description('Taille du serveur PostgreSQL Flexible Server (Burstable)')
param postgresSkuName string = 'Standard_B1ms'

@description('Nom de la base de données PostgreSQL')
param postgresDatabaseName string = 'gestion_association'

@description('Image déjà déployée de l\'application (renseignée automatiquement par azd)')
param webImageName string = ''

@description('Nom du serveur PostgreSQL à utiliser ; vide = nom habituel (psql-<jeton>). À renseigner après une restauration de la base vers un nouveau serveur.')
param postgresServerName string = ''

@description('Environnement de développement (« true » / « false ») : base gestion_association_dev sur le même serveur et seconde Container App. Chaîne, et non booléen, pour être transmise telle quelle depuis une variable d\'environnement (ORG_DEV_ENABLED).')
@allowed([
  'true'
  'false'
])
param devEnabled string = 'false'

@description('Nom de la base de données de l\'environnement de développement (variable ORG_POSTGRES_DEV_DATABASE). À ne plus changer une fois le dev créé : une seconde base, vide, serait créée.')
param devDatabaseName string = 'gestion_association_dev'

@description('Administrateurs du dev (seuls comptes qui y ont accès) ; vide = ceux de la production')
param devAdmins string = ''

@description('Seule adresse qui reçoit les e-mails du dev ; vide = aucun e-mail envoyé')
param devMailTo string = ''

@description('Dossier d\'essai SharePoint du dev ; vide = Documents désactivés dans le dev')
param devSharePointRootFolder string = ''

@description('Image déjà déployée dans l\'application de dev (renseignée par scripts/azure/deploy.sh) ; vide = image provisoire')
param devImageName string = ''

@description('Domaines personnalisés de la Container App (ex. www.association.example) : [{ name, certificateId, bindingType }]. Repris automatiquement de l\'application existante par scripts/azure/deploy.sh pour ne pas les perdre.')
param customDomains array = []

var resourceToken = toLower(uniqueString(subscription().id, environmentName, location))
var tags = {
  'azd-env-name': environmentName
  application: 'Gestion-Association'
}

resource rg 'Microsoft.Resources/resourceGroups@2024-03-01' = {
  name: 'rg-${environmentName}'
  location: location
  tags: tags
}

module resources 'resources.bicep' = {
  name: 'resources'
  scope: rg
  params: {
    location: location
    resourceToken: resourceToken
    resourcePrefix: resourcePrefix
    tags: tags
    customDomains: customDomains
    entraTenantId: entraTenantId
    tenantDomain: tenantDomain
    entraClientId: entraClientId
    entraClientCertificate: entraClientCertificate
    fcmServiceAccount: fcmServiceAccount
    membersGroup: membersGroup
    bureauGroup: bureauGroup
    admins: admins
    sharePointSite: sharePointSite
    sharePointLibrary: sharePointLibrary
    sharePointRootFolder: sharePointRootFolder
    mailSender: mailSender
    appUrl: appUrl
    orgName: orgName
    orgShortName: orgShortName
    orgAppName: orgAppName
    orgSince: orgSince
    orgWelcome: orgWelcome
    orgStartEmpty: orgStartEmpty
    orgSourceUrl: orgSourceUrl
    orgSourceLink: orgSourceLink
    sharePointUrl: sharePointUrl
    backupSharePointFolder: backupSharePointFolder
    backupName: backupName
    sharePointPhotosFolder: sharePointPhotosFolder
    accountsCookie: accountsCookie
    postgresSkuName: postgresSkuName
    postgresDatabaseName: postgresDatabaseName
    webImageName: webImageName
    postgresServerName: postgresServerName
    devEnabled: devEnabled == 'true'
    devDatabaseName: devDatabaseName
    devAdmins: devAdmins
    devMailTo: devMailTo
    devSharePointRootFolder: devSharePointRootFolder
    devImageName: devImageName
  }
}

output AZURE_LOCATION string = location
output AZURE_RESOURCE_GROUP string = rg.name
output AZURE_CONTAINER_REGISTRY_ENDPOINT string = resources.outputs.acrLoginServer
output AZURE_CONTAINER_REGISTRY_NAME string = resources.outputs.acrName
output AZURE_CONTAINER_APP_NAME string = resources.outputs.containerAppName
output AZURE_MANAGED_IDENTITY_NAME string = resources.outputs.managedIdentityName
output AZURE_MANAGED_IDENTITY_CLIENT_ID string = resources.outputs.managedIdentityClientId
output WEB_URI string = resources.outputs.webUri
output POSTGRES_SERVER string = resources.outputs.postgresServerFqdn
output POSTGRES_SERVER_NAME string = resources.outputs.postgresServerName
output POSTGRES_DATABASE string = resources.outputs.postgresDatabaseName
output AZURE_KEY_VAULT_NAME string = resources.outputs.keyVaultName
// Environnement de développement : chaînes vides quand il n'est pas activé
output AZURE_CONTAINER_APP_DEV_NAME string = resources.outputs.devContainerAppName
output DEV_WEB_URI string = resources.outputs.devWebUri
output POSTGRES_DATABASE_DEV string = resources.outputs.devDatabaseName
