#!/usr/bin/env bash
# Déclare l'adresse de l'application déployée (WEB_URI) comme URI de redirection de l'inscription Entra ID.
# Hook postprovision d'azd, également appelé par deploy.sh. Ne bloque pas le déploiement en cas d'échec.
#
#   entra-redirect.sh [adresse de production] [autres adresses…]   WEB_URI (ou la première adresse), le poste local
#                                                                  et les autres adresses
#   entra-redirect.sh --ajoute-seulement <adresse…>                les seules adresses données (deploy.sh --infra-dev :
#                                                                  celle du dev)
#
# Les URI sont AJOUTÉES à celles déjà déclarées (Entra ID ne sait que remplacer la liste entière : elle est relue, puis
# réécrite complétée). Une URI ajoutée à la main (ex. https://www.association.example/…) n'est donc jamais supprimée ; si la liste
# ne peut pas être relue, ou s'il n'y a rien à y ajouter, l'inscription n'est pas modifiée.
set -uo pipefail
. "$(dirname "$0")/common.sh"

if [ -z "${ORG_ENTRA_CLIENT_ID:-}" ] && [ -f "$ORG_ENV_FILE" ]; then
  load_env_file
fi
SEULEMENT=0
if [ "${1:-}" = "--ajoute-seulement" ]; then
  SEULEMENT=1
  shift
fi
WANTED=()
if [ "$SEULEMENT" = "1" ]; then
  [ -n "${ORG_ENTRA_CLIENT_ID:-}" ] && [ -n "${1:-}" ] || { warn "ORG_ENTRA_CLIENT_ID ou adresse manquant : URI de redirection non mise à jour"; exit 0; }
else
  WEB_URI="${WEB_URI:-${1:-}}"
  [ -n "${ORG_ENTRA_CLIENT_ID:-}" ] && [ -n "$WEB_URI" ] || { warn "ORG_ENTRA_CLIENT_ID ou WEB_URI manquant : URI de redirection non mise à jour"; exit 0; }
  shift || true
  WANTED=("${WEB_URI%/}/login/oauth2/code/azure" "http://localhost:8080/login/oauth2/code/azure")
fi
for uri in "$@"; do
  [ -n "$uri" ] && WANTED+=("${uri%/}/login/oauth2/code/azure")
done

# Liste illisible (compte ou tenant différent, erreur passagère) : la réécrire avec les seules URI voulues retirerait
# celles qui ont été ajoutées à la main, et la connexion par ces adresses.
if ! DECLAREES="$(az ad app show --id "$ORG_ENTRA_CLIENT_ID" --query "web.redirectUris[]" -o tsv 2>/dev/null)"; then
  warn "Lecture de l'inscription Entra ID impossible (compte ou tenant différent ?) : ses URI de redirection n'ont pas été modifiées.
   Ajoutez manuellement les URI de redirection Web qui manquent : ${WANTED[*]}"
  exit 0
fi
mapfile -t EXISTING <<< "$DECLAREES"
ALL=()
AJOUTS=()
for uri in "${EXISTING[@]}"; do
  uri="${uri%$'\r'}"
  [ -n "$uri" ] || continue
  case " ${ALL[*]} " in *" $uri "*) ;; *) ALL+=("$uri");; esac
done
for uri in "${WANTED[@]}"; do
  case " ${ALL[*]} " in *" $uri "*) ;; *) ALL+=("$uri"); AJOUTS+=("$uri");; esac
done
if [ "${#AJOUTS[@]}" = "0" ]; then
  info "URI de redirection Entra ID déjà déclarées : ${WANTED[*]}"
elif az ad app update --id "$ORG_ENTRA_CLIENT_ID" --web-redirect-uris "${ALL[@]}" 2>/dev/null; then
  info "URI de redirection Entra ID : ${ALL[*]}"
else
  warn "Impossible de mettre à jour l'inscription Entra ID (compte ou tenant différent ?).
   Ajoutez manuellement les URI de redirection Web : ${WANTED[*]}"
fi
exit 0
