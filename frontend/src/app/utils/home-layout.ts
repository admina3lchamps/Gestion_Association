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
