package asso.gestion.model;

import jakarta.persistence.*;

/** Présence d'un membre à une activité (une ligne au plus par couple membre / activité). */
@Entity
@Table(name = "member_attendances", uniqueConstraints = {
    @UniqueConstraint(columnNames = {"member_id", "event_id"})
})
public class MemberAttendance {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "member_id", nullable = false)
    private Member member;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "event_id", nullable = false)
    private AssociationEvent event;

    /**
     * "Présent", "Absent", "Peut-être", ou "" (non renseigné)
     */
    @Column(nullable = false)
    private String status = "";

    public MemberAttendance() {
    }

    public MemberAttendance(Member member, AssociationEvent event, String status) {
        this.member = member;
        this.event = event;
        this.status = status;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Member getMember() { return member; }
    public void setMember(Member member) { this.member = member; }

    public AssociationEvent getEvent() { return event; }
    public void setEvent(AssociationEvent event) { this.event = event; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
}
