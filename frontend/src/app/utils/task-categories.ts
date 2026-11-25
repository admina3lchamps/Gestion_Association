/** Catégories de tâches d'un événement du planning (regroupement dépliable dans l'onglet Planning). */

/** Catégories proposées à tous ; le bureau peut en créer d'autres. */
export const TASK_CATEGORIES: readonly string[] = ['Achats', 'Animation', 'Communication', 'Déclarations', 'Finances', 'Préparation'];

/** Groupe des tâches sans catégorie (jamais enregistré : la catégorie reste vide) */
export const OTHER_TASK_CATEGORY = 'Autres';

const ICONS: { [name: string]: string } = {
  Finances: '💶',
  Achats: '🛒',
  Communication: '📣',
  Préparation: '🛠️',
  Déclarations: '📝',
  Animation: '🎭',
  [OTHER_TASK_CATEGORY]: '📌'
};

export function taskCategoryIcon(name: string): string {
  return ICONS[name] ?? '🏷️';
}

/** Catégorie affichée d'une tâche : la sienne, sinon « Autres ». */
export function taskCategoryName(task: { category?: string | null }): string {
  return task.category?.trim() || OTHER_TASK_CATEGORY;
}

/** Ordre d'affichage : alphabétique, « Autres » (tâches non classées) en dernier. */
export function sortTaskCategories(names: Iterable<string>): string[] {
  const last = (n: string) => (n === OTHER_TASK_CATEGORY ? 1 : 0);
  return [...new Set(names)].sort((a, b) => last(a) - last(b) || a.localeCompare(b, 'fr', { sensitivity: 'base' }));
}
