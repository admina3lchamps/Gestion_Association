/**
 * Organisation des menus d'un appareil, calculée à partir des deux réglages des administrateurs : l'ordre (liste à plat
 * de clés de menus et d'onglets — les éléments cités d'abord, les autres dans leur ordre d'origine) et les onglets
 * affichés dans un autre menu que le leur (clé de l'onglet → menu). Fonctions sans état, miroir de `NavLayout` côté
 * serveur (qui valide et enregistre) : l'écran des réglages applique un déplacement tout de suite, le serveur refait le
 * même calcul à partir de ce qui est enregistré.
 */

/** Ce qu'il faut savoir d'un menu pour l'organiser (tiré des rubriques de NavService). */
export interface NavMenuSeed {
  id: string;
  /** Groupe « Bureau » (sinon : menu principal) */
  staff: boolean;
  /** Figure dans le menu (faux : Paramètres, ouvert depuis le menu du compte) */
  listed: boolean;
  /** Reçoit des onglets (faux : Accueil, Paramètres) */
  holdsTabs: boolean;
  /** Ses onglets d'origine, dans l'ordre d'origine */
  tabs: { key: string; movable: boolean }[];
}

/** Menus de chaque groupe dans l'ordre affiché, et onglets affichés par menu. */
export interface NavLayoutData {
  main: string[];
  staff: string[];
  tabs: { [menu: string]: string[] };
}

/** Onglets affichés dans un autre menu : clé de l'onglet → menu. */
export type NavMoves = { [tabKey: string]: string };

export function buildNavLayout(menus: NavMenuSeed[], order: string[], moves: NavMoves): NavLayoutData {
  const layout: NavLayoutData = { main: [], staff: [], tabs: {} };
  const byId = new Map(menus.map((m) => [m.id, m]));
  const byDefault = new Map<string, number>();
  let index = 0;
  for (const menu of menus) {
    byDefault.set(menu.id, index++);
    if (menu.listed) {
      (menu.staff ? layout.staff : layout.main).push(menu.id);
      layout.tabs[menu.id] = [];
    }
  }
  for (const menu of menus) {
    for (const tab of menu.tabs) {
      byDefault.set(tab.key, index++);
      if (menu.listed) {
        const target = byId.get(moves[tab.key] ?? '');
        // Déplacement enregistré devenu invalide (menu retiré, onglet qui ne se déplace pas) : rubrique d'origine
        const valid = !!target && target.holdsTabs && tab.movable && target.id !== menu.id;
        layout.tabs[valid ? target.id : menu.id].push(tab.key);
      }
    }
  }
  const rank = new Map<string, number>();
  order.forEach((key) => {
    if (!rank.has(key)) {
      rank.set(key, rank.size);
    }
  });
  const byRank = (a: string, b: string) => (rank.get(a) ?? 1000 + byDefault.get(a)!) - (rank.get(b) ?? 1000 + byDefault.get(b)!);
  layout.main.sort(byRank);
  layout.staff.sort(byRank);
  Object.values(layout.tabs).forEach((list) => list.sort(byRank));
  return layout;
}

/** Menu qui affiche un onglet ; undefined pour un onglet hors menu (Paramètres). */
export function navMenuOf(layout: NavLayoutData, tabKey: string): string | undefined {
  return Object.keys(layout.tabs).find((menu) => layout.tabs[menu].includes(tabKey));
}

/**
 * Organisation après le déplacement d'un menu dans son groupe (`menu` absent) ou d'un onglet dans un menu, devant
 * `before` (absent : à la fin). Rend null si le déplacement n'est pas permis ou ne change rien.
 */
export function moveInNavLayout(menus: NavMenuSeed[], layout: NavLayoutData, key: string, menu: string | null,
                                before: string | null): NavLayoutData | null {
  const next: NavLayoutData = {
    main: [...layout.main], staff: [...layout.staff],
    tabs: Object.fromEntries(Object.entries(layout.tabs).map(([id, keys]) => [id, [...keys]]))
  };
  const moved = menus.find((m) => m.id === key);
  let list: string[];
  if (moved) {
    if (!moved.listed || menu) {
      return null;
    }
    list = moved.staff ? next.staff : next.main;
    list.splice(list.indexOf(key), 1);
  } else {
    const target = menus.find((m) => m.id === menu);
    const current = navMenuOf(layout, key);
    const tab = menus.flatMap((m) => m.tabs).find((t) => t.key === key);
    if (!target || !current || !tab || (target.id !== current && (!target.holdsTabs || !tab.movable))) {
      return null;
    }
    next.tabs[current].splice(next.tabs[current].indexOf(key), 1);
    list = next.tabs[target.id];
  }
  if (before !== null && (before === key || !list.includes(before))) {
    return null;
  }
  list.splice(before === null ? list.length : list.indexOf(before), 0, key);
  return JSON.stringify(next) === JSON.stringify(layout) ? null : next;
}

/** Ordre complet à enregistrer : chaque menu suivi des onglets qu'il affiche. */
export function navLayoutOrder(layout: NavLayoutData): string[] {
  return [...layout.main, ...layout.staff].flatMap((menu) => [menu, ...layout.tabs[menu]]);
}

/** Onglets affichés hors de leur rubrique d'origine (la clé d'un onglet commence par sa rubrique). */
export function navLayoutMoves(layout: NavLayoutData): NavMoves {
  const moves: NavMoves = {};
  for (const [menu, keys] of Object.entries(layout.tabs)) {
    for (const key of keys) {
      if (key.split(':')[0] !== menu) {
        moves[key] = menu;
      }
    }
  }
  return moves;
}
