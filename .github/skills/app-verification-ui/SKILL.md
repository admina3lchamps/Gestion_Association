---
name: app-verification-ui
description: Vérifier une modification de Gestion Association dans un vrai navigateur - serveur local sur une base temporaire, comptes simulés (/dev-login), scénario Puppeteer sur ordinateur et smartphone 360 px, accessibilité axe-core WCAG 2.1 AA, débordement horizontal, thème sombre, Firefox. À utiliser après toute modification de l'interface, ou pour reproduire un défaut signalé par un utilisateur.
---

# Vérifier l'interface de Gestion Association en local

Les tests JUnit ne couvrent que le serveur. Toute modification visible se vérifie dans un navigateur piloté, avec le
modèle de script fourni : `.github/skills/app-verification-ui/verifier.mjs`.

## 1. Construire et copier le frontend

```bash
pnpm --dir frontend run build
rm -rf backend/src/main/resources/static/* && cp -r frontend/dist/gestion-association-frontend/browser/* backend/src/main/resources/static/ && cp frontend/dist/gestion-association-frontend/3rdpartylicenses.txt backend/src/main/resources/static/
```

Serveur déjà lancé : copier aussi dans `backend/target/classes/static/` (il sert les fichiers de `target/`).

## 2. Lancer un serveur local isolé

Ne pas utiliser le port 8080 ni la base `backend/data/local.*` : ce sont ceux de l'utilisateur.

```bash
mkdir -p /tmp/asso-verif && rm -f /tmp/asso-verif/*
ORG_TEST_DB_URL="jdbc:h2:file:/tmp/asso-verif/local;DB_CLOSE_DELAY=-1;AUTO_SERVER=TRUE" \
  ./scripts/dev/run-local.sh --no-build --port 18088        # en tâche de fond ; prêt quand http://localhost:18088/ répond (401)
```

- Base neuve = données de démonstration fictives (saison en cours, événements, tâches). Certains événements à venir y ont pour responsable
  global « À définir » : en attribuer un par l'API (`PUT /api/events/{id}`, compte bureau) si le scénario en a besoin.
- Comptes simulés : `/dev-login?as=admin`, `bureau`, `membre` (identifiants `<rôle>@association.example`, noms
  « Test admin »…). `as=invite` est un compte **sans aucun droit** : il n'affiche pas l'application mais la page
  « Accès refusé » (utile seulement pour vérifier ce refus). Un compte n'existe pour les autres (listes de personnes)
  qu'après avoir ouvert l'application.
- Pas de SharePoint, d'e-mail ni de push en local : le dire dans la réponse, ne pas prétendre les avoir vérifiés.
  Exception : la galerie photos (Échanges › Photos) fonctionne en local sur un stockage en mémoire
  (`InMemoryPhotoStore`), vidé à l'arrêt du serveur ; les vraies vignettes et les droits SharePoint restent à vérifier
  sur l'environnement de dev. De même les justificatifs de la comptabilité (`InMemoryReceiptStore`) : le dépôt au nom
  de l'application dans le dossier réservé de SharePoint reste à vérifier sur l'environnement de dev. De même encore
  l'export hebdomadaire de la comptabilité (`InMemoryExportArchive`) : « Exporter maintenant » (Administration ›
  Sauvegarde) y dépose en mémoire, rien n'y est planifié ; ce que le serveur local ne produit pas — erreur de
  SharePoint, environnement de développement, SharePoint absent — se montre en simulant la réponse de
  `/api/backup/accounting-export` (`page.setRequestInterception`, Chrome), le vrai dépôt sur l'environnement de dev.
- Sur une base neuve, la comptabilité n'est ouverte qu'aux administrateurs, et vide : l'ouvrir au bureau avec le
  compte administrateur en affichant son onglet (Administration › Accès et affichage › « Menus et onglets », ou
  `api(admin, 'PUT', '/api/settings', { navMask: { device: 'desktop', key: 'bureau:accounting', hidden: false } })` —
  de même avec `'mobile'` pour le smartphone —, ce qui crée aussi les comptes et natures de départ) ; le serveur local a une clé de chiffrement de test.
