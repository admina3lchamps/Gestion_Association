---
name: app-backend
description: Conventions du backend Spring Boot de Gestion Association - migrations Flyway, règles d'accès de SecurityConfig, filtres lecture seule et « Vue comme », Historique (changeLog), sauvegarde, chiffrement, notifications Android, réglages, tests MockMvc. À utiliser pour écrire ou relire du code Java, une migration SQL ou un test de ce dépôt.
---

# Backend de Gestion Association (`backend/`, paquet `asso.gestion`)

Un paquet par fonctionnalité, chacun avec un `package-info.java` qui explique son rôle (le lire d'abord, le créer pour
un nouveau paquet). Accès aux données : JPA pour le cœur (planning, événements, tâches), **`JdbcTemplate` direct** pour
les fonctionnalités plus récentes (À faire, sondages, notes, messagerie…) : suivre le style du paquet voisin.

## Migrations Flyway (`src/main/resources/db/migration/`)

- **Jamais de modification d'un fichier existant** : ajouter `V<n+1>__sujet.sql`, commenté en français.
- **Numéro d'une nouvelle migration** : le plus grand du dossier, plus un — jamais un numéro libre au milieu. Le dépôt
  passe de V68 à V71 : 69 et 70 ont été portés par une version d'essai retirée, qu'une base en service a reçue ; les
  réattribuer la ferait refuser (`Migration checksum mismatch`).
- **Une base peut porter des migrations et des tables que le code ne connaît pas** : celles d'une version plus récente
  (retour arrière) et celles d'un essai déployé puis retiré — en dev, ou en production par `--promote`, qui prend
  l'image du dev quelle que soit sa branche ; supprimer une branche ne retire rien d'une base. Flyway les ignore
  (`spring.flyway.ignore-migration-patterns: "*:missing,*:future"`, `application.yml` ; test
  `config/FlywayRollbackTests`) et vérifie toujours le reste : empreinte des migrations connues, migration du dépôt non
  reçue à son rang. Ne pas y répondre en ramenant dans `main` les migrations d'une branche abandonnée, ni en
  renumérotant. Leurs tables restent, avec leurs clés étrangères vers celles de l'application : ne jamais supposer
  qu'une base ne contient que les tables du dépôt (détail : `docs/deploiement-azure.md`, « Version d'essai déployée
  puis retirée »).
