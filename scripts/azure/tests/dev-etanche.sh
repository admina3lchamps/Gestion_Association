#!/usr/bin/env bash
# Étanchéité de l'environnement de développement : une commande destinée au dev (deploy.sh --dev, --dev --from-prod,
# rollback.sh --dev, dev-reset.sh) ne peut modifier ni l'application, ni la base, ni les fichiers de la production,
# même interrompue au milieu.
# Lancement : bash scripts/azure/tests/dev-etanche.sh (faux « az » et faux « curl » : aucun appel à Azure).
#
# 1. deploy.sh --dev : la liste EXHAUSTIVE des appels à az est celle attendue (un appel ajouté fait échouer le test) ;
#    aucun ne nomme la production ; .env.azure, VERSION et l'arbre de travail ne sont pas modifiés ; seule l'adresse du
#    dev est interrogée ; l'image déployée est celle qui vient d'être construite ; deux constructions ne portent jamais
#    la même étiquette (une image du registre partagé, par exemple celle de la production, n'est pas écrasée).
# 2. Environnement de développement pas encore créé : refus avant tout appel à az.
# 3. --dev --from-prod : la production n'est que lue. rollback.sh --dev et dev-reset.sh : seuls l'application de dev et
#    la base « …_dev » sont nommées.
# 4. Interruption au milieu (construction en échec, Ctrl C pendant la construction, mise à jour refusée, révision qui
#    ne démarre pas) : rien de la production n'est touché, la commande peut être relancée, le retour arrière du dev
#    fonctionne.
# 5. .env.azure incohérent (application ou adresse du dev égales à celles de la production) : refus avant toute
#    écriture — sans cela, « --dev » déploierait dans la production.
# 6. --infra et le déploiement sans option ne sont PAS des commandes du dev : ils provisionnent la production.
set -u
. "$(dirname "${BASH_SOURCE[0]}")/commun.sh"
PROD="$FAUX_APP_PROD"; DEV="$FAUX_APP_DEV"
RACINE="$(cd "$SCRIPTS_DIR/../.." && pwd)"
URI_PROD="https://prod.exemple.invalid"; URI_DEV="https://dev.exemple.invalid"
EN_PROD="acressai.azurecr.io/gestion-association:v0.1.52-20261110-090000-aaaaaaa"
EN_DEV="$IMAGE_ESSAI"
PROVISOIRE="mcr.microsoft.com/azuredocs/containerapps-helloworld:latest"

# Faux az et faux curl enveloppés : panne ou interruption à la demande, adresses interrogées notées.
#   PANNE_SUR    texte de l'appel à az qui échoue (vide : aucun)
#   PANNE_GENRE  « echec » (code de retour 1, par défaut) ou « ctrl-c » (signal d'interruption au script et à az)
mv "$TMP/bin/az" "$TMP/bin/az-faux"
mv "$TMP/bin/curl" "$TMP/bin/curl-faux"
cat > "$TMP/bin/az" <<'AZ'
#!/usr/bin/env bash
if [ -n "${PANNE_SUR:-}" ]; then
  case "$*" in
    *"$PANNE_SUR"*)
      printf '%s\n' "$*" >> "$ORG_FAUX_AZ_JOURNAL"
      if [ "${PANNE_GENRE:-echec}" = "ctrl-c" ]; then
        kill -INT "$PPID"
        kill -INT "$$"
      fi
      exit 1 ;;
  esac
fi
exec "$(dirname "$0")/az-faux" "$@"
AZ
cat > "$TMP/bin/curl" <<'CURL'
#!/usr/bin/env bash
printf '%s\n' "$*" >> "$JOURNAL_CURL"
exec "$(dirname "$0")/curl-faux" "$@"
CURL
chmod +x "$TMP/bin/az" "$TMP/bin/curl"
export JOURNAL_CURL="$TMP/journal-curl"

