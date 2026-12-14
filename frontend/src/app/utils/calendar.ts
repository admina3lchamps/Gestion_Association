/**
 * Calcul du calendrier de l'application (components/calendar-popup.component.ts), sans état ni dépendance à Angular.
 * Dates au format ISO « AAAA-MM-JJ », comme l'API ; mois numérotés de 0 (janvier) à 11 (décembre), comme `Date`.
 * Les calculs se font en temps universel : un changement d'heure ne décale jamais un jour.
 */

export const MONTH_NAMES = ['janvier', 'février', 'mars', 'avril', 'mai', 'juin', 'juillet', 'août', 'septembre', 'octobre',
  'novembre', 'décembre'];

/** Jours de la semaine, du lundi au dimanche : initiale affichée et nom lu par les lecteurs d'écran. */
export const WEEK_DAYS = [
  { short: 'L', name: 'lundi' }, { short: 'M', name: 'mardi' }, { short: 'M', name: 'mercredi' },
  { short: 'J', name: 'jeudi' }, { short: 'V', name: 'vendredi' }, { short: 'S', name: 'samedi' },
  { short: 'D', name: 'dimanche' }
];

const ISO = /^(\d{4})-(\d{2})-(\d{2})$/;

/** « 2026-12-14 » → { year: 2026, month: 11, day: 14 } ; null si ce n'est pas une date. */
export function parseIso(iso: string | null | undefined): { year: number; month: number; day: number } | null {
  const m = ISO.exec(iso ?? '');
  if (!m) {
    return null;
  }
  const year = Number(m[1]);
  const month = Number(m[2]) - 1;
  const day = Number(m[3]);
  const d = new Date(Date.UTC(year, month, day));
  return d.getUTCFullYear() === year && d.getUTCMonth() === month && d.getUTCDate() === day ? { year, month, day } : null;
}

function isoOfUtc(d: Date): string {
  return d.toISOString().slice(0, 10);
}

/** Date ISO d'un jour (mois de 0 à 11 ; un jour ou un mois hors bornes déborde sur le voisin, comme `Date.UTC`). */
export function isoOf(year: number, month: number, day: number): string {
  const d = new Date(Date.UTC(year, month, day));
  d.setUTCFullYear(year, month, day);
  return isoOfUtc(d);
}

/** Nombre de jours du mois (28 à 31). */
export function daysInMonth(year: number, month: number): number {
  return new Date(Date.UTC(year, month + 1, 0)).getUTCDate();
}

/** Rang du jour dans la semaine, du lundi (0) au dimanche (6). */
function weekDayIndex(iso: string): number {
  return (new Date(`${iso}T00:00:00Z`).getUTCDay() + 6) % 7;
}

/**
 * Semaines du mois, du lundi au dimanche : sept cases par semaine, la date ISO du jour ou null hors du mois
 * (cases vides avant le premier jour et après le dernier). Quatre à six semaines.
 */
export function monthWeeks(year: number, month: number): (string | null)[][] {
  const lead = weekDayIndex(isoOf(year, month, 1));
  const days = daysInMonth(year, month);
  const cells: (string | null)[] = Array.from({ length: lead }, () => null);
  for (let d = 1; d <= days; d++) {
    cells.push(isoOf(year, month, d));
  }
  while (cells.length % 7 !== 0) {
    cells.push(null);
  }
  const weeks: (string | null)[][] = [];
  for (let i = 0; i < cells.length; i += 7) {
    weeks.push(cells.slice(i, i + 7));
  }
  return weeks;
}

/** Ajoute (ou retire) des jours. */
export function addDaysIso(iso: string, days: number): string {
  const d = new Date(`${iso}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + days);
  return isoOfUtc(d);
}

/** Ajoute (ou retire) des mois : même jour, ou dernier jour du mois s'il n'existe pas (31 janvier + 1 mois → 28 février). */
export function addMonthsIso(iso: string, months: number): string {
  const p = parseIso(iso);
  if (!p) {
    return iso;
  }
  const target = new Date(Date.UTC(p.year, p.month + months, 1));
  const year = target.getUTCFullYear();
  const month = target.getUTCMonth();
  return isoOf(year, month, Math.min(p.day, daysInMonth(year, month)));
}

/** Lundi de la semaine du jour. */
export function weekStartIso(iso: string): string {
  return addDaysIso(iso, -weekDayIndex(iso));
}

/** Dimanche de la semaine du jour. */
export function weekEndIso(iso: string): string {
  return addDaysIso(iso, 6 - weekDayIndex(iso));
}

/** Ramène une date entre les bornes (une borne vide n'en est pas une). */
export function clampIso(iso: string, min?: string | null, max?: string | null): string {
  if (min && iso < min) {
    return min;
  }
  if (max && iso > max) {
    return max;
  }
  return iso;
}

/** « décembre 2026 » */
export function monthLabel(year: number, month: number): string {
  return `${MONTH_NAMES[month]} ${year}`;
}

/** « lundi 14 décembre 2026 », « dimanche 1er août 2027 » (nom lu d'une case du calendrier). */
export function dayLabel(iso: string): string {
  const p = parseIso(iso);
  if (!p) {
    return '';
  }
  return `${WEEK_DAYS[weekDayIndex(iso)].name} ${p.day === 1 ? '1er' : p.day} ${MONTH_NAMES[p.month]} ${p.year}`;
}
