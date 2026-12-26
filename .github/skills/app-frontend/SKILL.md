---
name: app-frontend
description: Conventions du frontend Angular de Gestion Association - navigation (NavService, rubriques et sous-rubriques), coquille AppComponent, fenêtres et bouton retour du téléphone, services d'état, styles (redesign.css, jetons), smartphone, accessibilité, pièges connus (listes *ngFor recréées, clics perdus sous Firefox). À utiliser pour écrire ou relire du code TypeScript, HTML ou CSS de ce dépôt.
---

# Frontend de Gestion Association (`frontend/src/app/`)

Angular en composants autonomes (`standalone: true`), sans routeur ni bibliothèque de composants. Les composants
affichent ; l'état et les appels au serveur sont dans des services (`services/`), injectés sous un nom court utilisé
dans les modèles HTML (`state`, `nav`, `tasks`, `detail`, `chat`…). Tout appel HTTP passe par
`services/planning-api.service.ts` ; les types échangés sont dans `models/planning.models.ts`.

## Navigation et coquille

- `services/nav.service.ts` : rubriques (`pages`) et sous-rubriques (`subs`), adresse `#/rubrique/sous-rubrique`.
  `nav.go(page, sub?)` (sans `sub` : première sous-rubrique visible), `visibleSubs()`, `allowed: () => boolean` pour une
  sous-rubrique réservée ou désactivable. Les administrateurs peuvent réordonner et masquer chaque sous-rubrique,
  séparément pour l'ordinateur et le smartphone (`state.navOrders[device]`, `state.hiddenNavs[device]`, clés
  « rubrique:sous-rubrique » ; `state.navOrder` / `state.hiddenNav` / `nav.isMasked` = appareil utilisé).
  **Identité ≠ affichage** : les administrateurs peuvent aussi renommer menus et onglets (`state.navLabels`, posés sur
  `label` ; `defaultLabel` = libellé d'origine) et ranger un onglet dans un autre menu (`state.navMoves[device]`).
  L'identité d'un écran reste `nav.page` + `nav.sub` (rubrique d'ORIGINE : adresse, `ngSwitch`, `loadFor`, `fabAction`,
  droits, masquage, `nav.go(page, sub)`) ; le menu où il est affiché est `nav.menu` / `nav.currentMenu` (surbrillance,
  barre d'onglets, fil de la barre du haut, glissement). `nav.visibleSubs(menu)` rend donc des onglets qui peuvent venir
  d'autres rubriques : ouvrir par `nav.go(s.page, s.id)`, tester par `nav.isCurrent(s)`, jamais `nav.go(p.id, s.id)` ni
  `nav.sub === s.id`. Ne jamais écrire le nom d'un menu ou d'un onglet en dur dans un texte : `nav.pathLabel(page, sub)`
  (« Menu › Onglet » tels qu'affichés), `nav.labelOf(page)`. Une rubrique ou sous-rubrique ajoutée à `NavService`
  s'ajoute aussi à `settings/NavCatalog.java` (test `NavLayoutTests.serverCatalogMatchesTheInterface`). `nav.go` ajoute une entrée numérotée
  (`orgNav`) à l'historique : `nav.canGoBack` / `nav.back()` reviennent à l'écran précédent. **Filtres** : aucun n'est
  mémorisé ; toute arrivée sur un écran les remet à zéro (`AppComponent.resetFilters`, à compléter pour un nouveau
  filtre tenu par un service ; pas de `localStorage` pour un filtre). Ouvrir une liste déjà filtrée : poser le filtre dans
  le service, puis `nav.goFiltered` — pas `nav.go` (ex. `adherents.showList('unpaid')`, `events.showWithoutLead()`).
  **Deux couches d'organisation** : celle des administrateurs, pour tous et par appareil (`state.navOrders` /
  `state.navMoves`), et, sur ORDINATEUR seulement, celle que chacun range pour lui en glissant les lignes de son menu
  latéral (`shell/side-reorder.directive.ts`, posée sur `.side-scroll`, la seule zone du `<aside class="side">` qui
  défile — le logo `.side-brand` reste au-dessus, hors défilement ; lignes repérées par `data-nav-key` et
  `data-nav-menu` ; clavier Alt + ↑ / ↓ ; `nav.arrange(key, menu, before)`, `nav.resetArrangement()` = « Rétablir mon
  menu »). L'organisation personnelle est une photographie complète `{ order, moves }` gardée dans les préférences de
  l'ordinateur (`appearance.navLayout`, `DeviceAppearance.navLayout`, validée par `PersonalNavLayout.java`) ;
  `utils/nav-personal.ts` la fusionne avec les réglages des administrateurs (écran non cité : place des
  administrateurs) et le tout passe par le MÊME `buildNavLayout` / `moveInNavLayout` — ne pas réécrire de règle.
  Libellés, masquage et droits ne sont jamais personnels. L'éditeur « Menus et onglets » calcule son organisation à
  partir de `state.navOrders` / `state.navMoves`, jamais de `nav.menuOf` : il montre celle de tous.
  **Tableaux gardés** : `NavService.layout(device)` ne recalcule l'organisation (`main`, `staff`, `subs`) que si sa
  signature (ordre, déplacements, organisation personnelle) change — même signature, mêmes objets — et les éléments
  rendus par `mainPages`, `staffPages` et `visibleSubs` sont TOUJOURS les mêmes objets `PageDef` / `SubDef`
  (`pagesById`, `subsByKey`) : `*ngFor` suit l'identité des éléments, les lignes du menu ne sont donc jamais recréées
  (une ligne recréée fait perdre des clics, surtout sous Firefox). Ne jamais y rendre de copies (`{ ...p }`) ; toute
  nouvelle source d'organisation entre dans la signature. La directive ne modifie pas le DOM des lignes pendant le
  geste (repères seulement).
  **Changement de compte** : le menu rangé, la disposition et la taille des blocs de l'Accueil et les favoris
  appartiennent au compte. Dès que le compte affiché change sans attendre le serveur (`state.previewAccountSwitch`), à l'ajout d'un
  compte et à la déconnexion, `state.leaveAccount()` — le SEUL endroit — cesse d'appliquer le menu et les blocs du
  compte quitté, retire leur copie du navigateur (`appearance.leaveAccount()`, rien n'est écrit sur le serveur) et fait
  oublier ses favoris (`FavoritesService` lit `state.accountLeft` et ne relit qu'une fois le compte suivant connu : une
  lecture lancée pendant la bascule peut être servie pour le compte quitté) ; les préférences du compte suivant
  arrivent avec `loadUserAppearances`. Toute nouvelle façon de changer de compte doit l'appeler.
  Pendant la bascule par le menu du compte, l'Accueil n'est pas redessiné un instant sans rien de personnel
  (disposition d'origine, favoris vides) : `AppComponent.accountArriving` (`homeWaiting`) le remplace par la boîte de
  chargement jusqu'à la réponse — trois secondes au plus, une seule minuterie, annulée à chaque bascule —, puis
  `FavoritesService.arrive()` fait attendre les favoris du compte d'arrivée comme au démarrage (`starting`, deux
  secondes au plus ; au-delà, l'Accueil s'affiche et le bloc dit « Chargement… »).
- **Écran d'arrivée** (`NavService`) : à l'ouverture, si l'adresse ne désigne pas un écran précis (`addressNamesScreen` : paramètre
  `ouvrir`, ou `#/rubrique…` d'une rubrique connue autre que l'Accueil ; `#/home` ne compte que s'il a été ouvert par le menu,
  `history.state.orgNav > 0`), `nav.arriving` reste vrai jusqu'à la réponse de `/api/me` : la coquille n'affiche alors aucun
  écran (boîte de chargement), aucun menu en surbrillance ni titre — l'Accueil n'est jamais entrevu (sa vague ne serait plus
  jouée). `nav.arrive()` (rappel de `state.loadMe` dans `AppComponent.ngOnInit`) choisit alors Administration › Vue d'ensemble
  pour qui agit en administrateur (`state.isAdmin` : pas en « Vue comme » un rôle moindre), sinon l'Accueil, par
  `history.replaceState` (premier écran : pas d'écran précédent). `nav.openArrival()` fait de même après un changement de
  compte (`switchToAccount`) ; un changement de « Vue » (`changeProfile`) ne déplace pas. L'arrivée ne se décide qu'au
  chargement de la page, jamais sur `hashchange` : le retour du téléphone (`location.hash = '#/home'`) mène bien à l'Accueil.
  Tout nouvel élément de la coquille qui dépend de l'écran affiché tient compte de `nav.arriving`.
- Smartphone : `.sub-bar` contient soit la barre d'onglets défilante, soit — préférence personnelle `appearance.subNav ===
  'menu'` — un bouton ☰ (`.sub-menu-btn`) qui déroule la liste `.sub-pop.sub-menu-list` ; ce menu est une fenêtre de la
  coquille (`openOverlays`, fermé par `closeMenus()`, donc par le retour du téléphone et tout changement d'écran).
- Sur ordinateur, les sous-rubriques sont dans le menu latéral (`.side-tabs`, rubrique dépliée) ; la barre `.sub-bar` en haut
  de la page ne s'affiche que sur smartphone, menu réduit aux icônes, ou rubrique absente du menu (Paramètres).
- La barre `.sub-bar` s'affiche dès deux sous-rubriques visibles (`nav.hasTabBar`) ; une rubrique marquée
  `tabsAlways: true` dans `NavService` (Présences) l'affiche aussi avec une seule, pour garder la même mise en page
  que les autres rubriques. Le menu latéral et le titre de la barre du haut, eux, ne changent qu'à partir de deux.
- Titre de la page sur ordinateur (`.page-head .page-title`) : le nom de la **sous-rubrique** affichée (`nav.currentSub`),
  pas celui de la rubrique, déjà dans le menu latéral et le fil de la barre du haut ; seuls Planning › Liste et Chronologie ont
  une ligne dessous (`pageSubtitle`), gardée vide sur les autres onglets de Planning quand le menu est réduit
  (`subtitleReserved`), pour que la barre d'onglets ne bouge pas d'un onglet à l'autre. Sur smartphone l'en-tête de page est masqué : le nom de l'écran est dans la barre du haut.
- `app.component.html` : barre latérale, barre du haut, `<main>` avec un `ngSwitch` sur `nav.page + ':' + nav.sub`
  (une `<section … app-xxx>` par écran), barre du bas et bouton flottant sur smartphone, puis **toutes les fenêtres**.
  Une nouvelle sous-rubrique = une entrée dans `NavService` + un `*ngSwitchCase` + le composant dans `imports`.
- `app.component.ts` : `loadFor()` charge les données de l'écran affiché ; `reloadForProfile()` après un changement de
  compte ou de vue (y vider tout état propre au compte).
- Liens directs `/?ouvrir=<écran>&id=<n>` (e-mails, notifications) : `services/deep-link.service.ts`.
- Choix gardés par le navigateur : uniquement par `utils/storage.ts` (`localPrefs` / `sessionPrefs` `.get('nom')`, `.set`,
  `.remove`), jamais `localStorage` directement. Clé `org.<nom>` ; `public/boot.js` lit le thème sous la même clé.
  Service worker (`public/sw.js`) : cache `org-offline-v1`. Application Android : `utils/android.ts` (agent utilisateur
  `OrgAppAndroid`, pont `OrgAndroid`, événements `org:resume` et `org:notifications`).

## Fenêtres, retour, gestes

- État en profondeur **dans** une fenêtre (sous-dossier de l'explorateur SharePoint, photo en plein écran) : l'élément
  porte `data-back-depth="n"` et la fenêtre contient un bouton caché `.sp-back-hook` ; `closeTopOverlay()` clique dessus
  avant de fermer la fenêtre (Échap, retour du téléphone).

- Fenêtre = `<div class="modal-backdrop" *ngIf="…">` contenant une `.modal-card` avec un bouton `.modal-close`. La
  coquille repère ces classes pour : Échap, geste / bouton retour du téléphone, glissement de fermeture, flou des
  fenêtres du dessous, déplacement du focus. Ne pas inventer d'autres classes.
- Écran « en profondeur » sur smartphone (page de Notes, conversation de la messagerie) : l'ajouter à `overlayDepth()` et
  `closeTopOverlay()` de la coquille, et y placer un bouton dans un élément `.notes-mobile-back` — l'application Android
  clique dessus pour le retour (sinon il faudrait reconstruire l'APK).
- Glissement gauche / droite sur `<main>` = sous-rubrique voisine : exclure les zones qui défilent ou se saisissent dans
  le sélecteur `blocked` de `onPageSwipeStart`.
- Grand glissement vers le bas, page en haut = l'écran est actualisé (« Actualiser l'écran », plus bas) : un nouveau
  geste de glisser dans la page ne doit pas le déclencher.
- Le message temporaire s'affiche avec `state.showToast('…')` ; une erreur d'écriture avec `state.onWriteError(e)`, une
  lecture en échec avec `state.onReadError(e)`. Un seul minuteur (`toastTimer`) : un message en remplace un autre et
  repart pour sa durée entière — avec un minuteur par message, le même refus redit dans les six secondes était
  effacé par le minuteur du premier (ne pas revenir à « efface si le texte est encore le même »).

## Pièges connus

- **Un getter utilisé par `*ngFor` doit rendre un tableau mis en cache** (même référence tant que la source ne change
  pas) : sinon les éléments sont recréés à chaque détection de changement, et sous Firefox / Edge un clic (mousedown puis
  mouseup sur deux boutons différents) est perdu. Mettre aussi un `trackBy`.
- `AppComponent` a `ViewEncapsulation.None` : `app.component.css` puis `redesign.css` s'appliquent à **tous** les
  composants ; l'ordre des règles compte (la dernière l'emporte). Nouveaux styles : à la fin de `redesign.css`, dans un
  bloc commenté, avec les jetons de `styles.css` (`--surface`, `--border`, `--primary`, `--muted`, `--radius`…), jamais de
  couleur en dur (thème sombre). Les boutons de la coquille sont stylés sous `.app-shell .btn` : préfixer de même pour
  l'emporter.
- Smartphone : largeur ≤ 768 px (`appearance.isMobile`, `@media (max-width: 768px)`). Barre du bas fixe (68 px) : un
  élément fixe ou plein écran doit en tenir compte ; le clavier réduit `window.visualViewport`.
- Barre du haut sur smartphone : à 360 px il reste 139 px pour le nom de l'écran, 107 px quand la flèche « Annuler »
  est affichée (logo, nom, flèche, saison, recherche, cloche, compte) — « Administratif », le mot le plus long, y
  tient sur une ligne à 100 % (99 px ; 106 px avec la police de repli de Firefox). C'est pourquoi la saison y est
  écrite en abrégé (`state.seasonShortLabel` : « 26–27 », sans chevron ; le nom lu la donne en entier) et pourquoi,
  texte agrandi, le nom de l'écran et la saison ne grandissent que jusqu'à 110 % (un mot trop long se coupe alors à
  la syllabe, sur deux lignes au plus). Tout ajout dans cette barre se mesure à 360 px sur TOUS les écrans, avec et
  sans la flèche, à 100, 120 et 150 % (titres longs : « Administratif », « Comptes rendus », « Vue d'ensemble »,
  « Accès et affichage »), sous Chrome et Firefox, sinon les titres sont coupés ou tronqués.
- **Logo → Accueil** : le logo en haut à gauche est un bouton qui ouvre l'Accueil (`nav.go('home')`, nom lu :
  `nav.labelOf('home')`) — `button.side-brand` en tête du menu latéral (logo et nom de l'association ; il occupe
  exactement la place de l'ancien bloc, menu déplié ou réduit), `button.top-logo` dans la barre du haut du
  smartphone (zone tactile de 44 px par `::after`, vers le bord de l'écran).
- La taille du texte est réglable jusqu'à 150 % (et le téléphone peut l'agrandir encore) : un libellé sur une ligne dans
  une colonne étroite déborde. Barre du bas : `AppComponent.fitBottomNav` réduit les libellés (`--bnav-scale`), relancé
  au redimensionnement. Vérifier les écrans touchés avec le texte à 150 % (Paramètres › Apparence, bouton « A+ »).
- **Un nombre ne se sépare pas de son unité** (« dans 8 j », « 100 % », « 10 Mo », « 7 h 30 » ; de même « Jour J ») :
  entre eux, une espace insécable — `&nbsp;` dans un gabarit, `NBSP` (`utils/typography.ts`) ou `\u00a0` dans une
  chaîne —, jamais une espace ordinaire : à certaines largeurs l'unité partait seule à la ligne (« … · dans 8 » puis
  « j »). `relativeDayLabel` (`utils/dates.ts`) rend un libellé qui ne se coupe ni dans « dans 8 j » ni dans « de
  3 j » : il passe entier à la ligne suivante. Une phrase composée par le serveur est reprise **à l'affichage** par
  `keepUnits` : `state.serverMessage` et `state.showToast` le font ; un gabarit emploie le tube `keepUnits`
  (`components/keep-units.pipe.ts` : libellés de l'Historique, remarques d'un import, erreurs d'un dépôt) — la
  donnée n'est jamais modifiée (ce qui la compare ou la renvoie lit le texte d'origine). **Un écran qui lit
  lui-même `e.error.message` pour l'écrire dans la page** passe par `state.serverMessage(e)` ou `keepUnits(…)`
  (explorateur de documents, e-mail groupé, refus d'un dépôt de photos : « 50 Mo au plus », « en 24 heures »).
  Un montant passe par `Intl` (`MONEY.format`), qui pose déjà ces espaces. Tenu par `InterfaceTypographyTests`
  (JUnit, lit les sources de l'interface) : un texte fautif fait échouer la suite du serveur — un nombre ou une
  interpolation suivis d'une espace et d'une unité, une chaîne ajoutée à un nombre qui commence par l'espace et
  l'unité (`taille + ' Mo'`), une balise fermée entre les deux (`<b>{{ n }}</b> jours`), l'espace après le « h » de
  « 7 h 30 ». Il ne voit pas une unité elle-même calculée (`{{ n }} {{ unite }}`), ni un texte coupé sur deux lignes
  du gabarit : à relire à la main. Sa liste d'unités et celle de `utils/typography.ts` sont la même (un test le
  vérifie) : une unité ajoutée l'est aux deux.
- **Le téléphone agrandit le texte SEUL** : la taille de police d'Android passe par le zoom de texte de la WebView —
  les glyphes grandissent (145 % sur un téléphone vu en service), pas les longueurs en `rem` ni les colonnes d'une
  grille, à l'inverse du réglage de l'application. Un libellé peut donc être bien plus large que la boîte prévue pour
  lui, à mise en page inchangée : ne jamais dimensionner ni placer une liste, une bulle ou un bouton en supposant la
  largeur de son texte. Un smartphone n'a pas non plus toujours 360 px : un grand téléphone en a 480 à 500, où une
  grille `auto-fit` prend une colonne de plus. Comment le reproduire : skill `app-verification-ui`, « Pièges ».
- Une sous-rubrique inadaptée au smartphone se retire par `allowed: () => !appearance.isMobile` dans `NavService`
  (ex. Planning › Tableau), jamais par du CSS : l'adresse retombe alors sur la première sous-rubrique visible.
- Une règle CSS placée **plus bas** dans `redesign.css` l'emporte sur une règle `@media` placée plus haut, à sélecteur
  égal : mettre la valeur par défaut et sa variante smartphone côte à côte, dans cet ordre.
- CSP stricte (`script-src 'self'`, `img-src 'self' data: blob:`, `connect-src 'self'`) : pas de script en ligne, pas de
  ressource externe. Jamais d'`innerHTML` avec une donnée saisie ; l'interpolation `{{ }}` suffit.
- Pas d'appel réseau permanent (ni WebSocket ni SSE) : relève périodique avec `setInterval`, suspendue quand
  `document.hidden` (voir `ChatService`, verrous toutes les 15 s).
- Écriture refusée : 403 (règles d'accès, filtres « lecture seule » / « Vue comme », services). `state.onWriteError(e)`
  affiche le message du serveur s'il y en a un, sinon « Action réservée aux membres du bureau » pour un 403.
- `frontend/dist` est supprimé par un build en échec : ne vider `backend/src/main/resources/static/` qu'après un build
  réussi.

## Pièges de rechargement

- Au démarrage, l'écran affiché est créé **avant** la réponse de `/api/me` : ce qui dépend du rôle (`isBureau`,
  `isAdmin`) se charge dans `AppComponent.loadForRole()`, pas seulement dans `loadFor()` ou un `ngOnInit`.
- `state.loadDashboard()` numérote ses demandes : seule la dernière réponse s'applique. Faire de même pour toute
  relecture lancée après chaque écriture (une réponse ancienne peut arriver après une récente).
- Une liste relue doit garder la saisie en cours (`NotesService.applySections` conserve le brouillon de la page ouverte) ;
  un formulaire copié d'un réglage suit ce réglage tant qu'il n'a pas été touché (`state.settingsApplied`).
- Date d'une tâche : `utils/dates.ts`. `setExactTaskDate` (calendrier, Chronologie) garde la date choisie — décalage s'il
  tombe juste, sinon date fixe ; `applyPickedTaskDate` seul arrondit au décalage le plus proche.
- Calendrier avec « Aujourd'hui » : `components/calendar-popup.component.ts` (calcul du mois : `utils/calendar.ts`), le
  seul — tâches (`TasksService.taskCalendarDraft`) et `app-date-input` (sauf `[todayButton]="false"` : calendrier du
  navigateur). « Aujourd'hui » émet `today` et le laisse ouvert ; un jour émet `picked` puis `closed`. Il porte la
  classe `ms-panel` : Échap et le retour du téléphone le referment avant la fenêtre (rien à reconstruire côté Android).
- Suppression depuis une liste : toujours une confirmation (`events.confirmRemoveEvent`, `members.confirmRemoveMember`),
  comme dans la fiche.
- Ménage du CSS : une classe n'est morte que si elle n'apparaît dans aucun `.html` / `.ts` (classes construites
  comprises) ; une classe citée dans `:where(…)`, `:is(…)` ou `:not(…)` ne rend pas le sélecteur mort.

## Actualiser l'écran (tiré vers le bas, « Actualiser » du menu du compte)

- **Une seule relecture** : `AppComponent.refreshNow()`, appelée par le geste des écrans tactiles
  (`shell/pull-refresh.component.ts`, `<app-pull-refresh>` dans la barre du haut) et par « Actualiser » du menu du
  compte — l'équivalent sans geste (souris, clavier, lecteur d'écran), à garder. Elle relit ce que la coquille charge
  (tableau de bord, réglages, saisons, verrous, messages du bureau, action annulable, images de profil, et
  `loadFor(false)` : l'écran est relu, rien n'y est replié), puis émet `screenRefresh` (`utils/screen-refresh.ts`).
- **Tout composant ou service qui lit ses données lui-même à sa création s'abonne à `screenRefresh` et les relit**
  (dans son constructeur : `screenRefresh.pipe(takeUntilDestroyed()).subscribe(…)`) — Accueil et ses favoris, Vue
  d'ensemble, Bureau, Messages, Messagerie, Identité, « Membres », export de la comptabilité, état de la sauvegarde,
  explorateur de documents, destinataires de l'e-mail groupé, comptabilité (service chargé à la demande). Sans toucher
  à une saisie : un brouillon modifié est gardé (Identité : pas de relecture tant que `dirty`), rien n'est relu
  pendant un enregistrement ou un dépôt en cours. Un écran qui lit dans son `ngOnInit` sans s'abonner reste périmé
  après le geste. **Ce qui est affiché le reste pendant la relecture** : pas de « Chargement… » à la place d'une
  liste déjà lue (explorateur de documents : lecture « discrète », `open(…, quiet)` — la liste ne disparaît pas pour
  revenir), et une erreur de lecture affichée dans l'écran s'efface dès qu'une relecture réussit (destinataires de
  l'e-mail groupé).
- Rien n'est remis à zéro : ni l'écran, ni les filtres, ni la recherche, ni ce qui est déplié. Sans effet tant qu'une
  fenêtre est ouverte (saisie en cours) ou qu'une actualisation est en route. Le champ de la page qui a le foyer est
  quitté d'abord (`blur`) : une saisie faite en place est validée par son `change`, sinon ce qui est relu la
  remplacerait.
- **Fin de l'actualisation** : quand plus aucune lecture n'est en route. L'intercepteur (`auth.interceptor.ts`) suit
  chaque GET de son départ à sa fin (`pendingReads`, `readsIdle`) et compte ceux qui échouent (`failedReads` : sans
  réponse — réseau coupé —, ou 5xx). La pastille tourne 500 ms au moins, 20 s au plus ; la zone `role="status"` dit
  « Actualisation… », puis « Écran actualisé » ou « Actualisation incomplète ». Incomplète, elle se termine par **un
  seul message passager, le même sur tous les écrans** (posé par `refreshNow`, après ceux que les lectures en échec
  ont pu afficher elles-mêmes — chaque écran a le sien) : « Pas de connexion internet : données non actualisées »,
  « Actualisation incomplète : des données n'ont pas pu être relues » (erreur du serveur) ou « … : le serveur tarde
  à répondre » (délai de 20 s) ; l'écran garde ce qu'il montrait. La galerie relit son fil depuis le début
  (`photos.refresh()` — pas pendant une sélection ni un envoi, qu'elle déferait) : défilée loin, elle remonte en haut.
  **Une relecture en échec ne retire rien de l'écran** — piège vu dans la galerie : le curseur de la suite du fil
  (`last`) était effacé avant la réponse de la première tranche, si bien qu'une actualisation hors connexion
  laissait les photos mais plus de suite (« Afficher plus de photos » disparu) ; il ne change maintenant qu'à la
  réponse (`shownFor` : filtres du fil affiché ; d'autres filtres : la suite n'est plus la leur), et les souvenirs,
  les listes des filtres et la frise affichés restent sur une erreur — chaque lecture d'un écran traite son échec
  (`error: …`) : sans cela l'erreur remonte, non traitée, jusqu'à la console. **Une arrivée en échec se
  rattrape** : réglages de la galerie non lus (`configFailed`) — l'écran le dit et propose « Réessayer », et
  `refresh()` reprend l'arrivée (`open()`) au lieu de ne rien relire en laissant dire « Écran actualisé ».
  De même réglages lus mais **première tranche en échec sur un fil vide** (`feedFailed`) : même message, même
  bouton (`load()`) — un écran ne se dit jamais vide (« Aucune photo pour l'instant ») quand sa lecture a échoué.
  **La suite d'un fil gardée après un échec demande deux gardes** : (1) elle n'existe que pour les filtres avec
  lesquels le fil affiché a été lu (`hasMore` compare `shownFor` aux filtres en cours) — sinon une recherche tapée
  dont la lecture n'est pas encore partie (300 ms), ou des filtres remis à zéro en quittant l'écran, faisaient
  demander la suite du fil affiché avec d'autres filtres : deux fils mêlés ; (2) **un bouton « Afficher plus »
  recréé par `*ngIf` et suivi par un `IntersectionObserver` boucle sur un échec** : recréé à la fin de la demande
  en échec, son observateur neuf le voit aussitôt « visible » et relance la demande — des dizaines par seconde tant
  que le réseau manque. Après l'échec d'une tranche suivante (`photos.moreFailed`), l'écran ne la redemande plus de
  lui-même : il le dit (une fois) et attend un appui sur le bouton ; une lecture réussie rend la main.
  **Une lecture qui se retente d'elle-même** (explorateur de documents : second essai une seconde après un 0, 502,
  503 ou 504) le dit par `readRetrying(…)` dans son traitement de l'erreur : l'échec rattrapé n'est pas compté, et
  l'actualisation attend le second essai — sinon elle se dirait « incomplète » juste avant que la liste se relise.
- **Le geste** (écoutes sur le document, hors de la zone d'Angular) part d'un seul doigt, de `main` ou de la barre
  du haut, page en haut (à 3 px près : `TOP_SLACK_PX`) — et toute zone qui défile autour du point de départ en haut
  elle aussi (tableau des présences, chronologie, fil d'une conversation) —, sans fenêtre, menu ni liste déroulante
  ouverts (`has-overlay`, `OPEN_LIST`), hors des éléments de `BLOCKED` (champs de saisie, poignées, image du compte)
  et d'un écran qui couvre la barre du haut (`COVERING` : conversation ouverte sur smartphone — la pastille ne s'y
  verrait pas, le clavier se fermerait sans raison) ; il compte s'il va vers le bas (une fois et demie plus que de
  côté) et se lâche à 120 px ou plus, plus bas que de côté (`enough` : la même règle arme la pastille — elle ne se
  dit jamais « prête » quand lâcher ne ferait rien).
- **Tant qu'il n'est pas reconnu, le geste n'est qu'observé ; reconnu, il RETIENT le défilement** (`touchmove`
  écouté sans `passive`, `preventDefault`) jusqu'au lâcher. Pièges mesurés sous Chrome, donc dans l'application
  Android : (1) le défilement est « accroché » au doigt — sans cette retenue, un retour du doigt d'un seul pixel
  pendant la descente (personne ne descend droit) faisait défiler la page d'autant : le geste s'abandonnait, la
  page restait défilée d'un pixel qu'on ne voit pas, et le geste suivant ne partait plus ; (2) le défilement ne se
  retient qu'à partir du **premier** `touchmove` que le navigateur livre (aucun avant que le doigt soit sorti de sa
  zone de tolérance ; s'il passe, la page défile et les suivants ne sont plus « cancelable ») : le geste se
  reconnaît donc sur lui (`FIRST_SLOP_PX`, 6 px : ce premier événement est déjà un vrai déplacement). Un navigateur
  qui livre les `touchmove` dès le premier pixel (iPhone) reçoit d'abord de petits mouvements : la décision y
  attend `SLOP_PX` (10 px) — retenir plus tôt pourrait faire perdre son clic à un appui qui glisse de quelques
  pixels. Là où le défilement ne se retient pas, ce
  que le retour du doigt a fait défiler est remis en haut au lâcher (`unscroll`, borné à ce retour : un défilement
  venu d'ailleurs reste). Le geste est rendu au navigateur quand le doigt repasse au-dessus de son départ (c'est
  devenu un défilement), et s'abandonne quand un second doigt se pose ou qu'un autre geste a pris la main :
  `touchmove` retenu (`e.defaultPrevented`), classes `reorder-dragging` ou `side-reordering` de `<html>`.
  **Un nouveau geste de glisser** dans la page fait donc l'un des trois : retenir ses `touchmove`, poser
  `reorder-dragging`, ou ajouter son élément à `BLOCKED` ; une liste déroulante de page qui ne porte pas `.popover`
  s'ajoute à `OPEN_LIST` (palette de couleurs `.cp-panel`, menu « Joindre » `.chat-attach-menu`) ; un écran en
  profondeur qui couvre la barre du haut s'ajoute à `COVERING`.
- **La pastille** (`.pull-refresh` ; bloc « Actualiser l'écran en le tirant vers le bas », fin de `redesign.css`) vit
  dans `app-pull-refresh`, zone posée sous la barre du haut, sans appui (`pointer-events: none`), qui coupe ce qui la
  dépasse : cachée, elle est au-dessus de cette zone ; le contenu de la page ne bouge jamais. Classes `pulling` (elle
  suit le doigt : place et opacité posées par le composant, sans transition), `armed` (lâcher suffit), `busy`
  (lecture). Animations réduites : elle paraît à sa place, en fondu, et bat au lieu de tourner (règle écrite deux
  fois, voir « Animations »). Sa taille ne suit pas celle du texte.
- `html, body { overscroll-behavior: none }` (`styles.css`) coupe l'actualisation par tirage propre au navigateur
  (qui rechargerait toute l'application) : ne pas le retirer. Application Android : rien de natif, aucun APK à
  refaire.

## Galerie photos (Échanges › Photos)

- `services/photos.service.ts` tient tout l'état (fil par tranches, filtres, photo ouverte, sélection, lot d'envoi). L'écran
  (`tabs/photos-tab`) et ses fenêtres (`dialogs/photo-viewer`, `photo-upload-dialog`, `photo-editor`, `photo-collage`) sont
  **chargés à la demande** par `@defer` dans `app.component.html` : le bundle initial est à la limite de son budget
  (seuil d'alerte de 1,5 Mo dans `angular.json` ; 1,38 Mo aujourd'hui) ; un nouvel écran volumineux se charge de la
  même façon (`@defer (on immediate)` avec `@placeholder` et `@error`) plutôt que de relever le budget.
- Images : uniquement les routes `/api/photos/…/thumb` (paramètres `size` et `v`, la révision) et `/content`, jamais une
  adresse SharePoint (CSP). Retouche et collage se font dans un `<canvas>` (images de même origine, donc exportables),
  puis le résultat est envoyé.
- Fenêtres plein écran : `.modal-backdrop.photo-viewer` / `.photo-editor` / `.photo-collage` contenant une `.modal-card`
  (retour, Échap et flou gérés par la coquille). Le glissement de fermeture est désactivé sur `.photo-stage` et
  `.photo-canvas` (le geste y change de photo ou déplace le cadre).
- Nom lu d'un bouton-image : le `alt` de l'image et du texte `visually-hidden`, pas d'`aria-label` qui contredirait le
  texte visible (règle axe « label-content-name-mismatch »).
- Mosaïque : une vignette montre toujours la photo entière (`object-fit: contain`, jamais de carré rogné). Les tailles
  sont calculées par `justify` (`tabs/photos-tab.component.ts`) à partir de `photos.ratioOf(p)` et de la largeur mesurée
  (`ResizeObserver`) ; sans dimensions dans l'index (photo relue, vidéo), le format est lu au chargement de la vignette.
- Pas d'adresse `blob:` pour un `<video>` ou un `<audio>` (la CSP n'a pas de `media-src` : seul `'self'` est permis).
- Deux présentations, au choix des administrateurs (`state.photoLayout`) : albums par activité (`immich`) ou fil par
  jour (`google`, classe `photo-google` sur l'écran) ; seul `PhotosService.regroup()` et la feuille de style changent.
  Hauteur des rangées et espacement : variables `--photo-row` / `--photo-gap` posées par l'écran, les mêmes valeurs
  servant au calcul de `justify`. Taille des vignettes : choix de chacun par le curseur de la barre (`#photo-size-range`,
  quatre tailles `PHOTO_SIZES`), gardé par appareil avec les préférences d'apparence (`appearance.photoSize`,
  `setPhotoSize` → `PUT /api/me/appearance`, champ `photoSize` validé par `UserAppearanceService`) ; sans choix :
  « grandes » sur ordinateur, `state.photoThumbsMobile` (réglage des administrateurs) sur smartphone. Remettre le curseur
  sur la taille par défaut retire la préférence. Le changement ne recharge rien (ni fil ni vignettes).
- Bouton « Recherche visuelle » au survol d'une photo : fonction de Microsoft Edge, pas de l'application (rien à
  supprimer dans le code ; ne pas la masquer par `pointer-events: none` sur l'image : menu contextuel de l'image perdu).
- Plein écran de la visionneuse (`photos.fullscreen`, classe `immersive`) : niveau de « retour » supplémentaire déclaré
  par `data-back-depth` et un bouton caché `.sp-back-hook`, que la coquille actionne avant de fermer la fenêtre.

## Comptabilité (Espace bureau › Comptabilité)

- **Chargée à la demande, service compris** : `tabs/accounting-tab` et `services/accounting.service.ts` (`acc`) sont
  dans un morceau à part (`@defer` de `app.component.html`). La coquille ne fait **aucune** référence à
  `AccountingService` (ni `loadFor`, ni `resetFilters`, ni `reloadForProfile`) : c'est l'écran qui le prévient —
  `acc.open()` à sa création (filtres remis à zéro), `acc.leave()` à sa destruction (rien de la comptabilité ne reste
  en mémoire), `acc.follow()` à chaque passe (compte ou « Vue » changés, rôle ou réglages connus après coup) — et qui
  relit au retour de l'application au premier plan. Tout écran chargé à la demande avec son service fait de même.
- **Un seul objet d'écran** : chaque appel (`api.accounting(méthode, chemin, at, corps)`) rend
  `AccountingOverview`, l'écran entier de l'exercice affiché, dans la comptabilité affichée. `rebuild()` en tire les tableaux gardés (`rows`,
  `chequeRows`, `scopeRows`… : textes déjà composés, lignes non recréées) ; ne rien recalculer dans le gabarit.
- **Enregistrements un à un, dans l'ordre demandé** (`inOrder`) : cases « Pointé » cochées à la suite, champ quitté
  pour le suivant, justificatifs, ordre glissé (`LatestWrite`) partent l'un après l'autre et chaque réponse
  s'applique à son tour. Une lecture partie avant une écriture ne s'applique plus (`reads`) ; la réponse d'un
  enregistrement n'est pas affichée si un autre exercice a été choisi entre-temps (`written` : l'exercice choisi est
  relu), ni si l'écran a été quitté ou le compte changé (`visit`) — mais elle est **toujours rendue** à qui l'attend,
  marquée `current: false` (`Answer`) : une réponse retenue laisserait `LatestWrite` « occupé » pour toujours, et
  plus aucun ordre ne partirait. Un enregistrement encore en attente quand le compte change ne part pas (il serait
  fait sous une autre identité). Toute nouvelle écriture passe par `write(…)`.
