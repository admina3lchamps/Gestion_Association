/**
 * Statuts d'une tâche du planning (valeurs enregistrées telles quelles par le serveur, `TaskStatus.java`).
 * Une tâche « close » — faite ou annulée — n'est plus à faire : jamais en retard, hors d'« À venir », des rappels et de
 * tous les compteurs. Une tâche annulée sort aussi de l'avancement (« 3/5 faites » ne la compte pas).
 */
export const TASK_TODO = 'À faire';
export const TASK_IN_PROGRESS = 'En cours';
export const TASK_DONE = 'Fait';
export const TASK_CANCELLED = 'Annulé';

/** Tâche annulée. */
export function isTaskCancelled(task: { status?: string | null }): boolean {
  return task.status === TASK_CANCELLED;
}

/** Tâche close : faite ou annulée (plus rien à faire). */
export function isTaskClosed(task: { status?: string | null }): boolean {
  return task.status === TASK_DONE || task.status === TASK_CANCELLED;
}

/** Couleur de la pastille d'un statut (hors retard) : todo, prog, done ou cancel. */
export function taskStatusTone(status?: string | null): string {
  return status === TASK_DONE ? 'done' : status === TASK_CANCELLED ? 'cancel' : status === TASK_IN_PROGRESS ? 'prog' : 'todo';
}
