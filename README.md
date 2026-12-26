# Gestion Association (Spring Boot + Angular + Azure)

**Gestion Association** est une application web libre de gestion d'une association : planning des activités et de leurs tâches, événements, membres et présences, bureau, stocks, documents, sondages, messagerie interne, galerie de photos, notifications par e-mail et sur téléphone (application Android). Chaque association l'installe à son propre nom, avec son logo et ses réglages : voir [Installer l'application pour votre association](docs/installation.md#installer-lapplication-pour-votre-association).

**Logiciel libre** sous licence [GNU AGPL version 3](LICENSE) : voir [Licence](#licence).

Application développée par l'Amicale Laïque Lo Lubro.

## Aperçu

L'application telle que ce dépôt la sert, sans aucun réglage : nom et logo neutres, données d'exemple (activités, tâches et membres fictifs).

![Accueil sur ordinateur : menu latéral des rubriques, compteurs de mes tâches et du prochain événement, liste « Mes tâches », favoris et points à traiter par le bureau](docs/captures/accueil-ordinateur.png)

*Accueil — ses tâches, le prochain événement et, pour le bureau, ce qui reste à traiter.*

![Planning en liste sur ordinateur : les activités de la saison et leur avancement ; l'activité « Marché de Noël » est dépliée sur ses catégories et ses tâches, avec échéance, statut et responsable](docs/captures/planning-liste-ordinateur.png)

*Planning › Liste — chaque activité se déplie sur ses catégories et ses tâches : échéance, statut, responsable.*

![Planning en chronologie sur ordinateur, thème sombre : une ligne par activité, les tâches placées mois par mois, le Jour J en losange et la date du jour en trait rouge](docs/captures/planning-chronologie-sombre-ordinateur.png)

*Planning › Chronologie, en thème sombre — la saison d'un coup d'œil : tâches, Jour J de chaque activité, date du jour.*

![Présences sur ordinateur : tableau des membres en lignes et des événements en colonnes, chaque case indiquant « Présent », « Absent » ou rien](docs/captures/presences-ordinateur.png)

*Présences — qui vient à quel événement.*

Sur smartphone (navigateur ou application Android) :

| Accueil | Planning › Liste | Ressources › Stocks |
|:---:|:---:|:---:|
| <img src="docs/captures/accueil-smartphone.png" alt="Accueil sur smartphone : compteurs, liste « Mes tâches » avec leurs échéances, barre des rubriques en bas de l'écran" width="240"> | <img src="docs/captures/planning-smartphone.png" alt="Planning sur smartphone : l'activité « Marché de Noël » dépliée, ses catégories et ses tâches avec responsable et statut, bouton flottant « + »" width="240"> | <img src="docs/captures/stocks-smartphone.png" alt="Stocks sur smartphone : articles et quantités, l'article à racheter signalé en rouge, onglets de la rubrique Ressources en haut de l'écran" width="240"> |

Pour refaire ces captures après une évolution de l'interface : démarrer l'application en local sur une base neuve, sans réglage ni fichier propre à une installation (voir [Démarrage en local](docs/demarrage-local.md)), puis lancer `scripts/dev/captures-readme.mjs` avec `node`, depuis un dossier où `puppeteer-core` est installé — la marche à suivre est en tête du script, qui refuse de photographier une application réglée au nom d'une association. Chaque image se regarde avant d'être commitée.

## En bref

- **Connexion** : chacun ouvre l'application avec le compte Microsoft 365 que l'association lui a donné ;
  l'application n'a ni formulaire d'inscription ni mot de passe à elle.
- **Trois rôles**, chacun ajoutant ses droits à ceux du précédent. Les **membres** et le **bureau** sont deux groupes
  Microsoft 365 ; les **administrateurs** sont désignés dans les réglages de l'installation (des comptes ou un
  groupe). Les membres consultent les rubriques communes, tiennent le planning (tâches, statuts, responsables) et les
  présences, et échangent (messagerie, sondages, photos). Le bureau a en plus son espace — événements, adhérents et
  cotisations, Gym, comptabilité (une fois qu'un administrateur la lui a ouverte), messages et e-mails aux membres —
  et rédige les comptes rendus. Les administrateurs règlent l'application : identité de l'association, comptes,
  accès et affichage, sauvegarde, historique des modifications — d'où une action se défait. Chaque droit est vérifié
  par le serveur.
- **Rubriques** :

  | Rubrique | Ce qu'on y trouve |
  |---|---|
  | **Accueil** | Ses tâches, le prochain événement, ses favoris ; pour le bureau, ce qui reste à traiter |
  | **Planning** | Les activités de la saison et leurs tâches — en liste, en chronologie, en tableau par statut —, les tâches à venir, la liste commune « À faire » (décisions à prendre, achats) |
  | **Présences** | Qui vient à quel événement |
  | **Ressources** | Stocks, documents (SharePoint), comptes rendus, Administratif (comptes en ligne et contacts), notes |
  | **Échanges** | Messagerie interne, sondages, messages du bureau, galerie de photos |
  | **Espace bureau** | Suivi, événements, adhérents, Gym (participants et séances), comptabilité, messages, e-mail groupé |
  | **Administration** | Vue d'ensemble, identité, comptes, bureau, accès et affichage, e-mails, saison et seuils, sauvegarde, sécurité, historique |

- **Saisons** : une saison va du 1er août au 31 juillet. Les saisons passées restent consultables, en lecture seule ;
  la suivante se prépare en recopiant les activités, les tâches et les membres de la dernière.
- **Appareils** : ordinateur, smartphone (dans le navigateur) et application Android, avec ses notifications ; thème
  clair ou sombre, taille du texte réglable.
- **Données** : dans la base PostgreSQL de l'association ; ses documents, ses photos et ses sauvegardes dans son
  SharePoint. Dans la base, les mots de passe de l'onglet Administratif, la messagerie et la comptabilité sont
  chiffrés ; le fichier de sauvegarde, lui, contient ces mots de passe et la comptabilité en clair : son dossier
  SharePoint se réserve aux administrateurs.

Le détail de chaque rubrique, et de qui peut quoi, est dans [Fonctionnalités](docs/fonctionnalites.md).

## Pour aller plus loin

| Pour… | Lire |
|---|---|
| savoir ce que fait l'application, rubrique par rubrique, et qui peut quoi | [Fonctionnalités](docs/fonctionnalites.md) |
| l'installer au nom de votre association : liaison à votre Microsoft 365, réglages, logo, fichiers propres à l'installation | [Installation pour une association](docs/installation.md) |
| la mettre en service sur Microsoft Azure : ressources, variables, environnement de développement, retour à la version précédente, réglages après le déploiement (e-mails, sauvegarde dans SharePoint) | [Déploiement sur Microsoft Azure](docs/deploiement-azure.md) |
| construire l'application Android et activer ses notifications | [Application Android](docs/android.md) |
| l'essayer ou la développer sur votre ordinateur : démarrage en local, tests automatisés, mise à jour des bibliothèques | [Démarrage en local](docs/demarrage-local.md) |
| comprendre le code et y contribuer : architecture, organisation, règles, skills des assistants de programmation | [Architecture et guide du développeur](docs/architecture.md) |
| proposer une modification, signaler une faille | [CONTRIBUTING.md](CONTRIBUTING.md), [SECURITY.md](SECURITY.md) |

## Licence

Gestion Association est un **logiciel libre**, publié sous la licence **GNU Affero General Public License, version 3**
(AGPL-3.0, identifiant SPDX `AGPL-3.0-only`). Le texte complet, seul à faire foi, est dans [LICENSE](LICENSE).

```
Gestion Association - planning, événements et vie d'une association
Copyright (C) 2026 Les auteurs de Gestion Association

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU Affero General Public License, version 3,
as published by the Free Software Foundation.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU Affero General Public License for more details.

You should have received a copy of the GNU Affero General Public License
along with this program.  If not, see <https://www.gnu.org/licenses/>.
```

En clair, pour une association :

- **Ce que la licence permet** : utiliser l'application gratuitement, pour n'importe quelle association ; lire son
  code, le modifier, en donner des copies, modifiées ou non.
- **Ce qu'elle impose** : toute copie ou version modifiée que l'on transmet reste sous la même licence, avec son code
  source et les mentions de droit d'auteur. L'application est fournie sans aucune garantie.
- **L'obligation propre à l'AGPL** (article 13) : qui met en service une version **modifiée**, même sans la donner à
  personne, doit en proposer le code source à ses utilisateurs. L'application le fait par le lien « Code source » de la
  fenêtre « À propos » : l'association qui modifie le code publie sa version (un dépôt public suffit) et en indique
  l'adresse dans la variable `ORG_SOURCE_URL` (adresse `https://` complète ; une valeur invalide empêche le démarrage).
  Sans réglage, le lien mène au dépôt du projet, ce qui convient à une version non modifiée.
- **Masquer le lien « Code source »** : le lien est affiché par défaut ; `ORG_SOURCE_LINK=false` le retire de la fenêtre
  « À propos ». Ce n'est permis qu'à l'association qui met en service l'application **sans en modifier le code**, ou
  qui propose le code de sa version à tous ses utilisateurs par un autre moyen, bien visible : l'article 13 continue de
  s'appliquer à toute version modifiée, que le lien soit affiché ou non.
- **Où trouver le code** : <https://github.com/admina3lchamps/Gestion_Association>.

**Logos et composants tiers** :

- le logo et les icônes fournis (`frontend/public/logo.png`, `favicon.png`, `icons/`, icônes de l'application
  Android) sont neutres et couverts par la même licence que le code ; chaque association les remplace par les siens
  ([Installer l'application pour votre association](docs/installation.md#installer-lapplication-pour-votre-association)). Le nom et le logo qu'une association y met restent les siens ;
- les composants tiers gardent chacun leur propre licence : [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).

**Permissions additionnelles** (article 7 de la GNU AGPL version 3), accordées par les titulaires des droits :

- si vous transmettez l'application Android, ou une œuvre qui en dérive, liée ou combinée aux bibliothèques Firebase
  Cloud Messaging et Google Play Services (ou à une version modifiée de ces bibliothèques), vous êtes autorisé à
  transmettre l'œuvre résultante ; les sources correspondantes de ces bibliothèques n'ont pas à être fournies ;
- si vous transmettez le serveur, ou une œuvre qui en dérive, lié ou combiné à la bibliothèque AspectJ Weaver (ou à une
  version modifiée de cette bibliothèque), vous êtes autorisé à transmettre l'œuvre résultante ; cette bibliothèque
  reste sous sa propre licence (EPL-2.0), dont les obligations continuent de s'appliquer à elle.

Ces permissions ne changent rien d'autre à la licence : le code de Gestion Association reste sous AGPL-3.0.

Proposer une modification : [CONTRIBUTING.md](CONTRIBUTING.md). Signaler une faille de sécurité sans la publier :
[SECURITY.md](SECURITY.md).
