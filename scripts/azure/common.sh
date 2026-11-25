#!/usr/bin/env bash
# Fonctions partagées par les scripts de déploiement Azure.
#  - Mode azd (variable ORG_USE_AZD=1) : les valeurs sont enregistrées avec « azd env set ».
#  - Mode Azure CLI : les valeurs sont enregistrées dans le fichier .env.azure (ORG_ENV_FILE).
# Les réglages de l'installation s'appellent ORG_X (liste commentée : .env.azure.example).

if [ -z "${BASH_VERSINFO:-}" ] || [ "${BASH_VERSINFO[0]}" -lt 4 ]; then
  echo "✖ Ces scripts demandent bash 4 ou plus récent (version actuelle : ${BASH_VERSION:-inconnue})" >&2
  exit 1
fi

ORG_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ORG_ENV_FILE="${ORG_ENV_FILE:-$ORG_ROOT/.env.azure}"

info()  { printf '\033[1;34m▶ %s\033[0m\n' "$*"; }
warn()  { printf '\033[1;33m⚠ %s\033[0m\n' "$*" >&2; }
fail()  { printf '\033[1;31m✖ %s\033[0m\n' "$*" >&2; exit 1; }

# Enregistre une variable de déploiement (azd ou fichier .env.azure) et l'exporte pour la suite du script.
# Dans le fichier, la ligne de cette variable est remplacée ; les autres lignes ne sont pas touchées.
persist_var() {
  local key="$1" value="$2"
  export "$key=$value"
  if [ "${ORG_USE_AZD:-0}" = "1" ]; then
    azd env set "$key" "$value" >/dev/null
  else
    [ -f "$ORG_ENV_FILE" ] || touch "$ORG_ENV_FILE"
    local tmp
    tmp="$(mktemp)"
    grep -v "^${key}=" "$ORG_ENV_FILE" > "$tmp" || true
    # Valeur entre apostrophes : supporte espaces et caractères spéciaux
    printf "%s='%s'\n" "$key" "${value//\'/\'\\\'\'}" >> "$tmp"
    mv "$tmp" "$ORG_ENV_FILE"
    chmod 600 "$ORG_ENV_FILE"
  fi
}

# Charge le fichier .env.azure (mode Azure CLI)
load_env_file() {
  [ -f "$ORG_ENV_FILE" ] || fail "Fichier $ORG_ENV_FILE introuvable : copiez .env.azure.example en .env.azure et complétez-le."
  set -a
  # shellcheck disable=SC1090
  . "$ORG_ENV_FILE"
  set +a
}

# Réglages propres à chaque installation : aucun n'a de valeur par défaut, ni dans les scripts, ni dans les gabarits
# Bicep, ni dans l'application. Vérifiés avant le premier appel à Azure par les commandes qui provisionnent
# (deploy.sh sans option, --infra, --infra-dev) et par entra-app.sh ; toutes les variables manquantes sont nommées.
# ORG_SHAREPOINT_SITE n'en fait pas partie : vide, l'onglet Documents et la sauvegarde SharePoint sont désactivés.
exige_reglages_installation() {
  local manquantes=() ou=".env.azure"
  [ "${ORG_USE_AZD:-0}" = "1" ] && ou="l'environnement azd (azd env set NOM valeur)"
  [ -n "${ORG_ENTRA_TENANT_ID:-}" ] || manquantes+=("ORG_ENTRA_TENANT_ID : identifiant (GUID) de votre tenant Microsoft 365 (exemple : 00000000-0000-0000-0000-000000000000)")
  [ -n "${ORG_TENANT_DOMAIN:-}" ] || manquantes+=("ORG_TENANT_DOMAIN : domaine de votre tenant Microsoft 365 (exemple : association.example)")
  [ -n "${ORG_MEMBERS_GROUP:-}" ] || manquantes+=("ORG_MEMBERS_GROUP : groupe Microsoft 365 des membres, qui donne accès à l'application (exemple : membres@association.example)")
  [ -n "${ORG_BUREAU_GROUP:-}" ] || manquantes+=("ORG_BUREAU_GROUP : groupe Microsoft 365 du bureau (exemple : bureau@association.example)")
  [ -n "${ORG_ADMINS:-}" ] || manquantes+=("ORG_ADMINS : administrateurs, identifiants ou groupes séparés par des virgules (exemple : admin@association.example)")
  [ -n "${ORG_MAIL_SENDER:-}" ] || manquantes+=("ORG_MAIL_SENDER : boîte expéditrice des e-mails de l'application (exemple : contact@association.example)")
  [ "${#manquantes[@]}" = "0" ] && return 0
  fail "Réglage obligatoire manquant dans $ou — propre à votre association, il n'a pas de valeur par défaut :
$(printf '   - %s\n' "${manquantes[@]}")
   Renseignez-le puis relancez la commande. Rien n'a été modifié sur Azure."
}

