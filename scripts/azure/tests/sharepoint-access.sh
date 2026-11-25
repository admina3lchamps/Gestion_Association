#!/usr/bin/env bash
# sharepoint-backup-access.sh (droit d'écriture de l'application sur le site des documents) contre un faux service de
# connexion et un faux Microsoft Graph locaux. Lancement : bash scripts/azure/tests/sharepoint-access.sh (aucun appel à
# Microsoft). Le vrai « curl » est utilisé, vers 127.0.0.1 seulement.
set -u
# Les variables ORG_X du terminal qui lance le test ne doivent pas se mêler aux essais
for nom in $(compgen -e ORG_); do unset "$nom"; done
TESTS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPT="$(dirname "$TESTS_DIR")/sharepoint-backup-access.sh"
TMP="$(mktemp -d)"
SERVEUR=""
trap '[ -n "$SERVEUR" ] && kill "$SERVEUR" 2>/dev/null; rm -rf "$TMP"' EXIT
mkdir -p "$TMP/bin"
printf '#!/bin/sh\nexit 0\n' > "$TMP/bin/sleep"
chmod +x "$TMP/bin/sleep"
JOURNAL="$TMP/journal"; ETAT="$TMP/etat.json"; ECHECS=0
JETON='jeton-secret-du-test-0123456789abcdef0123456789abcdef'

echo '{}' > "$ETAT"; : > "$JOURNAL"
python3 "$TESTS_DIR/faux-graph.py" "$TMP/port" "$JOURNAL" "$ETAT" &
SERVEUR=$!
for _ in $(seq 1 50); do [ -s "$TMP/port" ] && break; /usr/bin/env sleep 0.1; done
[ -s "$TMP/port" ] || { echo "Le faux Graph n'a pas démarré : tests abandonnés" >&2; exit 1; }
BASE="http://127.0.0.1:$(cat "$TMP/port")"

export PATH="$TMP/bin:$PATH" NO_PROXY=127.0.0.1 no_proxy=127.0.0.1
export ORG_ENV_FILE="$TMP/env" ORG_GRAPH_URL="$BASE/graph" ORG_LOGIN_URL="$BASE/login"
cat > "$ORG_ENV_FILE" <<ENV
ORG_ENTRA_CLIENT_ID=client-essai
ORG_ENTRA_TENANT_ID=tenant-essai
ORG_SHAREPOINT_SITE=contoso.sharepoint.com:/sites/documents
ENV

lance() { # lance <état JSON> [arguments…] : remplit SORTIE et CODE, journal remis à zéro
  printf '%s' "$1" > "$ETAT"; shift
  : > "$JOURNAL"
  SORTIE="$(bash "$SCRIPT" "$@" 2>&1)"
  CODE=$?
}
verifie() { local libelle="$1"; shift; if "$@"; then printf '✓ %s\n' "$libelle"; else printf '✗ %s\n' "$libelle"; ECHECS=$((ECHECS + 1)); fi; }
journal_contient() { grep -qF -- "$1" "$JOURNAL"; }
sortie_contient() { printf '%s' "$SORTIE" | grep -qF -- "$1"; }
ecritures() { grep -cE '^(POST|PATCH|PUT|DELETE) /graph/' "$JOURNAL"; }
droits() { python3 -c "import json,sys; print(json.dumps(json.load(open(sys.argv[1])).get('grants', {}), sort_keys=True))" "$ETAT"; }

echo "— aucun droit : le droit d'écriture est créé"
lance '{"grants":{}}'
verifie "réussite ($CODE)" [ "$CODE" = "0" ]
verifie "code de connexion affiché" sortie_contient "ABCD1234"
verifie "connexion au tenant configuré, droit demandé pour le script" journal_contient "POST /login/tenant-essai/oauth2/v2.0/devicecode [sans jeton] client_id=14d82eec-204b-4c2f-b7e8-296a70dab67e&scope=https%3A%2F%2Fgraph.microsoft.com%2FSites.FullControl.All"
verifie "droit créé pour l'application, en écriture seulement" journal_contient 'POST /graph/sites/contoso.sharepoint.com,s1,w1/permissions [jeton] {"roles": ["write"], "grantedToIdentities": [{"application": {"id": "client-essai", "displayName": "Gestion Association"}}]}'
verifie "une seule écriture" [ "$(ecritures)" = "1" ]
verifie "état : écriture" [ "$(droits)" = '{"nouveau": ["write"]}' ]
verifie "site et suite annoncés" eval 'sortie_contient "Site : Documents" && sortie_contient "Droit accordé" && sortie_contient "Sauvegardes_Application"'
verifie "le jeton n'est jamais affiché" eval '! sortie_contient "$JETON"'
verifie "le droit d'un autre client n'est pas lu comme celui de l'application" eval '! journal_contient "/permissions/autre"'

