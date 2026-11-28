#!/usr/bin/env bash
# Tests des fichiers propres à l'installation (scripts/installation.sh) et de leur prise en compte par deploy.sh, avec
# un faux « az » : bash scripts/azure/tests/installation.sh
# Le temps d'une fausse construction, deploy.sh pose ces fichiers dans backend/src/installation/ du dépôt (ignoré par
# git) : le test vérifie qu'il n'en reste rien — construction réussie, en échec, interrompue, refusée.
. "$(dirname "$0")/commun.sh"

RACINE="$(dirname "$(dirname "$SCRIPTS_DIR")")"
OUTIL="$RACINE/scripts/installation.sh"
POSE="$RACINE/backend/src/installation"
VERROU="$POSE.verrou"
INSTALLATION="$ORG_INSTALLATION_DIR"
MIGRATION="$(basename "$(find "$RACINE/backend/src/main/resources/db/migration" -name 'V1__*.sql' | head -n 1)")"
# Quoi qu'il arrive au test, rien ne reste dans le dépôt — sauf le dossier posé par un déploiement réel, lancé entre-temps
# (le verrou que ce test pose à son propre numéro, ou au nom d'un espace de processus inventé, pour jouer « l'autre
# déploiement », n'en est pas un)
AUTRE_ESPACE="pid:[essai $$]"
trap 'chmod -R u+rwx "$TMP" 2>/dev/null; rm -rf "$TMP"
      { [ "$(head -n 1 "$VERROU/pid" 2>/dev/null)" != "$$" ] && ! grep -qsF "$AUTRE_ESPACE" "$VERROU/pid"; } || rm -rf "$VERROU"
      deploiement_en_cours > /dev/null 2>&1 || rm -rf "$POSE" "$VERROU"' EXIT

outil() { SORTIE="$(bash "$OUTIL" "$@" 2>&1)"; CODE=$?; }
faux_dossier() {
  rm -rf "$INSTALLATION"; mkdir -p "$INSTALLATION/static/icons" "$INSTALLATION/db/migration" "$INSTALLATION/db/installation/postgresql"
  printf '\211PNG\r\n\032\nfaux logo' > "$INSTALLATION/static/logo.png"
  printf '\211PNG\r\n\032\nfausse icone' > "$INSTALLATION/static/icons/icon-192.png"
  echo "// script de l'installation" > "$INSTALLATION/static/installation.js"
  echo "-- texte d'origine" > "$INSTALLATION/db/migration/$MIGRATION"
  echo "-- rappel" > "$INSTALLATION/db/installation/postgresql/afterMigrate.sql"
}
CINQ="static/logo.png static/icons/icon-192.png static/installation.js db/migration/$MIGRATION db/installation/postgresql/afterMigrate.sql"
AVANT="$(git -C "$RACINE" status --porcelain 2>/dev/null)"
# Rien de posé dans le dépôt, verrou du dossier posé rendu, et git n'y voit rien de plus qu'avant le test
depot_intact() { [ ! -e "$POSE" ] && [ ! -e "$VERROU" ] && [ "$(git -C "$RACINE" status --porcelain 2>/dev/null)" = "$AVANT" ]; }
contexte() { grep '^contexte installation ' "$JOURNAL"; }
aucun_appel() { [ ! -s "$JOURNAL" ]; }
# Dépôt d'essai : copie des scripts sous $TMP, sans dossier .config. « sans_variable <commande…> » y lance la commande,
# ORG_INSTALLATION_DIR non définie : le cas « ni variable ni dossier », sans jamais lire le dossier du poste
ESSAI="$TMP/depot"
mkdir -p "$ESSAI/backend/src/main/resources/db/migration"; cp -R "$RACINE/scripts" "$ESSAI/scripts"
sans_variable() {
  local garde_dossier="$ORG_INSTALLATION_DIR" garde_outil="$OUTIL" garde_scripts="$SCRIPTS_DIR"
  unset ORG_INSTALLATION_DIR; OUTIL="$ESSAI/scripts/installation.sh"; SCRIPTS_DIR="$ESSAI/scripts/azure"
  GIT_CEILING_DIRECTORIES="$TMP" "$@"
  export ORG_INSTALLATION_DIR="$garde_dossier"; OUTIL="$garde_outil"; SCRIPTS_DIR="$garde_scripts"
}
# Faux « rm » (note ses arguments, ne supprime rien) pour essayer la garde sur des destinations qu'il ne faut jamais vider
mkdir -p "$TMP/bin-rm"; printf '#!/bin/sh\necho "$*" >> "%s"\n' "$TMP/rm-demandes" > "$TMP/bin-rm/rm"; chmod +x "$TMP/bin-rm/rm"
if [ "$(PATH="$TMP/bin-rm:$PATH" command -v rm)" != "$TMP/bin-rm/rm" ]; then
  echo "Le faux rm n'est pas celui qui serait appelé : tests abandonnés avant tout essai" >&2
  exit 1
fi

echo "— sans dossier de l'installation (ni ORG_INSTALLATION_DIR, ni dossier .config : dépôt d'essai) : rien ne change"
sans_variable outil verifier
verifie "verifier : code 0, « aucun fichier »" eval '[ "$CODE" = "0" ] && sortie_contient "Aucun fichier"'
sans_variable outil poser "$TMP/pose"
verifie "poser : code 3, rien n'est créé" eval '[ "$CODE" = "3" ] && [ ! -e "$TMP/pose" ]'
fichier_env; export FAUX_IMAGE_PROD="acressai.azurecr.io/gestion-association:v0.1.52-20261120-093000-abc1234"
sans_variable lance deploy.sh
verifie "deploy.sh : code 0, image construite" eval '[ "$CODE" = "0" ] && journal_contient "acr build"'
verifie "rien dans le contexte de construction, rien d'annoncé" eval 'journal_sans "contexte installation" && ! sortie_contient "propres à l'"'"'installation"'
verifie "aucun dossier posé dans le dépôt" eval 'depot_intact && [ ! -e "$ESSAI/backend/src/installation" ]'
outil
verifie "sans commande : mode d'emploi, code 2" eval '[ "$CODE" = "2" ] && sortie_contient "verifier" && sortie_contient "retirer"'

