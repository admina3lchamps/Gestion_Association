#!/usr/bin/env bash
# Sauvegarde quotidienne dans SharePoint : donne à l'application le droit d'ÉCRIRE sur le site des documents.
#
# Pourquoi : la sauvegarde est déposée au nom de l'application, sans utilisateur connecté. La permission d'application
# Microsoft Graph « Sites.Selected » (ajoutée par entra-app.sh) ne donne accès à aucun site tant qu'un droit n'a pas été
# accordé site par site : c'est ce que fait ce script, pour le seul site des documents (ORG_SHAREPOINT_SITE). C'est la
# solution de moindre privilège ; Files.ReadWrite.All ou Sites.ReadWrite.All donneraient accès à tous les sites du tenant.
#
# Sans PowerShell ni Azure CLI : curl et python3. La connexion se fait par un code à saisir sur une page Microsoft, avec
# un compte administrateur général ou administrateur SharePoint, qui doit aussi être administrateur du site. Microsoft
# demande d'accepter « Microsoft Graph Command Line Tools » avec le droit « contrôle total des sites » : ce droit sert à
# ce script, le temps de sa connexion ; l'application, elle, ne reçoit que l'écriture sur ce site.
#
#   ./scripts/azure/sharepoint-backup-access.sh           → accorde le droit (sans effet s'il l'est déjà), puis l'affiche
#   ./scripts/azure/sharepoint-backup-access.sh --check   → affiche seulement le droit actuel (code 1 s'il manque)
#
# Lit ORG_ENTRA_CLIENT_ID, ORG_SHAREPOINT_SITE, ORG_ENTRA_TENANT_ID et ORG_ENTRA_APP_NAME dans .env.azure (ou dans
# l'environnement). Relançable sans risque. Ensuite : Administration › Sauvegarde › « Sauvegarder maintenant ».
set -euo pipefail
. "$(dirname "$0")/common.sh"

MODE=grant
for arg in "$@"; do
  case "$arg" in
    --check) MODE=check ;;
    *) fail "Option inconnue : $arg (seule option : --check)" ;;
  esac
done

if [ -f "$ORG_ENV_FILE" ]; then
  load_env_file
fi
command -v curl >/dev/null || fail "curl est nécessaire"
command -v python3 >/dev/null || fail "python3 est nécessaire"

APP_ID="${ORG_ENTRA_CLIENT_ID:-}"
SITE="${ORG_SHAREPOINT_SITE:-}"
TENANT="${ORG_ENTRA_TENANT_ID:-}"
APP_NAME="${ORG_ENTRA_APP_NAME:-Gestion Association}"
GRAPH="${ORG_GRAPH_URL:-https://graph.microsoft.com/v1.0}"
LOGIN="${ORG_LOGIN_URL:-https://login.microsoftonline.com}"
# « Microsoft Graph Command Line Tools » : application publique de Microsoft, prévue pour ce genre de script
CLI_CLIENT=14d82eec-204b-4c2f-b7e8-296a70dab67e
[ -n "$APP_ID" ] || fail "ORG_ENTRA_CLIENT_ID est vide : lancez d'abord ./scripts/azure/entra-app.sh"
[ -n "$SITE" ] || fail "ORG_SHAREPOINT_SITE est vide : indiquez le site des documents dans .env.azure"
[ -n "$TENANT" ] || fail "ORG_ENTRA_TENANT_ID est vide : indiquez l'identifiant (GUID) de votre tenant Microsoft 365 dans .env.azure"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
OUT="$TMP/reponse.json"
AUTH="$TMP/entete"
STATUS=""

# Lecture des réponses JSON (le jeton n'est jamais affiché ni passé en argument d'une commande)
cat > "$TMP/j.py" <<'PY'
import json, sys, urllib.parse

def load(path):
    try:
        return json.load(open(path, encoding='utf-8'))
    except Exception:
        return {}

cmd = sys.argv[1]
if cmd == 'field':                                  # field <fichier> <champ> : valeur, sur une ligne
    value = load(sys.argv[2]).get(sys.argv[3], '')
    print(str(value).splitlines()[0] if str(value) else '')
elif cmd == 'error':                                # error <fichier> : message d'erreur de Microsoft, sur une ligne
    data = load(sys.argv[2])
    error = data.get('error')
    text = error.get('message') or error.get('code') if isinstance(error, dict) else data.get('error_description') or error
    lines = str(text or '').splitlines()                # Entra ID ajoute des lignes « Trace ID », « Correlation ID »…
    print(' '.join(lines[0].split())[:300] if lines else '')
