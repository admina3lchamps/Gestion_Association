package asso.gestion.dto;

import java.util.List;
import java.util.Map;

/**
 * Matrice des présences (onglet Membres) : une colonne par activité dont la présence est suivie, une ligne par membre.
 *
 * @param totalMembersPresentByEvent nombre de présents de catégorie « MEMBRE », par identifiant d'activité
 * @param totalAllPresentByEvent     nombre total de présents (membres et bénévoles), par identifiant d'activité
 */
public record MemberMatrixDto(
    List<EventColumnDto> events,
    List<MemberRowDto> rows,
    Map<Long, Integer> totalMembersPresentByEvent,
    Map<Long, Integer> totalAllPresentByEvent
) {
    public record EventColumnDto(Long id, String name, String dateJ) {}

    /** @param attendances statut de présence par identifiant d'activité (chaîne vide : non renseigné) */
    public record MemberRowDto(
        Long id,
        String name,
        String category,
        Integer displayOrder,
        Map<Long, String> attendances
    ) {}
}
