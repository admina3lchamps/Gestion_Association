import { Subject } from 'rxjs';

/**
 * Une écriture vient de réussir sur des données que montrent les favoris (les huit types d'éléments, et ce dont leur
 * ligne dépend : événement d'une tâche, catégorie, saison en cours, annulation d'une modification). Émis par
 * l'intercepteur HTTP (`auth.interceptor.ts`) ; le bloc « Favoris » de l'Accueil, tant qu'il est affiché, relit alors
 * mes favoris — une seule lecture, pas une par ligne. Les écritures des favoris eux-mêmes n'en font pas partie : leur
 * réponse porte déjà la liste à jour.
 */
export const itemWritten = new Subject<void>();

const ITEM_URL = /^\/api\/(tasks|events|todos|admin-accounts|admin-categories|notes|cr-links|stocks|polls|seasons|changes)(\/|\?|$)/;

/** Requête d'écriture (tout sauf GET) sur l'une de ces données. */
export function isItemWrite(method: string, url: string): boolean {
  return method !== 'GET' && ITEM_URL.test(url);
}
