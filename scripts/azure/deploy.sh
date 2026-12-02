#!/usr/bin/env bash
# Déploiement sur Azure avec Azure CLI uniquement (sans azd).
#
#   ./scripts/azure/deploy.sh                    production : infrastructure, construction de l'image, mise à jour
#   ./scripts/azure/deploy.sh --infra            infrastructure seule, production ET dev (Bicep, clés, URI de redirection), images conservées
#   ./scripts/azure/deploy.sh --infra --what-if       aperçu de ce que --infra demanderait à Azure, sans rien modifier
#   ./scripts/azure/deploy.sh --infra-dev        infrastructure du dev SEULE (base et application de dev) : la production n'est pas modifiée
#   ./scripts/azure/deploy.sh --infra-dev --what-if   aperçu de ce que --infra-dev demanderait à Azure, sans rien modifier
#   ./scripts/azure/deploy.sh --dev              construit l'arbre de travail et met à jour UNIQUEMENT l'application de dev
#   ./scripts/azure/deploy.sh --dev --from-prod  met dans le dev l'image qui tourne en production (sans construire)
#   ./scripts/azure/deploy.sh --promote          met en production l'image qui tourne en dev (sans la reconstruire)
#
# Production (sans option) :
#   1. inscription d'application Entra ID (si nécessaire)
#   2. infrastructure Bicep : Container Apps, Container Registry, PostgreSQL Flexible Server + base, Log Analytics
#      (et, si ORG_DEV_ENABLED=true, la base et l'application de développement)
#   3. construction de l'image dans Azure Container Registry et mise à jour de la Container App
#   4. URI de redirection Entra ID, puis attente du démarrage : Flyway crée le schéma et charge les données
#
# Environnement de développement (docs/deploiement-azure.md, « Environnement de développement ») : l'activer avec
# ORG_DEV_ENABLED=true puis --infra-dev (ou --infra, qui provisionne aussi la production) ; y déployer avec --dev ;
# mettre en production ce qui y a été essayé avec --promote. Une commande destinée au dev ne modifie jamais
# l'application ni la base de production. Retour à la version précédente : rollback.sh.
#
# --infra et --infra-dev : --infra applique infra/main.bicep, qui redéclare TOUTE l'infrastructure : si un réglage du
# conteneur de production a changé (.env.azure ou Bicep), Azure crée une nouvelle révision de la production. --infra-dev
# applique infra/dev-only.bicep, qui ne déclare que la base et l'application de dev (le reste — identité, registre,
# coffre de clés, serveur PostgreSQL, environnement Container Apps — y est seulement référencé, donc lu) ; il n'appelle
# pas entra-app.sh, ne touche pas aux rôles de l'identité partagée, n'ajoute que l'URI de redirection du dev et
# n'enregistre que les trois variables du dev dans .env.azure. La première création de l'infrastructure reste --infra.
#
# --what-if (avec --infra ou --infra-dev) : aperçu de ce que le provisionnement demanderait à Azure (az deployment
# sub what-if / group what-if), avec les mêmes paramètres et après les mêmes contrôles. Rien n'est créé ni modifié,
# .env.azure n'est pas écrit ; entra-app.sh n'est pas appelé : l'inscription Entra ID doit déjà être dans .env.azure.
#
# Fichiers propres à l'installation (docs/installation.md, « Fichiers propres à l'installation »,
# scripts/installation.sh) : chaque construction de l'image (sans option, --dev) y joint ceux du dossier
# .config/gestion-association/installation/, s'il existe. Un fichier hors de la liste fermée arrête le déploiement
# avant la construction. Un seul déploiement à la fois construit depuis un même dépôt (verrou
# backend/src/installation.verrou) : un second s'arrête, sans rien construire.
# Juste avant l'envoi, les fichiers posés sont recomptés : si leur nombre a changé entre-temps (tests des scripts
# lancés d'un autre terminal ou par un assistant : à ne jamais lancer pendant un déploiement), arrêt de même.
# Même contrôle au retour de la construction, verrou compris : s'il échoue, l'image construite n'est pas déployée.
#
# Réglages obligatoires de .env.azure, propres à chaque association et sans valeur par défaut : ORG_ENTRA_TENANT_ID,
# ORG_TENANT_DOMAIN, ORG_MEMBERS_GROUP, ORG_BUREAU_GROUP, ORG_ADMINS, ORG_MAIL_SENDER (et AZURE_ENV_NAME). S'il en manque
# un, les commandes qui provisionnent (sans option, --infra, --infra-dev) s'arrêtent avant tout appel à Azure en le nommant.
#
# Prérequis : az login (tenant Microsoft 365 et abonnement Azure), fichier .env.azure (cf. .env.azure.example)
set -euo pipefail
. "$(dirname "$0")/common.sh"

usage() {
  sed -n '2,11p' "$0" | sed 's/^# \{0,1\}//'
}

MODE=""
FROM_PROD=0
WHAT_IF=0
for arg in "$@"; do
  case "$arg" in
    --infra|--infra-dev|--dev|--promote)
      [ -z "$MODE" ] || { usage >&2; exit 2; }
      MODE="${arg#--}" ;;
    --from-prod) FROM_PROD=1 ;;
    --what-if) WHAT_IF=1 ;;
    -h|--help) usage; exit 0 ;;
    *) printf 'Option inconnue : %s\n\n' "$arg" >&2; usage >&2; exit 2 ;;
  esac
done
MODE="${MODE:-prod}"
if [ "$FROM_PROD" = "1" ] && [ "$MODE" != "dev" ]; then
  printf -- '--from-prod ne s'"'"'utilise qu'"'"'avec --dev\n\n' >&2; usage >&2; exit 2
fi
if [ "$WHAT_IF" = "1" ] && [ "$MODE" != "infra-dev" ] && [ "$MODE" != "infra" ]; then
  printf -- '--what-if ne s'"'"'utilise qu'"'"'avec --infra-dev ou --infra\n\n' >&2; usage >&2; exit 2
fi

load_env_file

# ------------------------------------------------------------------------------------------------
# Fonctions communes aux modes
# ------------------------------------------------------------------------------------------------

# Avant de toucher à la production : instant à utiliser pour restaurer la base, et migrations de cette version
annonce_production() {
  local dir="$ORG_ROOT/backend/src/main/resources/db/migration" total
  info "Point de restauration de la base (à noter) : $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  total="$(find "$dir" -maxdepth 1 -name 'V*.sql' 2>/dev/null | wc -l | tr -d ' ')"
  info "Migrations de la base dans l'arbre de travail : $total, les dernières :"
  find "$dir" -maxdepth 1 -name 'V*.sql' -printf '   %f\n' 2>/dev/null | sort -V | tail -n 5
  info "Une migration doit laisser fonctionner la version précédente (docs/deploiement-azure.md, « Revenir à la version précédente »)"
}

