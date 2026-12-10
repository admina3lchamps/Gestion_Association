package asso.gestion.model;

import jakarta.persistence.*;

/**
 * Membre ou bénévole d'une saison (onglet Membres). Chaque saison a sa propre liste (copiée lors de la préparation
 * de la saison suivante) ; le nom sert de responsable dans les tâches.
 */
@Entity
@Table(name = "members")
public class Member {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "season_id", nullable = false)
    private Long seasonId;

    @Column(nullable = false)
    private String name;

    /**
     * "MEMBRE" (lignes 4-19 du classeur) ou "BENEVOLE" (lignes 25+ du classeur, comptabilisés dans Total Présents)
     */
    @Column(nullable = false)
    private String category = "MEMBRE";

    private Integer displayOrder = 0;

    /**
     * Membre désactivé (parti, ou qui a changé de rôle) : il garde ce dont il a la charge et ses présences, mais ne se
     * désigne plus, ne compte plus dans les présences et n'est pas recopié dans la saison suivante. Seuls les
     * administrateurs le changent (paquet {@code member}) : les routes du bureau ne le lisent jamais dans la fiche reçue.
     */
    @Column(nullable = false)
    private boolean inactive;

    /**
     * Personne qu'est ce membre, la même d'une saison à l'autre ; absente sur une ligne d'avant V63 : la personne est
     * alors désignée par {@link #id}. Toujours lire l'identité par {@link asso.gestion.member.MemberIdentity}. Posée par
     * le serveur (nouveau membre, saison suivante), jamais lue dans une fiche reçue.
     */
    @Column(name = "person_id")
    private Long personId;

    /**
     * Membre du bureau de la saison, et sa fonction (facultative). Réglés par les administrateurs seulement : les
     * routes du bureau ne les lisent jamais dans la fiche reçue. Recopiés à la saison suivante.
     */
    @Column(nullable = false)
    private boolean bureau;

    @Column(name = "bureau_function", length = 100)
    private String bureauFunction;

    public Member() {
    }

    public Member(String name, String category, Integer displayOrder) {
        this.name = name;
        this.category = category;
        this.displayOrder = displayOrder;
    }

    public Long getSeasonId() { return seasonId; }
    public void setSeasonId(Long seasonId) { this.seasonId = seasonId; }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }

    public Integer getDisplayOrder() { return displayOrder; }
    public void setDisplayOrder(Integer displayOrder) { this.displayOrder = displayOrder; }

    public boolean isInactive() { return inactive; }
    public void setInactive(boolean inactive) { this.inactive = inactive; }

    public Long getPersonId() { return personId; }
    public void setPersonId(Long personId) { this.personId = personId; }

    public boolean isBureau() { return bureau; }
    public void setBureau(boolean bureau) { this.bureau = bureau; }

    public String getBureauFunction() { return bureauFunction; }
    public void setBureauFunction(String bureauFunction) { this.bureauFunction = bureauFunction; }
}
