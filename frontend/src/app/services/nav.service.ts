import { Injectable, NgZone } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { Subject } from 'rxjs';
import { AppStateService, TabId, NavDevice } from './app-state.service';
import { AppearanceService } from './appearance.service';
import { NavLayoutData, NavMenuSeed, NavMoves, buildNavLayout, moveInNavLayout, navLayoutMoves, navLayoutOrder } from '../utils/nav-layout';
import { PersonalNavLayout, mergePersonalNav } from '../utils/nav-personal';
import { screenLoader } from '../../modules';

export type PageId = 'home' | 'planning' | 'people' | 'resources' | 'comms' | 'festival' | 'bureau' | 'admin' | 'settings';

/** Sous-rubrique telle qu'elle est déclarée ci-dessous ; {@link SubDef} y ajoute sa rubrique d'origine et sa clé. */
interface SubSeed {
  /** Absente sur smartphone (voir `allowed`) : pas proposée dans le bloc « Smartphone » de l'organisation des menus */
  desktopOnly?: boolean;
  id: string;
  /** Libellé affiché : celui choisi par les administrateurs, sinon le libellé d'origine (écrit ici) */
  label: string;
  icon: string;
  /** Ancien identifiant d'onglet : sert au chargement des données et aux liens directs */
  tab?: TabId;
  /** Clé de masquage de la présentation Tableau, indépendante de celle de l'onglet */
  boardKey?: string;
  /** Sous-rubrique réservée (ex. Gym : bureau) ou désactivable (Messagerie) */
  allowed?: () => boolean;
  /** Ne quitte pas sa rubrique : l'onglet qui porte les réglages des menus reste dans Administration */
  pinned?: boolean;
}

/** Sous-rubrique (onglet) : un écran de l'application. */
export interface SubDef extends SubSeed {
  /** Rubrique d'ORIGINE : avec `id`, c'est l'identité de l'écran (adresse, droits, masquage), où qu'il soit affiché */
  readonly page: PageId;
  /** « rubrique:sous-rubrique » (rubrique d'origine) : clé des réglages (masquage, ordre, menu d'affichage, libellé) */
  readonly key: string;
  /** Libellé d'origine, rappelé dans les réglages quand les administrateurs en ont choisi un autre */
  readonly defaultLabel: string;
}

interface PageSeed {
  id: PageId;
  /** Libellé affiché : celui choisi par les administrateurs, sinon le libellé d'origine (écrit ici) */
  label: string;
  icon: string;
  subs: SubSeed[];
  /** Rubrique du groupe « Bureau » de la barre latérale */
  staff?: boolean;
  /** Absente des barres de navigation (ouverte depuis le menu du compte) */
  hidden?: boolean;
  /** La barre d'onglets en haut de la page s'affiche même avec un seul onglet (menu appelé à en recevoir d'autres) */
  tabsAlways?: boolean;
  /** Rubrique réservée : ses sous-rubriques le restent dans n'importe quel menu */
  allowed?: () => boolean;
}

/**
 * Rubrique. Elle joue deux rôles, à ne pas confondre :
 *  - rubrique d'ORIGINE de ses sous-rubriques (`subs`) : identité et droits des écrans, jamais modifiés ;
 *  - MENU d'affichage : les onglets que les administrateurs y ont rangés ({@link NavService.menuSubs}), qui peuvent
 *    venir d'autres rubriques.
 */
export interface PageDef extends PageSeed {
  subs: SubDef[];
  readonly defaultLabel: string;
}

/** Organisation des menus d'un appareil, avec les objets de NavService (tableaux gardés tant que les réglages ne changent pas). */
interface Layout {
  order: string[];
  moves: NavMoves;
  /** Ordinateur : organisation personnelle appliquée par-dessus (absente : celle des administrateurs) */
  personal?: PersonalNavLayout;
  signature: string;
  /** La même organisation, en clés (utils/nav-layout) : point de départ d'un déplacement */
  data: NavLayoutData;
  main: PageDef[];
  staff: PageDef[];
  subs: Map<string, SubDef[]>;
  menuOf: Map<string, PageId>;
}

