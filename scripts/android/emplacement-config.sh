#!/usr/bin/env bash
# shellcheck disable=SC2034  # CLE_DOSSIER, CLE_A_CREER, PROJET_FIREBASE, CONFIG_DOSSIERS : lus par les scripts qui chargent ce fichier
# Où se trouvent les fichiers de configuration locaux de l'application Android : la clé de signature
# (android-release.jks), son mot de passe (android-release.pass), le projet Firebase des notifications push
# (google-services.json) et les réglages de l'association (android.env). Fichier à charger (« . ») :
# scripts/android/build-apk.sh, test-local.sh et setup-push.sh le font.
#
# Dossiers lus, dans cet ordre :
#   1. <dépôt>/.config/gestion-association/   dans le dossier du dépôt — ignoré par git (.gitignore) et jamais envoyé
#                                             dans l'image Docker (.dockerignore, liste blanche). C'est le seul que
#                                             voit un assistant dont le bac à sable se limite au dossier du dépôt.
#   2. ~/.config/gestion-association/         dossier personnel : l'emplacement des versions précédentes, toujours lu
#                                             — une installation existante n'a rien à déplacer. Si XDG_CONFIG_HOME est
#                                             défini et désigne un autre dossier, $XDG_CONFIG_HOME/gestion-association/
#                                             est lu juste avant lui : les deux comptent (un terminal qui définit cette
#                                             variable ne cache pas la clé de ~/.config).
# Les variables ORG_KEYSTORE_FILE (avec ORG_KEYSTORE_PASSWORD, ORG_KEY_ALIAS, ORG_KEY_PASSWORD) et
# ORG_GOOGLE_SERVICES_FILE gardent la priorité : avec elles, ces dossiers ne sont pas consultés.
#
# Clé de signature — un APK signé d'une autre clé ne met plus à jour l'application installée sur les téléphones :
#   - la clé et son mot de passe sont toujours pris ENSEMBLE, dans le même dossier ;
#   - la clé existe à plusieurs endroits : identiques (comparaison d'octets), la première dans l'ordre ci-dessus est
#     prise (celle du dépôt) ; différentes, le script s'arrête, car rien ne dit laquelle a signé l'application distribuée ;
#   - une clé sans son mot de passe, ou un mot de passe sans sa clé : arrêt, jamais de clé neuve par-dessus ;
#   - un de ces dossiers existe mais est illisible (droits) : pas de clé neuve non plus, arrêt si aucune clé n'est
#     trouvée ailleurs ;
#   - une clé n'est créée que s'il n'y en a NULLE PART (aucun de ces dossiers), et elle l'est dans le dossier du dépôt.
#
# Réglages de l'association — android.env, facultatif : des lignes ORG_<NOM>=<valeur> (adresse du site, nom,
# identifiant de l'application, alias de la clé…) que les scripts reprennent comme si elles avaient été tapées dans le
# terminal ; le premier android.env trouvé dans l'ordre ci-dessus est lu, seul. Ce fichier ne porte aucun secret (ni
# mot de passe ni clé) : fonction reglages_locaux, plus bas.
#
# Rien du contenu de ces fichiers n'est jamais affiché.

CONFIG_NOM="gestion-association"

# config_depot <racine du dépôt> : dossier de configuration du dépôt
config_depot() { printf '%s' "$1/.config/$CONFIG_NOM"; }

# config_dossiers <racine du dépôt> : tous les dossiers de configuration, dans l'ordre de lecture → tableau
# CONFIG_DOSSIERS (dépôt ; $XDG_CONFIG_HOME/… s'il est défini ; ~/.config/…, une seule fois s'ils se confondent)
config_dossiers() {
  local maison="${HOME:-}/.config/$CONFIG_NOM" xdg=""
  CONFIG_DOSSIERS=("$(config_depot "$1")")
  if [[ -n "${XDG_CONFIG_HOME:-}" ]]; then
    xdg="$XDG_CONFIG_HOME/$CONFIG_NOM"
    CONFIG_DOSSIERS+=("$xdg")
  fi
  if [[ -z "$xdg" || ( -n "${HOME:-}" && "$maison" != "$xdg" && ! "$maison" -ef "$xdg" ) ]]; then
    CONFIG_DOSSIERS+=("$maison")
  fi
}

