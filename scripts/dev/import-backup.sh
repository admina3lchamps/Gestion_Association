#!/usr/bin/env bash
# Charge une sauvegarde de la production dans l'application LOCALE (./scripts/dev/run-local.sh doit tourner).
# 1. Sur le site de production : Administration › Sauvegarde › « Exporter toutes les données » (fichier JSON).
# 2. ./scripts/dev/import-backup.sh ~/Téléchargements/gestion-association-sauvegarde.json [PORT]
# Les données locales sont REMPLACÉES par celles du fichier. Le fichier contient des données personnelles et les mots
# de passe de l'onglet Administratif : ne pas le copier dans le dépôt, le supprimer après usage.

set -euo pipefail
FILE="${1:?Usage : import-backup.sh fichier.json [PORT]}"
PORT="${2:-8080}"
BASE="http://localhost:$PORT"
[[ -f "$FILE" ]] || { echo "Fichier introuvable : $FILE" >&2; exit 1; }
JAR="$(mktemp)"
trap 'rm -f "$JAR"' EXIT

curl -fsS -c "$JAR" -o /dev/null "$BASE/dev-login?as=admin" \
  || { echo "Le serveur local ne répond pas sur le port $PORT (./scripts/dev/run-local.sh)." >&2; exit 1; }
curl -fsS -b "$JAR" -c "$JAR" -o /dev/null "$BASE/api/me"
TOKEN="$(awk '$6 == "XSRF-TOKEN" { print $7 }' "$JAR")"
curl -fsS -b "$JAR" -H "X-XSRF-TOKEN: $TOKEN" -H "Content-Type: application/json" --data-binary "@$FILE" "$BASE/api/backup/import"
echo
echo "✅ Sauvegarde importée dans l'application locale : rechargez la page."
