# Contribuer

« Gestion Association » est un logiciel libre publié sous licence [GNU AGPL-3.0](LICENSE) : une application de
gestion d'une association, que chaque association installe à son nom (`docs/installation.md`, « Installer l'application
pour votre association »). Dépôt : <https://github.com/admina3lchamps/Gestion_Association>.

## Avant de proposer une modification

- Lire `docs/architecture.md` (« Guide du développeur », « Règles à respecter ») et `docs/demarrage-local.md`
  (« Tests automatisés »).
- Démarrer l'application en local : `./scripts/dev/run-local.sh`, puis `http://localhost:8080/dev-login?as=admin`.
- Interface, commentaires et documentation sont en français.

## Règles

- **Base de données** : ne jamais modifier une migration Flyway existante (`backend/src/main/resources/db/migration`) ;
  en ajouter une nouvelle, compatible H2 et PostgreSQL, qui laisse fonctionner la version précédente de l'application.
- **Droits** : toute route d'écriture est protégée côté serveur (`SecurityConfig`, services) et couverte par un test.
- **Installations en service** : une mise à jour ne doit faire perdre ni données ni réglages. Ce que les installations
  et les téléphones retiennent ne se renomme pas sans raison : variables `ORG_…`, cookie, clés du navigateur,
  protocole et identifiants de l'application Android, format de la sauvegarde.
- **Aucune association réelle dans le code** : l'application est générique. Ni nom, ni domaine, ni adresse, ni
  identifiant de tenant d'une association ; ce qui est propre à une installation se règle par les variables `ORG_…`,
  sans valeur par défaut. Les exemples et les tests emploient le domaine réservé `association.example`.
- **Aucun secret ni donnée personnelle** dans le dépôt : ni mot de passe, ni clé, ni fichier `.env`, ni APK, ni nom de
  personne réelle dans les exemples, les tests et les données de démonstration.
- **Tests** : `mvn -f backend/pom.xml test`, `pnpm --dir frontend run build`, et pour les scripts de déploiement
  `bash scripts/azure/tests/<nom>.sh` (ils n'appellent jamais Azure ; pas pendant qu'un déploiement tourne dans ce
  dépôt).

## Licence des contributions

En proposant une modification, vous acceptez qu'elle soit publiée sous la licence du projet (AGPL-3.0), avec les
permissions additionnelles que le projet accorde (README, section « Licence »). Qui met en
service une version modifiée doit en proposer le code source à ses utilisateurs : indiquer son adresse dans
`ORG_SOURCE_URL` (lien « Code source » de la fenêtre « À propos »). Ce lien se masque avec `ORG_SOURCE_LINK=false` :
ce n'est permis qu'à qui ne modifie pas le code, ou propose le code de sa version à ses utilisateurs par un autre moyen
(article 13 de l'AGPL).

Les logos et icônes fournis sont neutres et couverts par la même licence ; le nom et le logo qu'une association met
dans son installation restent les siens. Composants tiers : [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
