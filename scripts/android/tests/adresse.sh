#!/usr/bin/env bash
# scripts/android/build-apk.sh : l'adresse du site de l'association est obligatoire (aucune valeur par défaut). Sans
# elle, le script s'arrête tout de suite, sur un message qui dit comment la donner, sans rien télécharger ni créer.
# Faux curl et faux keytool qui échouent, dossier personnel et dossier des outils vides : rien de réel n'est touché.
# Aucun fichier de réglages n'est lu (ORG_ANDROID_ENV_FILE=/dev/null) : celui du poste pourrait fournir l'adresse.
#
# Usage : bash scripts/android/tests/adresse.sh        (quelques secondes)
set -u
RACINE="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
SCRIPT="$RACINE/scripts/android/build-apk.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
ECHECS=0

mkdir -p "$TMP/bin" "$TMP/perso"
for outil in curl keytool; do printf '#!/usr/bin/env bash\nexit 1\n' > "$TMP/bin/$outil"; chmod +x "$TMP/bin/$outil"; done

# essai <libellé> <texte attendu> [VARIABLE=valeur…] [-- arguments de build-apk.sh] : code 2, message, rien de créé
essai() {
  local libelle="$1" texte="$2" sortie code; shift 2
  local variables=()
  while [[ $# -gt 0 && "$1" != "--" ]]; do variables+=("$1"); shift; done
  [[ $# -eq 0 ]] || shift
  rm -rf "$TMP/outils"
  sortie="$(env -u ORG_APP_URL -u ORG_APK_OUT -u ORG_APK_NAME -u JAVA_HOME -u ANDROID_HOME PATH="$TMP/bin:$PATH" \
    HOME="$TMP/perso" XDG_CONFIG_HOME="$TMP/perso/.config" ORG_ANDROID_TOOLCHAIN="$TMP/outils" \
    ORG_ENV_FILE="$TMP/absent" ORG_ANDROID_ENV_FILE=/dev/null \
    ${variables[@]+"${variables[@]}"} bash "$SCRIPT" "$@" 2>&1)"; code=$?
  if [[ "$code" == 2 && "$sortie" == *"$texte"* && ! -e "$TMP/outils" && -z "$(ls -A "$TMP/perso")" ]]; then
    echo "✅ $libelle (code $code)"
  else
    echo "❌ $libelle : code $code (attendu 2), texte attendu « $texte », reçu : $sortie"; ECHECS=$((ECHECS + 1))
  fi
}

essai "sans adresse : arrêt immédiat, le message nomme ORG_APP_URL" "ORG_APP_URL"
essai "    et montre la commande à lancer" "build-apk.sh https://association.example"
essai "ORG_APP_URL vide : même arrêt" "ORG_APP_URL" ORG_APP_URL=
essai "adresse sans https:// ni http:// : même arrêt" "ORG_APP_URL" -- association.example
essai "--dev sans adresse ni environnement de développement : arrêt, le message demande l'adresse" "en argument" -- --dev

if (( ECHECS )); then echo; echo "❌ $ECHECS échec(s)"; exit 1; fi
echo; echo "✅ Adresse du site obligatoire pour construire l'APK : tout est conforme"
