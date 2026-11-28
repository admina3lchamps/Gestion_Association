#!/usr/bin/env bash
# Fichiers propres à l'installation : ce qu'une association fournit en plus des réglages ORG_…, sans rien modifier dans
# le dépôt — ses images (logo, icône de l'onglet, icônes de l'application installée, bannière des e-mails), un script
# exécuté par le navigateur avant l'application, et, pour une base née d'une autre édition de l'application, le texte
# d'origine de migrations déjà appliquées et des rappels Flyway propres à sa base.
#
# Ils vivent dans un dossier ignoré par git, <dépôt>/.config/gestion-association/installation/ (ou ORG_INSTALLATION_DIR),
# rangés comme les ressources de l'application (backend/src/main/resources/) — liste FERMÉE :
#
#   static/logo.png  static/favicon.png  static/banniere.png  static/installation.js
#   static/icons/icon-192.png  icon-512.png  icon-maskable-192.png  icon-maskable-512.png  apple-touch-icon.png
#   db/migration/V<n>__<nom>.sql      seulement à la place d'une migration du dépôt qui porte exactement ce nom
#   db/installation/postgresql/afterMigrate.sql  beforeMigrate.sql  beforeValidate.sql     rappels Flyway, par type de
#   db/installation/h2/afterMigrate.sql  beforeMigrate.sql  beforeValidate.sql             base (second emplacement de
#                                     Flyway, application.yml : classpath:db/installation/{vendor}) — un rappel écrit
#                                     pour PostgreSQL n'est jamais lu par une base H2, qui refuserait de démarrer
#
# Tout autre fichier, un lien symbolique, une image qui n'est pas un PNG : refus, et rien n'est posé. Sans ce dossier
# (ou vide) : rien ne change. Ces fichiers ne sont jamais écrits dans frontend/public ni dans backend/src/main/resources :
#   - image Docker (scripts/azure/deploy.sh) : posés dans backend/src/installation/ (ignoré par git) le temps de la
#     construction, puis recopiés par-dessus les ressources DANS l'image par le Dockerfile ;
#   - démarrage local (scripts/dev/run-local.sh) : les fichiers de static/ seulement, posés dans
#     backend/target/installation/ (ignoré par git), placé en tête du chemin des classes du serveur. Les migrations et
#     rappels de l'installation, écrits pour SA base, ne s'appliquent pas à la base H2 locale ; Flyway refuse d'ailleurs
#     une migration présente à deux endroits du chemin des classes.
#
# Usage :
#   scripts/installation.sh verifier                       liste (noms seulement) ce qui serait posé ; code 1 si un fichier est refusé
#   scripts/installation.sh poser <destination> [static]   vide <destination>, y pose les fichiers (ou ceux de static/
#                                                          seulement) ; code 3 s'il n'y a rien à poser
#   scripts/installation.sh retirer <destination>          supprime <destination>
# <destination> est refusée si elle est le dossier de l'installation (celui d'ORG_INSTALLATION_DIR, ou celui du dépôt :
# .config/gestion-association/installation), un dossier qui le contient (la racine du dépôt, « / »…) ou un dossier
# dedans. ORG_INSTALLATION_DIR définie sur un chemin qui n'existe pas, ou un dossier illisible : refus.
set -euo pipefail

RACINE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SOURCE="${ORG_INSTALLATION_DIR:-$RACINE/.config/gestion-association/installation}"
[[ "$SOURCE" == "/" ]] || SOURCE="${SOURCE%/}"
MIGRATIONS="$RACINE/backend/src/main/resources/db/migration"

refus() { printf '\033[1;31m✖ Fichiers propres à l'"'"'installation : %s\033[0m\n' "$1" >&2; shift; [[ $# -eq 0 ]] || printf '  %s\n' "$@" >&2; exit 1; }

# accepte <chemin relatif> : vrai si le chemin fait partie de la liste fermée
accepte() {
  case "$1" in
    static/logo.png|static/favicon.png|static/banniere.png|static/installation.js) return 0 ;;
    static/icons/icon-192.png|static/icons/icon-512.png|static/icons/icon-maskable-192.png) return 0 ;;
    static/icons/icon-maskable-512.png|static/icons/apple-touch-icon.png) return 0 ;;
    db/installation/postgresql/afterMigrate.sql|db/installation/postgresql/beforeMigrate.sql|db/installation/postgresql/beforeValidate.sql) return 0 ;;
    db/installation/h2/afterMigrate.sql|db/installation/h2/beforeMigrate.sql|db/installation/h2/beforeValidate.sql) return 0 ;;
    db/migration/V*__*.sql) [[ "$1" =~ ^db/migration/V[0-9]+__[A-Za-z0-9_]+\.sql$ && -f "$MIGRATIONS/${1#db/migration/}" ]] ;;
    *) return 1 ;;
  esac
}

