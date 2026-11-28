#!/usr/bin/env bash
# Réglages de l'association pour l'application Android, lus dans un fichier local : android.env, dans le dossier de
# configuration (.config/gestion-association/ du dépôt, ignoré par git, sinon le dossier personnel), ou le fichier que
# désigne ORG_ANDROID_ENV_FILE. Avec lui, « ./scripts/android/build-apk.sh » se lance sans rien retaper.
#
# 1. Sans fichier : rien ne change (alias « gestionassociation », android/asso.apk, aucune propriété de plus).
# 2. Avec le fichier : build-apk.sh SANS argument construit l'application de l'association — adresse, nom, identifiant,
#    préférences, canal, alias de la clé, nom des fichiers APK (<nom>.apk, <nom>-dev.apk, <nom>-local.apk).
# 3. Une variable du terminal l'emporte sur le fichier.
# 4. Le fichier est lu comme des données, jamais exécuté ; il ne porte que des lignes ORG_<NOM>=<valeur>, des
#    commentaires et des lignes vides. Toute autre ligne (« export ORG_…= », espaces autour de « = », nom en
#    minuscules, commande) ARRÊTE la construction : un réglage perdu en silence donnerait une autre application.
# 5. Le chargement n'affiche que des NOMS de variables, jamais une valeur.
# 6. Où il est lu : dépôt, puis dossier personnel ; ORG_ANDROID_ENV_FILE (/dev/null : aucun).
# 7. Dossier de ressources de l'association — l'habillage (.config/gestion-association/android/ du dépôt, sinon du
#    dossier personnel) : transmis à Gradle s'il existe, toujours par un chemin absolu ; la construction annonce
#    toujours « Habillage : … » ; un dossier DÉSIGNÉ (ORG_ANDROID_BRANDING_DIR) absent ou vide l'arrête.
# 8. ORG_APK_NAME refusé s'il n'est pas un simple nom de fichier.
# 9. test-local.sh et setup-push.sh lisent le même fichier.
#
# RIEN DE RÉEL N'EST TOUCHÉ : les scripts sont copiés dans un faux dépôt sous $TMPDIR (dont le chemin contient des
# espaces), avec un faux dossier personnel, de faux java, keytool, sdkmanager, gradlew, curl et adb, et une fausse clé.
# Ni le dossier .config/ du vrai dépôt ni ~/.config ne sont lus.
#
# Usage : bash scripts/android/tests/reglages-locaux.sh        (quelques secondes)
set -u
RACINE="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
NOM="gestion-association"              # nom du dossier de configuration
ALIAS="gestionassociation"             # alias par défaut de la clé
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
ECHECS=0

DEPOT="$TMP/faux dépôt"
PERSO="$TMP/dossier perso"
CONFIG_DEPOT="$DEPOT/.config/$NOM"
CONFIG_PERSO="$PERSO/.config/$NOM"

# --- faux dépôt : les scripts (jamais un fichier de configuration), un faux projet Android -------------------------
mkdir -p "$DEPOT/scripts/android" "$DEPOT/scripts/azure" "$DEPOT/android/app" "$TMP/bin" "$TMP/jdk/bin" \
  "$TMP/sdk/cmdline-tools/latest/bin" "$TMP/sdk/platforms/android-37.0" "$TMP/sdk/build-tools/36.0.0"