echo "— dossier de l'installation : liste fermée"
faux_dossier
outil verifier
verifie "verifier : les 5 fichiers, par leur nom" eval '[ "$CODE" = "0" ] && [ "$(printf "%s\n" "$SORTIE" | sort)" = "$(printf "%s\n" $CINQ | sort)" ]'
outil poser "$TMP/pose"
verifie "poser : mêmes fichiers, même contenu" eval '[ "$CODE" = "0" ] && diff -r "$INSTALLATION" "$TMP/pose" >/dev/null'
outil poser "$TMP/pose" static
verifie "poser … static : sans les migrations ni les rappels" eval '[ "$CODE" = "0" ] && [ ! -e "$TMP/pose/db" ] && diff -r "$INSTALLATION/static" "$TMP/pose/static" >/dev/null'
outil retirer "$TMP/pose"
verifie "retirer : la destination n'existe plus" eval '[ "$CODE" = "0" ] && [ ! -e "$TMP/pose" ]'
# (dans une copie à part : si la garde manquait, seul $TMP/garde serait perdu, jamais le faux « az » de $TMP/bin)
mkdir -p "$TMP/garde"; cp -R "$INSTALLATION" "$TMP/garde/installation"
for destination in "$TMP/garde/installation" "$TMP/garde/installation/static" "$TMP/garde"; do
  ORG_INSTALLATION_DIR="$TMP/garde/installation" outil poser "$destination"; CODE_POSER=$CODE
  ORG_INSTALLATION_DIR="$TMP/garde/installation" outil retirer "$destination"
  verifie "poser et retirer ne vident jamais le dossier de l'installation (destination ${destination#"$TMP/"}) : code 1, dossier intact" \
    eval '[ "$CODE_POSER" = "1" ] && [ "$CODE" = "1" ] && diff -r "$INSTALLATION" "$TMP/garde/installation" >/dev/null'
done
ORG_INSTALLATION_DIR="$INSTALLATION/" outil verifier
verifie "chemin du dossier terminé par « / » : mêmes fichiers" eval '[ "$CODE" = "0" ] && [ "$(printf "%s\n" "$SORTIE" | wc -l)" = "5" ]'
for refuse in "static/index.html" "static/main.js" "application.yml" "db/migration/V999__nouvelle.sql" "db/migration/R__vue.sql" "db/migration/afterMigrate.sql" "db/installation/oracle/afterMigrate.sql" "db/installation/postgresql/V2__x.sql" "static/icons/autre.png" "asso/Classe.class"; do
  faux_dossier; mkdir -p "$INSTALLATION/$(dirname "$refuse")"; echo x > "$INSTALLATION/$refuse"
  mkdir -p "$TMP/pose/static"; echo "reste" > "$TMP/pose/static/logo.png"; outil poser "$TMP/pose"
  verifie "refus de « $refuse » : code 1, fichier nommé, rien n'est posé (un reste est écarté)" eval '[ "$CODE" = "1" ] && sortie_contient "$refuse" && [ ! -e "$TMP/pose" ]'
done
faux_dossier; ln -s /etc/hostname "$INSTALLATION/static/favicon.png"
outil verifier
verifie "refus d'un lien symbolique" eval '[ "$CODE" = "1" ] && sortie_contient "favicon.png"'
# Un lien vers un fichier ORDINAIRE et acceptable par ailleurs (un vrai script, un vrai PNG) : seule la garde « lien
# symbolique » peut le refuser — sans elle, le contenu d'un fichier quelconque du poste partirait dans l'image
echo "// fichier ordinaire, hors du dossier" > "$TMP/ailleurs.js"; printf '\211PNG\r\n\032\nvrai PNG, hors du dossier' > "$TMP/ailleurs.png"
for lien in "static/installation.js:$TMP/ailleurs.js" "static/logo.png:$TMP/ailleurs.png"; do
  faux_dossier; rm -f "$INSTALLATION/${lien%%:*}"; ln -s "${lien#*:}" "$INSTALLATION/${lien%%:*}"
  outil verifier
  verifie "refus d'un lien vers un fichier ordinaire (${lien%%:*}) : code 1, « lien symbolique »" \
    eval '[ "$CODE" = "1" ] && sortie_contient "${lien%%:*}" && sortie_contient "lien symbolique"'
  outil poser "$TMP/pose"
  verifie "… et poser ne pose rien (code 1)" eval '[ "$CODE" = "1" ] && sortie_contient "lien symbolique" && [ ! -e "$TMP/pose" ]'
done
faux_dossier; echo "pas une image" > "$INSTALLATION/static/banniere.png"
outil verifier
verifie "refus d'un PNG qui n'en est pas un" eval '[ "$CODE" = "1" ] && sortie_contient "banniere.png"'

echo "— dossier de l'installation par défaut : <dépôt>/.config/gestion-association/installation (dépôt d'essai)"
mkdir -p "$ESSAI/.config/gestion-association/installation/static"
printf '\211PNG\r\n\032\nfaux logo' > "$ESSAI/.config/gestion-association/installation/static/logo.png"
SORTIE="$(env -u ORG_INSTALLATION_DIR bash "$ESSAI/scripts/installation.sh" verifier 2>&1)"; CODE=$?
verifie "sans ORG_INSTALLATION_DIR : le dossier du dépôt est lu" eval '[ "$CODE" = "0" ] && [ "$SORTIE" = "static/logo.png" ]'
verifie "ce dossier et le dossier posé sont ignorés par git" eval 'git -C "$RACINE" check-ignore -q .config/gestion-association/installation/static/logo.png && git -C "$RACINE" check-ignore -q backend/src/installation/static/logo.png && git -C "$RACINE" check-ignore -q backend/src/installation.verrou/pid'

