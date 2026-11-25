#!/usr/bin/env bash
# Construit l'APK Android installable de l'application (distribution directe aux membres).
# - Télécharge automatiquement dans /tmp/gestion-association-android-toolchain un JDK 21, Gradle 8.11.1 et le SDK
#   Android 35 s'ils ne sont pas déjà installés sur la machine (aucun droit administrateur requis).
# - Génère et réutilise une clé de signature dédiée dans ~/.config/gestion-association/android-release.jks afin que
#   les mises à jour futures de l'APK puissent s'installer par-dessus la version précédente sans désinstallation.
#   Si l'APK précédent est encore à sa place, le script dit en dernière ligne si le nouveau le mettra à jour sans
#   désinstallation (scripts/android/verifier-mise-a-jour.sh : même identifiant, même signature, version supérieure).
#
# Usage :
#   ./scripts/android/build-apk.sh URL_SERVEUR           application de production → android/asso.apk
#   ./scripts/android/build-apk.sh --dev [URL_SERVEUR]   application « Asso dev » → android/asso-dev.apk
# Exemples :
#   ./scripts/android/build-apk.sh https://association.example
#   ./scripts/android/build-apk.sh --dev
#
# L'adresse du serveur (le site de l'association) est obligatoire : en argument, ou dans la variable ORG_APP_URL.
#
# --dev : application de l'environnement de développement sur Azure (README « Environnement de développement »).
# Identifiant suffixé « .dev » (asso.gestion.app.dev) : elle s'installe à côté de l'application de production.
# Sans push ni interrogation du serveur en arrière-plan. Sans adresse en argument, celle de l'application de dev est
# lue dans .env.azure (DEV_WEB_URI, écrite par scripts/azure/deploy.sh --infra).
#
# Réglages de l'association — variables d'environnement du terminal (ce script ne lit pas .env.azure pour elles),
# facultatives sauf l'adresse :
#   ORG_APP_URL               adresse du serveur, si elle n'est pas donnée en argument (aucune valeur par défaut).
#                             Son hôte est aussi celui des liens que l'application propose d'ouvrir (liens des e-mails).
#   ORG_SHORT_NAME            nom affiché sous l'icône (défaut : Asso ; « Asso dev » et « Asso local » pour les variantes).
#   ORG_ANDROID_APP_ID        identifiant de l'application (défaut : asso.gestion.app), ex. org.exemple.planning.
#                             ⚠ Un identifiant différent = une AUTRE application : elle s'installe À CÔTÉ de celle déjà
#                             présente sur le téléphone, sans reprendre sa connexion ni ses réglages, et ne la met pas à
#                             jour. Ne le changez donc jamais pour une application déjà distribuée. Une mise à jour
#                             exige le même identifiant ET la même clé de signature.
#   ORG_KEYSTORE_FILE, ORG_KEYSTORE_PASSWORD, ORG_KEY_ALIAS, ORG_KEY_PASSWORD   clé de signature fournie (sinon : clé
#                             créée une fois dans ~/.config/gestion-association/, à conserver précieusement).
#   ORG_GOOGLE_SERVICES_FILE  google-services.json du projet Firebase (push) ; il doit déclarer ORG_ANDROID_APP_ID.
#   ORG_APK_OUT, ORG_START_PATH, ORG_ANDROID_TOOLCHAIN   fichier produit, page de départ, dossier de la chaîne d'outils.
# Les icônes et le logo de l'écran « Connexion impossible » se produisent à partir du logo de l'association, avant la
# construction : ./scripts/android/icones.sh <logo.png | logo.svg>.
# Exemple : ORG_SHORT_NAME=CNE ORG_ANDROID_APP_ID=org.exemple.cne ./scripts/android/build-apk.sh https://planning.cne.example

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ANDROID_DIR="$REPO_ROOT/android"
VARIANT=""
if [[ "${1:-}" == "--dev" ]]; then
  VARIANT="dev"
  shift
  APP_URL="${1:-}"
  if [[ -z "$APP_URL" ]]; then
    ENV_FILE="${ORG_ENV_FILE:-$REPO_ROOT/.env.azure}"
    [[ -f "$ENV_FILE" ]] && APP_URL="$(sed -n "s/^DEV_WEB_URI='\{0,1\}\([^']*\)'\{0,1\}\$/\1/p" "$ENV_FILE" | tail -n 1)"
  fi
  if [[ "$APP_URL" != https://* ]]; then
    echo "Adresse de l'application de dev inconnue : donnez-la en argument (https://…), ou créez le dev (./scripts/azure/deploy.sh --infra)." >&2
    exit 2
  fi
  OUT_APK="${ORG_APK_OUT:-$ANDROID_DIR/asso-dev.apk}"
else
  APP_URL="${1:-${ORG_APP_URL:-}}"
  if [[ "$APP_URL" != https://* && "$APP_URL" != http://* ]]; then
    echo "Adresse du site de l'association obligatoire : donnez-la en argument (./scripts/android/build-apk.sh https://association.example)" \
         "ou dans la variable ORG_APP_URL." >&2
    exit 2
  fi
  OUT_APK="${ORG_APK_OUT:-$ANDROID_DIR/asso.apk}"
fi

NOM_APPLI="${ORG_SHORT_NAME:-Asso}"

TOOLCHAIN_DIR="${ORG_ANDROID_TOOLCHAIN:-/tmp/gestion-association-android-toolchain}"
mkdir -p "$TOOLCHAIN_DIR"

# 1. JDK 21 (Gradle 8.11 / AGP 8.7 requièrent Java 17 à 23)
need_jdk21=true
if [[ -n "${JAVA_HOME:-}" && -x "$JAVA_HOME/bin/java" ]]; then
  # Ligne « … version "21.0.1" » : pas forcément la première (« Picked up JAVA_TOOL_OPTIONS… » la précède parfois)
  ver="$("$JAVA_HOME/bin/java" -version 2>&1 | grep -m1 'version "' | sed -E 's/.*"([0-9]+).*/\1/' || true)"
  if [[ "$ver" -ge 17 && "$ver" -le 23 ]]; then
    need_jdk21=false
  fi
fi

if $need_jdk21; then
  JDK_DIR="$TOOLCHAIN_DIR/jdk-21"
  if [[ ! -x "$JDK_DIR/bin/java" ]]; then
    echo "▶ Téléchargement de Temurin JDK 21 (x64)…"
    mkdir -p "$JDK_DIR"
    curl -fsSL "https://api.adoptium.net/v3/binary/latest/21/ga/linux/x64/jdk/hotspot/normal/eclipse" \
      | tar -xz -C "$JDK_DIR" --strip-components=1
  fi
  export JAVA_HOME="$JDK_DIR"
fi
export PATH="$JAVA_HOME/bin:$PATH"

# 2. Android SDK (commandlinetools + platform-35 + build-tools;35.0.0)
if [[ -z "${ANDROID_HOME:-}" || ! -d "${ANDROID_HOME:-}" ]]; then
  export ANDROID_HOME="$TOOLCHAIN_DIR/android-sdk"
fi
export ANDROID_SDK_ROOT="$ANDROID_HOME"

SDKMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
if [[ ! -x "$SDKMANAGER" ]]; then
  echo "▶ Téléchargement des outils Android SDK…"
  mkdir -p "$ANDROID_HOME/cmdline-tools"
  TMP_ZIP="$TOOLCHAIN_DIR/cmdline-tools.zip"
  curl -fsSL "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip" -o "$TMP_ZIP"
  unzip -q -o "$TMP_ZIP" -d "$ANDROID_HOME/cmdline-tools"
  rm -rf "$ANDROID_HOME/cmdline-tools/latest" "$TMP_ZIP"
  mv "$ANDROID_HOME/cmdline-tools/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
fi

if [[ ! -d "$ANDROID_HOME/platforms/android-35" || ! -d "$ANDROID_HOME/build-tools/35.0.0" ]]; then
  echo "▶ Installation d'Android SDK 35 et Build-Tools 35.0.0…"
  yes | "$SDKMANAGER" --licenses >/dev/null || true
  "$SDKMANAGER" --install "platform-tools" "platforms;android-35" "build-tools;35.0.0" >/dev/null
fi

# 3. Gradle 8.11.1 (et initialisation du Gradle Wrapper si absent)
GRADLE_VERSION="8.11.1"
GRADLE_BIN="$TOOLCHAIN_DIR/gradle-$GRADLE_VERSION/bin/gradle"
if [[ ! -x "$ANDROID_DIR/gradlew" ]]; then
  if [[ ! -x "$GRADLE_BIN" ]]; then
    echo "▶ Téléchargement de Gradle $GRADLE_VERSION…"
    curl -fsSL "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" -o "$TOOLCHAIN_DIR/gradle.zip"
    unzip -q -o "$TOOLCHAIN_DIR/gradle.zip" -d "$TOOLCHAIN_DIR"
    rm -f "$TOOLCHAIN_DIR/gradle.zip"
  fi
  (cd "$ANDROID_DIR" && "$GRADLE_BIN" wrapper --gradle-version "$GRADLE_VERSION" -q)
fi

# 4. Clé de signature persistante (hors dépôt Git) pour les mises à jour directes d'APK
# Champ du certificat de la clé : lettres sans accent, chiffres, espaces, « . » et « - » (keytool interprète la virgule,
# le signe égal, les guillemets…) ; rien d'utilisable : la valeur par défaut. Ne sert qu'à la création de la clé.
nom_certificat() {
  local texte
  texte="$(printf '%s' "$1" | iconv -f UTF-8 -t ASCII//TRANSLIT 2>/dev/null | tr -cd 'A-Za-z0-9 .-' || true)"
  texte="${texte#"${texte%%[! ]*}"}"
  printf '%s' "${texte:-$2}"
}
if [[ -z "${ORG_KEYSTORE_FILE:-}" ]]; then
  KEY_DIR="${XDG_CONFIG_HOME:-$HOME/.config}/gestion-association"
  mkdir -p "$KEY_DIR"
  chmod 700 "$KEY_DIR"
  ORG_KEYSTORE_FILE="$KEY_DIR/android-release.jks"
  PASS_FILE="$KEY_DIR/android-release.pass"
  if [[ ! -f "$PASS_FILE" ]]; then
    head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 24 > "$PASS_FILE"
    chmod 600 "$PASS_FILE"
  fi
  KS_PASS="$(cat "$PASS_FILE")"
  ORG_KEYSTORE_PASSWORD="$KS_PASS"
  ORG_KEY_ALIAS="gestionassociation"
  ORG_KEY_PASSWORD="$KS_PASS"
  if [[ ! -f "$ORG_KEYSTORE_FILE" ]]; then
    echo "▶ Création de la clé de signature Android dans $ORG_KEYSTORE_FILE…"
    "$JAVA_HOME/bin/keytool" -genkeypair -v \
      -keystore "$ORG_KEYSTORE_FILE" \
      -alias "$ORG_KEY_ALIAS" \
      -keyalg RSA -keysize 2048 -validity 10000 \
      -storepass "$ORG_KEYSTORE_PASSWORD" \
      -keypass "$ORG_KEY_PASSWORD" \
      -dname "CN=$(nom_certificat "${ORG_SHORT_NAME:-}" "Asso"), O=$(nom_certificat "${ORG_NAME:-}" "Mon association"), C=FR" >/dev/null 2>&1
    chmod 600 "$ORG_KEYSTORE_FILE"
  fi
fi
# Gradle (android/app/build.gradle.kts) lit la clé de signature dans l'environnement
for nom in KEYSTORE_FILE KEYSTORE_PASSWORD KEY_ALIAS KEY_PASSWORD; do
  if [[ -v "ORG_$nom" ]]; then
    export "ORG_$nom"
  fi
done

# 5. Notifications push (Firebase Cloud Messaging) : google-services.json du projet Firebase, hors dépôt Git
#    (installé par scripts/android/setup-push.sh). Sans lui, l'APK interroge le serveur périodiquement (sans push).
GOOGLE_SERVICES="${ORG_GOOGLE_SERVICES_FILE:-${XDG_CONFIG_HOME:-$HOME/.config}/gestion-association/google-services.json}"
[[ -f "$GOOGLE_SERVICES" ]] || GOOGLE_SERVICES="$ANDROID_DIR/app/google-services.json"
PUSH_ARGS=()
if [[ "$VARIANT" == "dev" ]]; then
  echo "▶ Application « $NOM_APPLI dev » : sans notifications push ni interrogation en arrière-plan"
elif [[ "$APP_URL" == http://* ]]; then
  echo "▶ APK de test local (http) : sans notifications push"
elif [[ -f "$GOOGLE_SERVICES" ]]; then
  PUSH_ARGS=(-PORG_GOOGLE_SERVICES="$GOOGLE_SERVICES")
  echo "▶ Notifications push activées (projet Firebase de $GOOGLE_SERVICES)"
else
  echo "⚠ Notifications push désactivées : aucun google-services.json (voir scripts/android/setup-push.sh)" >&2
fi

# 6. Identité de l'application : propriétés transmises seulement si la variable est renseignée (sinon Gradle garde ses
#    valeurs par défaut : android/app/build.gradle.kts)
IDENTITE_ARGS=()
[[ -z "${ORG_SHORT_NAME:-}" ]] || IDENTITE_ARGS+=(-PORG_SHORT_NAME="$ORG_SHORT_NAME")
[[ -z "${ORG_ANDROID_APP_ID:-}" ]] || IDENTITE_ARGS+=(-PORG_ANDROID_APP_ID="$ORG_ANDROID_APP_ID")

# 7. Compilation de l'APK release signé (dans un répertoire build hors dépôt pour garder git propre)
echo "▶ Compilation de l'APK Android « $NOM_APPLI » ($APP_URL)…"
GRADLE_BUILD_ROOT="$TOOLCHAIN_DIR/build-cache"
(
  cd "$ANDROID_DIR"
  ./gradlew assembleRelease \
    -PORG_APP_URL="$APP_URL" \
    -PORG_VARIANT="$VARIANT" \
    -PORG_START_PATH="${ORG_START_PATH:-}" \
    ${PUSH_ARGS[@]+"${PUSH_ARGS[@]}"} \
    ${IDENTITE_ARGS[@]+"${IDENTITE_ARGS[@]}"} \
    --project-cache-dir "$GRADLE_BUILD_ROOT/.gradle" \
    --no-daemon -q
)

BUILT_APK="$ANDROID_DIR/app/build/outputs/apk/release/app-release.apk"

# 8. L'APK précédent est encore là (même fichier de sortie) : le nouveau se posera-t-il par-dessus l'application déjà
#    distribuée, sans désinstallation (même identifiant, même signature, version au moins égale) ? Le résultat est
#    affiché en dernière ligne ; un refus n'empêche pas la construction. Sans les outils du SDK : pas de vérification.
MISE_A_JOUR=""
if [[ -f "$OUT_APK" ]]; then
  MISE_A_JOUR="$("$REPO_ROOT/scripts/android/verifier-mise-a-jour.sh" "$OUT_APK" "$BUILT_APK" 2>&1)" \
    || [[ $? -eq 1 ]] || MISE_A_JOUR=""
fi

cp -f "$BUILT_APK" "$OUT_APK"
rm -rf "$ANDROID_DIR/.gradle" "$ANDROID_DIR/.kotlin" "$ANDROID_DIR/build" "$ANDROID_DIR/app/build"

echo "✅ APK prêt : $OUT_APK ($(du -h "$OUT_APK" | cut -f1))"
if [[ -n "$MISE_A_JOUR" ]]; then
  echo "Par rapport à l'APK précédent ($(basename "$OUT_APK")) :"
  echo "$MISE_A_JOUR"
fi
