/**
 * Typographie des textes affichés : ce qui ne doit pas être séparé par un retour à la ligne.
 *
 * Un nombre et son unité (« 8 j », « 100 % », « 10 Mo », « 7 h 30 », « 24 heures ») restent sur la même ligne : entre eux,
 * une espace insécable, jamais une espace ordinaire — sinon l'unité se retrouve seule au début de la ligne suivante.
 * Les textes composés par l'écran la portent à la source (`NBSP` dans une chaîne, `&nbsp;` dans un gabarit) ; ceux qui
 * viennent d'ailleurs — messages du serveur — passent par `keepUnits`.
 */

/** Espace insécable */
export const NBSP = '\u00a0';

/** Compteurs de l'interface : en français, zéro et un prennent le singulier. */
export function plural(n: number, singular: string, multiple = singular + 's'): string {
  return `${n}${NBSP}${n > 1 ? multiple : singular}`;
}

// (la même liste que `UNIT` d'`InterfaceTypographyTests`, la garde JUnit des sources : une unité ajoutée l'est aux deux)
const UNIT = '(?:j|h|min|s|€|%|o|[Kk]o|Mo|Go|px|km|kg|cm|ans?|jours?|mois|semaines?|heures?|minutes?|secondes?)';
/** Un chiffre, une espace ordinaire, une unité — qui n'est pas le début d'un autre mot (« 3 jouets », « les 2 s'ouvrent ») */
const NUMBER_UNIT = new RegExp(`(\\d) (${UNIT})(?![\\p{L}\\d'’-])`, 'gu');
/** Heure et minutes : « 7 h 30 » (l'espace après le « h », une fois celui-ci collé à son nombre) */
const HOUR_MINUTES = new RegExp(`(\\d${NBSP}h) (\\d)`, 'g');

/**
 * Garde ensemble un nombre et son unité dans un texte composé ailleurs (message du serveur, message temporaire) :
 * l'espace ordinaire qui les sépare devient insécable — « 10 Mo au plus », « en 24 heures », « à 7 h 30 ».
 * Les guillemets restent eux aussi avec le mot qu'ils encadrent.
 */
export function keepUnits(text: string): string {
  return text.replace(NUMBER_UNIT, `$1${NBSP}$2`).replace(HOUR_MINUTES, `$1${NBSP}$2`)
    .replaceAll('« ', `«${NBSP}`).replaceAll(' »', `${NBSP}»`);
}
