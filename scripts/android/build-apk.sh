#!/usr/bin/env bash
# Construit l'APK Android installable de l'application (distribution directe aux membres).
# - Télécharge automatiquement dans /tmp/gestion-association-android-toolchain un JDK 21 et le SDK Android 37 s'ils ne
#   sont pas déjà installés sur la machine (aucun droit administrateur requis). Gradle est celui du wrapper versionné
#   (android/gradlew, version fixée par android/gradle/wrapper/gradle-wrapper.properties), qui le télécharge lui-même.
# - Signe l'APK avec la clé de signature de l'application, toujours la même, afin que les mises à jour s'installent
#   par-dessus la version précédente sans désinstallation. La clé (android-release.jks) et son mot de passe
#   (android-release.pass) sont cherchés dans le dossier du dépôt, .config/gestion-association/ (ignoré par git), sinon
#   dans ~/.config/gestion-association/ (et, juste avant lui, dans $XDG_CONFIG_HOME/gestion-association/ si cette
#   variable est définie) : scripts/android/emplacement-config.sh.
#   La clé existe à plusieurs endroits et diffère, ou l'un des deux fichiers manque : le script s'arrête avant de
#   télécharger ou de compiler quoi que ce soit. Une clé n'est créée que s'il n'y en a NULLE PART ; elle l'est dans
#   .config/gestion-association/ du dépôt, et il faut alors la SAUVEGARDER ailleurs (« git clean -fdx » ou la
#   suppression du dossier du dépôt l'emporterait ; sans elle, plus de mise à jour possible de l'application installée).
#   Si l'APK précédent est encore à sa place, le script dit en dernière ligne si le nouveau le mettra à jour sans
#   désinstallation (scripts/android/verifier-mise-a-jour.sh : même identifiant, même signature, version supérieure).
#
# Usage :
#   ./scripts/android/build-apk.sh [URL_SERVEUR]         application de production → android/asso.apk
#   ./scripts/android/build-apk.sh --dev [URL_SERVEUR]   application « Asso dev » → android/asso-dev.apk
# Exemples :
#   ./scripts/android/build-apk.sh https://association.example
#   ./scripts/android/build-apk.sh                       (adresse et réglages lus dans android.env, ci-dessous)
#   ./scripts/android/build-apk.sh --dev
#
# L'adresse du serveur (le site de l'association) est obligatoire : en argument, ou dans la variable ORG_APP_URL.
#
# --dev : application de l'environnement de développement sur Azure (docs/deploiement-azure.md, « Environnement de
# développement »). Identifiant suffixé « .dev » (asso.gestion.app.dev) : elle s'installe à côté de l'application de
# production. Sans push ni interrogation du serveur en arrière-plan. Sans adresse en argument, celle de l'application
# de dev est lue dans .env.azure (DEV_WEB_URI, écrite par scripts/azure/deploy.sh --infra).
#
# Réglages de l'association — variables d'environnement du terminal (ce script ne lit pas .env.azure pour elles),
# facultatives sauf l'adresse. Pour ne pas les retaper à chaque construction, écrivez-les dans le fichier
# .config/gestion-association/android.env du dépôt (ignoré par git ; sinon celui de ~/.config/gestion-association/),
# une ligne ORG_<NOM>=<valeur> par réglage : le script les reprend, sans jamais exécuter ce fichier, et nomme les
# variables reprises (jamais leur valeur). Toute autre ligne, hors commentaire (#) et ligne vide, arrête le script avant
# toute construction. Une variable du terminal l'emporte sur le fichier. Ce fichier ne porte aucun secret : ni mot de
# passe, ni clé. ORG_ANDROID_ENV_FILE désigne un autre fichier (/dev/null : aucun).
#   ORG_APP_URL               adresse du serveur, si elle n'est pas donnée en argument (aucune valeur par défaut).
#                             Son hôte est aussi celui des liens que l'application propose d'ouvrir (liens des e-mails).
#   ORG_SHORT_NAME            nom affiché sous l'icône (défaut : Asso ; « Asso dev » et « Asso local » pour les variantes).
#   ORG_ANDROID_APP_ID        identifiant de l'application (défaut : asso.gestion.app), ex. org.exemple.planning.
#                             ⚠ Un identifiant différent = une AUTRE application : elle s'installe À CÔTÉ de celle déjà
#                             présente sur le téléphone, sans reprendre sa connexion ni ses réglages, et ne la met pas à
#                             jour. Ne le changez donc jamais pour une application déjà distribuée. Une mise à jour
#                             exige le même identifiant ET la même clé de signature.
#   ORG_ANDROID_PREFS_NAME, ORG_ANDROID_CHANNEL_ID   nom du fichier de préférences et identifiant du canal de
#                             notification (défauts : android/app/build.gradle.kts) — à ne régler que pour reprendre
#                             ceux d'une application déjà distribuée.
#   ORG_ANDROID_BRANDING_DIR  dossier de ressources de l'association — l'habillage — (res/… : icônes, logo, textes ;
#                             et, facultatif, un fragment AndroidManifest.xml), hors des fichiers suivis. Défaut : le
#                             dossier android/ de .config/gestion-association/ du dépôt, sinon celui du dossier
#                             personnel (mêmes dossiers, même ordre que android.env), s'il existe. Un chemin relatif
#                             part de la racine du dépôt (Gradle reçoit toujours un chemin absolu). Un dossier DÉSIGNÉ
#                             par cette variable et absent, ou vide (ni ressource ni fragment), arrête le script avant
#                             toute construction. ⚠ Tout ce dossier entre dans l'APK signé, et son fragment de
#                             manifeste y est fusionné (autorisations, activités…) : il a le pouvoir du code — à relire
#                             comme tel. Le script annonce toujours, avant de compiler, « Habillage : <dossier> — N
#                             ressources, fragment de manifeste : oui / non », ou « Habillage : aucun ».
#   ORG_KEYSTORE_FILE, ORG_KEYSTORE_PASSWORD, ORG_KEY_ALIAS, ORG_KEY_PASSWORD   clé de signature fournie (sinon : celle
#                             de .config/gestion-association/ dans le dépôt, sinon de ~/.config/gestion-association/ ;
#                             à conserver précieusement, avec une sauvegarde hors du dépôt). Un chemin relatif part
#                             de la racine du dépôt ; un fichier introuvable arrête le script avant toute construction.
#   ORG_KEY_ALIAS             seule : alias de la clé du dossier de configuration (défaut : gestionassociation) — celui
#                             d'une clé créée avant, sous un autre alias.
#   ORG_GOOGLE_SERVICES_FILE  google-services.json du projet Firebase (push) ; il doit déclarer ORG_ANDROID_APP_ID.
#                             Sinon : .config/gestion-association/ du dépôt, ~/.config/gestion-association/, puis
#                             android/app/.
#   ORG_APK_NAME              nom des fichiers produits (défaut : asso) : android/<nom>.apk, <nom>-dev.apk et, pour
#                             test-local.sh, <nom>-local.apk. Lettres sans accent, chiffres, « . », « _ », « - ».
#   ORG_APK_OUT, ORG_START_PATH, ORG_ANDROID_TOOLCHAIN   fichier produit (l'emporte sur ORG_APK_NAME), page de départ,
#                             dossier de la chaîne d'outils.
# Outils téléchargés (ce ne sont pas des fichiers de configuration) : pour les garder dans le dossier du dépôt, par
# exemple ORG_ANDROID_TOOLCHAIN="$PWD/.outils/android-toolchain" (JDK, SDK) et GRADLE_USER_HOME="$PWD/.outils/gradle-home"
# (Gradle et ses dépendances ; par défaut ~/.gradle), après avoir ajouté « .outils/ » à .gitignore.
# Les icônes et le logo de l'écran « Connexion impossible » d'une association se rangent dans son dossier d'habillage
# (ORG_ANDROID_BRANDING_DIR, ci-dessus), jamais dans android/app/src/main/res/, dont les images neutres sont suivies
# par git. ./scripts/android/icones.sh <logo.png | logo.svg> les y produit à partir du logo, avant la construction.
# Exemple : ORG_SHORT_NAME=CNE ORG_ANDROID_APP_ID=org.exemple.cne ./scripts/android/build-apk.sh https://planning.cne.example

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ANDROID_DIR="$REPO_ROOT/android"

