package asso.gestion.mytasks;

import asso.gestion.settings.SettingsService;
import asso.gestion.dto.PlanningTaskDto;
import asso.gestion.model.Member;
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
import java.text.Normalizer;
import java.time.LocalDateTime;
import java.util.*;

/**
 * « Mes tâches » : tâches non terminées de la saison en cours dont l'utilisateur connecté est responsable,
 * présentées dans une fenêtre à l'ouverture de l'application (après les messages du bureau).
 * <p>
 * Le compte Microsoft 365 est relié à un nom de membre (colonne « Responsable ») : lien deviné à partir du nom
 * affiché ou de l'identifiant (prénom, nom complet), ou fixé par un administrateur et mémorisé.
 */
@Service
public class MyTasksService {

    /**
     * @param memberName nom de membre relié au compte (null : inconnu ou « pas dans la liste »)
     * @param confirmed  un lien est enregistré pour le compte (sinon deviné automatiquement)
     * @param members    noms des membres de la saison en cours
     * @param tasks      tâches non terminées du membre, par date croissante
     * @param startupWindow fenêtre « Mes tâches à venir » affichée à l'ouverture de l'application (réglage des administrateurs)
     */
    public record MyTasksDto(String memberName, boolean confirmed, List<String> members, List<PlanningTaskDto> tasks,
                             boolean adminConfirmed, boolean startupWindow) {}

    /** Lien enregistré pour un compte. */
    record StoredLink(Optional<String> memberName, boolean adminConfirmed) {}

    /** Statut d'une tâche terminée (exclue de « Mes tâches »). */
    private static final String DONE = "Fait";
    /** Catégorie des membres de l'association (un compte ne se relie pas à un bénévole). */
    private static final String CATEGORY_MEMBER = "MEMBRE";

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

        Optional<StoredLink> stored = storedLink(user.username());
        boolean confirmed = stored.isPresent();
        String memberName = confirmed
                ? stored.get().memberName().flatMap(name -> findMember(members, name)).orElse(null)
                : guess(user, members).orElse(null);