/**
 * Navigation de l'application : rubriques de la barre latérale (et de la barre du bas sur smartphone), sous-rubriques,
 * adresse « #/rubrique/sous-rubrique » (les boutons précédent / suivant du navigateur fonctionnent). À l'ouverture,
 * sans écran désigné par l'adresse, un administrateur arrive sur Administration › Vue d'ensemble et les autres sur
 * l'Accueil (voir {@link arrive}).
 * Les droits affichés ici ne sont qu'une commodité : le serveur vérifie toujours les droits.
 *
 * IDENTITÉ et AFFICHAGE d'un écran sont deux choses distinctes :
 *  - identité : `page` (rubrique d'origine) + `sub` — c'est l'adresse `#/page/sub`, la clé « page:sub » des réglages, ce
 *    que reçoit `go(page, sub)`, ce que lisent le `ngSwitch` de la coquille, `loadFor`, `fabAction`, les liens directs.
 *    Elle ne change jamais ;
 *  - affichage : `menu` — le menu dans lequel les administrateurs ont rangé l'onglet, séparément pour l'ordinateur et
 *    le smartphone (Administration › Accès et affichage : `state.navMoves`). C'est lui que suivent la surbrillance du
 *    menu latéral et de la barre du bas, la barre d'onglets, le fil de la barre du haut et le glissement entre onglets.
 *    Sans réglage, le menu d'un onglet est sa rubrique d'origine.
 *    Sur ORDINATEUR, une seconde couche s'y ajoute : chacun range son propre menu latéral en glissant ses lignes
 *    (`shell/side-reorder.directive.ts`, {@link arrange}) ; son organisation PERSONNELLE (préférences de l'ordinateur,
 *    `AppearanceService.navLayout`) remplace alors pour lui celle des administrateurs, jusqu'à « Rétablir mon menu »
 *    ({@link resetArrangement}). Libellés, onglets masqués et droits restent ceux de tous. Le smartphone, et l'écran
 *    « Menus et onglets » des administrateurs (qui lit `state.navOrders` / `state.navMoves`), ne la suivent pas.
 * `visibleSubs(menu)` et `menuSubs(menu)` rendent donc des onglets qui peuvent venir d'autres rubriques : pour en ouvrir
 * un, toujours `go(s.page, s.id)` ; pour savoir s'il est affiché, `isCurrent(s)`.
 *
 * Ce qui ne se déplace pas : l'Accueil (un écran à lui seul, sans onglet) ; Paramètres (ouvert depuis le menu du
 * compte : ni lui ni ses onglets ne bougent, seuls leurs libellés se règlent) ; « Accès et affichage » (`pinned`), qui
 * porte ces réglages et reste dans Administration. Les libellés (`label`) sont ceux choisis par les administrateurs
 * (`state.navLabels`), sinon ceux d'origine (`defaultLabel`).
 *
 * Toute rubrique ou sous-rubrique ajoutée ici s'ajoute aussi au catalogue du serveur (`settings/NavCatalog.java`,
 * vérifié par `NavLayoutTests`).
 */
@Injectable({ providedIn: 'root' })
export class NavService {
  readonly pages: PageDef[];
  private readonly pagesById = new Map<string, PageDef>();
  private readonly subsByKey = new Map<string, SubDef>();
  /** Les sauvegardes et les changements de saison concernent aussi les données des écrans non construits. */
  private readonly catalog = new Map<string, SubDef>();
  /** Rubriques vues comme des menus à organiser (utils/nav-layout) */
  readonly menuSeeds: NavMenuSeed[];

  /** Adresse demandée (lue dans l'adresse, ou reçue par {@link go}) : l'écran affiché s'en déduit, voir {@link screen} */
  private wantedPage: PageId = 'home';
  private wantedSub = '';
  /**
   * Écran d'arrivée pas encore choisi : l'application vient de s'ouvrir sans que l'adresse désigne un écran précis, et
   * le rôle n'est pas encore connu ({@link arrive}). Tant que c'est le cas, la coquille n'affiche aucun écran (boîte de
   * chargement) ni menu en surbrillance : l'Accueil n'est pas entrevu avant l'écran d'arrivée d'un administrateur.
   */
  arriving = false;
  /** Émis à chaque changement de rubrique ou de sous-rubrique (chargement des données, remise en haut de page) */
  readonly changed = new Subject<{ page: PageId; sub: string }>();

