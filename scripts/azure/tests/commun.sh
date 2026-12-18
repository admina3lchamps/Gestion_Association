#!/usr/bin/env bash
# Outils communs aux tests des scripts de déploiement (deploy-modes.sh, rollback-reset.sh, reprises.sh, variables.sh…).
# Les scripts sont lancés avec un faux « az » et un faux « curl » en tête du PATH, un fichier d'environnement et un
# fichier VERSION temporaires : rien n'atteint Azure. Dans le dépôt, deploy.sh (le vrai, lancé par ces tests) pose puis
# retire backend/src/installation/ (ignoré par git) : pendant un déploiement RÉEL lancé de ce dépôt, ces tests videraient
# le dossier qu'il a posé, et l'image partirait sans ces fichiers. CONSIGNE : pendant un déploiement, ne pas lancer ces
# tests dans ce dépôt. Garde-fou : ils refusent de tourner tant que le verrou du dossier posé est tenu — par un
# processus vivant, ou depuis un autre espace de processus (bac à sable d'un assistant, conteneur : le numéro du
# processus n'y dit rien, c'est la 2ᵉ ligne du verrou qui compte ; elle est vide hors Linux). Ce que le garde-fou ne
# couvre pas : un déploiement qui prend le verrou APRÈS le lancement de ces tests depuis un autre espace. deploy.sh
# recompte alors les fichiers juste avant de les envoyer, puis au retour de la construction (où il vérifie aussi que
# le verrou est resté le sien), et s'arrête — sans construire, ou sans déployer — si le dossier a été touché.
TESTS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPTS_DIR="$(dirname "$TESTS_DIR")"
VERROU_DEPLOIEMENT="$(dirname "$(dirname "$SCRIPTS_DIR")")/backend/src/installation.verrou"
# deploiement_en_cours : vrai si le verrou du dossier posé est tenu — par un processus vivant (écrit son numéro), ou
# depuis un AUTRE espace de processus que celui de ces tests (écrit « autre espace »), où ce numéro ne peut pas être
# vérifié. Le fichier pid du verrou : numéro du processus, puis, en 2ᵉ ligne, son espace de processus (deploy.sh ;
# ligne vide hors Linux, absente d'un verrou plus ancien : seul le numéro compte alors).
deploiement_en_cours() {
  local tenu="" espace=""
  { IFS= read -r tenu; IFS= read -r espace; } 2>/dev/null < "$VERROU_DEPLOIEMENT/pid"
  if [ -n "$espace" ] && [ "$espace" != "$(readlink /proc/self/ns/pid 2>/dev/null)" ]; then echo "autre espace"; return 0; fi
  [[ "$tenu" =~ ^[0-9]+$ ]] && kill -0 "$tenu" 2>/dev/null && echo "$tenu"
}
# À rappeler avant d'écrire à la main dans le dossier posé (un déploiement réel a pu commencer depuis le lancement)
refuse_si_deploiement() {
  local tenu
  if tenu="$(deploiement_en_cours)"; then
    if [ "$tenu" = "autre espace" ]; then
      echo "Un déploiement lancé d'un autre terminal ou d'une autre session est peut-être en cours dans ce dépôt (verrou $VERROU_DEPLOIEMENT, pris hors de cette session) : tests abandonnés, pour ne pas vider le dossier qu'il a posé.
S'il n'y en a aucun — verrou resté d'un déploiement ou d'une suite de tests arrêtés —, supprimez-le, puis relancez : rm -r \"$VERROU_DEPLOIEMENT\"" >&2
    else
      echo "Un déploiement est en cours dans ce dépôt (processus $tenu, verrou $VERROU_DEPLOIEMENT) : tests abandonnés, pour ne pas vider le dossier qu'il a posé" >&2
    fi
    exit 1
  fi
}
refuse_si_deploiement
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/bin"
# Copies rendues exécutables (un lien vers un fichier sans droit d'exécution laisserait passer le vrai « az »)
cp "$TESTS_DIR/faux-az" "$TMP/bin/az"
cp "$TESTS_DIR/faux-curl" "$TMP/bin/curl"
printf '#!/bin/sh\nexit 0\n' > "$TMP/bin/sleep"
chmod +x "$TMP/bin/az" "$TMP/bin/curl" "$TMP/bin/sleep"
JOURNAL="$TMP/journal"
ECHECS=0

export PATH="$TMP/bin:$PATH"
export ORG_FAUX_AZ_JOURNAL="$JOURNAL"
export ORG_ENV_FILE="$TMP/env"
export ORG_VERSION_FILE="$TMP/VERSION"
export FAUX_APP_PROD="ca-asso-prodessai" FAUX_APP_DEV="ca-asso-dev-essai"
if [ "$(command -v az)" != "$TMP/bin/az" ] || [ "$(command -v curl)" != "$TMP/bin/curl" ]; then
  echo "Le faux az n'est pas celui qui serait appelé : tests abandonnés avant tout appel" >&2
  exit 1
