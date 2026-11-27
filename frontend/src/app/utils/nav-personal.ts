/**
 * Menu latéral rangé par chacun, sur ordinateur : l'organisation PERSONNELLE (`DeviceAppearance.navLayout` des
 * préférences de l'ordinateur) par-dessus celle que les administrateurs règlent pour tous (Administration › Accès et
 * affichage › « Menus et onglets »). Fonctions sans état ; l'organisation elle-même se calcule toujours avec
 * `buildNavLayout` (utils/nav-layout.ts), dont les règles valent pour les deux couches.
 *
 * L'organisation personnelle est une photographie complète (`order`, `moves`) prise au moment où la personne déplace
 * quelque chose : elle remplace, pour elle, l'organisation des administrateurs. Un écran qu'elle ne cite pas (ajouté
 * à l'application depuis) se place là où les administrateurs le rangent, après ce qu'elle cite.
 */
import { NavLayoutData, NavMoves } from './nav-layout';

/** Organisation personnelle du menu de l'ordinateur : même forme que le réglage des administrateurs. */
export interface PersonalNavLayout {
  /** Liste à plat de clés de menus (« planning ») et d'onglets (« planning:todo »), dans l'ordre affiché */
  order: string[];
  /** Onglets affichés dans un autre menu que leur rubrique d'origine : clé de l'onglet → menu */
  moves: NavMoves;
}

/** Ordre et déplacements à donner à `buildNavLayout` : ceux de la personne, complétés par ceux des administrateurs. */
export function mergePersonalNav(order: string[], moves: NavMoves, personal: PersonalNavLayout): PersonalNavLayout {
  const cited = new Set(personal.order);
  const merged: NavMoves = {};
  for (const [tab, menu] of Object.entries(moves)) {
    if (!cited.has(tab)) {
      merged[tab] = menu;
    }
  }
  return { order: [...personal.order, ...order.filter((key) => !cited.has(key))], moves: { ...merged, ...(personal.moves ?? {}) } };
}

/** Élément qui suit `key` dans une liste où `moved` ne compte pas (null : `key` est le dernier) : « placer après `key` ». */
export function navKeyAfter(list: string[], key: string, moved: string): string | null {
  const rest = list.filter((k) => k !== moved);
  return rest[rest.indexOf(key) + 1] ?? null;
}

/** Liste (groupe de menus, ou onglets d'un menu) qui contient un élément dans l'organisation. */
export function navListOf(layout: NavLayoutData, key: string): string[] {
  return [layout.main, layout.staff, ...Object.values(layout.tabs)].find((list) => list.includes(key)) ?? [];
}