echo "— dossier de l'installation vide : comme sans dossier"
rm -rf "$INSTALLATION"; mkdir -p "$INSTALLATION/static/icons"
outil verifier
verifie "verifier : code 0, « aucun fichier »" eval '[ "$CODE" = "0" ] && sortie_contient "Aucun fichier"'
mkdir -p "$TMP/pose"; outil poser "$TMP/pose"
verifie "poser : code 3, destination vidée" eval '[ "$CODE" = "3" ] && [ ! -e "$TMP/pose" ]'
fichier_env
lance deploy.sh
verifie "deploy.sh : image construite sans rien de l'installation" eval '[ "$CODE" = "0" ] && journal_contient "acr build" && journal_sans "contexte installation" && depot_intact'

echo "— ORG_INSTALLATION_DIR désigne un fichier : refus"
rm -rf "$INSTALLATION"; echo "pas un dossier" > "$INSTALLATION"
outil verifier
verifie "verifier : code 1" eval '[ "$CODE" = "1" ] && sortie_contient "pas un dossier"'
fichier_env
lance deploy.sh
verifie "deploy.sh : code d'erreur, aucune construction, aucune mise à jour" eval '[ "$CODE" != "0" ] && journal_sans "acr build" && journal_sans "containerapp update" && depot_intact'

echo "— deploy.sh : fichiers joints à la construction, retirés ensuite"
faux_dossier; fichier_env
lance deploy.sh
verifie "code 0, nombre de fichiers annoncé" eval '[ "$CODE" = "0" ] && sortie_contient "joints à l'"'"'image : 5"'
for f in $CINQ; do
  verifie "dans le contexte au moment de « az acr build » : $f" journal_contient "contexte installation $f"
done
verifie "ces 5 fichiers et aucun autre" [ "$(contexte | wc -l)" = "5" ]
verifie "mise à jour de l'application après la construction" journal_contient "containerapp update"
verifie "plus rien dans le dépôt après la construction" depot_intact
fichier_env avec-dev
lance deploy.sh --dev
PREMIERE="$(contexte)"
verifie "--dev : joints aussi, puis retirés" eval '[ "$CODE" = "0" ] && journal_contient "contexte installation static/logo.png" && depot_intact'
fichier_env avec-dev
lance deploy.sh --dev
verifie "--dev une seconde fois : exactement les mêmes fichiers dans le contexte" eval '[ "$CODE" = "0" ] && [ -n "$PREMIERE" ] && [ "$(contexte)" = "$PREMIERE" ] && depot_intact'
fichier_env avec-dev; export FAUX_IMAGE_DEV="acressai.azurecr.io/gestion-association:v0.1.54-20261201-101500-abc1234"
lance deploy.sh --promote
verifie "--promote (sans construction) : rien n'est posé" eval '[ "$CODE" = "0" ] && journal_sans "acr build" && journal_sans "contexte installation" && depot_intact'
fichier_env avec-dev
lance deploy.sh --dev --from-prod
verifie "--dev --from-prod (sans construction) : rien n'est posé" eval '[ "$CODE" = "0" ] && journal_sans "acr build" && journal_sans "contexte installation" && depot_intact'

echo "— construction en échec : retirés quand même"
fichier_env
FAUX_CONSTRUCTION_ECHEC=1 lance deploy.sh
verifie "code d'erreur ($CODE)" [ "$CODE" != "0" ]
verifie "posés au moment de la construction" journal_contient "contexte installation static/logo.png"
verifie "retirés malgré l'échec" depot_intact
verifie "aucune mise à jour de l'application" journal_sans "containerapp update"

echo "— construction interrompue (deploy.sh reçoit TERM pendant « az acr build ») : retirés quand même"
fichier_env
FAUX_CONSTRUCTION_INTERROMPUE=1 lance deploy.sh
verifie "posés au moment de la construction" journal_contient "contexte installation static/logo.png"
verifie "code d'erreur ($CODE), fichiers retirés, aucune mise à jour, dépôt intact" eval '[ "$CODE" != "0" ] && [ ! -e "$POSE" ] && journal_sans "containerapp update" && depot_intact'

echo "— fichier refusé : rien n'est construit"
faux_dossier; echo x > "$INSTALLATION/static/index.html"; fichier_env
lance deploy.sh
verifie "code d'erreur, fichier nommé" eval '[ "$CODE" != "0" ] && sortie_contient "static/index.html"'
verifie "aucune construction, aucune mise à jour" eval 'journal_sans "acr build" && journal_sans "containerapp update"'
verifie "rien dans le dépôt" depot_intact

echo "— reste d'une construction interrompue : écarté"
refuse_si_deploiement
rm -rf "$INSTALLATION"; mkdir -p "$INSTALLATION" "$POSE/static"; echo "reste" > "$POSE/static/logo.png"; fichier_env
lance deploy.sh
verifie "le reste n'est pas envoyé" eval '[ "$CODE" = "0" ] && journal_contient "acr build" && journal_sans "contexte installation"'
verifie "et il est retiré" depot_intact
faux_dossier; mkdir -p "$POSE/static"; echo "reste" > "$POSE/static/banniere.png"; fichier_env
lance deploy.sh
verifie "avec un dossier de l'installation : le reste n'est pas envoyé non plus" eval '[ "$CODE" = "0" ] && [ "$(contexte | wc -l)" = "5" ] && journal_sans "banniere.png" && depot_intact'

