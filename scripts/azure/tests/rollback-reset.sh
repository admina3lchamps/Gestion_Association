#!/usr/bin/env bash
# Tests de scripts/azure/rollback.sh et scripts/azure/dev-reset.sh avec un faux « az » :
#   bash scripts/azure/tests/rollback-reset.sh
. "$(dirname "$0")/commun.sh"

PROD="$FAUX_APP_PROD"; DEV="$FAUX_APP_DEV"
A="acressai.azurecr.io/gestion-association:v0.1.52-20261110-090000-aaaaaaa"
B="acressai.azurecr.io/gestion-association:v0.1.53-20261120-090000-bbbbbbb"
C="acressai.azurecr.io/gestion-association:v0.1.54-20261201-090000-ccccccc"
TROIS="$(printf '2026-11-10T09:05:00\t%s\n2026-11-20T09:05:00\t%s\n2026-12-01T09:05:00\t%s\n' "$A" "$B" "$C")"
ligne() { grep -nF -- "$1" "$JOURNAL" | head -1 | cut -d: -f1; }

echo "— rollback.sh : retour à la version précédente de la production"
fichier_env avec-dev; export FAUX_REVISIONS="$TROIS" FAUX_IMAGE_PROD="$C" FAUX_IMAGE_DEV="$C"
lance rollback.sh --yes
verifie "code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "les trois versions sont affichées" sh -c 'printf "%s" "$0" | grep -q "v0.1.52-" && printf "%s" "$0" | grep -q "v0.1.53-" && printf "%s" "$0" | grep -q "v0.1.54-"' "$SORTIE"
verifie "production remise sur l'image précédente" journal_contient "containerapp update --name $PROD --resource-group rg-essai --image $B"
verifie "la base n'est pas touchée" journal_sans "postgres"
verifie "le dev n'est pas touché" journal_sans "containerapp update --name $DEV"
verifie "VERSION inchangé ($(version))" [ "$(version)" = "0.1.53" ]

echo "— rollback.sh --dev"
lance rollback.sh --dev --yes
verifie "code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "dev remis sur l'image précédente" journal_contient "containerapp update --name $DEV --resource-group rg-essai --image $B"
verifie "aucun appel ne nomme la production" journal_sans "$PROD"

echo "— rollback.sh --image : version choisie"
lance rollback.sh --yes --image "$A"
verifie "image choisie" journal_contient "containerapp update --name $PROD --resource-group rg-essai --image $A"
lance rollback.sh --yes --image "acressai.azurecr.io/gestion-association:inconnue"
verifie "image absente des révisions : refus ($CODE)" [ "$CODE" != "0" ]
verifie "aucune écriture" sans_ecriture

echo "— retour guidé : écarter une tentative qui n'a jamais été prête"
export FAUX_REVISIONS="$(printf '2026-11-01\t%s\tDeprovisioned\tStopped\tNone\t2026-11-02\n2026-11-03\t%s\tFailed\tFailed\tUnhealthy\n2026-11-04\t%s\n' "$A" "$B" "$C")"
lance rollback.sh --list
verifie "liste sans confirmation et sans écriture" [ "$CODE" = 0 ]
verifie "aucune écriture" sans_ecriture
verifie "la liste distingue la révision prête" sortie_contient "$PROD--stable"
verifie "une révision refusée est identifiable" sortie_contient "Failed"
REPONSE=oui lance rollback.sh
verifie "retour vers l'image fonctionnelle, même inactive" journal_contient "containerapp update --name $PROD --resource-group rg-essai --image $A"
lance rollback.sh --image "$B" --yes
verifie "pas de retour forcé vers la tentative en échec" sans_ecriture
verifie "refus explicite" [ "$CODE" != 0 ]
FAUX_DERNIERE_EN_ECHEC="$PROD" lance rollback.sh --yes
verifie "la dernière tentative n'a pas pris le relais : ne pas remplacer la révision prête" sans_ecriture
FAUX_BASCULE="$PROD" REPONSE=oui lance rollback.sh
verifie "révision changée pendant la confirmation : abandon" [ "$CODE" != 0 ]
verifie "aucune écriture concurrente" sans_ecriture
FAUX_REVISIONS="$(printf '2026-11-01\t%s\tProvisioning\tProcessing\tNone\n2026-11-02\t%s\tProvisioned\tDegraded\tUnhealthy\n2026-11-03\t%s\n' "$A" "$B" "$C")" lance rollback.sh --yes
verifie "pas d'image saine antérieure : aucune écriture" sans_ecriture
FAUX_REVISIONS="$(printf '2026-11-01\t%s\tProvisioned\tUnknown\t-\n2026-11-03\t%s\n' "$A" "$C")" lance rollback.sh --yes
verifie "état inconnu : ne pas recommander l'image" sans_ecriture
FAUX_REVISIONS="$(printf '2026-11-01\t%s\n2026-11-02\t%s\n' 'mcr.microsoft.com/azuredocs/containerapps-helloworld:latest' "$C")" lance rollback.sh --yes
verifie "pas de retour à l'image provisoire" sans_ecriture

echo "— rollback.sh : aucune version précédente"
export FAUX_REVISIONS="$(printf '2026-12-01T09:05:00\t%s\n' "$C")"
lance rollback.sh --yes
verifie "une seule révision : refus ($CODE)" [ "$CODE" != "0" ]
verifie "message" sortie_contient "aucune version précédente"
verifie "aucune écriture" sans_ecriture
export FAUX_REVISIONS="$(printf '2026-11-20T09:05:00\t%s\n2026-12-01T09:05:00\t%s\n' "$C" "$C")"
lance rollback.sh --yes
verifie "deux révisions de même image : refus ($CODE)" [ "$CODE" != "0" ]
verifie "aucune écriture" sans_ecriture

