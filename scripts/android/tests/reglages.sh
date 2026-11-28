#!/usr/bin/env bash
# Réglages de construction de l'application Android (android/app/build.gradle.kts), vérifiés avec le VRAI Gradle par
# la tâche « :app:reglages », qui affiche les réglages retenus sans rien compiler ni signer.
#
# 1. Sans adresse du site (ORG_APP_URL), la construction s'arrête sur un message qui dit comment la donner.
# 2. Avec l'adresse seule, et avec les propriétés que scripts/android/build-apk.sh transmet toujours (variante et page
#    de départ vides), l'application est celle par défaut : identifiant asso.gestion.app, nom « Asso ».
# 3. Variantes « dev » et « local » : identifiant suffixé, nom suivi de la variante, hôte tiré de l'adresse.
# 4. Association qui choisit son sigle et son identifiant.
# 5. Réglages incorrects : la construction s'arrête sur un message qui nomme le réglage.
# 6. Noms retenus par les téléphones (fichier de préférences, canal de notification) : ceux de l'application par
#    défaut, ou ceux qu'une association déjà installée reprend ; numéro de version.
# 7. Dossier de ressources d'une association (ORG_ANDROID_BRANDING_DIR) : un APK de débogage, jamais signé d'une clé
#    de distribution, est construit avec un faux dossier puis sans lui — icône, texte et fragment de manifeste du
#    dossier sont dans le premier, ceux du dépôt dans le second.
#
# Usage : bash scripts/android/tests/reglages.sh        (quelques minutes ; aucun téléchargement ; seul APK produit :
#         celui de débogage, dans android/app/build)
# Outils : ceux de la machine (JAVA_HOME : JDK 17 à 23 ; ANDROID_HOME), sinon ceux que build-apk.sh a installés dans
# ORG_ANDROID_TOOLCHAIN (défaut : /tmp/gestion-association-android-toolchain). Absents : le test s'arrête (code 2). Les
# dépendances de Gradle doivent déjà être en cache (une construction faite au moins une fois sur cette machine).
set -u
RACINE="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
ANDROID_DIR="$RACINE/android"
OUTILS="${ORG_ANDROID_TOOLCHAIN:-/tmp/gestion-association-android-toolchain}"

version_java() { "$1/bin/java" -version 2>&1 | grep -m1 'version "' | sed -E 's/.*"([0-9]+).*/\1/'; }
if [[ -z "${JAVA_HOME:-}" || ! -x "${JAVA_HOME:-}/bin/java" ]] || (( $(version_java "$JAVA_HOME") < 17 || $(version_java "$JAVA_HOME") > 23 )); then
  export JAVA_HOME="$OUTILS/jdk-21"
fi
[[ -n "${ANDROID_HOME:-}" && -d "${ANDROID_HOME:-}" ]] || export ANDROID_HOME="$OUTILS/android-sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
if [[ ! -x "$JAVA_HOME/bin/java" || ! -d "$ANDROID_HOME/platforms" ]]; then
  echo "Outils Android absents ($OUTILS) : lancez d'abord ./scripts/android/build-apk.sh <adresse du site>, ou indiquez JAVA_HOME et ANDROID_HOME." >&2
  exit 2
fi
export PATH="$JAVA_HOME/bin:$PATH"
# Ni clé de signature ni réglage du terminal : seules comptent les propriétés données à chaque cas
for nom in KEYSTORE_FILE KEYSTORE_PASSWORD KEY_ALIAS KEY_PASSWORD; do unset "ORG_$nom"; done

TMP="$(mktemp -d)"
# Dossiers que Gradle crée dans android/ : retirés à la fin s'ils n'existaient pas avant le test
A_RETIRER=()
for dossier in .gradle .kotlin build app/build; do [[ -e "$ANDROID_DIR/$dossier" ]] || A_RETIRER+=("$ANDROID_DIR/$dossier"); done
trap 'rm -rf "$TMP" ${A_RETIRER[@]+"${A_RETIRER[@]}"}' EXIT
ECHECS=0
verifie() { # verifie <libellé> <commande…>
  local libelle="$1"; shift
  if "$@"; then echo "✅ $libelle"; else echo "❌ $libelle"; ECHECS=$((ECHECS + 1)); fi
}