elif cmd == 'save':                                 # save <fichier> <champ> <destination> [préfixe]
    with open(sys.argv[4], 'w', encoding='utf-8') as out:
        out.write((sys.argv[5] if len(sys.argv) > 5 else '') + str(load(sys.argv[2]).get(sys.argv[3], '')))
elif cmd == 'siteref':                              # « hôte:/chemin », hôte seul, ou adresse https:// du site
    site = sys.argv[2].strip()
    if site.lower().startswith('https://'):
        url = urllib.parse.urlparse(site)
        path = urllib.parse.unquote(url.path).rstrip('/')
        site = url.netloc + (':' + path if path else '')
    print(urllib.parse.quote(site, safe='/:.-_'))
elif cmd == 'grants':                               # grants <fichier> <identifiant d'application> : identifiants des droits
    for p in load(sys.argv[2]).get('value', []):
        ids = [i.get('application', {}).get('id', '') for i in (p.get('grantedToIdentitiesV2') or []) + (p.get('grantedToIdentities') or [])
               if isinstance(i, dict) and isinstance(i.get('application'), dict)]
        if sys.argv[3].lower() in [str(i).lower() for i in ids]:
            print(p.get('id', ''))
elif cmd == 'roles':                                # roles <fichier> : rôles du droit, séparés par des espaces
    print(' '.join(str(r) for r in load(sys.argv[2]).get('roles', [])))
elif cmd == 'body':                                 # body <identifiant d'application> <nom> : droit d'écriture à créer
    print(json.dumps({'roles': ['write'], 'grantedToIdentities': [{'application': {'id': sys.argv[2], 'displayName': sys.argv[3]}}]}))
PY
j() { python3 "$TMP/j.py" "$@"; }

# graph <MÉTHODE> <chemin ou adresse complète> [fichier du corps] : statut dans STATUS, réponse dans $OUT
graph() {
  local method="$1" url="$2" body="${3:-}"
  case "$url" in http*) ;; *) url="$GRAPH$url" ;; esac
  local args=(-sS -o "$OUT" -w '%{http_code}' -X "$method" -H "@$AUTH" -H 'Accept: application/json')
  if [ -n "$body" ]; then
    args+=(-H 'Content-Type: application/json' --data-binary "@$body")
  fi
  : > "$OUT"
  STATUS="$(curl "${args[@]}" "$url")" || fail "Microsoft Graph est injoignable"
}

refus() { # refus <action> : message d'échec selon STATUS
  case "$STATUS" in
    401|403) fail "$1 : accès refusé par Microsoft ($STATUS : $(j error "$OUT")).
   Le compte utilisé doit être administrateur général ou administrateur SharePoint, ET administrateur du site
   (Centre d'administration SharePoint › Sites actifs › le site › Appartenance › Administrateurs du site)." ;;
    *) fail "$1 : réponse $STATUS de Microsoft Graph ($(j error "$OUT"))" ;;
  esac
}

# ---------------------------------------------------------------- connexion par code
info "Connexion à Microsoft 365 (administrateur général ou SharePoint, administrateur du site)"
STATUS="$(curl -sS -o "$OUT" -w '%{http_code}' -X POST "$LOGIN/$TENANT/oauth2/v2.0/devicecode" \
  --data-urlencode "client_id=$CLI_CLIENT" --data-urlencode "scope=https://graph.microsoft.com/Sites.FullControl.All")" \
  || fail "Service de connexion Microsoft injoignable"
[ "$STATUS" = "200" ] || fail "Demande de connexion refusée ($STATUS : $(j error "$OUT"))"
j save "$OUT" device_code "$TMP/code"
interval="$(j field "$OUT" interval)"; expires="$(j field "$OUT" expires_in)"
case "$interval" in ''|*[!0-9]*) interval=5 ;; esac
case "$expires" in ''|*[!0-9]*) expires=900 ;; esac
printf '\n   Ouvrez  %s\n   et saisissez le code  %s\n\n' "$(j field "$OUT" verification_uri)" "$(j field "$OUT" user_code)"

waited=0
while :; do
  sleep "$interval"
  waited=$((waited + interval))
  STATUS="$(curl -sS -o "$OUT" -w '%{http_code}' -X POST "$LOGIN/$TENANT/oauth2/v2.0/token" \
    --data-urlencode "grant_type=urn:ietf:params:oauth:grant-type:device_code" \
    --data-urlencode "client_id=$CLI_CLIENT" --data-urlencode "device_code@$TMP/code")" \
    || fail "Service de connexion Microsoft injoignable"
  if [ "$STATUS" = "200" ]; then
    break
  fi
  case "$(j field "$OUT" error)" in
    authorization_pending) ;;
    slow_down) interval=$((interval + 5)) ;;
    *) fail "Connexion refusée ou abandonnée : $(j error "$OUT")" ;;
  esac
  [ "$waited" -lt "$expires" ] || fail "Code non saisi à temps : relancez le script"
