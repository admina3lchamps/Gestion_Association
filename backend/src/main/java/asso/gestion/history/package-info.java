/**
 * Historique des modifications et annulation (onglet Historique, administrateurs uniquement).
 * <p>
 * {@link asso.gestion.history.ChangeLogService#record} exécute une écriture dans une transaction, compare l'état
 * des tables métier avant et après, et enregistre les lignes modifiées (JSON avant / après) dans {@code change_log} et
 * {@code change_log_row}. {@link asso.gestion.history.ChangeLogService#undo} restaure l'état « avant » ;
 * {@link asso.gestion.history.ChangeConflictException} signale qu'une modification plus récente touche les mêmes
 * données. Seules les 100 dernières modifications de chaque personne sont conservées.
 * <p>
 * Toute écriture de données métier doit passer par {@code changeLog.record(...)} (voir les contrôleurs).
 */
package asso.gestion.history;
