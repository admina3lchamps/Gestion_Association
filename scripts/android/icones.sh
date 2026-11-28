#!/usr/bin/env bash
# Produit les images de l'application Android à partir du logo de l'association, DANS SON DOSSIER D'HABILLAGE (hors
# des fichiers suivis par git) — jamais par-dessus les images neutres du dépôt (android/app/src/main/res/) :
# - <habillage>/res/mipmap-*/ic_launcher_foreground.png : logo de l'icône adaptative (Android la pose sur le fond
#   « ic_launcher_background » de res/values/themes.xml et la découpe en rond, en carré arrondi… selon le téléphone) ;
# - …/ic_launcher.png et ic_launcher_round.png : icônes carrée et ronde, sur fond blanc ;
# - <habillage>/res/drawable/logo.png : logo de l'écran « Connexion impossible ».
#
# Usage : ./scripts/android/icones.sh <logo.png | logo.svg> [dossier d'habillage]
# Dossier d'habillage : celui donné en argument, sinon celui que désigne ORG_ANDROID_BRANDING_DIR (terminal ou
# android.env ; un chemin relatif part de la racine du dépôt), sinon .config/gestion-association/android/ du dépôt
# (ignoré par git) — là où build-apk.sh le lit. Il est créé au besoin. Un dossier qui porte des fichiers SUIVIS par
# git est refusé, sans rien écrire : les images d'une association n'entrent pas dans le dépôt.
# Le logo est sur fond transparent, de préférence large d'au moins 1024 points. Outils : ImageMagick (magick), et
# rsvg-convert pour un fichier SVG. Reconstruire ensuite l'APK (./scripts/android/build-apk.sh), qui annonce
# « Habillage : <dossier> — 16 ressources… ».
set -euo pipefail

[[ ( $# -eq 1 || $# -eq 2 ) && -f "$1" ]] || { echo "Usage : $0 <logo.png | logo.svg> [dossier d'habillage] (logo sur fond transparent)" >&2; exit 2; }
command -v magick >/dev/null || { echo "ImageMagick (commande « magick ») est nécessaire." >&2; exit 2; }
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
# shellcheck source=emplacement-config.sh
. "$REPO_ROOT/scripts/android/emplacement-config.sh"

# Destination : le dossier d'habillage que lira build-apk.sh (mêmes réglages, android.env compris)
HABILLAGE="${2:-}"
if [[ -n "$HABILLAGE" ]]; then
  [[ "$HABILLAGE" == /* ]] || HABILLAGE="$PWD/$HABILLAGE"
else
  reglages_locaux "$REPO_ROOT" || { echo "  Aucune image n'a été écrite." >&2; exit 2; }
  HABILLAGE="${ORG_ANDROID_BRANDING_DIR:-$(config_depot "$REPO_ROOT")/android}"
  [[ "$HABILLAGE" == /* ]] || HABILLAGE="$REPO_ROOT/$HABILLAGE"
fi
# Jamais sur des fichiers suivis par git : dossier résolu (liens symboliques suivis) depuis son premier parent existant
existant="$HABILLAGE"; reste=""
while [[ ! -d "$existant" ]]; do reste="/$(basename "$existant")$reste"; existant="$(dirname "$existant")"; done
existant="$(cd -P "$existant" && pwd)"
if command -v git >/dev/null 2>&1 && git -C "$existant" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  if [[ -n "$(git -C "$existant" ls-files -- "$existant$reste" 2>/dev/null | head -n 1)" ]]; then
    echo "✖ $HABILLAGE porte des fichiers suivis par git : les images d'une association ne s'écrivent pas dans le dépôt." >&2
    echo "  Aucune image n'a été écrite. Lancez le script sans destination (dossier d'habillage" \
         "$(config_depot "$REPO_ROOT")/android, ignoré par git), ou donnez un dossier hors des fichiers suivis." >&2
    exit 2
  fi
  code=0; git -C "$existant" check-ignore -q "$existant$reste/res/drawable/logo.png" >/dev/null 2>&1 || code=$?
  if (( code == 1 )); then
    echo "⚠ $HABILLAGE n'est pas ignoré par git : ces images seraient proposées au prochain « git add ». Rangez" \
         "l'habillage hors des fichiers suivis ($(config_depot "$REPO_ROOT")/android), ou ajoutez ce dossier à .gitignore." >&2
  fi
fi
RES="$HABILLAGE/res"
mkdir -p "$RES/drawable"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# Logo sans ses marges ; un SVG est d'abord dessiné en 1024 points de large
SOURCE="$1"
if [[ "${SOURCE,,}" == *.svg ]]; then
  command -v rsvg-convert >/dev/null || { echo "rsvg-convert est nécessaire pour un logo SVG." >&2; exit 2; }
  rsvg-convert -w 1024 "$SOURCE" -o "$TMP/source.png"
  SOURCE="$TMP/source.png"
fi
magick "$SOURCE" -background none -trim +repage "$TMP/logo.png"

# ecrit <fichier> <opérations magick…> : PNG sans date ni métadonnées (le même logo redonne les mêmes fichiers)
ecrit() {
  local fichier="$1"; shift
  magick "$@" -strip -define png:exclude-chunks=date,time -define png:compression-level=9 "PNG32:$fichier"
}
# logo <côté> : le logo réduit pour tenir dans un carré de ce côté
logo() { printf '%s\n' "(" "$TMP/logo.png" -resize "${1}x${1}" ")"; }

# Densités d'écran : une icône mesure 48 dp, le dessin d'une icône adaptative 108 dp
for densite in mdpi:1 hdpi:1.5 xhdpi:2 xxhdpi:3 xxxhdpi:4; do
  dossier="$RES/mipmap-${densite%%:*}"
  icone="$(awk "BEGIN { print 48 * ${densite##*:} }")"
  dessin="$(awk "BEGIN { print 108 * ${densite##*:} }")"
  mkdir -p "$dossier"
  # Icône adaptative : seul un disque de 66 dp au centre est toujours visible ; le logo (43 % du dessin) y tient entier
  mapfile -t reduit < <(logo "$((dessin * 43 / 100))")
  ecrit "$dossier/ic_launcher_foreground.png" -size "${dessin}x${dessin}" xc:none "${reduit[@]}" -gravity center -composite
  mapfile -t reduit < <(logo "$((icone * 66 / 100))")
  ecrit "$dossier/ic_launcher.png" -size "${icone}x${icone}" xc:none -fill white \
    -draw "roundrectangle 0,0 $((icone - 1)),$((icone - 1)) $((icone / 8)),$((icone / 8))" "${reduit[@]}" -gravity center -composite
  mapfile -t reduit < <(logo "$((icone * 60 / 100))")
  ecrit "$dossier/ic_launcher_round.png" -size "${icone}x${icone}" xc:none -fill white \
    -draw "circle $((icone / 2)),$((icone / 2)) $((icone / 2)),0" "${reduit[@]}" -gravity center -composite
done

# Écran « Connexion impossible » : logo seul, sur fond transparent (affiché en 96 dp)
mapfile -t reduit < <(logo 288)
ecrit "$RES/drawable/logo.png" "${reduit[@]}"
echo "✅ Icônes et logo écrits dans $RES (mipmap-*/ic_launcher*.png, drawable/logo.png)"
echo "  Les images neutres du dépôt ne sont pas modifiées. À la construction, build-apk.sh annonce « Habillage : … » :" \
     "ce doit être $HABILLAGE."