# ------------------------------------------------------------------------------------------------
# Fichier d'environnement
# ------------------------------------------------------------------------------------------------
# Réglages de l'association, tels qu'un .env.azure les porte
reglages() {
  cat <<ENV
AZURE_ENV_NAME=essai
ORG_ENTRA_TENANT_ID=tenant-essai
ORG_TENANT_DOMAIN=essai.invalid
ORG_MEMBERS_GROUP=membres@essai.invalid
ORG_BUREAU_GROUP=bureau@essai.invalid
ORG_ENTRA_CLIENT_ID=client-essai
ORG_ENTRA_CLIENT_CERTIFICATE=certificat-essai
ORG_ADMINS='chef@essai.invalid,adjoint@essai.invalid'
ORG_MAIL_SENDER=envoi@essai.invalid
ORG_APP_URL=$URI_PROD
ORG_POSTGRES_DATABASE=gestion_association
ORG_DEV_ENABLED=true
ORG_DEV_ADMINS=essayeur@essai.invalid
ORG_DEV_MAIL_TO=boite-dev@essai.invalid
ENV
}
# Sorties d'un provisionnement, écrites par deploy.sh
sorties_prod() {
  cat <<ENV
AZURE_RESOURCE_GROUP='rg-essai'
WEB_URI='$URI_PROD'
POSTGRES_SERVER='psql-essai.postgres.database.azure.com'
POSTGRES_SERVER_NAME='psql-essai'
POSTGRES_DATABASE='gestion_association'
AZURE_CONTAINER_APP_NAME='$PROD'
AZURE_CONTAINER_REGISTRY_NAME='acressai'
AZURE_CONTAINER_REGISTRY_ENDPOINT='acressai.azurecr.io'
ENV
}
sorties_dev() {
  cat <<ENV
AZURE_CONTAINER_APP_DEV_NAME='$DEV'
DEV_WEB_URI='$URI_DEV'
POSTGRES_DATABASE_DEV='gestion_association_dev'
ENV
}
# ecrit_env [sans-dev]
ecrit_env() {
  reglages > "$ORG_ENV_FILE"
  sorties_prod >> "$ORG_ENV_FILE"
  [ "${1:-}" = "sans-dev" ] || sorties_dev >> "$ORG_ENV_FILE"
  echo "0.1.53" > "$ORG_VERSION_FILE"
}

# ------------------------------------------------------------------------------------------------
# Vérifications
# ------------------------------------------------------------------------------------------------
# essai <script> [arguments…] : comme « lance », en notant d'abord l'état des fichiers qui ne doivent pas changer
essai() {
  cp "$ORG_ENV_FILE" "$TMP/env-avant"
  ARBRE_AVANT="$(git -C "$RACINE" status --porcelain 2>/dev/null | sort)"
  : > "$JOURNAL_CURL"
  lance "$@"
}
fichiers_intacts() {
  cmp -s "$ORG_ENV_FILE" "$TMP/env-avant" && [ "$(version)" = "0.1.53" ] \
    && [ "$(git -C "$RACINE" status --porcelain 2>/dev/null | sort)" = "$ARBRE_AVANT" ]
}
# Journal sans ce qui change à chaque lancement : dossier du dépôt, date, heure et commit de l'étiquette
normalise() {
  sed -E -e "s#$RACINE#<RACINE>#g" -e 's#:v([0-9.]+)-[0-9]{8}-[0-9]{6}-[0-9a-f]{7,}(-modif)?#:v\1-<DATE>-<COMMIT>#g' \
    -e 's/r[0-9]{14}-[0-9]+/<CIBLE>/g' "$@"
}
appels_attendus() {
  [ "$(normalise "$JOURNAL")" = "$(normalise <<< "$1")" ] || { diff <(normalise <<< "$1") <(normalise "$JOURNAL") | sed 's/^/      /'; return 1; }
}
# Lignes du journal qui nomment la production (application ou base), hors lecture de son image
production_nommee() { grep -E -- "$PROD|gestion_association( |\$)|$URI_PROD" "$JOURNAL" "$JOURNAL_CURL" | grep -vE "containerapp (revision )?show --name $PROD "; }
production_jamais_nommee() { ! grep -qE -- "$PROD|gestion_association( |\$)|$URI_PROD" "$JOURNAL" "$JOURNAL_CURL"; }
# Chaque écriture nomme l'application ou la base de dev (construction d'une image et réglage local d'az mis à part)
ecritures_hors_dev() { ecritures | grep -v -e "^acr build " -e "^config set " | grep -v -e "$DEV" -e "gestion_association_dev"; }
ecritures_seulement_dev() { [ -z "$(ecritures_hors_dev)" ]; }
adresses_interrogees() { sed -n 's#.* \(https://[^ ]*\)/actuator/health.*#\1#p' "$JOURNAL_CURL" | sort -u | tr '\n' ' '; }
etiquette_construite() { sed -n 's/^acr build .*--image gestion-association:\([^ ]*\) .*/\1/p' "$JOURNAL" | tail -n 1; }