cp "$RACINE"/scripts/android/*.sh "$DEPOT/scripts/android/"
cp "$RACINE/scripts/azure/common.sh" "$DEPOT/scripts/azure/"

# Faux gradlew : note ses arguments et l'alias de la clé reçu, puis produit un faux APK
cat > "$DEPOT/android/gradlew" <<'FAUX'
#!/usr/bin/env bash
{
  echo "gradlew"
  for argument in "$@"; do echo "argument=$argument"; done
  echo "cle=${ORG_KEYSTORE_FILE:-}"
  echo "alias=${ORG_KEY_ALIAS:-}"
} >> "$FAUX_GRADLE_JOURNAL"
mkdir -p app/build/outputs/apk/release
echo "faux apk" > app/build/outputs/apk/release/app-release.apk
FAUX
printf '#!/usr/bin/env bash\necho '\''openjdk version "21.0.1"'\'' >&2\n' > "$TMP/jdk/bin/java"
# Faux keytool : aucune clé ne doit être créée dans ce test (une fausse clé est toujours en place)
printf '#!/usr/bin/env bash\necho "keytool $*" >> "$FAUX_KEYTOOL_JOURNAL"\nexit 1\n' > "$TMP/jdk/bin/keytool"
printf '#!/bin/sh\nexit 0\n' > "$TMP/sdk/cmdline-tools/latest/bin/sdkmanager"
printf '#!/bin/sh\necho "téléchargement interdit dans ce test" >&2\nexit 1\n' > "$TMP/bin/curl"
# Faux adb : aucun téléphone (test-local.sh s'arrête après la construction, sans rien installer)
printf '#!/bin/sh\nexit 1\n' > "$TMP/bin/adb"
chmod +x "$DEPOT/android/gradlew" "$TMP/jdk/bin/java" "$TMP/jdk/bin/keytool" "$TMP/sdk/cmdline-tools/latest/bin/sdkmanager" \
  "$TMP/bin/curl" "$TMP/bin/adb"

# --- outils du test -----------------------------------------------------------------------------------------------
verifie() { # verifie <libellé> <commande…>
  local libelle="$1"; shift
  if "$@"; then echo "✅ $libelle"; else
    echo "❌ $libelle"; ECHECS=$((ECHECS + 1))
    printf '%s\n' "${SORTIE:-}" | head -n 12 | sed 's/^/      sortie : /'
    sed 's/^/      gradle : /' "$TMP/gradle" 2>/dev/null | head -n 16
  fi
}
# Aucun réglage du terminal ne doit entrer dans le test
SANS=(-u XDG_CONFIG_HOME -u ORG_USE_AZD -u ORG_X)
for nom in APP_URL APK_OUT APK_NAME SHORT_NAME NAME START_PATH LOCAL_URL ANDROID_APP_ID ANDROID_PREFS_NAME \
  ANDROID_CHANNEL_ID ANDROID_BRANDING_DIR ANDROID_ENV_FILE KEYSTORE_FILE KEYSTORE_PASSWORD KEY_ALIAS KEY_PASSWORD \
  GOOGLE_SERVICES_FILE; do SANS+=(-u "ORG_$nom"); done

vide() { # plus aucun fichier de réglages nulle part ; une fausse clé et son mot de passe dans le dépôt
  rm -rf "$DEPOT/.config" "$PERSO" "$TMP/autre config" "$TMP/execute" "$TMP/execute2"
  mkdir -p "$PERSO" "$CONFIG_DEPOT"
  printf 'FAUSSE CLE\n' > "$CONFIG_DEPOT/android-release.jks"
  printf 'faux-mot-de-passe' > "$CONFIG_DEPOT/android-release.pass"
}
reglages() { # reglages <fichier> <ligne…> : écrit un fichier de réglages
  local fichier="$1"; shift
  mkdir -p "$(dirname "$fichier")"
  printf '%s\n' "$@" > "$fichier"
}
# Les réglages d'une association déjà installée (valeurs d'exemple)
COMPLET=(
  "ORG_APP_URL=https://club.association.example"
  "ORG_SHORT_NAME=CNE"
  "ORG_ANDROID_APP_ID=example.cne.app"
  "ORG_KEY_ALIAS=clecne"
  "ORG_ANDROID_PREFS_NAME=cne_notifications"
  "ORG_ANDROID_CHANNEL_ID=cne_rappels"
  "ORG_APK_NAME=cne"
)
# lance <script> [VARIABLE=valeur…] [-- arguments du script] : script du faux dépôt ; SORTIE, CODE, journal $TMP/gradle
# (DEPUIS=<dossier> : dossier d'où le script est lancé)
lance() {
  local script="$1" variables=(); shift
  while [[ $# -gt 0 && "$1" != "--" ]]; do variables+=("$1"); shift; done
  [[ $# -eq 0 ]] || shift
  : > "$TMP/gradle"; : > "$TMP/keytool"
  rm -rf "$TMP/outils" "$DEPOT/android"/*.apk
  SORTIE="$(cd "${DEPUIS:-$PWD}" && env "${SANS[@]}" "PATH=$TMP/bin:$PATH" "HOME=$PERSO" "JAVA_HOME=$TMP/jdk" \
    "ANDROID_HOME=$TMP/sdk" "ORG_ANDROID_TOOLCHAIN=$TMP/outils" "ORG_ENV_FILE=$TMP/absent" \
    "FAUX_GRADLE_JOURNAL=$TMP/gradle" "FAUX_KEYTOOL_JOURNAL=$TMP/keytool" ${variables[@]+"${variables[@]}"} \
    bash "$DEPOT/scripts/android/$script" "$@" 2>&1)"; CODE=$?
}
construit() { lance build-apk.sh "$@"; }
# charge [VARIABLE=valeur…] : la fonction reglages_locaux SEULE, sortie et erreur réunies → SORTIE, CODE ; les variables
# qu'un processus enfant reçoit ensuite → $TMP/vues (jamais affichées)
charge() {
  : > "$TMP/vues"
  SORTIE="$(env "${SANS[@]}" "HOME=$PERSO" "$@" bash -c \
    '. "$1/scripts/android/emplacement-config.sh"; reglages_locaux "$1" 2>&1; code=$?; env > "$2"; exit "$code"' \
    _ "$DEPOT" "$TMP/vues" 2>&1)"; CODE=$?
}
vue() { grep -qxF -- "$1" "$TMP/vues"; }
nomme() { local nom; for nom in "$@"; do [[ "$SORTIE" == *"$nom"* ]] || return 1; done; } # la sortie cite ces noms
gradle_recoit() { grep -qxF -- "$1" "$TMP/gradle"; }
gradle_ne_recoit_pas() { ! grep -qF -- "$1" "$TMP/gradle"; }
apk() { [[ -f "$DEPOT/android/$1" && "$(find "$DEPOT/android" -maxdepth 1 -name '*.apk' | wc -l)" == 1 ]]; }
rien_de_compile() { [[ ! -s "$TMP/gradle" && ! -s "$TMP/keytool" && ! -e "$TMP/outils" && -z "$(find "$DEPOT/android" -maxdepth 1 -name '*.apk')" ]]; }

# --- 1. sans fichier ----------------------------------------------------------------------------------------------
echo "— sans fichier de réglages : rien ne change"
vide
construit -- https://essai.invalid
verifie "aucun android.env : APK construit avec l'adresse donnée en argument (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && gradle_recoit "argument=-PORG_APP_URL=https://essai.invalid"'
verifie "    alias de la clé par défaut « $ALIAS »" gradle_recoit "alias=$ALIAS"
verifie "    fichier produit : android/asso.apk" apk asso.apk
verifie "    aucune propriété -PORG_ANDROID_…, ni nom ni identifiant transmis" \
  eval 'gradle_ne_recoit_pas "-PORG_ANDROID_" && gradle_ne_recoit_pas "-PORG_SHORT_NAME"'
verifie "    aucune ligne « Réglages de l'association »" eval '[[ "$SORTIE" != *"Réglages de l'\''association"* ]]'
construit
verifie "aucun android.env et aucune adresse : arrêt, comme avant (code $CODE)" \
  eval '[[ "$CODE" == 2 && "$SORTIE" == *"ORG_APP_URL"* ]] && rien_de_compile'
construit -- --dev https://dev.association.example
verifie "aucun android.env, --dev : android/asso-dev.apk (code $CODE)" eval '[[ "$CODE" == 0 ]] && apk asso-dev.apk'

# --- 2. avec le fichier -------------------------------------------------------------------------------------------
echo "— android.env dans le dossier de configuration du dépôt"
vide; reglages "$CONFIG_DEPOT/android.env" "${COMPLET[@]}"
construit
verifie "build-apk.sh SANS argument : l'application se construit (code $CODE)" [ "$CODE" = 0 ]
verifie "    adresse du fichier (-PORG_APP_URL)" gradle_recoit "argument=-PORG_APP_URL=https://club.association.example"
verifie "    nom sous l'icône (-PORG_SHORT_NAME)" gradle_recoit "argument=-PORG_SHORT_NAME=CNE"
verifie "    identifiant de l'application (-PORG_ANDROID_APP_ID)" gradle_recoit "argument=-PORG_ANDROID_APP_ID=example.cne.app"
verifie "    fichier de préférences (-PORG_ANDROID_PREFS_NAME)" gradle_recoit "argument=-PORG_ANDROID_PREFS_NAME=cne_notifications"
verifie "    canal de notification (-PORG_ANDROID_CHANNEL_ID)" gradle_recoit "argument=-PORG_ANDROID_CHANNEL_ID=cne_rappels"
verifie "    alias de la clé du dossier de configuration : alias=clecne" \
  eval 'gradle_recoit "alias=clecne" && gradle_recoit "cle=$CONFIG_DEPOT/android-release.jks"'
verifie "    fichier produit : android/cne.apk (et pas asso.apk)" apk cne.apk
verifie "    aucune clé créée, la clé en place n'est pas touchée" \
  eval '[[ ! -s "$TMP/keytool" && "$(cat "$CONFIG_DEPOT/android-release.jks")" == "FAUSSE CLE" ]]'
verifie "    le script dit quel fichier il a lu" \
  eval '[[ "$SORTIE" == *"▶ Réglages de l'\''association : $CONFIG_DEPOT/android.env"* ]]'
verifie "    et nomme les variables reprises" nomme ORG_APP_URL ORG_SHORT_NAME ORG_ANDROID_APP_ID ORG_KEY_ALIAS \
  ORG_ANDROID_PREFS_NAME ORG_ANDROID_CHANNEL_ID ORG_APK_NAME
construit -- https://autre.association.example
verifie "adresse en argument : elle l'emporte sur celle du fichier, le reste vient du fichier (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && gradle_recoit "argument=-PORG_APP_URL=https://autre.association.example" && gradle_recoit "alias=clecne" && apk cne.apk'
construit -- --dev https://dev.association.example
verifie "--dev https://dev.association.example : android/cne-dev.apk (code $CODE)" eval '[[ "$CODE" == 0 ]] && apk cne-dev.apk'
verifie "    application de dev, à l'adresse donnée en argument" \
  eval 'gradle_recoit "argument=-PORG_APP_URL=https://dev.association.example" && gradle_recoit "argument=-PORG_VARIANT=dev"'
construit -- --dev
verifie "--dev sans adresse : ORG_APP_URL du fichier ne désigne pas l'application de dev, arrêt (code $CODE)" \
  eval '[[ "$CODE" == 2 && "$SORTIE" == *"en argument"* ]] && rien_de_compile'
construit "ORG_APK_OUT=$TMP/ailleurs.apk"
verifie "ORG_APK_OUT : l'emporte sur ORG_APK_NAME (code $CODE)" \
  eval '[[ "$CODE" == 0 && -f "$TMP/ailleurs.apk" && -z "$(find "$DEPOT/android" -maxdepth 1 -name "*.apk")" ]]'
rm -f "$TMP/ailleurs.apk"

# --- 3. le terminal l'emporte -------------------------------------------------------------------------------------
echo "— une variable du terminal l'emporte sur le fichier"
construit ORG_SHORT_NAME=Autre
verifie "ORG_SHORT_NAME=Autre dans le terminal : c'est elle que Gradle reçoit (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && gradle_recoit "argument=-PORG_SHORT_NAME=Autre" && gradle_ne_recoit_pas "ORG_SHORT_NAME=CNE"'
verifie "    les autres réglages viennent toujours du fichier" \
  eval 'gradle_recoit "argument=-PORG_ANDROID_APP_ID=example.cne.app" && gradle_recoit "alias=clecne" && apk cne.apk'
construit ORG_KEY_ALIAS=aliasterminal ORG_APK_NAME=terminal
verifie "ORG_KEY_ALIAS et ORG_APK_NAME du terminal : eux aussi (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && gradle_recoit "alias=aliasterminal" && apk terminal.apk'
construit ORG_SHORT_NAME=
verifie "variable du terminal définie mais vide : elle l'emporte aussi (nom par défaut, rien de transmis)" \
  eval '[[ "$CODE" == 0 ]] && gradle_ne_recoit_pas "-PORG_SHORT_NAME"'

# --- 4. des données, jamais du code -------------------------------------------------------------------------------
echo "— le fichier est lu comme des données, jamais exécuté"
vide
reglages "$CONFIG_DEPOT/android.env" "# réglages de l'association" "" "${COMPLET[@]}" "ORG_X=\$(touch \"$TMP/execute2\")"
construit
verifie "commentaire, ligne vide et valeur « \$(touch …) » : la construction se fait (code $CODE)" eval '[[ "$CODE" == 0 ]] && apk cne.apk'
verifie "    la commande n'a pas été exécutée" [ ! -e "$TMP/execute2" ]
charge
verifie "    la valeur « \$(touch …) » reste ce texte, mot pour mot" \
  eval '[[ "$CODE" == 0 && ! -e "$TMP/execute2" ]] && vue "ORG_X=\$(touch \"$TMP/execute2\")"'

echo "— une ligne qui n'est ni un réglage, ni un commentaire, ni vide : arrêt, rien de compilé"
# refuse <numéros attendus> : arrêt (code 2) qui nomme le fichier et les numéros de ligne, jamais leur contenu ; rien
# n'est compilé (le faux gradlew n'est pas appelé), rien n'est exécuté
refuse() {
  local motif="ligne\(s\) $1([^0-9,]|\$)"
  [[ "$CODE" == 2 && "$SORTIE" == *"$CONFIG_DEPOT/android.env"* && "$SORTIE" =~ $motif ]] \
    && [[ "$SORTIE" != *"touch"* && "$SORTIE" != *"piege"* && "$SORTIE" != *"/nulle/part"* && ! -e "$TMP/execute" ]] \
    && rien_de_compile
}
for forme in "touch \"$TMP/execute\"" "export ORG_ANDROID_APP_ID=example.piege.app" "ORG_ANDROID_APP_ID = example.piege.app" \
  "org_key_alias=piege" "PATH=/nulle/part"; do
  vide; reglages "$CONFIG_DEPOT/android.env" "# réglages de l'association" "" "$forme" "${COMPLET[@]}"
  construit
  verifie "ligne « ${forme/"$TMP"/…} » : arrêt qui nomme le fichier et la ligne 3, sans son contenu (code $CODE)" refuse 3
done
vide
reglages "$CONFIG_DEPOT/android.env" "# réglages de l'association" "" "touch \"$TMP/execute\"" "${COMPLET[@]}" \
  "ORG_X=\$(touch \"$TMP/execute2\")" "PATH=/nulle/part" "export ORG_START_PATH=/piege" "org_minuscule=1"
construit
verifie "plusieurs lignes non conformes : toutes nommées par leur numéro (3, 12, 13, 14) (code $CODE)" refuse "3, 12, 13, 14"
verifie "    aucune commande exécutée" eval '[[ ! -e "$TMP/execute" && ! -e "$TMP/execute2" ]]'
construit -- https://essai.invalid
verifie "    même avec l'adresse en argument (code $CODE)" refuse "3, 12, 13, 14"
charge
verifie "    la fonction seule rend le code 1 et ne reprend AUCUN réglage du fichier, pas même les lignes conformes" \
  eval '[[ "$CODE" == 1 ]] && ! vue "ORG_SHORT_NAME=CNE" && ! vue "ORG_APK_NAME=cne" && ! vue "PATH=/nulle/part"'
lance test-local.sh
verifie "    test-local.sh : même arrêt (code $CODE)" refuse "3, 12, 13, 14"

vide
reglages "$CONFIG_DEPOT/android.env" 'ORG_SHORT_NAME="Club nautique"' "ORG_NAME='Cercle des régates'" \
  '  ORG_KEY_ALIAS=clecne  ' 'ORG_ANDROID_PREFS_NAME="a' 'ORG_APK_NAME=un' 'ORG_APK_NAME=deux' 'ORG_START_PATH='
printf 'ORG_ANDROID_CHANNEL_ID=cne_rappels\r\nORG_APP_URL=https://club.association.example' >> "$CONFIG_DEPOT/android.env"
charge
verifie "guillemets ou apostrophes qui entourent la valeur : retirés" \
  eval 'vue "ORG_SHORT_NAME=Club nautique" && vue "ORG_NAME=Cercle des régates"'
verifie "    un guillemet isolé fait partie de la valeur" vue 'ORG_ANDROID_PREFS_NAME="a'
verifie "    espaces autour de la ligne et fin de ligne Windows : retirés" \
  eval 'vue "ORG_KEY_ALIAS=clecne" && vue "ORG_ANDROID_CHANNEL_ID=cne_rappels"'
verifie "    dernière ligne sans retour à la ligne : lue" vue "ORG_APP_URL=https://club.association.example"
verifie "    variable donnée deux fois : la dernière ligne vaut" vue "ORG_APK_NAME=deux"
verifie "    valeur vide : variable définie, vide" vue "ORG_START_PATH="

# --- 5. V5 : seuls les noms sont affichés ---------------------------------------------------------------------------
echo "— le chargement n'affiche que des noms de variables, jamais une valeur"
vide
reglages "$CONFIG_DEPOT/android.env" "ORG_SHORT_NAME=SENTINELLE-7391" "ORG_APP_URL=https://sentinelle-7392.association.example" \
  "ORG_KEY_ALIAS=SENTINELLE-7393" "ORG_ANDROID_APP_ID=example.sentinelle7394"
charge ORG_KEY_ALIAS=SENTINELLE-7396
verifie "le fichier est lu et ses variables sont exportées (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && vue "ORG_SHORT_NAME=SENTINELLE-7391" && vue "ORG_ANDROID_APP_ID=example.sentinelle7394"'
verifie "    la sortie nomme le fichier et la variable ORG_SHORT_NAME" \
  eval '[[ "$SORTIE" == *"▶ Réglages de l'\''association : $CONFIG_DEPOT/android.env"* && "$SORTIE" == *"ORG_SHORT_NAME"* ]]'
verifie "    la valeur SENTINELLE-7391 n'y figure pas" eval '[[ "$SORTIE" != *"SENTINELLE-7391"* ]]'
verifie "    aucune autre valeur non plus (fichier, terminal)" \
  eval 'shopt -s nocasematch; [[ "$SORTIE" != *sentinelle* ]]; code=$?; shopt -u nocasematch; (exit "$code")'
verifie "    la variable du terminal est gardée, et la sortie le dit par son nom" \
  eval 'vue "ORG_KEY_ALIAS=SENTINELLE-7396" && [[ "$SORTIE" == *"terminal"*"ORG_KEY_ALIAS"* ]]'
reglages "$CONFIG_DEPOT/android.env" "ORG_SHORT_NAME=SENTINELLE-7391" "pas une ligne SENTINELLE-7395" \
  "export ORG_KEY_ALIAS=SENTINELLE-7397"
charge
verifie "fichier refusé pour ses lignes 2 et 3 : le message nomme le fichier et ces numéros (code $CODE)" \
  eval '[[ "$CODE" == 1 && "$SORTIE" == *"$CONFIG_DEPOT/android.env"* && "$SORTIE" == *"ligne(s) 2, 3"* ]]'
verifie "    sans aucune valeur, ni d'une ligne conforme ni d'une ligne refusée" \
  eval 'shopt -s nocasematch; [[ "$SORTIE" != *sentinelle* ]]; code=$?; shopt -u nocasematch; (exit "$code")'

# --- 6. où le fichier est lu --------------------------------------------------------------------------------------
echo "— où le fichier est lu"
vide; reglages "$CONFIG_PERSO/android.env" "${COMPLET[@]}"
construit
verifie "android.env dans ~/.config/$NOM/ seul : lu (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && gradle_recoit "alias=clecne" && apk cne.apk && [[ "$SORTIE" == *"$CONFIG_PERSO/android.env"* ]]'
reglages "$CONFIG_DEPOT/android.env" "ORG_APP_URL=https://depot.association.example" "ORG_APK_NAME=depot"
construit
verifie "dans le dépôt ET dans ~/.config : celui du dépôt, seul (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && apk depot.apk && gradle_recoit "alias=$ALIAS" && gradle_ne_recoit_pas "-PORG_ANDROID_"'
construit ORG_ANDROID_ENV_FILE=/dev/null -- https://essai.invalid
verifie "ORG_ANDROID_ENV_FILE=/dev/null : rien n'est lu, valeurs par défaut (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && apk asso.apk && gradle_recoit "alias=$ALIAS" && gradle_ne_recoit_pas "-PORG_ANDROID_" && [[ "$SORTIE" != *"Réglages de l'\''association"* ]]'
construit ORG_ANDROID_ENV_FILE=/dev/null
verifie "    et sans adresse : arrêt (celle des fichiers n'est pas lue) (code $CODE)" eval '[[ "$CODE" == 2 ]] && rien_de_compile'
reglages "$TMP/autre config/reglages.env" "ORG_APP_URL=https://designe.association.example" "ORG_APK_NAME=designe"
construit "ORG_ANDROID_ENV_FILE=$TMP/autre config/reglages.env"
verifie "ORG_ANDROID_ENV_FILE=<fichier> : ce fichier-là, et aucun autre (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && apk designe.apk && gradle_recoit "argument=-PORG_APP_URL=https://designe.association.example" && gradle_recoit "alias=$ALIAS"'
construit "ORG_ANDROID_ENV_FILE=$TMP/autre config/absent.env"
verifie "ORG_ANDROID_ENV_FILE désigne un fichier introuvable : arrêt qui le nomme, rien de compilé (code $CODE)" \
  eval '[[ "$CODE" == 2 && "$SORTIE" == *"$TMP/autre config/absent.env"* ]] && rien_de_compile'

# --- 7. dossier de ressources de l'association ----------------------------------------------------------------------
echo "— dossier de ressources de l'association (ORG_ANDROID_BRANDING_DIR)"
vide; reglages "$CONFIG_DEPOT/android.env" "${COMPLET[@]}"
construit
verifie "aucun dossier .config/$NOM/android/ : propriété non transmise (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && gradle_ne_recoit_pas "ORG_ANDROID_BRANDING_DIR"'
mkdir -p "$CONFIG_DEPOT/android/res"
construit
verifie "dossier .config/$NOM/android/ présent : transmis, par son chemin absolu (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && gradle_recoit "argument=-PORG_ANDROID_BRANDING_DIR=$CONFIG_DEPOT/android"'
# (les dossiers désignés portent une ressource : désigné et vide, la construction est refusée — cas plus bas)
mkdir -p "$TMP/autre config/habillage/res/values" "$DEPOT/habillage relatif/res/values"
echo "<resources/>" > "$TMP/autre config/habillage/res/values/strings.xml"; echo "<resources/>" > "$DEPOT/habillage relatif/res/values/strings.xml"
construit "ORG_ANDROID_BRANDING_DIR=$TMP/autre config/habillage"
verifie "ORG_ANDROID_BRANDING_DIR absolu : il l'emporte sur le dossier de configuration" \
  gradle_recoit "argument=-PORG_ANDROID_BRANDING_DIR=$TMP/autre config/habillage"
construit "ORG_ANDROID_BRANDING_DIR=habillage relatif"
verifie "ORG_ANDROID_BRANDING_DIR relatif (terminal) : rendu absolu depuis la racine du dépôt avant d'être transmis" \
  gradle_recoit "argument=-PORG_ANDROID_BRANDING_DIR=$DEPOT/habillage relatif"
reglages "$CONFIG_DEPOT/android.env" "${COMPLET[@]}" "ORG_ANDROID_BRANDING_DIR=habillage relatif"
DEPUIS="$TMP" construit
verifie "ORG_ANDROID_BRANDING_DIR relatif (android.env), script lancé d'un autre dossier : même chemin absolu (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && gradle_recoit "argument=-PORG_ANDROID_BRANDING_DIR=$DEPOT/habillage relatif"'

echo "— habillage : toujours annoncé ; désigné et absent ou vide : refus"
habillage_dit() { grep -qxF -- "▶ Habillage : $1" <<< "$SORTIE"; }
vide; reglages "$CONFIG_DEPOT/android.env" "${COMPLET[@]}"
construit
verifie "aucun dossier : « Habillage : aucun (apparence générique du dépôt) » (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && habillage_dit "aucun (apparence générique du dépôt)"'
mkdir -p "$CONFIG_DEPOT/android/res"
construit
verifie "dossier du dépôt vide (non désigné) : construit, annoncé « 0 ressource », avec un avertissement (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && habillage_dit "$CONFIG_DEPOT/android — 0 ressource, fragment de manifeste : non" && [[ "$SORTIE" == *"⚠"*"vide"* ]]'
mkdir -p "$CONFIG_DEPOT/android/res/mipmap-mdpi" "$CONFIG_DEPOT/android/res/values"
echo "icone" > "$CONFIG_DEPOT/android/res/mipmap-mdpi/ic_launcher.png"; echo "<resources/>" > "$CONFIG_DEPOT/android/res/values/strings.xml"
construit
verifie "dossier du dépôt avec deux ressources : « 2 ressources, fragment de manifeste : non », sans avertissement (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && habillage_dit "$CONFIG_DEPOT/android — 2 ressources, fragment de manifeste : non" && [[ "$SORTIE" != *"⚠"*"vide"* ]]'
echo "<manifest/>" > "$CONFIG_DEPOT/android/AndroidManifest.xml"
construit
verifie "    avec un fragment AndroidManifest.xml : « fragment de manifeste : oui » (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && habillage_dit "$CONFIG_DEPOT/android — 2 ressources, fragment de manifeste : oui"'
mkdir -p "$TMP/autre config/fragment seul"; echo "<manifest/>" > "$TMP/autre config/fragment seul/AndroidManifest.xml"
construit "ORG_ANDROID_BRANDING_DIR=$TMP/autre config/fragment seul"
verifie "dossier désigné ne portant qu'un fragment : accepté, annoncé (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && habillage_dit "$TMP/autre config/fragment seul — 0 ressource, fragment de manifeste : oui" && gradle_recoit "argument=-PORG_ANDROID_BRANDING_DIR=$TMP/autre config/fragment seul"'
construit "ORG_ANDROID_BRANDING_DIR=$TMP/autre config/absent"
verifie "dossier désigné absent : refus qui nomme la variable et le dossier cherché, rien de compilé (code $CODE)" \
  eval '[[ "$CODE" == 2 && "$SORTIE" == *"ORG_ANDROID_BRANDING_DIR"* && "$SORTIE" == *"$TMP/autre config/absent"* ]] && rien_de_compile'
reglages "$CONFIG_DEPOT/android.env" "${COMPLET[@]}" "ORG_ANDROID_BRANDING_DIR=habillage absent"
construit
verifie "dossier désigné dans android.env (chemin relatif) et absent : refus, dossier cherché depuis la racine du dépôt (code $CODE)" \
  eval '[[ "$CODE" == 2 && "$SORTIE" == *"$DEPOT/habillage absent"* ]] && rien_de_compile'
reglages "$CONFIG_DEPOT/android.env" "${COMPLET[@]}"
mkdir -p "$TMP/autre config/habillage vide/res/values"
construit "ORG_ANDROID_BRANDING_DIR=$TMP/autre config/habillage vide"
verifie "dossier désigné vide (ni ressource ni fragment) : refus, rien de compilé (code $CODE)" \
  eval '[[ "$CODE" == 2 && "$SORTIE" == *"ORG_ANDROID_BRANDING_DIR"* && "$SORTIE" == *"$TMP/autre config/habillage vide"* && "$SORTIE" == *"vide"* ]] && rien_de_compile'
echo "pas un dossier" > "$TMP/autre config/fichier"
construit "ORG_ANDROID_BRANDING_DIR=$TMP/autre config/fichier"
verifie "un fichier désigné à la place du dossier : refus (code $CODE)" eval '[[ "$CODE" == 2 ]] && rien_de_compile'

echo "— habillage : cherché dans les mêmes dossiers que android.env (dépôt, puis dossier personnel)"
vide; reglages "$CONFIG_DEPOT/android.env" "${COMPLET[@]}"
mkdir -p "$CONFIG_PERSO/android/res/values"; echo "<resources/>" > "$CONFIG_PERSO/android/res/values/strings.xml"
construit
verifie "dossier android/ du dossier personnel seul : pris, annoncé, transmis (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && habillage_dit "$CONFIG_PERSO/android — 1 ressource, fragment de manifeste : non" && gradle_recoit "argument=-PORG_ANDROID_BRANDING_DIR=$CONFIG_PERSO/android"'
mkdir -p "$TMP/autre config/$NOM/android/res/values"; echo "<resources/>" > "$TMP/autre config/$NOM/android/res/values/strings.xml"
construit "XDG_CONFIG_HOME=$TMP/autre config"
verifie "    \$XDG_CONFIG_HOME/$NOM/android/ passe avant ~/.config (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && gradle_recoit "argument=-PORG_ANDROID_BRANDING_DIR=$TMP/autre config/$NOM/android"'
mkdir -p "$CONFIG_DEPOT/android/res/values"; echo "<resources/>" > "$CONFIG_DEPOT/android/res/values/strings.xml"
construit "XDG_CONFIG_HOME=$TMP/autre config"
verifie "    le dossier du dépôt passe avant les deux autres (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && gradle_recoit "argument=-PORG_ANDROID_BRANDING_DIR=$CONFIG_DEPOT/android" && habillage_dit "$CONFIG_DEPOT/android — 1 ressource, fragment de manifeste : non"'
rm -rf "$TMP/autre config/$NOM"

# --- 8. nom des fichiers APK --------------------------------------------------------------------------------------
echo "— ORG_APK_NAME : un simple nom de fichier"
vide; reglages "$CONFIG_DEPOT/android.env" "${COMPLET[@]}"
for refuse in "a/b" "../ailleurs" ".cache" "-option" "nom avec espace" "été" "aaaaaaaaaabbbbbbbbbbccccccccccddddddddddx"; do
  construit "ORG_APK_NAME=$refuse"
  verifie "ORG_APK_NAME=\"$refuse\" : refus, rien de compilé (code $CODE)" \
    eval '[[ "$CODE" == 2 && "$SORTIE" == *"ORG_APK_NAME"* ]] && rien_de_compile'
done
reglages "$CONFIG_DEPOT/android.env" "${COMPLET[@]}" "ORG_APK_NAME=a/b"
construit
verifie "ORG_APK_NAME=a/b dans android.env : même refus (code $CODE)" eval '[[ "$CODE" == 2 && "$SORTIE" == *"ORG_APK_NAME"* ]] && rien_de_compile'
construit "ORG_APK_OUT=$TMP/ailleurs.apk"
verifie "    même quand ORG_APK_OUT désigne le fichier produit (code $CODE)" eval '[[ "$CODE" == 2 && ! -e "$TMP/ailleurs.apk" ]] && rien_de_compile'
construit ORG_APK_NAME=Club_2.0-essai
verifie "ORG_APK_NAME=Club_2.0-essai : accepté (code $CODE)" eval '[[ "$CODE" == 0 ]] && apk Club_2.0-essai.apk'
construit ORG_APK_NAME=aaaaaaaaaabbbbbbbbbbccccccccccdddddddddd
verifie "ORG_APK_NAME de 40 caractères : accepté (code $CODE)" eval '[[ "$CODE" == 0 ]] && apk aaaaaaaaaabbbbbbbbbbccccccccccdddddddddd.apk'
construit ORG_APK_NAME=
verifie "ORG_APK_NAME vide : nom par défaut, android/asso.apk (code $CODE)" eval '[[ "$CODE" == 0 ]] && apk asso.apk'

# --- 9. les deux autres scripts -----------------------------------------------------------------------------------
echo "— test-local.sh et setup-push.sh lisent le même fichier"
vide
lance test-local.sh
verifie "test-local.sh sans android.env : android/asso-local.apk (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && apk asso-local.apk && gradle_recoit "alias=$ALIAS" && gradle_ne_recoit_pas "-PORG_ANDROID_"'
reglages "$CONFIG_DEPOT/android.env" "${COMPLET[@]}"; mkdir -p "$CONFIG_DEPOT/android"
lance test-local.sh
verifie "test-local.sh avec android.env : android/cne-local.apk (code $CODE)" eval '[[ "$CODE" == 0 ]] && apk cne-local.apk'
verifie "    serveur local (pas l'adresse du fichier), nom, identifiant, alias, dossier de ressources de l'association" \
  eval 'gradle_recoit "argument=-PORG_APP_URL=http://localhost:8080" && gradle_recoit "argument=-PORG_SHORT_NAME=CNE" && gradle_recoit "argument=-PORG_ANDROID_APP_ID=example.cne.app" && gradle_recoit "argument=-PORG_ANDROID_PREFS_NAME=cne_notifications" && gradle_recoit "alias=clecne" && gradle_recoit "argument=-PORG_ANDROID_BRANDING_DIR=$CONFIG_DEPOT/android"'
verifie "    le fichier n'est annoncé qu'une fois" eval '[[ "$(grep -c "Réglages de l'\''association" <<< "$SORTIE")" == 1 ]]'
lance test-local.sh ORG_APK_NAME=a/b
verifie "test-local.sh, ORG_APK_NAME=a/b : même refus (code $CODE)" eval '[[ "$CODE" == 2 && "$SORTIE" == *"ORG_APK_NAME"* ]] && rien_de_compile'

printf '{"project_info": {"project_id": "projet-essai"}, "client": [{"client_info": {"android_client_info": {"package_name": "example.cne.app"}}}]}\n' > "$TMP/google essai.json"
echo '{"type": "service_account", "project_id": "projet-essai", "private_key": "fausse", "client_email": "compte@projet-essai.invalid"}' > "$TMP/compte.json"
vide; : > "$TMP/env-push"
lance setup-push.sh "ORG_ENV_FILE=$TMP/env-push" -- "$TMP/google essai.json" "$TMP/compte.json"
verifie "setup-push.sh sans android.env : le projet Firebase d'un autre identifiant est refusé (code $CODE)" \
  eval '[[ "$CODE" != 0 && ! -e "$CONFIG_DEPOT/google-services.json" ]]'
reglages "$CONFIG_DEPOT/android.env" "${COMPLET[@]}"; : > "$TMP/env-push"
lance setup-push.sh "ORG_ENV_FILE=$TMP/env-push" -- "$TMP/google essai.json" "$TMP/compte.json"
verifie "setup-push.sh avec android.env : l'identifiant attendu est celui du fichier (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && cmp -s "$TMP/google essai.json" "$CONFIG_DEPOT/google-services.json"'
vide; reglages "$CONFIG_DEPOT/android.env" "${COMPLET[@]}" "export ORG_ANDROID_APP_ID=example.piege.app"; : > "$TMP/env-push"
lance setup-push.sh "ORG_ENV_FILE=$TMP/env-push" -- "$TMP/google essai.json" "$TMP/compte.json"
verifie "setup-push.sh, android.env avec une ligne non conforme : arrêt, rien de copié ni d'enregistré (code $CODE)" \
  eval '[[ "$CODE" == 2 && "$SORTIE" == *"ligne(s) 8"* && "$SORTIE" != *"piege"* && ! -e "$CONFIG_DEPOT/google-services.json" && ! -s "$TMP/env-push" ]]'

# --- 10. git ------------------------------------------------------------------------------------------------------
if command -v git >/dev/null && git -C "$RACINE" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  echo "— git"
  verifie ".config/$NOM/android.env est ignoré par git (.gitignore du dépôt)" git -C "$RACINE" check-ignore -q ".config/$NOM/android.env"
  verifie ".config/$NOM/android/ (ressources de l'association) aussi" git -C "$RACINE" check-ignore -q ".config/$NOM/android/res/x.png"
fi

if (( ECHECS )); then echo; echo "❌ $ECHECS échec(s)"; exit 1; fi
echo; echo "✅ Réglages de l'association lus dans un fichier local : tout est conforme"
