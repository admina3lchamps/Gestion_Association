import { MultiSelectOption } from '../components/multi-select.component';

/** Fiche qui porte un champ « Administrateur » (texte libre) : Ressources › Administratif, Fête patronale › Administratif. */
interface WithAdministrator {
  administrator?: string | null;
}

/** Nombre de fiches qui passent le filtre « Administrateur » : en tout et par identifiant de catégorie. */
export interface AdministratorCounts {
  total: number;
  byCategory: { [id: number]: number };
}

/** Valeur du choix « Sans administrateur » : une clé vide (champ vide ou fait d'espaces). */
export const NO_ADMINISTRATOR = '';

/**
 * Clé de comparaison d'un administrateur : espaces de début et de fin retirés, espaces intérieurs réduits à un seul,
 * minuscules — « Anne Martin », « anne  martin » et « Anne Martin » (espace final) sont la même personne.
 */
export function administratorKey(name?: string | null): string {
  return (name ?? '').trim().replace(/\s+/g, ' ').toLocaleLowerCase('fr');
}

/**
 * Filtre « Administrateur » à choix multiple des écrans Administratif (même comportement des deux côtés) : choix tirés
 * des fiches de l'écran (noms distincts, affichés tels que saisis — première orthographe rencontrée —, triés en
 * français, puis « Sans administrateur » s'il y a des fiches sans), aucune case cochée = toutes les fiches. La liste des
 * choix est un tableau gardé tant que les fiches ne changent pas (app-multi-select) ; quand elles changent, un nom coché
 * qui n'existe plus est retiré de la sélection. Purement côté interface, non mémorisé (`clear()` à l'arrivée sur l'écran).
 */
export class AdministratorFilter {
  /** Clés cochées (administratorKey ; NO_ADMINISTRATOR pour « Sans administrateur ») ; vide : pas de filtre */
  selected: string[] = [];
  private source?: readonly WithAdministrator[];
  private cachedOptions: MultiSelectOption<string>[] = [];
  private countsSource?: readonly WithAdministrator[];
  private countsKey = '';
  private cachedCounts: AdministratorCounts = { total: 0, byCategory: {} };

  /** Choix proposés pour ces fiches (tableau gardé tant que la liste des fiches est la même). */
  options(entries: readonly WithAdministrator[]): MultiSelectOption<string>[] {
    this.sync(entries);
    return this.cachedOptions;
  }

  /** Un filtre est posé. */
  get active(): boolean {
    return this.selected.length > 0;
  }

  /** Texte qui change avec la sélection (clé des caches des listes filtrées ; « Sans administrateur » seul compris). */
  get cacheKey(): string {
    return JSON.stringify(this.selected);
  }

  /** La fiche passe le filtre (toujours vrai sans sélection). À appeler après `options` ou `sync` pour ces fiches. */
  matches(entry: WithAdministrator): boolean {
    return this.selected.length === 0 || this.selected.includes(administratorKey(entry.administrator));
  }

  /**
   * Nombre de fiches qui passent le filtre, en tout (« Toutes ») et par catégorie (puces et liste des catégories de
   * l'écran ; gardé tant que les fiches et la sélection ne changent pas).
   */
  counts(entries: readonly (WithAdministrator & { categoryId?: number | null })[]): AdministratorCounts {
    this.sync(entries);
    const key = this.cacheKey;
    if (this.countsSource !== entries || this.countsKey !== key) {
      const byCategory: { [id: number]: number } = {};
      let total = 0;
      for (const e of entries) {
        if (!this.matches(e)) continue;
        total++;
        if (e.categoryId != null) {
          byCategory[e.categoryId] = (byCategory[e.categoryId] ?? 0) + 1;
        }
      }
      this.cachedCounts = { total, byCategory };
      this.countsSource = entries;
      this.countsKey = key;
    }
    return this.cachedCounts;
  }

  /** Nouvelle sélection (sortie de app-multi-select). */
  select(keys: string[]): void {
    this.selected = keys;
  }

  /** Plus aucun filtre (arrivée sur l'écran : non mémorisé). */
  clear(): void {
    this.selected = [];
  }

  /** Recalcule les choix si la liste des fiches a changé, et retire de la sélection les noms qui ont disparu. */
  sync(entries: readonly WithAdministrator[]): void {
    if (this.source === entries) return;
    this.source = entries;
    const labels = new Map<string, string>();
    let withoutAdministrator = false;
    for (const e of entries) {
      const key = administratorKey(e.administrator);
      if (key === NO_ADMINISTRATOR) {
        withoutAdministrator = true;
      } else if (!labels.has(key)) {
        labels.set(key, (e.administrator ?? '').trim());
      }
    }
    const options: MultiSelectOption<string>[] = [...labels]
      .map(([value, label]) => ({ value, label }))
      .sort((a, b) => a.label.localeCompare(b.label, 'fr') || a.value.localeCompare(b.value, 'fr'));
    if (withoutAdministrator) {
      options.push({ value: NO_ADMINISTRATOR, label: 'Sans administrateur' });
    }
    this.cachedOptions = options;
    if (this.selected.some((k) => !options.some((o) => o.value === k))) {
      this.selected = this.selected.filter((k) => options.some((o) => o.value === k));
    }
  }
}