  constructor(private state: AppStateService, zone: NgZone, private appearance: AppearanceService) {
    const bureau = () => this.state.isBureau;
    const admin = () => this.state.isAdmin;
    const seeds: PageSeed[] = [
      { id: 'home', label: 'Accueil', icon: 'home', subs: [] },
      {
        id: 'planning', label: 'Planning', icon: 'calendar', subs: [
          { id: 'list', label: 'Liste', icon: 'list', tab: 'planning' },
          { id: 'timeline', label: 'Chronologie', icon: 'gantt', tab: 'planning' },
          { id: 'upcoming', label: 'À venir', icon: 'clock', tab: 'upcoming', boardKey: 'board:upcoming' },
          { id: 'todo', label: 'À faire', icon: 'check', tab: 'todo', boardKey: 'board:todo' }
        ]
      },
      {
        id: 'people', label: 'Présences', icon: 'users', tabsAlways: true, subs: [
          { id: 'presences', label: 'Présences', icon: 'check', tab: 'members' }
        ]
      },
      {
        id: 'resources', label: 'Ressources', icon: 'folder', subs: [
          { id: 'stocks', label: 'Stocks', icon: 'box', tab: 'stocks' },
          { id: 'docs', label: 'Documents', icon: 'file' },
          { id: 'cr', label: 'Comptes rendus', icon: 'note', tab: 'cr' },
          { id: 'admin', label: 'Administratif', icon: 'key', tab: 'admin' },
          { id: 'notes', label: 'Notes', icon: 'edit', tab: 'notes' }
        ]
      },
      {
        id: 'comms', label: 'Échanges', icon: 'chat', subs: [
          { id: 'chat', label: 'Messagerie', icon: 'chat', allowed: () => this.state.chatEnabled && !this.state.me?.viewAsUser },
          { id: 'polls', label: 'Sondages', icon: 'poll', tab: 'polls' },
          { id: 'messages', label: 'Messages', icon: 'msg' },
          { id: 'photos', label: 'Photos', icon: 'image' }
        ]
      },
      // Fête patronale : toujours visible des administrateurs (profil affiché), pour préparer l'espace avant de l'ouvrir
      {
        id: 'festival', label: 'Fête patronale', icon: 'calendar', allowed: () => this.state.festivalEnabled || this.state.isAdmin, subs: [
          { id: 'participants', label: 'Participants', icon: 'users' },
          { id: 'stocks', label: 'Stocks', icon: 'box' },
          { id: 'administrative', label: 'Administratif', icon: 'key' }
        ]
      },
      {
        id: 'bureau', label: 'Espace bureau', icon: 'briefcase', staff: true, allowed: bureau, subs: [
          { id: 'overview', label: 'Suivi', icon: 'briefcase' },
          { id: 'events', label: 'Événements', icon: 'calendar', tab: 'events' },
          { id: 'adherents', label: 'Adhérents', icon: 'users', tab: 'adherents' },
          { id: 'gym', label: 'Gym', icon: 'dumbbell', tab: 'gym' },
          // Comptabilité : pour le bureau, absente tant qu'un administrateur ne la lui a pas ouverte en affichant cet
          // onglet (« Menus et onglets » ; masqué sur les deux appareils : fermée) ; les administrateurs l'ont toujours
          { id: 'accounting', label: 'Comptabilité', icon: 'euro', allowed: () => this.state.accountingAccess },
          { id: 'messages', label: 'Messages', icon: 'pin' },
          { id: 'email', label: 'E-mail groupé', icon: 'send' }
        ]
      },
      {
        id: 'admin', label: 'Administration', icon: 'shield', staff: true, allowed: admin, subs: [
          { id: 'overview', label: 'Vue d\'ensemble', icon: 'poll' },
          // Identité de l'association (nom, sigle, logo, texte d'accueil) : réglage commun à tous, pas une préférence personnelle
          { id: 'identity', label: 'Identité', icon: 'id' },
          { id: 'accounts', label: 'Comptes et bureau', icon: 'users' },
          { id: 'access', label: 'Accès et affichage', icon: 'eye', pinned: true },
          { id: 'mail', label: 'E-mails', icon: 'msg' },
          { id: 'season', label: 'Saison et seuils', icon: 'calendar' },
          { id: 'backup', label: 'Sauvegarde', icon: 'cloud' },
          { id: 'security', label: 'Sécurité', icon: 'lock', tab: 'security' },
          { id: 'history', label: 'Historique', icon: 'history', tab: 'history' }
        ]
      },
      {
        id: 'settings', label: 'Paramètres', icon: 'sliders', hidden: true, subs: [
          { id: 'appearance', label: 'Apparence', icon: 'sun' },
          { id: 'notifications', label: 'Notifications', icon: 'bell' }
        ]
      }
    ];
    this.pages = seeds.map((p) => {
      const subs = p.subs.map((sub) => ({ ...sub, page: p.id, key: `${p.id}:${sub.id}`, defaultLabel: sub.label }));
      subs.forEach((sub) => this.catalog.set(sub.key, sub));
      return { ...p, defaultLabel: p.label, subs: subs.filter(sub => screenLoader(sub.key) !== null) };
    });
    for (const p of this.pages) {
      this.pagesById.set(p.id, p);
      p.subs.forEach((sub) => this.subsByKey.set(sub.key, sub));
    }
    this.menuSeeds = this.pages.map((p) => ({
      id: p.id, staff: !!p.staff, listed: !p.hidden, holdsTabs: this.canHoldTabs(p),
      tabs: p.subs.map((sub) => ({ key: sub.key, movable: this.isMovable(sub) }))
    }));
    window.addEventListener('hashchange', () => zone.run(() => {
      this.arriving = false;
      this.readHash(true);
    }));
    this.readHash(false);
    this.arriving = !this.addressNamesScreen();
    // Réglages reçus ou modifiés : libellés choisis, et la rubrique affichée peut ne plus être disponible
    state.settingsApplied.subscribe(() => {
      this.applyLabels();
      this.ensureAllowed();
    });
    appearance.deviceChanged.subscribe(() => this.ensureAllowed());
  }

  // ===== Libellés =====

  /** Libellés choisis par les administrateurs, sinon ceux d'origine : posés sur les rubriques et sous-rubriques elles-mêmes. */
  applyLabels(): void {
    const labels = this.state.navLabels;
    for (const p of this.pages) {
      p.label = labels[p.id]?.trim() || p.defaultLabel;
    }
    for (const sub of this.catalog.values()) {
      sub.label = labels[sub.key]?.trim() || sub.defaultLabel;
    }
  }

