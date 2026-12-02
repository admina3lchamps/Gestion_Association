@description('Région Azure pour toutes les ressources')
param location string

@description('Jeton unique déterministe pour le nommage des ressources')
@minLength(2)
param resourceToken string

@minLength(1)
@maxLength(7)
@description('Préfixe des noms de l\'application, de l\'application de dev et du coffre de clés (ca-<préfixe>-<jeton>, ca-<préfixe>-dev-<jeton>, kv-<préfixe>-<jeton> ; variable ORG_RESOURCE_PREFIX). À ne plus changer une fois l\'installation créée : Azure créerait une seconde installation.')
param resourcePrefix string = 'asso'

@description('Tags appliqués aux ressources Azure')
param tags object = {}

@description('Identifiant (GUID) du tenant Microsoft 365 de l\'association (connexion des utilisateurs)')
param entraTenantId string

@description('Domaine du tenant Microsoft 365 (indice de connexion transmis à Microsoft)')
param tenantDomain string

@description('Application (client) ID de l\'inscription d\'application Entra ID')
param entraClientId string

@secure()
@description('Certificat de l\'inscription d\'application Entra ID : clé privée + certificat PEM encodés en Base64 (stocké comme secret Container Apps)')
param entraClientCertificate string

@secure()
@description('Compte de service Firebase (fichier JSON encodé en Base64) pour les notifications push de l\'application Android ; vide = pas de push')
param fcmServiceAccount string = ''

@description('Groupe Microsoft 365 des membres, qui donne accès à l\'application (variable ORG_MEMBERS_GROUP)')
param membersGroup string

@description('Groupe Microsoft 365 autorisé à modifier Événements, Contacts, Administration et Membres')
param bureauGroup string

@description('Administrateurs (identifiant de connexion ou adresse de groupe, séparés par des virgules) : saison suivante, historique, changement de profil')
param admins string

@description('Site SharePoint des documents (format Graph « hôte:/sites/nom ») ; vide = onglet Documents désactivé')
param sharePointSite string = ''

@description('Nom de la bibliothèque de documents SharePoint')
param sharePointLibrary string = 'Documents'

@description('Dossier racine dans la bibliothèque SharePoint (vide = racine de la bibliothèque)')
param sharePointRootFolder string = ''

@description('Boîte expéditrice des mails récapitulatifs (Microsoft Graph, permission d\'application Mail.Send)')
param mailSender string

@description('Adresse de l\'application (lien des mails récapitulatifs) ; vide = pas de lien')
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

@description('Base neuve sans les données d\'exemple (« true » / « false ») : n\'a d\'effet qu\'au tout premier démarrage sur une base vide, sans effet sur une installation en service')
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

@description('Taille du serveur PostgreSQL (Burstable, suffisant pour une association)')
param postgresSkuName string = 'Standard_B1ms'

@description('Nom de la base de données PostgreSQL')
param postgresDatabaseName string = 'gestion_association'

@description('Image de l\'application déjà déployée (fournie par azd : SERVICE_WEB_IMAGE_NAME). Vide au premier déploiement.')
param webImageName string = ''

@description('Domaines personnalisés liés à la Container App (sinon supprimés à chaque déploiement)')
param customDomains array = []

@description('Nom du serveur PostgreSQL à utiliser ; vide = nom habituel. Sert après une restauration de la base vers un nouveau serveur (docs/deploiement-azure.md, « Revenir à la version précédente »).')
param postgresServerName string = ''

@description('Environnement de développement : base gestion_association_dev sur le même serveur et seconde Container App (docs/deploiement-azure.md, « Environnement de développement »)')
param devEnabled bool = false

@description('Nom de la base de données de l\'environnement de développement (variable ORG_POSTGRES_DEV_DATABASE). À ne plus changer une fois le dev créé : une seconde base, vide, serait créée.')
param devDatabaseName string = 'gestion_association_dev'

@description('Administrateurs du dev (seuls comptes qui y ont accès) ; vide = les administrateurs de la production')
param devAdmins string = ''

@description('Seule adresse qui reçoit les e-mails du dev ; vide = aucun e-mail envoyé')
param devMailTo string = ''

@description('Dossier d\'essai SharePoint du dev ; vide = Documents désactivés dans le dev')
param devSharePointRootFolder string = ''

@description('Image déjà déployée dans l\'application de dev ; vide = image provisoire')
param devImageName string = ''

