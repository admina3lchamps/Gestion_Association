// Application de développement (option devEnabled de main.bicep) : seconde Container App, dans le même environnement
// Container Apps que la production, branchée sur la base de dev. Module séparé pour ne rien changer à la définition de
// l'application de production (resources.bicep). Voir docs/deploiement-azure.md, « Environnement de développement ».
//
// Ce qui la distingue de la production : ORG_ENVIRONMENT=dev (bandeau dans l'interface, aucun e-mail vers les membres),
// sa base, sa clé de chiffrement, un accès réservé aux administrateurs, pas de notifications push, SharePoint désactivé
// sauf dossier d'essai, et une mise en veille quand elle n'est pas utilisée.

@description('Région Azure')
param location string

@description('Tags appliqués aux ressources Azure')
param tags object = {}

@description('Nom de la Container App de dev')
param name string

@description('Identifiant de l\'environnement Container Apps (celui de la production)')
param managedEnvironmentId string

@description('Identité managée de l\'application (la même que la production) : identifiant de ressource, client ID et nom')
param identityId string
param identityClientId string
param identityName string

@description('Serveur de connexion du registre de conteneurs')
param acrLoginServer string

@description('Image déployée dans le dev (scripts/azure/deploy.sh --dev). Vide : image provisoire d\'Azure, jamais l\'image de production, qui peut ne pas avoir les garde-fous du dev.')
param imageName string = ''

@description('Nom de domaine complet du serveur PostgreSQL')
param postgresFqdn string

@description('Nom de la base de données de dev')
param databaseName string

@description('Adresse du coffre de clés et nom du secret de la clé de chiffrement du dev')
param keyVaultUri string
param passwordKeySecretName string = 'admin-passwords-key-dev'

param entraTenantId string
param tenantDomain string
param entraClientId string

@secure()
param entraClientCertificate string

@description('Administrateurs du dev : les seuls comptes qui y ont accès')
param admins string

@description('Seule adresse qui reçoit les e-mails du dev ; vide = aucun e-mail envoyé')
param mailTo string = ''

@description('Boîte expéditrice')
param mailSender string

@description('Site et bibliothèque SharePoint de la production, utilisés seulement si un dossier d\'essai est indiqué')
param sharePointSite string = ''
param sharePointLibrary string = 'Documents'

@description('Dossier d\'essai dans la bibliothèque SharePoint ; vide = Documents désactivés dans le dev')
param sharePointRootFolder string = ''

@description('Variables propres à l\'association (ORG_NAME, ORG_WELCOME…), comme en production : seulement celles qui sont réglées (orgEnv de resources.bicep)')
param orgEnv array = []

// Aucun groupe Microsoft 365 ne porte cette adresse : seuls les administrateurs (ORG_ADMINS) entrent dans le dev
var noGroup = 'aucun-groupe@dev.invalid'

resource devApp 'Microsoft.App/containerApps@2024-03-01' = {
  name: name
  location: location
  tags: union(tags, { 'azd-service-name': 'web-dev' })
  identity: {
    type: 'UserAssigned'
    userAssignedIdentities: {
      '${identityId}': {}
    }
  }
  properties: {
    managedEnvironmentId: managedEnvironmentId
    configuration: {
      activeRevisionsMode: 'Single'
      ingress: {
        external: true
        targetPort: 8080
        transport: 'auto'
      }
      registries: [
        {
          server: acrLoginServer
          identity: identityId
        }
      ]
      secrets: [
        {
          name: 'entra-client-certificate'
          value: entraClientCertificate
        }
      ]
    }
    template: {
      containers: [
        {
          name: 'gestion-association-web'
          image: empty(imageName) ? 'mcr.microsoft.com/azuredocs/containerapps-helloworld:latest' : imageName
          resources: {
            cpu: json('0.5')
            memory: '1Gi'
          }
          // Variables du conteneur : les noms ORG_X que lit l'application (application.yml). Les variables facultatives
          // de l'association (orgEnv) s'ajoutent à la fin, seulement si elles sont réglées.
          env: concat([
            {
              name: 'PORT'
              value: '8080'
            }
            {
              name: 'ORG_ENVIRONMENT'
              value: 'dev'
            }
            {
              name: 'ORG_DEV_MAIL_TO'
              value: mailTo
            }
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
              value: noGroup
            }
            {
              name: 'ORG_BUREAU_GROUP'
              value: noGroup
            }
            {
              name: 'ORG_ADMINS'
              value: admins
            }
            {
              name: 'ORG_SHAREPOINT_SITE'
              value: empty(sharePointRootFolder) ? '' : sharePointSite
            }
            {
              name: 'ORG_SHAREPOINT_LIBRARY'
              value: sharePointLibrary
            }
            {
              name: 'ORG_SHAREPOINT_ROOT_FOLDER'
              value: sharePointRootFolder
            }
            {
              name: 'ORG_MAIL_SENDER'
              value: mailSender
            }
            {
              name: 'ORG_APP_URL'
              value: ''
            }
            {
              name: 'SPRING_DATASOURCE_URL'
              value: 'jdbc:postgresql://${postgresFqdn}:5432/${databaseName}?sslmode=require&authenticationPluginClassName=com.azure.identity.extensions.jdbc.postgresql.AzurePostgresqlAuthenticationPlugin&azure.managedIdentityEnabled=true&azure.clientId=${identityClientId}'
            }
            {
              name: 'SPRING_DATASOURCE_USERNAME'
              value: identityName
            }
            {
              name: 'SPRING_DATASOURCE_PASSWORD'
              value: ''
            }
            {
              name: 'ORG_KEY_VAULT_URI'
              value: keyVaultUri
            }
            {
              name: 'ORG_PASSWORD_KEY_SECRET'
              value: passwordKeySecretName
            }
            {
              name: 'AZURE_CLIENT_ID'
              value: identityClientId
            }
          ], orgEnv)
        }
      ]
      // En veille quand elle n'est pas utilisée (première ouverture : environ une minute) ; une seule instance au plus
      scale: {
        minReplicas: 0
        maxReplicas: 1
      }
    }
  }
}

// Authentification intégrée de Container Apps désactivée, comme pour la production (connexion gérée par l'application)
resource devAppAuth 'Microsoft.App/containerApps/authConfigs@2024-03-01' = {
  parent: devApp
  name: 'current'
  properties: {
    platform: {
      enabled: false
    }
  }
}

output name string = devApp.name
output uri string = 'https://${devApp.properties.configuration.ingress.fqdn}'
