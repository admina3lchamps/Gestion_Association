package asso.gestion.service;

import asso.gestion.member.MemberIdentity;
import asso.gestion.model.AssociationEvent;
import asso.gestion.model.Member;
import asso.gestion.model.PlanningTask;
import asso.gestion.model.Season;
import asso.gestion.model.TaskStatus;
import asso.gestion.repository.AssociationEventRepository;
import asso.gestion.repository.MemberRepository;
import asso.gestion.repository.PlanningTaskRepository;
import asso.gestion.repository.SeasonRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.*;

/**
 * Saisons du planning (août → juillet). Les saisons passées sont conservées et consultables ;
 * une saison terminée (et qui n'est pas la plus récente) est en consultation seule.
 * <p>
 * Utilisé par {@link PlanningService} (saison demandée, vérification avant écriture) et par le contrôleur
 * pour la liste des saisons et la préparation de la saison suivante (administrateurs).
 */
@Service
public class SeasonService {

    /**
     * @param editable modifiable (saison en cours ou la plus récente)
     * @param latest   saison la plus récente
     * @param current  saison affichée par défaut (celle qui contient la date du jour)
     */
    public record SeasonDto(Long id, int startYear, String label, LocalDate startDate, LocalDate endDate,
                            boolean editable, boolean latest, boolean current) {}

    private final SeasonRepository seasonRepository;
    private final AssociationEventRepository eventRepository;
    private final PlanningTaskRepository taskRepository;
    private final MemberRepository memberRepository;
    private final JdbcTemplate jdbc;

    public SeasonService(SeasonRepository seasonRepository,
                         AssociationEventRepository eventRepository,
                         PlanningTaskRepository taskRepository,
                         MemberRepository memberRepository,
                         JdbcTemplate jdbc) {
        this.seasonRepository = seasonRepository;
        this.eventRepository = eventRepository;
        this.taskRepository = taskRepository;
        this.memberRepository = memberRepository;
        this.jdbc = jdbc;
    }

    /** Toutes les saisons, de la plus récente à la plus ancienne. */
    @Transactional(readOnly = true)
    public List<SeasonDto> list() {
        List<Season> seasons = seasonRepository.findAllByOrderByStartYearDesc();
        Season current = defaultSeason(seasons);
        return seasons.stream().map(s -> toDto(s, seasons, current)).toList();
    }

    @Transactional(readOnly = true)
    public SeasonDto describe(Season season) {
        List<Season> seasons = seasonRepository.findAllByOrderByStartYearDesc();
        return toDto(season, seasons, defaultSeason(seasons));
    }

    /**
     * Saison demandée, ou par défaut la saison en cours (celle qui contient la date du jour), sinon la plus récente.
     */
    @Transactional(readOnly = true)
    public Season resolve(Long seasonId) {
        if (seasonId != null) {
            return seasonRepository.findById(seasonId)
                    .orElseThrow(() -> new IllegalArgumentException("Saison introuvable : " + seasonId));
        }
        Season season = defaultSeason(seasonRepository.findAllByOrderByStartYearDesc());
        if (season == null) {
            throw new IllegalStateException("Aucune saison n'est définie");
        }
        return season;
    }

    /** Vrai si la saison peut être modifiée (non terminée, ou la plus récente). */
    @Transactional(readOnly = true)
    public boolean isEditable(Long seasonId) {
        Season season = resolve(seasonId);
        Season latest = seasonRepository.findFirstByOrderByStartYearDesc().orElse(season);
        return isEditable(season, latest);
    }

    /**
     * Refuse toute modification d'une saison terminée : l'historique des années précédentes est figé.
     */
    @Transactional(readOnly = true)
    public void requireEditable(Long seasonId) {
        if (!isEditable(seasonId)) {
            throw new SeasonReadOnlyException("La saison " + resolve(seasonId).getLabel()
                    + " est terminée : elle est conservée en consultation seule.");
        }
    }

    /**
     * Prépare la saison suivante à partir de la plus récente : mêmes activités (dates J décalées d'un an
     * en conservant le jour de la semaine), mêmes tâches (« À faire », responsable « À définir »),
     * mêmes membres, sans présences ; mêmes adhérents (coordonnées et commentaire conservés), cotisation
     * « non payée » ; mêmes participants de la Gym, sans paiement, certificat, bulletin, séance ni ligne de compte.
     * Les actions « À faire » faites et les messages terminés sont supprimés. Les comptes rendus et sondages restent
     * rattachés à leur saison ; Notes, Administratif, Stocks, préférences et Historique ne sont pas touchés.
     */
    @Transactional
    public Season createNextSeason() {
        Season latest = seasonRepository.findFirstByOrderByStartYearDesc()
                .orElseThrow(() -> new IllegalStateException("Aucune saison n'est définie"));
        int nextYear = latest.getStartYear() + 1;
        if (seasonRepository.findByStartYear(nextYear).isPresent()) {
            throw new IllegalArgumentException("La saison " + nextYear + "–" + (nextYear + 1) + " existe déjà");
        }
        Season next = seasonRepository.save(new Season(nextYear));
        copyMembers(latest, next);
        copyAdherents(latest, next);
        Map<Long, AssociationEvent> eventCopies = copyEvents(latest, next);
        copyTasks(latest, eventCopies);
        copyGymParticipants(latest, next);
        purgeFinished();
        return next;
    }

