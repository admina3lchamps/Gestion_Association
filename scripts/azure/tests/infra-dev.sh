#!/usr/bin/env bash
# Tests de « deploy.sh --infra-dev » (infrastructure du dev SEULE) avec un faux « az » :
#   bash scripts/azure/tests/infra-dev.sh
# Prouve que ce mode ne provisionne que l'environnement de développement : aucun appel ne nomme l'application de
# production, aucun déploiement à l'échelle de l'abonnement (infra/main.bicep, qui redéclare la production), jamais
# « --mode Complete », pas d'entra-app.sh (certificat de l'inscription partagée), aucun rôle de l'identité partagée
# touché, liste des URI de redirection complétée et jamais écrasée, .env.azure modifié sur les trois seules variables
# du dev. Ce que le gabarit infra/dev-only.bicep déclare est vérifié par infra-bicep.sh (modèle compilé).
. "$(dirname "$0")/commun.sh"

PROD="$FAUX_APP_PROD"; DEV="$FAUX_APP_DEV"
NOUVELLE="acressai.azurecr.io/gestion-association:v0.1.54-20261201-101500-abc1234"
ANCIENNE="acressai.azurecr.io/gestion-association:20261120-093000"
PROVISOIRE="mcr.microsoft.com/azuredocs/containerapps-helloworld:latest"
RACINE="$(cd "$SCRIPTS_DIR/../.." && pwd)"
SUFFIXE="/login/oauth2/code/azure"
# URI déjà déclarées sur l'inscription Entra ID : la production, un domaine ajouté à la main, le poste local
DEJA="https://prod.exemple.invalid$SUFFIXE
https://domaine.exemple.invalid$SUFFIXE
http://localhost:8080$SUFFIXE"
DEJA_LIGNE="$(printf '%s\n' "$DEJA" | tr '\n' ' ')"
VARIABLES_DEV='^(AZURE_CONTAINER_APP_DEV_NAME|DEV_WEB_URI|POSTGRES_DATABASE_DEV)='

etat_neutre() {
  export FAUX_IMAGE_PROD="$ANCIENNE" FAUX_IMAGE_DEV="$NOUVELLE" FAUX_DEV_ACTIF=1 FAUX_SECRET_ABSENT=0 \
    FAUX_REDIRECTIONS="$DEJA" FAUX_REDIRECTIONS_EN_ECHEC=0 FAUX_GROUPE_ABSENT=0 FAUX_DEPLOIEMENT_ECHEC=0 \
    FAUX_LISTE_EN_ECHEC=0 FAUX_SERVEUR_ABSENT=0
  unset FAUX_OPERATION_EN_COURS FAUX_OPERATION_FIN_APRES FAUX_ARGUMENTS
}
# Lignes de .env.azure hors des trois variables du dev, triées (persist_var déplace la ligne qu'il réécrit)
hors_dev() { grep -Ev "$VARIABLES_DEV" "$1" | sort; }
garde_env() { cp "$ORG_ENV_FILE" "$TMP/env-avant"; }
env_intact() { cmp -s "$ORG_ENV_FILE" "$TMP/env-avant"; }
seules_variables_dev_modifiees() { [ "$(hors_dev "$ORG_ENV_FILE")" = "$(hors_dev "$TMP/env-avant")" ]; }
# Écritures hors de « az config set » (réglage local d'Azure CLI : installation automatique de l'extension containerapp)
ecritures_azure() { ecritures | grep -v '^config set '; }
aucun_appel() { [ ! -s "$JOURNAL" ]; }
# Aucun appel d'entra-app.sh : ni lecture des permissions, ni création, ni certificat, ni consentement
sans_entra_app() {
  ! grep -Eq 'requiredResourceAccess|^ad app (list|create|credential|permission)|^ad sp |required-resource-accesses' "$JOURNAL"
}
# Aucun appel ne touche à la production : ni son application, ni le gabarit complet, ni un mode qui supprime
sans_production() {
  journal_sans "$PROD" && journal_sans "deployment sub" && journal_sans "main.bicep" && ! grep -Eqi -- '--mode|complete' "$JOURNAL" \
    && journal_sans "acr build" && journal_sans "containerapp update" \
    && ! grep -E '^containerapp revision ' "$JOURNAL" | grep -vF "revision show --name $DEV " \
    && ! grep -q "=='web'" "$JOURNAL"
}
# Paramètres passés au déploiement (un par ligne) : parametres <fichier FAUX_ARGUMENTS>
parametres() { sed -n '/^--parameters$/,/^--output$/p' "$1" | grep '='; }
DEPLOIEMENT_DEV="deployment group create --resource-group rg-essai --name gestion-association-dev-essai --template-file $RACINE/infra/dev-only.bicep --parameters "

# ------------------------------------------------------------------------------------------------
echo "— --infra-dev, première fois : le dev n'existe pas encore (ORG_DEV_ENABLED=true, infrastructure de production en place)"
etat_neutre; fichier_env; export FAUX_IMAGE_DEV="" FAUX_SECRET_ABSENT=1
printf 'ORG_DEV_ENABLED=true\n' >> "$ORG_ENV_FILE"; garde_env
lance deploy.sh --infra-dev
verifie "code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "déploiement à l'échelle du groupe de ressources, gabarit infra/dev-only.bicep, nom distinct du déploiement complet" \
  journal_contient "$DEPLOIEMENT_DEV"
verifie "mode incrémental : ni « --mode », ni « Complete »" eval '! grep -Eqi -- "--mode|complete" "$JOURNAL"'
verifie "aucun déploiement à l'échelle de l'abonnement (infra/main.bicep), ni lecture de ses sorties" \
  eval 'journal_sans "deployment sub" && journal_sans "main.bicep"'