// 1. Log Analytics Workspace pour le suivi et l'observabilité Azure Monitor
resource logAnalytics 'Microsoft.OperationalInsights/workspaces@2023-09-01' = {
  name: 'log-${resourceToken}'
  location: location
  tags: tags
  properties: {
    sku: {
      name: 'PerGB2018'
    }
    retentionInDays: 30
  }
}

// 2. Identité managée assignée par l'utilisateur (Managed Identity sans clé secrète)
resource userIdentity 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' = {
  name: 'id-${resourceToken}'
  location: location
  tags: tags
}

// 3. Azure Container Registry (avec tirage anonyme désactivé)
resource acr 'Microsoft.ContainerRegistry/registries@2023-11-01-preview' = {
  name: 'acr${resourceToken}'
  location: location
  tags: tags
  sku: {
    name: 'Basic'
  }
  properties: {
    adminUserEnabled: false
    anonymousPullEnabled: false
  }
}

// Attribution du rôle AcrPull à l'identité managée
var acrPullRoleDefinitionId = subscriptionResourceId('Microsoft.Authorization/roleDefinitions', '7f951dda-4ed3-4680-a7ca-43fe172d538d')
resource acrPullRole 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(acr.id, userIdentity.id, acrPullRoleDefinitionId)
  scope: acr
  properties: {
    principalId: userIdentity.properties.principalId
    principalType: 'ServicePrincipal'
    roleDefinitionId: acrPullRoleDefinitionId
  }
}

// Azure Key Vault : clé de chiffrement des mots de passe « Administratif » (secret admin-passwords-key, créé une seule
// fois par scripts/azure/keyvault-key.sh au déploiement). Autorisation RBAC ; l'identité managée ne peut que lire.
resource keyVault 'Microsoft.KeyVault/vaults@2023-07-01' = {
  name: 'kv-${resourcePrefix}-${resourceToken}'
  location: location
  tags: tags
  properties: {
    tenantId: subscription().tenantId
    sku: {
      family: 'A'
      name: 'standard'
    }
    enableRbacAuthorization: true
    enableSoftDelete: true
    publicNetworkAccess: 'Enabled'
  }
}

// Attribution du rôle « Key Vault Secrets User » à l'identité managée : LECTURE seule des secrets. L'application ne
// peut ni remplacer ni supprimer la clé (sinon une attaque sur l'application pourrait rendre les mots de passe illisibles).
var keyVaultSecretsUserRoleDefinitionId = subscriptionResourceId('Microsoft.Authorization/roleDefinitions', '4633458b-17de-408a-b874-0445c86b69e6')
resource keyVaultSecretsRole 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(keyVault.id, userIdentity.id, keyVaultSecretsUserRoleDefinitionId)
  scope: keyVault
  properties: {
    principalId: userIdentity.properties.principalId
    principalType: 'ServicePrincipal'
    roleDefinitionId: keyVaultSecretsUserRoleDefinitionId
  }
}

// 4. Azure Database for PostgreSQL Flexible Server : authentification Microsoft Entra ID uniquement
//    (aucun mot de passe). L'identité managée de l'application est déclarée administratrice Entra du serveur,
//    ce qui lui permet de créer et faire évoluer le schéma via les migrations Flyway au démarrage.
resource postgres 'Microsoft.DBforPostgreSQL/flexibleServers@2024-08-01' = {
  name: empty(postgresServerName) ? 'psql-${resourceToken}' : postgresServerName
  location: location
  tags: tags
  sku: {
    name: postgresSkuName
    tier: 'Burstable'
  }
  properties: {
    version: '16'
    storage: {
      storageSizeGB: 32
      autoGrow: 'Enabled'
    }
    backup: {
      backupRetentionDays: 14
      geoRedundantBackup: 'Disabled'
    }
    highAvailability: {
      mode: 'Disabled'
    }
    authConfig: {
      activeDirectoryAuth: 'Enabled'
      passwordAuth: 'Disabled'
      tenantId: tenant().tenantId
    }
    network: {
      publicNetworkAccess: 'Enabled'
    }
  }
}

resource postgresDatabase 'Microsoft.DBforPostgreSQL/flexibleServers/databases@2024-08-01' = {
  parent: postgres
  name: postgresDatabaseName
  properties: {
    charset: 'UTF8'
    collation: 'en_US.utf8'
  }
}

// Base de l'environnement de développement : même serveur, base distincte (les deux bases ne peuvent pas se lire par
// une requête). Créée en dernier : le serveur n'accepte qu'une opération à la fois.
resource postgresDatabaseDev 'Microsoft.DBforPostgreSQL/flexibleServers/databases@2024-08-01' = if (devEnabled) {
  parent: postgres
  name: devDatabaseName
  properties: {
    charset: 'UTF8'
    collation: 'en_US.utf8'
  }
  dependsOn: [
    postgresEntraAdmin
  ]
}

