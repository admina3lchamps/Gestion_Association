#!/usr/bin/env bash
# Crée (ou réutilise) l'inscription d'application Microsoft Entra ID utilisée pour la connexion Microsoft 365,
# puis enregistre ORG_ENTRA_CLIENT_ID et ORG_ENTRA_CLIENT_CERTIFICATE.
# L'application s'authentifie auprès d'Entra ID par certificat (assertion client signée), sans secret client :
# un certificat auto-signé est généré localement (openssl), seule sa partie publique est déclarée dans Entra ID ;
# la clé privée + le certificat (PEM encodé en Base64) sont enregistrés dans ORG_ENTRA_CLIENT_CERTIFICATE.
# À exécuter par un administrateur du tenant Microsoft 365 de l'association (consentement administrateur).
# Les réglages obligatoires (ORG_ENTRA_TENANT_ID, ORG_TENANT_DOMAIN… : scripts/azure/common.sh) sont vérifiés d'abord.
# Relancé sur une inscription existante, il ajoute les permissions Microsoft Graph manquantes et renouvelle le consentement.
#   ./scripts/azure/entra-app.sh            → enregistre dans .env.azure
#   ./scripts/azure/entra-app.sh --azd      → enregistre dans l'environnement azd (hook preprovision)
set -euo pipefail
. "$(dirname "$0")/common.sh"

if [ "${1:-}" = "--azd" ]; then
  # Premier script exécuté par azd (hook preprovision) : les réglages viennent de l'environnement azd
  export ORG_USE_AZD=1
elif [ -f "$ORG_ENV_FILE" ]; then
  load_env_file
fi
exige_reglages_installation

GRAPH_API=00000003-0000-0000-c000-000000000000
# Permissions déléguées Microsoft Graph : openid, profile, email, offline_access (renouvellement du jeton), User.Read,
# GroupMember.Read.All (lecture de l'adresse des groupes de l'utilisateur connecté : membres, bureau),
# Files.ReadWrite.All et Sites.Read.All (documents SharePoint consultés et envoyés au nom de l'utilisateur connecté)
GRAPH_SCOPES="37f7f235-527c-4136-accd-4a02d197296e 14dad69e-099b-42c9-810b-d002981feec1
  64a6cdd6-aeab-4d1a-8c58-8c4e2a19fe1b 7427e0e9-2fba-42fe-b0c0-848c9e6a8182 e1fe6dd8-ba31-4d61-89e7-88639da4683d
  bc024368-1153-4739-b217-4326f2e966d0 863451e7-0667-486c-a5d6-d135439485f0 205e70e5-aba6-4c52-a976-6d2d46c48043"
# Permission d'APPLICATION Microsoft Graph Mail.Send (type « Role ») : envoi des mails récapitulatifs depuis la boîte
# ORG_MAIL_SENDER, qui doit exister dans Exchange Online (une boîte partagée suffit, sans licence).
# Mail.Send applicatif permet d'écrire au nom de TOUTES les boîtes du tenant : limitez l'application à cette seule boîte
# avec scripts/azure/exchange-restrict-mail.ps1 (Exchange Online PowerShell, une fois le consentement accordé).
MAIL_SEND_ROLE=b633e1c5-b582-4048-a93e-9f11b44c7e96
# Permission d'APPLICATION Microsoft Graph Sites.Selected (type « Role ») : sauvegarde quotidienne déposée dans le
# dossier Sauvegardes_Application de la bibliothèque SharePoint, sans utilisateur connecté. Seule, elle ne donne accès
# à aucun site : le droit d'écrire sur le site des documents s'accorde ensuite une fois (docs/deploiement-azure.md,
# « Sauvegarde quotidienne dans SharePoint »).
SITES_SELECTED_ROLE=883ea226-0bf2-4a8f-9f9d-92c9162a727d

