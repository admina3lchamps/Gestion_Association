package asso.gestion.member;

import asso.gestion.history.ChangeLogService;
import asso.gestion.lock.EditLock.Type;
import asso.gestion.lock.EditLockService;
import asso.gestion.model.Season;
import asso.gestion.mytasks.MyTasksService;
import asso.gestion.service.SeasonService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Administration › Comptes, « Membres » : ce qu'un administrateur fait d'un membre de la saison d'aujourd'hui.
 * <ul>
 *   <li><b>désactiver</b> / <b>réactiver</b> : rien d'autre ne change — il garde ce dont il a la charge ;</li>
 *   <li><b>transférer</b> ce dont il a la charge à un autre membre actif : toutes ses tâches de la saison, faites ou
 *       non, les événements dont il est responsable global, ses « À faire » non faits — tout, ou rien ;</li>
 *   <li><b>remplacer</b> par un nouvel arrivant : celui-ci est créé à sa place dans la liste, reçoit sa charge, et
 *       l'ancien est désactivé — en une action ; ses présences passées restent les siennes ;</li>
 *   <li><b>supprimer</b> : seulement un membre qui n'a la charge de rien et aucune présence notée (ajouté par erreur).</li>
 * </ul>
 * Chaque action est une seule action de l'Historique ; ce qui dépend de l'état est vérifié dans
 * {@code changeLog.record}, sous son verrou. Une tâche, un événement ou un « À faire » ouvert par quelqu'un d'autre
 * arrête le transfert avant toute écriture (409) : sa fiche réécrirait l'ancien responsable.
 * <p>
 * Le responsable est un <b>nom</b> : la charge d'un membre, ce sont les lignes qui portent son nom, comparé en Java
 * ({@link MemberNames}). Un champ qui cite deux noms n'est celui de personne.
 */
@Service
public class MemberAdminService {

    /**
     * @param accounts    noms affichés des comptes reliés à ce membre (lien enregistré, sinon deviné à son nom)
     * @param tasks       tâches de la saison dont il est responsable, faites ou non ; {@code openTasks} : non faites
     * @param events      événements de la saison dont il est responsable global
     * @param todos       « À faire » non faits dont il est responsable
     * @param attendances présences notées (« Présent », « Absent », « Peut-être »)
     */
    public record MemberLine(long id, String name, boolean inactive, List<String> accounts, int tasks, int openTasks, int events,
                             int todos, int attendances) {}

    /** Membres (pas les participants supplémentaires) de la saison d'aujourd'hui, actifs d'abord. */
    public record MembersDto(long seasonId, String seasonLabel, List<MemberLine> members) {}

    private static final String CATEGORY_MEMBER = "MEMBRE";
    private static final String DONE = "Fait";

    private record Row(long id, long seasonId, String name, String category, int displayOrder, boolean inactive) {
        boolean member() {
            return CATEGORY_MEMBER.equalsIgnoreCase(category);
        }
    }

    /** Ce dont un membre a la charge : les lignes qui portent son nom. */
    private static final class Charge {
        final List<Long> tasks = new ArrayList<>();
        int openTasks;
        final List<Long> events = new ArrayList<>();
        final List<Long> todos = new ArrayList<>();

        boolean empty() {
            return tasks.isEmpty() && events.isEmpty() && todos.isEmpty();
        }

        /** « 2 tâches, 1 événement et 1 « À faire » » */
        String describe() {
            List<String> parts = new ArrayList<>();
            if (!tasks.isEmpty()) {
                parts.add(tasks.size() == 1 ? "1 tâche" : tasks.size() + " tâches");
            }
            if (!events.isEmpty()) {
                parts.add(events.size() == 1 ? "1 événement" : events.size() + " événements");
            }
            if (!todos.isEmpty()) {
                parts.add(todos.size() + " « À faire »");
            }
            return parts.size() < 2 ? String.join("", parts)
                    : String.join(", ", parts.subList(0, parts.size() - 1)) + " et " + parts.get(parts.size() - 1);
        }
    }