verifie "aucun appel ne nomme l'application de production, aucune construction, aucune mise à jour d'image" sans_production
verifie "entra-app.sh n'est pas appelé (certificat et permissions de l'inscription partagée intacts)" sans_entra_app
verifie "aucune image du dev à conserver : image provisoire (devImageName vide)" journal_contient " devImageName= "
verifie "clé du dev créée dans le coffre : secret admin-passwords-key-dev, et lui seul" \
  eval 'grep -q "^rest --method put .*/vaults/kv-essai/secrets/admin-passwords-key-dev?" "$JOURNAL" && ! grep -v "admin-passwords-key-dev" "$JOURNAL" | grep -q "admin-passwords-key"'
verifie "identité partagée : ni lue, ni rôle listé ou retiré, ni verrou consulté" \
  eval 'journal_sans "identity show" && journal_sans "role assignment" && journal_sans "lock "'
verifie "URI de redirection : les trois déjà déclarées, dans l'ordre, puis celle du dev (rien de retiré, rien d'autre d'ajouté)" \
  grep -qxF -- "ad app update --id client-essai --web-redirect-uris ${DEJA_LIGNE}https://dev.exemple.invalid$SUFFIXE" "$JOURNAL"
verifie "écritures sur Azure : le déploiement du dev, sa clé, l'URI de redirection — rien d'autre ($(ecritures_azure | wc -l))" \
  eval '[ "$(ecritures_azure | cut -d" " -f1-3)" = "deployment group create
rest --method put
ad app update" ]'
verifie "VERSION inchangé ($(version))" [ "$(version)" = "0.1.53" ]
verifie ".env.azure : les trois variables du dev enregistrées (noms de sorties retrouvés malgré la casse d'Azure CLI)" \
  eval 'grep -qx "AZURE_CONTAINER_APP_DEV_NAME='"'$DEV'"'" "$ORG_ENV_FILE" && grep -qx "DEV_WEB_URI='"'https://dev.exemple.invalid'"'" "$ORG_ENV_FILE" && grep -qx "POSTGRES_DATABASE_DEV='"'gestion_association_dev'"'" "$ORG_ENV_FILE"'
verifie ".env.azure : trois lignes ajoutées, aucune autre ligne modifiée, retirée ni ajoutée" \
  eval 'seules_variables_dev_modifiees && [ "$(grep -c . "$ORG_ENV_FILE")" = "$(( $(grep -c . "$TMP/env-avant") + 3 ))" ]'
verifie "message : la production n'a pas été modifiée, commande suivante (--dev)" \
  eval 'sortie_contient "production" && sortie_contient "deploy.sh --dev"'

# ------------------------------------------------------------------------------------------------
echo "— --infra-dev sur un dev déjà en place : image conservée, rien d'autre à écrire"
etat_neutre; fichier_env avec-dev; garde_env
lance deploy.sh --infra-dev
verifie "code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "image du dev conservée (devImageName)" journal_contient " devImageName=$NOUVELLE "
FAUX_DERNIERE_EN_ECHEC="$DEV" lance deploy.sh --infra-dev
verifie "tentative échouée : image de la révision prête conservée" journal_contient " devImageName=$NOUVELLE "
FAUX_REVISION_ILLISIBLE="$DEV" lance deploy.sh --infra-dev
verifie "révision prête illisible : pas de provisionnement" journal_sans "deployment group create"
verifie "clé du dev déjà présente : conservée, aucune écriture dans le coffre" journal_sans "rest --method"
etat_neutre; export FAUX_REDIRECTIONS="$DEJA
https://dev.exemple.invalid$SUFFIXE"
lance deploy.sh --infra-dev
verifie "URI du dev déjà déclarée : l'inscription Entra ID n'est pas réécrite" eval '[ "$CODE" = "0" ] && journal_sans "ad app update"'
verifie "   une seule écriture sur Azure : le déploiement du dev" [ "$(ecritures_azure | cut -d' ' -f1-3)" = "deployment group create" ]
verifie "aucun appel ne nomme la production ; pas d'entra-app.sh" eval 'sans_production && sans_entra_app'
verifie ".env.azure : seules les trois variables du dev réécrites (mêmes valeurs)" \
  eval 'seules_variables_dev_modifiees && [ "$(tr -d "\047" < "$ORG_ENV_FILE" | sort)" = "$(sort "$TMP/env-avant")" ]'

echo "— image du dev sans garde-fous (provisoire, ou d'avant l'environnement de développement) : jamais reprise"
for image in "$PROVISOIRE" "$ANCIENNE"; do
  etat_neutre; fichier_env avec-dev; export FAUX_IMAGE_DEV="$image"
  lance deploy.sh --infra-dev
  verifie "image $image : devImageName vide ($CODE)" eval '[ "$CODE" = "0" ] && journal_contient " devImageName= "'
done
etat_neutre; fichier_env avec-dev; export FAUX_LISTE_EN_ECHEC=1; garde_env
lance deploy.sh --infra-dev
verifie "lecture de l'image du dev impossible : refus ($CODE), rien n'est provisionné" \
  eval '[ "$CODE" = "1" ] && journal_sans "deployment group" && [ -z "$(ecritures_azure)" ] && env_intact'

# ------------------------------------------------------------------------------------------------
echo "— la lecture des URI de redirection échoue : la liste existante n'est pas écrasée"
etat_neutre; fichier_env avec-dev; export FAUX_REDIRECTIONS_EN_ECHEC=1
lance deploy.sh --infra-dev
verifie "le dev est provisionné ($CODE), l'inscription Entra ID n'est pas modifiée" \
  eval '[ "$CODE" = "0" ] && journal_contient "deployment group create" && journal_sans "ad app update"'
