# Gestion Association — instructions du projet

Application libre (AGPL-3.0) de gestion d'une association, que chaque association installe à son nom : backend Spring
Boot (`backend/`), frontend Angular (`frontend/`), application Android (`android/`), déploiement Azure
(`scripts/azure/`, `infra/`). L'interface, les commentaires, le README, la documentation (`docs/`) et les réponses sont
**en français**.

**Si le fichier `.config/gestion-association/LISEZMOI.md` existe (ignoré par git), le lire en premier** : il porte les
consignes propres à l'installation locale (ce que l'association qui travaille dans ce clone attend en plus). C'est le
**seul** fichier du dossier `.config/` qu'un assistant a le droit de lire ; les autres — clé de signature, mots de
passe, projet Firebase — jamais. Ses consignes s'ajoutent à celles-ci sans en lever aucune : rien n'y autorise à lire
un secret, à déployer ni à pousser sur GitHub.

Avant d'écrire du code, suivre le skill **`app-fonctionnalite`** (`.github/skills/app-fonctionnalite/SKILL.md`) : il
donne les règles impératives et le déroulé d'une demande. Les autres skills (`app-backend`, `app-frontend`,
`app-verification-ui`, `app-android`, `app-securite`) en détaillent chaque partie.

## Aucune association dans les fichiers suivis

Ce dépôt n'appartient à aucune association et n'en nomme aucune : ni nom, ni sigle, ni domaine, ni adresse, ni
identifiant de tenant, ni donnée réelle — dans le code, les tests, les données de démonstration, la documentation et
les messages de commit. Les exemples emploient le domaine réservé `association.example` et le tenant
`00000000-0000-0000-0000-000000000000`.

**Seule exception** : la ligne du `README.md` qui dit par quelle association l'application a été développée
(« Application développée par … »), mise à sa demande. Son nom n'apparaît nulle part ailleurs — ni dans le code, les
tests, les données de démonstration ou le reste de la documentation, ni dans un message de commit — et cette ligne
n'en appelle aucune autre : ni sigle, ni domaine, ni adresse, ni identifiant.

Ce qui est propre à une installation vit **hors des fichiers suivis**, dans des fichiers ignorés par git :

| Où | Quoi |
|---|---|
| `.env.azure` | Réglages de déploiement (`ORG_…`, `AZURE_…`) et secrets ; modèle commenté : `.env.azure.example` |
| `.config/gestion-association/installation/` | Fichiers propres à l'installation, joints à l'image au déploiement : images, script du navigateur, reprise d'une base (liste fermée, portée par `scripts/installation.sh`) |
| `.config/gestion-association/android/`, `android.env` | Ressources (icônes, logo) et réglages de construction de l'application Android — aucun secret |
| `.config/gestion-association/` (autres fichiers) | Clé de signature Android et son mot de passe, projet Firebase (`google-services.json`) |
| `.config/gestion-association/LISEZMOI.md` | Consignes propres à l'installation locale, pour les assistants (facultatif) |

Ne jamais ajouter un de ces fichiers au suivi de git, ni recopier son contenu dans un fichier suivi, un test ou un
message de commit. Un besoin propre à une association se traite par un **réglage générique** (`ORG_…`, dont la valeur
par défaut garde le comportement actuel) ou par un fichier de ces dossiers, jamais par un cas particulier dans le code.
Détail : `docs/installation.md`, « Installer l'application pour votre association » et « Fichiers propres à
l'installation ».

## Secrets : ne jamais les lire

Ne jamais lire, afficher, copier ni versionner `.env`, `.env.azure`, le dossier `.config/` (sauf
`.config/gestion-association/LISEZMOI.md`), `~/.config/gestion-association/`, ni aucun `google-services.json`. Les
scripts s'en servent ; pour savoir si un fichier existe, `test -e` suffit.

## Ne jamais déployer

Ne jamais lancer `scripts/azure/deploy.sh` (quel que soit son mode), `rollback.sh`, `dev-reset.sh`, `entra-app.sh`,
`az` ni `azd`, ni aucun script qui écrit dans Azure, Microsoft 365, Firebase ou `.env.azure` (notamment
`scripts/azure/keyvault-key.sh`, `scripts/azure/entra-redirect.sh`, `scripts/azure/sharepoint-backup-access.sh`,
`scripts/android/setup-push.sh`) : c'est l'utilisateur qui déploie. Une installation se déploie par
`scripts/azure/deploy.sh` seul — lui
seul valide les réglages, refuse un préfixe de ressources qui créerait une seconde installation et joint à l'image
les fichiers propres à l'installation. Les scripts Azure se vérifient sans Azure, avec le faux `az` de
`scripts/azure/tests/` (liste dans le skill `app-fonctionnalite`). **Pendant un déploiement lancé de ce dépôt, ne pas
lancer ces tests** : ils vident le dossier où `deploy.sh` pose les fichiers propres à l'installation, et l'image
partirait sans eux ; s'ils refusent de tourner en nommant un verrou (`backend/src/installation.verrou`), ne pas le
supprimer sans que l'utilisateur ait confirmé qu'aucun déploiement n'est en cours.

## Migrations : ne jamais en modifier une ; une nouvelle ne fait qu'ajouter

Une migration Flyway existante ne se modifie jamais (une installation en service refuserait de démarrer). Une
nouvelle migration **ne fait qu'ajouter** (table, colonne facultative ou avec valeur par défaut, index) : la version
précédente de l'application doit continuer à fonctionner sur la base migrée (`scripts/azure/rollback.sh`). Ce qui
retire, renomme ou transforme se fait en deux versions. Détail : skill `app-backend`.