done
j save "$OUT" access_token "$AUTH" "Authorization: Bearer "
[ "$(wc -c < "$AUTH")" -gt 30 ] || fail "Jeton non reçu de Microsoft"
: > "$OUT"

# ---------------------------------------------------------------- site des documents
graph GET "/sites/$(j siteref "$SITE")?\$select=id,displayName,webUrl"
case "$STATUS" in
  200) ;;
  404) fail "Site SharePoint « $SITE » introuvable : vérifiez ORG_SHAREPOINT_SITE (ex. association.sharepoint.example:/sites/documents)" ;;
  *) refus "Lecture du site « $SITE »" ;;
esac
SITE_ID="$(j field "$OUT" id)"
[ -n "$SITE_ID" ] || fail "Réponse inattendue de Microsoft Graph (site sans identifiant)"
info "Site : $(j field "$OUT" displayName) — $(j field "$OUT" webUrl)"

# ---------------------------------------------------------------- droit actuel de l'application sur ce site
GRANT_ID=""; ROLES=""
next="/sites/$SITE_ID/permissions"
pages=0
while [ -n "$next" ] && [ "$pages" -lt 20 ]; do
  graph GET "$next"
  [ "$STATUS" = "200" ] || refus "Lecture des droits du site"
  cp "$OUT" "$TMP/liste.json"
  for id in $(j grants "$TMP/liste.json" "$APP_ID"); do
    graph GET "/sites/$SITE_ID/permissions/$id"
    [ "$STATUS" = "200" ] || refus "Lecture d'un droit du site"
    GRANT_ID="$id"; ROLES="$(j roles "$OUT")"
    case " $ROLES " in *" write "*|*" manage "*|*" fullcontrol "*|*" owner "*) break 2 ;; esac
  done
  next="$(j field "$TMP/liste.json" '@odata.nextLink')"
  pages=$((pages + 1))
done

suffisant() { case " $ROLES " in *" write "*|*" manage "*|*" fullcontrol "*|*" owner "*) return 0 ;; esac; return 1; }

if suffisant; then
  info "Droit déjà accordé : l'application « $APP_NAME » ($APP_ID) peut écrire sur ce site (rôle : $ROLES)"
elif [ "$MODE" = "check" ]; then
  if [ -n "$GRANT_ID" ]; then
    warn "L'application « $APP_NAME » ($APP_ID) n'a qu'un droit de lecture sur ce site (rôle : ${ROLES:-aucun})"
  else
    warn "L'application « $APP_NAME » ($APP_ID) n'a aucun droit sur ce site"
  fi
  warn "Relancez sans --check pour accorder l'écriture."
  exit 1
else
  if [ -n "$GRANT_ID" ]; then
    printf '{"roles":["write"]}' > "$TMP/corps.json"
    graph PATCH "/sites/$SITE_ID/permissions/$GRANT_ID" "$TMP/corps.json"
    [ "$STATUS" = "200" ] || refus "Passage du droit en écriture"
  else
    j body "$APP_ID" "$APP_NAME" > "$TMP/corps.json"
    graph POST "/sites/$SITE_ID/permissions" "$TMP/corps.json"
    case "$STATUS" in 200|201) ;; *) refus "Attribution du droit d'écriture" ;; esac
  fi
  info "Droit accordé : l'application « $APP_NAME » ($APP_ID) peut maintenant écrire sur ce site"
fi

cat <<FIN

Suite :
  1. Dans la bibliothèque de documents, créez le dossier « ${ORG_BACKUP_SHAREPOINT_FOLDER:-Sauvegardes_Application} » à la racine s'il n'existe pas,
     puis réservez-le aux administrateurs (Gérer l'accès › Paramètres avancés › Arrêter l'héritage des autorisations,
     retirer les groupes Membres et Visiteurs) : les sauvegardes contiennent des mots de passe en clair.
  2. Dans l'application : Administration › Sauvegarde › « Sauvegarder maintenant ».
  3. Quand la sauvegarde fonctionne, retirez dans Entra ID les permissions d'application devenues inutiles
     (Files.ReadWrite.All et Sites.ReadWrite.All de type « Application ») : Sites.Selected suffit.
FIN
