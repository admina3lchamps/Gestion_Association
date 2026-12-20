#!/usr/bin/env bash
# Tests des modes de scripts/azure/deploy.sh avec un faux « az » : bash scripts/azure/tests/deploy-modes.sh
# Vérifie en particulier qu'une commande destinée au dev ne touche jamais à la production.
. "$(dirname "$0")/commun.sh"

PROD="$FAUX_APP_PROD"; DEV="$FAUX_APP_DEV"
NOUVELLE="$IMAGE_ESSAI"
ANCIENNE="acressai.azurecr.io/gestion-association:20261120-093000"
PROVISOIRE="mcr.microsoft.com/azuredocs/containerapps-helloworld:latest"
aucun_appel() { [ ! -s "$JOURNAL" ]; }
garde_env() { cp "$ORG_ENV_FILE" "$TMP/env-avant"; }
env_intact() { cmp -s "$ORG_ENV_FILE" "$TMP/env-avant"; }
# Écritures hors de « az config set » (réglage local d'Azure CLI : installation automatique de l'extension containerapp)
ecritures_azure() { ecritures | grep -v '^config set '; }
# Aucun appel d'entra-app.sh : ni lecture des permissions, ni création, ni certificat, ni consentement
sans_entra_app() {
  ! grep -Eq 'requiredResourceAccess|^ad app (list|create|credential|permission)|^ad sp |required-resource-accesses' "$JOURNAL"
}
# Paramètres passés au déploiement (un par ligne) : parametres <fichier FAUX_ARGUMENTS>
parametres() { sed -n '/^--parameters$/,/^--output$/p' "$1" | grep '='; }

echo "— sans option, dev non activé : déploiement de production inchangé"
fichier_env; export FAUX_IMAGE_PROD="$ANCIENNE" FAUX_IMAGE_DEV="" FAUX_DEV_ACTIF=0
lance deploy.sh
verifie "code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "provisionnement avec devEnabled=false" grep -q "deployment sub create.*devEnabled=false" "$JOURNAL"
verifie "image de production conservée pendant le provisionnement" grep -q "deployment sub create.*webImageName=$ANCIENNE" "$JOURNAL"
verifie "construction de l'image" journal_contient "acr build"
verifie "mise à jour de la production" journal_contient "containerapp update --name $PROD"
verifie "VERSION 0.1.53 → 0.1.54 ($(version))" [ "$(version)" = "0.1.54" ]
verifie "point de restauration affiché" sortie_contient "Point de restauration"
verifie "identité de l'association non renseignée : tout est transmis vide (valeurs par défaut de l'application, année non affichée)" \
  journal_contient "orgName= orgShortName= orgAppName= orgSince= "
verifie "accueil, base neuve et code source non renseignés : texte et adresse vides, données d'exemple conservées" \
  journal_contient " orgWelcome= orgStartEmpty=false orgSourceUrl= "
verifie "lien SharePoint du menu, dossiers des sauvegardes et des photos non réglés : transmis vides (Bicep ne pose alors aucune variable : infra-bicep.sh)" \
  journal_contient " orgSourceUrl= sharePointUrl= backupSharePointFolder= sharePointPhotosFolder= --output none"
verifie "réglages obligatoires transmis tels que .env.azure les donne (tenant, domaine, groupes, administrateurs, expéditeur)" \
  eval 'journal_contient " entraTenantId=tenant-essai tenantDomain=essai.invalid " && journal_contient " membersGroup=membres@essai.invalid bureauGroup=bureau@essai.invalid admins=admin@essai.invalid " && journal_contient " mailSender=contact@essai.invalid "'
verifie "base de production par défaut : gestion_association ; déploiement nommé gestion-association-essai" \
  eval 'journal_contient " postgresDatabaseName=gestion_association " && journal_contient "deployment sub create --name gestion-association-essai "'

echo "— --infra : provisionnement seul"
fichier_env; export FAUX_DEV_ACTIF=1
printf 'ORG_DEV_ENABLED=true\n' >> "$ORG_ENV_FILE"
lance deploy.sh --infra
verifie "code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "provisionnement avec devEnabled=true" grep -q "deployment sub create.*devEnabled=true" "$JOURNAL"
verifie "aucune construction" journal_sans "acr build"
verifie "aucune mise à jour d'image" journal_sans "containerapp update"
verifie "clé de chiffrement du dev vérifiée" journal_contient "admin-passwords-key-dev"
verifie "adresse du dev ajoutée aux URI de redirection" journal_contient "https://dev.exemple.invalid/login/oauth2/code/azure"
verifie "VERSION inchangé ($(version))" [ "$(version)" = "0.1.53" ]
verifie "variables du dev enregistrées" grep -q "^AZURE_CONTAINER_APP_DEV_NAME='$DEV'" "$ORG_ENV_FILE"
verifie "message : rien n'a été déployé, et la commande de mise en production est donnée" \
  eval 'sortie_contient "aucune version de l'"'"'application n'"'"'a été construite ni déployée" && sortie_contient "en production : ./scripts/azure/deploy.sh"'
verifie "message : --dev présenté comme l'essai dans le dev, pas comme la suite du déploiement de production" \
  eval 'sortie_contient "dans le dev, sans toucher à la production : ./scripts/azure/deploy.sh --dev" && ! sortie_contient "Y déployer la version de travail"'

echo "— --infra --what-if : aperçu, sans rien modifier"
DOMAINE='[{"name":"www.exemple.invalid","certificateId":"/certificats/www","bindingType":"SniEnabled"}]'
fichier_env avec-dev; garde_env
export FAUX_IMAGE_PROD="$ANCIENNE" FAUX_IMAGE_DEV="$NOUVELLE" FAUX_DEV_ACTIF=1 FAUX_DOMAINES="$DOMAINE" FAUX_ARGUMENTS="$TMP/arguments"
: > "$FAUX_ARGUMENTS"; lance deploy.sh --infra; parametres "$FAUX_ARGUMENTS" > "$TMP/parametres-reel"
cp "$TMP/env-avant" "$ORG_ENV_FILE"
# Une opération en cours sur une application ferait attendre le vrai provisionnement : l'aperçu ne l'attend pas
export FAUX_OPERATION_EN_COURS="$PROD"
: > "$FAUX_ARGUMENTS"; lance deploy.sh --infra --what-if; parametres "$FAUX_ARGUMENTS" > "$TMP/parametres-apercu"
unset FAUX_OPERATION_EN_COURS
verifie "code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "« az deployment sub what-if » : même nom de déploiement, même région, même gabarit que le provisionnement" \
  journal_contient "deployment sub what-if --name gestion-association-essai --location francecentral --template-file"
