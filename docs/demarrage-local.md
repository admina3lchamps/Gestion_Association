# Démarrage en local

*Documentation de Gestion Association — [retour au sommaire](../README.md#pour-aller-plus-loin).*

## Avec Docker Compose (application + PostgreSQL)

Nécessite l'inscription Entra ID décrite dans [Déploiement sur Microsoft Azure](deploiement-azure.md#option-a--azure-cli-script-complet), avec l'URI de redirection `http://localhost:8080/login/oauth2/code/azure`.

```bash
# Microsoft 365 de l'association : variables obligatoires (voir docs/installation.md, « Installer l'application pour votre association »)
export ORG_ENTRA_TENANT_ID="00000000-0000-0000-0000-000000000000" ORG_TENANT_DOMAIN="association.example"
export ORG_MEMBERS_GROUP="membres@association.example" ORG_BUREAU_GROUP="bureau@association.example"
export ORG_ADMINS="admin@association.example" ORG_MAIL_SENDER="contact@association.example"
export ORG_ENTRA_CLIENT_ID="<APP_ID>"
export ORG_ENTRA_CLIENT_CERTIFICATE="<clé privée + certificat PEM encodés en Base64>"   # cf. .env.azure
docker compose up --build
```
Ouvrez **http://localhost:8080** : la connexion Microsoft 365 se fait automatiquement. Au premier démarrage, Flyway crée le schéma et charge les données de démonstration.

## Tout tester en local avant de déployer (ordinateur et application Android)

```bash
./scripts/dev/run-local.sh              # construit l'interface puis démarre l'application sur http://localhost:8080
```

- Ouvrir `http://localhost:8080/dev-login?as=admin` (ou `as=bureau`, `as=membre`) : la session Microsoft 365 est simulée.
  Arrêt : Ctrl C. Options : `--port 9000`, `--no-build` (interface non reconstruite), `--reset` (base vidée).
- Données d'exemple dans une base H2 conservée d'un lancement à l'autre (`backend/data/local.*`, hors Git). Pas d'e-mail,
  de SharePoint ni de notifications push en local.
- **Données réelles en local** : dans l'application en service, Administration › Sauvegarde › « Exporter toutes les données », puis
  `./scripts/dev/import-backup.sh <fichier.json>` (ou Administration › Sauvegarde › Importer dans l'application locale). Le fichier
  contient des données personnelles et des mots de passe : hors du dépôt, à supprimer après usage. En local aucun e-mail ne part.
  Le serveur local est joignable depuis le réseau de l'ordinateur (c'est ce qui permet l'essai sur téléphone) et `/dev-login`
  n'y demande aucun mot de passe : avec des données réelles, ne le lancer que sur un réseau de confiance.
- **Application Android**, serveur local lancé, téléphone branché en USB (débogage USB activé) :

  ```bash
  ./scripts/android/test-local.sh         # ou : test-local.sh membre
  ```

  Le script construit `android/asso-local.apk` (« Asso local », installée **à côté** de l'application de production, à ne pas
  distribuer), relie le téléphone au serveur de l'ordinateur (`adb reverse`), l'installe et la lance, connectée avec le
  profil de test. La page est inspectable depuis `chrome://inspect`. Sans câble :
  `ORG_LOCAL_URL=http://<IP de l'ordinateur>:8080 ./scripts/android/test-local.sh`, puis copier l'APK sur le téléphone
  (même Wi-Fi ; le changement de compte ne fonctionne qu'en USB).
- Une fois satisfait : `./scripts/android/build-apk.sh https://association.example` (l'adresse de votre application) pour l'APK de production, puis le déploiement.

## Essayer l'interface sans inscription Entra ID (développement uniquement)

Un lanceur placé dans les **sources de test** (`DevUiApplication`, jamais inclus dans l'application livrée) simule une session Microsoft 365 déjà ouverte, sur une base H2 en mémoire :

```bash
cd frontend && pnpm install && pnpm run build && cp -r dist/gestion-association-frontend/browser/* ../backend/src/main/resources/static/ && cp dist/gestion-association-frontend/3rdpartylicenses.txt ../backend/src/main/resources/static/
cd ../backend
mvn spring-boot:test-run -Dspring-boot.run.main-class=asso.gestion.DevUiApplication -Dspring-boot.run.profiles=test
```
Puis ouvrez **http://localhost:8080/dev-login?as=admin** (ou `as=bureau`, `as=membre`, `as=invite`).

## Choisir les écrans à construire

Par défaut, tous les écrans sont disponibles. Comptabilité, Gym, Stocks, Notes, Photos et Messagerie se chargent
à leur première ouverture. Pour ne pas livrer du tout un écran, modifiez **`frontend/modules.conf`**. Exemple :

```ini
comptabilite=yes
stock=no
notes=yes
photos=no
messagerie=yes
gym=yes
```

Un nom par ligne, `yes` pour inclure, `no` pour exclure, `#` pour un commentaire. Un nom absent vaut `yes`.
Un doublon, un nom inconnu ou une autre valeur arrête la construction en indiquant la ligne à corriger.
Relancez `pnpm --dir frontend run build` ou `pnpm --dir frontend start` après tout changement. Ces commandes
préparent le catalogue avant Angular : utilisez-les plutôt que `ng build` ou `ng serve` directement.
La construction de l'image Docker utilise le même fichier ; commitez vos choix avant le déploiement.

Ici, le stock de Ressources et la galerie ne sont ni construits ni proposés, même aux administrateurs.
Le stock de la fête reste indépendant. La messagerie garde les photos jointes directement aux conversations ;
les anciens partages depuis la galerie indiquent qu'elle est indisponible. À l'inverse, sans messagerie, la
galerie fonctionne sans le bouton de partage. Un écran exclu retrouve ses données après remise à `yes` et
reconstruction. L'application Android ouvre cette même interface web, sans nouvel APK.

Cette configuration concerne **l'interface seulement**. Le code commun, les API du serveur, les données,
les sauvegardes et les traitements planifiés restent en place. Elle ne remplace pas les droits d'accès.
Pour désactiver la messagerie sur le serveur, utilisez aussi le réglage d'administration correspondant.

## Tests automatisés

```bash
cd backend
mvn test                       # sur H2 en mémoire
ORG_TEST_DB_URL=jdbc:postgresql://localhost:5432/asso_test ORG_TEST_DB_USER=… ORG_TEST_DB_PASSWORD=… mvn test   # sur PostgreSQL
```

**Sur PostgreSQL** (la base de la production ; à faire avant une mise en production qui touche au SQL ou aux migrations) : la base désignée par `ORG_TEST_DB_URL` doit exister, le compte doit pouvoir y créer des schémas, et le serveur accepter une centaine de connexions (`max_connections`, 100 par défaut : jusqu'à neuf contextes de test restent ouverts en même temps, dix connexions chacun). Chaque contexte Spring de test y travaille dans **son propre schéma** `test_…`, créé vide puis supprimé à la fin (`TestDatabaseIsolation`), comme chaque contexte a sa propre base en mémoire sur H2 : le schéma `public` n'est ni lu ni modifié, et la suite se relance sans recréer la base. Créez cette base avec la collation de la production (`CREATE DATABASE asso_test TEMPLATE template0 ENCODING 'UTF8' LC_COLLATE 'en_US.utf8' LC_CTYPE 'en_US.utf8';`, comme `infra/resources.bicep`) : le tri des textes accentués et `LOWER(…)` en dépendent, et diffèrent de H2. Ne désignez jamais la base d'un environnement en service. La suite doit donner le même résultat que sur H2 (aucun échec) ; elle dure environ deux fois plus longtemps.

## Mettre à jour les bibliothèques du serveur

Les versions viennent de `spring-boot-starter-parent` (`backend/pom.xml`), sauf le pilote PostgreSQL, Apache POI et les bibliothèques Azure, écrits en dur ; les images de construction et d'exécution sont dans le `Dockerfile` (`maven:…-eclipse-temurin-25`, `eclipse-temurin:25-jre-alpine`). Après un changement de version :

```bash
mvn -f backend/pom.xml clean test                                              # suite complète (sans clean, rien n'est recompilé)
mvn -q -f backend/pom.xml dependency:list -DoutputFile=dependances.txt         # bibliothèques réellement livrées, indirectes comprises
```

puis interroger une base publique de failles sur cette liste (par exemple [OSV](https://osv.dev), API `https://api.osv.dev/v1/querybatch`, écosystème `Maven`) et mettre à jour `THIRD-PARTY-NOTICES.md`. Depuis Spring Boot 4, le JSON est écrit par Jackson 3, réglé pour garder le format d'avant (`spring.jackson.use-jackson2-defaults`, `config/JsonConfig`, `config/JsonValues`) : une montée de version se vérifie aussi en comparant les réponses de l'API et un fichier de sauvegarde avant et après, et en important dans la nouvelle version une sauvegarde faite par l'ancienne. La suite sur PostgreSQL (ci-dessus) et un essai de la connexion Microsoft sur l'environnement de développement précèdent la mise en production.
