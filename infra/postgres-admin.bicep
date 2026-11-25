// Déclare une identité managée comme administratrice Microsoft Entra d'un serveur PostgreSQL Flexible Server.
// Module séparé : le nom de la ressource (objectId de l'identité) n'est connu qu'au moment du déploiement.

@description('Nom du serveur PostgreSQL Flexible Server')
param serverName string

@description('Object ID (principalId) de l\'identité managée')
param principalId string

@description('Nom de l\'identité managée (utilisé comme nom d\'utilisateur PostgreSQL)')
param principalName string

@description('Tenant Entra ID de l\'identité managée')
param tenantId string

resource server 'Microsoft.DBforPostgreSQL/flexibleServers@2024-08-01' existing = {
  name: serverName
}

resource admin 'Microsoft.DBforPostgreSQL/flexibleServers/administrators@2024-08-01' = {
  parent: server
  name: principalId
  properties: {
    principalName: principalName
    principalType: 'ServicePrincipal'
    tenantId: tenantId
  }
}
