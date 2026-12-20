#!/usr/bin/env bash
# Compte individuel de déploiement : création Entra ID puis, séparément, droits Azure.
set +x
set -euo pipefail
. "$(dirname "$0")/common.sh"

usage() {
  cat <<'AIDE'
  ./scripts/azure/compte-copilot.sh compte [--appliquer]
  ./scripts/azure/compte-copilot.sh droits <identifiant-objet> [--appliquer]

Lecture seule par défaut. --appliquer demande confirmation avant toute écriture.
Entre les étapes, imposer et vérifier la MFA dans Entra ID. Le script ne modifie
pas les stratégies du tenant. Voir docs/deploiement-azure.md.
AIDE
}

case "${1:-}" in
  --help|-h) usage; exit 0 ;;
  compte) mode=compte; shift ;;
  droits) mode=droits; shift; objet="${1:-}"; shift || { usage >&2; exit 2; } ;;
  *) usage >&2; exit 2 ;;
esac
appliquer=0
if [ "${1:-}" = --appliquer ]; then appliquer=1; shift; fi
if [ "$#" != 0 ]; then usage >&2; exit 2; fi

if [ -f "$ORG_ENV_FILE" ]; then load_env_file; fi
guid='^[[:xdigit:]]{8}-[[:xdigit:]]{4}-[[:xdigit:]]{4}-[[:xdigit:]]{4}-[[:xdigit:]]{12}$'
[[ "${ORG_ENTRA_TENANT_ID:-}" =~ $guid ]] || fail "ORG_ENTRA_TENANT_ID : GUID du tenant attendu."
[[ "${ORG_TENANT_DOMAIN:-}" =~ ^[a-zA-Z0-9-]+(\.[a-zA-Z0-9-]+)+$ ]] || fail "ORG_TENANT_DOMAIN : domaine vérifié attendu."
upn="copilot@${ORG_TENANT_DOMAIN,,}"
require_az_login
require_entra_tenant
info "Tenant : $ORG_ENTRA_TENANT_ID ; utilisateur : $upn"
if [ "$appliquer" = 0 ]; then info "Aperçu sans écriture. Ajouter --appliquer pour confirmer."; fi

if [ "$mode" = compte ]; then
  existant="$(az ad user list --upn "$upn" --query '[].id' -o tsv)" \
    || fail "Lecture du compte impossible : aucune création."
  if [ -n "$existant" ]; then
    [[ "$existant" =~ $guid ]] || fail "Résultat ambigu pour $upn."
    info "Compte existant, inchangé. Vérifiez son titulaire dans Entra ID. Identifiant d'objet : $existant"
    exit 0
  fi
  info "Créer $upn sans rôle, avec changement obligatoire du mot de passe à la première connexion."
  [ "$appliquer" = 1 ] || exit 0
  read -r -p "Créer ce compte (oui) ? " accord && [ "$accord" = oui ] || fail "Création annulée."
  unset mot_de_passe confirmation
  IFS= read -rs -p "Mot de passe temporaire : " mot_de_passe || fail "Saisie interrompue."
  printf '\n'
  IFS= read -rs -p "Confirmez le mot de passe : " confirmation || fail "Saisie interrompue."
  printf '\n'
  [[ -n "$mot_de_passe" && "$mot_de_passe" = "$confirmation" ]] || fail "Mot de passe vide ou confirmation différente."
  require_entra_tenant
  # Azure CLI lit @- sur son entrée standard : aucun secret dans les arguments ni dans un fichier.
  objet="$(printf '%s' "$mot_de_passe" | az ad user create --user-principal-name "$upn" \
    --display-name "Copilot - Déploiement" --password @- --force-change-password-next-sign-in true \
    --query id -o tsv 2>/dev/null)" || fail "Création non confirmée. Vérifiez le compte dans Entra ID, les droits et la politique de mot de passe."
  unset mot_de_passe confirmation
  [[ "$objet" =~ $guid ]] || fail "Identifiant non reçu : vérifiez la création dans Entra ID."
  info "Compte créé. Identifiant d'objet à conserver : $objet"
  info "Faites changer le mot de passe et vérifiez la MFA avant l'étape droits."
  exit 0
fi

[[ "$objet" =~ $guid ]] || fail "Identifiant d'objet Entra ID attendu (GUID)."
[[ "${AZURE_SUBSCRIPTION_ID:-}" =~ $guid ]] || fail "AZURE_SUBSCRIPTION_ID : GUID de l'abonnement obligatoire pour les droits."
abonnement="$(az account show --query id -o tsv)"
[[ "${abonnement,,}" = "${AZURE_SUBSCRIPTION_ID,,}" ]] || fail "Mauvais abonnement : sélectionnez $AZURE_SUBSCRIPTION_ID avant de continuer."
command -v python3 >/dev/null || fail "Python 3 est nécessaire pour comparer les rôles Azure."
exec python3 "$(dirname "$0")/droits-copilot.py" "$upn" "${objet,,}" "$appliquer"
