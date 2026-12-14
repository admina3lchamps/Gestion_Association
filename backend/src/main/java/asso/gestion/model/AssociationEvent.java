package asso.gestion.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.*;

import java.time.LocalDate;

/**
 * Activité ou réunion d'une saison (« Événement » dans l'interface) : date du Jour J, couleurs dans le planning,
 * responsable global et suivi des présences. Ses tâches ({@link PlanningTask}) sont datées par rapport au Jour J.
 * Sérialisée telle quelle en JSON (les noms des propriétés sont ceux attendus par l'interface).
 */
@Entity
@Table(name = "association_events")
public class AssociationEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "season_id", nullable = false)
    private Long seasonId;

    @Column(nullable = false)
    private String name;

    private LocalDate dateJ;

    private String periodLabel;

    /** Couleur des tâches (#RRGGBB). */
    private String taskColor;

    /** Couleur du Jour J, toujours calculée à partir de taskColor (voir EventColors). */
    private String dayJColor;

    private String globalResponsible;

    /**
     * Personne du responsable global (identité du membre choisi, {@code member.MemberIdentity}) : c'est elle qui donne
     * l'image de la pastille. {@code null} : « À définir », ou nom seul (initiales).
     */
    @Column(name = "global_responsible_person_id")
    private Long globalResponsiblePersonId;

    private Integer displayOrder;

    /** Colonne de l'activité affichée dans la matrice des présences (onglet Membres). */
    private Boolean trackAttendance = true;

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private Integer presenceWarnPct;

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private Integer presenceAlertPct;

    public AssociationEvent() {
    }

    public AssociationEvent(String name, LocalDate dateJ, String periodLabel, String taskColor, String dayJColor, String globalResponsible, Integer displayOrder, Boolean trackAttendance) {
        this.name = name;
        this.dateJ = dateJ;
        this.periodLabel = periodLabel;
        this.taskColor = taskColor;
        this.dayJColor = dayJColor;
        this.globalResponsible = globalResponsible;
        this.displayOrder = displayOrder;
        this.trackAttendance = trackAttendance;
    }

    public Long getSeasonId() { return seasonId; }
    public void setSeasonId(Long seasonId) { this.seasonId = seasonId; }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public LocalDate getDateJ() { return dateJ; }
    public void setDateJ(LocalDate dateJ) { this.dateJ = dateJ; }

    public String getPeriodLabel() { return periodLabel; }
    public void setPeriodLabel(String periodLabel) { this.periodLabel = periodLabel; }

    public String getTaskColor() { return taskColor; }
    public void setTaskColor(String taskColor) { this.taskColor = taskColor; }

    public String getDayJColor() { return dayJColor; }
    public void setDayJColor(String dayJColor) { this.dayJColor = dayJColor; }

    public String getGlobalResponsible() { return globalResponsible; }
    public void setGlobalResponsible(String globalResponsible) { this.globalResponsible = globalResponsible; }

    public Long getGlobalResponsiblePersonId() { return globalResponsiblePersonId; }
    public void setGlobalResponsiblePersonId(Long globalResponsiblePersonId) { this.globalResponsiblePersonId = globalResponsiblePersonId; }

    public Integer getDisplayOrder() { return displayOrder; }
    public void setDisplayOrder(Integer displayOrder) { this.displayOrder = displayOrder; }

    public Boolean getTrackAttendance() { return trackAttendance; }
    public void setTrackAttendance(Boolean trackAttendance) { this.trackAttendance = trackAttendance; }

    public Integer getPresenceWarnPct() { return presenceWarnPct; }
    public Integer getPresenceAlertPct() { return presenceAlertPct; }

    public void setPresenceThresholds(Integer warn, Integer alert) {
        this.presenceWarnPct = warn;
        this.presenceAlertPct = alert;
    }
}
