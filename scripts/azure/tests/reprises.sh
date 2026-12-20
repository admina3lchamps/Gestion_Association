#!/usr/bin/env bash
# Cas d'échec des scripts de déploiement : révision qui ne démarre pas, serveur PostgreSQL de remplacement, lecture en
# échec, remise à zéro interrompue. Lancement : bash scripts/azure/tests/reprises.sh (aucun appel à Azure).
set -u
. "$(dirname "${BASH_SOURCE[0]}")/commun.sh"
PROD="$FAUX_APP_PROD"; DEV="$FAUX_APP_DEV"
A="acressai.azurecr.io/gestion-association:v0.1.52-20261120-090000-aaaaaaa"
B="$IMAGE_ESSAI"
DEUX="$(printf '2026-11-20T09:05:00\t%s\n2026-12-01T09:05:00\t%s\n' "$A" "$B")"

echo "— --promote : la nouvelle révision de production ne démarre jamais"
fichier_env avec-dev; export FAUX_IMAGE_PROD="$A" FAUX_IMAGE_DEV="$B"
FAUX_DEMARRAGE=attente lance deploy.sh --promote
verifie "échec annoncé ($CODE)" [ "$CODE" != "0" ]
verifie "pas de succès annoncé" eval '! sortie_contient "Application en ligne"'
verifie "VERSION inchangé" [ "$(version)" = "0.1.53" ]
verifie "diagnostic et retour vers l'image précise d'avant la tentative" sortie_contient "rollback.sh --image $A"
verifie "progression visible pendant l'attente" sortie_contient "30/60"

echo "— --promote : Azure signale l'échec ou le journal identifie un blocage Flyway"
fichier_env avec-dev
FAUX_DEMARRAGE=echec lance deploy.sh --promote
verifie "échec terminal : ne pas attendre le délai complet" [ "$(grep -c "^containerapp show --name $PROD " "$JOURNAL")" -lt 10 ]
verifie "échec signalé" [ "$CODE" != 0 ]
verifie "aucune deuxième mise à jour automatique" [ "$(grep -c '^containerapp update ' "$JOURNAL")" = 1 ]
verifie "aucune modification de VERSION" [ "$(version)" = 0.1.53 ]
fichier_env avec-dev
FAUX_DEMARRAGE=attente FAUX_CONSOLE=$'confidentiel-essai\nDetected applied migration not resolved locally: 69.\nDetected applied migration not resolved locally: 70.' lance deploy.sh --promote
verifie "échec Flyway annoncé" [ "$CODE" != 0 ]
verifie "diagnostic Flyway sans attendre dix minutes" [ "$(grep -c "^containerapp show --name $PROD " "$JOURNAL")" -lt 12 ]
verifie "première migration identifiée" sortie_contient "not resolved locally: 69"
verifie "deuxième migration identifiée" sortie_contient "not resolved locally: 70"
verifie "pas de journal brut" test "${SORTIE#*confidentiel-essai}" = "$SORTIE"
verifie "journaux limités à la tentative de production" journal_contient "logs show -n $PROD -g rg-essai --revision $PROD--"

echo "— --promote : une ancienne révision ou une mise à jour concurrente répond à la place de l'image attendue"
for etat in ancienne remplacee autre-image; do
  fichier_env avec-dev
  FAUX_DEMARRAGE="$etat" lance deploy.sh --promote
  verifie "$etat : échec malgré la réponse HTTP 200" [ "$CODE" != 0 ]
  verifie "$etat : VERSION inchangé" [ "$(version)" = 0.1.53 ]
done
fichier_env avec-dev
FAUX_DEMARRAGE=transitoire lance deploy.sh --promote
verifie "une sonde momentanément en échec ne bloque pas une révision ensuite prête" [ "$CODE" = 0 ]
verifie "VERSION incrémenté une fois" [ "$(version)" = 0.1.54 ]