verifie "avertissement : l'URI du dev est à ajouter à la main" \
  eval 'sortie_contient "https://dev.exemple.invalid$SUFFIXE" && sortie_contient "manuellement"'

echo "— entra-redirect.sh seul"
etat_neutre; fichier_env avec-dev
lance entra-redirect.sh https://prod.exemple.invalid https://dev.exemple.invalid
verifie "sans option (déploiement complet, azd) : URI existantes gardées, adresse du dev ajoutée ($CODE)" \
  eval '[ "$CODE" = "0" ] && grep -qxF -- "ad app update --id client-essai --web-redirect-uris ${DEJA_LIGNE}https://dev.exemple.invalid$SUFFIXE" "$JOURNAL"'
export FAUX_REDIRECTIONS=""
lance entra-redirect.sh https://prod.exemple.invalid https://dev.exemple.invalid
verifie "sans option, inscription sans aucune URI : production, poste local et dev déclarés (comme avant)" \
  grep -qxF -- "ad app update --id client-essai --web-redirect-uris https://prod.exemple.invalid$SUFFIXE http://localhost:8080$SUFFIXE https://dev.exemple.invalid$SUFFIXE" "$JOURNAL"
export FAUX_REDIRECTIONS="$DEJA" FAUX_REDIRECTIONS_EN_ECHEC=1
lance entra-redirect.sh https://prod.exemple.invalid https://dev.exemple.invalid
verifie "sans option, lecture en échec : aucune réécriture (une URI ajoutée à la main serait perdue), code 0 ($CODE)" \
  eval '[ "$CODE" = "0" ] && journal_sans "ad app update" && sortie_contient "manuellement"'
etat_neutre
lance entra-redirect.sh --ajoute-seulement https://dev.exemple.invalid/
verifie "--ajoute-seulement : la seule adresse donnée s'ajoute aux existantes (ni WEB_URI, ni poste local ajoutés d'office)" \
  grep -qxF -- "ad app update --id client-essai --web-redirect-uris ${DEJA_LIGNE}https://dev.exemple.invalid$SUFFIXE" "$JOURNAL"
export FAUX_REDIRECTIONS=""
lance entra-redirect.sh --ajoute-seulement https://dev.exemple.invalid
verifie "   même sur une inscription sans URI : seule celle du dev est déclarée" \
  grep -qxF -- "ad app update --id client-essai --web-redirect-uris https://dev.exemple.invalid$SUFFIXE" "$JOURNAL"
lance entra-redirect.sh --ajoute-seulement
verifie "--ajoute-seulement sans adresse : rien n'est modifié ($CODE)" eval '[ "$CODE" = "0" ] && journal_sans "ad app update"'

echo "— keyvault-key.sh seul"
etat_neutre; fichier_env avec-dev; export FAUX_SECRET_ABSENT=1
lance keyvault-key.sh rg-essai kv-essai admin-passwords-key-dev
verifie "secret absent : créé ; identité et rôles ni lus ni modifiés ($CODE)" \
  eval '[ "$CODE" = "0" ] && grep -q "^rest --method put .*/secrets/admin-passwords-key-dev?" "$JOURNAL" && journal_sans "identity" && journal_sans "role assignment" && journal_sans "lock "'
lance keyvault-key.sh rg-essai kv-essai
verifie "sans nom de secret : admin-passwords-key ($CODE)" \
  eval '[ "$CODE" = "0" ] && grep -q "^rest --method put .*/vaults/kv-essai/secrets/admin-passwords-key?" "$JOURNAL"'
lance keyvault-key.sh rg-essai
verifie "sans coffre : refus, aucun appel à Azure ($CODE)" eval '[ "$CODE" != "0" ] && sortie_contient "Usage" && [ ! -s "$JOURNAL" ]'
export FAUX_SECRET_ABSENT=0
lance keyvault-key.sh rg-essai kv-essai admin-passwords-key-dev
verifie "secret présent : conservé, aucune écriture" eval '[ "$CODE" = "0" ] && sans_ecriture && sortie_contient "conservé"'

# ------------------------------------------------------------------------------------------------
echo "— refus avant tout appel à Azure"
etat_neutre; fichier_env; garde_env
lance deploy.sh --infra-dev
verifie "dev non activé (ORG_DEV_ENABLED absent) : refus ($CODE), la variable est nommée, aucun appel" \
  eval '[ "$CODE" = "1" ] && sortie_contient "ORG_DEV_ENABLED=true" && aucun_appel && env_intact'
fichier_env avec-dev; sed -i 's/^ORG_DEV_ENABLED=.*/ORG_DEV_ENABLED=false/' "$ORG_ENV_FILE"
lance deploy.sh --infra-dev
verifie "ORG_DEV_ENABLED=false alors que le dev existe : refus ($CODE), aucun appel" eval '[ "$CODE" = "1" ] && sortie_contient "ORG_DEV_ENABLED=true" && aucun_appel'
fichier_env avec-dev; sed -i '/^AZURE_RESOURCE_GROUP=/d' "$ORG_ENV_FILE"
lance deploy.sh --infra-dev
verifie "infrastructure jamais créée (AZURE_RESOURCE_GROUP absent) : refus ($CODE) qui renvoie à --infra, aucun appel" \
  eval '[ "$CODE" = "1" ] && sortie_contient "deploy.sh --infra " && aucun_appel'
fichier_env avec-dev; sed -i 's/^AZURE_RESOURCE_GROUP=.*/AZURE_RESOURCE_GROUP=rg-autre/' "$ORG_ENV_FILE"
lance deploy.sh --infra-dev
verifie "groupe de ressources qui n'est pas celui de l'environnement (rg-autre ≠ rg-essai) : refus ($CODE), aucun appel" \
  eval '[ "$CODE" = "1" ] && sortie_contient "rg-autre" && aucun_appel'
