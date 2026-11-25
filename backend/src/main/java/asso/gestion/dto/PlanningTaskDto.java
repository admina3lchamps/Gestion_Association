package asso.gestion.dto;

import asso.gestion.comment.CommentService.CommentDto;
import asso.gestion.model.PlanningTask;

import java.time.LocalDate;
import java.util.List;

/**
 * Tâche du planning telle qu'envoyée à l'interface, avec les informations utiles de son événement (nom, date J,
 * couleurs) pour éviter une jointure côté navigateur.
 *
 * @param taskDate date calculée : date J de l'événement + décalage ({@code offsetValue} {@code offsetUnit})
 * @param category catégorie de la tâche dans son événement ({@code null} : « Autres »)
 * @param comments commentaires, du plus récent au plus ancien (triangle rouge dans le planning s'il y en a)
 */
public record PlanningTaskDto(
    Long id,
    Long eventId,
    String eventName,
    LocalDate dateJ,
    String eventTaskColor,
    String eventDayJColor,
    String globalResponsible,
    String description,
    Integer offsetValue,
    String offsetUnit,
    LocalDate fixedDate,
    LocalDate taskDate,
    String status,
    String responsible,
    Boolean dayJTask,
    Integer displayOrder,
    String category,
    List<CommentDto> comments
) {
    public static PlanningTaskDto fromEntity(PlanningTask task, List<CommentDto> comments) {
        var ev = task.getEvent();
        return new PlanningTaskDto(
            task.getId(),
            ev.getId(),
            ev.getName(),
            ev.getDateJ(),
            ev.getTaskColor(),
            ev.getDayJColor(),
            ev.getGlobalResponsible(),
            task.getDescription(),
            task.getOffsetValue(),
            task.getOffsetUnit(),
            task.getFixedDate(),
            task.getCalculatedTaskDate(),
            task.getStatus(),
            task.getResponsible(),
            task.getDayJTask(),
            task.getDisplayOrder(),
            task.getCategory(),
            comments == null ? List.of() : comments
        );
    }
}
