#!/usr/bin/env bash
# Infrastructure (infra/*.bicep) : ce qu'un provisionnement demande à Azure, évalué sur le modèle compilé.
# Lancement : bash scripts/azure/tests/infra-bicep.sh — aucun appel à Azure ni à « az ».
#
# Demande le compilateur Bicep autonome : variable ORG_BICEP (chemin du programme), sinon « bicep » du PATH, sinon
# celui qu'installe « az bicep install » (~/.azure/bin/bicep). Sans compilateur, le test ne vérifie rien et le dit.
#
# 1. Les fichiers Bicep compilent sans erreur ni avertissement.
# 2. Réglages propres à chaque association (tenant, domaine, groupes, administrateurs, expéditeur) : obligatoires, sans
#    valeur par défaut, refusés vides ; les autres paramètres ont une valeur par défaut neutre.
# 3. Variables des conteneurs de production et de dev : PORT, SPRING_DATASOURCE_*, AZURE_CLIENT_ID et des variables
#    ORG_X, toutes lues par l'application (backend/src/main/resources/application.yml) ; garde-fous du dev ; noms des
#    ressources, du conteneur et des bases.
# 4. Variables facultatives de l'association (ORG_NAME, ORG_WELCOME…) : posées seulement si elles sont réglées, sur les
#    deux conteneurs, sans rien changer d'autre.
# 5. infra/dev-only.bicep (deploy.sh --infra-dev, infrastructure du dev seule) ne DÉCLARE que la base de dev et
#    l'application de dev — rien de la production ni de ce qu'elle partage avec le dev — et demande pour le dev
#    exactement ce que demande main.bicep : mêmes noms de ressources (identité, registre, coffre, serveur PostgreSQL,
#    environnement Container Apps), mêmes réglages, mêmes paramètres et valeurs par défaut. Les deux gabarits ne
#    peuvent donc pas diverger en silence.
# 6. Préfixe des noms de ressources (ORG_RESOURCE_PREFIX) et nom de la base de dev (ORG_POSTGRES_DEV_DATABASE) : sans
#    réglage, rien ne change ; réglés, seuls changent les trois noms (application, application de dev, coffre de clés)
#    ou la base de dev et l'adresse JDBC du dev — dans les deux gabarits ; le préfixe est déclaré de 1 à 7 caractères.
set -u
. "$(dirname "${BASH_SOURCE[0]}")/commun.sh"
RACINE="$(cd "$SCRIPTS_DIR/../.." && pwd)"
EVALUE="$TESTS_DIR/evalue-arm.py"

BICEP="${ORG_BICEP:-$(command -v bicep || true)}"
[ -n "$BICEP" ] || BICEP="$HOME/.azure/bin/bicep"
if [ ! -x "$BICEP" ]; then
  echo "⚠ TEST IGNORÉ : compilateur Bicep introuvable (indiquez-le avec ORG_BICEP=/chemin/vers/bicep, ou « az bicep install »)."
  echo "  Rien n'a été vérifié."
  exit 0
fi
mkdir -p "$TMP/modeles"

# ------------------------------------------------------------------------------------------------
echo "— compilation"
for fichier in main resources dev-app dev-only; do
  MESSAGES="$("$BICEP" build "$RACINE/infra/$fichier.bicep" --outfile "$TMP/modeles/$fichier.json" 2>&1)"; CODE=$?
  verifie "infra/$fichier.bicep compile sans erreur ni avertissement ($CODE)${MESSAGES:+ : $MESSAGES}" eval '[ "$CODE" = "0" ] && [ -z "$MESSAGES" ]'
done
[ -s "$TMP/modeles/main.json" ] || bilan
ACTUEL="$TMP/modeles/main.json"

# Paramètres que deploy.sh passe à « az deployment sub create » : les réglages obligatoires seuls, puis un fichier riche
MINIMAL=(environmentName=essai location=francecentral entraTenantId=tenant-essai tenantDomain=essai.invalid
  entraClientId=client-essai entraClientCertificate=certificat-essai
  membersGroup=membres@essai.invalid bureauGroup=bureau@essai.invalid admins=admin@essai.invalid
  mailSender=contact@essai.invalid
  webImageName=acressai.azurecr.io/gestion-association:v0.1.64-20261120-093000-abc1234 customDomains='[]' devEnabled=false)
RICHE=(environmentName=essai location=westeurope entraTenantId=tenant-riche tenantDomain=riche.exemple.invalid
  entraClientId=client-riche entraClientCertificate=certificat-riche fcmServiceAccount=compte-fcm-riche
  membersGroup=membres@riche.exemple.invalid bureauGroup=comite@riche.exemple.invalid
  "admins=chef@riche.exemple.invalid,adjoint@riche.exemple.invalid" sharePointSite=contoso.sharepoint.com:/sites/asso
  "sharePointLibrary=Documents partages" "sharePointRootFolder=Planning/Partage riche" mailSender=envoi@riche.exemple.invalid
  appUrl=https://planning.riche.invalid postgresSkuName=Standard_B2s postgresDatabaseName=base_riche postgresServerName=psql-riche
  webImageName=acressai.azurecr.io/gestion-association:v0.1.64-20261120-093000-abc1234
  'customDomains=[{"name":"planning.riche.invalid","certificateId":"certificat-gere","bindingType":"SniEnabled"}]'
  devEnabled=true devImageName=acressai.azurecr.io/gestion-association:v0.1.65-20261201-101500-def5678
  devAdmins=essayeur@riche.exemple.invalid devMailTo=boite-dev@riche.exemple.invalid "devSharePointRootFolder=Essais/Dev riche")
# Ce que deploy.sh transmet quand .env.azure ne règle rien de facultatif, puis l'identité d'une association
SANS_REGLAGE=(orgName= orgShortName= orgAppName= orgSince= orgWelcome= orgStartEmpty=false orgSourceUrl=
  sharePointUrl= backupSharePointFolder= sharePointPhotosFolder=
  resourcePrefix=asso devDatabaseName=gestion_association_dev
  backupName=
  orgSourceLink=
  accountsCookie=)
# Lien « SharePoint » du menu, dossier des sauvegardes, dossier des photos (ORG_SHAREPOINT_URL,
# ORG_BACKUP_SHAREPOINT_FOLDER, ORG_SHAREPOINT_PHOTOS_FOLDER)
SHAREPOINT_AUTRE=(sharePointUrl=https://cne.exemple.invalid/sites/accueil "backupSharePointFolder=Sauvegardes de l'Étang"
  sharePointPhotosFolder=Médias/Photos)
AUTRE=("orgName=Club nautique de l'Étang" orgShortName=CNE "orgAppName=CNE Agenda" orgSince=1902
  "orgWelcome=Club nautique de l'Étang. Bienvenue à bord !" orgStartEmpty=true orgSourceUrl=https://code.exemple.invalid/cne/agenda
  "${SHAREPOINT_AUTRE[@]}")

