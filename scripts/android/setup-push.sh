#!/usr/bin/env bash
# Active les notifications « push » de l'application Android (Firebase Cloud Messaging).
#
# À faire une seule fois, après avoir créé un projet Firebase (gratuit) dans https://console.firebase.google.com :
#   1. « Ajouter un projet » (Google Analytics inutile).
#   2. Ajouter une application Android, nom de package : l'identifiant de l'application (asso.gestion.app,
#      ou celui donné par ORG_ANDROID_APP_ID à build-apk.sh) → télécharger google-services.json.
#   3. ⚙ Paramètres du projet › Comptes de service › « Générer une nouvelle clé privée » → fichier JSON (secret).
#
# Usage :
#   ./scripts/android/setup-push.sh <google-services.json> <compte-de-service.json>
#
# - google-services.json est copié dans le dossier du dépôt, .config/gestion-association/ (ignoré par git, jamais envoyé
#   dans l'image Docker), où build-apk.sh le lit en premier (ensuite : ~/.config/gestion-association/, puis android/app/) ;
# - le compte de service est enregistré (Base64) dans la variable de déploiement ORG_FCM_SERVICE_ACCOUNT
#   (.env.azure, ou « azd env set » avec ORG_USE_AZD=1) : il devient un secret de la Container App au déploiement.
# Ensuite : ./scripts/azure/deploy.sh puis ./scripts/android/build-apk.sh, et installer le nouvel APK.
#
# Identifiant propre à l'association : lancez ce script ET build-apk.sh avec la même variable ORG_ANDROID_APP_ID, ou
# écrivez-la une fois dans le fichier android.env du dossier de configuration (.config/gestion-association/), que les
# deux scripts lisent. Sans elle, l'identifiant attendu est celui par défaut (asso.gestion.app).

set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/../azure/common.sh"
# shellcheck source=emplacement-config.sh
. "$(dirname "${BASH_SOURCE[0]}")/emplacement-config.sh"
reglages_locaux "$ORG_ROOT" || exit 2

[[ $# -eq 2 ]] || fail "Usage : $0 <google-services.json> <compte-de-service.json>"
GOOGLE_SERVICES="$1"
SERVICE_ACCOUNT="$2"
[[ -f "$GOOGLE_SERVICES" ]] || fail "Fichier introuvable : $GOOGLE_SERVICES"
[[ -f "$SERVICE_ACCOUNT" ]] || fail "Fichier introuvable : $SERVICE_ACCOUNT"

# Vérifie que les deux fichiers sont les bons et appartiennent au même projet Firebase
APP_ID="${ORG_ANDROID_APP_ID:-asso.gestion.app}"
PROJECT="$(python3 - "$GOOGLE_SERVICES" "$SERVICE_ACCOUNT" "$APP_ID" <<'PY'
import json, sys

PACKAGE = sys.argv[3]

def load(path):
    try:
        with open(path, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError) as e:
        sys.exit(f"{path} : fichier JSON illisible ({e})")

services, account = load(sys.argv[1]), load(sys.argv[2])
if "project_info" not in services or "client" not in services:
    sys.exit(f"{sys.argv[1]} n'est pas un fichier google-services.json (1er argument)")
packages = [c.get("client_info", {}).get("android_client_info", {}).get("package_name") for c in services["client"]]
if PACKAGE not in packages:
    sys.exit(f"{sys.argv[1]} : aucune application Android « {PACKAGE} » (trouvé : {', '.join(filter(None, packages)) or 'aucune'})")
if account.get("type") != "service_account" or not account.get("private_key") or not account.get("client_email"):
    sys.exit(f"{sys.argv[2]} n'est pas une clé de compte de service (2e argument)")
project = services["project_info"].get("project_id")
if account.get("project_id") != project:
    sys.exit(f"Les deux fichiers ne viennent pas du même projet Firebase ({project} et {account.get('project_id')})")
print(project)
PY
)" || fail "Fichiers Firebase refusés (voir le message ci-dessus)"

CONFIG_DIR="$(config_depot "$ORG_ROOT")"
mkdir -p "$CONFIG_DIR"
chmod 700 "$CONFIG_DIR"
cp -f "$GOOGLE_SERVICES" "$CONFIG_DIR/google-services.json"
chmod 600 "$CONFIG_DIR/google-services.json"
info "Projet Firebase « $PROJECT » : google-services.json copié dans $CONFIG_DIR"
config_avertit_git "$ORG_ROOT" "$CONFIG_DIR/google-services.json"
config_dossiers "$ORG_ROOT"
for ANCIEN_DOSSIER in "${CONFIG_DOSSIERS[@]:1}"; do
  ANCIENNE_COPIE="$ANCIEN_DOSSIER/google-services.json"
  if [[ -f "$ANCIENNE_COPIE" && ! "$ANCIENNE_COPIE" -ef "$CONFIG_DIR/google-services.json" ]]; then
    info "L'ancienne copie $ANCIENNE_COPIE n'est plus lue (celle du dépôt passe avant) : vous pouvez la supprimer."
  fi
done

persist_var ORG_FCM_SERVICE_ACCOUNT "$(base64 -w0 "$SERVICE_ACCOUNT")"
info "Compte de service enregistré dans la variable de déploiement ORG_FCM_SERVICE_ACCOUNT"
warn "Supprimez maintenant $SERVICE_ACCOUNT (clé secrète) : il n'est plus nécessaire."

info "Étapes suivantes :"
echo "   1. ./scripts/azure/deploy.sh            (le serveur envoie les signaux push)"
echo "   2. ./scripts/android/build-apk.sh <adresse du site>   (APK avec push), puis installez-le sur les téléphones"