- **Changement d'exercice** (`selectExercise`, `switching`) : jusqu'à la lecture de l'exercice demandé, ce qui est
  encore affiché est **inerte** (attribut `inert` sur `.acc-actions` et `.acc-body`), la liste des exercices restant
  utilisable ; lecture en échec : l'exercice affiché reste celui de l'écran. À réemployer pour tout écran qui garde
  l'ancien contenu pendant qu'il en lit un autre.
- **Comptabilités à part** (Gym, fête… ; `acc.bookId`, absent : la principale) : l'écran en montre une à la fois, et
  **chaque demande dit laquelle elle vise** — `acc.at` (comptabilité et exercice de l'écran) ou `acc.here`
  (comptabilité seule : ouvrir, clôturer, renommer un exercice) ; ne jamais envoyer un exercice sans sa comptabilité.
  Changer de comptabilité (`selectBook`, puces `.acc-books`) suit la mécanique du changement d'exercice : `leaving`
  porte la comptabilité **et** l'exercice quittés, l'écran est inerte (liste des exercices comprise :
  `switchingBook`), les puces restent utilisables ; lecture en échec : on reste ; retour, avant la lecture, à la puce
  d'où l'on vient : rien ne change ; fenêtre ouverte : on ne change pas de comptabilité dessous. La réponse d'un
  enregistrement d'une autre comptabilité n'est **jamais** affichée (`written` relit ce qui est choisi) — pas même
  celle d'un enregistrement qui déplace l'écran (`moves` : comptabilité ajoutée, exercice ouvert) si un autre choix a
  été fait depuis. Une réponse ainsi écartée est mémorisée (`missed`) : si l'on reste finalement dans l'écran où
  l'enregistrement a été fait (retour à sa puce avant la lecture, lecture en échec), cet écran est **relu** au lieu
  d'être repris tel quel — sinon une écriture rouverte reprendrait son état d'avant, et l'enregistrer le déferait.
  L'ordre glissé des comptes et des natures a **une suite `LatestWrite` par comptabilité**
  (`orderWrite`) : un ordre en attente dans l'une n'est pas remplacé par celui d'une autre, et la liste « en avance »
  n'est gardée que pour une réponse de la même comptabilité (les comptes de l'une ne s'affichent jamais dans
  l'autre). Comptabilité disparue (404 : supprimée d'un autre poste, création défaite) : `bookGone` ramène à la
  principale en le disant. `open()` retrouve la comptabilité affichée en dernier, sauf compte ou « Vue » changés.
  La rangée de puces et le nom dans le titre des fenêtres (`titleSuffix`) n'existent que s'il y a une comptabilité à
  part (`multi`) ; la fenêtre « Comptabilités » s'ouvre par « Réglages ». « Section Gym » : rubrique et ligne par `showGym`
  (section présente, ou écritures qui y sont encore rattachées), rattachement proposé par `gymScopeOffered`, saisie et
  rappel par `o.gymSection` ; comptabilité de la Gym (`gymBook`) : raccourcis `gymPresets` de la nouvelle dépense.
