---
name: app-android
description: Application Android de Gestion Association (WebView Kotlin, dossier android/) - construire l'APK de production ou de test local, numéro de version, geste retour, liens des notifications, sélecteur de fichiers et appareil photo, ce qui impose ou non de reconstruire l'APK. À utiliser pour toute demande touchant l'application du téléphone, ou pour savoir si un changement web l'affecte.
---

# Application Android (`android/`, paquet `asso.gestion.app`)

Une `WebView` qui affiche le site de l'association (adresse donnée à la construction) : **presque toute évolution est purement web** et arrive sur les
téléphones au prochain déploiement du serveur, sans nouvel APK. L'APK est distribué à la main (pas de Google Play) :
ne le reconstruire que si le code Kotlin, le manifeste ou les ressources Android changent — mais **le reconstruire
alors dans la même demande, production et dev** (« Quand reconstruire », plus bas).

## Fichiers

| Fichier | Rôle |
|---|---|
| `app/src/main/java/…/MainActivity.kt` | WebView, connexion Microsoft, geste retour, choix de fichier / photo, téléchargements, ponts JavaScript |
| `…/OrgNotifications.kt`, `NotificationWorker.kt`, `OrgPush.kt` | Notifications : lecture de `/api/device/notifications`, réveil par push (FCM, sans contenu) |
| `…/OrgProtocol.kt` (test `app/src/test/…/OrgProtocolTest.kt`) | Noms annoncés au site et au serveur : agent utilisateur, pont, événements, en-tête de l'appareil |
| `app/src/main/AndroidManifest.xml`, `res/xml/file_paths.xml` | Autorisations, `FileProvider`, `queries` |
| `app/build.gradle.kts` | `versionCode` / `versionName` ; réglages de construction, propriétés `-PORG_…` : adresse du serveur (`ORG_APP_URL`, obligatoire), page de départ (`ORG_START_PATH`), variante (`ORG_VARIANT` : `prod`, `local`, `dev`), nom sous l'icône (`ORG_SHORT_NAME`), identifiant (`ORG_ANDROID_APP_ID`) ; pour une application déjà distribuée sous d'autres noms : fichier de préférences des notifications (`ORG_ANDROID_PREFS_NAME`), canal de notification (`ORG_ANDROID_CHANNEL_ID`), dossier de ressources hors du dépôt (`ORG_ANDROID_BRANDING_DIR`, chemin absolu — un chemin relatif est refusé : `res/…` et, facultatif, un fragment `AndroidManifest.xml`, ajoutés aux constructions `debug` et `release`, où ils l'emportent sur ceux du dépôt — jamais à `main` : « Duplicate resources »). Sans réglage : « Asso », identifiant `asso.gestion.app`, préférences `org_notifications`, canal `org_rappels`, icônes et textes du dépôt. Tâche `:app:reglages` : affiche les réglages retenus |
| `scripts/android/tests/reglages.sh` | Test des réglages avec le vrai Gradle (quelques minutes) : valeurs par défaut, réglages d'une association, refus, sans compiler ; puis un APK de débogage construit avec un faux dossier de ressources, et sans lui |
| `scripts/android/tests/adresse.sh` | `build-apk.sh` sans adresse du serveur : refus immédiat, rien de téléchargé ni de créé (quelques secondes, sans outils Android) |
| `scripts/android/emplacement-config.sh` (test `scripts/android/tests/emplacement-cle.sh`) | Où `build-apk.sh` et `setup-push.sh` trouvent la clé de signature, son mot de passe et `google-services.json` : `.config/gestion-association/` du dépôt, sinon `~/.config/gestion-association/`. Test à faux outils et fausses clés (quelques secondes) |
| `scripts/android/emplacement-config.sh`, fonction `reglages_locaux` (test `scripts/android/tests/reglages-locaux.sh`) | Réglages de l'association lus dans un fichier local, `android.env` (même dossier de configuration ; `ORG_ANDROID_ENV_FILE` en désigne un autre, `/dev/null` : aucun) : lignes `ORG_<NOM>=<valeur>` lues comme des données, jamais exécutées ; toute autre ligne (hors commentaire `#` et ligne vide : `export …`, espaces autour de `=`, minuscules) arrête le script, code 2, en nommant le fichier et le numéro de ligne ; le terminal l'emporte ; seuls les NOMS repris sont affichés — aucun secret dans ce fichier. `build-apk.sh`, `test-local.sh` et `setup-push.sh` l'appellent en premier. Le test (faux outils, quelques secondes) couvre aussi `ORG_APK_NAME`, `ORG_KEY_ALIAS` et le dossier de ressources ; tout test qui lance un de ces trois scripts pose `ORG_ANDROID_ENV_FILE=/dev/null` pour ne pas dépendre du poste |
| `scripts/android/icones.sh` (test `scripts/android/tests/icones.sh`) | Icônes de lancement et `res/drawable/logo.png` d'une association, produits à partir d'un logo (`<logo.png \| logo.svg> [dossier]`, ImageMagick) et écrits dans son dossier de ressources (hors dépôt) ; un dossier qui porte des fichiers suivis par git est refusé |

## Ce que l'application attend de la page web (à ne pas casser)

- **Geste / bouton retour** : un script de `MainActivity` clique, dans l'ordre, sur `.modal-close` ou `.overlay-close`
  de la fenêtre du dessus, `.menu-backdrop`, `.main .sp-back-hook` (dossier parent des documents),
  `.notes-mobile-back button` (retour d'un écran en profondeur), puis revient à `#/home`, puis quitte (un administrateur, arrivé sur
  Administration › Vue d'ensemble, passe donc par l'Accueil avant de quitter : l'écran d'arrivée ne se choisit qu'au
  chargement de la page, jamais au retour sur `#/home`). Un nouvel écran
  en profondeur réutilise donc `.notes-mobile-back` : aucun APK à refaire. Le retour à l'**écran précédent** passe par le
  même sélecteur : la coquille pose après `<main>` un bouton masqué `.notes-mobile-back.nav-back-hook`
  (`NavService.back()`), présent tant qu'un écran précède celui affiché ; il doit rester **après** les boutons des écrans
  en profondeur dans le document.
- **Liens des notifications** : `ouvrir=<écran>&id=<n>`, limités aux caractères `A-Z a-z 0-9 = & _ -` (200 au plus),
  ouverts comme `/?ouvrir=…` et traités par `deep-link.service.ts`.
- **Notifications** : l'application affiche la liste rendue par `/api/device/notifications` sans rien supposer du compte.
  Le choix des comptes servis (tous ceux ouverts sur le téléphone, mention « — compte de … ») est fait par le serveur
  (`DeviceNotificationService`) ; la page réenregistre l'appareil à chaque ouverture et à chaque changement de compte
  (`AndroidNotificationsService.start()`). Faire évoluer ces règles ne demande donc pas de nouvel APK.
- Agent utilisateur `OrgAppAndroid/<version>` (`utils/android.ts` : `isAndroidApp()`), événements `org:resume` (retour
  au premier plan) et `org:notifications`, pont `OrgAndroid` (téléchargements, notifications), en-tête `X-Org-Device`
  des appels faits hors de la page, clé `org` du signal push. Ces noms lient l'APK, le site (`utils/android.ts`) et
  le serveur (`DeviceNotificationController`, `AuthController`, `FcmPushSender`), qui se mettent à jour séparément :
  en renommer un casserait les applications déjà installées. Un nouveau nom s'ajoute à côté de l'ancien, qui ne se
  retire que lorsque plus aucun téléphone n'a l'ancienne application.
- **Tirer l'écran pour l'actualiser** : c'est la page qui le fait (`shell/pull-refresh.component.ts` : elle observe
  le geste et relit ses données), pas l'application — ne pas ajouter de `SwipeRefreshLayout` ni recharger la WebView
  (le geste serait pris deux fois, et toute l'application rechargée). Aucun APK à refaire pour ce geste.
- Choix d'un fichier `<input type="file">` : `accept="image/*"` propose l'appareil photo **seulement si** une
  application du téléphone répond à `ACTION_IMAGE_CAPTURE` ; sinon la galerie s'ouvre directement. Un appareil photo
  intégré par `getUserMedia` a été essayé puis retiré à la demande de l'utilisateur : ne pas le réintroduire sans demande.

## Construire

```bash
./scripts/android/build-apk.sh https://association.example # → android/asso.apk (production ; l'adresse est obligatoire)
./scripts/android/test-local.sh [admin|bureau|membre]     # → android/asso-local.apk, installé à côté, serveur local
./scripts/android/build-apk.sh --dev [URL]                # → android/asso-dev.apk, application de dev Azure
```

- **Réglages de l'association sans rien retaper** : `.config/gestion-association/android.env` (ignoré par git), une ligne
  `ORG_<NOM>=<valeur>` par réglage (`ORG_APP_URL`, `ORG_SHORT_NAME`, `ORG_ANDROID_APP_ID`, `ORG_KEY_ALIAS`,
  `ORG_ANDROID_PREFS_NAME`, `ORG_ANDROID_CHANNEL_ID`, `ORG_APK_NAME`…) : `build-apk.sh` se lance alors sans argument.
  `ORG_KEY_ALIAS` : alias de la clé du dossier de configuration (défaut `gestionassociation`). `ORG_APK_NAME` : nom des
  fichiers produits (défaut `asso` → `asso.apk`, `asso-dev.apk`, `asso-local.apk`). Le dossier
  `.config/gestion-association/android/` (ressources de l'association), s'il existe, est transmis à Gradle
  (`ORG_ANDROID_BRANDING_DIR`, toujours en chemin absolu). L'assistant ne lit pas ce fichier : il ne porte aucun secret,
  mais `.config/` voisine avec la clé (un `test -f` suffit).

- La chaîne d'outils (JDK 21, SDK Android) est téléchargée si besoin (`ORG_ANDROID_TOOLCHAIN` pour en
  choisir le dossier, `GRADLE_USER_HOME` pour celui de Gradle : ce sont des outils, pas des fichiers de
  configuration), Gradle par le lanceur versionné `android/gradlew`.
- **Clé de signature** (`android-release.jks`) et son mot de passe (`android-release.pass`), toujours pris ensemble :
  `build-apk.sh` les cherche dans **`.config/gestion-association/` du dépôt** (dossier `.config/` ignoré par git,
  absent de l'image Docker, visible dans le bac à sable d'un assistant), sinon dans `~/.config/gestion-association/`
  (et `$XDG_CONFIG_HOME/gestion-association/` s'il est défini : une clé n'est créée que si aucun des trois n'en a) ;
  `ORG_KEYSTORE_FILE` et ses compagnes passent avant. Les scripts s'en servent ; l'assistant,
  lui, ne lit, n'affiche, ne copie et ne versionne **jamais** ces fichiers (un `test -f` pour savoir s'ils existent
  suffit). Vérifier sans cette clé : `cd android && ./gradlew testDebugUnitTest assembleDebug
  -PORG_APP_URL=https://association.example` (toute commande Gradle demande l'adresse du serveur ; APK de
  débogage, non distribuable), puis `aapt dump badging` sur l'APK (identifiant, version, nom).
- **Mise à jour par-dessus l'application installée, sans désinstallation ni perte** (session, comptes mémorisés,
  réglages, jeton de l'appareil) : même identifiant (`ORG_ANDROID_APP_ID`, à ne plus changer une fois l'application
  distribuée), même clé de signature, `versionCode` supérieur. Un autre identifiant = une autre application, installée
  à côté.
  `build-apk.sh` le contrôle face à l'APK précédent resté à sa place et l'annonce en dernière ligne
  (`scripts/android/verifier-mise-a-jour.sh <ancien.apk> <nouveau.apk>`, test `scripts/android/tests/mise-a-jour.sh`).
