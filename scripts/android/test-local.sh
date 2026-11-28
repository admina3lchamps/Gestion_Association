#!/usr/bin/env bash
# Teste l'application Android sur un smartphone avec le serveur LOCAL (./scripts/dev/run-local.sh), avant tout
# déploiement sur Azure.
# - Construit un APK de test « Asso local » (android/asso-local.apk) : il s'installe À CÔTÉ de l'application de
#   production (identifiant suffixé « .local » : asso.gestion.app.local), ouvre le serveur local et se connecte
#   avec le profil de test choisi. Sans notifications push. À ne pas distribuer.
#   ORG_SHORT_NAME (nom affiché, « <sigle> local »), ORG_ANDROID_APP_ID (identifiant, suffixé « .local »), ORG_APK_NAME
#   (fichier android/<nom>-local.apk) et les autres réglages de l'association sont repris comme dans build-apk.sh, du
#   terminal ou du fichier android.env du dossier de configuration (.config/gestion-association/).
# - Si un téléphone est branché en USB (débogage USB activé), relie son « localhost » à celui de l'ordinateur
#   (adb reverse), installe l'APK et le lance.
#
# Usage :
#   ./scripts/android/test-local.sh [admin|bureau|membre] [PORT]
# Sans câble USB (même Wi-Fi) : ORG_LOCAL_URL=http://192.168.x.y:8080 ./scripts/android/test-local.sh
#   puis copier android/asso-local.apk sur le téléphone. (Le changement de compte ne fonctionne qu'en USB.)

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ROLE="${1:-admin}"
PORT="${2:-8080}"
# Réglages de l'association écrits dans android.env (dossier de configuration) ; le terminal l'emporte
# shellcheck source=emplacement-config.sh
. "$REPO_ROOT/scripts/android/emplacement-config.sh"
reglages_locaux "$REPO_ROOT" || exit 2
URL="${ORG_LOCAL_URL:-http://localhost:$PORT}"
APK="$REPO_ROOT/android/${ORG_APK_NAME:-asso}-local.apk"
# Identifiant de l'application de test (celui de build.gradle.kts, suffixé « .local ») et son écran principal, dont la
# classe reste dans le paquet du code quel que soit l'identifiant
APP_ID="${ORG_ANDROID_APP_ID:-asso.gestion.app}.local"
ACTIVITE="asso.gestion.app.MainActivity"
NOM_APPLI="${ORG_SHORT_NAME:-Asso} local"

case "$ROLE" in admin|bureau|membre) ;; *) echo "Profil inconnu : $ROLE (admin, bureau ou membre)" >&2; exit 2 ;; esac

curl -fs -o /dev/null "http://localhost:$PORT/actuator/health" \
  || echo "⚠ Le serveur local ne répond pas sur le port $PORT : lancez ./scripts/dev/run-local.sh dans un autre terminal." >&2

# Le fichier de réglages est déjà repris ci-dessus : build-apk.sh ne le relit pas (ORG_ANDROID_ENV_FILE=/dev/null)
ORG_APK_OUT="$APK" ORG_GOOGLE_SERVICES_FILE=/dev/null ORG_START_PATH="/dev-login?as=$ROLE" ORG_ANDROID_ENV_FILE=/dev/null \
  "$REPO_ROOT/scripts/android/build-apk.sh" "$URL"

ADB="$(command -v adb || true)"
[[ -n "$ADB" ]] || ADB="${ANDROID_HOME:-${ORG_ANDROID_TOOLCHAIN:-/tmp/gestion-association-android-toolchain}/android-sdk}/platform-tools/adb"
if [[ ! -x "$ADB" ]] || ! "$ADB" get-state >/dev/null 2>&1; then
  cat <<MSG

Aucun téléphone détecté en USB. Pour tester :
  1. Téléphone : Paramètres › Options pour les développeurs › Débogage USB, puis brancher le câble et accepter.
  2. Relancer ce script (ou : adb reverse tcp:$PORT tcp:$PORT && adb install -r "$APK").
MSG
  exit 0
fi

if [[ "$URL" == http://localhost:* ]]; then
  "$ADB" reverse "tcp:$PORT" "tcp:$PORT" >/dev/null
  echo "▶ Téléphone relié au serveur local (adb reverse, port $PORT) — à refaire après chaque rebranchement"
fi
"$ADB" install -r "$APK" >/dev/null
"$ADB" shell am force-stop "$APP_ID"
"$ADB" shell am start -n "$APP_ID/$ACTIVITE" >/dev/null
echo "✅ « $NOM_APPLI » installée et lancée sur le téléphone (profil $ROLE)."
echo "   Page web inspectable depuis Chrome sur l'ordinateur : chrome://inspect"
