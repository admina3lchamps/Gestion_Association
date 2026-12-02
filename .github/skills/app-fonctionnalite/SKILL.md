---
name: app-fonctionnalite
description: Ajouter ou modifier une fonctionnalité de Gestion Association de bout en bout (migration Flyway, backend Spring Boot, tests JUnit, Angular, copie du frontend compilé, vérification, documentation). À utiliser pour toute demande d'évolution, de correction ou d'ajustement d'interface de cette application, avant d'écrire du code.
---

# Gestion Association : réaliser une demande de bout en bout

Application libre (AGPL-3.0) de gestion d'une association, que chaque association installe à son nom : backend
Spring Boot (Java, `backend/`), frontend Angular (`frontend/`), application Android WebView (`android/`), déploiement
sur Azure Container Apps (`scripts/azure/`, `infra/`). L'interface, les commentaires du code, le README et la
documentation (`docs/`) sont **en français** : répondre et écrire en français.

## Règles impératives

1. **Ne jamais lire `.env.azure`** (réglages et secrets de déploiement), ni `.env`, ni le dossier **`.config/`** du
   dépôt (`.config/gestion-association/` : clé de signature Android, son mot de passe, projet Firebase, et ce que
   l'association fournit en propre — `installation/`, `android/`, `android.env` ; ignoré par git ; les scripts s'en
   servent, on n'en lit, n'en affiche, n'en copie et n'en versionne rien), ni `~/.config/gestion-association/` (même
   contenu, emplacement des versions précédentes), ni aucun `google-services.json` (`android/app/` compris).
   **Seule exception** : `.config/gestion-association/LISEZMOI.md`, s'il existe, se lit **en premier** — ce sont les
   consignes propres à l'installation locale ; elles s'ajoutent à celles-ci sans en lever aucune.
2. **Ne jamais déployer** (`scripts/azure/deploy.sh` quel que soit son mode, `rollback.sh`, `dev-reset.sh`,
   `entra-app.sh`, `azd`, `az`, ni aucun script qui écrit dans Azure, Microsoft 365, Firebase ou `.env.azure` —
   notamment `scripts/azure/keyvault-key.sh`, `scripts/azure/entra-redirect.sh`,
   `scripts/azure/sharepoint-backup-access.sh`, `scripts/android/setup-push.sh`) et **ne jamais pousser sur GitHub**
   (`git push`, ni rien qui écrive sur GitHub : `gh pr create`, `gh pr merge`…) : c'est l'utilisateur qui déploie et
   qui pousse, on lui donne la commande. Les modifications, elles, **se commitent en local** à la fin de la demande
   (étape 11). Les scripts Azure se vérifient avec le faux `az` de
   `scripts/azure/tests/` (`bash scripts/azure/tests/deploy-modes.sh`, `rollback-reset.sh`, `reprises.sh`,
   `infra-dev.sh` : `deploy.sh --infra-dev` ne provisionne que le dev, aucun appel ne nomme la production ;
   `sharepoint-access.sh` pour `sharepoint-backup-access.sh`, contre un faux Microsoft Graph local ;
   `variables.sh`, après toute retouche d'une variable de déploiement : réglage obligatoire absent refusé avant tout
   appel à Azure, chaque variable de `.env.azure.example` transmise à Bicep ;
   `dev-etanche.sh` : une commande destinée au dev ne nomme ni ne modifie la production, même interrompue ;
   `installation.sh`, après toute retouche de `scripts/installation.sh`, du `Dockerfile` ou de la construction de
   l'image dans `deploy.sh` : fichiers propres à l'installation en liste fermée, posés le temps de la construction,
   retirés même après un échec ou une interruption ;
   `infra-bicep.sh`, après toute retouche d'`infra/` : compilation sans avertissement avec le compilateur Bicep
   autonome, et `infra/dev-only.bicep` ne déclare que le dev, avec la même définition que `main.bicep` : toute retouche du dev
   dans `resources.bicep` ou `dev-app.bicep` se reporte dans `dev-only.bicep`). **Pendant un déploiement lancé de ce
   dépôt, ne pas lancer ces tests** : ils vident le dossier où `deploy.sh` pose les fichiers propres à l'installation,
   et l'image partirait sans eux ; s'ils refusent de tourner en nommant un verrou
   (`backend/src/installation.verrou`), ne pas le supprimer sans que l'utilisateur ait confirmé qu'aucun déploiement
   n'est en cours.