    private final JdbcTemplate jdbc;
    private final SeasonService seasons;
    private final ChangeLogService changeLog;
    private final EditLockService locks;
    private final MyTasksService myTasks;

    public MemberAdminService(JdbcTemplate jdbc, SeasonService seasons, ChangeLogService changeLog, EditLockService locks,
                              MyTasksService myTasks) {
        this.jdbc = jdbc;
        this.seasons = seasons;
        this.changeLog = changeLog;
        this.locks = locks;
        this.myTasks = myTasks;
    }

    // ===== Lecture =====

    public MembersDto list() {
        Season season = seasons.resolve(null);
        Map<String, Charge> charges = charges(season.getId());
        Map<Long, Integer> noted = new HashMap<>();
        jdbc.query("SELECT a.member_id, COUNT(*) FROM member_attendances a JOIN members m ON m.id = a.member_id "
                + "WHERE m.season_id = ? AND a.status <> '' GROUP BY a.member_id", rs -> {
            noted.put(rs.getLong(1), rs.getInt(2));
        }, season.getId());
        Map<Long, List<String>> accounts = accounts();
        Charge none = new Charge();
        List<MemberLine> lines = rows(season.getId()).stream().filter(Row::member)
                .sorted(Comparator.comparing(Row::inactive))
                .map(row -> {
                    Charge charge = charges.getOrDefault(MemberNames.key(row.name()), none);
                    return new MemberLine(row.id(), row.name(), row.inactive(), accounts.getOrDefault(row.id(), List.of()),
                            charge.tasks.size(), charge.openTasks, charge.events.size(), charge.todos.size(), noted.getOrDefault(row.id(), 0));
                })
                .toList();
        return new MembersDto(season.getId(), season.getLabel(), lines);
    }

    /** Lignes de la saison (membres et participants), dans l'ordre de la liste. */
    private List<Row> rows(long seasonId) {
        return jdbc.query("SELECT id, season_id, name, category, display_order, inactive FROM members WHERE season_id = ? "
                        + "ORDER BY CASE WHEN display_order IS NULL THEN 1 ELSE 0 END, display_order, id",
                (rs, n) -> new Row(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getBoolean(6)), seasonId);
    }

    /** Charge de chaque nom cité dans la saison (clé {@link MemberNames#key}) ; les « À faire », sans saison : les non faits. */
    private Map<String, Charge> charges(long seasonId) {
        Map<String, Charge> byName = new HashMap<>();
        jdbc.query("SELECT t.id, t.responsible, t.status FROM planning_tasks t JOIN association_events e ON e.id = t.event_id "
                + "WHERE e.season_id = ? ORDER BY t.id", rs -> {
            Charge charge = byName.computeIfAbsent(MemberNames.key(rs.getString(2)), k -> new Charge());
            charge.tasks.add(rs.getLong(1));
            if (!DONE.equalsIgnoreCase(rs.getString(3))) {
                charge.openTasks++;
            }
        }, seasonId);
        jdbc.query("SELECT id, global_responsible FROM association_events WHERE season_id = ? ORDER BY id", rs -> {
            byName.computeIfAbsent(MemberNames.key(rs.getString(2)), k -> new Charge()).events.add(rs.getLong(1));
        }, seasonId);
        jdbc.query("SELECT id, responsible FROM todo_items WHERE done = FALSE ORDER BY id", rs -> {
            byName.computeIfAbsent(MemberNames.key(rs.getString(2)), k -> new Charge()).todos.add(rs.getLong(1));
        });
        return byName;
    }