verifie "mêmes paramètres que le provisionnement réel ($(grep -c . "$TMP/parametres-apercu"))" \
  eval '[ -s "$TMP/parametres-apercu" ] && cmp -s "$TMP/parametres-reel" "$TMP/parametres-apercu"'
verifie "   dont ce qui se lit sur l'installation en place : images des deux applications, domaine personnalisé" \
  eval 'grep -qxF "webImageName=$ANCIENNE" "$TMP/parametres-apercu" && grep -qxF "devImageName=$NOUVELLE" "$TMP/parametres-apercu" && grep -qxF "customDomains=$DOMAINE" "$TMP/parametres-apercu"'
verifie "aucun provisionnement" journal_sans "deployment sub create"
verifie "aucune construction" journal_sans "acr build"
verifie "inscription Entra ID ni lue ni modifiée : pas d'entra-app.sh, aucune URI de redirection" eval 'journal_sans "ad app" && sans_entra_app'
verifie "aucune clé de coffre" journal_sans "rest --method"
verifie "aucune écriture sur Azure, aucune attente d'opération en cours" eval '[ -z "$(ecritures_azure)" ] && journal_sans "InProgress"'
verifie ".env.azure intact" env_intact
verifie "VERSION inchangé ($(version))" [ "$(version)" = "0.1.53" ]
verifie "message : ce qu'il faut lire dans l'aperçu, et rien n'est annoncé comme fait" \
  eval 'sortie_contient "À y lire" && sortie_contient "rien n'"'"'est modifié" && ! sortie_contient "Infrastructure à jour"'
verifie "message : la réserve de --infra-dev --what-if y est aussi (Azure peut ne pas détailler l'application de dev)" \
  eval 'sortie_contient "Azure peut ne pas détailler l'"'"'application de dev" && sortie_contient "diagnostic"'
unset FAUX_DOMAINES
# L'aperçu n'appelle pas entra-app.sh, qui écrit dans Entra ID : l'inscription doit déjà être dans .env.azure
for variable in ORG_ENTRA_CLIENT_ID ORG_ENTRA_CLIENT_CERTIFICATE; do
  fichier_env avec-dev; sed -i "/^$variable=/d" "$ORG_ENV_FILE"; garde_env
  lance deploy.sh --infra --what-if
  verifie "$variable absente : arrêt ($CODE) qui la nomme et renvoie à entra-app.sh, aucun appel à az, .env.azure intact" \
    eval '[ "$CODE" = "1" ] && sortie_contient "$variable" && sortie_contient "./scripts/azure/entra-app.sh" && aucun_appel && env_intact'
done
# Changement de serveur PostgreSQL : le vrai provisionnement le fait confirmer ; l'aperçu ne branche rien
fichier_env avec-dev; printf 'ORG_POSTGRES_SERVER_NAME=psql-restaure\n' >> "$ORG_ENV_FILE"; garde_env
REPONSE="non" lance deploy.sh --infra --what-if
verifie "changement de serveur PostgreSQL : annoncé sans question, l'aperçu porte le serveur demandé ($CODE), .env.azure intact" \
  eval '[ "$CODE" = "0" ] && sortie_contient "Changement de serveur PostgreSQL" && ! sortie_contient "(oui / non)" && journal_contient " postgresServerName=psql-restaure " && journal_sans "deployment sub create" && env_intact'
# Première installation : le groupe de ressources n'existe pas, rien à lire ; l'aperçu montre alors ce qui serait créé
fichier_env; sed -i -E '/^(AZURE_RESOURCE_GROUP|AZURE_CONTAINER_APP_NAME|AZURE_CONTAINER_REGISTRY_NAME|AZURE_CONTAINER_REGISTRY_ENDPOINT|WEB_URI|POSTGRES_SERVER_NAME|POSTGRES_DATABASE)=/d' "$ORG_ENV_FILE"; garde_env
export FAUX_GROUPE_ABSENT=1
lance deploy.sh --infra --what-if
verifie "groupe de ressources absent (première installation) : aperçu rendu ($CODE), aucune image à conserver, .env.azure intact" \
  eval '[ "$CODE" = "0" ] && journal_contient "deployment sub what-if " && journal_contient " webImageName= customDomains=[] " && [ -z "$(ecritures_azure)" ] && env_intact'
unset FAUX_GROUPE_ABSENT; export FAUX_IMAGE_DEV=""
unset FAUX_ARGUMENTS

echo "— --infra : identité d'une autre association transmise à Bicep"
fichier_env; export FAUX_DEV_ACTIF=0 FAUX_ARGUMENTS="$TMP/arguments"
cat >> "$ORG_ENV_FILE" <<'ENV'
ORG_NAME="Club nautique de l'Étang"
ORG_SHORT_NAME=CNE
ORG_APP_NAME='CNE Agenda'
ORG_SINCE=1902
ORG_WELCOME="Club nautique de l'Étang. Bienvenue à bord !"
ORG_START_EMPTY=true
ORG_SOURCE_URL=https://code.exemple.invalid/cne/agenda
ORG_MEMBERS_GROUP=adherents@cne.exemple.invalid
ENV
: > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
verifie "code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "nom avec espaces, apostrophe et accent transmis tel quel, en un seul argument" grep -qx "orgName=Club nautique de l'Étang" "$FAUX_ARGUMENTS"
verifie "sigle, nom de l'application et année transmis" \
  eval 'grep -qx "orgShortName=CNE" "$FAUX_ARGUMENTS" && grep -qx "orgAppName=CNE Agenda" "$FAUX_ARGUMENTS" && grep -qx "orgSince=1902" "$FAUX_ARGUMENTS"'
verifie "texte d'accueil avec espaces, apostrophe et accents transmis tel quel, en un seul argument" \
  grep -qx "orgWelcome=Club nautique de l'Étang. Bienvenue à bord !" "$FAUX_ARGUMENTS"
verifie "base neuve vide et adresse du code source transmises" \
  eval 'grep -qx "orgStartEmpty=true" "$FAUX_ARGUMENTS" && grep -qx "orgSourceUrl=https://code.exemple.invalid/cne/agenda" "$FAUX_ARGUMENTS"'