echo "— dossier de l'installation rangé dans le dossier de passage (backend/src/installation) : jamais effacé par deploy.sh"
refuse_si_deploiement
for dossier in "$POSE" "$POSE/mes-fichiers"; do
  rm -rf "$POSE"; mkdir -p "$dossier/static"; fichier_env
  printf '\211PNG\r\n\032\nfaux logo' > "$dossier/static/logo.png"; echo "// script de l'installation" > "$dossier/static/installation.js"
  ORG_INSTALLATION_DIR="$dossier" lance deploy.sh
  verifie "ORG_INSTALLATION_DIR=${dossier#"$RACINE/"} : refus, aucune construction, les 2 fichiers sont toujours là" \
    eval '[ "$CODE" != "0" ] && journal_sans "acr build" && journal_sans "containerapp update" && [ "$(find "$dossier" -type f 2>/dev/null | wc -l)" = "2" ]'
done
rm -rf "$POSE"

echo "— sous-dossier illisible du dossier de l'installation : refus (jamais une image incomplète)"
faux_dossier; chmod 000 "$INSTALLATION/db/installation/postgresql"
if [ -r "$INSTALLATION/db/installation/postgresql" ]; then
  echo "(cas non essayé : ce compte lit un dossier sans droits — administrateur ; il ne peut pas échouer)"
else
  outil verifier
  verifie "verifier : code d'erreur, dossier nommé" eval '[ "$CODE" != "0" ] && sortie_contient "$INSTALLATION"'
  outil poser "$TMP/pose"
  verifie "poser : code d'erreur, rien n'est posé" eval '[ "$CODE" != "0" ] && [ "$CODE" != "3" ] && [ ! -e "$TMP/pose" ]'
  fichier_env
  lance deploy.sh
  verifie "deploy.sh : refus avant tout appel à Azure" eval '[ "$CODE" != "0" ] && aucun_appel && depot_intact'
fi
chmod 700 "$INSTALLATION/db/installation/postgresql"

echo "— destinations que poser et retirer ne vident jamais (faux « rm » : rien n'est supprimé même si la garde manquait)"
faux_dossier; rm -rf "$TMP/garde"; mkdir -p "$TMP/garde"; cp -R "$INSTALLATION" "$TMP/garde/installation"
for destination in "/" "$RACINE" "$(dirname "$RACINE")" "$RACINE/.config/gestion-association" "$TMP/garde/installation/static/essai" "$TMP/garde/absent/../installation"; do
  : > "$TMP/rm-demandes"
  PATH="$TMP/bin-rm:$PATH" ORG_INSTALLATION_DIR="$TMP/garde/installation" outil retirer "$destination"
  verifie "retirer « ${destination#"$TMP/"} » : code 1, aucune suppression demandée" eval '[ "$CODE" = "1" ] && [ ! -s "$TMP/rm-demandes" ]'
done
: > "$TMP/rm-demandes"
PATH="$TMP/bin-rm:$PATH" ORG_INSTALLATION_DIR="$TMP/garde/installation" outil poser "$TMP/garde/installation/static/essai"
verifie "poser dans un dossier (encore absent) du dossier de l'installation : code 1, rien n'y est écrit" \
  eval '[ "$CODE" = "1" ] && [ ! -s "$TMP/rm-demandes" ] && diff -r "$INSTALLATION" "$TMP/garde/installation" >/dev/null'
for commande in poser retirer; do
  : > "$TMP/rm-demandes"
  PATH="$TMP/bin-rm:$PATH" outil "$commande" ""
  verifie "$commande, destination vide : code d'erreur, aucune suppression demandée" eval '[ "$CODE" != "0" ] && [ "$CODE" != "3" ] && [ ! -s "$TMP/rm-demandes" ]'
done

echo "— fichier hors liste : deploy.sh s'arrête AVANT tout appel à Azure (modes qui construisent une image)"
faux_dossier; echo x > "$INSTALLATION/static/index.html"; fichier_env
lance deploy.sh
verifie "production : code d'erreur, fichier nommé, aucun appel, « Rien n'a été provisionné »" \
  eval '[ "$CODE" != "0" ] && sortie_contient "static/index.html" && aucun_appel && sortie_contient "Rien n'"'"'a été provisionné" && depot_intact'
fichier_env avec-dev
lance deploy.sh --dev
verifie "--dev : code d'erreur, fichier nommé, aucun appel" eval '[ "$CODE" != "0" ] && sortie_contient "static/index.html" && aucun_appel && depot_intact'
fichier_env avec-dev
lance deploy.sh --dev --from-prod
verifie "--dev --from-prod (aucune construction) : non concerné, code 0" eval '[ "$CODE" = "0" ] && journal_sans "acr build" && depot_intact'

echo "— ORG_INSTALLATION_DIR désigne un chemin qui n'existe pas (faute de frappe) : refus, jamais une image sans les fichiers"
rm -rf "$INSTALLATION"
outil verifier
verifie "verifier : code d'erreur, variable nommée" eval '[ "$CODE" != "0" ] && sortie_contient "ORG_INSTALLATION_DIR"'
outil poser "$TMP/pose"
verifie "poser : code d'erreur (pas 3), rien n'est posé" eval '[ "$CODE" != "0" ] && [ "$CODE" != "3" ] && [ ! -e "$TMP/pose" ]'
fichier_env
lance deploy.sh
verifie "deploy.sh : code d'erreur, variable nommée, aucun appel, aucune construction" \
  eval '[ "$CODE" != "0" ] && sortie_contient "ORG_INSTALLATION_DIR" && aucun_appel && journal_sans "acr build" && depot_intact'
fichier_env avec-dev
lance deploy.sh --dev
verifie "--dev : code d'erreur, aucun appel, aucune construction" eval '[ "$CODE" != "0" ] && aucun_appel && journal_sans "acr build" && depot_intact'
mkdir -p "$INSTALLATION"