ETAT_DEV="containerapp show --name $DEV --resource-group rg-essai --query [[properties.latestRevisionName,properties.latestReadyRevisionName,properties.configuration.activeRevisionsMode]] -o tsv"
DETAIL='--query [[properties.template.containers[0].image,properties.provisioningState,properties.runningState,properties.healthState]] -o tsv'
AVANT="containerapp show --name $DEV --resource-group rg-essai --query properties.provisioningState -o tsv
$ETAT_DEV
containerapp revision show --name $DEV --resource-group rg-essai --revision $DEV--stable $DETAIL"
APRES="$ETAT_DEV
containerapp revision show --name $DEV --resource-group rg-essai --revision $DEV--<CIBLE> $DETAIL
$ETAT_DEV"
APPELS_DEV="account show
config set extension.use_dynamic_install=yes_without_prompt
acr build --registry acressai --resource-group rg-essai --no-logs --image gestion-association:v0.1.53-<DATE>-<COMMIT> --build-arg APP_VERSION=0.1.53 --file <RACINE>/Dockerfile <RACINE> --output none
$AVANT
containerapp update --name $DEV --resource-group rg-essai --image acressai.azurecr.io/gestion-association:v0.1.53-<DATE>-<COMMIT> --revision-suffix <CIBLE> --no-wait --output none
$APRES"
APPELS_DEV_DEPUIS_PROD="account show
containerapp show --name $PROD --resource-group rg-essai --query [[properties.latestRevisionName,properties.latestReadyRevisionName,properties.configuration.activeRevisionsMode]] -o tsv
containerapp revision show --name $PROD --resource-group rg-essai --revision $PROD--stable $DETAIL
$AVANT
containerapp update --name $DEV --resource-group rg-essai --image $EN_DEV --revision-suffix <CIBLE> --no-wait --output none
$APRES"
REVISIONS="$(printf '2026-11-10T09:05:00\t%s\n2026-11-20T09:05:00\t%s\n' "$EN_PROD" "$EN_DEV")"
export FAUX_VERROU="" PANNE_SUR="" PANNE_GENRE=""

echo "— commandes du dev"
ecrit_env; export FAUX_IMAGE_PROD="$EN_PROD" FAUX_IMAGE_DEV="$PROVISOIRE" FAUX_REVISIONS=""
essai deploy.sh --dev
verifie "--dev : code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "--dev : les appels à az sont exactement les $(printf '%s\n' "$APPELS_DEV" | grep -c .) attendus" appels_attendus "$APPELS_DEV"
verifie "--dev : aucun appel ne nomme la production (application, base, adresse)" production_jamais_nommee
verifie "--dev : seule l'adresse du dev est interrogée ($(adresses_interrogees))" [ "$(adresses_interrogees)" = "$URI_DEV " ]
verifie "--dev : .env.azure, VERSION et l'arbre de travail ne sont pas modifiés" fichiers_intacts
verifie "--dev : l'image déployée dans le dev est celle qui vient d'être construite" \
  journal_contient "containerapp update --name $DEV --resource-group rg-essai --image acressai.azurecr.io/gestion-association:$(etiquette_construite) "