echo "— contrôles de santé avant et après promotion"
fichier_env avec-dev
FAUX_REVISION_DEGRADEE="$DEV" lance deploy.sh --promote
verifie "révision de dev dégradée, même si une sonde répond : aucune promotion" sans_ecriture
fichier_env avec-dev
FAUX_SONDE_URL=dev.exemple.invalid FAUX_HTTP=503 lance deploy.sh --promote
verifie "dev indisponible : aucune écriture" sans_ecriture
FAUX_SONDE_URL=prod.exemple.invalid FAUX_CORPS='<html>indisponible</html>' lance deploy.sh --promote
verifie "page 200 autre que la sonde : échec" [ "$CODE" != 0 ]
verifie "retour manuel proposé" sortie_contient "rollback.sh --image $A"
verifie "pas de retour forcé" [ "$(grep -c '^containerapp update ' "$JOURNAL")" = 1 ]
verifie "VERSION inchangé" [ "$(version)" = 0.1.53 ]
for panne in erreur vide Deleting; do
  fichier_env avec-dev
  FAUX_ETAT_APP="$panne" lance deploy.sh --promote
  verifie "état de l'application inconnu ($panne) : promotion refusée" [ "$CODE" != 0 ]
  verifie "état de l'application inconnu ($panne) : aucune écriture" sans_ecriture
done
fichier_env avec-dev
FAUX_ETAT_APP=Failed lance deploy.sh --promote
verifie "une opération terminée en échec ne bloque pas une nouvelle promotion saine" [ "$CODE" = 0 ]

echo "— rollback.sh : la version remise ne démarre jamais"
export FAUX_REVISIONS="$DEUX" FAUX_IMAGE_PROD="$B"
FAUX_DEMARRAGE=echec lance rollback.sh --yes
verifie "la version demandée a été essayée" journal_contient "containerapp update --name $PROD"
verifie "échec annoncé ($CODE)" [ "$CODE" != "0" ]
verifie "pas de succès annoncé" eval '! sortie_contient "Version remise en service"'

echo "— --promote : la dernière version du dev n'a jamais démarré"
fichier_env avec-dev; export FAUX_IMAGE_PROD="$A" FAUX_IMAGE_DEV="$B" FAUX_REVISION_NON_PRETE="$DEV"
lance deploy.sh --promote
verifie "refus ($CODE)" [ "$CODE" != "0" ]
verifie "explication" sortie_contient "n'a pas démarré"
verifie "aucune écriture" sans_ecriture
verifie "VERSION inchangé" [ "$(version)" = "0.1.53" ]
export FAUX_REVISION_NON_PRETE=""

echo "— --promote : l'image du dev est déjà en production"
fichier_env avec-dev; export FAUX_IMAGE_PROD="$B" FAUX_IMAGE_DEV="$B"
lance deploy.sh --promote
verifie "refus ($CODE)" [ "$CODE" != "0" ]
verifie "explication" sortie_contient "déjà en production"
verifie "aucune écriture" sans_ecriture
verifie "VERSION inchangé" [ "$(version)" = "0.1.53" ]

echo "— --infra : serveur PostgreSQL de remplacement introuvable"
fichier_env avec-dev; export FAUX_IMAGE_PROD="$A" FAUX_IMAGE_DEV="$B" FAUX_DEV_ACTIF=1 FAUX_SERVEUR_ABSENT=1
echo "ORG_POSTGRES_SERVER_NAME=psql-restaure" >> "$ORG_ENV_FILE"
REPONSE="oui" lance deploy.sh --infra
verifie "refus ($CODE)" [ "$CODE" != "0" ]
verifie "explication" sortie_contient "psql-restaure"
verifie "aucun provisionnement" journal_sans "deployment sub create"
export FAUX_SERVEUR_ABSENT=0

echo "— --infra : changement de serveur PostgreSQL"
REPONSE="non" lance deploy.sh --infra
verifie "sans confirmation : refus ($CODE)" [ "$CODE" != "0" ]
verifie "rappel du retour arrière préalable" sortie_contient "rollback.sh"
verifie "aucun provisionnement" journal_sans "deployment sub create"
REPONSE="oui" lance deploy.sh --infra
verifie "confirmé : provisionnement ($CODE)" [ "$CODE" = "0" ]
verifie "sur le serveur demandé" journal_contient "postgresServerName=psql-restaure"
sed -i '/^ORG_POSTGRES_SERVER_NAME=/d;/^POSTGRES_SERVER_NAME=/d' "$ORG_ENV_FILE"
printf 'ORG_POSTGRES_SERVER_NAME=psql-essai\nPOSTGRES_SERVER_NAME=psql-essai\n' >> "$ORG_ENV_FILE"
REPONSE="non" lance deploy.sh --infra
verifie "même serveur qu'au dernier déploiement : pas de question ($CODE)" [ "$CODE" = "0" ]