verifie "groupe des membres (ORG_MEMBERS_GROUP) transmis" grep -qx "membersGroup=adherents@cne.exemple.invalid" "$FAUX_ARGUMENTS"
sed -i 's/^ORG_SINCE=.*/ORG_SINCE=/' "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
verifie "ORG_SINCE vide : transmise vide (année non affichée)" grep -qx "orgSince=" "$FAUX_ARGUMENTS"
sed -i '/^ORG_SINCE=/d' "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
verifie "ORG_SINCE absente : vide aussi (aucune année par défaut)" grep -qx "orgSince=" "$FAUX_ARGUMENTS"
sed -i -e 's/^ORG_START_EMPTY=.*/ORG_START_EMPTY=/' -e 's/^ORG_WELCOME=.*/ORG_WELCOME=/' -e 's/^ORG_SOURCE_URL=.*/ORG_SOURCE_URL=/' "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
verifie "ORG_START_EMPTY, ORG_WELCOME et ORG_SOURCE_URL vides : false, texte et adresse vides" \
  eval 'grep -qx "orgStartEmpty=false" "$FAUX_ARGUMENTS" && grep -qx "orgWelcome=" "$FAUX_ARGUMENTS" && grep -qx "orgSourceUrl=" "$FAUX_ARGUMENTS"'
for valeur in TRUE oui 1; do
  sed -i "s/^ORG_START_EMPTY=.*/ORG_START_EMPTY=$valeur/" "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
  lance deploy.sh --infra
  verifie "ORG_START_EMPTY=$valeur : true" grep -qx "orgStartEmpty=true" "$FAUX_ARGUMENTS"
done
sed -i 's/^ORG_START_EMPTY=.*/ORG_START_EMPTY=non/' "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
verifie "ORG_START_EMPTY=non : false" grep -qx "orgStartEmpty=false" "$FAUX_ARGUMENTS"
sed -i 's/^ORG_START_EMPTY=.*/ORG_START_EMPTY=vrai-ou-faux/' "$ORG_ENV_FILE"
lance deploy.sh --infra
verifie "ORG_START_EMPTY mal saisie : refus ($CODE), la variable et les valeurs admises sont nommées" \
  eval '[ "$CODE" != "0" ] && sortie_contient "ORG_START_EMPTY" && sortie_contient "true" && sortie_contient "false"'
verifie "   aucune écriture, aucun provisionnement" eval 'sans_ecriture && journal_sans "deployment sub create"'
sed -i 's/^ORG_START_EMPTY=.*/ORG_START_EMPTY=false/' "$ORG_ENV_FILE"
for valeur in http://code.exemple.invalid/cne code.exemple.invalid/cne "'https://code.exemple.invalid/mon depot'" https://; do
  sed -i "s#^ORG_SOURCE_URL=.*#ORG_SOURCE_URL=$valeur#" "$ORG_ENV_FILE"
  lance deploy.sh --infra
  verifie "ORG_SOURCE_URL=$valeur : refus ($CODE) qui nomme la variable, aucune écriture, aucun provisionnement" \
    eval '[ "$CODE" != "0" ] && sortie_contient "ORG_SOURCE_URL" && sortie_contient "https://" && sans_ecriture && journal_sans "deployment sub create"'
done
sed -i "s#^ORG_SOURCE_URL=.*#ORG_SOURCE_URL=https://code.exemple.invalid/cne/agenda#" "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
verifie "ORG_SOURCE_URL en https:// : acceptée et transmise ($CODE)" eval '[ "$CODE" = "0" ] && grep -qx "orgSourceUrl=https://code.exemple.invalid/cne/agenda" "$FAUX_ARGUMENTS"'

echo "— --infra : lien SharePoint du menu, dossier des sauvegardes et dossier des photos transmis à Bicep"
verifie "non réglés : les trois paramètres sont transmis vides" \
  eval 'grep -qx "sharePointUrl=" "$FAUX_ARGUMENTS" && grep -qx "backupSharePointFolder=" "$FAUX_ARGUMENTS" && grep -qx "sharePointPhotosFolder=" "$FAUX_ARGUMENTS"'
cat >> "$ORG_ENV_FILE" <<'ENV'
ORG_SHAREPOINT_URL=https://cne.exemple.invalid/sites/accueil
ORG_BACKUP_SHAREPOINT_FOLDER="Sauvegardes de l'Étang"
ORG_SHAREPOINT_PHOTOS_FOLDER=Médias/Photos
ENV
: > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
verifie "réglés : code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "ORG_SHAREPOINT_URL transmise" grep -qx "sharePointUrl=https://cne.exemple.invalid/sites/accueil" "$FAUX_ARGUMENTS"
verifie "ORG_BACKUP_SHAREPOINT_FOLDER (espaces, apostrophe, accent) transmise telle quelle, en un seul argument" \
  grep -qx "backupSharePointFolder=Sauvegardes de l'Étang" "$FAUX_ARGUMENTS"
verifie "ORG_SHAREPOINT_PHOTOS_FOLDER (chemin de deux dossiers) transmise" grep -qx "sharePointPhotosFolder=Médias/Photos" "$FAUX_ARGUMENTS"
# refus_reglage <variable> <valeur correcte> <valeurs refusées, telles qu'écrites dans .env.azure…>
refus_reglage() {
  local variable="$1" correcte="$2" valeur; shift 2
  for valeur in "$@"; do
    sed -i "s#^$variable=.*#$variable=$valeur#" "$ORG_ENV_FILE"
    lance deploy.sh --infra
    verifie "$variable=$valeur : refus ($CODE) qui nomme la variable, aucune écriture, aucun provisionnement" \
      eval '[ "$CODE" != "0" ] && sortie_contient "$variable" && sortie_contient "Rien n'"'"'a été provisionné" && sans_ecriture && journal_sans "deployment sub create"'
  done
  sed -i "s#^$variable=.*#$variable=$correcte#" "$ORG_ENV_FILE"
}
refus_reglage ORG_SHAREPOINT_URL https://cne.exemple.invalid/sites/accueil http://cne.exemple.invalid/sites/accueil cne.exemple.invalid \
  "'https://cne.exemple.invalid/mon site'" https://
refus_reglage ORG_BACKUP_SHAREPOINT_FOLDER Sauvegardes Sauvegardes/2026 "'Sauvegardes: 2026'" .. "'Sauvegardes?'"
refus_reglage ORG_SHAREPOINT_PHOTOS_FOLDER Médias/Photos /Photos Photos/../Secrets "'Photos|2026'" .. Photos//2026 Photos/./2026 \
  un/deux/trois/quatre/cinq Photos. "'~Photos'"
sed -i "s#^ORG_SHAREPOINT_PHOTOS_FOLDER=.*#ORG_SHAREPOINT_PHOTOS_FOLDER='Médias/Photos du club/2026/Été/'#" "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
verifie "ORG_SHAREPOINT_PHOTOS_FOLDER de quatre dossiers, avec espaces et / final : acceptée et transmise ($CODE)" \
  eval '[ "$CODE" = "0" ] && grep -qx "sharePointPhotosFolder=Médias/Photos du club/2026/Été/" "$FAUX_ARGUMENTS"'
