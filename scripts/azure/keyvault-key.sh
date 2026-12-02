#!/usr/bin/env bash
# Clé de chiffrement des mots de passe « Administratif » dans Azure Key Vault (secret admin-passwords-key).
#
# - Crée le secret UNE SEULE FOIS, avec une clé aléatoire de 256 bits, s'il n'existe pas encore. Un secret existant
#   n'est jamais remplacé : sans la clé d'origine, les mots de passe déjà enregistrés seraient perdus.
#   Si la vérification échoue sans établir que le secret est absent (erreur passagère), le script s'arrête sans rien créer.
# - Le secret est créé par le plan de contrôle Azure (droits « Propriétaire » ou « Contributeur » sur le groupe de
#   ressources) : la personne qui déploie n'a pas besoin de droits de lecture des secrets du coffre.
# - L'application ne fait que LIRE la clé (rôle « Key Vault Secrets User », infra/resources.bicep). Ce script ne lit ni
#   ne modifie l'identité managée et ses rôles.
#
# Usage : keyvault-key.sh [groupe de ressources] [nom du coffre] [nom du secret]
# Nom du secret : « admin-passwords-key » par défaut ; « admin-passwords-key-dev » pour l'environnement de
# développement, qui a sa propre clé (docs/deploiement-azure.md, « Environnement de développement »).
# Sans argument (hook postprovision d'azd), les valeurs viennent des variables AZURE_RESOURCE_GROUP et
# AZURE_KEY_VAULT_NAME. Appelé par deploy.sh après le provisionnement.
set -euo pipefail
. "$(dirname "$0")/common.sh"

RG="${1:-${AZURE_RESOURCE_GROUP:-}}"
VAULT="${2:-${AZURE_KEY_VAULT_NAME:-}}"
SECRET_NAME="${3:-admin-passwords-key}"
[ -n "$RG" ] && [ -n "$VAULT" ] || fail "Usage : keyvault-key.sh <groupe de ressources> <coffre> [secret]"

VAULT_ID="$(az keyvault show --name "$VAULT" --resource-group "$RG" --query id -o tsv)"
SECRET_ID="$VAULT_ID/secrets/$SECRET_NAME"

# Le secret n'est créé que si son absence est CERTAINE : Azure répond « introuvable » (code 3 d'Azure CLI, ou erreur
# ResourceNotFound / SecretNotFound). Tout autre échec de la vérification (limitation de débit, coupure réseau, jeton
# expiré) arrête le script : pris pour une absence, il ferait remplacer la clé existante.
ERREUR="$(az resource show --ids "$SECRET_ID" --api-version 2023-07-01 --output none 2>&1)" && LECTURE=0 || LECTURE=$?
if [ "$LECTURE" = "0" ]; then
  info "Clé de chiffrement des mots de passe : secret $SECRET_NAME déjà présent dans $VAULT (conservé)"
elif [ "$LECTURE" != "3" ] && ! printf '%s' "$ERREUR" | grep -qwE 'ResourceNotFound|SecretNotFound'; then
  fail "Vérification de la clé de chiffrement impossible (secret $SECRET_NAME du coffre $VAULT) : aucune clé n'a été créée
   ni remplacée. Relancez la commande. Message d'Azure : ${ERREUR:-aucun (code $LECTURE)}"
else
  info "Création de la clé de chiffrement des mots de passe (secret $SECRET_NAME du coffre $VAULT)"
  # Corps de la requête dans un fichier temporaire lisible par vous seul (la clé n'apparaît pas dans la ligne de commande)
  BODY="$(umask 077 && mktemp)"
  trap 'rm -f "$BODY"' EXIT
  printf '{"properties":{"value":"%s","contentType":"AES-256 key (base64)"}}' "$(openssl rand -base64 32)" > "$BODY"
  az rest --method put --url "https://management.azure.com${SECRET_ID}?api-version=2023-07-01" \
    --body "@$BODY" --output none
  rm -f "$BODY"
fi

