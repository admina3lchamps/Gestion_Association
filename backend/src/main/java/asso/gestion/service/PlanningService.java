package asso.gestion.service;

import asso.gestion.admin.AdminEntryService;
import asso.gestion.attachment.TaskAttachmentService;
import asso.gestion.comment.CommentService;
import asso.gestion.controller.EventTemplates;
import asso.gestion.dto.DashboardResponseDto;
import asso.gestion.dto.MemberMatrixDto;
import asso.gestion.dto.PlanningTaskDto;
import asso.gestion.member.InactiveMembers;
import asso.gestion.member.MemberIdentity;
import asso.gestion.member.MemberNames;
import asso.gestion.member.ResponsiblePersons;
import asso.gestion.member.ResponsiblePersons.Responsible;
import asso.gestion.model.*;
import asso.gestion.repository.*;
import asso.gestion.security.CurrentUserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Règles métier du planning d'une saison : tableau de bord (activités, tâches, matrice des présences), création et
 * modification des événements, tâches, membres et présences.
 * <p>
 * Toute écriture vérifie d'abord que la saison n'est pas terminée ({@link SeasonService#requireEditable}). Les droits
 * (bureau / membre) sont vérifiés par SecurityConfig, et l'historique par l'appelant ({@code PlanningController}, qui
 * enveloppe chaque appel dans {@code ChangeLogService.record}).
 * <p>
 * Les responsables des tâches sont des <em>noms</em> de membres (texte), pas des clés étrangères : renommer un membre
 * met donc à jour les tâches et activités de la saison. Un responsable choisi dans la liste porte en plus l'identité de
 * sa personne (V67, {@link ResponsiblePersons} : le nom découle de l'identité, un nom seul n'est jamais rapproché d'un
 * membre) ; renommage et recopie la gardent avec le nom, « À définir » la retire. Le bureau ne retire plus un membre
 * (il viderait son planning) : un administrateur le désactive, transfère ce dont il a la charge ou le supprime (paquet
 * {@code member}) ; un membre désactivé ne se désigne plus ({@link InactiveMembers}) et ne compte plus dans les
 * présences.
 */
@Service
public class PlanningService {

    /** Responsable par défaut d'une tâche ou d'une activité. */
    private static final String UNASSIGNED = "À définir";
    /** Statut d'une nouvelle tâche. */
    private static final String STATUS_TODO = TaskStatus.TODO;
    private static final String STATUS_DONE = TaskStatus.DONE;
    private static final String DAY_J_RESPONSIBLE = "All";
    /** Couleur des tâches d'un nouvel événement si aucune n'est choisie. */
    private static final String DEFAULT_TASK_COLOR = "#9DC3E6";
    /**
     * Ordre d'une tâche ajoutée sans ordre : en dernier parmi les tâches du même jour (l'affichage est trié par date,
     * l'ordre ne sert qu'à départager deux tâches du même jour).
     */
    private static final int DEFAULT_TASK_ORDER = 10_000;
    /** Catégories de tâches proposées à tous ; le bureau peut en créer d'autres. */
    public static final List<String> TASK_CATEGORIES =
            List.of("Finances", "Achats", "Communication", "Préparation", "Déclarations", "Animation");
    /** Groupe des tâches sans catégorie (jamais enregistré). */
    private static final String OTHER_CATEGORY = "Autres";
    private static final int MAX_CATEGORY_LENGTH = 60;
    /** Statut de présence compté dans les totaux de la matrice. */
    private static final String PRESENT = "Présent";
    /** Catégorie des membres de l'association (les bénévoles, « BENEVOLE », ne comptent que dans le total général). */
    private static final String CATEGORY_MEMBER = "MEMBRE";
    /** Participant supplémentaire (bénévole, sans compte) */
    private static final String CATEGORY_VOLUNTEER = "BENEVOLE";

    private final AssociationEventRepository eventRepository;
    private final PlanningTaskRepository taskRepository;
    private final MemberRepository memberRepository;
    private final MemberAttendanceRepository attendanceRepository;
    private final AdminEntryService adminEntryService;
    private final SeasonService seasonService;
    private final CommentService commentService;
    private final TaskAttachmentService attachmentService;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final CurrentUserService currentUser;
    private final InactiveMembers inactiveMembers;
    private final ResponsiblePersons responsibles;

    public PlanningService(
            AssociationEventRepository eventRepository,
            PlanningTaskRepository taskRepository,
            MemberRepository memberRepository,
            MemberAttendanceRepository attendanceRepository,
            AdminEntryService adminEntryService,
            SeasonService seasonService,
            CommentService commentService,
            TaskAttachmentService attachmentService,
            org.springframework.jdbc.core.JdbcTemplate jdbc,
            CurrentUserService currentUser,
            InactiveMembers inactiveMembers,
            ResponsiblePersons responsibles) {
        this.inactiveMembers = inactiveMembers;
        this.responsibles = responsibles;
        this.jdbc = jdbc;
        this.currentUser = currentUser;
        this.eventRepository = eventRepository;
        this.taskRepository = taskRepository;
        this.memberRepository = memberRepository;
        this.attendanceRepository = attendanceRepository;
        this.adminEntryService = adminEntryService;
        this.seasonService = seasonService;
        this.commentService = commentService;
        this.attachmentService = attachmentService;
    }

    /**
     * Toutes les données d'une saison pour l'interface (par défaut : la saison en cours) : activités, tâches avec leurs
     * commentaires et leur nombre de pièces jointes, matrice des présences et entrées administratives.
     */
    @Transactional(readOnly = true)
    public DashboardResponseDto getFullDashboard(Long seasonId) {
        Season season = seasonService.resolve(seasonId);

        // Activités triées par date J ; tâches triées par date de tâche à l'intérieur de chaque activité
        List<AssociationEvent> events = eventRepository.findBySeasonIdOrderByDateJAscDisplayOrderAscIdAsc(season.getId());
        List<PlanningTask> tasks = sortedTasks(season.getId(), events);
        Map<Long, List<CommentService.CommentDto>> comments = commentService.all(CommentService.Target.TASK);
        Map<Long, Integer> attachments = attachmentService.countsBySeason(season.getId());
        List<PlanningTaskDto> taskDtos = tasks.stream()
                .map(t -> PlanningTaskDto.fromEntity(t, comments.get(t.getId()), attachments.get(t.getId()))).toList();

        List<Member> members = memberRepository.findBySeasonIdOrderByDisplayOrderAscIdAsc(season.getId());
        MemberMatrixDto matrix = buildMemberMatrix(season.getId(), events, members);

        return new DashboardResponseDto(seasonService.describe(season), events, taskDtos, matrix,
                adminEntryService.list());
    }

    /** Tâches de la saison : par activité (ordre de {@code events}), puis par date, ordre et identifiant. */
    private List<PlanningTask> sortedTasks(Long seasonId, List<AssociationEvent> events) {
        Map<Long, Integer> eventRank = new HashMap<>();
        for (int i = 0; i < events.size(); i++) {
            eventRank.put(events.get(i).getId(), i);
        }
        List<PlanningTask> tasks = new ArrayList<>(taskRepository.findByEvent_SeasonId(seasonId));
        tasks.sort(Comparator
                .comparing((PlanningTask t) -> eventRank.getOrDefault(t.getEvent().getId(), Integer.MAX_VALUE))
                .thenComparing(PlanningTask::getCalculatedTaskDate, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(t -> t.getDisplayOrder() == null ? Integer.MAX_VALUE : t.getDisplayOrder())
                .thenComparing(PlanningTask::getId));
        return tasks;
    }

    /**
     * Matrice des présences (onglet Membres) : une colonne par activité suivie, une ligne par membre, et les totaux de
     * présents par activité (tous, et membres de l'association uniquement).
     */
    private MemberMatrixDto buildMemberMatrix(Long seasonId, List<AssociationEvent> events, List<Member> members) {
        List<AssociationEvent> attendanceEvents = events.stream()
                .filter(e -> Boolean.TRUE.equals(e.getTrackAttendance()))
                .toList();

        List<MemberMatrixDto.EventColumnDto> eventCols = attendanceEvents.stream()
                .map(PlanningService::eventColumn)
                .toList();

        Map<Long, Map<Long, String>> attendanceByMember = new HashMap<>();
        for (MemberAttendance ma : attendanceRepository.findByMember_SeasonId(seasonId)) {
            attendanceByMember.computeIfAbsent(ma.getMember().getId(), k -> new HashMap<>())
                    .put(ma.getEvent().getId(), ma.getStatus());
        }

        Map<Long, Integer> totalMembersPresent = new LinkedHashMap<>();
        Map<Long, Integer> totalAllPresent = new LinkedHashMap<>();
        for (AssociationEvent ev : attendanceEvents) {
            totalMembersPresent.put(ev.getId(), 0);
            totalAllPresent.put(ev.getId(), 0);
        }

        List<MemberMatrixDto.MemberRowDto> rows = new ArrayList<>();
        for (Member m : members) {
            Map<Long, String> memberAtt = new LinkedHashMap<>();
            Map<Long, String> stored = attendanceByMember.getOrDefault(m.getId(), Map.of());
            for (AssociationEvent ev : attendanceEvents) {
                String status = stored.getOrDefault(ev.getId(), "");
                memberAtt.put(ev.getId(), status);
                // Un membre désactivé garde ses présences passées, lisibles, mais n'entre plus dans aucun total
                if (!m.isInactive() && PRESENT.equalsIgnoreCase(status)) {
                    totalAllPresent.merge(ev.getId(), 1, Integer::sum);
                    if (CATEGORY_MEMBER.equalsIgnoreCase(m.getCategory())) {
                        totalMembersPresent.merge(ev.getId(), 1, Integer::sum);
                    }
                }
            }
            rows.add(new MemberMatrixDto.MemberRowDto(m.getId(), m.getName(), m.getCategory(), m.getDisplayOrder(),
                    m.isInactive(), memberAtt, MemberIdentity.personOf(m)));
        }

        return new MemberMatrixDto(eventCols, rows, totalMembersPresent, totalAllPresent);
    }

    /** Responsable absent, vide ou « À définir ». */
    private static boolean isUnassigned(String responsible) {
        return responsible == null || responsible.isBlank() || UNASSIGNED.equalsIgnoreCase(responsible.trim());
    }

    // --- Libellés utilisés dans l'historique des modifications ---

    @Transactional(readOnly = true)
    public String eventName(Long id) {
        return id == null ? "?" : eventRepository.findById(id).map(AssociationEvent::getName).orElse("#" + id);
    }

    @Transactional(readOnly = true)
    public String taskLabel(Long id) {
        return taskRepository.findById(id)
                .map(t -> "« " + t.getDescription() + " » (" + t.getEvent().getName() + ")")
                .orElse("#" + id);
    }

    @Transactional(readOnly = true)
    public String memberName(Long id) {
        return id == null ? "?" : memberRepository.findById(id).map(Member::getName).orElse("#" + id);
    }

    // --- Événements (par saison) ---

    /**
     * Crée un événement dans la saison (par défaut : la saison en cours). Valeurs par défaut : date J = début de saison,
     * dernier rang, couleur bleue, responsable « À définir », présences suivies. Responsable global choisi dans la liste :
     * identité d'un membre de la saison, dont le nom est enregistré ({@link ResponsiblePersons}).
     */
    @Transactional
    public AssociationEvent createEvent(Long seasonId, AssociationEvent input) {
        return createEvent(seasonId, input, false);
    }

    /** @param copy copie d'un événement : le responsable global (nom et identité) est repris tel quel */
    private AssociationEvent createEvent(Long seasonId, AssociationEvent input, boolean copy) {
        Season season = seasonService.resolve(seasonId);
        seasonService.requireEditable(season.getId());
        input.setId(null);
        input.setSeasonId(season.getId());
        input.setPresenceThresholds(null, null);
        if (input.getDateJ() == null) {
            input.setDateJ(season.getStartDate());
        }
        if (input.getDisplayOrder() == null || input.getDisplayOrder() == 0) {
            input.setDisplayOrder(eventRepository.findBySeasonIdOrderByDateJAscDisplayOrderAscIdAsc(season.getId()).size() + 1);
        }
        // Couleur du Jour J : toujours calculée à partir de la couleur des tâches (plus foncée)
        input.setTaskColor(input.getTaskColor() == null || input.getTaskColor().isBlank()
                ? DEFAULT_TASK_COLOR : EventColors.normalize(input.getTaskColor()));
        input.setDayJColor(EventColors.dayJColor(input.getTaskColor()));
        if (!copy) {
            Responsible chosen = globalResponsible(season.getId(), input, null);
            input.setGlobalResponsible(chosen.name());
            input.setGlobalResponsiblePersonId(chosen.personId());
        }
        if (isUnassigned(input.getGlobalResponsible())) {
            input.setGlobalResponsible(UNASSIGNED);
            input.setGlobalResponsiblePersonId(null);
        } else if (!copy) {
            inactiveMembers.requireDesignable(season.getId(), input.getGlobalResponsible(), null);
        }
        if (input.getTrackAttendance() == null) {
            input.setTrackAttendance(true);
        }
        return eventRepository.save(input);
    }

    /** Tâches du modèle choisi, ajoutées au nouvel événement. */
    @Transactional
    public void createTemplateTasks(AssociationEvent event, EventTemplates.Template template) {
        int order = 1;
        for (EventTemplates.TemplateTask t : EventTemplates.tasks(template, event.getName())) {
            PlanningTask task = new PlanningTask();
            task.setDescription(t.description());
            task.setOffsetValue(t.offsetValue());
            task.setOffsetUnit(t.offsetUnit());
            task.setStatus(STATUS_TODO);
            task.setResponsible(t.responsible());
            task.setDayJTask(t.dayJ());
            task.setCategory(t.category());
            task.setDisplayOrder(order++);
            createTask(event.getId(), task, null);
        }
    }

    /** « Loto (copie) », puis « Loto (copie 2) »… : premier nom que la saison n'utilise pas encore. */
    private String freeCopyName(AssociationEvent source) {
        Set<String> used = new HashSet<>();
        eventRepository.findBySeasonIdOrderByDateJAscDisplayOrderAscIdAsc(source.getSeasonId())
                .forEach(e -> used.add(e.getName().strip().toLowerCase(Locale.ROOT)));
        String name = source.getName() + " (copie)";
        for (int n = 2; used.contains(name.toLowerCase(Locale.ROOT)); n++) {
            name = source.getName() + " (copie " + n + ")";
        }
        return name;
    }

    /** Copie d'un événement (même saison, même date) et de ses tâches remises à « À faire » (faites ou annulées), sans commentaires. */
    @Transactional
    public AssociationEvent duplicateEvent(Long id) {
        AssociationEvent source = eventRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Événement introuvable: " + id));
        seasonService.requireEditable(source.getSeasonId());
        AssociationEvent copy = new AssociationEvent();
        copy.setName(freeCopyName(source));
        copy.setDateJ(source.getDateJ());
        copy.setPeriodLabel(source.getPeriodLabel());
        copy.setTaskColor(source.getTaskColor());
        // La copie ne confie rien à un membre désactivé : ce qu'il portait y repasse à « À définir »
        // Le nom et l'identité de la personne sont recopiés ensemble
        Set<String> inactive = inactiveMembers.keys(source.getSeasonId());
        if (!inactive.contains(MemberNames.key(source.getGlobalResponsible()))) {
            copy.setGlobalResponsible(source.getGlobalResponsible());
            copy.setGlobalResponsiblePersonId(source.getGlobalResponsiblePersonId());
        }
        copy.setTrackAttendance(source.getTrackAttendance());
        AssociationEvent created = createEvent(source.getSeasonId(), copy, true);
        for (PlanningTask t : taskRepository.findByEvent_SeasonId(source.getSeasonId())) {
            if (t.getEvent().getId().equals(id)) {
                PlanningTask task = copyOfTask(t, source.getName(), created.getName());
                if (inactive.contains(MemberNames.key(task.getResponsible()))) {
                    task.setResponsible(UNASSIGNED);
                    task.setResponsiblePersonId(null);
                }
                createTask(created.getId(), task, null, true);
            }
        }
        return created;
    }

    /**
     * Copie d'une tâche, remise à « À faire ». Le nom de l'événement à la fin de la tâche Jour J
     * (« ★ JOUR J - Loto ») est remplacé par celui de la copie.
     */
    private static PlanningTask copyOfTask(PlanningTask t, String sourceEventName, String copyEventName) {
        PlanningTask task = new PlanningTask();
        String description = t.getDescription();
        if (Boolean.TRUE.equals(t.getDayJTask()) && description != null && description.endsWith(" - " + sourceEventName)) {
            description = description.substring(0, description.length() - sourceEventName.length()) + copyEventName;
        }
        task.setDescription(description);
        task.setOffsetValue(t.getOffsetValue());
        task.setOffsetUnit(t.getOffsetUnit());
        task.setFixedDate(t.getFixedDate());
        task.setStatus(STATUS_TODO);
        task.setResponsible(t.getResponsible());
        task.setResponsiblePersonId(t.getResponsiblePersonId());
        task.setDayJTask(t.getDayJTask());
        task.setDisplayOrder(t.getDisplayOrder());
        task.setCategory(t.getCategory());
        normalizeDayJ(task);
        return task;
    }

    /** Modifie un événement ; la couleur du Jour J est recalculée si la couleur des tâches change. */
    @Transactional
    public AssociationEvent updateEvent(Long id, AssociationEvent updated) {
        AssociationEvent existing = eventRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Événement introuvable: " + id));
        seasonService.requireEditable(existing.getSeasonId());
        // Avant de toucher à l'événement : la personne choisie est un membre de la saison, et un membre désactivé ne se
        // désigne plus (le garder n'est pas le désigner)
        Responsible chosen = globalResponsible(existing.getSeasonId(), updated,
                new Responsible(existing.getGlobalResponsible(), existing.getGlobalResponsiblePersonId()));
        if (!isUnassigned(chosen.name())) {
            inactiveMembers.requireDesignable(existing.getSeasonId(), chosen.name(), existing.getGlobalResponsible());
        }
        existing.setName(updated.getName());
        existing.setDateJ(updated.getDateJ());
        existing.setPeriodLabel(updated.getPeriodLabel());
        if (updated.getTaskColor() != null && !updated.getTaskColor().isBlank()) {
            existing.setTaskColor(EventColors.normalize(updated.getTaskColor()));
            existing.setDayJColor(EventColors.dayJColor(existing.getTaskColor()));
        }
        existing.setGlobalResponsible(isUnassigned(chosen.name()) ? UNASSIGNED : chosen.name());
        existing.setGlobalResponsiblePersonId(isUnassigned(chosen.name()) ? null : chosen.personId());
        if (updated.getTrackAttendance() != null) {
            existing.setTrackAttendance(updated.getTrackAttendance());
        }
        return eventRepository.save(existing);
    }

    /**
     * Responsable global demandé : membre choisi dans la liste (identité), sinon le nom seul ; sans identité et sans nom,
     * « À définir » ({@link ResponsiblePersons}).
     */
    private Responsible globalResponsible(long seasonId, AssociationEvent input, Responsible current) {
        if (input.getGlobalResponsiblePersonId() == null && isUnassigned(input.getGlobalResponsible())) {
            return new Responsible(UNASSIGNED, null);
        }
        return responsibles.chosen(seasonId, input.getGlobalResponsiblePersonId(), input.getGlobalResponsible(), current);
    }

    private static MemberMatrixDto.EventColumnDto eventColumn(AssociationEvent event) {
        return new MemberMatrixDto.EventColumnDto(event.getId(), event.getName(),
                event.getDateJ() != null ? event.getDateJ().toString() : "",
                event.getPresenceWarnPct(), event.getPresenceAlertPct());
    }

    @Transactional
    public MemberMatrixDto.EventColumnDto updateEventPresenceThresholds(Long id, Integer warn, Integer alert) {
        AssociationEvent existing = eventRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Événement introuvable: " + id));
        seasonService.requireEditable(existing.getSeasonId());
        existing.setPresenceThresholds(warn, alert);
        return eventColumn(existing);
    }

    /** Supprime l'événement avec ses tâches et ses présences. */
    @Transactional
    public void deleteEvent(Long id) {
        AssociationEvent existing = eventRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Événement introuvable: " + id));
        seasonService.requireEditable(existing.getSeasonId());
        attendanceRepository.deleteByEventId(id);
        taskRepository.deleteByEventId(id);
        eventRepository.deleteById(id);
    }

    // --- Tâches ---

    /**
     * Ajoute une tâche à un événement, avec des valeurs par défaut (décalage 0 jour, « À faire », « À définir ») et
     * un premier commentaire facultatif.
     */
    @Transactional
    public PlanningTaskDto createTask(Long eventId, PlanningTask input, String initialComment) {
        return createTask(eventId, input, initialComment, false);
    }

    /** @param copy copie d'une tâche (duplication d'un événement) : le responsable (nom et identité) est repris tel quel */
    private PlanningTaskDto createTask(Long eventId, PlanningTask input, String initialComment, boolean copy) {
        CommentService.normalize(initialComment);
        AssociationEvent event = eventRepository.findById(eventId)
                .orElseThrow(() -> new IllegalArgumentException("Événement introuvable: " + eventId));
        seasonService.requireEditable(event.getSeasonId());
        input.setEvent(event);
        input.setOffsetValue(clampOffset(input.getOffsetValue() == null ? 0 : input.getOffsetValue()));
        if (input.getOffsetUnit() == null || input.getOffsetUnit().isBlank()) input.setOffsetUnit("jours");
        if (input.getStatus() == null || input.getStatus().isBlank()) input.setStatus(STATUS_TODO);
        if (!copy) {
            Responsible chosen = responsible(event.getSeasonId(), input, null);
            input.setResponsible(chosen.name());
            input.setResponsiblePersonId(chosen.personId());
        }
        if (isUnassigned(input.getResponsible())) {
            input.setResponsible(UNASSIGNED);
            input.setResponsiblePersonId(null);
        } else if (!copy) {
            inactiveMembers.requireDesignable(event.getSeasonId(), input.getResponsible(), null);
        }
        if (input.getDayJTask() == null) {
            input.setDayJTask(input.getDescription() != null && input.getDescription().contains("JOUR J"));
        }
        if (input.getDisplayOrder() == null || input.getDisplayOrder() == 0) {
            input.setDisplayOrder(DEFAULT_TASK_ORDER);
        }
        input.setCategory(resolveCategory(input.getCategory(), event.getSeasonId()));
        normalizeDayJ(input);
        PlanningTask saved = taskRepository.save(input);
        commentService.add(CommentService.Target.TASK, saved.getId(), initialComment);
        return PlanningTaskDto.fromEntity(saved, commentService.of(CommentService.Target.TASK, saved.getId()), 0);
    }

    /**
     * Modifie une tâche (champs null : inchangés, sauf le responsable). Elle peut changer d'événement, mais pas de
     * saison.
     */
    @Transactional
    public PlanningTaskDto updateTask(Long id, Long eventId, PlanningTask updated, boolean clearFixedDate) {
        PlanningTask existing = taskRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Tâche introuvable: " + id));
        seasonService.requireEditable(existing.getEvent().getSeasonId());
        // Avant de toucher à la tâche : la personne choisie est un membre de la saison, et un membre désactivé ne se
        // désigne plus (le garder n'est pas le désigner)
        Responsible chosen = responsible(existing.getEvent().getSeasonId(), updated,
                new Responsible(existing.getResponsible(), existing.getResponsiblePersonId()));
        if (!isUnassigned(chosen.name())) {
            inactiveMembers.requireDesignable(existing.getEvent().getSeasonId(), chosen.name(), existing.getResponsible());
        }
        if (eventId != null && !eventId.equals(existing.getEvent().getId())) {
            AssociationEvent ev = eventRepository.findById(eventId)
                    .orElseThrow(() -> new IllegalArgumentException("Événement introuvable: " + eventId));
            if (!ev.getSeasonId().equals(existing.getEvent().getSeasonId())) {
                throw new IllegalArgumentException("Une tâche ne peut pas être déplacée vers une autre saison");
            }
            existing.setEvent(ev);
        }
        if (updated.getDescription() != null) existing.setDescription(updated.getDescription());
        if (updated.getOffsetValue() != null && !updated.getOffsetValue().equals(existing.getOffsetValue())) {
            existing.setOffsetValue(clampOffset(updated.getOffsetValue()));
        }
        if (updated.getOffsetUnit() != null) existing.setOffsetUnit(updated.getOffsetUnit());
        if (updated.getFixedDate() != null) {
            existing.setFixedDate(updated.getFixedDate());
        } else if (clearFixedDate) {
            existing.setFixedDate(null);
        }
        if (updated.getStatus() != null) existing.setStatus(updated.getStatus());
        existing.setResponsible(isUnassigned(chosen.name()) ? UNASSIGNED : chosen.name());
        existing.setResponsiblePersonId(isUnassigned(chosen.name()) ? null : chosen.personId());
        if (updated.getDayJTask() != null) existing.setDayJTask(updated.getDayJTask());
        if (updated.getCategory() != null) {
            existing.setCategory(resolveCategory(updated.getCategory(), existing.getEvent().getSeasonId()));
        }
        normalizeDayJ(existing);
        return PlanningTaskDto.fromEntity(taskRepository.save(existing), commentService.of(CommentService.Target.TASK, id),
                attachmentService.countOf(id));
    }

    /**
     * La tâche « Jour J » n'a ni statut ni responsable : elle reste « Fait » et collective (« All »), ce qui la
     * laisse hors des compteurs, des retards, des rappels et des tâches non attribuées.
     */
    private static void normalizeDayJ(PlanningTask task) {
        if (Boolean.TRUE.equals(task.getDayJTask())) {
            task.setStatus(STATUS_DONE);
            task.setResponsible(DAY_J_RESPONSIBLE);
            task.setResponsiblePersonId(null);
        }
    }

    /**
     * Responsable d'une tâche demandé : membre choisi dans la liste (identité), sinon le nom seul (bords retirés) ; sans
     * identité et sans nom, « À définir » ({@link ResponsiblePersons}).
     */
    private Responsible responsible(long seasonId, PlanningTask input, Responsible current) {
        if (input.getResponsiblePersonId() == null && isUnassigned(input.getResponsible())) {
            return new Responsible(UNASSIGNED, null);
        }
        String name = input.getResponsible() == null ? null : input.getResponsible().trim();
        return responsibles.chosen(seasonId, input.getResponsiblePersonId(), name, current);
    }

    /**
     * Catégorie à enregistrer : {@code null} pour une valeur vide ou « Autres » ; sinon l'orthographe de la catégorie
     * proposée ou déjà utilisée dans la saison. Une catégorie nouvelle ne peut être créée que par le bureau.
     */
    private String resolveCategory(String raw, Long seasonId) {
        String name = raw == null ? "" : raw.strip().replaceAll("\\s+", " ");
        if (name.isEmpty() || OTHER_CATEGORY.equalsIgnoreCase(name)) {
            return null;
        }
        if (name.length() > MAX_CATEGORY_LENGTH) {
            throw new IllegalArgumentException("Catégorie trop longue (" + MAX_CATEGORY_LENGTH + " caractères au plus)");
        }
        for (String known : TASK_CATEGORIES) {
            if (known.equalsIgnoreCase(name)) {
                return known;
            }
        }
        for (String used : taskRepository.findCategoriesBySeasonId(seasonId)) {
            if (used.equalsIgnoreCase(name)) {
                return used;
            }
        }
        if (!currentUser.current().bureau()) {
            throw new IllegalArgumentException("Seul le bureau peut créer une catégorie de tâches");
        }
        return name;
    }

    /** Borne le décalage d'une tâche à l'intervalle [-9, +9] (une date au-delà s'enregistre via {@code fixedDate}). */
    private static int clampOffset(int offset) {
        return Math.max(-9, Math.min(9, offset));
    }

    @Transactional
    public void deleteTask(Long id) {
        PlanningTask existing = taskRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Tâche introuvable: " + id));
        seasonService.requireEditable(existing.getEvent().getSeasonId());
        taskRepository.delete(existing);
    }

    // --- Membres & Présences (par saison) ---

    @Transactional
    public Member createMember(Long seasonId, Member input) {
        Season season = seasonService.resolve(seasonId);
        seasonService.requireEditable(season.getId());
        input.setId(null);
        input.setSeasonId(season.getId());
        input.setName(checkedName(input.getName(), season.getId(), null));
        input.setCategory(input.getCategory() == null || input.getCategory().isBlank() ? CATEGORY_MEMBER : checkedCategory(input.getCategory()));
        // Toujours actif : désactiver un membre est réservé aux administrateurs, jamais lu dans la fiche reçue
        input.setInactive(false);
        // Poste au bureau (administrateurs) et identité (posée par le serveur) : jamais lus dans la fiche reçue
        input.setBureau(false);
        input.setBureauFunction(null);
        input.setPersonId(null);
        if (input.getDisplayOrder() == null || input.getDisplayOrder() == 0) {
            input.setDisplayOrder(memberRepository.findBySeasonIdOrderByDisplayOrderAscIdAsc(season.getId()).size() + 1);
        }
        Member saved = memberRepository.save(input);
        // Nouveau membre : une nouvelle personne (MemberIdentity)
        saved.setPersonId(saved.getId());
        return memberRepository.save(saved);
    }

    /**
     * Nom d'un membre ou d'un participant ({@link MemberNames#checked}) : obligatoire, qui désigne une personne, porté
     * une seule fois dans la saison.
     *
     * @param self ligne renommée (elle peut reprendre son propre nom, autrement écrit) ; absente : création
     */
    private String checkedName(String raw, Long seasonId, Long self) {
        return MemberNames.checked(raw, memberRepository.findBySeasonIdOrderByDisplayOrderAscIdAsc(seasonId).stream()
                .filter(other -> !other.getId().equals(self)).map(Member::getName).toList());
    }

    private static String checkedCategory(String raw) {
        String category = raw.strip().toUpperCase(Locale.ROOT);
        if (!CATEGORY_MEMBER.equals(category) && !CATEGORY_VOLUNTEER.equals(category)) {
            throw new IllegalArgumentException("Catégorie inconnue : membre ou participant supplémentaire");
        }
        return category;
    }

    @Transactional
    public Member updateMember(Long id, Member updated) {
        Member existing = memberRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Membre introuvable: " + id));
        seasonService.requireEditable(existing.getSeasonId());
        String oldName = existing.getName();
        // Nom inchangé : il n'est pas revérifié (une ligne d'avant ces règles se modifie encore)
        if (updated.getName() == null || !updated.getName().equals(oldName)) {
            updated.setName(checkedName(updated.getName(), existing.getSeasonId(), existing.getId()));
        }
        existing.setName(updated.getName());
        if (updated.getCategory() != null && !updated.getCategory().isBlank()) {
            String category = checkedCategory(updated.getCategory());
            // Un membre ne redevient pas participant : le bureau pourrait alors le retirer, et vider son planning
            if (CATEGORY_MEMBER.equalsIgnoreCase(existing.getCategory()) && !CATEGORY_MEMBER.equals(category)) {
                throw new IllegalArgumentException("Un membre ne devient pas participant supplémentaire. S'il quitte l'association, "
                        + "un administrateur le désactive dans Administration › Comptes et bureau");
            }
            existing.setCategory(category);
        }

        // Renommage répercuté sur les tâches et activités de la même saison uniquement
        if (oldName != null && !oldName.equalsIgnoreCase(updated.getName())) {
            replaceResponsible(existing.getSeasonId(), oldName, updated.getName());
            // Liens des comptes vers cette personne : ils la désignent par son identifiant et suivent d'eux-mêmes ; le nom
            // enregistré avec eux suit aussi, pour la version précédente de l'application (retour arrière), qui ne lit
            // que lui. Un lien sans personne (« à relier ») n'est pas touché : rien ne se rapproche par le nom
            if (existing.getSeasonId().equals(seasonService.resolve(null).getId())) {
                jdbc.update("UPDATE user_member_links SET member_name = ? WHERE person_id = ?",
                        updated.getName(), MemberIdentity.personOf(existing));
            }
        }
        return memberRepository.save(existing);
    }

    /**
     * Retire un participant supplémentaire : ses présences sont supprimées, et ce qu'on lui aurait confié repasse à
     * « À définir ». Un <b>membre</b> ne se retire plus ici — toutes ses tâches repasseraient à « À définir » : un
     * administrateur le désactive, transfère ce dont il a la charge ou le supprime ({@code MemberAdminService}).
     */
    @Transactional
    public void deleteMember(Long id) {
        Member existing = memberRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Membre introuvable: " + id));
        seasonService.requireEditable(existing.getSeasonId());
        if (CATEGORY_MEMBER.equalsIgnoreCase(existing.getCategory())) {
            throw new IllegalArgumentException("Un membre ne se retire plus ici : un administrateur le désactive, transfère ce dont il a "
                    + "la charge ou le supprime dans Administration › Comptes et bureau");
        }
        // Participant qui porte le nom d'un membre (lignes d'avant la règle du nom unique) : les tâches sont celles du membre
        boolean namesake = memberRepository.findBySeasonIdOrderByDisplayOrderAscIdAsc(existing.getSeasonId()).stream()
                .anyMatch(m -> !m.getId().equals(id) && CATEGORY_MEMBER.equalsIgnoreCase(m.getCategory())
                        && MemberNames.same(m.getName(), existing.getName()));
        if (!namesake) {
            replaceResponsible(existing.getSeasonId(), existing.getName(), UNASSIGNED);
        }
        // Ce qui désignait ce participant par son identité ne désigne plus personne (le nom reste, s'il est celui d'un membre)
        forgetResponsiblePerson(existing.getSeasonId(), MemberIdentity.personOf(existing));
        attendanceRepository.deleteByMemberId(id);
        memberRepository.delete(existing);
    }

    /**
     * Remplace un responsable (comparaison sans tenir compte des majuscules) dans les tâches et activités d'une saison.
     * Les entités chargées sont modifiées directement : JPA les enregistre à la fin de la transaction. Un renommage garde
     * l'identité de la personne avec le nom ; « À définir » la retire.
     */
    private void replaceResponsible(Long seasonId, String from, String to) {
        boolean unassigned = isUnassigned(to);
        for (PlanningTask t : taskRepository.findByEvent_SeasonId(seasonId)) {
            if (from.equalsIgnoreCase(t.getResponsible())) {
                t.setResponsible(to);
                if (unassigned) {
                    t.setResponsiblePersonId(null);
                }
            }
        }
        for (AssociationEvent e : eventRepository.findBySeasonIdOrderByDateJAscDisplayOrderAscIdAsc(seasonId)) {
            if (from.equalsIgnoreCase(e.getGlobalResponsible())) {
                e.setGlobalResponsible(to);
                if (unassigned) {
                    e.setGlobalResponsiblePersonId(null);
                }
            }
        }
    }

    /** Retire l'identité {@code person} des responsables des tâches et activités d'une saison (le nom reste). */
    private void forgetResponsiblePerson(Long seasonId, long person) {
        for (PlanningTask t : taskRepository.findByEvent_SeasonId(seasonId)) {
            if (Objects.equals(t.getResponsiblePersonId(), person)) {
                t.setResponsiblePersonId(null);
            }
        }
        for (AssociationEvent e : eventRepository.findBySeasonIdOrderByDateJAscDisplayOrderAscIdAsc(seasonId)) {
            if (Objects.equals(e.getGlobalResponsiblePersonId(), person)) {
                e.setGlobalResponsiblePersonId(null);
            }
        }
    }

    /** Présence d'un membre à une activité de la même saison (créée si besoin). */
    @Transactional
    public void updateAttendance(Long memberId, Long eventId, String status) {
        Member member = memberRepository.findById(memberId)
                .orElseThrow(() -> new IllegalArgumentException("Membre introuvable: " + memberId));
        AssociationEvent event = eventRepository.findById(eventId)
                .orElseThrow(() -> new IllegalArgumentException("Événement introuvable: " + eventId));
        if (!member.getSeasonId().equals(event.getSeasonId())) {
            throw new IllegalArgumentException("Le membre et l'activité n'appartiennent pas à la même saison");
        }
        seasonService.requireEditable(event.getSeasonId());
        if (member.isInactive()) {
            throw new IllegalArgumentException("« " + member.getName() + " » est désactivé : ses présences ne se modifient plus");
        }
        MemberAttendance attendance = attendanceRepository.findByMemberIdAndEventId(memberId, eventId)
                .orElseGet(() -> new MemberAttendance(member, event, ""));
        attendance.setStatus(status != null ? status.trim() : "");
        attendanceRepository.save(attendance);
    }
}