    /**
     * Comptes reliés à chaque membre de la saison en cours (identifiant du membre → noms affichés) : lien fixé par un
     * administrateur vers la personne du membre ({@link MemberIdentity}), jamais deviné. Un compte retiré de la liste
     * n'y est pas.
     */
    private Map<Long, List<String>> accounts() {
        Map<String, String> shown = new LinkedHashMap<>();
        jdbc.query("SELECT username, display_name, custom_name FROM app_users WHERE hidden = FALSE ORDER BY username", rs -> {
            String custom = rs.getString("custom_name");
            String name = rs.getString("display_name");
            shown.put(rs.getString("username"), custom != null && !custom.isBlank() ? custom : name != null && !name.isBlank() ? name
                    : rs.getString("username"));
        });
        Map<Long, List<String>> byMember = new HashMap<>();
        Map<String, MyTasksService.LinkedMember> linked = myTasks.linkedMembers();
        shown.forEach((username, name) -> {
            MyTasksService.LinkedMember member = linked.get(username.toLowerCase(Locale.ROOT));
            if (member != null) {
                byMember.computeIfAbsent(member.memberId(), k -> new ArrayList<>()).add(name);
            }
        });
        byMember.values().forEach(names -> names.sort(String.CASE_INSENSITIVE_ORDER));
        return byMember;
    }

    // ===== Écritures =====

    /** Désactive ou réactive le membre ; déjà dans cet état : rien n'est écrit. */
    public MembersDto setInactive(long id, Boolean inactive) {
        if (inactive == null) {
            throw new IllegalArgumentException("État demandé manquant");
        }
        Row member = editable(id);
        changeLog.record((inactive ? "Désactivation" : "Réactivation") + " du membre « " + member.name() + " »",
                () -> jdbc.update("UPDATE members SET inactive = ? WHERE id = ?", inactive, editable(id).id()));
        return list();
    }

    /** Passe tout ce dont le membre a la charge à un autre membre actif de la saison — tout, ou rien. */
    public MembersDto transfer(long id, Long toMemberId) {
        Row from = editable(id);
        Row to = target(from, toMemberId);
        changeLog.record("Transfert de la charge de « " + from.name() + " » à « " + to.name() + " »", () -> {
            Row source = editable(id);
            Row taker = target(source, toMemberId);
            Charge charge = charges(source.seasonId()).getOrDefault(MemberNames.key(source.name()), new Charge());
            if (charge.empty()) {
                throw new IllegalArgumentException("« " + source.name() + " » n'a la charge de rien : il n'y a rien à transférer");
            }
            move(charge, taker.name());
        });
        return list();
    }

