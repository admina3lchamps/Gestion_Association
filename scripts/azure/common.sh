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

# Fichier de version (1.1.0) : lu pour l'étiquette de l'image, incrémenté après une mise en production réussie
ORG_VERSION_FILE="${ORG_VERSION_FILE:-$ORG_ROOT/VERSION}"

app_version() {
  local version
  version="$(tr -d '\r\n' < "$ORG_VERSION_FILE")" && [[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] \
    || fail "Fichier VERSION absent ou invalide (format attendu : 1.2.3)."
  printf '%s' "$version"
}

# Le numéro de version seul ne distingue pas deux branches. Même sur le même
# commit, une construction faite hors de main reste un essai.
source_image() {
  local commit branche etat
  commit="$(git -C "$ORG_ROOT" rev-parse --verify HEAD)" &&
    branche="$(git -C "$ORG_ROOT" branch --show-current)" &&
    etat="$(git -C "$ORG_ROOT" status --porcelain --untracked-files=normal)" \
    || fail "Source Git impossible à vérifier : travaillez depuis un clone du dépôt."
  [ "$branche" = main ] || commit+="-essai"
  [ -z "$etat" ] || commit+="-modif"
  printf '%s' "$commit"
}

exige_source_production() {
  local source version prefixe image="${1:-}"
  source="$(source_image)"
  version="$(app_version)"
  [[ "$source" != *-* ]] || fail "Production refusée : utilisez la branche main sans modification locale.
   Vérifiez git status, y compris VERSION, puis reconstruisez dans le dev avec ./scripts/azure/deploy.sh --dev."
  [ -n "$image" ] || return 0
  prefixe="${AZURE_CONTAINER_REGISTRY_ENDPOINT:?AZURE_CONTAINER_REGISTRY_ENDPOINT manquant}/gestion-association:v$version-"
  [[ "$image" = "$prefixe"* && "${image#"$prefixe"}" =~ ^[0-9]{8}-[0-9]{6}-$source$ ]] \
    || fail "Production refusée : l'image $image ne correspond pas au registre, à VERSION ($version) et au commit de main ($source).
   Reconstruisez et essayez ./scripts/azure/deploy.sh --dev avant de promouvoir."
}

# En mode Single, la dernière demande peut avoir échoué : le modèle de l'application
# contient alors l'image refusée. Lire les deux noms ensemble, puis la révision immuable.
lire_revisions() {
  local ligne mode
  ligne="$(az containerapp show --name "$1" --resource-group "$2" \
    --query '[[properties.latestRevisionName,properties.latestReadyRevisionName,properties.configuration.activeRevisionsMode]]' -o tsv)" \
    || { warn "Lecture des révisions de $1 impossible."; return 1; }
  read -r DEMANDEE PRETE mode <<< "$ligne"
  if [[ "$mode" != Single || "$DEMANDEE" != "$1--"?* || "$PRETE" != "$1--"?* ]]; then
    warn "Impossible d'identifier la révision prête de $1 en mode Single (mode : ${mode:-inconnu})."
    return 1
  fi
}

lire_revision() {
  local ligne
  ligne="$(az containerapp revision show --name "$1" --resource-group "$2" --revision "$3" \
    --query '[[properties.template.containers[0].image,properties.provisioningState,properties.runningState,properties.healthState]]' -o tsv)" \
    || { warn "Lecture de la révision $3 impossible."; return 1; }
  read -r IMAGE_REVISION PROVISION EXECUTION SANTE <<< "$ligne"
  if [[ "$IMAGE_REVISION" != */* || -z "$PROVISION" || -z "$SANTE" ]]; then
    warn "État incomplet pour la révision $3."
    return 1
  fi
}

revision_saine() {
  # Le dev peut être en veille (Stopped/None) jusqu'au premier appel HTTP.
  [[ "$PROVISION" = Provisioned && ( "$SANTE" = Healthy || "$SANTE" = None )
     && "$EXECUTION" != Failed && "$EXECUTION" != Degraded ]]
}

# Avant un provisionnement, l'application peut ne pas encore exister. Une erreur de
# lecture n'est pas une première installation : ne jamais remettre l'image provisoire.
image_du_service() {
  local app
  app="$(az containerapp list -g "$1" --query "[?tags.\"azd-service-name\"=='$2'].name" -o tsv)" || return 1
  [ -n "$app" ] || return 0
  [[ "$app" != *$'\n'* ]] || { warn "Plusieurs applications pour le service $2."; return 1; }
  lire_revisions "$app" "$1" && lire_revision "$app" "$1" "$PRETE" || return 1
  printf '%s' "$IMAGE_REVISION"
}

# Image de l'application construite par deploy.sh (étiquette « v… ») : elle contient les garde-fous du dev (aucun e-mail
# vers les membres). L'image provisoire d'Azure, ou toute autre image, ne les a pas.
image_a_garde_fous() {
  case "$1" in */gestion-association:v[0-9]*) return 0 ;; *) return 1 ;; esac
}

# Une application dont une opération est en cours (révision qui démarre, provisionnement précédent) refuse toute
# modification (« ContainerAppOperationInProgress ») : attend la fin de l'opération, dix minutes au plus.
# attend_operations <groupe de ressources> [application [--creation-possible]]
# Seul le provisionnement doit lister le groupe : toutes les applications ou une qui peut ne pas encore exister.
# Au retour en échec, ORG_APPS_OCCUPEES nomme les applications encore occupées.
attend_operations() {
  local rg="$1" app="${2:-}" essai etat
  for essai in $(seq 1 60); do
    ORG_APPS_OCCUPEES=""
    if [[ -n "$app" && "${3:-}" != --creation-possible ]]; then
      etat="$(az containerapp show --name "$app" --resource-group "$rg" --query properties.provisioningState -o tsv)" \
        || { warn "Impossible de vérifier les opérations en cours sur $app."; return 1; }
      case "$etat" in
        Succeeded|Failed|Canceled) return 0 ;;
        InProgress) ORG_APPS_OCCUPEES="$app" ;;
        *) warn "État de provisionnement inattendu pour $app : ${etat:-absent}."; return 1 ;;
      esac
    else
      ORG_APPS_OCCUPEES="$(az containerapp list -g "$rg" --query "[?properties.provisioningState=='InProgress'].name" -o tsv)" \
        || { ORG_APPS_OCCUPEES=""; warn "Impossible de vérifier les opérations en cours dans $rg."; return 1; }
      if [ -n "$app" ]; then
        ORG_APPS_OCCUPEES="$(printf '%s\n' "$ORG_APPS_OCCUPEES" | grep -xF -- "$app" || true)"
      fi
      ORG_APPS_OCCUPEES="$(printf '%s' "$ORG_APPS_OCCUPEES" | tr '\n' ' ')"
      ORG_APPS_OCCUPEES="${ORG_APPS_OCCUPEES% }"
      [ -z "$ORG_APPS_OCCUPEES" ] && return 0
    fi
    if (( essai == 1 || essai % 6 == 0 )); then
      info "Opération en cours sur $ORG_APPS_OCCUPEES : attente de sa fin ($essai/60)"
    fi
    sleep 10
  done
  return 1
}

