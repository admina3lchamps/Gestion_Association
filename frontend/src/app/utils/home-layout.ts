/**
 * Disposition des blocs de l'Accueil : fonctions pures, sans Angular.
 *
 * L'Accueil a des blocs déplaçables (poignée : souris, clavier, doigt), rangés dans deux colonnes (une seule à l'écran sur smartphone : colonne 1 puis
 * colonne 2). La disposition choisie est gardée par compte et par appareil avec le thème (`DeviceAppearance.homeLayout`,
 * `AppearanceService`) : deux listes d'identifiants. Absente : disposition d'origine (`HOME_DEFAULT_LAYOUT`).
 *
 * Ajouter un bloc à l'Accueil : lui donner un identifiant STABLE ici (`HOME_BLOCKS`, et sa place d'origine dans
 * `HOME_DEFAULT_LAYOUT`), l'ajouter à `HOME_BLOCKS` de `UserAppearanceService` (serveur : un identifiant inconnu est
 * refusé), puis le déclarer dans `HomePageComponent.blocks` (nom, condition d'affichage) et écrire son `@case` dans
 * `home-page.component.html`. Un bloc absent d'une disposition déjà enregistrée s'affiche à la fin de sa colonne
 * d'origine ; un bloc masqué pour le rôle ou l'état du moment — ou connu ici sans être encore affiché — garde sa
 * place enregistrée.
 *
 * Les blocs qui portent une liste se redimensionnent par la poignée de leur bord bas : plus ou moins de lignes
 * (`HOME_DEFAULT_ROWS` : nombre d'origine de chacun). Le nombre choisi est gardé de la même façon
 * (`DeviceAppearance.homeRows` : identifiant → nombre, pour les seuls blocs qui s'écartent de l'origine).
 */
export const HOME_BLOCKS = ['myTasks', 'todos', 'favorites', 'bureau', 'myEvents', 'upcoming', 'activity'] as const;
export type HomeBlockId = (typeof HOME_BLOCKS)[number];
/** Colonne 1, colonne 2 */
export type HomeLayout = [HomeBlockId[], HomeBlockId[]];

/** Disposition d'origine : celle de l'Accueil tant que la personne n'a rien déplacé */
export const HOME_DEFAULT_LAYOUT: HomeLayout = [['myTasks', 'todos'], ['favorites', 'bureau', 'myEvents', 'upcoming', 'activity']];

const isBlock = (id: unknown): id is HomeBlockId => typeof id === 'string' && (HOME_BLOCKS as readonly string[]).includes(id);

/**
 * Disposition complète à partir de ce qui est enregistré (peut-être abîmé ou ancien) : identifiants inconnus et
 * doublons ignorés, blocs manquants ajoutés à la fin de leur colonne d'origine. Sans rien d'enregistré : l'origine.
 */
export function normalizeHomeLayout(raw: unknown): HomeLayout {
  const layout: HomeLayout = [[], []];
  const seen = new Set<HomeBlockId>();
  if (Array.isArray(raw)) {
    raw.slice(0, 2).forEach((column, c) => {
      for (const id of Array.isArray(column) ? column : []) {
        if (isBlock(id) && !seen.has(id)) {
          seen.add(id);
          layout[c].push(id);
        }
      }
    });
  }
  HOME_DEFAULT_LAYOUT.forEach((column, c) => column.filter((id) => !seen.has(id)).forEach((id) => layout[c].push(id)));
  return layout;
}

export function sameHomeLayout(a: HomeLayout, b: HomeLayout): boolean {
  return [0, 1].every((c) => a[c].length === b[c].length && a[c].every((id, i) => id === b[c][i]));
}

/** Ce qui s'enregistre : la disposition complète, ou rien (`undefined`) si c'est celle d'origine ou si elle est illisible. */
export function storedHomeLayout(raw: unknown): HomeLayout | undefined {
  if (!Array.isArray(raw)) {
    return undefined;
  }
  const layout = normalizeHomeLayout(raw);
  return sameHomeLayout(layout, HOME_DEFAULT_LAYOUT) ? undefined : layout;
}

/**
 * Déplace un bloc dans la colonne `column`, juste avant le bloc `before` (ou, sans `before`, après le dernier bloc
 * AFFICHÉ de la colonne : `visible`). Les blocs masqués pour le rôle ou l'état du moment ne bougent pas.
 * `column` nul : une seule colonne à l'écran (smartphone, fenêtre étroite) — le bloc rejoint la colonne du bloc
 * avant lequel il se pose (à la fin : celle du dernier bloc affiché), ce qui garde l'ordre vu à l'écran, colonne 1
 * puis colonne 2, sans défaire les deux colonnes.
 */