  /** Libellé affiché d'une rubrique (« Paramètres », ou le nom choisi par les administrateurs). */
  labelOf(page: PageId): string {
    return this.pagesById.get(page)?.label ?? page;
  }

  /** « Menu › Onglet » d'un écran, avec les libellés affichés et le menu où il est rangé (textes d'aide, infobulles). */
  pathLabel(page: PageId, sub: string): string {
    const def = this.catalog.get(`${page}:${sub}`);
    if (def && !this.subsByKey.has(def.key)) return def.label;
    return def ? `${this.labelOf(this.menuOf(def))} › ${def.label}` : this.labelOf(page);
  }

  /** Libellé affiché de l'écran d'un ancien onglet (liens directs : « Stocks », ou le nom choisi par les administrateurs). */
  labelOfTab(tab: TabId): string | undefined {
    if (tab === 'planning') {
      // Désigne le Planning entier, pas l'une de ses présentations
      return this.labelOf('planning');
    }
    for (const sub of this.catalog.values()) {
      if (sub.tab === tab) {
        return sub.label;
      }
    }
    return undefined;
  }

  // ===== Organisation des menus (ordre, onglets rangés dans un autre menu) =====

  private readonly layouts: { [device in NavDevice]?: Layout } = {};

  /**
   * Organisation des menus d'un appareil, d'après les réglages des administrateurs et, sur ordinateur, le rangement
   * personnel de la personne. Recalculée seulement quand ils changent : les tableaux rendus sont les mêmes d'un appel
   * à l'autre (listes `*ngFor` : une liste recréée fait perdre des clics dans le menu).
   */
  private layout(device: NavDevice = this.state.navDevice): Layout {
    const order = this.state.navOrders[device];
    const moves = this.state.navMoves[device];
    const personal = device === 'desktop' ? this.appearance.navLayout : undefined;
    let cached = this.layouts[device];
    if (cached && cached.order === order && cached.moves === moves && cached.personal === personal) {
      return cached;
    }
    const signature = JSON.stringify([order, moves, personal]);
    if (cached?.signature === signature) {
      // Réglages ou préférences relus sans changement : mêmes tableaux
      cached.order = order;
      cached.moves = moves;
      cached.personal = personal;
      return cached;
    }
    const merged = personal ? mergePersonalNav(order, moves, personal) : { order, moves };
    const data = buildNavLayout(this.menuSeeds, merged.order, merged.moves);
    cached = {
      order, moves, personal, signature, data,
      main: data.main.map((id) => this.pagesById.get(id)!),
      staff: data.staff.map((id) => this.pagesById.get(id)!),
      subs: new Map(Object.entries(data.tabs).map(([menu, keys]) => [menu, keys.map((key) => this.subsByKey.get(key)!)])),
      menuOf: new Map(Object.entries(data.tabs).flatMap(([menu, keys]) => keys.map((key) => [key, menu as PageId] as [string, PageId])))
    };
    this.layouts[device] = cached;
    return cached;
  }

  /** Menus d'un groupe (menu principal ou « Bureau »), dans l'ordre choisi par les administrateurs — tous, même vides. */
  orderedPages(staff: boolean, device: NavDevice = this.state.navDevice): PageDef[] {
    const layout = this.layout(device);
    return staff ? layout.staff : layout.main;
  }

  /**
   * Tous les onglets rangés dans un menu, dans l'ordre choisi par les administrateurs, sans tenir compte des droits :
   * ils peuvent venir d'autres rubriques (voir {@link SubDef.page}).
   */
  menuSubs(menu: PageId, device: NavDevice = this.state.navDevice): SubDef[] {
    return this.layout(device).subs.get(menu) ?? this.pagesById.get(menu)?.subs ?? [];
  }

  /** Menu dans lequel un onglet est affiché (sa rubrique d'origine tant que les administrateurs ne l'ont pas déplacé). */
  menuOf(sub: SubDef, device: NavDevice = this.state.navDevice): PageId {
    return this.layout(device).menuOf.get(sub.key) ?? sub.page;
  }

  /** Menu qui affiche l'écran « rubrique:sous-rubrique » (pastilles : messages non lus sur le menu de la Messagerie…). */
  menuOfKey(key: string): PageId | undefined {
    const sub = this.subsByKey.get(key);
    return sub && this.menuOf(sub);
  }

  // ===== Menu latéral rangé par la personne (ordinateur) =====

  /** La personne peut ranger son menu latéral ici (ordinateur, hors « Vue comme un utilisateur »). */
  get canArrange(): boolean {
    return this.appearance.canArrangeNav && !!this.state.me;
  }

  /** La personne a rangé son menu : « Rétablir mon menu » est proposé. */
  get arranged(): boolean {
    return !!this.appearance.navLayout;
  }

