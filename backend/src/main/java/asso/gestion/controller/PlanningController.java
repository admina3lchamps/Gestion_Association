package asso.gestion.controller;

import asso.gestion.dto.DashboardResponseDto;
import asso.gestion.dto.MemberMatrixDto.EventColumnDto;
import asso.gestion.dto.PlanningTaskDto;
import asso.gestion.history.ChangeEntryDto;
import asso.gestion.history.ChangeLogService;
import asso.gestion.lock.EditLock.Type;
import asso.gestion.lock.EditLockService;
import asso.gestion.model.AssociationEvent;
import asso.gestion.model.Member;
import asso.gestion.model.PlanningTask;
import asso.gestion.model.Season;
import asso.gestion.service.PlanningService;
import asso.gestion.service.SeasonService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * API principale du planning : tableau de bord d'une saison, saisons, événements, tâches, membres, présences et
 * historique des modifications.
 * <p>
 * Ce contrôleur reste « mince » : il vérifie les verrous d'édition ({@link EditLockService}), enregistre chaque
 * écriture dans l'historique avec un libellé lisible ({@link ChangeLogService#record}) et délègue le travail à
 * {@link PlanningService} / {@link SeasonService}. Les droits par URL sont définis dans SecurityConfig :
 * tâches et présences pour tous les membres, événements et membres pour le bureau, saisons suivantes et historique
 * pour les administrateurs.
 */
@RestController
@RequestMapping("/api")
public class PlanningController {

    private final PlanningService planningService;
    private final SeasonService seasonService;
    private final ChangeLogService changeLog;
    private final EditLockService locks;

    public PlanningController(PlanningService planningService, SeasonService seasonService, ChangeLogService changeLog,
                              EditLockService locks) {
        this.planningService = planningService;
        this.seasonService = seasonService;
        this.changeLog = changeLog;
        this.locks = locks;
    }

    /**
     * Données d'une saison (par défaut : la saison en cours).
     */
    @GetMapping("/dashboard")
    public DashboardResponseDto getDashboard(@RequestParam(required = false) Long seasonId) {
        return planningService.getFullDashboard(seasonId);
    }

    // --- Saisons (année du planning) ---

    /** Toutes les saisons (sélecteur de saison). */
    @GetMapping("/seasons")
    public List<SeasonService.SeasonDto> listSeasons() {
        return seasonService.list();
    }

    /**
     * Prépare la saison suivante (administrateurs) : copie des activités, tâches et membres de la saison la plus récente.
     */
    @PostMapping("/seasons/next")
    public SeasonService.SeasonDto createNextSeason() {
        Season next = changeLog.record("Création de la saison suivante (copie de la saison la plus récente)",
                seasonService::createNextSeason);
        return seasonService.describe(next);
    }

    /**
     * Supprime une saison et tout ce qui lui est rattaché (administrateurs). {@code confirm} : libellé de la saison, saisi
     * par l'administrateur pour confirmer (« 2025-2026 »). Enregistré dans l'Historique, donc annulable.
     */
    @DeleteMapping("/seasons/{id}")
    public List<SeasonService.SeasonDto> deleteSeason(@PathVariable Long id, @RequestParam String confirm) {
        Season season = seasonService.resolve(id);
        seasonService.checkDeletable(season, confirm);
        changeLog.record("Suppression de la saison " + season.getLabel(), () -> seasonService.delete(season));
        return seasonService.list();
    }

    // --- Événements (bureau) ---

    /**
     * @param template tâches créées automatiquement : {@code reunion}, {@code evenement} ou {@code aucun}
     *                 (absent : déduit du nom, « réunion » → réunion, sinon événement)
     */
    @PostMapping("/events")
    public AssociationEvent createEvent(@RequestParam(required = false) Long seasonId,
                                        @RequestParam(required = false) String template,
                                        @RequestBody AssociationEvent event) {
        Long target = seasonId != null ? seasonId : event.getSeasonId();
        return changeLog.record("Création de l'événement « " + event.getName() + " »", () -> {
            AssociationEvent created = planningService.createEvent(target, event);
            planningService.createTemplateTasks(created, EventTemplates.resolve(template, created.getName()));
            return created;
        });
    }