- **« Réglages »** (`.acc-settings`, dans le composant : `settingsOpen`, `openSetting`) : un seul bouton d'en-tête
  déroule Comptes…, Natures…, Rattachements…, Modes de paiement… et, pour qui peut modifier, Comptabilités…. Modèle
  d'une liste déroulante propre à un écran chargé à la demande, que la coquille ne connaît pas : bouton
  `aria-expanded` / `aria-controls`, liste `.popover` de boutons `.menu-item` ; repliée par Échap
  (`document:keydown.escape`, foyer rendu au bouton), par un appui ailleurs (`document:click`) et par le **retour du
  téléphone** — l'élément porte `data-back-depth="1"` tant qu'elle est dépliée et contient un bouton caché
  `.sp-back-hook`, que la coquille actionne. Avant d'ouvrir une fenêtre depuis la liste, le foyer passe au bouton :
  la ligne choisie disparaît avec la liste, et la coquille rend le foyer, à la fermeture de la fenêtre, à ce qui
  l'avait à son ouverture. **Place de la liste** : elle est plus large que son bouton, et le bouton n'est pas
  toujours du même côté — dernier de sa rangée sur ordinateur et sur un petit smartphone, premier de la rangée
  suivante dès que trois boutons tiennent de front (écran d'environ 480 px et plus). `placeSettings()` (à chaque
  passe tant qu'elle est dépliée, comme `placeBulkBar`) mesure le bouton et pose sur `.acc-settings` la classe
  `from-left` — la liste part du bord gauche du bouton quand l'écran lui laisse plus de place de ce côté, du droit
  sinon — et `--acc-settings-room`, la place qu'elle a, que ni son `min-width` ni son `max-width` ne dépassent :
  jamais hors de l'écran. Toute liste ancrée à son bouton fait de même : ne supposer ni que le bouton est à droite,
  ni que la liste est moins large que lui.
- **Rattachements** : clé d'un rattachement dans le brouillon et les filtres — `general`, `gym`, `scope:<id>`
  (rattachement ajouté par le trésorier), `event:<id>` (`scopeOf`). `Overview.scopes` (ajoutés, dans l'ordre) et
  `gymScope` ; un solde suivi donne `shares` (cases « dont … » après le total, `showShare`) et, dans `scopeRows`,
  `opening` / `balance` (gabarit `figures` : « Début », « Solde »). Ordre glissé : `scopeOrders`, une suite par
  comptabilité, comme les comptes et les natures. Rattachement ou mode de paiement supprimé d'un autre poste
  pendant qu'une écriture ouverte le montre choisi : `apply` retire ce seul choix, la saisie est gardée.
- **Compte compté dans un autre** (compte « virtuel », `AccountingAccount.countedInId`) : `rebuild()` sépare
  `realAccounts` (cases des soldes, lignes du Bilan, **seuls à entrer dans `totals`**) et `countedAccounts`, qui
  n'ont **pas de case parmi les soldes du Journal** — ni sur ordinateur ni sur smartphone, avec ou sans exercice :
  leur propre solde, solde de départ compris, n'est l'argent d'aucun compte, et l'afficher là a été jugé faux (case
  retirée à la demande : ne pas la remettre) — et gardent leur carte `.acc-figs-counted` au Bilan, après le total.
  Le serveur a déjà ajouté au compte qui reçoit ce qui se passe sur le compte compté :
  ne rien additionner de plus à l'écran, et ne jamais sommer `o.accounts` entier. Un clic sur le solde d'un compte
  qui en reçoit d'autres coche dans le filtre ce compte **et** ceux qu'il reçoit (`showAccount`, `accountSets` : son
  solde compte leurs écritures ; info-bulle `accountTip`) ; le filtre, lui, reste strict — seuls les comptes cochés
  passent (`accountMatches`) — et c'est par sa liste que l'on voit les écritures d'un compte compté seul. Un compte
  qui en reçoit un autre ne se supprime pas : bouton ✕ inerte, raison dans son info-bulle (`receives(a)`). Fenêtre
  « Comptes » : liste « Compté dans »
  (`receiversOf(a)`, `setCountedIn`), absente pour un compte qui ne peut pas l'être (chèques à déposer ; compte qui
  en reçoit déjà un — il porte alors la mention `accountNote`), inerte en lecture seule et dès qu'un exercice est
  clos (`openingsFrozen`).
- **Filtres du Journal à choix multiples** : `accountFilters`, `categoryFilters` (−1 : sans nature), `scopeFilters`
  (clés de rattachement), `stateFilters` — des tableaux, **remplacés** à chaque changement (jamais modifiés en
  place), vides pour « tout ». Dans un filtre les choix s'ajoutent, entre filtres et avec la recherche ils se
  combinent (`recompute` ; `accountMatches` est seule à dire si une écriture passe le filtre des comptes ; un
  mouvement, sans nature ni rattachement, ne passe aucun de ces deux filtres). Choix proposés : `accountOptions`,
  `categoryOptions`, `scopeOptions` (événements groupés par saison : champ `group`), composés dans `rebuild()`, et
  `stateOptions` (constante) ; un choix qui n'est plus proposé est retiré (`dropGoneChoices`). Tout changement passe par
  `filtersChanged()` (la sélection d'écritures se vide). Cases des soldes : `accountOn(id)`, `scopeOn(key)` (case
  marquée), `accountAlone`, `shareAlone` (ce choix est celui du filtre : un second clic le retire).
- **`app-multi-choice`** (`components/multi-choice.component.ts`, chargé avec la comptabilité) : un bouton
  `.gym-filter.multi-choice-toggle` qui résume le choix (`all`, le nom d'un choix, « 2 `many` » — détail dans son
  `title`) et une liste `.popover.multi-choice-list` de cases, qui reste dépliée. Entrées `label`, `all`, `many`,
  `options` (`MultiChoiceOption` : `value`, `label`, `group`), `values` ; sortie `changed` (nouveau tableau, dans
  l'ordre des choix). Une seule liste dépliée ; repli par le bouton, Échap (foyer rendu), un appui ailleurs, Tab, le
  retour du téléphone (`data-back-depth`, `.sp-back-hook`, comme la liste « Réglages »). Un groupe de cases, pas un
  menu : pas d'`aria-haspopup`. Le repli par un appui ailleurs se fait **au clic**, écouté en capture sur le
  document (un clic que sa cible arrête — case « Pointé » — replie aussi), **jamais à l'appui** : `focusout` ne
  replie que si le dernier geste est une touche (Tab). Piège vu au navigateur : repliée dès l'appui (le foyer part),
  la liste rendait sa hauteur à la page entre l'appui et le relâchement, tout remontait sous le pointeur resté
  immobile, et le clic n'arrivait pas au bouton visé (clic perdu, Chrome comme Firefox) — ne jamais changer la
  hauteur de la page entre un appui et son relâchement. Et l'écoute en capture ne lance **aucune passe de détection
  pendant le clic** (elle note `open = false`, la passe vient après, par un minuteur posé hors zone) : sinon la
  coquille verrait un niveau de « retour » de moins avant que la cible ne traite le clic, et, sans `CloseWatcher`
  (Safari, Firefox étroit), ferait reculer l'historique derrière un changement d'écran — on revenait à la
  comptabilité. Elle défile avec la page, **sous** les barres de l'application (`z-index: 11` : sous la barre
  d'onglets, 12, au-dessus de la barre de sélection, 10) ; le bouton rond « retour en haut » attend qu'elle soit
  repliée. Jamais hors de l'écran : `utils/popover-side.ts` (`placeBeside` : classe `from-left`, variable
  `--popover-room`), et la liste dépliée est amenée à l'écran (`scrollIntoView`, marges par `scroll-margin`). Tant
  qu'elle est dépliée, la page ne raccourcit pas sous elle : le composant pose `--multi-choice-keep` sur la racine
  du document et la coquille la prend (`.app-shell.shell { min-height: max(100vh, …) }`) **sans transition**
  (`.app-shell.shell:has(.multi-choice.open)`). Piège mesuré : animations réduites, `styles.css` donne à tout
  élément une transition de 0,01 ms — une hauteur changée par une variable arrive alors une image trop tard, et la
  page remontait sous la case cochée. Autre piège mesuré : la liste arrive par le fondu de `.popover`, qui la monte de
  6 px — son cadre à l'écran, à l'instant où elle se déplie, est 6 px trop bas ; la hauteur gardée se calcule donc
  sans ce décalage (`transform` lue, `m42`), sinon la page rend 6 px au geste suivant et remonte d'autant quand elle
  est défilée tout en bas. D'une liste à la suivante, la hauteur gardée passe de l'une à l'autre (champs
  statiques `keeper`, `floor` ; `hold`, et `flip()` qui garde ce qui est affiché à cet instant) : la page ne saute
  pas quand on va d'un filtre au suivant, choix fait ou non. La variable est retirée après le repli de la dernière
  liste et à la destruction du composant : sans liste dépliée, rien n'est changé à la coquille. **La liste dépliée
  ne bouge pas non plus de côté ni de haut en bas** : le bouton a la taille du plus encombrant des textes qu'il peut
  porter (`sizers` : un `span.multi-choice-sizer` invisible par texte, dans la même case de grille que le résumé —
  largeur du plus long et, quand ils passent à la ligne sur smartphone ou à texte agrandi, hauteur du plus haut,
  **deux lignes au plus** (`-webkit-line-clamp`, « … ») : sans cette limite un seul nom très long, à texte agrandi,
  fait du bouton un pavé qui chasse sa liste de l'écran ; un pseudo-élément ne réservait que la largeur) ; sur
  smartphone il fait 44 px au moins dans les deux affichages (la règle générale des boutons s'arrête à 32 px en
  affichage compact). Même piège pour **tout texte qu'un choix fait passer en gras** : le solde qu'il marque, au-dessus
  de la barre (un nom long y prenait une ligne de plus, et tout descendait), et, dans la liste, la ligne « Tous… », en
  gras tant que rien n'est choisi (téléphone au texte agrandi à 180 ou 200 % : une ligne de moins au premier choix,
  les cases remontaient sous le doigt) — la place du texte en gras est réservée d'avance (`data-label`, `::after`
  invisible dans la même case de grille que le texte : `.acc-balance .gym-stat-label`, `.multi-choice-all`). Rien de
  ce qu'un choix change au-dessus d'une liste restée dépliée, ni en elle, ne doit changer de hauteur. Dans la barre
  du Journal, la recherche ne
  prend pas la place libre de sa ligne (`.acc-toolbar .stock-search-wrap { flex: 0 1 15rem }`) : un voisin qui
  grandit dans la place libre rétrécit quand « Tout afficher » paraît au premier choix, et pousse les filtres — et
  leur liste dépliée — sous le pointeur. Chaque liste de la barre épingle la barre des filtres
  (`(changed)="filtersOpen = true; …"`) : sur smartphone elle ne se montre peut-être que parce qu'un solde a été
  choisi, et se replierait sous le doigt au dernier choix décoché ; filet de sécurité du composant : bouton plus
  affiché, liste dépliée → repli (`ngAfterViewChecked`). **Lequel employer**
  : `app-multi-select` (Planning, Historique : liste à cases, panneau `.ms-panel`, tout cocher y revient à ne pas filtrer)
  reste celui des écrans chargés d'emblée ; `app-multi-choice` sert une liste à choix groupés, résumée au pluriel,
  dans un écran chargé à la demande. Ne pas en écrire un troisième.
