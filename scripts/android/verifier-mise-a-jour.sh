#!/usr/bin/env bash
# Vérifie qu'un nouvel APK se posera PAR-DESSUS l'application déjà distribuée, sans désinstallation : Android n'accepte
# une mise à jour (et ne garde alors la session, les comptes mémorisés, les réglages et les notifications) que si le
# nouvel APK porte le même identifiant d'application, la même clé de signature et une version au moins égale.
# Lecture seule : aucun des deux fichiers n'est modifié, aucune clé n'est lue.
#
# Usage :
#   ./scripts/android/verifier-mise-a-jour.sh <APK déjà distribué> <nouvel APK>
# Exemple, avant de reconstruire (build-apk.sh fait cette vérification lui-même quand l'APK précédent est encore là) :
#   cp android/asso.apk android/asso-precedent.apk && ./scripts/android/build-apk.sh https://association.example
#   ./scripts/android/verifier-mise-a-jour.sh android/asso-precedent.apk android/asso.apk
#
# Code de retour : 0 = la mise à jour s'installera par-dessus ; 1 = Android la refusera (ou l'installera à côté) ;
# 2 = vérification impossible (outils Android absents, fichier introuvable ou illisible).
# Outils : aapt et apksigner du SDK Android (ANDROID_HOME, sinon celui que build-apk.sh a installé dans
# ORG_ANDROID_TOOLCHAIN, défaut : /tmp/gestion-association-android-toolchain).
set -uo pipefail

if [[ $# -ne 2 ]]; then
  echo "Usage : $0 <APK déjà distribué> <nouvel APK>" >&2
  exit 2
fi
ANCIEN="$1"
NOUVEAU="$2"
for apk in "$ANCIEN" "$NOUVEAU"; do
  if [[ ! -f "$apk" ]]; then
    echo "APK introuvable : $apk" >&2
    exit 2
  fi
done

OUTILS="${ORG_ANDROID_TOOLCHAIN:-/tmp/gestion-association-android-toolchain}"
[[ -n "${ANDROID_HOME:-}" && -d "${ANDROID_HOME:-}" ]] || ANDROID_HOME="$OUTILS/android-sdk"
if [[ -z "${JAVA_HOME:-}" && -x "$OUTILS/jdk-21/bin/java" ]]; then
  export JAVA_HOME="$OUTILS/jdk-21"
fi
BUILD_TOOLS="$(ls -d "$ANDROID_HOME"/build-tools/*/ 2>/dev/null | sort -V | tail -n 1)"
AAPT="${BUILD_TOOLS}aapt"
APKSIGNER="${BUILD_TOOLS}apksigner"
if [[ -z "$BUILD_TOOLS" || ! -x "$AAPT" || ! -x "$APKSIGNER" ]]; then
  echo "Outils Android introuvables (aapt et apksigner dans $ANDROID_HOME/build-tools) : vérification impossible." >&2
  exit 2
fi

# fiche <apk> → « <identifiant> <versionCode> <versionName> <empreinte SHA-256 du certificat> », vide si illisible
fiche() {
  local paquet empreinte
  paquet="$("$AAPT" dump badging "$1" 2>/dev/null \
    | sed -n "s/^package: name='\([^']*\)' versionCode='\([0-9]*\)' versionName='\([^']*\)'.*/\1 \2 \3/p" | head -n 1)"
  empreinte="$("$APKSIGNER" verify --print-certs "$1" 2>/dev/null \
    | sed -n 's/^Signer #1 certificate SHA-256 digest: //p' | head -n 1)"
  [[ -n "$paquet" && -n "$empreinte" ]] && printf '%s %s' "$paquet" "$empreinte"
}

for apk in "$ANCIEN" "$NOUVEAU"; do
  if [[ -z "$(fiche "$apk")" ]]; then
    echo "APK illisible (identifiant, version ou signature) : $apk" >&2
    exit 2
  fi
done
read -r ID_ANCIEN CODE_ANCIEN NOM_ANCIEN CLE_ANCIENNE <<< "$(fiche "$ANCIEN")"
read -r ID_NOUVEAU CODE_NOUVEAU NOM_NOUVEAU CLE_NOUVELLE <<< "$(fiche "$NOUVEAU")"
VERSIONS="$NOM_ANCIEN ($CODE_ANCIEN) → $NOM_NOUVEAU ($CODE_NOUVEAU)"

REFUS=0
if [[ "$ID_NOUVEAU" != "$ID_ANCIEN" ]]; then
  echo "⚠ Identifiant différent : « $ID_NOUVEAU » au lieu de « $ID_ANCIEN ». C'est une AUTRE application : elle" \
       "s'installera à côté de la première, sans sa session ni ses réglages, et ne la mettra pas à jour" \
       "(ORG_ANDROID_APP_ID ne doit pas changer pour une application déjà distribuée)." >&2
  REFUS=1
fi
if [[ "$CLE_NOUVELLE" != "$CLE_ANCIENNE" ]]; then
  echo "⚠ Signature différente : Android REFUSERA cette mise à jour, il faudrait désinstaller l'application (session et" \
       "réglages perdus). Retrouvez la clé de signature de l'APK déjà distribué (par défaut" \
       ".config/gestion-association/android-release.jks et android-release.pass dans le dossier du dépôt, sinon les mêmes" \
       "fichiers dans ~/.config/gestion-association/ ; ou ORG_KEYSTORE_FILE) avant de distribuer." >&2
  echo "   certificat de l'APK distribué : $CLE_ANCIENNE" >&2
  echo "   certificat du nouvel APK      : $CLE_NOUVELLE" >&2
  REFUS=1
fi
if (( CODE_NOUVEAU < CODE_ANCIEN )); then
  echo "⚠ Version inférieure ($VERSIONS) : Android refuse de revenir en arrière. Augmentez versionCode dans" \
       "android/app/build.gradle.kts." >&2
  REFUS=1
fi
if (( REFUS )); then
  exit 1
fi

if (( CODE_NOUVEAU == CODE_ANCIEN )); then
  echo "✅ Même identifiant ($ID_NOUVEAU), même signature, même version ($VERSIONS) : l'APK se réinstalle par-dessus" \
       "sans désinstallation. Avant de le distribuer, augmentez versionCode et versionName (android/app/build.gradle.kts)."
else
  echo "✅ Mise à jour $VERSIONS : même identifiant ($ID_NOUVEAU), même signature. L'APK s'installe par-dessus" \
       "l'application, sans désinstallation : session, comptes mémorisés, réglages et notifications sont gardés."
fi