# reglages [propriétés…] : remplit SORTIE (réglages retenus, sans ce qui dépend de la machine : push, signature,
# version), BRUT (tout ce que la tâche affiche), MESSAGES (erreurs) et CODE. Le démon Gradle sert aux cas suivants puis
# s'arrête seul.
reglages() {
  SORTIE="$(cd "$ANDROID_DIR" && ./gradlew :app:reglages "$@" --project-cache-dir "$TMP/cache" --console=plain \
    -Dorg.gradle.daemon.idletimeout=60000 2> "$TMP/messages")"; CODE=$?
  MESSAGES="$(cat "$TMP/messages")"
  BRUT="$SORTIE"
  SORTIE="$(printf '%s\n' "$SORTIE" | grep -E '^(identifiant|nom|adresse|hote|variante|depart)=')"
}
retenus() { # retenus <identifiant> <nom> <adresse> <hôte> <variante> <départ>
  printf 'identifiant=%s\nnom=%s\nadresse=%s\nhote=%s\nvariante=%s\ndepart=%s' "$@"
}
refuse() { # refuse <libellé> <texte attendu dans le message> [propriétés…]
  local libelle="$1" texte="$2"; shift 2
  reglages "$@"
  verifie "$libelle : construction refusée, le message nomme le réglage" eval '[ "$CODE" != "0" ] && grep -qF -- "$texte" <<< "$MESSAGES"'
}

echo "— adresse du site obligatoire"
refuse "aucune propriété" "ORG_APP_URL"
verifie "   le message dit comment donner l'adresse" grep -qF "build-apk.sh https://association.example" <<< "$MESSAGES"
refuse "adresse vide" "ORG_APP_URL" -PORG_APP_URL= -PORG_VARIANT=dev

echo "— adresse seule : l'application par défaut"
DEFAUT="$(retenus asso.gestion.app Asso https://association.example association.example prod '/?source=android')"
reglages -PORG_APP_URL=https://association.example
verifie "adresse seule : identifiant asso.gestion.app, nom « Asso », hôte de l'adresse (code $CODE)" eval '[ "$CODE" = "0" ] && [ "$SORTIE" = "$DEFAUT" ]'
[ "$SORTIE" = "$DEFAUT" ] || { echo "$SORTIE" | sed 's/^/      /'; grep -v '^Picked up' "$TMP/messages" | head -n 20 | sed 's/^/      /'; }
reglages -PORG_APP_URL=https://association.example/ -PORG_VARIANT= -PORG_START_PATH=
verifie "propriétés de build-apk.sh (variante et départ vides, adresse finissant par « / ») : même résultat" [ "$SORTIE" = "$DEFAUT" ]

echo "— variantes dev et local"
reglages -PORG_APP_URL=https://dev.association.example -PORG_VARIANT=dev -PORG_START_PATH=/depart
verifie "dev : identifiant suffixé « .dev », « Asso dev », hôte de l'adresse, page de départ choisie" \
  [ "$SORTIE" = "$(retenus asso.gestion.app.dev 'Asso dev' https://dev.association.example dev.association.example dev /depart)" ]
reglages -PORG_APP_URL=http://localhost:8080 -PORG_VARIANT= '-PORG_START_PATH=/dev-login?as=membre'
verifie "local (adresse en http://) : identifiant suffixé « .local », « Asso local », page de départ choisie" \
  [ "$SORTIE" = "$(retenus asso.gestion.app.local 'Asso local' http://localhost:8080 localhost local '/dev-login?as=membre')" ]

