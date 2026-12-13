package asso.gestion.dto;

import java.util.List;
import java.util.Map;

/**
 * Matrice des présences (onglet Membres) : une colonne par activité dont la présence est suivie, une ligne par membre.
 *
 * Un membre désactivé garde sa ligne ({@code inactive}) et ses présences passées, mais n'entre dans aucun total.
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
    /** Deux seuils nuls signifient que l'activité hérite des seuils globaux. */
    public record EventColumnDto(Long id, String name, String dateJ, Integer presenceWarnPct, Integer presenceAlertPct) {}

    /**
     * @param inactive    membre désactivé : plus désigné, plus compté, présences lisibles mais plus modifiables
     * @param attendances statut de présence par identifiant d'activité (chaîne vide : non renseigné)
     * @param personId    personne qu'est ce membre, stable d'une saison à l'autre ({@code MemberIdentity}) : sa pastille
     *                    porte l'image du compte relié à cette personne
     */
    public record MemberRowDto(
        Long id,
        String name,
        String category,
        Integer displayOrder,
        boolean inactive,
        Map<Long, String> attendances,
        Long personId
    ) {}
}
