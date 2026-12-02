#!/usr/bin/env bash
# Retour à la version précédente de l'application sur Azure (docs/deploiement-azure.md, « Revenir à la version
# précédente »).
#
#   ./scripts/azure/rollback.sh                  production : redéploie l'image de la version précédente
#   ./scripts/azure/rollback.sh --dev            même chose pour l'application de développement
#   ./scripts/azure/rollback.sh --image <image>  redéploie l'image indiquée (une de celles listées)
#   --yes                                        sans demande de confirmation
#
# Le script liste les dernières versions déployées (date et image : l'étiquette donne la version et le commit), puis
# remet en service l'image de la version précédente et attend que l'application réponde.
# La BASE N'EST PAS MODIFIÉE : une migration appliquée par la version retirée reste en place, et l'ancienne version
# démarre quand même tant que cette migration n'a fait qu'ajouter (règle des migrations de docs/deploiement-azure.md).
# Les données saisies entre-temps sont conservées. Restaurer la base est une opération manuelle distincte, décrite dans
# docs/deploiement-azure.md.
#
# Prérequis : az login, fichier .env.azure renseigné par un déploiement précédent.
set -euo pipefail
. "$(dirname "$0")/common.sh"

usage() {
  sed -n '2,7p' "$0" | sed 's/^# \{0,1\}//'
}

DEV=0
WANTED=""
while [ $# -gt 0 ]; do
  case "$1" in
    --dev) DEV=1 ;;
    --yes) export ORG_YES=1 ;;
    --image)
      [ $# -ge 2 ] || { usage >&2; exit 2; }
      WANTED="$2"; shift ;;
    -h|--help) usage; exit 0 ;;
    *) printf 'Option inconnue : %s\n\n' "$1" >&2; usage >&2; exit 2 ;;
  esac
  shift
done

load_env_file
RG="${AZURE_RESOURCE_GROUP:-}"
if [ "$DEV" = "1" ]; then
  APP="${AZURE_CONTAINER_APP_DEV_NAME:-}"; URI="${DEV_WEB_URI:-}"; LABEL="application de DÉVELOPPEMENT"
else
  APP="${AZURE_CONTAINER_APP_NAME:-}"; URI="${WEB_URI:-}"; LABEL="application de PRODUCTION"
fi
if [ -z "$RG" ] || [ -z "$APP" ] || [ -z "$URI" ]; then
  fail "Application inconnue dans .env.azure$([ "$DEV" = "1" ] && echo " : l'environnement de développement n'existe pas (deploy.sh --infra avec ORG_DEV_ENABLED=true)")"
fi
[ "$DEV" = "0" ] || exige_dev_distinct
require_az_login

CURRENT="$(image_of "$APP" "$RG")"
# Révisions de la plus ancienne à la plus récente : « date<TAB>image »
REVISIONS="$(az containerapp revision list --name "$APP" --resource-group "$RG" --all \
  --query "sort_by([], &properties.createdTime)[].[properties.createdTime, properties.template.containers[0].image]" -o tsv)"

info "Versions déployées sur $APP ($LABEL), de la plus ancienne à la plus récente :"
printf '%s\n' "$REVISIONS" | while IFS=$'\t' read -r created image; do
  [ -n "$image" ] || continue
  mark="  "
  [ "$image" = "$CURRENT" ] && mark="→ "
  printf '   %s%s  %s\n' "$mark" "${created%%.*}" "$image"
done
info "En service : $CURRENT"

if [ -n "$WANTED" ]; then
  printf '%s\n' "$REVISIONS" | cut -f2 | grep -qxF -- "$WANTED" \
    || fail "L'image $WANTED ne figure pas parmi les versions déployées sur $APP"
  [ "$WANTED" != "$CURRENT" ] || fail "L'image $WANTED est déjà en service"
  TARGET="$WANTED"
else
  # Version précédente : la révision la plus récente dont l'image diffère de celle en service
  TARGET="$(printf '%s\n' "$REVISIONS" | cut -f2 | grep -vxF -- "$CURRENT" | grep . | tail -n 1 || true)"
  [ -n "$TARGET" ] || fail "Il n'y a aucune version précédente à remettre en service sur $APP"
fi
case "$TARGET" in *containerapps-helloworld*) fail "La version précédente est l'image provisoire d'Azure : rien à remettre en service" ;; esac

warn "Retour de l'$LABEL à : $TARGET
   La base n'est pas modifiée : les données saisies depuis restent en place."
confirme "Remettre cette version en service ?" || fail "Retour arrière abandonné : rien n'a été modifié"

attend_operations "$RG" "$APP" || operation_bloquee "$RG" "Rien n'a été modifié."
az containerapp update --name "$APP" --resource-group "$RG" --image "$TARGET" --output none
if wait_for_app "$APP" "$RG" "$URI"; then
  info "Version remise en service : $URI"
  info "Le fichier VERSION n'est pas modifié."
  exit 0
fi
warn "L'application ne répond pas encore. Journaux : az containerapp logs show -n $APP -g $RG --follow"
exit 1