evalue() { python3 "$EVALUE" "$@"; }
# Lignes des variables facultatives de l'association (orgEnv) parmi celles d'un conteneur, sur une ligne
FACULTATIVES='^ORG_(NAME|SHORT_NAME|APP_NAME|SINCE|WELCOME|START_EMPTY|SOURCE_URL|SHAREPOINT_URL|BACKUP_SHAREPOINT_FOLDER|SHAREPOINT_PHOTOS_FOLDER)='
# Nom de la sauvegarde (ORG_BACKUP_NAME)
FACULTATIVES="$FACULTATIVES|^ORG_BACKUP_NAME="
# Lien « Code source » d'« À propos » (ORG_SOURCE_LINK)
FACULTATIVES="$FACULTATIVES|^ORG_SOURCE_LINK="
# Nom du cookie des comptes mémorisés (ORG_ACCOUNTS_COOKIE)
FACULTATIVES="$FACULTATIVES|^ORG_ACCOUNTS_COOKIE="
org_de() { grep -E "$FACULTATIVES" "$1" | tr '\n' '|'; }
ATTENDU_AUTRE="ORG_NAME=Club nautique de l'Étang|ORG_SHORT_NAME=CNE|ORG_APP_NAME=CNE Agenda|ORG_SINCE=1902|ORG_WELCOME=Club nautique de l'Étang. Bienvenue à bord !|ORG_START_EMPTY=true|ORG_SOURCE_URL=https://code.exemple.invalid/cne/agenda|"
ATTENDU_SHAREPOINT="ORG_SHAREPOINT_URL=https://cne.exemple.invalid/sites/accueil|ORG_BACKUP_SHAREPOINT_FOLDER=Sauvegardes de l'Étang|ORG_SHAREPOINT_PHOTOS_FOLDER=Médias/Photos|"
ATTENDU_AUTRE="$ATTENDU_AUTRE$ATTENDU_SHAREPOINT"
JETON='toLower(uniqueString(subscription().id, "essai", "francecentral"))'

# ------------------------------------------------------------------------------------------------
echo "— réglages propres à chaque association : obligatoires, sans valeur par défaut"
evalue parametres "$ACTUEL" > "$TMP/parametres-main"
for parametre in entraTenantId tenantDomain membersGroup bureauGroup admins mailSender; do
  SORTIE="$(evalue declare "$ACTUEL" $(printf '%s\n' "${MINIMAL[@]}" | grep -v "^$parametre=") 2>&1)"; CODE=$?
  verifie "main.bicep, $parametre : aucune valeur par défaut, refusé vide, et le modèle ne s'évalue pas sans lui ($CODE)" \
    eval 'grep -qx "$parametre string null null longueur-minimale=1" "$TMP/parametres-main" && [ "$CODE" != "0" ] && sortie_contient "paramètre obligatoire absent : $parametre"'
done
OBLIGATOIRES="$(grep ' null null ' "$TMP/parametres-main" | cut -d' ' -f1 | tr '\n' ' ')"
verifie "les paramètres obligatoires de main.bicep sont ceux-là, le nom de l'environnement et l'inscription Entra ID ($OBLIGATOIRES)" \
  [ "$OBLIGATOIRES" = "admins bureauGroup entraClientCertificate entraClientId entraTenantId environmentName mailSender membersGroup tenantDomain " ]
verifie "valeurs par défaut neutres : base gestion_association, Documents désactivés, année de création vide, dev désactivé" \
  eval 'grep -qx "postgresDatabaseName string \"gestion_association\" null longueur-minimale=0" "$TMP/parametres-main" && grep -qx "sharePointSite string \"\" null longueur-minimale=0" "$TMP/parametres-main" && grep -qx "orgSince string \"\" null longueur-minimale=0" "$TMP/parametres-main" && grep -q "^devEnabled string \"false\" " "$TMP/parametres-main"'
# infra/main.parameters.json (azd) : mêmes paramètres ; les obligatoires y sont lus sans valeur de repli
python3 - "$RACINE/infra/main.parameters.json" "$ACTUEL" > "$TMP/azd" 2>&1 <<'PYTHON'
import json, re, sys
fichier = json.load(open(sys.argv[1], encoding='utf-8'))['parameters']
modele = json.load(open(sys.argv[2], encoding='utf-8'))['parameters']
ecarts = [f'{nom} : absent du modèle' for nom in fichier if nom not in modele]
attendus = {'entraTenantId': 'ORG_ENTRA_TENANT_ID', 'tenantDomain': 'ORG_TENANT_DOMAIN', 'membersGroup': 'ORG_MEMBERS_GROUP',
            'bureauGroup': 'ORG_BUREAU_GROUP', 'admins': 'ORG_ADMINS', 'mailSender': 'ORG_MAIL_SENDER'}
for nom, variable in attendus.items():
    if fichier.get(nom, {}).get('value') != '${' + variable + '}':
        ecarts.append(f'{nom} : attendu ${{{variable}}} sans valeur de repli')
for nom, declaration in modele.items():
    if nom == 'customDomains':
        continue
    if nom not in fichier:
        ecarts.append(f'{nom} : absent de main.parameters.json')
    elif 'defaultValue' in declaration:
        m = re.fullmatch(r'\$\{[A-Z_]+=(.*)\}', fichier[nom]['value'])
        if not m or m.group(1) != declaration['defaultValue']:
            ecarts.append(f'{nom} : valeur de repli différente de celle du Bicep')
print('; '.join(ecarts))
PYTHON
verifie "infra/main.parameters.json (azd) : tous les paramètres, obligatoires sans valeur de repli, les autres avec celle du Bicep$(sed 's/^\(..*\)$/ — écarts : \1/' "$TMP/azd")" \
  [ -z "$(cat "$TMP/azd")" ]

