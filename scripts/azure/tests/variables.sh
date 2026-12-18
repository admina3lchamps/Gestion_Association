#!/usr/bin/env bash
# Variables de déploiement (.env.azure) : réglages obligatoires, transmission à Bicep, enregistrement.
# Lancement : bash scripts/azure/tests/variables.sh (faux « az » et faux « azd » : aucun appel à Azure).
#
# 1. RÉGLAGES OBLIGATOIRES. ORG_ENTRA_TENANT_ID, ORG_TENANT_DOMAIN, ORG_MEMBERS_GROUP, ORG_BUREAU_GROUP, ORG_ADMINS et
#    ORG_MAIL_SENDER sont propres à chaque association et n'ont aucune valeur par défaut. Absent ou vide, chacun fait
#    refuser la commande AVANT tout appel à Azure (journal du faux « az » vide), avec un message qui le nomme :
#    deploy.sh sans option, deploy.sh --infra, entra-app.sh, entra-app.sh --azd (deploy.sh --infra-dev : infra-dev.sh).
#    .env.azure.example recopié sans être complété est donc refusé ; complété des six réglages, il se déploie.
#    Les commandes qui ne provisionnent pas (--dev, --promote, rollback.sh) ne les demandent pas.
# 2. TRANSMISSION. Chaque variable de .env.azure.example est connue de ce test, et chacune de celles qui règlent
#    l'infrastructure arrive à Bicep dans le paramètre attendu, en un seul argument (fichier « riche » : toutes les
#    variables, avec des valeurs différentes des valeurs par défaut). infra/main.parameters.json (azd) associe les
#    mêmes variables aux mêmes paramètres.
# 3. ENREGISTREMENT. persist_var remplace la ligne de la variable sans toucher aux autres, protège les valeurs à
#    apostrophe, espace ou « $ », garde le fichier lisible de son seul propriétaire ; en mode azd, « azd env set ».
set -u
. "$(dirname "${BASH_SOURCE[0]}")/commun.sh"
RACINE="$(cd "$SCRIPTS_DIR/../.." && pwd)"
EXEMPLE="$RACINE/.env.azure.example"
OBLIGATOIRES="ORG_ENTRA_TENANT_ID ORG_TENANT_DOMAIN ORG_MEMBERS_GROUP ORG_BUREAU_GROUP ORG_ADMINS ORG_MAIL_SENDER"
IMAGE="acressai.azurecr.io/gestion-association:v0.1.52-20261110-090000-aaaaaaa"

cp "$TESTS_DIR/faux-azd" "$TMP/bin/azd"
chmod +x "$TMP/bin/azd"
export ORG_FAUX_AZD_ETAT="$TMP/azd.json" ORG_FAUX_AZD_JOURNAL="$TMP/journal-azd"
echo '{}' > "$ORG_FAUX_AZD_ETAT"; : > "$ORG_FAUX_AZD_JOURNAL"

aucun_appel() { [ ! -s "$JOURNAL" ]; }
garde_env() { cp "$ORG_ENV_FILE" "$TMP/env-avant"; }
env_intact() { cmp -s "$ORG_ENV_FILE" "$TMP/env-avant"; }
# Paramètres passés à Bicep (un par ligne) : parametres <fichier FAUX_ARGUMENTS>
parametres() { sed -n '/^--parameters$/,/^--output$/p' "$1" | grep '='; }
etat_neutre() {
  export FAUX_IMAGE_PROD="$IMAGE" FAUX_IMAGE_DEV="" FAUX_DEV_ACTIF=0 FAUX_TENANT=tenant-essai
  unset FAUX_ARGUMENTS FAUX_PERMISSIONS FAUX_INSCRIPTION
}

