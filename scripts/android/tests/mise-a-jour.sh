#!/usr/bin/env bash
# scripts/android/verifier-mise-a-jour.sh : un nouvel APK se pose-t-il par-dessus l'application déjà distribuée ?
# Faux outils Android (aapt, apksigner) qui lisent la fiche écrite dans de faux APK : aucun outil réel, aucune clé.
#
# Usage : bash scripts/android/tests/mise-a-jour.sh        (quelques secondes)
set -u
RACINE="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
SCRIPT="$RACINE/scripts/android/verifier-mise-a-jour.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
ECHECS=0

# Faux SDK : un « APK » est un fichier texte « <identifiant> <code> <version> <empreinte> »
OUTILS="$TMP/sdk/build-tools/35.0.0"
mkdir -p "$OUTILS"
cat > "$OUTILS/aapt" <<'FAUX'
#!/usr/bin/env bash
read -r id code version _ < "$3" || exit 1
[ "$id" != "illisible" ] || exit 1
echo "package: name='$id' versionCode='$code' versionName='$version' platformBuildVersionName='15'"
FAUX
cat > "$OUTILS/apksigner" <<'FAUX'
#!/usr/bin/env bash
read -r _ _ _ empreinte < "$3" || exit 1
echo "Signer #1 certificate DN: CN=Essai"
echo "Signer #1 certificate SHA-256 digest: $empreinte"
FAUX
chmod +x "$OUTILS/aapt" "$OUTILS/apksigner"

apk() { printf '%s\n' "$2" > "$TMP/$1.apk"; }
apk installe     "asso.gestion.app 9 1.4.4 cdfff4dc"
apk suivant      "asso.gestion.app 11 1.5.0 cdfff4dc"
apk meme-version "asso.gestion.app 9 1.4.4 cdfff4dc"
apk plus-ancien  "asso.gestion.app 8 1.4.3 cdfff4dc"
apk autre-cle    "asso.gestion.app 11 1.5.0 2dfb275c"
apk autre-appli  "example.cne.app 11 1.5.0 cdfff4dc"
apk illisible    "illisible 0 0 0"

# essai <libellé> <code attendu> <texte attendu> <ancien> <nouveau> [ANDROID_HOME]
essai() {
  local libelle="$1" attendu="$2" texte="$3" sortie code
  sortie="$(ANDROID_HOME="${6:-$TMP/sdk}" ORG_ANDROID_TOOLCHAIN="$TMP/absent" bash "$SCRIPT" "$TMP/$4.apk" "$TMP/$5.apk" 2>&1)"; code=$?
  if [[ "$code" == "$attendu" && "$sortie" == *"$texte"* ]]; then
    echo "✅ $libelle (code $code)"
  else
    echo "❌ $libelle : code $code (attendu $attendu), texte attendu « $texte », reçu : $sortie"; ECHECS=$((ECHECS + 1))
  fi
}

essai "même identifiant, même signature, version supérieure : mise à jour sans désinstallation" 0 "1.4.4 (9) → 1.5.0 (11)" installe suivant
essai "    le message dit que la session et les réglages sont gardés" 0 "sans désinstallation" installe suivant
essai "même version : réinstallation possible, numéro à augmenter avant de distribuer" 0 "versionCode" installe meme-version
essai "signature différente : mise à jour impossible, le message nomme la clé de signature" 1 "clé de signature" installe autre-cle
essai "    et cite la clé à retrouver, d'abord dans le dossier du dépôt" 1 " .config/gestion-association/android-release.jks et android-release.pass dans le dossier du dépôt" installe autre-cle
essai "    puis dans le dossier personnel" 1 "fichiers dans ~/.config/gestion-association/" installe autre-cle
essai "identifiant différent : une autre application, installée à côté" 1 "example.cne.app" installe autre-appli
essai "version inférieure : Android refuse le retour en arrière" 1 "inférieure" installe plus-ancien
essai "APK illisible : vérification impossible" 2 "illisible" installe illisible
essai "fichier absent : vérification impossible" 2 "introuvable" installe absent
essai "outils Android absents : vérification impossible, sans autre message d'erreur" 2 "Outils Android introuvables" installe suivant "$TMP/pas-de-sdk"

if (( ECHECS )); then echo; echo "❌ $ECHECS échec(s)"; exit 1; fi
echo; echo "✅ Vérification de la mise à jour d'un APK : tout est conforme"
