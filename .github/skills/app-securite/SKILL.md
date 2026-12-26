---
name: app-securite
description: Revue de sécurité propre à Gestion Association - escalade de privilèges (rôles membre / bureau / administrateur, « Vue comme », changement de compte), cloisonnement des données privées, HTML et liens saisis, chiffrement, CSP, notifications. À utiliser pour une analyse de sécurité de ce dépôt, ou pour relire une fonctionnalité qui ajoute une route d'API, un droit, un contenu saisi ou une donnée confidentielle.
---

# Sécurité de Gestion Association : points à contrôler

Modèle : connexion Microsoft 365 (Entra ID, OIDC), rôles **cumulatifs** issus des groupes Entra — membre (`MEMBRE`),
bureau (`BUREAU`), administrateur (`ADMIN`). Le navigateur n'est jamais digne de confiance : chaque droit se prouve par
un test MockMvc qui montre le **refus**. Le dépôt est **public** : ni secret, ni donnée personnelle, ni identifiant
d'une association réelle (tenant, domaine, adresses) dans le code, les tests, les données de démonstration ou la
documentation — les exemples emploient `association.example`.

## 1. Chaque route d'API

Pour toute route ajoutée ou modifiée (`grep -rn "Mapping(" backend/src/main/java`) :

- quelle règle de `security/SecurityConfig` s'applique ? La première qui correspond gagne ; par défaut une écriture
  exige le bureau. Une règle large placée avant une règle précise l'annule.