# ------------------------------------------------------------------------------------------------
echo "— réglage obligatoire absent : refus avant tout appel à Azure, la variable est nommée"
etat_neutre
for mode in "" "--infra"; do
  for variable in $OBLIGATOIRES; do
    fichier_env; sed -i "/^$variable=/d" "$ORG_ENV_FILE"; garde_env
    # shellcheck disable=SC2086
    lance deploy.sh $mode
    verifie "deploy.sh ${mode:-(sans option)}, $variable absente : refus ($CODE), aucun appel à az, .env.azure et VERSION intacts" \
      eval '[ "$CODE" = "1" ] && sortie_contient "$variable" && sortie_contient "obligatoire" && aucun_appel && env_intact && [ "$(version)" = "0.1.53" ]'
  done
done
fichier_env; sed -i 's/^ORG_MAIL_SENDER=.*/ORG_MAIL_SENDER=/' "$ORG_ENV_FILE"
lance deploy.sh
verifie "variable présente mais vide (ORG_MAIL_SENDER=) : refus ($CODE), aucun appel à az" \
  eval '[ "$CODE" = "1" ] && sortie_contient "ORG_MAIL_SENDER" && aucun_appel'
verifie "   le message ne nomme que la variable manquante, et donne un exemple" \
  eval '! sortie_contient "ORG_ADMINS" && ! sortie_contient "ORG_ENTRA_TENANT_ID" && sortie_contient "contact@association.example"'
fichier_env; for variable in $OBLIGATOIRES; do sed -i "/^$variable=/d" "$ORG_ENV_FILE"; done
lance deploy.sh --infra
MANQUENT=""; for variable in $OBLIGATOIRES; do sortie_contient "   - $variable : " || MANQUENT="$MANQUENT $variable"; done
verifie "les six absentes : refus ($CODE) qui les nomme toutes, une par ligne${MANQUENT:+ — non nommées :$MANQUENT}" \
  eval '[ "$CODE" = "1" ] && [ -z "$MANQUENT" ] && aucun_appel'
fichier_env; sed -i '/^AZURE_ENV_NAME=/d' "$ORG_ENV_FILE"
lance deploy.sh
verifie "AZURE_ENV_NAME absente : refus ($CODE) qui la nomme, aucun appel à az" \
  eval '[ "$CODE" = "1" ] && sortie_contient "AZURE_ENV_NAME" && aucun_appel'
fichier_env
lance deploy.sh --infra
verifie "contrôle : avec les six réglages, --infra provisionne ($CODE) ; ORG_SHAREPOINT_SITE, facultative, est transmise vide" \
  eval '[ "$CODE" = "0" ] && journal_contient "deployment sub create" && journal_contient " sharePointSite= "'

echo "— les commandes qui ne provisionnent pas ne demandent pas ces réglages"
etat_neutre; export FAUX_IMAGE_DEV="$IMAGE_ESSAI" FAUX_IMAGE_PROD="${IMAGE/0.1.52/0.1.51}"
export FAUX_REVISIONS="$(printf '2026-11-01T09:05:00\t%s\n2026-11-10T09:05:00\t%s\n' "${IMAGE/0.1.52/0.1.50}" "$FAUX_IMAGE_PROD")"
for commande in "deploy.sh --dev" "deploy.sh --promote" "rollback.sh --yes"; do
  fichier_env avec-dev; for variable in $OBLIGATOIRES; do sed -i "/^$variable=/d" "$ORG_ENV_FILE"; done
  # shellcheck disable=SC2086
  lance $commande
  verifie "$commande sans les six réglages : acceptée ($CODE)" eval '[ "$CODE" = "0" ] && journal_contient "containerapp update"'
done
unset FAUX_REVISIONS

# ------------------------------------------------------------------------------------------------
echo "— entra-app.sh (inscription d'application) : mêmes réglages exigés"
etat_neutre
for variable in $OBLIGATOIRES; do
  fichier_env; sed -i "/^$variable=/d" "$ORG_ENV_FILE"; garde_env
  lance entra-app.sh
  verifie "$variable absente : refus ($CODE) qui la nomme, aucun appel à az, .env.azure intact" \
    eval '[ "$CODE" = "1" ] && sortie_contient "$variable" && aucun_appel && env_intact'