# ------------------------------------------------------------------------------------------------
echo "— variables des conteneurs : celles que lit l'application, sous leur nom ORG_X"
evalue env prod "$ACTUEL" "${RICHE[@]}" "${SANS_REGLAGE[@]}" > "$TMP/env-prod"
evalue env dev "$ACTUEL" "${RICHE[@]}" "${SANS_REGLAGE[@]}" > "$TMP/env-dev"
ATTENDU_PROD="PORT=8080
ORG_ENTRA_TENANT_ID=tenant-riche
ORG_ENTRA_CLIENT_ID=client-riche
ORG_ENTRA_CLIENT_CERTIFICATE=@entra-client-certificate
ORG_TENANT_DOMAIN=riche.exemple.invalid
ORG_MEMBERS_GROUP=membres@riche.exemple.invalid
ORG_BUREAU_GROUP=comite@riche.exemple.invalid
ORG_ADMINS=chef@riche.exemple.invalid,adjoint@riche.exemple.invalid
ORG_SHAREPOINT_SITE=contoso.sharepoint.com:/sites/asso
ORG_SHAREPOINT_LIBRARY=Documents partages
ORG_SHAREPOINT_ROOT_FOLDER=Planning/Partage riche
ORG_MAIL_SENDER=envoi@riche.exemple.invalid
ORG_APP_URL=https://planning.riche.invalid
SPRING_DATASOURCE_URL=<adresse>
SPRING_DATASOURCE_USERNAME=<identité>
SPRING_DATASOURCE_PASSWORD=
ORG_KEY_VAULT_URI=<coffre>
AZURE_CLIENT_ID=<identité>
ORG_FCM_SERVICE_ACCOUNT=@fcm-service-account"
ATTENDU_DEV="PORT=8080
ORG_ENVIRONMENT=dev
ORG_DEV_MAIL_TO=boite-dev@riche.exemple.invalid
ORG_ENTRA_TENANT_ID=tenant-riche
ORG_ENTRA_CLIENT_ID=client-riche
ORG_ENTRA_CLIENT_CERTIFICATE=@entra-client-certificate
ORG_TENANT_DOMAIN=riche.exemple.invalid
ORG_MEMBERS_GROUP=aucun-groupe@dev.invalid
ORG_BUREAU_GROUP=aucun-groupe@dev.invalid
ORG_ADMINS=essayeur@riche.exemple.invalid
ORG_SHAREPOINT_SITE=contoso.sharepoint.com:/sites/asso
ORG_SHAREPOINT_LIBRARY=Documents partages
ORG_SHAREPOINT_ROOT_FOLDER=Essais/Dev riche
ORG_MAIL_SENDER=envoi@riche.exemple.invalid
ORG_APP_URL=
SPRING_DATASOURCE_URL=<adresse>
SPRING_DATASOURCE_USERNAME=<identité>
SPRING_DATASOURCE_PASSWORD=
ORG_KEY_VAULT_URI=<coffre>
ORG_PASSWORD_KEY_SECRET=admin-passwords-key-dev
AZURE_CLIENT_ID=<identité>"
# Ce qui n'est connu que d'Azure (adresse du serveur, identité, coffre) est remplacé par un repère
repere() { sed -E -e 's/^(SPRING_DATASOURCE_URL)=.+/\1=<adresse>/' -e 's/^(SPRING_DATASOURCE_USERNAME|AZURE_CLIENT_ID)=.+/\1=<identité>/' -e 's/^(ORG_KEY_VAULT_URI)=.+/\1=<coffre>/' "$1"; }
[ "$(repere "$TMP/env-prod")" = "$ATTENDU_PROD" ] || diff <(printf '%s\n' "$ATTENDU_PROD") <(repere "$TMP/env-prod") | sed 's/^/      /'
verifie "production : les $(grep -c . "$TMP/env-prod") variables attendues, avec les valeurs transmises (groupe des membres sous ORG_MEMBERS_GROUP)" \
  [ "$(repere "$TMP/env-prod")" = "$ATTENDU_PROD" ]
[ "$(repere "$TMP/env-dev")" = "$ATTENDU_DEV" ] || diff <(printf '%s\n' "$ATTENDU_DEV") <(repere "$TMP/env-dev") | sed 's/^/      /'
verifie "dev : les $(grep -c . "$TMP/env-dev") variables attendues ; garde-fous (ORG_ENVIRONMENT=dev, aucun groupe, boîte du dev, sa clé, ses administrateurs, sans push ni lien)" \
  [ "$(repere "$TMP/env-dev")" = "$ATTENDU_DEV" ]
verifie "production sur la base choisie, dev sur gestion_association_dev, jamais l'inverse" \
  eval 'grep -q "^SPRING_DATASOURCE_URL=.*:5432/base_riche?" "$TMP/env-prod" && grep -q "^SPRING_DATASOURCE_URL=.*:5432/gestion_association_dev?" "$TMP/env-dev"'
APPLICATION="$RACINE/backend/src/main/resources/application.yml"
INCONNUES="$(cat "$TMP/env-prod" "$TMP/env-dev" | cut -d= -f1 | sort -u | while read -r nom; do grep -q "\${$nom[:}]" "$APPLICATION" || printf '%s ' "$nom"; done)"
verifie "chaque variable des deux conteneurs est lue par l'application (application.yml)${INCONNUES:+ — inconnues : $INCONNUES}" \
  eval '[ -s "$APPLICATION" ] && [ -z "$INCONNUES" ]'
evalue env dev "$ACTUEL" "${RICHE[@]/devSharePointRootFolder=Essais\/Dev riche/devSharePointRootFolder=}" > "$TMP/env-dev-sans-dossier"
verifie "dev sans dossier d'essai : Documents désactivés (ORG_SHAREPOINT_SITE vide), même si la production en a un" \
  grep -qx "ORG_SHAREPOINT_SITE=" "$TMP/env-dev-sans-dossier"
evalue declare "$ACTUEL" "${MINIMAL[@]/devEnabled=false/devEnabled=true}" > "$TMP/declarees-main"
evalue ressources "$ACTUEL" "${MINIMAL[@]/devEnabled=false/devEnabled=true}" > "$TMP/minimal.json"
verifie "noms : ca-asso-<jeton>, ca-asso-dev-<jeton>, kv-asso-<jeton>, bases gestion_association et gestion_association_dev" \
  eval 'grep -qx "  Microsoft.App/containerApps ca-asso-$JETON" "$TMP/declarees-main" && grep -qx "    Microsoft.App/containerApps ca-asso-dev-$JETON" "$TMP/declarees-main" && grep -qx "  Microsoft.KeyVault/vaults kv-asso-$JETON" "$TMP/declarees-main" && grep -q "flexibleServers/databases psql-$JETON/gestion_association\$" "$TMP/declarees-main" && grep -q "flexibleServers/databases psql-$JETON/gestion_association_dev\$" "$TMP/declarees-main"'
verifie "conteneurs nommés gestion-association-web, étiquette application=Gestion-Association" \
  eval '[ "$(grep -c "\"name\": \"gestion-association-web\"" "$TMP/minimal.json")" = "2" ] && grep -q "\"application\": \"Gestion-Association\"" "$TMP/minimal.json"'

# ------------------------------------------------------------------------------------------------
echo "— variables facultatives de l'association : posées seulement si elles sont réglées"
verifie "rien de réglé : aucune d'elles sur les conteneurs (l'application garde ses valeurs par défaut)" \
  eval '[ -z "$(org_de "$TMP/env-prod")" ] && [ -z "$(org_de "$TMP/env-dev")" ]'
evalue ressources "$ACTUEL" "${RICHE[@]}" "${SANS_REGLAGE[@]}" > "$TMP/sans.json"
evalue ressources "$ACTUEL" "${RICHE[@]}" > "$TMP/defauts.json"
verifie "   de même quand ces paramètres ne sont pas transmis du tout (valeurs par défaut du Bicep)" cmp -s "$TMP/sans.json" "$TMP/defauts.json"
evalue env prod "$ACTUEL" "${RICHE[@]}" "${AUTRE[@]}" > "$TMP/env-prod-autre"
evalue env dev "$ACTUEL" "${RICHE[@]}" "${AUTRE[@]}" > "$TMP/env-dev-autre"
verifie "identité d'une association, lien SharePoint, dossiers des sauvegardes et des photos — production : les dix variables" [ "$(org_de "$TMP/env-prod-autre")" = "$ATTENDU_AUTRE" ]
verifie "dev : les mêmes" [ "$(org_de "$TMP/env-dev-autre")" = "$ATTENDU_AUTRE" ]
verifie "les autres variables des deux conteneurs sont inchangées" \
  eval 'cmp -s "$TMP/env-prod" <(grep -Ev "$FACULTATIVES" "$TMP/env-prod-autre") && cmp -s "$TMP/env-dev" <(grep -Ev "$FACULTATIVES" "$TMP/env-dev-autre")'