_config_present() { [[ -e "$1" || -L "$1" ]]; }
_config_refus() { printf '\033[1;31m✖ %s\033[0m\n' "$1" >&2; shift; [[ $# -eq 0 ]] || printf '  %s\n' "$@" >&2; }

# cle_de_signature <racine du dépôt> : cherche la clé de signature, sans rien créer ni modifier. Résultat :
#   CLE_DOSSIER   dossier de la clé et de son mot de passe
#   CLE_A_CREER   1 s'il n'y a de clé dans AUCUN des dossiers (elle est à créer dans CLE_DOSSIER, celui du dépôt), sinon 0
# Code 1, avec un message sur la sortie d'erreur, quand la construction doit s'arrêter.
cle_de_signature() {
  local dossier cle passe autre avec=() fermes=()
  config_dossiers "$1"
  CLE_DOSSIER="${CONFIG_DOSSIERS[0]}"
  CLE_A_CREER=0
  for dossier in "${CONFIG_DOSSIERS[@]}"; do
    cle="$dossier/android-release.jks"
    passe="$dossier/android-release.pass"
    # Dossier présent mais fermé (droits) : on ne peut pas savoir s'il contient une clé
    if _config_present "$dossier" && [[ ! -d "$dossier" || ! -r "$dossier" || ! -x "$dossier" ]]; then
      fermes+=("$dossier")
      continue
    fi
    if _config_present "$cle" && ! _config_present "$passe"; then
      _config_refus "Clé de signature Android sans son mot de passe : $cle existe, mais pas $passe." \
        "La clé et son mot de passe vont ensemble, dans le même dossier : remettez android-release.pass à côté de la clé" \
        "(ou désignez la clé avec ORG_KEYSTORE_FILE, ORG_KEYSTORE_PASSWORD, ORG_KEY_ALIAS et ORG_KEY_PASSWORD)."
      return 1
    fi
    if _config_present "$passe" && ! _config_present "$cle"; then
      _config_refus "Mot de passe sans clé de signature Android : $passe existe, mais pas la clé android-release.jks du même dossier." \
        "Aucune clé neuve n'est créée par-dessus : un APK signé d'une autre clé ne serait plus une mise à jour de l'application" \
        "déjà installée. Remettez la clé à côté de son mot de passe ; s'il n'y a jamais eu de clé, supprimez ce fichier."
      return 1
    fi
    if _config_present "$cle"; then
      if [[ ! -f "$cle" || ! -r "$cle" || ! -f "$passe" || ! -r "$passe" || ! -s "$passe" ]]; then
        _config_refus "Clé de signature Android illisible, ou mot de passe illisible ou vide : $cle et $passe."
        return 1
      fi
      avec+=("$dossier")
    fi
  done
  if (( ${#avec[@]} == 0 )); then
    if (( ${#fermes[@]} )); then
      _config_refus "Dossier de configuration illisible : ${fermes[*]}" \
        "Impossible de savoir s'il contient déjà la clé de signature Android : aucune clé neuve n'est créée (un APK signé" \
        "d'une autre clé ne serait plus une mise à jour de l'application déjà installée). Rendez ce dossier lisible, ou" \
        "désignez la clé avec ORG_KEYSTORE_FILE, ORG_KEYSTORE_PASSWORD, ORG_KEY_ALIAS et ORG_KEY_PASSWORD."
      return 1
    fi
    CLE_A_CREER=1
    return 0
  fi
  CLE_DOSSIER="${avec[0]}"
  for autre in ${fermes[@]+"${fermes[@]}"}; do
    printf '⚠ %s est illisible : impossible de vérifier que ce dossier ne contient pas une autre clé de signature.\n' "$autre" >&2
  done
  for autre in "${avec[@]:1}"; do
    if ! cmp -s "$CLE_DOSSIER/android-release.jks" "$autre/android-release.jks"; then
      _config_refus "Deux clés de signature Android différentes :" \
        "  $CLE_DOSSIER/android-release.jks" \
        "  $autre/android-release.jks" \
        "Une seule a signé l'application déjà installée sur les téléphones, et un APK signé avec l'autre ne serait plus" \
        "une mise à jour : Android le refuserait, il faudrait désinstaller l'application. Gardez la bonne avec son mot de" \
        "passe et écartez l'autre paire (renommez son dossier), ou désignez la clé avec ORG_KEYSTORE_FILE," \
        "ORG_KEYSTORE_PASSWORD, ORG_KEY_ALIAS et ORG_KEY_PASSWORD. Pour savoir laquelle est la bonne, comparez un APK signé" \
        "avec chacune à l'APK déjà distribué : scripts/android/verifier-mise-a-jour.sh."
      return 1
    fi
    if [[ "$(cat "$CLE_DOSSIER/android-release.pass")" != "$(cat "$autre/android-release.pass")" ]]; then
      printf '⚠ Même clé de signature dans %s et dans %s, mais deux mots de passe différents : celui de %s est utilisé.\n' \
        "$CLE_DOSSIER" "$autre" "$CLE_DOSSIER" >&2
    fi
  done
}

# projet_firebase <racine du dépôt> : google-services.json à employer → PROJET_FIREBASE (le fichier peut ne pas
# exister : pas de notifications push). Ordre : ORG_GOOGLE_SERVICES_FILE, dossier du dépôt, dossier personnel
# ($XDG_CONFIG_HOME/… puis ~/.config/…), puis android/app/google-services.json.
projet_firebase() {
  local dossier
  PROJET_FIREBASE="$1/android/app/google-services.json"
  if [[ -n "${ORG_GOOGLE_SERVICES_FILE:-}" ]]; then
    if [[ -f "$ORG_GOOGLE_SERVICES_FILE" ]]; then PROJET_FIREBASE="$ORG_GOOGLE_SERVICES_FILE"; fi
    return 0
  fi
  config_dossiers "$1"
  for dossier in "${CONFIG_DOSSIERS[@]}"; do
    if [[ -f "$dossier/google-services.json" ]]; then PROJET_FIREBASE="$dossier/google-services.json"; return 0; fi
  done
}

# reglages_locaux <racine du dépôt> : reprend les réglages de l'association écrits dans un fichier local — le fichier que
# désigne ORG_ANDROID_ENV_FILE (/dev/null : aucun), sinon le premier android.env des dossiers de configuration. Sans
# fichier : rien ne change, rien n'est affiché.
#   - seules comptent les lignes ORG_<NOM>=<valeur> (nom en majuscules, chiffres et « _ ») ; les guillemets ou les
#     apostrophes qui entourent la valeur sont retirés ; une variable donnée deux fois prend la dernière valeur ;
#   - lignes vides et commentaires (« # » en début de ligne) sont passés ; toute AUTRE ligne (« export ORG_…= »,
#     espaces autour de « = », nom en minuscules, commande) fait refuser le fichier ENTIER, sans rien en reprendre :
#     un réglage perdu en silence ferait construire une autre application que celle déjà distribuée ;
#   - le fichier est LU comme des données, jamais exécuté : une valeur « $(commande) » reste ce texte ;
#   - une variable déjà définie dans le terminal, même vide, l'emporte ; les autres sont exportées ;
#   - seuls les NOMS des variables sont affichés, jamais une valeur.
# Code 1, avec un message sur la sortie d'erreur, si le fichier désigné ou trouvé ne peut pas être lu, ou s'il contient
# une ligne non conforme (le message nomme le fichier et les numéros de ligne, jamais leur contenu).
reglages_locaux() {
  local LC_ALL=C  # noms et espaces comparés octet par octet, quelle que soit la langue du terminal
  local fichier="" dossier ligne nom valeur numero=0 refusees="" repris=() gardees=() exports=()
  local -A du_fichier=() du_terminal=()
  if [[ -n "${ORG_ANDROID_ENV_FILE:-}" ]]; then
    fichier="$ORG_ANDROID_ENV_FILE"
    if [[ "$fichier" == /dev/null ]]; then return 0; fi
    if [[ ! -f "$fichier" ]]; then
      _config_refus "Fichier de réglages introuvable : $fichier (variable ORG_ANDROID_ENV_FILE)." \
        "Sans lui, l'application serait construite avec les valeurs par défaut — une AUTRE application que celle déjà" \
        "distribuée. Corrigez le chemin, ou retirez la variable pour lire android.env dans le dossier de configuration."
      return 1
    fi
  else
    config_dossiers "$1"
    for dossier in "${CONFIG_DOSSIERS[@]}"; do
      if [[ -f "$dossier/android.env" ]]; then fichier="$dossier/android.env"; break; fi
    done
    if [[ -z "$fichier" ]]; then return 0; fi
  fi
  if [[ ! -r "$fichier" ]]; then
    _config_refus "Fichier de réglages illisible (droits) : $fichier"
    return 1
  fi
  while IFS= read -r ligne || [[ -n "$ligne" ]]; do
    numero=$((numero + 1))
    ligne="${ligne%$'\r'}"
    ligne="${ligne#"${ligne%%[![:space:]]*}"}"
    ligne="${ligne%"${ligne##*[![:space:]]}"}"
    if [[ -z "$ligne" || "$ligne" == \#* ]]; then continue; fi
    if [[ ! "$ligne" =~ ^(ORG_[A-Z0-9_]+)=(.*)$ ]]; then refusees+="${refusees:+, }$numero"; continue; fi
    nom="${BASH_REMATCH[1]}"
    valeur="${BASH_REMATCH[2]}"
    if [[ ${#valeur} -ge 2 && ( ( "$valeur" == \"* && "$valeur" == *\" ) || ( "$valeur" == \'* && "$valeur" == *\' ) ) ]]; then
      valeur="${valeur:1:${#valeur}-2}"
    fi
    if [[ -z "${du_fichier[$nom]:-}" ]]; then
      if [[ -v "$nom" ]]; then
        if [[ -z "${du_terminal[$nom]:-}" ]]; then gardees+=("$nom"); du_terminal[$nom]=1; fi
        continue
      fi
      repris+=("$nom")
      du_fichier[$nom]=1
    fi
    exports+=("$nom=$valeur")
  done < "$fichier"
  if [[ -n "$refusees" ]]; then
    _config_refus "Fichier de réglages refusé : $fichier, ligne(s) $refusees." \
      "Chaque ligne est un réglage ORG_NOM=valeur (nom en majuscules, sans « export », sans espace autour de « = »)," \
      "un commentaire (« # » en début de ligne) ou une ligne vide. Aucun réglage de ce fichier n'a été repris : avec un" \
      "réglage perdu, l'application construite serait une AUTRE application que celle déjà distribuée."
    return 1
  fi
  for ligne in ${exports[@]+"${exports[@]}"}; do export "${ligne%%=*}=${ligne#*=}"; done
  printf "▶ Réglages de l'association : %s\n" "$fichier"
  if (( ${#repris[@]} )); then
    printf '  repris : %s\n' "${repris[*]}"
  else
    printf '  aucun réglage repris\n'
  fi
  if (( ${#gardees[@]} )); then
    printf "  déjà définis dans le terminal, qui l'emporte : %s\n" "${gardees[*]}"
  fi
}

# config_avertit_git <racine du dépôt> <fichier> : avertissement si ce fichier du dossier du dépôt pourrait être
# versionné (dépôt git dont le .gitignore n'écarte pas .config/). Sans git, ou hors d'un dépôt git : rien.
config_avertit_git() {
  local code=0
  command -v git >/dev/null 2>&1 || return 0
  git -C "$1" rev-parse --is-inside-work-tree >/dev/null 2>&1 || return 0
  git -C "$1" check-ignore -q "$2" >/dev/null 2>&1 || code=$?
  if (( code == 1 )); then
    printf "⚠ %s n'est pas ignoré par git : ajoutez la ligne « .config/ » au fichier .gitignore du dépôt (une clé de signature, un mot de passe ou un projet Firebase ne se versionnent jamais).\n" "$2" >&2
  fi
}