# Fichiers propres à l'installation (scripts/installation.sh : images, script du navigateur, migrations d'origine,
# rappels Flyway), pris dans un dossier ignoré par git que le contexte de construction n'envoie pas (.dockerignore) :
# posés dans backend/src/installation/ (ignoré par git, lu par le Dockerfile) le temps de la construction, retirés
# ensuite quoi qu'il arrive (construction en échec ou interrompue : pièges ci-dessous ; reste d'un arrêt brutal : la
# pose commence par vider ce dossier). Sans dossier de l'installation : rien n'est posé.
# Ce dossier est unique dans le dépôt : un VERROU (dossier voisin créé par mkdir, portant le numéro de ce processus) est
# pris avant la pose et rendu avec le retrait — un second déploiement lancé du même dépôt, ou une suite de tests des
# scripts, viderait sinon le dossier pendant l'envoi, et l'image partirait sans ces fichiers, sans erreur.
# Le fichier pid du verrou porte deux lignes : le numéro de ce processus, puis son espace de processus (Linux ; ligne
# vide ailleurs). Un numéro ne se vérifie que dans l'espace où il a été écrit : les tests des scripts
# (tests/commun.sh), lancés d'un autre espace — bac à sable d'un assistant, conteneur —, refusent de tourner sur cette
# seule 2ᵉ ligne. deploy.sh ne lit que la 1ʳᵉ : un verrou resté d'un autre espace ne bloque jamais un déploiement.
INSTALLATION_CONTEXTE="$ORG_ROOT/backend/src/installation"
INSTALLATION_VERROU="$INSTALLATION_CONTEXTE.verrou"
verrou_numero() { head -n 1 "$INSTALLATION_VERROU/pid" 2>/dev/null || true; }
verrou_ecrit() { printf '%s\n%s\n' "$$" "$(readlink /proc/self/ns/pid 2>/dev/null || true)" > "$INSTALLATION_VERROU/pid"; }
verrou_a_nous() { [[ "$(verrou_numero)" == "$$" ]]; }
verrou_refuse() {
  fail "Un autre déploiement est en cours dans ce dépôt (processus $1) : rien n'a été construit ni déployé.
   Attendez qu'il se termine. S'il n'y en a aucun, supprimez le dossier $INSTALLATION_VERROU et relancez."
}
prend_verrou_installation() {
  local tenu
  if mkdir "$INSTALLATION_VERROU" 2>/dev/null || verrou_a_nous; then verrou_ecrit; return; fi
  tenu="$(verrou_numero)"
  # Sans numéro : un déploiement qui vient de créer le verrou va l'écrire — lui en laisser le temps avant de conclure
  [[ -n "$tenu" ]] || { sleep 1; tenu="$(verrou_numero)"; }
  if [[ "$tenu" =~ ^[0-9]+$ ]] && kill -0 "$tenu" 2>/dev/null; then verrou_refuse "$tenu"; fi
  warn "Verrou resté d'un déploiement arrêté (processus ${tenu:-inconnu}) : repris."
  # Deux déploiements qui reprennent ensemble le même verrou : le dernier à écrire le garde, l'autre s'arrête
  verrou_ecrit; sleep 1
  verrou_a_nous || verrou_refuse "$(verrou_numero)"
}
# Retire le dossier posé et rend le verrou — seulement si ce processus le tient (jamais le dossier d'un autre déploiement)
retire_installation() {
  local code=0
  verrou_a_nous || return 0
  "$ORG_ROOT/scripts/installation.sh" retirer "$INSTALLATION_CONTEXTE" || code=$?
  rm -f "$INSTALLATION_VERROU/pid"; rmdir "$INSTALLATION_VERROU" 2>/dev/null || true
  return "$code"
}
# Nombre de fichiers présents dans le dossier posé (0 s'il n'existe pas)
compte_installation() { { find "$INSTALLATION_CONTEXTE" -type f 2>/dev/null || true; } | wc -l | tr -d ' '; }
pose_installation() {
  local code=0
  prend_verrou_installation
  trap 'retire_installation 2>/dev/null || true' EXIT
  trap 'exit 129' HUP; trap 'exit 130' INT; trap 'exit 143' TERM
  "$ORG_ROOT/scripts/installation.sh" poser "$INSTALLATION_CONTEXTE" || code=$?
  case "$code" in
    0|3) INSTALLATION_POSES="$(compte_installation)" ;;
    *) fail "Fichiers propres à l'installation refusés : rien n'a été construit ni déployé." ;;
  esac
}
# À l'instant qui précède l'envoi du contexte de construction : le dossier posé porte-t-il encore ce qui vient d'y être
# posé ? Le verrou n'arrête pas tout (un programme lancé d'un autre espace de processus AVANT ce déploiement — une suite
# de tests des scripts, par exemple — ne l'a pas vu) : si le nombre a changé, arrêt, avant toute construction. C'est
# le nombre recompté qui est annoncé. Un retrait pendant l'envoi lui-même n'est pas vu ici : il l'est au retour de la
# construction (controle_apres_construction).
recompte_installation() {
  local presents
  presents="$(compte_installation)"
  [[ "$presents" == "$INSTALLATION_POSES" ]] || fail "Le nombre de fichiers propres à l'installation a changé pendant le déploiement ($INSTALLATION_POSES attendus, $presents présents) : rien n'a été construit ni déployé.
   Relancez le déploiement, sans autre programme au travail dans ce dépôt (tests des scripts, assistant de programmation)."
  [[ "$presents" == "0" ]] || info "Fichiers propres à l'installation joints à l'image : $presents"
}
# Au retour de la construction : ce qu'« az acr build » a lu pendant l'envoi ne se voit pas d'ici. Si le verrou n'est
# plus à ce processus, ou si le nombre de fichiers posés a changé, un autre programme a touché au dossier pendant
# l'envoi ou la construction : l'image n'est peut-être pas la bonne — arrêt, avant de la déployer.
controle_apres_construction() {
  local presents
  presents="$(compte_installation)"
  if ! verrou_a_nous || [[ "$presents" != "$INSTALLATION_POSES" ]]; then
    fail "Un autre programme a repris ou retiré le verrou des fichiers propres à l'installation, ou leur nombre a changé, pendant la construction de l'image ($INSTALLATION_POSES attendus, $presents présents) : l'image construite n'est peut-être pas la bonne, elle n'a pas été déployée.
   Relancez le déploiement, sans autre programme au travail dans ce dépôt (tests des scripts, assistant de programmation)."
  fi
}
# Avant tout appel à Azure, dans les modes qui construisent une image : verifie_installation <fin du message>
verifie_installation() {
  "$ORG_ROOT/scripts/installation.sh" verifier > /dev/null || fail "Fichiers propres à l'installation refusés. $1"
}

# Construit l'image de l'arbre de travail dans le registre ; renseigne IMAGE
construit_image() {
  local tag
  tag="$(image_tag)"
  IMAGE="$ACR_ENDPOINT/gestion-association:$tag"
  pose_installation
  recompte_installation
  info "Construction de l'image dans Azure Container Registry ($IMAGE)"
  az acr build --registry "$ACR_NAME" --image "gestion-association:$tag" --build-arg APP_VERSION="$(app_version)" \
    --file "$ORG_ROOT/Dockerfile" "$ORG_ROOT" --output none
  controle_apres_construction
  retire_installation
  trap - EXIT HUP INT TERM
}

# Prochaine version : 1.1.0 → 1.1.1 (à committer avec le fichier VERSION)
incremente_version() {
  local current next
  current="$(app_version)"
  next="$(echo "$current" | awk -F. '{ printf "%d.%d.%d", $1, $2, $3 + 1 }')"
  echo "$next" > "$ORG_VERSION_FILE"
  info "Version v$current déployée ; prochaine version : v$next (fichier VERSION)"
}

# Variables écrites par un provisionnement précédent, nécessaires aux modes qui ne provisionnent pas
exige_dev() {
  if [ -z "${AZURE_CONTAINER_APP_DEV_NAME:-}" ] || [ -z "${DEV_WEB_URI:-}" ] || [ -z "${AZURE_RESOURCE_GROUP:-}" ]; then
    fail "L'environnement de développement n'existe pas encore. Pour le créer :
   1. dans .env.azure : ORG_DEV_ENABLED=true
   2. ./scripts/azure/deploy.sh --infra-dev (crée la base et l'application de dev, sans modifier la production ;
      ou --infra, qui provisionne aussi la production, sans rien y déployer)
   3. ./scripts/azure/deploy.sh --dev"
  fi
  exige_dev_distinct
}