echo "— --infra : lecture de l'image de production en échec"
fichier_env avec-dev; export FAUX_LISTE_EN_ECHEC=1
lance deploy.sh --infra
verifie "arrêt ($CODE)" [ "$CODE" != "0" ]
verifie "aucun provisionnement" journal_sans "deployment sub create"
export FAUX_LISTE_EN_ECHEC=0

echo "— --infra : domaines personnalisés liés à la production"
DOMAINE='[{"name":"planning.exemple.invalid","certificateId":"certificat-gere","bindingType":"SniEnabled"}]'
fichier_env avec-dev; export FAUX_IMAGE_PROD="$A" FAUX_IMAGE_DEV="$B" FAUX_DEV_ACTIF=1 FAUX_DOMAINES="$DOMAINE"
lance deploy.sh --infra
verifie "domaine lié repris tel quel dans le provisionnement ($CODE)" eval '[ "$CODE" = "0" ] && journal_contient "customDomains=$DOMAINE"'
export FAUX_DOMAINES=null
lance deploy.sh --infra
verifie "lecture réussie, aucun domaine : provisionnement sans domaine ($CODE)" eval '[ "$CODE" = "0" ] && journal_contient "customDomains=[]"'
export FAUX_DOMAINES=""
lance deploy.sh --infra
verifie "lecture réussie, réponse vide (application pas encore créée) : provisionnement sans domaine ($CODE)" eval '[ "$CODE" = "0" ] && journal_contient "customDomains=[]"'

echo "— --infra et production : lecture des domaines personnalisés en échec (elle seule)"
export FAUX_DOMAINES="$DOMAINE" FAUX_DOMAINES_EN_ECHEC=1
lance deploy.sh --infra
verifie "--infra : arrêt ($CODE)" [ "$CODE" != "0" ]
verifie "--infra : explication" sortie_contient "Lecture des domaines personnalisés impossible"
verifie "--infra : aucun provisionnement (les domaines ne sont pas retirés)" journal_sans "deployment sub create"
lance deploy.sh
verifie "production : arrêt ($CODE)" [ "$CODE" != "0" ]
verifie "production : aucun provisionnement" journal_sans "deployment sub create"
verifie "production : aucune image construite ni déployée" eval 'journal_sans "acr build" && journal_sans "containerapp update"'
verifie "production : VERSION inchangé" [ "$(version)" = "0.1.53" ]

echo "— --infra et production : la lecture du groupe de ressources échoue sans dire s'il existe (erreur passagère)"
export FAUX_DOMAINES_EN_ECHEC=0 FAUX_GROUPE_ILLISIBLE=1
lance deploy.sh --infra
verifie "--infra : arrêt ($CODE)" [ "$CODE" != "0" ]
verifie "--infra : explication, avec le message d'Azure" eval 'sortie_contient "Lecture du groupe de ressources rg-essai impossible" && sortie_contient "TooManyRequests"'
verifie "--infra : aucun provisionnement (ni l'image ni les domaines en place ne sont retirés)" journal_sans "deployment sub create"
lance deploy.sh
verifie "production : arrêt ($CODE)" [ "$CODE" != "0" ]
verifie "production : aucun provisionnement" journal_sans "deployment sub create"
verifie "production : aucune image construite ni déployée" eval 'journal_sans "acr build" && journal_sans "containerapp update"'
verifie "production : VERSION inchangé" [ "$(version)" = "0.1.53" ]
export FAUX_GROUPE_ILLISIBLE=0