fi

# Les variables ORG_X du terminal qui lance le test ne doivent pas se mêler aux essais
for nom in $(compgen -e ORG_); do
  case "$nom" in ORG_FAUX_AZ_JOURNAL|ORG_ENV_FILE|ORG_VERSION_FILE|ORG_BICEP) ;; *) unset "$nom" ;; esac
done
# Ni les fichiers propres à l'installation du poste (scripts/installation.sh) : dossier vide, sauf dans installation.sh
export ORG_INSTALLATION_DIR="$TMP/installation"; mkdir -p "$ORG_INSTALLATION_DIR"

# Le vrai Git, sur une branche et un arbre jetables indépendants du travail en cours.
DEPOT_GIT="$TMP/source"
git init -q -b main "$DEPOT_GIT" || exit 1
git -C "$DEPOT_GIT" -c user.name=Essai -c user.email=tests@association.example -c commit.gpgSign=false \
  commit -qm "Version à essayer" --allow-empty || exit 1
COMMIT_ESSAI="$(git -C "$DEPOT_GIT" rev-parse HEAD)" || exit 1
IMAGE_ESSAI="acressai.azurecr.io/gestion-association:v0.1.53-20261201-101500-$COMMIT_ESSAI"

# Fichier d'environnement de départ (les six réglages obligatoires y sont) ; « avec-dev » : le dev a déjà été créé par
# deploy.sh --infra
fichier_env() {
  cat > "$ORG_ENV_FILE" <<ENV
AZURE_ENV_NAME=essai
ORG_ENTRA_TENANT_ID=tenant-essai
ORG_TENANT_DOMAIN=essai.invalid
ORG_MEMBERS_GROUP=membres@essai.invalid
ORG_BUREAU_GROUP=bureau@essai.invalid
ORG_ADMINS=admin@essai.invalid
ORG_MAIL_SENDER=contact@essai.invalid
ORG_ENTRA_CLIENT_ID=client-essai
ORG_ENTRA_CLIENT_CERTIFICATE=certificat-essai
AZURE_RESOURCE_GROUP=rg-essai
AZURE_CONTAINER_APP_NAME=$FAUX_APP_PROD
AZURE_CONTAINER_REGISTRY_NAME=acressai
AZURE_CONTAINER_REGISTRY_ENDPOINT=acressai.azurecr.io
WEB_URI=https://prod.exemple.invalid
POSTGRES_SERVER_NAME=psql-essai
POSTGRES_DATABASE=gestion_association
ENV
  if [ "${1:-}" = "avec-dev" ]; then
    cat >> "$ORG_ENV_FILE" <<ENV
ORG_DEV_ENABLED=true
AZURE_CONTAINER_APP_DEV_NAME=$FAUX_APP_DEV
DEV_WEB_URI=https://dev.exemple.invalid
POSTGRES_DATABASE_DEV=gestion_association_dev
ENV
  fi
  echo "0.1.53" > "$ORG_VERSION_FILE"
}

# lance <script> [arguments…] : remplit SORTIE et CODE, journal remis à zéro ; l'entrée standard vient de $REPONSE
lance() {
  : > "$JOURNAL"
  local script="$1"; shift
  SORTIE="$(printf '%s\n' "${REPONSE:-}" | GIT_DIR="$DEPOT_GIT/.git" GIT_WORK_TREE="$DEPOT_GIT" bash "$SCRIPTS_DIR/$script" "$@" 2>&1)"
  CODE=$?
}

verifie() { # verifie <libellé> <condition…>
  local libelle="$1"; shift
  if "$@"; then printf '✓ %s\n' "$libelle"; else printf '✗ %s\n' "$libelle"; ECHECS=$((ECHECS + 1)); fi
}

journal_contient() { grep -qF -- "$1" "$JOURNAL"; }
journal_sans() { ! grep -qF -- "$1" "$JOURNAL"; }
sortie_contient() { printf '%s' "$SORTIE" | grep -qF -- "$1"; }
# « Écriture » : appel qui modifie une ressource, hors consultation de l'aide locale de la commande.
ecritures() {
  grep -E '(^| )(create|update|delete|build|set|restart|activate|deactivate|stop|start|restore|reset|import)( |$)|^rest --method (put|post|patch|delete)' "$JOURNAL" \
    | grep -vE '^postgres flexible-server db (create|delete) --help$'
}
sans_ecriture() { [ -z "$(ecritures)" ]; }
version() { tr -d '[:space:]' < "$ORG_VERSION_FILE"; }

bilan() {
  if [ "$ECHECS" = "0" ]; then echo "TOUT EST VERT"; exit 0; fi
  echo "$ECHECS ÉCHEC(S)"; exit 1
}