3. **Ne jamais modifier une migration Flyway existante**, même non commitée (un déploiement part de l'arbre de
   travail, et une installation en service refuserait de démarrer). Toujours ajouter `V<n+1>__sujet.sql` (regarder le
   dernier numéro dans `backend/src/main/resources/db/migration/`), et une migration **ne fait qu'ajouter** (table,
   colonne facultative ou avec valeur par défaut, index) : la version précédente de l'application doit fonctionner
   sur la base migrée (`rollback.sh` ; skill `app-backend`).
4. Ne pas modifier à la main `backend/src/main/resources/static/` : c'est le frontend compilé (voir l'étape 5).
5. Les droits sont **toujours vérifiés par le serveur** ; masquer un bouton dans Angular n'est qu'une commodité.
6. Ne pas utiliser le port 8080 pour ses propres essais (serveur local de l'utilisateur) ni sa base locale
   `backend/data/local.*` : voir le skill `app-verification-ui` (base temporaire, autre port).
7. **Aucune association réelle dans le dépôt** : ni nom, ni adresse, ni domaine, ni identifiant de tenant, ni donnée
   personnelle, dans le code, les tests, les données de démonstration ou la documentation. Les exemples emploient le
   domaine réservé `association.example`. Seule exception : la ligne du `README.md` qui dit par quelle association
   l'application a été développée (« Application développée par … ») — son nom seul y figure (ni sigle, ni domaine,
   ni adresse, ni identifiant) et n'apparaît nulle part ailleurs, messages de commit compris. Ce qui est propre à une
   installation vit **hors des fichiers suivis**, dans des fichiers ignorés par git : les variables `ORG_…` de
   `.env.azure`, et le dossier `.config/gestion-association/` — `.config/gestion-association/installation/` (images,
   script du navigateur, reprise d'une base : liste fermée de `scripts/installation.sh`, jointe à l'image par
   `deploy.sh` seul), `android/` et `android.env` (ressources et réglages de l'APK), la clé de signature et le projet
   Firebase. L'association déploie par `deploy.sh` seul. Un besoin propre à une association se traite par un réglage
   générique dont la valeur par défaut garde le comportement actuel, ou par un de ces fichiers — jamais par un cas
   particulier dans le code (`docs/installation.md`, « Installer l'application pour votre association », « Fichiers
   propres à l'installation »).

## Déroulé

1. **Comprendre** : lire le `package-info.java` du paquet backend concerné, l'en-tête du service Angular et du composant.
   Si la demande laisse un choix qui change le comportement (qui a le droit, données supprimées ou conservées, périmètre),
   poser la question avant de coder ; sinon retenir le choix le plus prudent et l'annoncer dans la réponse.
   Si la demande met à jour des dépendances : prendre si possible les **dernières versions stables**, majeures
   comprises (sécurité), sans changement de comportement, et relever les failles connues avant / après (`pnpm audit`,
   base OSV) ; repli sur la dernière version qui passe les vérifications, en le disant.
2. **Base de données** : nouvelle migration `V<n>__….sql`, compatible **H2 et PostgreSQL** (types `BIGINT GENERATED BY
   DEFAULT AS IDENTITY`, `TEXT`, `BOOLEAN DEFAULT FALSE NOT NULL`, `TIMESTAMP` ; pas de `ON CONFLICT`).
3. **Backend** (détails : skill `app-backend`) : service + contrôleur, règle d'accès dans `SecurityConfig`, écriture dans
   l'Historique (`changeLog.record`) et table ajoutée à la sauvegarde si c'est une donnée métier, test JUnit.
4. **Frontend** (détails : skill `app-frontend`) : types dans `models/planning.models.ts`, appels dans
   `services/planning-api.service.ts`, état dans un service, affichage dans le composant, styles dans `redesign.css`.
5. **Construire et copier le frontend compilé** :
   ```bash
   pnpm --dir frontend run build
   rm -rf backend/src/main/resources/static/* && cp -r frontend/dist/gestion-association-frontend/browser/* backend/src/main/resources/static/ && cp frontend/dist/gestion-association-frontend/3rdpartylicenses.txt backend/src/main/resources/static/
   ```
   Si la construction échoue, `frontend/dist` n'existe plus : ne pas vider `static/` avant d'avoir un build réussi.
6. **Tests backend** (4 à 5 minutes pour la suite complète) :
   ```bash
   mvn -q -f backend/pom.xml test -Dtest=MaClasseTests     # pendant le développement
   mvn -q -f backend/pom.xml test > /tmp/mvn-test.log 2>&1; echo $?   # suite complète avant de conclure
   ```
   (Maven : celui du PATH, sinon `$ORG_MVN`, sinon une installation sous `~/.maven/`.) Ajouter un type de notification, un
   réglage ou une table peut faire échouer un test existant qui les compte : corriger ce test.
7. **Vérifier dans le navigateur** (skill `app-verification-ui`) : ordinateur 1366 px et smartphone 360 px, axe-core
   WCAG 2.1 AA, pas de débordement horizontal ; Firefox dès qu'une liste cliquable est générée par `*ngFor`.
8. **Documentation** : compléter `docs/fonctionnalites.md` — le bloc d'en-tête et le point numéroté de la rubrique —
   et, si un service est ajouté, le tableau des services de `docs/architecture.md`. `docs/` est la documentation de
   l'application pour les bénévoles ; `README.md` n'en garde que la présentation, l'aperçu, « En bref », le sommaire
   (« Pour aller plus loin ») et « Licence » : n'y toucher que si la présentation change (rubrique du tableau
   d'« En bref », nouveau fichier de `docs/` au sommaire).
9. Si l'environnement de développement est activé (`docs/deploiement-azure.md`, « Environnement de développement »),
   proposer à l'utilisateur de l'essayer d'abord en dev (`deploy.sh --dev`), puis de le mettre en production par
   `--promote`.
10. **Application Android** : si la demande a touché `android/` (code Kotlin, manifeste, ressources,
   `app/build.gradle.kts`), construire l'APK de production — et celui de dev si l'environnement de développement
   existe — dans la même demande (skill `app-android`, « Quand reconstruire » : numéro de version, et jamais avec
   une autre clé de signature — la clé est dans `.config/gestion-association/` du dépôt, sinon dans
   `~/.config/gestion-association/` ; si elle n'est visible à aucun des deux endroits, vérifier la compilation et
   le dire ; vérifier de même `android.env` et le dossier de ressources de l'installation, et lire la ligne
   « ▶ Habillage : … » de `build-apk.sh`).
11. **Commiter en local**, une fois la demande vérifiée : un commit sur la branche en cours, **à l'identité du
   projet** — jamais celle d'une personne ni celle qu'impose l'environnement de l'assistant —, message
   en français sans nom d'association, `VERSION` joint s'il a été modifié par un déploiement, jamais de fichier ignoré
   ni de secret. **Ne rien pousser.** L'identité est celle que donne `.config/gestion-association/LISEZMOI.md`, sinon
   celle de la configuration locale du dépôt (`git config --local user.name`, `git config --local user.email`) ; elle
   se passe à chaque commit par `git -c user.name="…" -c user.email="…" commit …` — et, si l'environnement impose
   `GIT_AUTHOR_NAME`, `GIT_AUTHOR_EMAIL`, `GIT_COMMITTER_NAME` ou `GIT_COMMITTER_EMAIL` (elles l'emportent sur
   `git -c`), en réglant ces quatre variables devant la commande —, puis auteur et commiteur se contrôlent
   (`git log -1 --format='%an <%ae> | %cn <%ce>'`) ; s'ils restent faux, défaire ce commit-là
   (`git reset --soft HEAD~1`), ne pas commiter, le dire. Sans identité donnée par l'une de ces deux sources :
   ne pas commiter, le dire et laisser les modifications dans l'arbre de travail. Règle complète :
   `.github/copilot-instructions.md`, « Commiter en local, ne jamais pousser sur GitHub ».
12. **Répondre** en français, brièvement : ce qui a été fait, les choix retenus, ce qui a été vérifié et **ce qui ne l'a pas
   été** (téléphone réel, PostgreSQL, production, SharePoint, e-mails, push), les APK construits (ou à construire), le
   commit local et la commande pour le pousser (`git push origin main`), et rappeler que rien n'est poussé ni déployé.

## Repères

- Démarrage local et comptes simulés : `./scripts/dev/run-local.sh`, puis `/dev-login?as=admin|bureau|membre`
  (`as=invite` : compte sans droit, qui ne voit que la page « Accès refusé »).
- Rôles cumulatifs : membre (`MEMBRE`) ⊂ bureau (`BUREAU`) ⊂ administrateur (`ADMIN`).
- Saisons : août → juillet ; une saison terminée est en consultation seule (`state.canEditSeason` côté Angular,
  `SeasonReadOnlyException` côté serveur). Toute nouvelle écriture sur une donnée rattachée à une saison appelle
  `seasonService.requireEditable(…)` avant `changeLog.record` (409) et s'ajoute à `SeasonReadOnlyTests.attempts()`.
- Autres skills du projet : `app-backend`, `app-frontend`, `app-verification-ui`, `app-android`, `app-securite`.