done
fichier_env; garde_env
export FAUX_PERMISSIONS="37f7f235-527c-4136-accd-4a02d197296e 14dad69e-099b-42c9-810b-d002981feec1 64a6cdd6-aeab-4d1a-8c58-8c4e2a19fe1b 7427e0e9-2fba-42fe-b0c0-848c9e6a8182 e1fe6dd8-ba31-4d61-89e7-88639da4683d bc024368-1153-4739-b217-4326f2e966d0 863451e7-0667-486c-a5d6-d135439485f0 205e70e5-aba6-4c52-a976-6d2d46c48043 b633e1c5-b582-4048-a93e-9f11b44c7e96 883ea226-0bf2-4a8f-9f9d-92c9162a727d"
lance entra-app.sh
verifie "contrôle : avec les six réglages et une inscription complète, rien à faire ($CODE), aucune écriture" \
  eval '[ "$CODE" = "0" ] && sortie_contient "déjà configurée" && sans_ecriture && env_intact'
unset FAUX_PERMISSIONS
fichier_env; sed -i -e '/^ORG_ENTRA_CLIENT_ID=/d' -e '/^ORG_ENTRA_CLIENT_CERTIFICATE=/d' "$ORG_ENV_FILE"
export FAUX_TENANT=autre-tenant
lance entra-app.sh
verifie "compte connecté à un autre tenant que ORG_ENTRA_TENANT_ID : refus ($CODE) qui nomme le tenant attendu, aucune écriture" \
  eval '[ "$CODE" = "1" ] && sortie_contient "tenant-essai" && sans_ecriture'
export FAUX_TENANT=tenant-essai
lance entra-app.sh
verifie "inscription créée ($CODE) sous le nom « Gestion Association », certificat nommé gestion-association-<date>" \
  eval '[ "$CODE" = "0" ] && journal_contient "ad app create --display-name Gestion Association --sign-in-audience AzureADMyOrg" && grep -Eq "^ad app credential reset .*--display-name gestion-association-[0-9]{8} " "$JOURNAL"'
verifie "   identifiant et certificat enregistrés dans .env.azure ; consigne Exchange avec la boîte de ORG_MAIL_SENDER" \
  eval 'grep -qx "ORG_ENTRA_CLIENT_ID='"'client-cree'"'" "$ORG_ENV_FILE" && grep -q "^ORG_ENTRA_CLIENT_CERTIFICATE='"'"'..*'"'"'\$" "$ORG_ENV_FILE" && sortie_contient "-Mailbox contact@essai.invalid"'

echo "— entra-app.sh --azd (hook preprovision) : réglages lus dans l'environnement azd"
etat_neutre; rm -f "$ORG_ENV_FILE"
REGLAGES_AZD=(ORG_ENTRA_TENANT_ID=tenant-essai ORG_TENANT_DOMAIN=essai.invalid ORG_MEMBERS_GROUP=membres@essai.invalid
  ORG_BUREAU_GROUP=bureau@essai.invalid ORG_ADMINS=admin@essai.invalid ORG_MAIL_SENDER=contact@essai.invalid)
lance_azd() { # lance_azd <variable à retirer, ou « aucune »> : entra-app.sh --azd, les réglages dans l'environnement
  local retiree="$1" affectation garde=()
  for affectation in "${REGLAGES_AZD[@]}"; do [ "${affectation%%=*}" = "$retiree" ] || garde+=("$affectation"); done
  : > "$JOURNAL"; : > "$ORG_FAUX_AZD_JOURNAL"
  SORTIE="$(env "${garde[@]}" bash "$SCRIPTS_DIR/entra-app.sh" --azd 2>&1 < /dev/null)"; CODE=$?
}
for variable in ORG_ENTRA_TENANT_ID ORG_MEMBERS_GROUP ORG_MAIL_SENDER; do
  lance_azd "$variable"
  verifie "$variable absente de l'environnement azd : refus ($CODE) qui la nomme et indique « azd env set », aucun appel à az ni à azd" \
    eval '[ "$CODE" = "1" ] && sortie_contient "$variable" && sortie_contient "azd env set" && aucun_appel && [ ! -s "$ORG_FAUX_AZD_JOURNAL" ]'