    /** Copie de l'événement et de ses tâches (statuts remis à « À faire », sans les commentaires). */
    @PostMapping("/events/{id}/duplicate")
    public AssociationEvent duplicateEvent(@PathVariable Long id) {
        return changeLog.record("Création de l'événement « " + planningService.eventName(id) + " (copie) » (duplication)",
                () -> planningService.duplicateEvent(id));
    }

    @PutMapping("/events/{id}")
    public AssociationEvent updateEvent(@PathVariable Long id, @RequestBody AssociationEvent event) {
        locks.checkNotLockedByOther(Type.EVENT, id);
        return changeLog.record("Modification de l'événement « " + planningService.eventName(id) + " »",
                () -> planningService.updateEvent(id, event));
    }

    /** Seuils propres à l'événement (administrateurs) ; deux valeurs null rétablissent l'héritage. */
    @PutMapping("/events/{id}/presence-thresholds")
    public EventColumnDto updateEventPresenceThresholds(@PathVariable Long id, @RequestBody JsonNode payload) {
        Integer warn = presencePercentage(payload.get("presenceWarnPct"));
        Integer alert = presencePercentage(payload.get("presenceAlertPct"));
        if ((warn == null) != (alert == null)) {
            throw new IllegalArgumentException("Renseignez les deux seuils de présence ou réinitialisez-les ensemble.");
        }
        if (alert != null && alert > warn) {
            throw new IllegalArgumentException("Le seuil rouge doit être inférieur ou égal au seuil orange.");
        }
        locks.checkNotLockedByOther(Type.EVENT, id);
        return changeLog.record("Modification des seuils de présence de l'événement « " + planningService.eventName(id) + " »",
                () -> planningService.updateEventPresenceThresholds(id, warn, alert));
    }