echo "— association qui choisit son sigle et son identifiant"
# La variante prod lit android/app/google-services.json s'il existe (projet Firebase de l'association) et refuse alors,
# à raison, un identifiant que ce projet ne déclare pas : le cas « prod » n'est joué que sans ce fichier.
CNE=(-PORG_SHORT_NAME=CNE -PORG_ANDROID_APP_ID=example.cne.app -PORG_APP_URL=https://planning.cne.example)
reglages "${CNE[@]}" -PORG_VARIANT=dev
verifie "sigle, identifiant et adresse (dev) : « CNE dev », example.cne.app.dev, hôte planning.cne.example" \
  [ "$SORTIE" = "$(retenus example.cne.app.dev 'CNE dev' https://planning.cne.example planning.cne.example dev '/?source=android')" ]
if [[ -f "$ANDROID_DIR/app/google-services.json" ]]; then
  refuse "identifiant inconnu du projet Firebase présent (android/app/google-services.json)" "example.cne.app" "${CNE[@]}"
else
  reglages "${CNE[@]}"
  verifie "sigle, identifiant et adresse (prod) : « CNE », example.cne.app" \
    [ "$SORTIE" = "$(retenus example.cne.app CNE https://planning.cne.example planning.cne.example prod '/?source=android')" ]
fi
reglages "-PORG_SHORT_NAME=Club de l'Étang" -PORG_VARIANT=dev -PORG_APP_URL=https://dev.association.example
verifie "sigle avec espaces, apostrophe et accent, identifiant par défaut" \
  [ "$SORTIE" = "$(retenus asso.gestion.app.dev "Club de l'Étang dev" https://dev.association.example dev.association.example dev '/?source=android')" ]

echo "— réglages incorrects"
URL_DEV=(-PORG_VARIANT=dev -PORG_APP_URL=https://dev.association.example)
refuse "identifiant d'un seul mot" "ORG_ANDROID_APP_ID" -PORG_ANDROID_APP_ID=cne "${URL_DEV[@]}"
refuse "identifiant avec un tiret" "ORG_ANDROID_APP_ID" -PORG_ANDROID_APP_ID=org.exemple.mon-appli "${URL_DEV[@]}"
refuse "variante inconnue" "ORG_VARIANT" -PORG_VARIANT=test -PORG_APP_URL=https://dev.association.example
refuse "variante dev avec une adresse en http://" "ORG_VARIANT" -PORG_VARIANT=dev -PORG_APP_URL=http://localhost:8080
refuse "adresse sans hôte" "ORG_APP_URL" -PORG_APP_URL=https://
refuse "sigle de plus de 30 caractères" "ORG_SHORT_NAME" "-PORG_SHORT_NAME=Association des amis du grand étang" "${URL_DEV[@]}"
refuse "page de départ sans « / » initial" "ORG_START_PATH" '-PORG_START_PATH=dev-login?as=admin' "${URL_DEV[@]}"

echo "— noms retenus par les téléphones et dossier de ressources"
affiche() { grep -qxF -- "$1" <<< "$BRUT"; } # affiche <ligne> : la tâche « reglages » a affiché cette ligne, entière
reglages -PORG_APP_URL=https://association.example
verifie "sans réglage : preferences=org_notifications" affiche "preferences=org_notifications"
verifie "sans réglage : canal=org_rappels" affiche "canal=org_rappels"
verifie "sans réglage : habillage=aucun" affiche "habillage=aucun"
# Le numéro attendu se lit dans app/build.gradle.kts (il augmente à chaque APK distribué) : le test ne le recopie pas
NOM_VERSION="$(sed -n -E 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"([^"]+)".*/\1/p' "$ANDROID_DIR/app/build.gradle.kts" | head -n 1)"
CODE_VERSION="$(sed -n -E 's/^[[:space:]]*versionCode[[:space:]]*=[[:space:]]*([0-9]+).*/\1/p' "$ANDROID_DIR/app/build.gradle.kts" | head -n 1)"
verifie "numéro de version lu dans app/build.gradle.kts : « $NOM_VERSION » ($CODE_VERSION), un numéro et un entier" \
  eval '[[ "$NOM_VERSION" =~ ^[0-9]+(\.[0-9]+)*$ && "$CODE_VERSION" =~ ^[1-9][0-9]*$ ]]'
verifie "numéro de version : version=$NOM_VERSION ($CODE_VERSION)" affiche "version=$NOM_VERSION ($CODE_VERSION)"
reglages -PORG_APP_URL=https://association.example -PORG_ANDROID_PREFS_NAME=essai_notifications -PORG_ANDROID_CHANNEL_ID=essai_rappels
verifie "préférences choisies : preferences=essai_notifications" affiche "preferences=essai_notifications"
verifie "canal choisi : canal=essai_rappels" affiche "canal=essai_rappels"
verifie "   le reste de l'application ne change pas" [ "$SORTIE" = "$DEFAUT" ]
refuse "nom de préférences avec une espace" "ORG_ANDROID_PREFS_NAME" "-PORG_ANDROID_PREFS_NAME=a b" "${URL_DEV[@]}"
refuse "identifiant de canal avec « / »" "ORG_ANDROID_CHANNEL_ID" "-PORG_ANDROID_CHANNEL_ID=x/y" "${URL_DEV[@]}"
refuse "dossier de ressources introuvable" "ORG_ANDROID_BRANDING_DIR" "-PORG_ANDROID_BRANDING_DIR=$TMP/absent" "${URL_DEV[@]}"
# « app » existe depuis android/, d'où Gradle est lancé, mais pas depuis android/app/, où il lirait les ressources
refuse "dossier de ressources en chemin relatif" "ORG_ANDROID_BRANDING_DIR" "-PORG_ANDROID_BRANDING_DIR=app" "${URL_DEV[@]}"
verifie "   le message demande un chemin absolu" grep -qF "chemin absolu" <<< "$MESSAGES"

# Faux dossier de ressources : une icône d'une seule couleur, un texte, un fragment de manifeste
HABILLAGE="$TMP/habillage"
mkdir -p "$HABILLAGE/res/mipmap-mdpi" "$HABILLAGE/res/values"
python3 - "$HABILLAGE/res/mipmap-mdpi/ic_launcher.png" <<'PNG'
import struct, sys, zlib

def bloc(nom, donnees):
    return struct.pack(">I", len(donnees)) + nom + donnees + struct.pack(">I", zlib.crc32(nom + donnees))

lignes = (b"\x00" + b"\x1f\x6f\xb5" * 48) * 48  # 48 × 48 points d'une seule couleur
with open(sys.argv[1], "wb") as fichier:
    fichier.write(b"\x89PNG\r\n\x1a\n" + bloc(b"IHDR", struct.pack(">IIBBBBB", 48, 48, 8, 2, 0, 0, 0))
                  + bloc(b"IDAT", zlib.compress(lignes)) + bloc(b"IEND", b""))
PNG
cat > "$HABILLAGE/res/values/strings.xml" <<'XML'
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="notification_channel_name">Canal d\'essai</string>
</resources>
XML
cat > "$HABILLAGE/AndroidManifest.xml" <<'XML'
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application>
        <meta-data android:name="essai.habillage" android:value="oui" />
    </application>
</manifest>
XML
reglages -PORG_APP_URL=https://association.example "-PORG_ANDROID_BRANDING_DIR=$HABILLAGE"
verifie "dossier de ressources donné : habillage=<dossier>" affiche "habillage=$HABILLAGE"

AAPT="$(ls -d "$ANDROID_HOME"/build-tools/*/ 2>/dev/null | sort -V | tail -n 1)aapt"
APK="$ANDROID_DIR/app/build/outputs/apk/debug/app-debug.apk"
empreinte() { sha256sum | cut -d' ' -f1; }
construit() { # construit <libellé> [propriétés…] : APK de débogage, non distribuable
  local libelle="$1"; shift
  (cd "$ANDROID_DIR" && ./gradlew assembleDebug -PORG_APP_URL=https://association.example "$@" \
    --project-cache-dir "$TMP/cache" --console=plain -Dorg.gradle.daemon.idletimeout=60000 > "$TMP/construction" 2>&1); CODE=$?
  verifie "$libelle : APK de débogage construit (code $CODE)" eval '[ "$CODE" = "0" ] && [ -f "$APK" ]'
  [ "$CODE" = "0" ] || grep -v '^Picked up' "$TMP/construction" | tail -n 20 | sed 's/^/      /'
}
icone_apk() { unzip -p "$APK" 'res/mipmap-mdpi*/ic_launcher.png' 2> /dev/null | empreinte; }
texte_du_dossier() { "$AAPT" dump --values resources "$APK" 2> /dev/null | grep -qF "Canal d'essai"; }
fragment_du_dossier() { "$AAPT" dump xmltree "$APK" AndroidManifest.xml 2> /dev/null | grep -qF "essai.habillage"; }

rm -f "$APK"
construit "avec le dossier de ressources" "-PORG_ANDROID_BRANDING_DIR=$HABILLAGE"
verifie "   l'icône de l'APK est celle du dossier, octet pour octet" \
  [ "$(icone_apk)" = "$(empreinte < "$HABILLAGE/res/mipmap-mdpi/ic_launcher.png")" ]
verifie "   le texte du dossier remplace celui du dépôt (« Canal d'essai »)" texte_du_dossier
verifie "   le fragment de manifeste du dossier est fusionné" fragment_du_dossier
rm -f "$APK"
construit "sans le dossier de ressources"
verifie "   l'icône de l'APK est celle du dépôt" \
  [ "$(icone_apk)" = "$(empreinte < "$ANDROID_DIR/app/src/main/res/mipmap-mdpi/ic_launcher.png")" ]
verifie "   ni le texte ni le fragment du dossier n'y restent" \
  eval '[ -f "$APK" ] && ! texte_du_dossier && ! fragment_du_dossier'

echo
if [ "$ECHECS" = "0" ]; then echo "✅ Réglages de l'application Android : tout est conforme"; else echo "❌ $ECHECS vérification(s) en échec"; fi
exit "$ECHECS"
