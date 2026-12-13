package asso.gestion.history;

import asso.gestion.security.AvatarController;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Une modification de l'historique, telle qu'affichée dans l'onglet Historique (administrateurs).
 *
 * @param revertedById   modification qui a annulé celle-ci (null si elle n'est pas annulée)
 * @param revertOfId     modification annulée par celle-ci (null s'il ne s'agit pas d'une annulation)
 * @param requiresBureau annulation réservée au bureau (touche une table « bureau »)
 * @param details        description lisible des lignes modifiées (limitée, voir ChangeLogService)
 */
public record ChangeEntryDto(
        Long id,
        LocalDateTime createdAt,
        String username,
        String displayName,
        String label,
        Long revertedById,
        Long revertOfId,
        boolean requiresBureau,
        int inserts,
        int updates,
        int deletes,
        List<String> details
) {
    /** Clé de l'image de profil du compte qui a fait la modification ({@link AvatarController#keyOf}) : la pastille la retrouve par le compte. */
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public String avatarKey() {
        return AvatarController.keyOf(username);
    }
}