- les droits plus fins (auteur, participant, propriétaire de l'entrée) sont-ils vérifiés **dans le service**, sur
  l'identifiant reçu, et pas seulement sur la liste affichée ? Essayer avec l'identifiant d'une ressource d'autrui (IDOR).
- la réponse d'une ressource d'autrui est-elle 404 (ne pas révéler son existence) ?
- les champs renvoyés aux simples membres ne contiennent-ils pas de données personnelles (adhérents : masquées par
  `AdherentController`) ni de mots de passe (Administratif : lus et modifiés par le bureau et les administrateurs
  seulement, chiffrés en base) ?
- **une action réservée aux administrateurs ne se refait-elle pas par une route du bureau ?** Exemple à garder en
  tête, les membres (`member/`) : désactiver, transférer, remplacer, supprimer un membre et régler son poste au bureau
  (dont l'annulation) sont aux administrateurs
  (`/api/admin/members/**`) ; les routes du bureau (`/api/members`) ne retirent donc qu'un participant
  supplémentaire, refusent de changer un membre en participant, refusent un nom déjà porté (un participant homonyme,
  retiré ensuite, viderait le planning du membre : le responsable d'une tâche est un nom) et ne lisent jamais
  `inactive` dans la fiche reçue. Tests : `member/MemberRulesTests`, `MemberAdminTests`. Une entité JPA reçue telle
  quelle en `@RequestBody` (`Member`, `AssociationEvent`) porte tous ses champs : le service ne recopie que ceux que
  la route a le droit d'écrire.

## 2. Identité et « Vue comme »

- `CurrentUserService.current()` rend le profil **affiché**. Un administrateur en « Vue : Membre » garde
  `adminAccount() == true` ; en « Vue comme une personne », `viewAs()` est non nul et `current().username()` est celui de
  la personne regardée. Toute donnée privée (messagerie, préférences, appareils) doit utiliser
  `authenticatedUsername()` et refuser quand `viewAs() != null` — y compris en lecture (`GET`), que
  `ViewAsReadOnlyFilter` ne bloque pas.
- Changement de compte (`AccountSwitchService`, cookie `ORG_ACCOUNTS`, sans attribut `Domain` ; nom réglable par
  `asso.security.accounts-cookie`, `ORG_ACCOUNTS_COOKIE` : un nom mal formé, `JSESSIONID` ou `XSRF-TOKEN` empêche le
  démarrage, et `deploy.sh` applique la même règle) : la liste des comptes de l'appareil ne donne aucun
  droit ; on ne bascule que vers un compte authentifié auprès de Microsoft **dans la session HTTP en cours**, avec ses
  rôles relus. Ne jamais reconstruire une authentification à partir de rôles enregistrés.
- `/dev-login` n'existe que dans les sources de test (`DevUiApplication`) : vérifier qu'il n'entre jamais dans l'image.
  Le serveur local (`scripts/dev/run-local.sh`) est joignable depuis le réseau de l'ordinateur, pour l'essai sur
  téléphone : avec des données réelles importées, ne le lancer que sur un réseau de confiance.
- Les rôles ne sont lus qu'à la connexion : `SessionMaxAgeFilter` ferme toute session de plus de
  `asso.security.session-max-hours` (24 h), ce qui force leur relecture. Ne pas le contourner ni l'exempter pour une route.
- Identité de l'association (`config/Organization` : `ORG_NAME`, `ORG_SHORT_NAME`…) : texte de configuration placé
  dans des e-mails HTML, des pages servies sans Angular et le manifeste JSON. Toujours échappé selon le contexte
  (`HtmlUtils.htmlEscape`, chaîne JSON) ; test `config/OrganizationEscapingTests`. Ces textes sont aussi **saisis
  par les administrateurs** (`/api/settings/organization`, administrateurs seulement, lecture du formulaire
  comprise ; refusé en « Vue comme ») : une ligne, longueur bornée, jamais interprétés. Logo envoyé : PNG ou JPEG
  reconnus par leur signature, 1 Mo, toujours décodé puis ré-encodé en PNG (les octets reçus ne sont jamais
  resservis), relu de la même façon à l'import d'une sauvegarde ; test `config/OrganizationIdentityTests`.
- Jeton d'appareil (`/api/device/**`) : refusé si le compte est retiré (`app_users.hidden`) ou si l'appareil n'a pas été
  enregistré de nouveau par une session connectée depuis 180 jours ; seule `registerDevice` prolonge `last_seen_at`.
  Un appareil reçoit les notifications de **ses comptes** : celui qui l'a enregistré et ceux mémorisés sous le même
  cookie `ORG_ACCOUNTS` (`user_devices.switcher_hash`, retenu seulement si le compte qui enregistre figure lui-même
  sous ce cookie), sans les comptes retirés. Toute lecture ou action (`feed`, `dismiss`, `snooze`) passe par
  `DeviceNotificationService.device(token)` : ne jamais agir sur une notification d'un compte hors de cette liste.

## 3. Contenus saisis

- HTML riche (Notes, e-mail groupé) : uniquement après `NoteHtmlSanitizer` (liste blanche de balises et d'attributs,
  images `data:image/…;base64` seulement). Tester les contournements : `<a/href=…>`, attributs `on*`, `javascript:`,
  `<svg>`, entités, balises non fermées.
- Angular : jamais d'`innerHTML` ni de `bypassSecurityTrust…` sur une donnée saisie ; les liens passent par `[href]`
  (assaini par Angular) avec `target="_blank" rel="noopener noreferrer"`.
- Liens enregistrés : `https://` uniquement, validés côté serveur (URI complète, hôte présent, longueur bornée).
- Fichiers et images reçus : type vérifié par la signature du contenu, type MIME renvoyé choisi dans une liste fixe
  (jamais `image/svg+xml` ni un type fourni par le client), taille bornée.
- Pièces jointes (justificatifs, fichiers des tâches : `attachment/AttachmentType`) : liste fermée reconnue par le
  contenu — un document Office se reconnaît par le répertoire central de l'archive (jamais décompressée), macros,
  anciens .doc/.xls, HTML et SVG refusés, texte UTF-8 qui ne commence pas par une balise ; toujours servies en
  téléchargement. Fichiers d'une tâche (`TaskAttachmentService`) : lus par tout membre, ajoutés ou retirés selon les
  droits de modification de la tâche (saison en cours, verrou d'édition), identifiant de la pièce jointe vérifié
  **avec celui de la tâche de l'adresse** (404 sinon), dossier `Taches` distinct de `Comptabilite` (un justificatif ne
  se lit jamais comme fichier d'une tâche), 30 dépôts par 24 heures pour un simple membre (`ActivityMonitor`).
- Image décodée par le serveur (logo de l'association, `config/OrganizationLogo`) : dimensions lues **avant** le
  décodage, côtés et nombre de pixels bornés (`MAX_SOURCE_PIXELS` : un JPEG progressif de 400 Ko en 8192 × 8192 fait
  réserver plus de 200 Mo hors du tas), image ré-encodée — jamais les octets reçus ; test `OrganizationLogoLimitsTests`.
- SQL : paramètres `?` ; toute concaténation doit porter sur une constante ou un nombre.
- Longueurs maximales vérifiées côté serveur pour chaque champ texte.

## 4. Confidentialité

- Chiffrement au repos : `PasswordCipher` (AES-256-GCM). Vérifier en test que la colonne commence par `enc:v1:` et ne
  contient pas le texte clair ; refuser l'écriture si la clé est absente quand le clair est inacceptable.
- Ce qui est confidentiel ne doit apparaître ni dans l'Historique (`change_log`), ni dans la sauvegarde
  (`BackupService.TABLES`), ni dans `user_notifications` (titre et texte en clair), ni dans les journaux, ni dans un
  e-mail. Le push FCM ne transporte aucun contenu.
- Les secrets (`.env.azure` ; dossier `.config/` du dépôt et `~/.config/gestion-association/` : clé de signature
  Android, son mot de passe, `google-services.json`) ne se lisent pas et ne se commitent pas. `.config/` doit rester
  ignoré par git (`git check-ignore -v .config/gestion-association/android-release.jks`) et hors de l'image Docker
  (`.dockerignore` en liste blanche, test `scripts/azure/tests/dev-etanche.sh`) ; `build-apk.sh` avertit si git ne
  l'ignore pas. Seul fichier de `.config/` qu'un assistant lit : `.config/gestion-association/LISEZMOI.md`
  (consignes locales, facultatif) — y vérifier l'absence de tout secret.
- **Fichiers propres à l'installation** (`.config/gestion-association/installation/`, joints à l'image par
  `deploy.sh`) : c'est du code et des données qui entrent dans l'image sans passer par le dépôt. Garde-fou : la
  **liste fermée** de `scripts/installation.sh` (images PNG vérifiées par leur signature, `static/installation.js`,
  texte d'origine d'une migration **existante**, rappels Flyway de `db/installation/<postgresql|h2>/`) ; tout autre
  chemin, un lien symbolique ou un faux PNG arrête la construction, et rien ne reste sur le poste après elle (test
  `scripts/azure/tests/installation.sh`). La vérification (`scripts/installation.sh verifier`) a lieu avant tout
  appel à Azure, et un `ORG_INSTALLATION_DIR` qui désigne un chemin absent est un refus. Rien ne vérifie en revanche
  que l'image construite contient ces fichiers (`docs/installation.md`, « À vérifier après chaque déploiement ») : ne
  jamais lancer les tests des scripts pendant un déploiement, ils vident le dossier où `deploy.sh` les pose. Ne pas
  élargir cette liste sans raison : ni page, ni classe, ni
  `application.yml`, ni migration nouvelle. `installation.js` s'exécute dans le navigateur avant l'application, servi
  par elle (`script-src 'self'` inchangé) : le relire comme du code de l'application. Une image construite autrement
  que par `deploy.sh` (`docker compose build`, `azd`) ne contient aucun de ces fichiers, sauf pose à la main (essai
  de `docs/installation.md` : `scripts/installation.sh poser backend/src/installation`, puis `docker compose build`).
- **Habillage de l'application Android** (`.config/gestion-association/android/` du dépôt, sinon du dossier
  personnel ; `ORG_ANDROID_BRANDING_DIR`) : pendant des fichiers de l'installation, mais **sans liste fermée** — tout
  son `res/` entre dans l'APK **signé** (il l'emporte sur les ressources du dépôt : `res/xml/file_paths.xml`,
  `res/layout/…` compris), et son fragment `AndroidManifest.xml`, s'il en porte un, est **fusionné** dans le manifeste
  (autorisation ajoutée, activité exportée, `tools:replace`…). Il a donc le pouvoir du code, hors de git : le relire
  comme tel. Seul témoin : la ligne « ▶ Habillage : <dossier> — N ressources, fragment de manifeste : oui / non »
  (ou « aucun ») que `build-apk.sh` affiche à chaque construction ; un dossier désigné et absent ou vide est un refus
  (test `scripts/android/tests/reglages-locaux.sh`). Dans une revue : comparer les manifestes des APK avant / après
  (`aapt dump xmltree … AndroidManifest.xml`), et tenir pour un défaut toute construction qui n'annonce pas l'habillage.
- **Aucune association dans les fichiers suivis** : ni nom, ni domaine, ni identifiant, ni donnée réelle (code, tests,
  documentation, messages de commit) ; ses réglages et ses fichiers restent dans `.env.azure` et `.config/`, ignorés
  par git (`git status --short` ne doit jamais les proposer au suivi). Seule exception : la ligne « Application
  développée par … » du `README.md`, qui nomme l'association à l'origine de l'application — ce nom seul, nulle part
  ailleurs (ni autre fichier suivi, ni message de commit) ; tout autre nom, sigle, domaine, adresse ou identifiant
  d'une association reste un défaut.

## 4 bis. Galerie photos

- Fichiers dans SharePoint au nom du membre : ses droits SharePoint s'ajoutent à ceux de l'application. Vérifier qu'une
  route ne reçoit jamais un identifiant SharePoint du navigateur (seulement l'identifiant d'une ligne de `photos`) et que
  rien n'est lu hors du dossier des photos (`SharePointPhotoStore.under`). Ce dossier est un réglage administrateur :
  chemin relatif validé par `SettingsService.photosFolderPath` (ni « .. », ni barre initiale, 4 niveaux au plus).
- Droits : déposant ou bureau pour modifier la fiche et retoucher (`PhotoService.requireEditable`) ; bureau seulement
  pour supprimer une photo (`PhotoService.delete`, pas le déposant) ; auteur ou bureau pour supprimer un commentaire ;
  relecture réservée aux administrateurs, aperçu compris (`/api/photos/rescan`).
- Contenu : type par signature (pas de SVG ; vidéos MP4, MOV, WebM), 25 Mo par photo et 100 Mo par vidéo (la limite
  multipart du serveur est de 110 Mo pour toute l'application : chaque autre envoi garde sa propre limite dans son
  service) ; type MIME renvoyé choisi dans une liste ; commentaires et légendes en texte simple. Archive zip : 100
  identifiants au plus, motif strict. Plage d'octets (`Range`) : une seule plage, bornée par la taille de l'index.
- Favoris : personnels. Jamais ceux d'un autre compte, ni en « Vue comme » (`PhotoService.favoritesUser`). La pièce jointe `PHOTOS` de la messagerie ne contient que des identifiants (relus par un motif strict).
- Un refus de SharePoint ne doit pas sortir en 403 (compteur de refus) ; la relecture ne retire rien quand SharePoint ne
  montre aucun fichier. Notification au déposant : jamais le texte du commentaire.

## 4 ter. Comptabilité du bureau

- **Accès** : bureau seulement, **lecture comprise**, et seulement une fois qu'un administrateur la lui a ouverte
  en affichant son onglet dans « Menus et onglets » — elle est fermée au départ, et dès que l'onglet est masqué sur
  ordinateur ET sur smartphone (`SettingsService.accountingEnabled` ; aucun autre interrupteur : l'ancien champ
  `accountingEnabled` d'une demande est refusé, et les listes entières d'onglets masqués ne peuvent pas l'ouvrir) ;
  fermée, elle reste entière pour les administrateurs, sur ordinateur comme sur smartphone (profil
  affiché : un administrateur en « Vue : Bureau » est refusé comme le bureau) ; rouvrir un exercice clos :
  administrateurs. Prouver le refus d'un simple membre — et celui du bureau quand elle lui est fermée — sur la
  lecture, une écriture, un justificatif, l'export et « Annuler » (`/api/my-changes`), et que rien n'a changé.
- **Jamais en clair en base** : montant, libellé, tiers, référence, solde de départ d'un compte ou d'un rattachement,
  tarif par séance du professeur de Gym (`*_enc`, `encryptRequired`) ;
  sans clé, ni ouverture au bureau ni écriture. Rien dans l'Historique (libellés neutres, colonnes masquées), les
  notifications, les e-mails ni les journaux. **Exception voulue**, comme les mots de passe : le fichier de
  sauvegarde les porte en clair — fichier et dossier `Sauvegardes_Application` réservés aux administrateurs.
- **Justificatifs** : déposés et relus au **jeton d'application** dans le dossier réservé, que les membres ne voient
  pas : l'application est alors la seule barrière. Le navigateur n'envoie que l'identifiant d'une ligne
  (`accounting_attachments`), jamais un identifiant SharePoint ; la lecture vérifie que le fichier est bien sous
  `Comptabilite` (l'index peut venir d'une sauvegarde importée) ; type reconnu par le contenu, réponse en
  téléchargement (`attachment`, `nosniff`) — un PDF n'est jamais rendu dans l'origine de l'application.
- **Comptabilités à part** (Gym, fête… : `?bookId=`, absent : la principale) : mêmes droits que la principale, pas de
  droit par comptabilité — mais **cloisonnées** : par aucune route une comptabilité ne lit ni n'écrit ce qui est d'une
  autre (compte, nature, écriture, exercice, justificatif à ajouter ou à retirer : 404 ; écriture ou remise entre deux
  comptabilités : 400), « Annuler » compris ; seule la lecture d'un justificatif par son identifiant ne dit pas sa
  comptabilité. Toute nouvelle route de `/api/accounting` prend `bookId` et s'ajoute à
  `AccountingBooksTests.nothingCrossesBooks` (les rattachements ajoutés y sont). Trois exceptions voulues : les modes
  de paiement ajoutés, communs à toutes les comptabilités ; le tarif par séance du professeur de Gym, qui
  n'appartient à aucune comptabilité (`accounting_gym_forecast` n'a pas de `book_id`) — lu et réglé seulement là où
  la Gym est tenue (400 ailleurs), il la suit si elle change de comptabilité ; la **réunion** (`/books/{id}/merge`), seule opération qui
  déplace des écritures — toujours vers la principale, sur ses comptes et ses rattachements, jamais ceux d'une autre
  comptabilité à part (`AccountingMergeTests.aMergeIsRefusedRatherThanGuessed`). Le nom d'une comptabilité, d'un
  rattachement ou d'un mode de paiement n'est pas confidentiel : il est en clair en base et dans l'Historique (celui
  d'une comptabilité aussi dans le nom du dossier des justificatifs).
- **Exercice clos** : ses écritures ne changent plus, par aucune route — saisie, justificatif, annulation par
  l'auteur (`AccountingUndoRule`), réunion d'une comptabilité à part (refusée tant que celle-ci a un exercice clos,
  ou qu'une de ses écritures tomberait hors d'un exercice ouvert de la principale) ; seuls le pointage et le lien
  d'un chèque avec sa remise restent ouverts. Les contrôles d'état sont faits sous le verrou de l'Historique
  (`changeLog.record`), pas avant.
- **Plusieurs écritures à la fois** (`PUT /entries/bulk`, `POST /entries/bulk-delete`) : mêmes droits et même
  cloisonnement que l'écriture à l'unité — une écriture d'une autre comptabilité est introuvable (404), un exercice
  clos n'accepte que le pointage (409 sinon) —, vérifiés **pour chaque écriture** sous le verrou, et **tout ou
  rien** : un lot ne doit jamais être appliqué à moitié, ni à une écriture que l'écran ne montrait pas (la sélection
  se vide quand un filtre change). 200 au plus. Prouver le refus d'un simple membre et du bureau quand elle lui est
  fermée, comme pour toute route. Le classeur complet (`POST /export?all=true`) porte **toutes** les comptabilités
  en clair : mêmes droits que la lecture, demandé par POST ; cette route ne le dépose jamais ailleurs que sur
  l'appareil.
- **Export planifié** (`WeeklyExportService`) : ce même classeur — toute la comptabilité **en clair** — est
  déposé à la fréquence choisie par les administrateurs (chaque samedi sans choix, chaque jour ou le 1er du mois),
  au jeton d'application, sous `Comptabilite/Exports` du dossier réservé. **Exception voulue**,
  comme le fichier de sauvegarde : dossier à réserver aux administrateurs dans SharePoint, masqué et refusé par
  `SharePointService` à toute opération faite au nom d'un utilisateur. C'est une copie **des administrateurs** : son
  état et « Exporter maintenant » passent par `/api/backup/accounting-export` (règle `/api/backup/**`), jamais par
  une route de `/api/accounting` — le bureau, même quand la comptabilité lui est ouverte, ne déclenche pas le dépôt
  et n'en lit pas l'état. Prouver le refus du bureau, d'un simple membre, sans connexion, sans jeton CSRF et en
  « Vue : Bureau », et que rien n'a été déposé (`WeeklyExportTests`). Le navigateur n'envoie ni nom de fichier ni
  dossier ; l'erreur gardée, montrée à l'écran et rappelée dans le rapport du lundi est une phrase de l'application
  (ni montant, ni libellé, ni jeton) ; rien du classeur n'entre dans le journal, l'Historique ni un e-mail. Le
  ménage ne retire que des fichiers listés dans ce dossier et qui portent exactement le nom d'un export. Point
  examiné, sans suite : la lecture d'un justificatif accepte tout fichier rangé sous `Comptabilite`, donc aussi un
  classeur d'export qu'un index importé désignerait — sans gain, puisque qui lit un justificatif peut déjà demander
  le classeur complet ; ne jamais ouvrir la lecture des justificatifs à un rôle qui n'aurait pas cet export.
- **Navigateur** : rien de la comptabilité ne reste en mémoire une fois l'écran quitté ou le compte changé
  (`AccountingService.leave`, `visit`) ; une image de justificatif n'existe que par une adresse `blob:` libérée à la
  fermeture.

## 4 quater. Connexions échouées (`signin/`)

- Tout ce qui y entre peut venir d'un inconnu : adresse de `X-Forwarded-For` (seule la dernière valeur, et seulement
  derrière un voisin interne), `error` et `error_description` du retour OAuth (code filtré, description jamais
  enregistrée ni journalisée), nom DNS (choisi par le propriétaire de l'adresse : étiquettes vérifiées, 253 caractères).
  À l'écran, interpolation seulement ; dans le classeur, des valeurs, jamais des formules.
- Il ne doit ni grossir sans limite, ni ralentir une connexion, ni faire envoyer des e-mails en nombre (bornes : skill
  `app-backend`). Toute nouvelle écriture faite avant la connexion se borne de même.
- Données personnelles : administrateurs seulement, lecture comprise, refus en « Vue comme » ; conservation réglable et
  purge ; hors sauvegarde et Historique ; ni compte ni adresse dans l'e-mail d'alerte. Aucune adresse n'est envoyée à un
  service de géolocalisation ; la recherche DNS passe par le résolveur du serveur.

## 5. Navigateur

- CSP de `SecurityConfig` : `default-src 'self'; script-src 'self'; img-src 'self' data: blob:; connect-src 'self'` — ne
  pas l'élargir ; aucune ressource externe, aucun script en ligne dans `index.html`.
- Une lecture qui exporte des données sensibles (sauvegarde) se fait par POST : un lien ouvert par un administrateur ne
  doit rien télécharger.
- CSRF : jeton en cookie lu par Angular ; seules les routes `/api/device/**` (application Android, authentifiées par le
  jeton de l'appareil dont seule l'empreinte SHA-256 est conservée) en sont dispensées.
- Réponses contenant des données privées servies au navigateur : `Cache-Control: private` au plus.
- Ce que l'appareil garde : **seuls** les fichiers du programme nommés d'après leur contenu
  (`SpaWebConfig.FINGERPRINTED`, un an, `private`) et les images dont l'adresse porte une version (image de profil,
  photos) ; jamais la page d'entrée, un fichier sans empreinte, des données de l'API ni un 404
  (`config/StaticFilesDeliveryTests`, serveur réel). Ne pas élargir ce motif.