evalue ressources "$ACTUEL" "${RICHE[@]}" "${AUTRE[@]}" > "$TMP/autre.json"
verifie "hors de ces variables, le modèle entier est le même (20 lignes ajoutées = 10 variables × 2 conteneurs)" \
  eval '[ "$(diff "$TMP/sans.json" "$TMP/autre.json" | grep -c "^<")" = "0" ] && [ "$(diff "$TMP/sans.json" "$TMP/autre.json" | grep -c "\"name\": \"ORG_")" = "20" ]'
evalue env prod "$ACTUEL" "${RICHE[@]}" "${SHAREPOINT_AUTRE[@]}" > "$TMP/env-prod-sharepoint"
evalue env dev "$ACTUEL" "${RICHE[@]}" "${SHAREPOINT_AUTRE[@]}" > "$TMP/env-dev-sharepoint"
verifie "lien SharePoint, dossier des sauvegardes et dossier des photos seuls : ces trois variables s'ajoutent aux deux conteneurs" \
  eval '[ "$(org_de "$TMP/env-prod-sharepoint")" = "$ATTENDU_SHAREPOINT" ] && [ "$(org_de "$TMP/env-dev-sharepoint")" = "$ATTENDU_SHAREPOINT" ]'
verifie "   les autres variables des deux conteneurs sont inchangées" \
  eval 'cmp -s "$TMP/env-prod" <(grep -Ev "$FACULTATIVES" "$TMP/env-prod-sharepoint") && cmp -s "$TMP/env-dev" <(grep -Ev "$FACULTATIVES" "$TMP/env-dev-sharepoint")'
evalue ressources "$ACTUEL" "${RICHE[@]}" "${SHAREPOINT_AUTRE[@]}" > "$TMP/sharepoint.json"
verifie "   hors de ces variables, le modèle entier est le même (6 lignes ajoutées = 3 variables × 2 conteneurs)" \
  eval '[ "$(diff "$TMP/sans.json" "$TMP/sharepoint.json" | grep -c "^<")" = "0" ] && [ "$(diff "$TMP/sans.json" "$TMP/sharepoint.json" | grep -c "\"name\": \"ORG_")" = "6" ]'
evalue env prod "$ACTUEL" "${MINIMAL[@]}" backupSharePointFolder=Sauvegardes > "$TMP/env-une"
verifie "un seul des trois (ORG_BACKUP_SHAREPOINT_FOLDER=Sauvegardes) : une seule variable ajoutée" [ "$(org_de "$TMP/env-une")" = "ORG_BACKUP_SHAREPOINT_FOLDER=Sauvegardes|" ]
evalue env prod "$ACTUEL" "${MINIMAL[@]}" orgSince=1902 > "$TMP/env-une"
verifie "un seul réglage (ORG_SINCE=1902) : une seule variable ajoutée ; ORG_SINCE vide : aucune (année non affichée)" \
  eval '[ "$(org_de "$TMP/env-une")" = "ORG_SINCE=1902|" ] && [ -z "$(evalue env prod "$ACTUEL" "${MINIMAL[@]}" orgSince= | grep -E "$FACULTATIVES")" ]'
evalue env prod "$ACTUEL" "${MINIMAL[@]}" orgStartEmpty=true > "$TMP/env-une"
verifie "ORG_START_EMPTY=true : transmise ; false : la variable n'est pas posée (valeur par défaut de l'application)" \
  eval '[ "$(org_de "$TMP/env-une")" = "ORG_START_EMPTY=true|" ] && [ -z "$(evalue env prod "$ACTUEL" "${MINIMAL[@]}" orgStartEmpty=false | grep -E "$FACULTATIVES")" ]'
SORTIE="$(evalue env prod "$ACTUEL" "${MINIMAL[@]}" orgStartEmpty=oui 2>&1)"; CODE=$?
verifie "ORG_START_EMPTY autre que true ou false : refusée par le modèle ($CODE)" eval '[ "$CODE" != "0" ] && sortie_contient "orgStartEmpty"'

# ------------------------------------------------------------------------------------------------
echo "— infra/dev-only.bicep (deploy.sh --infra-dev) : le dev seul, tel que le demande main.bicep"
DEV_SEUL="$TMP/modeles/dev-only.json"
[ -s "$DEV_SEUL" ] || bilan
# Paramètres de dev-only.bicep : chacun existe dans main.bicep avec le même type, la même valeur par défaut et les
# mêmes valeurs admises
evalue parametres "$DEV_SEUL" > "$TMP/parametres-dev"
ECARTS="$(grep -vxFf "$TMP/parametres-main" "$TMP/parametres-dev" | tr '\n' ';')"
verifie "ses $(grep -c . "$TMP/parametres-dev") paramètres sont ceux de main.bicep : même type, même valeur par défaut${ECARTS:+ — écarts : $ECARTS}" \
  eval '[ -s "$TMP/parametres-dev" ] && [ -z "$ECARTS" ]'
NOMS_DEV="$(cut -d' ' -f1 "$TMP/parametres-dev" | tr '\n' ' ')"
# Ressources partagées, référencées par « existing » : même symbole, même type, même version d'API et même expression
# de nom, mot pour mot, que la ressource déclarée par resources.bicep ; le jeton et les étiquettes sont ceux de main.bicep
python3 - "$RACINE/infra/dev-only.bicep" "$RACINE/infra/resources.bicep" "$RACINE/infra/main.bicep" > "$TMP/existantes" 2>&1 <<'PYTHON'
import re, sys
seul, complet, principal = (open(chemin, encoding='utf-8').read() for chemin in sys.argv[1:4])
RESSOURCE = re.compile(r"^resource (\w+) '([^']+)' (existing )?= (?:if \([^)]*\) )?\{\n(?:  parent: (\w+)\n)?  name: (.+)$", re.M)
declarees = {m.group(1): m.groups() for m in RESSOURCE.finditer(complet)}
existantes, ecarts = [], []
for symbole, genre, existante, parent, nom in RESSOURCE.findall(seul):
    if not existante:
        continue
    existantes.append(symbole)
    reference = declarees.get(symbole)
    if reference is None:
        ecarts.append(f'{symbole} : aucune ressource de ce nom dans resources.bicep')
    elif (reference[1], reference[4]) != (genre, nom) or reference[2]:
        ecarts.append(f'{symbole} : {genre} {nom} ≠ resources.bicep : {reference[1]} {reference[4]}')
def variable(texte, nom):
    m = re.search(rf'^var {nom} = (.+?)(?=^\S|\Z)', texte, re.M | re.S)
    return m.group(1).strip() if m else None
for nom in ('resourceToken', 'tags'):
    if variable(seul, nom) is None or variable(seul, nom) != variable(principal, nom):
        ecarts.append(f'variable {nom} : différente de celle de main.bicep')
# Préfixe des noms et base de dev : paramètres déclarés comme dans resources.bicep (type, valeur par défaut, longueurs)
def parametre(texte, nom):
    m = re.search(rf'^((?:@.*\n)*)(param {nom} .*)$', texte, re.M)
    return None if m is None else [l for l in m.group(1).splitlines() if not l.startswith('@description(')] + [m.group(2)]