echo "— premier déploiement : le groupe de ressources n'existe pas encore (rien à conserver, rien n'est relu)"
fichier_env; sed -i '/^AZURE_RESOURCE_GROUP=/d;/^AZURE_CONTAINER_/d;/^WEB_URI=/d;/^POSTGRES_/d' "$ORG_ENV_FILE" # rien n'a encore été provisionné
export FAUX_IMAGE_PROD="" FAUX_IMAGE_DEV="" FAUX_DEV_ACTIF=0 FAUX_GROUPE_ABSENT=1 FAUX_DOMAINES_EN_ECHEC=1 FAUX_SECRET_ABSENT=1
lance deploy.sh --infra
verifie "--infra, groupe introuvable (code 3) : provisionnement sans image ni domaine ($CODE)" eval '[ "$CODE" = "0" ] && journal_contient "webImageName= customDomains=[] "'
verifie "--infra : les domaines ne sont pas relus" journal_sans "customDomains |"
verifie "--infra : clé de chiffrement créée (secret absent du coffre neuf)" journal_contient "rest --method put"
export FAUX_GROUPE_ABSENT=message
lance deploy.sh --infra
verifie "--infra, groupe introuvable (message d'Azure) : provisionnement sans image ni domaine ($CODE)" eval '[ "$CODE" = "0" ] && journal_contient "webImageName= customDomains=[] "'
fichier_env; sed -i '/^AZURE_RESOURCE_GROUP=/d;/^AZURE_CONTAINER_/d;/^WEB_URI=/d;/^POSTGRES_/d' "$ORG_ENV_FILE" # rien n'a encore été provisionné
export FAUX_GROUPE_ABSENT=1
lance deploy.sh
verifie "production : premier déploiement mené à bien ($CODE)" eval '[ "$CODE" = "0" ] && journal_contient "webImageName= customDomains=[] " && journal_contient "acr build" && journal_contient "containerapp update"'
verifie "production : clé de chiffrement créée, VERSION incrémenté" eval 'journal_contient "rest --method put" && [ "$(version)" = "0.1.54" ]'
export FAUX_GROUPE_ABSENT=0 FAUX_DOMAINES_EN_ECHEC=0 FAUX_DOMAINES="" FAUX_SECRET_ABSENT=0
fichier_env
lance deploy.sh
verifie "production : groupe créé, application pas encore (lectures réussies et vides) : mené à bien ($CODE)" eval '[ "$CODE" = "0" ] && journal_contient "webImageName= customDomains=[] " && [ "$(version)" = "0.1.54" ]'
unset FAUX_DOMAINES FAUX_DOMAINES_EN_ECHEC FAUX_GROUPE_ABSENT FAUX_GROUPE_ILLISIBLE

echo "— --infra : une sortie du déploiement est illisible (erreur passagère), ou vide"
fichier_env avec-dev; export FAUX_IMAGE_PROD="$A" FAUX_IMAGE_DEV="$B" FAUX_DEV_ACTIF=1
lance deploy.sh --infra # sorties lisibles : le fichier prend sa forme enregistrée (valeurs entre apostrophes)
cp "$ORG_ENV_FILE" "$TMP/env-avant"
for sortie in AZURE_RESOURCE_GROUP POSTGRES_DATABASE_DEV AZURE_KEY_VAULT_NAME; do
  export FAUX_SORTIE_ILLISIBLE="$sortie"
  lance deploy.sh --infra
  verifie "$sortie illisible : arrêt ($CODE)" [ "$CODE" != "0" ]
  verifie "$sortie illisible : explication" sortie_contient "illisibles : .env.azure n'a pas été modifié"
  verifie "$sortie illisible : .env.azure intact" cmp -s "$ORG_ENV_FILE" "$TMP/env-avant"
  verifie "$sortie illisible : ni clé de chiffrement ni URI de redirection" eval 'journal_sans "keyvault show" && journal_sans "ad app update"'
done
unset FAUX_SORTIE_ILLISIBLE
FAUX_APP_PROD="" lance deploy.sh --infra
verifie "nom de l'application de production vide : arrêt, .env.azure intact ($CODE)" eval '[ "$CODE" != "0" ] && cmp -s "$ORG_ENV_FILE" "$TMP/env-avant" && journal_sans "keyvault show"'
lance deploy.sh --infra
verifie "sorties lisibles : mené à bien, .env.azure inchangé ($CODE)" eval '[ "$CODE" = "0" ] && cmp -s "$ORG_ENV_FILE" "$TMP/env-avant"'

