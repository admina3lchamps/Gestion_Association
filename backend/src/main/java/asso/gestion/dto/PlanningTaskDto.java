package asso.gestion.dto;

import asso.gestion.comment.CommentService.CommentDto;
import asso.gestion.model.PlanningTask;

import java.time.LocalDate;
import java.util.List;

/**
 * Tâche du planning telle qu'envoyée à l'interface, avec les informations utiles de son événement (nom, date J,
 * couleur des tâches) pour éviter une jointure côté navigateur.
 *
 * @param taskDate date calculée : date J de l'événement + décalage ({@code offsetValue} {@code offsetUnit})
 * @param responsiblePersonId personne du responsable, choisi dans la liste (pastille : image du compte relié à cette
 *                            personne) ; {@code null} : « À définir », « All » ou nom seul
 * @param category catégorie de la tâche dans son événement ({@code null} : « Autres »)
 * @param comments commentaires, du plus récent au plus ancien (triangle rouge dans le planning s'il y en a)
 * @param attachmentCount nombre de pièces jointes (compteur des listes de tâches ; le détail est lu à l'ouverture de la fiche)
 */
public record PlanningTaskDto(
    Long id,
    Long eventId,
    String eventName,
    LocalDate dateJ,
    String eventTaskColor,
    String description,
    Integer offsetValue,
    String offsetUnit,
    LocalDate fixedDate,
    LocalDate taskDate,
    String status,
    String responsible,
    Long responsiblePersonId,
    Boolean dayJTask,
    Integer displayOrder,
    String category,
    List<CommentDto> comments,
    int attachmentCount
) {
    public static PlanningTaskDto fromEntity(PlanningTask task, List<CommentDto> comments, Integer attachmentCount) {
        var ev = task.getEvent();
        return new PlanningTaskDto(
            task.getId(),
            ev.getId(),
            ev.getName(),
            ev.getDateJ(),
            ev.getTaskColor(),
            task.getDescription(),
            task.getOffsetValue(),
            task.getOffsetUnit(),
            task.getFixedDate(),
            task.getCalculatedTaskDate(),
            task.getStatus(),
            task.getResponsible(),
            task.getResponsiblePersonId(),
            task.getDayJTask(),
            task.getDisplayOrder(),
            task.getCategory(),
            comments == null ? List.of() : comments,
            attachmentCount == null ? 0 : attachmentCount
        );
    }
}