- **Noms retenus par les téléphones, à ne plus renommer une fois l'application distribuée** (liste commentée en tête
  de `OrgNotifications.kt`) : identifiant de l'application, paquet du code `asso.gestion.app`, classes `MainActivity`,
  `NotificationWorker`, `NotificationActionWorker`, `PushTokenWorker`, `NotificationActionReceiver`, noms des
  préférences, du canal de notification et des travaux programmés, actions et extras des notifications, autorité
  `<identifiant>.files`. Les renommer ferait perdre le jeton de l'appareil, les réglages du canal ou doublerait les
  travaux programmés.
- **Quand reconstruire** : dès qu'une demande change le code Kotlin, le manifeste, les ressources Android ou
  `app/build.gradle.kts`, construire **dans la même demande** l'APK de production et, si l'environnement de
  développement existe, celui de dev (première et troisième commandes ci-dessus), et contrôler la dernière ligne de
  `build-apk.sh` (mise à jour sans désinstallation). Les APK sont ignorés par git : seul le numéro de version se
  commite.
- **Jamais avec une autre clé de signature.** La clé se trouve désormais dans `.config/gestion-association/` du
  dépôt : l'assistant peut donc construire les APK signés depuis le dossier du dépôt, même dans un bac à sable où
  `~/.config` est absent. `build-apk.sh` **s'arrête**, avant tout téléchargement, si la clé existe aux deux endroits
  et diffère, ou si la clé et son mot de passe sont dépareillés ; sa ligne « ▶ Clé de signature : … » dit laquelle il
  emploie. Il ne **crée** une clé que s'il n'en trouve nulle part — ce qui arrive dans une copie de travail ou un
  clone neuf, qui n'ont pas de `.config/` : pour une application déjà distribuée, l'APK ne mettrait plus à jour
  l'application installée. Avant de lancer `build-apk.sh`, s'assurer donc que la clé est là
  (`test -f .config/gestion-association/android-release.jks`, depuis la racine du dépôt où l'on construit) ; sinon
  ne pas le lancer, sauf s'il s'agit de la toute première construction de l'application (la clé créée est alors à
  sauvegarder hors du dépôt). Vérifier alors la compilation sans la clé (commande ci-dessus, dans une copie du dossier
  `android/` ; `assembleRelease` signe avec la clé de débogage ; si `gradlew` ne peut pas télécharger Gradle à travers
  un mandataire, employer un Gradle de la même version téléchargé par `curl`), puis demander à l'utilisateur de
  lancer les commandes.
