package asso.gestion.message;

import jakarta.persistence.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** Message du bureau aux utilisateurs : fenêtre à l'ouverture de l'application et, s'il est épinglé, bandeau. */
@Entity
@Table(name = "user_messages")
public class UserMessage {

    public static final int MAX_TITLE_LENGTH = 200;
    public static final int MAX_BODY_LENGTH = 4000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = MAX_TITLE_LENGTH)
    private String title;

    @Column(length = MAX_BODY_LENGTH)
    private String body;

    /** Premier jour d'affichage (inclus) ; null : dès maintenant. */
    private LocalDate startDate;

    /** Dernier jour d'affichage (inclus) ; null : sans fin. */
    private LocalDate endDate;

    @Column(nullable = false)
    private boolean pinned;

    private String createdBy;

    /** Compte de l'auteur (sa pastille retrouve son image par ce compte, jamais par {@link #createdBy}) ; null : inconnu. */
    private String createdByUsername;

    @Column(nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    /** Vrai si {@code day} est dans la période d'affichage (dates incluses). */
    public boolean isActiveOn(LocalDate day) {
        return (startDate == null || !day.isBefore(startDate)) && (endDate == null || !day.isAfter(endDate));
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getBody() { return body; }
    public void setBody(String body) { this.body = body; }

    public LocalDate getStartDate() { return startDate; }
    public void setStartDate(LocalDate startDate) { this.startDate = startDate; }

    public LocalDate getEndDate() { return endDate; }
    public void setEndDate(LocalDate endDate) { this.endDate = endDate; }

    public boolean isPinned() { return pinned; }
    public void setPinned(boolean pinned) { this.pinned = pinned; }

    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }

    public String getCreatedByUsername() { return createdByUsername; }
    public void setCreatedByUsername(String createdByUsername) { this.createdByUsername = createdByUsername; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
