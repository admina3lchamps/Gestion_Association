/** Fonctions de mise en forme de texte, sans état. */

/**
 * Initiales affichées dans la pastille du compte : initiale du prénom (premier mot du nom),
 * ou des deux premières parties d'un prénom composé (« Anne-Sophie Dupont » → « AS »). « ? » si le nom est vide.
 */
export function initialsOf(displayName?: string | null): string {
  const first = (displayName ?? '').trim().split(/\s+/)[0] ?? '';
  const parts = first.split('-').filter((p) => p.length > 0);
  return (parts.length > 1 ? parts.slice(0, 2).map((p) => p[0]) : [first[0] ?? '?']).join('').toUpperCase();
}

/** Texte en minuscules et sans accents, pour les comparaisons (« Réunion » → « reunion »). */
export function normalizeForSearch(text?: string | null): string {
  return (text ?? '').normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase();
}

export function stripHtml(raw: string): string {
  return raw.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim();
}

/**
 * Adresse web cliquable : conservée si elle commence par http:// ou https://, complétée par https://
 * si elle ressemble à un nom de domaine (contient un point), sinon chaîne vide (pas de lien).
 */
export function formatUrl(url?: string | null): string {
  if (!url) return '';
  const trimmed = url.trim();
  if (trimmed.startsWith('http://') || trimmed.startsWith('https://')) {
    return trimmed;
  }
  if (trimmed.includes('.')) {
    return 'https://' + trimmed;
  }
  return '';
}