- **Ni sans les réglages, ni sans l'habillage de l'installation.** Même contrôle préalable, au même endroit, pour
  `android.env` (`test -f .config/gestion-association/android.env`, si l'installation en a un : sans lui, identifiant
  et nom par défaut — une autre application) et pour le dossier de ressources — l'**habillage**
  (`test -d .config/gestion-association/android`, si elle en a un ; cherché dans le dépôt, puis dans le dossier
  personnel, comme `android.env`). `build-apk.sh` annonce toujours, avant de compiler, « ▶ Habillage : <dossier> —
  N ressources, fragment de manifeste : oui / non » ou « ▶ Habillage : aucun (apparence générique du dépôt) » :
  **lire cette ligne et la rapporter** — un APK sans l'habillage attendu est bien signé, se pose par-dessus
  l'application installée, mais porte les icônes et les textes neutres et pas le fragment de manifeste. Un dossier
  désigné par `ORG_ANDROID_BRANDING_DIR` et absent ou vide arrête la construction (test
  `scripts/android/tests/reglages-locaux.sh`). Ce dossier peut porter un fragment `AndroidManifest.xml`, **fusionné**
  dans l'APK signé (autorisations, activités, alias…) : il a le pouvoir du code, sans passer par git — le relire
  comme tel, n'y rien ajouter sans qu'on le demande (skill `app-securite`).