require_az_login() {
  command -v az >/dev/null || fail "Azure CLI (az) n'est pas installé : https://aka.ms/installazurecli"
  az account show >/dev/null 2>&1 || fail "Connectez-vous d'abord : az login${ORG_TENANT_DOMAIN:+ --tenant $ORG_TENANT_DOMAIN}"
}

# Les commandes « az ad » agissent sur le tenant du compte connecté : il doit s'agir du tenant Microsoft 365
require_entra_tenant() {
  local expected="${ORG_ENTRA_TENANT_ID:-}" current
  [ -n "$expected" ] || fail "ORG_ENTRA_TENANT_ID manquant : indiquez l'identifiant (GUID) de votre tenant Microsoft 365"
  current="$(az account show --query tenantId -o tsv)"
  if [ "$current" != "$expected" ]; then
    fail "Azure CLI est connecté au tenant $current au lieu du tenant Microsoft 365 $expected.
   Exécutez : az login --tenant $expected   (ajoutez --allow-no-subscriptions si ce tenant n'a pas d'abonnement)"
  fi
}

# Fichier de version (0.1.53) : lu pour l'étiquette de l'image, incrémenté après une mise en production réussie
ORG_VERSION_FILE="${ORG_VERSION_FILE:-$ORG_ROOT/VERSION}"

app_version() {
  local version
  version="$(tr -d '[:space:]' < "$ORG_VERSION_FILE" 2>/dev/null || true)"
  printf '%s' "${version:-0.1.0}"
}

# Étiquette d'une image construite : v<version>-<date>-<heure>-<commit>, suivie de « -modif » si l'arbre de travail
# contient des modifications non commitées. Elle dit ce que contient l'image (rollback.sh l'affiche).
image_tag() {
  local commit suffix=""
  commit="$(git -C "$ORG_ROOT" rev-parse --short=7 HEAD 2>/dev/null || true)"
  [ -n "$commit" ] || commit="0000000"
  [ -z "$(git -C "$ORG_ROOT" status --porcelain 2>/dev/null)" ] || suffix="-modif"
  printf 'v%s-%s-%s%s' "$(app_version)" "$(date +%Y%m%d-%H%M%S)" "$commit" "$suffix"
}

# Image en place dans une application : image_of <application> <groupe de ressources>
image_of() {
  az containerapp show --name "$1" --resource-group "$2" --query "properties.template.containers[0].image" -o tsv
}

# Image de l'application construite par deploy.sh (étiquette « v… ») : elle contient les garde-fous du dev (aucun e-mail
# vers les membres). L'image provisoire d'Azure, ou toute autre image, ne les a pas.
image_a_garde_fous() {
  case "$1" in */gestion-association:v[0-9]*) return 0 ;; *) return 1 ;; esac
}

# Une application dont une opération est en cours (révision qui démarre, provisionnement précédent) refuse toute
# modification (« ContainerAppOperationInProgress ») : attend la fin de l'opération, dix minutes au plus.
# attend_operations <groupe de ressources> [application]   (sans application : toutes celles du groupe)
# Au retour en échec, ORG_APPS_OCCUPEES nomme les applications encore occupées.
attend_operations() {
  local rg="$1" app="${2:-}" annonce=0
  for _ in $(seq 1 60); do
    ORG_APPS_OCCUPEES="$(az containerapp list -g "$rg" --query "[?properties.provisioningState=='InProgress'].name" -o tsv 2>/dev/null || true)"
    if [ -n "$app" ]; then
      ORG_APPS_OCCUPEES="$(printf '%s\n' "$ORG_APPS_OCCUPEES" | grep -xF -- "$app" || true)"
    fi
    ORG_APPS_OCCUPEES="$(printf '%s' "$ORG_APPS_OCCUPEES" | tr '\n' ' ')"
    ORG_APPS_OCCUPEES="${ORG_APPS_OCCUPEES% }"
    [ -z "$ORG_APPS_OCCUPEES" ] && return 0
    if [ "$annonce" = "0" ]; then
      info "Opération en cours sur $ORG_APPS_OCCUPEES : attente de sa fin (dix minutes au plus)"
      annonce=1
    fi
    sleep 10
  done
  return 1
}