for variable in ORG_ENTRA_CLIENT_CERTIFICATE ORG_ENTRA_CLIENT_ID; do
  fichier_env avec-dev; sed -i "/^$variable=/d" "$ORG_ENV_FILE"; garde_env
  lance deploy.sh --infra-dev
  verifie "$variable absente : refus ($CODE) qui donne la commande à lancer (entra-app.sh), aucun appel, .env.azure intact" \
    eval '[ "$CODE" = "1" ] && sortie_contient "$variable" && sortie_contient "entra-app.sh" && aucun_appel && env_intact'
done
fichier_env avec-dev; sed -i '/^AZURE_ENV_NAME=/d' "$ORG_ENV_FILE"
lance deploy.sh --infra-dev
verifie "AZURE_ENV_NAME absent : refus ($CODE), aucun appel" eval '[ "$CODE" = "1" ] && sortie_contient "AZURE_ENV_NAME" && aucun_appel'
fichier_env avec-dev; printf 'ORG_START_EMPTY=vrai-ou-faux\n' >> "$ORG_ENV_FILE"
lance deploy.sh --infra-dev
verifie "ORG_START_EMPTY mal saisie : refus ($CODE), aucun appel" eval '[ "$CODE" = "1" ] && sortie_contient "ORG_START_EMPTY" && aucun_appel'
fichier_env avec-dev; printf 'ORG_SOURCE_URL=http://code.exemple.invalid/cne\n' >> "$ORG_ENV_FILE"
lance deploy.sh --infra-dev
verifie "ORG_SOURCE_URL sans https:// : refus ($CODE), aucun appel" eval '[ "$CODE" = "1" ] && sortie_contient "ORG_SOURCE_URL" && aucun_appel'
fichier_env avec-dev; printf 'ORG_BACKUP_SHAREPOINT_FOLDER=Sauvegardes/2026\n' >> "$ORG_ENV_FILE"
lance deploy.sh --infra-dev
verifie "ORG_BACKUP_SHAREPOINT_FOLDER avec une barre oblique : refus ($CODE), aucun appel" eval '[ "$CODE" = "1" ] && sortie_contient "ORG_BACKUP_SHAREPOINT_FOLDER" && aucun_appel'
fichier_env avec-dev; printf 'ORG_BACKUP_NAME=a/b\n' >> "$ORG_ENV_FILE"
lance deploy.sh --infra-dev
verifie "ORG_BACKUP_NAME avec une barre oblique : refus ($CODE), aucun appel" eval '[ "$CODE" = "1" ] && sortie_contient "ORG_BACKUP_NAME" && aucun_appel'
fichier_env avec-dev; printf 'ORG_SOURCE_LINK=non\n' >> "$ORG_ENV_FILE"
lance deploy.sh --infra-dev
verifie "ORG_SOURCE_LINK ni true ni false : refus ($CODE), aucun appel" eval '[ "$CODE" = "1" ] && sortie_contient "ORG_SOURCE_LINK" && aucun_appel'
fichier_env avec-dev; printf 'ORG_ACCOUNTS_COOKIE=JSESSIONID\n' >> "$ORG_ENV_FILE"
lance deploy.sh --infra-dev
verifie "ORG_ACCOUNTS_COOKIE au nom d'un cookie de l'application : refus ($CODE), aucun appel" eval '[ "$CODE" = "1" ] && sortie_contient "ORG_ACCOUNTS_COOKIE" && aucun_appel'
fichier_env avec-dev; printf "ORG_ACCOUNTS_COOKIE='mauvais nom'\n" >> "$ORG_ENV_FILE"
lance deploy.sh --infra-dev
verifie "ORG_ACCOUNTS_COOKIE avec une espace : refus ($CODE), aucun appel" eval '[ "$CODE" = "1" ] && sortie_contient "ORG_ACCOUNTS_COOKIE" && aucun_appel'
fichier_env avec-dev; printf 'ORG_POSTGRES_SERVER_NAME=psql-restaure\n' >> "$ORG_ENV_FILE"
lance deploy.sh --infra-dev
verifie "serveur PostgreSQL de remplacement pas encore pris par la production (psql-restaure ≠ psql-essai) : refus ($CODE) qui renvoie à --infra, aucun appel" \
  eval '[ "$CODE" = "1" ] && sortie_contient "psql-restaure" && sortie_contient "deploy.sh --infra " && aucun_appel'

echo "— refus après lecture d'Azure, sans aucune écriture"
etat_neutre; fichier_env avec-dev; export FAUX_GROUPE_ABSENT=1; garde_env
lance deploy.sh --infra-dev
verifie "le groupe de ressources n'existe pas dans l'abonnement : refus ($CODE) qui renvoie à --infra, aucune écriture" \
  eval '[ "$CODE" = "1" ] && sortie_contient "rg-essai" && sortie_contient "deploy.sh --infra " && sans_ecriture && env_intact'
etat_neutre; fichier_env avec-dev; printf 'ORG_POSTGRES_SERVER_NAME=psql-essai\n' >> "$ORG_ENV_FILE"; export FAUX_SERVEUR_ABSENT=1
lance deploy.sh --infra-dev
verifie "serveur PostgreSQL indiqué (ORG_POSTGRES_SERVER_NAME) introuvable : refus ($CODE), aucune écriture" \
  eval '[ "$CODE" = "1" ] && sortie_contient "psql-essai" && sans_ecriture'
etat_neutre
lance deploy.sh --infra-dev
verifie "   le même serveur, présent et déjà celui de la production : transmis au gabarit ($CODE)" \
  eval '[ "$CODE" = "0" ] && journal_contient " postgresServerName=psql-essai "'