- **Une migration qui insère ou modifie des lignes** se reporte dans `setup/MigrationData.SEEDS` (données d'exemple,
  retirées d'une base neuve par `ORG_START_EMPTY=true`, ou paramétrage, gardé) : `FirstStartTests` échoue sinon et
  affiche le nombre de lignes et l'empreinte attendus. `setup/FirstStart` ne supprime jamais rien d'une base en
  service (marqueur `first_start`, comptes, Historique, contenu identique aux migrations, toute autre table vide) :
  ne pas affaiblir ces conditions, et tester tout nouveau cas dans `FirstStartTests`.
- **Une migration ne fait qu'ajouter : elle doit laisser fonctionner la version précédente de l'application** : `scripts/azure/rollback.sh`
  redéploie l'image précédente sans toucher à la base. Sûr : nouvelle table, nouvelle colonne qui accepte l'absence de
  valeur ou a une valeur par défaut, nouvel index. Pas sûr : suppression, renommage, transformation de données, colonne
  obligatoire sans valeur par défaut, changement de type sur une table d'entité JPA (`ddl-auto: validate`). Ce qui n'est
  pas sûr se fait en deux versions (ajout, puis retrait plus tard). Une valeur nouvelle dans une colonne existante
  (nouveau type de notification, nouveau statut) doit être tolérée par l'ancien code. Détail :
  `docs/deploiement-azure.md`, « Revenir à la version précédente ».
- **Second emplacement de Flyway, réservé aux installations** : `spring.flyway.locations:
  classpath:db/migration,classpath:db/installation/{vendor}` (`application.yml`). Le dépôt n'a **pas** de dossier
  `db/installation/` et n'en reçoit pas : une installation y fournit, hors dépôt, ses rappels
  (`.config/gestion-association/installation/db/installation/<postgresql|h2>/` : `afterMigrate.sql`,
  `beforeMigrate.sql`, `beforeValidate.sql`) et, pour une base créée par une autre édition, le texte d'origine d'une
  migration du dépôt (`db/migration/V<n>__<nom>.sql`, même nom) — raison de plus pour ne jamais renommer ni récrire
  une migration. Liste fermée portée par `scripts/installation.sh`, fichiers joints à l'image par `deploy.sh` seul
  (test `scripts/azure/tests/installation.sh`) ; ni les tests JUnit ni le démarrage local ne voient ces fichiers
  `db/`. Piège : dans un jar, Flyway ne voit un emplacement que si le **dossier** y figure — les fichiers se posent
  avant `mvn package` (ligne `RUN` du `Dockerfile`), jamais dans le jar fini. Les rappels sont rejoués après chaque
  import réussi d'une sauvegarde (`setup.InstallationReminders.replay()` = `Flyway.migrate()`, appelé par
  `BackupService.importAll` une fois la transaction validée et les compteurs d'identifiants recalés, avant la
  relecture de ce qui est gardé en mémoire) : un rappel reste rejouable sans effet. Rappel en erreur : l'import reste
  fait, réponse 500 portant `"imported": true` (l'écran relit tout et garde un avertissement affiché) ; la consigne,
  la même au message du serveur, à l'écran et dans `docs/installation.md` : **ne pas redémarrer** (au démarrage, le
  rappel rejouerait sur les mêmes données — en échec, l'application ne démarre plus), importer la sauvegarde d'avant
  cet import (réimporter le même fichier échoue de nouveau), puis lire le journal du serveur. Un seul mot à l'écran :
  « reprise propre à l'installation ». Détail : `docs/installation.md`, « Fichiers propres à l'installation ».
- SQL compatible H2 (tests, local) **et** PostgreSQL (production). Limiter une liste : `ORDER BY … LIMIT ?`.
  H2 accepte ce que PostgreSQL refuse ou fait autrement : `IN ()` (liste vide : ne pas lancer la requête), place des
  valeurs absentes dans un tri (`ORDER BY CASE WHEN x IS NULL THEN 1 ELSE 0 END, x` ou `NULLS FIRST`), tri des textes
  accentués et `LOWER('É')` (collation `en_US.utf8` en production). Un changement de SQL ou une migration se vérifie
  aussi sur PostgreSQL (voir « Tests »).
- Dans une transaction PostgreSQL, une erreur (ex. doublon) invalide toute la transaction : pour une insertion concurrente
  possible, faire l'essai hors transaction et attraper `DuplicateKeyException`, ou utiliser `INSERT … SELECT … WHERE NOT
  EXISTS`. `TransactionTemplate` permet de limiter la transaction aux écritures.

## Droits (`security/`)

- `SecurityConfig` : la **première règle qui correspond** s'applique. Par défaut `GET /api/**` → membres, toute autre
  méthode → bureau. Une écriture ouverte aux membres ou réservée aux administrateurs doit avoir sa règle **avant** la règle
  générale `.requestMatchers("/api/**").hasRole(Roles.BUREAU)`.
- Une action réservée à un rôle plus élevé sur une ressource existante a sa propre route et sa propre règle (ex.
  `PUT /api/adherents/*/bureau` → administrateurs, alors que la fiche adhérent se modifie avec le rôle bureau), plutôt
  qu'un contrôle caché dans une route commune.
- Droits plus fins (auteur, participant, propriétaire) : vérifiés dans le service, refus par
  `ResponseStatusException(FORBIDDEN | NOT_FOUND)`. Une ressource d'autrui est « introuvable » (404), pas « interdite ».
- `ReadOnlyModeFilter` : en lecture seule, bloque les écritures des non-administrateurs, sauf la liste `allowed(path)`
  (préférences, appareil, verrous, messages lus, messagerie, et `POST /api/accounting/export`, qui ne modifie rien).
  Y ajouter un chemin seulement si c'est voulu.
- `ViewAsReadOnlyFilter` : en « Vue comme une personne », toute écriture `/api/**` est refusée.
- `CurrentUserService` : `current()` = profil **affiché** (droits réduits en « Vue comme ») ; `authenticatedUsername()` =
  compte réellement connecté ; `viewAs()` non nul = vue comme une personne ; `current().adminAccount()` = vrai compte
  administrateur. Pour des données privées, utiliser l'identité réelle et refuser si `viewAs() != null`.
- Accès refusé par ces règles : `SecurityConfig.accessDeniedHandler` — 403 pour `/api/**`, page HTML `/acces-refuse` pour
  le reste. Ne pas revenir à `accessDeniedPage(…)` (il s'appliquait aussi à l'API : une écriture refusée répondait 405
  sur le serveur réel, ce que MockMvc ne montre qu'avec `forwardedUrl(null)`, voir `AccessDeniedTests`).
- Erreurs affichées telles quelles par l'interface : `IllegalArgumentException("message en français")` → 400 avec
  `{"message": …}` (`ApiExceptionHandler`). Les messages de `ResponseStatusException` ne sont pas transmis au navigateur.
  Un nombre et son unité s'y écrivent avec une espace ordinaire (« 10 Mo au plus », « en 24 heures ») : c'est
  l'interface qui les garde sur une même ligne à l'affichage (`keepUnits`) — pas d'espace insécable dans un message
  ou un libellé du serveur (des tests comparent ces textes, et l'Historique les garde).
- `SharePointException` (Documents, export des stocks, pièces jointes) : traitée une seule fois, dans `ApiExceptionHandler`
  (code et message transmis, refus marqué `ApiPaths.EXPECTED_REFUSAL` pour ne pas compter dans les « refus répétés »).
  Ne pas ajouter de `@ExceptionHandler(SharePointException.class)` dans un contrôleur.

## Limites et alertes (`safety/`)

Une écriture ouverte aux simples membres et répétable (e-mail, notification des autres, création en nombre, fichier ou
photo) se borne par personne avec `ActivityMonitor` : `monitored(user)` (simple membre), `count(compte, "TYPE", durée)`
avant l'action, `record(compte, "TYPE", 1)` après, et au dépassement `alert(compte, Signal.…, détail)` puis
`IllegalArgumentException`. Le détail de l'alerte est une phrase de l'application, sans contenu saisi. Modèle :
`PollService.sendEmail`, test `safety/MemberSafetyTests`.

## Connexions échouées (`signin/`)

`SignInFailureLog.record(requête, motif, code, compte)` est le seul point d'écriture. Un inconnu peut l'appeler à volonté
et il ne doit jamais gêner une connexion :

- écriture sur un fil à part, file de 200 places (pleine : la tentative n'est pas notée) ; ce qui vient de la requête se
  lit avant, sans consulter la base. Toute erreur est avalée après une ligne de journal. Un seul fil et un seul serveur
  (`maxReplicas: 1`) : regroupement et plafonds se décident sans concurrence. DNS et e-mails ont chacun leur fil. Dans un
  test, `SignInTestConfig.settled(failures)` attend l'écriture avant de lire la base ;
- bornes : une ligne par adresse, compte et motif pendant dix minutes, 30 nouvelles lignes par minute, 2 000 lignes
  (la plus ancienne laisse sa place : un journal arrêté serait aveugle), 5 e-mails d'alerte par heure. `recent_seconds` garde les dix derniers instants d'une ligne (secondes depuis `first_at`) :
  c'est lui, pas `attempts`, qui fait le seuil sur une heure glissante ;
- adresse : `ClientAddress.of` déroule les enveloppes de la requête et lit la **dernière** valeur de `X-Forwarded-For`,
  seulement si le voisin direct est interne. Jamais `request.getRemoteAddr()` : `ForwardedHeaderFilter` y met la
  première valeur, que le visiteur écrit lui-même ;
- compte : celui que Microsoft a donné, sinon `AccountSwitchService.lastUsername` (cookie de l'appareil), marqué
  `probable`. Pas `lastUsedUsername`, qui suit le paramètre `compte` de l'adresse ;
- code : `SignInReason.safeCode` et le numéro `AADSTS…` ; jamais la description, que le visiteur peut écrire. Une valeur
  de `reason` inconnue (retour arrière) se lit `OTHER`.

L'effacement cite toujours des lignes, même pour tout effacer : une tentative que l'écran n'a pas montrée reste au
journal. `changeLog.note` n'en garde que le nombre. Pays : `geo/pays-ip.gz`, à renouveler par `scripts/dev/pays-ip.mjs`
(`THIRD-PARTY-NOTICES.md`). Tests : `signin/SignInFailureTests`, `SignInAdministrationTests`.

## Historique, sauvegarde, notifications

- **Historique** : envelopper les écritures métier dans `changeLog.record("Libellé", () -> …)`
  (`history/ChangeLogService`) : elles apparaissent dans Administration › Historique et peuvent être annulées.
  La méthode qui appelle `record` ne porte **pas** `@Transactional` : `record` ouvre sa propre transaction sous un
  verrou, et une transaction englobante ne serait validée qu'après la libération du verrou (une écriture concurrente
  se verrait attribuer les lignes de l'autre). Action sur une donnée non suivie (message de la messagerie supprimé) :
  `changeLog.note("Libellé")`, simple mention sans ligne métier, non annulable. Écriture hors de l'Historique sur une
  table suivie (compte de l'auteur retrouvé, `AuthorAccountConversion`) : `changeLog.untracked(…)` (paquet `history`),
  sous le même verrou — aucune action en cours ne la compte parmi ses lignes ; `findConflicts` ne tient pas compte de
  `created_by_username` (une ligne complétée n'est pas « modifiée depuis »).
- **Annulation par l'auteur** (`history/MyChangesController`, `/api/my-changes/last` et `/{id}/undo`, membres) : le
  bouton « Annuler » de la barre du haut. Chacun annule ses propres actions des 24 dernières heures, sans jamais
  forcer. Les routes sont **hors de `/api/me/`** à dessein (`ReadOnlyModeFilter` laisse passer `/api/me/**` : la
  lecture seule doit refuser une annulation) ; ne pas les y déplacer. `ChangeLogService.ownUndoRefusal` est la SEULE
  liste des refus, appliquée à la proposition (`lastUndoableOwn` saute l'action et propose la précédente) comme à
  l'appel direct (`undoOwn`) : simple mention, plus de `OWN_UNDO_MAX_ROWS` lignes, table ou droit du bureau
  (`checkUndoAllowed`), saison terminée, création dont dépendent des lignes d'une autre action (`hasDependents` : clés
  étrangères entre tables suivies lues dans la base — l'annulation d'une création supprime en cascade), données
  modifiées depuis. Action d'un autre : 404. Annulation d'une annulation et action de plus de 24 h : 400. Rien en
  « Vue comme une personne ». Tests : `history/OwnUndoTests` ; un nouveau motif de refus s'y ajoute.
- **Sauvegarde** : une nouvelle table métier s'ajoute à `BackupService.TABLES` (et `OPTIONAL_TABLES`, `IDENTITY_TABLES`
  si elle a un identifiant). Exception voulue : la messagerie (`chat_*`) n'est ni dans l'Historique ni dans la sauvegarde.
  Ne sont pas sauvegardées non plus : `user_notifications`, `user_devices`, `device_accounts`, `member_activity`, `app_access`,
  `sign_in_failure`.
  **Sauvegarde quotidienne** (`backup/SharePointBackupService`, `BackupScheduler`, 3 h 15) : même fichier, déposé dans
  `Sauvegardes_Application` à la racine de la bibliothèque avec le **jeton d'application** (`config/GraphAppTokenProvider`,
  partagé avec l'envoi des e-mails), jamais avec le jeton d'un utilisateur. Ce dossier contient des mots de passe en
  clair : `SharePointService` le masque et le refuse partout (liste, recherche, lien, dépôt, pièce jointe) ; tout
  nouvel accès aux documents doit passer par ce filtre. Son état (`app_settings`) n'est ni exporté ni importé.
  Le jeton d'application est gardé en mémoire environ une heure et ne porte que les permissions accordées à sa
  délivrance : sur un refus de Graph (401, 403), `GraphAppTokenProvider.forget()` puis **un seul** nouvel essai
  (`SharePointBackupFolder.asApplication`). L'erreur montrée aux administrateurs cite les permissions du jeton et la
  réponse de Graph (`SharePointException.getGraphDetail()`), jamais le jeton : `SharePointBackupFolder.explain` est la
  SEULE traduction d'un refus de Graph en phrase pour les administrateurs, pour tout ce que l'application range dans
  ce dossier (sauvegarde, export planifié de la comptabilité) — ne pas la recopier. L'état d'un dépôt planifié
  (dernière réussite, dernière erreur, jour du passage pris) se tient par les mêmes aides de `SettingsService`
  (`DepositState`, `DepositKeys`) : un nouveau dépôt planifié y ajoute ses clés, et les ajoute à
  `BackupService.IGNORED_SETTINGS`.
- **Notifications Android** : un appareil reçoit les notifications de **ses comptes** (`device(token)` : celui qui l'a
  enregistré et ceux mémorisés sous le même cookie, `user_devices.switcher_hash`) ; `DeviceNotificationService.Kind` (un type = une ligne des réglages de chacun), création par
  `upsert` / `insertIfAbsent`, pertinence relue dans `stillRelevant`, lien `ouvrir=<écran>&id=<n>` (caractères autorisés
  par l'application : lettres, chiffres, `= & _ -`). Le push n'est qu'un signal de réveil **sans contenu** : ne jamais
  mettre de donnée confidentielle dans le titre ou le texte.
- **Environnement** : `config/AppEnvironment` (`asso.environment`, `prod` ou `dev`). En dev, `mail/MailEnvironmentGuard`
  bloque ou redirige tout e-mail au point unique d'envoi (`GraphMailSender`) : un nouvel envoi passe par `MailSender`,
  jamais par un appel direct à Graph.
- **Sauvegarde, import** : format `<nom>-backup`, où le nom vient de `backup/BackupName` (`ORG_BACKUP_NAME`, par défaut
  `gestion-association` ; il nomme aussi le fichier exporté et les fichiers déposés dans SharePoint, donc la purge ;
  une valeur invalide empêche le démarrage) ; l'annulation d'un import ne restaure que les tables
  suivies par l'Historique. Le serveur **annonce** ce nom à l'écran Administration › Sauvegarde dans l'état qu'il lit
  déjà (`SharePointBackupService.Status` : `backupName`, `backupFormat`, rendus même sans SharePoint ; route réservée
  aux administrateurs) : l'écran refuse sans confirmation ni appel le fichier d'un autre format et ne recompose jamais
  le format à partir du nom — la règle `<nom>-backup` reste dans `BackupName` seul. Fichier choisi avant la réponse de
  l'état : l'écran attend cette réponse pour juger. Lecture de l'état en échec : l'écran n'écarte que ce qui ne finit
  pas par `-backup`, et le serveur tranche (`BackupService.validate` : 400, message qui cite le format reçu, coupé à
  60 caractères, et le format attendu).
- **Réglages généraux** : `SettingsService` (table `app_settings`, clé / valeur) ; un nouveau réglage = constante, champ du
  record `Settings`, lecture avec valeur par défaut, méthode de mise à jour, champ de `SettingsController.SettingsPayload`
  (`PUT /api/settings` est réservé aux administrateurs).

## Identité de l'association et variables (`config/Organization`)

- L'application n'appartient à aucune association : **aucun nom d'association ne s'écrit en dur**. Nom, sigle, nom
  de l'application, année de création, boîte d'envoi et domaine des comptes viennent de `config/Organization`
  (`ORG_NAME`, `ORG_SHORT_NAME`, `ORG_APP_NAME`, `ORG_SINCE`… ; vide = « Mon association », « Asso », le sigle, aucune
  année). Dans un e-mail ou une page HTML,
  la valeur est **toujours échappée** ; le nom complet ne suit jamais un article écrit en dur (« de l'… ») : écrire
  « l'association » devant. L'interface la reçoit en lecture seule avec les réglages (`organization`).
- Les administrateurs règlent ces textes et le logo dans Administration › Identité (onglet `admin:identity` ; `/api/settings/organization`,
  `settings/OrganizationSettingsService`) : priorité réglage (`app_settings`, clés `org_name`, `org_short_name`,
  `org_app_name`, `org_since`, `org_since_hidden`, `org_welcome` ; logo dans la table `org_logo`, V44) > configuration
  (`ORG_…`) > valeur par défaut. `Organization` n'est donc **pas figée au démarrage** : toujours appeler ses méthodes au moment
  d'écrire (jamais garder `organization.name()` dans un champ) ; relue en base toutes les 5 s, et tout de suite après
  un enregistrement ou un import (`refresh()`). Logo :
  `config/OrganizationLogo` (PNG ou JPEG par signature, ré-encodé en PNG, carrés des icônes) ; l'en-tête des e-mails
  joint le logo (`cid:org-logo` par défaut, `cid:org-choix-logo` s'il a été choisi) et écrit le nom de
  l'association en texte — sauf si l'installation apporte une bannière (`static/banniere.png`, facultative : elle
  vient des fichiers propres à l'installation, `.config/gestion-association/installation/static/`, jamais du dépôt ;
  `cid:org-banniere`), montrée à sa place tant qu'aucun logo n'est choisi et que le nom est celui de la configuration
  (nom saisi vide, ou égal à `ORG_NAME`) ; largeurs lues dans les fichiers (`MailLayout.Images`). Tests :
  `config/OrganizationIdentityTests`, `ConfiguredOrganizationIdentityTests`, `mail/OrganizationLogoMailTests`.
- Variables d'environnement : `ORG_X`, lue dans `application.yml` par une propriété `asso.…` (`${ORG_X:défaut}`) ;
  une nouvelle variable suit ce modèle (test `config/OrgEnvironmentVariablesTests`). **Sa valeur par défaut garde le
  comportement actuel**, une valeur invalide empêche le démarrage (jamais remplacée en silence) et `deploy.sh` la
  refuse avant tout appel à Azure (`valide_reglages`). Pour qu'elle atteigne les conteneurs de production et de dev,
  suivre le chemin d'`ORG_ACCOUNTS_COOKIE` : `.env.azure.example`, `docker-compose.yml`, `infra/main.bicep`,
  `resources.bicep`, `dev-only.bicep` (et `dev-app.bicep` si le dev la traite à part), `infra/main.parameters.json`,
  les deux listes `--parameters` de `scripts/azure/deploy.sh` (juste avant `orgName=`), une ligne dans les inventaires
  des tests `variables.sh` et `infra-bicep.sh`, des cas dans `deploy-modes.sh` et `infra-dev.sh`, le tableau de
  `docs/deploiement-azure.md`, « Variables d'environnement de déploiement ». **Ce qui est propre à une
  installation n'a pas de valeur par défaut** — `ORG_ENTRA_TENANT_ID`, `ORG_TENANT_DOMAIN`, `ORG_MEMBERS_GROUP`,
  `ORG_BUREAU_GROUP`, `ORG_ADMINS`, `ORG_MAIL_SENDER`, `ORG_SHAREPOINT_SITE` (facultative) : ne jamais y remettre
  l'identifiant, le domaine ou l'adresse d'une association réelle. Exemples et tests : domaine réservé
  `association.example` (`admin@association.example`, `membres@…`, `bureau@…`, `contact@…`), tenant
  `00000000-0000-0000-0000-000000000000`.
- `index.html`, le manifeste et la page hors connexion sont des fichiers statiques aux textes par défaut (« Asso »,
  « Mon association »), récrits au passage au nom de l'association (`config/OrganizationPages`) : y changer un texte
  nommant l'association demande de mettre à jour la liste de ce transformateur (test `config/OrganizationTests`).
  Une page ou une image remplacée part sans « Last-Modified » (sinon, quand l'identité change, un navigateur
  garderait l'ancienne).

## Onglets masqués (`settings/`)

Deux listes, `hidden_nav` (ordinateur) et `hidden_nav_mobile` ; tant que la seconde n'existe pas, le smartphone suit la
première. L'interface envoie un changement à la fois (`navMask` : appareil, clé, masqué ou non →
`SettingsService.updateNavMask`, appliqué à la liste enregistrée) ; les listes entières (`hiddenNav`, `hiddenNavMobile`)
restent acceptées. Masqué sur les deux appareils : écritures refusées par `HiddenNavFilter`, sauf le fichier joint de
la messagerie et d'un compte rendu quand Documents est masqué (`HiddenNavFilter.SHARED_FOLDERS` : ne rouvrir que ces
appels, avec un test du refus du reste). Cas à part : l'onglet de la comptabilité (`SettingsService.ACCOUNTING_TAB`) —
l'afficher ou le masquer ouvre ou ferme la comptabilité au bureau, lecture comprise (« Comptabilité du bureau »,
« Ouverture au bureau : le réglage »).

## Menus et onglets : libellés, ordre, onglet rangé dans un autre menu (`settings/`)

`NavCatalog` (menus, onglets, libellés d'origine, ce qui se déplace : à tenir à jour avec `nav.service.ts`, vérifié par
`NavLayoutTests`) et `NavLayout` (organisation d'un appareil). Réglages dans `app_settings`, sans migration :
`nav_order` / `nav_order_mobile` (liste à plat de clés), `nav_menus` / `nav_menus_mobile` (« onglet=menu,… » : onglets affichés hors de leur rubrique d'origine),
`nav_label:<clé>` (une ligne par libellé choisi, 30 caractères au plus). Un changement à la fois, appliqué à ce qui est
enregistré et inscrit dans l'Historique : `navLabel`, `navMove`, `navReset` (`SettingsController`). La clé
« rubrique:sous-rubrique » d'un onglet ne change jamais : droits, `HiddenNavFilter` et liens n'en dépendent pas. Ne
jamais changer le sens de `nav_order` ni y écrire autre chose que des clés : après un retour arrière
(`rollback.sh`), la version précédente le relit. **Ajouter un onglet** (ex. `admin:identity`) : une ligne dans `NavCatalog`
et dans `nav.service.ts`, aucune migration ni réglage à récrire — une installation dont l'ordre est déjà enregistré ne
le cite pas, il vient donc après les onglets cités de son menu, sans rien déplacer d'autre (tests `NavLayoutTests` et
`NavSettingsTests`, « identityTab… », à prendre pour modèle).

## Galerie photos (`photo/`)

- Les fichiers sont dans SharePoint, derrière l'interface `PhotoStore` (`SharePointPhotoStore` → `sharepoint/GraphFiles`,
  au nom du membre connecté) ; la base ne garde que l'index (`photos`), les commentaires, les réactions et les favoris
  (`photo_favorites`, personnels : jamais ceux d'un autre, rien en « Vue comme »). Une route
  travaille toujours sur l'identifiant d'une ligne de `photos`, jamais sur un identifiant SharePoint venu du navigateur.
- **Un refus de SharePoint ne sort jamais en 403** (`PhotoController.storeError`) : lecture d'image → 404, écriture → 409
  avec un message. `RefusalMonitorFilter` compte tous les 403 et alerterait les administrateurs pour un simple défaut de
  droits sur le dossier.
- Droits : tous les membres déposent, commentent, réagissent ; déposant ou bureau pour modifier la fiche et retoucher
  (`requireEditable`) ; **bureau seulement pour supprimer** (`PhotoService.delete`, champ `deletable`) ; **administrateurs
  seulement pour la relecture** (`/api/photos/rescan`, aperçu compris).
- Ordre des écritures : fichier d'abord, index ensuite ; si l'index échoue, le fichier déposé est retiré. À la
  suppression : SharePoint d'abord (un fichier déjà absent n'est pas une erreur), la ligne ensuite.
- Fichiers reçus : type reconnu par `ImageSignature` (JPEG, PNG, WebP ; vidéos MP4, MOV, WebM → `kind = 'VIDEO'`, ni
  retouche ni collage), jamais par le nom ni le type annoncé. Fichiers rendus : toujours relayés par les routes de
  `/api/photos` (paramètre `v` = révision : cache long ; la révision augmente à chaque retouche) ; `/content` sert les
  plages d'octets (`Range` → 206, transmis à SharePoint) pour le lecteur vidéo ; `/zip` écrit l'archive en flux.
- Dossier des photos : `SettingsService.photosFolder()` (réglage administrateur validé par `photosFolderPath`, sinon
  `asso.sharepoint.photos-folder`), lu à chaque appel par `SharePointPhotoStore.under`. Le changer ne déplace rien : la
  relecture ne retire une photo absente du dossier qu'après `PhotoStore.exists` (fichier vraiment supprimé).
- Relecture : `PhotoService.classify` lit année, saison et activité dans les noms de dossiers ; `place` en déduit saison,
  activité du planning et date ; une photo relue (`uploaded_by` nul, empreinte `scan:…`) est reclassée si ses dossiers
  changent, jamais une photo déposée par l'application. Une date « 1er du mois à minuit » s'affiche comme une année seule.
- Fil (`GET /api/photos`) : tranches par **curseur** (`before` = `takenAt` de la dernière photo reçue, `beforeId` = son
  identifiant ; ordre `taken_at DESC, id DESC`), pour qu'un dépôt ou une suppression entre deux tranches ne répète ni
  ne saute une photo ; `offset` reste accepté (ancienne interface). Dépôt : le doublon est revérifié après l'insertion
  (`sameContent`), le second de deux dépôts identiques simultanés se retire.
- Hors Historique (`changeLog`), comme la messagerie ; dans la sauvegarde. `photos.season_year` et `album` ne sont pas des
  clés étrangères : supprimer une saison ou une activité ne supprime pas les photos.
- Tests : `photo/InMemoryPhotoStore` (sources de test, à importer par sa classe interne `Config` ; `failNext(Reason)`
  simule un refus) ; Graph simulé par un serveur HTTP local dans `SharePointPhotoStoreTests`. `DevUiApplication`
  branche le même double : la galerie fonctionne en local sans SharePoint.

## Favoris personnels (`favorite/`)

- Table `favorites` (V45 : `username`, `kind`, `item_id`, `created_at` ; clé primaire sur les trois premiers), routes
  `/api/me/favorites` (`GET` : `keys` = toutes mes étoiles, `items` = le bloc de l'Accueil, saison en cours ; `PUT` et
  `DELETE /{type}/{id}` rendent la même réponse). Sous `/api/me/` : permis en lecture seule (`ReadOnlyModeFilter`),
  refusé en « Vue comme une personne » (`ViewAsReadOnlyFilter`), où la lecture ne rend rien — comme les favoris des
  photos. Compte : `current().username()` en minuscules (le compte réel en « Vue comme un rôle », dont les droits
  affichés décident de ce qui sort). Ni Historique, ni `SeasonReadOnlyException` ; dans la sauvegarde.
- **Tout nouveau type d'élément favori s'ajoute à `FavoriteService.Kind`** : identifiant stable (`task`, `event`,
  `todo`, `admin`, `note`, `minutes`, `stock`, `poll`), table, onglet (`null` si l'élément se lit aussi hors de son
  onglet), colonnes montrées, colonne de la saison (`null` : sans saison) ; puis à `KINDS` de
  `pages/home-favorites.component.ts` et à `FavoritesTests`. Ne rendre d'un élément que ce que son écran montre à un
  simple membre (jamais un identifiant, un mot de passe, le corps d'une note, une adresse).
- Pas de clé étrangère (huit tables) : toute lecture JOINT la table de l'élément — un favori sans élément n'est jamais
  rendu ; il reste en base, si bien qu'un élément restauré par l'Historique retrouve son étoile. Les favoris sans
  élément sont retirés à l'import d'une sauvegarde (`FavoriteService.purgeOrphans`, appelé par `BackupService`) : c'est
  le seul moment où les compteurs d'identifiants sont recalés. Un fichier sans la table vide les favoris.
- Onglet masqué sur les deux appareils (`hiddenNav` ∩ `hiddenNavMobile`) et compte non administrateur : le type ne
  sort plus dans `items` et ne s'ajoute plus (403, décidé AVANT de chercher l'élément : un type masqué ne répond
  jamais 404, qui dirait ce qui existe) ; rien n'est supprimé. Alias SQL : pas de mot réservé (`day` est refusé
  par H2). Une ligne du bloc n'a que `kind`, `id`, `label`, `sub`, `date`, `done`, les mêmes pour tous les rôles
  (`FavoritesTests` le vérifie) : aucun des huit types n'est réservé au bureau ; un type qui le serait devrait
  vérifier le rôle à l'ajout ET à la lecture.

## Listes ordonnées en glissant : sections des Notes, catégories des Stocks et de l'Administratif

- Un déplacement = UNE écriture, donc une seule action de l'Historique (et un seul « Annuler ») : une route d'ordre
  qui reçoit la liste entière (`PUT /api/notes/sections/order` `{ids}`, `PUT /api/admin-categories/order` `{ids}`,
  `PUT /api/stocks/categories/order` `{names}`,
  comme `/api/notes/pages/order`, `/api/todos/order`, `/api/stocks/order`), jamais une écriture par ligne.
- **Catégories des Stocks** (`stock/StockCategoryService`, `/api/stocks/categories`) : la catégorie d'un article RESTE
  le texte de `stock_items.category` (la version précédente de l'application fonctionne sur la même base) ; la table
  `stock_categories` (V46) ne garde que la liste ordonnée des catégories enregistrées — vide tant que personne n'a
  rien rangé, et aucune clé étrangère. `list()` = catégories enregistrées, dans l'ordre, puis celles que des articles
  portent sans y figurer (ordre alphabétique, trié en Java : jamais par un `ORDER BY` sur un texte accentué). Une
  catégorie se désigne par son nom : égalité exacte pour la retrouver, comparaison sans casse pour refuser un doublon
  (pas de fusion). Toute écriture commence par enregistrer la liste telle qu'elle est affichée (`settle`, qui n'écrit
  que les lignes qui changent). Renommer met à jour la ligne ET les articles dans la même action. Supprimer :
  bureau, et seulement une catégorie sans article (400 qui dit combien il en reste) — un article n'est jamais retiré
  ni reclassé d'office. Ne pas ajouter de contrainte entre les deux tables. Tests : `stock/StockCategoryTests`.

## Comptabilité du bureau (`accounting/`)

Vue d'ensemble dans `accounting/package-info.java`. `AccountingService` (comptes, natures, exercices, écritures,
remises de chèques, et **toute la lecture**), `AccountingScopeService` (rattachements ajoutés, soldes suivis),
`AccountingModeService` (modes de paiement ajoutés), `AccountingMergeService` (réunion d'une comptabilité à part avec
la principale), `AccountingReceiptService` (justificatifs), `AccountingExportService` (classeurs Excel : un exercice,
ou toutes les comptabilités ; présentation commune dans `WorkbookLook`),
`AccountingController` : **toute route rend l'écran entier d'un exercice d'une comptabilité** (`Overview` ;
`?bookId=`, à défaut la principale ; `?exerciseId=`, à défaut l'exercice ouvert le plus récent) — un champ de plus
pour l'écran s'ajoute à ses records et à `models/planning.models.ts`, pas à une nouvelle route (seule exception :
l'aperçu d'une réunion, `GET /books/{id}/merge`). Les dépendances vont des services ajoutés vers `AccountingService`
(lectures et outils visibles du paquet), jamais l'inverse.

- **Accès** : `/api/accounting/**` au bureau, lecture comprise ; `POST /api/accounting/exercises/*/reopen` aux
  administrateurs (règle placée AVANT dans `SecurityConfig`). Elle est **ouverte au bureau** quand un administrateur a
  affiché son onglet dans « Menus et onglets » sur un appareil au moins ; fermée au départ, et dès que l'onglet est
  masqué sur ordinateur ET sur smartphone (`SettingsService.accountingEnabled()` ; il n'y a pas d'autre
  interrupteur) : **les administrateurs y entrent toujours**, sur ordinateur comme sur smartphone (profil affiché :
  `current().admin()`, donc pas en « Vue : Bureau ») ; pour le bureau, le `@ModelAttribute` du contrôleur refuse tout (`AccountingService.requireAccess`)
  par un 403 marqué `ApiPaths.EXPECTED_REFUSAL` (refus attendu : il ne compte pas dans les refus répétés qui alertent
  les administrateurs) et qui dit pourquoi (« La comptabilité n'est pas ouverte au bureau » : son écran resté ouvert
  se ferme en le disant). Tout autre chemin vers ces données applique la même règle (`accessible()`) : « Annuler »
  (`AccountingUndoRule`) ne laisse rien défaire au bureau une fois la comptabilité refermée. Comptes et natures de
  départ : créés seulement si elle est entièrement vide, à l'ouverture au bureau ou par `POST /api/accounting/defaults`
  (l'administrateur qui la prépare).
- **Ouverture au bureau : le réglage** — la ligne `accounting_enabled` d'`app_settings` reste l'état « ouverte au
  bureau » (une installation mise à jour, une sauvegarde importée, un retour à la version précédente le retrouvent
  tel quel), mais n'a plus d'entrée à elle : c'est `navMask` sur `bureau:accounting`
  (`SettingsService.ACCOUNTING_TAB`) qui l'écrit, par `updateAccountingMask` — fermée, elle est tenue pour masquée
  sur les deux appareils, quoi que disent les listes (au départ, aucune ne la cite) ; l'afficher sur l'un l'ouvre et
  la laisse masquée sur l'autre ; masquée sur les deux, elle est fermée. `SettingsController` exige la clé de
  chiffrement avant un affichage qui l'ouvrirait, crée les comptes de départ à l'ouverture, note « Comptabilité
  ouverte / fermée au bureau » dans l'Historique à chaque changement réel, et refuse (400, qui dit où aller) l'ancien
  champ `accountingEnabled` d'une demande s'il demande un changement. Les listes entières d'onglets masqués peuvent
  la fermer (onglet cité des deux côtés), jamais l'ouvrir tant que le réglage est fermé. `HiddenNavFilter.ROUTES` ne
  cite pas la comptabilité : sa propre règle est plus stricte (lecture comprise, refus « attendu »). Tests :
  `AccountingTests.showingItsTabOpensItAndMaskingItEverywhereClosesIt`, `AccountingNoKeyTests` ; dans un test :
  `enable()`, `close()`, `mask(appareil, masqué)` d'`AccountingTestSupport`.
- **Comptabilités à part** (`accounting_books`, V48 : Gym, fête dont l'association tient les comptes…) : chacune a
  ses comptes, ses natures et ses exercices — colonne facultative `book_id`, **sans valeur pour la principale**, qui
  n'a pas de ligne (`Book.MAIN`, identifiant 0 ; requêtes par `IN_BOOK`, `COALESCE(book_id, 0) = ?`). Une écriture
  appartient à la comptabilité de son compte : pas de colonne sur les écritures. **Toute opération du service reçoit
  `bookId` en premier** et ne voit que cette comptabilité : ce qui est d'une autre (compte, nature, écriture,
  exercice, justificatif à ajouter ou à retirer) est introuvable (404), une écriture ou une remise qui citerait un
  compte ou une nature d'une autre est refusée (400), une comptabilité inconnue rend 404 — une nouvelle route ou une
  nouvelle requête fait de même, sinon les comptabilités se mêlent (test `AccountingBooksTests.nothingCrossesBooks`).
  Seule la lecture des octets d'un justificatif, par son identifiant, ne dit pas sa comptabilité (mêmes droits pour
  toutes). Unicité des noms, limites,
  suite des exercices, solde de départ figé, comptes de départ : **par comptabilité**. `POST /books`, `PUT
  /books/{id}`, `DELETE /books/{id}` (seulement sans écriture ; ses comptes, natures et exercices partent avec elle) :
  bureau, comme les comptes ; nom unique sans tenir compte de la casse, différent de « Principale » ; 20 au plus.
  **Une seule est « celle de la Gym »** (`gym`) : elle reçoit le rappel des cotisations de l'onglet Gym, et la
  principale n'a alors plus de « Section Gym » (`Overview.gymSection` faux : une nouvelle écriture `gym` y est refusée,
  celles qui le sont déjà le restent ; rien n'est reclassé). `Reminders` : montant nul quand il n'est pas à rappeler
  dans cette comptabilité, à l'écran comme dans le classeur (une ligne absente, jamais « 0,00 »). Libellés de l'Historique : inchangés pour la principale, « Comptabilité « nom » : … » pour
  une autre (`prefix`). Dossier des justificatifs : `Comptabilite/<nom nettoyé> (<id>)/Exercice du …` ; classeur
  `comptabilite-<nom>-<exercice>.xlsx`. Aucune comptabilité à part n'est créée d'office, et aucun test ni exemple ne
  nomme une fête réelle (« Gym », « Kermesse »).
- **Rattachement d'une écriture** : un seul — aucun (fonctionnement général), `gym` (« Section Gym »), `event_id`
  (événement du planning) ou `scope_id` (rattachement ajouté par le trésorier : `accounting_scopes`, V49, propres à
  chaque comptabilité ; `POST /scopes`, `PUT /scopes/{id}`, `PUT /scopes/order`, `DELETE /scopes/{id}` — seulement
  sans écriture, tous exercices confondus). Deux à la fois : 400 ; un mouvement n'en a pas. Un rattachement — la
  « Section Gym » comprise, dont les réglages ont une ligne `gym = TRUE` créée au besoin (`PUT /scopes/gym` ;
  `ensureGymRow()`, toujours dans `changeLog.record`), que rien ne renomme, n'ordonne ni ne supprime et qu'aucune
  écriture ne cite par `scope_id` — peut **suivre son solde** (`tracked`, `opening_enc`) : solde de départ + recettes
  − dépenses rattachées, cumulé d'un exercice à l'autre dans `overview` (`ScopeDto.opening` et `balance`, nuls sans
  suivi ; `Overview.scopes`, `Overview.gymScope`). **Ni ce solde ni son solde de départ n'entrent dans un compte ou
  dans leur total** : c'est une part de l'argent déjà compté dans les comptes. Son solde de départ suit la règle de
  celui d'un compte (figé dès qu'un exercice est clos : 409 ; un rattachement suivi qui en porte un ne se supprime
  plus alors) ; `tracked` se change toujours.
- **Compte compté dans un autre** (compte « virtuel » : `accounting_accounts.counted_in_id`, V51, sans clé étrangère —
  une table qui se cite elle-même casserait la reprise d'une sauvegarde et l'« Annuler » de l'Historique). Réglage de
  `PUT /accounts/{id}` (`AccountPayload.countedInId` : absent = inchangé, 0 = aucun ; ignoré à la création) ;
  `AccountDto.countedInId`. **Rien n'est déplacé** : c'est `overview` qui, à la lecture, ajoute au compte qui reçoit
  les quatre sommes du compte compté (antérieur, recettes, dépenses, mouvements — `shownSums`) et **jamais son solde
  de départ** ; le compte compté garde ses propres chiffres. Le total des comptes et la trésorerie ne comptent que
  les comptes ordinaires (`AccountingService.countedIn(accounts)` dit qui est compté où) : toute somme nouvelle sur
  les comptes doit passer par lui, sinon l'argent du compte compté est compté deux fois. Écriture (`checkCountedIn`) :
  même comptabilité, pas lui-même, pas de chaîne, jamais le type `CHEQUES` d'un côté ni de l'autre (changement de
  type compris), un compte qui en reçoit ne se supprime pas ; figé dès qu'un exercice est clos (409, et pour
  l'« Annuler » : `AccountingUndoRule.opening`). Lecture **tolérante** : une référence qui ne tient pas (compte
  disparu, autre comptabilité, chaîne, chèques) est ignorée, le compte est ordinaire. Classeurs : après le total,
  « Comptes comptés dans un autre (pour information, hors total) ». Tests : `AccountingCountedInTests`.
  Deux gardes vont avec l'absence de clé étrangère. (1) Toute écriture sur les comptes (`createAccount`,
  `updateAccount`, `deleteAccount`) part de `soundAccounts(book)`, qui **efface d'abord les références sans effet** :
  ignorée à la lecture, une référence ne doit pas prendre effet plus tard sans que personne l'ait demandé (numéro
  d'un compte disparu repris après un import, compte des chèques qui change de type, chaîne dont on retire un
  maillon) — ne pas lire `accounts(book)` directement dans une écriture sur les comptes. (2) « Annuler » :
  `AccountingUndoRule.account` juge l'état qui serait remis avec les **autres** comptes d'aujourd'hui
  (`AccountingService.countedInHolds`) — la création d'un compte qui en reçoit un autre ne se défait pas, ni un
  réglage ou un type que la saisie refuserait. Historique : `counted_in_id` s'y lit « compté dans », avec le nom du
  compte (`ChangeLogService.COLUMN_LABELS`, `loadNames`).
- **Modes de paiement** : six modes d'origine, fixes (`PAYMENT_MODES`, noms `PAYMENT_MODE_NAMES`), et ceux qu'ajoute
  le trésorier (`accounting_payment_modes` ; `POST`, `PUT`, `DELETE /payment-modes`), **communs à toutes les
  comptabilités** — exception voulue au cloisonnement : leur nom n'est pas confidentiel. Une écriture porte le code
  « M<id> » dans `payment_mode` (12 caractères, sans clé étrangère) : son existence est vérifiée à l'écriture
  (`modeExists`), sa suppression refusée tant qu'une écriture le porte, et l'annulation par l'auteur refuse l'ajout
  d'un mode porté comme l'écriture dont le mode a disparu. Un mode ajouté n'a aucun rôle (les rôles tiennent aux
  codes `CHEQUE` et `ESPECES`). `Overview.paymentModes` : modes d'origine, modes ajoutés, « Autre » en dernier.
- **Dépense en attente ou en cours** (`accounting_entries.pending` : `ATTENTE`, `EN_COURS` ; absent : définitive ;
  dépense seulement, jamais pointée) : elle reste dans `Overview.entries` mais **n'entre dans aucune somme** —
  comptes (avant et pendant l'exercice), `summary`, natures, rattachements, soldes suivis, `chequesIssued` —, tout en
  comptant dans les `entryCount`. Toute nouvelle somme de la comptabilité l'écarte de même (`counted`, dans
  `overview` ; test `AccountingPendingTests`). **Seule écriture qui se date dans le futur** (`requireDatable` :
  `MAX_PENDING_YEARS` = 5 ans au plus, pour que les dates restent bornées) : la rendre définitive demande une date
  passée ou celle du jour — par sa fenêtre (`clean`) comme en lot (`updateEntries`, qui ne change pas les dates et
  refuse donc, en nommant la dépense). Datée du jour de la clôture ou après — toute dépense datée dans le futur :
  un exercice ne se clôt jamais à une date future —, elle n'est pas dans l'exercice clos (`waiting`) et n'empêche
  pas de clore. `closeExercise` est refusé (400, qui dit combien) tant que l'exercice en contient une datée
  d'avant la clôture — et défaire une réouverture par « Annuler », qui reclôt l'exercice, l'est de même
  (`pendingBetween`).
  Dans le classeur d'un exercice, elles sont rappelées sous leur propre en-tête (« Pour mémoire : dépenses non
  comptées », colonne « Montant »), jamais dans une colonne du bloc « Recettes et dépenses » : une feuille
  s'additionne par colonne.
- **Plusieurs écritures à la fois** (`PUT /entries/bulk` → `updateEntries`, corps `BulkPayload{ids, scope,
  categoryId, paymentMode, accountId, pending, reconciled}` ; `POST /entries/bulk-delete` → `deleteEntries`, corps
  `{ids}`) : champ absent = pas de changement ; `scope` : `general`, `gym`, `scope:<id>`, `event:<id>` ; `categoryId`
  0 : sans nature ; `paymentMode` et `pending` vides : aucun, définitive. `MAX_BULK` = 200 écritures, chacune citée
  une fois, **toutes ou aucune** : chaque écriture repasse les contrôles de `updateEntry` / `deleteEntry` sous
  `changeLog.record` (exercice ouvert — sauf pointage seul —, mouvement entre comptes : pointage seulement, chèque
  remis : compte figé et suppression avec sa remise seulement, « en attente » : dépense non pointée, règle de la
  Gym), et le premier refus arrête tout avec « Écriture du JJ/MM/AAAA « libellé » : raison. Rien n'a été modifié. »
  (400 ; 409 pour un exercice clos ; **404 sans message** pour une écriture absente ou d'une autre comptabilité).
  Une seule action de l'Historique (« modification de N écritures », « suppression de N écritures »). Un champ
  modifiable en lot de plus : l'ajouter à `BulkPayload`, à la fenêtre de l'écran, et prouver le tout ou rien
  (`AccountingBulkTests`).
- **Classeurs** (`POST /export` : un exercice ; `POST /export?all=true` : toutes les comptabilités et tous leurs
  exercices, `comptabilite-complete-AAAA-MM-JJ.xlsx` — feuilles Synthèse, Journal, Comptes, Rattachements, Natures,
  En attente) : mêmes droits (lecture seule comprise : rien n'est modifié), chiffres de `overview` sans recalcul ;
  le Journal du classeur complet part de **toutes** les écritures enregistrées (aucune n'y manque, pas même hors
  exercice). Tout texte saisi passe par `text(…)` (jamais une formule) ; la seule formule est la ligne de totaux du
  Journal (`SUBTOTAL`, qui suit les filtres). Styles dans `WorkbookLook` (explicites : mêmes dans Excel et
  LibreOffice). Tests : `AccountingFullExportTests`.
- **Export planifié dans SharePoint** (`WeeklyExportService` ; `WeeklyExportScheduler` : passage **chaque nuit** à
  1 h, heure de Paris, `asso.backup.accounting-export-cron`). **Fréquence choisie par les administrateurs**
  (`ExportFrequency` ; réglage `accounting_export_frequency` d'`app_settings`, sans migration : `WEEKLY` sans choix
  ou pour une valeur illisible, `DAILY`, `MONTHLY` ; `accountingExportFrequency` de `PUT /api/settings`, valeur
  inconnue : 400 ; exporté et importé avec la sauvegarde) : c'est `runScheduled` qui ne dépose — et ne prend le
  passage — que les jours dus (`due` : chaque jour, le samedi, le 1er du mois, à la date de Paris), jamais la
  planification, qui doit rester quotidienne ; la version précédente ignore le réglage (samedi). Tout ce qui dépend
  du rythme se lit dans `ExportFrequency` — jours dus, classeurs gardés (`keep` : 30 au moins en quotidien, sinon
  `accounting-export-keep`), délai avant l'avertissement du rapport (`lateAfterDays` : 3, 8, 32) : une fréquence de
  plus s'y ajoute, à `SettingsService.ACCOUNTING_EXPORT_FREQUENCIES` et à la liste de l'écran (test
  `WeeklyExportTests.theFrequencyDecidesTheDaysTheNumberKeptAndTheWarning`). Les noms `WeeklyExport…` datent
  d'avant ce réglage. Le classeur complet (`AccountingExportService.fullName`) est
  déposé au **jeton d'application** sous `Comptabilite/Exports` du dossier réservé — interface `ExportArchive`,
  `SharePointExportArchive` → `SharePointBackupFolder.replaceUnder` (même nom : remplacé) / `filesUnder` ;
  `Comptabilite/dev/Exports` dans l'environnement de développement, par le bouton seulement. 12 gardés
  (`accounting-export-keep` ; 30 en quotidien), après un dépôt réussi seulement — changer de fréquence ne retire rien
  sur le moment : le ménage ne retire que des fichiers listés dans ce dossier et qui portent exactement
  le nom d'un export. C'est une copie de secours **des administrateurs** : routes `GET` / `POST
  /api/backup/accounting-export` (`WeeklyExportController`) — sous `/api/backup` à dessein, jamais sous
  `/api/accounting`, que le bureau lit —, sans lien avec l'ouverture de la comptabilité au bureau. Le passage
  planifié n'a pas d'utilisateur : rien de ce qu'il appelle (`exportAll`, `blank`) ne doit lire `CurrentUserService`.
  Mécanique de la sauvegarde quotidienne (modèle : `SharePointBackupService`) : réglage `accountingExportEnabled`
  (activé par défaut), production seulement, état dans `app_settings`
  (`SettingsService.ACCOUNTING_EXPORT_STATE_KEYS`, ni exporté ni importé), un seul serveur prend le passage du jour
  (`claimAccountingExportRun` — un passage en échec n'est donc pas retenté le jour même), `runScheduled` ne lève
  jamais.
  Rien n'est fait, ni pris, tant que la comptabilité est vide (`AccountingService.blank()` : ni compte, ni
  comptabilité à part). L'erreur gardée et montrée est une phrase de l'application, sans montant ni libellé :
  celle du dossier (`ExportArchiveException`, phrase de `SharePointBackupFolder.explain`), sinon une phrase fixe (le
  détail reste au journal) ; le classeur n'est jamais journalisé. « Exporter maintenant » : 400 avec message (rien à
  exporter, SharePoint absent, dépôt en cours), 502 avec message (dépôt en échec, enregistré) — jamais 403.
  `late()` (aucun dépôt encore réussi, dernier essai en échec, ou plus de `ExportFrequency.lateAfterDays` jours sans
  réussite) nourrit le rapport du lundi (`AdminReportService.appendAccountingExportWarning`) : un export attendu qui
  ne se fait pas n'est jamais silencieux — ne pas y remettre de condition « rien tant qu'aucun passage n'a eu lieu »
  (planification coupée, passage interrompu : rien ne serait jamais dit). Tests : `WeeklyExportTests` (double
  `accounting/InMemoryExportArchive`, à importer par sa classe interne `Config` ; `failNext(Step, exception)`,
  `plant(nom)` ; horloge réglable `TestClock`), `SharePointReceiptStoreTests.ExportHebdomadaire` (Graph simulé).
- **Réunir une comptabilité à part avec la principale** (`AccountingMergeService` ; `GET /books/{id}/merge` : aperçu
  `MergePlan`, rien n'est modifié ; `POST` : la réunion) : seule opération qui fait passer des écritures d'une
  comptabilité à une autre, toujours vers la principale — sur ses comptes **du même type** (jamais ceux d'une autre
  comptabilité à part), natures et rattachements retrouvés par leur nom (sans la casse) ou créés, écriture sans
  rattachement rattachée au choix (`gym`, `general`, `scope:<id>`, `new`), les autres gardant le leur. Le **solde de
  départ** de ses comptes n'est jamais ajouté à un compte, et **la réunion ne fait rien afficher de plus** : il
  rejoint le solde de départ du rattachement choisi (`opening_enc`) **sans que `tracked` change** — le compte reçoit
  les recettes et les dépenses, pas ce solde, et le montant n'apparaît que si le trésorier coche « Suivre son solde »
  (`general`, qui n'a pas de ligne, est refusé s'il n'est pas nul). Seul un rattachement que la comptabilité réunie
  suivait déjà est suivi dans la principale, sous le même nom — s'il est aussi le rattachement choisi, son solde
  compte donc ce solde de départ. Ne pas remettre de `tracked = TRUE` pour le solde de départ des comptes
  (`AccountingMergeTests`). Rien n'est deviné : `MergePlan.blockers` — exercice clos dans la comptabilité à
  réunir, écriture hors d'un exercice ouvert de la principale, type de compte absent, solde de départ à garder
  alors qu'un exercice de la principale est clos, limites —, revérifiés sous le verrou. **Deux actions de
  l'Historique**, créations dans la principale puis réunion : la seconde ne crée aucune ligne, pour qu'un
  administrateur puisse l'annuler (annuler une action supprime d'abord ce qu'elle a créé : les écritures qui
  citeraient encore ces lignes l'en empêcheraient). Son auteur ne l'annule pas (comptabilité supprimée).
- **Exercices, pas saisons** : un exercice va d'une assemblée générale à la suivante, ouvert et clos à la main
  (`accounting_exercises`) ; ne rien y brancher sur la saison (`SeasonReadOnlyException`, saison de la barre du haut).
  Une écriture appartient à l'exercice dont les dates encadrent la sienne ; un exercice finit où commence le suivant
  (fin calculée, sauf pour le dernier, qui n'en a que s'il est clos) ; les exercices clos forment toujours le début
  de la liste. « Aujourd'hui » = `AccountingService.today()` (heure de Paris) ; aucune date future — sauf la date
  d'une dépense en attente ou en cours (ci-dessus). Exercice clos :
  409 (`AccountingClosedException`) ; seuls le pointage et le lien d'un chèque avec sa remise s'y modifient. Ce qui
  dépend de l'état (exercice ouvert, chèque déjà remis, solde de départ figé dès qu'un exercice est clos) se vérifie
  DANS `changeLog.record`, sous son verrou.
- **Prévision des salaires du professeur de Gym** (`AccountingForecastService`, `accounting_gym_forecast`, V52 : une
  ligne au plus, créée à la première saisie, **toujours sous le même identifiant** (`SINGLE_ROW`) — l'Historique
  compare les lignes par leur identifiant : sous un autre, un tarif saisi, défait par un administrateur puis saisi
  de nouveau laissait, à l'annulation de cette annulation, deux lignes dont la plus ancienne l'emportait sans
  qu'aucun conflit soit dit ; toute table « à une ligne » fait de même. `PUT /gym-forecast`, corps `{sessionRate}` —
  absent ou zéro : aucun tarif, corps `{}` compris : ce n'est pas « inchangé », à savoir avant d'y ajouter un
  champ ; une demande sans corps est refusée). `Overview.gymForecast` (`GymForecast` : `sessionRate`, `months[{month « AAAA-MM », sessions, amount}]`,
  `sessions`, `total`) n'existe que **là où la Gym est tenue** (`AccountingService.keepsGym` : sa comptabilité, sinon
  la principale tant qu'aucune ne l'est — la même règle que le rappel des cotisations) ; ailleurs null, et le réglage
  y est refusé (400). Rien n'est stocké d'autre que le tarif : les séances sont **lues** dans `gym_sessions` (non
  annulées, par leur date, quelle que soit la saison), du mois en cours — compté en entier — au dernier mois qui en
  a une, `FORECAST_MONTHS` (24) au plus ; sans tarif, les montants sont absents (`null`), jamais « 0,00 ». C'est une
  estimation : elle n'entre dans **aucune somme** de la comptabilité ni dans un classeur — ne pas l'y ajouter. Le
  tarif est un montant comme les autres (`session_rate_enc`, `encryptRequired`, récrit seulement s'il change, masqué
  dans l'Historique, validé puis rechiffré à l'import) ; il est celui de la Gym, pas d'une comptabilité (pas de
  `book_id` : il suit la Gym si elle change de place). Une ligne de l'Historique sans nom à citer se dit par sa
  table seule (`displayName` vide). Tests : `AccountingForecastTests`.
- **Jamais en clair** : montant, libellé, tiers, référence, solde de départ, tarif par séance sont dans des colonnes `*_enc`, écrites
  par `cipher.encryptRequired` (jamais `encrypt`, qui rend le clair sans clé) ; `requireKey()` à l'activation. Une
  valeur n'est récrite que si elle change (le chiffrement n'est pas déterministe : l'Historique la dirait modifiée à
  chaque enregistrement). Un texte saisi qui commence par `enc:v1:` est refusé. Les sommes se font en Java, après
  déchiffrement ; les textes ne sont déchiffrés que pour les écritures affichées. Une nouvelle colonne confidentielle :
  suffixe `_enc`, `SECRET_COLUMNS` de `ChangeLogService`, `BackupService.accountingValue`.
- **Historique** : libellés d'action sans montant ni texte (« Comptabilité : ajout d'une dépense ») ; colonnes
  `*_enc` affichées « •••• » ; une écriture y est nommée par sa date. Les tables sont dans `BUREAU_TABLES` et
  `OWN_CALENDAR_TABLES` (elles citent un événement sans suivre sa saison).
- **Annulation par l'auteur** : `history/OwnUndoRule`, réalisée par `accounting/AccountingUndoRule` et appelée par
  `ChangeLogService.ownUndoRefusal` — écriture ou justificatif : seulement si un exercice ouvert couvre sa date, avant
  comme après ; pointage et lien de remise : toujours ; un justificatif parti avec son écriture (même action : une
  suppression en lot) revient avec elle ; solde de départ : pas dès qu'un exercice est clos ; exercice :
  jamais sa date de début ni sa suppression, et sa réouverture seulement aux conditions d'une clôture (aucune dépense
  en attente dedans, aucun exercice précédent ouvert) — le tout apprécié avec les exercices de la comptabilité de la ligne ;
  comptabilité à part : sa création tant qu'elle est vide, jamais sa suppression (ni sa réunion), son nom ou sa case
  « Gym » sauf si une autre les a pris entre-temps ; rattachement : son solde de départ comme celui d'un compte ; mode
  de paiement : pas son ajout dès qu'une écriture le porte ; **rien de ce qui concerne une comptabilité qui n'existe
  plus** (vidée puis supprimée), **ni une écriture dont le compte, la nature, le rattachement, le mode de paiement ou
  l'événement a été supprimé depuis** : rétablir la ligne
  violerait une clé étrangère — la règle le refuse (`GONE`), et `lastUndoableOwn` propose alors l'action d'avant au
  lieu de rester sur une annulation qui échoue. Toute règle qui rend une suppression non annulable par son auteur
  doit refuser de même ce qui dépendait de la ligne supprimée, et toute nouvelle clé étrangère d'une écriture
  s'ajoute à ce contrôle (`AccountingUndoRule.entry`, test `AccountingBooksTests.undoSkipsWhatADeletedBookHeld`). Un module dont les règles ne se lisent pas dans les lignes fournit de
  même sa `OwnUndoRule` (un `@Component` suffit). L'Historique des administrateurs n'y est pas soumis.
- **Sauvegarde** : les neuf tables y sont (`accounting_books` avant celles qui la citent, `accounting_scopes` avant
  les écritures), valeurs **en clair** dans le fichier (comme les mots de passe) ; à l'import, chaque valeur `*_enc`
  est validée (montant relisible) puis rechiffrée, et un fichier qui contient une comptabilité est refusé sans clé.
  Un fichier d'avant V48 (ni table ni `book_id`) s'importe : aucune comptabilité à part ; de même un fichier d'avant
  V49 (ni rattachements, ni modes de paiement, ni `scope_id`, ni `pending`) ou d'avant V52 (pas de tarif par séance).
- **Justificatifs** : interface `ReceiptStore` — `SharePointReceiptStore` écrit et lit **au jeton d'application**
  sous `Comptabilite` du dossier réservé aux sauvegardes (`SharePointBackupFolder.putUnder` / `content`, qui vérifie
  que le fichier lu est bien sous ce dossier : l'index peut venir d'une sauvegarde importée), `Comptabilite/dev` dans
  l'environnement de développement ; `InMemoryReceiptStore` (sources de test) pour les tests et `DevUiApplication`.
  Types, limites et dépôt communs (`attachment/AttachmentFiles`, `AttachmentType`) : type reconnu par le contenu —
  JPEG, PNG, WebP, PDF, DOCX, XLSX, PPTX (archive ZIP lue par son répertoire central, sans décompression, avec
  `[Content_Types].xml` et la partie principale), ODT, ODS (fichier `mimetype` en tête), texte UTF-8 ; macros, ancien
  .doc/.xls, HTML, SVG refusés —, 10 Mo, 5 par écriture ; un dossier par sorte (`ReceiptStore.Area` : `Comptabilite`,
  `Taches` — pièces jointes des tâches, `attachment/TaskAttachmentService`, table `task_attachments`, test
  `attachment/TaskAttachmentTests`) ; fichier d'abord, index
  ensuite ; l'application ne supprime jamais un fichier. Lecture servie en téléchargement (`Content-Disposition:
  attachment`, type pris dans une liste fermée, `nosniff`, `no-store`) : l'écran affiche lui-même l'image. Panne ou
  refus du stockage : 502 avec message, stockage absent : 409, fichier absent : 404 — **jamais 403**.
- Limites : 20 comptabilités à part ; par comptabilité, 30 comptes, 100 natures et 50 rattachements ; 30 modes de
  paiement ajoutés (nom de 40 caractères) ; montant de 0,01 à 9 999 999,99 (deux décimales), libellé 200, tiers 120,
  référence 60, noms 80, nom d'exercice 40.
- Tests : `accounting/AccountingTestSupport` (`enable()`, `openExercise(day(45))`, `add(entry(…))`, `uploadTicket`,
  `changes()`, `undoOwn`… ; pour une comptabilité à part : `createBook`, `in(requête, bookId)`, `overviewOf`,
  `defaultsIn`, `openExerciseIn`, `addIn`, `uploadTicketIn` ; rattachements, sauvegarde, classeur, état de la
  base : `addScope`, `scope`, `scopeId`, `backup()`, `restore()`, `excel()`, `cells`, `rowAfter`,
  `accountingState()`), `AccountingTests`, `AccountingEntriesTests`,
  `AccountingReceiptTests`, `AccountingSafetyTests` (Historique masqué, annulation, sauvegarde),
  `AccountingBooksTests` (cloisonnement, règle de la Gym, justificatifs, classeur, annulation, sauvegarde),
  `AccountingScopesTests` (rattachements, solde suivi), `AccountingModesTests`, `AccountingPendingTests`,
  `AccountingForecastTests` (prévision des salaires du professeur de Gym),
  `AccountingBulkTests` (modification et suppression en lot), `AccountingFullExportTests` (classeur complet),
  `AccountingMergeTests` (réunion, refus, annulation par un administrateur), `AccountingNoKeyTests`,
  `SharePointReceiptStoreTests` (Graph simulé : justificatifs, et dossier de l'export planifié),
  `WeeklyExportTests` (export planifié : passage du samedi, fréquences, échecs, droits, sauvegarde).

## Membres d'une saison (`member/`, `service/PlanningService`)

- Un membre est une ligne de `members` **par saison** (`category` : `MEMBRE`, ou `BENEVOLE` = participant
  supplémentaire). Tâches (`planning_tasks.responsible`), événements (`association_events.global_responsible`) et
  « À faire » (`todo_items.responsible`, sans saison) désignent leur responsable par son **nom** : toute comparaison
  passe par `MemberNames` (`key`, `same` : sans la casse ni les espaces de bord, **en Java**, jamais `LOWER` en SQL).
  Un nom ne se porte qu'une fois dans la saison, membres et participants confondus (`MemberNames.checked`), et ne
  peut pas être « À définir », « All » ni « Non attribué ».
- **Responsable choisi dans une liste : la personne du membre** (V67 : `planning_tasks.responsible_person_id`,
  `association_events.global_responsible_person_id`, `todo_items.responsible_person_id`,
  `admin_accounts.administrator_person_id`, `festival_admin_entries.administrator_person_id`) : l'écran envoie
  l'identité du membre choisi (`responsiblePersonId`, `globalResponsiblePersonId`, `administratorPersonId`) ;
  `member/ResponsiblePersons` vérifie que la personne est un membre (membre ou participant) de la saison de l'élément
  — celle de l'événement ; « À faire », Administratif et fête : celle d'aujourd'hui — (sinon 400) et rend **le nom de ce
  membre**, écrit dans la colonne du nom (le nom découle de l'identité, jamais l'inverse). Même identité que
  l'enregistrée : inchangé, sans vérification. Sans identité : nom seul, identité nulle — jamais rapproché d'un membre —,
  sauf le nom déjà enregistré renvoyé tel quel (un ancien onglet qui change le statut), qui garde l'identité. « À
  définir », « All », Jour J : identité nulle. **Toute nouvelle écriture d'un responsable passe par
  `ResponsiblePersons`** et écrit les deux colonnes ensemble ; une recopie (duplication d'un événement, d'une tâche ou
  d'un « À faire ») garde les deux ; un renommage garde l'identité, « À définir » la retire (`replaceResponsible`,
  retrait d'un participant), transfert et remplacement écrivent celle du nouveau responsable (`MemberAdminService.move`).
  Les réponses portent l'identité (`PlanningTaskDto`, entité `AssociationEvent`, `TodoItem`, `AdminEntryDto`,
  `FestivalAdminDto`). Historique : colonnes masquées dans le détail ; une ligne enregistrée avant V67 se restaure sans
  identité (`ChangeLogService.withResponsiblePerson`). Les logiques qui comparent encore des noms (« Mes tâches »,
  charge d'un membre, `InactiveMembers`, notifications) n'ont pas changé. Test : `member/ResponsiblePersonTests`.
- **Conversion unique des responsables d'avant V67** (`member/ResponsiblePersonConversion`, sur le modèle de
  `MemberLinkConversion`) : seule exception au « jamais par le nom » pour les responsables — une ligne sans identité
  dont le nom est **exactement** celui d'un **unique** membre de **la même saison** reçoit son identité. Une fois par
  ligne : passage noté dans `app_settings` (`responsible_persons_converted_at` et `…_converted_ids`, plus grands
  identifiants des tâches et des événements ; hors sauvegarde), puis seules les lignes écrites depuis sont regardées —
  `updated_at` pour « À faire », Administratif et fête ; pour tâches et événements, sans date, les lignes ajoutées depuis
  et celles dont l'identité ne va plus avec le nom (`MemberNames.same`) : la version précédente, après un retour
  arrière, change le nom sans l'identité, qui est retirée puis la ligne convertie. Rien n'est fait sur une base où aucun
  compte n'a ouvert l'application (`app_users` vide : `FirstStart` doit la retrouver telle que les migrations l'ont
  laissée ; les colonnes d'identité des tables d'exemple sont comparées par `MigrationData.SEEDS`). Après un import :
  seules les lignes d'un fichier d'avant V67 (sans la colonne) sont converties, et le passage est noté de nouveau.
- **Identité d'une personne** (`members.person_id`, V63) : la même d'une saison à l'autre ; valeur effective
  `COALESCE(person_id, id)` (une ligne d'avant V63 n'est jamais récrite), lue **uniquement** par
  `member/MemberIdentity` (`PERSON` en SQL, alias `m` ; `person(alias)` ; `personOf(Member)` en Java). Tout nouveau
  membre pose `person_id = id` (`PlanningService.createMember`, `MemberAdminService.replace`) ; la saison suivante
  recopie l'identité, `bureau` et `bureau_function` (`SeasonService.copyMembers`). Les routes du bureau ne lisent
  jamais `personId`, `bureau` ni `bureauFunction` dans la fiche reçue. Test : `member/PersonIdentityTests`.
- **Lien compte → membre** (`user_member_links.person_id`) : **aucun rapprochement par le nom** entre un compte et un
  membre. Le membre d'un compte est celui de la saison en cours (`SeasonService.resolve(null)`, catégorie `MEMBRE`)
  dont l'identité vaut `person_id`, pour un lien `admin_confirmed = TRUE` — lu **uniquement** par `MyTasksService`
  (`memberOf(username)`, `linkedMembers()` pour une lecture groupée) : Mes tâches, récapitulatif, notifications,
  images de profil, « Vue comme », signature des sondages, Administration › Comptes. Seul un administrateur l'écrit
  (`PUT /api/member-links/{username}` `{personId}`), avec `member_name` (lu par la version précédente) ; un renommage
  ou son annulation met `member_name` à jour **par `person_id`** (`PlanningService.updateMember`,
  `ChangeLogService.restoreMemberLink`). « Pas membre de l'association » (écarté des destinataires d'e-mails) =
  `member_name IS NULL AND person_id IS NULL`. Seule exception au « jamais par le nom » pour les liens (les responsables
  ont la leur, `ResponsiblePersonConversion`, plus bas) : `mytasks/MemberLinkConversion`,
  qui donne sa personne à un lien confirmé sans `person_id` dont `member_name` est exactement (égalité Java) le nom
  d'un unique membre de la saison en cours — **une fois par lien** : passage noté dans `app_settings`
  (`member_links_converted_at`, hors sauvegarde), puis seuls les liens écrits après lui (`updated_at`) sont regardés ;
  après un import, seuls les liens d'un fichier d'avant V63 (sans clé `person_id`). Un lien resté « à relier » n'est
  jamais relié plus tard à qui prendrait ce nom. Test : `mytasks/MemberLinkIdentityTests`.
- **Bureau porté par les membres** (`members.bureau`, `members.bureau_function`) : composition et fonction réglées par
  les administrateurs seuls (`PUT /api/admin/members/{id}/bureau` `{bureau, function}`, `MemberAdminService.setBureau`),
  dans toute saison modifiable ; un membre désactivé n'entre pas au bureau mais en sort ; sortir vide la fonction.
  L'annulation (Historique, « Annuler ») d'un changement de ces colonnes est réservée aux administrateurs
  (`ChangeLogService.changesBureauPost`, sur le modèle des seuils de présence). Le droit de modifier la comptabilité
  ne s'ouvre qu'au compte relié à la personne d'un membre du bureau de la saison (`AccountingEditorsController`,
  `MyTasksService.linkedMembers(seasonId)`) : plus aucun rapprochement par le nom ni l'adresse. Le Suivi lit
  `GET /api/members/bureau` (bureau, sans donnée de compte). Les anciennes fonctions des fiches adhérents ne sont
  qu'un rappel (`GET /api/admin/members/bureau-legacy`, réglage `bureau_legacy_dismissed`). Test :
  `member/MemberBureauTests`.
- **Le bureau ne retire plus un membre** : `DELETE /api/members/{id}` ne vaut que pour un participant ; la catégorie
  d'un membre ne redevient pas `BENEVOLE` ; `POST` / `PUT /api/members` ne lisent jamais `inactive` dans la fiche
  reçue. Ne pas rouvrir un de ces chemins : chacun viderait le planning d'un membre (`MemberRulesTests`).
- **Membre désactivé** (`members.inactive`, V50) : il garde tout, mais ne se désigne plus — `InactiveMembers.
  requireDesignable(saison, demandé, actuel)` est appelé partout où un responsable s'écrit (tâche, événement, « À
  faire » : `requireDesignableToday`) ; garder le responsable déjà en place n'est pas le désigner. Il n'entre dans
  aucun total des présences (`buildMemberMatrix`, `attendanceLines`), ses présences ne se modifient plus, la copie
  d'un événement ne lui confie rien et la saison suivante ne le recopie pas. **Toute nouvelle route qui écrit un
  responsable appelle `requireDesignable`**, toute nouvelle somme de présences écarte `inactive`.
- **Administration › Comptes, « Membres »** (`MemberAdminService`, `/api/admin/members`, administrateurs, lecture
  comprise) : `PUT /{id}/inactive`, `POST /{id}/transfer` `{toMemberId}`, `POST /{id}/replace` `{name}`,
  `DELETE /{id}` ; chaque écriture rend la liste à jour. Charge d'un membre = les lignes qui portent son nom : tâches
  de la saison faites ou non, événements, « À faire » **non faits** ; un champ qui cite deux noms n'est celui de
  personne. Transfert et remplacement : tout ou rien, une seule action de l'Historique, rien hors de la saison
  d'aujourd'hui ; une ligne ouverte par quelqu'un d'autre (verrou d'édition) arrête tout avant la première écriture
  (409). Refus : membre absent 404, saison terminée 409, le reste 400 avec message. Tests : `member/MemberAdminTests`
  (aides `MemberTestSupport` : `state()` compare membres, présences et responsables de toute la base).

## Image de profil montrée aux autres (`security/AvatarController`)

L'image choisie dans « Mon compte » (`app_users.avatar`, « data URL » de 300 000 caractères au plus) est visible de
tous les membres. Deux lectures : `GET /api/avatars`, annuaire **sans les images ni aucun nom** (identifiant,
version, `person` : personne reliée par un lien confirmé ; entrées du compte ouvert le plus récemment au plus
ancien), et `GET /api/avatars/{id}`, l'image, en cache privé d'un an (son adresse porte la version,
qui change avec l'image). L'identifiant ne dit pas le compte (empreinte tronquée). C'est aussi la **clé du compte**
(`AvatarController.keyOf(username)`, casse et espaces ignorés) : toute réponse qui nomme un compte la porte
(`CommentDto.createdByKey`, `ChangeEntryDto.avatarKey`, `ChatService.Person.key`, `Message.senderKey`,
`PollDto.createdByKey`, `CrLink.createdByKey`, `MessageDto.createdByKey` des messages du bureau, `TodoItem.createdByKey`,
commentaire de photo `authorKey`, `AccountLink.key`, `ownerKey` des entrées administratives), et une ligne de membre
porte `personId` (`MemberRowDto`), comme un adhérent relié par le bureau (`adherents.person_id`, V65,
`AdherentDto.personId`), le membre de « Mes tâches à venir » (`MyTasksDto.memberPersonId`) ou un responsable choisi dans une liste
(`responsiblePersonId`, `globalResponsiblePersonId`, `administratorPersonId`, V67) : la pastille retrouve
l'image par l'identifiant, pas par le nom affiché. **Jamais de rapprochement par le nom (ni par l'adresse) pour relier
une personne à un compte ou à une image** : une donnée qui ne porte qu'un nom garde ses initiales.
**Un auteur se garde par son compte, jamais par son nom seul** : une ligne qui garde son auteur enregistre son compte
(`created_by_username` = `current().username()`) à côté du nom affiché (`created_by`, qui ne sert qu'à l'affichage) —
commentaires, sondages, comptes rendus, messages du bureau, « À faire » (V66) — et sa réponse porte `createdByKey`,
jamais le compte lui-même ; toute nouvelle table qui garde un auteur fait de même dès sa création. Lignes d'avant V66 :
`history/AuthorAccountConversion` (à chaque démarrage et après un import, sur les lignes encore sans compte) retrouve
le compte dans l'Historique par la table et l'identifiant de la ligne, jamais par le nom, et seulement sans aucun
doute : une seule création, en premier, ni annulation (« Annulation : … ») ni import (« Import des données … »),
aucune suppression, et même `created_at` — sans `created_at` (« À faire ») : chaque action reprend l'état laissé par
la précédente, la dernière laisse l'état actuel, aucun import n'a changé le contenu. Sinon : initiales. Il ne touche
jamais `created_by`. Test : `history/AuthorAccountTests`. Un nouveau DTO qui nomme un compte ajoute sa clé (méthode `@JsonProperty(access = READ_ONLY)` d'un
record, comme `ChangeEntryDto.avatarKey`). Type renvoyé lu dans le contenu
(`photo/ImageSignature`), jamais dans l'en-tête enregistré ; un compte retiré (`hidden`) n'y figure pas. Ne jamais
mettre l'image dans un DTO : toute réponse qui nomme une personne en serait alourdie. Test : `security/AvatarDirectoryTests`.

## Fichiers servis au navigateur : compression et durée de garde (`config/SpaWebConfig`)

- **Compression** : `server.compression.enabled` (`application.yml` ; Tomcat, types et seuil par défaut de Spring
  Boot : HTML, CSS, JavaScript, JSON, texte ; 2 ko). Tomcat ne compresse pas une réponse qui porte un « ETag »
  fort : ne pas en ajouter aux fichiers statiques.
- **Durée de garde** : **seuls** les fichiers que la construction Angular nomme d'après leur contenu
  (`SpaWebConfig.FINGERPRINTED` : `main-`, `polyfills-`, `chunk-`, `styles-` suivis de huit caractères, à la racine)
  partent avec `Cache-Control: max-age=31536000, private, immutable`. L'en-tête est posé par leur gestionnaire, donc
  seulement sur un fichier trouvé : un nom que cette version ne connaît pas répond 404 **sans** durée de garde (après
  un retour arrière, l'appareil doit retrouver le fichier). Les autres fichiers gardent le « ne rien garder » de
  Spring Security — page d'entrée, fichiers sans empreinte (plusieurs sont récrits à l'identité de l'association) :
  c'est ce qui fait prendre une nouvelle version dès l'ouverture suivante. Ne pas donner de durée de garde à un
  fichier sans empreinte ; un nouveau préfixe de fichier à empreinte s'ajoute au motif et au test. Les réponses de
  l'API ne sont pas concernées : jamais gardées, sauf les images dont l'adresse porte une version (image de profil,
  photos), qui posent leur propre en-tête.
- Ces en-têtes se vérifient sur le **serveur réel** : `config/StaticFilesDeliveryTests` (`RANDOM_PORT`, session par
  `DevUiApplication.DevLogin`) — MockMvc ne passe pas par Tomcat, la compression ne s'y voit pas. La mémoire du
  serveur : `config/StaticFilesMemoryTests` (les deux gestionnaires en `resourceChain(false)`).

## Données sensibles

- Chiffrement : `crypto/PasswordCipher` (AES-256-GCM, valeurs `enc:v1:…`, clé `ORG_PASSWORD_KEY` ou Key Vault). Sans clé
  configurée, `encrypt` rend le texte en clair : vérifier `available()` quand le clair est inacceptable, ou employer
  `encryptRequired` (comptabilité), qui refuse d'écrire sans clé.
- HTML saisi (Notes, e-mail groupé) : toujours passer par `NoteHtmlSanitizer`. Liens saisis : `https://` uniquement.
- SQL : paramètres `?` ; ne concaténer que des constantes ou des nombres.
- Comptes : `app_users.username` est en minuscules ; `hidden = TRUE` = compte retiré.

## JSON et bibliothèques (Spring Boot 4, Jackson 3)

- Le JSON de l'API et de la sauvegarde est écrit par **Jackson 3** (`tools.jackson.databind.ObjectMapper`, `JsonNode`… ;
  seules les annotations restent dans `com.fasterxml.jackson.annotation`). Ne jamais importer
  `com.fasterxml.jackson.databind` : Jackson 2 n'est sur le chemin de classes que pour les bibliothèques Azure, le code
  compilerait mais ne recevrait pas le convertisseur réglé par Spring.