- À la fin : arrêter le serveur (par son identifiant de processus) et supprimer `/tmp/asso-verif`.
- **Agent en bac à sable** (commandes isolées) : chaque commande a son propre réseau et ne voit ni `~/.maven` ni
  `/opt/google/chrome`. Lancer alors le serveur et le scénario **dans la même commande** (un script qui démarre le
  serveur en arrière-plan, attend le 401, lance `node`, puis arrête le serveur), avec un Maven décompressé dans `/tmp`
  (`ORG_MVN`, proxy et certificats de l'environnement) et un Chrome installé par
  `npx @puppeteer/browsers install chrome@stable --path /tmp/…` (variable `CHROME`).
- Smartphone : avant un vrai clic sur un élément du bas de l'écran, le faire défiler au centre
  (`scrollIntoView({ block: 'center' })`) : sinon le clic tombe sur la barre du bas.

## 3. Écrire le scénario

Dépendances hors du dépôt (ne rien ajouter à `frontend/package.json`) :

```bash
mkdir -p /tmp/asso-ui-check && cd /tmp/asso-ui-check && npm init -y >/dev/null && npm install puppeteer-core axe-core
cp <dépôt>/.github/skills/app-verification-ui/verifier.mjs ./scenario.mjs      # puis l'adapter
node scenario.mjs
```

Le modèle fournit : `session(as, viewport)` (un contexte de navigateur par compte, fenêtres de démarrage fermées),
`go(page, '#/rubrique/sous-rubrique')`, `clickText`, `fill` (champ Angular), `api` (appel `fetch` avec le jeton CSRF),
`axe(page, libellé)` (WCAG 2.1 A/AA + débordement horizontal) et `check(condition, libellé)`.

À vérifier systématiquement :

1. le parcours demandé, **avec deux comptes** quand la fonctionnalité concerne plusieurs personnes ou des droits ;
2. **ordinateur 1366 × 820 et smartphone 360 × 760** (`isMobile: true, hasTouch: true`) ;
3. `axe` sur chaque écran et chaque fenêtre ouverte ; aucun débordement horizontal ;
4. les refus du serveur, pas seulement l'absence du bouton : appeler la route interdite avec `api(…)`, vérifier le code
   (voir « Codes de refus » ci-dessous) **et que la donnée n'a pas changé** ;
5. une capture d'écran par écran nouveau, **regardée** (alignements, textes coupés, éléments recouverts) ;
6. thème sombre quand des couleurs sont ajoutées : le thème d'un compte neuf est « Auto », il suffit donc de
   `await page.emulateMediaFeatures([{ name: 'prefers-color-scheme', value: 'dark' }])` puis de recharger ; contrôler que
   le fond calculé de `body` est bien sombre avant de conclure (un choix clair / sombre est gardé par le navigateur,
   champ `dark` de la clé `localStorage` `org.appearance.desktop` ou `.mobile` : un navigateur neuf n'en a pas) ;
7. **Firefox** (`puppeteer.launch({ browser: 'firefox', executablePath: '/usr/bin/firefox' })`) dès qu'un `*ngFor` produit
   des boutons, cases ou lignes cliquables ; utiliser alors de vrais clics (`page.click`, `elementHandle.click()`), pas
   `element.click()` dans `evaluate`, qui ne reproduit pas la séquence mousedown / mouseup.

## Codes de refus

Mesurés sur le serveur lancé par `run-local.sh` :

| Refus | Réponse |
|---|---|
| Règle de `SecurityConfig` sur `/api/**` (rôle insuffisant, jeton CSRF absent) | 403 JSON (`{"status":403,"error":"Forbidden",…}`, sans message) |
| Refus décidé par un service (`ResponseStatusException`) | 403 / 404 (JSON, sans message) |
| Lecture seule, « Vue comme » (filtres) | 403 `{"message": …}` |
| `IllegalArgumentException` | 400 `{"message": …}` |
| Sans connexion, sur `/api/**` | 401 |
| Compte sans droit, hors API | page HTML « Accès refusé » (403) |

Un test MockMvc ne suit pas les transmissions (`forward`) vers une page d'erreur : il peut voir 403 là où le serveur réel
répond autre chose. C'est arrivé (écritures refusées en 405 au lieu de 403, corrigé dans
`SecurityConfig.accessDeniedHandler`, test `AccessDeniedTests` avec `forwardedUrl(null)`). Pour un refus, vérifier donc
sur le serveur réel le code **et** l'absence d'effet.

## Pièges

- Écritures par `curl` : le jeton CSRF manque. Passer par l'interface ou par `api(page, 'PUT', url, corps)`.
- Un scénario qui écrit suppose la base de démonstration neuve : ne pas en enchaîner deux sur le même serveur
  (le second trouverait les données du premier) — arrêter le serveur, vider la base temporaire, relancer.
- Un clic réel peut être intercepté par un élément superposé (message temporaire, fond de menu) : c'est aussi ce que
  subirait l'utilisateur — corriger l'interface plutôt que contourner avec `evaluate`.
- La relève de la messagerie est de 3 s (fil) et 6 s (liste) : attendre en conséquence avant de vérifier une réception.
- Le navigateur sans interface déclare `hover: none` : les éléments révélés au survol sont affichés.
- Firefox avec plusieurs comptes : un onglet d'arrière-plan est ralenti, un vrai clic peut n'être traité qu'après la
  vérification. Appeler `page.bringToFront()` avant d'agir sur une page et attendre l'effet (`waitForSelector`,
  `waitForFunction`) plutôt qu'un délai fixe. `axe` et `emulateMediaFeatures` (thème sombre) ne fonctionnent pas avec ce
  pilote : les faire sous Chrome.
- Firefox, après `bringToFront()` : la page relit aussitôt ses réglages (retour au premier plan). Une adresse changée
  pendant cette relecture (`location.hash = …`) peut être défaite : la réponse des réglages arrive avant l'événement
  `hashchange`, et `NavService.ensureAllowed` remet l'adresse de l'écran affiché — l'écran demandé ne s'ouvre pas
  (environ un passage sur six en local, sans rien dans la console). Attendre la fin de la relecture avant de changer
  l'adresse : `await page.waitForNetworkIdle({ idleTime: 250 })` juste après `bringToFront()`.
- Réglage changé par un autre compte : l'application ouverte le relit au retour au premier plan (événement
  `visibilitychange`) et en changeant d'écran après 15 s ; attendre que l'enregistrement soit fait côté serveur avant.