sed -i "s#^ORG_SHAREPOINT_PHOTOS_FOLDER=.*#ORG_SHAREPOINT_PHOTOS_FOLDER=Médias/Photos#" "$ORG_ENV_FILE"
: > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
verifie "valeurs correctes rétablies : acceptées et transmises ($CODE)" \
  eval '[ "$CODE" = "0" ] && grep -qx "backupSharePointFolder=Sauvegardes" "$FAUX_ARGUMENTS" && grep -qx "sharePointPhotosFolder=Médias/Photos" "$FAUX_ARGUMENTS"'
unset FAUX_ARGUMENTS

echo "— --dev : uniquement l'application de dev"
fichier_env avec-dev; export FAUX_IMAGE_PROD="$ANCIENNE" FAUX_IMAGE_DEV="$PROVISOIRE"
lance deploy.sh --dev
verifie "code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "construction de l'image" journal_contient "acr build"
verifie "étiquette v<version>-<date>-<commit>" grep -Eq "acr build.*--image gestion-association:v0\.1\.53-[0-9]{8}-[0-9]{6}-[0-9a-f]{7,}(-modif)? " "$JOURNAL"
verifie "mise à jour du dev" journal_contient "containerapp update --name $DEV"
verifie "aucun provisionnement" journal_sans "deployment sub create"
verifie "aucun appel ne nomme la production" journal_sans "$PROD"
verifie "VERSION inchangé ($(version))" [ "$(version)" = "0.1.53" ]

echo "— --dev alors que le dev n'existe pas"
fichier_env
lance deploy.sh --dev
verifie "refus ($CODE)" [ "$CODE" != "0" ]
verifie "message : comment l'activer" sortie_contient "ORG_DEV_ENABLED=true"
verifie "message : --infra" sortie_contient "--infra"
verifie "aucune écriture" sans_ecriture

echo "— --dev --from-prod : l'image de production dans le dev"
fichier_env avec-dev; export FAUX_IMAGE_PROD="$NOUVELLE" FAUX_IMAGE_DEV="$PROVISOIRE"
lance deploy.sh --dev --from-prod
verifie "code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "dev mis à jour avec l'image de production" journal_contient "containerapp update --name $DEV --resource-group rg-essai --image $NOUVELLE"
verifie "aucune construction" journal_sans "acr build"
verifie "production non modifiée" journal_sans "containerapp update --name $PROD"

echo "— dernière révision de production en échec : seule la révision prête fait foi"
FAUX_DERNIERE_EN_ECHEC="$PROD" lance deploy.sh --dev --from-prod
verifie "seule l'image prête est recopiée ($CODE)" journal_contient "containerapp update --name $DEV --resource-group rg-essai --image $NOUVELLE"
verifie "pas d'écriture en production" journal_sans "containerapp update --name $PROD"
FAUX_REVISION_ILLISIBLE="$PROD" lance deploy.sh --dev --from-prod
verifie "lecture impossible : refus" [ "$CODE" != 0 ]
verifie "pas de repli sur l'image demandée" sans_ecriture
FAUX_MODE_MULTIPLE="$PROD" lance deploy.sh --dev --from-prod
verifie "trafic potentiellement partagé : pas de copie hasardeuse" sans_ecriture
FAUX_DERNIERE_EN_ECHEC="$PROD" lance deploy.sh --infra --what-if
verifie "le provisionnement garde l'image prête" journal_contient "webImageName=$NOUVELLE "

echo "— --dev --from-prod avec une image de production sans garde-fous"
fichier_env avec-dev; export FAUX_IMAGE_PROD="$ANCIENNE"
lance deploy.sh --dev --from-prod
verifie "refus ($CODE)" [ "$CODE" != "0" ]
verifie "aucune écriture" sans_ecriture

echo "— --promote : l'image du dev en production"
fichier_env avec-dev; export FAUX_IMAGE_PROD="$ANCIENNE" FAUX_IMAGE_DEV="$NOUVELLE"
FAUX_LISTE_EN_ECHEC=1 lance deploy.sh --promote
verifie "code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "promotion sans droit de lister les applications du groupe" journal_sans "containerapp list"
verifie "production mise à jour avec l'image du dev" journal_contient "containerapp update --name $PROD --resource-group rg-essai --image $NOUVELLE"
verifie "aucune construction" journal_sans "acr build"
verifie "aucun provisionnement" journal_sans "deployment sub create"
verifie "VERSION incrémenté ($(version))" [ "$(version)" = "0.1.54" ]
verifie "point de restauration (instant UTC) affiché" grep -Eq "Point de restauration.*[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z" <<< "$SORTIE"

echo "— production réservée au commit propre de main essayé dans le dev"
for image in "${NOUVELLE/0.1.53/0.1.52}" "${NOUVELLE%-*}-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" \
             "$NOUVELLE-modif" "$NOUVELLE-essai" "${NOUVELLE/acressai/autre}"; do
  fichier_env avec-dev
  FAUX_IMAGE_DEV="$image" lance deploy.sh --promote
  verifie "image refusée : $image" [ "$CODE" != 0 ]
  verifie "aucune écriture" sans_ecriture
  verifie "pas d'incrément de VERSION" [ "$(version)" = "0.1.53" ]
done
git -C "$DEPOT_GIT" switch -qc essai || exit 1
fichier_env avec-dev
lance deploy.sh --promote
verifie "même commit sur une branche d'essai : refus" [ "$CODE" != 0 ]
verifie "aucune écriture" sans_ecriture
lance deploy.sh --dev
verifie "construction permise dans le dev ($CODE), étiquette non promouvable" journal_contient "$COMMIT_ESSAI-essai "
git -C "$DEPOT_GIT" switch -q main || exit 1
touch "$DEPOT_GIT/non-suivi"
fichier_env avec-dev
lance deploy.sh --promote
verifie "fichier non suivi : aucune promotion" sans_ecriture
git -C "$DEPOT_GIT" add non-suivi
lance deploy.sh
verifie "changement indexé : aucun provisionnement de production" sans_ecriture
lance deploy.sh --dev
verifie "essai avec changements locaux autorisé et signalé" journal_contient "$COMMIT_ESSAI-modif "
git -C "$DEPOT_GIT" rm -qf non-suivi || exit 1
fichier_env avec-dev
FAUX_BASCULE="$DEV" lance deploy.sh --promote
verifie "dev remplacé pendant les contrôles : aucune mise en production" sans_ecriture

