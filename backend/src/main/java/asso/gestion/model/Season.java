package asso.gestion.model;

import jakarta.persistence.*;

import java.time.LocalDate;

/**
 * Saison du planning : du 1er août de {@code startYear} au 31 juillet de {@code startYear + 1}.
 */
@Entity
@Table(name = "seasons")
public class Season {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "start_year", nullable = false, unique = true)
    private Integer startYear;

    public Season() {
    }

    public Season(Integer startYear) {
        this.startYear = startYear;
    }

    public LocalDate getStartDate() {
        return LocalDate.of(startYear, 8, 1);
    }

    public LocalDate getEndDate() {
        return LocalDate.of(startYear + 1, 7, 31);
    }

    public String getLabel() {
        return startYear + "–" + (startYear + 1);
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Integer getStartYear() { return startYear; }
    public void setStartYear(Integer startYear) { this.startYear = startYear; }
}