echo "— poste sans GNU coreutils (faux « realpath » qui refuse -m, en tête du PATH)"
mkdir -p "$TMP/bin-realpath" "$TMP/bin-sans-python"
printf '#!/bin/sh\necho "$*" >> "%s"\necho "realpath: illegal option -- m" >&2\nexit 1\n' "$TMP/realpath-demandes" > "$TMP/bin-realpath/realpath"
printf '#!/bin/sh\nexit 127\n' > "$TMP/bin-sans-python/python3"; chmod +x "$TMP/bin-realpath/realpath" "$TMP/bin-sans-python/python3"
if [ "$(PATH="$TMP/bin-realpath:$PATH" command -v realpath)" != "$TMP/bin-realpath/realpath" ]; then
  echo "Le faux realpath n'est pas celui qui serait appelé : tests abandonnés" >&2
  exit 1
fi
sans_realpath() { : > "$TMP/realpath-demandes"; PATH="$TMP/bin-realpath:$PATH" "$@"; }
# Sans aucun fichier de l'installation (dépôt d'essai, ni variable ni dossier) : aucun chemin n'est résolu
rm -rf "$ESSAI/.config" "$TMP/pose"
sans_realpath sans_variable outil poser "$TMP/pose"
verifie "sans fichier de l'installation : poser rend 3 (rien à poser), sans appeler realpath" eval '[ "$CODE" = "3" ] && [ ! -e "$TMP/pose" ] && [ ! -s "$TMP/realpath-demandes" ]'
sans_realpath sans_variable outil retirer "$TMP/pose"
verifie "sans fichier de l'installation : retirer rend 0, sans appeler realpath" eval '[ "$CODE" = "0" ] && [ ! -s "$TMP/realpath-demandes" ]'
fichier_env
sans_realpath sans_variable lance deploy.sh
verifie "sans fichier de l'installation : deploy.sh rend 0, image construite, rien de « refusé »" \
  eval '[ "$CODE" = "0" ] && journal_contient "acr build" && journal_contient "containerapp update" && ! sortie_contient "refusés" && [ ! -s "$TMP/realpath-demandes" ]'
mkdir -p "$TMP/pose/static"; echo "reste" > "$TMP/pose/static/logo.png"
sans_realpath sans_variable outil poser "$TMP/pose"
verifie "sans fichier de l'installation, reste d'une construction : vidé quand même (repli), code 3" eval '[ "$CODE" = "3" ] && [ ! -e "$TMP/pose" ] && [ -s "$TMP/realpath-demandes" ]'
# Avec des fichiers : le repli (python3) donne le même résultat que « realpath -m »
faux_dossier
sans_realpath outil poser "$TMP/pose"
verifie "avec fichiers : poser pose les mêmes fichiers (code 0), par le repli" eval '[ "$CODE" = "0" ] && diff -r "$INSTALLATION" "$TMP/pose" >/dev/null && grep -q -- "-m" "$TMP/realpath-demandes"'
sans_realpath outil retirer "$TMP/pose"
verifie "avec fichiers : retirer supprime la destination (code 0)" eval '[ "$CODE" = "0" ] && [ ! -e "$TMP/pose" ]'
rm -rf "$TMP/garde"; mkdir -p "$TMP/garde"; cp -R "$INSTALLATION" "$TMP/garde/installation"
for destination in "/" "$RACINE" "$TMP/garde/installation" "$TMP/garde/installation/static/essai" "$TMP/garde/absent/../installation"; do
  : > "$TMP/rm-demandes"
  PATH="$TMP/bin-realpath:$TMP/bin-rm:$PATH" ORG_INSTALLATION_DIR="$TMP/garde/installation" outil retirer "$destination"
  verifie "repli : retirer « ${destination#"$TMP/"} » reste refusé (code 1, aucune suppression demandée)" \
    eval '[ "$CODE" = "1" ] && sortie_contient "se confond" && [ ! -s "$TMP/rm-demandes" ]'
done
: > "$TMP/rm-demandes"
PATH="$TMP/bin-realpath:$TMP/bin-sans-python:$TMP/bin-rm:$PATH" outil retirer "$TMP/garde"
verifie "ni « realpath -m » ni python3 : refus qui nomme les deux outils, aucune suppression demandée" \
  eval '[ "$CODE" = "1" ] && sortie_contient "realpath -m" && sortie_contient "python3" && [ ! -s "$TMP/rm-demandes" ]'

echo "— verrou du dossier posé (backend/src/installation.verrou) : un seul déploiement à la fois y pose ses fichiers"
refuse_si_deploiement
export FAUX_TEMOIN_VERROU="$TMP/temoin-verrou"
verrou_vu() { [ -s "$FAUX_TEMOIN_VERROU" ]; }
faux_dossier; fichier_env
lance deploy.sh
verifie "pendant la construction, le verrou porte le numéro de deploy.sh, vivant" verrou_vu
ICI_ESPACE="$(readlink /proc/self/ns/pid 2>/dev/null)"
verifie "… et, en 2ᵉ ligne, son espace de processus (celui de ce test ; ligne vide hors Linux)" grep -qF "2ᵉ ligne : [$ICI_ESPACE]" "$FAUX_TEMOIN_VERROU"
verifie "construction faite, verrou rendu" eval '[ "$CODE" = "0" ] && [ "$(contexte | wc -l)" = "5" ] && depot_intact'
# Un autre déploiement, VIVANT (ici : ce test lui-même), tient le verrou et a posé ses fichiers
mkdir -p "$VERROU" "$POSE/static"; echo "$$" > "$VERROU/pid"; echo "fichier de l'autre déploiement" > "$POSE/static/logo.png"
lance deploy.sh
verifie "verrou tenu par un processus vivant : refus nommé (« un autre déploiement est en cours », son numéro)" \
  eval '[ "$CODE" != "0" ] && sortie_contient "n autre déploiement est en cours" && sortie_contient "processus $$"'
verifie "… rien n'est construit ni mis à jour" eval 'journal_sans "acr build" && journal_sans "containerapp update"'
verifie "… le dossier posé par l'autre et son verrou sont intacts" \
  eval '[ "$(cat "$POSE/static/logo.png" 2>/dev/null)" = "fichier de l'"'"'autre déploiement" ] && [ "$(cat "$VERROU/pid" 2>/dev/null)" = "$$" ]'