- **Versions des outils** (version 1.5.2) : plugin Android Gradle 9.5 et Gradle 9.9 (lanceur
  `android/gradlew`), Kotlin 2.4, JDK 21, `compileSdk 37` (exigé par `androidx.core` 1.19 ; plate-forme
  `platforms;android-37.0`, build-tools 36.0.0), **`targetSdk 35` et `minSdk 26` inchangés** (monter `targetSdk` change
  le comportement sur le téléphone : à essayer sur un appareil). Depuis le plugin 9, Kotlin est compilé par le plugin
  Android lui-même : ne pas remettre `org.jetbrains.kotlin.android` ni `kotlinOptions` (refusés) ; la version de Kotlin
  se fixe dans `android/build.gradle.kts` (`buildscript { … kotlin-gradle-plugin … }`), `resValue(…)` demande
  `buildFeatures { resValues = true }`. Monter une bibliothèque : lire son `minCompileSdk` et comparer les manifestes
  des APK avant / après (`aapt dump xmltree … AndroidManifest.xml` : aucune autorisation ni composant ajouté).
- **Avant de reconstruire** : augmenter `versionCode` (+1) et `versionName` dans `app/build.gradle.kts`, et indiquer la
  nouvelle version dans la réponse. Inutile si ce numéro n'a encore jamais été construit : comparer avec l'APK resté
  dans `android/` (`aapt dump badging android/asso.apk`). La fenêtre « À propos » affiche la version installée.
