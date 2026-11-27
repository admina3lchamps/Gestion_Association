#!/usr/bin/env bash
# Tests des modes de scripts/azure/deploy.sh avec un faux « az » : bash scripts/azure/tests/deploy-modes.sh
# Vérifie en particulier qu'une commande destinée au dev ne touche jamais à la production.
. "$(dirname "$0")/commun.sh"

PROD="$FAUX_APP_PROD"; DEV="$FAUX_APP_DEV"
NOUVELLE="acressai.azurecr.io/gestion-association:v0.1.54-20261201-101500-abc1234"
ANCIENNE="acressai.azurecr.io/gestion-association:20261120-093000"
PROVISOIRE="mcr.microsoft.com/azuredocs/containerapps-helloworld:latest"
aucun_appel() { [ ! -s "$JOURNAL" ]; }
garde_env() { cp "$ORG_ENV_FILE" "$TMP/env-avant"; }
env_intact() { cmp -s "$ORG_ENV_FILE" "$TMP/env-avant"; }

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

echo "— --dev --from-prod avec une image de production sans garde-fous"
fichier_env avec-dev; export FAUX_IMAGE_PROD="$ANCIENNE"
lance deploy.sh --dev --from-prod
verifie "refus ($CODE)" [ "$CODE" != "0" ]
verifie "aucune écriture" sans_ecriture

echo "— --promote : l'image du dev en production"
fichier_env avec-dev; export FAUX_IMAGE_PROD="$ANCIENNE" FAUX_IMAGE_DEV="$NOUVELLE"
lance deploy.sh --promote
verifie "code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "production mise à jour avec l'image du dev" journal_contient "containerapp update --name $PROD --resource-group rg-essai --image $NOUVELLE"
verifie "aucune construction" journal_sans "acr build"
verifie "aucun provisionnement" journal_sans "deployment sub create"
verifie "VERSION incrémenté ($(version))" [ "$(version)" = "0.1.54" ]
verifie "point de restauration (instant UTC) affiché" grep -Eq "Point de restauration.*[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z" <<< "$SORTIE"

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
for mode in "" "--infra"; do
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
for mode in "" "--infra"; do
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

echo "— option inconnue"
fichier_env
lance deploy.sh --prod
verifie "code de retour 2 ($CODE)" [ "$CODE" = "2" ]
verifie "aucun appel à az" [ ! -s "$JOURNAL" ]
lance deploy.sh --infra --from-prod
verifie "--from-prod sans --dev : code de retour 2 ($CODE)" [ "$CODE" = "2" ]
verifie "aucun appel à az" [ ! -s "$JOURNAL" ]

bilan