for nom in ('resourcePrefix', 'devDatabaseName'):
    if parametre(seul, nom) is None or parametre(seul, nom) != parametre(complet, nom):
        ecarts.append(f'paramètre {nom} : déclaration différente de celle de resources.bicep')
print(' '.join(sorted(existantes)))
print('; '.join(ecarts))
PYTHON
verifie "ses ressources partagées sont référencées (existing) sous le symbole, le type, la version et l'expression de nom de resources.bicep ; jeton et étiquettes de main.bicep" \
  eval '[ "$(sed -n 1p "$TMP/existantes")" = "acr containerAppsEnv keyVault postgres userIdentity" ] && [ -z "$(sed -n 2p "$TMP/existantes")" ]'
[ -z "$(sed -n 2p "$TMP/existantes")" ] || sed -n 2p "$TMP/existantes" | sed 's/^/   écarts : /'
verifie "   hors de ces cinq références, il ne contient que la base de dev et le module dev-app.bicep" \
  eval '[ "$(grep -E "^(resource|module) " "$RACINE/infra/dev-only.bicep" | grep -v " existing = " | sed "s/ = .*//" | tr "\n" ";")" = "resource postgresDatabaseDev '"'"'Microsoft.DBforPostgreSQL/flexibleServers/databases@2024-08-01'"'"';module devApp '"'"'dev-app.bicep'"'"';" ]'
# pour_dev <paramètres de main.bicep…> : ceux que dev-only.bicep connaît, dans DEV_PARAMS
pour_dev() {
  DEV_PARAMS=()
  local affectation
  for affectation in "$@"; do
    case " $NOMS_DEV" in *" ${affectation%%=*} "*) DEV_PARAMS+=("$affectation") ;; esac
  done
}
pour_dev "${MINIMAL[@]}"
evalue declare "$DEV_SEUL" "${DEV_PARAMS[@]}" > "$TMP/declarees" 2> "$TMP/erreurs" || cat "$TMP/erreurs"
ATTENDUES="Microsoft.DBforPostgreSQL/flexibleServers/databases psql-$JETON/gestion_association_dev
Microsoft.Resources/deployments dev-app-seule
  Microsoft.App/containerApps ca-asso-dev-$JETON
  Microsoft.App/containerApps/authConfigs ca-asso-dev-$JETON/current"
[ "$(cat "$TMP/declarees")" = "$ATTENDUES" ] || { echo "   ressources déclarées :"; sed 's/^/      /' "$TMP/declarees"; }
verifie "ne déclare que la base de dev, l'application de dev et son authentification : rien de la production ni du partagé" \
  [ "$(cat "$TMP/declarees")" = "$ATTENDUES" ]
verifie "   aucun rôle, pare-feu, administrateur PostgreSQL, serveur, registre, coffre, identité ni environnement déclaré ; portée « groupe de ressources »" \
  eval '! grep -Eq "\"type\": \"Microsoft\.(Authorization|ManagedIdentity|ContainerRegistry|KeyVault|OperationalInsights|App/managedEnvironments|DBforPostgreSQL/flexibleServers(/firewallRules|/administrators)?)[/\"]" <(grep -v "flexibleServers/databases\"" "$DEV_SEUL") && grep -q "deploymentTemplate.json#" "$DEV_SEUL" && ! grep -q "subscriptionDeploymentTemplate" "$DEV_SEUL"'
verifie "   (contrôle : main.bicep, lui, déclare l'application de production, les rôles et le serveur — $(grep -c . "$TMP/declarees-main") ressources)" \
  eval 'grep -q "Microsoft.App/containerApps ca-asso-$JETON\$" "$TMP/declarees-main" && grep -q "roleAssignments" "$TMP/declarees-main" && grep -q "flexibleServers psql-" "$TMP/declarees-main"'
# Le dev demandé par les deux gabarits : base, application (identité, registre, environnement, serveur PostgreSQL,
# coffre, image, variables du conteneur, secrets) et sorties du module
meme_dev() { # meme_dev <libellé> <paramètres de main.bicep, dev activé…>
  local libelle="$1"; shift
  pour_dev "$@"
  evalue dev "$ACTUEL" "$@" > "$TMP/dev-main.json" 2> "$TMP/erreurs" || cat "$TMP/erreurs"
  evalue dev "$DEV_SEUL" "${DEV_PARAMS[@]}" > "$TMP/dev-seul.json" 2> "$TMP/erreurs" || cat "$TMP/erreurs"
  if ! diff -u "$TMP/dev-main.json" "$TMP/dev-seul.json" > "$TMP/diff"; then
    echo "   différences (main.bicep → dev-only.bicep) :"; grep '^[-+]' "$TMP/diff" | head -n 40 | cut -c1-200 | sed 's/^/      /'
  fi
  verifie "$libelle : même base et même application de dev que main.bicep ($(grep -c '"name": "[A-Z0-9_]*",\?$' "$TMP/dev-seul.json") variables du conteneur)" \
    eval 'grep -q "\"applications\"" "$TMP/dev-main.json" && grep -q "\"bases\"" "$TMP/dev-main.json" && cmp -s "$TMP/dev-main.json" "$TMP/dev-seul.json"'
}
meme_dev "valeurs par défaut" "${MINIMAL[@]/devEnabled=false/devEnabled=true}"
meme_dev "fichier riche (serveur PostgreSQL choisi, autre région, dossier d'essai, image du dev)" "${RICHE[@]}" "${SANS_REGLAGE[@]}"
meme_dev "fichier riche et réglages d'une autre association" "${RICHE[@]}" "${AUTRE[@]}"
verifie "   le serveur PostgreSQL choisi (ORG_POSTGRES_SERVER_NAME) est bien celui du dev" \
  eval 'grep -q "\"name\": \"psql-riche/gestion_association_dev\"" "$TMP/dev-seul.json" && grep -q "flexibleServers\\\\\", \\\\\"psql-riche\\\\\")" "$TMP/dev-seul.json"'
pour_dev "${RICHE[@]}" "${AUTRE[@]}"
evalue env dev "$DEV_SEUL" "${DEV_PARAMS[@]}" > "$TMP/env-dev-seul"
verifie "   garde-fous du dev en place (ORG_ENVIRONMENT=dev, aucun groupe, boîte du dev, sa clé, sa base) et variables facultatives de l'association" \
  eval 'cmp -s "$TMP/env-dev-autre" "$TMP/env-dev-seul" && grep -qx "ORG_ENVIRONMENT=dev" "$TMP/env-dev-seul" && grep -qx "ORG_MEMBERS_GROUP=aucun-groupe@dev.invalid" "$TMP/env-dev-seul" && grep -qx "ORG_PASSWORD_KEY_SECRET=admin-passwords-key-dev" "$TMP/env-dev-seul" && grep -q "^SPRING_DATASOURCE_URL=.*:5432/gestion_association_dev?" "$TMP/env-dev-seul"'
for parametre in entraTenantId tenantDomain admins mailSender; do
  verifie "   $parametre : obligatoire ici aussi (aucune valeur par défaut, refusé vide)" \
    grep -qx "$parametre string null null longueur-minimale=1" "$TMP/parametres-dev"