echo "— le déploiement du dev échoue"
etat_neutre; fichier_env; printf 'ORG_DEV_ENABLED=true\n' >> "$ORG_ENV_FILE"; export FAUX_DEPLOIEMENT_ECHEC=1 FAUX_SECRET_ABSENT=1; garde_env
lance deploy.sh --infra-dev
verifie "échec signalé ($CODE) ; ni clé, ni URI de redirection, .env.azure intact" \
  eval '[ "$CODE" = "1" ] && journal_sans "rest --method" && journal_sans "ad app" && env_intact'

# ------------------------------------------------------------------------------------------------
echo "— opération en cours sur une application"
etat_neutre; fichier_env avec-dev; export FAUX_OPERATION_EN_COURS="$PROD"
lance deploy.sh --infra-dev
verifie "sur la PRODUCTION (qui ne se termine pas) : le mode ne l'attend pas et provisionne le dev ($CODE)" \
  eval '[ "$CODE" = "0" ] && journal_contient "deployment group create" && ! sortie_contient "Opération en cours" && [ "$(grep -c InProgress "$JOURNAL")" = "1" ]'
verifie "   aucun appel ne nomme la production" sans_production
etat_neutre; export FAUX_OPERATION_EN_COURS="$DEV" FAUX_OPERATION_FIN_APRES=2
lance deploy.sh --infra-dev
verifie "sur le DEV, qui se termine : attendue, puis le dev est provisionné ($CODE)" \
  eval '[ "$CODE" = "0" ] && sortie_contient "Opération en cours" && journal_contient "deployment group create" && [ "$(grep -c InProgress "$JOURNAL")" = "3" ]'
etat_neutre; export FAUX_OPERATION_EN_COURS="$DEV"; garde_env
lance deploy.sh --infra-dev
verifie "sur le DEV, qui ne se termine pas : refus ($CODE), rien n'est provisionné" \
  eval '[ "$CODE" = "1" ] && sortie_contient "$DEV" && journal_sans "deployment group" && [ -z "$(ecritures_azure)" ] && env_intact'

# ------------------------------------------------------------------------------------------------
echo "— paramètres transmis au gabarit : ceux que --infra transmet pour le dev"
etat_neutre
reglages_riches() {
  fichier_env avec-dev
  cat >> "$ORG_ENV_FILE" <<ENV
AZURE_LOCATION=westeurope
ORG_ENTRA_TENANT_ID=tenant-cne
ORG_TENANT_DOMAIN=cne.exemple.invalid
ORG_ADMINS='chef@cne.exemple.invalid,adjointe@cne.exemple.invalid'
ORG_DEV_ADMINS=essayeuse@cne.exemple.invalid
ORG_DEV_MAIL_TO=boite-dev@cne.exemple.invalid
ORG_MAIL_SENDER=envoi@cne.exemple.invalid
ORG_SHAREPOINT_SITE=contoso.sharepoint.com:/sites/club
ORG_SHAREPOINT_LIBRARY='Documents partages'
ORG_DEV_SHAREPOINT_ROOT_FOLDER="Essais/Dev de l'étang"
ORG_POSTGRES_SERVER_NAME=psql-essai
ORG_NAME="Club nautique de l'Étang"
ORG_SHORT_NAME=CNE
ORG_APP_NAME='CNE Agenda'
ORG_SINCE=1902
ORG_WELCOME="Club nautique de l'Étang. Bienvenue à bord !"
ORG_START_EMPTY=true
ORG_SOURCE_URL=https://code.exemple.invalid/cne/agenda
ORG_SHAREPOINT_URL=https://cne.exemple.invalid/sites/accueil
ORG_BACKUP_SHAREPOINT_FOLDER="Sauvegardes de l'Étang"
ORG_SHAREPOINT_PHOTOS_FOLDER=Médias/Photos
ORG_BACKUP_NAME=club-nautique
ORG_SOURCE_LINK=false
ORG_ACCOUNTS_COOKIE=COMPTES_CLUB
ENV
}
reglages_riches; export FAUX_TENANT=tenant-cne FAUX_ARGUMENTS="$TMP/arguments"
: > "$FAUX_ARGUMENTS"; lance deploy.sh --infra; parametres "$FAUX_ARGUMENTS" > "$TMP/parametres-infra"
reglages_riches; garde_env
: > "$FAUX_ARGUMENTS"; lance deploy.sh --infra-dev; parametres "$FAUX_ARGUMENTS" > "$TMP/parametres-infra-dev"
verifie "code de retour 0 ($CODE)" [ "$CODE" = "0" ]
ECARTS="$(grep -vxFf "$TMP/parametres-infra" "$TMP/parametres-infra-dev" | tr '\n' ';')"
verifie "chacun des $(grep -c . "$TMP/parametres-infra-dev") paramètres a la valeur que --infra transmet à main.bicep (un argument chacun)${ECARTS:+ — écarts : $ECARTS}" \
  eval '[ -s "$TMP/parametres-infra-dev" ] && [ -z "$ECARTS" ]'
verifie "   dont : texte avec espaces, apostrophe et accents, dossier d'essai, administrateurs du dev, serveur PostgreSQL, région" \
  eval 'grep -qx "orgWelcome=Club nautique de l'"'"'Étang. Bienvenue à bord !" "$TMP/parametres-infra-dev" && grep -qx "devSharePointRootFolder=Essais/Dev de l'"'"'étang" "$TMP/parametres-infra-dev" && grep -qx "devAdmins=essayeuse@cne.exemple.invalid" "$TMP/parametres-infra-dev" && grep -qx "postgresServerName=psql-essai" "$TMP/parametres-infra-dev" && grep -qx "location=westeurope" "$TMP/parametres-infra-dev" && grep -qx "environmentName=essai" "$TMP/parametres-infra-dev" && grep -qx "orgStartEmpty=true" "$TMP/parametres-infra-dev"'
