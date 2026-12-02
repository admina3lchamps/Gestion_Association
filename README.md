# Gestion Association (Spring Boot + Angular + Azure)

**Gestion Association** est une application web libre de gestion d'une association : planning des activités et de leurs tâches, événements, membres et présences, bureau, stocks, documents, sondages, messagerie interne, galerie de photos, notifications par e-mail et sur téléphone (application Android). Chaque association l'installe à son propre nom, avec son logo et ses réglages : voir [Installer l'application pour votre association](#installer-lapplication-pour-votre-association).

**Logiciel libre** sous licence [GNU AGPL version 3](LICENSE) : voir [Licence](#licence).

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

Pour refaire ces captures après une évolution de l'interface : démarrer l'application en local sur une base neuve, sans réglage ni fichier propre à une installation (voir [Démarrage en local](#démarrage-en-local)), puis lancer `scripts/dev/captures-readme.mjs` avec `node`, depuis un dossier où `puppeteer-core` est installé — la marche à suivre est en tête du script, qui refuse de photographier une application réglée au nom d'une association. Chaque image se regarde avant d'être commitée.

## Fonctionnalités

> **Interface (refonte).** L'application s'organise en **rubriques** : **menu latéral** sur ordinateur, où chaque rubrique se
> déplie sur ses onglets (la rubrique affichée est dépliée ; un nouveau clic sur son libellé la replie, le suivant la redéplie ; le chevron en déplie d'autres sans changer d'écran ; menu
> réductible aux icônes, automatiquement réduit sur tablette : les onglets s'affichent alors en haut de la page),
> **barre du bas**, onglets en haut de la page (figés pendant le défilement) et **bouton flottant « + »** sur smartphone. Sur ordinateur,
> la Chronologie, les Présences, les Ressources (Notes comprises) et les Photos occupent toute la largeur de l'écran ; dans Planning › Liste, les
> catégories sont en retrait de l'activité et les tâches en retrait de leur catégorie. Sur smartphone, les onglets d'une rubrique peuvent aussi
> s'afficher dans un menu ☰ (Paramètres › Apparence) ; un trait sous l'icône de la barre du bas
> repère la rubrique affichée, et de même l'onglet affiché est **bleuté avec un trait dessous** partout (menu latéral, onglets en haut de la page,
> menu ☰, rubriques Participants / Séances de la Gym), sans qu'aucun onglet ne change de place. Les interrupteurs ont une piste fine et un bouton rond (bleu : activé). Notes : sections en puces sur ordinateur,
> en liste déroulante sur smartphone, comme les catégories des Stocks et de l'Administratif. Dans la suite de ce
> document, « onglet X » désigne la sous-rubrique correspondante :
>
> | Rubrique | Sous-rubriques |
> |---|---|
> | **Accueil** | Message d'accueil de l'association (le texte d'accueil réglé par les administrateurs, sinon « <nom de l'association>. Bienvenue ! » — soit « Mon association. Bienvenue ! » tant que rien n'est réglé) affiché **en vague** à l'ouverture de l'application : les lettres arrivent l'une après l'autre en montant, avec un **fondu bleuté** — chaque lettre arrive teintée du bleu de l'application, avec un léger halo, puis prend la couleur du titre : une traîne bleue suit la vague — (environ 2 s ; la vague attend la fermeture des fenêtres d'ouverture — message du bureau, « Mes tâches à venir » ; texte affiché entier au retour sur l'Accueil, vague rejouée si le texte change ; animations réduites — réglage « Animations » de Paramètres › Apparence sur « Réduites », ou sur « Automatique » quand l'appareil demande de les réduire : les lettres apparaissent à leur tour par un simple fondu, bleuté lui aussi, sans déplacement ni halo), message épinglé, boutons « Espace bureau » et « Administration » (selon le rôle, sur smartphone seulement : sur ordinateur ces rubriques sont dans le menu latéral), chiffres clés (« Prochain événement » ouvre Planning › Liste sur cet événement, toutes ses tâches dépliées), mes tâches, liste « À faire » commune, mes événements et prochains événements, points à traiter (bureau), activité récente (administrateurs). Ces **blocs sont déplaçables** par la **poignée** (⠿) de leur en-tête, dans leur colonne ou vers l'autre : **à la souris** (glisser la poignée ; un cadre en pointillés montre où le bloc se posera), **au clavier** (Tab jusqu'à la poignée, puis flèches haut / bas dans la colonne, gauche / droite pour changer de colonne ; chaque déplacement est annoncé aux lecteurs d'écran), **au doigt** (maintenir la poignée appuyée — le bloc se soulève, le téléphone vibre s'il le permet —, puis glisser ; près du haut ou du bas de l'écran la page défile toute seule ; un toucher bref ou un glissement sans appui long fait défiler la page comme d'habitude). `Échap`, ou un lâcher hors des colonnes, annule. Le reste de l'Accueil (message d'accueil, message épinglé, chiffres clés) ne bouge pas. Les blocs qui portent une liste (Mes tâches, À faire, Favoris, Mes événements, Prochains événements, Activité récente) sont aussi **redimensionnables** : le **trait au milieu de leur bord bas** se glisse vers le bas pour afficher plus de lignes, vers le haut pour en afficher moins (souris ; au doigt, après un appui long ; au clavier, flèches bas et haut sur ce trait, chaque changement étant annoncé aux lecteurs d'écran) — d'une ligne à trente, dans la limite de ce que le bloc a à montrer ; `Échap` annule. Un bloc d'une seule ligne, ou vide, n'a pas de trait. La disposition et la taille des blocs sont **gardées pour le compte, séparément pour l'ordinateur et pour le smartphone** (une seule colonne sur smartphone), comme le thème ; un bloc réservé à un rôle garde sa place même quand il n'est pas affiché (« Vue : Membre »). Le lien **« Rétablir la disposition »**, en bas de l'Accueil dès qu'un bloc a été déplacé ou redimensionné, remet l'ordre et les tailles d'origine. La saison reste accessible dans la barre supérieure. |
> | **Planning** | **Liste** (une carte par activité, repliable, avec « Tout déplier / Tout replier » de ses catégories ; pastille de statut cliquable), **Chronologie** (la saison mois par mois ; le libellé de chaque tâche est affiché en entier : sur un grand écran la colonne des libellés s'élargit pour que tâches et activités tiennent sur une seule ligne, sinon le libellé passe sur plusieurs lignes ; une tâche se **glisse** pour changer de date, ou flèches ← → au clavier, Maj = une semaine), **Tableau** (À faire / En cours / Fait ; une carte se glisse d'une colonne à l'autre), À venir, À faire |
> | **Présences** | Présences (le tableau occupe la hauteur de l'écran). La barre d'onglets est affichée en haut de la page comme pour les autres rubriques, même si elle ne contient pour l'instant que « Présences » |
> | **Ressources** | Stocks, Documents (SharePoint), Comptes rendus, Administratif, Notes |
> | **Échanges** | **Messagerie** (messagerie instantanée interne), Sondages, Messages (historique personnel), **Photos** (galerie des photos et vidéos de l'association, rangées dans SharePoint : dépôt de plusieurs fichiers, mosaïque montrant chaque photo en entier, par activité ou en fil par jour façon Google Photos (au choix des administrateurs), taille des vignettes réglable par chacun (curseur), filtres repliables par saison, activité et déposant, photo en plein écran, favoris personnels, souvenirs « il y a X ans », frise des dates, visionneuse et diaporama, réactions et commentaires, « Pivoter » (affichage seulement, rien n'est enregistré) et « Retoucher » (pivoter ou recadrer, enregistré pour tous), collages composés à partir d'une sélection de 2 à 9 photos, téléchargement de plusieurs photos en zip, partage dans la messagerie ; suppression réservée au bureau, « Relire SharePoint » aux administrateurs) |
> | **Espace bureau** (bureau) | Suivi (chaque point « à traiter » ouvre la liste concernée déjà filtrée : cotisations non payées, tâches sans responsable ou en retard, tâches ouvertes du prochain événement, événements sans responsable global), Événements, Adhérents, Gym (participants et séances ; la liste des participants ne montre que le nom et le paiement — la commune et le téléphone sont dans la fiche, la recherche les trouve toujours ; sur ordinateur, les mentions « Animateur » et « Bulletin manquant » suivent le nom du participant, sur la même ligne, et l'indication de paiement (« payé » ou « reste … ») est à droite du montant versé, sur la même ligne ; la rubrique « Compte » a été retirée de l'écran et de l'export Excel, ses lignes déjà saisies restent en base et dans la sauvegarde), **Comptabilité** (réservée aux administrateurs tant qu'ils ne l'ont pas ouverte au bureau en affichant son onglet : comptes, recettes, dépenses et mouvements, rattachements et soldes suivis, dépenses en attente, chèques et remises, justificatifs, bilan de l'exercice, comptabilités à part pour une fête dont l'association tient les comptes — voir « Comptabilité », point 23), Messages (rédaction), E-mail groupé |
> | **Administration** (administrateurs) | Vue d'ensemble (dernière connexion de chaque compte, filtre « Jamais connecté »), **Identité** (nom, sigle, logo et texte d'accueil de l'association), Comptes, **Bureau** (composition du bureau), Accès et affichage (lecture seule, fenêtre « Mes tâches à venir », messagerie, comptabilité, galerie photos — dossier SharePoint, présentation, taille des miniatures sur smartphone —, ordre des menus et onglets masqués), E-mails, Saison et seuils, Sauvegarde, Historique |
>
> - **Barre supérieure** : fil d'Ariane, saison, **recherche globale (Ctrl K)** — tâches, événements, personnes, rubriques ; fenêtre de recherche ouverte, « Alt N » : nouvelle tâche —, **cloche** (mes tâches en retard ou proches, éléments « À faire » dont je suis responsable arrivés à échéance sans être faits, messages du bureau, tâches sans responsable pour le bureau ; calculée à partir des données affichées, « lu » mémorisé sur l'appareil), **menu du compte** (comptes de l'appareil, Vue, thème Clair / Sombre / Auto, densité Confort / Compact, Mon compte, Paramètres, À propos, Se déconnecter).
> - **Paramètres** personnels (menu du compte) : Apparence (thème, animations, densité, taille du texte, flèches et glissement des fiches) et Notifications (e-mail récapitulatif, notifications du téléphone).
> - **Fiche détaillée** : sur ordinateur et tablette, fenêtre au centre de l'écran, plus large que haute (champs à gauche, commentaires à droite) ; sur smartphone, fenêtre presque aussi large que l'écran, centrée sous la barre supérieure (qui reste visible).
> - **Mise en page stable (ordinateur)** : le titre de la page (le nom de l'écran affiché : « Liste », « Chronologie », « Stocks »… ; la rubrique, elle, est dans le menu et la barre du haut), les onglets et le début du contenu sont au même endroit sur tous les écrans, menu déplié ou réduit. Sous le titre, seuls Planning › Liste et Chronologie gardent une ligne d'information (saison, nombre d'activités et de tâches) : les autres écrans n'affichent que leur nom, et leur contenu commence donc une ligne plus haut. Seule la largeur du contenu varie (Chronologie, Présences, Ressources et Photos en pleine largeur).
> - **Filtres** : rien n'est mémorisé. À chaque arrivée sur un écran (et à chaque ouverture de l'application), les filtres, recherches et tris reviennent à leur valeur par défaut ; seuls les liens qui posent un filtre (« tâches en retard », « cotisations en attente »…) arrivent filtrés.
> - **Menu « Microsoft »** (menu latéral, ordinateur) : liens vers le SharePoint de l'association et vers Word, Excel, PowerPoint et OneNote en ligne, ouverts dans un nouvel onglet ; menu réduit aux icônes : liens dans un menu flottant.
> - Adresse de chaque écran : `#/rubrique/sous-rubrique` (boutons précédent / suivant du navigateur) ; les liens `/?ouvrir=…` des e-mails ouvrent l'écran correspondant. Le **retour** (bouton du navigateur, geste ou bouton retour du téléphone) ferme la fenêtre ouverte, puis revient à l'**écran précédent** (ex. Espace bureau › Suivi après avoir ouvert Adhérents depuis le suivi) ; depuis le premier écran, l'application Android revient à l'Accueil puis se met en arrière-plan.
> - **Favoris** : chacun marque d'une **étoile** ce qu'il veut retrouver vite — une tâche du planning, un événement, un élément « À faire », une entrée de l'Administratif, une page de Notes, un compte rendu, un article du stock, un sondage. L'étoile est dans la ligne de l'élément et dans sa fiche (un clic, ou Espace / Entrée au clavier, la pose ou la retire sans ouvrir la ligne) ; dans une ligne, elle a une place à elle, toujours la même, à l'écart du nom — elle n'est jamais seule sur une ligne, n'agrandit aucune ligne, et un appui sur le nom ouvre toujours la fiche ; dans le titre d'une fenêtre, elle tient au dernier mot du titre (sur smartphone, elle prend la place de l'icône du type, en tête du titre). L'**Accueil** a un bloc « **Favoris** », en haut de la colonne de droite, pour tous : les favoris de la **saison en cours**, groupés par type, du plus récemment ajouté au plus ancien, avec une précision (événement et échéance d'une tâche — « En retard… » comme ailleurs —, date d'un événement ou d'un compte rendu, quantité d'un article, sondage ouvert ou clos) ; un clic ouvre l'élément (sa fiche ; pour une note, un compte rendu ou un sondage, son écran positionné sur lui), l'étoile de la ligne le retire sur place ; au-delà de huit lignes, « Tout voir ». Le bloc suit l'élément : modifié depuis sa fiche (tâche passée à « Fait », libellé, date) ou supprimé, sa ligne est à jour aussitôt, sans quitter l'Accueil. Le bloc est à sa taille dès l'arrivée sur l'Accueil : rien ne bouge dessous pendant que les favoris se lisent. Si leur lecture tarde, le bloc dit « Chargement… » ; si elle échoue, ou reste sans réponse dix secondes, il dit « Favoris indisponibles pour le moment. » et propose « Réessayer » — jamais « Aucun favori » sans l'avoir lu — ; elle est retentée à chaque retour sur l'Accueil (le message d'erreur n'est dit qu'une fois), et tout revient sans recharger la page. Pendant ce temps les étoiles des listes restent à leur place, atténuées, ni pleines ni vides : un clic n'y pose ni ne retire rien, il relance la lecture. Les favoris sont **personnels** : personne d'autre ne les voit, pas même les administrateurs (ni bloc ni étoile en « Vue comme une personne ») ; ils n'entrent pas dans l'Historique, se posent aussi sur une saison terminée et quand l'application est en lecture seule, et font partie de la sauvegarde. Un élément d'une autre saison garde son étoile sans figurer dans le bloc ; un élément supprimé en disparaît (restauré depuis l'Historique, il retrouve son étoile) ; un onglet masqué sur ordinateur et sur smartphone ne montre plus ses éléments dans le bloc, sauf aux administrateurs. Les photos gardent leurs propres favoris, dans la galerie.
> - **Annuler ses dernières actions** : dès qu'une personne a fait une action, une **flèche de demi-tour** (↶) apparaît à droite du nom de l'écran, dans la barre supérieure, sur ordinateur comme sur smartphone. Un appui annule **sa dernière action**, après une confirmation qui la nomme (actionnée aussitôt après un enregistrement, la flèche relit d'abord cette dernière action : la confirmation ne propose jamais la précédente à sa place) ; l'appui suivant annule la précédente, et ainsi de suite pour ses actions des **24 dernières heures**. Chacun n'annule que **ses propres** actions. Une action dont les données ont été modifiées depuis est sautée : rien n'est jamais écrasé. Une création à laquelle quelqu'un d'autre a depuis rattaché quelque chose (un commentaire sur la tâche créée, par exemple) et une action de masse (plus de 200 éléments : import, activité entière supprimée) ne s'annulent pas ici non plus. La lecture seule, la « Vue comme une personne », une saison terminée et les droits du bureau s'appliquent comme partout. Sont concernées les données que suit l'Historique (planning, « À faire », commentaires, Notes, Stocks, Sondages, Gym, Administratif, Comptabilité hors exercice clos…), pas la messagerie, les photos, les réglages ni les préférences. L'annulation est inscrite dans l'Historique ; au-delà de 24 heures, ou pour l'action d'un autre, elle reste celle des administrateurs (Administration › Historique).
> - **Image de profil visible de tous** : l'image que chacun choisit dans « Mon compte » remplace ses initiales dans la **pastille ronde** qui accompagne son nom, pour tous les membres connectés — Planning (Liste, Tableau, À venir, À faire), **Présences** (avant chaque nom du tableau, et dans le titre de la fiche d'un membre), Événements (responsable global : dans le tableau, où il se choisit dans le même menu que dans Planning, et sur la carte du smartphone), fiches et commentaires, messagerie, comptes rendus, sondages, messages du bureau, commentaires des photos, Administratif (référent et propriétaire d'une entrée), Historique, équipes, « Comptes et membres », « Mes tâches à venir ». Elle n'accompagne pas un nom écrit dans une phrase (« modifié par… ») ni dans une liste déroulante. Une personne est reconnue par le nom de son compte ou par le membre du planning auquel son compte est relié (lien enregistré, sinon celui que l'application devine déjà pour « Mes tâches ») ; sans compte relié, sans image, ou si deux comptes portent le même nom, la pastille garde les initiales. Un compte retiré de la liste par un administrateur ne montre plus son image. La pastille fait 28 px ; ses initiales, blanches, restent lisibles sur toutes les teintes (le fond des teintes claires — jaune, vert — est assombri). Sur **smartphone**, dans Planning › Liste, l'en-tête d'une activité ne montre que la pastille de son responsable global, sur la ligne du nom (un appui ouvre le choix du responsable), et « Tout déplier » est sur la ligne de la date ; un appui n'importe où dans la ligne d'une tâche, hors de ses boutons, ouvre sa fiche.
> - **Écran d'arrivée** : à l'ouverture de l'application (ordinateur, smartphone, application Android), un **administrateur** arrive sur **Administration › Vue d'ensemble** ; les autres comptes — et un administrateur en « Vue : Bureau » ou « Vue : Membre » — arrivent sur l'**Accueil**. L'adresse l'emporte quand elle désigne un écran : lien d'un e-mail ou d'une notification (`/?ouvrir=…`), adresse `#/rubrique/sous-rubrique`, page rechargée (on reste sur l'écran affiché, Accueil compris s'il a été ouvert par le menu). En **changeant de compte**, on arrive sur l'écran d'arrivée du nouveau compte ; changer de « Vue » ne déplace pas (sauf si l'écran affiché n'est plus permis : Accueil). L'entrée « Accueil » du menu mène toujours à l'Accueil.
> - **Nouvelle saison** (Administration › Saison et seuils) : recopie depuis la saison la plus récente les activités et tâches (dates décalées d'un an sur le même jour de la semaine, statut « À faire », responsables « À définir », sans commentaires), les membres (présences vides), les adhérents (cotisation non payée) et les participants de la Gym (sans paiement, certificat médical ni bulletin ; sans les séances). Les **comptes rendus et sondages sont rattachés à leur saison** : la nouvelle saison démarre sans, ceux d'avant restent visibles en choisissant l'ancienne saison. Les actions « À faire » déjà faites et les messages dont la date de fin est passée sont supprimés ; Notes, Administratif, Stocks, Comptabilité (ses exercices ne suivent pas la saison), préférences et Historique ne sont pas touchés. La saison précédente reste entièrement consultable.
> - **Saisons** (Administration › Saison et seuils) : liste des saisons et **suppression** d'une saison avec toutes ses données, après saisie de son nom (ex. « 2025-2026 ») ; la dernière saison ne peut pas être supprimée ; la suppression figure dans l'Historique et peut y être annulée.
> - **Menus et onglets** (Administration › Accès et affichage, administrateurs) : **libellés modifiables** — le nom de chaque menu (rubrique) et de chaque onglet se change dans son champ (30 caractères au plus, une ligne de texte ; champ vidé ou bouton « Rétablir le libellé d'origine » : libellé d'origine, rappelé sous le champ tant qu'il diffère). Le libellé choisi vaut sur ordinateur et sur smartphone et remplace partout celui d'origine : menu latéral, barre du bas, onglets, menu ☰, barre du haut, titre de la page, infobulles, noms lus par les lecteurs d'écran, recherche, textes d'aide qui citent un écran. **Organisation par glisser-déposer** (les boutons Monter / Descendre ont disparu) : on fait glisser la poignée d'une ligne, à la souris ou au doigt (repère d'insertion, défilement de la page près des bords, Échap pour annuler), pour changer l'ordre des menus, l'ordre des onglets, ou **ranger un onglet dans un autre menu** (« Stocks » dans Planning, par exemple). Sans glisser (clavier, lecteur d'écran) : Entrée ou Espace sur la poignée saisit l'élément, ↑ ↓ le déplacent, ← → ou la liste « Déplacer vers… » le changent de menu, Entrée ou « Déposer » l'enregistre, Échap ou « Annuler » le remet en place ; la position est annoncée. Un onglet rangé ailleurs garde son adresse (`#/rubrique/sous-rubrique`), son contenu et ses droits : liens, favoris, notifications et e-mails restent valables, et un onglet réservé au bureau ou aux administrateurs le reste dans n'importe quel menu (le serveur refuse comme avant) ; un menu sans onglet à montrer à la personne n'est pas affiché, mais reste proposé dans ces réglages pour y redéposer un onglet. Ne se déplacent pas : l'Accueil (un écran à lui seul), Paramètres (ouvert depuis le menu du compte : seuls ses libellés se règlent) et « Accès et affichage », qui porte ces réglages et reste dans Administration. « Rétablir l'organisation d'origine » (par appareil, après confirmation) remet l'ordre et les menus d'origine, sans toucher aux libellés ni aux onglets masqués. Chaque changement est inscrit dans l'Historique et compris dans la sauvegarde. Deux blocs indépendants, **Ordinateur** (menu latéral) et **Smartphone** (barre du bas, onglets) — tant que le bloc Smartphone n'a pas été modifié, il garde l'ordre d'origine. Dans chacun, pour tous : ordre des menus et des onglets de chaque menu ; le premier onglet est celui qui s'ouvre par défaut. Un **interrupteur par onglet** le masque sur cet appareil pour tous sauf les administrateurs (qui le voient en italique barré), indépendamment des autres et y compris dans l'Espace bureau ; une rubrique dont tous les onglets sont masqués disparaît du menu. Seule l'Administration ne se masque pas. Un onglet masqué sur les deux appareils est aussi refusé par le serveur (voir « Sûreté ») ; masqué sur un seul, il reste utilisable sur l'autre. L'onglet **Comptabilité** est masqué sur les deux appareils au départ : l'afficher sur l'un d'eux **ouvre la comptabilité au bureau**, le masquer sur les deux la lui ferme, lecture comprise (voir « Comptabilité », point 23). Un onglet réaffiché dans un bloc reste donc masqué sur l'autre appareil tant que son interrupteur n'y est pas activé aussi : sa ligne porte alors le rappel « Masqué sur smartphone : afficher » (ou « sur ordinateur »), qui l'affiche aussi sur l'autre appareil d'un clic. Le bloc de l'appareil utilisé est présenté en premier, marqué « cet appareil ». Chaque interrupteur n'enregistre que son propre changement : un écran d'administration resté ouvert ne défait pas ce qu'un autre administrateur a changé entre-temps. Ces réglages, comme les autres paramètres communs, sont relus par une application déjà ouverte à son retour au premier plan et en changeant d'écran : il n'est plus nécessaire de la relancer pour voir un onglet réapparaître.
> - **Mon menu, rangé à ma façon** (ordinateur) : chacun range **son** menu latéral, sans changer celui des autres. On **fait glisser la ligne elle-même** (souris ou stylet ; pas de poignée, et pas au doigt) : une rubrique avant ou après une autre, un onglet dans sa rubrique ou **dans une autre rubrique** — lâché sur une rubrique, il se range à la fin ; tenu un instant au-dessus d'une rubrique repliée, elle se déplie pour viser une place. Un clic simple ouvre toujours l'écran : le déplacement ne commence qu'après quelques pixels, bouton enfoncé, et le clic qui termine le geste n'ouvre rien. Un trait montre où la ligne se placera ; un dépôt impossible est signalé (curseur « interdit », ligne hachurée) ; Échap, ou lâcher hors du menu, annule ; un menu plus haut que l'écran défile quand la ligne tenue approche de son bord. **Au clavier** : sur une ligne du menu, **Alt + ↑** / **Alt + ↓** la monte / la descend (un onglet en bout de rubrique passe dans la rubrique voisine) ; le focus suit la ligne et le déplacement est annoncé aux lecteurs d'écran. Menu réduit aux icônes : les rubriques se réordonnent (les onglets n'y sont pas affichés). Les règles sont celles de « Menus et onglets » : l'Accueil ne reçoit pas d'onglet, « Accès et affichage » reste dans Administration, une rubrique ne quitte pas son groupe (menu principal / « Bureau »), Paramètres n'est pas dans le menu. Le rangement est **enregistré pour le compte**, avec ses préférences d'apparence de l'ordinateur (on le retrouve sur un autre ordinateur ; le smartphone ne change pas et suit l'organisation réglée pour le smartphone). **Personnel par-dessus l'organisation de tous** : tant qu'on n'a rien déplacé, on voit l'organisation réglée par les administrateurs ; au premier déplacement, l'ordre et le rangement des onglets deviennent les siens (une photographie complète) et ceux des administrateurs ne s'appliquent plus à ce compte sur ordinateur — sauf pour un écran ajouté depuis, qui se place là où ils le rangent, à la suite. Continuent de s'appliquer à tous, quoi qu'on ait rangé : les **libellés**, les onglets **masqués**, les accès désactivés et les **droits** (ranger un onglet ne donne aucun droit : le serveur les vérifie toujours). **« Rétablir mon menu »** (bas du menu latéral, proposé seulement à qui a rangé le sien) revient à l'organisation de tous. Adresses, liens des e-mails et des notifications, recherche et écran d'arrivée ne changent pas. L'écran « Menus et onglets » des administrateurs montre et règle toujours l'organisation de tous, pas celle de l'administrateur qui le regarde. Le rangement appartient au compte : au changement de compte sur l'appareil, à l'ajout d'un compte et à la déconnexion, celui du compte quitté cesse aussitôt d'être affiché et sa copie est retirée du navigateur — le compte suivant voit l'organisation de tous, puis la sienne.
> - **Sections des Notes, catégories des Stocks et de l'Administratif** : trois fenêtres identiques, « Sections… » (Notes) et « Catégories… » (Stocks — sur smartphone, le bouton à droite de la liste des catégories — et Administratif, bureau), pour ajouter, renommer, **ordonner** et supprimer. L'ordre se change en **glissant la poignée** en tête de ligne, à la souris comme au doigt (sans appui long ; Échap annule ; une longue liste défile dans la fenêtre), ou au clavier par les **flèches haut / bas** sur la poignée, la nouvelle place étant annoncée — les boutons ▲ ▼ ont disparu. Chaque déplacement est une seule action de l'Historique, que le bouton « Annuler » défait d'un geste. **Stocks** : les catégories sont celles de cette fenêtre, dans son ordre, pour les onglets, la liste déroulante du smartphone et la liste de la fiche d'un article ; une catégorie existe même sans article ; la renommer renomme celle de ses articles ; **seule une catégorie sans article se supprime** (bureau), si bien qu'aucun article n'est jamais retiré ; deux catégories ne peuvent pas porter le même nom (pas de fusion). Tant que personne n'a rien rangé, l'ordre reste alphabétique ; une catégorie écrite depuis la fiche d'un article (« ➕ Nouvelle catégorie… », où les noms d'origine de l'application sont proposés à la saisie) se place après les autres. Les sous-catégories ne changent pas.
> - **Photos** : dans Notes, bouton « Photo » (image réduite à 1280 px et incluse dans la page) ; dans Documents (SharePoint), « + Photos / vidéos ».
> - **E-mail groupé** : message mis en forme avec la même barre d'outils que les Notes (styles, police, taille, gras, couleurs, listes, liens…) ; le texte est nettoyé par le serveur (aucun script ni image incluse). Les réponses vont à l'**adresse personnelle** de la personne qui envoie ; si elle n'en a pas, à la boîte d'envoi de l'association (`ORG_MAIL_SENDER`).
> - **Sondage envoyé par e-mail** : l'auteur d'un sondage ou le bureau peut l'envoyer aux adresses personnelles des membres ; un simple membre est limité à **un envoi par heure et trois par 24 heures, tous sondages confondus**, et à cinq sondages créés par 24 heures (le bureau ne l'est pas).
> - **Listes de choix** (statut, responsable) : un même menu partout, un seul ouvert à la fois, jamais coupé par le bas de l'écran.
> - **Smartphone** : glisser à gauche ou à droite passe à la sous-rubrique voisine (sur un tableau ou la chronologie, une fois arrivé au bord) ; la barre de mise en forme affiche toutes ses options sur plusieurs lignes ; dans l'application Android, le choix d'une photo propose « Prendre une photo » ou « Choisir dans la galerie ou les fichiers » si l'appareil photo du téléphone est compatible, sinon ouvre directement la galerie.
> - Modifier la date d'une tâche **déjà passée** (Chronologie ou fiche) demande une confirmation.
> - **Changement de compte et sécurité** : la liste des comptes mémorisés sur l'appareil ne donne aucun droit. Le passage est immédiat entre des comptes qui se sont authentifiés auprès de Microsoft dans la session en cours ; sinon l'application repasse par Microsoft (sans écran de choix, grâce à `login_hint`), qui revalide le compte et ses groupes : un rôle retiré ou un compte désactivé ne peut pas être repris. Un cookie de comptes que le serveur n'a pas émis est remplacé à la connexion. Le nom de ce cookie (`ORG_ACCOUNTS`) se règle par `ORG_ACCOUNTS_COOKIE`, par exemple quand deux installations sont servies par un même hôte. Une **session dure 24 heures au plus** (`asso.security.session-max-hours`, 0 = sans limite) : passé ce délai, l'application repasse par Microsoft — sans écran si la session Microsoft est encore ouverte — et relit les groupes, de sorte qu'un rôle retiré dans Microsoft 365 cesse de s'appliquer au plus tard le lendemain (une saisie en cours à cet instant peut être perdue).
> - **Messagerie instantanée** (Échanges › Messagerie) : conversations **à deux**, **groupes** créés par les membres (la personne qui crée le groupe gère son nom et ses participants ; une personne ajoutée ne voit que les messages envoyés après son arrivée ; chacun peut quitter un groupe) et **fil commun « Association »** ouvert à tous les membres. Texte et **photos** (réduites à 1280 px), séparateurs par jour, coche « lu », suppression de ses messages (le message disparaît du fil, sans mention « Message supprimé », et son contenu est effacé de la base ; l'Historique n'en garde qu'une simple mention — auteur, date, type de conversation, jamais le contenu —, qui ne s'annule pas ; dans le fil commun, un administrateur peut aussi supprimer un message), pastille des non lus sur la rubrique Échanges. Sur smartphone, la conversation s'affiche en plein écran. Les nouveaux messages arrivent par une relève régulière (toutes les 3 secondes pour la conversation affichée) ; dans l'application Android, une notification prévient d'un nouveau message **sans en contenir le texte**.
>   - **Trombone** (comme dans WhatsApp) : **Photo**, **Document** ou **Sondage**. Un document est partagé par un **lien vers SharePoint** : fichier choisi dans la bibliothèque, ou fichier de l'appareil d'abord déposé dans le dossier SharePoint « Messagerie » (il y est alors visible de toutes les personnes ayant accès aux documents, pas seulement des participants) ; sans SharePoint configuré, on colle un lien `https://`. Un sondage créé depuis une conversation est publié dans **Échanges › Sondages** (visible de tous les membres) et envoyé dans la conversation, où « Voir et voter » l'ouvre.
>   - **Partager dans la messagerie** : depuis l'onglet Sondages (chaque sondage) et depuis les Messages du bureau (historique personnel et gestion), on choisit la conversation qui reçoit le sondage ou le message. Le titre et le texte sont relus par le serveur ; un message du bureau pas encore paru n'est partageable que par le bureau.
>   - **Supprimer une conversation** (bouton en haut du fil) : une conversation à deux est retirée de **sa propre** messagerie (comme dans WhatsApp) — ses messages ne sont plus montrés à la personne et sont effacés de la base dès que l'autre personne la supprime aussi ; elle revient, sans ses anciens messages, si l'un des deux écrit de nouveau. Un groupe est supprimé pour tous par la personne qui le gère ; les autres participants peuvent le quitter. Le fil commun ne se supprime pas.
>   - **Confidentialité** : le texte, les photos, les pièces jointes et les noms de groupe sont **chiffrés par le serveur avant d'être enregistrés** (AES-256-GCM, même clé que les mots de passe de l'Administratif : `ORG_PASSWORD_KEY` ou coffre Azure Key Vault) ; sans clé, l'envoi est refusé plutôt que d'écrire en clair. Seuls les participants d'une conversation y accèdent — ni le bureau ni les administrateurs —, la messagerie est refusée en « Vue comme une personne », et rien n'est écrit dans la sauvegarde ni dans l'Historique, hormis la mention d'un message supprimé (sans son contenu ni les participants). Aucun service extérieur n'intervient. Limite à connaître : ce n'est pas un chiffrement de bout en bout — une personne disposant à la fois de la base de données et de la clé de chiffrement du serveur pourrait lire les messages.
>   - **Désactivation** (Administration › Accès et affichage) : « Messagerie instantanée » désactive toute la messagerie — la rubrique disparaît pour tous et le serveur refuse toute lecture et tout envoi. « Conversations entre membres » ne désactive que les conversations à deux et les groupes : il ne reste que le fil commun, sur lequel on arrive **directement** en ouvrant Messagerie (sans liste de conversations). Dans les deux cas, les conversations sont conservées et réapparaissent à la réactivation. La messagerie reste utilisable en mode « lecture seule ».
> - **Composition du bureau** (Administration › Bureau, administrateurs) : qui fait partie du bureau de la saison et avec quelle fonction (Président·e, Trésorier·e, Secrétaire… ou texte libre) — ajout d'un adhérent, changement de fonction, retrait (la fiche adhérent est conservée, statut « Membre actif »). Ce sont les champs « statut » et « fonction » des fiches adhérents, visibles du bureau et repris dans Espace bureau › Suivi ; ils ne donnent **aucun droit** dans l'application (les droits viennent des groupes Microsoft 365). Chaque changement figure dans l'Historique. Sur smartphone, chaque membre tient dans un bloc : pastille, nom et corbeille sur une ligne, fonction en dessous sur toute la largeur ; la liste « Ajouter un adhérent… » occupe toute la largeur.
> - **Logo → Accueil** : un clic sur le logo de l'association, en haut à gauche, ramène à l'Accueil — en tête du menu latéral sur ordinateur (le logo et le nom forment un bouton), dans la barre supérieure sur smartphone.
> - **Smartphone** : logo de l'association en haut à gauche, avant le nom de l'écran (qui passe sur deux lignes s'il est long), puis la flèche « Annuler » quand il y a une action à annuler ; pour laisser la place au nom de l'écran, la saison y est écrite en abrégé (« 26–27 » pour « 2026–2027 » ; la liste des années, elle, les écrit en entier) et, texte agrandi, le nom de l'écran et la saison ne grandissent que jusqu'à 110 % ; la vue **Tableau** du Planning n'y est pas proposée (inutilisable sur un petit écran) ; les libellés de la barre du bas se réduisent ensemble pour tenir dans leur colonne quand le texte est agrandi (réglage de l'application ou du téléphone).
> - **Barre de mise en forme** (Notes, e-mail groupé) : repliée par défaut, dépliée par « Aa Mise en forme » (choix mémorisé sur l'appareil).

1. **Rubrique « Planning »** (Liste : une carte par activité ; Chronologie ; Tableau par statut, sur ordinateur seulement)
   - Regroupement par activité (triées par **date J**) avec, dans l'en-tête de chaque activité, son **responsable global** (le même que dans l'onglet Événements, modifiable ici par le bureau). Un **clic sur l'en-tête de l'activité** replie / déplie ses tâches (boutons « Tout replier / Tout déplier »). À **chaque arrivée** sur Planning › Liste ou Chronologie, sur ordinateur comme sur smartphone, toutes les activités et catégories sont **repliées** ; seuls les liens qui visent des tâches les montrent dépliées (lien filtré de l'Accueil ou du suivi du bureau, clic sur un événement de l'Accueil). L'en-tête d'une activité affiche son nom, la date du Jour J, son responsable global, l'avancement (tâches faites / total) et le bouton « Tout déplier / Tout replier » de ses catégories.
   - **Catégories de tâches** dans chaque activité : Finances, Achats, Communication, Préparation, Déclarations, Animation, celles créées par le bureau (fiche de la tâche › Catégorie › « ➕ Nouvelle catégorie… ») et « Autres » pour les tâches non classées. Chaque catégorie est une ligne **dépliable**, repliée par défaut, qui résume ses tâches (nombre, date de la prochaine, en rouge si elle est dépassée) ; « Tout déplier / Tout replier » agit sur les activités et leurs catégories, et une recherche ou un filtre de tâche déplie les catégories concernées. Les catégories sont classées par ordre alphabétique (« Autres » en dernier) ; le nombre affiché à côté du nom est celui des tâches **non faites**. La tâche « ★ JOUR J » n'a pas de ligne : sa date figure dans l'en-tête de l'activité, sur ordinateur comme sur smartphone (un clic ouvre sa fiche) ; elle compte comme faite une fois sa date passée pour « activités terminées ». Dans la Chronologie, un losange marque le Jour J sur la ligne de l'activité, et une activité repliée montre un point par tâche. Les tâches existantes ont été classées une fois par mots-clés (migration V32) ; les tâches des modèles d'événement sont créées avec leur catégorie.
   - Tâches triées par **date de tâche** dans chaque catégorie : une nouvelle tâche s'insère à sa date, pas en fin de liste.
   - Calcul automatique de la **Date tâche** à partir de la date de l'événement (« Date J ») :
     - `mois` : `Date J + décalage en mois` (`EDATE`)
     - `semaines` : `Date J + décalage × 7 jours`
     - `jours` : `Date J + décalage en jours`
   - **Décalage modifiable par − / +** de chaque côté du nombre (de −9 à +9), dans la fiche de la tâche et dans « Nouvelle tâche » (date de la tâche recalculée aussitôt). Le décalage, le calendrier et l'unité sont sur une même ligne, à la même hauteur, sur ordinateur comme sur smartphone.
   - **Date choisie au calendrier** (bouton 📅 entre le décalage et l'unité, ou tâche glissée dans la Chronologie) : la tâche prend **exactement** cette date. Si elle correspond à un décalage (par exemple +2 semaines, +3 mois), c'est ce décalage qui est enregistré ; sinon la tâche garde une **date fixe**, le nombre affiche « — » et une phrase le rappelle. Depuis une date fixe, − / + repart du décalage voisin de cette date (le premier avant ou après), et un changement d'unité prend le décalage le plus proche dans cette unité.
   - Case **« Mes tâches »** (Planning, À venir, À faire) : seulement les tâches dont la personne connectée est responsable (membre relié à son compte) ; décochée à chaque arrivée sur l'écran.
   - Mise en évidence automatique des responsables laissés à **`À définir`** : « Non attribué » en rouge dans Planning › Liste (dans le Tableau : pastille « ? » en pointillés), en **orange** dans « À venir », « À faire » et Événements (où la case porte aussi la pastille « ? » et « Non attribué »).
   - **Commentaires multiples** par tâche (dans la fiche de la tâche ; voir « Commentaires » ci-dessous) : une tâche commentée porte, dans Planning › Liste, une bulle suivie du nombre de ses commentaires (dans « À venir » et « À faire » : un **petit triangle rouge** dans le coin, comme une note Excel), et ses commentaires s'affichent au survol. Les commentaires ne sont pas recopiés lors de la préparation de la saison suivante ni lors de la duplication d'une tâche.
   - Sur smartphone, les filtres (et la recherche) sont repliés sous le bouton « 🔍 Filtres », qui indique le nombre de filtres actifs ; la nouvelle tâche se crée par le bouton flottant « + ». Même chose pour les filtres de l'onglet « À venir », dont la barre reste visible en haut pendant le défilement.
   - **Commentaires** (tâches, « À faire », Administratif) : plusieurs commentaires par élément, du plus récent au plus ancien, avec leur **auteur**, leur **date** et, s'ils ont été modifiés, la personne et la date de la modification. Ils sont enregistrés immédiatement (sans « Enregistrer ») et inscrits dans l'Historique. Ajout par toute personne pouvant modifier l'élément ; **modification et suppression par l'auteur**, le bureau et les administrateurs. Jusqu'à 4000 caractères par commentaire ; un premier commentaire peut être saisi à la création.
   - Mise en valeur des tâches **`★ JOUR J`** dans « À venir ».
   - **Chronologie** (Planning › Chronologie) : la saison affichée **mois par mois** (élargie aux mois des tâches et activités qui en sortent), avec un trait rouge à la date du jour ; une ligne par activité (losange au Jour J) puis, une fois l'activité dépliée, une ligne par tâche, aux couleurs de l'événement. La colonne des libellés reste figée à gauche pendant le défilement horizontal ; le bouton « i » rappelle comment déplacer une tâche.
   - Filtres instantanés **à choix multiples** (listes à cases à cocher) par événement, responsable, statut (`À faire`, `En cours`, `Fait`) et recherche textuelle ; bouton « Effacer les filtres ». Filtres rapides « En retard », « Non attribuées » et « Terminés » (événements dont toutes les tâches sont faites, masqués par défaut). Choisir un événement terminé dans le filtre « Événement » l'affiche d'office, avec ses tâches : la puce « Terminés » apparaît alors cochée et verrouillée (cadenas), et retrouve son réglage dès que le filtre ne désigne plus d'événement terminé. L'onglet « À venir » propose les mêmes filtres à choix multiples et la recherche, sans les filtres rapides ; comme partout, ils reviennent à leur valeur par défaut à chaque arrivée sur un écran.

1 bis. **Onglet « À venir »**
   - Sous-rubrique de Planning. Liste des tâches **non faites** (statut « À faire » ou « En cours »), y compris celles **en retard** (date dépassée, en rouge), triées par **date de tâche croissante**, avec l'événement, la tâche, la date (et « Demain », « Dans 6 j »…), le statut et le responsable (modifiables directement).
   - Mêmes filtres multiples que le Planning (ex. : « mes tâches À faire / En cours »).

1 ter. **Onglet « À faire »** (décisions à prendre, achats…)
   - Sous-rubrique de Planning, commune à toutes les saisons. Chaque ligne : **date**, **à faire** (ex. « Achat d'un pétrin »), **événement** lié (facultatif), **à faire pour** (échéance, en rouge « En retard » si dépassée), **responsable**, case **Fait** (cochable directement dans la liste) et **commentaires** (triangle rouge comme dans « À venir »).
   - Ordre choisi en faisant glisser une ligne (appui long sur smartphone ; enregistré pour tous), à défaut tri par échéance ; les éléments faits sont masqués par défaut (case « Afficher les tâches terminées », décochée à chaque arrivée sur l'écran).
   - Ajout et modification par tous les membres (fiche ouverte par un clic sur la ligne, verrou « En cours d'édition ») ; suppression par le bureau et les administrateurs. Enregistré dans l'Historique.

2. **Onglet « Présences »**
   - Bureau : bouton « + Ajouter » qui demande le nom et la catégorie (membre ou bénévole).
   - Gestion des **Membres** de l'association (17 membres dans les données de démonstration) et des **Bénévoles / Renforts** (7 bénévoles).
   - Les listes déroulantes **Responsable** (tâches et responsable global) proposent `À définir`, `All` (tâches seulement) et **uniquement les membres** de l'association (pas les bénévoles) ; elles se mettent à jour dès qu'un membre est ajouté ou retiré.
   - Matrice de présence par événement (`Présent`, `Absent`, `Peut-être`) avec calcul en temps réel des lignes **Total** (membres de l'association présents) et **+Autres** (membres et participants supplémentaires présents).
   - Ligne **Total** colorée selon le % de membres présents : **orange** sous 75 %, **rouge** sous 50 % ; pour la **FDF** (événement nommé « FDF ») : orange sous 85 %, rouge sous 75 %. Ces seuils sont **paramétrables par les administrateurs** dans Administration › Saison et seuils (table `app_settings`, migration `V5`).

3. **Onglet « Événements »** (Espace bureau › Événements, réservé au bureau)
   - Gestion des activités de la saison, triées par date J (données de démonstration de la saison 2026–2027 : forum des associations, assemblée générale, loto, marché de Noël, vide-grenier, fête de fin d'année, Gym, réunions de préparation…).
   - Modification de la **Date** (Jour J), de la période, de la couleur et du **Responsable global** avec recalcul immédiat de tout le planning.
   - **Couleurs** : on choisit la couleur des tâches dans une large palette (90 nuances) ; la **couleur du Jour J est calculée automatiquement** (même teinte, plus foncée). Les couleurs Jour J existantes ont été recalculées selon cette règle (migration `V9`).

4. **Onglet « Administratif »** (comptes en ligne et contacts)
   - Portails et comptes administratifs (banque en ligne, assurance, fédération, mairie, préfecture, droits d'auteur, site internet, réseaux sociaux, Microsoft 365, billetterie, subventions…) et annuaire des partenaires et prestataires (animateur du loto, imprimeur, traiteur, assureur…). L'ancien onglet « Contacts » y est fusionné (migration `V7`).
   - Chaque entrée : nom, interlocuteur, email, téléphone, site internet, identifiant, **mot de passe**, administrateur (référent), commentaires et **propriétaire**.
   - **Tous les membres** peuvent **créer** une entrée (ils en deviennent propriétaires) et **modifier leurs entrées** ; le **bureau** et les administrateurs modifient et **suppriment** toutes les entrées ; les **administrateurs** peuvent **changer le propriétaire** d'une entrée (ou n'en mettre aucun : entrée réservée au bureau). Les entrées des données de démonstration n'ont pas de propriétaire.
   - Les **mots de passe** ne sont visibles et modifiables que par le **bureau** et les administrateurs (jamais transmis aux autres membres, masqués dans l'Historique).
   - **Présentation en cartes**, comme les Stocks. Sur ordinateur : nom, catégorie (sous « Toutes »), interlocuteur, e-mail, téléphone, site et identifiant, administrateur et date de mise à jour. Sur smartphone : le nom seul (et la catégorie quand « Toutes les entrées » est choisi), le reste est dans la fiche. Un clic ouvre la fiche (modification, mot de passe, commentaires, suppression). **Recherche** (nom, interlocuteur, coordonnées, site, identifiant, administrateur) et liste **de tri** : nom (A → Z, Z → A) ou date de mise à jour.
   - Les modifications de l'ancien onglet Contacts restent visibles dans l'Historique mais ne peuvent plus être annulées.
   - **Catégories (sous-onglets)** : « Toutes | Contacts | Administratif | IT | Gestion association », avec le nombre d'entrées de chacune (sur ordinateur : puces au-dessus de la liste ; sur smartphone : liste déroulante, comme les Stocks). Le tri et les flèches ‹ › de la fiche portent sur la catégorie affichée ; l'écran s'ouvre toujours sur « Toutes ». Une nouvelle entrée est créée dans la catégorie affichée (« Administratif » depuis « Toutes »). Le champ **Catégorie** de la fiche est modifiable par toute personne pouvant modifier l'entrée (propriétaire, bureau, administrateurs).
   - **Bureau** : bouton **« Catégories… »** de l'onglet : ajout, renommage, ordre (poignée à glisser, ou flèches haut / bas sur la poignée) et suppression d'une catégorie **vide** (pour tous, enregistré dans l'Historique). Une entrée sans catégorie est rangée dans « Administratif » (à défaut, la première catégorie).
   - Migration `V21` : table `admin_categories` et répartition automatique des entrées existantes par mots-clés sur le nom et le site internet (dans cet ordre : Gestion association — banque, assurance, MAIF, Crédit Agricole, HelloAsso, compta, UFOLEP, Affiligue, FAL… ; IT — OVH, domaine, Google, Microsoft, SharePoint, site, mail, Wix, Facebook… ; Administratif — URSSAF, impôts, préfecture, mairie, CAF, Pass, SACEM, GUSO, sites `gouv.fr`… ; Contacts — anciens contacts et entrées avec un interlocuteur ; le reste : Administratif). Le bureau corrige ensuite les erreurs.

5. **Messages aux utilisateurs**
   - **Échanges › Messages**, pour **tous** : historique des messages déjà parus (y compris terminés), que chacun peut **effacer un à un ou tous** ; un message effacé ne s'affiche plus du tout pour cette personne.
   - **Bureau** et administrateurs (**Espace bureau › Messages**) : création, modification et suppression de messages (titre, texte, **date de début** et **date de fin** d'affichage incluses), enregistrées dans l'Historique.
   - Entre ces dates, chaque message s'affiche dans une **fenêtre à l'ouverture de l'application**, avec une case **« Ne plus afficher ce message »** mémorisée sur le serveur pour chaque utilisateur (tous ses appareils). Sans la case, il est de nouveau présenté à la prochaine ouverture.
   - Un message peut être **épinglé** en haut de l'Accueil (un seul à la fois) ; chaque utilisateur peut le fermer pour lui-même.
   - Si le titre ou le texte d'un message change, il est de nouveau présenté à tous.
   - **Mes tâches à venir** : à chaque ouverture de l'application, après les messages du bureau, une fenêtre liste les tâches **non terminées** (saison en cours) dont l'utilisateur est **responsable**, triées par date, celles **en retard** en rouge ; un clic ouvre la fiche de la tâche ; à sa fermeture (enregistrement ou annulation), la liste réapparaît, à jour : c'est l'utilisateur qui la ferme, ou elle se ferme d'elle-même quand il n'y a plus aucune tâche en cours. Le compte Microsoft 365 est relié au nom du membre (colonne « Responsable ») : lien **deviné** à partir du nom affiché ou de l'identifiant (ex. « Anne-Sophie Dupont » → « Anne-Sophie »), ou **fixé par un administrateur** (Administration › Comptes). L'application ne demande pas à la personne qui elle est. Les tâches « All » ne sont pas listées. La fenêtre ne s'affiche pas s'il n'y a aucune tâche en cours, ni si un administrateur a désactivé **Fenêtre « Mes tâches à venir »** (Administration › Accès et affichage) : les tâches restent alors sur l'accueil.
   - **Comptes et membres** (Administration › Comptes, bouton « Gérer les comptes… » ; administrateurs) : liste des comptes Microsoft 365 (ceux qui ont ouvert l'application, ont modifié des données ou ajoutés à la main avant leur première connexion) avec le membre deviné ; l'administrateur choisit ou confirme le membre de chaque compte (ou « pas membre de l'association »). Seul un administrateur fixe ou corrige ce lien ; « Retirer » revient au membre deviné. Le **nom d'affichage** d'un compte peut être modifié (utilisé partout : menu du compte, historique, commentaires ; conservé aux connexions suivantes ; vide = nom Microsoft 365) et un compte peut être **supprimé** de la liste avec son lien (il réapparaît, sans lien, s'il ouvre de nouveau l'application) ; ses téléphones enregistrés cessent aussitôt de recevoir des notifications.

6. **Année du planning (clic sur la saison dans la barre supérieure)**
   - Le **logo** de l'association est affiché en tête du menu latéral et, sur smartphone, dans la barre supérieure ; un clic dessus ramène à l'Accueil. Tant qu'aucun logo n'est choisi (Administration › Identité), c'est le logo neutre fourni : `frontend/public/logo.png`, favicon `favicon.png`. L'en-tête des e-mails montre le logo et le nom de l'association, écrit en texte.
   - Sur ordinateur, le menu « Microsoft » du menu latéral contient un lien **SharePoint** (ouvert dans un nouvel onglet, à côté de Word, Excel, PowerPoint et OneNote en ligne), défini **uniquement dans la configuration** de l'application : c'est l'accueil du SharePoint qui héberge le site des documents (`ORG_SHAREPOINT_SITE` ; exemple : `https://association.sharepoint.example/`) ; la variable d'environnement `ORG_SHAREPOINT_URL` (propriété `asso.sharepoint-url`, adresse `https://` obligatoire) impose une autre adresse. Il n'est pas modifiable dans l'application.
   - **Administration (administrateurs)** : préparation de la saison suivante et seuils de présence (Saison et seuils), **sauvegarde des données** (Sauvegarde) :
     - **Exporter** : un fichier JSON contenant toutes les données :
       - saisons, événements, tâches et commentaires, membres et présences, **adhérents et cotisations** ;
       - Administratif **avec les mots de passe** (fichier à conserver en lieu sûr) ;
       - « À faire », messages et leur lecture, comptes rendus, Notes, Stocks, Sondages et leurs votes, Gym (participants, paiements, séances et anciennes lignes de compte), galerie photos (fiches, commentaires, réactions et favoris ; les fichiers restent dans SharePoint) ;
       - comptabilité (comptabilités à part, comptes, natures, exercices, écritures, liste des justificatifs) **en clair**, comme les mots de passe ; les fichiers des justificatifs restent dans SharePoint. Sans clé de chiffrement sur le serveur, un fichier qui contient une comptabilité n'est pas importé ; un fichier d'avant les comptabilités à part s'importe toujours (il n'en contient aucune : tout y est dans la principale) ;
       - favoris personnels de chacun (étoiles des tâches, notes, comptes rendus…) ; un fichier d'avant les favoris s'importe toujours (les favoris en place sont alors vidés) ;
       - comptes Microsoft 365 (nom d'affichage, image, adresse e-mail personnelle, fréquence du récapitulatif) et leurs liens avec les membres ;
       - tous les paramètres : apparence, libellés et organisation des menus, onglets masqués, seuils, e-mails…
     - Ne figurent pas dans le fichier : l'historique des modifications, le journal des ouvertures (rapport hebdomadaire), les conversations de la messagerie, les notifications, les téléphones enregistrés pour les recevoir, les comptes mémorisés sur chaque appareil (changement de compte) et les compteurs d'activité des comptes (alertes aux administrateurs).
     - **Importer** : remplace **toutes** les données actuelles par celles du fichier, en une seule opération ; rien n'est modifié si le fichier est invalide. **Avant d'importer une sauvegarde, exportez-en une** (« Exporter toutes les données ») et gardez le fichier : c'est la sauvegarde saine, celle qui permet de revenir en arrière si l'import se passe mal (voir « Rappels rejoués après l'import d'une sauvegarde » pour une installation qui a ses propres rappels). La sauvegarde d'une **autre installation** (autre nom de sauvegarde, `ORG_BACKUP_NAME`) n'est pas importée : l'écran la refuse tout de suite, sans demander de confirmation ; par l'API, le refus cite le format reçu et le format attendu.
     - L'import est enregistré dans l'Historique et peut être **annulé**. Seules les données suivies par l'Historique sont alors remises en arrière : la galerie photos (légendes, commentaires, réactions, favoris), les comptes Microsoft 365, leurs liens avec les membres et les paramètres restent ceux du fichier importé.
     - **Sauvegarde quotidienne dans SharePoint** : chaque nuit vers 3 h 15, l'application dépose dans SharePoint le même fichier que « Exporter toutes les données », sous le nom `gestion-association-AAAA-MM-JJ.json` (le début du nom se règle : `ORG_BACKUP_NAME`, voir [Variables d'environnement de déploiement](#variables-denvironnement-de-déploiement)). Le dossier, `Sauvegardes_Application`, est à la **racine de la bibliothèque** de documents, hors du dossier parcouru dans Ressources › Documents ; il est créé au premier dépôt. Les **30 sauvegardes les plus récentes** sont gardées, les plus anciennes partent dans la corbeille de SharePoint ; un fichier d'un autre nom n'est jamais touché. L'écran affiche l'interrupteur (activé par défaut), le dossier, la dernière sauvegarde réussie, la dernière erreur si elle est plus récente, et le bouton **« Sauvegarder maintenant »**. Le rapport hebdomadaire des administrateurs signale l'absence de sauvegarde réussie depuis plus de 3 jours. Elle demande une permission accordée une fois dans Entra ID (voir « Sauvegarde quotidienne dans SharePoint » plus bas) ; tant qu'elle manque, l'écran affiche « Accès refusé ».
     - **Attention** : ce fichier contient les **mots de passe de l'onglet Administratif et la comptabilité en clair**. Dans SharePoint, le dossier `Sauvegardes_Application` doit être **réservé aux administrateurs** (cesser d'hériter des droits de la bibliothèque et ne garder que les administrateurs). L'application ne le montre jamais (liste, recherche, liens, pièces jointes), mais ne règle pas ses droits dans SharePoint.
     - La sauvegarde automatique n'existe qu'en production. Dans l'environnement de développement, le bouton dépose un fichier d'essai `gestion-association-dev-AAAA-MM-JJ.json` dans le même dossier, sans toucher aux sauvegardes de la production.
   - Le menu du compte propose **Se déconnecter** (les comptes mémorisés sur l'appareil sont alors oubliés) ; l'accès reste entièrement géré par les droits Microsoft 365. L'application s'ouvre sur l'**Accueil** — sur **Administration › Vue d'ensemble** pour un administrateur (« Écran d'arrivée », plus haut) ; il en va de même après une déconnexion suivie d'une reconnexion.
   - Une saison va du **1er août au 31 juillet**. La barre supérieure affiche la saison choisie.
   - Toutes les années sont **conservées** en base de données et restent consultables ; une saison terminée passe en **consultation seule** : le serveur refuse toute écriture sur ses activités, tâches et commentaires, membres et présences, adhérents et cotisations, Gym, comptes rendus et sondages (votes et e-mails compris), quel que soit le rôle, administrateurs compris. Seules trois opérations d'administrateur peuvent encore la toucher : l'**annulation depuis l'Historique**, l'**import d'une sauvegarde** et la **suppression de la saison**. La saison la plus récente reste modifiable après le 31 juillet tant que la saison suivante n'a pas été préparée.
   - Les **administrateurs** peuvent **préparer la saison suivante** : recopie des activités (dates J décalées d'un an en gardant le même jour de la semaine, responsable global « À définir »), des tâches (« À faire », responsable « À définir », les tâches collectives « All » restent « All ») et des membres, sans présences. Opération enregistrée dans l'Historique, donc annulable.
   - L'onglet Administratif et les messages du bureau sont communs à toutes les saisons ; les comptes rendus et les sondages sont rattachés à leur saison.

7. **Comptes rendus (Ressources › Comptes rendus)**
   - Liens vers les comptes rendus de réunion de la saison affichée (titre, date de réunion, lien `https://` — par ex. « Partager › Copier le lien » dans SharePoint ou OneDrive), du plus récent au plus ancien, ouverts dans un nouvel onglet.
   - Onglet de la rubrique **Ressources**. Consultables par tous ; **ajout (bouton « + Ajouter » qui demande titre, date et lien), modification et suppression par le bureau** et les administrateurs (enregistrés dans l'Historique, annulables).

7 bis. **Onglets masqués** (administrateurs)
   - Dans Administration › Accès et affichage › « Menus et onglets », un interrupteur par onglet le masque pour tous les utilisateurs (voir plus haut). Les administrateurs les voient toujours, en italique barré. L'ancienne carte « Rubriques affichées » a été retirée ; les onglets qu'elle masquait le restent.

8. **Connexion Microsoft 365 et droits par groupe**
   - Connexion **transparente** avec le compte Microsoft 365 de l'association (son tenant Microsoft Entra ID : `ORG_ENTRA_TENANT_ID`, `ORG_TENANT_DOMAIN`) : pas de formulaire propre à l'application ; si une session Microsoft 365 est déjà ouverte dans le navigateur, l'accès est direct.
   - Membres du **groupe des membres** (`ORG_MEMBERS_GROUP`, par exemple `membres@association.example`) : accès à l'application, consultation des rubriques communes (Accueil, Planning, Présences, Ressources, Échanges), modification du **planning** (tâches, statuts, responsables, décalages) et des **présences**, création d'entrées dans **Administratif** et modification de leurs propres entrées.
   - Membres du **groupe du bureau** (`ORG_BUREAU_GROUP`, par exemple `bureau@association.example`) : en plus, modification de l'onglet **Événements**, **ajout / retrait de membres**, modification et suppression de toutes les entrées **Administratif**, **mots de passe**, **messages aux utilisateurs** et **comptes rendus** (Ressources › Comptes rendus), et accès à l'**Espace bureau** (Suivi, Événements, Adhérents, Gym, Messages, E-mail groupé).
   - **Administrateurs** (variable `ORG_ADMINS` : identifiants de connexion ou adresses de groupe, par exemple `admin@association.example`) : en plus, rubrique **Administration** (Vue d'ensemble, Identité, Comptes, Bureau, Accès et affichage, E-mails, Saison et seuils — dont la **préparation de la saison suivante** —, Sauvegarde, **Historique**). Un administrateur peut **changer de profil de visualisation** (Admin / Bureau / Membre) dans le **menu du compte › Vue** (hors vue Admin, un bandeau rappelle la vue choisie et propose « Revenir à ma vue ») : les droits sont alors réellement ceux du profil choisi, et il peut revenir à tout moment au profil Admin. Il peut aussi choisir **une personne précise** (comptes ayant ouvert l'application) : l'application s'affiche comme pour elle (ses tâches, ses entrées…), en **consultation seule** (aucune modification enregistrée en son nom ; bandeau « Vous voyez l'application comme … : consultation seule » avec le bouton « Revenir à ma vue »).
   - Les autres comptes du tenant voient une page « Accès refusé » (avec « Choisir un autre compte Microsoft »).
   - Échec de connexion (par ex. plusieurs comptes Microsoft ouverts dans le navigateur) : au lieu de « Invalid credentials », une page explique le problème et propose **« Choisir un autre compte »** (liste des comptes Microsoft) ou « Réessayer » ; une connexion commencée dans un autre onglet ou expirée est relancée automatiquement une fois. La cause est inscrite dans les journaux de l'application.
   - Les droits sont vérifiés côté serveur (Spring Security) ; l'interface désactive simplement les champs non autorisés.
   - L'appartenance aux groupes (y compris imbriqués) est lue à chaque connexion via Microsoft Graph (`/me/transitiveMemberOf`).

9. **Historique (Administration › Historique) : revenir en arrière (administrateurs uniquement)**
   - Chaque modification est enregistrée (date, auteur, détail champ par champ avant → après).
   - Le bouton **« Annuler »** restaure l'état précédent, y compris les effets en cascade (ex. : retrait d'un membre qui remet ses tâches à « À définir », suppression d'un événement et de ses tâches, création d'une saison).
   - Si des modifications plus récentes ont touché les mêmes données, l'application le signale et propose de forcer l'annulation.
   - Une annulation est elle-même enregistrée et peut être annulée.
   - Consultation et annulation réservées aux administrateurs. La suppression d'un message de la messagerie y laisse une simple **mention** (auteur, date, type de conversation : fil commun, conversation privée ou groupe ; jamais le contenu), qui ne peut pas être annulée.
   - Sont conservées, pour chaque personne, ses **100 dernières modifications et toutes celles de moins de 30 jours** (2 000 au plus) ; le reste est supprimé au fil de l'eau et au démarrage. Une modification récente ne peut donc pas être effacée par son auteur en multipliant les écritures.

10. **Smartphone**
   - Flèche **↑** en bas à droite pour revenir en haut de la page après avoir fait défiler une longue liste.
   - Interface adaptée aux petits écrans : planning en liste de cartes (date, tâche, statut, responsable), barre supérieure (logo, nom de l'écran, saison, recherche, cloche, menu du compte) et onglets de la rubrique toujours visibles en haut de l'écran, rubriques dans la barre du bas, onglets défilants (la barre ne bouge que pour faire apparaître un onglet partiellement caché), tableaux défilant horizontalement avec le nom du membre toujours visible, formulaires et fenêtres adaptés au tactile. Les fiches et la plupart des fenêtres ne se ferment que par leurs boutons (pas par un clic à côté, ce qui évite de les fermer en sélectionnant du texte à la souris) ; font exception les fiches des Stocks et de la Gym (participant, séance, séances hebdomadaires), les fenêtres des Sondages, la fenêtre « Sections » des Notes, les fenêtres de la messagerie (nouvelle conversation, groupe, document joint, photo agrandie, partage) et la visionneuse de photos, qu'un clic à côté ferme aussi.
   - Planning › Liste : chaque tâche tient sur deux lignes : son libellé et sa date, puis son responsable et son statut (l'échéance relative — « Dans 5 j », « Demain », « En retard de 3 j » — n'est affichée que sur un grand écran).
   - Changement d'onglet par glissement horizontal sur la page : onglet voisin de la même rubrique ; sur un tableau ou la Chronologie, seulement une fois arrivé au bord (le tableau défile d'abord normalement).

10 ter. **Adhérents** (Espace bureau › Adhérents)
   - Liste des adhérents de la saison, avec recherche.
   - Le bureau ajoute, modifie et supprime les adhérents (nom, prénom, e-mail, téléphone, montant, commentaire), et coche « Cotisation payée » directement dans la liste ; la date du paiement est enregistrée automatiquement. Filtre payées / non payées.
   - L'onglet est dans l'Espace bureau, réservé au bureau. Pour les autres membres, le serveur ne transmet que les noms, le statut et si la cotisation est payée ou non (pas les coordonnées, la date ni le montant).
   - Noms affichés « Prénom Nom » ; la liste reste triée par nom. Une majuscule au début de chaque partie du nom et du prénom, le reste en minuscules (« Anne-Sophie Dupont ») : appliqué à la saisie, à l'import et aux adhérents déjà enregistrés (migration `V20`).
   - **Statut** de chaque adhérent, visible de tous : Adhérent (par défaut), Membre ou Bureau avec sa fonction (Président·e, Vice-président·e, Secrétaire, Trésorier·e…, propositions ou saisie libre). Badge à côté du nom et filtre par statut. À la migration `V22`, les adhérents présents comme « Membre » dans l'onglet Présences (même nom) deviennent Membre.
   - Préparer la saison suivante recopie les adhérents (statut compris), avec les cotisations remises à « non payée ».
   - **Export / import CSV** (bureau) :
     - ⬇ Exporter télécharge un fichier CSV, ouvrable dans Excel, avec les colonnes Nom, Prénom, E-mail, Téléphone, Cotisation payée (oui / non), Date de paiement (JJ/MM/AAAA), Montant, Commentaire, Statut et Fonction au bureau.
     - ⬆ Importer lit un fichier aux mêmes colonnes ; seule « Nom » est obligatoire et l'ordre des colonnes est libre (séparateur `;`, `,` ou tabulation).
     - Statut : « adhérent », « membre », « bureau » ou directement la fonction (« Trésorière » → Bureau, Trésorière).
     - Les adhérents déjà présents (même nom et prénom) sont mis à jour : une colonne vide ou absente ne remplace pas la valeur existante. Cotisation : sans colonne « Cotisation payée », elle n'est pas modifiée ; « non » (ou une case vide) la remet à non payée ; « oui » sans date conserve la date de paiement déjà enregistrée. Les autres adhérents sont ajoutés.
     - Le fichier est vérifié entièrement avant tout enregistrement : une erreur indique le numéro de ligne.
     - L'import forme une seule modification dans l'Historique, annulable d'un coup.
   - Migration `V19`. Modifications visibles et annulables dans l'Historique.

10 quater. **Fiches et fenêtres**
   - Flèches **‹ ›** en haut de chaque fiche (tâche, événement, entrée administrative, À faire, membre, adhérent, modification de l'historique) pour passer à l'élément précédent ou suivant de la liste affichée, filtres compris. Si la fiche a été modifiée sans être enregistrée, une confirmation est demandée.
   - Paramètres › Apparence, « Flèches des fiches » : flèches **en haut** de la fiche, **sur les côtés** (grandes, semi-transparentes) ou **aucune flèche**. Le glissement vers la gauche ou la droite peut aussi passer à la fiche suivante ou précédente ; il remplace alors, dans les fiches, la fermeture par glissement. Le geste fonctionne sur toute la fiche, zones de texte et listes comprises : pour modifier un champ, on le touche (un champ en cours de saisie garde le geste pour déplacer le curseur). Ces réglages font partie de l'apparence définie par les administrateurs.
   - Sur smartphone, les fenêtres sont centrées sous la barre supérieure, avec une icône devant le titre.
   - Avec les flèches « sur les côtés », la fiche est rétrécie à gauche et à droite pour que les flèches ne la recouvrent pas.
   - Fenêtres superposées : celle du dessous est floutée et figée, et la page derrière une fenêtre ne défile plus.
   - Smartphone : le texte n'est sélectionnable que dans les champs de saisie. Un appui sur un libellé n'ouvre donc plus le panneau « Toucher pour rechercher » de Chrome.
   - Espace bureau › Messages : bouton **Épingler / Désépingler** directement dans la liste.
   - Le triangle rouge des commentaires est aussi affiché dans « À venir » et dans « Mes tâches à venir ».
   - « À venir » affiche aussi les tâches **en retard** (date dépassée, pas faites), en premier et en rouge (« En retard de 3 j »).
   - Message épinglé : le masquer sur l'Accueil ne vaut que pour la connexion en cours ; il réapparaît à la connexion suivante tant qu'il est épinglé et en cours.
   - **Onglets** (Administration › Accès et affichage › « Menus et onglets », administrateurs) : libellés des menus et des onglets ; ordre des menus et des onglets et menu où chaque onglet est rangé, pour tous, séparément sur ordinateur et sur smartphone (glisser-déposer de la poignée, ou clavier) ; onglets masqués. Sur ordinateur, chacun range ensuite son propre menu latéral (glisser une ligne, ou Alt + ↑ / ↓ ; « Rétablir mon menu » pour revenir à l'organisation de tous) : voir « Mon menu, rangé à ma façon » plus haut.
   - Administrateurs : les onglets masqués pour les autres restent visibles pour eux, en italique barré, et utilisables.

10 bis. **Apparence (menu du compte › Paramètres › Apparence)**
   - **Densité** : Compact (par défaut, plus d'informations à l'écran) ou Confort (plus d'espace, plus lisible).
   - **Fermeture des fenêtres (smartphone)** : croix en bas, glissement de droite à gauche, ou les deux.
   - **Onglets d'une rubrique (smartphone)** : barre défilante en haut de l'écran (par défaut), ou **menu** : un bouton ☰ affiche l'onglet en cours et déroule la liste verticale des onglets de la rubrique (Planning, Échanges, Ressources, Espace bureau, Administration, Paramètres). Choix de chacun dans Paramètres › Apparence, enregistré pour son compte sur smartphone.
   - **Taille du texte** (ordinateur et smartphone) : boutons A− / A+ (85 à 150 %) avec un aperçu, définie par défaut pour tous par les administrateurs comme le reste de l'apparence.
   - **Animations** : « Activées » (par défaut, sur ordinateur comme sur smartphone) les joue toujours, même si l'appareil demande de les réduire ; « Automatique » suit le réglage de l'appareil — s'il demande de réduire les animations, l'application les réduit ; « Réduites » les réduit même s'il ne demande rien. Le réglage vaut pour **toutes** les animations de l'application : vague du message d'accueil (réduite : simple fondu, sans déplacement), entrée des écrans, ouverture des menus, transitions des boutons, des interrupteurs et du menu latéral, indicateurs de chargement, défilements automatiques (retour en haut de page, événement ou sondage affiché). Comme le thème, c'est toujours un choix personnel, enregistré pour le compte, séparément pour l'ordinateur et pour le smartphone, et appliqué dès l'ouverture de l'application. Exemple : un ordinateur dont le bureau a les animations coupées (KDE : « Vitesse des animations » sur « Instantanée » ; Windows : « Effets d'animation » désactivés) joue quand même la vague de l'Accueil, tant que rien n'est choisi ; une personne que les animations gênent choisit « Réduites », ou « Automatique » pour suivre le réglage de son appareil (la vague devient alors un simple fondu). Un défilement automatique peut rester immédiat si le navigateur lui-même le refuse.
   - Le thème (Clair, Sombre ou Auto) est toujours un choix personnel, enregistré pour le compte, séparément pour l'ordinateur et pour le smartphone ; de même le réglage « Animations », la disposition et la taille des blocs de l'Accueil et, pour l'ordinateur seulement, le menu latéral rangé par chacun. L'affichage, la taille du texte, les flèches des fiches et la fermeture des fenêtres sont définis **par défaut pour tous** par les administrateurs, et modifiables par chacun seulement si les administrateurs le permettent.

   - Les administrateurs **essaient** une apparence (pour eux seuls, sur l'appareil) puis la **définissent par défaut pour tous**, ou reviennent à l'apparence par défaut. La case « Permettre à chacun de choisir son apparence » (Paramètres › Apparence, administrateurs) laisse chacun régler la densité, la taille du texte, les flèches des fiches et, sur smartphone, les onglets d'une rubrique et la fermeture des fenêtres ; décochée, seuls le thème Clair / Sombre / Auto et le réglage « Animations » restent au choix de chacun.

10 ter. **Identité de l'association (Administration › Identité, administrateurs)**
   - Onglet **Identité** du menu Administration, le deuxième par défaut, après « Vue d'ensemble » (ce bloc était auparavant dans Paramètres › Apparence, qui ne garde que les préférences de chacun et l'apparence par défaut). Il se règle comme les autres onglets d'Administration (Administration › Accès et affichage › « Menus et onglets ») : libellé, ordre, menu où il est rangé — sans changer de droits : l'écran et ses réglages restent réservés aux administrateurs, où qu'il soit affiché. Dans une installation dont les menus étaient déjà organisés, il apparaît à la fin d'Administration, sans qu'aucun autre menu ou onglet change de place ; sans organisation enregistrée, à sa place par défaut.
   - Réglages : **logo** (image PNG ou JPEG de 1 Mo au plus, avec aperçu et bouton « Rétablir le logo d'origine »), **nom complet**, **sigle**, **nom de l'application**, **texte d'accueil** et **année de création** (les dates de « À propos » ; un interrupteur permet de n'en afficher aucune). Les textes s'enregistrent ensemble (« Enregistrer ») et s'appliquent à tous sans redémarrage : menu, titre et icône de l'onglet, « À propos », page hors connexion, pages « Accès refusé » et « Connexion impossible », e-mails, nom et icônes de l'application installée (carrés produits par le serveur à partir du logo, sans le déformer). Un champ laissé vide reprend la valeur du fichier de configuration (`ORG_NAME`, `ORG_SHORT_NAME`, `ORG_APP_NAME`, `ORG_SINCE`, `ORG_WELCOME`), rappelée dans le champ, sinon la valeur par défaut (« Mon association », « Asso », aucune année de création). Le logo reçu est toujours décodé puis ré-enregistré en PNG par le serveur (512 px au plus) ; un fichier SVG, GIF ou WebP est refusé. L'en-tête des e-mails écrit le nom de l'association en texte, à côté du logo, dont la largeur suit les proportions du fichier ; si l'installation apporte une bannière (fichier facultatif `static/banniere.png` des ressources de l'application : une image du nom, assortie à son logo), elle y remplace le nom tant que les administrateurs n'ont pas choisi de logo et que le nom complet reste celui de la configuration (champ laissé vide, ou ce même nom saisi). Chaque changement figure dans l'Historique ; textes et logo font partie de la sauvegarde. L'icône de l'application Android reste celle de l'APK.

11. **Données**
   - Base **PostgreSQL** (Azure Database for PostgreSQL Flexible Server en production).
   - Au premier démarrage, les migrations **Flyway** créent le schéma (`V1__schema.sql`…) et chargent des **données de démonstration fictives** (`V2__initial_data.sql` : une saison d'exemple avec ses événements, tâches, membres, présences et entrées de l'Administratif), pour découvrir l'application. `ORG_START_EMPTY=true` fait démarrer sur une application vide : voir [Installer l'application pour votre association](#installer-lapplication-pour-votre-association).

12. **Événements : modèles et duplication**
   - À la création d'un événement, un **modèle** crée les tâches automatiquement (choisi d'après le nom, modifiable) :
     - **Réunion** : réservation de la salle (5 semaines avant), JOUR J (responsable « All »), compte rendu (1 semaine après).
     - **Événement** : réservation de la salle, flyers (création, impression, distribution), vérification et commande de la monnaie, préparation des caisses, JOUR J (« All »), bilan financier, dépôts des espèces et des chèques à la banque.
     - **Aucune tâche**.
   - Bouton **⧉ Dupliquer** dans la fiche d'un événement : copie « … (copie) » avec ses tâches remises à « À faire », sans les commentaires.
   - Planning › À faire : bouton **⧉ Dupliquer** dans la fiche de chaque entrée.

13. **Menu du compte (initiales en haut à droite)**
   - Cercle avec l'initiale du prénom (deux initiales pour un prénom composé, ex. « AS » pour Anne-Sophie). Chacun peut le remplacer par une **image** (partie choisie par déplacement et zoom ; enregistrée en 256 × 256).
   - Le menu (titre : Prénom Nom) propose :
     - **À propos** : version, mention de la licence (logiciel libre, AGPL-3.0) avec le lien « Code source » (qu'une association peut masquer : voir [Licence](#licence)), et informations sur les cookies.
     - **Mon compte** : image de profil (visible des autres membres, à côté du nom), nom, rôle, identifiant Microsoft, dernière connexion, adresse e-mail personnelle.
     - **Comptes connectés et changement rapide** : lorsque le premier utilisateur connecté sur l'appareil est administrateur, le menu propose « Ajouter un compte » ; une fois le second compte connecté, les comptes de l'appareil apparaissent dans le menu et, sur smartphone, **glisser l'image du compte vers le bas** passe immédiatement d'un compte à l'autre sans message ni retour sur le choix de compte Microsoft (façon Google). Ce que chacun a rangé pour lui (son menu, les blocs de son Accueil) et ses favoris ne passent pas d'un compte à l'autre : au changement de compte, à l'ajout d'un compte et à la déconnexion, ils cessent d'être affichés et rien n'en est gardé dans le navigateur pour le compte suivant (ils restent sur le compte, et reviennent avec lui). Pendant le passage d'un compte à l'autre, l'Accueil laisse place à l'indication de chargement (trois secondes au plus), puis s'affiche d'emblée avec le menu, les blocs et les favoris du compte d'arrivée — jamais, même un instant, dans la disposition d'origine ni avec ceux du compte quitté.
     - **Paramètres** : Apparence et Notifications (e-mail récapitulatif ; notifications du téléphone dans l'application Android). Les réglages des administrateurs sont dans la rubrique Administration, que le menu ouvre aussi (comme Espace bureau, selon le profil). Le menu propose encore le thème (Clair / Sombre / Auto), la densité, la « Vue » pour les administrateurs et « Se déconnecter ».
   - Fermeture des fenêtres sur smartphone :
     - Le **retour arrière** du téléphone ferme la fenêtre du dessus : fenêtres, menu du compte, notifications, recherche. Sans fenêtre ouverte, il revient à l'écran précédent.
     - Un **glissement de droite à gauche** ferme aussi la fenêtre du dessus ; sans fenêtre ouverte, un glissement horizontal sur la page change d'onglet dans la rubrique.
     - Une fenêtre posée sur une autre floute celle du dessous.
     - **Accessibilité** : navigation complète au clavier (Tab, Entrée sur une ligne pour ouvrir sa fiche, Échap pour fermer la fenêtre du dessus, cadre de focus visible), champs nommés pour les lecteurs d'écran, contrastes WCAG AA en thème clair comme en thème sombre, zones tactiles de 32 px (affichage compact) ou 44 px (affichage confort), animations réduites sur demande (réglage « Animations » de Paramètres › Apparence : « Réduites », ou « Automatique » pour suivre le réglage système « réduire les animations » ; par défaut, « Activées »).
     - Documents SharePoint : au retour d'une période d'inactivité, une erreur réseau ou un jeton Microsoft à renouveler est automatiquement retenté une fois avant d'afficher une erreur.
     - Le mode de fermeture se choisit dans Paramètres › Apparence, « Fermeture des fenêtres » (croix en bas, glissement de droite à gauche, ou les deux) ; il fait partie de l'apparence définie par défaut par les administrateurs.

14. **Mode lecture seule** (Administration › Accès et affichage) : bloque toutes les modifications, côté serveur, sauf pour les administrateurs. Un bandeau l'indique à tous.

15. **Récapitulatif par e-mail**
   - Contenu : tâches de la personne (en retard, dans l'horizon de la fréquence, et au moins les 5 prochaines), ses éléments « À faire », nouveaux commentaires (tâches et « À faire ») depuis le dernier envoi (le mois écoulé pour le premier envoi), messages en cours (rappel : un récapitulatif n'est jamais vide s'il reste un message en cours), lien vers le dernier compte rendu.
   - **Présences** : tableau des activités suivies (présence) de la saison en cours : toutes les activités à venir, et celles des 7 derniers jours. Colonnes : Activité (nom et date), Présents, Absents, Peut-être, Non renseigné — seuls les **membres** (catégorie MEMBRE, comme le total de l'onglet Présences) sont comptés, pas les bénévoles — et « Vous » (réponse de la personne, « à renseigner » si elle n'a pas répondu ; colonne affichée si le compte est relié à un membre). Rubrique omise s'il n'y a aucune activité suivie à venir ; comme le dernier compte rendu, elle ne déclenche pas à elle seule un envoi.
   - **Liens directs** (si `ORG_APP_URL` est renseigné) : chaque titre de rubrique ouvre l'écran correspondant, chaque tâche (et chaque commentaire de tâche) ouvre sa fiche : `<ORG_APP_URL>/?ouvrir=a-venir`, `?ouvrir=a-faire`, `?ouvrir=presences`, `?ouvrir=messages` (Échanges › Messages), `?ouvrir=cr`, `?ouvrir=planning`, `?ouvrir=tache&id=123`. Autres valeurs acceptées : `adherents`, `evenements`, `administratif`, `historique`, `notes`, `stocks`, `gym`, `sondages`, `emails` (Paramètres › Notifications : lien « Modifiez ici » du récapitulatif), `messagerie&id=…` (conversation) et `photos&id=…` (photo de la galerie). L'application ouvre l'écran une fois les données chargées (écran masqué ou non autorisé : l'Accueil reste affiché et un message le signale ; pas de fenêtre « Mes tâches » au démarrage), puis retire le paramètre de l'adresse (« Actualiser » ne le rouvre pas) — `frontend/src/app/services/deep-link.service.ts`. Sans connexion, le lien passe par Microsoft : Spring Security mémorise la page demandée avec ses paramètres et y revient après la connexion (`/?ouvrir=…&continue`, testé par `MailDigestLinksTests`). Application installée déjà ouverte : le lien recharge la page.
   - Envoyé depuis la boîte d'envoi de l'association (`ORG_MAIL_SENDER`, par exemple `contact@association.example` ; Microsoft Graph, `Mail.Send`) vers l'adresse **personnelle** (externe).
   - Fréquence choisie par chacun (Paramètres › Notifications) : jamais (défaut), quotidienne, hebdomadaire ou mensuelle. Envoi à 7 h.
   - L'adresse personnelle est reprise d'**Entra ID** (champ « Autres adresses e-mail » / `otherMails` du compte Microsoft 365) à chaque connexion. À défaut, un administrateur la saisit dans Administration › Comptes (« Gérer les comptes… », ✉️ Adresse e-mail) ; la personne ne peut pas la modifier elle-même.
   - Les administrateurs **activent ou désactivent** l'envoi pour tous et peuvent lancer l'envoi immédiatement (Administration › E-mails, « Envoyer maintenant »). Chacun peut recevoir son récapitulatif tout de suite (Paramètres › Notifications, « Recevoir un e-mail maintenant ») : 5 par heure au plus pour un simple membre.

15 ter. **Rapport hebdomadaire aux administrateurs** (Administration › E-mails, activable / désactivable)
   - Envoyé chaque lundi à 7 h 30 à chaque administrateur (`ORG_ADMINS`), à son adresse personnelle ou, à défaut, Microsoft 365.
   - Contenu :
     - les personnes sans connexion depuis plus d'un mois, en signalant celles qui **reçoivent encore des e-mails** de l'application (l'appartenance au groupe Microsoft 365 n'est vérifiée qu'à la connexion : si la personne a quitté l'association, retirez son compte dans Administration › Comptes (« Gérer les comptes… »)) ;
     - le nombre de personnes connectées et d'ouvertures de l'application par semaine (8 semaines) ;
     - le nombre d'ouvertures par personne et par semaine (4 semaines).
   - Une ouverture correspond à l'application ouverte ou rechargée, au plus une par demi-heure et par personne (table `app_access`, migration `V18`, données de plus d'un an supprimées).
   - Le bouton « Recevoir maintenant » l'envoie immédiatement.

15 bis. **E-mail du bureau à tous les membres** (Espace bureau › E-mail groupé)
   - Contenu : objet, message (texte mis en forme) et jusqu'à 10 pièces jointes de l'appareil ou liens vers des documents de la bibliothèque SharePoint.
   - Envoi : un seul e-mail depuis la boîte d'envoi de l'association, avec tous les membres ayant une adresse personnelle en copie cachée (l'expéditeur compris). Les réponses vont à la personne du bureau qui a envoyé.
   - Exclus : les comptes retirés et ceux indiqués « pas membre de l'association ». L'écran indique combien de membres recevront l'e-mail et qui n'a pas d'adresse.
   - Pièces jointes : 3 Mo au total, limite de Microsoft 365 pour un envoi direct. Un document de SharePoint n'est jamais joint : il est toujours ajouté sous forme de lien dans l'e-mail.
   - L'envoi fonctionne même si les récapitulatifs sont désactivés. Il nécessite la même configuration (boîte d'envoi `ORG_MAIL_SENDER`, permission `Mail.Send`).

16. **Documents de l'association (SharePoint)**
   - Si une bibliothèque est configurée (`ORG_SHAREPOINT_SITE`), **Ressources › Documents** affiche un navigateur de documents :
     - dossiers et fil d'Ariane ;
     - recherche de fichiers ;
     - dépôt de fichiers (plusieurs à la fois, jusqu'à 50 Mo) ;
     - création de dossiers.
   - Les fichiers s'ouvrent dans SharePoint, dans un nouvel onglet.
   - Les droits SharePoint de chaque personne s'appliquent : l'application agit avec le compte connecté.
   - Sans configuration, l'écran ne propose que le lien « Ouvrir SharePoint ».
   - **Ressources › Comptes rendus** : un compte rendu enregistré avec un lien de partage SharePoint (« Partager › Copier le lien ») s'ouvre comme depuis l'écran Documents.
     - L'application convertit le lien en adresse du document (Microsoft Graph, API `shares`, avec les droits de la personne connectée) : Word, Excel… en ligne, ou l'application installée sur le téléphone.
     - Sur smartphone, toute la ligne est cliquable.
   - **Ajout d'un compte rendu** (bureau) : on choisit un fichier dans la bibliothèque SharePoint, ou sur l'appareil (gestionnaire de fichiers sur Android). Un fichier de l'appareil est déposé dans le dossier SharePoint « Comptes rendus », créé au premier envoi. Le titre est proposé à partir du nom du fichier. Sans SharePoint configuré, on saisit un lien comme avant.

17. **Sécurité des mots de passe (Ressources › Administratif)**
   - Les mots de passe sont chiffrés en base (AES-256-GCM).
   - La clé est conservée dans **Azure Key Vault** (secret `admin-passwords-key`). Elle est créée une seule fois, au déploiement, par `scripts/azure/keyvault-key.sh`, et n'est jamais remplacée. L'identité managée de l'application peut seulement la **lire** (rôle *Key Vault Secrets User*) : même une application compromise ne pourrait ni la modifier ni la supprimer.
   - Les mots de passe existants et l'historique sont chiffrés au démarrage.
   - La sauvegarde exporte les mots de passe en clair : le fichier doit être conservé en lieu sûr. L'export se demande par le bouton « Exporter toutes les données » (requête POST avec jeton CSRF) : un simple lien vers l'adresse d'export ne télécharge rien.
   - Ne jamais supprimer le secret ni le coffre : sans la clé, les mots de passe sont perdus — et, avec eux, les conversations de la messagerie et la comptabilité, chiffrées par la même clé.
   - **Où sont les mots de passe ?** Les mots de passe ne sont pas dans le coffre : ils sont dans la base PostgreSQL, chiffrés (`enc:v1:…`). Le Key Vault ne contient qu'**un seul secret**, la clé de chiffrement `admin-passwords-key`.
   - Le coffre utilise les autorisations Azure RBAC. Pour voir ce secret dans le portail, il faut s'attribuer le rôle *Key Vault Secrets User* (lecture) ou *Key Vault Secrets Officer* sur le coffre ; être propriétaire de l'abonnement ne suffit pas.

18. **Cookies et RGPD** : seuls des cookies strictement nécessaires sont utilisés (`JSESSIONID` pour la session, `XSRF-TOKEN` pour la protection CSRF), plus les préférences d'affichage dans le stockage local du navigateur. Ils sont exemptés de consentement : aucun bandeau n'est nécessaire. L'information figure dans « À propos ».

18 bis. **Application installable (Android, iPhone, ordinateur)**
   - Android (Chrome) : menu ⋮ › « Installer l'application » (ou « Ajouter à l'écran d'accueil »). L'application s'ouvre ensuite en plein écran, sans barre d'adresse, avec l'icône et le nom de l'association.
   - iPhone (Safari) : Partager › « Sur l'écran d'accueil ».
   - Fichiers :
     - `frontend/public/manifest.webmanifest` : nom (« Asso » par défaut ; le serveur y écrit le nom et les icônes de l'association), couleurs, icônes ;
     - icônes dans `frontend/public/icons/` ;
     - `sw.js` : page « Pas de connexion » quand le réseau est indisponible (les données ne sont jamais mises en cache) ;
     - ces fichiers sont accessibles sans connexion, car le navigateur charge le manifeste sans cookie.
   - La barre d'état du téléphone prend la couleur de la barre supérieure (thème clair ou sombre de l'application).
   - Les données sont rechargées au retour dans l'application après 5 minutes d'absence, sauf si une fenêtre est ouverte.
   - Au lancement, Android affiche brièvement son propre écran de démarrage (icône et nom). Une page web ne peut pas le supprimer, mais il est écourté au maximum : le fond de l'application (clair ou sombre) s'affiche immédiatement, sans écran de chargement.
   - Icônes : générées par `python3 scripts/icons/make-pwa-icons.py [logo]` à partir du logo fourni. Pour un autre logo par défaut, donnez-le en haute définition (≥ 1024 px, ou SVG), relancez le script puis reconstruisez le frontend.

19. **Version** : affichée dans « À propos » (`GET /api/version`). Le fichier `VERSION` (1.0.0 à la publication) est passé à l'image ; `deploy.sh` l'incrémente (dernier chiffre) après chaque mise en production réussie. **Pensez à commiter `VERSION`**.

21. **Sûreté : limites et alerte aux administrateurs**
   - **Alerte par e-mail aux administrateurs** (adresses du rapport hebdomadaire) quand un compte a une activité inhabituelle, au plus une par compte, par signal et par heure, sans aucun contenu saisi. Signaux, pour un simple membre : 10 lignes supprimées en 10 minutes ; 150 modifications en 10 minutes ou 600 en 24 heures ; limite de sondages, d'e-mails de sondage, de pages de Notes, de dépôts, de commentaires ou de réactions aux photos, de groupes de messagerie créés, ou de mails de test du récapitulatif atteinte. Pour tout compte non administrateur : 10 demandes refusées par le serveur en 10 minutes (action réservée, rubrique masquée, donnée d'autrui ; un refus venu de SharePoint — Documents, export des stocks, pièces jointes — ne compte pas, comme ceux de la lecture seule et de « Vue comme »). Pour tout compte : messages ou photos en rafale dans la messagerie ; plus de 5 fiches tenues ouvertes en même temps. L'alerte informe et ne bloque pas le compte : l'arrêt d'urgence reste la lecture seule.
   - **Limites** : messagerie, 30 messages par minute et 10 photos par 10 minutes par expéditeur, 10 groupes créés par heure pour un simple membre ; Notes, 20 pages créées par 24 heures pour un simple membre et volume total du bloc-notes borné (60 millions de caractères, photos comprises : au-delà, « Bloc-notes plein ») ; Stocks, 20 catégories ajoutées par 24 heures pour un simple membre (200 catégories au plus) ; Comptabilité, 20 comptabilités à part, 30 comptes, 100 natures et 50 rattachements par comptabilité, 30 modes de paiement ajoutés, 5 justificatifs de 10 Mo au plus par écriture ; 5 fiches ouvertes en même temps par compte (verrous d'édition) ; Photos, 200 photos ou vidéos déposées par 24 heures, 60 commentaires et 120 réactions par heure pour un simple membre (retirer sa réaction reste toujours possible), 100 photos par archive zip ; récapitulatif par e-mail à la demande (« Recevoir un e-mail maintenant »), 5 par heure pour un simple membre.
   - **Lien entre un compte et un membre** : fixé par les administrateurs uniquement (Administration › Comptes) ; un compte ne se relie pas lui-même à un nom, sous lequel ses votes et ses e-mails de sondage seraient signés.
   - **Rubrique masquée** par un administrateur **sur ordinateur et sur smartphone** : pour Sondages, Stocks, Notes, Administratif, Comptes rendus, Documents, Photos, Gym et E-mail groupé, le serveur refuse aussi les écritures (sauf aux administrateurs) ; pour la Comptabilité, il refuse aussi la lecture : son onglet masqué sur les deux appareils, elle est fermée au bureau (point 23). Seule exception, quand Documents est masqué : le fichier joint depuis l'appareil à un message de la messagerie ou à un compte rendu (dossiers « Messagerie » et « Comptes rendus » de la bibliothèque) reste accepté tant que l'écran concerné est affiché. Les autres rubriques ne sont masquées qu'à l'affichage, leurs données servant à d'autres écrans (« À faire » sur l'accueil, présences dans les fiches) ; la messagerie a son propre réglage.

22. **Galerie photos** (Échanges › Photos)
   - **Stockage** : les fichiers sont dans SharePoint, sous `<dossier racine>/<dossier des photos>/<saison>/<activité>/` (ex. `Photos/2026-2027/Fête des fleurs/`, « Autre » sans activité ; dossiers créés au premier dépôt). Le **dossier des photos** (« Photos » par défaut) se choisit dans **Administration › Accès et affichage › Galerie photos** : un nom de dossier ou un chemin relatif (« Médias/Photos », 4 niveaux au plus). Le changer ne déplace rien : les photos déjà dans la galerie restent visibles là où elles sont, les nouveaux dépôts vont dans le nouveau dossier, et « Relire SharePoint » y ajoute ce qui s'y trouve déjà. Tout se fait **au nom du membre connecté** : le groupe des membres doit pouvoir **écrire** dans ce dossier de SharePoint. L'application ne garde que l'index (activité, saison, déposant, date, légende), les commentaires, les réactions et les favoris. Le navigateur ne charge jamais une image depuis SharePoint : vignettes et originaux passent par l'application (`/api/photos/…`).
   - **Déposer** : plusieurs fichiers à la fois — photos JPEG, PNG, WebP (25 Mo chacune) et **vidéos** MP4, MOV, WebM (100 Mo chacune) ; appareil photo ou galerie sur téléphone —, saison et activité du planning, légende facultative. L'envoi se fait un fichier après l'autre ; les échecs se relancent, un fichier déjà présent (même contenu) n'est pas ajouté deux fois. La date de la photo est lue dans le fichier (EXIF), sinon c'est celle du fichier, sinon celle du dépôt. Le type est reconnu par le contenu du fichier, pas par son nom.
   - **Retrouver** : fil de la plus récente à la plus ancienne, regroupé par activité (par mois pour « Autre »), en **mosaïque** : chaque vignette montre la photo **en entier** (rangées de même hauteur, largeur selon le format de la photo ; plus de vignette carrée rognée). Filtres **saison**, activité (une entrée par activité, toutes saisons confondues, ou seulement celles de la saison choisie), déposant, **Favoris**, Vidéos, Collages ; recherche (activité, légende, déposant). Le bouton **Filtres** les montre ou les cache (cachés à l'arrivée sur smartphone ; le nombre de filtres posés reste rappelé sur le bouton). La **frise des dates** (années, puis mois de l'année choisie) fait repartir le fil d'un mois donné. **Souvenirs** : en tête du fil sans filtre, les photos prises ces jours-ci (à trois jours près) les années précédentes.
   - **Présentation** (Administration › Accès et affichage › Galerie photos, pour tous) : « Albums par activité » (inspirée d'Immich) ou « Fil par jour » (comme Google Photos : un titre par jour avec une case qui coche toute la journée, vignettes serrées, frise des dates sur le côté à l'ordinateur, souvenirs en cartes). **Miniatures sur smartphone** : petites (environ trois par rangée), grandes (environ deux, valeur par défaut) ou très grandes (une par rangée le plus souvent).
   - **Taille des vignettes, au choix de chacun** : le curseur « Taille des vignettes » de la barre de l'écran Photos (petite image — curseur — grande image ; souris, doigt ou flèches du clavier) propose quatre tailles : très petites, petites, grandes, très grandes. Le changement est immédiat (rien n'est rechargé ; la photo du haut de l'écran, la sélection et les filtres restent en place) et vaut pour les deux présentations. Le choix est **personnel et gardé par appareil** (un pour l'ordinateur, un pour le smartphone), avec les autres préférences d'apparence du compte : on le retrouve à la visite suivante et sur un autre appareil du même type. Tant qu'on n'a rien choisi — ou si l'on remet le curseur sur la taille par défaut —, l'écran suit la taille par défaut : « grandes » sur ordinateur, le réglage **Miniatures sur smartphone** des administrateurs sur smartphone. « Rétablir » l'apparence par défaut (Paramètres › Apparence) ne touche pas à ce choix, qui reste personnel même si les administrateurs imposent la même apparence à tous.
   - **« Recherche visuelle » au survol d'une photo** : ce bouton n'appartient pas à l'application, c'est une fonction de **Microsoft Edge** (envoi de l'image à Bing), affichée sur les images de tous les sites. Pour le retirer : dans Edge, `edge://settings/appearance/hoverMenu` (Paramètres › Apparence › Menus contextuels › Recherche visuelle) et désactiver « Afficher Recherche visuelle lors du survol d'une image » (et, si l'on veut, « … dans le menu contextuel ») ; sur un parc géré, stratégie `VisualSearchEnabled`.
   - **Photo ouverte** : la photo avec sa fiche (informations, réactions, commentaires) ; **un clic sur la photo l'affiche en plein écran**, où précédente / suivante restent en plein écran ; un nouveau clic, Échap ou le retour du téléphone reviennent à la fiche. Précédente / suivante (flèches, balayage sur téléphone), diaporama (les vidéos sont passées), **Pivoter** (quart de tour pour l'affichage seulement, photos et vidéos : rien n'est enregistré ; aussi en plein écran), partage dans la messagerie, téléchargement de l'original, **Favori** (personnel : chacun a les siens, personne d'autre ne les voit, pas même un administrateur en « Vue comme »), réactions (👍 ❤️ 😂 😮 😢 👏, une par membre : rechoisir la sienne la retire), commentaires (1 000 caractères). Une **vidéo** se lit sur place, l'application relayant SharePoint par morceaux (on peut avancer dans le film sans tout charger). Le déposant est prévenu sur son téléphone d'un commentaire ou d'une réaction (une notification par photo, sans le texte ; type « Commentaire ou réaction sur une de mes photos » désactivable par chacun).
   - **Droits** : tous les membres voient, déposent, commentent, réagissent ; **le déposant et le bureau** modifient la fiche (légende, saison, activité, date : le fichier change alors de dossier) et retouchent ; **seuls le bureau et les administrateurs suppriment** une photo (pas même son déposant) ; un commentaire est supprimé par son auteur ou le bureau. Le dépôt reste possible sur une saison terminée. Supprimer une saison ou une activité **ne supprime jamais ses photos** : elles gardent l'album de l'activité disparue, et la fiche permet de les ranger dans une autre activité ou dans « Autre (sans activité) ».
   - **Retoucher** (déposant ou bureau) — pivoter et recadrer (libre, 1:1, 4:3, 16:9 ; souris, doigt ou clavier) : fait dans le navigateur, la photo est **remplacée** pour tous (enregistrée en JPEG) ; l'ancienne version reste dans l'historique des versions de SharePoint. Une photo de plus de 16 millions de pixels est enregistrée en taille réduite (l'écran le dit). Une vidéo ne se retouche pas.
   - **Collage** : 2 à 9 photos cochées (case au survol sur ordinateur, appui long sur téléphone ; pas de vidéo), puis « Créer un collage » dans la barre de sélection. Format, disposition, marge, titre ; l'image (2 400 px) devient une photo « Collage » de la galerie.
   - **Télécharger plusieurs photos** : « Télécharger » de la barre de sélection rend une archive zip des originaux (100 au plus) ; un fichier illisible dans SharePoint n'interrompt pas l'archive, il est cité dans « Photos non incluses.txt ».
   - **Partage dans la messagerie** : un message de 1 à 10 photos, qui ne recopie pas les images ; un clic sur une vignette ouvre la photo par-dessus la conversation ; une photo supprimée depuis est signalée.
   - **Supprimer** : le fichier part dans la corbeille de SharePoint. Les écritures de la galerie n'entrent pas dans l'Historique de l'application (le filet de sécurité est SharePoint : versions, corbeille) ; l'index, les commentaires, les réactions et les favoris sont dans la sauvegarde.
   - **Relire SharePoint** (administrateurs seulement) : ajoute à la galerie les images et vidéos déposées directement dans SharePoint (sans déposant connu : seul le bureau les modifie) et retire celles dont le fichier n'existe plus, après affichage des nombres et confirmation. Le **classement suit les noms des dossiers**, où que soit l'année : `2024/Fête des fleurs`, `Fête des fleurs/2024`, `Fête des fleurs 2024`, `2022 - Marche`, `2024-2025/AG`, `AG 2024-25`. Une saison (`AAAA-AAAA`) est prise telle quelle ; une année seule donne l'année civile de la photo ; le premier dossier qui porte un nom donne l'activité (celle du planning si elle porte ce nom, sinon un album à ce nom) ; un nombre de plus de quatre chiffres ou une année impossible n'est pas une année. Quand l'année du dossier n'est pas celle de la date du fichier (photos copiées plus tard), la photo est datée de cette année, affichée comme une année seule. Sans indication : saison de la date du fichier, album « Autre ». Les photos déjà relues sont **reclassées** si leurs dossiers disent autre chose (nombre de photos à mettre à jour annoncé avant confirmation) ; une photo déposée par l'application garde le classement choisi au dépôt. Rien n'est jamais retiré automatiquement, ni quand SharePoint ne montre aucun fichier, ni pour un fichier qui existe encore ailleurs (ancien dossier des photos).
   - **Membre sans droit sur le dossier** : les photos apparaissent « Indisponible », avec un bandeau qui invite à demander l'accès au bureau ; un dépôt est refusé avec « Accès refusé dans SharePoint ».
   - **Local et tests** : SharePoint y est remplacé par un stockage en mémoire (`InMemoryPhotoStore`, sources de test, branché par `DevUiApplication`) ; les photos déposées en local disparaissent à l'arrêt du serveur. Sans SharePoint configuré, l'écran propose le lien vers SharePoint.

23. **Comptabilité** (Espace bureau › Comptabilité ; administrateurs, et bureau une fois qu'ils la lui ont ouverte)
   - **Ouverture au bureau** : les administrateurs ont toujours la rubrique, sur ordinateur comme sur smartphone ; le bureau ne l'a qu'une fois qu'un administrateur la lui a ouverte en **affichant son onglet** dans Administration › Accès et affichage › « Menus et onglets » — c'est le seul réglage : il n'y a pas d'interrupteur à part. Au départ, l'onglet est masqué sur ordinateur et sur smartphone : la comptabilité est fermée au bureau. Affiché sur un seul appareil, il reste simplement caché au bureau sur l'autre ; **masqué sur les deux, la comptabilité est fermée au bureau** : l'onglet disparaît pour lui et le serveur lui refuse toute lecture et toute écriture, « Annuler » compris. L'ouverture et la fermeture au bureau sont notées dans l'Historique ; les administrateurs continuent d'y travailler — ils la préparent ainsi avant de l'ouvrir, et la gardent s'ils la referment — et un rappel, en tête de l'écran, leur dit qu'ils sont seuls à la voir ; les données sont conservées. Le serveur doit avoir sa **clé de chiffrement** (`ORG_PASSWORD_KEY`, ou coffre Azure Key Vault) : sans elle, l'ouverture au bureau est refusée et rien ne s'y écrit. Tant que la comptabilité est vide, cinq comptes (Compte courant, Livret A, Parts sociales, Caisse, Chèques à déposer) et onze natures (Cotisations, Subventions, Dons, Ventes et recettes d'activité, Achats, Locations, Assurance, Frais bancaires, Salaires et charges, Intérêts, Divers) sont proposés : ils sont créés à l'ouverture au bureau, ou dès que l'administrateur qui la prépare les demande (« Créer les comptes de départ ») ; les fenêtres « Comptes… » et « Natures… » (bouton « Réglages ») les renomment, les ordonnent (poignée, comme les catégories des Stocks), en ajoutent et en suppriment (un compte ou une nature sans écriture).
   - **Principe** : un livre de recettes et de dépenses, compte par compte — pas de comptabilité en partie double. Une **écriture** est une recette, une dépense ou un **mouvement** d'un compte à un autre (virement vers le livret ; dépôt ou retrait d'espèces à la banque, remplis d'un geste). Elle porte une date, un montant, un libellé, un compte, un mode de paiement (chèque, espèces, virement, carte, prélèvement, autre, ou un mode ajouté par le trésorier), un **rattachement** (fonctionnement général, section Gym, un rattachement ajouté par le trésorier ou un événement), une **nature**, un tiers, un numéro de chèque ou de facture et la case **« Pointé »** (la ligne figure sur le relevé du compte). Le compte proposé suit le mode de paiement : espèces → caisse, chèque reçu → chèques à déposer, sinon le compte bancaire. Le **montant** se saisit comme on l'écrit : la virgule comme le point sont compris (`12,5`, `12.50`, `1 234,56` ; suivis de trois chiffres, ils séparent les milliers : `1.234` vaut mille deux cent trente-quatre), ce qui est compris est écrit sous le champ pendant la frappe (« Compris : 1 234,00 € ») et une saisie qui ne se comprend pas (`1.2345`, des lettres) est refusée en le disant — rien n'est deviné ; les soldes de départ se saisissent de même. Dans les listes « Nature », « Rattachement » et « Mode de paiement » de la fenêtre, « + Ajouter… » crée ce qui manque sans quitter la saisie.
   - **Réglages** : le bouton « Réglages » de l'en-tête déroule ce qui se règle — « Comptes… », « Natures… », « Rattachements… », « Modes de paiement… » et, pour qui peut modifier, « Comptabilités… ». Échap, un appui ailleurs ou le retour du téléphone replient la liste.
   - **Rattachements** : en plus du fonctionnement général, de la « Section Gym » et des événements du planning, le trésorier ajoute les siens (« Buvette », « Tournoi »…), propres à chaque comptabilité. Fenêtre « Rattachements » : ajouter, renommer sur place, ordonner par la poignée, supprimer — seulement un rattachement qu'aucune écriture ne porte, quel que soit son exercice (le nombre d'écritures est affiché). Une écriture a **un seul** rattachement ; un mouvement entre comptes n'en a pas. Ils figurent partout où figurent les rattachements (fenêtre d'une écriture, filtre du Journal, rubrique « Rattachements », Bilan, classeur), dans cet ordre : fonctionnement général, Section Gym, rattachements ajoutés, événements. Cinquante au plus par comptabilité ; nom de 80 caractères, unique, différent de « Fonctionnement général » et de « Section Gym ».
   - **Solde suivi d'un rattachement** : dans la fenêtre « Rattachements », la case « Suivre son solde » — offerte à la « Section Gym » comme à tout rattachement ajouté — fait tenir le solde propre du rattachement : son solde de départ, plus ses recettes, moins ses dépenses, reporté d'un exercice au suivant comme celui d'un compte. C'est **une part de l'argent déjà compté dans les comptes** : ni ce solde ni son solde de départ ne s'ajoutent à un compte ou au total. Il s'affiche après le total des comptes (« dont Section Gym » ; un clic réduit le Journal à ce rattachement), dans la rubrique « Rattachements » et le Bilan (début, recettes, dépenses, résultat, solde), dans la rubrique « Gym » (au début de l'exercice, solde de la Gym) et dans le classeur (« Soldes suivis »). Les mouvements entre comptes et les dépenses en attente n'y entrent pas. Comme celui d'un compte, son solde de départ ne se modifie plus dès qu'un exercice est clos ; le suivi, lui, se met et se retire toujours (retiré, le solde de départ est gardé).
   - **Modes de paiement** : aux six modes d'origine, qui ne se modifient pas (deux ont un rôle : chèque → remise à la banque, espèces → caisse), le trésorier ajoute les siens — chèque vacances, coupon sport… — dans la fenêtre « Modes de paiement » : ajouter, renommer, supprimer (seulement un mode qu'aucune écriture ne porte). La liste est **commune à toutes les comptabilités** ; un mode ajouté n'a pas de rôle particulier (le compte proposé reste le compte bancaire). Trente modes ajoutés au plus ; nom de 40 caractères, unique.
   - **Dépense en attente ou en cours** : la fenêtre d'une dépense porte un « État » — Définitive (par défaut), En attente ou En cours ; les deux derniers disent la même chose à l'application : pas encore définitive. Une telle dépense reste dans le Journal, sur un fond hachuré, son état écrit à la place de la case « Pointé », mais elle **n'est comptée nulle part** : ni dans le solde de son compte, ni dans les totaux et le résultat, ni par nature ou par rattachement, ni dans les chèques émis à surveiller. Le Journal dit combien il y en a et pour quel montant, le filtre « État » les isole, le Bilan les rappelle « pour mémoire » et le classeur les liste dans une colonne à part. Rendue définitive, elle compte comme toute dépense, à sa date. Elle ne se pointe pas, et **un exercice ne se clôture pas tant qu'il en contient** (le refus dit combien : les rendre définitives, les supprimer ou en changer la date). Seule une dépense peut l'être ; comme toute écriture, elle ne porte pas de date future.
   - **Comptabilités à part** : en plus de la comptabilité **principale** — celle de l'association, toujours présente —, le bureau peut en tenir d'autres, **entièrement indépendantes** : celle d'une fête dont l'association tient les comptes sans qu'ils soient les siens, celle d'une section qui a son propre compte en banque… Chacune a ses comptes, ses natures, ses rattachements, ses exercices (ouverts et clos à ses propres dates), ses écritures, ses chèques et remises, ses justificatifs, son bilan et son classeur Excel ; rien ne passe de l'une à l'autre — ni mouvement, ni remise, ni total commun. Une comptabilité à part convient à ce qui a **ses propres comptes** ; ce dont l'argent est sur les comptes de l'association (une section, une activité) se suit par un **rattachement**, au besoin avec son solde suivi. Elles se gèrent dans la fenêtre « Comptabilités » (« Réglages » › « Comptabilités… ») : ajouter, renommer sur place, réunir avec la principale, supprimer — seule une comptabilité **sans écriture** se supprime, avec ses comptes, ses natures, ses rattachements et ses exercices. Dès qu'il en existe une, une rangée de puces en tête de l'écran passe de l'une à l'autre (la puce marquée est celle qui est affichée). Une comptabilité ajoutée s'affiche aussitôt, vide : « Créer les comptes de départ », puis « Ouvrir le premier exercice… ». Dès qu'il y en a plusieurs, chaque fenêtre de saisie nomme la sienne (« Nouvelle dépense — Gym », « Comptes — Gym »…) ; changer de comptabilité garde la rubrique affichée, remet les filtres à zéro et ne laisse rien toucher tant que la comptabilité choisie n'est pas lue. En revenant sur l'écran on retrouve la dernière affichée ; page rechargée ou compte changé : la principale. Une association qui n'a que la principale garde son écran tel qu'il était. Vingt comptabilités à part au plus ; nom de 80 caractères, unique ; la principale ne se renomme pas ; elles restent dans l'ordre de leur création. Toutes suivent les mêmes droits (pas de droit par comptabilité).
   - **Comptabilité de la Gym** : dans la fenêtre « Comptabilités », la case « Gym » désigne la comptabilité de la Gym — une seule peut l'être. Son Bilan rappelle alors les cotisations notées payées dans l'onglet Gym, sa nouvelle dépense propose « Salaire du professeur » et « Charges sociales » déjà remplis, et la principale **ne propose plus la « Section Gym »** : ni rattachement, ni boutons de saisie, ni rappel. Les écritures déjà rattachées à la section ne sont pas déplacées : elles restent dans la principale, affichées comme telles (rubrique « Gym », filtre, Bilan, classeur) et modifiables sans perdre leur rattachement. Tant qu'aucune comptabilité n'est celle de la Gym, rien ne change.
   - **Réunir une comptabilité à part avec la principale** : pour une comptabilité créée à part alors que son argent est sur les comptes de l'association (une Gym sans compte en banque à elle, par exemple) — ses recettes et ses dépenses doivent compter dans ces comptes, tout en gardant leur résultat à part. Dans la fenêtre « Comptabilités », « Réunir… » montre **d'abord** ce qui va se passer : le rattachement que recevront ses écritures qui n'en ont pas (« Section Gym », « Fonctionnement général », un rattachement de la principale, ou un nouveau rattachement à son nom ; celles qui sont déjà rattachées à un événement ou à un rattachement ajouté le gardent) ; pour chacun de ses comptes qui porte des écritures, le compte de la principale, **du même type**, qui les reçoit (deux comptes ne vont pas vers le même) ; les natures et les rattachements qui seront créés dans la principale (les autres y sont retrouvés par leur nom, sans tenir compte de la casse) ; et ce qui l'empêche, dit en clair plutôt que deviné — une écriture datée hors d'un exercice ouvert de la principale, un type de compte qui y manque, un solde de départ à reprendre alors qu'un exercice de la principale est clos. Son **solde de départ** est de l'argent déjà compté dans les comptes de la principale : il n'y est **jamais ajouté** ; il devient le solde de départ du rattachement choisi, dont le solde est alors suivi — le détail reste lisible, solde de départ compris (« Fonctionnement général », qui ne suit pas de solde, ne peut pas le recevoir). À la confirmation, les écritures passent dans la principale sans ressaisie, avec leurs justificatifs (les fichiers ne bougent pas dans SharePoint), chèques et remises restant liés ; la comptabilité réunie, vidée, est supprimée et l'écran montre la principale — qui retrouve sa « Section Gym » quand c'est la comptabilité de la Gym qui a été réunie. L'Historique en garde deux actions : ce qui a été créé dans la principale, puis la réunion elle-même, qu'un administrateur peut annuler (pas son auteur par « Annuler »).
   - **Exercices** : un exercice va **d'une assemblée générale à la suivante** ; il ne suit pas la saison du planning. Le trésorier l'ouvre et le clôt **à la main**. Le premier commence à la date choisie (celle de la dernière assemblée générale). « Clôturer l'exercice… » (rubrique Bilan) demande la date de l'assemblée générale : les écritures de l'exercice sont alors figées — seul leur pointage se modifie encore —, celles datées de ce jour ou après attendent l'exercice suivant, que « Ouvrir l'exercice suivant… » fait commencer à cette date. Les soldes se reportent d'un exercice au suivant ; la liste en tête d'écran affiche un exercice passé. Un **administrateur** peut rouvrir le dernier exercice clos (il se reclôt à la même date si le suivant est ouvert). Le solde de départ d'un compte (son solde au début du premier exercice) ne se modifie plus dès qu'un exercice est clos. Aucune date future n'est acceptée.
   - **Écran** : en tête, le solde de chaque compte et leur total (un clic sur un solde réduit le Journal à ce compte ; un solde négatif est signalé ; soldes, total et résultats sont en vert quand ils sont positifs, en rouge quand ils sont négatifs), suivis des soldes suivis (« dont … »), puis cinq rubriques. **Journal** : les écritures de l'exercice, de la plus récente à la plus ancienne, avec recherche et filtres par compte, nature, rattachement et état (repliés sous « Filtres » sur smartphone) ; « Sélectionner » y fait cocher plusieurs écritures, à modifier ou à supprimer ensemble. **Chèques** : chèques reçus à déposer — on les coche, puis « Déposer à la banque… » crée la **remise** —, chèques émis pas encore débités (ils quittent la liste une fois pointés), remises de l'exercice. **Rattachements** : recettes, dépenses et résultat de chaque rattachement (début et solde en plus quand son solde est suivi) ; une ligne ouvre ses écritures. **Gym** (tant que la Gym n'a pas sa propre comptabilité, ou que l'exercice porte des écritures de la section) : résultat de la section, boutons « Salaire du professeur… » et « Charges sociales… » déjà remplis. **Bilan** : le bilan financier de l'exercice — recettes, dépenses, résultat, trésorerie ; chaque compte du début à la fin ; par rattachement ; par nature — et ses deux classeurs Excel : « Tout exporter (Excel) », décrit plus bas, et « Exporter l'exercice (Excel) » (feuilles « Bilan » — avec les soldes suivis et le rappel des dépenses en attente — et « Journal » — une ligne par écriture, l'état et le montant d'une dépense en attente dans deux colonnes à part, hors de la colonne « Dépense » ; `comptabilite-<exercice>.xlsx`, ou `comptabilite-<nom>-<exercice>.xlsx` pour une comptabilité à part, que la feuille « Bilan » nomme), à présenter à l'assemblée générale.
   - **Plusieurs écritures à la fois** : dans le Journal, « Sélectionner » pose une case sur chaque écriture et une barre qui reste en vue quand la liste défile — « Tout cocher » (les écritures **affichées** : les filtres servent à choisir), le nombre d'écritures cochées, « Modifier… », « Supprimer… », « Terminer ». « Modifier… » ouvre les champs qui **classent** une écriture, chacun sur « Ne pas changer » : rattachement, nature, mode de paiement, compte, état (définitive, en attente, en cours), pointé ; date, montant, libellé, tiers et référence restent propres à chaque écriture. **Tout ou rien** : si une seule des écritures cochées ne peut pas recevoir le changement (mouvement entre comptes, qui n'accepte que le pointage ; chèque déjà remis à la banque, dont le compte est figé ; état « en attente » demandé pour une recette ou pour une dépense pointée ; exercice clos, où seul le pointage se modifie), rien n'est modifié et la fenêtre, restée ouverte avec ses choix, dit laquelle et pourquoi. La suppression suit la même règle, après une confirmation qui dit combien ; un chèque remis à la banque ne se supprime qu'avec sa remise, cochée elle aussi. 200 écritures au plus à la fois ; **une seule action** de l'Historique, que son auteur défait par la flèche « Annuler » (la confirmation prévient quand la suppression, avec ses justificatifs, dépasse ce que la flèche défait : un administrateur le peut alors, dans l'Historique). Un filtre changé vide la sélection — jamais une écriture que l'on ne voit plus n'est modifiée — ; changer de rubrique, d'exercice ou de comptabilité y met fin.
   - **Tout exporter (Excel)** : dans la rubrique Bilan, ce bouton rend en un seul classeur **toutes les comptabilités et tous leurs exercices** (`comptabilite-complete-AAAA-MM-JJ.xlsx`) — une copie complète, lisible sans l'application le jour où elle ne répond pas. Feuilles : « Synthèse » (une ligne par comptabilité et par exercice : période, état, recettes, dépenses, résultat, trésorerie au début et à la fin), « Journal » (toutes les écritures, de la plus ancienne à la plus récente, avec filtres et une ligne de totaux qui les suit), « Comptes » (chaque compte du début à la fin de chaque exercice, leur total, les soldes suivis), « Rattachements », « Natures » et « En attente » (chèques reçus à déposer, chèques émis non débités, dépenses en attente ou en cours, à ce jour). Les valeurs sont celles de l'application au moment de l'export ; seule la ligne de totaux du Journal est une formule. Les deux classeurs partagent leur présentation : bloc de titre, en-têtes colorés, lignes alternées, montants au format français, négatifs en rouge, totaux en gras, mise en page prête à imprimer. Mêmes droits que l'export d'un exercice (permis en lecture seule : il ne modifie rien) ; le classeur se télécharge, rien n'est déposé dans SharePoint.
   - **Sur smartphone** : la comptabilité et la rubrique se choisissent dans des listes déroulantes (« Comptabilité », « Rubrique » — le nombre de chèques à déposer y reste indiqué) à la place des puces et des onglets, et la liste des exercices porte son nom ; les soldes sont **une ligne par compte** — nom à gauche, montant à droite, jamais coupé —, puis « Total » et les soldes suivis (« dont … ») ; un appui sur une ligne réduit toujours le Journal à ce compte. Listes, lignes et cases à hauteur de doigt (44 px). Sur ordinateur, puces, onglets et blocs de soldes restent.
   - **Chèques** : un chèque reçu, saisi sur le compte « Chèques à déposer », y reste jusqu'à sa remise à la banque (un mouvement vers le compte choisi, du total des chèques cochés). Une fois remis, son montant et son compte ne se modifient plus et il ne se supprime plus ; supprimer la remise rend ses chèques « à déposer ».
   - **Justificatifs** : photo du ticket de caisse ou de la facture (appareil photo ou galerie du téléphone) ou PDF — cinq par écriture, 10 Mo chacun ; JPEG, PNG, WebP et PDF, reconnus par leur contenu. Une photo est réduite avant l'envoi (2 000 px au plus). Les fichiers ne sont pas dans la base : ils sont rangés dans SharePoint, sous `Sauvegardes_Application/Comptabilite/Exercice du AAAA-MM-JJ/` — le dossier de la sauvegarde quotidienne, **à réserver aux administrateurs** (« Sauvegarde quotidienne dans SharePoint », plus bas) —, déposés et relus **au nom de l'application**, avec la permission de cette sauvegarde : le bureau les voit dans l'application sans avoir accès au dossier, et l'application ne lit rien hors de `Comptabilite`. Ceux d'une comptabilité à part sont dans un sous-dossier à son nom, `Comptabilite/<nom> (<numéro>)/Exercice du AAAA-MM-JJ/` (les caractères que SharePoint refuse en sont retirés ; après un renommage, les nouveaux justificatifs vont dans le dossier du nouveau nom, les anciens ne bougent pas). Un justificatif retiré d'une écriture reste dans le dossier. Sans SharePoint configuré, la comptabilité fonctionne sans justificatifs ; tant que cette permission manque, leur dépôt est refusé par un message qui le dit, et le reste fonctionne. L'environnement de développement dépose les siens sous `Comptabilite/dev/`.
   - **Cotisations** : les paiements notés dans les onglets Adhérents et Gym ne créent aucune écriture ; le Bilan et la rubrique Gym en rappellent le total « pour mémoire », et leur encaissement se saisit en recette. Le rappel des adhérents est dans la principale ; celui de la Gym dans la comptabilité de la Gym — dans la principale tant qu'aucune ne l'est ; les autres comptabilités n'ont aucun rappel, à l'écran comme dans le classeur (un rappel qui n'est pas à faire n'y figure pas, plutôt que d'y valoir zéro).
   - **Confidentialité** : montants, libellés, tiers, références et soldes de départ (des comptes comme des rattachements) sont **chiffrés par le serveur** avant d'être enregistrés (AES-256-GCM, même clé que les mots de passe de l'Administratif) ; sans clé, l'écriture est refusée plutôt que d'être enregistrée en clair. L'Historique note chaque action sans rien en montrer (« Comptabilité : ajout d'une dépense », valeurs remplacées par « •••• ») ; celles d'une comptabilité à part la nomment (« Comptabilité « Gym » : ajout d'une dépense » — le nom d'une comptabilité n'est pas chiffré). Le fichier de sauvegarde contient la comptabilité **en clair**, comme les mots de passe : à conserver en lieu sûr. Seuls les administrateurs y accèdent, et le bureau une fois qu'elle lui est ouverte (un administrateur en « Vue : Bureau » voit ce que voit le bureau) ; le mode lecture seule et la « Vue comme une personne » s'y appliquent comme ailleurs (en lecture seule, le bureau peut encore télécharger le classeur Excel). Comme pour les mots de passe, ce n'est pas une protection contre une personne qui disposerait à la fois de la base et de la clé du serveur.
   - **Annuler** : la flèche « Annuler » de la barre supérieure défait ses propres actions des 24 dernières heures, sauf ce qui toucherait un exercice clos (écriture ou justificatif d'un exercice clos, solde de départ une fois un exercice clos) et, pour le bureau, toute action de la comptabilité une fois celle-ci refermée. Pour un exercice : son ouverture ne s'annule que tant qu'il est le dernier, ouvert et vide, sa clôture tant que le suivant n'est pas ouvert, sa réouverture (administrateurs) aux conditions d'une clôture — aucune dépense en attente ou en cours dedans, aucun exercice précédent resté ouvert ; le changement de sa date de début et sa suppression ne s'annulent pas ici. Ces règles valent dans chaque comptabilité, pour ses propres exercices. Pour une comptabilité à part : sa création ne s'annule que tant qu'elle est vide, sa suppression et sa réunion avec la principale ne s'annulent pas ici — ni, une fois qu'elle est supprimée, ce qui y avait été fait —, et un nouveau nom ou la case « Gym » ne se défont pas si une autre comptabilité a pris ce nom ou ce rôle entre-temps. Le solde de départ d'un rattachement suit la règle de celui d'un compte ; l'ajout d'un rattachement ou d'un mode de paiement ne s'annule plus dès qu'une écriture le porte. Une écriture dont le compte, la nature, le rattachement, le mode de paiement ou l'événement a été supprimé depuis ne se rétablit pas non plus par cette flèche, qui propose alors l'action d'avant. Une modification ou une suppression de plusieurs écritures se défait d'un coup, comme l'action unique qu'elle est. Les administrateurs gardent l'annulation depuis l'Historique.
   - **À savoir** : tout membre du bureau peut saisir, clôturer et ouvrir un exercice (l'application ne connaît pas la fonction de trésorier ; chaque action est dans l'Historique, avec son auteur). Supprimer un événement ou une saison ne supprime aucune écriture : celles qui y étaient rattachées passent en « fonctionnement général ». Ne sont pas prévus : l'import d'un classeur, le budget prévisionnel, les reçus fiscaux, le lien avec la banque, les écritures répétées ; ni, entre comptabilités, le mouvement de l'une à l'autre (une aide de l'association à la fête se saisit des deux côtés : dépense ici, recette là), le bilan d'ensemble, le déplacement d'un compte ou d'une écriture. **Retour à une version d'avant les comptabilités à part** (`rollback.sh`) : elle démarre et fonctionne, mais ne les connaît pas — leurs comptes, natures et exercices y apparaissent mêlés à ceux de la principale ; ne rien y saisir en comptabilité avant d'être revenu à la version actuelle, qui retrouve chaque comptabilité telle qu'elle était.
   - **Local et tests** : SharePoint y est remplacé par un stockage en mémoire (`InMemoryReceiptStore`, sources de test, branché par `DevUiApplication`) ; les justificatifs déposés en local disparaissent à l'arrêt du serveur.

20. **Environnement de développement et retour arrière** (facultatifs, voir « Déploiement sur Microsoft Azure »)
   - Une seconde application Azure et sa base, pour essayer une version sans toucher à la production ; l'application y affiche un bandeau « Environnement de développement » et n'envoie aucun e-mail aux membres ; l'application Android de développement s'installe à côté de celle de production.
   - `./scripts/azure/rollback.sh` remet en service la version précédente ; la base n'est pas modifiée, d'où la règle des migrations.

---

## Architecture Technique

- **Backend** : Java 25 / Spring Boot 4.2 (`Spring Web`, `Spring Data JPA`, `Spring Security` + `OAuth2 Client` (Entra ID), `Flyway`, `PostgreSQL` (H2 pour les tests automatisés et le lancement local, `scripts/dev/run-local.sh`), `Spring Boot Actuator`).
- **Frontend** : Angular 22 (Standalone Components, Signals/Zone, FR locale), TypeScript 6.0. Construction : Node.js 22.22.3, 24.15 ou 26 et plus récents (l'image `Dockerfile` emploie Node 26 LTS) et pnpm, à la version du champ `packageManager` de `frontend/package.json`. Navigateurs pris en charge : Chrome, Edge et Firefox 119 ou plus récents, Safari 17 ou plus récent (sur Android, le composant « WebView » du système, mis à jour par le Play Store).
- **Hébergement Azure** :
  - `Dockerfile` multi-stage assemblant le frontend Angular et le backend Spring Boot dans un conteneur unique sur le port `8080` ; Java y est lancé avec `-XX:MaxRAMPercentage=60` (60 % de la mémoire du conteneur, 1 Gio sur Azure).
  - Infrastructure as Code **Bicep** dans `infra/` (`main.bicep`, `resources.bicep`, `postgres-admin.bicep`, `dev-app.bicep` pour l'environnement de développement, `dev-only.bicep` pour ne provisionner que lui) déployant **Azure Container Apps**, **Azure Container Registry**, **Azure Database for PostgreSQL Flexible Server** (Burstable B1ms, PostgreSQL 16, sauvegardes 14 jours), **Azure Log Analytics** et **Azure Key Vault**.
  - **Aucun mot de passe de base de données** : PostgreSQL n'accepte que l'authentification Microsoft Entra ID ; l'application s'y connecte avec son **identité managée** (plugin `azure-identity-extensions`), qui sert aussi à tirer l'image depuis le registre.
  - Prêt pour déploiement en une commande avec `azd up` (`azure.yaml`).

- **Sécurité** :
  - en-tête *Content-Security-Policy* : seuls les scripts de l'application s'exécutent, aucun script n'est écrit dans la page (`frontend/public/boot.js`) et l'application ne peut pas être affichée dans un cadre ;
  - CSRF par cookie ;
  - déconnexion en POST ;
  - Actuator limité à `health` et `info` ;
  - conteneur exécuté sans droits root.

---

## Guide du développeur

Cette partie aide à prendre en main le code.

### Organisation du code

| Dossier | Contenu |
|---|---|
| `backend/src/main/java/asso/gestion/` | Backend Spring Boot (paquet racine `asso.gestion`, classe de démarrage `GestionAssociationApplication`, propriétés `asso.*` d'`application.yml`), un paquet par fonctionnalité. La plupart des paquets ont un `package-info.java` qui explique leur rôle (sauf `gym/`, `note/`, `notification/`, `poll/` et `stock/`, décrits dans l'en-tête de leurs classes). |
| ↳ `security/` | Connexion Microsoft 365 (Entra ID, certificat, preuve PKCE), rôles, règles d'accès (`SecurityConfig` : l'**ordre des règles compte**), mode lecture seule, « vue comme » |
| ↳ `controller/`, `service/`, `model/`, `repository/`, `dto/` | Planning, événements, tâches, membres et présences : cœur de l'application |
| ↳ `admin/`, `todo/`, `cr/`, `message/`, `comment/`, `lock/` | Onglets Administratif, À faire, CR ; messages ; commentaires ; verrous d'édition |
| ↳ `adherent/`, `gym/`, `stock/`, `poll/`, `note/`, `chat/`, `mytasks/`, `notification/` | Adhérents, Gym, Stocks, Sondages, Notes, messagerie instantanée, « Mes tâches » et liens entre comptes et membres, notifications de l'application Android |
| ↳ `history/` | Historique des modifications et annulation |
| ↳ `safety/` | Sûreté : compteurs d'activité par compte, limites, alerte par e-mail aux administrateurs, refus des écritures d'une rubrique masquée |
| ↳ `mail/` | E-mails : récapitulatif, e-mail du bureau, rapport hebdomadaire (Microsoft Graph) |
| ↳ `sharepoint/` | Documents SharePoint (au nom de l'utilisateur connecté) ; `GraphFiles` : fichiers désignés par leur identifiant (galerie photos) |
| ↳ `photo/` | Galerie photos : index, commentaires, réactions, relecture ; stockage `PhotoStore` (SharePoint, ou mémoire pour les tests et le local) |
| ↳ `accounting/` | Comptabilité du bureau : comptes, natures, exercices d'une assemblée générale à l'autre, écritures, remises de chèques, comptabilités à part — chaque route dit laquelle elle vise, `?bookId=`, absent : la principale — (`AccountingService`), rattachements ajoutés et soldes suivis (`AccountingScopeService`), modes de paiement ajoutés (`AccountingModeService`), réunion d'une comptabilité à part avec la principale (`AccountingMergeService`), justificatifs (`AccountingReceiptService` ; stockage `ReceiptStore` : SharePoint au nom de l'application, ou mémoire pour les tests et le local), classeurs Excel d'un exercice et de toutes les comptabilités (`AccountingExportService`, présentation commune : `WorkbookLook`), règles de l'annulation par son auteur (`AccountingUndoRule`) |
| ↳ `favorite/` | Favoris personnels (étoile de huit types d'éléments) et lignes du bloc « Favoris » de l'Accueil : `/api/me/favorites`, table `favorites` |
| ↳ `crypto/` | Chiffrement des mots de passe (AES-GCM, clé dans Key Vault) |
| ↳ `setup/` | Premier démarrage sur une base : marqueur « déjà mise en service », retrait des données de démonstration d'une base neuve (`ORG_START_EMPTY=true`) |
| ↳ `settings/`, `backup/`, `config/` | Paramètres généraux, sauvegarde / restauration, configuration web |
| `backend/src/main/resources/db/migration/` | Migrations Flyway `V1`… : **ne jamais modifier une migration déjà déployée**, en ajouter une nouvelle (`V<n+1>__…sql`, `n` étant le numéro de la dernière migration du dossier) |
| `backend/src/main/resources/static/` | Frontend **compilé** : ne pas modifier à la main, il est régénéré (voir ci-dessous) |
| `frontend/src/app/` | Frontend Angular |
| ↳ `app.component.ts/.html` | Coquille de l'application : barre latérale, barre supérieure, page de la rubrique affichée, barre du bas et bouton flottant sur smartphone, emplacement des fenêtres, démarrage, chargement des données de l'écran affiché, bouton « retour » et glissements sur smartphone (voir l'en-tête du fichier) |
| ↳ `app.component.css`, `redesign.css` | Styles de **toute** l'application : composants d'origine, puis coquille et composants de la refonte (encapsulation désactivée : ils s'appliquent aussi aux composants des dossiers `tabs/`, `dialogs/`, `shell/`, `pages/`). Les couleurs (jetons, thème sombre) sont dans `frontend/src/styles.css` |
| ↳ `tabs/` | Le contenu des sous-rubriques : Planning en liste, chronologie et tableau (`planning-tab`, `planning-timeline`, `planning-board`), `upcoming-tab`, `todo-tab`, `members-tab` (Présences), `stocks-tab`, `cr-tab`, `admin-tab`, `notes-tab`, `polls-tab`, `photos-tab`, `events-tab`, `adherents-tab`, `gym-tab`, `accounting-tab` (Comptabilité, chargée à la demande), `history-tab`, plus la barre d'outils et les filtres du Planning (`planning-toolbar`, `task-filters`) et la case « Mes tâches » (`only-mine`) |
| ↳ `dialogs/` | Les fenêtres : fiche détaillée (`detail-dialog`), fiche d'un adhérent, nouvelle tâche / événement / entrée / membre / compte rendu, catégories de l'Administratif, « Mes tâches », message du bureau, Mon compte, À propos, comptes et membres, sondage (`poll-edit-dialog`), partage dans la messagerie (`chat-share-dialog`), galerie photos (`photo-viewer`, `photo-upload-dialog`, `photo-editor`, `photo-collage`) |
| ↳ `shell/` | Réglages affichés dans Administration et Paramètres (`settings-menu`, rubriques choisies par `[embed]`) et recherche globale (`command-palette`) |
| ↳ `pages/` | Accueil, Documents, Messagerie (`chat-page`), Messages, vues d'ensemble du bureau et de l'administration, équipe du bureau (`bureau-team`, Administration › Bureau) |
| ↳ `services/` | L'état partagé et la logique, un service par sujet (voir le tableau ci-dessous) ; `planning-api.service.ts` : tous les appels au backend (`/api/...`) |
| ↳ `components/` | Composants réutilisables : listes à choix multiple, dates, couleurs, commentaires, image du compte, documents SharePoint, e-mail du bureau, icônes, lignes à ordonner par leur poignée (`row-sort.directive.ts`) |
| ↳ `models/planning.models.ts` | Types des données échangées avec le backend |
| ↳ `utils/` | Fonctions simples réutilisables (dates, textes, fichiers, photos, CSV, accessibilité : `a11y.ts` ; glisser à pointeur — souris, doigt après un appui long — : `pointer-drag.ts` ; disposition et taille des blocs de l'Accueil : `home-layout.ts`) |
| `frontend/public/` | Fichiers servis tels quels : logo, icônes, manifeste de l'application installable, `sw.js`, `boot.js`, `installation.js` (vide : [Fichiers propres à l'installation](#fichiers-propres-à-linstallation)) |
| `infra/`, `scripts/azure/` | Infrastructure Azure (Bicep) et scripts de déploiement |
| `scripts/installation.sh` | Liste fermée des fichiers propres à l'installation, pose et retrait ([Fichiers propres à l'installation](#fichiers-propres-à-linstallation)) |

### Frontend : composants et services

Les composants affichent ; l'état et les appels au serveur sont dans des services Angular (`frontend/src/app/services/`),
injectés dans les composants sous un nom court utilisé directement dans les modèles HTML (ex. `state.isBureau`,
`tasks.filteredEventGroups`, `detail.openTaskDetail(task)`).

| Service (nom dans les modèles) | Rôle |
|---|---|
| `AppStateService` (`state`) | Utilisateur connecté et droits (`isAdmin`, `isBureau`, `canEditSeason`…), paramètres communs, onglet affiché, saisons, données de la saison (`dashboard`, relu par `loadDashboard()` après chaque modification), verrous d'édition (`lockedBy`), messages temporaires (`showToast`) et erreurs (`onWriteError` pour une écriture, `onReadError` pour une lecture) |
| `AppearanceService` (`appearance`) | Smartphone ou ordinateur (`isMobile`), thème clair / sombre / auto, densité, taille du texte |
| `NavService` (`nav`) | Rubriques et sous-rubriques (droits, rubriques masquées), adresse `#/rubrique/sous-rubrique` ; libellés choisis par les administrateurs, menu où chaque onglet est affiché (`nav.menu`, distinct de sa rubrique d'origine `nav.page`) ; `goTab()` ouvre l'écran d'un ancien identifiant d'onglet |
| `NotificationsService` (`notifications`) | Contenu de la cloche, calculé à partir des données chargées |
| `TasksService` (`tasks`) | Vues du Planning et À venir : filtres, listes affichées, nouvelle tâche, modifications directes |
| `EventsService`, `AdminAccountsService`, `MembersService`, `TodosService`, `AdherentsService`, `CrService`, `NotesService`, `StocksService`, `PollsService`, `GymService`, `PhotosService`, `ChangeHistoryService` | Un service par écran : Événements, Administratif, Présences, À faire, Adhérents, CR, Notes, Stocks, Sondages, Gym, Photos, Historique |
| `FavoritesService` (`favorites`) | Favoris personnels : étoiles (`has`, `toggle`, composant `<app-favorite-star>`) et lignes du bloc « Favoris » de l'Accueil (`pages/home-favorites`) |
| `AndroidNotificationsService`, `DeepLinkService` | Notifications de l'application Android (Paramètres › Notifications) ; liens directs `/?ouvrir=…` des e-mails et des notifications |
| ↳ `AdminAccountsService` (`admin`) : catégories | Sous-onglets de l'Administratif (`categories`, `selectedCategoryId` ; `sortedAdminAccounts` est déjà filtré par la catégorie affichée, flèches de la fiche comprises) et fenêtre « Catégories » du bureau (`AdminCategoriesDialogComponent`, posée dans l'onglet). API : `GET /api/admin-categories` (membres), `POST`, `PUT /{id}` (`name`, `displayOrder` = nouvelle position), `DELETE /{id}` (catégorie vide) : bureau ; côté serveur `admin/AdminCategoryService` |
| `AccountingService` (`acc`) | Comptabilité du bureau (`tabs/accounting-tab`, chargés ensemble à la demande : la coquille n'y fait pas référence) : écran d'un exercice de la comptabilité affichée (`bookId`, `selectBook` ; la principale, ou une comptabilité à part) renvoyé par chaque appel, filtres du Journal, fenêtres (écriture et justificatifs, comptes, natures, rattachements, modes de paiement, remise, exercice, comptabilités, réunion avec la principale, modification de plusieurs écritures), sélection de plusieurs écritures du Journal (`selecting`, `picked`), montants saisis à la française (`utils/french-amount.ts`), enregistrements un à un dans l'ordre demandé |
| `ChatService` (`chat`) | Messagerie instantanée : conversations, fil affiché, envoi, non lus, relève régulière (page `pages/chat-page.component`) |
| `MessagesService` (`messages`), `MyTasksService` (`myTasks`) | Messages du bureau (fenêtre à l'ouverture, message épinglé de l'Accueil, page Messages : `pages/messages-page`) ; « Mes tâches » |
| `WelcomeService` (`welcome`) | Message d'accueil de l'Accueil : texte (`state.org.welcome`) et mémoire de la vague des lettres (jouée une fois par ouverture ; titre `pages/home-welcome.component` : animation en CSS — montée, fondu bleuté ; simple fondu quand les animations sont réduites, `utils/motion.ts` —, lancée quand les fenêtres d'ouverture sont décidées — `myTasks.startupDecided` — et fermées ; place du texte réservée, texte complet pour les lecteurs d'écran) |
| `DetailService` (`detail`) | Fiche détaillée d'une ligne : copie modifiable, verrou d'édition, flèches ‹ › et glissement, enregistrement |

Les composants des onglets et des fenêtres sont posés **sur l'élément d'origine** grâce à un sélecteur d'attribut
(ex. `<section class="panel" app-planning-tab>`, `<div class="modal-backdrop" app-detail-dialog>`) : la structure HTML
reste la même, ce qui compte pour les styles et pour le bouton « retour » du téléphone (qui ferme le dernier
`.modal-backdrop` ouvert). Quelques événements des services (`dashboardApplied`, `seasonSelected`, `locksReleased`…)
évitent les dépendances circulaires : voir l'en-tête de `app-state.service.ts`.

### Ajouter une fonctionnalité (exemple : un nouveau champ sur une tâche)

1. **Base de données** : ajoutez une migration `backend/src/main/resources/db/migration/V<n+1>__ma_modif.sql` (numéro qui suit celui de la dernière migration du dossier).
2. **Backend** :
   - le champ dans l'entité (`model/`) et le DTO (`dto/`) ;
   - la logique dans le service ;
   - les droits dans `SecurityConfig` si c'est un nouvel endpoint ;
   - un test dans `backend/src/test/java/...`.
3. **Frontend** :
   - le champ dans `models/planning.models.ts` ;
   - l'appel dans `planning-api.service.ts` si besoin ;
   - l'affichage dans le modèle HTML du composant concerné (`tabs/…-tab.component.html` ou `dialogs/…-dialog.component.html`) ;
   - le code dans le service de l'onglet (`services/…service.ts`) ou dans le composant s'il ne concerne que l'affichage.
4. **Vérifier** :
   - `cd backend && mvn test` (tous les tests doivent passer) ;
   - `cd frontend && pnpm run build` ;
   - copiez le frontend compilé dans le backend :
     ```bash
     rm -rf backend/src/main/resources/static/*
     cp -r frontend/dist/gestion-association-frontend/browser/* backend/src/main/resources/static/ && cp frontend/dist/gestion-association-frontend/3rdpartylicenses.txt backend/src/main/resources/static/
     ```
   - essayez l'interface en local (voir « Essayer l'interface sans inscription Entra ID ») sur ordinateur et en vue smartphone (outils de développement du navigateur).
5. **Déployer** : `./scripts/azure/deploy.sh`, puis commitez le fichier `VERSION` mis à jour. Si l'environnement de développement est activé : `./scripts/azure/deploy.sh --dev`, essai, puis `./scripts/azure/deploy.sh --promote`. Une migration doit laisser fonctionner la version précédente (« Revenir à la version précédente »).

### Skills pour les assistants de programmation

Le dossier `.github/skills/` contient des « skills » (fichiers `SKILL.md`) lus par GitHub Copilot CLI et les assistants
compatibles : ils résument ce qu'il faut savoir avant de modifier ce dépôt. À tenir à jour quand une convention change.
Les consignes générales données à ces assistants sont dans [`.github/copilot-instructions.md`](.github/copilot-instructions.md) :
écrire en français, suivre le skill `app-fonctionnalite`, ne nommer aucune association dans un fichier suivi, ne jamais
lire un fichier secret (`.env`, `.env.azure`, `.config/`, `google-services.json`), ne jamais déployer, commiter en local
sans jamais pousser sur GitHub, reconstruire les APK quand une demande touche `android/`. Une association y ajoute les
siennes, sans rien modifier dans le dépôt, dans le fichier facultatif `.config/gestion-association/LISEZMOI.md`
(voir [Fichiers propres à l'installation](#fichiers-propres-à-linstallation)).

| Skill | Contenu |
|---|---|
| `app-fonctionnalite` | Déroulé d'une demande de bout en bout et règles impératives (migrations, secrets, déploiement) |
| `app-backend` | Migrations Flyway, règles d'accès, Historique, sauvegarde, notifications, réglages, tests |
| `app-frontend` | Navigation, coquille, fenêtres et retour du téléphone, styles, accessibilité, pièges connus |
| `app-verification-ui` | Serveur local isolé, scénario Puppeteer (modèle `verifier.mjs`), axe-core, codes de refus observés |
| `app-android` | Application Android : ce qu'elle attend de la page web, construction de l'APK |
| `app-securite` | Points à contrôler lors d'une revue de sécurité : droits, « Vue comme », contenus saisis, confidentialité, abus par un compte légitime |

### Règles à respecter

- **Droits** : toute route `/api/...` qui modifie des données doit être protégée dans `SecurityConfig` (ou vérifiée dans le service, comme l'Administratif pour le propriétaire d'une entrée). Le mode lecture seule (`ReadOnlyModeFilter`) bloque les modifications des non-administrateurs.
- **Migrations** : une migration existante ne se modifie jamais ; une nouvelle migration **ne fait qu'ajouter** (table, colonne facultative ou avec valeur par défaut, index), pour que la version précédente de l'application fonctionne encore sur la base migrée (« Revenir à la version précédente », règle des migrations). Ce qui retire, renomme ou transforme se fait en deux versions.
- **Aucune association dans les fichiers suivis** : ni nom, ni domaine, ni adresse, ni identifiant, ni donnée réelle, dans le code, les tests, la documentation ou un message de commit (exemples : `association.example`). Ce qui est propre à une installation est un réglage `ORG_…` ou un fichier ignoré par git (« Installer l'application pour votre association », « Où vit la configuration de votre association »).
- **Textes** : l'interface est en français. Les messages d'erreur renvoyés par le backend (`{"message": "..."}`) sont affichés tels quels.
- **Sécurité** :
  - jamais de `innerHTML` avec une donnée saisie par un utilisateur ;
  - jamais de script écrit directement dans `index.html` (bloqué par la CSP) ;
  - en SQL, toujours des paramètres `?`, jamais de concaténation de texte saisi.
- **Smartphone** : l'interface s'adapte sous 768 px de large (`@media (max-width: 768px)`). Dans `app.component.css` puis `redesign.css` (chargé en second), l'ordre des règles compte, car la dernière règle l'emporte ; ces deux fichiers s'appliquent à toute l'application (y compris `tabs/`, `dialogs/`, `shell/`). Les nouveaux styles s'ajoutent à la fin de `redesign.css`, avec les jetons de couleur de `styles.css`.

---

## Démarrage en local

### Avec Docker Compose (application + PostgreSQL)

Nécessite l'inscription Entra ID décrite plus bas, avec l'URI de redirection `http://localhost:8080/login/oauth2/code/azure`.

```bash
# Microsoft 365 de l'association : variables obligatoires (voir « Installer l'application pour votre association »)
export ORG_ENTRA_TENANT_ID="00000000-0000-0000-0000-000000000000" ORG_TENANT_DOMAIN="association.example"
export ORG_MEMBERS_GROUP="membres@association.example" ORG_BUREAU_GROUP="bureau@association.example"
export ORG_ADMINS="admin@association.example" ORG_MAIL_SENDER="contact@association.example"
export ORG_ENTRA_CLIENT_ID="<APP_ID>"
export ORG_ENTRA_CLIENT_CERTIFICATE="<clé privée + certificat PEM encodés en Base64>"   # cf. .env.azure
docker compose up --build
```
Ouvrez **http://localhost:8080** : la connexion Microsoft 365 se fait automatiquement. Au premier démarrage, Flyway crée le schéma et charge les données de démonstration.

### Tout tester en local avant de déployer (ordinateur et application Android)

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

### Essayer l'interface sans inscription Entra ID (développement uniquement)

Un lanceur placé dans les **sources de test** (`DevUiApplication`, jamais inclus dans l'application livrée) simule une session Microsoft 365 déjà ouverte, sur une base H2 en mémoire :

```bash
cd frontend && pnpm install && pnpm run build && cp -r dist/gestion-association-frontend/browser/* ../backend/src/main/resources/static/ && cp dist/gestion-association-frontend/3rdpartylicenses.txt ../backend/src/main/resources/static/
cd ../backend
mvn spring-boot:test-run -Dspring-boot.run.main-class=asso.gestion.DevUiApplication -Dspring-boot.run.profiles=test
```
Puis ouvrez **http://localhost:8080/dev-login?as=admin** (ou `as=bureau`, `as=membre`, `as=invite`).

### Tests automatisés

```bash
cd backend
mvn test                       # sur H2 en mémoire
ORG_TEST_DB_URL=jdbc:postgresql://localhost:5432/asso_test ORG_TEST_DB_USER=… ORG_TEST_DB_PASSWORD=… mvn test   # sur PostgreSQL
```

**Sur PostgreSQL** (la base de la production ; à faire avant une mise en production qui touche au SQL ou aux migrations) : la base désignée par `ORG_TEST_DB_URL` doit exister, le compte doit pouvoir y créer des schémas, et le serveur accepter une centaine de connexions (`max_connections`, 100 par défaut : jusqu'à neuf contextes de test restent ouverts en même temps, dix connexions chacun). Chaque contexte Spring de test y travaille dans **son propre schéma** `test_…`, créé vide puis supprimé à la fin (`TestDatabaseIsolation`), comme chaque contexte a sa propre base en mémoire sur H2 : le schéma `public` n'est ni lu ni modifié, et la suite se relance sans recréer la base. Créez cette base avec la collation de la production (`CREATE DATABASE asso_test TEMPLATE template0 ENCODING 'UTF8' LC_COLLATE 'en_US.utf8' LC_CTYPE 'en_US.utf8';`, comme `infra/resources.bicep`) : le tri des textes accentués et `LOWER(…)` en dépendent, et diffèrent de H2. Ne désignez jamais la base d'un environnement en service. La suite doit donner le même résultat que sur H2 (aucun échec) ; elle dure environ deux fois plus longtemps.

### Mettre à jour les bibliothèques du serveur

Les versions viennent de `spring-boot-starter-parent` (`backend/pom.xml`), sauf le pilote PostgreSQL, Apache POI et les bibliothèques Azure, écrits en dur ; les images de construction et d'exécution sont dans le `Dockerfile` (`maven:…-eclipse-temurin-25`, `eclipse-temurin:25-jre-alpine`). Après un changement de version :

```bash
mvn -f backend/pom.xml clean test                                              # suite complète (sans clean, rien n'est recompilé)
mvn -q -f backend/pom.xml dependency:list -DoutputFile=dependances.txt         # bibliothèques réellement livrées, indirectes comprises
```

puis interroger une base publique de failles sur cette liste (par exemple [OSV](https://osv.dev), API `https://api.osv.dev/v1/querybatch`, écosystème `Maven`) et mettre à jour `THIRD-PARTY-NOTICES.md`. Depuis Spring Boot 4, le JSON est écrit par Jackson 3, réglé pour garder le format d'avant (`spring.jackson.use-jackson2-defaults`, `config/JsonConfig`, `config/JsonValues`) : une montée de version se vérifie aussi en comparant les réponses de l'API et un fichier de sauvegarde avant et après, et en important dans la nouvelle version une sauvegarde faite par l'ancienne. La suite sur PostgreSQL (ci-dessus) et un essai de la connexion Microsoft sur l'environnement de développement précèdent la mise en production.

---

## Application Android (en parallèle du navigateur web)

Une application Android native (`android/`, paquet Kotlin `asso.gestion.app`) accompagne l'application web pour une installation directe par fichier **APK** (sans Google Play). Chaque association construit la sienne, à son nom et pour l'adresse de son serveur (exemples ci-dessous : `https://association.example`) :

- **Authentification Microsoft 365 (Entra ID)** intégrée avec conservation des cookies de session entre les ouvertures.
- **Ouverture directe des liens du mail récapitulatif** (`https://association.example/?ouvrir=presences`, `?ouvrir=a-venir`, etc.).
- **Dépôt et téléchargement de fichiers** : ajout de photos/vidéos et documents SharePoint, import/export CSV des adhérents, sauvegarde JSON et photo de profil.
- **Navigation adaptée au téléphone** : geste retour Android qui ferme d'abord les fenêtres modales (« Mes tâches à venir », fiches, menus) puis revient à l'écran précédent (à l'Accueil s'il n'y en a pas), sans quitter l'application, synchronisation automatique de la barre d'état avec le thème choisi (clair ou sombre) et écran hors-ligne avec bouton « Réessayer ».

- **Notifications** : nouvelle tâche attribuée, désignation comme responsable global d'un événement, nouveau sondage, tâche à faire dans les 7 jours, élément « À faire » dont on est responsable arrivé à échéance sans être fait (chaque matin, et à l'ouverture de l'application), nouveau message du bureau, nouveau commentaire sur une de ses tâches, nouveau compte rendu, nouveau message dans la messagerie (sans le texte du message), commentaire ou réaction sur une de ses photos (sans le texte du commentaire). Chaque notification propose « Me le rappeler demain » et « Ne plus me le rappeler ». Réglages dans Paramètres › Notifications (visible uniquement dans l'application) : autorisation Android, activation sur le téléphone, choix des types. L'application lit ses notifications auprès du serveur (`/api/device/notifications`) avec un jeton propre à l'appareil, enregistré à la connexion ; le serveur n'en conserve que l'empreinte. Ce jeton cesse d'être accepté dès que le compte est retiré par un administrateur (Comptes et membres), ou si l'application n'a pas été ouverte par une session connectée depuis 180 jours.
- **Tous les comptes ouverts sur le téléphone** : l'application reçoit les notifications de tous les comptes ouverts sur le téléphone (ceux du menu du compte), **quel que soit le compte affiché** : une personne qui utilise son compte personnel et un compte de l'association (administrateur, bureau…) n'a plus à revenir sur son profil pour être prévenue. La notification d'un compte qui n'est pas celui affiché se termine par « — compte de Prénom Nom » ; un même événement reçu par plusieurs comptes du téléphone (sondage, message du bureau, compte rendu) n'est affiché qu'une fois, et « Me le rappeler demain » ou « Ne plus me le rappeler » vaut alors pour ces comptes. Chaque compte garde ses propres types de notification ; « Désactiver » retire le téléphone pour tous ses comptes. « Se déconnecter » oublie les comptes du téléphone : seul le dernier compte affiché reçoit encore ses notifications. Un compte retiré par un administrateur ne reçoit plus rien ; les autres comptes du téléphone ne sont pas touchés. C'est le serveur qui relie l'appareil aux comptes mémorisés (`user_devices.switcher_hash`).
- **Notifications « push » immédiates** : dès qu'une notification est à afficher, le serveur envoie au téléphone un **signal de réveil sans contenu** par Firebase Cloud Messaging ; l'application vient alors chercher la notification auprès du serveur de l'association, même fermée ou téléphone en veille. Aucune donnée de l'association ne passe par Google. Sans Firebase configuré (ou sans services Google Play sur le téléphone), l'application interroge le serveur environ tous les quarts d'heure, ce qu'Android retarde souvent (économie de batterie). Sur certains téléphones (Xiaomi, Huawei, Oppo…), autorisez le « démarrage automatique » de l'application, et ne la « forcez » pas à s'arrêter, sinon Android bloque aussi le push.

### Activer les notifications push (une seule fois)

1. Dans la [console Firebase](https://console.firebase.google.com), **Ajouter un projet** (gratuit, Google Analytics inutile).
2. **Ajouter une application Android** avec pour nom de package l'identifiant de votre application (`ORG_ANDROID_APP_ID` ; `asso.gestion.app` sans réglage), puis télécharger **`google-services.json`** (les étapes suivantes de l'assistant Firebase sont à ignorer).
3. ⚙ **Paramètres du projet › Comptes de service › Générer une nouvelle clé privée** : un fichier JSON **secret** est téléchargé.
4. Enregistrer les deux fichiers, déployer, puis reconstruire l'APK :

```bash
./scripts/android/setup-push.sh ~/Téléchargements/google-services.json ~/Téléchargements/<projet>-firebase-adminsdk-xxxx.json
./scripts/azure/deploy.sh
./scripts/android/build-apk.sh https://association.example
```

`setup-push.sh` copie `google-services.json` dans le dossier du dépôt, `.config/gestion-association/` (ignoré par git ; `build-apk.sh` le lit là en premier, voir « Fichiers de configuration locaux » ci-dessous) et enregistre le compte de service dans la variable de déploiement `ORG_FCM_SERVICE_ACCOUNT` (secret de la Container App) ; supprimez ensuite le fichier de clé téléchargé. Paramètres › Notifications indique sur le téléphone si les notifications arrivent immédiatement.

### Générer l'APK installable

```bash
./scripts/android/build-apk.sh https://association.example      # l'adresse de votre application : obligatoire
```

Le script produit **`android/asso.apk`** (signé avec la clé de signature de votre application, toujours la même, afin que les futures mises à jour s'installent directement par-dessus la version précédente : voir « Fichiers de configuration locaux » ci-dessous) et télécharge automatiquement un JDK 21 et le SDK Android 37 s'ils ne sont pas déjà installés sur la machine (Gradle est celui du lanceur versionné, `android/gradlew`, qui le télécharge lui-même). Le dossier `android/` s'ouvre aussi directement dans **Android Studio**. `./scripts/android/build-apk.sh --dev` produit de même `android/asso-dev.apk` (« Asso dev », application de l'environnement de développement, installée à côté de celle de production). Un APK n'est jamais ajouté au dépôt (`.gitignore`).

**Fichiers de configuration locaux** — la clé de signature, son mot de passe et le projet Firebase ne sont jamais versionnés. Les scripts les cherchent **d'abord dans le dossier du dépôt, `.config/gestion-association/`** (le dossier `.config/` est ignoré par git et n'entre pas dans l'image Docker : `.dockerignore` ne laisse passer que `frontend/` et `backend/`), **sinon dans `~/.config/gestion-association/`** (et, juste avant lui, dans `$XDG_CONFIG_HOME/gestion-association/` si cette variable est définie et désigne un autre dossier : les deux sont lus), l'emplacement des versions précédentes — une installation existante n'a rien à déplacer. Le dossier du dépôt est le seul que voit un assistant de programmation dont le bac à sable se limite au dépôt : avec la clé à cet endroit, il peut construire l'APK signé.

| Fichier | Emplacements cherchés, dans l'ordre |
|---|---|
| `android-release.jks` et `android-release.pass` (clé de signature et son mot de passe, toujours pris **ensemble**, dans le même dossier) | 1. `ORG_KEYSTORE_FILE` et ses compagnes, si elles sont données ; 2. `.config/gestion-association/` du dépôt ; 3. `~/.config/gestion-association/` |
| `google-services.json` (projet Firebase des notifications push) | 1. `ORG_GOOGLE_SERVICES_FILE` ; 2. `.config/gestion-association/` du dépôt (où `setup-push.sh` le dépose) ; 3. `~/.config/gestion-association/` ; 4. `android/app/` |
| `android.env` (réglages de votre association : adresse, nom, identifiant… — facultatif, **aucun secret**) | 1. `ORG_ANDROID_ENV_FILE` (`/dev/null` : aucun) ; 2. `.config/gestion-association/` du dépôt ; 3. `~/.config/gestion-association/` |
| `android/` (l'**habillage** : dossier de ressources de votre association — `res/…`, icônes, logo, textes, et, facultatif, un fragment `AndroidManifest.xml` — facultatif) | 1. `ORG_ANDROID_BRANDING_DIR` ; 2. `.config/gestion-association/android/` du dépôt ; 3. `~/.config/gestion-association/android/` |

- **La clé existe à plusieurs endroits** : identiques (comparaison d'octets), celle du dépôt est prise ; **différentes, `build-apk.sh` s'arrête** avant de télécharger ou de compiler quoi que ce soit, car un APK signé d'une autre clé ne mettrait plus à jour l'application installée. Il s'arrête de même devant une clé sans son mot de passe, un mot de passe sans sa clé, ou un de ces dossiers illisible quand aucune clé n'est trouvée ailleurs : jamais de clé neuve par-dessus.
- **Une clé n'est créée que s'il n'y en a nulle part** (ni dans le dépôt, ni dans `~/.config`, ni dans `$XDG_CONFIG_HOME`), même si elle apparaît pendant la construction ; elle l'est dans `.config/gestion-association/` du dépôt (dossier réservé à l'utilisateur), et son mot de passe n'est ni affiché ni passé sur une ligne de commande.
- ⚠ **Gardez une sauvegarde de la clé et de son mot de passe hors du dossier du dépôt** (gestionnaire de mots de passe, support externe, ou une copie dans `~/.config/gestion-association/`). Sans autre copie, le dossier `.config/gestion-association/` du dépôt en contient la **seule** : un `git clean -fdx`, un nouveau clone ou la suppression du dossier du dépôt l'emporterait, et sans elle plus aucune mise à jour de l'application installée n'est possible (il faudrait la désinstaller de chaque téléphone).
- ⚠ **L'habillage a le pouvoir du code.** Tout ce que contient le dossier `android/` entre dans l'APK **signé** : ses ressources (`res/…`) l'emportent sur celles du dépôt, et son fragment `AndroidManifest.xml`, s'il en porte un, est **fusionné** dans le manifeste de l'application (autorisations, activités, alias…). Ce dossier est hors de git : rien ne le relit à votre place — relisez-le comme du code, et n'y posez rien qui vienne d'un tiers sans l'avoir lu. `build-apk.sh` annonce à chaque construction, avant de compiler, ce qu'il a retenu : « ▶ Habillage : <dossier> — N ressources, fragment de manifeste : oui / non », ou « ▶ Habillage : aucun (apparence générique du dépôt) ». **Lisez cette ligne** : un APK construit sans l'habillage attendu (dossier resté sur un autre poste, clone neuf) est bien signé et se pose par-dessus l'application installée, mais sous les icônes et les textes neutres. Un dossier **désigné** par `ORG_ANDROID_BRANDING_DIR` et absent, ou vide (ni fichier sous `res/`, ni fragment), arrête la construction avant tout téléchargement ; un dossier `android/` vide trouvé dans le dossier de configuration est signalé par un avertissement.
- Les outils téléchargés ne sont pas des fichiers de configuration et gardent leur emplacement ; pour les placer aussi dans le dossier du dépôt : `ORG_ANDROID_TOOLCHAIN` (JDK et SDK Android, par défaut `/tmp/gestion-association-android-toolchain`), `GRADLE_USER_HOME` (Gradle et ses dépendances, par défaut `~/.gradle`), `ORG_MVN` (Maven de `run-local.sh`, par défaut celui du `PATH` ou de `~/.maven/`). Test : `bash scripts/android/tests/emplacement-cle.sh` (faux outils, fausses clés, quelques secondes).

**Mise à jour sans désinstallation ni perte.** Un nouvel APK se pose par-dessus l'application installée, en gardant la session, les comptes mémorisés, les réglages et les notifications, si trois choses sont réunies :
- le **même identifiant** d'application (`ORG_ANDROID_APP_ID` : à choisir avant la première distribution, à ne plus changer ensuite) ;
- la **même clé de signature** : `android-release.jks` et son mot de passe `android-release.pass` (`.config/gestion-association/` du dépôt, sinon `~/.config/gestion-association/`) sont à sauvegarder précieusement, hors du dépôt — s'ils sont perdus, le script en crée d'autres et Android refuse la mise à jour (il faudrait désinstaller) ;
- un `versionCode` **supérieur** (`android/app/build.gradle.kts`, où se lit aussi le numéro de version ; +1 à chaque APK distribué).

`build-apk.sh` le vérifie lui-même quand l'APK précédent est encore à sa place (`android/asso.apk`, `android/asso-dev.apk`, ou ceux que nomme `ORG_APK_NAME`) : sa dernière ligne dit si le nouvel APK s'installera par-dessus, ou pourquoi Android le refuserait. Entre deux fichiers quelconques : `./scripts/android/verifier-mise-a-jour.sh <APK déjà distribué> <nouvel APK>` (lecture seule ; test : `bash scripts/android/tests/mise-a-jour.sh`).

**Ce que l'application annonce au site** : agent utilisateur `OrgAppAndroid/<version>`, pont JavaScript `OrgAndroid`, événements `org:resume` et `org:notifications`, en-tête `X-Org-Device` (jeton de l'appareil). Ces noms sont les mêmes pour toutes les associations ; l'APK et le serveur se mettent à jour séparément.

**Ne rien retaper : le fichier `android.env`.** Les réglages du tableau ci-dessous s'écrivent une fois pour toutes dans `.config/gestion-association/android.env` (dossier ignoré par git ; sinon `~/.config/gestion-association/android.env`), une ligne `ORG_<NOM>=<valeur>` par réglage :

```
# .config/gestion-association/android.env
ORG_APP_URL=https://association.example
ORG_SHORT_NAME=CNE
ORG_ANDROID_APP_ID=org.exemple.cne
ORG_APK_NAME=cne
```

`./scripts/android/build-apk.sh` se lance alors **sans argument** ; `test-local.sh` et `setup-push.sh` lisent le même fichier.
- Le fichier est **lu comme des données, jamais exécuté** : seules comptent les lignes `ORG_<NOM>=<valeur>` (les guillemets ou apostrophes qui entourent la valeur sont retirés ; `#` en début de ligne : commentaire, pas de commentaire en fin de ligne). **Toute autre ligne arrête le script** avant toute construction — `export ORG_…=`, des espaces autour de `=`, un nom en minuscules — en nommant le fichier et le numéro de la ligne : un réglage perdu en silence ferait construire une autre application que celle déjà distribuée.
- **Une variable du terminal l'emporte** sur le fichier, même vide. Le script nomme le fichier lu et les variables reprises, **jamais leur valeur**.
- **Aucun secret** dans ce fichier : ni le mot de passe de la clé (il reste dans `android-release.pass`), ni une clé.
- `--dev` ne prend pas son adresse dans `ORG_APP_URL` : elle se donne en argument, ou se lit dans `DEV_WEB_URI` (`.env.azure`).
- **`ORG_APK_OUT` ne s'écrit pas dans ce fichier** : il y vaudrait pour toutes les variantes, et `build-apk.sh --dev` écrirait son APK par-dessus celui de production (et l'inverse). Pour nommer les fichiers produits, c'est `ORG_APK_NAME` ; `ORG_APK_OUT` se donne dans le terminal, pour une construction.
- `ORG_ANDROID_ENV_FILE=<fichier>` désigne un autre fichier (introuvable : le script s'arrête) ; `ORG_ANDROID_ENV_FILE=/dev/null` : aucun fichier n'est lu. Test : `bash scripts/android/tests/reglages-locaux.sh` (faux outils, quelques secondes).

**Réglages de la construction** — variables du terminal, ou lignes du fichier `android.env`, lues par `build-apk.sh` et `test-local.sh` :

| Variable | Sans réglage | Effet |
|---|---|---|
| `ORG_APP_URL` (ou l'adresse en argument) | *(obligatoire)* | Adresse du serveur ; son hôte est celui des liens que l'application propose d'ouvrir (liens des e-mails) |
| `ORG_SHORT_NAME` | Asso | Nom affiché sous l'icône (« Asso dev », « Asso local » pour les variantes), 30 caractères au plus |
| `ORG_ANDROID_APP_ID` | `asso.gestion.app` | Identifiant de l'application (`.dev` et `.local` ajoutés pour les variantes). **Choisissez le vôtre** avant de distribuer l'application (un nom de domaine inversé qui vous appartient, ex. `org.exemple.cne`) : deux applications de même identifiant mais de clés différentes ne peuvent pas être installées sur un même téléphone. Un autre identifiant = une **autre** application, installée à côté, sans la session ni les réglages de la première ; le projet Firebase (push) doit le déclarer |
| `ORG_KEYSTORE_FILE`, `ORG_KEYSTORE_PASSWORD`, `ORG_KEY_ALIAS`, `ORG_KEY_PASSWORD` | clé de `.config/gestion-association/` dans le dépôt, sinon de `~/.config/gestion-association/` ; créée dans le dépôt s'il n'y en a nulle part | Clé de signature fournie (prioritaire : les deux dossiers ne sont alors pas consultés) |
| `ORG_KEY_ALIAS` (seule) | `gestionassociation` | Alias de la clé du dossier de configuration : à régler quand la clé a été créée sous un autre alias (sans quoi la signature échoue) |
| `ORG_GOOGLE_SERVICES_FILE` | `google-services.json` de `.config/gestion-association/` dans le dépôt, sinon de `~/.config/gestion-association/`, sinon d'`android/app/` | Projet Firebase des notifications push |
| `ORG_ANDROID_PREFS_NAME`, `ORG_ANDROID_CHANNEL_ID` | `org_notifications`, `org_rappels` | Fichier de préférences et canal de notification : à ne régler que pour reprendre ceux d'une application **déjà distribuée** sous d'autres noms (ses réglages et ses notifications sont alors conservés) |
| `ORG_ANDROID_BRANDING_DIR` | `.config/gestion-association/android/` du dépôt s'il existe, sinon `~/.config/gestion-association/android/` ; sinon les icônes et les textes du dépôt | Habillage : dossier de ressources de votre association (`res/…` : icônes, logo, textes ; et, facultatif, un fragment `AndroidManifest.xml`, fusionné dans celui de l'application), hors des fichiers suivis par git — il a le pouvoir du code, à relire comme tel (ci-dessus). Un chemin relatif part de la racine du dépôt (Gradle n'accepte qu'un chemin absolu). Désigné par cette variable et absent ou vide : la construction s'arrête. Le script annonce toujours « ▶ Habillage : … » |
| `ORG_APK_NAME` | `asso` | Nom des fichiers produits : `android/<nom>.apk`, `<nom>-dev.apk`, `<nom>-local.apk` (lettres sans accent, chiffres, `.`, `_`, `-` ; un chemin est refusé). `ORG_APK_OUT` l'emporte |
| `ORG_APK_OUT`, `ORG_START_PATH`, `ORG_ANDROID_TOOLCHAIN` | `android/asso.apk` (`asso-dev.apk` avec `--dev`), `/?source=android`, `/tmp/gestion-association-android-toolchain` | Fichier produit (**dans le terminal seulement, jamais dans `android.env`** : il y vaudrait aussi pour `--dev`, dont l'APK écraserait celui de production), page de départ (commence par `/`, sinon la construction s'arrête), dossier de la chaîne d'outils (JDK, SDK Android, cache de construction) |

Avec Android Studio ou `./gradlew` directement : l'adresse, le sigle, l'identifiant et la page de départ sont des propriétés Gradle du même nom (`-PORG_APP_URL=…`), la variante se donne par `-PORG_VARIANT` (`prod`, `local` ou `dev`) et le projet Firebase par `-PORG_GOOGLE_SERVICES` (et non `…_FILE`). La clé de signature ne se lit que dans les variables d'environnement : sans elles, `assembleRelease` signe avec la clé de débogage, et un APK ainsi distribué ne pourrait plus être mis à jour par un APK signé avec la vraie clé.

Exemple : `ORG_SHORT_NAME=CNE ORG_ANDROID_APP_ID=org.exemple.cne ./scripts/android/build-apk.sh https://planning.cne.example`. Les icônes du dépôt (`android/app/src/main/res/`) sont neutres et le restent : celles de votre association se rangent **hors des fichiers suivis**, dans le dossier de ressources `.config/gestion-association/android/` (ou celui que désigne `ORG_ANDROID_BRANDING_DIR`, donné à Gradle en chemin absolu), aux mêmes noms et dimensions — `res/mipmap-mdpi`, `-hdpi`, `-xhdpi`, `-xxhdpi`, `-xxxhdpi` / `ic_launcher.png` et `ic_launcher_round.png` (48, 72, 96, 144, 192 px, carrés), `ic_launcher_foreground.png` (108, 162, 216, 324, 432 px) ; `res/drawable/logo.png` (écran « Connexion impossible »). Les ressources de ce dossier l'emportent sur celles du dépôt à la construction ; sans lui, l'APK porte les icônes neutres. `./scripts/android/icones.sh <logo.png | logo.svg> [dossier]` produit toutes ces images à partir d'un logo sur fond transparent et les écrit **dans le dossier de ressources** — celui donné en second argument, sinon celui que désigne `ORG_ANDROID_BRANDING_DIR` (terminal ou `android.env`), sinon `.config/gestion-association/android/` du dépôt, créé au besoin —, jamais dans `android/app/src/main/res/` : un dossier qui porte des fichiers suivis par git est refusé, sans rien écrire (test : `bash scripts/android/tests/icones.sh`, faux ImageMagick, quelques secondes). Vérifier les réglages : `bash scripts/android/tests/reglages.sh` (vrai Gradle, quelques minutes : les réglages retenus, puis un APK de débogage compilé avec un faux dossier de ressources, et sans lui ; l'adresse obligatoire : `bash scripts/android/tests/adresse.sh`) ; tests des noms du protocole : `cd android && ./gradlew testDebugUnitTest -PORG_APP_URL=https://association.example` (toute commande Gradle demande l'adresse du serveur).

---

## Installer l'application pour votre association

Gestion Association n'appartient à aucune association en particulier. Sans aucun réglage, elle s'appelle « Asso » (« Mon association »), porte un logo neutre et s'ouvre sur des données de démonstration fictives. Chaque association qui l'installe lui donne son nom, la relie à son Microsoft 365 et, si elle le souhaite, y met son logo. Les réglages sont des variables d'environnement `ORG_…` (dans `.env.azure` pour un déploiement sur Azure : voir [Variables d'environnement de déploiement](#variables-denvironnement-de-déploiement)).

**Où vit la configuration de votre association.** Rien de ce qui lui est propre ne s'écrit dans un fichier suivi par git : le dépôt reste celui de tout le monde et se met à jour (`git pull`) sans conflit — seule exception : `VERSION`, que `deploy.sh` augmente à chaque mise en production et qui se commite ; si `git pull` bute sur ce fichier, gardez le vôtre. Tout tient en deux endroits de la racine du dépôt, ignorés par git (`.gitignore`) et tenus hors du contexte de construction de l'image Docker (`.dockerignore` : seuls les fichiers de `installation/`, vérifiés un à un, sont joints à l'image, par `deploy.sh`) :

| Emplacement | Contenu | Décrit dans |
|---|---|---|
| `.env.azure` | Réglages de déploiement (`ORG_…`, `AZURE_…`), dont des secrets ; `deploy.sh` y écrit aussi ce que le provisionnement a créé | [Variables d'environnement de déploiement](#variables-denvironnement-de-déploiement) |
| `.config/gestion-association/installation/` | Images par défaut, script du navigateur, reprise d'une base existante : joints à l'image par `deploy.sh` | [Fichiers propres à l'installation](#fichiers-propres-à-linstallation) |
| `.config/gestion-association/android/`, `.config/gestion-association/android.env` | Habillage (icônes, logo, textes et, facultatif, fragment de manifeste : il entre dans l'APK signé, à relire comme du code) et réglages de construction de l'application Android — aucun secret | [Générer l'APK installable](#générer-lapk-installable) |
| `.config/gestion-association/android-release.jks`, `android-release.pass`, `google-services.json` | Clé de signature de l'APK, son mot de passe, projet Firebase (secrets) | [Générer l'APK installable](#générer-lapk-installable), « Fichiers de configuration locaux » |
| `.config/gestion-association/LISEZMOI.md` *(facultatif)* | Vos consignes pour les assistants de programmation — aucun secret | [Fichiers propres à l'installation](#fichiers-propres-à-linstallation) |

Ces fichiers n'existent que sur le poste de la personne qui déploie : **gardez-en une copie hors du dossier du dépôt** (un `git clean -fdx`, un nouveau clone ou la suppression du dossier les emporte). Une installation ainsi réglée **se déploie par `scripts/azure/deploy.sh` seul** : lui seul contrôle ces réglages avant tout appel à Azure, refuse ce qui créerait une seconde installation à côté de la première et joint à l'image les fichiers propres à l'installation.

**1. Identité** :

| Variable | Sans réglage | Où elle apparaît |
|---|---|---|
| `ORG_NAME` | Mon association | Menu latéral, « À propos », en-tête et pied des e-mails, nom de l'application installée |
| `ORG_SHORT_NAME` | Asso | Titre de l'onglet, objet des e-mails (« [<sigle> Sondage] … »), boutons des e-mails, nom des archives de photos |
| `ORG_APP_NAME` | le sigle | « À propos », pages « Accès refusé » et « Connexion impossible », alertes de sûreté |
| `ORG_SINCE` | *(vide)* | Année de création dans « À propos » ; vide = non affichée |
| `ORG_WELCOME` | « <nom complet>. Bienvenue ! » | Texte d'accueil de la page d'accueil |

Ces cinq valeurs, et le logo, se règlent aussi **dans l'application**, sans redéploiement : Administration › Identité, bloc « Identité de l'association » (administrateurs). Le réglage d'un administrateur passe avant la configuration ; un champ qu'il laisse vide reprend la configuration.

La boîte d'envoi (`ORG_MAIL_SENDER`) et le domaine des comptes (`ORG_TENANT_DOMAIN`) sont repris dans les textes qui les citent. Pour un essai en local, sans Microsoft 365 : `ORG_NAME="Club nautique de l'Étang" ORG_SHORT_NAME=CNE ./scripts/dev/run-local.sh`.

**2. Microsoft 365 : les variables obligatoires.** Elles sont propres à chaque installation et n'ont **aucune valeur par défaut** : le déploiement s'arrête, avant tout appel à Azure, en nommant celle qui manque.

| Variable | Exemple | Rôle |
|---|---|---|
| `ORG_ENTRA_TENANT_ID` | `00000000-0000-0000-0000-000000000000` | Identifiant (GUID) du tenant Microsoft 365 de l'association |
| `ORG_TENANT_DOMAIN` | `association.example` | Domaine des comptes (connexion directe, sans écran de choix) |
| `ORG_MEMBERS_GROUP` | `membres@association.example` | Groupe Microsoft 365 des membres : il donne accès à l'application |
| `ORG_BUREAU_GROUP` | `bureau@association.example` | Groupe du bureau |
| `ORG_ADMINS` | `admin@association.example` | Administrateurs de l'application : identifiants de connexion ou adresses de groupe, séparés par des virgules |
| `ORG_MAIL_SENDER` | `contact@association.example` | Boîte d'envoi des e-mails (une boîte partagée suffit) |
| `ORG_SHAREPOINT_SITE` *(facultative)* | `association.sharepoint.example` | Site SharePoint des documents ; vide = pas de documents, de galerie photos ni de sauvegarde quotidienne, et pas de lien « SharePoint » dans le menu Microsoft |

Pour Azure : copiez `.env.azure.example` en `.env.azure`, réglez `AZURE_ENV_NAME` et ces variables, puis `ORG_APP_URL` (adresse publique, pour les liens des e-mails) ; laissez `ORG_ENTRA_CLIENT_ID` et `ORG_ENTRA_CLIENT_CERTIFICATE` vides, `deploy.sh` les remplit. La suite est décrite dans [Déploiement sur Microsoft Azure](#déploiement-sur-microsoft-azure).

**3. Logo.** Le logo fourni est neutre. Un administrateur met celui de l'association dans Administration › Identité, sans rien reconstruire : il vaut alors pour le menu, l'onglet du navigateur, les e-mails et l'application installée. Pour changer les images par défaut elles-mêmes, remplacez ces fichiers, aux mêmes noms et dimensions, avant de construire l'interface (`pnpm --dir frontend run build`, puis copie dans le backend) :

| Fichier (`frontend/public/`) | Usage |
|---|---|
| `logo.png` | Menu latéral, barre du haut sur smartphone, en-tête des e-mails |
| `favicon.png` | Onglet du navigateur |
| `icons/icon-192.png`, `icon-512.png`, `icon-maskable-192.png`, `icon-maskable-512.png`, `apple-touch-icon.png` (carrés de 192, 512, 192, 512 et 180 px) | Application installée, page hors connexion |

`python3 scripts/icons/make-pwa-icons.py [logo]` produit les icônes à partir d'un logo en haute définition. Pour garder ces images hors du dépôt (elles sont alors jointes à l'image au déploiement, sans modifier `frontend/public/`) : voir [Fichiers propres à l'installation](#fichiers-propres-à-linstallation).

**4. Données de départ.** Une base neuve reçoit des **données de démonstration fictives** (une saison, des activités et leurs tâches, des membres, des notes, des entrées de l'Administratif, des articles de stock), chargées par les premières migrations : elles servent à découvrir l'application et ne décrivent aucune association réelle.

**Démarrer sur une application vide** : posez `ORG_START_EMPTY=true` **avant le tout premier démarrage** sur une base neuve. Au lieu des données de démonstration, l'association trouve une application vide : la saison en cours (1er août → 31 juillet), sans activité, tâche, membre, note, entrée de l'Administratif ni article de stock. Restent le paramétrage (les quatre catégories de l'onglet Administratif, les seuils de présence, le fil commun de la messagerie) et tous les réglages par défaut. Le journal de l'application le confirme en une ligne.

Cette variable **ne peut pas vider une base en service**. Le retrait n'a lieu qu'une fois, et seulement si la base est exactement dans l'état où les migrations la laissent : aucun compte n'a jamais ouvert l'application, l'Historique est vide, chaque table de données de démonstration contient exactement ses lignes d'origine (nombre et contenu) et toutes les autres tables sont vides. Sinon rien n'est supprimé et le journal dit pourquoi (« `ORG_START_EMPTY=true` ignoré, aucune donnée n'a été supprimée : cette base n'est pas neuve (…) »). De plus, chaque base est marquée « déjà mise en service » à son premier démarrage, avec ou sans la variable : la poser plus tard — par erreur sur la production, par exemple — est sans effet. Si le retrait échoue en cours de route, tout est annulé et l'application refuse de démarrer plutôt que de montrer des données de démonstration ; il est retenté au démarrage suivant. Une fois l'application ouverte, la variable ne sert plus et peut être retirée. Importer une sauvegarde reste possible ensuite. Code : `backend/…/setup/` (`FirstStart`, `MigrationData`) ; une migration qui insère ou modifie des lignes se reporte dans `MigrationData` (le test `FirstStartTests` échoue sinon et affiche les valeurs attendues).

**5. Rubriques.** L'application est livrée avec toutes ses rubriques, dont certaines viennent d'activités particulières : la **Gym** (participants et séances) et les seuils de présence « FDF ». La **Comptabilité**, elle, est réservée aux administrateurs à l'installation : l'un d'eux l'ouvre au bureau en affichant son onglet dans Administration › Accès et affichage (« Menus et onglets »). Une rubrique inutile se **masque**, et chaque menu ou onglet se **renomme** ou se range ailleurs, dans Administration › Accès et affichage ; les seuils se règlent dans Administration › Saison et seuils.

**6. Application Android** (facultative) : son nom, son identifiant et l'adresse du serveur se règlent à la construction (`ORG_SHORT_NAME`, `ORG_ANDROID_APP_ID`, `ORG_APP_URL` — une fois pour toutes dans `.config/gestion-association/android.env`), ses icônes se rangent dans `.config/gestion-association/android/` : voir [Générer l'APK installable](#générer-lapk-installable).

**7. Version modifiée.** Qui met en service une version modifiée du code indique l'adresse de ses sources dans `ORG_SOURCE_URL` : voir [Licence](#licence). Le lien « Code source » de la fenêtre « À propos » se masque avec `ORG_SOURCE_LINK=false`, aux conditions dites dans la même section.

## Fichiers propres à l'installation

Ce qu'une association fournit **en plus des réglages `ORG_…`** — ses images, un script du navigateur et, pour une base créée par une autre édition de l'application, de quoi la reprendre — se range dans un dossier **ignoré par git**, sans rien modifier dans le dépôt : `.config/gestion-association/installation/`, à la racine du dépôt (autre chemin : variable d'environnement `ORG_INSTALLATION_DIR`). Il est rangé comme les ressources de l'application (`backend/src/main/resources/`). Sans ce dossier, ou s'il est vide, rien ne change : l'application construite est celle du dépôt.

La liste des fichiers admis est **fermée** (elle est portée par le seul `scripts/installation.sh`) :

| Fichier du dossier | Rôle |
|---|---|
| `static/logo.png`, `static/favicon.png` | Logo et icône de l'onglet par défaut, à la place des images neutres |
| `static/icons/icon-192.png`, `icon-512.png`, `icon-maskable-192.png`, `icon-maskable-512.png`, `apple-touch-icon.png` | Icônes de l'application installée |
| `static/banniere.png` | Bannière de l'en-tête des e-mails |
| `static/installation.js` | Script exécuté par le navigateur **avant** l'application, à la place du fichier vide du dépôt (`frontend/public/installation.js`) — par exemple pour reprendre des réglages que le navigateur gardait sous d'anciens noms. Servi par l'application elle-même (`Content-Security-Policy` : `script-src 'self'`) |
| `db/migration/V<n>__<nom>.sql` | Texte d'origine d'une migration **du dépôt, de même nom** : pour une base où cette migration a déjà été appliquée sous un autre texte (Flyway en compare la somme de contrôle). On ne peut que remplacer le texte d'une migration existante, jamais en ajouter une |
| `db/installation/postgresql/` ou `db/installation/h2/` : `afterMigrate.sql`, `beforeMigrate.sql`, `beforeValidate.sql` | Rappels Flyway propres à la base de l'installation, par type de base : second emplacement de Flyway (`spring.flyway.locations: classpath:db/migration,classpath:db/installation/{vendor}`). Un rappel écrit pour PostgreSQL n'est jamais lu par une base H2 |

Tout autre fichier (une page, un script de l'application, `application.yml`, une classe, une migration nouvelle, un rappel ailleurs que dans `db/installation/<postgresql|h2>/`), un lien symbolique, un `.png` qui n'est pas une image PNG : **refus** — rien n'est posé, rien n'est construit. Les images se règlent d'abord dans l'application (Administration › Identité) ; ce dossier sert à changer celles **par défaut** sans toucher à `frontend/public/`.

```bash
scripts/installation.sh verifier        # liste (noms seulement) ce qui serait joint ; code 1 et nom du fichier au premier refus
```

`backend/src/installation/` est un dossier de passage, vidé à chaque construction (et par les tests des scripts) : n'y rangez rien — `ORG_INSTALLATION_DIR` ne peut désigner ni ce dossier ni un dossier dedans. Si `ORG_INSTALLATION_DIR` désigne un chemin qui n'existe pas (faute de frappe) ou si un fichier est refusé, `deploy.sh` s'arrête avant tout appel à Azure. Rien, en revanche, ne vérifie après la construction que l'image contient ces fichiers : voir « À vérifier après chaque déploiement », plus bas.

**Quand ces fichiers sont pris :**

- **Image déployée sur Azure** — `scripts/azure/deploy.sh` et `deploy.sh --dev`, à chaque construction : ils sont posés dans `backend/src/installation/` (ignoré par git, envoyé avec le contexte de construction) le temps d'`az acr build`, puis retirés, que la construction réussisse, échoue ou soit interrompue ; un reste d'un arrêt brutal est écarté à la construction suivante. Ce dossier est unique : **un seul déploiement à la fois** construit depuis un même dépôt. `deploy.sh` le réserve par un verrou (`backend/src/installation.verrou/`, ignoré par git, qui porte le numéro de son processus et, sous Linux, son espace de processus) ; un second `deploy.sh` lancé pendant ce temps s'arrête sans rien construire (« Un autre déploiement est en cours »). Le verrou resté d'un déploiement arrêté brutalement est repris au suivant, avec un message. Le `Dockerfile` les recopie par-dessus les ressources, **dans l'image seulement**. `--promote` et `--dev --from-prod` ne construisent rien : l'image garde ce qu'elle contient. Aucun fichier suivi par git n'est jamais modifié sur le poste, et `.config/` n'entre pas dans le contexte de construction (`.dockerignore`).

  **Pendant un déploiement, ne lancez pas les tests des scripts (`scripts/azure/tests/`) dans ce dépôt** — ni vous, ni un assistant de programmation : ils lancent le vrai `deploy.sh` devant un faux `az`, vident ce dossier, et l'image partirait sans ces fichiers, sans erreur. Deux garde-fous existent, qui ne dispensent pas de cette règle :

  - tant que le verrou est tenu, ces tests **refusent de se lancer** — y compris depuis un autre espace de processus (bac à sable d'un assistant, conteneur), où le numéro du processus ne peut pas être vérifié : ils s'en tiennent alors à l'espace de processus inscrit dans le verrou, et donnent la commande qui le supprime s'il est resté d'un déploiement arrêté. Hors Linux, le verrou ne porte pas cet espace : des tests lancés d'un conteneur ne le voient pas ;
  - le verrou n'est pris qu'au moment de construire (en production, après le provisionnement) : des tests lancés **avant**, d'un autre espace de processus, ne l'ont pas vu. `deploy.sh` contrôle donc le dossier deux fois. Juste avant d'envoyer les fichiers, il les **recompte**, et s'arrête sans rien construire s'il n'en retrouve pas le nombre (« Le nombre de fichiers propres à l'installation a changé pendant le déploiement (N attendus, M présents) »). Un retrait qui tombe ensuite, pendant qu'`az acr build` lit les fichiers, ne se voit pas sur le moment : au retour de la construction, `deploy.sh` les recompte de nouveau et vérifie que le verrou est resté le sien ; sinon il s'arrête **sans déployer** l'image construite (« Un autre programme a repris ou retiré le verrou des fichiers propres à l'installation, ou leur nombre a changé, pendant la construction de l'image »). Dans les deux cas, relancez-le, sans rien d'autre en cours dans le dépôt. Ces contrôles comptent les fichiers du dossier : ils n'en comparent pas le contenu et ne regardent pas l'image — d'où la règle, et le contrôle « À vérifier après chaque déploiement », plus bas.
- **Seul `deploy.sh` joint ces fichiers.** Une image construite autrement (`docker compose build`, `azd`) est celle du dépôt, sans eux, **sans aucun message à la construction** — de même celle que `deploy.sh` aurait construite pendant qu'un autre programme vidait le dossier de passage : s'il en manque au recompte, avant ou après la construction, il s'en aperçoit et ne la déploie pas. Ce que devient une image sans ces fichiers dépend de l'installation et de la base (essayé sur PostgreSQL) :

  - l'installation fournit le texte d'origine de migrations, et la base existe déjà : l'application **refuse de démarrer**, en quelques secondes (journal : `Migration checksum mismatch for migration version …`, puis `Validate failed`). La base n'est pas touchée, et relancer le même déploiement par `deploy.sh`, seul, suffit. Non essayé sur Azure, mais c'est ce que disent les scripts : `deploy.sh` finit alors sur « L'application ne répond pas encore » au lieu d'« Application en ligne », et la révision précédente continue de servir ;
  - la même installation sur une base **neuve** : l'application démarre et crée la base avec le texte du dépôt ; l'image complète refusera ensuite d'y démarrer (même message) : base à recréer ;
  - seuls les rappels manquent, ou l'installation ne fournit que des rappels et des images : l'application **démarre sans rien dire** (`/actuator/health` : `UP`) et les rappels ne sont pas joués. Sur une base où ils l'ont déjà été, rien ne se voit ; sur une base où ils ne l'ont jamais été, l'application peut répondre « erreur 500 » à tous dès l'ouverture. Les images sont celles du dépôt ; le nom, lui, vient des réglages `ORG_…` et ne change pas.

  Une installation qui fournit de tels fichiers se déploie donc par `deploy.sh`. Pour essayer l'image complète avec Docker Compose :

  ```bash
  scripts/installation.sh poser backend/src/installation      # vide ce dossier, puis y pose les fichiers (code 3 : rien à poser)
  docker compose build
  scripts/installation.sh retirer backend/src/installation
  ```

- **Démarrage local** (`scripts/dev/run-local.sh`, donc aussi l'APK de test local) : les fichiers de `static/` seulement, posés dans `backend/target/installation/` (ignoré par git) et placés en tête du chemin des classes du serveur. Les fichiers de `db/` ne sont jamais pris en local : ils sont écrits pour la base de l'installation, pas pour la base H2 locale.
- **Tests automatisés** (`mvn test`) : ils ne voient aucun de ces fichiers.

**À vérifier après chaque déploiement** d'une installation qui fournit de tels fichiers. La ligne « Fichiers propres à l'installation joints à l'image : N » de `deploy.sh` dit ce qui était posé à l'instant d'envoyer, pas ce que l'image contient. C'est le journal du **démarrage** de la nouvelle révision qui le montre. Il porte, dans l'ordre : `Successfully validated <n> migrations`, puis — si l'installation fournit le rappel `afterMigrate.sql` — `Executing SQL callback: afterMigrate`, puis `Started GestionAssociationApplication`. Essayé sur PostgreSQL, hors Azure, et pour ce seul rappel : `beforeValidate.sql` et `beforeMigrate.sql` s'annoncent probablement de la même façon, à leur nom, plus haut dans le journal. Dans l'essai, les deux premières lignes étaient plus de vingt lignes au-dessus de `Started` : demandez donc le journal largement, pendant que `deploy.sh` attend la nouvelle révision ou juste après « Application en ligne » (`<AZURE_CONTAINER_APP_DEV_NAME>` pour le dev) :

```bash
az containerapp logs show -n <AZURE_CONTAINER_APP_NAME> -g <AZURE_RESOURCE_GROUP> --tail 300 --format text
```

Cette commande n'a pas été essayée sur Azure. D'après sa documentation, elle rend les dernières lignes de la dernière révision, 300 au plus — et 20 seulement sans `--tail`, trop peu pour y trouver ces lignes ; plus tard, quand l'application a écrit davantage, cherchez-les dans Log Analytics. Si, sur le journal complet du démarrage, l'une de ces lignes manque, l'image est probablement partie sans ces fichiers : relancez le déploiement, sans rien d'autre en cours dans le dépôt. Et l'écran montre le logo de l'installation, si elle en fournit un. Que l'application réponde, ou le nom qu'elle affiche (il vient des réglages `ORG_…`), ne prouve rien.

**Piège à connaître.** Dans un jar, Flyway ne voit un emplacement `classpath:` que si le **dossier** y figure : un fichier ajouté après coup à un jar déjà construit n'est pas lu, sans aucun message. Ces fichiers sont donc posés **avant** `mvn package` (c'est ce que fait la ligne `RUN` du `Dockerfile`), jamais dans le jar fini.

Vérifié sans aucun appel à Azure par `bash scripts/azure/tests/installation.sh` (faux `az` ; pas pendant qu'un déploiement tourne dans ce dépôt).

**Consignes locales pour les assistants de programmation (facultatif).** À côté de ce dossier, `.config/gestion-association/LISEZMOI.md` — ignoré par git lui aussi — est un texte libre où une association écrit ce qu'un assistant de programmation doit savoir de **son** installation : par exemple qu'un environnement de développement existe, quels APK reconstruire, ce qui se vérifie avant de lui rendre la main. Il peut aussi porter **l'identité des commits du projet** (le nom et l'adresse à passer à `git -c user.name=… -c user.email=… commit`) : les assistants commitent sous elle — à défaut sous celle de la configuration locale du dépôt (`git config --local user.name`, `git config --local user.email`) —, jamais sous celle d'une personne ni sous celle de leur environnement, et ne commitent pas si aucune des deux n'existe. [`.github/copilot-instructions.md`](.github/copilot-instructions.md) demande aux assistants de le lire en premier s'il existe ; c'est le **seul** fichier de `.config/` qu'ils ont le droit de lire : n'y mettez **aucun secret** (ni mot de passe, ni clé, ni contenu de `.env.azure`). Ses consignes s'ajoutent à celles du dépôt sans en lever aucune. Aucun script ne le lit, il n'entre pas dans l'image et ne change rien à l'application ; sans lui, rien ne change.

**Rappels rejoués après l'import d'une sauvegarde.** Flyway exécute les rappels de l'installation (`beforeValidate.sql`, `beforeMigrate.sql`, `afterMigrate.sql`) à chaque démarrage de l'application. Ils sont aussi rejoués après chaque import réussi d'une sauvegarde (Administration › Sauvegarde › « Importer »), une fois les données du fichier enregistrées : une sauvegarde plus ancienne est réconciliée sans redémarrage. Un rappel s'écrit donc pour être rejoué sans rien changer quand il n'y a rien à reprendre. Si un rappel échoue à ce moment-là — l'écran et le serveur disent : « la reprise propre à l'installation a échoué » —, l'import reste fait : l'erreur est écrite dans le journal du serveur, l'écran relit les données importées et garde affiché, jusqu'à ce que l'administrateur le ferme (un rechargement de la page l'efface aussi), un avertissement qui donne la marche à suivre ; un message passager le signale en plus, pour l'administrateur qui a changé d'écran pendant l'import. **Ne redémarrez pas l'application** — elle pourrait ne plus démarrer : au démarrage, Flyway rejouerait les mêmes rappels sur les mêmes données et, s'ils échouent encore, l'application s'arrête ; il n'y aurait plus d'écran pour importer. **Importez la sauvegarde d'avant cet import** (d'où la règle : exporter une sauvegarde avant d'en importer une) : un import rejoue les rappels, application en marche, sur des données saines. Importer de nouveau le même fichier échouerait de nouveau, et « Annuler » l'import dans l'Historique ne répare pas (les réglages fautifs restent en base). Si l'erreur persiste, lisez le journal du serveur avant tout redémarrage. D'ici là, certains réglages — les rubriques masquées, par exemple — peuvent ne pas être appliqués. Pour qui exploite l'installation, si l'application est déjà arrêtée et ne démarre plus à cause d'un rappel : la variable d'environnement `SPRING_FLYWAY_SKIPDEFAULTCALLBACKS=true` la laisse démarrer sans jouer les rappels — le temps d'importer une sauvegarde saine, puis de redémarrer **sans** la variable. Retirez-la aussitôt : tant qu'elle est là, les rappels ne sont pas joués non plus après un import. Pour un script, la réponse de `POST /api/backup/import` reste alors une erreur 500 ; son champ `"imported": true` dit que les données ont bien été remplacées. Sans rappel — c'est le cas du dépôt —, un import se passe comme avant.

## Déploiement sur Microsoft Azure

### Ce qui est créé

| Ressource | Rôle |
|---|---|
| Groupe de ressources `rg-<AZURE_ENV_NAME>` | Regroupe toutes les ressources |
| Azure Container Apps `ca-asso-…` (1 instance, port 8080 ; préfixe `asso` réglable : `ORG_RESOURCE_PREFIX`) | Application Spring Boot + Angular (image `gestion-association`), HTTPS |
| Azure Container Registry (Basic) | Images Docker de l'application |
| Identité managée `id-…` | Tirage des images (AcrPull) et connexion **sans mot de passe** à PostgreSQL |
| Azure Database for PostgreSQL Flexible Server 16 (Burstable B1ms, sauvegardes 14 jours) + base `gestion_association` | Données ; authentification **Entra ID uniquement**, l'identité managée en est administratrice |
| Log Analytics | Journaux de l'application |
| Azure Key Vault `kv-asso-…` (même préfixe) | Clé de chiffrement des mots de passe de l'onglet Administratif (rôle *Key Vault Secrets User* : lecture seule pour l'identité managée) |

**Création et chargement de la base** : le serveur et la base sont créés par Bicep (`infra/`). Au **premier démarrage**, l'application exécute les migrations Flyway : `V1` schéma, `V2` données de démonstration fictives (une saison d'exemple ; `ORG_START_EMPTY=true` les retire d'une base neuve), `V3` historique, `V4`–`V5` paramètres (lien SharePoint, seuils de présence), `V6` commentaires des tâches, `V7` fusion des contacts dans Administratif (propriétaire, mot de passe) et messages aux utilisateurs, `V8` comptes rendus et date de mise à jour des entrées administratives, `V9` recalcul des couleurs Jour J, `V10` lien compte Microsoft 365 ↔ membre (« Mes tâches »), `V11` onglet « À faire », `V14` nom d'affichage et retrait des comptes, `V13` liens comptes ↔ membres confirmés par un administrateur, `V12` commentaires multiples, `V15` image et dernière connexion des comptes, `V16` récapitulatif par e-mail (fréquence, adresse personnelle), `V17` mots de passe chiffrés, `V18` ouvertures de l'application (rapport hebdomadaire), `V19` adhérents et cotisations, `V20` majuscules des noms des adhérents (migration Java `db/migration/V20__Adherents_name_case.java`), `V21` catégories (sous-onglets) de l'onglet Administratif, `V22` statut des adhérents (adhérent, membre, bureau et fonction), `V23` date fixe d'une tâche et bloc-notes (Notes), `V24` stocks et sondages, `V25` sous-pages des Notes et apparence par appareil (ordinateur / smartphone) de chaque compte, `V26` sous-catégories des stocks, `V27` Gym (participants, paiements, séances ; la table du compte de la section, `gym_ledger_entries`, n'est plus utilisée par l'application mais reste en base et dans la sauvegarde), `V28` catégories de stock revues, `V29` ordre choisi par glisser-déposer (« À faire », Stocks), `V30` notifications de l'application Android, `V31` jetons des notifications push, `V32` catégories des tâches, `V33` comptes connectés sur un même appareil, `V34` type d'appareil des ouvertures de l'application (rapport hebdomadaire), `V35` photos dans les pages de Notes, `V36` comptes rendus et sondages rattachés à une saison, `V37`–`V38` messagerie instantanée et ses pièces jointes, `V39` Historique sans limite de taille par ligne, `V40` activité des comptes (sûreté), `V41` galerie photos, `V42` favoris de la galerie, `V43` notifications de tous les comptes ouverts sur un appareil, `V44` logo de l'association choisi par les administrateurs, `V45` favoris personnels, `V46` catégories des Stocks (liste ordonnée), `V47` comptabilité du bureau (comptes, natures, exercices, écritures, liste des justificatifs ; tables vides), `V48` comptabilités à part (table vide ; colonne facultative sur les comptes, les natures et les exercices : sans valeur, la comptabilité principale). Les démarrages suivants n'appliquent que les nouvelles migrations : les données saisies sont conservées. Une migration déjà appliquée ne doit **jamais** être modifiée (Flyway refuse alors de démarrer). L'application s'exécute à l'heure française (`Europe/Paris`, fixée dans `GestionAssociationApplication`).

### Variables d'environnement de déploiement

Modèle complet et commenté : [`.env.azure.example`](.env.azure.example). Les variables marquées **obligatoire** n'ont pas de valeur par défaut : `deploy.sh` s'arrête, avant tout appel à Azure, en nommant celle qui manque.

`.env.azure` est propre à votre installation et ignoré par git. Ce qui ne se règle pas par une variable de ce tableau — images par défaut, script du navigateur, reprise d'une base existante, réglages et icônes de l'application Android — se range dans `.config/gestion-association/`, ignoré par git lui aussi : voir « Où vit la configuration de votre association », dans [Installer l'application pour votre association](#installer-lapplication-pour-votre-association).

| Variable | Défaut | Description |
|---|---|---|
| `AZURE_ENV_NAME` | *(voir `.env.azure.example`)* | Nom de l'environnement (groupe `rg-<nom>`), par exemple `asso-prod` |
| `AZURE_LOCATION` | `francecentral` | Région Azure |
| `AZURE_SUBSCRIPTION_ID` | abonnement courant | Abonnement Azure |
| `ORG_RESOURCE_PREFIX` | `asso` | Préfixe des noms de l'application, de l'application de dev et du coffre de clés (`ca-<préfixe>-…`, `ca-<préfixe>-dev-…`, `kv-<préfixe>-…`) : une lettre minuscule puis des minuscules ou des chiffres, sans accent, 7 caractères au plus. **À ne plus changer une fois l'installation créée** : Azure créerait une seconde installation — `deploy.sh` s'arrête, avant tout appel à Azure, si le préfixe n'est pas celui de l'application connue de `.env.azure` |
| `ORG_NAME` | *(vide = « Mon association »)* | Nom complet de l'association (menu latéral, « À propos », pied des e-mails) |
| `ORG_SHORT_NAME` | *(vide = « Asso »)* | Sigle (titre de l'onglet, objet des e-mails, icône de l'application installée) |
| `ORG_APP_NAME` | *(vide = le sigle)* | Nom de l'application (« À propos », pages de connexion) |
| `ORG_SINCE` | *(vide)* | Année de création affichée dans « À propos » ; vide = année non affichée |
| `ORG_WELCOME` | *(vide = « <nom de l'association>. Bienvenue ! »)* | Texte d'accueil affiché à l'ouverture de l'application |
| `ORG_SOURCE_URL` | *(vide = dépôt du projet)* | Adresse `https://` du code source, proposée à tous dans « À propos » (lien « Code source ») : à régler par qui met en service une version **modifiée** (voir [Licence](#licence)) ; une valeur invalide empêche le démarrage |
| `ORG_SOURCE_LINK` | *(vide = `true`)* | `false` : le lien « Code source » n'est pas affiché dans « À propos ». Permis seulement à qui met en service l'application **sans la modifier**, ou propose le code de sa version à ses utilisateurs par un autre moyen (voir [Licence](#licence)). `true` ou vide : lien affiché. Autre valeur : `deploy.sh` s'arrête sans rien provisionner, et l'application refuse de démarrer |
| `ORG_START_EMPTY` | `false` | `true` : une base **neuve** démarre vide, sans les données de démonstration. N'a d'effet qu'au tout premier démarrage de l'application sur une base neuve : sans effet sur une installation en service, à régler avant le premier déploiement. Le dev suit le même réglage (après `dev-reset.sh`). Autre valeur que `true` / `false` : `deploy.sh` s'arrête sans rien provisionner |
| `ORG_ENTRA_TENANT_ID` | **obligatoire** | GUID du tenant Microsoft 365 (exemple : `00000000-0000-0000-0000-000000000000`) |
| `ORG_TENANT_DOMAIN` | **obligatoire** | Domaine du tenant (connexion directe ; exemple : `association.example`) |
| `ORG_ENTRA_APP_NAME` | `Gestion Association` | Nom de l'inscription d'application créée automatiquement |
| `ORG_ENTRA_CLIENT_ID` | *(auto)* | Application (client) ID Entra ID |
| `ORG_ENTRA_CLIENT_CERTIFICATE` | *(auto)* | Certificat client auto-signé (clé privée + certificat PEM en Base64, secret Container Apps, 2 ans) : l'application s'authentifie auprès d'Entra ID par assertion signée (`private_key_jwt`), sans secret client |
| `ORG_ACCOUNTS_COOKIE` | *(vide = `ORG_ACCOUNTS`)* | Nom du cookie qui retient, sur chaque appareil, les comptes déjà connectés (changement de compte). À régler quand deux installations sont servies par un même hôte (les cookies ne distinguent pas les ports), ou pour garder le nom d'une installation existante que celle-ci reprend. Une lettre, puis lettres sans accent, chiffres, `_` ou `-`, 64 caractères au plus, hors `JSESSIONID` et `XSRF-TOKEN` ; une valeur invalide est refusée par `deploy.sh` et empêche le démarrage. Le changer sur une installation en service vide une fois la liste des comptes mémorisés sur les appareils : chacun s'y reconnecte une fois |
| `ORG_FCM_SERVICE_ACCOUNT` | *(vide)* | Compte de service Firebase (JSON en Base64, secret Container Apps) pour les notifications push de l'application Android, renseigné par `scripts/android/setup-push.sh` ; vide = pas de push |
| `ORG_MEMBERS_GROUP` | **obligatoire** | Groupe Microsoft 365 des membres : il donne accès à l'application (exemple : `membres@association.example`) |
| `ORG_BUREAU_GROUP` | **obligatoire** | Groupe du bureau (exemple : `bureau@association.example`) |
| `ORG_ADMINS` | **obligatoire** | Administrateurs, séparés par des virgules (exemple : `admin@association.example`) |
| `ORG_POSTGRES_SKU` | `Standard_B1ms` | Taille du serveur PostgreSQL |
| `ORG_POSTGRES_DATABASE` | `gestion_association` | Nom de la base. **À ne plus changer une fois l'installation créée** : une seconde base, vide, serait créée et l'application y serait branchée — `deploy.sh` s'arrête, avant tout appel à Azure, si ce n'est pas la base connue de `.env.azure` (`POSTGRES_DATABASE`) |
| `ORG_POSTGRES_DEV_DATABASE` | `gestion_association_dev` | Nom de la base de l'environnement de développement : il se termine par `_dev` et n'est jamais celui de la base de production (sinon `deploy.sh` s'arrête). **À ne plus changer une fois l'installation créée** : une seconde base de dev, vide, serait créée — `deploy.sh` s'arrête si ce n'est pas la base de dev connue de `.env.azure` (`POSTGRES_DATABASE_DEV`) |
| `ORG_POSTGRES_SERVER_NAME` | *(vide = serveur habituel)* | Nom du serveur PostgreSQL à utiliser après une restauration de la base (« Revenir à la version précédente ») |
| `ORG_DEV_ENABLED` | `false` | `true` : crée l'environnement de développement (base `gestion_association_dev` et seconde application), au prochain `deploy.sh --infra-dev` (le dev seul) ou `--infra` |
| `ORG_DEV_ADMINS` | *(= `ORG_ADMINS`)* | Seuls comptes qui ont accès au dev |
| `ORG_DEV_MAIL_TO` | *(vide = aucun e-mail)* | Seule adresse qui reçoit les e-mails du dev |
| `ORG_DEV_SHAREPOINT_ROOT_FOLDER` | *(vide = désactivé)* | Dossier d'essai SharePoint du dev |
| `ORG_APP_URL` | *(vide)* | Adresse publique de l'application (liens des e-mails), ex. `https://association.example` |
| `ORG_MAIL_SENDER` | **obligatoire** | Boîte d'envoi des e-mails (exemple : `contact@association.example`) |
| `ORG_SHAREPOINT_SITE` | *(vide = désactivé)* | Site SharePoint des documents : `association.sharepoint.example` (site racine, bibliothèque « Documents » = `Shared Documents`) ou `hôte:/sites/xxx` |
| `ORG_SHAREPOINT_LIBRARY` | `Documents` | Bibliothèque de documents |
| `ORG_SHAREPOINT_ROOT_FOLDER` | *(racine)* | Dossier de départ, ex. `Planning/Partage` ; la galerie photos range ses fichiers dans un sous-dossier, `Photos` par défaut (propriété `asso.sharepoint.photos-folder`), que les administrateurs changent dans Administration › Accès et affichage |
| `ORG_SHAREPOINT_PHOTOS_FOLDER` | `Photos` | Dossier de la galerie photos tant que les administrateurs n'en ont pas choisi un autre dans l'application |
| `ORG_BACKUP_SHAREPOINT_FOLDER` | `Sauvegardes_Application` | Dossier de la sauvegarde quotidienne, à la racine de la bibliothèque (réglage lu aussi par `sharepoint-backup-access.sh`) |
| `ORG_BACKUP_NAME` | `gestion-association` | Nom de la sauvegarde : format du fichier (`<nom>-backup`, exigé à l'import), nom du fichier exporté (`<nom>-AAAAMMJJ-HHMM.json`) et des fichiers déposés dans SharePoint (`<nom>-AAAA-MM-JJ.json`, `<nom>-dev-…` dans le dev : ce sont eux que la purge retire). Minuscules sans accent, chiffres et tirets, 40 caractères au plus ; une valeur invalide est refusée par `deploy.sh` et empêche le démarrage. **À ne pas changer une fois des sauvegardes faites** : elles ne s'importeraient plus, et celles du dossier ne seraient plus purgées. Le `.gitignore` du dépôt ignore ces fichiers d'après la forme de leur nom, quel que soit `<nom>` ; un fichier renommé à la main n'est pas couvert : gardez les sauvegardes hors du dépôt |
| `ORG_SHAREPOINT_URL` | *(vide = accueil du SharePoint du site)* | Adresse `https://` du lien « SharePoint » du menu Microsoft |

Variables transmises à l'application (Container App), sous les noms que lit `application.yml` : `ORG_ENTRA_TENANT_ID`, `ORG_ENTRA_CLIENT_ID`, `ORG_ENTRA_CLIENT_CERTIFICATE` (secret), `ORG_TENANT_DOMAIN`, `ORG_MEMBERS_GROUP`, `ORG_BUREAU_GROUP`, `ORG_ADMINS`, `SPRING_DATASOURCE_URL` (JDBC PostgreSQL avec le plugin d'authentification Entra ID de l'identité managée), `SPRING_DATASOURCE_USERNAME` (nom de l'identité managée), `SPRING_DATASOURCE_PASSWORD` (vide : aucun mot de passe), `ORG_SHAREPOINT_SITE`, `ORG_SHAREPOINT_LIBRARY`, `ORG_SHAREPOINT_ROOT_FOLDER`, `ORG_MAIL_SENDER`, `ORG_APP_URL`, `ORG_KEY_VAULT_URI` (adresse du coffre de clés), `AZURE_CLIENT_ID` (identité managée, pour lire la clé du coffre), `ORG_FCM_SERVICE_ACCOUNT` (secret, seulement s'il est renseigné) et `PORT` ; `ORG_VERSION` (numéro affiché dans « À propos ») est posée dans l'image par le `Dockerfile`. S'y ajoutent, en production comme en dev, les variables d'identité de l'association quand elles sont réglées : `ORG_NAME`, `ORG_SHORT_NAME`, `ORG_APP_NAME`, `ORG_SINCE`, `ORG_WELCOME`, `ORG_START_EMPTY`, `ORG_SOURCE_URL`, `ORG_SOURCE_LINK` ; de même les réglages SharePoint facultatifs `ORG_SHAREPOINT_PHOTOS_FOLDER`, `ORG_BACKUP_SHAREPOINT_FOLDER`, `ORG_SHAREPOINT_URL`, le nom de la sauvegarde `ORG_BACKUP_NAME` et le nom du cookie des comptes mémorisés `ORG_ACCOUNTS_COOKIE`. L'application de développement reçoit en plus `ORG_ENVIRONMENT=dev`, `ORG_DEV_MAIL_TO` et `ORG_PASSWORD_KEY_SECRET`. Les noms `ORG_ENTRA_*` évitent toute confusion avec les variables `AZURE_*` lues par les SDK Azure Identity. Hors Azure, l'application se configure par ces mêmes variables.

Sorties du déploiement : `WEB_URI`, `AZURE_RESOURCE_GROUP`, `AZURE_CONTAINER_APP_NAME`, `AZURE_CONTAINER_REGISTRY_NAME`/`_ENDPOINT`, `AZURE_MANAGED_IDENTITY_NAME`/`_CLIENT_ID`, `POSTGRES_SERVER`, `POSTGRES_SERVER_NAME`, `POSTGRES_DATABASE`, `AZURE_KEY_VAULT_NAME`, `AZURE_LOCATION`. Avec l'environnement de développement : `DEV_WEB_URI`, `AZURE_CONTAINER_APP_DEV_NAME`, `POSTGRES_DATABASE_DEV` — les trois seules variables que `deploy.sh --infra-dev` écrit dans `.env.azure`.

### Prérequis

- Un **abonnement Azure** (de préférence rattaché au tenant Microsoft 365 de l'association) et [Azure CLI](https://aka.ms/installazurecli).
- Un compte **administrateur général** du tenant Microsoft 365 pour l'inscription d'application et le consentement administrateur (Microsoft 365 Basic inclut Entra ID Free, suffisant).
- Pas besoin de Docker en local : l'image est construite dans Azure Container Registry. Seuls les dossiers `frontend/` et `backend/` y sont envoyés (`.dockerignore`, en liste blanche) : ni `.env.azure`, ni `.config/` (clé de signature Android, projet Firebase), ni `android/` (APK), ni un fichier posé à la racine du dépôt.

### Option A : Azure CLI (script complet)

```bash
az login --tenant association.example    # le domaine de votre tenant
cp .env.azure.example .env.azure      # puis renseigner les variables obligatoires (tenant, groupes, administrateurs, boîte d'envoi)
./scripts/azure/deploy.sh
```

Le script : crée l'inscription d'application Entra ID (permissions Graph déléguées `openid profile email offline_access User.Read GroupMember.Read.All Files.ReadWrite.All Sites.Read.All` et d'application `Mail.Send` et `Sites.Selected`, consentement administrateur, certificat client auto-signé généré avec `openssl` dont seule la partie publique est déclarée dans Entra ID) et l'enregistre dans `.env.azure` ; déploie l'infrastructure ; construit l'image dans ACR ; met à jour la Container App ; déclare `WEB_URI/login/oauth2/code/azure` comme URI de redirection ; attend que l'application réponde (schéma et données chargés). Relancez-le pour chaque nouvelle version : l'infrastructure est mise à jour sans perte de données.

**Voir avant de provisionner** : `./scripts/azure/deploy.sh --infra --what-if` montre ce que le provisionnement demanderait à Azure (`az deployment sub what-if`, avec les mêmes paramètres et après les mêmes contrôles que `--infra`), sans rien créer ni modifier : `.env.azure` n'est pas écrit, aucune image n'est construite. Sur une installation en place, on doit y lire : aucune création (`+`) — hors la base et l'application de dev si `ORG_DEV_ENABLED` vient d'être activé —, aucune suppression de ressource (`-`), des modifications (`~`) sur les applications. Un `+` sur une application, un coffre de clés ou une base annonce une seconde installation à côté de celle qui existe : ne provisionnez pas, revoyez `ORG_RESOURCE_PREFIX` et les noms des bases dans `.env.azure`. Azure peut ne pas détailler l'application de dev (module dont les paramètres se lisent sur les ressources existantes) : il le signale alors par un diagnostic, et l'aperçu ne dit rien d'elle — pour le dev, voyez `--infra-dev --what-if`. L'aperçu n'appelle pas `entra-app.sh` (qui écrit dans Entra ID) : l'inscription doit déjà être dans `.env.azure` (`ORG_ENTRA_CLIENT_ID`, `ORG_ENTRA_CLIENT_CERTIFICATE`), sinon il s'arrête en renvoyant à ce script.

**Domaine personnalisé (ex. `association.example`)** : ajoutez-le une fois dans le portail Azure (Container App › Domaines personnalisés, certificat géré gratuit). Les déploiements suivants le **conservent** : `deploy.sh` relit les domaines liés à l'application et les transmet à Bicep (paramètre `customDomains`), et les URI de redirection Entra ID sont **ajoutées** à celles existantes (`https://<domaine>/login/oauth2/code/azure` comprise), jamais remplacées. `ORG_CUSTOM_DOMAINS` (facultatif, `.env.azure`) relie de nouveau un domaine retiré, si son certificat géré existe encore dans l'environnement.

### Option B : Azure Developer CLI (`azd`)

```bash
az login --tenant association.example   # le domaine de votre tenant ; utilisé par les hooks pour l'inscription Entra ID
azd auth login
azd env new asso-prod
azd env set AZURE_LOCATION francecentral
# variables obligatoires du tableau (et, au besoin, les autres) :
azd env set ORG_ENTRA_TENANT_ID "00000000-0000-0000-0000-000000000000"
azd env set ORG_TENANT_DOMAIN "association.example"
azd env set ORG_MEMBERS_GROUP "membres@association.example"
azd env set ORG_BUREAU_GROUP "bureau@association.example"
azd env set ORG_ADMINS "admin@association.example"
azd env set ORG_MAIL_SENDER "contact@association.example"
azd up
```

Les hooks d'`azure.yaml` exécutent `scripts/azure/entra-app.sh --azd` avant le provisionnement (crée l'inscription si `ORG_ENTRA_CLIENT_ID` est vide) et, après, `scripts/azure/entra-redirect.sh` (URI de redirection) puis `scripts/azure/keyvault-key.sh` (clé de chiffrement des mots de passe dans Key Vault, créée une seule fois). Les hooks sont des scripts Bash : sous Windows, utilisez WSL ou Git Bash.

**Ce chemin ne fait pas les contrôles de `deploy.sh`.** `azd` transmet les réglages à Bicep tels quels (`infra/main.parameters.json`) : il n'applique ni la validation des réglages (`ORG_RESOURCE_PREFIX`, `ORG_POSTGRES_DEV_DATABASE`, `ORG_BACKUP_NAME`, `ORG_SOURCE_LINK`, `ORG_ACCOUNTS_COOKIE`…), ni le garde-fou de préfixe, ni celui des noms de bases, qui arrêtent `scripts/azure/deploy.sh` avant tout appel à Azure quand un réglage est invalide ou créerait une seconde installation à côté de celle qui existe. Il ne joint pas non plus à l'image les [fichiers propres à l'installation](#fichiers-propres-à-linstallation). Une installation qui change ces réglages ou fournit de tels fichiers se déploie par l'option A.

### Environnement de développement (facultatif)

Une seconde application sur Azure, avec sa propre adresse et sa propre base, pour essayer une version — et l'application
Android face à un vrai serveur — sans toucher à la production. Tant qu'il n'est pas activé, rien ne change.

**Ce qui est créé**, dans le même groupe de ressources (les noms cités dans cette section sont ceux d'une installation
sans réglage : `ORG_POSTGRES_DEV_DATABASE` et `ORG_RESOURCE_PREFIX` les changent) : la base `gestion_association_dev` sur le serveur PostgreSQL existant,
une seconde Container App (mise en veille quand elle n'est pas utilisée : la première ouverture prend environ une
minute, le coût au repos est négligeable) et sa propre clé de chiffrement (`admin-passwords-key-dev`).

**Le mettre en place** (une fois) :

```bash
# dans .env.azure : ORG_DEV_ENABLED=true   (et, si besoin, ORG_DEV_ADMINS, ORG_DEV_MAIL_TO)
./scripts/azure/deploy.sh --infra-dev # crée la base et l'application de dev ; la production n'est pas modifiée
./scripts/azure/deploy.sh --dev       # y déploie la version de l'arbre de travail
```

**`--infra-dev` ou `--infra` ?** Les deux créent et règlent le dev ; seul `--infra` touche aussi à la production.

- `./scripts/azure/deploy.sh --infra` applique `infra/main.bicep`, qui redéclare **toute** l'infrastructure, production
  comprise : si un réglage du conteneur de production a changé (dans `.env.azure` ou dans le Bicep), Azure crée une
  nouvelle révision de la production, qui redémarre avec l'image en place. Il appelle aussi `entra-app.sh` (permissions
  de l'inscription Entra ID), vérifie la clé et les rôles du coffre et redéclare les URI de redirection de la production.
  C'est lui qui crée l'infrastructure la première fois.
- `./scripts/azure/deploy.sh --infra-dev` applique `infra/dev-only.bicep` au groupe de ressources, en mode incrémental
  (jamais `--mode Complete`). Ce gabarit ne **déclare** que la base `gestion_association_dev` et l'application de dev ; ce
  qu'elles partagent avec la production (identité managée, registre, coffre de clés, serveur PostgreSQL, environnement
  Container Apps) y est seulement **référencé** (`existing`), donc lu : Azure n'écrit que ce qu'un gabarit déclare.
  L'application et la base de production n'y figurent pas. En dehors du gabarit, le mode n'écrit que deux choses dans
  ce qui est partagé : le secret `admin-passwords-key-dev` du coffre (s'il manque) et l'URI de redirection du dev dans
  l'inscription Entra ID (si elle manque ; la liste existante est relue puis complétée, jamais remplacée — si elle ne
  peut pas être relue, elle n'est pas modifiée et l'URI à ajouter à la main est affichée). Il n'appelle pas
  `entra-app.sh`, ne touche pas aux rôles de l'identité, ne construit aucune image, ne change pas `VERSION` et
  n'enregistre dans `.env.azure` que `AZURE_CONTAINER_APP_DEV_NAME`, `DEV_WEB_URI` et `POSTGRES_DATABASE_DEV`. Il
  n'attend que la fin d'une opération en cours sur l'application de dev. Il demande que l'infrastructure existe déjà
  (créée par `--infra` ou un déploiement complet), que `ORG_DEV_ENABLED=true` et que l'inscription Entra ID soit dans
  `.env.azure` (`ORG_ENTRA_CLIENT_ID`, `ORG_ENTRA_CLIENT_CERTIFICATE`) ; sinon il s'arrête avant tout appel à Azure.
- `./scripts/azure/deploy.sh --infra-dev --what-if` montre ce qu'Azure ferait (`az deployment group what-if`), sans
  rien modifier — à lancer avant le premier `--infra-dev`. On doit y lire : au plus la base `gestion_association_dev` et
  l'application `ca-asso-dev-…` créées (`+`) ou modifiées (`~`), aucune suppression (`-`), les autres ressources du
  groupe — dont l'application de production `ca-asso-…` — ignorées (`*`) ou absentes. Azure peut ne pas détailler
  l'application de dev (ses paramètres se lisent sur les ressources existantes) : il l'indique par un diagnostic.

**Au quotidien** :

| Commande | Effet |
|---|---|
| `./scripts/azure/deploy.sh --dev` | Construit l'arbre de travail et met à jour **uniquement** l'application de dev (ni provisionnement, ni `VERSION`) |
| `./scripts/azure/deploy.sh --promote` | Met en production l'image qui tourne en dev, sans la reconstruire : ce qui a été essayé est ce qui est déployé. Refusé si cette version n'a pas démarré en dev ou est déjà en production. Incrémente `VERSION` |
| `./scripts/azure/deploy.sh --dev --from-prod` | Met dans le dev l'image de la production (pour répéter un retour arrière, voir plus bas) |
| `./scripts/azure/deploy.sh --infra-dev` | Applique l'infrastructure **du dev seule** (base et application de dev), image du dev conservée : à utiliser après avoir changé un réglage du dev (`ORG_DEV_ADMINS`, `ORG_DEV_MAIL_TO`…). La production n'est pas modifiée. `--what-if` en plus : aperçu sans rien modifier |
| `./scripts/azure/deploy.sh --infra` | Applique **toute** l'infrastructure, production et dev, images conservées. Azure redémarre une application — **y compris celle de production** (nouvelle révision, avec l'image en place) — si un réglage de son conteneur a changé dans `.env.azure` ou dans le Bicep. `--what-if` en plus : aperçu sans rien modifier (« Option A ») |
| `./scripts/azure/rollback.sh --dev` | Remet la version précédente dans le dev |
| `./scripts/azure/dev-reset.sh` | Supprime et recrée la base de dev (données d'exemple) |
| `./scripts/android/build-apk.sh --dev` | Construit `android/asso-dev.apk`, l'application Android de l'environnement de développement |

**Application occupée** : Azure refuse de modifier une application dont une opération est en cours (révision qui démarre
après un `--dev`, déploiement précédent : erreur `ContainerAppOperationInProgress`). Les scripts attendent la fin de
l'opération, dix minutes au plus, avant de provisionner ou de changer une image ; au-delà, ils s'arrêtent sans rien
modifier et indiquent les commandes pour voir l'état et les journaux de l'application. Si l'application de dev reste
bloquée et qu'une mise en production presse : `ORG_DEV_ENABLED=false` le temps du déploiement (le dev n'est alors ni
modifié ni supprimé), puis `true` et `./scripts/azure/deploy.sh --infra-dev`.

Une commande destinée au dev ne modifie jamais l'application ni la base de production (vérifié par
`scripts/azure/tests/` : `deploy-modes.sh`, `rollback-reset.sh`, `reprises.sh`, `infra-dev.sh` — aucun appel de
`--infra-dev` ne nomme la production —, avec un faux `az` ;
`sharepoint-access.sh` vérifie de même `sharepoint-backup-access.sh` contre un faux Microsoft Graph local ;
`variables.sh` vérifie qu'un réglage obligatoire absent arrête la commande avant tout appel à Azure, et que chaque
variable de `.env.azure.example` arrive à Bicep ;
`infra-bicep.sh` compile `infra/` avec le compilateur Bicep autonome (`ORG_BICEP=/chemin/vers/bicep`, sinon celui du
`PATH` ou d'`az bicep install`) et vérifie que `dev-only.bicep` ne déclare que le dev, sous les mêmes noms de
ressources et avec la même définition que `main.bicep`).

**Essayer une nouvelle version sans toucher à la production** : une seule commande, `./scripts/azure/deploy.sh --dev`.
Elle construit une image sous une étiquette neuve (date et heure à la seconde : aucune image du registre partagé n'est
remplacée), ne met à jour que l'application de dev et n'écrit ni `.env.azure` ni `VERSION` ; l'application, la base,
les variables et le domaine de la production ne sont jamais nommés, même si la commande est interrompue (liste
exhaustive des appels vérifiée par `scripts/azure/tests/dev-etanche.sh`). Les scripts refusent un `.env.azure` où
l'application ou l'adresse du dev seraient celles de la production. **Ne lancer pour un essai ni `--infra` ni le
déploiement sans option** : tous deux appliquent de nouveau le gabarit de la production, et une variable ajoutée à son
conteneur y crée une nouvelle révision (redémarrage). Sans `--infra-dev`, le conteneur de dev garde ses variables : un
réglage changé dans `.env.azure` n'y arrive qu'au provisionnement suivant du dev. À vérifier ensuite dans le dev : le bandeau, la version dans « À propos »,
Administration › Sauvegarde (« aucune sauvegarde automatique ici »). Retour à la version précédente du dev :
`./scripts/azure/rollback.sh --dev` (la base de dev garde les migrations appliquées, l'ancienne version redémarre
dessus).

```bash
bash scripts/azure/tests/dev-etanche.sh    # facultatif, sans aucun appel à Azure (pas pendant qu'un déploiement tourne
                                           # dans ce dépôt) : doit finir par « TOUT EST VERT »
grep -E '^(AZURE_CONTAINER_APP_DEV_NAME|DEV_WEB_URI)=' .env.azure   # deux lignes renseignées : le dev existe déjà
./scripts/azure/deploy.sh --dev            # attendu : « … application de DÉVELOPPEMENT … (la production n'est pas
                                           # modifiée) », puis « Application de développement en ligne : <adresse> »
./scripts/azure/rollback.sh --dev          # seulement pour revenir en arrière : liste les versions, demande « oui »
```

La production se contrôle avant et après : même version dans son « À propos », et même dernière révision (lecture
seule : `az containerapp revision list -n <AZURE_CONTAINER_APP_NAME> -g <AZURE_RESOURCE_GROUP> -o table`). Le dev,
lui, affiche le bandeau et, dans « À propos », la version de l'arbre de travail et « Environnement : développement ».

**Garde-fous du dev** :

- un bandeau permanent « Environnement de développement : les données ne sont pas celles de la production », le titre
  de l'onglet précédé de « [DEV] » et la mention dans « À propos » ;
- **aucun e-mail ne part vers les membres**, quels que soient les réglages enregistrés : si `ORG_DEV_MAIL_TO` est
  renseigné, chaque e-mail va à cette seule adresse (objet « [DEV] … », destinataires d'origine rappelés en tête),
  sinon il n'est pas envoyé ;
- pas de notifications push ; Documents SharePoint et galerie photos désactivés, sauf dossier d'essai
  (`ORG_DEV_SHAREPOINT_ROOT_FOLDER`, dans la bibliothèque de la production : les photos vont alors dans son sous-dossier
  `Photos`) ;
- accès réservé aux administrateurs (`ORG_DEV_ADMINS`, par défaut ceux de la production). « Vue : Membre / Bureau »
  permet d'y essayer les autres profils. Tout autre compte — y compris sur l'application Android de développement — voit
  « Accès refusé : environnement de développement réservé à ses administrateurs » : pour l'autoriser, l'ajouter à
  `ORG_DEV_ADMINS` (comptes séparés par des virgules), puis `./scripts/azure/deploy.sh --infra-dev`.

**Données** : à sa création, la base de dev contient les données d'exemple d'une installation neuve. Pour y mettre les
données réelles : Administration › Sauvegarde › « Exporter toutes les données » en production, puis « Importer » dans
le dev. La messagerie, les notifications et l'Historique ne sont pas copiés. Le fichier contient des données
personnelles et les mots de passe de l'onglet Administratif en clair : le supprimer après usage.

**Remise à zéro** : `./scripts/azure/dev-reset.sh` n'agit que sur une base dont le nom se termine par `_dev`. Il arrête
l'application de dev, supprime et recrée la base, puis relance l'application — y compris si une étape échoue (il
suffit alors de le relancer). Si le
groupe de ressources porte un verrou contre les suppressions, le script ne le lève pas (il protège aussi la
production) : il affiche les commandes à lancer.

**Application Android de développement** : `./scripts/android/build-apk.sh --dev` (adresse de l'application de dev lue dans
`.env.azure`, ou donnée en argument). Son identifiant est celui de production suivi de `.dev` (`asso.gestion.app.dev`
sans réglage) : elle s'installe à côté de
l'application de production. Sans push ni interrogation du serveur en arrière-plan (ses notifications ne sont lues qu'à
l'ouverture) ; elle ne se propose que pour les liens de l'application de dev.

**Limites** : l'application de dev utilise la même identité Azure et la même inscription Microsoft que la production ;
la séparation tient à sa configuration (adresse de la base, nom de la clé), pas à des droits distincts. Le serveur
PostgreSQL est partagé : un essai lourd peut ralentir la production. Pour une isolation complète, déployer un second
environnement (`AZURE_ENV_NAME` différent, dans un autre fichier désigné par `ORG_ENV_FILE`), au prix d'un coût Azure
à peu près doublé.

### Revenir à la version précédente

```bash
./scripts/azure/rollback.sh           # production ; --dev pour l'application de dev
```

Le script liste les dernières versions déployées (date et image : l'étiquette `v<version>-<date>-<heure>-<commit>` dit ce
qu'elle contient, avec `-modif` si l'arbre de travail avait des modifications non commitées), demande confirmation,
remet en service l'image précédente et attend qu'elle ait démarré et réponde (si elle ne démarre pas, il le dit : la
version en place continue alors de servir). `--image <image>` choisit une autre version de la liste : la « précédente »
est la dernière image différente de celle en service, même si son déploiement avait échoué. Le fichier `VERSION` n'est
pas modifié.

**La base n'est pas modifiée par un retour arrière.** Les migrations ne vont que vers l'avant ; l'ancienne version
redémarre sur la base plus récente parce que Flyway ignore les migrations qu'elle ne connaît pas et que la vérification
du schéma accepte des tables et colonnes en plus. Les données saisies avec la nouvelle version restent en place. Cela
ne vaut que si la règle suivante est respectée.

**Règle des migrations** : une migration doit laisser fonctionner la version précédente de l'application.

- Sont sûrs : une nouvelle table, une nouvelle colonne qui accepte l'absence de valeur ou a une valeur par défaut, un
  nouvel index.
- Ne le sont pas : une suppression, un renommage, une transformation de données, une colonne ajoutée obligatoire sans
  valeur par défaut (l'ancienne version ne pourrait plus insérer), un changement de type sur une table lue par une
  entité JPA (l'ancienne version refuse de démarrer : `ddl-auto: validate`).
- Ce qui n'est pas sûr se fait en deux versions : d'abord l'ajout, puis, quand le retour à l'ancienne version n'est
  plus envisagé, le retrait.
- Les tables et colonnes nouvelles sont ignorées par l'ancienne version ; en revanche une valeur nouvelle dans une
  colonne existante (nouveau type de notification, nouveau statut) doit être tolérée par l'ancienne version.
- Ce que l'ancienne version ignore, elle ne l'applique pas. Exemple, la comptabilité revenue à une version d'avant
  les rattachements ajoutés, les modes de paiement ajoutés et les dépenses en attente (migration V49) : un
  rattachement ajouté y paraît « fonctionnement général », un solde suivi n'y est pas affiché, un mode de paiement
  ajouté y est sans nom, et une dépense « en attente » ou « en cours » **y est comptée** dans les soldes et le
  résultat. Rien n'est perdu — tout reprend sa place au retour de la version à jour —, mais tant que l'ancienne
  version est en service, évitez de saisir en comptabilité et **ne clôturez pas d'exercice**.

**Répéter le retour arrière en dev**, avant une mise en production qui comporte une migration :

```bash
./scripts/azure/deploy.sh --dev --from-prod   # le dev porte la version de production
./scripts/azure/deploy.sh --dev               # la nouvelle version migre la base de dev
./scripts/azure/rollback.sh --dev             # retour à la version de production : elle doit démarrer et fonctionner
```

**Dernier recours : restaurer la base** (migration destructrice déployée par erreur, données abîmées). Procédure
manuelle, **non essayée : à répéter une fois** avant d'en avoir besoin.

1. Noter l'instant affiché par `deploy.sh` avant la mise à jour (« Point de restauration de la base », heure UTC).
   Azure conserve 14 jours de sauvegardes automatiques.
2. Restaurer le serveur à cet instant. Azure restaure toujours vers un **nouveau** serveur :
   ```bash
   az postgres flexible-server restore --resource-group <AZURE_RESOURCE_GROUP> --name <nouveau-nom> \
     --source-server <POSTGRES_SERVER_NAME> --restore-time <instant UTC>
   ```
3. **D'abord** revenir à l'image précédente : `./scripts/azure/rollback.sh`. L'ordre compte : branchée sur le serveur
   restauré, la nouvelle version y rejouerait sa migration. Si la base est abîmée, le script peut annoncer que la
   version remise ne démarre pas : c'est attendu, l'image précédente est bien celle que portera l'application à
   l'étape suivante.
4. **Ensuite** seulement, dans `.env.azure` : `ORG_POSTGRES_SERVER_NAME=<nouveau-nom>`, puis
   `./scripts/azure/deploy.sh --infra`. Le script vérifie que ce serveur existe et demande confirmation du
   changement. Le Bicep déclare l'identité de l'application administratrice de ce serveur, y pose la règle de
   pare-feu et y branche les applications ; les déploiements suivants le conservent.
5. Vérifier l'application (« À propos » : version précédente ; données présentes), puis supprimer l'ancien serveur
   dans le portail Azure — pas avant : il porte les seules sauvegardes d'avant l'incident.

Conséquences : tout ce qui a été saisi après l'instant choisi est perdu, et la restauration concerne tout le serveur
(base de dev comprise).

### Après le déploiement

- Ouvrir `WEB_URI` : la connexion Microsoft 365 est automatique. Les groupes des membres et du bureau (`ORG_MEMBERS_GROUP`, `ORG_BUREAU_GROUP`) se gèrent dans le centre d'administration Microsoft 365 (effet à la prochaine connexion).
- Journaux : `az containerapp logs show -n <AZURE_CONTAINER_APP_NAME> -g <AZURE_RESOURCE_GROUP> --follow`.
- Renouveler le certificat client avant expiration (un avertissement apparaît dans les journaux 30 jours avant) : vider `ORG_ENTRA_CLIENT_CERTIFICATE` puis relancer le déploiement ; supprimer ensuite l'ancien certificat dans Entra ID (`az ad app credential list --id <ORG_ENTRA_CLIENT_ID> --cert` puis `az ad app credential delete --id <ORG_ENTRA_CLIENT_ID> --key-id <keyId> --cert`).
- L'application est limitée à **une instance** (`maxReplicas: 1`) : la session de connexion, le verrou de l'historique et les verrous d'édition sont conservés en mémoire.
- **Modifications simultanées** : ouvrir la fiche d'une ligne (tâche, événement, membre, entrée de l'Administratif, élément « À faire », adhérent) la verrouille au nom de la personne (« En cours d'édition par Prénom Nom »). Les autres la voient en consultation seule et le serveur refuse leurs modifications sur cette ligne. Le verrou est libéré à l'enregistrement ou à la fermeture de la fiche, et expire après 90 s sans activité (navigateur fermé). Les autres lignes restent modifiables directement dans les tableaux ; en cas de modifications rapprochées d'une même ligne sans fiche ouverte, la dernière enregistrée l'emporte (visible et annulable dans l'historique).
- **Récapitulatif par e-mail** :
  1. Créez la boîte d'envoi (`ORG_MAIL_SENDER`, par exemple `contact@association.example`) dans Exchange Online ; une boîte partagée, sans licence, suffit.
  2. Relancez `./scripts/azure/entra-app.sh` en administrateur général. Il ajoute la permission d'application `Mail.Send` et les permissions déléguées `Files.ReadWrite.All` et `Sites.Read.All` (SharePoint), puis redonne le consentement.
  3. **Sécurité, à faire une fois** : par défaut, `Mail.Send` permet à l'application d'envoyer au nom de **toutes** les boîtes du tenant. Limitez-la à la boîte d'envoi (PowerShell 7 et module `ExchangeOnlineManagement`, compte administrateur Exchange) :

     ```bash
     pwsh ./scripts/azure/exchange-restrict-mail.ps1 -AppId <ORG_ENTRA_CLIENT_ID> -Mailbox <ORG_MAIL_SENDER>
     ```
     Le script crée la stratégie Exchange puis vérifie que la boîte d'envoi est autorisée et qu'une autre boîte est refusée (« Denied »). La prise en compte peut demander jusqu'à une heure.
     Il n'existe pas de version bash (ces stratégies ne se règlent que par les commandes Exchange Online), mais PowerShell 7 fonctionne sous Linux : `yay -S powershell-bin` (Arch) ou `dotnet tool install --global PowerShell`, puis une fois `pwsh -Command "Install-Module ExchangeOnlineManagement -Scope CurrentUser"`. Si aucun navigateur ne s'ouvre pour la connexion, ajoutez `-Device` (code à saisir sur une page Microsoft). Relancé, le script indique « Stratégie déjà présente » et ne change rien.
  4. Renseignez `ORG_APP_URL`, puis redéployez.
  5. Activez l'envoi dans Administration › E-mails (interrupteur « E-mails récapitulatifs »).
  - Réglages dans `backend/src/main/resources/application.yml` (`asso.mail`) : `cron` (`0 0 7 * * *`, heure de Paris), `admin-report-cron` (`0 30 7 * * MON`), `scheduler-enabled` — `false` arrête les e-mails programmés **et**, avec eux, les tâches des notifications de l'application Android : création quotidienne à 8 h (tâches à faire sous sept jours, messages du bureau du jour, ménage des notifications et des appareils anciens) et renvoi, chaque minute, des signaux push en attente ou en échec.
- **Sauvegarde quotidienne dans SharePoint** (une fois, administrateur général). La sauvegarde se fait au nom de l'application, sans utilisateur connecté : il lui faut une permission d'**application** sur les fichiers, en plus de `Mail.Send`.
  1. Relancez `./scripts/azure/entra-app.sh` en administrateur général : il ajoute la permission d'application `Sites.Selected` (moindre privilège : seule, elle ne donne accès à aucun site) et redonne le consentement. À la main : portail Entra › Inscriptions d'applications › l'inscription de l'application (`ORG_ENTRA_APP_NAME`) › Autorisations de l'API › Ajouter une autorisation › Microsoft Graph › Autorisations de l'application › `Sites.Selected`, puis « Accorder un consentement d'administrateur ».
  2. Donnez à l'application le droit d'écrire sur le site des documents :

     ```bash
     ./scripts/azure/sharepoint-backup-access.sh            # accorde le droit, sans effet s'il l'est déjà
     ./scripts/azure/sharepoint-backup-access.sh --check    # affiche seulement le droit actuel
     ```
     Le script (bash, `curl` et `python3` ; ni PowerShell ni Azure CLI) lit `ORG_ENTRA_CLIENT_ID` et `ORG_SHAREPOINT_SITE` dans `.env.azure`, puis affiche un code à saisir sur une page Microsoft. Connectez-vous avec un compte administrateur général ou administrateur SharePoint, qui doit aussi être **administrateur du site** (Centre d'administration SharePoint › Sites actifs › le site › Appartenance). Microsoft demande d'accepter « Microsoft Graph Command Line Tools » avec le contrôle total des sites : ce droit sert au script le temps de sa connexion ; l'application, elle, ne reçoit que l'écriture sur ce seul site.
     À la main : PnP PowerShell, `Grant-PnPAzureADAppSitePermission -AppId <ORG_ENTRA_CLIENT_ID> -DisplayName "Gestion Association" -Site <adresse du site> -Permissions Write`, ou Microsoft Graph, `POST /sites/{id du site}/permissions` avec `{"roles":["write"],"grantedToIdentities":[{"application":{"id":"<ORG_ENTRA_CLIENT_ID>","displayName":"Gestion Association"}}]}`.
     Variante sans cette étape, mais beaucoup plus large (tous les sites du tenant) : permission d'application `Files.ReadWrite.All` ou `Sites.ReadWrite.All`. Une fois le droit sur le site accordé et la sauvegarde vérifiée, retirez-les de l'inscription (« Révoquer le consentement de l'administrateur », puis « Supprimer l'autorisation ») : `Mail.Send` et `Sites.Selected` suffisent comme permissions de type « Application ».
  3. Redéployez, puis Administration › Sauvegarde › « Sauvegarder maintenant ». Un refus s'affiche en clair et dit où agir, d'après les permissions que porte le jeton de l'application : aucune permission sur les fichiers (à ajouter dans Entra ID, avec le consentement), `Sites.Selected` sans droit sur le site (étape 2), ou refus de SharePoint lui-même ; la réponse de Microsoft Graph est rappelée entre parenthèses. Une permission ajoutée après un premier essai est prise en compte au clic suivant, sans redémarrer : l'application redemande un jeton quand le sien est refusé (Microsoft peut mettre quelques minutes à délivrer la nouvelle permission).
  4. Dans SharePoint, **réservez le dossier `Sauvegardes_Application` aux administrateurs** : les fichiers contiennent les mots de passe de l'onglet Administratif et la comptabilité en clair, et son sous-dossier `Comptabilite` reçoit les justificatifs de la comptabilité (tickets de caisse, factures). Le mieux est de le faire **avant la première sauvegarde** : créez vous-même le dossier `Sauvegardes_Application` à la racine de la bibliothèque (l'application le réutilise), puis sélectionnez-le › « … » › **Gérer l'accès** › « … » › **Paramètres avancés** › **Arrêter l'héritage des autorisations** ; cochez ensuite les groupes Membres et Visiteurs du site › **Supprimer les autorisations des utilisateurs**, et ne laissez que les propriétaires (ou accordez « Contrôle total » aux seuls administrateurs). L'application continue d'y écrire : son droit ne dépend pas des autorisations du dossier.
  - Réglages dans `backend/src/main/resources/application.yml` (`asso.backup`) : `sharepoint-folder` (`Sauvegardes_Application`), `cron` (`0 15 3 * * *`, heure de Paris), `keep` (`30`), `scheduler-enabled` (`false` = aucune sauvegarde programmée).
- Après l'ajout de permissions, chacun doit **se déconnecter puis se reconnecter** une fois.
- Coût indicatif : PostgreSQL B1ms ≈ 15 €/mois, Container Apps et ACR Basic quelques euros par mois.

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
  (« Installer l'application pour votre association »). Le nom et le logo qu'une association y met restent les siens ;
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
