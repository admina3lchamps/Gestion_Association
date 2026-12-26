# Architecture et guide du développeur

*Documentation de Gestion Association — [retour au sommaire](../README.md#pour-aller-plus-loin).*

## Architecture Technique

- **Backend** : Java 25 / Spring Boot 4.2 (`Spring Web`, `Spring Data JPA`, `Spring Security` + `OAuth2 Client` (Entra ID), `Flyway`, `PostgreSQL` (H2 pour les tests automatisés et le lancement local, `scripts/dev/run-local.sh`), `Spring Boot Actuator`).
- **Frontend** : Angular 22 (Standalone Components, Signals/Zone, FR locale), TypeScript 6.0. Construction : Node.js 22.22.3, 24.15 ou 26 et plus récents (l'image `Dockerfile` emploie Node 26 LTS) et pnpm, à la version du champ `packageManager` de `frontend/package.json`. Navigateurs pris en charge : Chrome, Edge et Firefox 119 ou plus récents, Safari 17 ou plus récent (sur Android, le composant « WebView » du système, mis à jour par le Play Store).
- **Hébergement Azure** :
  - `Dockerfile` multi-stage assemblant le frontend Angular et le backend Spring Boot dans un conteneur unique sur le port `8080` ; Java y est lancé avec `-XX:MaxRAMPercentage=60` (60 % de la mémoire du conteneur, 1 Gio sur Azure).
  - Infrastructure as Code **Bicep** dans `infra/` (`main.bicep`, `resources.bicep`, `postgres-admin.bicep`, `dev-app.bicep` pour l'environnement de développement, `dev-only.bicep` pour ne provisionner que lui) déployant **Azure Container Apps**, **Azure Container Registry**, **Azure Database for PostgreSQL Flexible Server** (Burstable B1ms, PostgreSQL 16, sauvegardes 14 jours), **Azure Log Analytics** et **Azure Key Vault**.
  - **Aucun mot de passe de base de données** : PostgreSQL n'accepte que l'authentification Microsoft Entra ID ; l'application s'y connecte avec son **identité managée** (plugin `azure-identity-extensions`), qui sert aussi à tirer l'image depuis le registre.
  - Prêt pour déploiement en une commande avec `azd up` (`azure.yaml`).

- **Sécurité** :
  - en-tête *Content-Security-Policy* : seuls les scripts de l'application s'exécutent, aucun script n'est écrit dans la page (`frontend/public/boot.js`) et l'application ne peut pas être affichée dans un cadre ;
  - CSRF par cookie ;
  - déconnexion en POST ;
  - Actuator limité à `health` et `info` ;
  - conteneur exécuté sans droits root.

---

## Guide du développeur

Cette partie aide à prendre en main le code.

### Organisation du code

| Dossier | Contenu |
|---|---|
| `backend/src/main/java/asso/gestion/` | Backend Spring Boot (paquet racine `asso.gestion`, classe de démarrage `GestionAssociationApplication`, propriétés `asso.*` d'`application.yml`), un paquet par fonctionnalité. La plupart des paquets ont un `package-info.java` qui explique leur rôle (sauf `gym/`, `note/`, `notification/`, `poll/` et `stock/`, décrits dans l'en-tête de leurs classes). |
| ↳ `security/` | Connexion Microsoft 365 (Entra ID, certificat, preuve PKCE), rôles, règles d'accès (`SecurityConfig` : l'**ordre des règles compte**), mode lecture seule, « vue comme » |
| ↳ `controller/`, `service/`, `model/`, `repository/`, `dto/` | Planning, événements, tâches, membres et présences : cœur de l'application |
| ↳ `admin/`, `todo/`, `cr/`, `message/`, `comment/`, `lock/` | Onglets Administratif, À faire, CR ; messages ; commentaires ; verrous d'édition |
| ↳ `adherent/`, `gym/`, `stock/`, `poll/`, `note/`, `chat/`, `mytasks/`, `notification/` | Adhérents, Gym, Stocks, Sondages, Notes, messagerie instantanée, « Mes tâches » et liens entre comptes et membres, notifications de l'application Android |
| ↳ `member/` | Membres d'une saison : identité de la personne d'une saison à l'autre, `COALESCE(person_id, id)` (`MemberIdentity`), nom tel qu'il se compare (`MemberNames`), membre désactivé qui ne se désigne plus (`InactiveMembers`), responsable choisi dans une liste — tâche, événement, « À faire », référent de l'Administratif — enregistré avec la personne du membre (`ResponsiblePersons`) et conversion unique des responsables d'avant cette identité (`ResponsiblePersonConversion`, au démarrage et après l'import d'une sauvegarde), et ce qu'un administrateur fait d'un membre qui part — désactiver, transférer ce dont il a la charge, remplacer, supprimer —, et le poste au bureau de chacun avec le rappel des anciennes fonctions des fiches adhérents (`MemberAdminService`, `/api/admin/members`) ; composition du bureau lue par le Suivi (`BureauTeamController`, `/api/members/bureau`) |
| ↳ `history/` | Historique, annulation et retour à date (`ChangeLogService` : aperçu, contrôle de l'état et restauration transactionnelle ; `change_restore_links`, V72, rétablit les possibilités d'annulation du groupe). Compte de l'auteur retrouvé par identifiant (`AuthorAccountConversion`). Purge manuelle (`PrivacyPurgeService`, `GET` puis `POST /api/admin/privacy-purge`) : vérification de l'aperçu par fiche, effacement des champs de la fiche et de ses versions avant/après sous le verrou de l'Historique (`untracked`), simple mention non annulable. |
| ↳ `safety/` | `HistoryWriteGuard` applique les plafonds avant validation de l'écriture et notification ; `ActivityMonitor` compte les actions par compte et alerte les administrateurs. Refus des écritures d'une rubrique masquée. |
| ↳ `signin/` | Connexions échouées (`/api/admin/sign-in-failures`, table `sign_in_failure`, V74) : enregistrement regroupé et borné (`SignInFailureLog`, appelé par `security/LoginFailureHandler` et `LoginSuccessHandler`), adresse vue par le serveur (`ClientAddress`), pays estimé sur place (`CountryLookup`, `geo/pays-ip.gz`), nom DNS cherché après la réponse (`HostNames`), alerte (`SignInAlert`), lecture, effacement et classeur Excel (`SignInFailureService`, `SignInFailureWorkbook`) |
| ↳ `mail/` | E-mails : récapitulatif, e-mail du bureau, rapport hebdomadaire (Microsoft Graph) |
| ↳ `sharepoint/` | Documents SharePoint (au nom de l'utilisateur connecté) ; `GraphFiles` : fichiers désignés par leur identifiant (galerie photos) |
| ↳ `photo/` | Galerie photos : index, commentaires, réactions, relecture ; stockage `PhotoStore` (SharePoint, ou mémoire pour les tests et le local) |
| ↳ `accounting/` | Comptabilité du bureau : comptes, natures, exercices d'une assemblée générale à l'autre, écritures, remises de chèques, comptabilités à part — chaque route dit laquelle elle vise, `?bookId=`, absent : la principale — (`AccountingService`), rattachements ajoutés et soldes suivis (`AccountingScopeService`), modes de paiement ajoutés (`AccountingModeService`), réunion d'une comptabilité à part avec la principale (`AccountingMergeService`), prévision saisonnière des salaires Gym — taux datés par activité (`AccountingForecastService`), justificatifs (`AccountingReceiptService` ; types, limites et stockage communs : paquet `attachment/` ; stockage `ReceiptStore` : SharePoint au nom de l'application, ou mémoire pour les tests et le local), classeurs Excel d'un exercice et de toutes les comptabilités (`AccountingExportService`, présentation commune : `WorkbookLook`), dépôt hebdomadaire du classeur complet dans SharePoint pour les administrateurs (`WeeklyExportService`, `WeeklyExportScheduler` ; routes `/api/backup/accounting-export` ; dossier `ExportArchive` : SharePoint au nom de l'application, ou mémoire pour les tests et le local), règles de l'annulation par son auteur (`AccountingUndoRule`) |
| ↳ `attachment/` | Pièces jointes, commun aux justificatifs de la comptabilité et aux fichiers des tâches : types acceptés reconnus par le contenu — photos, PDF, documents Word, Excel, PowerPoint, OpenDocument, texte (`AttachmentType`) —, limites (10 Mo, 5 par élément) et dépôt dans le stockage `ReceiptStore`, un dossier par sorte de pièce jointe, fichier retiré si son index n'est pas écrit (`AttachmentFiles`) ; pièces jointes d'une tâche (`TaskAttachmentService`, routes `/api/tasks/{id}/attachments`, table `task_attachments`) |
| ↳ `favorite/` | Favoris personnels (étoile de huit types d'éléments) et lignes du bloc « Favoris » de l'Accueil : `/api/me/favorites`, table `favorites` |
| ↳ `crypto/` | Chiffrement des mots de passe (AES-GCM, clé dans Key Vault) |
| ↳ `setup/` | Premier démarrage sur une base : marqueur « déjà mise en service », retrait des données de démonstration d'une base neuve (`ORG_START_EMPTY=true`) |
| ↳ `settings/`, `backup/`, `config/` | Paramètres généraux, sauvegarde / restauration, configuration web |
| `backend/src/main/resources/db/migration/` | Migrations Flyway `V1`… : **ne jamais modifier une migration déjà déployée**, en ajouter une nouvelle (`V<n+1>__…sql`, `n` étant le numéro de la dernière migration du dossier) |
| `backend/src/main/resources/static/` | Frontend **compilé** : ne pas modifier à la main, il est régénéré (voir ci-dessous) |
| `frontend/src/app/` | Frontend Angular |
| ↳ `app.component.ts/.html` | Coquille de l'application : barre latérale, barre supérieure, page de la rubrique affichée, barre du bas et bouton flottant sur smartphone, emplacement des fenêtres, démarrage, chargement des données de l'écran affiché, bouton « retour » et glissements sur smartphone (voir l'en-tête du fichier) |
| ↳ `app.component.css`, `redesign.css` | Styles de **toute** l'application : composants d'origine, puis coquille et composants de la refonte (encapsulation désactivée : ils s'appliquent aussi aux composants des dossiers `tabs/`, `dialogs/`, `shell/`, `pages/`). Les couleurs (jetons, thème sombre) sont dans `frontend/src/styles.css` |
| ↳ `tabs/` | Le contenu des sous-rubriques : Planning en liste, chronologie et tableau (`planning-tab`, `planning-timeline`, `planning-board`), `upcoming-tab`, `todo-tab`, `members-tab` (Présences), `stocks-tab`, `cr-tab`, `admin-tab`, `notes-tab`, `polls-tab`, `photos-tab`, `events-tab`, `adherents-tab`, `gym-tab`, `accounting-tab` (Comptabilité, chargée à la demande), `history-tab`, plus la barre d'outils et les filtres du Planning (`planning-toolbar`, `task-filters`) et la case « Mes tâches » (`only-mine`) |
| ↳ `dialogs/` | Les fenêtres : fiche détaillée (`detail-dialog`), fiche d'un adhérent, nouvelle tâche / événement / entrée / membre / compte rendu, catégories de l'Administratif, « Mes tâches », message du bureau, Mon compte, À propos, comptes et membres, sondage (`poll-edit-dialog`), partage dans la messagerie (`chat-share-dialog`), galerie photos (`photo-viewer`, `photo-upload-dialog`, `photo-editor`, `photo-collage`) |
| ↳ `shell/` | Réglages affichés dans Administration et Paramètres (`settings-menu`, rubriques choisies par `[embed]`), Administration › Sécurité (`sign-in-failures`, chargé à la demande : connexions échouées), Administration › Comptes et bureau (`members-admin`, chargé à la demande : membres de la saison affichée, comptes reliés, postes et droits comptables), export planifié de la comptabilité dans Administration › Sauvegarde (`accounting-export`, chargé à la demande) et recherche globale (`command-palette`) |
| ↳ `pages/` | Accueil, Documents, Messagerie (`chat-page`), Messages, vues d'ensemble du bureau et de l'administration |
| ↳ `services/` | L'état partagé et la logique, un service par sujet (voir le tableau ci-dessous) ; `planning-api.service.ts` : tous les appels au backend (`/api/...`) |
| ↳ `components/` | Composants réutilisables : listes à choix multiple, dates, couleurs, commentaires, image du compte, documents SharePoint, e-mail du bureau, icônes, lignes à ordonner par leur poignée (`row-sort.directive.ts`) |
| ↳ `models/planning.models.ts` | Types des données échangées avec le backend |
| ↳ `utils/` | Fonctions simples réutilisables (dates, textes, fichiers, photos, CSV, accessibilité : `a11y.ts` ; glisser à pointeur — souris, doigt après un appui long — : `pointer-drag.ts` ; disposition et taille des blocs de l'Accueil : `home-layout.ts` ; fonctions au bureau proposées et leur ordre : `bureau.ts` ; filtre « Administrateur » des deux écrans Administratif : `administrator-filter.ts`) |
| `frontend/public/` | Fichiers servis tels quels : logo, icônes, manifeste de l'application installable, `sw.js`, `boot.js`, `installation.js` (vide : [Fichiers propres à l'installation](installation.md#fichiers-propres-à-linstallation)) |
| `infra/`, `scripts/azure/` | Infrastructure Azure (Bicep) et scripts de déploiement |
| `scripts/installation.sh` | Liste fermée des fichiers propres à l'installation, pose et retrait ([Fichiers propres à l'installation](installation.md#fichiers-propres-à-linstallation)) |

### Frontend : composants et services

Les composants affichent ; l'état et les appels au serveur sont dans des services Angular (`frontend/src/app/services/`),
injectés dans les composants sous un nom court utilisé directement dans les modèles HTML (ex. `state.isBureau`,
`tasks.filteredEventGroups`, `detail.openTaskDetail(task)`).

| Service (nom dans les modèles) | Rôle |
|---|---|
| `AppStateService` (`state`) | Utilisateur connecté et droits (`isAdmin`, `isBureau`, `canEditSeason`…), paramètres communs, onglet affiché, saisons, données de la saison (`dashboard`, relu par `loadDashboard()` après chaque modification), verrous d'édition (`lockedBy`), messages temporaires (`showToast`) et erreurs (`onWriteError` pour une écriture, `onReadError` pour une lecture) |
| `AppearanceService` (`appearance`) | Smartphone ou ordinateur (`isMobile`), thème clair / sombre / auto, densité, taille du texte |
| `NavService` (`nav`) | Rubriques et sous-rubriques (droits, rubriques masquées), adresse `#/rubrique/sous-rubrique` ; libellés choisis par les administrateurs, menu où chaque onglet est affiché (`nav.menu`, distinct de sa rubrique d'origine `nav.page`) ; `goTab()` ouvre l'écran d'un ancien identifiant d'onglet |
| `NotificationsService` (`notifications`) | Contenu de la cloche, calculé à partir des données chargées |
| `UndoService` (`undo`) | Flèche « Annuler » : `GET /api/my-changes/last` pour savoir si elle s'affiche, `GET /api/my-changes/recent` à l'ouverture pour les dix dernières actions personnelles encore annulables, `POST /api/my-changes/{id}/undo` après confirmation du choix. |
| `TasksService` (`tasks`), `TodosService` (`todos`) | Vues du Planning, À venir et À faire : filtres, liste et tableau partagé (`PlanningBoardComponent`), modifications directes. Pour « À faire », `done` reste prioritaire sur `in_progress` (V71) ; la liste et le tableau utilisent les mêmes statuts. |
| `NavService`, `ModulePageComponent` | Avant la construction, `frontend/prepare-modules.mjs` lit `frontend/modules.conf` et génère dans `.angular/modules.ts` les imports des écrans, fenêtres et services retenus. `frontend/src/modules.ts` expose les chargeurs et les injections facultatives. Les menus, liens et l'aide ne proposent que les écrans disponibles ; les libellés des autres données restent connus pour les sauvegardes. |
| `EventsService`, `AdminAccountsService`, `MembersService`, `TodosService`, `AdherentsService`, `CrService`, `NotesService`, `StocksService`, `PollsService`, `GymService`, `PhotosService`, `ChangeHistoryService` | Un service par écran : Événements, Administratif, Présences, À faire, Adhérents, CR (et compte rendu épinglé : fenêtre `dialogs/pin-cr-dialog`, bandeau de l'Accueil `pages/home-pinned-cr`), Notes, Stocks (catégories, lieux et unités), Sondages, Gym, Photos, Historique |
| `FestivalTabComponent`, `FestivalStocksService` / `FestivalStocksTabComponent`, `FestivalAdminService` / `FestivalAdminTabComponent` | Rubrique « Fête patronale », chargée à la demande (`@defer`) : Participants par saison (listes d'associations et de rôles), copies des écrans Stocks et Administratif branchées sur les routes `/api/festival/stocks` et `/api/festival/administrative` (fiche, catégories et verrou `festival_admin` propres) |
| `FavoritesService` (`favorites`) | Favoris personnels : étoiles (`has`, `toggle`, composant `<app-favorite-star>`) et lignes du bloc « Favoris » de l'Accueil (`pages/home-favorites`) |
| `AndroidNotificationsService`, `DeepLinkService` | Notifications de l'application Android (Paramètres › Notifications) ; liens directs `/?ouvrir=…` des e-mails et des notifications |
| ↳ `AdminAccountsService` (`admin`) : catégories | Sous-onglets de l'Administratif (`categories`, `selectedCategoryId` ; `sortedAdminAccounts` est déjà filtré par la catégorie affichée, flèches de la fiche comprises) et fenêtre « Catégories » du bureau (`AdminCategoriesDialogComponent`, posée dans l'onglet). API : `GET /api/admin-categories` (membres), `POST`, `PUT /{id}` (`name`, `displayOrder` = nouvelle position), `DELETE /{id}` (catégorie vide) : bureau ; côté serveur `admin/AdminCategoryService` |
| `AccountingService` (`acc`) | Comptabilité du bureau (`tabs/accounting-tab`, chargés ensemble à la demande : la coquille n'y fait pas référence) : écran d'un exercice de la comptabilité affichée (`bookId`, `selectBook` ; la principale, ou une comptabilité à part) renvoyé par chaque appel, filtres du Journal, fenêtres (écriture et justificatifs, comptes, natures, rattachements, modes de paiement, remise, exercice, comptabilités, réunion avec la principale, modification de plusieurs écritures), sélection de plusieurs écritures du Journal (`selecting`, `picked`), taux datés et prévision saisonnière par activité Gym (`gymForecastOpen`), montants saisis à la française (`utils/french-amount.ts`), enregistrements un à un dans l'ordre demandé |
| `ChatService` (`chat`) | Messagerie instantanée : conversations, fil affiché, envoi, pièces jointes, non lus, relève régulière (page `pages/chat-page.component` chargée à la demande) |
| `ItemLinksService` (`links`) | Types disponibles et ouverture des fiches depuis les favoris et la messagerie. Le sélecteur de liens lit les libellés par type et saison via `GET /api/chat/links/{target}` ; le même appel avec `id` retrouve la saison de l’élément reçu. |
| `MessagesService` (`messages`), `MyTasksService` (`myTasks`) | Messages du bureau (fenêtre à l'ouverture, message épinglé de l'Accueil — bandeau `pages/home-pinned` —, page Messages : `pages/messages-page`) ; « Mes tâches » |
| `WelcomeService` (`welcome`) | Message d'accueil de l'Accueil : texte (`state.org.welcome`) et mémoire de la vague des lettres (jouée une fois par ouverture ; titre `pages/home-welcome.component` : animation en CSS — montée, fondu bleuté ; simple fondu quand les animations sont réduites, `utils/motion.ts` —, lancée quand les fenêtres d'ouverture sont décidées — `myTasks.startupDecided` — et fermées ; place du texte réservée, texte complet pour les lecteurs d'écran) |
| `DetailService` (`detail`) | Fiche détaillée d'une ligne : copie modifiable, verrou d'édition, flèches ‹ › et glissement, enregistrement |
| `TaskAttachmentsService` (`files`, `taskFiles`) | Pièces jointes de la tâche ouverte dans la fiche (`components/task-attachments`) : liste, envoi un fichier après l'autre (photo réduite d'abord), retrait, photo affichée en grand dans `dialogs/attachment-viewer-dialog` — posée par la coquille au-dessus de la fiche —, PDF et documents enregistrés sur l'appareil |

Les composants des onglets et des fenêtres sont posés **sur l'élément d'origine** grâce à un sélecteur d'attribut
(ex. `<section class="panel" app-planning-tab>`, `<div class="modal-backdrop" app-detail-dialog>`) : la structure HTML
reste la même, ce qui compte pour les styles et pour le bouton « retour » du téléphone (qui ferme le dernier
`.modal-backdrop` ouvert). Quelques événements des services (`dashboardApplied`, `seasonSelected`, `locksReleased`…)
évitent les dépendances circulaires : voir l'en-tête de `app-state.service.ts`.

### Ajouter une fonctionnalité (exemple : un nouveau champ sur une tâche)

1. **Base de données** : ajoutez une migration `backend/src/main/resources/db/migration/V<n+1>__ma_modif.sql` (numéro qui suit celui de la dernière migration du dossier).
2. **Backend** :
   - le champ dans l'entité (`model/`) et le DTO (`dto/`) ;
   - la logique dans le service ;
   - les droits dans `SecurityConfig` si c'est un nouvel endpoint ;
   - un test dans `backend/src/test/java/...`.
3. **Frontend** :
   - le champ dans `models/planning.models.ts` ;
   - l'appel dans `planning-api.service.ts` si besoin ;
   - l'affichage dans le modèle HTML du composant concerné (`tabs/…-tab.component.html` ou `dialogs/…-dialog.component.html`) ;
   - le code dans le service de l'onglet (`services/…service.ts`) ou dans le composant s'il ne concerne que l'affichage.
4. **Vérifier** :
   - `cd backend && mvn test` (tous les tests doivent passer) ;
   - `cd frontend && pnpm run build` ;
   - copiez le frontend compilé dans le backend :
     ```bash
     rm -rf backend/src/main/resources/static/*
     cp -r frontend/dist/gestion-association-frontend/browser/* backend/src/main/resources/static/ && cp frontend/dist/gestion-association-frontend/3rdpartylicenses.txt backend/src/main/resources/static/
     ```
   - essayez l'interface en local (voir [Essayer l'interface sans inscription Entra ID](demarrage-local.md#essayer-linterface-sans-inscription-entra-id-développement-uniquement)) sur ordinateur et en vue smartphone (outils de développement du navigateur).
5. **Déployer** : `./scripts/azure/deploy.sh`, puis commitez le fichier `VERSION` mis à jour. Si l'environnement de développement est activé : `./scripts/azure/deploy.sh --dev`, essai, puis `./scripts/azure/deploy.sh --promote`. Une migration doit laisser fonctionner la version précédente ([Revenir à la version précédente](deploiement-azure.md#revenir-à-la-version-précédente)).

### Skills pour les assistants de programmation

Le dossier `.github/skills/` contient des « skills » (fichiers `SKILL.md`) lus par GitHub Copilot CLI et les assistants
compatibles : ils résument ce qu'il faut savoir avant de modifier ce dépôt. À tenir à jour quand une convention change.
Les consignes générales données à ces assistants sont dans [`.github/copilot-instructions.md`](../.github/copilot-instructions.md) :
écrire en français, suivre le skill `app-fonctionnalite`, ne nommer aucune association dans un fichier suivi (hors la
ligne « Application développée par … » du README), ne jamais lire un fichier secret (`.env`, `.env.azure`, `.config/`,
`google-services.json`), ne jamais déployer, commiter en local sans jamais pousser sur GitHub, reconstruire les APK
quand une demande touche `android/`. Une association y ajoute les siennes, sans rien modifier dans le dépôt, dans le
fichier facultatif `.config/gestion-association/LISEZMOI.md`
(voir [Fichiers propres à l'installation](installation.md#fichiers-propres-à-linstallation)).

| Skill | Contenu |
|---|---|
| `app-fonctionnalite` | Déroulé d'une demande de bout en bout et règles impératives (migrations, secrets, déploiement) |
| `app-backend` | Migrations Flyway, règles d'accès, Historique, sauvegarde, notifications, réglages, tests |
| `app-frontend` | Navigation, coquille, fenêtres et retour du téléphone, styles, accessibilité, pièges connus |
| `app-verification-ui` | Serveur local isolé, scénario Puppeteer (modèle `verifier.mjs`), axe-core, codes de refus observés |
| `app-android` | Application Android : ce qu'elle attend de la page web, construction de l'APK |
| `app-securite` | Points à contrôler lors d'une revue de sécurité : droits, « Vue comme », contenus saisis, confidentialité, abus par un compte légitime |

### Règles à respecter

- **Droits** : toute route `/api/...` qui modifie des données doit être protégée dans `SecurityConfig` (ou vérifiée dans le service, comme l'Administratif pour le propriétaire d'une entrée). Le mode lecture seule (`ReadOnlyModeFilter`) bloque les modifications des non-administrateurs.
- **Migrations** : une migration existante ne se modifie jamais ; une nouvelle migration **ne fait qu'ajouter** (table, colonne facultative ou avec valeur par défaut, index), pour que la version précédente de l'application fonctionne encore sur la base migrée ([Revenir à la version précédente](deploiement-azure.md#revenir-à-la-version-précédente), règle des migrations). Ce qui retire, renomme ou transforme se fait en deux versions.
- **Aucune association dans les fichiers suivis** : ni nom, ni domaine, ni adresse, ni identifiant, ni donnée réelle, dans le code, les tests, la documentation ou un message de commit (exemples : `association.example`). Seule exception : la ligne du `README.md` qui dit par quelle association l'application a été développée (« Application développée par … ») — son nom seul (ni sigle, ni domaine, ni adresse, ni identifiant), qui n'apparaît nulle part ailleurs, pas même dans un message de commit. Ce qui est propre à une installation est un réglage `ORG_…` ou un fichier ignoré par git ([Installer l'application pour votre association](installation.md#installer-lapplication-pour-votre-association), « Où vit la configuration de votre association »).
- **Textes** : l'interface est en français. Les messages d'erreur renvoyés par le backend (`{"message": "..."}`) sont affichés tels quels.
- **Sécurité** :
  - jamais de `innerHTML` avec une donnée saisie par un utilisateur ;
  - jamais de script écrit directement dans `index.html` (bloqué par la CSP) ;
  - en SQL, toujours des paramètres `?`, jamais de concaténation de texte saisi.
- **Smartphone** : l'interface s'adapte sous 768 px de large (`@media (max-width: 768px)`). Dans `app.component.css` puis `redesign.css` (chargé en second), l'ordre des règles compte, car la dernière règle l'emporte ; ces deux fichiers s'appliquent à toute l'application (y compris `tabs/`, `dialogs/`, `shell/`). Les nouveaux styles s'ajoutent à la fin de `redesign.css`, avec les jetons de couleur de `styles.css`.