echo "— clé de chiffrement : la vérification du secret échoue sans dire s'il existe (erreur passagère)"
fichier_env avec-dev; export FAUX_IMAGE_PROD="$A" FAUX_IMAGE_DEV="$B" FAUX_DEV_ACTIF=1 FAUX_SECRET_ILLISIBLE=1
lance keyvault-key.sh rg-essai kv-essai
verifie "keyvault-key.sh : arrêt ($CODE)" [ "$CODE" != "0" ]
verifie "keyvault-key.sh : explication, avec le message d'Azure" eval 'sortie_contient "Vérification de la clé de chiffrement impossible" && sortie_contient "TooManyRequests"'
verifie "keyvault-key.sh : aucune clé créée ni remplacée" eval 'journal_sans "rest --method put" && sans_ecriture'
lance deploy.sh --infra
verifie "--infra : arrêt ($CODE)" [ "$CODE" != "0" ]
verifie "--infra : aucune clé créée ni remplacée" journal_sans "rest --method put"
lance deploy.sh --infra-dev
verifie "--infra-dev : arrêt ($CODE)" [ "$CODE" != "0" ]
verifie "--infra-dev : aucune clé créée ni remplacée" journal_sans "rest --method put"
lance deploy.sh
verifie "production : arrêt ($CODE)" [ "$CODE" != "0" ]
verifie "production : aucune clé créée ni remplacée, aucune image construite ni déployée" eval 'journal_sans "rest --method put" && journal_sans "acr build" && journal_sans "containerapp update"'
verifie "production : VERSION inchangé" [ "$(version)" = "0.1.53" ]
export FAUX_SECRET_ILLISIBLE=0

echo "— clé de chiffrement : créée seulement quand son absence est certaine"
export FAUX_SECRET_ABSENT=1
lance keyvault-key.sh rg-essai kv-essai
verifie "secret introuvable (code 3) : clé créée ($CODE)" eval '[ "$CODE" = "0" ] && journal_contient "rest --method put --url https://management.azure.com/subscriptions/0/resourceGroups/rg-essai/providers/Microsoft.KeyVault/vaults/kv-essai/secrets/admin-passwords-key?"'
export FAUX_SECRET_ABSENT=message
lance keyvault-key.sh rg-essai kv-essai
verifie "secret introuvable (message d'Azure) : clé créée ($CODE)" eval '[ "$CODE" = "0" ] && journal_contient "rest --method put"'
export FAUX_SECRET_ABSENT=0
lance keyvault-key.sh rg-essai kv-essai
verifie "secret présent : conservé, jamais remplacé ($CODE)" eval '[ "$CODE" = "0" ] && sortie_contient "déjà présent" && journal_sans "rest --method put"'
lance deploy.sh --infra
verifie "--infra, secrets présents : provisionnement mené à bien, aucune clé créée ni remplacée ($CODE)" eval '[ "$CODE" = "0" ] && journal_sans "rest --method put"'

echo "— production : l'application de dev a une opération en cours qui ne se termine pas"
fichier_env avec-dev; export FAUX_IMAGE_PROD="$A" FAUX_IMAGE_DEV="$B" FAUX_DEV_ACTIF=1 FAUX_OPERATION_EN_COURS="$DEV"
lance deploy.sh
verifie "arrêt ($CODE)" [ "$CODE" != "0" ]
verifie "application nommée" sortie_contient "$DEV"
verifie "aucun provisionnement" journal_sans "deployment sub create"
verifie "aucune image construite ni déployée" eval 'journal_sans "acr build" && journal_sans "containerapp update"'
verifie "VERSION inchangé" [ "$(version)" = "0.1.53" ]

echo "— production : l'opération en cours se termine pendant l'attente"
export FAUX_OPERATION_FIN_APRES=2
lance deploy.sh
verifie "déploiement mené à bien ($CODE)" [ "$CODE" = "0" ]
verifie "attente annoncée" sortie_contient "Opération en cours sur $DEV"
verifie "ne pas reprovisionner avec une image lue avant la fin de la bascule" \
  test "$(grep -n 'InProgress' "$JOURNAL" | sed -n '3s/:.*//p')" -lt "$(grep -n '^containerapp revision show ' "$JOURNAL" | head -1 | cut -d: -f1)"
verifie "provisionnement lancé ensuite" journal_contient "deployment sub create"
verifie "VERSION incrémenté" [ "$(version)" = "0.1.54" ]
unset FAUX_OPERATION_FIN_APRES

echo "— production, dev désactivé : l'application de dev occupée ne bloque pas le déploiement"
fichier_env; export FAUX_DEV_ACTIF=0
lance deploy.sh
verifie "déploiement mené à bien ($CODE)" [ "$CODE" = "0" ]
verifie "provisionnement sans le dev" journal_contient "devEnabled=false"
verifie "l'application de dev n'est jamais nommée" journal_sans "$DEV"

