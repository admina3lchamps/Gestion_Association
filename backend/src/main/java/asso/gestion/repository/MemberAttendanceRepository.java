package asso.gestion.repository;

import asso.gestion.model.MemberAttendance;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/** Accès JPA à la table member_attendances (présences des membres aux activités). */
public interface MemberAttendanceRepository extends JpaRepository<MemberAttendance, Long> {
    Optional<MemberAttendance> findByMemberIdAndEventId(Long memberId, Long eventId);
    List<MemberAttendance> findByMemberId(Long memberId);
    List<MemberAttendance> findByMember_SeasonId(Long seasonId);
    void deleteByMemberId(Long memberId);
    void deleteByEventId(Long eventId);
}