fichier_env avec-dev
lance deploy.sh --dev
verifie "… de même pour deploy.sh --dev" \
  eval '[ "$CODE" != "0" ] && sortie_contient "n autre déploiement est en cours" && journal_sans "acr build" && [ -f "$POSE/static/logo.png" ] && [ "$(cat "$VERROU/pid" 2>/dev/null)" = "$$" ]'
# Les suites de tests à faux « az » lancent le vrai deploy.sh sur le dépôt : elles refusent de tourner
SORTIE="$(bash -c '. "$1/commun.sh"; echo "suite lancée"' essai "$TESTS_DIR" 2>&1)"; CODE=$?
verifie "… une suite de tests lancée pendant ce déploiement refuse de tourner (code 1), sans toucher au dossier posé" \
  eval '[ "$CODE" = "1" ] && sortie_contient "éploiement est en cours" && ! sortie_contient "suite lancée" && [ -f "$POSE/static/logo.png" ] && [ -d "$VERROU" ]'
rm -rf "$POSE" "$VERROU"
# Verrou resté d'un déploiement arrêté brutalement (processus mort) : repris, avec un message
( : ) & mort=$!; wait "$mort"
mkdir -p "$VERROU" "$POSE/static"; echo "$mort" > "$VERROU/pid"; echo "reste" > "$POSE/static/banniere.png"
: > "$FAUX_TEMOIN_VERROU"
lance deploy.sh
verifie "verrou d'un processus mort : repris, avec un message qui le dit" eval '[ "$CODE" = "0" ] && sortie_contient "repris" && sortie_contient "$mort"'
verifie "… construction faite avec les fichiers de l'installation, sans le reste ; verrou rendu" \
  eval '[ "$(contexte | wc -l)" = "5" ] && journal_sans "banniere.png" && verrou_vu && depot_intact'
mkdir -p "$VERROU"
lance deploy.sh
verifie "verrou sans numéro (arrêt entre la création et l'écriture) : repris aussi" eval '[ "$CODE" = "0" ] && sortie_contient "repris" && depot_intact'
# Un dossier de l'installation rangé là où se pose le verrou n'est jamais effacé (le verrou se rend sans rien supprimer d'autre)
mkdir -p "$VERROU/static"; printf '\211PNG\r\n\032\nfaux logo' > "$VERROU/static/logo.png"
ORG_INSTALLATION_DIR="$VERROU" lance deploy.sh
verifie "ORG_INSTALLATION_DIR sur le dossier du verrou : le fichier de l'installation est toujours là" [ -f "$VERROU/static/logo.png" ]
rm -rf "$VERROU" "$POSE"
SORTIE="$(bash -c '. "$1/commun.sh"; echo "suite lancée"' essai "$TESTS_DIR" 2>&1)"; CODE=$?
verifie "sans déploiement en cours : une suite de tests se lance" eval '[ "$CODE" = "0" ] && sortie_contient "suite lancée"'

echo "— verrou pris depuis un AUTRE espace de processus (bac à sable d'un assistant, conteneur) : le numéro n'y dit rien"
refuse_si_deploiement
# verrou_d_essai <numéro> [2ᵉ ligne] : verrou et dossier posé écrits à la main, comme les tiendrait un autre déploiement
verrou_d_essai() {
  rm -rf "$POSE" "$VERROU"; mkdir -p "$VERROU" "$POSE/static"
  if [ $# -ge 2 ]; then printf '%s\n%s\n' "$1" "$2" > "$VERROU/pid"; else echo "$1" > "$VERROU/pid"; fi
  echo "fichier de l'autre déploiement" > "$POSE/static/logo.png"; VERROU_AVANT="$(cat "$VERROU/pid")"
}
verrou_et_pose_intacts() { [ "$(cat "$POSE/static/logo.png" 2>/dev/null)" = "fichier de l'autre déploiement" ] && [ "$(cat "$VERROU/pid" 2>/dev/null)" = "$VERROU_AVANT" ]; }
suite_d_essai() { SORTIE="$(bash -c '. "$1/commun.sh"; echo "suite lancée"' essai "$TESTS_DIR" 2>&1)"; CODE=$?; }
( : ) & mort=$!; wait "$mort"
faux_dossier; fichier_env
verrou_d_essai "$mort" "$AUTRE_ESPACE"
suite_d_essai
verifie "verrou d'un autre espace, numéro inconnu ici : une suite de tests refuse de tourner (code 1)" eval '[ "$CODE" = "1" ] && ! sortie_contient "suite lancée"'
verifie "… le message parle d'un autre terminal ou d'une autre session, nomme le verrou et donne la commande qui le supprime" \
  eval 'sortie_contient "autre terminal" && sortie_contient "autre session" && sortie_contient "rm -r \"$VERROU\""'
verifie "… le dossier posé et le verrou sont intacts" verrou_et_pose_intacts
verrou_d_essai "$$" "$AUTRE_ESPACE"
suite_d_essai
verifie "verrou d'un autre espace, numéro qui est ici celui d'un autre programme : même refus, rien n'est touché" \
  eval '[ "$CODE" = "1" ] && sortie_contient "autre session" && ! sortie_contient "suite lancée" && verrou_et_pose_intacts'
verrou_d_essai "$mort" "$AUTRE_ESPACE"
lance deploy.sh
verifie "deploy.sh, lui, ne refuse jamais sur ce critère : verrou repris comme avant, avec son message (code 0)" \
  eval '[ "$CODE" = "0" ] && sortie_contient "repris" && sortie_contient "$mort" && [ "$(contexte | wc -l)" = "5" ] && depot_intact'
verrou_d_essai "$mort" "$ICI_ESPACE"
suite_d_essai
verifie "verrou du même espace, processus mort : une suite de tests se lance, comme avant" eval '[ "$CODE" = "0" ] && sortie_contient "suite lancée"'
lance deploy.sh
verifie "… et deploy.sh le reprend, comme avant" eval '[ "$CODE" = "0" ] && sortie_contient "repris" && [ "$(contexte | wc -l)" = "5" ] && depot_intact'
verrou_d_essai "$$" "$ICI_ESPACE"
suite_d_essai
verifie "verrou du même espace, processus vivant : refus d'avant, qui donne son numéro ; rien n'est touché" \
  eval '[ "$CODE" = "1" ] && sortie_contient "processus $$" && ! sortie_contient "autre session" && ! sortie_contient "suite lancée" && verrou_et_pose_intacts'
lance deploy.sh
verifie "… et deploy.sh refuse, comme avant" eval '[ "$CODE" != "0" ] && sortie_contient "n autre déploiement est en cours" && sortie_contient "processus $$" && journal_sans "acr build" && verrou_et_pose_intacts'
for cas in "sans 2ᵉ ligne (verrou d'une version d'avant)" "2ᵉ ligne vide (hors Linux)"; do
  case "$cas" in sans*) verrou_d_essai "$mort" ;; *) verrou_d_essai "$mort" "" ;; esac
  suite_d_essai
  verifie "verrou $cas, processus mort : une suite de tests se lance, comme avant" eval '[ "$CODE" = "0" ] && sortie_contient "suite lancée"'
  lance deploy.sh
  verifie "… et deploy.sh le reprend, comme avant" eval '[ "$CODE" = "0" ] && sortie_contient "repris" && [ "$(contexte | wc -l)" = "5" ] && depot_intact'
  case "$cas" in sans*) verrou_d_essai "$$" ;; *) verrou_d_essai "$$" "" ;; esac
  suite_d_essai
  verifie "verrou $cas, processus vivant : refus d'avant ; rien n'est touché" \
    eval '[ "$CODE" = "1" ] && sortie_contient "processus $$" && ! sortie_contient "suite lancée" && verrou_et_pose_intacts'