echo "— --dev, --promote, rollback : opération en cours sur l'application visée"
fichier_env avec-dev; export FAUX_IMAGE_PROD="$A" FAUX_IMAGE_DEV="$B" FAUX_OPERATION_EN_COURS="$DEV"
lance deploy.sh --dev
verifie "--dev : arrêt ($CODE)" [ "$CODE" != "0" ]
verifie "--dev : application non modifiée" journal_sans "containerapp update"
lance deploy.sh --promote
verifie "--promote : ne pas promouvoir pendant un changement du dev ($CODE)" [ "$CODE" != "0" ]
verifie "aucune écriture en production" sans_ecriture
fichier_env avec-dev; export FAUX_OPERATION_EN_COURS="$PROD"
lance deploy.sh --promote
verifie "--promote : arrêt si la production est occupée ($CODE)" [ "$CODE" != "0" ]
verifie "--promote : production non modifiée" journal_sans "containerapp update"
export FAUX_REVISIONS="$DEUX" FAUX_IMAGE_PROD="$B"
lance rollback.sh --yes
verifie "rollback : arrêt ($CODE)" [ "$CODE" != "0" ]
verifie "rollback : production non modifiée" journal_sans "containerapp update"
export FAUX_OPERATION_EN_COURS=""

echo "— dev-reset.sh : la création de la base échoue"
fichier_env avec-dev; export FAUX_VERROU="" FAUX_DB_CREATE_ECHEC=1
lance dev-reset.sh --yes
verifie "échec annoncé ($CODE)" [ "$CODE" != "0" ]
verifie "application de dev relancée malgré l'échec" journal_contient "/start?"
verifie "suite indiquée" sortie_contient "dev-reset.sh"
verifie "l'application de production n'est jamais nommée" journal_sans "$PROD"
export FAUX_DB_CREATE_ECHEC=0

echo "— dev-reset.sh : l'arrêt de l'application de dev n'est pas terminé au moment de la relancer"
FAUX_ARRET_LENT=2 lance dev-reset.sh --yes
verifie "remise à zéro menée à bien ($CODE)" eval '[ "$CODE" = "0" ] && sortie_contient "remis à zéro"'
FAUX_ARRET_LENT=2 FAUX_DB_CREATE_ECHEC=1 lance dev-reset.sh --yes
verifie "création en échec : application relancée une fois l'arrêt terminé ($CODE)" \
  eval '[ "$CODE" != "0" ] && journal_contient "/start?" && ! sortie_contient "Relance impossible"'

echo "— dev-reset.sh : Azure refuse encore la première relance après l'arrêt"
FAUX_CONFLIT_RELANCE=1 FAUX_DB_CREATE_ECHEC=1 lance dev-reset.sh --yes
verifie "l'échec de création reste signalé ($CODE)" [ "$CODE" != "0" ]
verifie "relance réessayée" [ "$(grep -c '/start?' "$JOURNAL")" = 2 ]
verifie "pas de deuxième suppression" [ "$(grep -c 'db delete --resource-group' "$JOURNAL")" = 1 ]

echo "— dev-reset.sh : arrêt jamais confirmé"
FAUX_ARRET_BLOQUE=1 lance dev-reset.sh --yes
verifie "refus ($CODE)" [ "$CODE" != "0" ]
verifie "aucune suppression" journal_sans "db delete --resource-group"
verifie "aucune création" journal_sans "db create --resource-group"

echo "— dev-reset.sh : la lecture des bases du serveur échoue sans dire si la base existe (erreur passagère)"
FAUX_BASES_ILLISIBLES=1 lance dev-reset.sh --yes
verifie "arrêt ($CODE), pas de succès annoncé" eval '[ "$CODE" != "0" ] && ! sortie_contient "remis à zéro"'
verifie "base ni supprimée ni recréée, et annoncée telle" eval 'journal_sans "db delete --resource-group" && journal_sans "db create --resource-group" && sortie_contient "pas été modifiée"'
verifie "application de dev relancée" journal_contient "/start?"

echo "— dev-reset.sh : une opération est en cours sur l'application de dev"
FAUX_OPERATION_EN_COURS="$DEV" lance dev-reset.sh --yes
verifie "refus ($CODE), application nommée" eval '[ "$CODE" != "0" ] && sortie_contient "$DEV"'
verifie "aucune écriture" sans_ecriture

bilan
