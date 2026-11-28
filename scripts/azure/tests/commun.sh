#!/usr/bin/env bash
# Outils communs aux tests des scripts de déploiement (deploy-modes.sh, rollback-reset.sh, reprises.sh, variables.sh…).
# Les scripts sont lancés avec un faux « az » et un faux « curl » en tête du PATH, un fichier d'environnement et un
# fichier VERSION temporaires : rien n'atteint Azure. Dans le dépôt, deploy.sh (le vrai, lancé par ces tests) pose puis
# retire backend/src/installation/ (ignoré par git) : pendant un déploiement RÉEL lancé de ce dépôt, ces tests videraient
# le dossier qu'il a posé — ils refusent donc de tourner tant que son verrou est tenu par un processus vivant.
TESTS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPTS_DIR="$(dirname "$TESTS_DIR")"
VERROU_DEPLOIEMENT="$(dirname "$(dirname "$SCRIPTS_DIR")")/backend/src/installation.verrou"
# deploiement_en_cours : vrai, et écrit son numéro, si un processus vivant tient le verrou du dossier posé
deploiement_en_cours() {
  local tenu
  tenu="$(cat "$VERROU_DEPLOIEMENT/pid" 2>/dev/null)" && [[ "$tenu" =~ ^[0-9]+$ ]] && kill -0 "$tenu" 2>/dev/null && echo "$tenu"
}
# À rappeler avant d'écrire à la main dans le dossier posé (un déploiement réel a pu commencer depuis le lancement)
refuse_si_deploiement() {
  local tenu
  if tenu="$(deploiement_en_cours)"; then
    echo "Un déploiement est en cours dans ce dépôt (processus $tenu, verrou $VERROU_DEPLOIEMENT) : tests abandonnés, pour ne pas vider le dossier qu'il a posé" >&2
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
  SORTIE="$(printf '%s\n' "${REPONSE:-}" | bash "$SCRIPTS_DIR/$script" "$@" 2>&1)"
  CODE=$?
}

verifie() { # verifie <libellé> <condition…>
  local libelle="$1"; shift
  if "$@"; then printf '✓ %s\n' "$libelle"; else printf '✗ %s\n' "$libelle"; ECHECS=$((ECHECS + 1)); fi
}

journal_contient() { grep -qF -- "$1" "$JOURNAL"; }
journal_sans() { ! grep -qF -- "$1" "$JOURNAL"; }
sortie_contient() { printf '%s' "$SORTIE" | grep -qF -- "$1"; }
# « Écriture » : appel dont le verbe crée, modifie, supprime, construit, arrête ou relance quelque chose
ecritures() { grep -E '(^| )(create|update|delete|build|set|restart|activate|deactivate|stop|start|restore|reset|import)( |$)|^rest --method (put|post|patch|delete)' "$JOURNAL"; }
sans_ecriture() { [ -z "$(ecritures)" ]; }
version() { tr -d '[:space:]' < "$ORG_VERSION_FILE"; }

bilan() {
  if [ "$ECHECS" = "0" ]; then echo "TOUT EST VERT"; exit 0; fi
  echo "$ECHECS ÉCHEC(S)"; exit 1
}