done
# Texte de l'expression orgEnv : le même dans les deux gabarits (toutes les combinaisons de réglages, pas seulement
# celles essayées ci-dessus)
verifie "   l'expression des variables facultatives (orgEnv) est la même, mot pour mot, que celle de resources.bicep" \
  python3 -c 'import json, sys
seul = json.load(open(sys.argv[1]))["variables"]["orgEnv"]
complet = [r for r in json.load(open(sys.argv[2]))["resources"] if r.get("name") == "resources"][0]["properties"]["template"]["variables"]["orgEnv"]
sys.exit(0 if seul == complet and "ORG_SOURCE_URL" in seul and "ORG_SHAREPOINT_PHOTOS_FOLDER" in seul else 1)' "$DEV_SEUL" "$ACTUEL"

# ------------------------------------------------------------------------------------------------
echo "— préfixe des ressources et base de dev réglables"
AVEC_DEV=("${MINIMAL[@]/devEnabled=false/devEnabled=true}")
pour_dev "${AVEC_DEV[@]}"
evalue ressources "$DEV_SEUL" "${DEV_PARAMS[@]}" > "$TMP/minimal-seul.json"
evalue env prod "$ACTUEL" "${AVEC_DEV[@]}" > "$TMP/env-prod-minimal"
evalue env dev "$ACTUEL" "${AVEC_DEV[@]}" > "$TMP/env-dev-minimal"
evalue env dev "$DEV_SEUL" "${DEV_PARAMS[@]}" > "$TMP/env-dev-minimal-seul"
# reglable <gabarit> <modèle> <modèle évalué sans réglage> <variables du dev sans réglage> <paramètres…>
reglable() {
  local gabarit="$1" modele="$2" reference="$3" env_dev="$4"; shift 4
  evalue ressources "$modele" "$@" resourcePrefix=xyz > "$TMP/prefixe.json" 2> "$TMP/erreurs" || cat "$TMP/erreurs"
  evalue declare "$modele" "$@" resourcePrefix=xyz > "$TMP/prefixe-declarees" 2> /dev/null
  verifie "$gabarit, resourcePrefix=xyz : hors de « -xyz- » à la place de « -asso- », le modèle entier est le même ; plus aucun nom en « -asso- »" \
    eval '[ -s "$reference" ] && [ -s "$TMP/prefixe.json" ] && cmp -s "$reference" <(sed "s/-xyz-/-asso-/g" "$TMP/prefixe.json") && ! grep -q -- "-asso-" "$TMP/prefixe.json"'
  evalue ressources "$modele" "$@" devDatabaseName=autre_dev > "$TMP/base.json" 2> "$TMP/erreurs" || cat "$TMP/erreurs"
  evalue declare "$modele" "$@" devDatabaseName=autre_dev > "$TMP/base-declarees" 2> /dev/null
  evalue env dev "$modele" "$@" devDatabaseName=autre_dev > "$TMP/base-env-dev" 2> /dev/null
  verifie "$gabarit, devDatabaseName=autre_dev : hors de ce nom, le modèle entier est le même ; base de dev psql-<jeton>/autre_dev" \
    eval '[ -s "$TMP/base.json" ] && cmp -s "$reference" <(sed "s/autre_dev/gestion_association_dev/g" "$TMP/base.json") && grep -q "flexibleServers/databases psql-$JETON/autre_dev\$" "$TMP/base-declarees" && ! grep -q "gestion_association_dev" "$TMP/base.json"'
  verifie "   variables du conteneur de dev : seule SPRING_DATASOURCE_URL change (…:5432/autre_dev)" \
    eval '[ "$(diff "$env_dev" "$TMP/base-env-dev" | grep "^[<>]" | cut -d= -f1 | tr "\n" " ")" = "< SPRING_DATASOURCE_URL > SPRING_DATASOURCE_URL " ] && grep -q "^SPRING_DATASOURCE_URL=.*:5432/autre_dev?" "$TMP/base-env-dev"'
}
reglable main.bicep "$ACTUEL" "$TMP/minimal.json" "$TMP/env-dev-minimal" "${AVEC_DEV[@]}"
verifie "   noms : ca-xyz-<jeton>, ca-xyz-dev-<jeton>, kv-xyz-<jeton>" \
  eval 'evalue declare "$ACTUEL" "${AVEC_DEV[@]}" resourcePrefix=xyz > "$TMP/prefixe-declarees" 2> /dev/null; grep -qx "  Microsoft.App/containerApps ca-xyz-$JETON" "$TMP/prefixe-declarees" && grep -qx "    Microsoft.App/containerApps ca-xyz-dev-$JETON" "$TMP/prefixe-declarees" && grep -qx "  Microsoft.KeyVault/vaults kv-xyz-$JETON" "$TMP/prefixe-declarees"'
evalue ressources "$ACTUEL" "${AVEC_DEV[@]}" devDatabaseName=autre_dev > "$TMP/base.json" 2> /dev/null
evalue env prod "$ACTUEL" "${AVEC_DEV[@]}" devDatabaseName=autre_dev > "$TMP/base-env-prod" 2> /dev/null
verifie "   devDatabaseName=autre_dev : la production (variables du conteneur, base gestion_association) n'est pas touchée ; sortie devDatabaseName=autre_dev du module (POSTGRES_DATABASE_DEV)" \
  eval '[ -s "$TMP/base-env-prod" ] && cmp -s "$TMP/env-prod-minimal" "$TMP/base-env-prod" && grep -q "^SPRING_DATASOURCE_URL=.*:5432/gestion_association?" "$TMP/base-env-prod" && grep -q "^ *\"devDatabaseName\": \"autre_dev\"" "$TMP/base.json"'
reglable dev-only.bicep "$DEV_SEUL" "$TMP/minimal-seul.json" "$TMP/env-dev-minimal-seul" "${DEV_PARAMS[@]}"
verifie "   noms : ca-xyz-dev-<jeton> déclarée, coffre kv-xyz-<jeton> référencé ; sortie POSTGRES_DATABASE_DEV=autre_dev" \
  eval 'evalue declare "$DEV_SEUL" "${DEV_PARAMS[@]}" resourcePrefix=xyz > "$TMP/prefixe-declarees" 2> /dev/null; grep -qx "  Microsoft.App/containerApps ca-xyz-dev-$JETON" "$TMP/prefixe-declarees" && grep -q "^ *\"AZURE_KEY_VAULT_NAME\": \"kv-xyz-" "$TMP/prefixe.json" && grep -q "\"POSTGRES_DATABASE_DEV\": \"autre_dev\"" "$TMP/base.json"'
meme_dev "préfixe xyz" "${AVEC_DEV[@]}" resourcePrefix=xyz
# Bornes du préfixe : lues dans la déclaration des modèles compilés (Azure refuse le déploiement hors de ces bornes ;
# le refus par deploy.sh, avant tout appel, est vérifié par deploy-modes.sh)
for gabarit in main dev-only; do
  verifie "$gabarit.bicep, déclaration : resourcePrefix de 1 à 7 caractères, « asso » par défaut ; devDatabaseName « gestion_association_dev » par défaut" \
    python3 -c 'import json, sys