- **Modes de paiement** : la liste vient du serveur (`modeOptions` ; `modeLabel` par `modesByCode`), plus d'une
  liste en dur ; `AccountingPaymentMode` est un texte (code d'origine, ou « M<id> » pour un mode ajouté).
- **« Dupliquer »** (`acc.canDuplicate`, `acc.duplicateEntry()`, `acc.copying`) : la fenêtre d'une écriture
  enregistrée passe à une **nouvelle** écriture — `openNew` avec les valeurs **affichées** (comme « Dupliquer » une
  tâche : l'original n'est modifié que par « Enregistrer »), `editing` vide, date du jour, sans numéro de pièce,
  pointage ni justificatif. **Rien n'est écrit** : c'est « Ajouter » qui enregistre, par le chemin de toute nouvelle
  écriture ; le titre porte « (copie) » jusque-là. Pas pour une remise de chèques (`chequeCount`), ni en
  consultation seule ; inerte tant que des justificatifs de l'original attendent leur envoi (ils seraient perdus
  avec sa fenêtre). **Une saisie en cours dans la fenêtre de l'original ne lui serait pas enregistrée** : fenêtre
  touchée (`entryTouched`), on le demande d'abord (`window.confirm`), en disant ce que la copie ne reprend pas
  (date, numéro de pièce, pointage) — une question qui promet plus que le code est un défaut. **Une copie est une
  saisie à vérifier** : un clic à côté ne la ferme pas (`dismissEntry` — ni le second clic d'un double-clic sur
  « Dupliquer », qui tombe à côté quand la copie est plus courte que l'original). **Exercice affiché clos** : le
  bouton reste proposé tant qu'un exercice est en cours (`copyTarget` : le plus récent, s'il est ouvert) — la
  fenêtre se ferme, l'exercice en cours est demandé (`selectExercise`) et la copie s'ouvre quand il est affiché
  (`pendingCopy`, lu par `apply` ; oublié si sa lecture échoue, si un autre exercice ou une autre comptabilité est
  choisi, ou si l'écran est quitté). Écriture de la « Section Gym » quand elle n'existe plus ici
  (`!o.gymSection`) : la copie passe en fonctionnement général, en le disant — le serveur la refuserait. Le
  composant (`duplicate()`) remonte la fenêtre en haut et donne le foyer à la fenêtre elle-même — le bouton
  actionné n'existe plus, et un champ ouvrirait le clavier du téléphone. Sur smartphone, « Annuler » et
  « Enregistrer » restent ensemble sur la seconde rangée, sous « Dupliquer » (et « Supprimer », sauf pour un
  chèque déjà remis) : `.modal-actions:has(> .btn-primary) .detail-left-actions:has(> .detail-duplicate)` prend
  sa rangée.
- **Date future** : seule une dépense en attente ou en cours se date dans le futur (règle du serveur). L'écran
  n'empêche rien : il dit sous le champ de la date ce qu'en dira le serveur (`acc.futureNote`, d'après l'horloge de
  l'appareil : « permise » pour une dépense en attente ou en cours, « refusée » pour toute autre écriture, « à plus
  de cinq ans : vérifiez l'année » au-delà de la limite du serveur — les deux derniers en couleur d'erreur,
  `acc.futureRefused` : une note qui annonce un refus ne se lit pas comme un rappel), et le refus du serveur garde
  la fenêtre ouverte. Les notes des champs Date et Montant sont sous eux
  (`.acc-field-notes` : note de la date à gauche, `#acc-amount-note` à droite, qui **garde sa ligne**, vide ou
  non) : sur ordinateur elles partagent cette ligne, et rien ne bouge quand l'une paraît ; sur smartphone la note de
  la date a sa ligne, au-dessus. « Compris : … » s'efface à la sortie du champ du montant — donc pendant un clic
  ailleurs : ce qui est sous ces notes ne doit pas changer de place à ce moment-là (la largeur de la note de la
  date ne dépend pas de celle du montant ; textes de `futureNote` courts).
- **Dépense en attente ou en cours** : `draft.pending` (dépense seulement ; choisie, elle retire le pointage),
  `EntryRow.state` (carte `.acc-entry.pending`, état écrit à la place de « Pointé »), `stateFilters`, `pendingNote`
  (écritures affichées) et `pendingMemo` (exercice). Elle n'est comptée nulle part : toute somme faite dans le
  navigateur écarte `entry.pending != null` (`visibleTotals`).
- **Réunion d'une comptabilité à part** (`openMerge`, `mergePlan`, `mergeDraft`, `confirmMerge`) : l'aperçu se lit
  hors de la suite des enregistrements (aucun écran n'en dépend ; réponse d'une visite passée ignorée) ; la
  confirmation passe par `write(…, moves)` — l'écran reçu est la principale ; refusée : l'aperçu est relu, les choix
  encore possibles gardés.
- **Cases et listes sans modèle** : `[checked]` et `[selected]` ne remettent pas l'élément en place quand le modèle
  n'a pas changé (enregistrement refusé, lecture en échec). Le service reçoit donc l'élément et le rétablit
  (`toggleReconciled`, `setAccountKind`, `setOpening`), et l'écran recale la liste des exercices sur l'exercice
  affiché (`ngAfterViewChecked`).
- **Qui la voit** : `state.accountingAccess` (administrateurs toujours, sur ordinateur comme sur smartphone ; bureau
  une fois la comptabilité ouverte, `state.accountingEnabled`) décide de l'onglet (`NavService`) et de la lecture.
  **Elle s'ouvre et se ferme par son onglet** (`ACCOUNTING_TAB`, dans « Menus et onglets ») : il n'y a pas
  d'interrupteur à part. Fermée, `AppStateService.applySettings` tient l'onglet pour masqué sur les deux appareils
  (`state.hiddenNavs`), quoi que disent les listes reçues : l'éditeur le montre ainsi, et l'y afficher l'ouvre au
  bureau. Le message de l'éditeur dit alors « Comptabilité ouverte / fermée au bureau » d'après les réglages que le
  serveur vient de rendre (`NavEditorComponent.accountingTold` : `send` accepte un message composé à la réponse), et
  la Vue d'ensemble dit l'état et l'appareil où l'onglet reste masqué (`accountingState`). `acc.reserved`
  affiche aux administrateurs le rappel « Réservée aux administrateurs », qui dit où l'ouvrir ; `acc.empty` (ni compte ni nature) propose
  les comptes et natures de départ (`createDefaults`). Refermée pendant qu'un membre du bureau a l'écran ouvert :
  le 403 relit les réglages, et l'écran se ferme.
- **Fenêtres** dans le gabarit de l'onglet (comme la Gym) ; la visionneuse d'un justificatif vient **en dernier** : la
  coquille tient pour fenêtre du dessus la dernière `.modal-backdrop` du document. Un clic à côté de la fenêtre d'une
  écriture ne la ferme que si rien n'y a été saisi (`dismissEntry`).
- **Justificatifs** : un seul `<input type="file" accept="image/*,application/pdf" multiple>` (l'application Android
  propose alors l'appareil photo ou les fichiers) ; photo réduite par `utils/receipt-image.ts` avant l'envoi ; choisis
  avant le premier enregistrement, ils partent aussitôt l'écriture créée, et la fenêtre ne se ferme qu'ensuite. Un
  fichier choisi dans une fenêtre ne va jamais à la suivante (`entryWindow`). L'image s'affiche par une adresse
  `blob:` (le serveur ne sert un justificatif qu'en téléchargement), libérée à la fermeture ; un PDF se télécharge.
- **Refus d'une demande de fichier** (justificatif, classeur : `responseType: 'blob'`) : le message du serveur arrive
  lui aussi en `Blob`, que `state.serverMessage` ne sait pas lire — `tellFileError` le lit d'abord (`blob.text()`),
  puis le dit. À réemployer pour tout téléchargement dont le refus doit s'expliquer.
- **Prévision des salaires du professeur de Gym** (`o.gymForecast`, `AccountingGymForecast` ; absent hors de la
  comptabilité où la Gym est tenue) : bloc `section.acc-forecast` de la rubrique de la Gym — champ du tarif par
  séance (`#acc-session-rate`, champ de montant : `acc.setSessionRate(champ)` au départ du foyer ; vidé ou zéro :
  plus de tarif ; saisie non comprise : dite, le champ reprend le tarif enregistré ; inerte sans `acc.canEdit`).
  **Champ « sans modèle » enregistré au départ du foyer** : tant qu'un enregistrement est en route, la saisie
  suivante se compare au **dernier tarif demandé** (`rateAsked`), pas à celui de l'écran, qui retarde jusqu'à la
  réponse — sinon un tarif retapé pendant l'enregistrement du précédent est pris pour « inchangé » et abandonné
  sans rien dire ; le champ montre ce dernier tarif demandé jusqu'à sa réponse — **par le gabarit aussi**
  (`sessionRateText` posé dès la demande : un champ recréé entre-temps, rubrique quittée puis rouverte, montrerait
  sinon l'ancien tarif, et y passer le renverrait au serveur) ; enregistré, il prend le tarif de la **réponse**
  (elle n'est pas toujours affichée : autre exercice choisi entre-temps) ; refusé, celui de l'écran à cet instant
  (pas celui d'avant la saisie) ; et, enregistré, **rien n'est récrit sous une saisie en cours** (champ repris
  avant la réponse : `document.activeElement`) — sinon le tarif retapé était remplacé par celui qui venait d'être
  enregistré, et perdu sans rien dire. (Refusé dans ce même cas, le champ reprend le tarif en place : la liaison
  `[value]` le récrit dès que le texte du modèle change, et le refus est dit.) Sous le champ, une phrase à place fixe
  (`.acc-forecast-ratenote` : ses deux textes dans la même case de grille, un seul montré) : le tarif s'enregistre
  souvent pendant un clic sur ce qui est dessous, qui ne doit pas bouger sous le pointeur. Puis
  une carte à chiffres par mois (`acc.forecastRows`, `.acc-forecast-month` : séances, montant — « — » sans tarif) et
  le total (`acc.forecastTotal`). Les lignes sont composées dans `rebuild()` (`buildForecast` : nom du mois, montant
  déjà écrit) ; le serveur a tout calculé, rien ne se multiplie dans le navigateur. La rubrique de la Gym existe par
  `acc.gymTab` — `acc.showGym` (la « Section Gym » y est montrée) **ou** une prévision ; comme toute rubrique,
  seulement si la comptabilité a un exercice (`o.exercise`) — et s'appelle
  `acc.gymTabLabel` : « Gym », ou « Prévision » dans la comptabilité de la Gym, où elle ne porte que ce bloc
  (chiffres, boutons de saisie et écritures de la section restent sous `acc.showGym`). Les séances viennent de
  l'onglet Gym : une séance changée là-bas se voit ici à la relecture suivante (arrivée sur l'écran : `open()` ;
  écran resté affiché : `screenRefresh`).
- **Droits affichés** : `acc.canEdit` (bureau, hors lecture seule et « Vue comme une personne ») pour les comptes,
  natures, exercices et le pointage ; `acc.canWrite` (exercice affiché ouvert) pour les écritures ; `acc.entryLocked`
  et `acc.moneyLocked` dans la fenêtre, avec la raison dite (`lockReason`). Le serveur décide toujours.
- **Mise en page** : aucun tableau — une carte par ligne, dont les chiffres (`.acc-figs`) passent sous le nom quand
  la place manque ; filtres du Journal repliés sous « Filtres » sur smartphone (un filtre replié est retiré : jamais
  de filtre actif caché) ; styles du bloc « Comptabilité du bureau », à la fin de `redesign.css`.
- **Fenêtre d'une écriture** (`.modal-card.detail-card.acc-entry-card`) : un formulaire sur une colonne, plus haut
  qu'une fiche. Sur ordinateur elle a la hauteur maximale de toute fenêtre (`calc(100dvh - 2rem)`), pas celle des
  fiches (`min(88dvh, 820px)`), qui coupait une dépense en bas alors que l'écran avait la place (texte à 120 % sur
  un écran de 1080 px : la recette tenait, pas la dépense). « État » et « Pointé » y sont côte à côte
  (`.acc-state-row.two` : grille de deux colonnes, la ligne « État » défaite par `display: contents` ; la phrase
  `.acc-state-note` tient la place de la case quand la dépense n'est pas définitive) ; l'un sous l'autre sur
  smartphone. Toute ligne ajoutée à cette fenêtre se mesure : contenu (`scrollHeight`) contre hauteur montrée, pour
  une recette et une dépense, à 1366 × 820, 1536 × 864 et 1920 × 1080, à 100 et 120 %, sous Chrome et Firefox (dont
  la police de repli est plus haute : 25 à 50 px de plus).
- **Smartphone** (`appearance.isMobile`, comme l'onglet Stocks) : la comptabilité et la rubrique se choisissent dans
  une liste (`.acc-list-row` : `select.acc-book-select`, `select.acc-view-select` — « Chèques (2 à déposer) »), la
  liste des exercices porte son nom (« Exercice », options sans le mot) ; les puces `.acc-books` et les onglets
  `.acc-tabs` ne sont rendus que sur ordinateur. Soldes `.acc-balances` : une ligne par compte (nom à gauche,
  montant à droite, `white-space: nowrap` sur le montant seul), « Total », puis les soldes suivis ; la ligne choisie
  porte un filet à gauche, pas le fond bleuté des blocs (le vert d'un solde positif n'y a pas le contraste voulu).
  Ces listes natives (sans `ngModel`) sont ramenées au choix du service dans `ngAfterViewChecked`, comme la liste des
  exercices : une liste ne suit pas d'elle-même un modèle resté le même (choix resté sans suite).
- **Montants** (`utils/french-amount.ts` : `parseAmount`, `formatAmount`) : champ de **texte** `inputmode="decimal"`
  (jamais `type="number"`, qui refuse la virgule selon la langue du navigateur) ; point ou virgule suivis d'un ou
  deux chiffres : décimales, de trois : milliers ; ce qui est compris est dit sous le champ pendant la frappe
  (`amountHint`), ce qui ne l'est pas est refusé en le disant (`amountError`) — rien n'est deviné. Les soldes de
  départ passent par les mêmes fonctions (`allowNegative`). Tout nouveau champ de montant de la comptabilité fait de
  même.
- **« + Ajouter… »** dans les listes Nature, Rattachement et Mode de paiement de la fenêtre d'une écriture
  (`acc.adding`, `startAdding`, `confirmAdding`, gabarit `#addingField`) : la liste laisse place au champ du nom,
  ce qui est créé est choisi ; le foyer suit (`followAdding`). Absent quand l'écriture est verrouillée.
- **Plusieurs écritures à la fois** (`acc.selecting`, `acc.picked`, barre `.acc-bulk-bar`, fenêtre
  `.acc-bulk-card`) : la sélection ne contient **que des écritures affichées** — tout changement de filtre passe par
  `filtersChanged()`, qui la vide (le mode reste) ; changer de rubrique (`setView`, jamais `acc.view = …`),
  d'exercice ou de comptabilité y met fin (`endSelecting`), et `rebuild()` en retire ce qu'une relecture n'affiche
  plus. Un nouveau filtre appelle `filtersChanged()`, une nouvelle façon de quitter le Journal `endSelecting()`.
  En mode sélection, la carte bascule la case (`.acc-pick`) au lieu d'ouvrir l'écriture, et « Pointé » est inerte
  (`pointer-events: none` : l'appui revient à la carte). Le refus du serveur se dit **là où le geste a été fait** :
  `write(…, refused)` — un `refused` qui rend `true` a dit lui-même le refus (pas de message passager en double) ;
  la fenêtre reste ouverte avec ses choix (`bulkRefusal`), la suppression le dit dans la barre (`bulkError`) ; 404 :
  une écriture cochée n'existe plus, la liste est relue. La barre est collante sous `.top` et `.main .sub-bar`
  (`--acc-bulk-top`, mesuré par l'écran : leur hauteur dépend de l'appareil et de la taille du texte) et compte pour
  un niveau de « retour » (`data-back-depth`, `.sp-back-hook`) : le retour du téléphone termine la sélection. La
  confirmation d'une suppression compte les lignes touchées (écritures, justificatifs, chèques libérés) et ne promet
  la flèche « Annuler » que jusqu'à 200 (`OWN_UNDO_MAX_ROWS` du serveur).

## Favoris : étoile et bloc de l'Accueil

- `services/favorites.service.ts` (`favorites`) : mes étoiles (`has(kind, id)`, `toggle(kind, id)` — effet immédiat,
  annulé si le serveur refuse) et les lignes du bloc (`items`). Il se relit seul quand `state.me` change (compte,
  « Vue comme ») : rien à ajouter dans `AppComponent`. Chaque bascule reçoit les favoris à jour ; seule la réponse de
  la dernière demande s'applique. Au démarrage, la première lecture part avec celle des données (`favorites.start()`
  dans `AppComponent.ngOnInit`) et l'Accueil l'attend (`homeWaiting`, deux secondes au plus) : le bloc s'affiche
  d'emblée à sa taille. Sans liste connue (changement de compte ou de vue, lecture trop lente), il garde la place de
  son état vide (`.fav-waiting`, invisible) ; au retour sur l'Accueil, la dernière liste reste affichée pendant la
  relecture (`refresh()`). Favoris pas connus (`!favorites.loaded`) : rien n'est affirmé. La place de l'état vide porte
  « Chargement… » tant qu'une lecture est en route (`reading`), puis, après un échec ou un abandon (aucune réponse en
  10 s, `READ_TIMEOUT_MS`), « Favoris indisponibles pour le moment. » et « Réessayer » (`failed`, `retry()`) — même
  hauteur dans les trois états (`.fav-note`, posé par-dessus) ; l'étoile garde sa place, atténuée, sans `aria-pressed`
  (`.fav-star.unknown`), et son clic relit au lieu d'écrire (`toggle` ne fait rien sans liste connue). Relecture à
  chaque retour sur l'Accueil ; le message passager n'est dit qu'une fois par panne. Un échec ne garde jamais la liste
  d'un autre compte (elle est oubliée dès que le compte change), seulement celle, déjà lue, du même compte.
  **Clavier** : le foyer ne se perd pas quand ce qui le portait quitte le bloc (`keepFocus`, appelé au recalcul des
  lignes, avant que la page change) — favori retiré depuis sa ligne : l'étoile de la ligne qui prend sa place, sinon
  de la dernière, sinon le titre du bloc (`<h3 tabindex="-1">`, hors de l'ordre de tabulation) ; « Réessayer » reste à
  sa place, `aria-disabled`, pendant la relecture qu'il a demandée (`favorites.retried`) et garde le foyer si elle
  échoue, puis le foyer va à la première ligne, sinon au titre — jamais pris à qui est ailleurs. L'étoile « pas encore
  connue » est inerte pendant la lecture (`aria-disabled`, opacité .45) et ACTIVE après un échec (opacité .75 : au
  moins 3:1 avec son fond, WCAG 1.4.11 — ne pas la pâlir davantage). Règle générale : un bloc de l'Accueil nourri par sa propre requête ne s'affiche jamais
  réduit à son en-tête pour grandir ensuite — les blocs placés dessous sauteraient.
- **Ajouter l'étoile à un écran** : `FavoriteStarComponent` dans les `imports` du composant, puis
  `<app-favorite-star kind="task" [id]="t.id" [label]="t.description"></app-favorite-star>` dans la ligne (ordinateur
  ET smartphone quand l'écran a deux présentations) et dans le titre de la fiche. Le composant arrête le clic (la
  ligne ne s'ouvre pas), n'affiche rien sans identifiant ni en « Vue comme une personne » (l'hôte vide ne prend alors
  aucune place : `app-favorite-star:empty`), et porte `data-fav="type-id"` (repère de l'élément dans la page). Styles :
  bloc « Favoris » de `redesign.css` (28 px, zone tactile de 44 px par `::after` sous `@media (pointer: coarse)`,
  étoile pleine = jeton `--warning`).
- **Place de l'étoile dans une ligne** (bloc « Place de l'étoile des favoris dans les lignes », fin de
  `redesign.css`) : JAMAIS à la suite du texte du nom — elle passerait seule à la ligne quand le nom remplit la sienne,
  elle est plus haute qu'une ligne de texte (la ligne grandirait), et sa zone tactile recouvrirait le nom. Elle a une
  place à elle, la même dans toutes les lignes de l'écran : tâche — enfant direct de `.row`, hors flux dans le retrait
  à gauche du nom (ordinateur), au début de la deuxième ligne devant le responsable (smartphone) ; carte du smartphone
  à ligne de date (`fav-card`) — enfant direct de la carte, sur la ligne de la date, à droite : « À faire », entre la
  date et la case « Fait » (texte agrandi : la date passe sur deux lignes plutôt que de pousser la case hors de la
  carte) ; événement, À LA PLACE du chevron de la carte, à la hauteur de la première ligne de la date (la carte garde
  la mise en page qu'elle a sans étoile) ; tableau
  ou carte sans place libre (`fav-end` autour du nom : « À faire » sur ordinateur, compte rendu, stock, sondage) — au
  bout de la zone du nom, sur sa première ligne ; entrée administrative — À LA PLACE du chevron de la carte (même
  largeur : rien n'est pris au nom) ; page de notes — entre le titre et « + » ; événement du tableau du bureau — au bout de la cellule
  (`ev-name-fav`). Marges verticales négatives : elle ne compte que pour une ligne de texte. Zone tactile : décalée
  (`inset` de `::after`, même bloc) du côté où il n'y a ni texte ni bouton ; elle ne prend JAMAIS l'appui d'une autre
  ligne ou carte, ni d'un bouton de la page. Au doigt, Chrome essaie l'appui sur un carré d'environ 20 px autour du
  point et le donne au bouton le mieux placé de ce carré : s'arrêter 2 px avant le voisin ne suffit pas. La zone reste
  donc dans sa carte du côté où un voisin est à moins de 10 px (carte d'un événement, « À faire »), et s'arrête 9 px
  avant la ligne suivante quand les lignes sont collées (tâche), 10 px avant la carte suivante pour un compte rendu
  (7 px à 85 % et à 100 % : elle descend d'au moins 4,4 px sous l'étoile, 2,5 px à 85 % — un bouton de la carte du
  dessous, « Supprimer », entre aussi dans le carré de Chrome : la zone doit être plus loin de l'appui que lui). Critères : un appui posé sur un voisin à
  3 px ou plus de son bord va au voisin ; limite assumée, à ne plus corriger : sous Chrome, les 1 à 2 derniers pixels
  du bord d'un voisin peuvent encore aller à l'étoile. Elle fait 44 × 44 px, sauf là où la ligne ou la carte
  est plus basse — elle garde alors ses 44 px de large et au moins 32 px de haut (une exception : compte rendu à 85 %, 44 × 30) :
  tâche sur smartphone 44 × 35 ;
  tablette tactile (plus de 768 px) : tâche 44 × 36, tableau « À faire » 44 × 34 ; compte rendu sur smartphone :
  44 × 30 (85 %), 33 (100 %), 36 (120 %), 43 (150 %) ;
  événement sur smartphone au plus petit texte (85 %) : 44 × 39. À prouver par un sondage réel (`elementsFromPoint`,
  puis vrais appuis sur le bord des voisins : le bas de la carte du dessus ouvre CETTE carte), de 85 à 150 %, sous
  Chrome ET Firefox. Une règle `:active` (même bloc) fait du nom une cible à part entière : l'appui posé sur le nom
  reste au nom.
- **Règle pour un nouvel écran à étoile**, dans cet ordre : (1) chercher une place LIBRE de la ligne ou de la carte
  (ligne de la date, retrait, place d'un chevron décoratif) — l'étoile n'y coûte rien ; (2) à défaut, `fav-end` au
  bout de la première ligne du nom (le nom perd 36 px : à dire) ; jamais à la suite du texte. Dans le TITRE d'une
  fenêtre : `<span class="fav-keep">dernier mot<app-favorite-star …></span>` (le mot et l'étoile passent à la ligne
  ensemble : fiches de `detail-dialog`, fenêtre d'un article du stock) ; sur smartphone (768 px au plus), le titre
  partage sa ligne avec les flèches et la croix et n'a aucune place libre : l'étoile y prend la PLACE de l'icône du
  type (`.win-icon` gardée sans se montrer, étoile posée dessus hors du flux) — le titre et la fenêtre ont exactement
  la mise en page qu'ils ont sans étoile. À côté d'un champ dans une ligne flexible à
  retour à la ligne (titre d'une page de notes) : l'étoile est DANS le champ, à son bout droit (marge gauche négative
  de sa largeur et de l'écart de la ligne : elle ne compte pas dans la ligne ; `padding-right` du champ sous `:has(>
  app-favorite-star:not(:empty))` ; largeur de départ du champ bornée à celle de la ligne, `flex-basis: min(14rem,
  100% - 1px)`, sans quoi l'étoile passe à la ligne suivante sur smartphone à texte agrandi), rien ne passe à la ligne
  plus tôt. À prouver par le scénario
  `etoiles8.mjs` du lot (hauteur de chaque ligne avec et sans étoile, noms de longueur croissante, place fixe, aucun
  point du nom ni autre commande sous la zone sensible, rien qui dépasse, appuis réels) sous Chrome ET Firefox,
  ordinateur et smartphone, à 100 % et 150 %.
  Vérifier la zone tactile dans Firefox demande un profil « tactile » (`extraPrefsFirefox` :
  `ui.primaryPointerCapabilities` et `ui.allPointerCapabilities` à 1), Firefox n'émulant pas le smartphone.
- Bloc de l'Accueil : `pages/home-favorites.component.ts` (`<app-home-favorites>`, identifiant de disposition
  `favorites`), autonome — il rend sa carte, l'hôte est en `display: contents` (sans boîte : pour défiler jusqu'au
  bloc, viser `.home-favorites .card`). Un nouveau type s'ajoute à `KINDS`
  (nom, icône, onglet, saison) et à `open()` (fiche par `DetailService`, sinon `nav.go` puis l'élément). Les tableaux
  des groupes sont gardés tant que rien ne change (lignes non recréées : clics de Firefox).
  Les lignes viennent du serveur : relues à l'arrivée sur l'Accueil et, tant que le bloc est affiché, après chaque
  écriture réussie sur un élément (`utils/item-writes.ts`, signal émis par `auth.interceptor.ts` : une nouvelle route
  d'écriture d'un type à étoile s'ajoute à `ITEM_URL`). En-tête : tous les blocs déplaçables ont la même hauteur
  d'en-tête, avec ou sans lien à droite (étai `.home-block .card-head::after`, `redesign.css`).

## Personne affichée, image de profil, bouton « Annuler »

- **Une personne s'affiche par `<app-person [name]="…">`** (`components/person.component.ts`) : pastille ronde de
  28 px et nom. La pastille porte l'image que la personne a choisie dans « Mon compte », visible de tous
  (`services/avatars.service.ts`, `avatars` : annuaire lu une fois le compte connu, relu après cinq minutes et au
  changement de sa propre image), sinon ses initiales. **L'image se retrouve par un identifiant dès que l'écran en a
  un** : `[account]="…Key"` (clé du compte que portent les réponses qui nomment un compte : `createdByKey`,
  `avatarKey`, `senderKey`, `authorKey`, `ownerKey`, `key` — auteur d'un commentaire, d'un sondage, d'un compte rendu,
  d'un message du bureau, d'un « À faire »…) ou `[person]="…personId"` (membre, adhérent relié par le
  bureau, participant membre de la Fête retrouvé par `memberId`, membre de « Mes tâches à venir » : `memberPersonId`, responsable choisi dans une liste :
  `responsiblePersonId`, `globalResponsiblePersonId`, `administratorPersonId`) ;
  **jamais de rapprochement par le nom pour relier une personne à un compte ou à une image** : un nom seul
  (responsable resté sans identité…) garde ses initiales. Tout nouvel affichage d'une personne passe l'identifiant qu'il connaît. `[inline]="true"` dans une phrase ou une ligne de détail (le nom garde la taille du texte voisin),
  `[compact]="true"` pour la pastille seule (nom lu par les lecteurs d'écran). Ne plus écrire un nom de responsable
  ou d'auteur en texte nu ; une pastille propre à un écran (messagerie) lit `avatars.urlFor({ account, person })`.
  `MenuSelectComponent` a la même entrée `compact` (en-tête d'activité de la Liste sur smartphone). **Un responsable
  qui se choisit dans une liste ou un tableau** passe par `<app-menu-select kind="person">` (Planning › Liste, À venir,
  tableau des Événements), pas par un `<select>` : ses choix viennent de `personOptions(state.responsibleChoices)` ou
  `personOptions(state.globalResponsibleChoices)` (mêmes tableaux tant que la liste des membres ne change pas). **Les
  options de personne portent `personId`** (`PersonChoice` : membres actifs de la saison affichée, `MemberRow.personId` ;
  « À définir » et « All » sans personne) : le menu reçoit `[person]` (pastille, choix coché par l'identité — un nom
  seul n'est coché nulle part) et émet `(chosen)` avec l'option ; l'écran envoie **l'identité de l'option choisie**
  avec le nom (`tasks.setResponsible`, `events.setGlobalResponsible`), jamais un nom à rapprocher. Dans une fiche ou
  une fenêtre d'ajout, la liste native du choix d'un responsable est `<app-person-select [choices] [name] [person]
  (chosen)>` (`components/person-select.component.ts` : options par identité `p12` ou nom seul `nÀ définir`,
  `state.choiceKey`) ; un brouillon garde le nom et l'identité ensemble, une duplication les recopie ensemble.
  **La pastille se met AVANT le nom d'un membre partout où ce nom est affiché seul** : Présences (tableau et titre
  de la fiche), Événements (tableau et carte du smartphone), Administratif (référent, propriétaire), « Comptes et
  membres », « Mes tâches à venir »… Pas dans une liste déroulante native, ni au milieu d'une phrase (« modifié
  par… », lignes
  de l'Historique sur smartphone). Dans un titre, le nom passe à la ligne au lieu d'être coupé (bloc « profil18 »
  de `redesign.css`) ; dans la colonne des noms des Présences sur smartphone, il passe à la ligne au-delà de 34 % de
  l'écran. **Teinte** : la variable `--h` (`hueOf(nom)`) se pose sur la pastille ELLE-MÊME (`.avatar`), jamais sur
  un parent : `.avatar` en déduit la clarté de son fond (`--avatar-l` : 40 %, 30 % pour les teintes claires de 34 à
  196), ce qui garde aux initiales blanches un contraste de 4,5:1 pour toute teinte (vérifié sur les 360).
- **Membre désactivé** (`MemberRow.inactive` ; `state.inactiveMembers`, `state.isInactiveMember(nom)`,
  `state.personLabel(nom)`) : il n'est plus dans `state.responsibleOptions` / `globalResponsibleOptions` ni dans
  `state.regularMembers` (qui fait l'effectif des seuils). Là où il est encore responsable, son nom reste, suivi de
  « (désactivé) », **à l'écran seulement** : `<app-person … [inactive]="state.isInactiveMember(nom)">` et
  `<app-menu-select … [inactive]="…">` ; dans une liste native, le choix porté qui n'est plus proposé reste montré
  par une option de secours (`app-person-select` : `state.offersChoice`, libellé `state.personLabel(valeur)`).
  Tout nouvel affichage d'un responsable fait de même. Présences : `tr.att-inactive` en bas, cellules `.att-read`
  (lecture), sans liste ni bouton ; un membre n'a plus de « Retirer » (le participant, si). Planning : filtre rapide
  `tasks.onlyInactive` (puce « Membre désactivé », affichée seulement s'il y en a), `tasks.inactiveCount` ; le filtre
  « Responsable » garde les membres désactivés qui portent encore une tâche. Un nouveau filtre rapide s'ajoute à
  `clearFilters`, `filterKey`, `taskFiltered`, `collapseAllOnOpen` et aux compteurs de filtres actifs.
- **Administration › Comptes, « Membres »** (`shell/members-admin.component.*`, chargé à la demande par
  `settings-menu`, `showSection('accounts')`) : la liste vient de `GET /api/admin/members` et **chaque écriture la
  rend à jour** ; les textes de chaque ligne sont composés une fois (`lineOf`), les lignes ne sont pas recréées.
  Après une écriture : `state.loadDashboard()` (présences, listes de responsables et tâches en dépendent) ; après
  une annulation par la flèche (`undo.undone`) : la liste se relit. Fenêtres « Transférer » et « Remplacer »
  (`.modal-card.ma-card`) : elles disent ce qui va se passer et combien ; un refus du serveur (400, 409) y est dit
  (`.ma-refusal`), la fenêtre reste ouverte avec ses choix, et la liste est relue.
  **Poste au bureau** (même donnée qu'Administration › Bureau, `pages/bureau-team`, qui lit
  `GET /api/admin/members?seasonId=` de la saison affichée) : liste native par ligne (`select.ma-post-select`, options
  marquées par `[selected]` — pas de `ngModel`, que la liste remise à sa place après un refus ne suivrait pas), champ
  `input.ma-post-other` pour « Autre… » ; fonctions proposées et ordre de la composition : `utils/bureau.ts`. Le lien
  compte ↔ membre passe par `personId` (`MemberChoice`), jamais par le nom ; le droit comptable par
  `AccountingEditor.memberId`.
- **Bouton « Annuler »** (`services/undo.service.ts`, `undo`) : dans `.crumbs`, affiché seulement quand la personne
  a une action à annuler (`undo.available`), à droite du nom de l'écran, sur ordinateur comme sur smartphone (le
  logo garde sa place : il ramène à l'Accueil ; zone tactile de 44 px par `::after`, étendue vers le nom, jamais
  vers la saison). `undo.last` se relit après
  chaque écriture réussie sur des données métier : signal `dataWritten` de `utils/item-writes.ts`, émis par
  l'intercepteur — une nouvelle famille de routes que l'Historique ne suit pas s'ajoute à `UNTRACKED_URL`. Cette
  relecture est différée (500 ms) : actionné entre-temps, le bouton relit d'abord (`stale`, `wanted`) et ne propose
  qu'ensuite — jamais l'action d'avant à la place de celle qui vient d'être faite. Après une
  annulation, la coquille relit ce qui est affiché (`undo.undone`).
- **Fiche** : la croix et les flèches sont au-dessus du titre (`z-index`, bloc « Fiche sur smartphone » de
  `redesign.css`) ; tout élément positionné ajouté au titre d'une fiche doit le rester sous elles. **Ligne
  cliquable** : ne pas arrêter le clic sur un élément qui s'étire dans la ligne (`stopPropagation` sur un `span` de
  grille) — `detail.onRowClick` ignore déjà les boutons, les champs et les liens.

## Nom de l'association

Jamais le nom, le sigle, le domaine ou une adresse d'une association en dur dans un écran (ni dans un exemple de
saisie : employer `association.example`) : `state.org` (`name`, `shortName`, `appName`, `since`, `mailSender`, `tenantDomain`, `welcome`, `logoVersion`), reçu avec les réglages et vide
tant qu'ils n'ont pas été lus (prévoir l'affichage sans valeur). Le lien `state.sharepointUrl` peut être vide.
Logo : toujours `state.logoUrl` (adresse avec le numéro du logo choisi par les administrateurs), jamais
un fichier d'image en dur (`logo.png` n'est que le logo neutre par défaut). Ces valeurs changent sans rechargement (Administration › Identité, onglet `admin:identity` :
`shell/organization-identity.component`, chargé à la demande pour les administrateurs, affiché par
`app-settings-menu [embed]="['identity']"`). Paramètres › Apparence ne porte que les préférences de chacun et
l'apparence par défaut.

## Écran affiché : bleuté avec un trait dessous

Même repère partout que la barre du bas : texte `--primary-text`, trait `--primary` dessous, sans fond. Déjà stylés :
`.seg.sub-tabs button.on` (barre d'onglets), `.side-tab.active` (menu latéral), `.sub-menu-list button.on` (menu ☰).
Rubriques internes d'un écran (Gym : Participants / Séances) : `<div class="seg view-tabs">` avec des boutons `.on`.
Le trait est un `::after` ou une ombre : il ne doit jamais changer la taille ni la place d'un onglet. Les puces de
filtre (`.admin-cat`, `.chip`) restent des puces pleines : ce sont des filtres, pas des écrans.

## Composants communs

- Carte de réglages : `.set-card .set-row` avec `.txt` et `.ctl`, sans largeur propre au champ. Le champ `.input` ou
  le groupe `.seg` occupe la colonne de droite, puis toute la largeur sous le texte sur téléphone. Les interrupteurs
  restent à droite du texte. Dans une barre, reprendre `--control-h` pour les commandes voisines.
- Compteurs : `{{ n | plural:'tâche' }}` ou `{{ n | plural:'message non lu':'messages non lus' }}` avec `PluralPipe`
  (`components/plural.pipe.ts`), `plural(n, 'tâche')` en TypeScript (`utils/typography.ts`). Zéro et un au singulier,
  espace insécable après le nombre. Dans les gabarits, écrire `«&nbsp;{{ valeur }}&nbsp;»`. Pour les commandes :
  `<app-icon>` au lieu d'un glyphe et, pour un fichier, un vrai bouton `(click)="fichier.click()"` accessible au clavier.
- Ordinateur : `.page` occupe toute la largeur et tout part du même bord gauche ; seuls ses enfants sont limités à
  1280 px (sauf écrans larges, liste en fin de `redesign.css`). Ne pas recentrer une page ni lui donner une largeur
  propre : le titre et les onglets se déplaceraient d'un écran à l'autre.
- Fiche (`.modal-card.detail-card`) : au centre sur ordinateur ; avec commentaires, envelopper les champs dans
  `.detail-cols > .detail-main` et les commentaires dans `.detail-aside` (deux colonnes à partir de 1000 px).

- **Formes rondes, jamais ovales** (bloc « Formes rondes » à la fin de `redesign.css`) : un bouton rond de taille fixe
  (`.info-btn`, `.photo-select`, `.photo-day-select`, pastilles de couleur, `.scroll-top`, `.avatar-btn`) doit y être
  ajouté, sinon la hauteur minimale des zones tactiles (32, 36 ou 44 px selon l'appareil et la densité) l'étire en
  ovale ; la zone sensible est agrandie par un `::after` invisible. Un compteur (`.chip .n`, `.side-count`,
  `.cat-count`, `.admin-cat-count`, `.stock-icon-count`, `.chat-badge`, `.sub-count`, `.bnav-badge`) reprend la règle
  commune (rond en `em` pour un ou deux chiffres, gélule au-delà) : ne pas lui donner de `padding` horizontal propre.
  Les étiquettes de texte (`.status`, `.ev-tag`, `.chip`) restent des gélules.
- **Filtre choisi** (bloc « Filtre choisi », fin de `redesign.css`) : une liste de filtre réglée sur autre chose que
  « Tous… » porte la classe **`filter-on`**, posée par le gabarit d'après l'état du filtre
  (`[class.filter-on]="gym.filter !== 'all'"`) — sur la liste native (Gym, Adhérents, Photos, et sur smartphone
  Stocks et Administratif) ou sur le bouton d'`app-multi-choice` (comptabilité, `values.length > 0`). Aspect : fond
  `--primary-soft` posé en voile sur `--surface` (en sombre le jeton est translucide, et la liste déroulée d'une
  liste native reprend la couleur de fond de celle-ci), texte `--primary-text`, bord `--primary` ; les choix de la
  liste gardent les couleurs ordinaires. **Couleurs seules** : ni gras, ni épaisseur de bord, ni marge — la boîte ne
  change ni de taille ni de place (la liste d'un filtre de la comptabilité reste dépliée pendant qu'on y choisit).
  Même aspect pour `app-multi-select` (`.ms-toggle.active`, Planning et Historique) et les boutons de filtre des
  Photos (`.photo-filter-toggle.active`, qui gardent en plus leur contour doublé : leur texte ne change pas, il
  faut un repère qui ne soit pas une couleur). **Sur un bouton `.btn`, `filter-on` ne suffit pas** :
  `.app-shell .btn:hover`, plus précise, retire le voile au survol — reprendre la règle de
  `.photo-filter-toggle.active`. Contraste : axe-core ne tranche pas sur ce fond en dégradé (« incomplete ») ; il
  se calcule d'après les jetons (texte sur fond : 5,8:1 en clair, 6,5:1 en sombre).
  Toute nouvelle liste de filtre pose `filter-on` ; pas une liste qui ne
  filtre pas (exercice, comptabilité, rubrique, section des Notes, tri), ni un champ de recherche (son texte se
  voit). Les puces et onglets (`.chip.on`, `.admin-cat.active`) ont leur propre marque.
- Interrupteur : `<input type="checkbox" class="switch" aria-label="…">` (piste fine, bouton rond). Son style est sous
  `.app-shell input[type='checkbox'].switch` : un sélecteur moins précis est écrasé, sur smartphone, par la règle des
  cases à cocher (l'interrupteur devient un carré).
- Liste d'une rubrique (Stocks, Administratif, Notes) : actions (`.stocks-header-actions`), filtre en puces `.admin-cats`
  sur ordinateur et en liste déroulante `.stock-filter-select` sur smartphone, recherche `.stock-search-input`, puis une
  carte `.entry-card.stock-card` par ligne ; le détail est dans la fiche. Pas de tableau large ni d'émoji : `<app-icon>`.
- **Lignes à ordonner par leur poignée** (fenêtres « Sections… » des Notes, « Catégories… » des Stocks et de
  l'Administratif) :
  `components/row-sort.directive.ts` — `<div [appRowSort]="ids" [sortLabel]="nomDe" (sorted)="enregistrer($event)">`,
  chaque ligne porte `data-sort-id` et contient `<button class="row-grip" data-sort-grip aria-label="Déplacer …">`
  (icône `grip`). Glisser à la souris comme au doigt, sans appui long (la poignée ne sert qu'à cela :
  `touch-action: none`) ; flèches haut / bas sur la poignée, place annoncée (zone `aria-live` créée par la
  directive), focus gardé ; `Échap` annule. L'ordre du DOM ne change qu'au lâcher (ligne saisie et voisines déplacées
  par `transform`) ; la directive émet le nouvel ordre, que le service applique AUSSITÔT à sa liste (tableau
  d'identifiants gardé : même référence tant que la liste ne change pas) puis enregistre en UN appel — une seule
  action de l'Historique, par `utils/latest-write.ts` (`LatestWrite` : un enregistrement à la fois, la dernière
  demande fait foi — flèche tenue enfoncée, réseau lent). Dans une fenêtre, c'est la fenêtre qui défile près de ses
  bords (`scroller` de `pointerDrag`), jamais la page derrière. Pas de boutons ▲ ▼ en plus. À réemployer pour toute liste courte à
  ordonner dans une fenêtre ; les listes d'un écran (pages de Notes, « À faire », articles) gardent
  `TileReorderDirective` (appui long sur la ligne entière).
- **Catégories des Stocks** (`StocksService`) : `managedCategories` est la liste du serveur (ordre choisi, catégories
  sans article comprises), relue avec les articles ; `categories` (onglets, liste du smartphone, liste de la fiche,
  fenêtre « Catégories… ») = cette liste, puis les catégories d'articles qui n'y figurent pas. Une catégorie se
  désigne par son NOM (égalité exacte), jamais par un identifiant. `utils/stock-categories.ts` ne fournit plus que
  des suggestions : noms proposés à la saisie d'une nouvelle catégorie (`<datalist>`), sous-catégories proposées.
- Ligne cliquable d'un encadré de l'accueil : `<button class="todo-item todo-link">`, sans bouton d'action en plus.
- **Blocs de l'Accueil déplaçables** (`pages/home-page.component.*`, styles à la fin de `redesign.css`). Chaque bloc a
  un identifiant STABLE en anglais (`utils/home-layout.ts` : `HOME_BLOCKS`, place d'origine dans
  `HOME_DEFAULT_LAYOUT`). La disposition — deux listes d'identifiants, colonne 1 puis colonne 2 — est gardée par
  compte et par appareil dans les préférences d'apparence (`appearance.homeLayout` / `setHomeLayout`, champ
  `homeLayout`, absent = disposition d'origine ; `PUT /api/me/appearance`). Le serveur
  (`UserAppearanceService.HOME_BLOCKS`) refuse (400) un identifiant inconnu ou en double ; le navigateur les ignore
  (`normalizeHomeLayout`) et place un bloc absent de la disposition gardée à la fin de sa colonne d'origine.
  - **Ajouter un bloc** : son identifiant dans `HOME_BLOCKS` et `HOME_DEFAULT_LAYOUT` (`utils/home-layout.ts`) ET dans
    `HOME_BLOCKS` de `UserAppearanceService` (sinon l'enregistrement de toute disposition est refusé) ; une entrée
    dans `HomePageComponent.blocks` (`label` lu dans la poignée et les annonces, `shown` : condition d'affichage) ; un
    `@case ('<id>') { … }` dans `home-page.component.html`, qui rend une `<section class="card">` avec son
    `.card-head` (un composant autonome convient). La poignée, l'enveloppe `.home-block[data-block]` et le clavier sont
    fournis par la boucle : rien à écrire dans le bloc. Ne jamais renommer ni retirer un identifiant déjà enregistré
    chez des utilisateurs (un identifiant connu sans bloc affiché garde simplement sa place).
  - Un bloc masqué pour le rôle ou l'état du moment (`shown()` faux) GARDE sa place enregistrée. Sur une seule colonne
    (smartphone, fenêtre ≤ 1100 px), l'ordre affiché est colonne 1 puis colonne 2 ; un bloc déplacé rejoint la colonne
    du bloc avant lequel il se pose (`moveHomeBlock(…, null, …)`).
  - **Glisser à pointeur** : `utils/pointer-drag.ts` (sans Angular) — `pointerDrag($event, { start, move, end })` dans
    le `pointerdown` de la poignée, hors de la zone d'Angular, et `guardTouchDrag(element)` posé une fois (écouteur
    `touchmove` non passif qui ne retient le défilement QUE pendant un glisser au doigt). Souris : dès 4 px ; doigt :
    après un appui long de 450 ms (sinon la page défile : `touch-action: pan-y` sur la poignée seulement) ; défilement
    automatique près des bords ; `Échap` / `pointercancel` annulent. Pendant le glisser, l'ordre du DOM ne change PAS
    (sinon la capture du pointeur et des clics se perdent) : le bloc saisi passe en `position: fixed`
    (`.home-lifted`), un repère de sa hauteur (`.home-drop`) tient la place visée, et l'ordre n'est appliqué — et
    enregistré, une seule fois — qu'au lâcher. À réemployer pour tout nouveau glisser ; toujours avec l'équivalent
    clavier (poignée = bouton, flèches, annonce dans une zone `aria-live`, focus remis sur la poignée après le rendu).
  - Un refus du serveur remet la disposition précédente et passe par `state.onWriteError` ; en « Vue comme une
    personne », comme le thème, rien n'est envoyé (gardé dans le navigateur seulement).
  - **Blocs redimensionnables** : un bloc qui porte une liste a, au milieu de son bord bas, une poignée
    (`button.home-size`, gabarit `#sizer` de `home-page.component.html`, rendu à la fin du `@case` du bloc avec le
    nombre de lignes qu'il a à montrer ; absente sous deux lignes) : glisser vers le bas ou le haut — même
    `pointerDrag`, aperçu pendant le geste (`sizing`), enregistrement au lâcher, `Échap` annule — ou flèches bas /
    haut, avec annonce. Le nombre de lignes de chaque bloc (`HOME_DEFAULT_ROWS` de `utils/home-layout.ts` : nombre
    d'origine ; 1 à 30) est gardé comme la disposition (`appearance.homeRows` / `setHomeRows`, champ `homeRows` :
    seuls les blocs qui s'écartent de l'origine ; `HOME_ROW_BLOCKS` de `UserAppearanceService` refuse un bloc sans
    liste ou un nombre hors bornes) ; « Rétablir la disposition » remet les deux (`appearance.resetHome`). Le gabarit
    rend les lignes par `firstRows('<id>', liste)` (tableau gardé : lignes non recréées) et « et N autre(s) » par
    `rowsOf('<id>')` ; un bloc rendu par un composant reçoit `[rows]="rowsOf('<id>')"` et dit combien de lignes sa
    poignée peut régler (Favoris : `resizableLines`, zéro tant que « Tout voir » montre tout ; un nouveau nombre lui
    fait quitter « Tout voir »). `resizedHomeRows`
    compte à partir de ce qui est AFFICHÉ ; un bloc ramené à tout montrer reprend son nombre d'origine. La poignée
    ne recouvre aucune ligne (marge basse de la carte, bloc « taille18 » de `redesign.css`) : à vérifier par
    `elementFromPoint` au bas de la dernière ligne, à 100 et 150 %.

## Accessibilité (vérifiée par axe-core, WCAG 2.1 AA)

- Bouton sans texte : `aria-label` + `title`. Icône : `<app-icon name="…">` (`icons/line-icons.ts`, seul jeu d'icônes : un nom inconnu n'affiche rien).
- Champ sans `<label>` visible : `aria-label`. Texte réservé aux lecteurs d'écran : classe `visually-hidden`.
- Ligne cliquable : classe `tappable` (rendue atteignable au clavier par `utils/a11y.ts`).
- Contraste : utiliser `--text`, `--muted`, `--primary-text` sur `--surface` / `--surface-2` ; vérifier aussi en sombre.
- Texte animé (message d'accueil de l'Accueil, `pages/home-welcome.component.ts`, à prendre pour modèle) : le texte
  complet est dans l'élément dès le départ, en vrai texte `visually-hidden` (pas d'`aria-label` sur un titre), la partie
  animée est `aria-hidden`, découpée en mots insécables (`.wave-word`) et en lettres (`.wave-letter`, rang `--i`) : la
  place du texte entier est réservée. L'animation est en CSS (`@keyframes home-wave` de `redesign.css` : fondu et
  montée de 50 px par `transform`, qui ne déplace rien dessous ; `animation-delay: calc(var(--i) * var(--pas))`), sans
  minuteur par lettre. Le composant ne pose que deux classes sur le titre, hors d'Angular : `wave-on` (à jouer) et
  `wave-wait` (`animation-play-state: paused` : fenêtres d'ouverture pas encore décidées — `myTasks.startupDecided` —,
  fenêtre ouverte par-dessus, onglet caché) ; à l'`animationend` de la dernière lettre, classes et écouteurs sont
  retirés. Un texte mis en attente ne doit jamais rester invisible : toute lecture en échec décide aussi, et sans
  décision au bout de 4 s (lecture sans réponse) la vague part — seul minuteur, annulé dès le départ.
  Fondu bleuté : seconde animation de même durée (`home-wave-tint` : `color: var(--primary)` et léger `text-shadow`
  au départ, arrivée non déclarée = couleur du titre) — séparée de la montée, qui reste confiée au compositeur.
  Animations réduites → même tour de rôle en simple fondu, bleuté, sans déplacement ni halo : `styles.css` ramène
  toute durée d'animation à zéro, une animation voulue dans ce mode redéclare donc sa durée avec `!important` sous un
  sélecteur plus précis.
- **Animations et réglage « Animations »** (Paramètres › Apparence : Activées / Automatique / Réduites, par appareil,
  `appearance.motionMode` / `setMotionMode`). **« Activées » est le réglage de départ**, sur ordinateur comme sur
  smartphone : sans choix enregistré, les animations jouent même si le système demande de les réduire. Ce qui est
  gardé : champ `motion` (`on` ou `reduced`) pour « Activées » ou « Réduites », champ `motionAuto` pour
  « Automatique » (jamais les deux ; `motionModeOf` de `utils/motion.ts` décide, `public/boot.js` applique la même
  règle avant Angular). Une seule décision, décrite dans `utils/motion.ts` : classe `motion-on` (« Activées ») ou
  `motion-reduce` (« Réduites ») sur `<html>`, aucune en « Automatique » (le réglage du système décide). Toute
  nouvelle animation la respecte :
  - une animation ou transition ordinaire n'a rien à faire : la règle générale de `styles.css` ramène ses durées à
    zéro quand les animations sont réduites ;
  - une règle propre au mouvement réduit s'écrit **deux fois**, jamais sous la seule requête du système :
    `@media (prefers-reduced-motion: reduce) { html:not(.motion-on) … { … } }` et `html.motion-reduce … { … }` ;
  - le code n'interroge jamais `matchMedia('(prefers-reduced-motion…)')` : `reducedMotion()` avant d'animer,
    `scrollBehavior()` pour `scrollTo` / `scrollIntoView` (jamais `behavior: 'smooth'` en dur) ;
  - à vérifier dans Chrome et Firefox, système réduit ou non × les trois réglages (`ui.prefersReducedMotion` du
    profil de Firefox ; `emulateMediaFeatures` sous Chrome).

## Paramètres communs

`AppStateService.applySettings` les applique ; ils sont relus au démarrage, au retour de l'application au premier plan et
en changeant d'écran s'ils ont plus de 15 s (`refreshSettings`, pas dans la rubrique Administration). Un service qui
dépend d'un réglage s'abonne à `state.settingsApplied` (ex. `PhotosService` regroupe le fil autrement). Enregistrer par
`state.saveSettings(…)` (pas `api.updateSettings`) et appeler `state.settingsEdited()` avant un changement appliqué sans
attendre le serveur : la réponse d'une lecture partie avant est alors ignorée. Onglets masqués : un interrupteur envoie
`{ navMask: { device, key, hidden } }`, jamais la liste entière (une liste périmée déferait les changements d'un autre).
Menus et onglets (`shell/nav-editor.component.*`, chargé à la demande ; calcul dans `utils/nav-layout.ts`, miroir de
`NavLayout.java`) : de même un changement à la fois — `{ navLabel: { key, label } }` (vide : libellé d'origine),
`{ navMove: { device, key, menu, before } }` (menu ou onglet placé devant `before`, à la fin si absent ; `menu` = menu
d'arrivée d'un onglet), `{ navReset: { device } }`. Glisser-déposer : événements de pointeur (souris et doigt), et
toujours l'équivalent clavier (poignée = bouton, flèches, Entrée, Échap, zone `aria-live`).

## Carte de réglages qui a son propre état serveur

Administration › Sauvegarde, « Export de la comptabilité dans SharePoint » (`shell/accounting-export.component.*`),
comme Administration › Comptes, « Membres » (`shell/members-admin.component.*`) : composant autonome
`section[app-…]` qui porte lui-même les classes de la carte (`host: { class: 'card set-card …' }`), chargé à la
demande par `settings-menu` sous `showSection(…)` (`@defer (on immediate)` avec `@placeholder` et `@error`) — le
bundle initial n'en grossit pas, et seuls les administrateurs le chargent. Ne pas ajouter son état à
`settings-menu.component.ts`. La carte de l'export lit son état à sa création (`GET /api/backup/accounting-export`) :
seule la réponse de la dernière lecture s'applique, un dépôt réussi rend l'état (et périme les lectures parties
avant) ; un dépôt en échec dit le message du serveur puis relit l'état, où l'erreur vient d'être enregistrée — elle
n'est montrée que si elle est plus récente que la dernière réussite (dates au même format, comparées en texte).
La liste « Fréquence » (`select.ax-frequency` : chaque jour, chaque semaine, chaque mois) est le réglage commun
`accountingExportFrequency`, enregistré de même ; liste sans modèle (`[selected]`), que le composant remet à sa place
quand le serveur refuse, et l'état est relu après le choix (le nombre de classeurs gardés suit la fréquence). Sous
la liste, la carte ne promet l'avertissement du rapport hebdomadaire que s'il est activé (`state.adminReportEnabled`,
désactivé au départ) ; sinon elle dit qu'il est désactivé et où l'activer — ne jamais annoncer à l'écran un
avertissement qui dépend d'un réglage sans lire ce réglage.
L'interrupteur est le réglage commun `accountingExportEnabled` (`state.saveSettings`, puis `applySettings`) : case
sans modèle, que le composant remet à sa place quand le serveur refuse. Chemin de dossier, nom de fichier et message
d'erreur sont de longs mots sans espace : `overflow-wrap: anywhere` (bloc de la carte, fin de `redesign.css`), à
vérifier à 360 px et 150 %.

## Administration › Sécurité (`shell/sign-in-failures.component.*`)

Connexions échouées : écran chargé à la demande, sans service. La coquille ne l'affiche que pour `state.isAdmin &&
!state.accountLeft` : il est détruit, données comprises, dès que le compte ou la « Vue » change. Tri, recherche et
filtres se font sur les lignes déjà lues (2 000 au plus) et ne sont pas gardés ; barre et filtres repliables :
`.acc-toolbar`, `.acc-filters`, `app-multi-choice`.

- « Exporter » et « Effacer » portent sur `target` : les lignes cochées, sinon celles que laissent les filtres, et leur
  bouton le dit. `filtersChanged()` vide la sélection ; « tout cocher » ne coche que les lignes à l'écran.
- Tri par en-tête : bouton dans le `th`, `aria-sort` sur le `th` trié seulement ; une valeur inconnue reste à la fin dans
  les deux sens. Smartphone : cartes et liste « Trier ».
- Lien des e-mails d'alerte : `?ouvrir=securite`.

## Ajouter un réglage administrateur

Champ dans `AppSettings` (modèles) → `AppStateService.applySettings` → interrupteur dans
`shell/settings-menu.component.html` (`setFlag('monReglage', …)`, message dans `settings-menu.component.ts`) → ligne
d'état dans `pages/admin-overview.component.ts` si utile. Côté serveur : voir le skill `app-backend`.

## Angular 22 : ce que la version impose

- **Chaque composant déclare sa stratégie** : `changeDetection: ChangeDetectionStrategy.Eager` (vérifié à chaque passe,
  comme avant). Depuis Angular 22, un composant qui n'en déclare pas est `OnPush` : il ne se rafraîchit plus quand un
  service change. Contrôle : `grep -rL "changeDetection:" $(grep -rl "@Component(" frontend/src)` ne rend rien.
- `provideHttpClient(withXhr(), …)` (`app.config.ts`) garde `XMLHttpRequest` ; sans lui, `HttpClient` passe par `fetch`.
- Dans un modèle, `a?.b` rend `undefined` et non plus `null` ; `$safeNavigationMigration(…)` (`notes-tab`) garde
  l'ancien résultat là où la différence compte (valeur d'un `[ngModel]`).
- `*ngIf` / `*ngFor` restent permis (dépréciés, sans échéance) : pas de conversion en bloc vers `@if` / `@for`.
- Outils : TypeScript 6.0.x (Angular 22 refuse TypeScript 6.1 et 7), Node.js ^22.22.3, ^24.15 ou ≥ 26, pnpm à la
  version du champ `packageManager`. La construction fusionne les morceaux de démarrage en un seul `main-….js`.
- Navigateurs : Chrome, Edge, Firefox ≥ 119, Safari ≥ 17 (« Baseline » d'Angular 22) ; pas de fichier `browserslist`.
- Budget du bundle initial (`angular.json`) : seuil d'alerte relevé de 1,2 à 1,3 Mo à la montée, puis à **1,5 Mo**
  avec les blocs déplaçables de l'Accueil, le menu rangé par chacun et les favoris (1,38 Mo, 275 kB transférés ;
  décisions des 26 et 27/11/2026). À code égal, Angular 22 et son outil de construction pèsent 78 kB bruts de plus (1,196 → 1,28 Mo) ;
  la taille transférée, elle, ne bouge presque pas (250,7 → 254,2 kB compressés), en 2 fichiers JavaScript au
  lieu de 7 au démarrage. Aucun écran n'a été sorti du bundle initial pour autant : Gym, Stocks et Notes y restent.

## Construire

```bash
pnpm --dir frontend run build      # doit se terminer sans erreur ni avertissement
rm -rf backend/src/main/resources/static/* && cp -r frontend/dist/gestion-association-frontend/browser/* backend/src/main/resources/static/ && cp frontend/dist/gestion-association-frontend/3rdpartylicenses.txt backend/src/main/resources/static/
```