- Deux réglages gardent le format d'avant (ordre des champs, émojis en `\uD83D…`, `null` accepté pour un nombre) :
  `spring.jackson.use-jackson2-defaults` (`application.yml`) et `config/JsonConfig`. Ne pas les retirer : les réponses et
  le fichier de sauvegarde changeraient.
- Lire un arbre JSON venu de l'extérieur (sauvegarde importée, Microsoft Graph, Firebase, réglage en base) : passer par
  `config/JsonValues` (`text`, `asLong`, `asInt`, `asBoolean`…), jamais par `node.asText()` / `asLong()` directement —
  sous Jackson 3 ils lèvent une exception sur un type inattendu, là où l'application rend une valeur par défaut.
- Ne jamais rendre un `java.sql.Date` ou un `java.sql.Timestamp` brut dans une réponse : `LocalDate` / `LocalDateTime`.
- Connexion Microsoft : la demande d'autorisation porte une preuve PKCE (`code_challenge`, S256 : réglage par défaut de
  Spring Security 7) et l'échange du code envoie le `code_verifier` gardé dans la session, avec l'assertion signée par
  le certificat (`security/ProofKeyTests`) ; le client d'échange s'étend par `addParametersConverter`, jamais
  `setParametersConverter`, qui retirerait le `code_verifier`. Les redirections sont en adresse complète
  (`server.tomcat.servlet.use-relative-redirects: false`, vérifié sur serveur réel par `security/RedirectionsTests` —
  MockMvc, sans Tomcat, montre une adresse relative).