p = json.load(open(sys.argv[1], encoding="utf-8"))["parameters"]
prefixe, base = p.get("resourcePrefix", {}), p.get("devDatabaseName", {})
sys.exit(0 if prefixe.get("type") == "string" and prefixe.get("minLength") == 1 and prefixe.get("maxLength") == 7
         and prefixe.get("defaultValue") == "asso" and base.get("defaultValue") == "gestion_association_dev" else 1)' "$TMP/modeles/$gabarit.json"
done

# ------------------------------------------------------------------------------------------------
echo "— nom de la sauvegarde réglable (ORG_BACKUP_NAME)"
evalue env prod "$ACTUEL" "${AVEC_DEV[@]}" backupName=club-nautique > "$TMP/env-prod-nom" 2> "$TMP/erreurs" || cat "$TMP/erreurs"
evalue env dev "$ACTUEL" "${AVEC_DEV[@]}" backupName=club-nautique > "$TMP/env-dev-nom" 2> /dev/null
verifie "main.bicep, backupName=club-nautique : ORG_BACKUP_NAME=club-nautique sur le conteneur de production et sur celui de dev, et elle seule" \
  eval '[ "$(org_de "$TMP/env-prod-nom")" = "ORG_BACKUP_NAME=club-nautique|" ] && [ "$(org_de "$TMP/env-dev-nom")" = "ORG_BACKUP_NAME=club-nautique|" ]'
verifie "   les autres variables des deux conteneurs sont inchangées" \
  eval '[ -s "$TMP/env-prod-minimal" ] && cmp -s "$TMP/env-prod-minimal" <(grep -v "^ORG_BACKUP_NAME=" "$TMP/env-prod-nom") && cmp -s "$TMP/env-dev-minimal" <(grep -v "^ORG_BACKUP_NAME=" "$TMP/env-dev-nom")'
evalue ressources "$ACTUEL" "${AVEC_DEV[@]}" backupName=club-nautique > "$TMP/nom.json" 2> /dev/null
verifie "   hors de cette variable, le modèle entier est le même (2 lignes ajoutées = 1 variable × 2 conteneurs)" \
  eval '[ -s "$TMP/nom.json" ] && [ "$(diff "$TMP/minimal.json" "$TMP/nom.json" | grep -c "^<")" = "0" ] && [ "$(diff "$TMP/minimal.json" "$TMP/nom.json" | grep -c "\"name\": \"ORG_")" = "2" ] && [ "$(diff "$TMP/minimal.json" "$TMP/nom.json" | grep -c "\"name\": \"ORG_BACKUP_NAME\"")" = "2" ]'
verifie "   non réglé (backupName= ou paramètre absent) : la variable n'est pas posée, l'application garde son nom par défaut" \
  eval '[ -z "$(evalue env prod "$ACTUEL" "${AVEC_DEV[@]}" backupName= | grep "^ORG_BACKUP_NAME=")" ] && [ -z "$(evalue env dev "$ACTUEL" "${AVEC_DEV[@]}" backupName= | grep "^ORG_BACKUP_NAME=")" ] && ! grep -q "^ORG_BACKUP_NAME=" "$TMP/env-prod-minimal" "$TMP/env-dev-minimal" "$TMP/env-dev-minimal-seul"'
pour_dev "${AVEC_DEV[@]}" backupName=club-nautique
evalue env dev "$DEV_SEUL" "${DEV_PARAMS[@]}" > "$TMP/env-dev-nom-seul" 2> "$TMP/erreurs" || cat "$TMP/erreurs"
verifie "dev-only.bicep, backupName=club-nautique : ORG_BACKUP_NAME=club-nautique sur le conteneur de dev, et elle seule ; autres variables inchangées" \
  eval '[ "$(org_de "$TMP/env-dev-nom-seul")" = "ORG_BACKUP_NAME=club-nautique|" ] && [ -s "$TMP/env-dev-minimal-seul" ] && cmp -s "$TMP/env-dev-minimal-seul" <(grep -v "^ORG_BACKUP_NAME=" "$TMP/env-dev-nom-seul")'
meme_dev "nom de sauvegarde club-nautique" "${AVEC_DEV[@]}" backupName=club-nautique
for gabarit in main resources dev-only; do
  verifie "$gabarit.bicep, déclaration : backupName, chaîne vide par défaut" \
    python3 -c 'import json, sys
nom = json.load(open(sys.argv[1], encoding="utf-8"))["parameters"].get("backupName", {})
sys.exit(0 if nom.get("type") == "string" and nom.get("defaultValue") == "" else 1)' "$TMP/modeles/$gabarit.json"
done

# ------------------------------------------------------------------------------------------------
echo "— lien « Code source » d'« À propos » masquable (ORG_SOURCE_LINK)"
evalue env prod "$ACTUEL" "${AVEC_DEV[@]}" orgSourceLink=false > "$TMP/env-prod-lien" 2> "$TMP/erreurs" || cat "$TMP/erreurs"
evalue env dev "$ACTUEL" "${AVEC_DEV[@]}" orgSourceLink=false > "$TMP/env-dev-lien" 2> /dev/null
verifie "main.bicep, orgSourceLink=false : ORG_SOURCE_LINK=false sur le conteneur de production et sur celui de dev, et elle seule" \
  eval '[ "$(org_de "$TMP/env-prod-lien")" = "ORG_SOURCE_LINK=false|" ] && [ "$(org_de "$TMP/env-dev-lien")" = "ORG_SOURCE_LINK=false|" ]'
verifie "   les autres variables des deux conteneurs sont inchangées" \
  eval '[ -s "$TMP/env-prod-minimal" ] && cmp -s "$TMP/env-prod-minimal" <(grep -v "^ORG_SOURCE_LINK=" "$TMP/env-prod-lien") && cmp -s "$TMP/env-dev-minimal" <(grep -v "^ORG_SOURCE_LINK=" "$TMP/env-dev-lien")'
evalue ressources "$ACTUEL" "${AVEC_DEV[@]}" orgSourceLink=false > "$TMP/lien.json" 2> /dev/null
verifie "   hors de cette variable, le modèle entier est le même (2 lignes ajoutées = 1 variable × 2 conteneurs)" \
  eval '[ -s "$TMP/lien.json" ] && [ "$(diff "$TMP/minimal.json" "$TMP/lien.json" | grep -c "^<")" = "0" ] && [ "$(diff "$TMP/minimal.json" "$TMP/lien.json" | grep -c "\"name\": \"ORG_")" = "2" ] && [ "$(diff "$TMP/minimal.json" "$TMP/lien.json" | grep -c "\"name\": \"ORG_SOURCE_LINK\"")" = "2" ]'
verifie "   non réglé (orgSourceLink= ou paramètre absent) : la variable n'est pas posée, l'application affiche le lien" \
  eval '[ -z "$(evalue env prod "$ACTUEL" "${AVEC_DEV[@]}" orgSourceLink= | grep "^ORG_SOURCE_LINK=")" ] && [ -z "$(evalue env dev "$ACTUEL" "${AVEC_DEV[@]}" orgSourceLink= | grep "^ORG_SOURCE_LINK=")" ] && ! grep -q "^ORG_SOURCE_LINK=" "$TMP/env-prod-minimal" "$TMP/env-dev-minimal" "$TMP/env-dev-minimal-seul"'