# liste : chemins relatifs acceptés, un par ligne (rien si le dossier manque ou est vide) ; arrêt au premier refus
liste() {
  [[ -e "$SOURCE" || -L "$SOURCE" || -z "${ORG_INSTALLATION_DIR:-}" ]] || refus "ORG_INSTALLATION_DIR désigne un dossier qui n'existe pas : $SOURCE"
  [[ -e "$SOURCE" || -L "$SOURCE" ]] || return 0
  [[ -d "$SOURCE" && ! -L "$SOURCE" ]] || refus "$SOURCE n'est pas un dossier."
  local chemin relatif
  find "$SOURCE" -mindepth 1 > /dev/null || refus "$SOURCE ne peut pas être lu en entier (droits d'un sous-dossier ?)."
  while IFS= read -r -d '' chemin; do
    relatif="${chemin#"$SOURCE"/}"
    [[ -d "$chemin" && ! -L "$chemin" ]] && continue
    [[ -f "$chemin" && ! -L "$chemin" ]] || refus "« $relatif » n'est pas un fichier ordinaire (lien symbolique ?)."
    accepte "$relatif" || refus "« $relatif » ne fait pas partie des fichiers acceptés." \
      "Liste fermée : en-tête de scripts/installation.sh. Une migration ne peut que remplacer une migration du dépôt de même nom."
    if [[ "$relatif" == *.png ]]; then
      [[ "$(head -c 8 "$chemin" | od -An -tx1 | tr -d ' \n')" == "89504e470d0a1a0a" ]] || refus "« $relatif » n'est pas une image PNG."
    fi
    printf '%s\n' "$relatif"
  done < <(find "$SOURCE" -mindepth 1 -print0 | sort -z)
}

# resout <chemin> : chemin absolu, liens suivis, que le chemin existe ou non. « realpath -m » n'existe que dans GNU
# coreutils (ni macOS, ni BusyBox) : à défaut, python3 — que deploy.sh exige déjà — donne le même résultat.
resout() {
  realpath -m -- "$1" 2>/dev/null && return 0
  python3 -c 'import os, sys; print(os.path.realpath(sys.argv[1]))' "$1" 2>/dev/null \
    || refus "ni « realpath -m » (GNU coreutils) ni python3 ne sont disponibles : impossible de contrôler la destination « $1 » avant de la vider."
}

# rien_nulle_part <destination> : ni <destination>, ni dossier de l'installation (réglé ou du dépôt) — rien à vider,
# rien à protéger, rien à poser : aucun chemin n'est alors résolu (une installation qui ne fournit aucun fichier)
existe() { [[ -e "$1" || -L "$1" ]]; }
rien_nulle_part() { ! existe "$1" && ! existe "$SOURCE" && ! existe "$RACINE/.config/gestion-association/installation"; }

# vide <destination> : la supprime — jamais le dossier de l'installation lui-même, ni un dossier qui le contient ou
# qu'il contient (ces fichiers, ignorés par git, n'existent nulle part ailleurs). La règle vaut pour le dossier désigné
# par ORG_INSTALLATION_DIR et pour celui du dépôt, sur les chemins résolus (destination encore absente comprise).
vide() {
  local ici la
  ici="$(resout "$1")" || exit 1; ici="${ici%/}/"
  for la in "$SOURCE" "$RACINE/.config/gestion-association/installation"; do
    la="$(resout "$la")" || exit 1; la="${la%/}/"
    [[ "$ici" != "$la"* && "$la" != "$ici"* ]] || refus "la destination « $1 » se confond avec le dossier de l'installation (${la%/})."
  done
  rm -rf "${1:?}"
}

case "${1:-}" in
  verifier)
    fichiers="$(liste)"
    if [[ -z "$fichiers" ]]; then echo "Aucun fichier propre à l'installation ($SOURCE)."; else printf '%s\n' "$fichiers"; fi ;;
  poser)
    destination="${2:?destination attendue}"
    # Ni reste ni dossier de l'installation : rien à poser (liste refuse encore un ORG_INSTALLATION_DIR inexistant)
    if rien_nulle_part "$destination"; then liste > /dev/null; exit 3; fi
    # La destination est vidée D'ABORD, même si un fichier est refusé ensuite : un reste n'est jamais envoyé
    vide "$destination"
    fichiers="$(liste)"
    [[ "${3:-}" != static ]] || fichiers="$(grep '^static/' <<< "$fichiers" || true)"
    [[ -n "$fichiers" ]] || exit 3
    while IFS= read -r relatif; do
      mkdir -p "$destination/$(dirname "$relatif")"
      cp "$SOURCE/$relatif" "$destination/$relatif"
    done <<< "$fichiers" ;;
  retirer)
    destination="${2:?destination attendue}"
    if ! rien_nulle_part "$destination"; then vide "$destination"; fi ;;
  *) sed -n '2,34p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//' >&2; exit 2 ;;
esac