ALREADY_CONFIGURED=0
if [ -n "${ORG_ENTRA_CLIENT_ID:-}" ] && [ -n "${ORG_ENTRA_CLIENT_CERTIFICATE:-}" ]; then
  # Inscription existante : seules les permissions manquantes (nouvelles versions de l'application) sont ajoutées.
  # Si l'inscription ne peut pas être lue (az non connecté), rien n'est modifié.
  granted="$(az ad app show --id "$ORG_ENTRA_CLIENT_ID" \
    --query "requiredResourceAccess[?resourceAppId=='$GRAPH_API'].resourceAccess[].id" -o tsv 2>/dev/null)" || granted=""
  missing=0
  if [ -n "$granted" ]; then
    for scope in $GRAPH_SCOPES; do
      printf '%s\n' "$granted" | grep -qi "$scope" || missing=1
    done
    printf '%s\n' "$granted" | grep -qi "$MAIL_SEND_ROLE" || missing=1
    printf '%s\n' "$granted" | grep -qi "$SITES_SELECTED_ROLE" || missing=1
  fi
  if [ "$missing" = "0" ]; then
    info "Inscription Entra ID déjà configurée (ORG_ENTRA_CLIENT_ID=$ORG_ENTRA_CLIENT_ID)"
    exit 0
  fi
  info "Inscription Entra ID existante : ajout des permissions Microsoft Graph manquantes"
  ALREADY_CONFIGURED=1
fi

require_az_login
require_entra_tenant
command -v openssl >/dev/null || fail "openssl est nécessaire pour générer le certificat de l'application"

APP_NAME="${ORG_ENTRA_APP_NAME:-Gestion Association}"

if [ -z "${ORG_ENTRA_CLIENT_ID:-}" ]; then
  ORG_ENTRA_CLIENT_ID="$(az ad app list --display-name "$APP_NAME" --query "[0].appId" -o tsv)"
  if [ -n "$ORG_ENTRA_CLIENT_ID" ]; then
    info "Inscription d'application « $APP_NAME » existante réutilisée : $ORG_ENTRA_CLIENT_ID"
  else
    info "Création de l'inscription d'application « $APP_NAME » (comptes du tenant uniquement)"
    ORG_ENTRA_CLIENT_ID="$(az ad app create --display-name "$APP_NAME" --sign-in-audience AzureADMyOrg \
      --web-redirect-uris "http://localhost:8080/login/oauth2/code/azure" --query appId -o tsv)"
  fi
fi

# Permissions déléguées Microsoft Graph (GRAPH_SCOPES ci-dessus, type « Scope ») : la liste complète remplace l'existante
PERMS_FILE="$(mktemp)"
CERT_DIR="$(mktemp -d)"
trap 'rm -rf "$PERMS_FILE" "$CERT_DIR"' EXIT
RESOURCE_ACCESS="$(for scope in $GRAPH_SCOPES; do printf '{ "id": "%s", "type": "Scope" },' "$scope"; done)"
# + permission d'application Mail.Send (équivalent idempotent de
#   az ad app permission add --id $ORG_ENTRA_CLIENT_ID --api $GRAPH_API --api-permissions $MAIL_SEND_ROLE=Role)
RESOURCE_ACCESS="$RESOURCE_ACCESS{ \"id\": \"$MAIL_SEND_ROLE\", \"type\": \"Role\" },"
# + permission d'application Sites.Selected (sauvegarde quotidienne dans SharePoint)
RESOURCE_ACCESS="$RESOURCE_ACCESS{ \"id\": \"$SITES_SELECTED_ROLE\", \"type\": \"Role\" },"
cat > "$PERMS_FILE" <<JSON
[{
  "resourceAppId": "$GRAPH_API",
  "resourceAccess": [ ${RESOURCE_ACCESS%,} ]
}]
JSON
az ad app update --id "$ORG_ENTRA_CLIENT_ID" --required-resource-accesses "@$PERMS_FILE"

az ad sp show --id "$ORG_ENTRA_CLIENT_ID" >/dev/null 2>&1 || az ad sp create --id "$ORG_ENTRA_CLIENT_ID" >/dev/null

