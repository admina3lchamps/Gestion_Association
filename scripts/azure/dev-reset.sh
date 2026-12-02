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

# L'application de dev est arrêtée le temps de l'opération (une base utilisée ne peut pas être supprimée), par les
# actions Stop / Start de l'application, indépendantes du mode de révision. Elle est relancée quoi qu'il arrive.
APP_ID="$(az containerapp show --name "$APP" --resource-group "$RG" --query id -o tsv)"
[ -n "$APP_ID" ] || fail "Application de dev $APP introuvable dans $RG"
ACTION_URL="https://management.azure.com${APP_ID}"
API_VERSION="api-version=2024-03-01"
ARRETEE=0
relance() {
  az rest --method post --url "$ACTION_URL/start?$API_VERSION" --output none
}
a_la_sortie() {
  local code=$?
  if [ "$ARRETEE" = "1" ]; then
    ARRETEE=0
    warn "Remise à zéro interrompue : relance de l'application de dev"
    relance || warn "Relance impossible. À lancer vous-même : az rest --method post --url \"$ACTION_URL/start?$API_VERSION\""
    warn "La base $DATABASE peut être absente ou incomplète : relancez ./scripts/azure/dev-reset.sh
   La production n'est pas concernée."
  fi
  exit "$code"
}
trap a_la_sortie EXIT

info "Arrêt de l'application de dev"
ARRETEE=1
az rest --method post --url "$ACTION_URL/stop?$API_VERSION" --output none
for _ in $(seq 1 18); do
  [ "$(az containerapp show --name "$APP" --resource-group "$RG" --query properties.runningStatus -o tsv 2>/dev/null || true)" = "Stopped" ] && break
  sleep 10
done

info "Suppression puis création de la base $DATABASE"
# La base peut déjà manquer (remise à zéro précédente interrompue)
if az postgres flexible-server db show --resource-group "$RG" --server-name "$SERVER" --database-name "$DATABASE" --output none 2>/dev/null; then
  az postgres flexible-server db delete --resource-group "$RG" --server-name "$SERVER" --database-name "$DATABASE" --yes --output none
fi
az postgres flexible-server db create --resource-group "$RG" --server-name "$SERVER" --database-name "$DATABASE" \
  --charset UTF8 --collation en_US.utf8 --output none

info "Redémarrage de l'application de dev : elle recrée le schéma et, sauf si ORG_START_EMPTY=true, les données d'exemple"
relance
ARRETEE=0
if wait_for_health "$URI"; then
  info "Environnement de développement remis à zéro : $URI"
  exit 0
fi
warn "L'application de dev ne répond pas encore. Journaux : az containerapp logs show -n $APP -g $RG --follow"
exit 1
