#!/usr/bin/env bash
# Cas d'échec des scripts de déploiement : révision qui ne démarre pas, serveur PostgreSQL de remplacement, lecture en
# échec, remise à zéro interrompue. Lancement : bash scripts/azure/tests/reprises.sh (aucun appel à Azure).
set -u
. "$(dirname "${BASH_SOURCE[0]}")/commun.sh"
PROD="$FAUX_APP_PROD"; DEV="$FAUX_APP_DEV"
A="acressai.azurecr.io/gestion-association:v0.1.52-20261120-090000-aaaaaaa"
B="acressai.azurecr.io/gestion-association:v0.1.53-20261201-090000-bbbbbbb"
DEUX="$(printf '2026-11-20T09:05:00\t%s\n2026-12-01T09:05:00\t%s\n' "$A" "$B")"

echo "— --promote : la nouvelle révision de production ne démarre jamais"
fichier_env avec-dev; export FAUX_IMAGE_PROD="$A" FAUX_IMAGE_DEV="$B" FAUX_REVISION_NON_PRETE="$PROD"
lance deploy.sh --promote
verifie "échec annoncé ($CODE)" [ "$CODE" != "0" ]
verifie "pas de succès annoncé" eval '! sortie_contient "Application en ligne"'
verifie "VERSION inchangé" [ "$(version)" = "0.1.53" ]
verifie "retour arrière proposé" sortie_contient "rollback.sh"

echo "— rollback.sh : la version remise ne démarre jamais"
export FAUX_REVISIONS="$DEUX" FAUX_IMAGE_PROD="$B"
lance rollback.sh --yes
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
verifie "--promote : l'opération du dev ne bloque pas la production ($CODE)" [ "$CODE" = "0" ]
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

bilan
