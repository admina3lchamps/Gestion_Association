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
- Le message temporaire s'affiche avec `state.showToast('…')` ; une erreur d'écriture avec `state.onWriteError(e)`, une
  lecture en échec avec `state.onReadError(e)`.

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
- Barre du haut sur smartphone : à 360 px il ne reste qu'une centaine de pixels pour le nom de l'écran (logo, saison,
  recherche, cloche, compte). Tout ajout dans cette barre se mesure à 360 px sur plusieurs écrans (titres longs :
  « Chronologie », « Comptes rendus », « Accès et affichage »), sinon les titres sont coupés.
- La taille du texte est réglable jusqu'à 150 % (et le téléphone peut l'agrandir encore) : un libellé sur une ligne dans
  une colonne étroite déborde. Barre du bas : `AppComponent.fitBottomNav` réduit les libellés (`--bnav-scale`), relancé
  au redimensionnement. Vérifier les écrans touchés avec le texte à 150 % (Paramètres › Apparence, bouton « A+ »).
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
- Suppression depuis une liste : toujours une confirmation (`events.confirmRemoveEvent`, `members.confirmRemoveMember`),
  comme dans la fiche.
- Ménage du CSS : une classe n'est morte que si elle n'apparaît dans aucun `.html` / `.ts` (classes construites
  comprises) ; une classe citée dans `:where(…)`, `:is(…)` ou `:not(…)` ne rend pas le sélecteur mort.

## Galerie photos (Échanges › Photos)

- `services/photos.service.ts` tient tout l'état (fil par tranches, filtres, photo ouverte, sélection, lot d'envoi). L'écran
  (`tabs/photos-tab`) et ses fenêtres (`dialogs/photo-viewer`, `photo-upload-dialog`, `photo-editor`, `photo-collage`) sont
  **chargés à la demande** par `@defer` dans `app.component.html` : le bundle initial est à la limite de son budget
  (1,2 Mo) ; un nouvel écran volumineux se charge de la même façon plutôt que de relever le budget.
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
filtre (`.admin-cat`, `.stock-pill`) restent des puces pleines : ce sont des filtres, pas des écrans.

## Composants communs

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
- Interrupteur : `<input type="checkbox" class="switch" aria-label="…">` (piste fine, bouton rond). Son style est sous
  `.app-shell input[type='checkbox'].switch` : un sélecteur moins précis est écrasé, sur smartphone, par la règle des
  cases à cocher (l'interrupteur devient un carré).
- Liste d'une rubrique (Stocks, Administratif, Notes) : actions (`.stocks-header-actions`), filtre en puces `.admin-cats`
  sur ordinateur et en liste déroulante `.stock-filter-select` sur smartphone, recherche `.stock-search-input`, puis une
  carte `.entry-card.stock-card` par ligne ; le détail est dans la fiche. Pas de tableau large ni d'émoji : `<app-icon>`.
- Ligne cliquable d'un encadré de l'accueil : `<button class="todo-item todo-link">`, sans bouton d'action en plus.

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
  `prefers-reduced-motion: reduce` → même tour de rôle en simple fondu, sans déplacement : `styles.css` ramène toute
  durée d'animation à zéro, une animation voulue dans ce mode redéclare donc sa durée avec `!important` sous un
  sélecteur plus précis.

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

## Ajouter un réglage administrateur

Champ dans `AppSettings` (modèles) → `AppStateService.applySettings` → interrupteur dans
`shell/settings-menu.component.html` (`setFlag('monReglage', …)`, message dans `settings-menu.component.ts`) → ligne
d'état dans `pages/admin-overview.component.ts` si utile. Côté serveur : voir le skill `app-backend`.

## Construire

```bash
pnpm --dir frontend run build      # doit se terminer sans erreur ni avertissement
rm -rf backend/src/main/resources/static/* && cp -r frontend/dist/gestion-association-frontend/browser/* backend/src/main/resources/static/ && cp frontend/dist/gestion-association-frontend/3rdpartylicenses.txt backend/src/main/resources/static/
```