  /** Organisation affichée sur l'ordinateur, en clés : menus de chaque groupe et onglets de chaque menu (tous, même non visibles). */
  get desktopLayout(): NavLayoutData {
    return this.layout('desktop').data;
  }

  /** Libellé affiché d'un menu (« planning ») ou d'un onglet (« planning:todo »). */
  labelOfKey(key: string): string {
    return this.subsByKey.get(key)?.label ?? this.labelOf(key as PageId);
  }

  /**
   * Déplace un menu dans son groupe (`menu` absent) ou un onglet dans un menu, devant `before` (absent : à la fin),
   * dans le menu latéral de la PERSONNE — mêmes règles que pour les administrateurs (`moveInNavLayout`). Appliqué tout
   * de suite et enregistré avec ses préférences de l'ordinateur ; revenue exactement à l'organisation des
   * administrateurs, la personne la suit de nouveau. Faux : déplacement interdit ou sans effet.
   */
  arrange(key: string, menu: string | null, before: string | null): boolean {
    if (!this.canArrange) {
      return false;
    }
    const next = moveInNavLayout(this.menuSeeds, this.desktopLayout, key, menu, before);
    if (!next) {
      return false;
    }
    const base = buildNavLayout(this.menuSeeds, this.state.navOrders.desktop, this.state.navMoves.desktop);
    this.saveArrangement(JSON.stringify(next) === JSON.stringify(base) ? null : { order: navLayoutOrder(next), moves: navLayoutMoves(next) });
    return true;
  }

  /** « Rétablir mon menu » : la personne revoit l'organisation réglée par les administrateurs. */
  resetArrangement(): void {
    if (this.canArrange && this.arranged) {
      this.saveArrangement(null);
      this.state.showToast('Menu rétabli');
    }
  }

  private saveArrangement(layout: PersonalNavLayout | null): void {
    this.appearance.setNavLayout(layout, (error) => {
      this.state.onWriteError(error as HttpErrorResponse);
      this.ensureAllowed();
    });
    // L'écran affiché ne change pas (identité), mais son menu peut avoir changé
    this.ensureAllowed();
  }

  /** Menu qui peut recevoir des onglets : tous, sauf l'Accueil (un écran à lui seul) et Paramètres (hors menu). */
  canHoldTabs(p: PageDef): boolean {
    return !p.hidden && p.subs.length > 0;
  }

  /** Onglet qui peut être rangé dans un autre menu : tous, sauf ceux de Paramètres et celui qui porte ces réglages. */
  isMovable(sub: SubDef): boolean {
    return !sub.pinned && !this.pagesById.get(sub.page)!.hidden;
  }

  // ===== Écran affiché : identité (page, sub) et menu d'affichage =====

  /**
   * Écran affiché, d'après l'adresse demandée : l'onglet demandé s'il est visible, sinon le premier onglet visible du
   * menu où il est rangé (ou du menu demandé, quand l'adresse ne nomme pas d'onglet) ; null : l'Accueil. Recalculé à
   * chaque lecture : droits, onglets masqués et organisation peuvent changer sans que l'adresse change.
   */
  private get screen(): SubDef | null {
    const wanted = this.subsByKey.get(`${this.wantedPage}:${this.wantedSub}`);
    if (wanted && this.subVisible(wanted)) {
      return wanted;
    }
    return this.visibleSubs(wanted ? this.menuOf(wanted) : this.wantedPage)[0] ?? null;
  }

  /** Rubrique d'ORIGINE de l'écran affiché (identité, avec {@link sub}) ; pour le menu où il est affiché : {@link menu}. */
  get page(): PageId {
    return this.screen?.page ?? 'home';
  }

  /** Sous-rubrique affichée (vide pour l'Accueil). */
  get sub(): string {
    return this.screen?.id ?? '';
  }

  /** Rubrique d'origine de l'écran affiché. */
  get current(): PageDef {
    return this.pagesById.get(this.page)!;
  }

  get currentSub(): SubDef | undefined {
    return this.screen ?? undefined;
  }

  /** Menu dans lequel l'écran affiché est rangé : celui que montrent le menu latéral, la barre du bas et la barre d'onglets. */
  get menu(): PageId {
    const screen = this.screen;
    return screen ? this.menuOf(screen) : 'home';
  }

  get currentMenu(): PageDef {
    return this.pagesById.get(this.menu)!;
  }

  /** Cet onglet est l'écran affiché. */
  isCurrent(sub: SubDef): boolean {
    return this.screen === sub;
  }

  /** L'écran « rubrique:sous-rubrique » est proposé à la personne (droits, masquage), où qu'il soit rangé. */
  isVisible(page: PageId, sub: string): boolean {
    const def = this.subsByKey.get(`${page}:${sub}`);
    return !!def && this.subVisible(def);
  }

  /** Rubriques de la barre latérale et de la barre du bas (tous les membres). */
  get mainPages(): PageDef[] {
    return this.orderedPages(false).filter((p) => this.pageAvailable(p));
  }

