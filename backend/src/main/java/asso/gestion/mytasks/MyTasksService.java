package asso.gestion.mytasks;

import asso.gestion.model.TaskStatus;
import asso.gestion.settings.SettingsService;
import asso.gestion.dto.PlanningTaskDto;
import asso.gestion.member.MemberIdentity;
import asso.gestion.model.Season;
import asso.gestion.repository.MemberRepository;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import asso.gestion.service.PlanningService;
import asso.gestion.service.SeasonService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;

/**
 * « Mes tâches » : tâches non terminées de la saison en cours dont l'utilisateur connecté est responsable,
 * présentées dans une fenêtre à l'ouverture de l'application (après les messages du bureau).
 * <p>
 * Le compte Microsoft 365 est relié à une <b>personne</b> par un administrateur (Administration › Comptes,
 * {@code user_member_links.person_id}) : le membre du compte est celui de la saison en cours dont l'identité
 * ({@link MemberIdentity}) vaut cette personne. Rien n'est jamais deviné ni rapproché par le nom : sans lien confirmé
 * vers une personne qui a un membre dans la saison en cours, le compte n'est relié à aucun membre.
 * {@code member_name} reste écrit avec la personne (retour à la version précédente), sans servir à la lecture.
 */
@Service
public class MyTasksService {

    /**
     * @param memberName nom du membre relié au compte (null : aucun)
     * @param confirmed  un lien est enregistré pour le compte
     * @param members    noms des membres de la saison en cours
     * @param tasks      tâches non terminées du membre, par date croissante
     * @param adminConfirmed le lien enregistré a été fixé par un administrateur
     * @param startupWindow fenêtre « Mes tâches à venir » affichée à l'ouverture de l'application (choix du compte, sinon l'ancien réglage des administrateurs)
     * @param memberPersonId personne du membre relié ({@link MemberIdentity} ; null : aucun) : sa pastille retrouve son
     *                       image par elle, jamais par le nom
     */
    public record MyTasksDto(String memberName, boolean confirmed, List<String> members, List<PlanningTaskDto> tasks,
                             boolean adminConfirmed, boolean startupWindow, Long memberPersonId) {}

    /**
     * Compte relié à un membre de la saison lue (celle en cours, sauf {@link #linkedMembers(long)}).
     *
     * @param username identifiant du compte (en minuscules)
     * @param memberId ligne du membre dans cette saison
     * @param personId personne reliée ({@code user_member_links.person_id})
     * @param name     nom du membre dans cette saison
     */
    public record LinkedMember(String username, long memberId, long personId, String name) {}

    /**
     * Membre de la saison en cours qu'un administrateur peut relier à un compte.
     *
     * @param personId identité de la personne ({@link MemberIdentity}) : c'est elle que désigne le lien
     * @param memberId ligne du membre dans la saison en cours
     */
    public record MemberChoice(long personId, long memberId, String name, boolean inactive) {}

    /** Catégorie des membres de l'association (un compte ne se relie pas à un bénévole). */
    private static final String CATEGORY_MEMBER = "MEMBRE";
    /** Liens confirmés vers une personne, et membre de cette personne dans la saison donnée ({@code ?}, puis la catégorie). */
    private static final String LINKED = "SELECT l.username, m.id AS member_id, l.person_id, m.name FROM user_member_links l "
            + "JOIN members m ON " + MemberIdentity.PERSON + " = l.person_id "
            + "WHERE l.admin_confirmed = TRUE AND l.person_id IS NOT NULL AND m.season_id = ? AND m.category = ?";

    private final JdbcTemplate jdbc;
    private final CurrentUserService currentUser;
    private final SeasonService seasonService;
    private final PlanningService planningService;
    private final MemberRepository memberRepository;
    private final SettingsService settings;

    public MyTasksService(JdbcTemplate jdbc, CurrentUserService currentUser, SeasonService seasonService,
                          PlanningService planningService, MemberRepository memberRepository, SettingsService settings) {
        this.settings = settings;
        this.jdbc = jdbc;
        this.currentUser = currentUser;
        this.seasonService = seasonService;
        this.planningService = planningService;
        this.memberRepository = memberRepository;
    }

    /** Tâches de l'utilisateur courant et état de son lien avec un membre. */
    @Transactional(readOnly = true)
    public MyTasksDto myTasks() {
        CurrentUser user = currentUser.current();
        Season season = seasonService.resolve(null);
        List<String> members = currentMembers(season);
        boolean startupWindow = currentUser.viewAs() == null && startupWindow(currentUser.authenticatedUsername());
        List<Map<String, Object>> stored = jdbc.queryForList("SELECT admin_confirmed FROM user_member_links WHERE username = ?",
                user.username().toLowerCase(Locale.ROOT));
        Optional<LinkedMember> member = linked(season, user.username());
        String memberName = member.map(LinkedMember::name).orElse(null);
        List<PlanningTaskDto> tasks = memberName == null ? List.of() : openTasksOf(season, memberName);
        boolean adminConfirmed = !stored.isEmpty() && Boolean.TRUE.equals(stored.get(0).get("admin_confirmed"));
        return new MyTasksDto(memberName, !stored.isEmpty(), members, tasks, adminConfirmed, startupWindow,
                member.map(LinkedMember::personId).orElse(null));
    }

    /** Choix du compte pour la fenêtre d'ouverture ; sans choix, l'ancien réglage commun. */
    private boolean startupWindow(String username) {
        List<Boolean> own = jdbc.queryForList("SELECT my_tasks_startup FROM app_users WHERE username = ? AND my_tasks_startup IS NOT NULL",
                Boolean.class, username.toLowerCase(Locale.ROOT));
        return own.isEmpty() ? settings.myTasksStartupDefault() : own.get(0);
    }

