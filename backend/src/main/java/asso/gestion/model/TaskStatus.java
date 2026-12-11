package asso.gestion.model;

/**
 * Statuts d'une tâche du planning ({@code planning_tasks.status}, texte enregistré tel quel) : « À faire », « En cours »,
 * « Fait » et « Annulé ». Une tâche <b>close</b> — faite ou annulée — n'est plus à faire : ni retard, ni rappel, ni
 * « Mes tâches », ni récapitulatif, ni charge restante d'un membre. L'interface suit la même règle
 * ({@code frontend/src/app/utils/task-status.ts}).
 */
public final class TaskStatus {

    public static final String TODO = "À faire";
    public static final String IN_PROGRESS = "En cours";
    public static final String DONE = "Fait";
    public static final String CANCELLED = "Annulé";

    private TaskStatus() {
    }

    /** Tâche faite ou annulée : plus rien à faire. */
    public static boolean isClosed(String status) {
        if (status == null) {
            return false;
        }
        String value = status.strip();
        return DONE.equalsIgnoreCase(value) || CANCELLED.equalsIgnoreCase(value);
    }

    /** Tâche annulée. */
    public static boolean isCancelled(String status) {
        return status != null && CANCELLED.equalsIgnoreCase(status.strip());
    }
}