        List<PlanningTaskDto> tasks = memberName == null ? List.of() : openTasksOf(season, memberName);
        return new MyTasksDto(memberName, confirmed, members, tasks, stored.map(StoredLink::adminConfirmed).orElse(false),
                settings.myTasksStartup());
    }

    /** Tâches non terminées dont le membre est responsable, par date croissante (sans date en dernier). */
    private List<PlanningTaskDto> openTasksOf(Season season, String memberName) {
        return planningService.getFullDashboard(season.getId()).tasks().stream()
                .filter(t -> !DONE.equalsIgnoreCase(t.status()))
                .filter(t -> t.responsible() != null && t.responsible().trim().equalsIgnoreCase(memberName))
                .sorted(Comparator.comparing(PlanningTaskDto::taskDate, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(PlanningTaskDto::id))
                .toList();
    }

    /**
     * Membre relié à un compte quelconque (mail récapitulatif) : lien enregistré (fixé par un administrateur), sinon
     * deviné à partir du nom affiché ou de l'identifiant.
     */
    @Transactional(readOnly = true)
    public Optional<String> memberOf(String username, String displayName) {
        List<String> members = currentMembers(seasonService.resolve(null));
        Optional<StoredLink> stored = storedLink(username);
        if (stored.isPresent()) {
            return stored.get().memberName().flatMap(name -> findMember(members, name));
        }
        return guess(new CurrentUser(username, displayName == null ? username : displayName, true, false, false, false, null),
                members);
    }

    /**
     * Membre relié à chacun de ces comptes — lien enregistré, sinon deviné, comme {@link #memberOf} — en une seule
     * lecture des membres et des liens (Administration › Comptes, « Membres » : une ligne par membre).
     *
     * @param accounts identifiant du compte → nom affiché
     * @return identifiant du compte → membre ; un compte relié à aucun membre n'y figure pas
     */
    @Transactional(readOnly = true)
    public Map<String, String> membersOf(Map<String, String> accounts) {
        List<String> members = currentMembers(seasonService.resolve(null));
        Map<String, Optional<String>> links = new HashMap<>();
        jdbc.query("SELECT username, member_name FROM user_member_links", rs -> {
            links.put(rs.getString("username").toLowerCase(Locale.ROOT), Optional.ofNullable(rs.getString("member_name")));
        });
        Map<String, String> linked = new LinkedHashMap<>();
        accounts.forEach((username, displayName) -> {
            Optional<String> stored = links.get(username.toLowerCase(Locale.ROOT));
            Optional<String> member = stored != null ? stored.flatMap(name -> findMember(members, name))
                    : guess(new CurrentUser(username, displayName == null ? username : displayName, true, false, false, false, null), members);
            member.ifPresent(name -> linked.put(username, name));
        });
        return linked;
    }

    /** Membres de l'association (pas les bénévoles) de la saison en cours, auxquels un compte peut être relié. */
    List<String> currentMembers(Season season) {
        return memberRepository.findBySeasonIdOrderByDisplayOrderAscIdAsc(season.getId()).stream()
                .filter(m -> CATEGORY_MEMBER.equals(m.getCategory()))
                .map(Member::getName)
                .toList();
    }

    List<String> currentMembers() {
        return currentMembers(seasonService.resolve(null));
    }

    /**
     * Enregistre le lien d'un compte ({@code memberName} null : « pas dans la liste »).
     * {@code confirmedBy} : administrateur qui fait le lien. Un compte ne se relie pas lui-même à un membre : votes et
     * e-mails de sondage sont signés de ce nom.
     */
    void save(String username, String memberName, String confirmedBy) {
        String key = username.trim().toLowerCase(Locale.ROOT);
        String value = memberName == null || memberName.isBlank() ? null : memberName.trim();
        if (value != null) {
            Season season = seasonService.resolve(null);
            value = memberRepository.findBySeasonIdAndNameIgnoreCase(season.getId(), value)
                    .map(Member::getName)
                    .orElseThrow(() -> new IllegalArgumentException("Membre inconnu : " + memberName));
        }
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        boolean admin = confirmedBy != null;
        int updated = jdbc.update("UPDATE user_member_links SET member_name = ?, updated_at = ?, admin_confirmed = ?, "
                + "confirmed_by = ? WHERE username = ?", value, now, admin, confirmedBy, key);
        if (updated == 0) {
            jdbc.update("INSERT INTO user_member_links (username, member_name, updated_at, admin_confirmed, confirmed_by) "
                    + "VALUES (?, ?, ?, ?, ?)", key, value, now, admin, confirmedBy);
        }
    }

    /** Lien mémorisé : absent (jamais choisi), vide (pas dans la liste) ou nom de membre. */
    Optional<StoredLink> storedLink(String username) {
        List<StoredLink> rows = jdbc.query("SELECT member_name, admin_confirmed FROM user_member_links WHERE username = ?",
                (rs, i) -> new StoredLink(Optional.ofNullable(rs.getString("member_name")), rs.getBoolean("admin_confirmed")),
                username.toLowerCase(Locale.ROOT));
        return rows.stream().findFirst();
    }

    private static Optional<String> findMember(List<String> members, String name) {
        return members.stream().filter(m -> m.equalsIgnoreCase(name.trim())).findFirst();
    }

    /**
     * Devine le membre : le nom affiché (« Pierre-Yves Dupont ») ou l'identifiant de connexion
     * (« pierre-yves.dupont@… ») commence par le nom du membre (« Pierre-Yves »), sans tenir compte des accents
     * ni des majuscules. Seule une correspondance unique est retenue.
     */
    static Optional<String> guess(CurrentUser user, List<String> members) {
        List<String> sources = new ArrayList<>();
        sources.add(normalize(user.displayName()));
        // Avec une limite, split garde les éléments vides : « @ » ou « __ » donnent un premier élément vide, pas un tableau vide
        String login = user.username() == null ? "" : user.username().split("@", 2)[0];
        sources.add(normalize(login.split("[._]", 2)[0]));
        sources.add(normalize(login));
        sources.removeIf(String::isEmpty);

        List<String> matches = members.stream()
                .filter(m -> {
                    String name = normalize(m);
                    return !name.isEmpty() && sources.stream().anyMatch(src -> src.equals(name) || src.startsWith(name + " "));
                })
                .distinct()
                .toList();
        return matches.size() == 1 ? Optional.of(matches.get(0)) : Optional.empty();
    }

    /** Texte comparable : sans accents, en minuscules, ponctuation remplacée par des espaces. */
    static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return Normalizer.normalize(value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", " ")
                .trim();
    }
}