# Réglages de l'association écrits dans android.env (dossier de configuration) : repris avant toute autre lecture,
# comme s'ils venaient du terminal — qui l'emporte
# shellcheck source=emplacement-config.sh
. "$REPO_ROOT/scripts/android/emplacement-config.sh"
if ! reglages_locaux "$REPO_ROOT"; then
  echo "  Rien n'a été téléchargé, compilé ni créé." >&2
  exit 2
fi

# Nom des fichiers produits : un simple nom de fichier, jamais un chemin
nom_de_fichier() { local LC_ALL=C; [[ "$1" =~ ^[A-Za-z0-9][A-Za-z0-9._-]{0,39}$ ]]; }
NOM_APK="${ORG_APK_NAME:-asso}"
if ! nom_de_fichier "$NOM_APK"; then
  echo "ORG_APK_NAME : « $NOM_APK » n'est pas un nom de fichier — lettres sans accent, chiffres, « . », « _ » et « - »," \
       "40 caractères au plus, en commençant par une lettre ou un chiffre (exemple : ORG_APK_NAME=club → android/club.apk)." \
       "Rien n'a été téléchargé, compilé ni créé." >&2
  exit 2
fi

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
  OUT_APK="${ORG_APK_OUT:-$ANDROID_DIR/$NOM_APK-dev.apk}"