done
lance_azd aucune
verifie "les six présentes : inscription créée ($CODE), identifiant et certificat enregistrés par « azd env set », pas de fichier .env.azure" \
  eval '[ "$CODE" = "0" ] && grep -qx "env set ORG_ENTRA_CLIENT_ID" "$ORG_FAUX_AZD_JOURNAL" && grep -qx "env set ORG_ENTRA_CLIENT_CERTIFICATE" "$ORG_FAUX_AZD_JOURNAL" && [ ! -e "$ORG_ENV_FILE" ]'

# ------------------------------------------------------------------------------------------------
echo "— .env.azure.example"
verifie "les six réglages obligatoires y figurent, vides, chacun annoncé « OBLIGATOIRE »" \
  eval 'for v in $OBLIGATOIRES; do grep -qx "$v=" "$EXEMPLE" && grep -B3 "^$v=" "$EXEMPLE" | grep -q "OBLIGATOIRE" || exit 1; done'
verifie "exemples sur le domaine réservé association.example ; aucune adresse d'un autre domaine" \
  eval 'grep -q "membres@association.example" "$EXEMPLE" && ! grep -Eo "[A-Za-z0-9._-]+@[A-Za-z0-9.-]+" "$EXEMPLE" | grep -v "@association\.example$" | grep -q .'
etat_neutre; cp "$EXEMPLE" "$ORG_ENV_FILE"; echo "0.1.53" > "$ORG_VERSION_FILE"; garde_env
lance deploy.sh
MANQUENT=""; for variable in $OBLIGATOIRES; do sortie_contient "   - $variable : " || MANQUENT="$MANQUENT $variable"; done
verifie "recopié sans être complété : refus ($CODE) qui nomme les six réglages, aucun appel à az${MANQUENT:+ — non nommés :$MANQUENT}" \
  eval '[ "$CODE" = "1" ] && [ -z "$MANQUENT" ] && aucun_appel && env_intact'
sed -i -e 's/^ORG_ENTRA_TENANT_ID=$/ORG_ENTRA_TENANT_ID=tenant-essai/' -e 's/^ORG_TENANT_DOMAIN=$/ORG_TENANT_DOMAIN=essai.invalid/' \
  -e 's/^ORG_MEMBERS_GROUP=$/ORG_MEMBERS_GROUP=membres@essai.invalid/' -e 's/^ORG_BUREAU_GROUP=$/ORG_BUREAU_GROUP=bureau@essai.invalid/' \
  -e 's/^ORG_ADMINS=$/ORG_ADMINS=admin@essai.invalid/' -e 's/^ORG_MAIL_SENDER=$/ORG_MAIL_SENDER=contact@essai.invalid/' "$ORG_ENV_FILE"
export FAUX_ARGUMENTS="$TMP/arguments" FAUX_IMAGE_PROD=""; : > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
parametres "$FAUX_ARGUMENTS" > "$TMP/parametres-exemple"
verifie "complété des six réglages seulement : --infra crée l'inscription puis provisionne ($CODE)" \
  eval '[ "$CODE" = "0" ] && journal_contient "ad app create --display-name Gestion Association " && journal_contient "deployment sub create --name gestion-association-asso-prod --location francecentral "'