export FAUX_IMAGE_PROD="$EN_DEV"
essai deploy.sh --dev --from-prod
verifie "--dev --from-prod : code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "--dev --from-prod : les appels à az sont exactement les $(printf '%s\n' "$APPELS_DEV_DEPUIS_PROD" | grep -c .) attendus" appels_attendus "$APPELS_DEV_DEPUIS_PROD"
verifie "--dev --from-prod : la production n'est que lue (son image)" [ -z "$(production_nommee)" ]
verifie "--dev --from-prod : chaque écriture nomme le dev" ecritures_seulement_dev
verifie "--dev --from-prod : fichiers non modifiés" fichiers_intacts

export FAUX_IMAGE_PROD="$EN_PROD" FAUX_IMAGE_DEV="$EN_DEV" FAUX_REVISIONS="$REVISIONS"
essai rollback.sh --dev --yes
verifie "rollback.sh --dev : code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "rollback.sh --dev : le dev revient à l'image précédente" journal_contient "containerapp update --name $DEV --resource-group rg-essai --image $EN_PROD "
verifie "rollback.sh --dev : aucun appel ne nomme la production" production_jamais_nommee
verifie "rollback.sh --dev : chaque écriture nomme le dev, la base n'est pas touchée" eval 'ecritures_seulement_dev && journal_sans "postgres"'
verifie "rollback.sh --dev : fichiers non modifiés" fichiers_intacts

essai dev-reset.sh --yes
verifie "dev-reset.sh : code de retour 0 ($CODE)" [ "$CODE" = "0" ]
verifie "dev-reset.sh : base « gestion_association_dev » supprimée puis recréée" \
  eval 'journal_contient "db delete --resource-group rg-essai --server-name psql-essai --name gestion_association_dev" && journal_contient "db create --resource-group rg-essai --server-name psql-essai --name gestion_association_dev"'
verifie "dev-reset.sh : aucun appel ne nomme la production (application, base, adresse)" production_jamais_nommee
verifie "dev-reset.sh : chaque écriture nomme l'application ou la base de dev" ecritures_seulement_dev
verifie "dev-reset.sh : fichiers non modifiés" fichiers_intacts

ecrit_env sans-dev
for commande in "deploy.sh --dev" "deploy.sh --dev --from-prod" "rollback.sh --dev --yes" "dev-reset.sh --yes"; do
  # shellcheck disable=SC2086
  essai $commande
  verifie "dev pas encore créé, $commande : refus ($CODE) avant tout appel à az, fichiers non modifiés" \
    eval '[ "$CODE" != "0" ] && [ ! -s "$JOURNAL" ] && [ ! -s "$JOURNAL_CURL" ] && fichiers_intacts'
done

echo "— registre partagé : une construction n'écrase jamais une image existante"
ecrit_env; export FAUX_IMAGE_PROD="$EN_PROD" FAUX_IMAGE_DEV="$PROVISOIRE" FAUX_REVISIONS=""
essai deploy.sh --dev
PREMIERE="$(etiquette_construite)"
# Vraie attente (le « sleep » des tests ne dort pas) : l'étiquette porte l'heure à la seconde
/bin/sleep 1.1 2>/dev/null || /usr/bin/sleep 1.1
essai deploy.sh --dev
SECONDE="$(etiquette_construite)"
verifie "deux constructions successives portent deux étiquettes ($PREMIERE, $SECONDE)" \
  eval '[ -n "$PREMIERE" ] && [ -n "$SECONDE" ] && [ "$PREMIERE" != "$SECONDE" ]'
verifie "l'étiquette porte la version, la date, l'heure à la seconde et le commit" \
  grep -Eq '^v0\.1\.53-[0-9]{8}-[0-9]{6}-[0-9a-f]{7,}(-modif)?$' <<< "$SECONDE"