- Compression (`server.compression`, Tomcat) : ce qui est textuel part compressé. La session et le jeton CSRF ne sont
  jamais dans un corps de réponse (cookies) : ne pas les y mettre, et ne pas reprendre tel quel, dans une réponse qui
  porte un secret, un texte venu de l'adresse demandée — la taille d'une réponse compressée renseigne qui observe le
  réseau.
- Rien de ce que le serveur garde en mémoire ne doit grossir avec ce qu'envoie un inconnu : `/icons/**`, le manifeste,
  `/offline.html`, `/sw.js` et `/favicon.png` sont lus sans session. Les fichiers statiques (`config/SpaWebConfig`)
  restent en `resourceChain(false)` : la mémoire des emplacements de Spring (`CachingResourceResolver`) retient une
  entrée par adresse demandée, sans borne ; test `config/StaticFilesMemoryTests`.

## 6. Modes globaux

- Environnement de développement (`ORG_ENVIRONMENT=dev`) : aucun e-mail ne doit partir vers un membre, même après import
  des données de production. Le garde-fou est `MailEnvironmentGuard`, appelé par `GraphMailSender`, seule classe qui
  implémente `MailSender` (vérifié par `MailDigestTests`) : un envoi qui contournerait `MailSender` le contournerait.
  Le dev partage l'identité managée et l'inscription Entra ID de la production : ce n'est pas un bac à sable de sécurité.