done
rm -rf "$POSE" "$VERROU"

echo "— recompte juste avant l'envoi : un dossier posé dont le nombre de fichiers a changé arrête le déploiement"
refuse_si_deploiement
# Faux « find » : au 2ᵉ comptage du dossier posé par deploy.sh (le recompte, juste avant « az acr build »), il exécute
# d'abord $ENTRE_POSE_ET_ENVOI — ce qu'un autre programme ferait à cet instant
VRAI_FIND="$(command -v find)"; mkdir -p "$TMP/bin-find"
cat > "$TMP/bin-find/find" <<FIND
#!/bin/sh
if [ "\$#" = 3 ] && [ "\$1" = "$POSE" ] && [ "\$2 \$3" = "-type f" ]; then
  echo comptage >> "$TMP/comptages"
  [ "\$(grep -c '' "$TMP/comptages")" != 2 ] || eval "\${ENTRE_POSE_ET_ENVOI:-:}"
fi
exec "$VRAI_FIND" "\$@"
FIND
chmod +x "$TMP/bin-find/find"
if [ "$(PATH="$TMP/bin-find:$PATH" command -v find)" != "$TMP/bin-find/find" ]; then
  echo "Le faux find n'est pas celui qui serait appelé : tests abandonnés" >&2
  exit 1
fi
entre_pose_et_envoi() { local action="$1"; shift; : > "$TMP/comptages"; ENTRE_POSE_ET_ENVOI="$action" PATH="$TMP/bin-find:$PATH" "$@"; }
rien_de_construit() { journal_sans "acr build" && journal_sans "containerapp update" && ! sortie_contient "joints à l'image"; }
faux_dossier; fichier_env
entre_pose_et_envoi ":" lance deploy.sh
verifie "contrôle : rien ne change entre la pose et l'envoi — déploiement normal (code 0), 5 fichiers envoyés" \
  eval '[ "$CODE" = "0" ] && [ "$(contexte | wc -l)" = "5" ] && journal_contient "containerapp update" && ! sortie_contient "attendus" && depot_intact'
verifie "… la ligne « joints à l'image : 5 » est toujours là, juste avant « Construction de l'image »" \
  eval 'printf "%s\n" "$SORTIE" | grep -A 1 "Fichiers propres à l'"'"'installation joints à l'"'"'image : 5" | grep -q "Construction de l'"'"'image"'
entre_pose_et_envoi "rm -rf '$POSE'" lance deploy.sh
verifie "dossier posé vidé entre la pose et l'envoi : deploy.sh s'arrête (code non nul) et dit ce qu'il a vu — le nombre a changé (5 attendus, 0 présents)" \
  eval '[ "$CODE" != "0" ] && sortie_contient "Le nombre de fichiers propres à l'"'"'installation a changé pendant le déploiement (5 attendus, 0 présents)"'
verifie "… « rien n'a été construit ni déployé », « relancez », sans autre programme au travail dans ce dépôt" \
  eval 'sortie_contient "rien n'"'"'a été construit ni déployé" && sortie_contient "elancez le déploiement" && sortie_contient "sans autre programme"'
verifie "… ni construction ni mise à jour demandées à Azure, la ligne « joints à l'image » n'est pas affichée" rien_de_construit
verifie "… verrou rendu, rien ne reste dans le dépôt" depot_intact
entre_pose_et_envoi "rm -rf '$POSE' '$VERROU'" lance deploy.sh
verifie "dossier posé ET verrou retirés (ce que laisse une suite de tests lancée d'un autre espace) : même arrêt, rien ne reste" \
  eval '[ "$CODE" != "0" ] && sortie_contient "5 attendus, 0 présents" && rien_de_construit && depot_intact'
entre_pose_et_envoi "rm -f '$POSE/static/logo.png'" lance deploy.sh
verifie "un seul fichier posé retiré : même arrêt (5 attendus, 4 présents), rien de construit, rien ne reste" \
  eval '[ "$CODE" != "0" ] && sortie_contient "5 attendus, 4 présents" && rien_de_construit && depot_intact'