verifie "   dont : lien SharePoint du menu, dossier des sauvegardes, dossier des photos" \
  eval 'grep -qx "sharePointUrl=https://cne.exemple.invalid/sites/accueil" "$TMP/parametres-infra-dev" && grep -qx "backupSharePointFolder=Sauvegardes de l'"'"'Étang" "$TMP/parametres-infra-dev" && grep -qx "sharePointPhotosFolder=Médias/Photos" "$TMP/parametres-infra-dev"'
verifie "   dont : nom de la sauvegarde (ORG_BACKUP_NAME)" grep -qx "backupName=club-nautique" "$TMP/parametres-infra-dev"
verifie "   dont : lien « Code source » d'« À propos » masqué (ORG_SOURCE_LINK)" grep -qx "orgSourceLink=false" "$TMP/parametres-infra-dev"
verifie "   dont : nom du cookie des comptes mémorisés (ORG_ACCOUNTS_COOKIE)" grep -qx "accountsCookie=COMPTES_CLUB" "$TMP/parametres-infra-dev"
DECLARES="$(sed -n 's/^param \([A-Za-z]*\) .*/\1/p' "$RACINE/infra/dev-only.bicep" | sort | tr '\n' ' ')"
verifie "   ce sont exactement les paramètres que déclare infra/dev-only.bicep, tous transmis" \
  eval '[ -n "$DECLARES" ] && [ "$(cut -d= -f1 "$TMP/parametres-infra-dev" | sort | tr "\n" " ")" = "$DECLARES" ]'
verifie "   rien de la production n'est transmis (image, domaines, push, groupes, adresse, base)" \
  eval '! grep -Eq "^(webImageName|customDomains|fcmServiceAccount|membersGroup|bureauGroup|appUrl|postgresDatabaseName|postgresSkuName|sharePointRootFolder|devEnabled)=" "$TMP/parametres-infra-dev"'
verifie "aucun appel ne nomme la production ; pas d'entra-app.sh ; .env.azure : seules les variables du dev" \
  eval 'sans_production && sans_entra_app && seules_variables_dev_modifiees'

unset FAUX_ARGUMENTS FAUX_TENANT

# ------------------------------------------------------------------------------------------------
echo "— --infra-dev --what-if : aperçu, sans rien modifier"
etat_neutre; fichier_env avec-dev; export FAUX_SECRET_ABSENT=1 FAUX_ARGUMENTS="$TMP/arguments"; garde_env
: > "$FAUX_ARGUMENTS"; lance deploy.sh --infra-dev; parametres "$FAUX_ARGUMENTS" > "$TMP/parametres-reel"
cp "$TMP/env-avant" "$ORG_ENV_FILE"
: > "$FAUX_ARGUMENTS"; lance deploy.sh --infra-dev --what-if; parametres "$FAUX_ARGUMENTS" > "$TMP/parametres-apercu"
verifie "code de retour 0 ($CODE) ; « az deployment group what-if » sur le même groupe et le même gabarit" \
  eval '[ "$CODE" = "0" ] && journal_contient "deployment group what-if --resource-group rg-essai --name gestion-association-dev-essai --template-file $RACINE/infra/dev-only.bicep --parameters "'
verifie "mêmes paramètres que le déploiement réel ($(grep -c . "$TMP/parametres-apercu"))" \
  eval '[ -s "$TMP/parametres-apercu" ] && cmp -s "$TMP/parametres-reel" "$TMP/parametres-apercu"'
verifie "aucune écriture : ni déploiement, ni clé, ni URI de redirection ; .env.azure intact" \
  eval '[ -z "$(ecritures_azure)" ] && journal_sans "deployment group create" && journal_sans "rest --method" && journal_sans "ad app" && env_intact'
verifie "aucun appel ne nomme la production" sans_production
unset FAUX_ARGUMENTS

# ------------------------------------------------------------------------------------------------
echo "— préfixe des noms de ressources (ORG_RESOURCE_PREFIX) et base de dev (ORG_POSTGRES_DEV_DATABASE)"
etat_neutre; fichier_env avec-dev; printf 'ORG_RESOURCE_PREFIX=xyz\n' >> "$ORG_ENV_FILE"; garde_env
for options in "--infra-dev" "--infra-dev --what-if"; do
  # shellcheck disable=SC2086
  lance deploy.sh $options
  verifie "$options, ORG_RESOURCE_PREFIX=xyz alors que l'application de dev connue est $DEV : refus ($CODE) avant tout appel à az, .env.azure intact" \
    eval '[ "$CODE" = "1" ] && aucun_appel && env_intact'
  verifie "   le message nomme AZURE_CONTAINER_APP_DEV_NAME, sa valeur, ORG_RESOURCE_PREFIX et le début attendu (ca-xyz-dev-)" \
    eval 'sortie_contient "AZURE_CONTAINER_APP_DEV_NAME" && sortie_contient "$DEV" && sortie_contient "ORG_RESOURCE_PREFIX" && sortie_contient "ca-xyz-dev-" && sortie_contient "seconde installation"'
done
fichier_env avec-dev; sed -i 's/^AZURE_CONTAINER_APP_DEV_NAME=.*/AZURE_CONTAINER_APP_DEV_NAME=ca-xyz-dev-essai/' "$ORG_ENV_FILE"; garde_env
lance deploy.sh --infra-dev
verifie "application de dev ca-xyz-dev-essai connue et ORG_RESOURCE_PREFIX absent (.env.azure mal converti) : refus ($CODE), aucun appel, .env.azure intact" \
  eval '[ "$CODE" = "1" ] && sortie_contient "ORG_RESOURCE_PREFIX" && sortie_contient "AZURE_CONTAINER_APP_DEV_NAME" && sortie_contient "ca-asso-dev-" && aucun_appel && env_intact'