- Animations : un compte neuf les joue (réglage de départ « Activées »), même si le navigateur demande de les réduire —
  `emulateMediaFeatures([{ name: 'prefers-reduced-motion', value: 'reduce' }])` ne les coupe donc plus. Pour une capture
  ou une mesure stable (la vague du message d'accueil dure environ 2 s), enregistrer d'abord le réglage « Réduites » du
  compte, puis recharger : `api(page, 'PUT', '/api/me/appearance', { device: 'desktop', appearance: { motion: 'reduced' } })`
  (`'mobile'` sur smartphone ; l'enregistrement de l'appareil est remplacé en entier), comme le fait
  `scripts/dev/captures-readme.mjs`.
- Saisie au clavier dans un champ de date (`app-date-input`) : vider le champ puis taper aussitôt, à la vitesse d'une
  machine, fait perdre le premier caractère (l'écran se redessine une fois par image, et remet alors le champ vidé).
  Marquer une courte pause après l'effacement et taper avec un délai : `page.keyboard.type(texte, { delay: 25 })`.
- Écran qui garde l'ancien contenu pendant qu'il en lit un autre (Comptabilité : changement d'exercice ou de
  comptabilité) : pour éprouver les réponses qui se croisent, retarder ou faire échouer une requête par
  `page.setRequestInterception(true)` (Chrome), puis vérifier ce qui reste affiché une fois toutes les réponses
  arrivées. Quand l'ordre des réponses compte (deux enregistrements en route, un troisième en attente), ne pas compter
  sur des délais : **retenir** les requêtes dans un tableau et les relâcher une à une (`request.continue()`), en
  contrôlant l'écran entre chacune.
- Réponses simulées (`page.setRequestInterception(true)` et un écouteur `request`) : avant de rendre la main au
  serveur (`setRequestInterception(false)`), retirer l'écouteur (`page.off('request', écouteur)`) — sinon la requête
  suivante lève « Request Interception is not enabled » et arrête le scénario.
- Comptabilité sur smartphone : la comptabilité et la rubrique se choisissent dans des listes
  (`select.acc-book-select`, `select.acc-view-select`), les puces et les onglets n'existent que sur ordinateur — un
  scénario commun aux deux choisit dans la liste quand elle est là, clique l'onglet sinon. Les champs de montant sont
  des champs de texte : les repérer par leur nom (`input[aria-label^="Solde de départ"]`), pas par `type=number`.
- Flèche « Annuler » (`.undo-btn`) cliquée aussitôt après un enregistrement : la confirmation (`window.confirm`)
  n'arrive qu'après la relecture de la dernière action — attendre le dialogue (événement `dialog` de la page) avant
  de contrôler son texte, plutôt que de le lire juste après le clic.
- Firefox, plusieurs comptes : `page.waitForFunction` n'aboutit pas dans un onglet d'arrière-plan (la condition y est
  réévaluée à chaque image, et un onglet caché n'en dessine pas) — une condition déjà vraie y « dépasse le délai ».
  `page.bringToFront()` avant toute suite d'actions sur une page, y compris avant de la recharger.
- Planning › Liste : un filtre rapide posé **dans l'écran** ne déplie pas les activités repliées à l'arrivée (seul un
  lien qui pose le filtre avant d'arriver les laisse dépliées) ; un scénario déplie l'activité visée
  (`.ev-card[data-event-id] .ev-toggle`) avant d'y chercher une ligne.
- Mesurer l'ouverture de l'application (compression, fichiers gardés par l'appareil) : sous Chrome, session du
  protocole (`page.createCDPSession()`), `Network.emulateNetworkConditions` (4G lente : 150 ms, 1,6 Mbit/s) et
  `Emulation.setCPUThrottlingRate` (4), puis le temps jusqu'à `.home-greeting` **à froid** (`Network.clearBrowserCache`
  avant) et **à chaud** (sans) ; `Network.loadingFinished` donne les octets reçus de chaque demande. Animations du
  compte « Réduites » d'abord, plusieurs passes. Les en-têtes eux-mêmes sont tenus par `StaticFilesDeliveryTests`.
- **Texte agrandi par le téléphone** (taille de police d'Android : zoom de texte de la WebView) : les glyphes
  grandissent, pas la mise en page — ce que ne reproduisent ni la taille du texte de l'application (qui agrandit
  aussi les longueurs en `rem`), ni un zoom de page. Sous Chrome : lancer le navigateur avec
  `--blink-settings=textAutosizingEnabled=true,accessibilityFontScaleFactor=1.01`, émulation smartphone
  (`isMobile: true`), `page.setBypassCSP(true)` avant la navigation, puis ajouter à la page la feuille
  `html { -webkit-text-size-adjust: 145%; text-size-adjust: 145%; }` (à remettre après chaque rechargement), et
  contrôler l'agrandissement obtenu : largeur d'un texte dans la page, rapportée à sa largeur dans un `<canvas>`.
  Firefox ne le reproduit pas (son zoom du texte agrandit aussi les longueurs en `rem`). Jouer aussi des largeurs de
  grand téléphone — 412, 480, 493 px — et pas seulement 360 : une grille `auto-fit` y change de nombre de colonnes,
  et un élément prévu « à droite » se retrouve à gauche (liste « Réglages » de la comptabilité, coupée sur un écran
  de 493 px à texte agrandi alors qu'elle tenait à 360 px, à 100 comme à 150 %).
- **Un vrai clic de souris dure** : `page.click()` et `page.mouse.click()` enchaînent appui et relâchement dans la
  même image, et ne voient pas un **clic perdu** — ce qui se passe quand l'écran bouge sous le pointeur entre l'appui
  et le relâchement (une liste qui se replie au `focusout` et rend sa hauteur à la page : le clic part alors à
  l'ancêtre commun, pas au bouton visé). Pour tout élément qui réagit à l'appui ou au départ du foyer, jouer aussi
  `page.mouse.move(x, y)`, `page.mouse.down()`, une attente de 150 à 200 ms, `page.mouse.up()`, et vérifier que
  l'action demandée a eu lieu (filtres de la comptabilité : liste dépliée, page défilée, clic sur un autre bouton).
- **Barre de défilement de Firefox** : dans une liste qui défile, elle se pose **par-dessus** le bord droit des lignes
  sans prendre de place (`clientWidth` = `offsetWidth` moins les bords) ; `elementFromPoint` y rend la liste, pas la
  ligne. Une sonde « la ligne s'atteint à ses deux bouts » doit en tenir compte (essayer juste à côté de la barre),
  sans s'affaiblir pour Chrome, qui lui laisse sa place.
- **Sans `CloseWatcher`** (Safari, Firefox étroit) le retour du téléphone passe par l'historique : rejouer les gestes
  qui replient une liste ou une fenêtre **et** changent d'écran dans une session où `window.CloseWatcher` est retiré
  avant le chargement (`evaluateOnNewDocument`), et vérifier que l'écran demandé s'ouvre **et y reste**.
- **Ce qui reste déplié pendant qu'on y choisit** (liste d'un filtre de la comptabilité) : relever, dans la page, la
  place du bouton, de la liste et de **chacune de ses lignes** avant un vrai choix, après, puis une fois le choix
  retiré — avec les libellés les plus longs, à grand texte, sur écran étroit et sur écran large. Un texte qui passe
  en gras (solde marqué, ligne « Tous… ») y prend une ligne de plus, un bouton qui paraît dans une barre y pousse ses
  voisins : tout glisse sous le doigt, sans qu'aucun contrôle de contenu ne le voie. Chercher le cas par la mesure
  (rétrécir l'écran ou agrandir le texte pas à pas jusqu'à ce que le texte prenne une ligne de plus en gras).
- **Un style changé par script ne se mesure pas dans la même tâche** quand les animations sont réduites :
  `styles.css` fait de tout changement une transition de 0,01 ms, qui ne prend effet qu'à l'image suivante —
  `getComputedStyle` et les mesures rendent encore l'ancienne valeur. Pour mesurer « et si ce texte n'était pas en
  gras » : poser `transition: none` du même geste, ou attendre deux images ; et attendre de même après l'avoir remis.
- **Retour à la ligne mal placé** (une unité seule au début d'une ligne : « … · dans 8 » puis « j ») : il n'apparaît
  qu'à quelques largeurs (412 à 430 px pour le libellé signalé, pas à 360 px). Balayer les largeurs de 320 à 480 px,
  par pas de 2, à 100 et 150 %, et compter les lignes qu'occupe le libellé (`Range.getClientRects()` sur son
  texte) — une capture à 360 px ne le montre pas. Pour tous les écrans : relever dans la page tout texte où un
  chiffre est suivi d'une espace ordinaire puis d'une unité (parcours des nœuds de texte, par bloc).
- **Gestes du doigt** (`page.touchscreen.touchStart`, `touchMove`, `touchEnd` ; émulation smartphone `hasTouch`) :
  - Chrome, après un glissement **de côté** : la page voit un doigt « fantôme » resté posé dans tous les gestes
    suivants (`e.touches.length` vaut 2 dès le `touchstart` ; le protocole, lui, n'a plus ce doigt — un
    `Input.dispatchTouchEvent` sans point est refusé), jusqu'au rechargement de la page. Un geste qui exige un seul
    doigt (tirer l'écran pour l'actualiser, changer d'onglet) ne part alors plus, sans aucune erreur. Recharger la
    page après chaque glissement de côté, et relever dans la page le nombre de doigts à chaque `touchstart`
    (`evaluateOnNewDocument`) pour ne pas chercher le défaut dans l'application ;
  - Chrome donne l'appui à l'élément cliquable tout proche du point touché : un point de départ « libre » se choisit
    à 14 px au moins de tout champ ou bouton (`elementFromPoint` autour du point), sinon le geste part du champ ;
  - Chrome ne livre aucun `touchmove` à la page tant que le doigt n'est pas sorti de sa zone de tolérance (le
    premier arrive à 16 px du départ en émulation), et un `preventDefault` ne retient le défilement qu'à partir de
    ce premier événement : s'il passe, la page défile et les suivants ne sont plus « cancelable ». Le défilement
    reste ensuite **accroché au doigt** : un retour du doigt vers le haut, même d'un pixel, fait défiler la page
    d'autant. Un geste joué en ligne droite ne voit rien de cela : jouer aussi des gestes qui reviennent en arrière
    (1, 4, 16 px), qui repassent au-dessus de leur départ, qui dérivent de côté, et relever `scrollY` doigt posé,
    puis après le lâcher ; pour savoir ce que retient un `preventDefault`, journaliser dans la page chaque
    `touchmove` (distance, `cancelable`, `defaultPrevented`, `scrollY`) ;
  - Firefox n'émet d'événements tactiles qu'avec la préférence `dom.w3c_touch_events.enabled: 1`
    (`extraPrefsFirefox`) ; il ne fait pas défiler la page au doigt, et refuse un point hors de l'écran (« move
    target out of bounds ») : garder tout le trajet dans la fenêtre ;
  - retenir une réponse (`setRequestInterception`, Chrome) montre l'état « lecture en cours » aussi longtemps qu'il
    faut pour le mesurer et le capturer ;
  - ce qu'un composant retient (`preventDefault`) se lit aussi sans dépendre du navigateur piloté, par des
    événements tactiles de synthèse envoyés dans la page : `new TouchEvent('touchmove', { bubbles: true, cancelable:
    true, touches: [new Touch({ identifier: 1, target, clientX, clientY })], … })`, `target.dispatchEvent(…)`, puis
    `event.defaultPrevented`. C'est le moyen de jouer un navigateur qui livre tous les `touchmove` dès le premier
    pixel (iPhone : un appui qui glisse de 2 puis 7 px ne doit pas être retenu) ou un second doigt qui se pose.
- Firefox (pilote BiDi) ne rend pas le corps d'une requête : `request.postData()` lève « UnsupportedOperation », et
  dans un écouteur `request` l'exception arrête le scénario net — sans « ✗ », avec seulement les contrôles déjà
  passés. Ne lire le corps que sous Chrome ; et tenir un scénario pour joué en entier **seulement** s'il finit par
  son bilan (« TOUT EST VERT », ou le nombre d'échecs) : « 9 ✓, 0 ✗ » sans bilan est un scénario interrompu.
- Firefox piloté, touche Tab depuis le **dernier élément focalisable** de la page (un champ en bas d'un écran sans
  rien de cliquable dessous) : le foyer sort du document vers l'interface du navigateur, et la page reste inactive
  (`document.hasFocus()` faux) — ni `focus` ni `blur` n'y sont plus émis, un clic synthétique ne la réactive pas,
  seul un second Tab y revient. Symptôme : une saisie sur deux « n'est pas enregistrée » (champ validé à son
  `blur`). Ce n'est pas un défaut de l'application (un vrai clic réactive la page) : sous Firefox, quitter un tel
  champ par Entrée ou par un clic ailleurs, et relever `document.hasFocus()` en cas de doute.
- Le texte des choix d'une liste native (`option`) n'est pas dans `innerText` sous Firefox (il l'est sous Chrome) :
  pour savoir si un texte « est à l'écran », chercher aussi dans les `option`.
- Les captures et scénarios restent hors du dépôt — sauf les captures du README (`docs/captures/`, section « Aperçu »),
  refaites par `scripts/dev/captures-readme.mjs` (marche à suivre en tête du script) quand l'interface qu'elles
  montrent change ; chacune se regarde avant d'être commitée.