// Accès réservé aux services Azure (dont Azure Container Apps) ; connexion chiffrée (TLS) et jeton Entra ID obligatoires
resource postgresFirewallAzure 'Microsoft.DBforPostgreSQL/flexibleServers/firewallRules@2024-08-01' = {
  parent: postgres
  name: 'AllowAzureServices'
  properties: {
    startIpAddress: '0.0.0.0'
    endIpAddress: '0.0.0.0'
  }
  dependsOn: [
    postgresDatabase
  ]
}

module postgresEntraAdmin 'postgres-admin.bicep' = {
  name: 'postgres-entra-admin'
  params: {
    serverName: postgres.name
    principalId: userIdentity.properties.principalId
    principalName: userIdentity.name
    tenantId: tenant().tenantId
  }
  dependsOn: [
    postgresFirewallAzure
  ]
}

// 5. Environnement Azure Container Apps
resource containerAppsEnv 'Microsoft.App/managedEnvironments@2024-03-01' = {
  name: 'cae-${resourceToken}'
  location: location
  tags: tags
  properties: {
    appLogsConfiguration: {
      destination: 'log-analytics'
      logAnalyticsConfiguration: {
        customerId: logAnalytics.properties.customerId
        sharedKey: logAnalytics.listKeys().primarySharedKey
      }
    }
  }
}

// Variables facultatives de l'association (identité, texte d'accueil, base neuve vide, adresse du code source et
// affichage de son lien, lien SharePoint du menu, dossiers des sauvegardes et des photos, nom de la sauvegarde, nom du
// cookie des comptes mémorisés), pour les conteneurs de production et de dev.
// Elles ne sont posées QUE si elles sont réglées : une variable absente vaut
// sa valeur par défaut dans l'application (application.yml) — nom « Mon association », sigle « Asso », année de
// création non affichée, ORG_START_EMPTY=false. ORG_START_EMPTY n'est lue qu'au tout premier démarrage sur une base
// neuve (dans le dev : après chaque dev-reset.sh).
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

