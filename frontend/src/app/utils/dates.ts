/**
 * Fonctions de calcul de dates, sans état (aucune dépendance à Angular ni au composant).
 *
 * Les dates échangées avec le serveur sont des chaînes ISO « AAAA-MM-JJ » : elles se comparent
 * directement comme des chaînes (ordre alphabétique = ordre chronologique).
 */

import { NBSP } from './typography';

export const MIN_TASK_OFFSET = -9;
export const MAX_TASK_OFFSET = 9;

/** Borne un décalage de tâche à un chiffre : entre -9 et +9. */
export function clampTaskOffset(value: unknown): number {
  const n = Math.trunc(Number(value));
  if (!Number.isFinite(n)) {
    return 0;
  }
  return Math.max(MIN_TASK_OFFSET, Math.min(MAX_TASK_OFFSET, n));
}

/** Date du jour au format ISO « AAAA-MM-JJ », selon le fuseau horaire de l'appareil. */
export function todayIso(now: Date = new Date()): string {
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`;
}

/**
 * Date d'une tâche, calculée comme le serveur : Jour J de l'activité + décalage en jours, semaines ou mois.
 * Pour les mois, même jour du mois cible, ou dernier jour du mois s'il n'existe pas (31 janvier + 1 mois → 28/29 février).
 *
 * @param dateJ       Jour J de l'activité (« AAAA-MM-JJ »)
 * @param offsetValue décalage (négatif = avant le Jour J) ; les décimales sont ignorées
 * @param offsetUnit  « jours » (par défaut), « semaines » ou « mois » (casse et espaces ignorés)
 * @returns la date de la tâche (« AAAA-MM-JJ »)
 */
export function computeTaskDate(dateJ: string, offsetValue: unknown, offsetUnit?: string | null): string {
  const [y, m, d] = dateJ.split('-').map(Number);
  const offset = Math.trunc(Number(offsetValue) || 0);
  const unit = (offsetUnit ?? 'jours').trim().toLowerCase();
  let date: Date;
  if (unit === 'mois') {
    const target = new Date(Date.UTC(y, m - 1 + offset, 1));
    const lastDay = new Date(Date.UTC(target.getUTCFullYear(), target.getUTCMonth() + 1, 0)).getUTCDate();
    date = new Date(Date.UTC(target.getUTCFullYear(), target.getUTCMonth(), Math.min(d, lastDay)));
  } else {
    date = new Date(Date.UTC(y, m - 1, d + offset * (unit === 'semaines' ? 7 : 1)));
  }
  return date.toISOString().slice(0, 10);
}

/**
 * « Aujourd'hui » (date passée comprise), « Demain » ou « Dans 5 j », par rapport à `today` (« AAAA-MM-JJ »). Le nombre
 * ne se sépare ni de son unité ni du mot qui l'introduit (espaces insécables) : une ligne ne se coupe jamais dans
 * « dans 8 j » ni dans « de 3 j » — le libellé passe entier à la ligne suivante. « En retard de 3 j » ne se coupe
 * qu'après « En retard ».
 */
export function relativeDayLabel(date: string, today: string): string {
  const days = Math.round((Date.parse(date) - Date.parse(today)) / 86_400_000);
  if (days === -1) return `En${NBSP}retard (hier)`;
  if (days < 0) return `En${NBSP}retard de${NBSP}${-days}${NBSP}j`;
  if (days === 0) return "Aujourd'hui";
  if (days === 1) return 'Demain';
  return `Dans${NBSP}${days}${NBSP}j`;
}

/** « 2026-12-01 » → « 01/12/2026 » */
export function formatDateFr(isoDate: string): string {
  return isoDate.split('-').reverse().join('/');
}

/**
 * Décalage (-9..+9) et unité (« jours », « semaines » ou « mois ») les plus proches d'une date, par rapport au Jour J
 * de l'activité ; la date fixe éventuelle est effacée. Le résultat peut tomber à côté de la date demandée : pour la
 * conserver telle quelle, passer par {@link setExactTaskDate}. L'unité change si elle n'est plus adaptée :
 * - de -9 à +9 jours : unité « jours » (ou « semaines » conservée si déjà active pour ±7 j, unité conservée pour 0) ;
 * - au-delà de ±9 jours : nombre de semaines arrondi (-9..+9, ex. +10 j → +1 semaine, +16 j → +2 semaines),
 *   ou « mois » (-9..+9) lorsqu'une échéance en mois est plus proche ou au-delà de ±9 semaines.
 */
export function applyPickedTaskDate(
  task: { offsetValue?: number; offsetUnit?: string; fixedDate?: string | null },
  pickedIso: string,
  dateJ?: string | null
): void {
  if (!pickedIso) {
    return;
  }
  task.fixedDate = null;
  if (!dateJ || !/^\d{4}-\d{2}-\d{2}$/.test(dateJ)) {
    return;
  }
  const pickedMs = Date.parse(`${pickedIso}T00:00:00Z`);
  const dateJMs = Date.parse(`${dateJ}T00:00:00Z`);
  if (!Number.isFinite(pickedMs) || !Number.isFinite(dateJMs)) {
    return;
  }
  const diffDays = Math.round((pickedMs - dateJMs) / 86_400_000);
  const currentUnit = (task.offsetUnit ?? 'jours').trim().toLowerCase();

  if (diffDays === 0) {
    task.offsetValue = 0;
    task.offsetUnit = (currentUnit === 'semaines' || currentUnit === 'mois') ? currentUnit : 'jours';
    return;
  }

  if (diffDays >= MIN_TASK_OFFSET && diffDays <= MAX_TASK_OFFSET) {
    if (Math.abs(diffDays) === 7 && currentUnit === 'semaines') {
      task.offsetValue = diffDays / 7;
      task.offsetUnit = 'semaines';
    } else {
      task.offsetValue = diffDays;
      task.offsetUnit = 'jours';
    }
    return;
  }

  const signedWeeks = Math.sign(diffDays) * Math.round(Math.abs(diffDays) / 7);
  const weeksInRange = Math.abs(signedWeeks) >= 1 && Math.abs(signedWeeks) <= MAX_TASK_OFFSET;
  const weekErr = weeksInRange
    ? Math.abs(diffDays - signedWeeks * 7)
    : Number.POSITIVE_INFINITY;

  let bestMonth = Math.sign(diffDays);
  let bestMonthErr = Number.POSITIVE_INFINITY;
  for (let m = MIN_TASK_OFFSET; m <= MAX_TASK_OFFSET; m++) {
    if (m === 0) continue;
    const mDateMs = Date.parse(`${computeTaskDate(dateJ, m, 'mois')}T00:00:00Z`);
    const err = Math.abs(Math.round((pickedMs - mDateMs) / 86_400_000));
    if (err < bestMonthErr) {
      bestMonthErr = err;
      bestMonth = m;
    }
  }

  if (weeksInRange && weekErr <= bestMonthErr) {
    task.offsetValue = signedWeeks;
    task.offsetUnit = 'semaines';
  } else {
    task.offsetValue = bestMonth;
    task.offsetUnit = 'mois';
  }
}

/**
 * Date exacte donnée à une tâche (calendrier de la fiche, glissement dans la Chronologie) : décalage par rapport au
 * Jour J quand il tombe juste sur cette date, sinon date fixe. La date choisie n'est jamais arrondie.
 */
export function setExactTaskDate(
  task: { offsetValue?: number; offsetUnit?: string; fixedDate?: string | null },
  pickedIso: string,
  dateJ?: string | null
): void {
  const draft = { offsetValue: task.offsetValue, offsetUnit: task.offsetUnit, fixedDate: null };
  applyPickedTaskDate(draft, pickedIso, dateJ);
  if (dateJ && computeTaskDate(dateJ, draft.offsetValue, draft.offsetUnit) === pickedIso) {
    Object.assign(task, draft);
  } else {
    task.fixedDate = pickedIso;
  }
}

/** Décalage (-9..+9) qui, dans l'unité donnée, place la tâche au plus près de `targetIso` (le plus petit à égalité). */
export function nearestTaskOffset(dateJ: string, targetIso: string, unit: string): number {
  const target = Date.parse(`${targetIso}T00:00:00Z`);
  let best = 0;
  let bestGap = Number.POSITIVE_INFINITY;
  for (let value = MIN_TASK_OFFSET; value <= MAX_TASK_OFFSET; value++) {
    const gap = Math.abs(Date.parse(`${computeTaskDate(dateJ, value, unit)}T00:00:00Z`) - target);
    if (gap < bestGap || (gap === bestGap && Math.abs(value) < Math.abs(best))) {
      best = value;
      bestGap = gap;
    }
  }
  return best;
}

/** Période d'affichage : « du 01/12/2026 au 15/12/2026 », « à partir du … », « jusqu'au … » ou « sans limite de date ». */
export function periodLabel(startDate?: string | null, endDate?: string | null): string {
  if (startDate && endDate) return `du ${formatDateFr(startDate)} au ${formatDateFr(endDate)}`;
  if (startDate) return `à partir du ${formatDateFr(startDate)}`;
  if (endDate) return `jusqu'au ${formatDateFr(endDate)}`;
  return 'sans limite de date';
}
