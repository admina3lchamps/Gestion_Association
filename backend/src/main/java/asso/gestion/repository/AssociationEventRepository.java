package asso.gestion.repository;

import asso.gestion.model.AssociationEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** Accès JPA à la table association_events (événements d'une saison). */
public interface AssociationEventRepository extends JpaRepository<AssociationEvent, Long> {
    /** Activités d'une saison, par date J. */
    List<AssociationEvent> findBySeasonIdOrderByDateJAscDisplayOrderAscIdAsc(Long seasonId);
}
