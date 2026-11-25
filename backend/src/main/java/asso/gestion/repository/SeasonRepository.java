package asso.gestion.repository;

import asso.gestion.model.Season;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/** Accès JPA à la table seasons. */
public interface SeasonRepository extends JpaRepository<Season, Long> {
    List<Season> findAllByOrderByStartYearDesc();
    Optional<Season> findFirstByOrderByStartYearDesc();
    Optional<Season> findByStartYear(Integer startYear);
}
