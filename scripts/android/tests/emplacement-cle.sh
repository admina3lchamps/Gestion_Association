#!/usr/bin/env bash
# Emplacement des fichiers de configuration de l'application Android : clé de signature (android-release.jks), son mot
# de passe (android-release.pass) et projet Firebase (google-services.json).
# scripts/android/build-apk.sh et setup-push.sh les cherchent d'abord dans le dossier du dépôt
# (.config/gestion-association/, ignoré par git), sinon dans le dossier personnel ($XDG_CONFIG_HOME/gestion-association/
# si cette variable est définie, puis ~/.config/gestion-association/).
#
# 1. Clé dans le dépôt seul, dans le dossier personnel seul (installation existante : rien ne change), aux deux
#    endroits et identique : la construction se fait avec cette clé, aucune clé n'est créée.
# 2. Clé aux deux endroits et différente, clé sans son mot de passe, mot de passe sans sa clé : le script s'arrête
#    avant de télécharger, de compiler ou de créer quoi que ce soit — jamais de clé neuve par-dessus.
# 3. Clé nulle part : créée dans le dossier du dépôt (dossier 700, fichiers 600), avec l'avertissement de sauvegarde.
#    Jamais de clé neuve tant qu'il en existe une dans l'un des trois dossiers, même apparue pendant la construction ;
#    le mot de passe n'est ni affiché ni passé sur une ligne de commande.
# 4. Variables ORG_KEYSTORE_… et ORG_GOOGLE_SERVICES_FILE : prioritaires. ORG_KEY_ALIAS seule : alias de la clé du
#    dossier de configuration (sans elle : « gestionassociation »). ORG_KEYSTORE_FILE désignant un fichier absent
#    (chemin relatif écrit dans android.env compris) : arrêt — jamais un APK signé de la clé de débogage.
# 5. google-services.json : dépôt, puis dossier personnel, puis android/app/ ; setup-push.sh le dépose dans le dépôt.
# 6. .config/ est ignoré par git ; le script avertit si ce n'est pas le cas.
#
# RIEN DE RÉEL N'EST TOUCHÉ : les scripts sont copiés dans un faux dépôt sous $TMPDIR (dont le chemin contient des
# espaces), avec un faux dossier personnel, de faux java, keytool, sdkmanager, gradlew et curl, et de fausses clés.
# Ni le dossier .config/ du vrai dépôt ni ~/.config ne sont lus, et aucun fichier de réglages android.env
# (ORG_ANDROID_ENV_FILE=/dev/null : scripts/android/tests/reglages-locaux.sh en fait l'essai).
#
# Usage : bash scripts/android/tests/emplacement-cle.sh        (quelques secondes)
set -u
RACINE="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
NOM="gestion-association"              # nom du dossier de configuration
ALIAS="gestionassociation"             # alias de la clé créée par build-apk.sh
APPLI="asso.gestion.app"               # identifiant par défaut de l'application
APK="asso.apk"                         # fichier produit par build-apk.sh
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
ECHECS=0

DEPOT="$TMP/faux dépôt"
PERSO="$TMP/dossier perso"
CONFIG_DEPOT="$DEPOT/.config/$NOM"
CONFIG_PERSO="$PERSO/.config/$NOM"
CONFIG_XDG="$TMP/autre config/$NOM"

# --- faux dépôt : les scripts (jamais un fichier de configuration), un faux projet Android -------------------------
mkdir -p "$DEPOT/scripts/android" "$DEPOT/scripts/azure" "$DEPOT/android/app" "$TMP/bin" "$TMP/jdk/bin" \
  "$TMP/sdk/cmdline-tools/latest/bin" "$TMP/sdk/platforms/android-37.0" "$TMP/sdk/build-tools/36.0.0"
