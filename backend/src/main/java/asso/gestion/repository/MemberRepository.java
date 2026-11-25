package asso.gestion.repository;

import asso.gestion.model.Member;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/** Accès JPA à la table members (membres et bénévoles d'une saison). */
public interface MemberRepository extends JpaRepository<Member, Long> {
    List<Member> findBySeasonIdOrderByDisplayOrderAscIdAsc(Long seasonId);
    Optional<Member> findBySeasonIdAndNameIgnoreCase(Long seasonId, String name);
}