else
  APP_URL="${1:-${ORG_APP_URL:-}}"
  if [[ "$APP_URL" != https://* && "$APP_URL" != http://* ]]; then
    echo "Adresse du site de l'association obligatoire : donnez-la en argument (./scripts/android/build-apk.sh https://association.example)" \
         "ou dans la variable ORG_APP_URL." >&2
    exit 2
  fi
  OUT_APK="${ORG_APK_OUT:-$ANDROID_DIR/$NOM_APK.apk}"
fi

NOM_APPLI="${ORG_SHORT_NAME:-Asso}"

# 0. Clé de signature : où est-elle ? Dossier du dépôt (.config/gestion-association/), sinon dossier personnel. Décidé
#    avant tout téléchargement : deux clés différentes, ou une clé et un mot de passe dépareillés, arrêtent le script ici.
#    Clé fournie (ORG_KEYSTORE_FILE) : un chemin relatif — écrit dans android.env, par exemple — part de la racine du
#    dépôt, et le fichier doit exister. Sans lui, Gradle signerait l'APK de la clé de débogage du poste, sans un mot.
cle_fournie_presente() { # cle_fournie_presente <fin du message>
  [[ -f "$ORG_KEYSTORE_FILE" && -r "$ORG_KEYSTORE_FILE" ]] && return 0
  echo "✖ ORG_KEYSTORE_FILE : clé de signature introuvable ou illisible — fichier cherché : $ORG_KEYSTORE_FILE" >&2
  echo "  (un chemin relatif part de la racine du dépôt). Sans cette clé, l'APK serait signé d'une clé de débogage et" \
       "ne mettrait pas à jour l'application installée : corrigez le chemin, ou retirez la variable pour prendre la" \
       "clé du dossier de configuration." >&2
  echo "  $1" >&2
  exit 2
}
CLE_A_CREER=0
if [[ -z "${ORG_KEYSTORE_FILE:-}" ]]; then
  if ! cle_de_signature "$REPO_ROOT"; then
    echo "  Rien n'a été téléchargé, compilé ni créé." >&2
    exit 2
  fi
else
  [[ "$ORG_KEYSTORE_FILE" == /* ]] || ORG_KEYSTORE_FILE="$REPO_ROOT/$ORG_KEYSTORE_FILE"
  cle_fournie_presente "Rien n'a été téléchargé, compilé ni créé."
fi

# 0 bis. Habillage — dossier de ressources de l'association : celui que désigne ORG_ANDROID_BRANDING_DIR (un chemin
#    relatif part de la racine du dépôt : Gradle n'accepte qu'un chemin absolu), sinon le premier dossier android/ des
#    dossiers de configuration (dépôt, puis dossier personnel : comme android.env). Décidé avant tout téléchargement :
#    désigné et absent, ou vide, il arrête le script ici — l'APK sortirait sous l'apparence générique du dépôt, bien
#    signé, sans un mot.
HABILLAGE="${ORG_ANDROID_BRANDING_DIR:-}"
HABILLAGE_RESSOURCES=0
HABILLAGE_FRAGMENT="non"
if [[ -n "$HABILLAGE" ]]; then
  [[ "$HABILLAGE" == /* ]] || HABILLAGE="$REPO_ROOT/$HABILLAGE"
else
  config_dossiers "$REPO_ROOT"
  for dossier in "${CONFIG_DOSSIERS[@]}"; do
    if [[ -d "$dossier/android" ]]; then HABILLAGE="$dossier/android"; break; fi
  done
fi
HABILLAGE_VIDE=1
if [[ -d "$HABILLAGE" ]]; then
  [[ ! -d "$HABILLAGE/res" ]] || HABILLAGE_RESSOURCES="$(find -L "$HABILLAGE/res" -type f | wc -l)"
  [[ ! -f "$HABILLAGE/AndroidManifest.xml" ]] || HABILLAGE_FRAGMENT="oui"
  if (( HABILLAGE_RESSOURCES > 0 )) || [[ "$HABILLAGE_FRAGMENT" == oui ]]; then HABILLAGE_VIDE=0; fi
fi
if [[ -n "${ORG_ANDROID_BRANDING_DIR:-}" ]] && (( HABILLAGE_VIDE )); then
  if [[ -d "$HABILLAGE" ]]; then
    echo "✖ ORG_ANDROID_BRANDING_DIR : dossier d'habillage vide — ni fichier sous res/, ni AndroidManifest.xml dans : $HABILLAGE" >&2
  else
    echo "✖ ORG_ANDROID_BRANDING_DIR : dossier d'habillage introuvable — dossier cherché : $HABILLAGE" >&2
  fi
  echo "  (un chemin relatif part de la racine du dépôt). Sans lui, l'APK sortirait sous l'apparence générique du dépôt" \
       "(icônes, logo, textes) et sans le fragment de manifeste de l'association : corrigez le chemin, ou retirez la" \
       "variable pour prendre le dossier android/ du dossier de configuration." >&2
  echo "  Rien n'a été téléchargé, compilé ni créé." >&2
  exit 2
fi

TOOLCHAIN_DIR="${ORG_ANDROID_TOOLCHAIN:-/tmp/gestion-association-android-toolchain}"
mkdir -p "$TOOLCHAIN_DIR"

# 1. JDK 21, sauf si JAVA_HOME désigne déjà un Java 17 à 23 (Gradle du wrapper, AGP 9.5)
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

# 2. Android SDK (commandlinetools + platforms;android-37.0 + build-tools;36.0.0, ceux qu'attend AGP 9.5)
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

if [[ ! -d "$ANDROID_HOME/platforms/android-37.0" || ! -d "$ANDROID_HOME/build-tools/36.0.0" ]]; then
  echo "▶ Installation d'Android SDK 37 et Build-Tools 36.0.0…"
  yes | "$SDKMANAGER" --licenses >/dev/null || true
  "$SDKMANAGER" --install "platform-tools" "platforms;android-37.0" "build-tools;36.0.0" >/dev/null
fi

# 3. Clé de signature persistante pour les mises à jour directes d'APK : celle trouvée à l'étape 0, créée seulement
#    s'il n'y en avait nulle part (dans le dossier du dépôt, ignoré par git)
# Champ du certificat de la clé : lettres sans accent, chiffres, espaces, « . » et « - » (keytool interprète la virgule,
# le signe égal, les guillemets…) ; rien d'utilisable : la valeur par défaut. Ne sert qu'à la création de la clé.
nom_certificat() {
  local texte
  texte="$(printf '%s' "$1" | iconv -f UTF-8 -t ASCII//TRANSLIT 2>/dev/null | tr -cd 'A-Za-z0-9 .-' || true)"
  texte="${texte#"${texte%%[! ]*}"}"
  printf '%s' "${texte:-$2}"
}
if [[ -z "${ORG_KEYSTORE_FILE:-}" ]]; then
  # Recherche refaite ici : une clé copiée pendant les téléchargements ci-dessus n'est ni écrasée ni doublée
  if ! cle_de_signature "$REPO_ROOT"; then
    echo "  Rien n'a été compilé ni créé." >&2
    exit 2
  fi
  ORG_KEYSTORE_FILE="$CLE_DOSSIER/android-release.jks"
  PASS_FILE="$CLE_DOSSIER/android-release.pass"
  ORG_KEY_ALIAS="${ORG_KEY_ALIAS:-gestionassociation}"
  if (( CLE_A_CREER )); then
    echo "▶ Création de la clé de signature Android dans $ORG_KEYSTORE_FILE…"
    mkdir -p "$CLE_DOSSIER"
    chmod 700 "$CLE_DOSSIER"
    ( umask 077; head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 24 > "$PASS_FILE" )
  fi
  ORG_KEYSTORE_PASSWORD="$(cat "$PASS_FILE")"
  # shellcheck disable=SC2034  # exporté plus bas, avec les trois autres, pour Gradle
  ORG_KEY_PASSWORD="$ORG_KEYSTORE_PASSWORD"
  if (( CLE_A_CREER )); then
    # Un échec ne laisse ni clé incomplète ni mot de passe sans clé (la construction suivante s'y arrêterait).
    # Le mot de passe est lu par keytool dans son fichier : il ne passe pas sur la ligne de commande.
    if ! "$JAVA_HOME/bin/keytool" -genkeypair -v \
      -keystore "$ORG_KEYSTORE_FILE" \
      -alias "$ORG_KEY_ALIAS" \
      -keyalg RSA -keysize 2048 -validity 10000 \
      -storepass:file "$PASS_FILE" \
      -keypass:file "$PASS_FILE" \
      -dname "CN=$(nom_certificat "${ORG_SHORT_NAME:-}" "Asso"), O=$(nom_certificat "${ORG_NAME:-}" "Mon association"), C=FR" >/dev/null 2>&1; then
      rm -f "$ORG_KEYSTORE_FILE" "$PASS_FILE"
      echo "✖ La clé de signature n'a pas pu être créée (keytool, $ORG_KEYSTORE_FILE) : rien n'a été compilé." >&2
      exit 1
    fi
    chmod 600 "$ORG_KEYSTORE_FILE" "$PASS_FILE"
    echo "⚠ SAUVEGARDEZ cette clé et son mot de passe HORS du dossier du dépôt (android-release.jks et" \
         "android-release.pass de $CLE_DOSSIER) : un « git clean -fdx » ou la suppression du dossier du dépôt les" \
         "emporterait, et sans eux plus aucune mise à jour de l'application installée n'est possible (il faudrait la" \
         "désinstaller de chaque téléphone)." >&2
  else
    echo "▶ Clé de signature : $ORG_KEYSTORE_FILE"
  fi
  if [[ "$CLE_DOSSIER" == "$(config_depot "$REPO_ROOT")" ]]; then
    config_avertit_git "$REPO_ROOT" "$PASS_FILE"
  fi
else
  # Contrôle refait ici : une clé fournie retirée pendant les téléchargements ci-dessus arrête la construction
  cle_fournie_presente "Rien n'a été compilé ni créé."
fi
# Gradle (android/app/build.gradle.kts) lit la clé de signature dans l'environnement
for nom in KEYSTORE_FILE KEYSTORE_PASSWORD KEY_ALIAS KEY_PASSWORD; do
  if [[ -v "ORG_$nom" ]]; then
    export "ORG_$nom"
  fi
done

# 4. Notifications push (Firebase Cloud Messaging) : google-services.json du projet Firebase, jamais versionné
#    (installé par scripts/android/setup-push.sh dans .config/gestion-association/ du dépôt ; cherché ensuite dans
#    ~/.config/gestion-association/, puis dans android/app/). Sans lui, l'APK interroge le serveur périodiquement
#    (sans push).
projet_firebase "$REPO_ROOT"
GOOGLE_SERVICES="$PROJET_FIREBASE"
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

# 5. Identité de l'application : propriétés transmises seulement si la variable est renseignée (sinon Gradle garde ses
#    valeurs par défaut : android/app/build.gradle.kts)
IDENTITE_ARGS=()
[[ -z "${ORG_SHORT_NAME:-}" ]] || IDENTITE_ARGS+=(-PORG_SHORT_NAME="$ORG_SHORT_NAME")
[[ -z "${ORG_ANDROID_APP_ID:-}" ]] || IDENTITE_ARGS+=(-PORG_ANDROID_APP_ID="$ORG_ANDROID_APP_ID")
[[ -z "${ORG_ANDROID_PREFS_NAME:-}" ]] || IDENTITE_ARGS+=(-PORG_ANDROID_PREFS_NAME="$ORG_ANDROID_PREFS_NAME")
[[ -z "${ORG_ANDROID_CHANNEL_ID:-}" ]] || IDENTITE_ARGS+=(-PORG_ANDROID_CHANNEL_ID="$ORG_ANDROID_CHANNEL_ID")
# Habillage retenu à l'étape 0 bis : toujours annoncé — c'est le seul témoin, à chaque construction, de ce qui entre
# dans l'APK en plus des fichiers du dépôt (ressources et fragment de manifeste : à relire comme du code)
if [[ -z "$HABILLAGE" ]]; then
  echo "▶ Habillage : aucun (apparence générique du dépôt)"
else
  IDENTITE_ARGS+=(-PORG_ANDROID_BRANDING_DIR="$HABILLAGE")
  pluriel="s"; (( HABILLAGE_RESSOURCES > 1 )) || pluriel=""
  echo "▶ Habillage : $HABILLAGE — $HABILLAGE_RESSOURCES ressource$pluriel, fragment de manifeste : $HABILLAGE_FRAGMENT"
  if (( HABILLAGE_VIDE )); then
    echo "⚠ Ce dossier d'habillage est vide (ni fichier sous res/, ni AndroidManifest.xml) : l'APK aura l'apparence" \
         "générique du dépôt. Remplissez-le, ou supprimez-le." >&2
  fi
fi

# 6. Compilation de l'APK release signé (dans un répertoire build hors dépôt pour garder git propre)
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

# 7. L'APK précédent est encore là (même fichier de sortie) : le nouveau se posera-t-il par-dessus l'application déjà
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
