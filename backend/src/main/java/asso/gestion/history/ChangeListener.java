package asso.gestion.history;

import java.util.List;
import java.util.Map;

/**
 * Observateur des écritures enregistrées dans l'Historique : appelé dans la transaction de l'écriture, avec les lignes
 * modifiées (notifications : nouvelle tâche attribuée, nouveau sondage…). Les annulations et les imports ne sont pas
 * signalés. Une erreur de l'observateur n'empêche jamais l'écriture.
 */
public interface ChangeListener {

    /** Ligne modifiée : état avant ({@code null} = création) et après ({@code null} = suppression), colonnes en minuscules. */
    record Row(String table, long id, Map<String, Object> before, Map<String, Object> after) {}

    void onChanges(String label, List<Row> rows);
}