cp "$RACINE"/scripts/android/*.sh "$DEPOT/scripts/android/"
cp "$RACINE/scripts/azure/common.sh" "$DEPOT/scripts/azure/"

# Faux gradlew : note ses arguments et la clé reçue. Le mot de passe n'est jamais écrit : seulement s'il est bien
# celui du fichier voisin de la clé (clé et mot de passe pris ensemble, au même endroit).
cat > "$DEPOT/android/gradlew" <<'FAUX'
#!/usr/bin/env bash
{
  echo "gradlew"
  for argument in "$@"; do echo "argument=$argument"; done
  echo "cle=${ORG_KEYSTORE_FILE:-}"
  echo "alias=${ORG_KEY_ALIAS:-}"
  voisin="$(dirname "${ORG_KEYSTORE_FILE:-/absent/x}")/android-release.pass"
  if [[ -f "$voisin" && "${ORG_KEYSTORE_PASSWORD:-}" == "$(cat "$voisin")" && "${ORG_KEY_PASSWORD:-}" == "$(cat "$voisin")" ]]; then
    echo "mot-de-passe=celui du dossier de la clé"
  elif [[ "${ORG_KEYSTORE_PASSWORD:-}" == "${FAUX_MOT_DE_PASSE_FOURNI:-non fourni}" ]]; then
    echo "mot-de-passe=celui de la variable"
  else
    echo "mot-de-passe=AUTRE"
  fi
} >> "$FAUX_GRADLE_JOURNAL"
mkdir -p app/build/outputs/apk/release
echo "faux apk" > app/build/outputs/apk/release/app-release.apk
FAUX
# Faux java ; FAUX_CLE_TARDIVE=<dossier> : une clé et son mot de passe y apparaissent pendant la construction, après
# la recherche du début (quelqu'un les copie pendant un téléchargement)
cat > "$TMP/jdk/bin/java" <<'FAUX'
#!/usr/bin/env bash
if [[ -n "${FAUX_CLE_TARDIVE:-}" ]]; then
  mkdir -p "$FAUX_CLE_TARDIVE"
  printf 'FAUSSE CLE tardive\n' > "$FAUX_CLE_TARDIVE/android-release.jks"
  printf 'faux-mot-de-passe-tardif' > "$FAUX_CLE_TARDIVE/android-release.pass"
fi
echo 'openjdk version "21.0.1"' >&2
FAUX
# Faux keytool : note le fichier demandé (jamais les mots de passe) et crée une fausse clé ; FAUX_KEYTOOL_ECHEC : échoue.
# Il signale un mot de passe reçu sur la ligne de commande (visible des autres processus), sans l'écrire.
cat > "$TMP/jdk/bin/keytool" <<'FAUX'
#!/usr/bin/env bash
fichier=""; arguments=("$@")
while [[ $# -gt 0 ]]; do [[ "$1" == "-keystore" ]] && fichier="$2"; shift; done
echo "keytool -keystore $fichier" >> "$FAUX_KEYTOOL_JOURNAL"
passe="$(cat "$(dirname "$fichier")/android-release.pass" 2>/dev/null)"
for argument in "${arguments[@]}"; do
  [[ -z "$passe" || "$argument" != "$passe" ]] || echo "MOT DE PASSE SUR LA LIGNE DE COMMANDE" >> "$FAUX_KEYTOOL_JOURNAL"
done
[[ -z "${FAUX_KEYTOOL_ECHEC:-}" ]] || exit 1
echo "FAUSSE CLE neuve" > "$fichier"
FAUX
printf '#!/bin/sh\nexit 0\n' > "$TMP/sdk/cmdline-tools/latest/bin/sdkmanager"
printf '#!/bin/sh\necho "téléchargement interdit dans ce test" >&2\nexit 1\n' > "$TMP/bin/curl"
chmod +x "$DEPOT/android/gradlew" "$TMP/jdk/bin/java" "$TMP/jdk/bin/keytool" "$TMP/sdk/cmdline-tools/latest/bin/sdkmanager" "$TMP/bin/curl"

# --- outils du test -----------------------------------------------------------------------------------------------
verifie() { # verifie <libellé> <commande…>
  local libelle="$1"; shift
  if "$@"; then echo "✅ $libelle"; else
    echo "❌ $libelle"; ECHECS=$((ECHECS + 1))
    printf '%s\n' "${SORTIE:-}" | head -n 12 | sed 's/^/      sortie : /'
    sed 's/^/      gradle : /' "$TMP/gradle" 2>/dev/null | head -n 12
    sed 's/^/      keytool : /' "$TMP/keytool" 2>/dev/null
  fi
}
# Aucun réglage du terminal ne doit entrer dans le test
SANS=(-u XDG_CONFIG_HOME -u ORG_APP_URL -u ORG_APK_OUT -u ORG_SHORT_NAME -u ORG_NAME -u ORG_ANDROID_APP_ID
  -u ORG_START_PATH -u ORG_USE_AZD -u ORG_APK_NAME -u ORG_ANDROID_PREFS_NAME -u ORG_ANDROID_CHANNEL_ID
  -u ORG_ANDROID_BRANDING_DIR -u ORG_ANDROID_ENV_FILE)
for nom in KEYSTORE_FILE KEYSTORE_PASSWORD KEY_ALIAS KEY_PASSWORD GOOGLE_SERVICES_FILE; do SANS+=(-u "ORG_$nom"); done

vide() { # plus aucun fichier de configuration nulle part
  rm -rf "$DEPOT/.config" "$PERSO" "$TMP/autre config" "$DEPOT/android/app/google-services.json" "$DEPOT/.git" "$DEPOT/.gitignore"
  mkdir -p "$PERSO"
}
cle() { # cle <dossier> <nom de la fausse clé> [sans-mot-de-passe | sans-cle]
  mkdir -p "$1"
  [[ "${3:-}" == "sans-cle" ]] || printf 'FAUSSE CLE %s\n' "$2" > "$1/android-release.jks"
  [[ "${3:-}" == "sans-mot-de-passe" ]] || printf 'faux-mot-de-passe-%s' "$2" > "$1/android-release.pass"
}
firebase() { mkdir -p "$(dirname "$1")"; echo '{"faux": "projet"}' > "$1"; }
etat() { # tout ce qui existe dans les dossiers de configuration, avec droits et contenu
  (cd "$TMP" && for d in "faux dépôt/.config" "dossier perso" "autre config"; do
    [[ -e "$d" ]] || continue
    find "$d" -exec stat -c '%n %a' {} + 2>/dev/null | sort
    find "$d" -type f -exec cksum {} + 2>/dev/null | sort
  done)
}
# construit [VARIABLE=valeur…] : build-apk.sh du faux dépôt ; SORTIE, CODE, journaux $TMP/gradle et $TMP/keytool
construit() {
  : > "$TMP/gradle"; : > "$TMP/keytool"
  rm -rf "$TMP/outils" "$DEPOT/android"/*.apk
  AVANT="$(etat)"
  SORTIE="$(env "${SANS[@]}" "PATH=$TMP/bin:$PATH" "HOME=$PERSO" "JAVA_HOME=$TMP/jdk" "ANDROID_HOME=$TMP/sdk" \
    "ORG_ANDROID_TOOLCHAIN=$TMP/outils" "ORG_ENV_FILE=$TMP/absent" "ORG_ANDROID_ENV_FILE=/dev/null" \
    "FAUX_GRADLE_JOURNAL=$TMP/gradle" "FAUX_KEYTOOL_JOURNAL=$TMP/keytool" "$@" bash "$DEPOT/scripts/android/build-apk.sh" https://essai.invalid 2>&1)"; CODE=$?
  APRES="$(etat)"
  # Ni fausse clé ni faux mot de passe dans ce que le script affiche
  [[ "$SORTIE" != *"FAUSSE CLE"* && "$SORTIE" != *"faux-mot-de-passe"* ]] || FUITES=$((FUITES + 1))
}
FUITES=0
gradle_recoit() { grep -qxF -- "$1" "$TMP/gradle"; }
construit_avec() { # construit_avec <dossier de la clé> : APK produit avec cette clé et son mot de passe, sans en créer
  [[ "$CODE" == 0 && ! -s "$TMP/keytool" && "$AVANT" == "$APRES" && -f "$DEPOT/android/$APK" ]] \
    && gradle_recoit "cle=$1/android-release.jks" && gradle_recoit "mot-de-passe=celui du dossier de la clé"
}
arrete() { # arrete <texte attendu> : arrêt, message, rien de téléchargé, de compilé, de créé ni de modifié
  [[ "$CODE" != 0 && "$SORTIE" == *"$1"* && ! -s "$TMP/gradle" && ! -s "$TMP/keytool" && "$AVANT" == "$APRES" \
    && ! -e "$TMP/outils" && ! -e "$DEPOT/android/$APK" ]]
}

# --- 1. une seule clé, ou la même aux deux endroits ---------------------------------------------------------------
echo "— clé de signature : où elle est prise"
vide; cle "$CONFIG_DEPOT" A
construit
verifie "clé dans le dépôt seul (.config/$NOM/) : APK signé avec elle, aucune clé créée (code $CODE)" construit_avec "$CONFIG_DEPOT"
verifie "    rien n'est créé dans le dossier personnel" [ ! -e "$PERSO/.config" ]

vide; cle "$CONFIG_PERSO" A
construit
verifie "clé dans ~/.config/$NOM/ seul (installation existante) : rien ne change, aucune clé créée (code $CODE)" construit_avec "$CONFIG_PERSO"
verifie "    rien n'est créé dans le dépôt" [ ! -e "$DEPOT/.config" ]

vide; cle "$CONFIG_XDG" A
construit "XDG_CONFIG_HOME=$TMP/autre config"
verifie "XDG_CONFIG_HOME : la clé de ce dossier est prise (code $CODE)" construit_avec "$CONFIG_XDG"

vide; cle "$CONFIG_PERSO" A; mkdir -p "$TMP/autre config"
construit "XDG_CONFIG_HOME=$TMP/autre config"
verifie "XDG_CONFIG_HOME défini ailleurs, clé dans ~/.config/$NOM/ seul : c'est elle qui est prise, AUCUNE clé neuve (code $CODE)" construit_avec "$CONFIG_PERSO"
verifie "    rien n'est créé dans le dépôt" [ ! -e "$DEPOT/.config" ]

vide; cle "$CONFIG_XDG" A; cle "$CONFIG_PERSO" A
construit "XDG_CONFIG_HOME=$TMP/autre config"
verifie "même clé dans XDG_CONFIG_HOME et dans ~/.config : celle de XDG_CONFIG_HOME, lu en premier (code $CODE)" construit_avec "$CONFIG_XDG"

vide; cle "$CONFIG_DEPOT" A; cle "$CONFIG_PERSO" A
construit
verifie "même clé aux deux endroits : celle du dépôt (code $CODE)" construit_avec "$CONFIG_DEPOT"

# --- 2. arrêts ----------------------------------------------------------------------------------------------------
echo "— clé de signature : arrêts, sans rien créer"
vide; cle "$CONFIG_DEPOT" A; cle "$CONFIG_PERSO" B
construit
verifie "deux clés différentes : arrêt avant toute compilation, rien de créé ni de modifié (code $CODE)" arrete "différentes"
verifie "    le message nomme les deux fichiers" \
  eval '[[ "$SORTIE" == *"$CONFIG_DEPOT/android-release.jks"* && "$SORTIE" == *"$CONFIG_PERSO/android-release.jks"* ]]'
verifie "    et dit qu'un APK signé d'une autre clé ne met plus à jour l'application" eval '[[ "$SORTIE" == *"mise à jour"* ]]'

vide; cle "$CONFIG_DEPOT" A; cle "$CONFIG_XDG" B
construit "XDG_CONFIG_HOME=$TMP/autre config"
verifie "deux clés différentes, dossier personnel donné par XDG_CONFIG_HOME : même arrêt (code $CODE)" arrete "$CONFIG_XDG/android-release.jks"

vide; cle "$CONFIG_XDG" A; cle "$CONFIG_PERSO" B
construit "XDG_CONFIG_HOME=$TMP/autre config"
verifie "deux clés différentes dans XDG_CONFIG_HOME et dans ~/.config : arrêt, les deux sont nommées (code $CODE)" \
  eval 'arrete "$CONFIG_XDG/android-release.jks" && [[ "$SORTIE" == *"$CONFIG_PERSO/android-release.jks"* ]]'

vide; cle "$CONFIG_DEPOT" A; cle "$CONFIG_XDG" A; cle "$CONFIG_PERSO" B
construit "XDG_CONFIG_HOME=$TMP/autre config"
verifie "trois dossiers, une clé différente dans le dernier (~/.config) : arrêt (code $CODE)" arrete "$CONFIG_PERSO/android-release.jks"

vide; cle "$CONFIG_PERSO" A sans-cle; mkdir -p "$TMP/autre config"
construit "XDG_CONFIG_HOME=$TMP/autre config"
verifie "XDG_CONFIG_HOME défini ailleurs, mot de passe sans clé dans ~/.config : arrêt, pas de clé neuve (code $CODE)" arrete "$CONFIG_PERSO/android-release.pass"

vide; cle "$CONFIG_DEPOT" A sans-cle; cle "$CONFIG_PERSO" A
construit
verifie "mot de passe sans clé dans le dépôt, paire complète dans ~/.config : arrêt (code $CODE)" arrete "$CONFIG_DEPOT/android-release.pass"

vide; cle "$CONFIG_DEPOT" A sans-cle
construit
verifie "mot de passe sans clé (dépôt) : arrêt explicite, jamais de clé neuve par-dessus (code $CODE)" arrete "$CONFIG_DEPOT/android-release.pass"

vide; cle "$CONFIG_PERSO" A sans-cle
construit
verifie "mot de passe sans clé (dossier personnel) : même arrêt (code $CODE)" arrete "$CONFIG_PERSO/android-release.pass"

vide; cle "$CONFIG_DEPOT" A sans-mot-de-passe
construit
verifie "clé sans mot de passe (dépôt) : arrêt explicite (code $CODE)" arrete "$CONFIG_DEPOT/android-release.jks"

vide; cle "$CONFIG_DEPOT" A sans-mot-de-passe; cle "$CONFIG_PERSO" A
construit
verifie "clé sans mot de passe dans le dépôt, paire complète dans ~/.config : arrêt (le mot de passe ne se prend pas ailleurs) (code $CODE)" \
  arrete "$CONFIG_DEPOT/android-release.jks"

vide; cle "$CONFIG_PERSO" A sans-mot-de-passe
construit
verifie "clé sans mot de passe (dossier personnel) : arrêt explicite (code $CODE)" arrete "$CONFIG_PERSO/android-release.jks"

# Dossier personnel présent mais fermé (droits) : impossible de savoir s'il contient déjà une clé
if [[ "$(id -u)" != 0 ]]; then
  vide; mkdir -p "$CONFIG_PERSO"; chmod 000 "$CONFIG_PERSO"
  construit
  verifie "dossier ~/.config/$NOM/ illisible, aucune clé ailleurs : arrêt, pas de clé neuve (code $CODE)" arrete "illisible"
  cle "$CONFIG_DEPOT" A
  construit
  verifie "    avec une clé dans le dépôt : elle est prise, un avertissement nomme le dossier illisible (code $CODE)" \
    eval 'construit_avec "$CONFIG_DEPOT" && [[ "$SORTIE" == *"$CONFIG_PERSO"*"illisible"* ]]'
  chmod 700 "$CONFIG_PERSO"
fi

# --- 3. aucune clé ------------------------------------------------------------------------------------------------
echo "— clé de signature : création quand il n'y en a nulle part"
vide
construit
verifie "aucune clé nulle part : créée dans le dépôt (code $CODE)" \
  eval '[[ "$CODE" == 0 && "$(cat "$TMP/keytool")" == "keytool -keystore $CONFIG_DEPOT/android-release.jks" && -f "$CONFIG_DEPOT/android-release.jks" && -s "$CONFIG_DEPOT/android-release.pass" ]]'
verifie "    APK signé avec cette clé, alias « $ALIAS », mot de passe du même dossier" \
  eval 'gradle_recoit "cle=$CONFIG_DEPOT/android-release.jks" && gradle_recoit "alias=$ALIAS" && gradle_recoit "mot-de-passe=celui du dossier de la clé"'
verifie "    dossier réservé à l'utilisateur (700), fichiers aussi (600)" \
  eval '[[ "$(stat -c %a "$CONFIG_DEPOT")" == 700 && "$(stat -c %a "$CONFIG_DEPOT/android-release.jks")" == 600 && "$(stat -c %a "$CONFIG_DEPOT/android-release.pass")" == 600 ]]'
verifie "    le message demande de la SAUVEGARDER hors du dépôt, et dit pourquoi" \
  eval '[[ "$SORTIE" == *"SAUVEGARDEZ"* && "$SORTIE" == *"git clean"* && "$SORTIE" == *"mise à jour"* ]]'
verifie "    rien n'est créé dans le dossier personnel" [ ! -e "$PERSO/.config" ]
verifie "    le mot de passe créé n'est ni affiché ni passé sur une ligne de commande" \
  eval '[[ "$SORTIE" != *"$(cat "$CONFIG_DEPOT/android-release.pass")"* ]] && ! grep -q "LIGNE DE COMMANDE" "$TMP/keytool"'
PREMIERE="$(cksum "$CONFIG_DEPOT/android-release.jks" "$CONFIG_DEPOT/android-release.pass")"
construit
reutilisee() { construit_avec "$CONFIG_DEPOT" && [[ "$(cksum "$CONFIG_DEPOT/android-release.jks" "$CONFIG_DEPOT/android-release.pass")" == "$PREMIERE" ]]; }
verifie "construction suivante : la clé créée est réutilisée telle quelle (code $CODE)" reutilisee

vide
construit FAUX_KEYTOOL_ECHEC=1
verifie "création impossible (keytool en échec) : arrêt, rien de compilé (code $CODE)" eval '[[ "$CODE" != 0 && ! -s "$TMP/gradle" ]]'
verifie "    aucun mot de passe orphelin n'est laissé (la construction suivante peut recréer la clé)" \
  eval '[[ ! -e "$CONFIG_DEPOT/android-release.pass" && ! -e "$CONFIG_DEPOT/android-release.jks" ]]'

for tardive in "$CONFIG_DEPOT" "$CONFIG_PERSO"; do
  vide
  construit "FAUX_CLE_TARDIVE=$tardive"
  verifie "clé apparue pendant la construction (${tardive#"$TMP/"}) : aucune clé neuve, c'est elle qui signe (code $CODE)" \
    eval '[[ "$CODE" == 0 && ! -s "$TMP/keytool" ]] && gradle_recoit "cle=$tardive/android-release.jks" && gradle_recoit "mot-de-passe=celui du dossier de la clé"'
  verifie "    ni la clé ni son mot de passe ne sont modifiés" \
    eval '[[ "$(cat "$tardive/android-release.jks")" == "FAUSSE CLE tardive" && "$(cat "$tardive/android-release.pass")" == "faux-mot-de-passe-tardif" ]]'
done

# --- 4. clé fournie par les variables -----------------------------------------------------------------------------
echo "— alias de la clé du dossier de configuration (ORG_KEY_ALIAS)"
vide; cle "$CONFIG_DEPOT" A
construit
verifie "clé du dossier de configuration, sans ORG_KEY_ALIAS : alias « $ALIAS » (code $CODE)" \
  eval 'construit_avec "$CONFIG_DEPOT" && gradle_recoit "alias=$ALIAS"'
construit ORG_KEY_ALIAS=autrealias
verifie "clé du dossier de configuration et ORG_KEY_ALIAS=autrealias : le faux gradlew reçoit alias=autrealias (code $CODE)" \
  eval 'construit_avec "$CONFIG_DEPOT" && gradle_recoit "alias=autrealias"'

echo "— clé de signature fournie (ORG_KEYSTORE_…)"
vide; cle "$CONFIG_DEPOT" A; cle "$CONFIG_PERSO" B; cle "$TMP/clé fournie" C sans-mot-de-passe
FOURNIE=("ORG_KEYSTORE_FILE=$TMP/clé fournie/android-release.jks" ORG_KEYSTORE_PASSWORD=fourni-par-variable
  ORG_KEY_ALIAS=alias-fourni ORG_KEY_PASSWORD=fourni-par-variable FAUX_MOT_DE_PASSE_FOURNI=fourni-par-variable)
construit "${FOURNIE[@]}"
verifie "ORG_KEYSTORE_FILE et ses compagnes : prioritaires, même avec deux clés différentes dans les dossiers (code $CODE)" \
  eval '[[ "$CODE" == 0 && ! -s "$TMP/keytool" && "$AVANT" == "$APRES" ]] && gradle_recoit "cle=$TMP/clé fournie/android-release.jks" && gradle_recoit "alias=alias-fourni" && gradle_recoit "mot-de-passe=celui de la variable"'
vide
construit "${FOURNIE[@]}"
verifie "ORG_KEYSTORE_FILE sans aucune clé dans les dossiers : aucune clé créée, aucun dossier créé (code $CODE)" \
  eval '[[ "$CODE" == 0 && ! -s "$TMP/keytool" && ! -e "$DEPOT/.config" && ! -e "$PERSO/.config" ]]'

echo "— clé de signature fournie mais introuvable (ORG_KEYSTORE_FILE) : refus, jamais un APK signé de la clé de débogage"
COMPAGNES=(ORG_KEYSTORE_PASSWORD=fourni-par-variable ORG_KEY_ALIAS=alias-fourni ORG_KEY_PASSWORD=fourni-par-variable
  FAUX_MOT_DE_PASSE_FOURNI=fourni-par-variable)
vide; cle "$CONFIG_DEPOT" A; mkdir -p "$TMP/clé fournie"
construit "ORG_KEYSTORE_FILE=$TMP/clé fournie/absente.jks" "${COMPAGNES[@]}"
verifie "fichier absent (chemin absolu) : arrêt avant tout, variable et chemin cherché nommés (code $CODE)" \
  eval 'arrete "$TMP/clé fournie/absente.jks" && [[ "$CODE" == 2 && "$SORTIE" == *"ORG_KEYSTORE_FILE"* ]]'
construit "ORG_KEYSTORE_FILE=$TMP/clé fournie" "${COMPAGNES[@]}"
verifie "un dossier à la place du fichier : arrêt (code $CODE)" eval 'arrete "$TMP/clé fournie" && [[ "$CODE" == 2 ]]'
construit "ORG_KEYSTORE_FILE=.config/$NOM/ma-cle.jks" "${COMPAGNES[@]}"
verifie "chemin relatif, fichier absent : arrêt, le chemin cherché part de la racine du dépôt (code $CODE)" \
  eval 'arrete "$DEPOT/.config/$NOM/ma-cle.jks" && [[ "$CODE" == 2 ]]'
printf 'ORG_KEYSTORE_FILE=.config/%s/ma-cle.jks\nORG_KEY_ALIAS=alias-du-fichier\n' "$NOM" > "$TMP/android.env"
construit "ORG_ANDROID_ENV_FILE=$TMP/android.env" ORG_KEYSTORE_PASSWORD=fourni-par-variable ORG_KEY_PASSWORD=fourni-par-variable
verifie "chemin relatif écrit dans android.env, fichier absent : arrêt, chemin cherché nommé (code $CODE)" \
  eval 'arrete "$DEPOT/.config/$NOM/ma-cle.jks" && [[ "$CODE" == 2 ]]'
printf 'FAUSSE CLE relative\n' > "$CONFIG_DEPOT/ma-cle.jks"
construit "ORG_ANDROID_ENV_FILE=$TMP/android.env" ORG_KEYSTORE_PASSWORD=fourni-par-variable ORG_KEY_PASSWORD=fourni-par-variable \
  FAUX_MOT_DE_PASSE_FOURNI=fourni-par-variable
verifie "chemin relatif écrit dans android.env, fichier présent : Gradle reçoit le chemin ABSOLU de cette clé (code $CODE)" \
  eval '[[ "$CODE" == 0 && ! -s "$TMP/keytool" && "$AVANT" == "$APRES" && -f "$DEPOT/android/$APK" ]] && gradle_recoit "cle=$DEPOT/.config/$NOM/ma-cle.jks" && gradle_recoit "alias=alias-du-fichier" && gradle_recoit "mot-de-passe=celui de la variable"'
chmod 000 "$CONFIG_DEPOT/ma-cle.jks"
if [[ -r "$CONFIG_DEPOT/ma-cle.jks" ]]; then
  echo "   (cas non essayé : ce compte lit un fichier sans droits — administrateur)"
else
  construit "ORG_KEYSTORE_FILE=$CONFIG_DEPOT/ma-cle.jks" "${COMPAGNES[@]}"
  verifie "fichier illisible (droits) : arrêt (code $CODE)" eval 'arrete "$CONFIG_DEPOT/ma-cle.jks" && [[ "$CODE" == 2 ]]'
fi
chmod 600 "$CONFIG_DEPOT/ma-cle.jks"; rm -f "$TMP/android.env"

# --- 5. projet Firebase -------------------------------------------------------------------------------------------
echo "— google-services.json : où il est pris"
push_recu() { gradle_recoit "argument=-PORG_GOOGLE_SERVICES=$1"; }
vide; cle "$CONFIG_DEPOT" A
firebase "$CONFIG_DEPOT/google-services.json"; firebase "$CONFIG_PERSO/google-services.json"; firebase "$DEPOT/android/app/google-services.json"
construit
verifie "présent aux trois endroits : celui du dépôt (.config/$NOM/)" push_recu "$CONFIG_DEPOT/google-services.json"
rm "$CONFIG_DEPOT/google-services.json"
construit
verifie "absent du dépôt : celui de ~/.config/$NOM/" push_recu "$CONFIG_PERSO/google-services.json"
rm "$CONFIG_PERSO/google-services.json"
construit
verifie "absent des deux dossiers de configuration : celui d'android/app/" push_recu "$DEPOT/android/app/google-services.json"
firebase "$CONFIG_XDG/google-services.json"; firebase "$CONFIG_PERSO/google-services.json"
construit "XDG_CONFIG_HOME=$TMP/autre config"
verifie "XDG_CONFIG_HOME : celui de ce dossier, avant ~/.config et android/app/" push_recu "$CONFIG_XDG/google-services.json"
rm "$CONFIG_XDG/google-services.json"
construit "XDG_CONFIG_HOME=$TMP/autre config"
verifie "XDG_CONFIG_HOME sans ce fichier : celui de ~/.config/$NOM/, avant android/app/" push_recu "$CONFIG_PERSO/google-services.json"
firebase "$CONFIG_DEPOT/google-services.json"; firebase "$TMP/projet fourni.json"
construit "ORG_GOOGLE_SERVICES_FILE=$TMP/projet fourni.json"
verifie "ORG_GOOGLE_SERVICES_FILE : prioritaire sur le dépôt" push_recu "$TMP/projet fourni.json"
vide; cle "$CONFIG_DEPOT" A
construit
verifie "nulle part : APK sans push, le message le dit (code $CODE)" \
  eval '[[ "$CODE" == 0 && "$SORTIE" == *"Notifications push désactivées"* ]] && ! grep -q "ORG_GOOGLE_SERVICES" "$TMP/gradle"'

echo "— setup-push.sh : google-services.json déposé dans le dépôt"
vide; firebase "$CONFIG_PERSO/google-services.json"
printf '{"project_info": {"project_id": "projet-essai"}, "client": [{"client_info": {"android_client_info": {"package_name": "%s"}}}]}\n' "$APPLI" > "$TMP/google essai.json"
echo '{"type": "service_account", "project_id": "projet-essai", "private_key": "fausse", "client_email": "compte@projet-essai.invalid"}' > "$TMP/compte.json"
: > "$TMP/env-push"
SORTIE="$(env "${SANS[@]}" "HOME=$PERSO" "ORG_ENV_FILE=$TMP/env-push" "ORG_ANDROID_ENV_FILE=/dev/null" bash "$DEPOT/scripts/android/setup-push.sh" "$TMP/google essai.json" "$TMP/compte.json" 2>&1)"; CODE=$?
verifie "copié dans .config/$NOM/ du dépôt (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && cmp -s "$TMP/google essai.json" "$CONFIG_DEPOT/google-services.json" && [[ "$SORTIE" == *"$CONFIG_DEPOT"* ]]'
verifie "    dossier 700, fichier 600" \
  eval '[[ "$(stat -c %a "$CONFIG_DEPOT")" == 700 && "$(stat -c %a "$CONFIG_DEPOT/google-services.json")" == 600 ]]'
verifie "    l'ancienne copie de ~/.config n'est pas modifiée, et le message dit qu'elle n'est plus lue" \
  eval '[[ "$(cat "$CONFIG_PERSO/google-services.json")" == "{\"faux\": \"projet\"}" && "$SORTIE" == *"$CONFIG_PERSO/google-services.json"* ]]'
cle "$CONFIG_DEPOT" A
construit
verifie "    build-apk.sh le lit ensuite à cet endroit" push_recu "$CONFIG_DEPOT/google-services.json"

# --- 6. git -------------------------------------------------------------------------------------------------------
echo "— .config/ et git"
if command -v git >/dev/null && git -C "$RACINE" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  for fichier in android-release.jks android-release.pass google-services.json; do
    verifie ".config/$NOM/$fichier est ignoré par git (.gitignore du dépôt)" git -C "$RACINE" check-ignore -q ".config/$NOM/$fichier"
  done
  vide; cle "$CONFIG_DEPOT" A
  git -C "$DEPOT" init -q
  construit
  verifie "dépôt dont le .gitignore n'écarte pas .config/ : la construction se fait, avec un avertissement" \
    eval 'construit_avec "$CONFIG_DEPOT" && [[ "$SORTIE" == *".gitignore"* ]]'
  echo ".config/" > "$DEPOT/.gitignore"
  construit
  verifie "    .config/ ignoré : aucun avertissement" eval 'construit_avec "$CONFIG_DEPOT" && [[ "$SORTIE" != *".gitignore"* ]]'
  rm -rf "$DEPOT/.git" "$DEPOT/.gitignore"
else
  echo "   (git absent, ou dossier hors d'un dépôt git : règle .gitignore non vérifiée)"
fi

verifie "aucune fausse clé ni aucun faux mot de passe n'a été affiché par les scripts" [ "$FUITES" = "0" ]

if (( ECHECS )); then echo; echo "❌ $ECHECS échec(s)"; exit 1; fi
echo; echo "✅ Emplacement de la clé de signature et du projet Firebase : tout est conforme"
