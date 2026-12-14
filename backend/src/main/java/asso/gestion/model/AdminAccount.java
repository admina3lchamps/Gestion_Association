package asso.gestion.model;

import jakarta.persistence.*;

import java.time.LocalDateTime;

/**
 * Entrée de l'onglet « Administratif » : compte en ligne, portail ou contact (partenaire, prestataire…).
 * Le mot de passe n'est transmis qu'au bureau et aux administrateurs ; le propriétaire (créateur) peut modifier
 * son entrée même s'il n'est que membre.
 */
@Entity
@Table(name = "admin_accounts")
public class AdminAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @Column(length = 500)
    private String website;

    @Column(length = 500)
    private String identifier;

    private String administrator;

    /**
     * Personne du référent (identité du membre choisi, {@code member.MemberIdentity}) : c'est elle qui donne l'image de la
     * pastille. {@code null} : aucun référent, ou nom seul (initiales).
     */
    @Column(name = "administrator_person_id")
    private Long administratorPersonId;

    /** Création uniquement : premier commentaire de l'entrée (non enregistré dans cette table, voir comments) */
    @Transient
    private String comment;

    private Integer displayOrder = 0;

    private String contactPerson;

    private String email;

    @Column(length = 100)
    private String phone;

    /** Mot de passe chiffré (enc:v1:…, voir PasswordCipher) ; en clair seulement sans clé de chiffrement configurée. */
    @Column(length = 2000)
    private String password;

    /** Compte Microsoft 365 du propriétaire (créateur), null pour les entrées reprises du classeur. */
    private String ownerUsername;

    private String ownerName;

    /** Date de la dernière modification du contenu (null pour les entrées jamais modifiées dans l'application). */
    private LocalDateTime updatedAt;

    /** Catégorie (sous-onglet, table admin_categories) ; null = catégorie par défaut « Administratif ». */
    private Long categoryId;

    public AdminAccount() {
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getWebsite() { return website; }
    public void setWebsite(String website) { this.website = website; }

    public String getIdentifier() { return identifier; }
    public void setIdentifier(String identifier) { this.identifier = identifier; }

    public String getAdministrator() { return administrator; }
    public void setAdministrator(String administrator) { this.administrator = administrator; }

    public Long getAdministratorPersonId() { return administratorPersonId; }
    public void setAdministratorPersonId(Long administratorPersonId) { this.administratorPersonId = administratorPersonId; }

    public String getComment() { return comment; }
    public void setComment(String comment) { this.comment = comment; }

    public Integer getDisplayOrder() { return displayOrder; }
    public void setDisplayOrder(Integer displayOrder) { this.displayOrder = displayOrder; }

    public String getContactPerson() { return contactPerson; }
    public void setContactPerson(String contactPerson) { this.contactPerson = contactPerson; }

    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }

    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }

    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }

    public String getOwnerUsername() { return ownerUsername; }
    public void setOwnerUsername(String ownerUsername) { this.ownerUsername = ownerUsername; }

    public String getOwnerName() { return ownerName; }
    public void setOwnerName(String ownerName) { this.ownerName = ownerName; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }

    public Long getCategoryId() { return categoryId; }
    public void setCategoryId(Long categoryId) { this.categoryId = categoryId; }
}