# Dev jamais créé : seule l'application de PRODUCTION est connue de .env.azure, et le garde-fou la contrôle aussi
export FAUX_APP_PROD="ca-xyz-prodessai" FAUX_APP_DEV="ca-xyz-dev-essai" FAUX_IMAGE_DEV="" FAUX_SECRET_ABSENT=1
for options in "--infra-dev" "--infra-dev --what-if"; do
  # Réglage absent (préfixe par défaut, asso), puis réglé sur un autre préfixe que celui de l'installation
  for attendu in asso abc; do
    fichier_env; printf 'ORG_DEV_ENABLED=true\n' >> "$ORG_ENV_FILE"
    [ "$attendu" = "asso" ] || printf 'ORG_RESOURCE_PREFIX=%s\n' "$attendu" >> "$ORG_ENV_FILE"
    garde_env
    # shellcheck disable=SC2086
    lance deploy.sh $options
    verifie "$options, production ca-xyz-prodessai connue, dev jamais créé, préfixe $attendu : refus ($CODE) avant tout appel à az, .env.azure intact" \
      eval '[ "$CODE" = "1" ] && aucun_appel && env_intact'
    verifie "   le message nomme AZURE_CONTAINER_APP_NAME, sa valeur, ORG_RESOURCE_PREFIX et le début attendu (ca-$attendu-)" \
      eval 'sortie_contient "AZURE_CONTAINER_APP_NAME (ca-xyz-prodessai)" && sortie_contient "ORG_RESOURCE_PREFIX" && sortie_contient "« ca-$attendu- »" && sortie_contient "seconde installation"'
  done
  fichier_env; printf 'ORG_DEV_ENABLED=true\nORG_RESOURCE_PREFIX=xyz\n' >> "$ORG_ENV_FILE"
  # shellcheck disable=SC2086
  lance deploy.sh $options
  verifie "   témoin, ORG_RESOURCE_PREFIX=xyz : le garde-fou se tait, le script continue ($CODE) et transmet resourcePrefix=xyz" \
    eval '[ "$CODE" = "0" ] && ! sortie_contient "seconde installation" && grep -Eq "^deployment group (create|what-if) .* resourcePrefix=xyz " "$JOURNAL"'
done
export FAUX_APP_PROD="$PROD" FAUX_APP_DEV="$DEV"; etat_neutre
fichier_env; printf 'ORG_DEV_ENABLED=true\nORG_RESOURCE_PREFIX=Asso\n' >> "$ORG_ENV_FILE"; garde_env
lance deploy.sh --infra-dev
verifie "ORG_RESOURCE_PREFIX=Asso (majuscule), aucune application de dev connue : refus ($CODE) qui nomme la variable, aucun appel" \
  eval '[ "$CODE" = "1" ] && sortie_contient "ORG_RESOURCE_PREFIX" && aucun_appel && env_intact'
fichier_env avec-dev; printf 'ORG_POSTGRES_DEV_DATABASE=gestion_association\n' >> "$ORG_ENV_FILE"; garde_env
lance deploy.sh --infra-dev
verifie "ORG_POSTGRES_DEV_DATABASE=gestion_association, la base de production : refus ($CODE) qui nomme la variable, aucun appel" \
  eval '[ "$CODE" = "1" ] && sortie_contient "ORG_POSTGRES_DEV_DATABASE" && aucun_appel && env_intact'
# Installation en ca-xyz-… : le préfixe et la base de dev arrivent au gabarit, comme par --infra
export FAUX_APP_PROD="ca-xyz-prodessai" FAUX_APP_DEV="ca-xyz-dev-essai" FAUX_BASE_DEV=autre_dev FAUX_ARGUMENTS="$TMP/arguments"
reglages_xyz() {
  fichier_env avec-dev; sed -i '/^POSTGRES_DATABASE_DEV=/d' "$ORG_ENV_FILE"
  printf 'ORG_RESOURCE_PREFIX=xyz\nORG_POSTGRES_DEV_DATABASE=autre_dev\n' >> "$ORG_ENV_FILE"
}
reglages_xyz
: > "$FAUX_ARGUMENTS"; lance deploy.sh --infra; parametres "$FAUX_ARGUMENTS" > "$TMP/parametres-infra"
reglages_xyz; garde_env
: > "$FAUX_ARGUMENTS"; lance deploy.sh --infra-dev; parametres "$FAUX_ARGUMENTS" > "$TMP/parametres-infra-dev"
verifie "ORG_RESOURCE_PREFIX=xyz, application de dev ca-xyz-dev-essai, ORG_POSTGRES_DEV_DATABASE=autre_dev : accepté ($CODE)" [ "$CODE" = "0" ]
verifie "   resourcePrefix=xyz et devDatabaseName=autre_dev transmis à dev-only.bicep, un argument chacun, comme --infra à main.bicep" \
  eval 'grep -qx "resourcePrefix=xyz" "$TMP/parametres-infra-dev" && grep -qx "devDatabaseName=autre_dev" "$TMP/parametres-infra-dev" && grep -qx "resourcePrefix=xyz" "$TMP/parametres-infra" && grep -qx "devDatabaseName=autre_dev" "$TMP/parametres-infra"'
verifie "   .env.azure : POSTGRES_DATABASE_DEV=autre_dev enregistré, seules les variables du dev modifiées ; base annoncée" \
  eval 'grep -qx "POSTGRES_DATABASE_DEV='"'autre_dev'"'" "$ORG_ENV_FILE" && seules_variables_dev_modifiees && sortie_contient "(base autre_dev)"'