  /** Rubriques du groupe « Bureau » qui ont au moins un onglet à montrer au profil affiché. */
  get staffPages(): PageDef[] {
    return this.orderedPages(true).filter((p) => this.pageAvailable(p));
  }

  /**
   * Onglets visibles d'un menu (par défaut : celui de l'écran affiché), dans l'ordre choisi : ceux masqués par les
   * administrateurs restent visibles pour eux (grisés). Ils peuvent venir d'autres rubriques : ouvrir par
   * `go(s.page, s.id)`.
   */
  visibleSubs(menu: PageId = this.menu): SubDef[] {
    return this.menuSubs(menu).filter((s) => this.subVisible(s));
  }

  /**
   * Onglet proposé à la personne : droits de sa rubrique d'ORIGINE (un onglet du bureau le reste dans n'importe quel
   * menu) et les siens, et non masqué (sauf pour les administrateurs). Tant que les droits ne sont pas connus (tout
   * premier affichage), la rubrique d'origine n'est pas vérifiée : l'écran de l'adresse est gardé, puis revérifié.
   */
  private subVisible(s: SubDef): boolean {
    return (!this.state.me || this.pageAllowed(this.pagesById.get(s.page)!)) && (!s.allowed || s.allowed())
      && (this.state.isAdmin || !this.isMasked(s));
  }

  /**
   * La barre d'onglets en haut de la page (smartphone, menu latéral réduit) : dès deux onglets visibles dans le menu
   * affiché, ou dès un seul pour un menu marqué {@link PageDef.tabsAlways}.
   */
  get hasTabBar(): boolean {
    const count = this.visibleSubs().length;
    return count > 1 || (count === 1 && !!this.currentMenu.tabsAlways);
  }

  /** Sous-rubrique masquée pour les autres utilisateurs (Administration › Accès et affichage). */
  isMasked(sub: SubDef, device: NavDevice = this.state.navDevice): boolean {
    return this.isMaskable(sub.page) && this.state.hiddenNavs[device].includes(sub.key);
  }

  isBoardMasked(sub = this.currentSub, device: NavDevice = this.state.navDevice): boolean {
    return !!sub?.boardKey && this.state.hiddenNavs[device].includes(sub.boardKey);
  }

  /** Le bouton, les liens directs et l'aide attendent les réglages avant de proposer un tableau aux membres. */
  isBoardVisible(page: PageId = this.page, sub = this.sub): boolean {
    const def = this.subsByKey.get(`${page}:${sub}`);
    return !!def?.boardKey && this.subVisible(def)
      && (this.state.isAdmin || (this.state.settingsLoaded && !this.isBoardMasked(def)));
  }

  /** Liens externes du menu latéral : une seule clé de masquage, sans écran ni onglet à déplacer. */
  readonly microsoftKey = 'microsoft:links';

  get microsoftMasked(): boolean {
    return this.state.hiddenNavs.desktop.includes(this.microsoftKey);
  }

  /**
   * Rubrique d'origine dont les sous-rubriques peuvent être masquées, chacune séparément : toutes, sauf l'Administration
   * (réservée aux administrateurs, pour qui rien n'est masqué) et les Paramètres personnels.
   */
  isMaskable(page: PageId): boolean {
    return page !== 'admin' && page !== 'settings';
  }

  private pageAllowed(p: PageDef): boolean {
    return !p.allowed || p.allowed();
  }

  /**
   * Menu à montrer : l'Accueil, ou un menu où il reste au moins un onglet visible pour la personne (ils peuvent tous
   * avoir été masqués, ou déplacés ailleurs). Un menu du bureau qui ne contient que des onglets ouverts à tous est
   * donc montré à tous ; un menu ouvert à tous qui ne contient que des onglets réservés ne l'est qu'à ceux qui y ont droit.
   */
  private pageAvailable(p: PageDef): boolean {
    return p.subs.length === 0 || this.visibleSubs(p.id).some((s) => this.pageAllowed(this.pagesById.get(s.page)!));
  }

  /** Navigation en cours par un lien qui a posé un filtre (voir {@link goFiltered}) : les filtres ne sont pas remis à zéro */
  keepFilters = false;

  /**
   * Ouvre un écran en gardant les filtres que l'appelant vient de poser (liens « tâches en retard », « cotisations en
   * attente »…). Toute autre arrivée sur un écran remet ses filtres à zéro (AppComponent.resetFilters).
   */
  goFiltered(page: PageId, sub?: string): void {
    this.keepFilters = true;
    try {
      this.go(page, sub);
    } finally {
      this.keepFilters = false;
    }
  }