    /**
     * Remplace le membre par un nouvel arrivant : celui-ci est créé à sa place dans la liste, reçoit tout ce dont
     * l'ancien avait la charge, et l'ancien est désactivé. Ses présences passées, et son compte, restent les siens.
     */
    public MembersDto replace(long id, String newcomer) {
        Row former = editable(id);
        String announced = MemberNames.checked(newcomer, names(former.seasonId()));
        changeLog.record("Remplacement du membre « " + former.name() + " » par « " + announced + " »", () -> {
            Row source = editable(id);
            String name = MemberNames.checked(newcomer, names(source.seasonId()));
            Charge charge = charges(source.seasonId()).getOrDefault(MemberNames.key(source.name()), new Charge());
            GeneratedKeyHolder keys = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement insert = con.prepareStatement("INSERT INTO members (season_id, name, category, display_order, "
                        + "inactive) VALUES (?, ?, ?, ?, FALSE)", new String[]{"id"});
                insert.setLong(1, source.seasonId());
                insert.setString(2, name);
                insert.setString(3, CATEGORY_MEMBER);
                insert.setInt(4, source.displayOrder());
                return insert;
            }, keys);
            // Le nouvel arrivant est une nouvelle personne (MemberIdentity) : rien de l'ancien, ni compte ni poste au bureau
            long created = Objects.requireNonNull(keys.getKey()).longValue();
            jdbc.update("UPDATE members SET person_id = ? WHERE id = ?", created, created);
            move(charge, name);
            jdbc.update("UPDATE members SET inactive = TRUE WHERE id = ?", id);
        });
        return list();
    }

    /** Supprime un membre ajouté par erreur : il n'a la charge de rien, et aucune présence n'est notée pour lui. */
    public MembersDto delete(long id) {
        Row member = editable(id);
        changeLog.record("Suppression du membre « " + member.name() + " »", () -> {
            Row current = editable(id);
            Charge charge = charges(current.seasonId()).getOrDefault(MemberNames.key(current.name()), new Charge());
            if (!charge.empty()) {
                throw new IllegalArgumentException("« " + current.name() + " » a encore la charge de " + charge.describe()
                        + " : transférez-les d'abord, ou désactivez ce membre");
            }
            int noted = jdbc.queryForObject("SELECT COUNT(*) FROM member_attendances WHERE member_id = ? AND status <> ''", Integer.class, id);
            if (noted > 0) {
                throw new IllegalArgumentException("« " + current.name() + " » a " + (noted == 1 ? "1 présence notée" : noted + " présences notées")
                        + " : désactivez ce membre plutôt que de le supprimer, pour les garder");
            }
            jdbc.update("DELETE FROM member_attendances WHERE member_id = ?", id);
            jdbc.update("DELETE FROM members WHERE id = ?", id);
        });
        return list();
    }

    // ===== Contrôles =====

    /**
     * Le membre sur lequel une action porte : il existe (404), sa saison n'est pas terminée (409), c'est celle
     * d'aujourd'hui, ce n'est pas un participant supplémentaire, et sa fiche n'est pas ouverte par quelqu'un d'autre (409).
     */
    private Row editable(long id) {
        Row member = jdbc.query("SELECT id, season_id, name, category, display_order, inactive FROM members WHERE id = ?",
                (rs, n) -> new Row(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getBoolean(6)), id)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Membre introuvable"));
        seasons.requireEditable(member.seasonId());
        if (member.seasonId() != seasons.resolve(null).getId()) {
            throw new IllegalArgumentException("« " + member.name() + " » n'est pas un membre de la saison en cours : ces actions ne portent que sur elle");
        }
        if (!member.member()) {
            throw new IllegalArgumentException("« " + member.name() + " » est un participant supplémentaire : il se retire dans Présences");
        }
        locks.checkNotLockedByOther(Type.MEMBER, id);
        return member;
    }

    /** Celui qui reprend la charge : un autre membre, actif, de la même saison. */
    private Row target(Row from, Long toMemberId) {
        if (toMemberId == null) {
            throw new IllegalArgumentException("Choisissez le membre qui reprend ce dont « " + from.name() + " » a la charge");
        }
        if (toMemberId == from.id()) {
            throw new IllegalArgumentException("Choisissez un autre membre que « " + from.name() + " »");
        }
        return rows(from.seasonId()).stream().filter(row -> row.id() == toMemberId && row.member() && !row.inactive()).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Choisissez un membre actif de la saison en cours"));
    }

    /** Noms portés dans la saison, membres et participants. */
    private List<String> names(long seasonId) {
        return rows(seasonId).stream().map(Row::name).toList();
    }

    /**
     * Donne à {@code name} tout ce que cite la charge. Rien n'est écrit si l'une de ces lignes est ouverte par quelqu'un
     * d'autre ; une écriture qui échoue annule les précédentes (transaction de l'Historique).
     */
    private void move(Charge charge, String name) {
        charge.tasks.forEach(task -> locks.checkNotLockedByOther(Type.TASK, task));
        charge.events.forEach(event -> locks.checkNotLockedByOther(Type.EVENT, event));
        charge.todos.forEach(todo -> locks.checkNotLockedByOther(Type.TODO, todo));
        for (Long task : charge.tasks) {
            jdbc.update("UPDATE planning_tasks SET responsible = ? WHERE id = ?", name, task);
        }
        for (Long event : charge.events) {
            jdbc.update("UPDATE association_events SET global_responsible = ? WHERE id = ?", name, event);
        }
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        for (Long todo : charge.todos) {
            jdbc.update("UPDATE todo_items SET responsible = ?, updated_at = ? WHERE id = ?", name, now, todo);
        }
    }
}