echo "— --promote alors que le dev porte l'image provisoire"
fichier_env avec-dev; export FAUX_IMAGE_DEV="$PROVISOIRE"
lance deploy.sh --promote
verifie "refus ($CODE)" [ "$CODE" != "0" ]
verifie "aucune écriture" sans_ecriture
verifie "VERSION inchangé ($(version))" [ "$(version)" = "0.1.53" ]

echo "— --promote alors que le dev n'existe pas"
fichier_env
lance deploy.sh --promote
verifie "refus ($CODE)" [ "$CODE" != "0" ]
verifie "aucune écriture" sans_ecriture

# ------------------------------------------------------------------------------------------------
echo "— préfixe des noms de ressources (ORG_RESOURCE_PREFIX) et base de dev (ORG_POSTGRES_DEV_DATABASE)"
export FAUX_IMAGE_PROD="$ANCIENNE" FAUX_IMAGE_DEV="" FAUX_DEV_ACTIF=0 FAUX_ARGUMENTS="$TMP/arguments"
for mode in "" "--infra"; do
  fichier_env; : > "$FAUX_ARGUMENTS"
  # shellcheck disable=SC2086
  lance deploy.sh $mode
  verifie "deploy.sh ${mode:-(sans option)}, aucun des deux réglages, application $PROD connue de .env.azure : accepté ($CODE), garde-fou muet" \
    eval '[ "$CODE" = "0" ] && ! sortie_contient "ORG_RESOURCE_PREFIX" && journal_contient "deployment sub create"'
  verifie "   valeurs par défaut transmises : resourcePrefix=asso, devDatabaseName=gestion_association_dev" \
    eval 'grep -qx "resourcePrefix=asso" "$FAUX_ARGUMENTS" && grep -qx "devDatabaseName=gestion_association_dev" "$FAUX_ARGUMENTS"'
done
fichier_env; printf 'ORG_RESOURCE_PREFIX=\nORG_POSTGRES_DEV_DATABASE=\n' >> "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
verifie "les deux réglages présents mais vides : valeurs par défaut ($CODE)" \
  eval '[ "$CODE" = "0" ] && grep -qx "resourcePrefix=asso" "$FAUX_ARGUMENTS" && grep -qx "devDatabaseName=gestion_association_dev" "$FAUX_ARGUMENTS"'
export FAUX_APP_PROD="ca-xyz-prodessai" FAUX_APP_DEV="ca-xyz-dev-essai" FAUX_DEV_ACTIF=1 FAUX_BASE_DEV=autre_dev
fichier_env; printf 'ORG_RESOURCE_PREFIX=xyz\nORG_POSTGRES_DEV_DATABASE=autre_dev\nORG_DEV_ENABLED=true\n' >> "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
verifie "ORG_RESOURCE_PREFIX=xyz, application ca-xyz-prodessai connue : accepté ($CODE), resourcePrefix=xyz transmis" \
  eval '[ "$CODE" = "0" ] && grep -qx "resourcePrefix=xyz" "$FAUX_ARGUMENTS"'
verifie "ORG_POSTGRES_DEV_DATABASE=autre_dev : devDatabaseName=autre_dev transmis, POSTGRES_DATABASE_DEV enregistrée, base annoncée" \
  eval 'grep -qx "devDatabaseName=autre_dev" "$FAUX_ARGUMENTS" && grep -qx "POSTGRES_DATABASE_DEV='"'autre_dev'"'" "$ORG_ENV_FILE" && sortie_contient "(base autre_dev)"'
verifie "   les deux s'insèrent avant orgName= : la fin de la liste des paramètres ne change pas" \
  journal_contient " resourcePrefix=xyz devDatabaseName=autre_dev orgName= orgShortName= "
unset FAUX_BASE_DEV; export FAUX_DEV_ACTIF=0
# refus <libellé> [mode] : la commande s'arrête avant tout appel à Azure, en nommant $VARIABLE
refus() {
  garde_env
  # shellcheck disable=SC2086
  lance deploy.sh ${2:-}
  verifie "$1 : refus ($CODE) qui nomme $VARIABLE, aucun appel à az, aucun provisionnement, .env.azure et VERSION intacts" \
    eval '[ "$CODE" != "0" ] && sortie_contient "$VARIABLE" && sortie_contient "Rien n'"'"'a été provisionné" && sans_ecriture && journal_sans "deployment sub create" && aucun_appel && env_intact && [ "$(version)" = "0.1.53" ]'
}
VARIABLE=ORG_RESOURCE_PREFIX
for valeur in Asso 1abc huitcars a-b assé "'x y'"; do
  for mode in "" "--infra"; do
    # Aucune application connue (première installation) : le garde-fou n'a rien à dire, seule la valeur est en cause
    fichier_env; sed -i '/^AZURE_CONTAINER_APP_NAME=/d' "$ORG_ENV_FILE"; printf 'ORG_RESOURCE_PREFIX=%s\n' "$valeur" >> "$ORG_ENV_FILE"
    refus "deploy.sh ${mode:-(sans option)}, ORG_RESOURCE_PREFIX=$valeur (minuscules et chiffres, une lettre d'abord, 7 caractères au plus)" "$mode"
  done
done
fichier_env; printf 'ORG_RESOURCE_PREFIX=septcar\n' >> "$ORG_ENV_FILE"; sed -i 's/^AZURE_CONTAINER_APP_NAME=.*/AZURE_CONTAINER_APP_NAME=ca-septcar-prodessai/' "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
verifie "ORG_RESOURCE_PREFIX=septcar (7 caractères) : accepté ($CODE)" eval '[ "$CODE" = "0" ] && grep -qx "resourcePrefix=septcar" "$FAUX_ARGUMENTS"'
VARIABLE=ORG_POSTGRES_DEV_DATABASE
fichier_env; printf 'ORG_RESOURCE_PREFIX=xyz\nORG_POSTGRES_DEV_DATABASE=essai\n' >> "$ORG_ENV_FILE"
refus "ORG_POSTGRES_DEV_DATABASE=essai (ne finit pas par _dev)" --infra
fichier_env; printf 'ORG_RESOURCE_PREFIX=xyz\nORG_POSTGRES_DATABASE=gestion_association\nORG_POSTGRES_DEV_DATABASE=gestion_association\n' >> "$ORG_ENV_FILE"
refus "ORG_POSTGRES_DEV_DATABASE=gestion_association, la base de production (ORG_POSTGRES_DATABASE)" --infra
fichier_env; printf 'ORG_RESOURCE_PREFIX=xyz\nORG_POSTGRES_DATABASE=essai_dev\nORG_POSTGRES_DEV_DATABASE=essai_dev\n' >> "$ORG_ENV_FILE"
refus "ORG_POSTGRES_DEV_DATABASE=essai_dev alors que la base de production s'appelle aussi essai_dev" --infra
fichier_env; printf 'ORG_RESOURCE_PREFIX=xyz\nORG_POSTGRES_DEV_DATABASE=gestion_association\n' >> "$ORG_ENV_FILE"
refus "ORG_POSTGRES_DEV_DATABASE=gestion_association, base de production par défaut (ORG_POSTGRES_DATABASE absente)"