export function moveHomeBlock(layout: HomeLayout, id: HomeBlockId, column: number | null, before: HomeBlockId | null,
                              visible: (id: HomeBlockId) => boolean): HomeLayout {
  const next: HomeLayout = [layout[0].filter((x) => x !== id), layout[1].filter((x) => x !== id)];
  const c = column ?? (before ? (next[1].includes(before) ? 1 : 0) : next[1].some(visible) ? 1 : 0);
  const target = next[c === 1 ? 1 : 0];
  let at = before ? target.indexOf(before) : -1;
  if (at < 0) {
    at = target.length;
    while (at > 0 && !visible(target[at - 1])) {
      at--;
    }
  }
  target.splice(at, 0, id);
  return next;
}

/**
 * Blocs qui portent une liste, et nombre de lignes que chacun montre à l'origine (« Mes événements » les montre
 * tous ; « Bureau · à traiter » n'a pas de liste). Un bloc à lignes ajouté ici s'ajoute à `HOME_ROW_BLOCKS` de
 * `UserAppearanceService` (serveur : un bloc inconnu, un nombre hors bornes sont refusés) et reçoit sa poignée dans
 * `home-page.component.html`.
 */
export const HOME_DEFAULT_ROWS = { myTasks: 8, todos: 6, favorites: 8, myEvents: 30, upcoming: 4, activity: 5 } as const satisfies { [id in HomeBlockId]?: number };
export type HomeRowBlockId = keyof typeof HOME_DEFAULT_ROWS;
/** Nombre de lignes montrées au plus dans chaque bloc à lignes */
export type HomeRows = { [id in HomeRowBlockId]: number };
export const HOME_ROWS_MIN = 1;
export const HOME_ROWS_MAX = 30;

const isRowBlock = (id: string): id is HomeRowBlockId => Object.prototype.hasOwnProperty.call(HOME_DEFAULT_ROWS, id);
const isRowCount = (count: unknown): count is number =>
  typeof count === 'number' && Number.isInteger(count) && count >= HOME_ROWS_MIN && count <= HOME_ROWS_MAX;

/**
 * Nombre de lignes de chaque bloc à partir de ce qui est enregistré (peut-être abîmé ou ancien) : bloc inconnu et
 * nombre hors bornes ignorés, bloc absent au nombre d'origine.
 */
export function normalizeHomeRows(raw: unknown): HomeRows {
  const rows: HomeRows = { ...HOME_DEFAULT_ROWS };
  if (raw && typeof raw === 'object' && !Array.isArray(raw)) {
    for (const [id, count] of Object.entries(raw)) {
      if (isRowBlock(id) && isRowCount(count)) {
        rows[id] = count;
      }
    }
  }
  return rows;
}

/** Ce qui s'enregistre : les seuls blocs dont le nombre de lignes diffère de celui d'origine, ou rien (`undefined`). */
export function storedHomeRows(rows: HomeRows): { [block: string]: number } | undefined {
  const changed = Object.entries(rows).filter(([id, count]) => isRowBlock(id) && isRowCount(count) && count !== HOME_DEFAULT_ROWS[id]);
  return changed.length > 0 ? Object.fromEntries(changed) : undefined;
}

/**
 * Nombre de lignes du bloc `id` après un déplacement de `steps` lignes de son bord bas (négatif : vers le haut), pour
 * un bloc réglé sur `limit` lignes qui en a `lines` à montrer. Le compte part de ce qui est AFFICHÉ et reste entre une
 * ligne et ce que le bloc peut montrer ; si rien ne change à l'écran, le réglage ne change pas (tirer vers le bas un
 * bloc qui montre déjà tout ne l'abaisse pas à ce qui est affiché). Un bloc ramené à tout montrer alors qu'il a moins
 * de lignes qu'à l'origine reprend son nombre d'origine : l'écran est le même, et une ligne qui arrive plus tard n'est
 * pas masquée par un réglage plus bas que celui que la personne a connu.
 */
export function resizedHomeRows(id: HomeRowBlockId, limit: number, lines: number, steps: number): number {
  if (lines < HOME_ROWS_MIN) {
    return limit;
  }
  const shown = Math.min(limit, lines);
  const next = Math.max(HOME_ROWS_MIN, Math.min(shown + steps, lines, HOME_ROWS_MAX));
  if (next === shown) {
    return limit;
  }
  return next >= lines && next < HOME_DEFAULT_ROWS[id] ? HOME_DEFAULT_ROWS[id] : next;
}