echo "— rollback.sh : confirmation refusée"
export FAUX_REVISIONS="$TROIS"
REPONSE="non" lance rollback.sh
verifie "refus ($CODE)" [ "$CODE" != "0" ]
verifie "aucune écriture" sans_ecriture
REPONSE="oui" lance rollback.sh
verifie "réponse « oui » : retour effectué" journal_contient "containerapp update --name $PROD --resource-group rg-essai --image $B"

echo "— rollback.sh --dev alors que le dev n'existe pas, et option inconnue"
fichier_env
lance rollback.sh --dev --yes
verifie "refus ($CODE)" [ "$CODE" != "0" ]
verifie "aucune écriture" sans_ecriture
lance rollback.sh --prod
verifie "option inconnue : code de retour 2 ($CODE)" [ "$CODE" = "2" ]
verifie "aucun appel à az" [ ! -s "$JOURNAL" ]

echo "— dev-reset.sh : base de dev recréée (Azure CLI actuelle : la base s'y nomme par --name)"
fichier_env avec-dev; export FAUX_VERROU="" FAUX_IMAGE_DEV="$C"
lance dev-reset.sh --yes
verifie "code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "base de dev supprimée" journal_contient "postgres flexible-server db delete --resource-group rg-essai --server-name psql-essai --name gestion_association_dev"
verifie "base de dev recréée (UTF8, en_US.utf8)" grep -q "postgres flexible-server db create .*--name gestion_association_dev .*--charset UTF8 .*--collation en_US.utf8" "$JOURNAL"
verifie "application de dev arrêtée avant, relancée après" sh -c '[ "$1" -lt "$2" ] && [ "$2" -lt "$3" ] && [ "$3" -lt "$4" ]' _ \
  "$(ligne "/stop?")" "$(ligne "db delete --resource-group")" "$(ligne "db create --resource-group")" "$(ligne "/start?")"
verifie "la base de production n'est jamais nommée" sh -c '! grep -Eq "gestion_association( |$)" "$0"' "$JOURNAL"
verifie "l'application de production n'est jamais nommée" journal_sans "$PROD"

echo "— dev-reset.sh : Azure CLI en version LTS (la base s'y nomme par --database-name)"
FAUX_CLI_LTS=1 lance dev-reset.sh --yes
verifie "base de dev supprimée puis recréée ($CODE)" eval '[ "$CODE" = "0" ] \
  && journal_contient "db delete --resource-group rg-essai --server-name psql-essai --database-name gestion_association_dev" \
  && journal_contient "db create --resource-group rg-essai --server-name psql-essai --database-name gestion_association_dev"'

echo "— dev-reset.sh : reprise après une remise à zéro interrompue"
FAUX_BASE_ABSENTE=1 lance dev-reset.sh --yes
verifie "base déjà absente : recréée sans suppression ($CODE)" eval '[ "$CODE" = "0" ] && journal_sans "db delete --resource-group" && journal_contient "db create --resource-group"'
FAUX_APP_ARRETEE=1 lance dev-reset.sh --yes
verifie "application déjà arrêtée : aucun arrêt redemandé, base recréée, application relancée ($CODE)" \
  eval '[ "$CODE" = "0" ] && journal_sans "/stop?" && journal_contient "db create --resource-group" && journal_contient "/start?"'

echo "— dev-reset.sh : version d'Azure CLI non reconnue"
for commande in create delete; do
  FAUX_AIDE_INCOMPLETE="$commande" lance dev-reset.sh --yes
  verifie "option inconnue pour db $commande : refus ($CODE)" [ "$CODE" != "0" ]
  verifie "aucun arrêt ni modification de la base" sans_ecriture
done

echo "— dev-reset.sh : refus"
REPONSE="non" lance dev-reset.sh
verifie "confirmation refusée ($CODE)" [ "$CODE" != "0" ]
verifie "aucune écriture" sans_ecriture
sed -i '/^POSTGRES_DATABASE_DEV=/d' "$ORG_ENV_FILE"
lance dev-reset.sh --yes
verifie "base de dev non renseignée : refus ($CODE)" [ "$CODE" != "0" ]
verifie "aucune écriture" sans_ecriture
echo "POSTGRES_DATABASE_DEV=gestion_association" >> "$ORG_ENV_FILE"
lance dev-reset.sh --yes
verifie "base de dev = base de production : refus ($CODE)" [ "$CODE" != "0" ]
verifie "aucune écriture" sans_ecriture
sed -i '/^POSTGRES_DATABASE_DEV=/d' "$ORG_ENV_FILE"; echo "POSTGRES_DATABASE_DEV=autre_base" >> "$ORG_ENV_FILE"
lance dev-reset.sh --yes
verifie "nom qui ne finit pas par _dev : refus ($CODE)" [ "$CODE" != "0" ]
verifie "aucune écriture" sans_ecriture

echo "— dev-reset.sh : groupe de ressources verrouillé"
fichier_env avec-dev; export FAUX_VERROU="protection"
lance dev-reset.sh --yes
verifie "refus ($CODE)" [ "$CODE" != "0" ]
verifie "commande pour lever le verrou" sortie_contient "az lock delete --name protection --resource-group rg-essai"
verifie "commande à relancer" sortie_contient "dev-reset.sh"
verifie "commande pour remettre le verrou" sortie_contient "az lock create --name protection --resource-group rg-essai --lock-type CanNotDelete"
verifie "le script ne lève pas le verrou lui-même" journal_sans "lock delete"
verifie "aucune écriture" sans_ecriture

bilan