- Versions : tout vient de `spring-boot-starter-parent` (`backend/pom.xml`) sauf le pilote PostgreSQL, Apache POI et les
  bibliothèques Azure, écrits en dur. Après un changement de version : `mvn clean test-compile` (sans `clean`, rien
  n'est recompilé), suite complète, puis liste des dépendances et failles connues (`docs/demarrage-local.md`, « Mettre
  à jour les bibliothèques du serveur »).

## Tests (`src/test/java/asso/gestion/…`)

Modèle à reprendre (ex. `TodoTests`, `chat/ChatTests`) :

```java
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class MaFonctionTests {
    @Autowired private MockMvc mvc;
    private static RequestPostProcessor membre() { return user("membre").roles("MEMBRE"); }
    // bureau : roles("MEMBRE", "BUREAU") ; administrateur : + "ADMIN" et l'autorité Roles.ADMIN_ACCOUNT_AUTHORITY
    // écriture : mvc.perform(post("/api/…").with(membre()).with(csrf()).contentType(APPLICATION_JSON).content("{…}"))
}
```

- Chaque méthode de test démarre un contexte Spring : regrouper plusieurs vérifications par méthode (peu de méthodes,
  des scénarios complets).
- Toujours tester les **refus** : autre membre, bureau, administrateur, sans connexion (401), « Vue comme » (session
  `oidcLogin()` + `POST /api/me/view-as`, voir `SecurityAndHistoryTests`).