// 6. Azure Container App hébergeant le backend Spring Boot + frontend Angular (port 8080)
resource webApp 'Microsoft.App/containerApps@2024-03-01' = {
  name: 'ca-${resourcePrefix}-${resourceToken}'
  location: location
  tags: union(tags, { 'azd-service-name': 'web' })
  identity: {
    type: 'UserAssigned'
    userAssignedIdentities: {
      '${userIdentity.id}': {}
    }
  }
  properties: {
    managedEnvironmentId: containerAppsEnv.id
    configuration: {
      activeRevisionsMode: 'Single'
      ingress: {
        external: true
        targetPort: 8080
        transport: 'auto'
        customDomains: customDomains
      }
      registries: [
        {
          server: acr.properties.loginServer
          identity: userIdentity.id
        }
      ]
      // Un secret Container Apps ne peut pas être vide : celui du push n'est créé que s'il est renseigné
      secrets: concat([
        {
          name: 'entra-client-certificate'
          value: entraClientCertificate
        }
      ], empty(fcmServiceAccount) ? [] : [
        {
          name: 'fcm-service-account'
          value: fcmServiceAccount
        }
      ])
    }
    template: {
      containers: [
        {
          name: 'gestion-association-web'
          // Image provisoire au premier déploiement, puis l'image de l'application est conservée lors des provisionnements suivants
          image: empty(webImageName) ? 'mcr.microsoft.com/azuredocs/containerapps-helloworld:latest' : webImageName
          resources: {
            cpu: json('0.5')
            memory: '1Gi'
          }
          // Variables du conteneur : les noms ORG_X que lit l'application (application.yml), les mêmes que ceux de
          // .env.azure. Les variables facultatives de l'association (orgEnv) s'ajoutent à la fin, si elles sont réglées.
          env: concat([
            {
              name: 'PORT'
              value: '8080'
            }
            // Connexion Microsoft 365 (noms ORG_ENTRA_* : distincts des variables AZURE_* lues par les SDK Azure Identity)
            {
              name: 'ORG_ENTRA_TENANT_ID'
              value: entraTenantId
            }
            {
              name: 'ORG_ENTRA_CLIENT_ID'
              value: entraClientId
            }
            {
              name: 'ORG_ENTRA_CLIENT_CERTIFICATE'
              secretRef: 'entra-client-certificate'
            }
            {
              name: 'ORG_TENANT_DOMAIN'
              value: tenantDomain
            }
            {
              name: 'ORG_MEMBERS_GROUP'
              value: membersGroup
            }
            {
              name: 'ORG_BUREAU_GROUP'
              value: bureauGroup
            }
            {
              name: 'ORG_ADMINS'
              value: admins
            }
            // Documents SharePoint consultés au nom de l'utilisateur connecté (Microsoft Graph, permissions déléguées)
            {
              name: 'ORG_SHAREPOINT_SITE'
              value: sharePointSite
            }
            {
              name: 'ORG_SHAREPOINT_LIBRARY'
              value: sharePointLibrary
            }
            {
              name: 'ORG_SHAREPOINT_ROOT_FOLDER'
              value: sharePointRootFolder
            }
            // Mail récapitulatif envoyé par Microsoft Graph
            {
              name: 'ORG_MAIL_SENDER'
              value: mailSender
            }
            {
              name: 'ORG_APP_URL'
              value: appUrl
            }
            // Connexion sans mot de passe : jeton Entra ID obtenu avec l'identité managée de l'application
            {
              name: 'SPRING_DATASOURCE_URL'
              value: 'jdbc:postgresql://${postgres.properties.fullyQualifiedDomainName}:5432/${postgresDatabaseName}?sslmode=require&authenticationPluginClassName=com.azure.identity.extensions.jdbc.postgresql.AzurePostgresqlAuthenticationPlugin&azure.managedIdentityEnabled=true&azure.clientId=${userIdentity.properties.clientId}'
            }
            {
              name: 'SPRING_DATASOURCE_USERNAME'
              value: userIdentity.name
            }
            {
              name: 'SPRING_DATASOURCE_PASSWORD'
              value: ''
            }
            // Chiffrement des mots de passe « Administratif » : clé dans Azure Key Vault, lue avec l'identité managée
            {
              name: 'ORG_KEY_VAULT_URI'
              value: keyVault.properties.vaultUri
            }
            {
              name: 'AZURE_CLIENT_ID'
              value: userIdentity.properties.clientId
            }
          ], empty(fcmServiceAccount) ? [] : [
            // Notifications push de l'application Android (Firebase Cloud Messaging)
            {
              name: 'ORG_FCM_SERVICE_ACCOUNT'
              secretRef: 'fcm-service-account'
            }
          ], orgEnv)
        }
      ]
      // Une seule instance : la session de connexion Microsoft 365 et le verrou de l'historique
      // des modifications sont conservés en mémoire de l'application.
      scale: {
        minReplicas: 1
        maxReplicas: 1
      }
    }
  }
  dependsOn: [
    acrPullRole
    postgresEntraAdmin
    keyVaultSecretsRole
  ]
}

// Authentification intégrée de Container Apps (« Easy Auth ») désactivée : la connexion Microsoft 365 est gérée par
// l'application (Spring Security, certificat client, règles d'accès par groupe). Activée, elle intercepterait toutes
// les requêtes (dont /actuator/health) avec le flux id_token, non autorisé pour l'inscription (AADSTS700054).
resource webAppAuth 'Microsoft.App/containerApps/authConfigs@2024-03-01' = {
  parent: webApp
  name: 'current'
  properties: {
    platform: {
      enabled: false
    }
  }
}

// 7. Application de développement (facultative) : même environnement, même identité, même registre ; sa propre base
module devApp 'dev-app.bicep' = if (devEnabled) {
  name: 'dev-app'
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
    acrPullRole
    postgresEntraAdmin
    keyVaultSecretsRole
    postgresDatabaseDev
  ]
}

output devContainerAppName string = devEnabled ? devApp!.outputs.name : ''
output devWebUri string = devEnabled ? devApp!.outputs.uri : ''
output devDatabaseName string = devEnabled ? devDatabaseName : ''
output acrLoginServer string = acr.properties.loginServer
output webUri string = 'https://${webApp.properties.configuration.ingress.fqdn}'
output postgresServerFqdn string = postgres.properties.fullyQualifiedDomainName
output postgresServerName string = postgres.name
output postgresDatabaseName string = postgresDatabase.name
output containerAppName string = webApp.name
output acrName string = acr.name
output managedIdentityName string = userIdentity.name
output managedIdentityClientId string = userIdentity.properties.clientId
output keyVaultName string = keyVault.name
output keyVaultUri string = keyVault.properties.vaultUri