echo "— garde-fou : le préfixe ne correspond pas à l'installation connue de .env.azure (une seconde installation serait créée)"
VARIABLE=ORG_RESOURCE_PREFIX
for mode in "" "--infra" "--infra --what-if"; do
  # .env.azure d'une installation en ca-xyz-… où ORG_RESOURCE_PREFIX a été oublié
  fichier_env; garde_env
  # shellcheck disable=SC2086
  lance deploy.sh $mode
  verifie "deploy.sh ${mode:-(sans option)}, application ca-xyz-prodessai connue et ORG_RESOURCE_PREFIX absent : refus ($CODE) avant tout appel à az, .env.azure intact" \
    eval '[ "$CODE" = "1" ] && sortie_contient "ORG_RESOURCE_PREFIX" && [ ! -s "$JOURNAL" ] && env_intact'
  verifie "   le message nomme l'application connue, sa variable et le début attendu ; VERSION inchangé" \
    eval 'sortie_contient "ca-xyz-prodessai" && sortie_contient "AZURE_CONTAINER_APP_NAME" && sortie_contient "ca-asso-" && sortie_contient "seconde installation" && [ "$(version)" = "0.1.53" ]'
done
export FAUX_APP_PROD="$PROD" FAUX_APP_DEV="$DEV" FAUX_DEV_ACTIF=0
fichier_env; printf 'ORG_RESOURCE_PREFIX=xyz\n' >> "$ORG_ENV_FILE"
refus "application $PROD connue et ORG_RESOURCE_PREFIX=xyz"
fichier_env avec-dev; sed -i 's/^AZURE_CONTAINER_APP_NAME=.*/AZURE_CONTAINER_APP_NAME=ca-xyz-prodessai/' "$ORG_ENV_FILE"
export FAUX_IMAGE_PROD="$ANCIENNE" FAUX_IMAGE_DEV="$NOUVELLE"
lance deploy.sh --promote
verifie "les commandes qui ne provisionnent pas ne sont pas concernées : --promote accepté ($CODE)" \
  eval '[ "$CODE" = "0" ] && ! sortie_contient "ORG_RESOURCE_PREFIX" && journal_contient "containerapp update --name ca-xyz-prodessai "'

echo "— garde-fou : la base ne correspond pas à celle que connaît .env.azure (une seconde base, vide, serait créée)"
export FAUX_IMAGE_PROD="$ANCIENNE" FAUX_IMAGE_DEV="" FAUX_DEV_ACTIF=0
for mode in "" "--infra" "--infra --what-if"; do
  # .env.azure d'une installation dont la base s'appelle autre_base, où ORG_POSTGRES_DATABASE a été oublié
  fichier_env; sed -i 's/^POSTGRES_DATABASE=.*/POSTGRES_DATABASE=autre_base/' "$ORG_ENV_FILE"
  VARIABLE=ORG_POSTGRES_DATABASE
  refus "deploy.sh ${mode:-(sans option)}, base autre_base connue (POSTGRES_DATABASE) et ORG_POSTGRES_DATABASE absent" "$mode"
  verifie "   le message nomme POSTGRES_DATABASE et sa valeur, ORG_POSTGRES_DATABASE et la base qui serait provisionnée" \
    eval 'sortie_contient "POSTGRES_DATABASE (autre_base)" && sortie_contient "« gestion_association »" && sortie_contient "seconde base"'
  printf 'ORG_POSTGRES_DATABASE=autre_base\n' >> "$ORG_ENV_FILE"
  # shellcheck disable=SC2086
  lance deploy.sh $mode
  verifie "   témoin, ORG_POSTGRES_DATABASE=autre_base : le garde-fou se tait, le script continue ($CODE) et transmet postgresDatabaseName=autre_base" \
    eval '[ "$CODE" = "0" ] && ! sortie_contient "seconde base" && journal_contient " postgresDatabaseName=autre_base "'
done
fichier_env; sed -i 's/^POSTGRES_DATABASE=.*/POSTGRES_DATABASE=autre_base/' "$ORG_ENV_FILE"; printf 'ORG_POSTGRES_DATABASE=encore_une\n' >> "$ORG_ENV_FILE"
refus "base autre_base connue et ORG_POSTGRES_DATABASE=encore_une" --infra
# Partie dev du provisionnement complet : même contrôle sur la base de dev
export FAUX_DEV_ACTIF=1 FAUX_BASE_DEV=autre_base_dev
base_dev_connue() { fichier_env avec-dev; sed -i 's/^POSTGRES_DATABASE_DEV=.*/POSTGRES_DATABASE_DEV=autre_base_dev/' "$ORG_ENV_FILE"; }
for mode in "" "--infra"; do
  base_dev_connue
  VARIABLE=ORG_POSTGRES_DEV_DATABASE
  refus "deploy.sh ${mode:-(sans option)}, dev activé, base de dev autre_base_dev connue (POSTGRES_DATABASE_DEV) et ORG_POSTGRES_DEV_DATABASE absent" "$mode"
  verifie "   le message nomme POSTGRES_DATABASE_DEV et sa valeur, ORG_POSTGRES_DEV_DATABASE et la base qui serait provisionnée" \
    eval 'sortie_contient "POSTGRES_DATABASE_DEV (autre_base_dev)" && sortie_contient "« gestion_association_dev »" && sortie_contient "seconde base"'
done
base_dev_connue; printf 'ORG_POSTGRES_DEV_DATABASE=autre_base_dev\n' >> "$ORG_ENV_FILE"
lance deploy.sh --infra
verifie "   témoin, ORG_POSTGRES_DEV_DATABASE=autre_base_dev : le script continue ($CODE) et transmet devDatabaseName=autre_base_dev" \
  eval '[ "$CODE" = "0" ] && ! sortie_contient "seconde base" && journal_contient " devDatabaseName=autre_base_dev "'