    private static Integer presencePercentage(JsonNode value) {
        if (value != null && value.isNull()) {
            return null;
        }
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()
                || value.intValue() < 0 || value.intValue() > 100) {
            throw new IllegalArgumentException(
                    "Les seuils de présence doivent tous deux être indiqués : des entiers de 0 à 100 % ou deux valeurs nulles.");
        }
        return value.intValue();
    }

    @DeleteMapping("/events/{id}")
    public ResponseEntity<Void> deleteEvent(@PathVariable Long id) {
        locks.checkNotLockedByOther(Type.EVENT, id);
        changeLog.record("Suppression de l'événement « " + planningService.eventName(id) + " » et de ses tâches",
                () -> planningService.deleteEvent(id));
        return ResponseEntity.noContent().build();
    }

    // --- Tâches (membres) ---

    /**
     * @param responsiblePersonId personne du membre choisi dans la liste (le nom enregistré est alors le sien) ; absente :
     *                            « À définir », « All » ou nom seul ({@code member.ResponsiblePersons})
     * @param category catégorie de la tâche ; absente : inchangée, vide ou « Autres » : sans catégorie
     * @param comment  création uniquement : premier commentaire de la tâche (les suivants via /api/comments)
     */
    public record TaskPayload(
            Long eventId,
            String description,
            Integer offsetValue,
            String offsetUnit,
            LocalDate fixedDate,
            Boolean clearFixedDate,
            String status,
            String responsible,
            Long responsiblePersonId,
            Boolean dayJTask,
            Integer displayOrder,
            String category,
            String comment
    ) {
        PlanningTask toTask() {
            PlanningTask task = new PlanningTask();
            task.setDescription(description);
            task.setOffsetValue(offsetValue);
            task.setOffsetUnit(offsetUnit);
            task.setFixedDate(fixedDate);
            task.setStatus(status);
            task.setResponsible(responsible);
            task.setResponsiblePersonId(responsiblePersonId);
            task.setDayJTask(dayJTask);
            task.setDisplayOrder(displayOrder);
            task.setCategory(category);
            return task;
        }
    }

    @PostMapping("/tasks")
    public PlanningTaskDto createTask(@RequestBody TaskPayload payload) {
        return changeLog.record("Ajout de la tâche « " + payload.description() + " » ("
                        + planningService.eventName(payload.eventId()) + ")",
                () -> planningService.createTask(payload.eventId(), payload.toTask(), payload.comment()));
    }

    @PutMapping("/tasks/{id}")
    public PlanningTaskDto updateTask(@PathVariable Long id, @RequestBody TaskPayload payload) {
        locks.checkNotLockedByOther(Type.TASK, id);
        return changeLog.record("Modification de la tâche " + planningService.taskLabel(id),
                () -> planningService.updateTask(id, payload.eventId(), payload.toTask(), Boolean.TRUE.equals(payload.clearFixedDate())));
    }

    @DeleteMapping("/tasks/{id}")
    public ResponseEntity<Void> deleteTask(@PathVariable Long id) {
        locks.checkNotLockedByOther(Type.TASK, id);
        changeLog.record("Suppression de la tâche " + planningService.taskLabel(id),
                () -> planningService.deleteTask(id));
        return ResponseEntity.noContent().build();
    }

    // --- Membres (bureau) & Présences (membres) ---

    @PostMapping("/members")
    public Member createMember(@RequestParam(required = false) Long seasonId, @RequestBody Member member) {
        Long target = seasonId != null ? seasonId : member.getSeasonId();
        return changeLog.record("Ajout du membre « " + member.getName() + " »",
                () -> planningService.createMember(target, member));
    }

    @PutMapping("/members/{id}")
    public Member updateMember(@PathVariable Long id, @RequestBody Member member) {
        locks.checkNotLockedByOther(Type.MEMBER, id);
        return changeLog.record("Modification du membre « " + planningService.memberName(id) + " »",
                () -> planningService.updateMember(id, member));
    }

    @DeleteMapping("/members/{id}")
    public ResponseEntity<Void> deleteMember(@PathVariable Long id) {
        locks.checkNotLockedByOther(Type.MEMBER, id);
        changeLog.record("Retrait du membre « " + planningService.memberName(id) + " »",
                () -> planningService.deleteMember(id));
        return ResponseEntity.noContent().build();
    }

    public record AttendancePayload(Long memberId, Long eventId, String status) {}

    /** Présence d'un membre à un événement (statut vide : non renseigné). */
    @PutMapping("/attendances")
    public ResponseEntity<Map<String, String>> updateAttendance(@RequestBody AttendancePayload payload) {
        locks.checkNotLockedByOther(Type.MEMBER, payload.memberId());
        String status = payload.status() == null || payload.status().isBlank() ? "non renseigné" : payload.status();
        changeLog.record("Présence de « " + planningService.memberName(payload.memberId()) + " » à « "
                        + planningService.eventName(payload.eventId()) + " » : " + status,
                () -> planningService.updateAttendance(payload.memberId(), payload.eventId(), payload.status()));
        return ResponseEntity.ok(Map.of("status", "updated"));
    }

    // --- Historique des modifications ---

    /** Dernières modifications (administrateurs). */
    @GetMapping("/changes")
    public List<ChangeEntryDto> listChanges(@RequestParam(defaultValue = "200") int limit) {
        return changeLog.list(limit);
    }

    public record RestoreRequest(LocalDateTime at, String token, boolean confirm) {}

    /** Retour groupé : l'aperçu n'écrit rien ; la confirmation exige le même aperçu, sans possibilité de forcer. */
    @PostMapping("/changes/restore/preview")
    public ChangeLogService.RestorePreview previewRestore(@RequestBody RestoreRequest request) {
        return changeLog.previewRestore(request.at());
    }

    @PostMapping("/changes/restore")
    public ChangeEntryDto restoreChanges(@RequestBody RestoreRequest request) {
        return changeLog.restoreTo(request.at(), request.token(), request.confirm());
    }

    /** Annule une modification ; 409 si des modifications plus récentes l'empêchent (sauf {@code force=true}). */
    @PostMapping("/changes/{id}/undo")
    public ChangeEntryDto undoChange(@PathVariable long id, @RequestParam(defaultValue = "false") boolean force) {
        return changeLog.undo(id, force);
    }
}