# Message d'arrêt quand attend_operations échoue : operation_bloquee <groupe de ressources> <ce qui n'a pas été fait>
operation_bloquee() {
  [ -n "$ORG_APPS_OCCUPEES" ] || fail "État des opérations Azure inconnu. $2"
  fail "Une opération est toujours en cours sur $ORG_APPS_OCCUPEES (révision qui ne démarre pas, ou autre déploiement).
   $2 Relancez la commande quand elle sera terminée.
   État     : az containerapp show -n ${ORG_APPS_OCCUPEES%% *} -g $1 --query properties.provisioningState -o tsv
   Journaux : az containerapp logs show -n ${ORG_APPS_OCCUPEES%% *} -g $1 --follow"
}

# Une page de connexion ou la page provisoire d'Azure peut elle aussi répondre 200.
wait_for_health() {
  local uri="${1%/}" essais="${2:-12}" essai reponse
  for essai in $(seq 1 "$essais"); do
    if reponse="$(curl -sS --connect-timeout 4 --max-time 8 -w ' %{http_code}' "$uri/actuator/health")" \
       && [[ "${reponse//[[:space:]]/}" = '{"status":"UP"}200' ]]; then
      return 0
    fi
    if (( essai == 1 || essai % 6 == 0 )); then info "Attente de la sonde de santé sur $uri ($essai/$essais)"; fi
    if (( essai < essais )); then sleep 5; fi
  done
  warn "La sonde $uri/actuator/health n'a pas confirmé le démarrage."
  return 1
}