    /** Tiret demi-cadratin, cadratin ou espaces : « 2025–2026 », « 2025-2026 » et « 2025 - 2026 » sont équivalents. */
    private static String normalizeLabel(String label) {
        return label == null ? "" : label.strip().replaceAll("[\\s\u2013\u2014-]+", "-");
    }

    /** Refuse la suppression si le libellé saisi n'est pas celui de la saison, ou s'il ne reste que cette saison. */
    @Transactional(readOnly = true)
    public void checkDeletable(Season season, String confirm) {
        if (!normalizeLabel(season.getLabel()).equals(normalizeLabel(confirm))) {
            throw new IllegalArgumentException("Le nom saisi ne correspond pas à la saison " + season.getLabel());
        }
        if (seasonRepository.count() <= 1) {
            throw new IllegalArgumentException("La dernière saison ne peut pas être supprimée");
        }
    }

    /**
     * Supprime la saison et ses données : activités (avec leurs tâches, commentaires et présences), membres, adhérents,
     * Gym (participants, paiements, séances, compte), comptes rendus et sondages. Les actions « À faire » liées à une
     * activité supprimée sont conservées, sans activité. Notes, Administratif, Stocks et comptes ne sont pas touchés.
     */
    @Transactional
    public void delete(Season season) {
        Long id = season.getId();
        jdbc.update("DELETE FROM gym_payments WHERE participant_id IN (SELECT id FROM gym_participants WHERE season_id = ?)", id);
        for (String table : List.of("gym_participants", "gym_sessions", "gym_ledger_entries", "adherents", "cr_links")) {
            jdbc.update("DELETE FROM " + table + " WHERE season_id = ?", id);
        }
        jdbc.update("DELETE FROM poll_votes WHERE option_id IN (SELECT o.id FROM poll_options o JOIN polls p ON p.id = o.poll_id WHERE p.season_id = ?)", id);
        jdbc.update("DELETE FROM poll_options WHERE poll_id IN (SELECT id FROM polls WHERE season_id = ?)", id);
        jdbc.update("DELETE FROM polls WHERE season_id = ?", id);
        String events = "(SELECT id FROM association_events WHERE season_id = ?)";
        jdbc.update("UPDATE todo_items SET event_id = NULL WHERE event_id IN " + events, id);
        jdbc.update("DELETE FROM member_attendances WHERE event_id IN " + events, id);
        jdbc.update("DELETE FROM member_attendances WHERE member_id IN (SELECT id FROM members WHERE season_id = ?)", id);
        jdbc.update("DELETE FROM comments WHERE task_id IN (SELECT id FROM planning_tasks WHERE event_id IN " + events + ")", id);
        jdbc.update("DELETE FROM planning_tasks WHERE event_id IN " + events, id);
        jdbc.update("DELETE FROM association_events WHERE season_id = ?", id);
        jdbc.update("DELETE FROM members WHERE season_id = ?", id);
        jdbc.update("DELETE FROM seasons WHERE id = ?", id);
    }

    private void copyMembers(Season from, Season to) {
        for (Member m : memberRepository.findBySeasonIdOrderByDisplayOrderAscIdAsc(from.getId())) {
            // Un membre désactivé (parti, ou qui a changé de rôle) ne fait pas partie de la saison suivante
            if (m.isInactive()) {
                continue;
            }
            Member copy = new Member(m.getName(), m.getCategory(), m.getDisplayOrder());
            copy.setSeasonId(to.getId());
            // La même personne, avec son poste au bureau (un compte relié le reste dans la nouvelle saison)
            copy.setPersonId(MemberIdentity.personOf(m));
            copy.setBureau(m.isBureau());
            copy.setBureauFunction(m.getBureauFunction());
            memberRepository.save(copy);
        }
    }

    /**
     * Copie les adhérents (table sans entité JPA, d'où le SQL) : la cotisation est annuelle, elle repart donc à
     * « non payée », sans date ni montant. Le lien avec un membre de l'association (personne, {@code person_id}) est
     * gardé : la personne est la même d'une saison à l'autre.
     */
    private void copyAdherents(Season from, Season to) {
        jdbc.update("INSERT INTO adherents (season_id, last_name, first_name, email, phone, fee_paid, fee_paid_at, "
                        + "fee_amount, comment, display_order, created_at, updated_at, updated_by, role, bureau_function, person_id) "
                        + "SELECT ?, last_name, first_name, email, phone, FALSE, NULL, NULL, comment, display_order, "
                        + "CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, updated_by, role, bureau_function, person_id FROM adherents "
                        + "WHERE season_id = ? ORDER BY id",
                to.getId(), from.getId());
    }