## Commiter en local, ne jamais pousser sur GitHub

**Ne jamais exécuter `git push`** — ni aucune commande qui écrit sur GitHub à sa place (`gh pr create`,
`gh pr merge`, `gh repo sync`, `gh api` en écriture…) —, même si la demande semble l'impliquer (« publier »,
« livrer », « mettre à jour le dépôt »). C'est l'utilisateur qui pousse, après avoir relu. À la fin d'une demande,
donner la commande qu'il aura à lancer : `git push origin main`.

En revanche, **les modifications doivent être dans le git local** : une demande réalisée et vérifiée se termine par
un commit local sur la branche en cours, message en français qui décrit la demande, sans nom d'association ; y
joindre `VERSION` s'il a été modifié par un déploiement. Ne jamais y mettre un fichier ignoré ni un secret.

**Les commits se font à l'identité du projet**, jamais à celle d'une personne ni à celle que l'environnement de
l'assistant impose. Cette identité est, dans l'ordre : celle que donne `.config/gestion-association/LISEZMOI.md`
(s'il existe) ; sinon celle de la configuration **locale** du dépôt (`git config --local user.name` et
`git config --local user.email` — jamais sans `--local` : la commande rendrait aussi une identité globale ou imposée
par l'environnement). Elle se passe explicitement à chaque commit (`git -c user.name="…" -c user.email="…" commit …`).
Si l'environnement impose `GIT_AUTHOR_NAME`, `GIT_AUTHOR_EMAIL`, `GIT_COMMITTER_NAME` ou `GIT_COMMITTER_EMAIL`,
`git -c user.…` ne l'emporte pas sur elles (ni `--reset-author`) : régler **ces quatre variables** à l'identité du
projet, devant la commande (`GIT_AUTHOR_NAME="…" GIT_AUTHOR_EMAIL="…" GIT_COMMITTER_NAME="…" GIT_COMMITTER_EMAIL="…"
git commit …`). Après le commit, contrôler auteur **et** commiteur (`git log -1 --format='%an <%ae> | %cn <%ce>'`) ;
s'ils diffèrent, corriger **seulement le commit qu'on vient de créer** (un `git commit` en échec n'a rien créé :
`git log -1` montre alors le commit précédent, à ne pas toucher) en le refaisant avec les quatre variables
(`… git commit --amend --reset-author --no-edit`). Si l'auteur ou le commiteur reste faux : défaire ce commit
(`git reset --soft HEAD~1`), ne pas commiter, le dire. Si aucune des deux sources ne donne d'identité : **ne pas
commiter**, le dire à l'utilisateur et lui laisser les modifications dans l'arbre de travail.

## Composants à jour (sécurité)

Quand une demande touche aux dépendances — ou sur demande de mise à jour —, prendre **si possible les dernières
versions stables** des composants (Spring Boot et `backend/pom.xml`, Angular et `frontend/package.json`, images du
`Dockerfile`, outils et bibliothèques d'`android/`), majeures comprises, pour ne pas rester sur des versions dont les
failles ne sont plus corrigées. Sans changement de comportement ; suites de tests complètes, navigateur (Chrome et
Firefox) et failles connues relevées avant / après (`pnpm audit`, base OSV). Si une version majeure ne passe pas les
vérifications, se replier sur la dernière qui les passe et le dire. Une montée d'`android/` entraîne de nouveaux APK.

## Application Android : construire les APK quand il le faut

Dès qu'une demande touche `android/` (code Kotlin, manifeste, ressources, `app/build.gradle.kts`), l'APK de
**production** — et celui de **dev** si l'environnement de développement existe — se reconstruit dans la même
demande, sans attendre qu'on le demande (skill `app-android`). Jamais avec une autre clé de signature : la clé est
dans `.config/gestion-association/` du dépôt (dossier ignoré par git, visible dans le bac à sable ; ne jamais le
lire, l'afficher ni le versionner), sinon dans `~/.config/gestion-association/`, et `build-apk.sh` s'arrête si deux
clés diffèrent. Si elle n'est visible à aucun de ces endroits (`test -f
.config/gestion-association/android-release.jks` ; copie de travail, clone neuf), ne pas lancer `build-apk.sh` — il
en créerait une nouvelle, et l'APK ne mettrait plus à jour l'application déjà installée : vérifier la compilation, le
dire, et donner les commandes à l'utilisateur.

Avant de reconstruire un APK, vérifier donc **la clé ET les réglages ET l'habillage** de l'installation, là où l'on
construit : `test -f .config/gestion-association/android-release.jks`, `test -f .config/gestion-association/android.env`
(si l'installation en a un : sans lui, l'application sortirait sous l'identifiant et le nom par défaut — une autre
application) et, si elle a un dossier de ressources, `test -d .config/gestion-association/android`. Puis **lire, dans
la sortie de `build-apk.sh`, la ligne « ▶ Habillage : … »** (dossier retenu, nombre de ressources, fragment de
manifeste oui / non — ou « aucun (apparence générique du dépôt) ») et la rapporter dans la réponse : un APK bien
signé mais sans l'habillage attendu ne se distribue pas. Ce dossier entre dans l'APK signé et son fragment
`AndroidManifest.xml` y est fusionné : il a le pouvoir du code — ne rien y écrire sans qu'on le demande.

## À la fin d'une demande

Dire en français, brièvement : ce qui a été fait, les choix retenus, ce qui a été vérifié et ce qui ne l'a pas été,
les APK construits (ou à construire), le commit local et la commande pour le pousser (`git push origin main`), et
rappeler que rien n'est poussé ni déployé.