# Uniquement des motifs connus, jamais le journal brut : il peut contenir des données privées.
# Une console inaccessible ou une sonde transitoirement en échec ne prouve pas une panne.
erreur_demarrage() {
  local extrait
  command -v timeout >/dev/null || return 1
  extrait="$(timeout 12s az containerapp logs show -n "$1" -g "$2" --revision "$3" \
    --type console --tail 300 --format text 2>/dev/null \
    | grep -Eo 'Detected (applied migration not resolved locally|resolved migration not applied to database): [0-9.]+|Migration checksum mismatch for migration version [0-9.]+|Validate failed: Migrations have failed validation|APPLICATION FAILED TO START' \
    | sort -u)" || return 1
  [ -n "$extrait" ] || return 1
  warn "Erreur de démarrage de $3 :
$extrait"
  if [[ "$extrait" = *migration* ]]; then
    warn "Flyway : vérifiez les migrations de l'image et de la base. Ne réinitialisez pas la base."
  fi
}

# Après --no-wait, Azure peut encore annoncer la révision d'avant. Son 200 ne compte pas.
attend_revision() {
  local app="$1" rg="$2" uri="$3" cible="$4" image="$5" avant="$6"
  local essai fin=$((SECONDS + 600)) etat="création" vue=0
  for essai in $(seq 1 60); do
    lire_revisions "$app" "$rg" || return 1
    if [ "$DEMANDEE" = "$cible" ]; then
      vue=1
      lire_revision "$app" "$rg" "$cible" || return 1
      [ "$IMAGE_REVISION" = "$image" ] || { warn "Image inattendue sur $cible."; return 1; }
      etat="$PROVISION/$EXECUTION/$SANTE"
      if [[ "$PROVISION" = Failed || "$EXECUTION" = Failed ]]; then
        warn "Échec de la révision $cible ($etat)."
        erreur_demarrage "$app" "$rg" "$cible"
        return 1
      fi
      if [ "$PRETE" = "$cible" ] && revision_saine; then
        wait_for_health "$uri" || return 1
        lire_revisions "$app" "$rg" || return 1
        [[ "$DEMANDEE" = "$cible" && "$PRETE" = "$cible" ]] \
          || { warn "La révision a changé pendant le contrôle de santé."; return 1; }
        return 0
      fi
      if (( essai == 3 || essai % 6 == 0 )) && erreur_demarrage "$app" "$rg" "$cible"; then return 1; fi
    elif [[ "$DEMANDEE" != "$avant" || "$vue" = 1 ]]; then
      warn "Une autre mise à jour a pris le relais : $DEMANDEE au lieu de $cible."
      return 1
    fi
    if (( essai == 1 || essai % 3 == 0 )); then
      info "Attente de la révision $cible ($essai/60) : $etat ; dernière prête : $PRETE"
    fi
    if (( SECONDS >= fin )); then break; fi
    if (( essai < 60 )); then sleep 10; fi
  done
  warn "Délai dépassé pour $cible. La mise à jour peut encore aboutir."
  return 1
}

# Même vérification pour un déploiement, une promotion et un retour arrière.
# changer_image <application> <groupe> <adresse> <image> [révisions attendues avant l'écriture]
changer_image() {
  local app="$1" rg="$2" uri="$3" image="$4" initial="${5:-}"
  local suffixe cible retour="./scripts/azure/rollback.sh" secours
  lire_revisions "$app" "$rg" || return 1
  if [[ -n "$initial" && "$initial" != "$DEMANDEE/$PRETE" ]]; then
    warn "Les révisions ont changé depuis les contrôles. Rien n'a été modifié."
    return 1
  fi
  lire_revision "$app" "$rg" "$PRETE" || return 1
  [ "$app" != "${AZURE_CONTAINER_APP_DEV_NAME:-}" ] || retour+=" --dev"
  secours="$retour --list"
  if revision_saine && image_a_garde_fous "$IMAGE_REVISION"; then secours="$retour --image $IMAGE_REVISION"; fi
  suffixe="r$(date -u +%Y%m%d%H%M%S)-$RANDOM"
  cible="$app--$suffixe"
  info "Avant la bascule : $PRETE, image $IMAGE_REVISION
   Retour si nécessaire : $secours
   Nouvelle révision : $cible"
  if az containerapp update --name "$app" --resource-group "$rg" --image "$image" \
       --revision-suffix "$suffixe" --no-wait --output none \
     && attend_revision "$app" "$rg" "$uri" "$cible" "$image" "$DEMANDEE"; then
    info "Révision prête et sonde de santé validée : $cible"
    return 0
  fi
  warn "Mise à jour non confirmée. Si l'ancienne révision répond encore, conservez-la.
   Vérification sans modification : $retour --list
   Journaux : az containerapp logs show -n $app -g $rg --revision $cible --type console --tail 300 --format text"
  return 1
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
