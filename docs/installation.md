# Installation pour une association

*Documentation de Gestion Association — [retour au sommaire](../README.md#pour-aller-plus-loin).*

## Installer l'application pour votre association

Gestion Association n'appartient à aucune association en particulier. Sans aucun réglage, elle s'appelle « Asso » (« Mon association »), porte un logo neutre et s'ouvre sur des données de démonstration fictives. Chaque association qui l'installe lui donne son nom, la relie à son Microsoft 365 et, si elle le souhaite, y met son logo. Les réglages sont des variables d'environnement `ORG_…` (dans `.env.azure` pour un déploiement sur Azure : voir [Variables d'environnement de déploiement](deploiement-azure.md#variables-denvironnement-de-déploiement)).

**Où vit la configuration de votre association.** Rien de ce qui lui est propre ne s'écrit dans un fichier suivi par git : le dépôt reste celui de tout le monde et se met à jour (`git pull`) sans conflit — seule exception : `VERSION`, que `deploy.sh` augmente à chaque mise en production et qui se commite ; si `git pull` bute sur ce fichier, gardez le vôtre. Tout tient en deux endroits de la racine du dépôt, ignorés par git (`.gitignore`) et tenus hors du contexte de construction de l'image Docker (`.dockerignore` : seuls les fichiers de `installation/`, vérifiés un à un, sont joints à l'image, par `deploy.sh`) :

| Emplacement | Contenu | Décrit dans |
|---|---|---|
| `.env.azure` | Réglages de déploiement (`ORG_…`, `AZURE_…`), dont des secrets ; `deploy.sh` y écrit aussi ce que le provisionnement a créé | [Variables d'environnement de déploiement](deploiement-azure.md#variables-denvironnement-de-déploiement) |
| `.config/gestion-association/installation/` | Images par défaut, script du navigateur, reprise d'une base existante : joints à l'image par `deploy.sh` | [Fichiers propres à l'installation](#fichiers-propres-à-linstallation) |
| `.config/gestion-association/android/`, `.config/gestion-association/android.env` | Habillage (icônes, logo, textes et, facultatif, fragment de manifeste : il entre dans l'APK signé, à relire comme du code) et réglages de construction de l'application Android — aucun secret | [Générer l'APK installable](android.md#générer-lapk-installable) |
| `.config/gestion-association/android-release.jks`, `android-release.pass`, `google-services.json` | Clé de signature de l'APK, son mot de passe, projet Firebase (secrets) | [Générer l'APK installable](android.md#générer-lapk-installable), « Fichiers de configuration locaux » |
| `.config/gestion-association/LISEZMOI.md` *(facultatif)* | Vos consignes pour les assistants de programmation — aucun secret | [Fichiers propres à l'installation](#fichiers-propres-à-linstallation) |

Ces fichiers n'existent que sur le poste de la personne qui déploie : **gardez-en une copie hors du dossier du dépôt** (un `git clean -fdx`, un nouveau clone ou la suppression du dossier les emporte). Une installation ainsi réglée **se déploie par `scripts/azure/deploy.sh` seul** : lui seul contrôle ces réglages avant tout appel à Azure, refuse ce qui créerait une seconde installation à côté de la première et joint à l'image les fichiers propres à l'installation.

**1. Identité** :

| Variable | Sans réglage | Où elle apparaît |
|---|---|---|
| `ORG_NAME` | Mon association | Menu latéral, « À propos », en-tête et pied des e-mails, nom de l'application installée |
| `ORG_SHORT_NAME` | Asso | Titre de l'onglet, objet des e-mails (« [<sigle> Sondage] … »), boutons des e-mails, nom des archives de photos |
| `ORG_APP_NAME` | le sigle | « À propos », pages « Accès refusé » et « Connexion impossible », alertes de sûreté |
| `ORG_SINCE` | *(vide)* | Année de création dans « À propos » ; vide = non affichée |
| `ORG_WELCOME` | « <nom complet>. Bienvenue ! » | Texte d'accueil de la page d'accueil |

Ces cinq valeurs, et le logo, se règlent aussi **dans l'application**, sans redéploiement : Administration › Identité, bloc « Identité de l'association » (administrateurs). Le réglage d'un administrateur passe avant la configuration ; un champ qu'il laisse vide reprend la configuration.

La boîte d'envoi (`ORG_MAIL_SENDER`) et le domaine des comptes (`ORG_TENANT_DOMAIN`) sont repris dans les textes qui les citent. Pour un essai en local, sans Microsoft 365 : `ORG_NAME="Club nautique de l'Étang" ORG_SHORT_NAME=CNE ./scripts/dev/run-local.sh`.

**2. Microsoft 365 : les variables obligatoires.** Elles sont propres à chaque installation et n'ont **aucune valeur par défaut** : le déploiement s'arrête, avant tout appel à Azure, en nommant celle qui manque.

| Variable | Exemple | Rôle |
|---|---|---|
| `ORG_ENTRA_TENANT_ID` | `00000000-0000-0000-0000-000000000000` | Identifiant (GUID) du tenant Microsoft 365 de l'association |
| `ORG_TENANT_DOMAIN` | `association.example` | Domaine des comptes (connexion directe, sans écran de choix) |
| `ORG_MEMBERS_GROUP` | `membres@association.example` | Groupe Microsoft 365 des membres : il donne accès à l'application |
| `ORG_BUREAU_GROUP` | `bureau@association.example` | Groupe du bureau |
| `ORG_ADMINS` | `admin@association.example` | Administrateurs de l'application : identifiants de connexion ou adresses de groupe, séparés par des virgules |
| `ORG_MAIL_SENDER` | `contact@association.example` | Boîte d'envoi des e-mails (une boîte partagée suffit) |
| `ORG_SHAREPOINT_SITE` *(facultative)* | `association.sharepoint.example` | Site SharePoint des documents ; vide = pas de documents, de galerie photos, de sauvegarde quotidienne ni d'export hebdomadaire de la comptabilité, et pas de lien « SharePoint » dans le menu Microsoft |

Pour Azure : copiez `.env.azure.example` en `.env.azure`, réglez `AZURE_ENV_NAME` et ces variables, puis `ORG_APP_URL` (adresse publique, pour les liens des e-mails) ; laissez `ORG_ENTRA_CLIENT_ID` et `ORG_ENTRA_CLIENT_CERTIFICATE` vides, `deploy.sh` les remplit. La suite est décrite dans [Déploiement sur Microsoft Azure](deploiement-azure.md).

**3. Logo.** Le logo fourni est neutre. Un administrateur met celui de l'association dans Administration › Identité, sans rien reconstruire : il vaut alors pour le menu, l'onglet du navigateur, les e-mails et l'application installée. Pour changer les images par défaut elles-mêmes, remplacez ces fichiers, aux mêmes noms et dimensions, avant de construire l'interface (`pnpm --dir frontend run build`, puis copie dans le backend) :

| Fichier (`frontend/public/`) | Usage |
|---|---|
| `logo.png` | Menu latéral, barre du haut sur smartphone, en-tête des e-mails |
| `favicon.png` | Onglet du navigateur |
| `icons/icon-192.png`, `icon-512.png`, `icon-maskable-192.png`, `icon-maskable-512.png`, `apple-touch-icon.png` (carrés de 192, 512, 192, 512 et 180 px) | Application installée, page hors connexion |

`python3 scripts/icons/make-pwa-icons.py [logo]` produit les icônes à partir d'un logo en haute définition. Pour garder ces images hors du dépôt (elles sont alors jointes à l'image au déploiement, sans modifier `frontend/public/`) : voir [Fichiers propres à l'installation](#fichiers-propres-à-linstallation).

**4. Données de départ.** Une base neuve reçoit des **données de démonstration fictives** (une saison, des activités et leurs tâches, des membres, des notes, des entrées de l'Administratif, des articles de stock), chargées par les premières migrations : elles servent à découvrir l'application et ne décrivent aucune association réelle.

**Démarrer sur une application vide** : posez `ORG_START_EMPTY=true` **avant le tout premier démarrage** sur une base neuve. Au lieu des données de démonstration, l'association trouve une application vide : la saison en cours (1er août → 31 juillet), sans activité, tâche, membre, note, entrée de l'Administratif ni article de stock. Restent le paramétrage (les quatre catégories de l'onglet Administratif, les seuils de présence, le fil commun de la messagerie) et tous les réglages par défaut. Le journal de l'application le confirme en une ligne.

Cette variable **ne peut pas vider une base en service**. Le retrait n'a lieu qu'une fois, et seulement si la base est exactement dans l'état où les migrations la laissent : aucun compte n'a jamais ouvert l'application, l'Historique est vide, chaque table de données de démonstration contient exactement ses lignes d'origine (nombre et contenu) et toutes les autres tables sont vides. Sinon rien n'est supprimé et le journal dit pourquoi (« `ORG_START_EMPTY=true` ignoré, aucune donnée n'a été supprimée : cette base n'est pas neuve (…) »). De plus, chaque base est marquée « déjà mise en service » à son premier démarrage, avec ou sans la variable : la poser plus tard — par erreur sur la production, par exemple — est sans effet. Si le retrait échoue en cours de route, tout est annulé et l'application refuse de démarrer plutôt que de montrer des données de démonstration ; il est retenté au démarrage suivant. Une fois l'application ouverte, la variable ne sert plus et peut être retirée. Importer une sauvegarde reste possible ensuite. Code : `backend/…/setup/` (`FirstStart`, `MigrationData`) ; une migration qui insère ou modifie des lignes se reporte dans `MigrationData` (le test `FirstStartTests` échoue sinon et affiche les valeurs attendues).

**5. Rubriques.** L'application est livrée par défaut avec toutes ses rubriques, dont la **Gym** (participants et séances). Pour ne pas construire certains écrans, [choisissez les modules](demarrage-local.md#choisir-les-écrans-à-construire) dans `frontend/modules.conf`. Pour simplement **masquer**, renommer ou déplacer un onglet sans reconstruire l'application, utilisez Administration › Accès et affichage. La **Comptabilité** est réservée aux administrateurs à l'installation : l'un d'eux l'ouvre au bureau en affichant son onglet dans « Menus et onglets ». Les seuils de présence « FDF » se règlent dans Administration › Saison et seuils.

**6. Application Android** (facultative) : son nom, son identifiant et l'adresse du serveur se règlent à la construction (`ORG_SHORT_NAME`, `ORG_ANDROID_APP_ID`, `ORG_APP_URL` — une fois pour toutes dans `.config/gestion-association/android.env`), ses icônes se rangent dans `.config/gestion-association/android/` : voir [Générer l'APK installable](android.md#générer-lapk-installable).

**7. Version modifiée.** Qui met en service une version modifiée du code indique l'adresse de ses sources dans `ORG_SOURCE_URL` : voir [Licence](../README.md#licence). Le lien « Code source » de la fenêtre « À propos » se masque avec `ORG_SOURCE_LINK=false`, aux conditions dites dans la même section.

## Fichiers propres à l'installation

Ce qu'une association fournit **en plus des réglages `ORG_…`** — ses images, un script du navigateur et, pour une base créée par une autre édition de l'application, de quoi la reprendre — se range dans un dossier **ignoré par git**, sans rien modifier dans le dépôt : `.config/gestion-association/installation/`, à la racine du dépôt (autre chemin : variable d'environnement `ORG_INSTALLATION_DIR`). Il est rangé comme les ressources de l'application (`backend/src/main/resources/`). Sans ce dossier, ou s'il est vide, rien ne change : l'application construite est celle du dépôt.

La liste des fichiers admis est **fermée** (elle est portée par le seul `scripts/installation.sh`) :

| Fichier du dossier | Rôle |
|---|---|
| `static/logo.png`, `static/favicon.png` | Logo et icône de l'onglet par défaut, à la place des images neutres |
| `static/icons/icon-192.png`, `icon-512.png`, `icon-maskable-192.png`, `icon-maskable-512.png`, `apple-touch-icon.png` | Icônes de l'application installée |
| `static/banniere.png` | Bannière de l'en-tête des e-mails |
| `static/installation.js` | Script exécuté par le navigateur **avant** l'application, à la place du fichier vide du dépôt (`frontend/public/installation.js`) — par exemple pour reprendre des réglages que le navigateur gardait sous d'anciens noms. Servi par l'application elle-même (`Content-Security-Policy` : `script-src 'self'`) |
| `db/migration/V<n>__<nom>.sql` | Texte d'origine d'une migration **du dépôt, de même nom** : pour une base où cette migration a déjà été appliquée sous un autre texte (Flyway en compare la somme de contrôle). On ne peut que remplacer le texte d'une migration existante, jamais en ajouter une |
| `db/installation/postgresql/` ou `db/installation/h2/` : `afterMigrate.sql`, `beforeMigrate.sql`, `beforeValidate.sql` | Rappels Flyway propres à la base de l'installation, par type de base : second emplacement de Flyway (`spring.flyway.locations: classpath:db/migration,classpath:db/installation/{vendor}`). Un rappel écrit pour PostgreSQL n'est jamais lu par une base H2 |

Tout autre fichier (une page, un script de l'application, `application.yml`, une classe, une migration nouvelle, un rappel ailleurs que dans `db/installation/<postgresql|h2>/`), un lien symbolique, un `.png` qui n'est pas une image PNG : **refus** — rien n'est posé, rien n'est construit. Les images se règlent d'abord dans l'application (Administration › Identité) ; ce dossier sert à changer celles **par défaut** sans toucher à `frontend/public/`.

```bash
scripts/installation.sh verifier        # liste (noms seulement) ce qui serait joint ; code 1 et nom du fichier au premier refus
```

`backend/src/installation/` est un dossier de passage, vidé à chaque construction (et par les tests des scripts) : n'y rangez rien — `ORG_INSTALLATION_DIR` ne peut désigner ni ce dossier ni un dossier dedans. Si `ORG_INSTALLATION_DIR` désigne un chemin qui n'existe pas (faute de frappe) ou si un fichier est refusé, `deploy.sh` s'arrête avant tout appel à Azure. Rien, en revanche, ne vérifie après la construction que l'image contient ces fichiers : voir « À vérifier après chaque déploiement », plus bas.

**Quand ces fichiers sont pris :**

- **Image déployée sur Azure** — `scripts/azure/deploy.sh` et `deploy.sh --dev`, à chaque construction : ils sont posés dans `backend/src/installation/` (ignoré par git, envoyé avec le contexte de construction) le temps d'`az acr build`, puis retirés, que la construction réussisse, échoue ou soit interrompue ; un reste d'un arrêt brutal est écarté à la construction suivante. Ce dossier est unique : **un seul déploiement à la fois** construit depuis un même dépôt. `deploy.sh` le réserve par un verrou (`backend/src/installation.verrou/`, ignoré par git, qui porte le numéro de son processus et, sous Linux, son espace de processus) ; un second `deploy.sh` lancé pendant ce temps s'arrête sans rien construire (« Un autre déploiement est en cours »). Le verrou resté d'un déploiement arrêté brutalement est repris au suivant, avec un message. Le `Dockerfile` les recopie par-dessus les ressources, **dans l'image seulement**. `--promote` et `--dev --from-prod` ne construisent rien : l'image garde ce qu'elle contient. Aucun fichier suivi par git n'est jamais modifié sur le poste, et `.config/` n'entre pas dans le contexte de construction (`.dockerignore`).

  **Pendant un déploiement, ne lancez pas les tests des scripts (`scripts/azure/tests/`) dans ce dépôt** — ni vous, ni un assistant de programmation : ils lancent le vrai `deploy.sh` devant un faux `az`, vident ce dossier, et l'image partirait sans ces fichiers, sans erreur. Deux garde-fous existent, qui ne dispensent pas de cette règle :

  - tant que le verrou est tenu, ces tests **refusent de se lancer** — y compris depuis un autre espace de processus (bac à sable d'un assistant, conteneur), où le numéro du processus ne peut pas être vérifié : ils s'en tiennent alors à l'espace de processus inscrit dans le verrou, et donnent la commande qui le supprime s'il est resté d'un déploiement arrêté. Hors Linux, le verrou ne porte pas cet espace : des tests lancés d'un conteneur ne le voient pas ;
  - le verrou n'est pris qu'au moment de construire (en production, après le provisionnement) : des tests lancés **avant**, d'un autre espace de processus, ne l'ont pas vu. `deploy.sh` contrôle donc le dossier deux fois. Juste avant d'envoyer les fichiers, il les **recompte**, et s'arrête sans rien construire s'il n'en retrouve pas le nombre (« Le nombre de fichiers propres à l'installation a changé pendant le déploiement (N attendus, M présents) »). Un retrait qui tombe ensuite, pendant qu'`az acr build` lit les fichiers, ne se voit pas sur le moment : au retour de la construction, `deploy.sh` les recompte de nouveau et vérifie que le verrou est resté le sien ; sinon il s'arrête **sans déployer** l'image construite (« Un autre programme a repris ou retiré le verrou des fichiers propres à l'installation, ou leur nombre a changé, pendant la construction de l'image »). Dans les deux cas, relancez-le, sans rien d'autre en cours dans le dépôt. Ces contrôles comptent les fichiers du dossier : ils n'en comparent pas le contenu et ne regardent pas l'image — d'où la règle, et le contrôle « À vérifier après chaque déploiement », plus bas.
- **Seul `deploy.sh` joint ces fichiers.** Une image construite autrement (`docker compose build`, `azd`) est celle du dépôt, sans eux, **sans aucun message à la construction** — de même celle que `deploy.sh` aurait construite pendant qu'un autre programme vidait le dossier de passage : s'il en manque au recompte, avant ou après la construction, il s'en aperçoit et ne la déploie pas. Ce que devient une image sans ces fichiers dépend de l'installation et de la base (essayé sur PostgreSQL) :

  - l'installation fournit le texte d'origine de migrations, et la base existe déjà : l'application **refuse de démarrer**, en quelques secondes (journal : `Migration checksum mismatch for migration version …`, puis `Validate failed`). La base n'est pas touchée, et relancer le même déploiement par `deploy.sh`, seul, suffit. Non essayé sur Azure, mais c'est ce que disent les scripts : `deploy.sh` finit alors sur « L'application ne répond pas encore » au lieu d'« Application en ligne », et la révision précédente continue de servir ;
  - la même installation sur une base **neuve** : l'application démarre et crée la base avec le texte du dépôt ; l'image complète refusera ensuite d'y démarrer (même message) : base à recréer ;
  - seuls les rappels manquent, ou l'installation ne fournit que des rappels et des images : l'application **démarre sans rien dire** (`/actuator/health` : `UP`) et les rappels ne sont pas joués. Sur une base où ils l'ont déjà été, rien ne se voit ; sur une base où ils ne l'ont jamais été, l'application peut répondre « erreur 500 » à tous dès l'ouverture. Les images sont celles du dépôt ; le nom, lui, vient des réglages `ORG_…` et ne change pas.

  Une installation qui fournit de tels fichiers se déploie donc par `deploy.sh`. Pour essayer l'image complète avec Docker Compose :

  ```bash
  scripts/installation.sh poser backend/src/installation      # vide ce dossier, puis y pose les fichiers (code 3 : rien à poser)
  docker compose build
  scripts/installation.sh retirer backend/src/installation
  ```

- **Démarrage local** (`scripts/dev/run-local.sh`, donc aussi l'APK de test local) : les fichiers de `static/` seulement, posés dans `backend/target/installation/` (ignoré par git) et placés en tête du chemin des classes du serveur. Les fichiers de `db/` ne sont jamais pris en local : ils sont écrits pour la base de l'installation, pas pour la base H2 locale.
- **Tests automatisés** (`mvn test`) : ils ne voient aucun de ces fichiers.

**À vérifier après chaque déploiement** d'une installation qui fournit de tels fichiers. La ligne « Fichiers propres à l'installation joints à l'image : N » de `deploy.sh` dit ce qui était posé à l'instant d'envoyer, pas ce que l'image contient. C'est le journal du **démarrage** de la nouvelle révision qui le montre. Il porte, dans l'ordre : `Successfully validated <n> migrations`, puis — si l'installation fournit le rappel `afterMigrate.sql` — `Executing SQL callback: afterMigrate`, puis `Started GestionAssociationApplication`. Essayé sur PostgreSQL, hors Azure, et pour ce seul rappel : `beforeValidate.sql` et `beforeMigrate.sql` s'annoncent probablement de la même façon, à leur nom, plus haut dans le journal. Dans l'essai, les deux premières lignes étaient plus de vingt lignes au-dessus de `Started` : demandez donc le journal largement, pendant que `deploy.sh` attend la nouvelle révision ou juste après « Application en ligne » (`<AZURE_CONTAINER_APP_DEV_NAME>` pour le dev) :

```bash
az containerapp logs show -n <AZURE_CONTAINER_APP_NAME> -g <AZURE_RESOURCE_GROUP> --tail 300 --format text
```

Cette commande n'a pas été essayée sur Azure. D'après sa documentation, elle rend les dernières lignes de la dernière révision, 300 au plus — et 20 seulement sans `--tail`, trop peu pour y trouver ces lignes ; plus tard, quand l'application a écrit davantage, cherchez-les dans Log Analytics. Si, sur le journal complet du démarrage, l'une de ces lignes manque, l'image est probablement partie sans ces fichiers : relancez le déploiement, sans rien d'autre en cours dans le dépôt. Et l'écran montre le logo de l'installation, si elle en fournit un. Que l'application réponde, ou le nom qu'elle affiche (il vient des réglages `ORG_…`), ne prouve rien.

**Piège à connaître.** Dans un jar, Flyway ne voit un emplacement `classpath:` que si le **dossier** y figure : un fichier ajouté après coup à un jar déjà construit n'est pas lu, sans aucun message. Ces fichiers sont donc posés **avant** `mvn package` (c'est ce que fait la ligne `RUN` du `Dockerfile`), jamais dans le jar fini.

Vérifié sans aucun appel à Azure par `bash scripts/azure/tests/installation.sh` (faux `az` ; pas pendant qu'un déploiement tourne dans ce dépôt).

**Consignes locales pour les assistants de programmation (facultatif).** À côté de ce dossier, `.config/gestion-association/LISEZMOI.md` — ignoré par git lui aussi — est un texte libre où une association écrit ce qu'un assistant de programmation doit savoir de **son** installation : par exemple qu'un environnement de développement existe, quels APK reconstruire, ce qui se vérifie avant de lui rendre la main. Il peut aussi porter **l'identité des commits du projet** (le nom et l'adresse à passer à `git -c user.name=… -c user.email=… commit`) : les assistants commitent sous elle — à défaut sous celle de la configuration locale du dépôt (`git config --local user.name`, `git config --local user.email`) —, jamais sous celle d'une personne ni sous celle de leur environnement, et ne commitent pas si aucune des deux n'existe. [`.github/copilot-instructions.md`](../.github/copilot-instructions.md) demande aux assistants de le lire en premier s'il existe ; c'est le **seul** fichier de `.config/` qu'ils ont le droit de lire : n'y mettez **aucun secret** (ni mot de passe, ni clé, ni contenu de `.env.azure`). Ses consignes s'ajoutent à celles du dépôt sans en lever aucune. Aucun script ne le lit, il n'entre pas dans l'image et ne change rien à l'application ; sans lui, rien ne change.

**Rappels rejoués après l'import d'une sauvegarde.** Flyway exécute les rappels de l'installation (`beforeValidate.sql`, `beforeMigrate.sql`, `afterMigrate.sql`) à chaque démarrage de l'application. Ils sont aussi rejoués après chaque import réussi d'une sauvegarde (Administration › Sauvegarde › « Importer »), une fois les données du fichier enregistrées : une sauvegarde plus ancienne est réconciliée sans redémarrage. Un rappel s'écrit donc pour être rejoué sans rien changer quand il n'y a rien à reprendre. Si un rappel échoue à ce moment-là — l'écran et le serveur disent : « la reprise propre à l'installation a échoué » —, l'import reste fait : l'erreur est écrite dans le journal du serveur, l'écran relit les données importées et garde affiché, jusqu'à ce que l'administrateur le ferme (un rechargement de la page l'efface aussi), un avertissement qui donne la marche à suivre ; un message passager le signale en plus, pour l'administrateur qui a changé d'écran pendant l'import. **Ne redémarrez pas l'application** — elle pourrait ne plus démarrer : au démarrage, Flyway rejouerait les mêmes rappels sur les mêmes données et, s'ils échouent encore, l'application s'arrête ; il n'y aurait plus d'écran pour importer. **Importez la sauvegarde d'avant cet import** (d'où la règle : exporter une sauvegarde avant d'en importer une) : un import rejoue les rappels, application en marche, sur des données saines. Importer de nouveau le même fichier échouerait de nouveau, et « Annuler » l'import dans l'Historique ne répare pas (les réglages fautifs restent en base). Si l'erreur persiste, lisez le journal du serveur avant tout redémarrage. D'ici là, certains réglages — les rubriques masquées, par exemple — peuvent ne pas être appliqués. Pour qui exploite l'installation, si l'application est déjà arrêtée et ne démarre plus à cause d'un rappel : la variable d'environnement `SPRING_FLYWAY_SKIPDEFAULTCALLBACKS=true` la laisse démarrer sans jouer les rappels — le temps d'importer une sauvegarde saine, puis de redémarrer **sans** la variable. Retirez-la aussitôt : tant qu'elle est là, les rappels ne sont pas joués non plus après un import. Pour un script, la réponse de `POST /api/backup/import` reste alors une erreur 500 ; son champ `"imported": true` dit que les données ont bien été remplacées. Sans rappel — c'est le cas du dépôt —, un import se passe comme avant.
