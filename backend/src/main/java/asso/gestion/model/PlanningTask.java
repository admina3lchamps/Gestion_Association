package asso.gestion.model;

import jakarta.persistence.*;

import java.time.LocalDate;

/**
 * Tâche d'un événement. Sa date n'est pas enregistrée : elle est calculée à partir du Jour J de l'événement et
 * d'un décalage ({@link #getCalculatedTaskDate()}), si bien que déplacer l'événement déplace toutes ses tâches.
 * Le responsable est le <em>nom</em> d'un membre (ou « À définir », ou « All » pour une tâche collective), et, quand il a
 * été choisi dans la liste, l'identité de sa personne ({@link #getResponsiblePersonId()}, V67).
 */
@Entity
@Table(name = "planning_tasks")
public class PlanningTask {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "event_id", nullable = false)
    private AssociationEvent event;

    @Column(nullable = false, length = 500)
    private String description;

    @Column(nullable = false)
    private Integer offsetValue = 0;

    @Column(nullable = false)
    private String offsetUnit = "jours"; // "jours", "semaines", "mois"

    @Column(nullable = false)
    private String status = TaskStatus.TODO; // « À faire », « En cours », « Fait », « Annulé » (TaskStatus)

    @Column(nullable = false)
    private String responsible = "À définir";

    /**
     * Personne du responsable (identité du membre choisi, {@code member.MemberIdentity}) : c'est elle qui donne l'image de
     * la pastille. {@code null} : « À définir », « All », ou nom seul (initiales).
     */
    @Column(name = "responsible_person_id")
    private Long responsiblePersonId;

    private Boolean dayJTask = false;

    private Integer displayOrder = 0;

    @Column(name = "fixed_date")
    private LocalDate fixedDate;

    /** Catégorie de la tâche dans son événement (Finances, Achats…) ; {@code null} : « Autres ». */
    @Column(length = 60)
    private String category;

    public PlanningTask() {
    }

    public PlanningTask(AssociationEvent event, String description, Integer offsetValue, String offsetUnit, String status, String responsible, Boolean dayJTask, Integer displayOrder) {
        this.event = event;
        this.description = description;
        this.offsetValue = offsetValue;
        this.offsetUnit = offsetUnit;
        this.status = status;
        this.responsible = responsible;
        this.dayJTask = dayJTask;
        this.displayOrder = displayOrder;
    }

    /**
     * Calcule la date de la tâche : {@link #fixedDate} si une date exacte a été choisie au calendrier, sinon comme
     * la formule du classeur d'origine : IF(D="mois", EDATE(E, C), E + C * IF(D="semaines", 7, 1)).
     */
    @Transient
    public LocalDate getCalculatedTaskDate() {
        if (fixedDate != null) {
            return fixedDate;
        }
        if (event == null || event.getDateJ() == null) {
            return null;
        }
        LocalDate dateJ = event.getDateJ();
        int offset = offsetValue != null ? offsetValue : 0;
        String unit = offsetUnit != null ? offsetUnit.trim().toLowerCase() : "jours";
        if ("mois".equals(unit)) {
            return dateJ.plusMonths(offset);
        } else if ("semaines".equals(unit)) {
            return dateJ.plusDays((long) offset * 7L);
        } else {
            return dateJ.plusDays(offset);
        }
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public AssociationEvent getEvent() { return event; }
    public void setEvent(AssociationEvent event) { this.event = event; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public Integer getOffsetValue() { return offsetValue; }
    public void setOffsetValue(Integer offsetValue) { this.offsetValue = offsetValue; }

    public String getOffsetUnit() { return offsetUnit; }
    public void setOffsetUnit(String offsetUnit) { this.offsetUnit = offsetUnit; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public String getResponsible() { return responsible; }
    public void setResponsible(String responsible) { this.responsible = responsible; }

    public Long getResponsiblePersonId() { return responsiblePersonId; }
    public void setResponsiblePersonId(Long responsiblePersonId) { this.responsiblePersonId = responsiblePersonId; }

    public Boolean getDayJTask() { return dayJTask; }
    public void setDayJTask(Boolean dayJTask) { this.dayJTask = dayJTask; }

    public Integer getDisplayOrder() { return displayOrder; }
    public void setDisplayOrder(Integer displayOrder) { this.displayOrder = displayOrder; }

    public LocalDate getFixedDate() { return fixedDate; }
    public void setFixedDate(LocalDate fixedDate) { this.fixedDate = fixedDate; }

    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }

}