evalue env prod "$ACTUEL" "${AVEC_DEV[@]}" orgSourceLink=true > "$TMP/env-une" 2> /dev/null
verifie "   orgSourceLink=true (réglé à sa valeur par défaut) : ORG_SOURCE_LINK=true posée" [ "$(org_de "$TMP/env-une")" = "ORG_SOURCE_LINK=true|" ]
pour_dev "${AVEC_DEV[@]}" orgSourceLink=false
evalue env dev "$DEV_SEUL" "${DEV_PARAMS[@]}" > "$TMP/env-dev-lien-seul" 2> "$TMP/erreurs" || cat "$TMP/erreurs"
verifie "dev-only.bicep, orgSourceLink=false : ORG_SOURCE_LINK=false sur le conteneur de dev, et elle seule ; autres variables inchangées" \
  eval '[ "$(org_de "$TMP/env-dev-lien-seul")" = "ORG_SOURCE_LINK=false|" ] && [ -s "$TMP/env-dev-minimal-seul" ] && cmp -s "$TMP/env-dev-minimal-seul" <(grep -v "^ORG_SOURCE_LINK=" "$TMP/env-dev-lien-seul")'
meme_dev "lien « Code source » masqué" "${AVEC_DEV[@]}" orgSourceLink=false
for gabarit in main resources dev-only; do
  verifie "$gabarit.bicep, déclaration : orgSourceLink, chaîne vide par défaut, valeurs admises « », true, false" \
    python3 -c 'import json, sys
lien = json.load(open(sys.argv[1], encoding="utf-8"))["parameters"].get("orgSourceLink", {})
sys.exit(0 if lien.get("type") == "string" and lien.get("defaultValue") == "" and lien.get("allowedValues") == ["", "true", "false"] else 1)' "$TMP/modeles/$gabarit.json"
done
SORTIE="$(evalue env prod "$ACTUEL" "${AVEC_DEV[@]}" orgSourceLink=non 2>&1)"; CODE=$?
verifie "main.bicep, orgSourceLink=non : refusée par le modèle ($CODE)" eval '[ "$CODE" != "0" ] && sortie_contient "orgSourceLink"'
pour_dev "${AVEC_DEV[@]}" orgSourceLink=non
SORTIE="$(evalue env dev "$DEV_SEUL" "${DEV_PARAMS[@]}" 2>&1)"; CODE=$?
verifie "dev-only.bicep, orgSourceLink=non : refusée par le modèle ($CODE)" eval '[ "$CODE" != "0" ] && sortie_contient "orgSourceLink"'

# ------------------------------------------------------------------------------------------------
echo "— nom du cookie des comptes mémorisés réglable (ORG_ACCOUNTS_COOKIE)"
evalue env prod "$ACTUEL" "${AVEC_DEV[@]}" accountsCookie=COMPTES_CLUB > "$TMP/env-prod-cookie" 2> "$TMP/erreurs" || cat "$TMP/erreurs"
evalue env dev "$ACTUEL" "${AVEC_DEV[@]}" accountsCookie=COMPTES_CLUB > "$TMP/env-dev-cookie" 2> /dev/null
verifie "main.bicep, accountsCookie=COMPTES_CLUB : ORG_ACCOUNTS_COOKIE=COMPTES_CLUB sur le conteneur de production et sur celui de dev, et elle seule" \
  eval '[ "$(org_de "$TMP/env-prod-cookie")" = "ORG_ACCOUNTS_COOKIE=COMPTES_CLUB|" ] && [ "$(org_de "$TMP/env-dev-cookie")" = "ORG_ACCOUNTS_COOKIE=COMPTES_CLUB|" ]'
verifie "   les autres variables des deux conteneurs sont inchangées" \
  eval '[ -s "$TMP/env-prod-minimal" ] && cmp -s "$TMP/env-prod-minimal" <(grep -v "^ORG_ACCOUNTS_COOKIE=" "$TMP/env-prod-cookie") && cmp -s "$TMP/env-dev-minimal" <(grep -v "^ORG_ACCOUNTS_COOKIE=" "$TMP/env-dev-cookie")'
evalue ressources "$ACTUEL" "${AVEC_DEV[@]}" accountsCookie=COMPTES_CLUB > "$TMP/cookie.json" 2> /dev/null
verifie "   hors de cette variable, le modèle entier est le même (2 lignes ajoutées = 1 variable × 2 conteneurs)" \
  eval '[ -s "$TMP/cookie.json" ] && [ "$(diff "$TMP/minimal.json" "$TMP/cookie.json" | grep -c "^<")" = "0" ] && [ "$(diff "$TMP/minimal.json" "$TMP/cookie.json" | grep -c "\"name\": \"ORG_")" = "2" ] && [ "$(diff "$TMP/minimal.json" "$TMP/cookie.json" | grep -c "\"name\": \"ORG_ACCOUNTS_COOKIE\"")" = "2" ]'
verifie "   non réglé (accountsCookie= ou paramètre absent) : la variable n'est pas posée, l'application garde son nom par défaut" \
  eval '[ -z "$(evalue env prod "$ACTUEL" "${AVEC_DEV[@]}" accountsCookie= | grep "^ORG_ACCOUNTS_COOKIE=")" ] && [ -z "$(evalue env dev "$ACTUEL" "${AVEC_DEV[@]}" accountsCookie= | grep "^ORG_ACCOUNTS_COOKIE=")" ] && ! grep -q "^ORG_ACCOUNTS_COOKIE=" "$TMP/env-prod-minimal" "$TMP/env-dev-minimal" "$TMP/env-dev-minimal-seul"'
pour_dev "${AVEC_DEV[@]}" accountsCookie=COMPTES_CLUB
evalue env dev "$DEV_SEUL" "${DEV_PARAMS[@]}" > "$TMP/env-dev-cookie-seul" 2> "$TMP/erreurs" || cat "$TMP/erreurs"
verifie "dev-only.bicep, accountsCookie=COMPTES_CLUB : ORG_ACCOUNTS_COOKIE=COMPTES_CLUB sur le conteneur de dev, et elle seule ; autres variables inchangées" \
  eval '[ "$(org_de "$TMP/env-dev-cookie-seul")" = "ORG_ACCOUNTS_COOKIE=COMPTES_CLUB|" ] && [ -s "$TMP/env-dev-minimal-seul" ] && cmp -s "$TMP/env-dev-minimal-seul" <(grep -v "^ORG_ACCOUNTS_COOKIE=" "$TMP/env-dev-cookie-seul")'
meme_dev "nom de cookie COMPTES_CLUB" "${AVEC_DEV[@]}" accountsCookie=COMPTES_CLUB
for gabarit in main resources dev-only; do
  verifie "$gabarit.bicep, déclaration : accountsCookie, chaîne vide par défaut" \
    python3 -c 'import json, sys
nom = json.load(open(sys.argv[1], encoding="utf-8"))["parameters"].get("accountsCookie", {})
sys.exit(0 if nom.get("type") == "string" and nom.get("defaultValue") == "" else 1)' "$TMP/modeles/$gabarit.json"
done

bilan
