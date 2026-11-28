#!/usr/bin/env bash
# scripts/android/icones.sh : les images d'une association (icônes de lancement, logo) ne s'écrivent JAMAIS par-dessus
# des fichiers suivis par git. Elles vont dans le dossier d'habillage — celui que lira build-apk.sh : la destination
# donnée en argument, sinon ORG_ANDROID_BRANDING_DIR (terminal ou android.env), sinon .config/gestion-association/android/
# du dépôt — et une destination qui porte des fichiers suivis par git est refusée, sans rien écrire.
#
# RIEN DE RÉEL N'EST TOUCHÉ : le script est copié dans un faux dépôt git sous $TMPDIR (dont le chemin contient des
# espaces), avec un faux dossier personnel et un faux ImageMagick (« magick ») qui écrit un fichier témoin.
#
# Usage : bash scripts/android/tests/icones.sh        (quelques secondes)
set -u
RACINE="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
NOM="gestion-association"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
ECHECS=0

DEPOT="$TMP/faux dépôt"
PERSO="$TMP/dossier perso"
SUIVI="$DEPOT/android/app/src/main"
mkdir -p "$DEPOT/scripts/android" "$TMP/bin" "$PERSO"
cp "$RACINE/scripts/android/icones.sh" "$RACINE/scripts/android/emplacement-config.sh" "$DEPOT/scripts/android/"
# Faux magick : écrit « image » dans son dernier argument (préfixe « PNG32: » retiré) et note l'appel
cat > "$TMP/bin/magick" <<'FAUX'
#!/usr/bin/env bash
sortie="${*: -1}"; sortie="${sortie#PNG32:}"
echo "image du test" > "$sortie"
echo "$sortie" >> "$FAUX_MAGICK_JOURNAL"
FAUX
chmod +x "$TMP/bin/magick"
echo "logo" > "$TMP/logo.png"

# Les 16 images qu'attend l'application (mêmes noms que les fichiers neutres du dépôt)
IMAGES=(res/drawable/logo.png)
for densite in mdpi hdpi xhdpi xxhdpi xxxhdpi; do
  for image in ic_launcher ic_launcher_round ic_launcher_foreground; do IMAGES+=("res/mipmap-$densite/$image.png"); done
done
# Faux dépôt git : les 16 images neutres y sont SUIVIES, .config/ y est ignoré
for image in "${IMAGES[@]}"; do mkdir -p "$(dirname "$SUIVI/$image")"; echo "image neutre du dépôt" > "$SUIVI/$image"; done
printf '.config/\n' > "$DEPOT/.gitignore"
git -C "$DEPOT" init -q
git -C "$DEPOT" add -A
git -C "$DEPOT" -c user.name=Essai -c user.email=essai@association.example commit -q -m "faux dépôt"

