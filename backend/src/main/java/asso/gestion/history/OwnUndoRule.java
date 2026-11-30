package asso.gestion.history;

import java.util.List;

/**
 * Règle d'un module sur l'annulation par l'auteur (bouton « Annuler », {@link ChangeLogService#undoOwn}) : ce que ses
 * propres règles interdisent de défaire, et que l'Historique ne peut pas deviner à la seule vue des lignes — un
 * exercice comptable clos, par exemple. Appliquée par {@code ChangeLogService.ownUndoRefusal}, à la proposition comme
 * à l'appel direct ; l'Historique des administrateurs n'y est pas soumis.
 */
public interface OwnUndoRule {

    /**
     * @param rows lignes que l'annulation remettrait dans leur état « avant »
     * @return la raison du refus, telle qu'elle sera levée (son type décide de la réponse), ou null si rien ne s'y oppose
     */
    RuntimeException refusal(List<ChangeListener.Row> rows);
}