export FAUX_DEV_ACTIF=0; unset FAUX_BASE_DEV
base_dev_connue; sed -i 's/^ORG_DEV_ENABLED=.*/ORG_DEV_ENABLED=false/' "$ORG_ENV_FILE"
lance deploy.sh --infra
verifie "   dev désactivé (ORG_DEV_ENABLED=false) : aucune base de dev n'est provisionnée, le script continue ($CODE)" \
  eval '[ "$CODE" = "0" ] && ! sortie_contient "seconde base" && journal_contient " devEnabled=false "'
fichier_env avec-dev
lance deploy.sh --infra
verifie "installation aux noms par défaut (gestion_association, gestion_association_dev), aucun réglage : garde-fou muet ($CODE)" \
  eval '[ "$CODE" = "0" ] && ! sortie_contient "seconde base" && journal_contient " devDatabaseName=gestion_association_dev orgName= "'
export FAUX_IMAGE_PROD="$ANCIENNE" FAUX_IMAGE_DEV="$NOUVELLE"
unset FAUX_ARGUMENTS

echo "— nom de la sauvegarde (ORG_BACKUP_NAME) : transmis à Bicep, refusé s'il ne peut pas nommer un fichier"
export FAUX_IMAGE_PROD="$ANCIENNE" FAUX_IMAGE_DEV="" FAUX_DEV_ACTIF=0 FAUX_ARGUMENTS="$TMP/arguments"
for mode in "" "--infra" "--infra --what-if"; do
  fichier_env; : > "$FAUX_ARGUMENTS"
  # shellcheck disable=SC2086
  lance deploy.sh $mode
  verifie "deploy.sh ${mode:-(sans option)}, ORG_BACKUP_NAME absent : transmis vide ($CODE ; Bicep ne pose alors aucune variable : infra-bicep.sh)" \
    eval '[ "$CODE" = "0" ] && grep -qx "backupName=" "$FAUX_ARGUMENTS"'
  fichier_env; printf 'ORG_BACKUP_NAME=club-nautique\n' >> "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
  # shellcheck disable=SC2086
  lance deploy.sh $mode
  verifie "deploy.sh ${mode:-(sans option)}, ORG_BACKUP_NAME=club-nautique : accepté ($CODE), backupName=club-nautique transmis" \
    eval '[ "$CODE" = "0" ] && grep -qx "backupName=club-nautique" "$FAUX_ARGUMENTS"'
  verifie "   il s'insère avant orgName= et avant les deux paramètres précédents : la fin de la liste des paramètres ne change pas" \
    journal_contient " backupName=club-nautique resourcePrefix=asso devDatabaseName=gestion_association_dev orgName= orgShortName= "
done
fichier_env; printf 'ORG_BACKUP_NAME=\n' >> "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
verifie "ORG_BACKUP_NAME présent mais vide : transmis vide ($CODE)" eval '[ "$CODE" = "0" ] && grep -qx "backupName=" "$FAUX_ARGUMENTS"'
QUARANTE="a123456789b123456789c123456789d123456789"
fichier_env; printf 'ORG_BACKUP_NAME=%s\n' "$QUARANTE" >> "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
verifie "ORG_BACKUP_NAME de 40 caractères : accepté ($CODE)" eval '[ "$CODE" = "0" ] && grep -qx "backupName=$QUARANTE" "$FAUX_ARGUMENTS"'
fichier_env; printf 'ORG_BACKUP_NAME=7-club\n' >> "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
verifie "ORG_BACKUP_NAME=7-club (un chiffre d'abord) : accepté ($CODE)" eval '[ "$CODE" = "0" ] && grep -qx "backupName=7-club" "$FAUX_ARGUMENTS"'
unset FAUX_ARGUMENTS
VARIABLE=ORG_BACKUP_NAME
for valeur in a/b "'Deux Mots'" -x "${QUARANTE}e" Club club_nautique club.nautique été; do
  for mode in "" "--infra" "--infra --what-if"; do
    fichier_env; printf 'ORG_BACKUP_NAME=%s\n' "$valeur" >> "$ORG_ENV_FILE"
    refus "deploy.sh ${mode:-(sans option)}, ORG_BACKUP_NAME=$valeur (minuscules, chiffres et tirets, pas de tiret d'abord, 40 caractères au plus)" "$mode"
  done
done
export FAUX_IMAGE_PROD="$ANCIENNE" FAUX_IMAGE_DEV="$NOUVELLE"

echo "— lien « Code source » d'« À propos » (ORG_SOURCE_LINK) : transmis à Bicep, refusé s'il n'est ni true ni false"
export FAUX_IMAGE_PROD="$ANCIENNE" FAUX_IMAGE_DEV="" FAUX_DEV_ACTIF=0 FAUX_ARGUMENTS="$TMP/arguments"
for mode in "" "--infra" "--infra --what-if"; do
  fichier_env; : > "$FAUX_ARGUMENTS"
  # shellcheck disable=SC2086
  lance deploy.sh $mode
  verifie "deploy.sh ${mode:-(sans option)}, ORG_SOURCE_LINK absent : transmis vide ($CODE ; Bicep ne pose alors aucune variable, le lien reste affiché : infra-bicep.sh)" \
    eval '[ "$CODE" = "0" ] && grep -qx "orgSourceLink=" "$FAUX_ARGUMENTS"'
  fichier_env; printf 'ORG_SOURCE_LINK=false\n' >> "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
  # shellcheck disable=SC2086
  lance deploy.sh $mode
  verifie "deploy.sh ${mode:-(sans option)}, ORG_SOURCE_LINK=false : accepté ($CODE), orgSourceLink=false transmis" \
    eval '[ "$CODE" = "0" ] && grep -qx "orgSourceLink=false" "$FAUX_ARGUMENTS"'
  verifie "   il s'insère avant backupName= : la fin de la liste des paramètres ne change pas" \
    journal_contient " orgSourceLink=false backupName= resourcePrefix=asso devDatabaseName=gestion_association_dev orgName= orgShortName= "
done
fichier_env; printf 'ORG_SOURCE_LINK=\n' >> "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
lance deploy.sh --infra
verifie "ORG_SOURCE_LINK présent mais vide : transmis vide ($CODE)" eval '[ "$CODE" = "0" ] && grep -qx "orgSourceLink=" "$FAUX_ARGUMENTS"'
# Mêmes valeurs que l'application (config/SourceCode) : true ou false, casse et espaces indifférents ; transmises en minuscules
for essai in "true|true" "TRUE|true" "True|true" "' true '|true" "FALSE|false" "False|false" "' FALSE '|false"; do
  fichier_env; printf 'ORG_SOURCE_LINK=%s\n' "${essai%%|*}" >> "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
  lance deploy.sh --infra
  verifie "ORG_SOURCE_LINK=${essai%%|*} : accepté ($CODE), orgSourceLink=${essai##*|} transmis" \
    eval '[ "$CODE" = "0" ] && grep -qx "orgSourceLink=${essai##*|}" "$FAUX_ARGUMENTS"'