ATTENDUS_EXEMPLE="environmentName=asso-prod
location=francecentral
entraTenantId=tenant-essai
tenantDomain=essai.invalid
entraClientId=client-cree
fcmServiceAccount=
membersGroup=membres@essai.invalid
bureauGroup=bureau@essai.invalid
admins=admin@essai.invalid
sharePointSite=
sharePointLibrary=Documents
sharePointRootFolder=
mailSender=contact@essai.invalid
appUrl=
postgresSkuName=Standard_B1ms
postgresDatabaseName=gestion_association
postgresServerName=
webImageName=
customDomains=[]
devEnabled=false
devImageName=
devAdmins=
devMailTo=
devSharePointRootFolder=
accountsCookie=
orgSourceLink=
backupName=
resourcePrefix=asso
devDatabaseName=gestion_association_dev
orgName=
orgShortName=
orgAppName=
orgSince=
orgWelcome=
orgStartEmpty=false
orgSourceUrl=
sharePointUrl=
backupSharePointFolder=
sharePointPhotosFolder="
RECUS="$(grep -v '^entraClientCertificate=' "$TMP/parametres-exemple")"
[ "$RECUS" = "$ATTENDUS_EXEMPLE" ] || diff <(printf '%s\n' "$ATTENDUS_EXEMPLE") <(printf '%s\n' "$RECUS") | sed 's/^/      /'
verifie "   paramètres transmis à Bicep : les six réglages, et rien d'autre que des valeurs neutres ($(grep -c . "$TMP/parametres-exemple") paramètres)" \
  eval '[ "$RECUS" = "$ATTENDUS_EXEMPLE" ] && grep -q "^entraClientCertificate=..*" "$TMP/parametres-exemple"'
unset FAUX_ARGUMENTS

# ------------------------------------------------------------------------------------------------
echo "— chaque variable de .env.azure.example arrive à Bicep dans le paramètre attendu"
# variable de .env.azure → paramètre de infra/main.bicep → valeur du fichier riche (différente de la valeur par défaut)
TABLE="AZURE_ENV_NAME|environmentName|essai
AZURE_LOCATION|location|westeurope
ORG_NAME|orgName|Club nautique de l'Étang
ORG_SHORT_NAME|orgShortName|CNE
ORG_APP_NAME|orgAppName|CNE Agenda
ORG_SINCE|orgSince|1902
ORG_WELCOME|orgWelcome|Club nautique de l'Étang. Bienvenue à bord !
ORG_SOURCE_URL|orgSourceUrl|https://code.exemple.invalid/cne/agenda
ORG_START_EMPTY|orgStartEmpty|true
ORG_ENTRA_TENANT_ID|entraTenantId|tenant-riche
ORG_TENANT_DOMAIN|tenantDomain|riche.exemple.invalid
ORG_ENTRA_CLIENT_ID|entraClientId|client-riche
ORG_ENTRA_CLIENT_CERTIFICATE|entraClientCertificate|certificat-riche
ORG_MEMBERS_GROUP|membersGroup|adherents@riche.exemple.invalid
ORG_BUREAU_GROUP|bureauGroup|comite@riche.exemple.invalid
ORG_ADMINS|admins|chef@riche.exemple.invalid,adjointe@riche.exemple.invalid
ORG_SHAREPOINT_SITE|sharePointSite|contoso.sharepoint.com:/sites/club
ORG_SHAREPOINT_LIBRARY|sharePointLibrary|Documents partages
ORG_SHAREPOINT_ROOT_FOLDER|sharePointRootFolder|Planning/Partage de l'étang
ORG_SHAREPOINT_PHOTOS_FOLDER|sharePointPhotosFolder|Médias/Photos de l'étang
ORG_SHAREPOINT_URL|sharePointUrl|https://contoso.sharepoint.com/sites/accueil
ORG_BACKUP_SHAREPOINT_FOLDER|backupSharePointFolder|Sauvegardes de l'étang
ORG_MAIL_SENDER|mailSender|envoi@riche.exemple.invalid
ORG_APP_URL|appUrl|https://planning.riche.invalid
ORG_FCM_SERVICE_ACCOUNT|fcmServiceAccount|compte-fcm-riche
ORG_POSTGRES_SKU|postgresSkuName|Standard_B2s
ORG_POSTGRES_DATABASE|postgresDatabaseName|base_riche
ORG_POSTGRES_SERVER_NAME|postgresServerName|psql-riche
ORG_DEV_ENABLED|devEnabled|true
ORG_DEV_ADMINS|devAdmins|essayeuse@riche.exemple.invalid
ORG_DEV_MAIL_TO|devMailTo|boite-dev@riche.exemple.invalid
ORG_DEV_SHAREPOINT_ROOT_FOLDER|devSharePointRootFolder|Essais/Dev riche
ORG_RESOURCE_PREFIX|resourcePrefix|xyz
ORG_POSTGRES_DEV_DATABASE|devDatabaseName|riche_dev
ORG_BACKUP_NAME|backupName|club-nautique
ORG_SOURCE_LINK|orgSourceLink|false
ORG_ACCOUNTS_COOKIE|accountsCookie|COMPTES_CLUB"
# Variables de l'exemple qui ne sont pas des paramètres Bicep : abonnement, nom de l'inscription, domaines à relier
HORS_BICEP="AZURE_SUBSCRIPTION_ID ORG_ENTRA_APP_NAME ORG_CUSTOM_DOMAINS"
CONNUES="$(printf '%s\n' "$TABLE" | cut -d'|' -f1; printf '%s\n' $HORS_BICEP)"
OUBLIEES="$(sed -n 's/^\([A-Z][A-Z0-9_]*\)=.*/\1/p' "$EXEMPLE" | grep -vxF "$CONNUES" | tr '\n' ' ')"
verifie "les $(grep -c '^[A-Z][A-Z0-9_]*=' "$EXEMPLE") variables de .env.azure.example sont toutes connues de ce test${OUBLIEES:+ — à ajouter : $OUBLIEES}" \
  eval '[ -s "$EXEMPLE" ] && [ -z "$OUBLIEES" ]'