info "Consentement administrateur pour les permissions Microsoft Graph"
# Le principal de service vient parfois d'être créé : quelques secondes de propagation peuvent être nécessaires
consented=0
for _ in 1 2 3 4 5 6; do
  if az ad app permission admin-consent --id "$ORG_ENTRA_CLIENT_ID" >/dev/null 2>&1; then consented=1; break; fi
  sleep 10
done
[ "$consented" = "1" ] || warn "Consentement administrateur non accordé : faites-le dans le portail Entra ID
   (Inscriptions d'applications › $APP_NAME › Autorisations de l'API › Accorder un consentement d'administrateur)."
warn "SÉCURITÉ : la permission Mail.Send permet d'envoyer au nom de toutes les boîtes du tenant. Limitez-la à
   $ORG_MAIL_SENDER (une seule fois, administrateur Exchange) :
   pwsh ./scripts/azure/exchange-restrict-mail.ps1 -AppId $ORG_ENTRA_CLIENT_ID -Mailbox $ORG_MAIL_SENDER"
warn "SAUVEGARDE QUOTIDIENNE : la permission Sites.Selected ne donne accès à aucun site tant que le droit d'écrire sur
   le site des documents n'a pas été accordé à l'application (une seule fois, administrateur SharePoint) :
   ./scripts/azure/sharepoint-backup-access.sh
   D'ici là, Administration › Sauvegarde affiche « Accès refusé » (docs/deploiement-azure.md, « Sauvegarde quotidienne dans SharePoint »)."

if [ "$ALREADY_CONFIGURED" = "1" ]; then
  info "Permissions mises à jour : les utilisateurs doivent se reconnecter pour en bénéficier"
  exit 0
fi

info "Génération d'un certificat client auto-signé (RSA 2048, validité 2 ans, à renouveler avant expiration)"
(
  umask 077
  openssl req -x509 -newkey rsa:2048 -nodes -sha256 -days 730 -subj "/CN=$APP_NAME" \
    -keyout "$CERT_DIR/key.pem" -out "$CERT_DIR/cert.pem" 2>/dev/null
) || fail "Échec de la génération du certificat avec openssl"

# Seul le certificat public est envoyé à Entra ID ; la clé privée n'est transmise qu'à l'application (secret Container Apps)
az ad app credential reset --id "$ORG_ENTRA_CLIENT_ID" --append --cert "@$CERT_DIR/cert.pem" \
  --display-name "gestion-association-$(date +%Y%m%d)" --years 2 --output none
info "Certificat déclaré dans Entra ID (empreinte SHA-1 : $(openssl x509 -in "$CERT_DIR/cert.pem" -noout -fingerprint -sha1 | cut -d= -f2 | tr -d :))"

ORG_ENTRA_CLIENT_CERTIFICATE="$(cat "$CERT_DIR/key.pem" "$CERT_DIR/cert.pem" | base64 | tr -d '\n')"

persist_var ORG_ENTRA_CLIENT_ID "$ORG_ENTRA_CLIENT_ID"
persist_var ORG_ENTRA_CLIENT_CERTIFICATE "$ORG_ENTRA_CLIENT_CERTIFICATE"
info "ORG_ENTRA_CLIENT_ID et ORG_ENTRA_CLIENT_CERTIFICATE enregistrés"

# Secrets clients d'une inscription existante réutilisée : inutiles, l'application ne s'authentifie que par certificat
OLD_SECRETS="$(az ad app credential list --id "$ORG_ENTRA_CLIENT_ID" --query "[].keyId" -o tsv 2>/dev/null || true)"
if [ -n "$OLD_SECRETS" ]; then
  warn "L'inscription contient $(printf '%s\n' "$OLD_SECRETS" | wc -l | tr -d ' ') secret(s) client inutile(s) : l'application ne s'authentifie que par certificat.
   Supprimez-les : az ad app credential delete --id $ORG_ENTRA_CLIENT_ID --key-id <keyId>
   (keyId : $(printf '%s' "$OLD_SECRETS" | tr '\n' ' '))"
fi