verifie "une seule étiquette est écrite dans le registre, jamais « latest »" \
  eval '[ "$(grep "^acr build " "$JOURNAL" | grep -o -- "--image [^ ]*" | wc -l)" = "1" ] && ! grep "^acr build " "$JOURNAL" | grep -q ":latest"'

echo "— interruption au milieu de deploy.sh --dev"
ecrit_env; export FAUX_IMAGE_PROD="$EN_PROD" FAUX_IMAGE_DEV="$EN_DEV" FAUX_REVISIONS="$REVISIONS"
PANNE_SUR="acr build" PANNE_GENRE="echec" essai deploy.sh --dev
verifie "construction en échec : arrêt ($CODE), aucune application modifiée" eval '[ "$CODE" != "0" ] && journal_sans "containerapp update"'
verifie "   production jamais nommée, fichiers non modifiés, pas de succès annoncé" \
  eval 'production_jamais_nommee && fichiers_intacts && ! sortie_contient "en ligne"'
PANNE_SUR="acr build" PANNE_GENRE="ctrl-c" essai deploy.sh --dev
verifie "Ctrl C pendant la construction : arrêt ($CODE), aucune application modifiée" eval '[ "$CODE" != "0" ] && journal_sans "containerapp update"'
verifie "   production jamais nommée, fichiers non modifiés, pas de succès annoncé" \
  eval 'production_jamais_nommee && fichiers_intacts && ! sortie_contient "en ligne"'
PANNE_SUR="containerapp update" PANNE_GENRE="echec" essai deploy.sh --dev
verifie "mise à jour du dev refusée par Azure : arrêt ($CODE), pas de succès annoncé" eval '[ "$CODE" != "0" ] && ! sortie_contient "en ligne"'
verifie "   production jamais nommée, fichiers non modifiés" eval 'production_jamais_nommee && fichiers_intacts'
PANNE_SUR="containerapp update" PANNE_GENRE="ctrl-c" essai deploy.sh --dev
verifie "Ctrl C pendant la mise à jour du dev : arrêt ($CODE), production jamais nommée, fichiers non modifiés" \
  eval '[ "$CODE" != "0" ] && production_jamais_nommee && fichiers_intacts'
FAUX_REVISION_NON_PRETE="$DEV" essai deploy.sh --dev
verifie "la nouvelle version ne démarre pas dans le dev : échec annoncé ($CODE), journaux du dev indiqués" \
  eval '[ "$CODE" != "0" ] && ! sortie_contient "en ligne" && sortie_contient "az containerapp logs show -n $DEV"'
verifie "   production jamais nommée, jamais interrogée, fichiers non modifiés" eval 'production_jamais_nommee && fichiers_intacts'
essai rollback.sh --dev --yes
verifie "après un échec : rollback.sh --dev remet l'image précédente dans le dev ($CODE)" \
  eval '[ "$CODE" = "0" ] && journal_contient "containerapp update --name $DEV --resource-group rg-essai --image $EN_PROD " && production_jamais_nommee'
essai deploy.sh --dev
verifie "après une interruption : la commande relancée va au bout ($CODE), avec les mêmes appels" \
  eval '[ "$CODE" = "0" ] && appels_attendus "$APPELS_DEV"'

echo "— interruption au milieu de dev-reset.sh"
PANNE_SUR="/stop?" PANNE_GENRE="ctrl-c" essai dev-reset.sh --yes
verifie "Ctrl C pendant la demande d'arrêt : échec ($CODE), base intacte et relance demandée" \
  eval '[ "$CODE" != "0" ] && journal_sans "db delete --resource-group" && journal_sans "db create --resource-group" && journal_contient "/start?"'
PANNE_SUR="db delete --resource-group" PANNE_GENRE="ctrl-c" essai dev-reset.sh --yes
verifie "Ctrl C pendant la suppression de la base de dev : arrêt ($CODE), application de dev relancée" \
  eval '[ "$CODE" != "0" ] && journal_contient "/start?"'
verifie "   production jamais nommée, chaque écriture nomme le dev, fichiers non modifiés" \
  eval 'production_jamais_nommee && ecritures_seulement_dev && fichiers_intacts'