- Lecture seule (`ReadOnlyModeFilter`) : la liste des chemins exemptés est-elle toujours justifiée ?
- Saison terminée : les écritures sur une saison non modifiable sont-elles refusées (`SeasonReadOnlyException`) ?
- Fonctionnalité désactivable par un administrateur : le refus est-il appliqué **par le serveur** sur toutes ses routes ?

## Restituer

Tableau des constats (gravité, fichier, lignes, vulnérabilité, confiance), en ne retenant que ce qui est exploitable et
démontré par la lecture du code ou un test. Pour chaque correction : un test qui échouait avant. Un test MockMvc ne
suffit pas toujours : il ne suit pas les transmissions vers les pages d'erreur du serveur réel (exemple corrigé : les
écritures refusées par `SecurityConfig` répondaient 405 au lieu de 403 ; voir `AccessDeniedTests` et le skill
`app-verification-ui`, « Codes de refus »).

## 7. Abus par un compte légitime (`safety/`)

- Toute action qu'un simple membre peut répéter (envoi d'e-mail, notification des autres, création de lignes, dépôt de
  photos) a une **limite par personne, comptée en base** par `ActivityMonitor.count` / `record` (table `member_activity`),
  jamais en mémoire ni par ressource : une limite « par sondage » se contourne en créant un autre sondage. Une limite
  comptée sur des lignes que l'auteur peut supprimer se contourne aussi : les envois de la messagerie sont comptés dans
  `member_activity` (`CHAT_MESSAGE`, `CHAT_PHOTO`), pas sur `chat_messages`, qu'un groupe supprimé emporte. La création
  de groupes (`ChatService.MEMBER_GROUPS_PER_HOUR`) et les réactions aux photos sont bornées de la même façon.
