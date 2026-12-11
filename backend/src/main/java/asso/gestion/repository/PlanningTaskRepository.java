package asso.gestion.repository;

import asso.gestion.model.PlanningTask;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

/**
 * Accès JPA à la table planning_tasks. Les noms des méthodes suivent la convention Spring Data :
 * {@code findByEvent_SeasonId} = tâches dont l'événement appartient à la saison.
 */
public interface PlanningTaskRepository extends JpaRepository<PlanningTask, Long> {
    List<PlanningTask> findByEvent_SeasonId(Long seasonId);

    /** Catégories de tâches déjà utilisées dans la saison. */
    @Query("select distinct t.category from PlanningTask t where t.event.seasonId = :seasonId and t.category is not null")
    List<String> findCategoriesBySeasonId(@Param("seasonId") Long seasonId);

    /**
     * Tâches « Jour J » d'un événement, non triées (indicateur absent : « JOUR J » dans la description, comme
     * l'interface).
     */
    @Query("select t from PlanningTask t where t.event.id = :eventId "
            + "and (t.dayJTask = true or (t.dayJTask is null and t.description like '%JOUR J%'))")
    List<PlanningTask> findDayJTasks(@Param("eventId") Long eventId);
    void deleteByEventId(Long eventId);
}
