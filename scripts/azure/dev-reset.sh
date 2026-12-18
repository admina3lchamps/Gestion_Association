#!/usr/bin/env bash
# Remet à zéro la base de l'environnement de DÉVELOPPEMENT (docs/deploiement-azure.md, « Environnement de
# développement ») : la base de dev est supprimée puis recréée vide, et l'application de dev la reconstruit à son
# démarrage (schéma, et données d'exemple sauf si ORG_START_EMPTY=true, comme une installation neuve). Tout le contenu
# de la base de dev est perdu.
#
#   ./scripts/azure/dev-reset.sh [--yes]
#
# Garde-fous : le script n'agit que sur une base dont le nom se termine par « _dev » et diffère de la base de
# production ; il ne nomme jamais l'application ni la base de production. Si le groupe de ressources porte un verrou
# « CanNotDelete », il ne le lève pas lui-même (ce verrou protège aussi la production) : il s'arrête et indique les
# commandes à lancer.
#
# Prérequis : az login, environnement de développement créé (deploy.sh --infra avec ORG_DEV_ENABLED=true).
set -euo pipefail
. "$(dirname "$0")/common.sh"

while [ $# -gt 0 ]; do
  case "$1" in
    --yes) export ORG_YES=1 ;;
    -h|--help) sed -n '2,5p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) printf 'Option inconnue : %s\n' "$1" >&2; exit 2 ;;
  esac
  shift
done

load_env_file
RG="${AZURE_RESOURCE_GROUP:-}"
SERVER="${POSTGRES_SERVER_NAME:-}"
DATABASE="${POSTGRES_DATABASE_DEV:-}"
APP="${AZURE_CONTAINER_APP_DEV_NAME:-}"
URI="${DEV_WEB_URI:-}"
if [ -z "$RG" ] || [ -z "$SERVER" ] || [ -z "$DATABASE" ] || [ -z "$APP" ] || [ -z "$URI" ]; then
  fail "L'environnement de développement n'existe pas (ou .env.azure est incomplet) : ORG_DEV_ENABLED=true puis ./scripts/azure/deploy.sh --infra"
fi
case "$DATABASE" in
  *_dev) ;;
  *) fail "Refus : « $DATABASE » n'est pas une base de développement (son nom doit se terminer par _dev)" ;;
esac
[ "$DATABASE" != "${POSTGRES_DATABASE:-}" ] || fail "Refus : « $DATABASE » est la base de production"
exige_dev_distinct
require_az_login

LOCKS="$(az lock list --resource-group "$RG" --query "[?level=='CanNotDelete'].name" -o tsv 2>/dev/null | tr '\n' ' ')"
LOCKS="${LOCKS% }"
if [ -n "$LOCKS" ]; then
  fail "Le groupe de ressources $RG porte un verrou contre les suppressions ($LOCKS), qui protège aussi la production.
   Ce script ne le lève pas. Pour remettre le dev à zéro, lancez vous-même, dans l'ordre :
     az lock delete --name ${LOCKS%% *} --resource-group $RG
     ./scripts/azure/dev-reset.sh
     az lock create --name ${LOCKS%% *} --resource-group $RG --lock-type CanNotDelete"
fi

warn "La base de DÉVELOPPEMENT « $DATABASE » (serveur $SERVER) va être supprimée puis recréée vide.
   Tout son contenu sera perdu. La base de production n'est pas concernée."
confirme "Remettre à zéro la base de développement ?" || fail "Remise à zéro abandonnée : rien n'a été modifié"

# Selon la version d'Azure CLI, le nom de la base se donne par --name ou --database-name.
# Vérifier les deux commandes avant l'arrêt : ne pas découvrir une incompatibilité après la suppression.
option_base() {
  local aide option
  aide="$(az postgres flexible-server db "$1" --help 2>&1)" || fail "Aide de « db $1 » illisible : $aide"
  option="$(awk '$1 == "--name" || $1 == "--database-name" { print $1; exit }' <<< "$aide")"
  [ -n "$option" ] || fail "Option de nom de base inconnue pour « db $1 ». Rien n'a été modifié."
  echo "$option"
}
OPTION_CREATION="$(option_base create)"
OPTION_SUPPRESSION="$(option_base delete)"