  /**
   * Ouvre un écran par son identité (`go('bureau', 'messages')` : rubrique d'origine et sous-rubrique, où qu'il soit
   * rangé), ou un menu sur son premier onglet (`go('planning')`, clic dans le menu). Écran réservé ou masqué : premier
   * onglet visible du même menu, sinon l'Accueil. Chaque écran ouvert ajoute une entrée à l'historique du navigateur,
   * numérotée (`orgNav`) : « retour » revient à l'écran précédent (voir {@link back}).
   */
  go(page: PageId, sub?: string): void {
    this.arriving = false;
    const from = this.hash;
    this.wantedBoard = undefined;
    this.wantedPage = this.pagesById.has(page) ? page : 'home';
    // Sans sous-rubrique demandée (clic dans le menu) : toujours la première
    this.wantedSub = sub ?? '';
    const target = this.hash;
    if (target !== from) {
      const entry = { ...(history.state ?? {}), orgNav: this.depth + 1 };
      if (entry.orgOverlay) {
        // Écran ouvert depuis une fenêtre ou un menu (smartphone sans CloseWatcher) : l'entrée d'historique de cette
        // fenêtre devient celle du nouvel écran (AppComponent.syncOverlayHistory ne la retire pas)
        delete entry.orgOverlay;
        history.replaceState(entry, '', target);
      } else {
        history.pushState(entry, '', target);
      }
    }
    this.readHash(true);
  }

  /** Un lien peut demander le tableau avant que le profil et les réglages soient connus. */
  private wantedBoard?: boolean;

  boardFirst(sub = this.currentSub, device: NavDevice = this.state.navDevice): boolean {
    return !!sub?.boardKey && this.state.boardFirst[device].includes(sub.boardKey);
  }

  get boardView(): boolean {
    return (this.wantedBoard ?? this.boardFirst()) && this.isBoardVisible();
  }

  /** Présentation du même écran : changer de vue garde la recherche et ne crée pas d'étape de navigation. */
  setBoard(show: boolean): void {
    if (this.boardView === show || !this.isBoardVisible()) return;
    this.wantedBoard = show;
    history.replaceState(history.state, '', this.hash);
  }

  /** Adresse de l'écran affiché : toujours celle de son identité (rubrique d'origine), quel que soit son menu. */
  private get hash(): string {
    const screen = this.screen;
    if (!screen) return '#/home';
    const view = this.wantedBoard != null && this.isBoardVisible(this.wantedPage, this.wantedSub)
      ? (this.wantedBoard ? '/board' : '/list') : '';
    return `#/${screen.page}/${screen.id}${view}`;
  }

  /** Nombre d'écrans ouverts avant celui-ci depuis l'arrivée dans l'application (0 : premier écran). */
  private get depth(): number {
    const n = (history.state as { orgNav?: unknown } | null)?.orgNav;
    return typeof n === 'number' && n > 0 ? n : 0;
  }

  /** Un écran précède celui-ci : le geste / bouton retour du téléphone y revient au lieu de retourner à l'Accueil. */
  get canGoBack(): boolean {
    return this.depth > 0;
  }

  /** Retour à l'écran précédent (bouton masqué `.nav-back-hook`, cliqué par l'application Android). */
  back(): void {
    if (this.canGoBack) {
      history.back();
    }
  }

  // ===== Écran d'arrivée (ouverture de l'application, changement de compte) =====

  /**
   * L'adresse lue à l'ouverture désigne un écran précis, qui est alors affiché comme avant : lien d'un e-mail ou d'une
   * notification (paramètre `ouvrir`, DeepLinkService), ou fragment `#/rubrique[/sous-rubrique]` d'une rubrique connue
   * autre que l'Accueil. `#/home` ne compte que si l'Accueil a été ouvert par le menu (entrée d'historique numérotée,
   * gardée par le navigateur quand la page est rechargée) : celui que l'application écrit elle-même (retour du
   * téléphone, écran réservé remplacé par l'Accueil) ne désigne rien.
   */
  private addressNamesScreen(): boolean {
    if (new URLSearchParams(location.search).has('ouvrir')) {
      return true;
    }
    const page = location.hash.split('/')[1] ?? '';
    return this.pagesById.has(page) && (page !== 'home' || this.depth > 0);
  }

  /**
   * Écran d'arrivée du compte affiché : Administration › Vue d'ensemble pour qui agit en administrateur (donc pas un
   * administrateur en « Vue comme » un membre ou le bureau), si cet écran lui est proposé ; null : l'Accueil.
   */
  private get arrivalScreen(): SubDef | null {
    const overview = this.subsByKey.get('admin:overview');
    return overview && this.state.isAdmin && this.subVisible(overview) ? overview : null;
  }

  /**
   * Ouverture de l'application, une fois le rôle connu (ou `/api/me` resté sans réponse : l'Accueil) : choisit l'écran
   * d'arrivée si l'adresse n'en désignait aucun ({@link arriving}). Sans effet sinon.
   */
  arrive(): void {
    if (this.arriving) {
      this.openArrival();
    }
  }

