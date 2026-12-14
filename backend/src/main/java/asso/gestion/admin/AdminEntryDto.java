package asso.gestion.admin;

import asso.gestion.security.AvatarController;
import com.fasterxml.jackson.annotation.JsonProperty;
import asso.gestion.comment.CommentService.CommentDto;
import asso.gestion.model.AdminAccount;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Entrée administrative telle qu'envoyée à l'interface.
 *
 * @param password mot de passe : uniquement pour le bureau et les administrateurs (null pour les membres)
 * @param administratorPersonId personne du référent choisi dans la liste (pastille : image du compte relié à cette
 *                              personne) ; null : aucun référent, ou nom seul
 * @param comments commentaires, du plus récent au plus ancien
 * @param editable l'utilisateur courant peut modifier l'entrée (bureau, administrateur ou propriétaire)
 * @param categoryId catégorie (sous-onglet) ; une entrée sans catégorie reçoit la catégorie par défaut « Administratif »
 * @param categoryName nom de cette catégorie
 */
public record AdminEntryDto(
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
        List<CommentDto> comments,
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
     * @param password   mot de passe déchiffré, ou null s'il ne doit pas être transmis
     * @param categoryId catégorie effective (celle de l'entrée, ou la catégorie par défaut)
     */
    static AdminEntryDto of(AdminAccount a, String password, boolean editable,
                            List<CommentDto> comments, Long categoryId, String categoryName) {
        return new AdminEntryDto(a.getId(), a.getName(), a.getContactPerson(), a.getEmail(), a.getPhone(),
                a.getWebsite(), a.getIdentifier(), password, a.getAdministrator(), a.getAdministratorPersonId(),
                comments == null ? List.of() : comments, a.getDisplayOrder(), a.getOwnerUsername(), a.getOwnerName(), a.getUpdatedAt(), editable,
                categoryId, categoryName);
    }
}