done
unset FAUX_ARGUMENTS
VARIABLE=ORG_SOURCE_LINK
for valeur in non oui 0 1 faux vrai-ou-faux "'true false'"; do
  for mode in "" "--infra" "--infra --what-if"; do
    fichier_env; printf 'ORG_SOURCE_LINK=%s\n' "$valeur" >> "$ORG_ENV_FILE"
    refus "deploy.sh ${mode:-(sans option)}, ORG_SOURCE_LINK=$valeur (ni true ni false)" "$mode"
    verifie "   le message donne les valeurs admises" eval 'sortie_contient "true" && sortie_contient "false"'
  done
done
export FAUX_IMAGE_PROD="$ANCIENNE" FAUX_IMAGE_DEV="$NOUVELLE"

echo "— nom du cookie des comptes mémorisés (ORG_ACCOUNTS_COOKIE) : transmis à Bicep, refusé s'il est mal formé ou réservé"
export FAUX_IMAGE_PROD="$ANCIENNE" FAUX_IMAGE_DEV="" FAUX_DEV_ACTIF=0 FAUX_ARGUMENTS="$TMP/arguments"
for mode in "" "--infra" "--infra --what-if"; do
  fichier_env; : > "$FAUX_ARGUMENTS"
  # shellcheck disable=SC2086
  lance deploy.sh $mode
  verifie "deploy.sh ${mode:-(sans option)}, ORG_ACCOUNTS_COOKIE absent : transmis vide ($CODE ; Bicep ne pose alors aucune variable, le cookie garde son nom par défaut : infra-bicep.sh)" \
    eval '[ "$CODE" = "0" ] && grep -qx "accountsCookie=" "$FAUX_ARGUMENTS"'
  fichier_env; printf 'ORG_ACCOUNTS_COOKIE=COMPTES_CLUB\n' >> "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
  # shellcheck disable=SC2086
  lance deploy.sh $mode
  verifie "deploy.sh ${mode:-(sans option)}, ORG_ACCOUNTS_COOKIE=COMPTES_CLUB : accepté ($CODE), accountsCookie=COMPTES_CLUB transmis" \
    eval '[ "$CODE" = "0" ] && grep -qx "accountsCookie=COMPTES_CLUB" "$FAUX_ARGUMENTS"'
  verifie "   il s'insère avant orgSourceLink= : la fin de la liste des paramètres ne change pas" \
    journal_contient " accountsCookie=COMPTES_CLUB orgSourceLink= backupName= resourcePrefix=asso devDatabaseName=gestion_association_dev orgName= orgShortName= "
done
# Même règle que l'application (security/AccountSwitchService) : une lettre, puis lettres, chiffres, « _ » et « - »,
# 64 caractères au plus ; espaces autour ignorés ; vide ou espaces seuls = non réglé
SOIXANTE_QUATRE="A123456789b123456789C123456789d123456789E123456789f123456789_-64"
for essai in "|" "' '|" "COMPTES_CLUB|COMPTES_CLUB" "' COMPTES_CLUB '|COMPTES_CLUB" "ORG_ACCOUNTS|ORG_ACCOUNTS" "x|x" \
    "Comptes-Club_2|Comptes-Club_2" "$SOIXANTE_QUATRE|$SOIXANTE_QUATRE" "JSESSIONID2|JSESSIONID2" "XSRF-TOKENS|XSRF-TOKENS"; do
  fichier_env; printf 'ORG_ACCOUNTS_COOKIE=%s\n' "${essai%%|*}" >> "$ORG_ENV_FILE"; : > "$FAUX_ARGUMENTS"
  lance deploy.sh --infra
  verifie "ORG_ACCOUNTS_COOKIE=${essai%%|*} : accepté ($CODE), accountsCookie=${essai##*|} transmis" \
    eval '[ "$CODE" = "0" ] && grep -qx "accountsCookie=${essai##*|}" "$FAUX_ARGUMENTS"'
done
unset FAUX_ARGUMENTS
VARIABLE=ORG_ACCOUNTS_COOKIE
for valeur in JSESSIONID jsessionid XSRF-TOKEN xsrf-token "'mauvais nom'" "'nom;autre'" 1COMPTES _COMPTES -COMPTES \
    "${SOIXANTE_QUATRE}x" comptés nom.point a/b; do
  for mode in "" "--infra" "--infra --what-if"; do
    fichier_env; printf 'ORG_ACCOUNTS_COOKIE=%s\n' "$valeur" >> "$ORG_ENV_FILE"
    refus "deploy.sh ${mode:-(sans option)}, ORG_ACCOUNTS_COOKIE=$valeur (une lettre, puis lettres, chiffres, « _ » et « - », 64 caractères au plus, hors JSESSIONID et XSRF-TOKEN)" "$mode"
  done
done
export FAUX_IMAGE_PROD="$ANCIENNE" FAUX_IMAGE_DEV="$NOUVELLE"

echo "— option inconnue"
fichier_env
lance deploy.sh --prod
verifie "code de retour 2 ($CODE)" [ "$CODE" = "2" ]
verifie "aucun appel à az" [ ! -s "$JOURNAL" ]
lance deploy.sh --infra --from-prod
verifie "--from-prod sans --dev : code de retour 2 ($CODE)" [ "$CODE" = "2" ]
verifie "aucun appel à az" [ ! -s "$JOURNAL" ]
for options in "--what-if" "--dev --what-if" "--promote --what-if"; do
  # shellcheck disable=SC2086
  lance deploy.sh $options
  verifie "$options : code de retour 2 ($CODE), le message nomme les deux modes qui admettent --what-if, aucun appel à az" \
    eval '[ "$CODE" = "2" ] && sortie_contient "--what-if ne s'"'"'utilise qu'"'"'avec --infra-dev ou --infra" && aucun_appel'
done

echo "— --help"
lance deploy.sh --help
verifie "code de retour 0 ($CODE), aucun appel à az" eval '[ "$CODE" = "0" ] && aucun_appel'
verifie "l'aide présente --infra --what-if, et toujours --promote (dernière ligne)" \
  eval 'sortie_contient "--infra --what-if" && sortie_contient "--promote"'

bilan