# Réglages de .env.azure transmis à Bicep, vérifiés avant tout provisionnement ; renseigne DEV_ENABLED, START_EMPTY,
# SOURCE_LINK, ACCOUNTS_COOKIE, PREFIXE et BASE_DEV_VOULUE
valide_reglages() {
  DEV_ENABLED=false
  case "${ORG_DEV_ENABLED:-false}" in true|TRUE|True|1|oui) DEV_ENABLED=true ;; esac
  # Préfixe des noms de l'application, de l'application de dev et du coffre de clés (ca-<préfixe>-…, kv-<préfixe>-…) :
  # ^[a-z][a-z0-9]{0,6}$, lettres énumérées car « [a-z] » accepte les lettres accentuées selon la langue du terminal
  PREFIXE="${ORG_RESOURCE_PREFIX:-asso}"
  case "$PREFIXE" in
    [!abcdefghijklmnopqrstuvwxyz]*|*[!abcdefghijklmnopqrstuvwxyz0123456789]*|????????*)
      fail "ORG_RESOURCE_PREFIX : valeur « $PREFIXE » refusée. Attendu : une lettre minuscule, puis des lettres minuscules
   ou des chiffres, sans accent, 7 caractères au plus (exemple : asso). Rien n'a été provisionné." ;;
  esac
  # Base du dev : jamais celle de la production, et reconnaissable à son nom
  BASE_DEV_VOULUE="${ORG_POSTGRES_DEV_DATABASE:-gestion_association_dev}"
  case "$BASE_DEV_VOULUE" in
    *_dev) ;;
    *) fail "ORG_POSTGRES_DEV_DATABASE : valeur « $BASE_DEV_VOULUE » refusée. Le nom de la base de dev se termine par « _dev »
   (exemple : gestion_association_dev). Rien n'a été provisionné." ;;
  esac
  [ "$BASE_DEV_VOULUE" != "${ORG_POSTGRES_DATABASE:-gestion_association}" ] || fail "ORG_POSTGRES_DEV_DATABASE : « $BASE_DEV_VOULUE » est la base de PRODUCTION (ORG_POSTGRES_DATABASE).
   Le dev a sa propre base (exemple : gestion_association_dev). Rien n'a été provisionné."
  # Base neuve sans les données d'exemple : une faute de frappe ne doit pas les charger à la place d'une base vide
  case "${ORG_START_EMPTY:-false}" in
    true|TRUE|True|1|oui) START_EMPTY=true ;;
    false|FALSE|False|0|non) START_EMPTY=false ;;
    *) fail "ORG_START_EMPTY : valeur « $ORG_START_EMPTY » inconnue (valeurs acceptées : true, false). Rien n'a été provisionné." ;;
  esac
  # Adresse du code source : l'application refuse de démarrer avec autre chose qu'une adresse https:// complète
  # (config/SourceCode). Vérifiée ici : sinon le provisionnement laisserait une révision qui ne démarre pas.
  case "${ORG_SOURCE_URL:-}" in
    ""|https://[!/[:space:]]*) ;;
    *) fail_source_url ;;
  esac
  case "${ORG_SOURCE_URL:-}" in *[[:space:]]*) fail_source_url ;; esac
  # Lien « Code source » d'« À propos » : même règle que l'application (config/SourceCode), qui refuse de démarrer avec
  # autre chose que true ou false, sans égard à la casse ni aux espaces qui l'entourent. Vide : non réglé, le lien
  # reste affiché. Transmis en minuscules, sans ces espaces.
  SOURCE_LINK="${ORG_SOURCE_LINK:-}"
  SOURCE_LINK="${SOURCE_LINK#"${SOURCE_LINK%%[![:space:]]*}"}"
  SOURCE_LINK="${SOURCE_LINK%"${SOURCE_LINK##*[![:space:]]}"}"
  case "$SOURCE_LINK" in
    "") ;;
    [Tt][Rr][Uu][Ee]) SOURCE_LINK=true ;;
    [Ff][Aa][Ll][Ss][Ee]) SOURCE_LINK=false ;;
    *) fail "ORG_SOURCE_LINK : valeur « $ORG_SOURCE_LINK » inconnue (valeurs acceptées : true, false ; vide = true, lien
   « Code source » affiché dans « À propos »). Rien n'a été provisionné." ;;
  esac
  # Lien « SharePoint » du menu, dossier des sauvegardes et dossier des photos : de même, l'application refuse de
  # démarrer avec une valeur qu'elle n'accepte pas (settings/SettingsService, sharepoint/SharePointService).
  case "${ORG_SHAREPOINT_URL:-}" in
    ""|https://[!/[:space:]]*) ;;
    *) fail_sharepoint_url ;;
  esac
  case "${ORG_SHAREPOINT_URL:-}" in *[[:space:]]*) fail_sharepoint_url ;; esac
  case "${ORG_BACKUP_SHAREPOINT_FOLDER:-}" in
    .|..|*[\"*:\<\>?/\\\|]*) fail "ORG_BACKUP_SHAREPOINT_FOLDER : un seul nom de dossier attendu, sans / ni \" * : < > ? \\ |
   (exemple : Sauvegardes), ou vide pour le dossier par défaut de l'application. Rien n'a été provisionné." ;;
  esac
  # Nom de la sauvegarde (format du fichier, nom des fichiers exportés et déposés dans SharePoint) : même règle que
  # l'application (backup/BackupName, ^[a-z0-9][a-z0-9-]{0,39}$), qui refuse de démarrer avec une autre valeur.
  # Caractères énumérés : « [a-z] » accepte les lettres accentuées selon la langue du terminal.
  case "${ORG_BACKUP_NAME:-}" in
    "") ;;
    [!abcdefghijklmnopqrstuvwxyz0123456789]*|*[!abcdefghijklmnopqrstuvwxyz0123456789-]*|?????????????????????????????????????????*)
      fail "ORG_BACKUP_NAME : valeur « $ORG_BACKUP_NAME » refusée. Attendu : des lettres minuscules sans accent, des chiffres
   ou des tirets, sans tiret au début, 40 caractères au plus (exemple : gestion-association), ou vide pour le nom par
   défaut de l'application. Rien n'a été provisionné." ;;
  esac
  # Nom du cookie des comptes mémorisés sur l'appareil : même règle que l'application (security/AccountSwitchService,
  # ^[A-Za-z][A-Za-z0-9_-]{0,63}$, hors JSESSIONID et XSRF-TOKEN qu'elle pose elle-même, casse indifférente), qui
  # refuse de démarrer avec une autre valeur. Espaces autour ignorés ; vide : non réglé, le cookie garde son nom par
  # défaut. Caractères énumérés : « [a-z] » accepte les lettres accentuées selon la langue du terminal.
  ACCOUNTS_COOKIE="${ORG_ACCOUNTS_COOKIE:-}"
  ACCOUNTS_COOKIE="${ACCOUNTS_COOKIE#"${ACCOUNTS_COOKIE%%[![:space:]]*}"}"
  ACCOUNTS_COOKIE="${ACCOUNTS_COOKIE%"${ACCOUNTS_COOKIE##*[![:space:]]}"}"
  case "$ACCOUNTS_COOKIE" in
    "") ;;
    [!ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz]*|\
    *[!ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-]*|\
    ?????????????????????????????????????????????????????????????????*|\
    [Jj][Ss][Ee][Ss][Ss][Ii][Oo][Nn][Ii][Dd]|[Xx][Ss][Rr][Ff]-[Tt][Oo][Kk][Ee][Nn])
      fail "ORG_ACCOUNTS_COOKIE : valeur « $ORG_ACCOUNTS_COOKIE » refusée. Attendu : une lettre, puis des lettres sans accent, des
   chiffres, « _ » ou « - », 64 caractères au plus, hors JSESSIONID et XSRF-TOKEN, cookies de l'application (exemple :
   COMPTES_CLUB), ou vide pour le nom par défaut de l'application (ORG_ACCOUNTS). Rien n'a été provisionné." ;;
  esac
  dossier_photos_valide "${ORG_SHAREPOINT_PHOTOS_FOLDER:-}" \
    || fail "ORG_SHAREPOINT_PHOTOS_FOLDER : nom de dossier ou chemin relatif de quatre dossiers au plus attendu, sans / initial,
   ni « .. », ni \" * : < > ? \\ | (exemple : Médias/Photos), ou vide pour « Photos ». Rien n'a été provisionné."
}
# Mêmes règles que l'application (settings/SettingsService : photosFolderPath) : un à quatre dossiers, 200 caractères
# au plus, aucun nom vide, « . », « .. », terminé par un point ou commençant par « ~ »
dossier_photos_valide() {
  local chemin="$1" dossier dossiers
  [ -n "$chemin" ] || return 0
  while [ "${chemin%/}" != "$chemin" ]; do chemin="${chemin%/}"; done
  case "$chemin" in ""|/*|*//*|*[\"*:\<\>?\\\|]*) return 1 ;; esac
  [ "${#chemin}" -le 200 ] || return 1
  IFS=/ read -r -a dossiers <<< "$chemin"
  [ "${#dossiers[@]}" -le 4 ] || return 1
  for dossier in "${dossiers[@]}"; do
    case "$dossier" in .|..|*.|"~"*) return 1 ;; esac
    case "$dossier" in *[![:space:]]*) ;; *) return 1 ;; esac
  done
}
# exige_prefixe <variable de .env.azure> <début attendu> : garde-fou contre une seconde installation. Une application
# déjà connue de .env.azure (écrite par un provisionnement précédent) porte le préfixe réglé ; sinon le provisionnement
# créerait, sous d'autres noms, une application et un coffre de clés à côté de ceux qui existent. À appeler après
# valide_reglages, avant tout appel à Azure.
exige_prefixe() {
  local variable="$1" debut="$2" connu="${!1:-}"
  case "$connu" in ""|"$debut"*) return 0 ;; esac
  fail "$variable ($connu) ne commence pas par « $debut » : le préfixe des noms de ressources
   (ORG_RESOURCE_PREFIX, ici « $PREFIXE ») a changé depuis le dernier déploiement ? Azure créerait une seconde installation
   à côté de celle qui existe. Corrigez ORG_RESOURCE_PREFIX dans .env.azure : c'est le préfixe de l'installation en
   place, celui que porte $variable. Rien n'a été provisionné."
}
# exige_base <variable de .env.azure> <base qui serait provisionnée> <réglage> : même garde-fou pour les bases. Une
# base déjà connue de .env.azure est celle que ce provisionnement demande ; sinon Azure créerait une seconde base,
# vide, et y brancherait l'application.
exige_base() {
  local variable="$1" voulue="$2" reglage="$3" connue="${!1:-}"
  if [ -z "$connue" ] || [ "$connue" = "$voulue" ]; then return 0; fi
  fail "$variable ($connue) n'est pas la base que ce provisionnement demanderait (« $voulue », d'après $reglage) :
   le nom de la base a changé depuis le dernier déploiement ? Azure créerait une seconde base, vide, et y brancherait
   l'application. Corrigez $reglage dans .env.azure : c'est la base de l'installation en place, celle que porte
   $variable. Rien n'a été provisionné."
}
fail_sharepoint_url() {
  fail "ORG_SHAREPOINT_URL : adresse https:// complète attendue, sans espace (exemple : https://mon-association.sharepoint.com/sites/accueil),
   ou vide pour l'accueil du SharePoint qui héberge les documents. Rien n'a été provisionné."
}
fail_source_url() {
  fail "ORG_SOURCE_URL : adresse https:// complète attendue, sans espace (exemple : https://github.com/mon-association/planning),
   ou vide pour l'adresse du projet Gestion Association (application non modifiée). Rien n'a été provisionné."
}

# ------------------------------------------------------------------------------------------------
# --dev : uniquement l'application de développement
# ------------------------------------------------------------------------------------------------
if [ "$MODE" = "dev" ]; then
  exige_dev
  [ "$FROM_PROD" = "1" ] || verifie_installation "L'application de dev n'a pas été modifiée."
  require_az_login
  RG="$AZURE_RESOURCE_GROUP"
  if [ "$FROM_PROD" = "1" ]; then
    : "${AZURE_CONTAINER_APP_NAME:?AZURE_CONTAINER_APP_NAME manquant dans .env.azure}"
    IMAGE="$(image_of "$AZURE_CONTAINER_APP_NAME" "$RG")"
    image_a_garde_fous "$IMAGE" || fail "L'image de production ($IMAGE) n'a pas été construite par deploy.sh :
   rien ne garantit qu'elle a les garde-fous du dev (elle pourrait envoyer de vrais e-mails depuis le dev). Déployez
   d'abord l'application en production (--promote, ou un déploiement normal), puis relancez --dev --from-prod."
    info "Image de production mise dans le dev : $IMAGE"
  else
    : "${AZURE_CONTAINER_REGISTRY_NAME:?AZURE_CONTAINER_REGISTRY_NAME manquant dans .env.azure : lancez deploy.sh --infra}"
    : "${AZURE_CONTAINER_REGISTRY_ENDPOINT:?AZURE_CONTAINER_REGISTRY_ENDPOINT manquant dans .env.azure : lancez deploy.sh --infra}"
    ACR_NAME="$AZURE_CONTAINER_REGISTRY_NAME"
    ACR_ENDPOINT="$AZURE_CONTAINER_REGISTRY_ENDPOINT"
    az config set extension.use_dynamic_install=yes_without_prompt >/dev/null 2>&1 || true
    construit_image
  fi
  attend_operations "$RG" "$AZURE_CONTAINER_APP_DEV_NAME" || operation_bloquee "$RG" "L'application de dev n'a pas été modifiée."
  info "Déploiement de l'image sur l'application de DÉVELOPPEMENT $AZURE_CONTAINER_APP_DEV_NAME (la production n'est pas modifiée)"
  az containerapp update --name "$AZURE_CONTAINER_APP_DEV_NAME" --resource-group "$RG" --image "$IMAGE" --output none
  info "Attente du démarrage (l'application de dev se met en veille quand elle n'est pas utilisée : comptez une minute)"
  if wait_for_app "$AZURE_CONTAINER_APP_DEV_NAME" "$RG" "$DEV_WEB_URI"; then
    info "Application de développement en ligne : $DEV_WEB_URI"
    exit 0
  fi
  warn "L'application de dev ne répond pas encore. Journaux : az containerapp logs show -n $AZURE_CONTAINER_APP_DEV_NAME -g $RG --follow"
  exit 1
fi

# ------------------------------------------------------------------------------------------------
# --promote : l'image essayée en dev passe en production, sans reconstruction ni provisionnement
# ------------------------------------------------------------------------------------------------
if [ "$MODE" = "promote" ]; then
  exige_dev
  : "${AZURE_CONTAINER_APP_NAME:?AZURE_CONTAINER_APP_NAME manquant dans .env.azure}"
  : "${WEB_URI:?WEB_URI manquant dans .env.azure}"
  require_az_login
  RG="$AZURE_RESOURCE_GROUP"
  IMAGE="$(image_of "$AZURE_CONTAINER_APP_DEV_NAME" "$RG")"
  image_a_garde_fous "$IMAGE" || fail "L'application de dev ne porte pas une image construite par deploy.sh --dev (image actuelle : ${IMAGE:-aucune}).
   Déployez d'abord dans le dev : ./scripts/azure/deploy.sh --dev"
  revision_prete "$AZURE_CONTAINER_APP_DEV_NAME" "$RG" || fail "La dernière version déployée dans le dev n'a pas démarré : elle n'y a donc pas été essayée.
   Journaux : az containerapp logs show -n $AZURE_CONTAINER_APP_DEV_NAME -g $RG --follow"
  [ "$IMAGE" != "$(image_of "$AZURE_CONTAINER_APP_NAME" "$RG")" ] || fail "L'image du dev ($IMAGE) est déjà en production : rien à faire"
  case "$IMAGE" in
    *":v$(app_version)-"*) ;;
    *) warn "L'image du dev ($IMAGE) n'a pas été construite avec la version actuelle du fichier VERSION (v$(app_version))" ;;
  esac
  attend_operations "$RG" "$AZURE_CONTAINER_APP_NAME" || operation_bloquee "$RG" "La production n'a pas été modifiée."
  annonce_production
  info "Mise en production de l'image essayée en dev : $IMAGE"
  az containerapp update --name "$AZURE_CONTAINER_APP_NAME" --resource-group "$RG" --image "$IMAGE" --output none
  if wait_for_app "$AZURE_CONTAINER_APP_NAME" "$RG" "$WEB_URI"; then
    info "Application en ligne : $WEB_URI"
    incremente_version
    exit 0
  fi
  warn "L'application ne répond pas encore. Journaux : az containerapp logs show -n $AZURE_CONTAINER_APP_NAME -g $RG --follow
   Retour à la version précédente : ./scripts/azure/rollback.sh"
  exit 1
fi

# ------------------------------------------------------------------------------------------------
# --infra-dev : infrastructure de l'environnement de développement SEULE (infra/dev-only.bicep)
# Ne déclare que la base et l'application de dev ; ce qu'elles partagent avec la production n'est que lu. Sur les
# ressources partagées, ce mode n'écrit que : le secret admin-passwords-key-dev du coffre (s'il manque) et l'URI de
# redirection du dev dans l'inscription Entra ID (si elle manque, ajoutée à la liste existante).
# ------------------------------------------------------------------------------------------------
if [ "$MODE" = "infra-dev" ]; then
  # Tout est vérifié avant le premier appel à Azure
  [ -n "${AZURE_ENV_NAME:-}" ] || fail "AZURE_ENV_NAME manquant dans .env.azure"
  AZURE_LOCATION="${AZURE_LOCATION:-francecentral}"
  valide_reglages
  exige_reglages_installation
  exige_prefixe AZURE_CONTAINER_APP_DEV_NAME "ca-$PREFIXE-dev-"
  # Dev pas encore créé : seule l'application de production dit le préfixe de l'installation en place
  exige_prefixe AZURE_CONTAINER_APP_NAME "ca-$PREFIXE-"
  exige_base POSTGRES_DATABASE_DEV "$BASE_DEV_VOULUE" ORG_POSTGRES_DEV_DATABASE
  [ "$DEV_ENABLED" = "true" ] || fail "L'environnement de développement n'est pas activé : mettez ORG_DEV_ENABLED=true dans .env.azure,
   puis relancez ./scripts/azure/deploy.sh --infra-dev. Rien n'a été provisionné."
  # Le gabarit ne fait que référencer l'infrastructure partagée : elle doit avoir été créée par un déploiement complet
  [ -n "${AZURE_RESOURCE_GROUP:-}" ] || fail "L'infrastructure n'a pas encore été créée (AZURE_RESOURCE_GROUP absent de .env.azure).
   --infra-dev n'ajoute que le dev à une infrastructure en place ; la première création se fait par :
     ./scripts/azure/deploy.sh --infra   (ou un déploiement complet, sans option)"
  RG="rg-$AZURE_ENV_NAME"
  [ "$AZURE_RESOURCE_GROUP" = "$RG" ] || fail "AZURE_RESOURCE_GROUP ($AZURE_RESOURCE_GROUP) n'est pas le groupe de ressources de l'environnement « $AZURE_ENV_NAME » ($RG) :
   AZURE_ENV_NAME a changé depuis le dernier déploiement complet ? Les noms des ressources en dépendent. Rien n'a été provisionné."
  # entra-app.sh n'est pas appelé (il ajouterait un certificat à l'inscription, partagée avec la production)
  inscription_absente() {
    fail "$1 manquant dans .env.azure : --infra-dev ne crée ni ne modifie l'inscription d'application Entra ID.
   Créez-la d'abord : ./scripts/azure/entra-app.sh   (ou ./scripts/azure/deploy.sh --infra , qui l'appelle)"
  }
  [ -n "${ORG_ENTRA_CLIENT_ID:-}" ] || inscription_absente ORG_ENTRA_CLIENT_ID
  [ -n "${ORG_ENTRA_CLIENT_CERTIFICATE:-}" ] || inscription_absente ORG_ENTRA_CLIENT_CERTIFICATE
  # Changement de serveur PostgreSQL (après une restauration) : il concerne la production, et se confirme
  if [ -n "${ORG_POSTGRES_SERVER_NAME:-}" ] && [ -n "${POSTGRES_SERVER_NAME:-}" ] && [ "$ORG_POSTGRES_SERVER_NAME" != "$POSTGRES_SERVER_NAME" ]; then
    fail "ORG_POSTGRES_SERVER_NAME ($ORG_POSTGRES_SERVER_NAME) n'est pas le serveur PostgreSQL de la production ($POSTGRES_SERVER_NAME).
   Le dev resterait seul sur un autre serveur : un changement de serveur se fait pour les deux applications, par
     ./scripts/azure/deploy.sh --infra   (docs/deploiement-azure.md, « Revenir à la version précédente »). Rien n'a été provisionné."
  fi

  require_az_login
  if [ -n "${AZURE_SUBSCRIPTION_ID:-}" ]; then
    az account set --subscription "$AZURE_SUBSCRIPTION_ID"
  fi
  info "Abonnement : $(az account show --query '[name, id]' -o tsv | tr '\t' ' ')"
  az group show --name "$RG" >/dev/null 2>&1 || fail "Le groupe de ressources $RG n'existe pas dans cet abonnement : l'infrastructure n'a pas encore été créée
   (ou Azure CLI n'est pas sur le bon abonnement). La première création se fait par :
     ./scripts/azure/deploy.sh --infra   (ou un déploiement complet, sans option). Rien n'a été provisionné."
  if [ -n "${ORG_POSTGRES_SERVER_NAME:-}" ]; then
    az postgres flexible-server show --name "$ORG_POSTGRES_SERVER_NAME" --resource-group "$RG" --output none 2>/dev/null \
      || fail "ORG_POSTGRES_SERVER_NAME : le serveur PostgreSQL « $ORG_POSTGRES_SERVER_NAME » n'existe pas dans $RG.
   Corrigez le nom (ou videz la variable pour garder le serveur habituel). Rien n'a été provisionné."
  fi
  az config set extension.use_dynamic_install=yes_without_prompt >/dev/null 2>&1 || true

  # Image en place dans le dev, conservée si elle a ses garde-fous ; sinon l'image provisoire d'Azure (dev-app.bicep)
  CURRENT_DEV_IMAGE="$(az containerapp list -g "$RG" --query "[?tags.\"azd-service-name\"=='web-dev'].properties.template.containers[0].image | [0]" -o tsv)" \
    || fail "Lecture de l'image du dev impossible : rien n'a été provisionné, relancez la commande"
  image_a_garde_fous "$CURRENT_DEV_IMAGE" || CURRENT_DEV_IMAGE=""

  DEPLOYMENT="gestion-association-dev-$AZURE_ENV_NAME"
  # Mêmes valeurs que celles transmises à infra/main.bicep par le déploiement complet (plus bas), pour les seuls
  # paramètres du dev. Mode incrémental (celui d'Azure par défaut) : ne JAMAIS ajouter « --mode Complete », qui
  # supprimerait du groupe de ressources tout ce que le gabarit ne déclare pas, production comprise.
  GABARIT_DEV=(--resource-group "$RG" --name "$DEPLOYMENT"
    --template-file "$ORG_ROOT/infra/dev-only.bicep"
    --parameters environmentName="$AZURE_ENV_NAME" location="$AZURE_LOCATION"
                 postgresServerName="${ORG_POSTGRES_SERVER_NAME:-}"
                 entraTenantId="$ORG_ENTRA_TENANT_ID" tenantDomain="$ORG_TENANT_DOMAIN"
                 entraClientId="$ORG_ENTRA_CLIENT_ID" entraClientCertificate="$ORG_ENTRA_CLIENT_CERTIFICATE"
                 admins="$ORG_ADMINS"
                 devAdmins="${ORG_DEV_ADMINS:-}" devMailTo="${ORG_DEV_MAIL_TO:-}"
                 mailSender="$ORG_MAIL_SENDER"
                 sharePointSite="${ORG_SHAREPOINT_SITE:-}" sharePointLibrary="${ORG_SHAREPOINT_LIBRARY:-Documents}"
                 devSharePointRootFolder="${ORG_DEV_SHAREPOINT_ROOT_FOLDER:-}"
                 devImageName="$CURRENT_DEV_IMAGE"
                 accountsCookie="$ACCOUNTS_COOKIE"
                 orgSourceLink="$SOURCE_LINK"
                 backupName="${ORG_BACKUP_NAME:-}"
                 resourcePrefix="$PREFIXE" devDatabaseName="$BASE_DEV_VOULUE"
                 orgName="${ORG_NAME:-}" orgShortName="${ORG_SHORT_NAME:-}" orgAppName="${ORG_APP_NAME:-}"
                 orgSince="${ORG_SINCE:-}"
                 orgWelcome="${ORG_WELCOME:-}" orgStartEmpty="$START_EMPTY" orgSourceUrl="${ORG_SOURCE_URL:-}"
                 sharePointUrl="${ORG_SHAREPOINT_URL:-}" backupSharePointFolder="${ORG_BACKUP_SHAREPOINT_FOLDER:-}"
                 sharePointPhotosFolder="${ORG_SHAREPOINT_PHOTOS_FOLDER:-}")

  if [ "$WHAT_IF" = "1" ]; then
    info "Aperçu (what-if) de l'infrastructure du dev dans $RG : rien n'est modifié"
    az deployment group what-if "${GABARIT_DEV[@]}"
    info "À y lire : seules la base $BASE_DEV_VOULUE et l'application de dev (ca-$PREFIXE-dev-…) peuvent être créées (+) ou
   modifiées (~) ; aucune suppression (-) ; les autres ressources du groupe, dont l'application de production,
   sont ignorées (*) ou absentes. Azure peut ne pas détailler l'application de dev (module dont les paramètres
   se lisent sur les ressources existantes) : il le signale alors par un diagnostic."
    exit 0
  fi

  # Seule l'application de dev est modifiée : une opération en cours sur la production n'est pas attendue
  if [ -n "${AZURE_CONTAINER_APP_DEV_NAME:-}" ]; then
    attend_operations "$RG" "$AZURE_CONTAINER_APP_DEV_NAME" || operation_bloquee "$RG" "Rien n'a été provisionné."
  fi

  info "Provisionnement de l'infrastructure du DÉVELOPPEMENT seule ($RG) : la production n'est pas modifiée"
  az deployment group create "${GABARIT_DEV[@]}" --output none \
    || fail "Le provisionnement du dev a échoué (message d'Azure ci-dessus). Ce déploiement ne déclare aucune ressource de
   production ; .env.azure n'a pas été modifié. Corrigez, puis relancez ./scripts/azure/deploy.sh --infra-dev"

  # Azure CLI modifie la casse des noms de sorties : recherche insensible à la casse
  CLES_SORTIES="$(az deployment group show --resource-group "$RG" --name "$DEPLOYMENT" --query "keys(properties.outputs)" -o tsv)"
  sortie_dev() {
    local cle voulu
    voulu="$(printf '%s' "$1" | tr '[:lower:]' '[:upper:]')"
    cle="$(printf '%s\n' "$CLES_SORTIES" | while read -r k; do
      [ "$(printf '%s' "$k" | tr '[:lower:]' '[:upper:]')" = "$voulu" ] && printf '%s' "$k" && break
    done)"
    [ -n "$cle" ] || fail "Sortie « $1 » absente du déploiement $DEPLOYMENT"
    az deployment group show --resource-group "$RG" --name "$DEPLOYMENT" --query "properties.outputs.\"$cle\".value" -o tsv
  }
  # Lues toutes les trois avant d'en enregistrer une : .env.azure ne reste pas à moitié écrit
  APP_DEV="$(sortie_dev AZURE_CONTAINER_APP_DEV_NAME)"
  URI_DEV="$(sortie_dev DEV_WEB_URI)"
  BASE_DEV="$(sortie_dev POSTGRES_DATABASE_DEV)"
  COFFRE="$(sortie_dev AZURE_KEY_VAULT_NAME)"
  [ -n "$APP_DEV" ] && [ -n "$URI_DEV" ] && [ -n "$BASE_DEV" ] && [ -n "$COFFRE" ] \
    || fail "Sorties du déploiement $DEPLOYMENT illisibles : .env.azure n'a pas été modifié, relancez la commande"
  persist_var AZURE_CONTAINER_APP_DEV_NAME "$APP_DEV"
  persist_var DEV_WEB_URI "$URI_DEV"
  persist_var POSTGRES_DATABASE_DEV "$BASE_DEV"

  # Clé de chiffrement du dev : créée une seule fois si elle manque ; l'identité partagée et ses rôles ne sont pas touchés
  "$ORG_ROOT/scripts/azure/keyvault-key.sh" "$RG" "$COFFRE" admin-passwords-key-dev
  # URI de redirection : la seule adresse du dev, ajoutée à la liste existante
  "$ORG_ROOT/scripts/azure/entra-redirect.sh" --ajoute-seulement "$DEV_WEB_URI"

  info "Infrastructure du dev à jour : $DEV_WEB_URI (base $POSTGRES_DATABASE_DEV) ; la production n'a pas été modifiée"
  info "Déployer la version de travail dans le dev : ./scripts/azure/deploy.sh --dev"
  exit 0
fi

# ------------------------------------------------------------------------------------------------
# Production (sans option) et --infra : provisionnement
# --infra --what-if : aperçu de ce provisionnement. Mêmes contrôles, mêmes lectures (images en place, domaines
# personnalisés) et mêmes paramètres, puis « az deployment sub what-if » au lieu de « create » : aucune écriture.
# ------------------------------------------------------------------------------------------------
# Tout est vérifié avant le premier appel à Azure
[ -n "${AZURE_ENV_NAME:-}" ] || fail "AZURE_ENV_NAME manquant dans .env.azure"
AZURE_LOCATION="${AZURE_LOCATION:-francecentral}"
valide_reglages
exige_reglages_installation
exige_prefixe AZURE_CONTAINER_APP_NAME "ca-$PREFIXE-"
exige_base POSTGRES_DATABASE "${ORG_POSTGRES_DATABASE:-gestion_association}" ORG_POSTGRES_DATABASE
# La base de dev n'est provisionnée que si le dev est activé
[ "$DEV_ENABLED" != "true" ] || exige_base POSTGRES_DATABASE_DEV "$BASE_DEV_VOULUE" ORG_POSTGRES_DEV_DATABASE
if [ "$WHAT_IF" = "1" ]; then
  # entra-app.sh n'est pas appelé (il écrit dans l'inscription Entra ID) : elle doit déjà être dans .env.azure
  for variable in ORG_ENTRA_CLIENT_ID ORG_ENTRA_CLIENT_CERTIFICATE; do
    [ -n "${!variable:-}" ] || fail "$variable manquant dans .env.azure : --infra --what-if est un aperçu, il ne crée ni ne modifie
   l'inscription d'application Entra ID. Créez-la d'abord : ./scripts/azure/entra-app.sh   (ou ./scripts/azure/deploy.sh --infra ,
   qui l'appelle). Rien n'a été modifié."
  done
fi
[ "$MODE" != "prod" ] || verifie_installation "Rien n'a été provisionné."
require_az_login

if [ "$WHAT_IF" != "1" ]; then
  "$ORG_ROOT/scripts/azure/entra-app.sh"
  load_env_file
fi

if [ -n "${AZURE_SUBSCRIPTION_ID:-}" ]; then
  az account set --subscription "$AZURE_SUBSCRIPTION_ID"
fi
info "Abonnement : $(az account show --query '[name, id]' -o tsv | tr '\t' ' ')"
az config set extension.use_dynamic_install=yes_without_prompt >/dev/null 2>&1 || true

RG="rg-$AZURE_ENV_NAME"

# Serveur PostgreSQL de remplacement (après une restauration) : il doit exister — un nom mal saisi ferait créer un
# serveur vide et y brancherait la production — et le changement est confirmé.
if [ -n "${ORG_POSTGRES_SERVER_NAME:-}" ]; then
  az postgres flexible-server show --name "$ORG_POSTGRES_SERVER_NAME" --resource-group "$RG" --output none 2>/dev/null \
    || fail "ORG_POSTGRES_SERVER_NAME : le serveur PostgreSQL « $ORG_POSTGRES_SERVER_NAME » n'existe pas dans $RG.
   Corrigez le nom (ou videz la variable pour garder le serveur habituel). Rien n'a été provisionné."
  if [ -n "${POSTGRES_SERVER_NAME:-}" ] && [ "$ORG_POSTGRES_SERVER_NAME" != "$POSTGRES_SERVER_NAME" ]; then
    warn "Changement de serveur PostgreSQL : $POSTGRES_SERVER_NAME → $ORG_POSTGRES_SERVER_NAME.
   Les applications redémarrent sur ce serveur avec l'image qu'elles portent, qui y applique ses migrations.
   Après une restauration, revenez D'ABORD à la version précédente (./scripts/azure/rollback.sh) : sinon la
   nouvelle version rejoue sa migration sur la base restaurée."
    # Aperçu : rien n'est branché, donc rien à confirmer
    [ "$WHAT_IF" = "1" ] || confirme "Brancher les applications sur $ORG_POSTGRES_SERVER_NAME ?" || fail "Abandon : rien n'a été provisionné"
  fi
fi

# Conserve les images actuellement déployées (production et dev) lors d'un nouveau provisionnement. Une lecture en
# échec arrête tout : provisionner sans connaître l'image en place remettrait l'image provisoire d'Azure.
# Le groupe de ressources n'est tenu pour absent (premier déploiement : rien à conserver) que si Azure le dit (code 3
# d'Azure CLI, ou erreur ResourceGroupNotFound) : tout autre échec de sa lecture arrête tout, lui aussi.
CURRENT_IMAGE=""
CURRENT_DEV_IMAGE=""
ERREUR="$(az group show --name "$RG" 2>&1 >/dev/null)" && GROUPE=0 || GROUPE=$?
if [ "$GROUPE" != "0" ] && [ "$GROUPE" != "3" ] && ! printf '%s' "$ERREUR" | grep -qw 'ResourceGroupNotFound'; then
  fail "Lecture du groupe de ressources $RG impossible : rien n'a été provisionné, relancez la commande.
   Message d'Azure : ${ERREUR:-aucun (code $GROUPE)}"
fi
if [ "$GROUPE" = "0" ]; then
  CURRENT_IMAGE="$(az containerapp list -g "$RG" --query "[?tags.\"azd-service-name\"=='web'].properties.template.containers[0].image | [0]" -o tsv)" \
    || fail "Lecture de l'image de production impossible : rien n'a été provisionné, relancez la commande"
  case "$CURRENT_IMAGE" in *containerapps-helloworld*) CURRENT_IMAGE="";; esac
  CURRENT_DEV_IMAGE="$(az containerapp list -g "$RG" --query "[?tags.\"azd-service-name\"=='web-dev'].properties.template.containers[0].image | [0]" -o tsv)" \
    || fail "Lecture de l'image du dev impossible : rien n'a été provisionné, relancez la commande"
  # Le dev ne garde qu'une image qui a ses garde-fous ; sinon l'image provisoire d'Azure (infra/dev-app.bicep)
  image_a_garde_fous "$CURRENT_DEV_IMAGE" || CURRENT_DEV_IMAGE=""
fi

# Domaines personnalisés (ex. www.association.example) : repris de l'application existante, sinon le déploiement les supprimerait.
# ORG_CUSTOM_DOMAINS (facultatif, séparés par des virgules) : domaines à lier avec leur certificat géré déjà présent
# dans l'environnement Container Apps (cas d'un domaine retiré par un ancien déploiement).
CUSTOM_DOMAINS="[]"
if [ "$GROUPE" = "0" ]; then
  # Une lecture en échec arrête tout, comme pour les images : prise pour « aucun domaine », elle les ferait retirer
  CUSTOM_DOMAINS="$(az containerapp list -g "$RG" --query "[?tags.\"azd-service-name\"=='web'].properties.configuration.ingress.customDomains | [0]" -o json)" \
    || fail "Lecture des domaines personnalisés impossible : rien n'a été provisionné, relancez la commande"
  case "$CUSTOM_DOMAINS" in ""|null) CUSTOM_DOMAINS="[]";; esac
  CUSTOM_DOMAINS="$(echo "$CUSTOM_DOMAINS" | python3 -c 'import json,sys; print(json.dumps(json.load(sys.stdin), separators=(",", ":")))')"
  if [ -n "${ORG_CUSTOM_DOMAINS:-}" ]; then
    CAE_NAME="$(az containerapp env list -g "$RG" --query "[0].name" -o tsv 2>/dev/null || true)"
    for domain in $(echo "$ORG_CUSTOM_DOMAINS" | tr ',' ' '); do
      if ! echo "$CUSTOM_DOMAINS" | grep -qi "\"name\": *\"$domain\""; then
        CERT_ID="$(az containerapp env certificate list -g "$RG" -n "$CAE_NAME" --managed-certificates-only \
          --query "[?properties.subjectName=='$domain'].id | [0]" -o tsv 2>/dev/null || true)"
        if [ -n "$CERT_ID" ]; then
          CUSTOM_DOMAINS="$(echo "$CUSTOM_DOMAINS" | python3 -c 'import json,sys; d=json.load(sys.stdin); d.append({"name": sys.argv[1], "certificateId": sys.argv[2], "bindingType": "SniEnabled"}); print(json.dumps(d))' "$domain" "$CERT_ID")"
        else
          warn "Aucun certificat géré pour $domain dans $CAE_NAME : ajoutez le domaine dans le portail (Container App › Domaines personnalisés)"
        fi
      fi
    done
  fi
fi
[ "$CUSTOM_DOMAINS" = "[]" ] || info "Domaines personnalisés conservés : $(echo "$CUSTOM_DOMAINS" | python3 -c 'import json,sys; print(", ".join(d["name"] for d in json.load(sys.stdin)))')"

if [ "$MODE" = "infra" ] && [ "$WHAT_IF" != "1" ]; then
  warn "Infrastructure seule : aucune image n'est construite ni déployée. Si un réglage de l'application de production
   a changé dans le Bicep, Azure la redémarre avec son image actuelle."
fi
[ "$DEV_ENABLED" = "true" ] && info "Environnement de développement activé (ORG_DEV_ENABLED=true)"

DEPLOYMENT="gestion-association-$AZURE_ENV_NAME"
# Mêmes arguments pour l'aperçu (what-if) et pour le provisionnement (create) : l'aperçu montre ce qui serait demandé
GABARIT_COMPLET=(--name "$DEPLOYMENT" --location "$AZURE_LOCATION"
  --template-file "$ORG_ROOT/infra/main.bicep"
  --parameters environmentName="$AZURE_ENV_NAME" location="$AZURE_LOCATION"
               entraTenantId="$ORG_ENTRA_TENANT_ID" tenantDomain="$ORG_TENANT_DOMAIN"
               entraClientId="$ORG_ENTRA_CLIENT_ID" entraClientCertificate="$ORG_ENTRA_CLIENT_CERTIFICATE"
               fcmServiceAccount="${ORG_FCM_SERVICE_ACCOUNT:-}"
               membersGroup="$ORG_MEMBERS_GROUP" bureauGroup="$ORG_BUREAU_GROUP" admins="$ORG_ADMINS"
               sharePointSite="${ORG_SHAREPOINT_SITE:-}" sharePointLibrary="${ORG_SHAREPOINT_LIBRARY:-Documents}"
               sharePointRootFolder="${ORG_SHAREPOINT_ROOT_FOLDER:-}"
               mailSender="$ORG_MAIL_SENDER" appUrl="${ORG_APP_URL:-}"
               postgresSkuName="${ORG_POSTGRES_SKU:-Standard_B1ms}"
               postgresDatabaseName="${ORG_POSTGRES_DATABASE:-gestion_association}"
               postgresServerName="${ORG_POSTGRES_SERVER_NAME:-}"
               webImageName="$CURRENT_IMAGE"
               customDomains="$CUSTOM_DOMAINS"
               devEnabled="$DEV_ENABLED" devImageName="$CURRENT_DEV_IMAGE"
               devAdmins="${ORG_DEV_ADMINS:-}" devMailTo="${ORG_DEV_MAIL_TO:-}"
               devSharePointRootFolder="${ORG_DEV_SHAREPOINT_ROOT_FOLDER:-}"
               accountsCookie="$ACCOUNTS_COOKIE"
               orgSourceLink="$SOURCE_LINK"
               backupName="${ORG_BACKUP_NAME:-}"
               resourcePrefix="$PREFIXE" devDatabaseName="$BASE_DEV_VOULUE"
               orgName="${ORG_NAME:-}" orgShortName="${ORG_SHORT_NAME:-}" orgAppName="${ORG_APP_NAME:-}"
               orgSince="${ORG_SINCE:-}"
               orgWelcome="${ORG_WELCOME:-}" orgStartEmpty="$START_EMPTY" orgSourceUrl="${ORG_SOURCE_URL:-}"
               sharePointUrl="${ORG_SHAREPOINT_URL:-}" backupSharePointFolder="${ORG_BACKUP_SHAREPOINT_FOLDER:-}"
               sharePointPhotosFolder="${ORG_SHAREPOINT_PHOTOS_FOLDER:-}")

if [ "$WHAT_IF" = "1" ]; then
  info "Aperçu (what-if) du provisionnement complet ($RG, $AZURE_LOCATION) : rien n'est modifié"
  az deployment sub what-if "${GABARIT_COMPLET[@]}"
  info "À y lire : sur une installation en place, aucune création (+) n'est attendue — hors la base et l'application
   de dev si ORG_DEV_ENABLED vient d'être activé — ni aucune suppression de ressource (-) ; des modifications (~) sur
   les applications (ca-$PREFIXE-…) sont normales. Un « + » sur une application, un coffre de clés (kv-$PREFIXE-…) ou
   une base annonce une seconde installation à côté de celle qui existe : ne provisionnez pas, revoyez
   ORG_RESOURCE_PREFIX et les noms des bases dans .env.azure. Première installation : tout est à créer (+).
   Azure peut ne pas détailler l'application de dev (module dont les paramètres se lisent sur les ressources
   existantes) : il le signale alors par un diagnostic, et l'aperçu ne dit rien d'elle — pour le dev,
   voyez deploy.sh --infra-dev --what-if."
  exit 0
fi

# Le provisionnement modifie les applications : aucune ne doit avoir d'opération en cours. Dev désactivé : seule la
# production est modifiée, l'application de dev (si elle existe) n'est pas attendue.
if [ "$DEV_ENABLED" = "true" ]; then
  attend_operations "$RG" || operation_bloquee "$RG" "Rien n'a été provisionné ni déployé."
else
  attend_operations "$RG" "${AZURE_CONTAINER_APP_NAME:-}" || operation_bloquee "$RG" "Rien n'a été provisionné ni déployé."
fi

info "Provisionnement de l'infrastructure ($RG, $AZURE_LOCATION) : comptez 10 à 15 minutes la première fois"
az deployment sub create "${GABARIT_COMPLET[@]}" --output none

# Azure CLI modifie la casse des noms de sorties (ex. AZURE_LOCATION → azurE_LOCATION) : recherche insensible à la casse
sorties_illisibles() {
  fail "Sorties du déploiement $DEPLOYMENT illisibles : .env.azure n'a pas été modifié, relancez la commande${1:+ (sortie « $1 »)}"
}
OUTPUT_KEYS="$(az deployment sub show --name "$DEPLOYMENT" --query "keys(properties.outputs)" -o tsv)" || sorties_illisibles
output() {
  local key wanted
  wanted="$(printf '%s' "$1" | tr '[:lower:]' '[:upper:]')"
  key="$(printf '%s\n' "$OUTPUT_KEYS" | while read -r k; do
    [ "$(printf '%s' "$k" | tr '[:lower:]' '[:upper:]')" = "$wanted" ] && printf '%s' "$k" && break
  done)"
  [ -n "$key" ] || fail "Sortie « $1 » absente du déploiement $DEPLOYMENT"
  az deployment sub show --name "$DEPLOYMENT" --query "properties.outputs.\"$key\".value" -o tsv
}
# Toutes les sorties sont lues, puis vérifiées, avant d'en enregistrer une (comme --infra-dev) : une lecture en échec
# arrête tout, .env.azure ne reçoit aucune valeur vide et ne reste pas à moitié écrit. Seules les trois sorties du dev
# peuvent être vides : elles le sont tant que l'environnement de développement n'est pas activé.
SORTIES_ENREGISTREES=(AZURE_RESOURCE_GROUP WEB_URI POSTGRES_SERVER POSTGRES_SERVER_NAME POSTGRES_DATABASE AZURE_CONTAINER_APP_NAME
                      AZURE_CONTAINER_REGISTRY_NAME AZURE_CONTAINER_REGISTRY_ENDPOINT
                      AZURE_CONTAINER_APP_DEV_NAME DEV_WEB_URI POSTGRES_DATABASE_DEV)
declare -A SORTIES
for key in "${SORTIES_ENREGISTREES[@]}" AZURE_KEY_VAULT_NAME; do
  SORTIES[$key]="$(output "$key")" || sorties_illisibles "$key"
  case "$key" in
    AZURE_CONTAINER_APP_DEV_NAME|DEV_WEB_URI|POSTGRES_DATABASE_DEV) ;;
    *) [ -n "${SORTIES[$key]}" ] || sorties_illisibles "$key" ;;
  esac
done
ACR_NAME="${SORTIES[AZURE_CONTAINER_REGISTRY_NAME]}"
ACR_ENDPOINT="${SORTIES[AZURE_CONTAINER_REGISTRY_ENDPOINT]}"
APP_NAME="${SORTIES[AZURE_CONTAINER_APP_NAME]}"
WEB_URI="${SORTIES[WEB_URI]}"
POSTGRES_SERVER="${SORTIES[POSTGRES_SERVER]}"
POSTGRES_DATABASE="${SORTIES[POSTGRES_DATABASE]}"
for key in "${SORTIES_ENREGISTREES[@]}"; do
  persist_var "$key" "${SORTIES[$key]}"
done

# Clé de chiffrement des mots de passe « Administratif » : créée une seule fois dans le coffre (jamais remplacée) ;
# l'application n'a que le droit de la lire. Le dev a sa propre clé.
"$ORG_ROOT/scripts/azure/keyvault-key.sh" "$RG" "${SORTIES[AZURE_KEY_VAULT_NAME]}"
if [ "$DEV_ENABLED" = "true" ]; then
  "$ORG_ROOT/scripts/azure/keyvault-key.sh" "$RG" "${SORTIES[AZURE_KEY_VAULT_NAME]}" admin-passwords-key-dev
fi

# URI de redirection : adresse Azure, domaines personnalisés liés à l'application, et adresse du dev
redirections() {
  local custom
  custom="$(az containerapp show -n "$APP_NAME" -g "$RG" --query "properties.configuration.ingress.customDomains[].name" -o tsv 2>/dev/null | sed 's#^#https://#' | tr '\n' ' ')"
  # shellcheck disable=SC2086
  "$ORG_ROOT/scripts/azure/entra-redirect.sh" "$WEB_URI" $custom ${DEV_WEB_URI:-}
}

if [ "$MODE" = "infra" ]; then
  redirections
  info "Infrastructure à jour : $RG (aucune version de l'application n'a été construite ni déployée)"
  info "Mettre la version de travail en production : ./scripts/azure/deploy.sh"
  if [ -n "${DEV_WEB_URI:-}" ]; then
    info "Environnement de développement : $DEV_WEB_URI (base $POSTGRES_DATABASE_DEV)"
    info "L'essayer d'abord dans le dev, sans toucher à la production : ./scripts/azure/deploy.sh --dev"
  fi
  exit 0
fi

annonce_production
info "Version déployée : v$(app_version)"
construit_image

attend_operations "$RG" "$APP_NAME" || operation_bloquee "$RG" "L'infrastructure est à jour, mais la nouvelle version n'a pas été déployée."
info "Déploiement de l'image sur la Container App $APP_NAME"
az containerapp update --name "$APP_NAME" --resource-group "$RG" --image "$IMAGE" --output none

info "Création du schéma et chargement des données au premier lancement"
REVISION_PRETE=1
wait_for_revision "$APP_NAME" "$RG" || REVISION_PRETE=0

redirections

info "Vérification de l'application"
# Sans révision prête, c'est l'ancienne version qui répondrait : ce n'est pas un succès
if [ "$REVISION_PRETE" = "1" ] && wait_for_health "$WEB_URI"; then
  info "Application en ligne : $WEB_URI"
  info "Base de données : $POSTGRES_DATABASE sur $POSTGRES_SERVER"
  incremente_version
  exit 0
fi
warn "L'application ne répond pas encore. Journaux : az containerapp logs show -n $APP_NAME -g $RG --follow
   Retour à la version précédente : ./scripts/azure/rollback.sh"
exit 1