  /**
   * Affiche l'écran d'arrivée du compte affiché (ouverture de l'application, changement de compte). Il remplace l'écran
   * en place sans ajouter d'entrée à l'historique : à l'ouverture c'est le premier écran (le retour du téléphone mène à
   * l'Accueil, puis quitte). Une adresse sans fragment d'un compte qui arrive sur l'Accueil est laissée telle quelle.
   */
  openArrival(): void {
    this.arriving = false;
    this.wantedBoard = undefined;
    const from = this.screen;
    const arrival = this.arrivalScreen;
    this.wantedPage = arrival?.page ?? 'home';
    this.wantedSub = arrival?.id ?? '';
    const target = this.hash;
    if (location.hash !== target && (location.hash || arrival)) {
      history.replaceState(history.state, '', target);
    }
    this.syncLegacyTab();
    if (this.screen !== from) {
      this.changed.next({ page: this.page, sub: this.sub });
    }
  }

  /** Ouvre l'écran correspondant à un ancien onglet (liens directs des e-mails, notifications). Faux s'il n'est pas disponible. */
  goTab(tab: TabId): boolean {
    for (const menu of [...this.orderedPages(false), ...this.orderedPages(true)]) {
      const visible = this.visibleSubs(menu.id);
      const sub = visible.find((s) => s.tab === tab);
      if (sub) {
        // « planning » désigne le Planning sans préciser sa présentation : son menu s'ouvre sur son premier onglet,
        // sauf si un onglet d'une autre rubrique y a été rangé en tête
        const first = visible[0];
        this.go(sub.page, tab === 'planning' && first.page === sub.page ? first.id : sub.id);
        return true;
      }
    }
    return false;
  }

  /**
   * Après un changement de profil, de compte, d'onglets masqués ou d'organisation des menus : l'écran affiché n'est plus
   * disponible (premier onglet visible du même menu, sinon l'Accueil). L'adresse est remplacée, sans ajouter d'entrée à
   * l'historique, et les données du nouvel écran sont chargées. Sans effet tant que les droits ne sont pas connus.
   * Tant que les réglages ne sont pas reçus (messagerie activée, onglets masqués, organisation), seule la rubrique
   * réservée est quittée : choisir déjà une sous-rubrique écarterait celle demandée (ex. Échanges › Messagerie au
   * rechargement).
   */
  ensureAllowed(): void {
    if (!this.state.me) {
      return;
    }
    if (!this.state.settingsLoaded && this.pageAllowed(this.pagesById.get(this.wantedPage)!)) {
      this.syncLegacyTab();
      return;
    }
    const target = this.hash;
    if (location.hash && location.hash !== target) {
      // Tableau masqué sur l'onglet en cours : passer en liste sans remettre à zéro les filtres communs.
      const sameTab = this.wantedBoard && this.isVisible(this.wantedPage, this.wantedSub);
      history.replaceState(history.state, '', target);
      this.readHash(!sameTab);
    } else {
      this.syncLegacyTab();
    }
  }

  private readHash(emit: boolean): void {
    const [, rawPage = 'home', rawSub, view] = location.hash.split('/');
    const shown = this.screen;
    this.wantedPage = this.pagesById.has(rawPage) ? rawPage as PageId : 'home';
    const legacyBoard = rawPage === 'planning' && rawSub === 'board';
    const hasView = (view === 'board' || view === 'list') && this.subsByKey.get(`${rawPage}:${rawSub}`)?.boardKey;
    this.wantedBoard = legacyBoard ? true : hasView ? view === 'board' : undefined;
    if (legacyBoard) {
      this.wantedSub = 'upcoming';
    } else if (rawPage === 'admin' && rawSub === 'bureau') {
      this.wantedSub = 'accounts';
    } else if (rawSub && this.subsByKey.has(`${this.wantedPage}:${rawSub}`)) {
      this.wantedSub = rawSub;
    } else {
      // Adresse sans sous-rubrique (ou inconnue) : celle affichée si c'est la même rubrique, sinon la première du menu
      this.wantedSub = shown && shown.page === this.wantedPage && this.wantedSub ? shown.id : '';
    }
    // Droits ou réglages pas encore connus au tout premier affichage : l'écran est revérifié par ensureAllowed()
    const known = !!this.state.me && this.state.settingsLoaded;
    // Adresse d'un écran réservé ou masqué, ou sans sous-rubrique : remplacée par celle de l'écran affiché
    if (known && location.hash && location.hash !== this.hash) {
      // L'onglet de repli ne doit pas hériter du tableau demandé sur un onglet masqué.
      const screen = this.screen;
      if (screen?.page !== this.wantedPage || screen?.id !== this.wantedSub || !this.isBoardVisible()) {
        this.wantedBoard = undefined;
      }
      this.wantedPage = screen?.page ?? 'home';
      this.wantedSub = screen?.id ?? '';
      history.replaceState(history.state, '', this.hash);
    }
    this.syncLegacyTab();
    if (emit) {
      this.changed.next({ page: this.page, sub: this.sub });
    }
  }

  /** `state.activeTab` (lu par les services d'origine) suit la sous-rubrique affichée. */
  private syncLegacyTab(): void {
    const tab = this.currentSub?.tab;
    if (tab !== 'history') {
      this.state.activeTab = tab ?? 'planning';
    }
  }
}