ABSENTES="$(printf '%s\n' "$CONNUES" | while read -r nom; do grep -q "^$nom=" "$EXEMPLE" || printf '%s ' "$nom"; done)"
verifie "   et chacune des variables de ce test figure dans .env.azure.example${ABSENTES:+ — absentes : $ABSENTES}" [ -z "$ABSENTES" ]

etat_neutre; export FAUX_DEV_ACTIF=1 FAUX_TENANT=tenant-riche FAUX_ARGUMENTS="$TMP/arguments" ORG_YES=1
printf '%s\n' "$TABLE" | while IFS='|' read -r variable _ valeur; do
  printf "%s='%s'\n" "$variable" "${valeur//\'/\'\\\'\'}"
done > "$ORG_ENV_FILE"
cat >> "$ORG_ENV_FILE" <<ENV
AZURE_SUBSCRIPTION_ID=abonnement-riche
ORG_ENTRA_APP_NAME="Agenda riche"
ORG_CUSTOM_DOMAINS=planning.riche.invalid
ENV
echo "0.1.53" > "$ORG_VERSION_FILE"; : > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
parametres "$FAUX_ARGUMENTS" > "$TMP/parametres-riche"
verifie "fichier riche : --infra provisionne ($CODE)" [ "$CODE" = "0" ]
ECARTS="$(printf '%s\n' "$TABLE" | while IFS='|' read -r variable parametre valeur; do
  grep -qxF -- "$parametre=$valeur" "$TMP/parametres-riche" || printf '%s→%s ; ' "$variable" "$parametre"
done)"
verifie "chacune des $(printf '%s\n' "$TABLE" | grep -c .) variables est transmise telle quelle dans son paramètre, en un seul argument${ECARTS:+ — écarts : $ECARTS}" \
  [ -z "$ECARTS" ]
DECLARES="$(sed -n 's/^param \([A-Za-z]*\) .*/\1/p' "$RACINE/infra/main.bicep" | sort | tr '\n' ' ')"
verifie "les paramètres transmis sont exactement ceux que déclare infra/main.bicep ($(grep -c . "$TMP/parametres-riche"))" \
  eval '[ -n "$DECLARES" ] && [ "$(cut -d= -f1 "$TMP/parametres-riche" | sort | tr "\n" " ")" = "$DECLARES" ]'
verifie "abonnement choisi (AZURE_SUBSCRIPTION_ID) ; domaine à relier recherché (ORG_CUSTOM_DOMAINS)" \
  eval 'journal_contient "account set --subscription abonnement-riche" && journal_contient "subjectName=='"'planning.riche.invalid'"'"'