# L'API 2025-07-01 expose runningStatus indépendamment de la version de l'extension containerapp installée.
APP_ID="$(az containerapp show --name "$APP" --resource-group "$RG" --query id -o tsv)"
[ -n "$APP_ID" ] || fail "Application de dev $APP introuvable dans $RG"
ACTION_URL="https://management.azure.com${APP_ID}"
API_VERSION="api-version=2025-07-01"
RELANCE_MANUELLE="Relance impossible. Une fois l'opération terminée, lancez : az rest --method post --url \"$ACTION_URL/start?$API_VERSION\""
BASE_TOUCHEE=0
etat_application() {
  az rest --method get --url "$ACTION_URL?$API_VERSION" --query properties.runningStatus -o tsv \
    || fail "Lecture de l'état de l'application de dev impossible."
}
# L'état Stopped peut précéder la fin de l'opération Azure. Si le conflit persiste malgré
# l'attente, réessayer seulement la relance, jamais la suppression de la base.
relance() {
  local essai erreur
  attend_operations "$RG" "$APP" || return 1
  for essai in 1 2 3; do
    if erreur="$(az rest --method post --url "$ACTION_URL/start?$API_VERSION" --output none 2>&1)"; then
      return 0
    fi
    [[ "$erreur" = *ContainerAppOperationInProgress* && "$essai" != 3 ]] || break
    info "Arrêt encore en cours sur $APP : nouvelle tentative de relance dans dix secondes"
    sleep 10
  done
  warn "$erreur"
  return 1
}
a_la_sortie() {
  local code=$?
  warn "Remise à zéro interrompue : relance de l'application de dev"
  relance || warn "$RELANCE_MANUELLE"
  if [ "$BASE_TOUCHEE" = "1" ]; then
    warn "La base $DATABASE peut être absente ou incomplète : relancez ./scripts/azure/dev-reset.sh"
  else
    warn "La base $DATABASE n'a pas été modifiée."
  fi
  exit "$code"
}

attend_operations "$RG" "$APP" || operation_bloquee "$RG" "La base de dev n'a pas été modifiée."
ETAT="$(etat_application)"
[[ "$ETAT" = Running || "$ETAT" = Stopped ]] || fail "État de $APP : ${ETAT:-inconnu}. La base n'a pas été modifiée."
# Une interruption peut survenir après l'envoi de la demande d'arrêt mais avant la réponse.
trap a_la_sortie EXIT
if [ "$ETAT" = "Stopped" ]; then
  info "Application de dev déjà arrêtée"
else
  info "Arrêt de l'application de dev"
  az rest --method post --url "$ACTION_URL/stop?$API_VERSION" --output none
  for _ in $(seq 1 18); do
    sleep 10
    ETAT="$(etat_application)"
    [ "$ETAT" = "Stopped" ] && break
  done
  [ "$ETAT" = "Stopped" ] || fail "Arrêt de $APP non confirmé après trois minutes."
fi

info "Suppression puis création de la base $DATABASE"
# La base peut déjà manquer (remise à zéro précédente interrompue). Sa présence se lit dans la liste des bases du
# serveur : une lecture en échec arrête tout — prise pour une absence, elle laisserait la base en place sans le dire.
PRESENTE="$(az postgres flexible-server db list --resource-group "$RG" --server-name "$SERVER" --query "[?name=='$DATABASE'].name" -o tsv)" \
  || fail "Lecture des bases du serveur $SERVER impossible."
[ -z "$PRESENTE" ] || [ "$PRESENTE" = "$DATABASE" ] || fail "Réponse inattendue pour la base $DATABASE."
BASE_TOUCHEE=1
if [ -n "$PRESENTE" ]; then
  az postgres flexible-server db delete --resource-group "$RG" --server-name "$SERVER" "$OPTION_SUPPRESSION" "$DATABASE" --yes --output none
fi
az postgres flexible-server db create --resource-group "$RG" --server-name "$SERVER" "$OPTION_CREATION" "$DATABASE" \
  --charset UTF8 --collation en_US.utf8 --output none

trap - EXIT
info "Redémarrage de l'application de dev : elle recrée le schéma et, sauf si ORG_START_EMPTY=true, les données d'exemple"
relance || fail "$RELANCE_MANUELLE"
if wait_for_health "$URI" 120; then
  info "Environnement de développement remis à zéro : $URI"
  exit 0
fi
warn "L'application de dev ne répond pas encore. Journaux : az containerapp logs show -n $APP -g $RG --follow"
exit 1