verifie() { # verifie <libellé> <commande…>
  local libelle="$1"; shift
  if "$@"; then echo "✅ $libelle"; else
    echo "❌ $libelle"; ECHECS=$((ECHECS + 1))
    printf '%s\n' "${SORTIE:-}" | head -n 8 | sed 's/^/      sortie : /'
    git -C "$DEPOT" status --short | head -n 4 | sed 's/^/      git    : /'
  fi
}
# lance [VARIABLE=valeur…] [-- arguments d'icones.sh] : SORTIE, CODE ; journal du faux magick : $TMP/magick
lance() {
  local variables=()
  while [[ $# -gt 0 && "$1" != "--" ]]; do variables+=("$1"); shift; done
  [[ $# -eq 0 ]] || shift
  : > "$TMP/magick"
  SORTIE="$(cd "${DEPUIS:-$DEPOT}" && env -u XDG_CONFIG_HOME -u ORG_ANDROID_BRANDING_DIR -u ORG_ANDROID_ENV_FILE \
    PATH="$TMP/bin:$PATH" HOME="$PERSO" FAUX_MAGICK_JOURNAL="$TMP/magick" \
    ${variables[@]+"${variables[@]}"} bash "$DEPOT/scripts/android/icones.sh" "$@" 2>&1)"; CODE=$?
}
vide() { rm -rf "$DEPOT/.config" "$DEPOT/habillage" "$TMP/ailleurs" "$PERSO"; mkdir -p "$PERSO"; git -C "$DEPOT" checkout -q -- .; }
# ecrites <dossier> : les 16 images, et elles seules, sont celles du test dans ce dossier d'habillage
ecrites() {
  local image
  for image in "${IMAGES[@]}"; do [[ "$(cat "$1/$image" 2>/dev/null)" == "image du test" ]] || return 1; done
  [[ "$(find "$1" -type f | wc -l)" == "${#IMAGES[@]}" ]]
}
# depot_intact : aucun fichier suivi modifié, aucun fichier nouveau visible de git
depot_intact() { [[ -z "$(git -C "$DEPOT" status --short)" ]]; }
rien_d_ecrit() { [[ ! -s "$TMP/magick" ]] && depot_intact; }

echo "— destination par défaut : le dossier d'habillage du dépôt, jamais les fichiers suivis"
vide
lance -- "$TMP/logo.png"
verifie "sans destination : les 16 images dans .config/$NOM/android/res/ (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && ecrites "$DEPOT/.config/$NOM/android"'
verifie "    les fichiers suivis du dépôt (android/app/src/main/res/) sont intacts" depot_intact
verifie "    le message nomme le dossier écrit" eval '[[ "$SORTIE" == *"$DEPOT/.config/$NOM/android/res"* ]]'

echo "— destination donnée : argument, variable, android.env"
vide
lance -- "$TMP/logo.png" "$TMP/ailleurs/habillage"
verifie "destination en argument (hors dépôt) : les 16 images y sont, rien dans le dépôt (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && ecrites "$TMP/ailleurs/habillage" && depot_intact && [[ ! -e "$DEPOT/.config" ]]'
vide
lance "ORG_ANDROID_BRANDING_DIR=$TMP/ailleurs/de la variable" -- "$TMP/logo.png"
verifie "ORG_ANDROID_BRANDING_DIR : les images vont où build-apk.sh les lira (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && ecrites "$TMP/ailleurs/de la variable" && [[ ! -e "$DEPOT/.config" ]]'
vide
DEPUIS="$TMP" lance "ORG_ANDROID_BRANDING_DIR=.config/$NOM/relatif" -- "$TMP/logo.png"
verifie "    chemin relatif, script lancé d'un autre dossier : depuis la racine du dépôt (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && ecrites "$DEPOT/.config/$NOM/relatif"'
vide
mkdir -p "$DEPOT/.config/$NOM"; printf 'ORG_ANDROID_BRANDING_DIR=%s\n' "$TMP/ailleurs/d android.env" > "$DEPOT/.config/$NOM/android.env"
lance -- "$TMP/logo.png"
verifie "dossier désigné dans android.env : même destination que build-apk.sh (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && ecrites "$TMP/ailleurs/d android.env" && [[ ! -e "$DEPOT/.config/$NOM/android" ]]'
lance "ORG_ANDROID_BRANDING_DIR=$TMP/ailleurs/de la variable" -- "$TMP/logo.png" "$TMP/ailleurs/argument"
verifie "    l'argument l'emporte sur la variable et sur android.env (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && ecrites "$TMP/ailleurs/argument" && [[ ! -e "$TMP/ailleurs/de la variable" ]]'

echo "— destination suivie par git : refus, rien d'écrit"
vide
lance -- "$TMP/logo.png" "$SUIVI"
verifie "android/app/src/main (ses res/ sont suivis) en argument : refus qui nomme le dossier (code $CODE)" \
  eval '[[ "$CODE" == 2 && "$SORTIE" == *"suivi"* && "$SORTIE" == *"$SUIVI"* ]] && rien_d_ecrit'
lance "ORG_ANDROID_BRANDING_DIR=android/app/src/main" -- "$TMP/logo.png"
verifie "    le même, désigné par ORG_ANDROID_BRANDING_DIR (chemin relatif) : refus (code $CODE)" \
  eval '[[ "$CODE" == 2 && "$SORTIE" == *"suivi"* ]] && rien_d_ecrit'
( cd "$DEPOT" && ln -s android/app/src/main "lien vers main" )
lance -- "$TMP/logo.png" "$DEPOT/lien vers main"
verifie "    le même, atteint par un lien symbolique : refus (code $CODE)" \
  eval '[[ "$CODE" == 2 ]] && [[ ! -s "$TMP/magick" ]] && [[ "$(cat "$SUIVI/res/drawable/logo.png")" == "image neutre du dépôt" ]]'
rm -f "$DEPOT/lien vers main"
mkdir -p "$DEPOT/habillage/res/drawable"; echo "suivi" > "$DEPOT/habillage/res/drawable/autre.png"
git -C "$DEPOT" add habillage; git -C "$DEPOT" -c user.name=Essai -c user.email=essai@association.example commit -q -m "habillage suivi"
lance -- "$TMP/logo.png" "$DEPOT/habillage"
verifie "un dossier du dépôt dont un seul fichier est suivi : refus (code $CODE)" \
  eval '[[ "$CODE" == 2 && "$SORTIE" == *"suivi"* ]] && rien_d_ecrit'
git -C "$DEPOT" rm -q -r habillage; git -C "$DEPOT" -c user.name=Essai -c user.email=essai@association.example commit -q -m "retiré"

echo "— destination dans le dépôt, ni suivie ni ignorée : écrite, avec un avertissement"
vide
lance -- "$TMP/logo.png" "$DEPOT/habillage"
verifie "dossier neuf du dépôt, non ignoré : images écrites, avertissement « n'est pas ignoré par git » (code $CODE)" \
  eval '[[ "$CODE" == 0 ]] && ecrites "$DEPOT/habillage" && [[ "$SORTIE" == *"⚠"*"ignoré par git"* ]]'
vide
lance -- "$TMP/logo.png"
verifie "dossier d'habillage du dépôt (ignoré) : aucun avertissement (code $CODE)" \
  eval '[[ "$CODE" == 0 && "$SORTIE" != *"⚠"* ]]'

echo "— usage"
vide
lance
verifie "sans logo : usage, code 2, rien d'écrit (code $CODE)" eval '[[ "$CODE" == 2 && "$SORTIE" == *"Usage"* ]] && rien_d_ecrit'
lance -- "$TMP/absent.png"
verifie "logo introuvable : code 2, rien d'écrit (code $CODE)" eval '[[ "$CODE" == 2 ]] && rien_d_ecrit'

if (( ECHECS )); then echo; echo "❌ $ECHECS échec(s)"; exit 1; fi
echo; echo "✅ Icônes d'une association : écrites dans le dossier d'habillage, jamais sur des fichiers suivis : tout est conforme"