ECARTS="$(python3 - "$RACINE/infra/main.parameters.json" <<PYTHON
import json, re, sys
fichier = json.load(open(sys.argv[1], encoding='utf-8'))['parameters']
table = """$(printf '%s\n' "$TABLE" | cut -d'|' -f1,2)"""
for ligne in table.splitlines():
    variable, parametre = ligne.split('|')
    valeur = fichier.get(parametre, {}).get('value', '')
    if not re.fullmatch(r'\\$\\{' + variable + r'(=.*)?\\}', valeur):
        print(f'{parametre} : {valeur or "absent"} (attendu : {variable})', end=' ; ')
PYTHON
)"
verifie "infra/main.parameters.json (azd) lit les mêmes variables pour les mêmes paramètres${ECARTS:+ — écarts : $ECARTS}" [ -z "$ECARTS" ]
unset FAUX_ARGUMENTS ORG_YES

# ------------------------------------------------------------------------------------------------
echo "— persist_var et load_env_file"
persiste() { # persiste <nom> <valeur> : enregistre comme le font les scripts ; lit <nom> : valeur relue par load_env_file
  bash -c '. "$1/common.sh"; persist_var "$2" "$3"' _ "$SCRIPTS_DIR" "$1" "$2"
}
lit() { bash -c '. "$1/common.sh"; load_env_file; printenv "$2"' _ "$SCRIPTS_DIR" "$1"; }
printf 'PREMIERE=un\nWEB_URI=https://ancienne.exemple.invalid\n# commentaire\nDERNIERE="deux mots"\n' > "$ORG_ENV_FILE"
chmod 644 "$ORG_ENV_FILE"
persiste WEB_URI https://nouvelle.exemple.invalid
verifie "variable existante : sa ligne est remplacée, une seule fois" \
  eval '[ "$(grep -c "^WEB_URI=" "$ORG_ENV_FILE")" = "1" ] && [ "$(lit WEB_URI)" = "https://nouvelle.exemple.invalid" ]'
verifie "   les autres lignes, commentaire compris, ne sont pas touchées" \
  eval '[ "$(grep -v "^WEB_URI=" "$ORG_ENV_FILE")" = "$(printf "PREMIERE=un\n# commentaire\nDERNIERE=\"deux mots\"")" ]'
verifie "   le fichier n'est plus lisible que de son propriétaire (600)" [ "$(stat -c %a "$ORG_ENV_FILE")" = "600" ]
DIFFICILE="l'Étang \$HOME \"entre guillemets\" \`date\` ; fin"
persiste ORG_WELCOME "$DIFFICILE"
verifie "valeur avec apostrophe, espaces, « \$ », guillemets et accent grave : relue à l'identique, sans rien exécuter" \
  [ "$(lit ORG_WELCOME)" = "$DIFFICILE" ]
persiste ORG_NOUVELLE valeur
verifie "variable nouvelle : ajoutée ; les précédentes sont toujours lues" \
  eval '[ "$(lit ORG_NOUVELLE)" = "valeur" ] && [ "$(lit DERNIERE)" = "deux mots" ] && [ "$(lit ORG_WELCOME)" = "$DIFFICILE" ]'
cp "$ORG_ENV_FILE" "$TMP/env-avant"; : > "$ORG_FAUX_AZD_JOURNAL"
ORG_USE_AZD=1 persiste ORG_FCM_SERVICE_ACCOUNT compte-fcm
verifie "mode azd : « azd env set », le fichier .env.azure n'est pas touché" \
  eval 'grep -qx "env set ORG_FCM_SERVICE_ACCOUNT" "$ORG_FAUX_AZD_JOURNAL" && env_intact && grep -q "\"ORG_FCM_SERVICE_ACCOUNT\": \"compte-fcm\"" "$ORG_FAUX_AZD_ETAT"'
rm -f "$ORG_ENV_FILE"
lance deploy.sh
verifie "fichier .env.azure absent : refus ($CODE) qui renvoie à .env.azure.example, aucun appel à az" \
  eval '[ "$CODE" = "1" ] && sortie_contient ".env.azure.example" && aucun_appel'

bilan