# Message d'arrêt quand attend_operations échoue : operation_bloquee <groupe de ressources> <ce qui n'a pas été fait>
operation_bloquee() {
  fail "Une opération est toujours en cours sur $ORG_APPS_OCCUPEES (révision qui ne démarre pas, ou autre déploiement).
   $2 Relancez la commande quand elle sera terminée.
   État     : az containerapp show -n ${ORG_APPS_OCCUPEES%% *} -g $1 --query properties.provisioningState -o tsv
   Journaux : az containerapp logs show -n ${ORG_APPS_OCCUPEES%% *} -g $1 --follow"
}

# L'ancienne révision répond encore pendant le démarrage de la nouvelle : attend que la nouvelle soit prête.
# wait_for_revision <application> <groupe de ressources>
wait_for_revision() {
  local app="$1" rg="$2" revision
  revision="$(az containerapp show --name "$app" --resource-group "$rg" --query properties.latestRevisionName -o tsv)"
  info "Attente de la révision $revision de $app"
  for _ in $(seq 1 60); do
    if [ "$(az containerapp show --name "$app" --resource-group "$rg" --query properties.latestReadyRevisionName -o tsv)" = "$revision" ]; then
      return 0
    fi
    sleep 10
  done
  warn "La révision $revision n'est pas encore prête. Journaux : az containerapp logs show -n $app -g $rg --revision $revision --follow"
  return 1
}

# Attend que l'application réponde : wait_for_health <adresse>
wait_for_health() {
  local uri="$1"
  for _ in $(seq 1 60); do
    if [ "$(curl -s -o /dev/null -w '%{http_code}' "$uri/actuator/health")" = "200" ]; then
      return 0
    fi
    sleep 10
  done
  return 1
}

# La dernière révision de l'application a-t-elle démarré ? revision_prete <application> <groupe de ressources>
revision_prete() {
  local derniere
  derniere="$(az containerapp show --name "$1" --resource-group "$2" --query properties.latestRevisionName -o tsv)"
  [ -n "$derniere" ] && [ "$(az containerapp show --name "$1" --resource-group "$2" --query properties.latestReadyRevisionName -o tsv)" = "$derniere" ]
}

# Révision prête puis application qui répond : wait_for_app <application> <groupe de ressources> <adresse>
# Les deux sont exigés : tant que la nouvelle révision n'a pas démarré, c'est l'ancienne qui répond.
wait_for_app() {
  wait_for_revision "$1" "$2" && wait_for_health "$3"
}

# Confirmation avant une action sensible : confirme <question> ; « oui » attendu (sauf si ORG_YES=1)
confirme() {
  [ "${ORG_YES:-0}" = "1" ] && return 0
  local reponse=""
  printf '%s (oui / non) : ' "$1"
  read -r reponse || true
  [ "$reponse" = "oui" ]
}

# Le dev ne peut pas désigner la production. Un .env.azure où l'application ou l'adresse de dev sont celles de la
# production (ligne recopiée, fichier reconstitué à la main) ferait déployer dans la production, y revenir en arrière ou
# l'arrêter par une commande destinée au dev : refus avant tout appel à Azure. Les noms de ressources Azure et les noms
# d'hôtes ne distinguent pas les majuscules.
exige_dev_distinct() {
  local app="${AZURE_CONTAINER_APP_DEV_NAME:-}" prod="${AZURE_CONTAINER_APP_NAME:-}" uri="${DEV_WEB_URI:-}" prod_uri="${WEB_URI:-}"
  uri="${uri%/}"; prod_uri="${prod_uri%/}"
  if [ -n "$app" ] && [ "${app,,}" = "${prod,,}" ]; then
    fail "Refus : dans .env.azure, AZURE_CONTAINER_APP_DEV_NAME désigne l'application de PRODUCTION ($app).
   Cette commande modifierait la production. Corrigez la ligne (ou retirez-la, puis ./scripts/azure/deploy.sh --infra
   la réécrit) ; rien n'a été modifié."
  fi
  if [ -n "$uri" ] && [ "${uri,,}" = "${prod_uri,,}" ]; then
    fail "Refus : dans .env.azure, DEV_WEB_URI est l'adresse de la PRODUCTION ($uri).
   Corrigez la ligne (ou retirez-la, puis ./scripts/azure/deploy.sh --infra la réécrit) ; rien n'a été modifié."
  fi
}
