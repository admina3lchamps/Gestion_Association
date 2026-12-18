#!/usr/bin/env bash
# Retour à la version précédente de l'application sur Azure (docs/deploiement-azure.md, « Revenir à la version
# précédente »).
#
#   ./scripts/azure/rollback.sh                  production : redéploie l'image de la version précédente
#   ./scripts/azure/rollback.sh --dev            même chose pour l'application de développement
#   ./scripts/azure/rollback.sh --list           montre les révisions et le retour proposé, sans écriture
#   ./scripts/azure/rollback.sh --image <image>  choisit une des images admissibles de la liste
#   --yes                                        sans demande de confirmation
#
# La liste comprend aussi les échecs. Seule une image déjà mise en service est proposée.
# La BASE N'EST PAS MODIFIÉE : une migration appliquée par la version retirée reste en place, et l'ancienne version
# démarre quand même tant que cette migration n'a fait qu'ajouter (règle des migrations de docs/deploiement-azure.md).
# Les données saisies entre-temps sont conservées. Restaurer la base est une opération manuelle distincte, décrite dans
# docs/deploiement-azure.md.
#
# Prérequis : az login, fichier .env.azure renseigné par un déploiement précédent.
set -euo pipefail
. "$(dirname "$0")/common.sh"

usage() {
  sed -n '2,8p' "$0" | sed 's/^# \{0,1\}//'
}

DEV=0
LIST=0
WANTED=""
while [ $# -gt 0 ]; do
  case "$1" in
    --dev) DEV=1 ;;
    --list) LIST=1 ;;
    --yes) export ORG_YES=1 ;;
    --image)
      [ $# -ge 2 ] && [ -n "$2" ] && [ -z "$WANTED" ] || { usage >&2; exit 2; }
      WANTED="$2"; shift ;;
    -h|--help) usage; exit 0 ;;
    *) printf 'Option inconnue : %s\n\n' "$1" >&2; usage >&2; exit 2 ;;
  esac
  shift
done
if [ "$LIST" = 1 ] && [ -n "$WANTED" ]; then usage >&2; exit 2; fi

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

lire_revisions "$APP" "$RG"
lire_revision "$APP" "$RG" "$PRETE"
CURRENT="$IMAGE_REVISION"
INITIAL="$DEMANDEE/$PRETE"
info "$LABEL : demandée $DEMANDEE ; prête $PRETE"
info "En service : $CURRENT"
# Une révision inactive peut être déprovisionnée. Dans ce cas, exiger une trace
# d'activité passée ; ne jamais sélectionner une révision en échec, même avec --image.
REVISIONS="$(az containerapp revision list --name "$APP" --resource-group "$RG" --all \
  --query "sort_by([], &properties.createdTime)[].[properties.createdTime,name,properties.template.containers[0].image || '-',properties.provisioningError && 'Failed' || properties.provisioningState || '-',properties.runningState || '-',properties.healthState || '-',properties.lastActiveTime || '-']" -o tsv)" \
  || fail "Lecture des versions de $APP impossible. Rien n'a été modifié."

TARGET=""
while IFS=$'\t' read -r created revision image provision running health last_active; do
  [ -n "$created" ] || continue
  mark="écartée"
  if [ "$image" = "$CURRENT" ]; then
    mark="même image"
  elif [[ "$revision" = "$APP--"?* && "$revision" != "$DEMANDEE" && "$revision" != "$PRETE"
       && ( "$provision" = Provisioned || ( "$provision" = Deprovisioned && "$last_active" = ????-??-??* ) )
       && ( "$running" = Running || "$running" = Stopped || "$running" = ScaleToZero )
       && ( "$health" = Healthy || "$health" = None )
       && "$image" = "${AZURE_CONTAINER_REGISTRY_ENDPOINT:-}/gestion-association:"* ]] && image_a_garde_fous "$image"; then
    mark="disponible"
    if [ -z "$WANTED" ] || [ "$image" = "$WANTED" ]; then TARGET="$image"; fi
  fi
  printf '   %s  %s  %s/%s/%s  %s : %s\n' "${created%%.*}" "$revision" "$provision" "$running" "$health" "$mark" "$image"
done <<< "$REVISIONS"

if [ "$DEMANDEE" != "$PRETE" ] && [ -z "$WANTED" ]; then
  warn "La dernière demande n'a pas pris le relais. Conservez $PRETE si elle répond.
   Pour changer malgré tout de version, choisissez explicitement une image disponible avec --image."
  [ "$LIST" = 1 ] && exit 0
  exit 1
fi
if [ "$LIST" = 1 ]; then
  info "Retour proposé : ${TARGET:-aucune version précédente admissible}"
  exit 0
fi
[ "$WANTED" != "$CURRENT" ] || fail "L'image $WANTED est déjà en service"
[ -z "$WANTED" ] || [ -n "$TARGET" ] || fail "L'image choisie est absente ou écartée pour $APP."
[ -n "$TARGET" ] || fail "Il n'y a aucune version précédente admissible pour $APP."

warn "Retour de l'$LABEL à : $TARGET
   La base n'est pas modifiée : les données saisies depuis restent en place."
confirme "Remettre cette version en service ?" || fail "Retour arrière abandonné : rien n'a été modifié"

attend_operations "$RG" "$APP" || operation_bloquee "$RG" "Rien n'a été modifié."
changer_image "$APP" "$RG" "$URI" "$TARGET" "$INITIAL"
info "Version remise en service : $URI"
info "Le fichier VERSION n'est pas modifié."