    /**
     * Gym : mêmes participants (coordonnées, cotisation due, assurance, animateur, commentaire), sans paiement, bulletin
     * d'inscription ni certificat médical ; ni séances ni lignes de compte dans la nouvelle saison.
     */
    private void copyGymParticipants(Season from, Season to) {
        jdbc.update("INSERT INTO gym_participants (season_id, last_name, first_name, phone, email, address, city, birth_date, "
                        + "registration_form, medical_certificate, certificate_date, fee_due, insurance_amount, coach, comment, "
                        + "created_at, updated_at, updated_by) "
                        + "SELECT ?, last_name, first_name, phone, email, address, city, birth_date, FALSE, FALSE, NULL, fee_due, "
                        + "insurance_amount, coach, comment, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, updated_by FROM gym_participants "
                        + "WHERE season_id = ? ORDER BY id",
                to.getId(), from.getId());
    }

    /**
     * Ménage des listes communes à toutes les saisons : actions « À faire » déjà faites et messages du bureau dont la
     * date de fin est passée. Ce qui est prévu pour la suite (non fait, ou encore affiché / à venir) est conservé.
     */
    private void purgeFinished() {
        jdbc.update("DELETE FROM comments WHERE todo_id IN (SELECT id FROM todo_items WHERE done = TRUE)");
        jdbc.update("DELETE FROM todo_items WHERE done = TRUE");
        jdbc.update("DELETE FROM user_message_dismissals WHERE message_id IN "
                + "(SELECT id FROM user_messages WHERE end_date IS NOT NULL AND end_date < CURRENT_DATE)");
        jdbc.update("DELETE FROM user_messages WHERE end_date IS NOT NULL AND end_date < CURRENT_DATE");
    }

    /** Copie les activités (responsable « À définir ») ; renvoie : identifiant d'origine → copie. */
    private Map<Long, AssociationEvent> copyEvents(Season from, Season to) {
        Map<Long, AssociationEvent> eventCopies = new HashMap<>();
        for (AssociationEvent e : eventRepository.findBySeasonIdOrderByDateJAscDisplayOrderAscIdAsc(from.getId())) {
            AssociationEvent copy = new AssociationEvent(
                    e.getName(),
                    e.getDateJ() == null ? null : shiftOneYearSameWeekday(e.getDateJ()),
                    e.getPeriodLabel(),
                    e.getTaskColor(),
                    e.getDayJColor(),
                    "À définir",
                    e.getDisplayOrder(),
                    e.getTrackAttendance());
            copy.setSeasonId(to.getId());
            eventCopies.put(e.getId(), eventRepository.save(copy));
        }
        return eventCopies;
    }

    /** Copie les tâches dans les activités copiées, remises à « À faire » (faites ou annulées). */
    private void copyTasks(Season from, Map<Long, AssociationEvent> eventCopies) {
        for (PlanningTask t : taskRepository.findByEvent_SeasonId(from.getId())) {
            // « All » désigne une tâche collective, ce n'est pas une attribution nominative
            String responsible = "All".equalsIgnoreCase(t.getResponsible()) || Boolean.TRUE.equals(t.getDayJTask()) ? "All" : "À définir";
            // La tâche « Jour J » n'a pas de statut : elle reste « Fait » (voir PlanningService.normalizeDayJ)
            String status = Boolean.TRUE.equals(t.getDayJTask()) ? TaskStatus.DONE : TaskStatus.TODO;
            PlanningTask copy = new PlanningTask(
                    eventCopies.get(t.getEvent().getId()),
                    t.getDescription(),
                    t.getOffsetValue(),
                    t.getOffsetUnit(),
                    status,
                    responsible,
                    t.getDayJTask(),
                    t.getDisplayOrder());
            if (t.getFixedDate() != null) {
                copy.setFixedDate(shiftOneYearSameWeekday(t.getFixedDate()));
            }
            copy.setCategory(t.getCategory());
            taskRepository.save(copy);
        }
    }

    /**
     * Même date un an plus tard, ramenée au même jour de la semaine le plus proche
     * (ex. : samedi 6 mars 2027 → samedi 4 mars 2028).
     */
    public static LocalDate shiftOneYearSameWeekday(LocalDate date) {
        LocalDate target = date.plusYears(1);
        int diff = date.getDayOfWeek().getValue() - target.getDayOfWeek().getValue();
        diff = Math.floorMod(diff + 3, 7) - 3;
        return target.plusDays(diff);
    }

    private SeasonDto toDto(Season s, List<Season> all, Season current) {
        Season latest = all.isEmpty() ? s : all.get(0);
        return new SeasonDto(s.getId(), s.getStartYear(), s.getLabel(), s.getStartDate(), s.getEndDate(),
                isEditable(s, latest), s.getId().equals(latest.getId()),
                current != null && s.getId().equals(current.getId()));
    }

    private static boolean isEditable(Season season, Season latest) {
        return season.getId().equals(latest.getId()) || !season.getEndDate().isBefore(LocalDate.now());
    }

    private static Season defaultSeason(List<Season> seasonsNewestFirst) {
        LocalDate today = LocalDate.now();
        return seasonsNewestFirst.stream()
                .filter(s -> !today.isBefore(s.getStartDate()) && !today.isAfter(s.getEndDate()))
                .findFirst()
                .orElse(seasonsNewestFirst.isEmpty() ? null : seasonsNewestFirst.get(0));
    }
}