- Trois variantes installables côte à côte : production, `.local` (« Asso local ») et `.dev` (« Asso dev », environnement de
  développement Azure : sans push ni interrogation en arrière-plan, `BuildConfig.BACKGROUND_POLL` faux). L'hôte des liens
  ouverts par l'application est celui de sa variante (emplacement `appHost` du manifeste) : ne pas le remettre en dur.
- APK local : identifiant suffixé `.local`, HTTP en clair autorisé (le lien d'une notification s'y ouvre en `http`), pas
  de push ; `adb reverse` relie le téléphone au serveur de l'ordinateur. `ORG_START_PATH="/dev-login?as=admin"`
  (variable de `build-apk.sh`, transmise à Gradle par `-PORG_START_PATH` ; la valeur commence par `/`, sinon la
  construction s'arrête) choisit le compte simulé.
- Chaque association construit la sienne : `ORG_SHORT_NAME`, `ORG_ANDROID_APP_ID`, `ORG_APP_URL` (variables du
  terminal ou lignes d'`android.env`, tableau de `docs/android.md`, « Générer l'APK installable »). Les icônes du dépôt
  (`res/mipmap-*/ic_launcher*.png`, `res/drawable/logo.png`) sont neutres et **le restent** : celles d'une
  association vivent hors des fichiers suivis, dans son dossier de ressources (`.config/gestion-association/android/res/…`,
  mêmes noms et dimensions ; `ORG_ANDROID_BRANDING_DIR`, chemin absolu), où elles l'emportent sur celles du dépôt à
  la construction. `scripts/android/icones.sh <logo> [dossier]` les redessine toutes et les écrit dans ce dossier de
  ressources (argument, sinon `ORG_ANDROID_BRANDING_DIR`, sinon `.config/gestion-association/android/` du dépôt) ; il
  refuse d'écrire dans un dossier qui porte des fichiers suivis par git — ne pas contourner ce refus.
  Ne jamais écrire en dur le nom, l'adresse ou l'identifiant d'une association dans le code, ni ajouter ses images
  au dépôt.
- `google-services.json` (copié par `setup-push.sh` dans `.config/gestion-association/` du dépôt ; cherché ensuite
  dans `~/.config/gestion-association/`, puis dans `android/app/`) est le fichier de configuration Firebase : ne pas
  le lire ni le versionner.

## Limites à annoncer

Sans téléphone branché (`adb devices` vide), rien de ce qui est natif n'est vérifiable : le dire explicitement (geste
retour réel, clavier, appareil photo, notifications, push). L'émulation 360 px de Chrome ne remplace pas un téléphone.