echo "— .env.azure incohérent : le dev y désigne la production"
for commande in "deploy.sh --dev" "deploy.sh --dev --from-prod" "rollback.sh --dev --yes" "dev-reset.sh --yes"; do
  ecrit_env; export FAUX_IMAGE_PROD="$EN_DEV" FAUX_IMAGE_DEV="$EN_DEV" FAUX_REVISIONS="$REVISIONS"
  sed -i "s#^AZURE_CONTAINER_APP_DEV_NAME=.*#AZURE_CONTAINER_APP_DEV_NAME='$PROD'#" "$ORG_ENV_FILE"
  # shellcheck disable=SC2086
  essai $commande
  verifie "application de dev = application de production, $commande : refus ($CODE), aucune écriture, fichiers non modifiés" \
    eval '[ "$CODE" != "0" ] && sans_ecriture && fichiers_intacts'
  verifie "   le message nomme la variable à corriger" sortie_contient "AZURE_CONTAINER_APP_DEV_NAME"
  ecrit_env
  sed -i "s#^DEV_WEB_URI=.*#DEV_WEB_URI='$URI_PROD/'#" "$ORG_ENV_FILE"
  # shellcheck disable=SC2086
  essai $commande
  verifie "adresse du dev = adresse de la production, $commande : refus ($CODE), aucune écriture, production jamais interrogée" \
    eval '[ "$CODE" != "0" ] && sans_ecriture && [ ! -s "$JOURNAL_CURL" ] && fichiers_intacts'
done
ecrit_env; export FAUX_IMAGE_PROD="$EN_PROD" FAUX_IMAGE_DEV="$EN_DEV"
essai deploy.sh --promote
verifie "fichier cohérent : --promote n'est pas gêné par ce contrôle ($CODE)" \
  eval '[ "$CODE" = "0" ] && journal_contient "containerapp update --name $PROD --resource-group rg-essai --image $EN_DEV "'

echo "— ce qui n'est PAS une commande du dev : --infra et le déploiement sans option provisionnent la production"
ecrit_env; export FAUX_IMAGE_PROD="$EN_PROD" FAUX_IMAGE_DEV="$EN_DEV" FAUX_DEV_ACTIF=1
lance deploy.sh --infra
verifie "--infra : le gabarit de la production est appliqué de nouveau (deployment sub create), image de production conservée" \
  eval '[ "$CODE" = "0" ] && grep -q "^deployment sub create .* webImageName=$EN_PROD " "$JOURNAL"'
verifie "--infra : aucune image construite ni déployée, VERSION inchangé" \
  eval 'journal_sans "acr build" && journal_sans "containerapp update" && [ "$(version)" = "0.1.53" ]'
ecrit_env
lance deploy.sh
verifie "sans option : la production reçoit la nouvelle image (à ne pas lancer pour un essai en dev)" \
  eval 'journal_contient "containerapp update --name $PROD " && [ "$(version)" = "0.1.54" ]'

echo "— ce que « az acr build » envoie au registre : ni secrets, ni fichiers étrangers au build"
# az acr build envoie le dossier du dépôt moins les motifs de .dockerignore, écrit en liste blanche : tout est exclu
# (« * ») sauf frontend/ et backend/ — donc .pnpm-store, android/, les sauvegardes posées à la racine…
verifie ".dockerignore exclut tout par défaut" grep -qxF -- '*' "$RACINE/.dockerignore"
verifie ".dockerignore ne laisse passer que frontend et backend" \
  eval '[ "$(grep -c "^!" "$RACINE/.dockerignore")" = "2" ] && grep -qxF -- "!frontend" "$RACINE/.dockerignore" && grep -qxF -- "!backend" "$RACINE/.dockerignore"'
for motif in '**/.env*' 'frontend/node_modules' 'backend/target' 'backend/data'; do
  verifie ".dockerignore exclut $motif" grep -qxF -- "$motif" "$RACINE/.dockerignore"
done

bilan
