# Déploiement sur Microsoft Azure

*Documentation de Gestion Association — [retour au sommaire](../README.md#pour-aller-plus-loin).*

## Ce qui est créé

| Ressource | Rôle |
|---|---|
| Groupe de ressources `rg-<AZURE_ENV_NAME>` | Regroupe toutes les ressources |
| Azure Container Apps `ca-asso-…` (1 instance, port 8080 ; préfixe `asso` réglable : `ORG_RESOURCE_PREFIX`) | Application Spring Boot + Angular (image `gestion-association`), HTTPS |
| Azure Container Registry (Basic) | Images Docker de l'application |
| Identité managée `id-…` | Tirage des images (AcrPull) et connexion **sans mot de passe** à PostgreSQL |
| Azure Database for PostgreSQL Flexible Server 16 (Burstable B1ms, sauvegardes 14 jours) + base `gestion_association` | Données ; authentification **Entra ID uniquement**, l'identité managée en est administratrice |
| Log Analytics | Journaux de l'application |
| Azure Key Vault `kv-asso-…` (même préfixe) | Clé de chiffrement des mots de passe de l'onglet Administratif (rôle *Key Vault Secrets User* : lecture seule pour l'identité managée) |

**Création et chargement de la base** : le serveur et la base sont créés par Bicep (`infra/`). Au **premier démarrage**, l'application exécute les migrations Flyway : `V1` schéma, `V2` données de démonstration fictives (une saison d'exemple ; `ORG_START_EMPTY=true` les retire d'une base neuve), `V3` historique, `V4`–`V5` paramètres (lien SharePoint, seuils de présence), `V6` commentaires des tâches, `V7` fusion des contacts dans Administratif (propriétaire, mot de passe) et messages aux utilisateurs, `V8` comptes rendus et date de mise à jour des entrées administratives, `V9` recalcul des couleurs Jour J, `V10` lien compte Microsoft 365 ↔ membre (« Mes tâches »), `V11` onglet « À faire », `V14` nom d'affichage et retrait des comptes, `V13` liens comptes ↔ membres confirmés par un administrateur, `V12` commentaires multiples, `V15` image et dernière connexion des comptes, `V16` récapitulatif par e-mail (fréquence, adresse personnelle), `V17` mots de passe chiffrés, `V18` ouvertures de l'application (rapport hebdomadaire), `V19` adhérents et cotisations, `V20` majuscules des noms des adhérents (migration Java `db/migration/V20__Adherents_name_case.java`), `V21` catégories (sous-onglets) de l'onglet Administratif, `V22` statut des adhérents (adhérent, membre, bureau et fonction), `V23` date fixe d'une tâche et bloc-notes (Notes), `V24` stocks et sondages, `V25` sous-pages des Notes et apparence par appareil (ordinateur / smartphone) de chaque compte, `V26` sous-catégories des stocks, `V27` Gym (participants, paiements, séances ; la table du compte de la section, `gym_ledger_entries`, n'est plus utilisée par l'application mais reste en base et dans la sauvegarde), `V28` catégories de stock revues, `V29` ordre choisi par glisser-déposer (« À faire », Stocks), `V30` notifications de l'application Android, `V31` jetons des notifications push, `V32` catégories des tâches, `V33` comptes connectés sur un même appareil, `V34` type d'appareil des ouvertures de l'application (rapport hebdomadaire), `V35` photos dans les pages de Notes, `V36` comptes rendus et sondages rattachés à une saison, `V37`–`V38` messagerie instantanée et ses pièces jointes, `V39` Historique sans limite de taille par ligne, `V40` activité des comptes (sûreté), `V41` galerie photos, `V42` favoris de la galerie, `V43` notifications de tous les comptes ouverts sur un appareil, `V44` logo de l'association choisi par les administrateurs, `V45` favoris personnels, `V46` catégories des Stocks (liste ordonnée), `V47` comptabilité du bureau (comptes, natures, exercices, écritures, liste des justificatifs ; tables vides), `V48` comptabilités à part (table vide ; colonne facultative sur les comptes, les natures et les exercices : sans valeur, la comptabilité principale). Les démarrages suivants n'appliquent que les nouvelles migrations : les données saisies sont conservées. Une migration déjà appliquée ne doit **jamais** être modifiée (Flyway refuse alors de démarrer). L'application s'exécute à l'heure française (`Europe/Paris`, fixée dans `GestionAssociationApplication`).

## Variables d'environnement de déploiement

Modèle complet et commenté : [`.env.azure.example`](../.env.azure.example). Les variables marquées **obligatoire** n'ont pas de valeur par défaut : `deploy.sh` s'arrête, avant tout appel à Azure, en nommant celle qui manque.