- Au dépassement : `monitor.alert(compte, Signal.…, phrase écrite par l'application)` puis `IllegalArgumentException` avec
  un message en français. L'alerte part par e-mail aux administrateurs, au plus une par compte, par signal et par heure ;
  son texte ne contient **jamais** de contenu saisi. Compteurs et alertes sont écrits dans leur propre transaction.
- L'Historique ne purge jamais une modification de moins de 30 jours (`ChangeLogService.prune`) : ne pas revenir à une
  purge au nombre, que l'auteur déclenche lui-même.
- Refus comptés par `RefusalMonitorFilter` (403, 404 sur une écriture) et par `SecurityConfig.accessDeniedHandler` ; un
  filtre dont le refus est attendu pour tout le monde pose l'attribut `ApiPaths.EXPECTED_REFUSAL`.
- Une rubrique masquée **sur ordinateur et sur smartphone** (`hiddenNav` et `hiddenNavMobile`) refuse les écritures par
  l'API si ses routes figurent dans `HiddenNavFilter.ROUTES` : y ajouter
  les routes d'une nouvelle rubrique autonome. La comptabilité n'y figure pas : masquée sur les deux appareils, elle
  est fermée au bureau par sa propre règle, lecture comprise (4 ter). Seule exception, `HiddenNavFilter.SHARED_FOLDERS` (Documents masqué : le
  fichier joint de la messagerie et d'un compte rendu passe, tant que cet écran reste affiché) : quand un écran affiché
  appelle les routes d'un onglet masqué, ne rouvrir que ces appels, avec un test du refus du reste.
- Favoris personnels (`/api/me/favorites`, paquet `favorite/`) : hors des routes de `HiddenNavFilter` ; c'est
  `FavoriteService.masked()` qui applique la même règle — un type dont l'onglet est masqué partout n'est ni ajouté (403,
  avant toute recherche de l'élément) ni rendu dans le bloc de l'Accueil, sauf aux administrateurs, « Vue comme un
  rôle » comprise. Une ligne du bloc ne porte que ce que l'écran de l'élément montre à un simple membre ; un type
  réservé à un rôle devrait vérifier ce rôle à l'ajout ET à la lecture (`FavoritesTests` : les cinq types masquables,
  champ par champ).
- Annulation par l'auteur (`/api/my-changes`, `ChangeLogService.undoOwn`) : jamais l'action d'un autre (404), jamais
  forcée, jamais au-delà de ce que la lecture seule, la saison, le rôle et le délai de 24 heures permettent, jamais une
  création dont dépendent des lignes d'autrui (l'annulation les supprimerait en cascade). Tout assouplissement se
  prouve par un refus dans `history/OwnUndoTests`. L'image de profil (`/api/avatars`) est visible de tous les
  membres : l'annuaire ne porte ni image ni identifiant de compte, et seul un contenu reconnu comme image est servi.
- L'identité affichée aux autres (vote, signature d'e-mail) vient du lien entre le compte et une personne parmi les
  membres (`user_member_links.person_id`) : seul un administrateur le fixe (`/api/member-links`), et rien ne se
  devine ni ne se rapproche par le nom (un compte nommé comme un membre n'en prend pas l'identité). Ne pas rouvrir de
  route par laquelle un compte choisirait lui-même son membre (l'ancien « Je suis : … », `PUT /api/me/member`, a été
  retiré).
