/**
 * Montants saisis « à la française » (comptabilité) : ce que l'on tape est compris, puis réécrit « 1 234,56 ».
 *
 * Règles de lecture — ce qui ne se comprend pas n'est jamais deviné :
 * - le point comme la virgule sont acceptés. Suivis d'**un ou deux chiffres**, ce sont des décimales (« 5.10 »,
 *   « 5,1 ») ; suivis de **trois chiffres**, c'est un séparateur de milliers (« 1.234 » vaut mille deux cent
 *   trente-quatre : un montant n'a que deux décimales) ;
 * - plusieurs séparateurs : des milliers, par groupes de trois (« 1.234.567 ») ; le dernier est la décimale s'il est
 *   d'une autre sorte que les précédents (« 1.234,56 », « 1,234.56 ») ;
 * - les milliers s'écrivent aussi avec des espaces, de toute sorte (« 1 234,56 », espaces insécables d'un tableur) ;
 *   le point ou la virgule qui suit est alors la décimale ;
 * - le signe « € » et les espaces autour sont ignorés (montant collé d'un relevé) ;
 * - tout le reste est refusé : « 1.2345 », « 0.125 », « 1.234.5 », « 12 34 », des lettres…
 *
 * Le serveur ne reçoit que des nombres : ces règles ne valent que pour la saisie.
 */

/** Ce qui est compris d'une saisie. `value` absent sans `error` : rien n'est saisi. */
export interface ParsedAmount {
  value: number | null;
  /** Pourquoi la saisie n'est pas comprise, à dire sous le champ ; vide : comprise (ou vide) */
  error: string;
}

export const AMOUNT_NOT_UNDERSTOOD = 'Montant non compris : écrivez 1234,56 ou 1 234,56';
export const AMOUNT_NEGATIVE = 'Un montant ne peut pas être négatif';
export const AMOUNT_TOO_LARGE = 'Montant trop élevé : 9 999 999,99 au plus';

/** Plus grand montant que l'application enregistre, en centimes. */
const MAX_CENTS = 999_999_999;

const PLAIN = /^\d+$/;
/** Milliers séparés par des espaces : « 1 234 567 » (premier groupe de un à trois chiffres, qui ne commence pas par zéro). */
const SPACED = /^[1-9]\d{0,2}( \d{3})+$/;

/**
 * Lit un montant saisi.
 *
 * @param allowNegative un signe « − » est accepté (solde de départ) ; sinon il est refusé en le disant
 */
export function parseAmount(text: string | null | undefined, allowNegative = false): ParsedAmount {
  // Toute espace (insécable, fine…) vaut une espace ; le signe € en tête ou en queue ne compte pas
  let s = (text ?? '').replace(/[\s\u00a0\u2007\u2009\u202f]+/g, ' ').trim();
  if (!s) {
    return { value: null, error: '' };
  }
  s = s.replace(/^€ ?/, '').replace(/ ?€$/, '');
  let negative = false;
  if (/^[-−+]/.test(s)) {
    negative = s[0] !== '+';
    s = s.slice(1).replace(/^ /, '');
  }
  const cents = centsOf(s);
  if (cents === null) {
    return { value: null, error: AMOUNT_NOT_UNDERSTOOD };
  }
  if (negative && !allowNegative) {
    return { value: null, error: AMOUNT_NEGATIVE };
  }
  if (cents > MAX_CENTS) {
    return { value: null, error: AMOUNT_TOO_LARGE };
  }
  // Jamais « −0 »
  return { value: cents === 0 ? 0 : (negative ? -cents : cents) / 100, error: '' };
}

/** Montant sans signe, en centimes ; null : pas compris. Au-delà de ce qu'un nombre porte exactement : l'infini. */
function centsOf(s: string): number | null {
  if (!/^[\d .,]+$/.test(s) || !/\d/.test(s)) {
    return null;
  }
  const separators = s.replace(/[^.,]/g, '');
  if (separators.length === 0) {
    return PLAIN.test(s) || SPACED.test(s) ? cents(s, '') : null;
  }
  const last = s.lastIndexOf(separators[separators.length - 1]);
  const head = s.slice(0, last);
  const tail = s.slice(last + 1);
  if (!/^\d*$/.test(tail)) {
    return null;
  }
  if (separators.length === 1) {
    if (tail.length <= 2) {
      // Décimales (ou séparateur en fin de saisie) ; la partie entière peut manquer : « ,5 »
      return head === '' && tail === '' ? null : head === '' || PLAIN.test(head) || SPACED.test(head) ? cents(head, tail) : null;
    }
    // Trois chiffres : des milliers — « 1.234 », pas « 0.125 », ni « 1234.567 », ni « 1 234.567 »
    return tail.length === 3 && /^[1-9]\d{0,2}$/.test(head) ? cents(head + tail, '') : null;
  }
  // Plusieurs séparateurs : des milliers, tous de la sorte du premier (le motif n'en admet pas d'autre) ; seul le
  // dernier peut être d'une autre sorte — c'est alors la décimale
  const first = separators[0];
  const grouped = new RegExp(`^[1-9]\\d{0,2}(\\${first}\\d{3})+$`);
  if (separators[separators.length - 1] !== first) {
    return tail.length <= 2 && grouped.test(head) ? cents(head, tail) : null;
  }
  return grouped.test(s) ? cents(s, '') : null;
}

/** Centimes d'une partie entière (chiffres, séparateurs de milliers ignorés) et de ses décimales (deux chiffres au plus). */
function cents(whole: string, decimals: string): number {
  const digits = whole.replace(/\D/g, '').replace(/^0+(?=\d)/, '');
  // Au-delà de quinze chiffres un nombre n'est plus exact : de toute façon trop grand pour l'application
  if (digits.length > 15) {
    return Number.POSITIVE_INFINITY;
  }
  return Number(digits || '0') * 100 + Number(decimals.padEnd(2, '0'));
}

/**
 * Écrit un montant comme il se lit : groupes de trois chiffres séparés par une espace, virgule, deux décimales —
 * « 1 234,50 ». Une espace ordinaire (elle se retape au clavier) ; négatif : précédé d'un trait d'union.
 */
export function formatAmount(value: number): string {
  // Arrondi au centime le plus proche, sans l'erreur d'un produit en virgule flottante (1,005 × 100 = 100,49999…)
  const all = Math.round(Number((Math.abs(value) * 100).toPrecision(15)));
  const whole = String(Math.floor(all / 100)).replace(/\B(?=(\d{3})+$)/g, ' ');
  return `${value < 0 && all > 0 ? '-' : ''}${whole},${String(all % 100).padStart(2, '0')}`;
}