echo "— droit déjà accordé : rien n'est modifié"
lance '{"grants":{"g1":["write"]}}'
verifie "réussite ($CODE)" [ "$CODE" = "0" ]
verifie "annoncé" sortie_contient "Droit déjà accordé"
verifie "aucune écriture" [ "$(ecritures)" = "0" ]

echo "— droit de lecture seulement : passé en écriture, sans doublon"
lance '{"grants":{"g1":["read"]}}'
verifie "réussite ($CODE)" [ "$CODE" = "0" ]
verifie "droit existant modifié" journal_contient 'PATCH /graph/sites/contoso.sharepoint.com,s1,w1/permissions/g1 [jeton] {"roles":["write"]}'
verifie "aucun droit créé en plus" [ "$(droits)" = '{"g1": ["write"]}' ]

echo "— --check : lecture seule"
lance '{"grants":{}}' --check
verifie "droit absent : code d'échec ($CODE)" [ "$CODE" = "1" ]
verifie "annoncé" sortie_contient "n'a aucun droit sur ce site"
verifie "aucune écriture" [ "$(ecritures)" = "0" ]
lance '{"grants":{"g1":["read"]}}' --check
verifie "lecture seule : code d'échec ($CODE)" eval '[ "$CODE" = "1" ] && sortie_contient "droit de lecture"'
verifie "aucune écriture" [ "$(ecritures)" = "0" ]
lance '{"grants":{"g1":["read"],"g2":["write"]}}' --check
verifie "droit présent : réussite ($CODE)" eval '[ "$CODE" = "0" ] && sortie_contient "Droit déjà accordé"'

echo "— échecs"
lance '{"login":"refuse"}'
verifie "connexion refusée : échec ($CODE), une seule ligne d'explication" eval '[ "$CODE" != "0" ] && sortie_contient "Connexion refusée" && ! sortie_contient "Trace ID"'
verifie "rien n'est demandé à Graph" eval '! journal_contient "/graph/"'
lance '{"site":false}'
verifie "site introuvable : échec ($CODE) expliqué" eval '[ "$CODE" != "0" ] && sortie_contient "introuvable" && sortie_contient "ORG_SHAREPOINT_SITE"'
verifie "aucune écriture" [ "$(ecritures)" = "0" ]
lance '{"denied":true}'
verifie "accès refusé : échec ($CODE), rôle attendu expliqué" eval '[ "$CODE" != "0" ] && sortie_contient "administrateur du site"'
verifie "pas de succès annoncé" eval '! sortie_contient "Droit accordé"'
lance '{}' --tout
verifie "option inconnue refusée avant toute connexion" eval '[ "$CODE" != "0" ] && [ ! -s "$JOURNAL" ]'
printf 'ORG_ENTRA_CLIENT_ID=client-essai\nORG_SHAREPOINT_SITE=contoso.sharepoint.com:/sites/documents\n' > "$ORG_ENV_FILE"
lance '{}'
verifie "tenant absent (ORG_ENTRA_TENANT_ID, sans valeur par défaut) : échec avant toute connexion, la variable est nommée" \
  eval '[ "$CODE" != "0" ] && sortie_contient "ORG_ENTRA_TENANT_ID" && [ ! -s "$JOURNAL" ]'
: > "$ORG_ENV_FILE"
lance '{}'
verifie "configuration absente : échec avant toute connexion" eval '[ "$CODE" != "0" ] && sortie_contient "ORG_ENTRA_CLIENT_ID" && [ ! -s "$JOURNAL" ]'

if [ "$ECHECS" = "0" ]; then echo "TOUT EST VERT"; exit 0; fi
echo "$ECHECS ÉCHEC(S)"; exit 1
