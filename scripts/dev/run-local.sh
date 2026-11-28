#!/usr/bin/env bash
# Lance l'application en local, sans inscription Entra ID ni PostgreSQL (développement uniquement) :
# - construit l'interface Angular et la copie dans le backend ;
# - démarre le backend avec le lanceur de développement (DevUiApplication) : session Microsoft 365 simulée,
#   base H2 conservée dans backend/data/ (git-ignoré), aucun e-mail, SharePoint ni push.
#
# Usage :
#   ./scripts/dev/run-local.sh [--port 8080] [--no-build] [--reset]
#     --no-build : ne reconstruit pas l'interface (plus rapide si seul le backend a changé)
#     --reset    : repart d'une base vide (données d'exemple)
# Puis ouvrir http://localhost:8080/dev-login?as=admin (ou bureau, membre). Arrêt : Ctrl C.
# Sur smartphone : ./scripts/android/test-local.sh (APK de test relié à ce serveur).

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
PORT=8080
BUILD=true
RESET=false
while [[ $# -gt 0 ]]; do
  case "$1" in
    --port)
      [[ ${2:-} =~ ^[1-9][0-9]{0,4}$ ]] && (( $2 <= 65535 )) || { echo "Port attendu : 1 à 65535" >&2; exit 2; }
      PORT="$2"; shift 2 ;;
    --no-build) BUILD=false; shift ;;
    --reset) RESET=true; shift ;;
    *) echo "Option inconnue : $1" >&2; exit 2 ;;
  esac
done
if $RESET && [[ -n "${ORG_TEST_DB_URL:-}" ]]; then
  echo "--reset ne s'applique qu'à la base locale par défaut. Retirez --reset ou ORG_TEST_DB_URL." >&2
  exit 2
fi

# Maven : celui du PATH, sinon ORG_MVN, sinon une installation dans ~/.maven
MVN="${ORG_MVN:-$(command -v mvn || true)}"
if [[ -z "$MVN" ]]; then
  MVN="$(ls -d "$HOME"/.maven/apache-maven-*/bin/mvn 2>/dev/null | sort -V | tail -n1 || true)"
fi
[[ -x "$MVN" ]] || { echo "Maven introuvable : installez-le ou indiquez ORG_MVN=/chemin/vers/mvn" >&2; exit 1; }

if $BUILD; then
  echo "▶ Construction de l'interface Angular…"
  [[ -d "$REPO_ROOT/frontend/node_modules" ]] || pnpm --dir "$REPO_ROOT/frontend" install --frozen-lockfile
  pnpm --dir "$REPO_ROOT/frontend" run build >/dev/null
  STATIC="$REPO_ROOT/backend/src/main/resources/static"
  rm -rf "${STATIC:?}"/*
  cp -r "$REPO_ROOT/frontend/dist/gestion-association-frontend/browser/"* "$STATIC/"
  cp "$REPO_ROOT/frontend/dist/gestion-association-frontend/3rdpartylicenses.txt" "$STATIC/"
fi

DATA_DIR="$REPO_ROOT/backend/data"
mkdir -p "$DATA_DIR"
$RESET && rm -f "$DATA_DIR"/local.*
export ORG_TEST_DB_URL="${ORG_TEST_DB_URL:-jdbc:h2:file:$DATA_DIR/local;DB_CLOSE_DELAY=-1;AUTO_SERVER=TRUE}"

LAN_IP="$(ip -4 -o addr show scope global 2>/dev/null | awk '$2 !~ /^(docker|br-|veth)/ {split($4, a, "/"); print a[1]; exit}' || true)"
cat <<MSG

▶ Démarrage de l'application en local (port $PORT)…
   Ordinateur : http://localhost:$PORT/dev-login?as=admin    (ou as=bureau, as=membre)
   Même réseau : http://${LAN_IP:-<adresse IP>}:$PORT/dev-login?as=admin
   Application Android : ./scripts/android/test-local.sh     (dans un autre terminal)
   Arrêt : Ctrl C

MSG

# Fichiers propres à l'installation (scripts/installation.sh) : ceux de static/ (images, script du navigateur) sont
# posés dans backend/target/installation/ (ignoré par git), mis en tête du chemin des classes — ils passent devant les
# ressources du dépôt, qui ne sont pas modifiées. Sans dossier de l'installation : rien.
INSTALLATION=()
code=0
"$REPO_ROOT/scripts/installation.sh" poser "$REPO_ROOT/backend/target/installation" static || code=$?
case "$code" in
  0) INSTALLATION=("-Dspring-boot.run.additional-classpath-elements=$REPO_ROOT/backend/target/installation")
     echo "▶ Fichiers propres à l'installation pris en compte ($(find "$REPO_ROOT/backend/target/installation" -type f | wc -l | tr -d ' '))" ;;
  3) ;;
  *) exit 1 ;;
esac

exec "$MVN" -q -f "$REPO_ROOT/backend/pom.xml" spring-boot:test-run \
  -Dspring-boot.run.mainClass=asso.gestion.DevUiApplication \
  -Dspring-boot.run.profiles=test \
  -Dspring-boot.run.arguments="--server.port=$PORT" ${INSTALLATION[@]+"${INSTALLATION[@]}"}
