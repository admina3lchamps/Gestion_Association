import { normalizeForSearch } from './text';

/**
 * Fonctions au bureau proposées (Comptes › Membres, Administration › Bureau), dans l'ordre où la composition les
 * présente. Toute autre fonction se saisit librement (« Autre… », 100 caractères au plus).
 */
export const BUREAU_FUNCTIONS: readonly string[] = ['Président·e', 'Vice-président·e', 'Secrétaire', 'Secrétaire adjoint·e',
  'Trésorier·e', 'Trésorier·e adjoint·e', 'Membre du bureau'];

/**
 * Rang d'une fonction dans l'ordre de la liste proposée. Une fonction saisie au féminin ou au masculin
 * (« Présidente », « Trésorier adjoint ») prend la place de celle de la liste ; une autre fonction vient après la
 * liste ; un membre du bureau sans fonction, en dernier.
 */
export function bureauFunctionRank(fn?: string | null): number {
  const text = normalizeForSearch((fn ?? '').trim());
  if (!text) {
    return BUREAU_FUNCTIONS.length + 1;
  }
  const exact = BUREAU_FUNCTIONS.findIndex((f) => normalizeForSearch(f) === text);
  if (exact >= 0) {
    return exact;
  }
  const deputy = text.includes('adjoint') ? 1 : 0;
  if (text.startsWith('vice')) {
    return 1;
  }
  if (text.startsWith('presid')) {
    return 0;
  }
  if (text.startsWith('secret')) {
    return 2 + deputy;
  }
  if (text.startsWith('tresor')) {
    return 4 + deputy;
  }
  return text.startsWith('membre du bureau') ? 6 : BUREAU_FUNCTIONS.length;
}