reglages_xyz; garde_env
lance deploy.sh --infra-dev --what-if
verifie "--what-if : l'aperçu cite la base autre_dev et l'application ca-xyz-dev-… dans sa phrase « À y lire » ($CODE)" \
  eval '[ "$CODE" = "0" ] && sortie_contient "À y lire : seules la base autre_dev et l'"'"'application de dev (ca-xyz-dev-…)" && env_intact'
export FAUX_APP_PROD="$PROD" FAUX_APP_DEV="$DEV"; unset FAUX_ARGUMENTS FAUX_BASE_DEV
etat_neutre; fichier_env avec-dev; garde_env
lance deploy.sh --infra-dev --what-if
verifie "--what-if sans réglage : la phrase cite toujours gestion_association_dev et ca-asso-dev-… ($CODE)" \
  eval '[ "$CODE" = "0" ] && sortie_contient "À y lire : seules la base gestion_association_dev et l'"'"'application de dev (ca-asso-dev-…)" && env_intact'

echo "— garde-fou : la base de dev ne correspond pas à celle que connaît .env.azure (une seconde base de dev, vide, serait créée)"
etat_neutre; export FAUX_BASE_DEV=autre_base_dev
base_dev_connue() { fichier_env avec-dev; sed -i 's/^POSTGRES_DATABASE_DEV=.*/POSTGRES_DATABASE_DEV=autre_base_dev/' "$ORG_ENV_FILE"; }
for options in "--infra-dev" "--infra-dev --what-if"; do
  # Base de dev connue sans réglage (ORG_POSTGRES_DEV_DATABASE oublié), puis avec un réglage qui en désigne une autre
  for voulue in gestion_association_dev encore_une_dev; do
    base_dev_connue
    [ "$voulue" = "gestion_association_dev" ] || printf 'ORG_POSTGRES_DEV_DATABASE=%s\n' "$voulue" >> "$ORG_ENV_FILE"
    garde_env
    # shellcheck disable=SC2086
    lance deploy.sh $options
    verifie "$options, base de dev autre_base_dev connue (POSTGRES_DATABASE_DEV), base demandée $voulue : refus ($CODE) avant tout appel à az, .env.azure intact" \
      eval '[ "$CODE" = "1" ] && aucun_appel && env_intact'
    verifie "   le message nomme POSTGRES_DATABASE_DEV et sa valeur, ORG_POSTGRES_DEV_DATABASE et la base demandée" \
      eval 'sortie_contient "POSTGRES_DATABASE_DEV (autre_base_dev)" && sortie_contient "ORG_POSTGRES_DEV_DATABASE" && sortie_contient "« $voulue »" && sortie_contient "seconde base" && sortie_contient "Rien n'"'"'a été provisionné"'
  done
  base_dev_connue; printf 'ORG_POSTGRES_DEV_DATABASE=autre_base_dev\n' >> "$ORG_ENV_FILE"
  # shellcheck disable=SC2086
  lance deploy.sh $options
  verifie "   témoin, ORG_POSTGRES_DEV_DATABASE=autre_base_dev : le garde-fou se tait, le script continue ($CODE) et transmet devDatabaseName=autre_base_dev" \
    eval '[ "$CODE" = "0" ] && ! sortie_contient "seconde base" && grep -Eq "^deployment group (create|what-if) .* devDatabaseName=autre_base_dev " "$JOURNAL"'
done
unset FAUX_BASE_DEV; etat_neutre

# ------------------------------------------------------------------------------------------------
echo "— réglage obligatoire absent de .env.azure : refus avant tout appel à Azure"
etat_neutre
for variable in ORG_ENTRA_TENANT_ID ORG_TENANT_DOMAIN ORG_MEMBERS_GROUP ORG_BUREAU_GROUP ORG_ADMINS ORG_MAIL_SENDER; do
  fichier_env avec-dev; sed -i "/^$variable=/d" "$ORG_ENV_FILE"; garde_env
  lance deploy.sh --infra-dev
  verifie "$variable absente : refus ($CODE) qui la nomme, aucun appel à az, .env.azure intact" \
    eval '[ "$CODE" = "1" ] && sortie_contient "$variable" && sortie_contient "obligatoire" && aucun_appel && env_intact'
done
fichier_env avec-dev; sed -i 's/^ORG_ADMINS=.*/ORG_ADMINS=/' "$ORG_ENV_FILE"; garde_env
lance deploy.sh --infra-dev --what-if
verifie "ORG_ADMINS vide, même pour un aperçu (--what-if) : refus ($CODE), aucun appel à az" \
  eval '[ "$CODE" = "1" ] && sortie_contient "ORG_ADMINS" && aucun_appel && env_intact'
fichier_env avec-dev; garde_env
lance deploy.sh --infra-dev
verifie "ORG_SHAREPOINT_SITE absente : acceptée ($CODE), transmise vide (Documents désactivés)" \
  eval '[ "$CODE" = "0" ] && journal_contient " sharePointSite= "'

# ------------------------------------------------------------------------------------------------
echo "— mode exclusif des autres"
etat_neutre; fichier_env avec-dev
for options in "--infra-dev --dev" "--dev --infra-dev" "--infra-dev --promote" "--infra-dev --infra" "--infra --infra-dev" \
               "--infra-dev --from-prod" "--infra-dev --infra-dev" "--what-if" "--dev --what-if" "--promote --what-if"; do
  # shellcheck disable=SC2086
  lance deploy.sh $options
  verifie "$options : erreur d'usage, code 2 ($CODE), aucun appel à az" eval '[ "$CODE" = "2" ] && aucun_appel'
done
lance deploy.sh --help
verifie "--help : --infra-dev et --what-if présentés" eval '[ "$CODE" = "0" ] && sortie_contient "--infra-dev" && sortie_contient "--what-if" && aucun_appel'

bilan
