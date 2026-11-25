#!/usr/bin/env bash
# Produit les images de l'application Android à partir du logo de l'association :
# - android/app/src/main/res/mipmap-*/ic_launcher_foreground.png : logo de l'icône adaptative (Android la pose sur le
#   fond « ic_launcher_background » de res/values/themes.xml et la découpe en rond, en carré arrondi… selon le téléphone) ;
# - …/ic_launcher.png et ic_launcher_round.png : icônes carrée et ronde, sur fond blanc ;
# - android/app/src/main/res/drawable/logo.png : logo de l'écran « Connexion impossible ».
#
# Usage : ./scripts/android/icones.sh <logo.png | logo.svg>
# Le logo est sur fond transparent, de préférence large d'au moins 1024 points. Outils : ImageMagick (magick), et
# rsvg-convert pour un fichier SVG. Reconstruire ensuite l'APK (./scripts/android/build-apk.sh).
set -euo pipefail

[[ $# -eq 1 && -f "$1" ]] || { echo "Usage : $0 <logo.png | logo.svg> (logo sur fond transparent)" >&2; exit 2; }
command -v magick >/dev/null || { echo "ImageMagick (commande « magick ») est nécessaire." >&2; exit 2; }
RES="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)/android/app/src/main/res"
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