fichier_env avec-dev
entre_pose_et_envoi "rm -rf '$POSE'" lance deploy.sh --dev
verifie "de même pour deploy.sh --dev : arrêt avant toute construction, rien ne reste" \
  eval '[ "$CODE" != "0" ] && sortie_contient "5 attendus, 0 présents" && rien_de_construit && depot_intact'
fichier_env
# Le verrou a changé de main et le dossier a été reposé par l'autre : arrêt, sans toucher à ce qui est à l'autre
entre_pose_et_envoi "echo $$ > '$VERROU/pid'; rm -rf '$POSE'; mkdir -p '$POSE/static'; echo \"fichier de l'autre déploiement\" > '$POSE/static/logo.png'" lance deploy.sh
verifie "verrou repris par un autre déploiement, qui a reposé ses fichiers : arrêt (5 attendus, 1 présents), rien de construit" \
  eval '[ "$CODE" != "0" ] && sortie_contient "5 attendus, 1 présents" && rien_de_construit'
verifie "… le dossier posé par l'autre et son verrou sont laissés" \
  eval '[ "$(cat "$POSE/static/logo.png" 2>/dev/null)" = "fichier de l'"'"'autre déploiement" ] && [ "$(cat "$VERROU/pid" 2>/dev/null)" = "$$" ]'
rm -rf "$POSE" "$VERROU"
# Installation qui ne fournit aucun fichier : rien n'est posé, rien n'est annoncé, rien ne change
rm -rf "$INSTALLATION"; mkdir -p "$INSTALLATION"
entre_pose_et_envoi ":" lance deploy.sh
verifie "installation sans aucun fichier : déploiement normal (code 0), rien d'annoncé, rien dans le contexte" \
  eval '[ "$CODE" = "0" ] && journal_contient "acr build" && journal_contient "containerapp update" && journal_sans "contexte installation" && ! sortie_contient "propres à l'"'"'installation" && depot_intact'
entre_pose_et_envoi "mkdir -p '$POSE/static'; echo intrus > '$POSE/static/logo.png'" lance deploy.sh
verifie "installation sans aucun fichier, un fichier apparu dans le dossier posé : arrêt (0 attendus, 1 présents), rien de construit, rien ne reste" \
  eval '[ "$CODE" != "0" ] && sortie_contient "0 attendus, 1 présents" && rien_de_construit && depot_intact'

echo "— même contrôle après la construction : un verrou repris ou retiré, un nombre de fichiers changé PENDANT l'envoi arrêtent avant de déployer"
refuse_si_deploiement
# Le faux « az » exécute $FAUX_PENDANT_CONSTRUCTION pendant « acr build », contexte déjà lu : deploy.sh ne peut pas
# savoir ce qui est parti — il ne déploie pas
construite_non_deployee() { journal_contient "acr build" && journal_sans "containerapp update" && sortie_contient "ou leur nombre a changé, pendant la construction" && sortie_contient "pas été déployée" && sortie_contient "elancez le déploiement"; }
faux_dossier; fichier_env
FAUX_PENDANT_CONSTRUCTION="rm -rf '$POSE' '$VERROU'" lance deploy.sh
verifie "dossier posé et verrou retirés pendant la construction (suite de tests d'un autre espace) : arrêt (code non nul), 5 attendus, 0 présents" \
  eval '[ "$CODE" != "0" ] && sortie_contient "5 attendus, 0 présents"'
verifie "… image construite mais PAS déployée, le message le dit et fait relancer ; version inchangée ; rien ne reste" \
  eval 'construite_non_deployee && [ "$(version)" = "0.1.53" ] && depot_intact'
FAUX_PENDANT_CONSTRUCTION="rm -f '$POSE/static/logo.png'" lance deploy.sh
verifie "un seul fichier retiré pendant la construction : même arrêt (5 attendus, 4 présents), rien ne reste" \
  eval '[ "$CODE" != "0" ] && sortie_contient "5 attendus, 4 présents" && construite_non_deployee && depot_intact'
FAUX_PENDANT_CONSTRUCTION="echo $$ > '$VERROU/pid'" lance deploy.sh
verifie "verrou repris par un autre déploiement pendant la construction, même nombre de fichiers : même arrêt" \
  eval '[ "$CODE" != "0" ] && sortie_contient "5 attendus, 5 présents" && construite_non_deployee'
verifie "… le verrou et le dossier, qui sont maintenant à l'autre, sont laissés" eval '[ "$(cat "$VERROU/pid" 2>/dev/null)" = "$$" ] && [ -f "$POSE/static/logo.png" ]'
rm -rf "$POSE" "$VERROU"
fichier_env avec-dev
FAUX_PENDANT_CONSTRUCTION="rm -rf '$POSE' '$VERROU'" lance deploy.sh --dev
verifie "de même pour deploy.sh --dev : image construite, application de dev non modifiée, rien ne reste" \
  eval '[ "$CODE" != "0" ] && construite_non_deployee && depot_intact'
fichier_env
rm -rf "$INSTALLATION"; mkdir -p "$INSTALLATION"
FAUX_PENDANT_CONSTRUCTION="rm -rf '$VERROU'" lance deploy.sh
verifie "installation sans aucun fichier, verrou repris puis rendu par un autre pendant la construction : arrêt aussi (l'autre a pu poser les siens)" \
  eval '[ "$CODE" != "0" ] && sortie_contient "0 attendus, 0 présents" && construite_non_deployee && depot_intact'
FAUX_PENDANT_CONSTRUCTION=":" lance deploy.sh
verifie "contrôle : rien ne se passe pendant la construction — déploiement normal (code 0)" \
  eval '[ "$CODE" = "0" ] && journal_contient "containerapp update" && ! sortie_contient "attendus" && depot_intact'

verifie "état git du dépôt inchangé par ces essais" [ "$(git -C "$RACINE" status --porcelain 2>/dev/null)" = "$AVANT" ]
bilan