    /** Fenêtre « Mes tâches à venir » à l'ouverture : choix personnel du compte (crée la ligne app_users si besoin). */
    @Transactional
    public void updateStartupWindow(boolean enabled) {
        CurrentUser user = currentUser.current();
        String key = currentUser.authenticatedUsername().toLowerCase(Locale.ROOT);
        if (jdbc.update("UPDATE app_users SET my_tasks_startup = ? WHERE username = ?", enabled, key) == 0) {
            jdbc.update("INSERT INTO app_users (username, display_name, last_seen, my_tasks_startup) VALUES (?, ?, ?, ?)",
                    key, user.displayName(), Timestamp.valueOf(LocalDateTime.now()), enabled);
        }
    }

    /** Tâches encore à faire (ni faites ni annulées) dont le membre est responsable, par date croissante (sans date en dernier). */
    private List<PlanningTaskDto> openTasksOf(Season season, String memberName) {
        return planningService.getFullDashboard(season.getId()).tasks().stream()
                .filter(t -> !TaskStatus.isClosed(t.status()))
                .filter(t -> t.responsible() != null && t.responsible().trim().equalsIgnoreCase(memberName))
                .sorted(Comparator.comparing(PlanningTaskDto::taskDate, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(PlanningTaskDto::id))
                .toList();
    }

    /**
     * Nom du membre relié à un compte quelconque (récapitulatif, notifications, signature d'un vote…) : lien confirmé par
     * un administrateur vers une personne qui a un membre dans la saison en cours ; sinon aucun.
     */
    @Transactional(readOnly = true)
    public Optional<String> memberOf(String username) {
        return linked(seasonService.resolve(null), username).map(LinkedMember::name);
    }

    /**
     * Tous les comptes reliés à un membre de la saison en cours, en une lecture (annuaire des images de profil,
     * notifications, Administration › Comptes) : identifiant du compte (en minuscules) → membre.
     */
    @Transactional(readOnly = true)
    public Map<String, LinkedMember> linkedMembers() {
        return linkedMembers(seasonService.resolve(null).getId());
    }

    /**
     * Même lecture pour une saison donnée (Administration › Bureau suit la saison affichée) : le compte désigne une
     * personne, et c'est le membre de cette personne dans la saison demandée qu'il rejoint.
     */
    @Transactional(readOnly = true)
    public Map<String, LinkedMember> linkedMembers(long seasonId) {
        Map<String, LinkedMember> linked = new LinkedHashMap<>();
        for (LinkedMember m : jdbc.query(LINKED + " ORDER BY l.username, m.id", this::linkedMember,
                seasonId, CATEGORY_MEMBER)) {
            linked.putIfAbsent(m.username(), m);
        }
        return linked;
    }

    private Optional<LinkedMember> linked(Season season, String username) {
        if (username == null) {
            return Optional.empty();
        }
        return jdbc.query(LINKED + " AND l.username = ? ORDER BY m.id", this::linkedMember, season.getId(), CATEGORY_MEMBER,
                username.strip().toLowerCase(Locale.ROOT)).stream().findFirst();
    }

    private LinkedMember linkedMember(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new LinkedMember(rs.getString("username").toLowerCase(Locale.ROOT), rs.getLong("member_id"),
                rs.getLong("person_id"), rs.getString("name"));
    }

    /** Membres de l'association (pas les bénévoles) de la saison en cours, auxquels un compte peut être relié. */
    List<String> currentMembers(Season season) {
        return memberChoices(season).stream().map(MemberChoice::name).toList();
    }

    List<String> currentMembers() {
        return currentMembers(seasonService.resolve(null));
    }

    /** Membres de la saison en cours qu'un administrateur peut relier à un compte, dans l'ordre de la liste. */
    List<MemberChoice> memberChoices() {
        return memberChoices(seasonService.resolve(null));
    }

    private List<MemberChoice> memberChoices(Season season) {
        return memberRepository.findBySeasonIdOrderByDisplayOrderAscIdAsc(season.getId()).stream()
                .filter(m -> CATEGORY_MEMBER.equals(m.getCategory()))
                .map(m -> new MemberChoice(MemberIdentity.personOf(m), m.getId(), m.getName(), m.isInactive()))
                .toList();
    }

    /**
     * Enregistre le lien fixé par un administrateur ({@code confirmedBy}) : {@code personId} est l'identité d'un membre
     * de la saison en cours ({@link #memberChoices()}), ou null pour « pas membre de l'association ». La personne et le
     * nom du membre sont écrits ensemble (le nom sert à la version précédente de l'application, en cas de retour
     * arrière). Un compte ne se relie pas lui-même à un membre : votes et e-mails de sondage sont signés de ce nom.
     */
    void save(String username, Long personId, String confirmedBy) {
        String key = username.trim().toLowerCase(Locale.ROOT);
        String name = null;
        if (personId != null) {
            name = memberChoices().stream().filter(m -> m.personId() == personId).map(MemberChoice::name).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Ce membre n'est pas dans la liste des membres de la saison en cours"));
        }
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        int updated = jdbc.update("UPDATE user_member_links SET member_name = ?, person_id = ?, updated_at = ?, admin_confirmed = TRUE, "
                + "confirmed_by = ? WHERE username = ?", name, personId, now, confirmedBy, key);
        if (updated == 0) {
            jdbc.update("INSERT INTO user_member_links (username, member_name, person_id, updated_at, admin_confirmed, confirmed_by) "
                    + "VALUES (?, ?, ?, ?, TRUE, ?)", key, name, personId, now, confirmedBy);
        }
    }
}
