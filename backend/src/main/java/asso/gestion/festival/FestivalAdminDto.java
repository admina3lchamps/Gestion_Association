package asso.gestion.festival;

import asso.gestion.security.AvatarController;
import com.fasterxml.jackson.annotation.JsonProperty;
import asso.gestion.admin.AdminEntryDto;

import java.time.LocalDateTime;

/**
 * Fiche administrative de la fête telle qu'envoyée à l'interface : les champs d'{@link AdminEntryDto}, avec un
 * commentaire unique (texte libre de la fiche) à la place de la liste de commentaires.
 *
 * @param contactPerson interlocuteur (déchiffré)
 * @param password      mot de passe : uniquement pour le bureau et les administrateurs (null pour les membres)
 * @param administratorPersonId personne du référent choisi dans la liste (pastille : image du compte relié à cette
 *                              personne) ; null : aucun référent, ou nom seul
 * @param comment       commentaire de la fiche (déchiffré)
 * @param editable      l'utilisateur courant peut modifier la fiche (bureau, administrateur ou propriétaire)
 * @param categoryId    catégorie (sous-onglet) ; une fiche sans catégorie reçoit la catégorie par défaut « Administratif »
 * @param categoryName  nom de cette catégorie
 */
public record FestivalAdminDto(
        Long id,
        String name,
        String contactPerson,
        String email,
        String phone,
        String website,
        String identifier,
        String password,
        String administrator,
        Long administratorPersonId,
        String comment,
        Integer displayOrder,
        String ownerUsername,
        String ownerName,
        LocalDateTime updatedAt,
        boolean editable,
        Long categoryId,
        String categoryName
) {
    /** Clé de l'image de profil du propriétaire de l'entrée ({@link AvatarController#keyOf}) : la pastille la retrouve par le compte. */
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public String ownerKey() {
        return AvatarController.keyOf(ownerUsername);
    }

    /**
     * Corps des requêtes de création et de modification (mêmes noms de champs que l'Administratif général).
     * Catégorie absente : catégorie par défaut à la création, inchangée à la modification. Mot de passe : pris en
     * compte pour le bureau et les administrateurs seulement. {@code administratorPersonId} : personne du membre choisi
     * dans la liste (le nom enregistré est alors le sien).
     */
    public record Payload(String name, String contactPerson, String email, String phone, String website,
                          String identifier, String password, String administrator, String comment, Long categoryId,
                          Long administratorPersonId) {}
}