- Vérifier en base ce qui doit y être (ou ne pas y être) avec `JdbcTemplate` : valeur chiffrée, ligne d'historique…
- Le profil `test` (`src/test/resources/application-test.yml`) fournit une clé de chiffrement et une base H2 en mémoire.
  PostgreSQL : `ORG_TEST_DB_URL`, `ORG_TEST_DB_USER`, `ORG_TEST_DB_PASSWORD`.
- **Copie de travail aux sources redatés** (`rsync -a`, `git archive`, archive décompressée — tout ce qui garde une
  date ancienne) : lancer `mvn clean` d'abord, ou retirer `target/classes` et `target/test-classes`. Maven ne
  recompile qu'un source **plus récent** que sa classe : une classe compilée d'une autre version du source reste en
  place, et la suite juge alors un code qui n'est pas celui du dossier (vu : une mutation d'essai restée compilée,
  deux échecs sans cause dans les sources). `git checkout` et `git stash pop`, eux, redatent à l'instant : sans risque.
- Une base vierge par contexte Spring : base H2 en mémoire par contexte ; sur PostgreSQL, un schéma `test_…` par
  contexte, créé puis supprimé par `TestDatabaseIsolation` (`src/test/resources/META-INF/spring.factories`, sans effet
  sur H2 ni sur `DevUiApplication`). La suite doit être verte sur les deux bases ; sur PostgreSQL, base créée en
  `en_US.utf8` comme la production (`docs/demarrage-local.md`, « Tests automatisés »).
- Un test ne compare pas l'ordre d'un `ORDER BY` sur un texte accentué ou une colonne sans valeur : il diffère entre H2
  et PostgreSQL. Trier dans le test (Java), comparer sans ordre, ou trier sur une colonne sûre (`id`).
- `DevUiApplication` (sources de test) : lanceur local avec `/dev-login`, jamais livré.