`.env.azure` est propre à votre installation et ignoré par git. Ce qui ne se règle pas par une variable de ce tableau — images par défaut, script du navigateur, reprise d'une base existante, réglages et icônes de l'application Android — se range dans `.config/gestion-association/`, ignoré par git lui aussi : voir « Où vit la configuration de votre association », dans [Installer l'application pour votre association](installation.md#installer-lapplication-pour-votre-association).

| Variable | Défaut | Description |
|---|---|---|
| `AZURE_ENV_NAME` | *(voir `.env.azure.example`)* | Nom de l'environnement (groupe `rg-<nom>`), par exemple `asso-prod` |
| `AZURE_LOCATION` | `francecentral` | Région Azure |
| `AZURE_SUBSCRIPTION_ID` | abonnement courant | Abonnement Azure |
| `ORG_RESOURCE_PREFIX` | `asso` | Préfixe des noms de l'application, de l'application de dev et du coffre de clés (`ca-<préfixe>-…`, `ca-<préfixe>-dev-…`, `kv-<préfixe>-…`) : une lettre minuscule puis des minuscules ou des chiffres, sans accent, 7 caractères au plus. **À ne plus changer une fois l'installation créée** : Azure créerait une seconde installation — `deploy.sh` s'arrête, avant tout appel à Azure, si le préfixe n'est pas celui de l'application connue de `.env.azure` |
| `ORG_NAME` | *(vide = « Mon association »)* | Nom complet de l'association (menu latéral, « À propos », pied des e-mails) |
| `ORG_SHORT_NAME` | *(vide = « Asso »)* | Sigle (titre de l'onglet, objet des e-mails, icône de l'application installée) |
| `ORG_APP_NAME` | *(vide = le sigle)* | Nom de l'application (« À propos », pages de connexion) |
| `ORG_SINCE` | *(vide)* | Année de création affichée dans « À propos » ; vide = année non affichée |
| `ORG_WELCOME` | *(vide = « <nom de l'association>. Bienvenue ! »)* | Texte d'accueil affiché à l'ouverture de l'application |
| `ORG_SOURCE_URL` | *(vide = dépôt du projet)* | Adresse `https://` du code source, proposée à tous dans « À propos » (lien « Code source ») : à régler par qui met en service une version **modifiée** (voir [Licence](../README.md#licence)) ; une valeur invalide empêche le démarrage |
| `ORG_SOURCE_LINK` | *(vide = `true`)* | `false` : le lien « Code source » n'est pas affiché dans « À propos ». Permis seulement à qui met en service l'application **sans la modifier**, ou propose le code de sa version à ses utilisateurs par un autre moyen (voir [Licence](../README.md#licence)). `true` ou vide : lien affiché. Autre valeur : `deploy.sh` s'arrête sans rien provisionner, et l'application refuse de démarrer |
| `ORG_START_EMPTY` | `false` | `true` : une base **neuve** démarre vide, sans les données de démonstration. N'a d'effet qu'au tout premier démarrage de l'application sur une base neuve : sans effet sur une installation en service, à régler avant le premier déploiement. Le dev suit le même réglage (après `dev-reset.sh`). Autre valeur que `true` / `false` : `deploy.sh` s'arrête sans rien provisionner |
| `ORG_ENTRA_TENANT_ID` | **obligatoire** | GUID du tenant Microsoft 365 (exemple : `00000000-0000-0000-0000-000000000000`) |
| `ORG_TENANT_DOMAIN` | **obligatoire** | Domaine du tenant (connexion directe ; exemple : `association.example`) |
| `ORG_ENTRA_APP_NAME` | `Gestion Association` | Nom de l'inscription d'application créée automatiquement |
| `ORG_ENTRA_CLIENT_ID` | *(auto)* | Application (client) ID Entra ID |
| `ORG_ENTRA_CLIENT_CERTIFICATE` | *(auto)* | Certificat client auto-signé (clé privée + certificat PEM en Base64, secret Container Apps, 2 ans) : l'application s'authentifie auprès d'Entra ID par assertion signée (`private_key_jwt`), sans secret client |
| `ORG_ACCOUNTS_COOKIE` | *(vide = `ORG_ACCOUNTS`)* | Nom du cookie qui retient, sur chaque appareil, les comptes déjà connectés (changement de compte). À régler quand deux installations sont servies par un même hôte (les cookies ne distinguent pas les ports), ou pour garder le nom d'une installation existante que celle-ci reprend. Une lettre, puis lettres sans accent, chiffres, `_` ou `-`, 64 caractères au plus, hors `JSESSIONID` et `XSRF-TOKEN` ; une valeur invalide est refusée par `deploy.sh` et empêche le démarrage. Le changer sur une installation en service vide une fois la liste des comptes mémorisés sur les appareils : chacun s'y reconnecte une fois |
| `ORG_FCM_SERVICE_ACCOUNT` | *(vide)* | Compte de service Firebase (JSON en Base64, secret Container Apps) pour les notifications push de l'application Android, renseigné par `scripts/android/setup-push.sh` ; vide = pas de push |
| `ORG_MEMBERS_GROUP` | **obligatoire** | Groupe Microsoft 365 des membres : il donne accès à l'application (exemple : `membres@association.example`) |
| `ORG_BUREAU_GROUP` | **obligatoire** | Groupe du bureau (exemple : `bureau@association.example`) |
| `ORG_ADMINS` | **obligatoire** | Administrateurs, séparés par des virgules (exemple : `admin@association.example`) |
| `ORG_POSTGRES_SKU` | `Standard_B1ms` | Taille du serveur PostgreSQL |
| `ORG_POSTGRES_DATABASE` | `gestion_association` | Nom de la base. **À ne plus changer une fois l'installation créée** : une seconde base, vide, serait créée et l'application y serait branchée — `deploy.sh` s'arrête, avant tout appel à Azure, si ce n'est pas la base connue de `.env.azure` (`POSTGRES_DATABASE`) |
| `ORG_POSTGRES_DEV_DATABASE` | `gestion_association_dev` | Nom de la base de l'environnement de développement : il se termine par `_dev` et n'est jamais celui de la base de production (sinon `deploy.sh` s'arrête). **À ne plus changer une fois l'installation créée** : une seconde base de dev, vide, serait créée — `deploy.sh` s'arrête si ce n'est pas la base de dev connue de `.env.azure` (`POSTGRES_DATABASE_DEV`) |
| `ORG_POSTGRES_SERVER_NAME` | *(vide = serveur habituel)* | Nom du serveur PostgreSQL à utiliser après une restauration de la base (« Revenir à la version précédente ») |
| `ORG_DEV_ENABLED` | `false` | `true` : crée l'environnement de développement (base `gestion_association_dev` et seconde application), au prochain `deploy.sh --infra-dev` (le dev seul) ou `--infra` |
| `ORG_DEV_ADMINS` | *(= `ORG_ADMINS`)* | Seuls comptes qui ont accès au dev |
| `ORG_DEV_MAIL_TO` | *(vide = aucun e-mail)* | Seule adresse qui reçoit les e-mails du dev |
| `ORG_DEV_SHAREPOINT_ROOT_FOLDER` | *(vide = désactivé)* | Dossier d'essai SharePoint du dev |
| `ORG_APP_URL` | *(vide)* | Adresse publique de l'application (liens des e-mails), ex. `https://association.example` |
| `ORG_MAIL_SENDER` | **obligatoire** | Boîte d'envoi des e-mails (exemple : `contact@association.example`) |
| `ORG_SHAREPOINT_SITE` | *(vide = désactivé)* | Site SharePoint des documents : `association.sharepoint.example` (site racine, bibliothèque « Documents » = `Shared Documents`) ou `hôte:/sites/xxx` |
| `ORG_SHAREPOINT_LIBRARY` | `Documents` | Bibliothèque de documents |
| `ORG_SHAREPOINT_ROOT_FOLDER` | *(racine)* | Dossier de départ, ex. `Planning/Partage` ; la galerie photos range ses fichiers dans un sous-dossier, `Photos` par défaut (propriété `asso.sharepoint.photos-folder`), que les administrateurs changent dans Administration › Accès et affichage |
| `ORG_SHAREPOINT_PHOTOS_FOLDER` | `Photos` | Dossier de la galerie photos tant que les administrateurs n'en ont pas choisi un autre dans l'application |
| `ORG_BACKUP_SHAREPOINT_FOLDER` | `Sauvegardes_Application` | Dossier de la sauvegarde quotidienne, à la racine de la bibliothèque (réglage lu aussi par `sharepoint-backup-access.sh`) |
| `ORG_BACKUP_NAME` | `gestion-association` | Nom de la sauvegarde : format du fichier (`<nom>-backup`, exigé à l'import), nom du fichier exporté (`<nom>-AAAAMMJJ-HHMM.json`) et des fichiers déposés dans SharePoint (`<nom>-AAAA-MM-JJ.json`, `<nom>-dev-…` dans le dev : ce sont eux que la purge retire). Minuscules sans accent, chiffres et tirets, 40 caractères au plus ; une valeur invalide est refusée par `deploy.sh` et empêche le démarrage. **À ne pas changer une fois des sauvegardes faites** : elles ne s'importeraient plus, et celles du dossier ne seraient plus purgées. Le `.gitignore` du dépôt ignore ces fichiers d'après la forme de leur nom, quel que soit `<nom>` ; un fichier renommé à la main n'est pas couvert : gardez les sauvegardes hors du dépôt |
| `ORG_SHAREPOINT_URL` | *(vide = accueil du SharePoint du site)* | Adresse `https://` du lien « SharePoint » du menu Microsoft |

Variables transmises à l'application (Container App), sous les noms que lit `application.yml` : `ORG_ENTRA_TENANT_ID`, `ORG_ENTRA_CLIENT_ID`, `ORG_ENTRA_CLIENT_CERTIFICATE` (secret), `ORG_TENANT_DOMAIN`, `ORG_MEMBERS_GROUP`, `ORG_BUREAU_GROUP`, `ORG_ADMINS`, `SPRING_DATASOURCE_URL` (JDBC PostgreSQL avec le plugin d'authentification Entra ID de l'identité managée), `SPRING_DATASOURCE_USERNAME` (nom de l'identité managée), `SPRING_DATASOURCE_PASSWORD` (vide : aucun mot de passe), `ORG_SHAREPOINT_SITE`, `ORG_SHAREPOINT_LIBRARY`, `ORG_SHAREPOINT_ROOT_FOLDER`, `ORG_MAIL_SENDER`, `ORG_APP_URL`, `ORG_KEY_VAULT_URI` (adresse du coffre de clés), `AZURE_CLIENT_ID` (identité managée, pour lire la clé du coffre), `ORG_FCM_SERVICE_ACCOUNT` (secret, seulement s'il est renseigné) et `PORT` ; `ORG_VERSION` (numéro affiché dans « À propos ») est posée dans l'image par le `Dockerfile`. S'y ajoutent, en production comme en dev, les variables d'identité de l'association quand elles sont réglées : `ORG_NAME`, `ORG_SHORT_NAME`, `ORG_APP_NAME`, `ORG_SINCE`, `ORG_WELCOME`, `ORG_START_EMPTY`, `ORG_SOURCE_URL`, `ORG_SOURCE_LINK` ; de même les réglages SharePoint facultatifs `ORG_SHAREPOINT_PHOTOS_FOLDER`, `ORG_BACKUP_SHAREPOINT_FOLDER`, `ORG_SHAREPOINT_URL`, le nom de la sauvegarde `ORG_BACKUP_NAME` et le nom du cookie des comptes mémorisés `ORG_ACCOUNTS_COOKIE`. L'application de développement reçoit en plus `ORG_ENVIRONMENT=dev`, `ORG_DEV_MAIL_TO` et `ORG_PASSWORD_KEY_SECRET`. Les noms `ORG_ENTRA_*` évitent toute confusion avec les variables `AZURE_*` lues par les SDK Azure Identity. Hors Azure, l'application se configure par ces mêmes variables.

Sorties du déploiement : `WEB_URI`, `AZURE_RESOURCE_GROUP`, `AZURE_CONTAINER_APP_NAME`, `AZURE_CONTAINER_REGISTRY_NAME`/`_ENDPOINT`, `AZURE_MANAGED_IDENTITY_NAME`/`_CLIENT_ID`, `POSTGRES_SERVER`, `POSTGRES_SERVER_NAME`, `POSTGRES_DATABASE`, `AZURE_KEY_VAULT_NAME`, `AZURE_LOCATION`. Avec l'environnement de développement : `DEV_WEB_URI`, `AZURE_CONTAINER_APP_DEV_NAME`, `POSTGRES_DATABASE_DEV` — les trois seules variables que `deploy.sh --infra-dev` écrit dans `.env.azure`.

## Prérequis

- Un **abonnement Azure** (de préférence rattaché au tenant Microsoft 365 de l'association), [Azure CLI](https://aka.ms/installazurecli) avec `containerapp update --no-wait --revision-suffix`, Git, Bash 4 ou plus récent et `curl`.
- Un compte **administrateur général** du tenant Microsoft 365 pour l'inscription d'application et le consentement administrateur (Microsoft 365 Basic inclut Entra ID Free, suffisant). Ne l'utilisez pas pour les [mises à jour quotidiennes](#compte-de-déploiement-à-droits-limités).
- Pas besoin de Docker en local : l'image est construite dans Azure Container Registry. Seuls les dossiers `frontend/` et `backend/` et le fichier `README.md` (crédit du logiciel) y sont envoyés (`.dockerignore`, en liste blanche) : ni `.env.azure`, ni `.config/` (clé de signature Android, projet Firebase), ni `android/` (APK), ni aucun autre fichier posé à la racine du dépôt.

## Option A : Azure CLI (script complet)

**Avant une mise en production**, utilisez la branche `main` du clone et vérifiez `git status` : aucun changement
local, y compris `VERSION`, ni fichier non suivi. Cela vaut pour la commande sans option comme pour `--promote`.
Les fichiers propres à l'installation, ignorés par Git, ne sont pas à commiter. N'éditez pas le dépôt et ne lancez
pas d'autres scripts pendant l'opération. Si le dev existe, préférez le parcours en deux temps décrit plus bas.

```bash
az login --tenant association.example    # le domaine de votre tenant
cp .env.azure.example .env.azure      # puis renseigner les variables obligatoires (tenant, groupes, administrateurs, boîte d'envoi)
./scripts/azure/deploy.sh
```

Le script : crée l'inscription d'application Entra ID (permissions Graph déléguées `openid profile email offline_access User.Read GroupMember.Read.All Files.ReadWrite.All Sites.Read.All` et d'application `Mail.Send` et `Sites.Selected`, consentement administrateur, certificat client auto-signé généré avec `openssl` dont seule la partie publique est déclarée dans Entra ID) et l'enregistre dans `.env.azure` ; déploie l'infrastructure ; construit l'image dans ACR ; met à jour la Container App ; déclare `WEB_URI/login/oauth2/code/azure` comme URI de redirection ; attend que l'application réponde (schéma et données chargés). Relancez-le pour chaque nouvelle version : l'infrastructure est mise à jour sans perte de données.

**Voir avant de provisionner** : `./scripts/azure/deploy.sh --infra --what-if` montre ce que le provisionnement demanderait à Azure (`az deployment sub what-if`, avec les mêmes paramètres et après les mêmes contrôles que `--infra`), sans rien créer ni modifier : `.env.azure` n'est pas écrit, aucune image n'est construite. Sur une installation en place, on doit y lire : aucune création (`+`) — hors la base et l'application de dev si `ORG_DEV_ENABLED` vient d'être activé —, aucune suppression de ressource (`-`), des modifications (`~`) sur les applications. Un `+` sur une application, un coffre de clés ou une base annonce une seconde installation à côté de celle qui existe : ne provisionnez pas, revoyez `ORG_RESOURCE_PREFIX` et les noms des bases dans `.env.azure`. Azure peut ne pas détailler l'application de dev (module dont les paramètres se lisent sur les ressources existantes) : il le signale alors par un diagnostic, et l'aperçu ne dit rien d'elle — pour le dev, voyez `--infra-dev --what-if`. L'aperçu n'appelle pas `entra-app.sh` (qui écrit dans Entra ID) : l'inscription doit déjà être dans `.env.azure` (`ORG_ENTRA_CLIENT_ID`, `ORG_ENTRA_CLIENT_CERTIFICATE`), sinon il s'arrête en renvoyant à ce script.

**Domaine personnalisé (ex. `association.example`)** : ajoutez-le une fois dans le portail Azure (Container App › Domaines personnalisés, certificat géré gratuit). Les déploiements suivants le **conservent** : `deploy.sh` relit les domaines liés à l'application et les transmet à Bicep (paramètre `customDomains`), et les URI de redirection Entra ID sont **ajoutées** à celles existantes (`https://<domaine>/login/oauth2/code/azure` comprise), jamais remplacées. `ORG_CUSTOM_DOMAINS` (facultatif, `.env.azure`) relie de nouveau un domaine retiré, si son certificat géré existe encore dans l'environnement.

## Option B : Azure Developer CLI (`azd`)

```bash
az login --tenant association.example   # le domaine de votre tenant ; utilisé par les hooks pour l'inscription Entra ID
azd auth login
azd env new asso-prod
azd env set AZURE_LOCATION francecentral
# variables obligatoires du tableau (et, au besoin, les autres) :
azd env set ORG_ENTRA_TENANT_ID "00000000-0000-0000-0000-000000000000"
azd env set ORG_TENANT_DOMAIN "association.example"
azd env set ORG_MEMBERS_GROUP "membres@association.example"
azd env set ORG_BUREAU_GROUP "bureau@association.example"
azd env set ORG_ADMINS "admin@association.example"
azd env set ORG_MAIL_SENDER "contact@association.example"
azd up
```

Les hooks d'`azure.yaml` exécutent `scripts/azure/entra-app.sh --azd` avant le provisionnement (crée l'inscription si `ORG_ENTRA_CLIENT_ID` est vide) et, après, `scripts/azure/entra-redirect.sh` (URI de redirection) puis `scripts/azure/keyvault-key.sh` (clé de chiffrement des mots de passe dans Key Vault, créée une seule fois). Les hooks sont des scripts Bash : sous Windows, utilisez WSL ou Git Bash.

**Ce chemin ne fait pas les contrôles de `deploy.sh`.** `azd` transmet les réglages à Bicep tels quels (`infra/main.parameters.json`) : il n'applique ni la validation des réglages (`ORG_RESOURCE_PREFIX`, `ORG_POSTGRES_DEV_DATABASE`, `ORG_BACKUP_NAME`, `ORG_SOURCE_LINK`, `ORG_ACCOUNTS_COOKIE`…), ni le garde-fou de préfixe, ni celui des noms de bases, qui arrêtent `scripts/azure/deploy.sh` avant tout appel à Azure quand un réglage est invalide ou créerait une seconde installation à côté de celle qui existe. Il ne joint pas non plus à l'image les [fichiers propres à l'installation](installation.md#fichiers-propres-à-linstallation). Une installation qui change ces réglages ou fournit de tels fichiers se déploie par l'option A.

## Environnement de développement (facultatif)

Une seconde application sur Azure, avec sa propre adresse et sa propre base, pour essayer une version — et l'application
Android face à un vrai serveur — sans toucher à la production. Tant qu'il n'est pas activé, rien ne change.

**Ce qui est créé**, dans le même groupe de ressources (les noms cités dans cette section sont ceux d'une installation
sans réglage : `ORG_POSTGRES_DEV_DATABASE` et `ORG_RESOURCE_PREFIX` les changent) : la base `gestion_association_dev` sur le serveur PostgreSQL existant,
une seconde Container App (mise en veille quand elle n'est pas utilisée : la première ouverture prend environ une
minute, le coût au repos est négligeable) et sa propre clé de chiffrement (`admin-passwords-key-dev`).

**Le mettre en place** (une fois) :

```bash
# dans .env.azure : ORG_DEV_ENABLED=true   (et, si besoin, ORG_DEV_ADMINS, ORG_DEV_MAIL_TO)
./scripts/azure/deploy.sh --infra-dev # crée la base et l'application de dev ; la production n'est pas modifiée
./scripts/azure/deploy.sh --dev       # y déploie la version de l'arbre de travail
```

**`--infra-dev` ou `--infra` ?** Les deux créent et règlent le dev ; seul `--infra` touche aussi à la production.

- `./scripts/azure/deploy.sh --infra` applique `infra/main.bicep`, qui redéclare **toute** l'infrastructure, production
  comprise : si un réglage du conteneur de production a changé (dans `.env.azure` ou dans le Bicep), Azure crée une
  nouvelle révision de la production, qui redémarre avec l'image en place. Il appelle aussi `entra-app.sh` (permissions
  de l'inscription Entra ID), vérifie la clé et les rôles du coffre et redéclare les URI de redirection de la production.
  C'est lui qui crée l'infrastructure la première fois.
- `./scripts/azure/deploy.sh --infra-dev` applique `infra/dev-only.bicep` au groupe de ressources, en mode incrémental
  (jamais `--mode Complete`). Ce gabarit ne **déclare** que la base `gestion_association_dev` et l'application de dev ; ce
  qu'elles partagent avec la production (identité managée, registre, coffre de clés, serveur PostgreSQL, environnement
  Container Apps) y est seulement **référencé** (`existing`), donc lu : Azure n'écrit que ce qu'un gabarit déclare.
  L'application et la base de production n'y figurent pas. En dehors du gabarit, le mode n'écrit que deux choses dans
  ce qui est partagé : le secret `admin-passwords-key-dev` du coffre (s'il manque) et l'URI de redirection du dev dans
  l'inscription Entra ID (si elle manque ; la liste existante est relue puis complétée, jamais remplacée — si elle ne
  peut pas être relue, elle n'est pas modifiée et l'URI à ajouter à la main est affichée). Il n'appelle pas
  `entra-app.sh`, ne touche pas aux rôles de l'identité, ne construit aucune image, ne change pas `VERSION` et
  n'enregistre dans `.env.azure` que `AZURE_CONTAINER_APP_DEV_NAME`, `DEV_WEB_URI` et `POSTGRES_DATABASE_DEV`. Il
  n'attend que la fin d'une opération en cours sur l'application de dev. Il demande que l'infrastructure existe déjà
  (créée par `--infra` ou un déploiement complet), que `ORG_DEV_ENABLED=true` et que l'inscription Entra ID soit dans
  `.env.azure` (`ORG_ENTRA_CLIENT_ID`, `ORG_ENTRA_CLIENT_CERTIFICATE`) ; sinon il s'arrête avant tout appel à Azure.
- `./scripts/azure/deploy.sh --infra-dev --what-if` montre ce qu'Azure ferait (`az deployment group what-if`), sans
  rien modifier — à lancer avant le premier `--infra-dev`. On doit y lire : au plus la base `gestion_association_dev` et
  l'application `ca-asso-dev-…` créées (`+`) ou modifiées (`~`), aucune suppression (`-`), les autres ressources du
  groupe — dont l'application de production `ca-asso-…` — ignorées (`*`) ou absentes. Azure peut ne pas détailler
  l'application de dev (ses paramètres se lisent sur les ressources existantes) : il l'indique par un diagnostic.

**Au quotidien** :

Si l'infrastructure existe déjà, utilisez [un compte de déploiement à droits limités](#compte-de-déploiement-à-droits-limités)
pour le parcours `--dev` puis `--promote`. Les autres lignes du tableau ne sont pas toutes accessibles à ce compte.

| Commande | Effet |
|---|---|
| `./scripts/azure/deploy.sh --dev` | Construit l'arbre de travail et met à jour **uniquement** l'application de dev (ni provisionnement, ni `VERSION`) |
| `./scripts/azure/deploy.sh --promote` | Met en production l'image prête et vérifiée en dev, sans la reconstruire. Incrémente `VERSION` après succès seulement |
| `./scripts/azure/deploy.sh --dev --from-prod` | Met dans le dev l'image de la révision prête en production, même après une tentative échouée. Ne copie ni la base ni les réglages de production |
| `./scripts/azure/deploy.sh --infra-dev` | Applique l'infrastructure **du dev seule** (base et application de dev), image du dev conservée : à utiliser après avoir changé un réglage du dev (`ORG_DEV_ADMINS`, `ORG_DEV_MAIL_TO`…). La production n'est pas modifiée. `--what-if` en plus : aperçu sans rien modifier |
| `./scripts/azure/deploy.sh --infra` | Applique **toute** l'infrastructure, production et dev, images conservées. Azure redémarre une application — **y compris celle de production** (nouvelle révision, avec l'image en place) — si un réglage de son conteneur a changé dans `.env.azure` ou dans le Bicep. `--what-if` en plus : aperçu sans rien modifier (« Option A ») |
| `./scripts/azure/rollback.sh --list` | Affiche la demande, la révision prête et les possibilités de retour sans rien modifier (`--dev` pour le dev) |
| `./scripts/azure/rollback.sh --dev` | Propose un retour confirmé à l'image précédente admissible en dev |
| `./scripts/azure/dev-reset.sh` | Supprime et recrée la base de dev (données d'exemple) |
| `./scripts/android/build-apk.sh --dev` | Construit `android/asso-dev.apk`, l'application Android de l'environnement de développement |

**Promouvoir la bonne image.** `--dev` accepte aussi une branche d'essai (`-essai`) ou des changements non
commités (`-modif`). Ces images ne sont pas promouvables. Pour livrer, commitez sur `main`, lancez `--dev` depuis
l'arbre propre, puis vérifiez la connexion, le bandeau, le logo et [le journal de démarrage](installation.md#fichiers-propres-à-linstallation).
Lancez `--promote` depuis ce même commit. Le script vérifie le registre, la version et l'identifiant Git **complet**
de l'image. Une ancienne étiquette avec commit abrégé, un dev en échec, remplacé pendant les contrôles ou qui ne
répond pas à la sonde : la promotion est refusée. Reconstruisez en dev si nécessaire, puis refaites l'essai.
Après succès en production, contrôlez aussi le démarrage et le logo sur téléphone, puis commitez `VERSION`.

**Application occupée** : Azure refuse de modifier une application dont une opération est en cours (révision qui démarre
après un `--dev`, déploiement précédent : erreur `ContainerAppOperationInProgress`). Les scripts attendent la fin de
l'opération, dix minutes au plus, avant de provisionner ou de changer une image ; au-delà, ils s'arrêtent sans rien
modifier et indiquent les commandes pour voir l'état et les journaux de l'application. Si l'application de dev reste
bloquée et qu'une mise en production presse : `ORG_DEV_ENABLED=false` le temps du déploiement (le dev n'est alors ni
modifié ni supprimé), puis `true` et `./scripts/azure/deploy.sh --infra-dev`.

Une commande destinée au dev ne modifie jamais l'application ni la base de production (vérifié par
`scripts/azure/tests/` : `deploy-modes.sh`, `rollback-reset.sh`, `reprises.sh`, `infra-dev.sh` — aucun appel de
`--infra-dev` ne nomme la production —, avec un faux `az` ;
`sharepoint-access.sh` vérifie de même `sharepoint-backup-access.sh` contre un faux Microsoft Graph local ;
`variables.sh` vérifie qu'un réglage obligatoire absent arrête la commande avant tout appel à Azure, et que chaque
variable de `.env.azure.example` arrive à Bicep ;
`infra-bicep.sh` compile `infra/` avec le compilateur Bicep autonome (`ORG_BICEP=/chemin/vers/bicep`, sinon celui du
`PATH` ou d'`az bicep install`) et vérifie que `dev-only.bicep` ne déclare que le dev, sous les mêmes noms de
ressources et avec la même définition que `main.bicep`).

**Essayer une nouvelle version sans toucher à la production** : une seule commande, `./scripts/azure/deploy.sh --dev`.
Elle construit une image sous une étiquette neuve (date et heure à la seconde : aucune image du registre partagé n'est
remplacée), ne met à jour que l'application de dev et n'écrit ni `.env.azure` ni `VERSION` ; l'application, la base,
les variables et le domaine de la production ne sont jamais nommés, même si la commande est interrompue (liste
exhaustive des appels vérifiée par `scripts/azure/tests/dev-etanche.sh`). Les scripts refusent un `.env.azure` où
l'application ou l'adresse du dev seraient celles de la production. **Ne lancer pour un essai ni `--infra` ni le
déploiement sans option** : tous deux appliquent de nouveau le gabarit de la production, et une variable ajoutée à son
conteneur y crée une nouvelle révision (redémarrage). Sans `--infra-dev`, le conteneur de dev garde ses variables : un
réglage changé dans `.env.azure` n'y arrive qu'au provisionnement suivant du dev. À vérifier ensuite dans le dev : le bandeau, la version dans « À propos »,
Administration › Sauvegarde (« aucune sauvegarde automatique ici », « aucun export automatique ici »). Retour à la
version précédente du dev :
`./scripts/azure/rollback.sh --dev` (la base de dev garde les migrations appliquées, l'ancienne version redémarre
dessus).

```bash
bash scripts/azure/tests/dev-etanche.sh    # facultatif, sans aucun appel à Azure (pas pendant qu'un déploiement tourne
                                           # dans ce dépôt) : doit finir par « TOUT EST VERT »
grep -E '^(AZURE_CONTAINER_APP_DEV_NAME|DEV_WEB_URI)=' .env.azure   # deux lignes renseignées : le dev existe déjà
./scripts/azure/deploy.sh --dev            # attendu : « … application de DÉVELOPPEMENT … (la production n'est pas
                                           # modifiée) », puis « Application de développement en ligne : <adresse> »
./scripts/azure/rollback.sh --dev          # seulement pour revenir en arrière : liste les versions, demande « oui »
```

La production se contrôle avant et après : même version dans son « À propos », et même dernière révision (lecture
seule : `az containerapp revision list -n <AZURE_CONTAINER_APP_NAME> -g <AZURE_RESOURCE_GROUP> -o table`). Le dev,
lui, affiche le bandeau et, dans « À propos », la version de l'arbre de travail et « Environnement : développement ».

**Garde-fous du dev** :

- un bandeau permanent « Environnement de développement : les données ne sont pas celles de la production », le titre
  de l'onglet précédé de « [DEV] » et la mention dans « À propos » ;
- **aucun e-mail ne part vers les membres**, quels que soient les réglages enregistrés : si `ORG_DEV_MAIL_TO` est
  renseigné, chaque e-mail va à cette seule adresse (objet « [DEV] … », destinataires d'origine rappelés en tête),
  sinon il n'est pas envoyé ;
- pas de notifications push ; Documents SharePoint et galerie photos désactivés, sauf dossier d'essai
  (`ORG_DEV_SHAREPOINT_ROOT_FOLDER`, dans la bibliothèque de la production : les photos vont alors dans son sous-dossier
  `Photos`) ;
- accès réservé aux administrateurs (`ORG_DEV_ADMINS`, par défaut ceux de la production). « Vue : Membre / Bureau »
  permet d'y essayer les autres profils. Tout autre compte — y compris sur l'application Android de développement — voit
  « Accès refusé : environnement de développement réservé à ses administrateurs » : pour l'autoriser, l'ajouter à
  `ORG_DEV_ADMINS` (comptes séparés par des virgules), puis `./scripts/azure/deploy.sh --infra-dev`.

**Données** : à sa création, la base de dev contient les données d'exemple d'une installation neuve. Pour y mettre les
données réelles : Administration › Sauvegarde › « Exporter toutes les données » en production, puis « Importer » dans
le dev. La messagerie, les notifications et l'Historique ne sont pas copiés. Le fichier contient des données
personnelles et les mots de passe de l'onglet Administratif en clair : le supprimer après usage.

**Remise à zéro** : `./scripts/azure/dev-reset.sh` **efface toutes les données du dev**. Avant de confirmer, vérifiez
le nom de la base (il doit se terminer par `_dev`) et conservez les données dont vous avez besoin. Le script vérifie
les options de la version installée d'Azure CLI, attend que l'application de dev soit arrêtée, puis supprime et
recrée la base. Il ne lève pas lui-même un verrou contre les suppressions du groupe de ressources : ce verrou
protège aussi la production.

Après une interruption, le script sait reprendre si l'application est déjà arrêtée ou la base absente. Si Azure
signale une opération en cours, le script attend et réessaie la relance sans répéter la suppression. Si la base a
été recréée et que **seule la relance échoue**, attendez la fin de l'opération et utilisez la commande de démarrage
affichée, sans refaire une remise à zéro.

**Application Android de développement** : `./scripts/android/build-apk.sh --dev` (adresse de l'application de dev lue dans
`.env.azure`, ou donnée en argument). Son identifiant est celui de production suivi de `.dev` (`asso.gestion.app.dev`
sans réglage) : elle s'installe à côté de
l'application de production. Sans push ni interrogation du serveur en arrière-plan (ses notifications ne sont lues qu'à
l'ouverture) ; elle ne se propose que pour les liens de l'application de dev.

**Limites** : l'application de dev utilise la même identité Azure et la même inscription Microsoft que la production ;
la séparation tient à sa configuration (adresse de la base, nom de la clé), pas à des droits distincts. Le serveur
PostgreSQL est partagé : un essai lourd peut ralentir la production. Pour une isolation complète, déployer un second
environnement (`AZURE_ENV_NAME` différent, dans un autre fichier désigné par `ORG_ENV_FILE`), au prix d'un coût Azure
à peu près doublé.

## Compte de déploiement à droits limités

Pour **construire en dev puis promouvoir** sur une installation existante, séparez le compte de déploiement du
compte d'administration. Réservez à ce dernier le provisionnement (sans option, `--infra`, `--infra-dev`),
les changements Entra ID, les rôles Azure et la remise à zéro de la base. Le registre et les deux applications
doivent déjà exister, dans le même groupe de ressources, avec le registre en mode RBAC classique comme dans
`infra/resources.bicep`. Un registre configuré en mode ABAC demande une étude distincte.

### Création assistée du compte et des droits

Depuis la racine du dépôt, utilisez [compte-copilot.sh](../scripts/azure/compte-copilot.sh) avec Bash 4 ou plus
récent, Azure CLI à jour et Python 3.8 ou plus récent. **Sans `--appliquer`, les deux étapes sont en lecture
seule.** Elles peuvent être réalisées par deux administrateurs différents. Ne donnez pas leurs privilèges au compte
créé. Le script cible un utilisateur cloud du tenant de l'abonnement, sur un domaine vérifié non fédéré.

Le script charge `.env.azure` s'il existe. Pour éviter de partager ce fichier, chaque administrateur peut préparer
un **fichier Bash privé et de confiance**, hors du dépôt, et indiquer `export ORG_ENV_FILE="$HOME/compte-copilot.env"`
dans son terminal. Ne mettez aucun mot de passe dans ce fichier. Remplacez les exemples entre chevrons :

```bash
# Pour les deux étapes
ORG_ENTRA_TENANT_ID=00000000-0000-0000-0000-000000000000
ORG_TENANT_DOMAIN=association.example
# Pour l'étape droits uniquement : reprendre les identifiants de l'installation existante
AZURE_SUBSCRIPTION_ID='<GUID de l’abonnement>'
AZURE_RESOURCE_GROUP='<groupe de ressources>'
AZURE_CONTAINER_REGISTRY_NAME='<nom du registre sans .azurecr.io>'
AZURE_CONTAINER_APP_DEV_NAME='<nom de l’application de dev>'
AZURE_CONTAINER_APP_NAME='<nom de l’application de production>'
```

**1. Administrateur des utilisateurs Entra ID.** Connectez-vous au tenant indiqué dans le fichier. L'accès
à un abonnement Azure n'est pas nécessaire à cette étape.

```bash
az login --tenant association.example --allow-no-subscriptions
./scripts/azure/compte-copilot.sh compte
./scripts/azure/compte-copilot.sh compte --appliquer
```

Vérifiez l'adresse proposée, tapez `oui`, puis saisissez deux fois un mot de passe temporaire unique en saisie
masquée. Transmettez-le au titulaire par un canal sécurisé. Conservez l'**identifiant d'objet** affiché pour
l'étape 2. Si l'adresse existe déjà, le script n'en change pas le mot de passe : contrôlez l'identité du
titulaire dans Entra ID avant de continuer.

**Entre les étapes**, imposez la MFA dans la stratégie du tenant pour Azure CLI et le portail. Faites effectuer
la première connexion, le changement du mot de passe et l'inscription du second facteur par le titulaire.
Vérifiez une connexion avec MFA. Le script ne modifie pas cette stratégie et ne contrôle pas lui-même la MFA.

**2. Administrateur des accès Azure.** Il faut pouvoir lire l'utilisateur Entra et les ressources, créer des
rôles personnalisés au niveau du groupe (`Microsoft.Authorization/roleDefinitions/write`) et les attribuer
aux ressources (`Microsoft.Authorization/roleAssignments/write`). Un rôle d'administrateur Entra seul ne
donne pas ces droits. Dans le terminal de cet administrateur, sélectionnez le même tenant et le bon abonnement :

```bash
az login --tenant association.example
az account set --subscription '<GUID de l’abonnement>'
OBJET='<identifiant d’objet de l’étape 1>'
./scripts/azure/compte-copilot.sh droits "$OBJET"
./scripts/azure/compte-copilot.sh droits "$OBJET" --appliquer
```

Contrôlez le titulaire, les trois ressources et les opérations affichées. Tapez `MFA` **seulement après la
vérification** pour autoriser les attributions. Le script ne donne pas accès aux journaux. Il refuse un rôle
homonyme non conforme ou une attribution inattendue détectée sur ces ressources, y compris par héritage ou
par groupe. Il ne retire aucun accès existant. Après une interruption ou un délai de propagation Azure,
relancez d'abord l'aperçu : les opérations déjà effectuées sont conservées, seules les manquantes sont proposées.
Contrôlez ensuite les accès effectifs dans IAM et les appartenances aux groupes dans Entra ID.

### Autre méthode : création manuelle dans les portails

1. Dans Microsoft Entra ID → Utilisateurs → Nouvel utilisateur, créez un compte **individuel** (par exemple
   `copilot@association.example`, sur votre domaine vérifié), confié à une seule personne, sans rôle d'annuaire.
   Imposez l'authentification multifacteur (MFA) pour Azure CLI et le portail par la stratégie du tenant.
   Faites inscrire le second facteur par cette personne. Ne partagez ni mot de passe ni session avec un assistant.
2. Dans le groupe de ressources → **Contrôle d'accès (IAM)** → Ajouter un rôle personnalisé, créez les deux
   rôles ci-dessous à partir de zéro. Limitez les *étendues attribuables* au groupe de cette installation.
   Inscrivez les opérations dans `Actions`, sans joker, avec `DataActions` vide. Cette étape définit les rôles
   mais ne donne encore aucun accès.
3. Ouvrez ensuite **chaque ressource** → Contrôle d'accès (IAM) → Ajouter une attribution de rôle.
   Sélectionnez le rôle indiqué et l'utilisateur par son identifiant d'objet. Il faut **trois attributions**,
   aucune au groupe ni à l'abonnement. Vérifiez aussi les droits hérités et ceux des groupes de l'utilisateur
   avec « Vérifier l'accès » : les droits s'additionnent.

| Rôle personnalisé | Attribuer sur | `Actions` |
|---|---|---|
| Construction de l'image | Le registre `AZURE_CONTAINER_REGISTRY_NAME` seulement | `Microsoft.ContainerRegistry/registries/read`<br>`Microsoft.ContainerRegistry/registries/listBuildSourceUploadUrl/action`<br>`Microsoft.ContainerRegistry/registries/scheduleRun/action`<br>`Microsoft.ContainerRegistry/registries/runs/read` |
| Mise à jour de l'application | D'abord `AZURE_CONTAINER_APP_DEV_NAME`, puis séparément `AZURE_CONTAINER_APP_NAME` pour la promotion | `Microsoft.App/containerApps/read`<br>`Microsoft.App/containerApps/revisions/read`<br>`Microsoft.App/containerApps/write` |

`--dev` indique le groupe au registre pour éviter une recherche dans l'abonnement. Il envoie les sources et attend
le résultat de la construction **sans lire son journal** (`--no-logs`). En cas d'échec, indiquez à l'administrateur
l'identifiant de la construction. `--promote` ne reconstruit rien. Les deux commandes lisent l'état de chaque
application par son nom, pas la liste du groupe. L'identité managée tire les images : ne donnez au compte ni
`AcrPull` ni `AcrPush`, ni accès direct au coffre, à PostgreSQL, aux secrets des applications ou à Microsoft Graph.

**Journaux de démarrage.** Le contrôle des révisions et la sonde HTTP restent obligatoires sans accès à la console.
Le diagnostic automatique d'une erreur Flyway peut alors manquer. Faites vérifier le journal de la révision par
l'administrateur avant de promouvoir et après la mise en production. Pour déléguer aussi cette vérification,
créez un rôle distinct sur les seules applications concernées : `Microsoft.App/containerApps/revisions/replicas/read`
et `Microsoft.App/containerApps/getAuthToken/action` dans `Actions`, `Microsoft.App/containerApps/logstream/action`
dans `DataActions`. Les journaux peuvent contenir des données privées. N'ajoutez ni `exec` ni `debug`.

**Limite importante :** Azure RBAC ne restreint pas `write` au changement d'image ni au passage par `--promote`.
Ce compte peut changer la configuration ou exécuter du code sous l'identité managée, partagée par le dev et la
production. La construction peut aussi publier d'autres images dans le registre. Ne confiez ces droits qu'à une
personne habilitée à intervenir en production. Retirez les attributions et désactivez le compte en fin de mission.

**Sur le poste de déploiement**, n'envoyez pas le `.env.azure` de l'administrateur. Préparez hors du dépôt un
fichier Bash privé et de confiance (il est exécuté par le script) avec les seules valeurs `AZURE_RESOURCE_GROUP`,
`AZURE_CONTAINER_REGISTRY_NAME`, `AZURE_CONTAINER_REGISTRY_ENDPOINT`, `AZURE_CONTAINER_APP_DEV_NAME`, `DEV_WEB_URI`,
`AZURE_CONTAINER_APP_NAME`, `WEB_URI` et, si l'installation en utilise, `ORG_INSTALLATION_DIR` pointant vers les
[fichiers propres à l'installation](installation.md#fichiers-propres-à-linstallation). Aucun certificat Entra ni
mot de passe de base n'est nécessaire. Dans un terminal dédié, remplacez le domaine, l'abonnement et le chemin :

```bash
az login --tenant association.example
az account set --subscription "<identifiant de l'abonnement>"
az account show --query '[user.name,tenantId,id]' -o tsv
export ORG_ENV_FILE="$HOME/deploiement-association.env"
./scripts/azure/rollback.sh --dev --list
./scripts/azure/rollback.sh --list
```

Vérifiez l'identité et les deux applications **sans écriture**. Ces lectures ne prouvent pas les droits de
construction ou de mise à jour. Validez-les à la prochaine livraison autorisée : `./scripts/azure/deploy.sh --dev`
depuis `main` propre, contrôles du dev, puis `./scripts/azure/deploy.sh --promote` depuis le même commit.
En cas de refus, relevez l'opération et la ressource indiquées par Azure, vérifiez l'abonnement, la propagation
des attributions et la version de la CLI avec l'administrateur ; n'accordez pas « Contributeur » par défaut.

Références Microsoft : [rôles personnalisés](https://learn.microsoft.com/fr-fr/azure/role-based-access-control/custom-roles-portal),
[opérations ACR](https://learn.microsoft.com/en-us/azure/role-based-access-control/permissions/containers#microsoftcontainerregistry),
[opérations Container Apps](https://learn.microsoft.com/en-us/azure/role-based-access-control/permissions/compute#microsoftapp)
et [options de construction](https://learn.microsoft.com/fr-fr/cli/azure/acr#az-acr-build).

## Revenir à la version précédente

**Pendant une mise à jour**, notez l'heure UTC du point de restauration, le nom de la révision prête et la commande
de retour affichée **avant** la bascule. Le script donne un nom unique à la nouvelle révision et suit son état :
un `200` de l'ancienne ne suffit pas. Il attend que la révision demandée soit prête avec la bonne image, vérifie
`/actuator/health` (`200` et `UP`), puis vérifie de nouveau les noms des révisions. Il signale sa progression et
s'arrête dès qu'Azure signale un échec définitif. Si `timeout` est disponible, il recherche aussi dans la console de
cette seule révision des messages de démarrage et de validation Flyway, sans recopier le journal complet.

**En cas d'échec ou de coupure du terminal**, commencez par la lecture seule :

```bash
./scripts/azure/rollback.sh --list         # production
./scripts/azure/rollback.sh --dev --list   # développement
```

1. **Demandée et prête différentes** : en mode `Single`, l'ancienne révision peut toujours servir le site. Contrôlez
   celui-ci et le journal **de la révision demandée** avec la commande affichée. Une attente dépassée ne signifie pas
   qu'Azure a abandonné. Si l'ancienne version répond, conservez-la ; aucune seconde bascule n'est lancée.
2. **La nouvelle version a pris le relais mais ne convient pas** : utilisez la commande
   `./scripts/azure/rollback.sh --image <image>` notée avant la bascule, ou `./scripts/azure/rollback.sh` pour proposer
   la dernière image admissible différente de celle en service. Ajoutez `--dev` pour le dev. Le choix doit figurer
   dans l'historique de cette application. Sont écartées les tentatives échouées, les images provisoires ou étrangères
   au registre et les révisions sans preuve de mise en service. Une ancienne révision peut être inactive.
3. Vérifiez l'image proposée et répondez `oui` (`--yes` vaut confirmation). Si les révisions ont changé, le script
   s'arrête : relisez la liste. Le retour ne reconstruit pas l'image, ne reprovisionne rien et ne modifie pas
   `VERSION`. Il effectue les mêmes contrôles de démarrage. Vérifiez aussi la connexion et les écrans concernés.

**La base n'est pas modifiée par un retour arrière.** Les migrations ne vont que vers l'avant ; l'ancienne version
redémarre sur la base plus récente parce que Flyway ignore les migrations qu'elle ne connaît pas et que la vérification
du schéma accepte des tables et colonnes en plus. Les données saisies avec la nouvelle version restent en place. Cela
ne vaut que si la règle des migrations, plus bas, est respectée.

**Version d'essai déployée puis retirée.** Une branche qui ajoute ses propres migrations et qui a été déployée en
dev, ou promue avec une ancienne version des scripts, laisse dans la base ses migrations et ses tables.
**Supprimer la branche ne retire rien d'une base.** La
version suivante démarre quand même : une migration appliquée que l'image ne connaît pas est ignorée, qu'elle soit plus
récente que les siennes (retour arrière) ou placée entre elles (essai retiré) ; l'empreinte des migrations qu'elle
connaît reste vérifiée, et une de ses migrations que la base n'aurait pas reçue à son rang reste refusée
(`spring.flyway.ignore-migration-patterns`, `application.yml`). Ce qui reste d'un essai retiré :

- ses **tables**, inutilisées, avec ce qui y a été saisi : l'application n'y touche pas. Si une ligne d'une de ces
  tables cite, sans suppression en cascade, une ligne de l'application (un membre, une activité…), celle-ci ne se
  supprime plus, et l'import d'une sauvegarde est refusé (« Import impossible, aucune donnée n'a été modifiée »), tant
  que la table de l'essai n'est pas vidée. En dev, `./scripts/azure/dev-reset.sh` repart d'une base neuve ; en
  production, ces tables ne se vident ou ne se retirent qu'à la main, sur décision d'un administrateur ;
- ses **numéros de migration**, qui ne se réattribuent jamais : sur cette base, une migration de même numéro et d'un
  autre contenu serait refusée (`Migration checksum mismatch`). C'est pourquoi le dépôt passe de V68 à V71 : les
  numéros 69 et 70 ont été portés par une version d'essai retirée.

Dans le journal du démarrage, `Successfully validated … migrations` compte alors les migrations de l'essai en plus de
celles du dépôt.

**Règle des migrations** : une migration doit laisser fonctionner la version précédente de l'application.

- Sont sûrs : une nouvelle table, une nouvelle colonne qui accepte l'absence de valeur ou a une valeur par défaut, un
  nouvel index.
- Ne le sont pas : une suppression, un renommage, une transformation de données, une colonne ajoutée obligatoire sans
  valeur par défaut (l'ancienne version ne pourrait plus insérer), un changement de type sur une table lue par une
  entité JPA (l'ancienne version refuse de démarrer : `ddl-auto: validate`).
- Ce qui n'est pas sûr se fait en deux versions : d'abord l'ajout, puis, quand le retour à l'ancienne version n'est
  plus envisagé, le retrait.
- Les tables et colonnes nouvelles sont ignorées par l'ancienne version ; en revanche une valeur nouvelle dans une
  colonne existante (nouveau type de notification, nouveau statut) doit être tolérée par l'ancienne version.
- Ce que l'ancienne version ignore, elle ne l'applique pas. Exemple, la comptabilité revenue à une version d'avant
  les rattachements ajoutés, les modes de paiement ajoutés et les dépenses en attente (migration V49) : un
  rattachement ajouté y paraît « fonctionnement général », un solde suivi n'y est pas affiché, un mode de paiement
  ajouté y est sans nom, et une dépense « en attente » ou « en cours » **y est comptée** dans les soldes et le
  résultat. Rien n'est perdu — tout reprend sa place au retour de la version à jour —, mais tant que l'ancienne
  version est en service, évitez de saisir en comptabilité et **ne clôturez pas d'exercice**.
  Autre exemple, les membres désactivés (migration V50, colonne `members.inactive`) : une version d'avant les
  montre **actifs** — proposés comme responsables, comptés dans les présences — et y rend au bureau le bouton
  « Retirer », qui remet à « À définir » toutes les tâches du membre retiré : tant que l'ancienne version est en
  service, ne retirez personne dans Présences. L'état « désactivé » n'est pas perdu : il reprend effet au retour
  de la version à jour.
  Autre exemple, le compte « compté dans » un autre (migration V51, colonne `accounting_accounts.counted_in_id`) :
  une version d'avant montre deux comptes ordinaires — le compte qui reçoit **sans** les écritures de l'autre, et le
  compte compté **ajouté au total** et à la trésorerie. Les écritures, elles, n'ont pas bougé : le réglage reprend
  effet au retour de la version à jour.
  Dernier exemple, la prévision des salaires du professeur de Gym (migration V52, table `accounting_gym_forecast`) :
  une version d'avant ne la montre pas. Le tarif par séance reste en base et revient avec la version à jour ; seule
  une sauvegarde faite pendant que l'ancienne version est en service ne le contient pas (la sauvegarde quotidienne
  comprise) : restaurée plus tard, elle laisserait la prévision sans tarif — il suffit de le saisir de nouveau.

**Répéter le retour arrière en dev**, avant une mise en production qui comporte une migration :

```bash
./scripts/azure/deploy.sh --dev --from-prod   # le dev porte la version de production
./scripts/azure/deploy.sh --dev               # la nouvelle version migre la base de dev
./scripts/azure/rollback.sh --dev             # retour à la version de production : elle doit démarrer et fonctionner
```

**Dernier recours : restaurer la base** (migration destructrice déployée par erreur, données abîmées). Procédure
manuelle, **non essayée : à répéter une fois** avant d'en avoir besoin.

1. Noter l'instant affiché par `deploy.sh` avant la mise à jour (« Point de restauration de la base », heure UTC).
   Azure conserve 14 jours de sauvegardes automatiques.
2. Restaurer le serveur à cet instant. Azure restaure toujours vers un **nouveau** serveur :
   ```bash
   az postgres flexible-server restore --resource-group <AZURE_RESOURCE_GROUP> --name <nouveau-nom> \
     --source-server <POSTGRES_SERVER_NAME> --restore-time <instant UTC>
   ```
3. **D'abord** revenir à l'image précédente : `./scripts/azure/rollback.sh`. L'ordre compte : branchée sur le serveur
   restauré, la nouvelle version y rejouerait sa migration. Si la base est abîmée, le script peut annoncer que la
   version remise ne démarre pas : c'est attendu, l'image précédente est bien celle que portera l'application à
   l'étape suivante.
4. **Ensuite** seulement, dans `.env.azure` : `ORG_POSTGRES_SERVER_NAME=<nouveau-nom>`, puis
   `./scripts/azure/deploy.sh --infra`. Le script vérifie que ce serveur existe et demande confirmation du
   changement. Le Bicep déclare l'identité de l'application administratrice de ce serveur, y pose la règle de
   pare-feu et y branche les applications ; les déploiements suivants le conservent.
5. Vérifier l'application (« À propos » : version précédente ; données présentes), puis supprimer l'ancien serveur
   dans le portail Azure — pas avant : il porte les seules sauvegardes d'avant l'incident.

Conséquences : tout ce qui a été saisi après l'instant choisi est perdu, et la restauration concerne tout le serveur
(base de dev comprise).

## Après le déploiement

- Ouvrir `WEB_URI` : la connexion Microsoft 365 est automatique. Les groupes des membres et du bureau (`ORG_MEMBERS_GROUP`, `ORG_BUREAU_GROUP`) se gèrent dans le centre d'administration Microsoft 365 (effet à la prochaine connexion).
- Journaux : `az containerapp logs show -n <AZURE_CONTAINER_APP_NAME> -g <AZURE_RESOURCE_GROUP> --follow`.
  Une erreur imprévue signalée par un membre (« Erreur du serveur … (référence 0A1B2C3D) ») s'y retrouve par sa
  référence : ligne `Erreur inattendue (réf. 0A1B2C3D) : <méthode> <chemin>`, suivie de la pile d'appels.
- Renouveler le certificat client avant expiration (un avertissement apparaît dans les journaux 30 jours avant) : vider `ORG_ENTRA_CLIENT_CERTIFICATE` puis relancer le déploiement ; supprimer ensuite l'ancien certificat dans Entra ID (`az ad app credential list --id <ORG_ENTRA_CLIENT_ID> --cert` puis `az ad app credential delete --id <ORG_ENTRA_CLIENT_ID> --key-id <keyId> --cert`).
- L'application est limitée à **une instance** (`maxReplicas: 1`) : la session de connexion, le verrou de l'historique et les verrous d'édition sont conservés en mémoire.
- **Modifications simultanées** : ouvrir la fiche d'une ligne (tâche, événement, membre, entrée de l'Administratif, élément « À faire », adhérent) la verrouille au nom de la personne (« En cours d'édition par Prénom Nom »). Les autres la voient en consultation seule et le serveur refuse leurs modifications sur cette ligne. Le verrou est libéré à l'enregistrement ou à la fermeture de la fiche, et expire après 90 s sans activité (navigateur fermé). Les autres lignes restent modifiables directement dans les tableaux ; en cas de modifications rapprochées d'une même ligne sans fiche ouverte, la dernière enregistrée l'emporte (visible et annulable dans l'historique).
- **Récapitulatif par e-mail** :
  1. Créez la boîte d'envoi (`ORG_MAIL_SENDER`, par exemple `contact@association.example`) dans Exchange Online ; une boîte partagée, sans licence, suffit.
  2. Relancez `./scripts/azure/entra-app.sh` en administrateur général. Il ajoute la permission d'application `Mail.Send` et les permissions déléguées `Files.ReadWrite.All` et `Sites.Read.All` (SharePoint), puis redonne le consentement.
  3. **Sécurité, à faire une fois** : par défaut, `Mail.Send` permet à l'application d'envoyer au nom de **toutes** les boîtes du tenant. Limitez-la à la boîte d'envoi (PowerShell 7 et module `ExchangeOnlineManagement`, compte administrateur Exchange) :

     ```bash
     pwsh ./scripts/azure/exchange-restrict-mail.ps1 -AppId <ORG_ENTRA_CLIENT_ID> -Mailbox <ORG_MAIL_SENDER>
     ```
     Le script crée la stratégie Exchange puis vérifie que la boîte d'envoi est autorisée et qu'une autre boîte est refusée (« Denied »). La prise en compte peut demander jusqu'à une heure.
     Il n'existe pas de version bash (ces stratégies ne se règlent que par les commandes Exchange Online), mais PowerShell 7 fonctionne sous Linux : `yay -S powershell-bin` (Arch) ou `dotnet tool install --global PowerShell`, puis une fois `pwsh -Command "Install-Module ExchangeOnlineManagement -Scope CurrentUser"`. Si aucun navigateur ne s'ouvre pour la connexion, ajoutez `-Device` (code à saisir sur une page Microsoft). Relancé, le script indique « Stratégie déjà présente » et ne change rien.
  4. Renseignez `ORG_APP_URL`, puis redéployez.
  5. Activez l'envoi dans Administration › E-mails (interrupteur « E-mails récapitulatifs »).
  - Réglages dans `backend/src/main/resources/application.yml` (`asso.mail`) : `cron` (`0 0 7 * * *`, heure de Paris), `admin-report-cron` (`0 30 7 * * MON`), `scheduler-enabled` — `false` arrête les e-mails programmés **et**, avec eux, les tâches des notifications de l'application Android : création quotidienne à 8 h (tâches à faire sous sept jours, messages du bureau du jour, ménage des notifications et des appareils anciens) et renvoi, chaque minute, des signaux push en attente ou en échec.
- **Sauvegarde quotidienne dans SharePoint** (une fois, administrateur général). La sauvegarde se fait au nom de l'application, sans utilisateur connecté : il lui faut une permission d'**application** sur les fichiers, en plus de `Mail.Send`.
  1. Relancez `./scripts/azure/entra-app.sh` en administrateur général : il ajoute la permission d'application `Sites.Selected` (moindre privilège : seule, elle ne donne accès à aucun site) et redonne le consentement. À la main : portail Entra › Inscriptions d'applications › l'inscription de l'application (`ORG_ENTRA_APP_NAME`) › Autorisations de l'API › Ajouter une autorisation › Microsoft Graph › Autorisations de l'application › `Sites.Selected`, puis « Accorder un consentement d'administrateur ».
  2. Donnez à l'application le droit d'écrire sur le site des documents :

     ```bash
     ./scripts/azure/sharepoint-backup-access.sh            # accorde le droit, sans effet s'il l'est déjà
     ./scripts/azure/sharepoint-backup-access.sh --check    # affiche seulement le droit actuel
     ```
     Le script (bash, `curl` et `python3` ; ni PowerShell ni Azure CLI) lit `ORG_ENTRA_CLIENT_ID` et `ORG_SHAREPOINT_SITE` dans `.env.azure`, puis affiche un code à saisir sur une page Microsoft. Connectez-vous avec un compte administrateur général ou administrateur SharePoint, qui doit aussi être **administrateur du site** (Centre d'administration SharePoint › Sites actifs › le site › Appartenance). Microsoft demande d'accepter « Microsoft Graph Command Line Tools » avec le contrôle total des sites : ce droit sert au script le temps de sa connexion ; l'application, elle, ne reçoit que l'écriture sur ce seul site.
     À la main : PnP PowerShell, `Grant-PnPAzureADAppSitePermission -AppId <ORG_ENTRA_CLIENT_ID> -DisplayName "Gestion Association" -Site <adresse du site> -Permissions Write`, ou Microsoft Graph, `POST /sites/{id du site}/permissions` avec `{"roles":["write"],"grantedToIdentities":[{"application":{"id":"<ORG_ENTRA_CLIENT_ID>","displayName":"Gestion Association"}}]}`.
     Variante sans cette étape, mais beaucoup plus large (tous les sites du tenant) : permission d'application `Files.ReadWrite.All` ou `Sites.ReadWrite.All`. Une fois le droit sur le site accordé et la sauvegarde vérifiée, retirez-les de l'inscription (« Révoquer le consentement de l'administrateur », puis « Supprimer l'autorisation ») : `Mail.Send` et `Sites.Selected` suffisent comme permissions de type « Application ».
  3. Redéployez, puis Administration › Sauvegarde › « Sauvegarder maintenant ». Un refus s'affiche en clair et dit où agir, d'après les permissions que porte le jeton de l'application : aucune permission sur les fichiers (à ajouter dans Entra ID, avec le consentement), `Sites.Selected` sans droit sur le site (étape 2), ou refus de SharePoint lui-même ; la réponse de Microsoft Graph est rappelée entre parenthèses. Une permission ajoutée après un premier essai est prise en compte au clic suivant, sans redémarrer : l'application redemande un jeton quand le sien est refusé (Microsoft peut mettre quelques minutes à délivrer la nouvelle permission).
  4. Dans SharePoint, **réservez le dossier `Sauvegardes_Application` aux administrateurs** : les fichiers contiennent les mots de passe de l'onglet Administratif et la comptabilité en clair, et son sous-dossier `Comptabilite` reçoit les justificatifs de la comptabilité (tickets de caisse, factures) et, sous `Comptabilite/Exports`, le classeur complet déposé chaque samedi. Le mieux est de le faire **avant la première sauvegarde** : créez vous-même le dossier `Sauvegardes_Application` à la racine de la bibliothèque (l'application le réutilise), puis sélectionnez-le › « … » › **Gérer l'accès** › « … » › **Paramètres avancés** › **Arrêter l'héritage des autorisations** ; cochez ensuite les groupes Membres et Visiteurs du site › **Supprimer les autorisations des utilisateurs**, et ne laissez que les propriétaires (ou accordez « Contrôle total » aux seuls administrateurs). L'application continue d'y écrire : son droit ne dépend pas des autorisations du dossier.
  - Réglages dans `backend/src/main/resources/application.yml` (`asso.backup`) : `sharepoint-folder` (`Sauvegardes_Application`), `cron` (`0 15 3 * * *`, heure de Paris), `keep` (`30`), `scheduler-enabled` (`false` = aucune sauvegarde programmée, ni export de la comptabilité) ; export planifié de la comptabilité : `accounting-export-cron` (`0 0 1 * * *`, passage chaque nuit à 1 h, heure de Paris — les jours de dépôt sont ceux de la fréquence choisie dans Administration › Sauvegarde : la planification doit rester quotidienne), `accounting-export-keep` (`12` classeurs gardés en hebdomadaire et en mensuel ; 30 au moins en quotidien).
- Après l'ajout de permissions, chacun doit **se déconnecter puis se reconnecter** une fois.
- Coût indicatif : PostgreSQL B1ms ≈ 15 €/mois, Container Apps et ACR Basic quelques euros par mois.
