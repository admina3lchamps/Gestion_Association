package asso.gestion.member;

import asso.gestion.history.ChangeLogService;
import asso.gestion.lock.EditLock.Type;
import asso.gestion.lock.EditLockService;
import asso.gestion.model.Season;
import asso.gestion.model.TaskStatus;
import asso.gestion.mytasks.MyTasksService;
import asso.gestion.service.SeasonService;
import asso.gestion.settings.SettingsService;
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
 * Administration › Comptes et bureau, « Membres » : ce qu'un administrateur fait d'un membre de la saison d'aujourd'hui.
 * <ul>
 *   <li><b>désactiver</b> / <b>réactiver</b> : rien d'autre ne change — il garde ce dont il a la charge ;</li>
 *   <li><b>transférer</b> ce dont il a la charge à un autre membre actif : toutes ses tâches de la saison, faites ou
 *       non, les événements dont il est responsable global, ses « À faire » non faits — tout, ou rien ;</li>
 *   <li><b>remplacer</b> par un nouvel arrivant : celui-ci est créé à sa place dans la liste, reçoit sa charge, et
 *       l'ancien est désactivé — en une action ; ses présences passées restent les siennes ;</li>
 *   <li><b>supprimer</b> : seulement un membre qui n'a la charge de rien et aucune présence notée (ajouté par erreur).</li>
 * </ul>
 * Le <b>poste au bureau</b> (membre du bureau, fonction) se règle aussi ici, pour un membre d'une saison modifiable
 * — pas seulement celle d'aujourd'hui : Administration › Comptes et bureau suit la saison affichée.
 * <p>
 * Chaque action est une seule action de l'Historique ; ce qui dépend de l'état est vérifié dans
 * {@code changeLog.record}, sous son verrou. Une tâche, un événement ou un « À faire » ouvert par quelqu'un d'autre
 * arrête le transfert avant toute écriture (409) : sa fiche réécrirait l'ancien responsable.
 * <p>
 * Le responsable est un <b>nom</b> : la charge d'un membre, ce sont les lignes qui portent son nom, comparé en Java
 * ({@link MemberNames}). Un champ qui cite deux noms n'est celui de personne. Transfert et remplacement écrivent avec le
 * nom de celui qui reprend la charge l'identité de sa personne ({@link ResponsiblePersons}, V67).
 */
@Service
public class MemberAdminService {

    /**
     * @param accounts       noms affichés des comptes reliés à ce membre par un administrateur (identifiant de la personne)
     * @param tasks          tâches de la saison dont il est responsable, faites ou non ; {@code openTasks} : encore à
     *                       faire (ni faites ni annulées)
     * @param events         événements de la saison dont il est responsable global
     * @param todos          « À faire » non faits dont il est responsable
     * @param attendances    présences notées (« Présent », « Absent », « Peut-être »)
     * @param personId       identité de la personne ({@link MemberIdentity}), la même d'une saison à l'autre
     * @param bureau         membre du bureau dans cette saison
     * @param bureauFunction fonction au bureau (« Présidente »…), {@code null} : aucune
     * @param linkedAccounts les mêmes comptes que {@code accounts}, avec leur identifiant ; vide pour un membre du bureau :
     *                       aucun compte relié, le droit de modifier la comptabilité ne peut pas lui être ouvert
     */
    public record MemberLine(long id, String name, boolean inactive, List<String> accounts, int tasks, int openTasks, int events,
                             int todos, int attendances, long personId, boolean bureau, String bureauFunction,
                             List<LinkedAccount> linkedAccounts) {}

    /** Compte relié à un membre : identifiant (en minuscules) et nom affiché. */
    public record LinkedAccount(String username, String displayName) {}

    /** Membres (pas les participants supplémentaires) de la saison demandée, actifs d'abord. */
    public record MembersDto(long seasonId, String seasonLabel, List<MemberLine> members) {}

    /**
     * Membre du bureau, pour le Suivi (lisible par le bureau) : aucune donnée de compte.
     *
     * @param function fonction au bureau, {@code null} : aucune
     */
    public record BureauMember(long id, long personId, String name, String function, boolean inactive) {}

    /** Ancienne fonction d'une fiche adhérent (rôle « Bureau ») : « Nom Prénom », fonction ({@code null} : aucune). */
    public record LegacyFunction(long adherentId, String name, String function) {}

    /** Rappel des anciennes fonctions ; masqué ({@code dismissed}) : la liste est vide. */
    public record LegacyFunctions(boolean dismissed, List<LegacyFunction> members) {}

    /** Longueur maximale d'une fonction au bureau (colonne {@code members.bureau_function}). */
    static final int MAX_FUNCTION_LENGTH = 100;

    private static final String CATEGORY_MEMBER = "MEMBRE";

    private record Row(long id, long seasonId, String name, String category, int displayOrder, boolean inactive, long personId,
                       boolean bureau, String bureauFunction) {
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
    private final SettingsService settings;

    public MemberAdminService(JdbcTemplate jdbc, SeasonService seasons, ChangeLogService changeLog, EditLockService locks,
                              MyTasksService myTasks, SettingsService settings) {
        this.jdbc = jdbc;
        this.seasons = seasons;
        this.changeLog = changeLog;
        this.locks = locks;
        this.myTasks = myTasks;
        this.settings = settings;
    }

    // ===== Lecture =====

    /** Membres de la saison d'aujourd'hui. */
    public MembersDto list() {
        return list(null);
    }

    /** Membres de la saison demandée ({@code null} : celle d'aujourd'hui). */
    public MembersDto list(Long seasonId) {
        Season season = seasons.resolve(seasonId);
        Map<String, Charge> charges = charges(season.getId());
        Map<Long, Integer> noted = new HashMap<>();
        jdbc.query("SELECT a.member_id, COUNT(*) FROM member_attendances a JOIN members m ON m.id = a.member_id "
                + "WHERE m.season_id = ? AND a.status <> '' GROUP BY a.member_id", rs -> {
            noted.put(rs.getLong(1), rs.getInt(2));
        }, season.getId());
        Map<Long, List<LinkedAccount>> accounts = accounts(season.getId());
        Charge none = new Charge();
        List<MemberLine> lines = rows(season.getId()).stream().filter(Row::member)
                .sorted(Comparator.comparing(Row::inactive))
                .map(row -> {
                    Charge charge = charges.getOrDefault(MemberNames.key(row.name()), none);
                    List<LinkedAccount> linked = accounts.getOrDefault(row.id(), List.of());
                    return new MemberLine(row.id(), row.name(), row.inactive(), linked.stream().map(LinkedAccount::displayName).toList(),
                            charge.tasks.size(), charge.openTasks, charge.events.size(), charge.todos.size(), noted.getOrDefault(row.id(), 0),
                            row.personId(), row.bureau(), row.bureauFunction(), linked);
                })
                .toList();
        return new MembersDto(season.getId(), season.getLabel(), lines);
    }

    /** Colonnes lues d'un membre (alias {@code m}), dans l'ordre attendu par {@link #row}. */
    private static final String ROW_COLUMNS = "m.id, m.season_id, m.name, m.category, m.display_order, m.inactive, "
            + MemberIdentity.PERSON + " AS person, m.bureau, m.bureau_function";

    private static Row row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Row(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getBoolean(6),
                rs.getLong(7), rs.getBoolean(8), rs.getString(9));
    }

    /** Lignes de la saison (membres et participants), dans l'ordre de la liste. */
    private List<Row> rows(long seasonId) {
        return jdbc.query("SELECT " + ROW_COLUMNS + " FROM members m WHERE m.season_id = ? "
                        + "ORDER BY CASE WHEN m.display_order IS NULL THEN 1 ELSE 0 END, m.display_order, m.id",
                MemberAdminService::row, seasonId);
    }

    /**
     * Membres du bureau de la saison demandée ({@code null} : celle d'aujourd'hui), dans l'ordre de la liste — bloc
     * « Bureau » du Suivi, lisible par le bureau : nom, fonction, personne ; aucune donnée de compte.
     */
    public List<BureauMember> bureauTeam(Long seasonId) {
        return rows(seasons.resolve(seasonId).getId()).stream().filter(row -> row.member() && row.bureau())
                .map(row -> new BureauMember(row.id(), row.personId(), row.name(), row.bureauFunction(), row.inactive()))
                .toList();
    }

    /**
     * Rappel des anciennes fonctions au bureau, portées par les fiches adhérents (rôle « Bureau ») de la saison demandée
     * : lecture seule, aucun rapprochement avec les membres. Masqué par un administrateur : liste vide.
     */
    public LegacyFunctions bureauLegacy(Long seasonId) {
        long season = seasons.resolve(seasonId).getId();
        if (settings.bureauLegacyDismissed()) {
            return new LegacyFunctions(true, List.of());
        }
        List<LegacyFunction> legacy = new ArrayList<>(jdbc.query("SELECT id, last_name, first_name, bureau_function FROM adherents "
                        + "WHERE season_id = ? AND role = 'BUREAU' ORDER BY id",
                (rs, n) -> new LegacyFunction(rs.getLong(1), fullName(rs.getString(2), rs.getString(3)), blankToNull(rs.getString(4))),
                season));
        legacy.sort(Comparator.comparing(LegacyFunction::name, String.CASE_INSENSITIVE_ORDER));
        return new LegacyFunctions(false, legacy);
    }

    /** Masque ({@code true}) ou rétablit le rappel des anciennes fonctions ; rend le rappel de la saison demandée. */
    public LegacyFunctions dismissBureauLegacy(Long seasonId, Boolean dismissed) {
        if (dismissed == null) {
            throw new IllegalArgumentException("État demandé manquant");
        }
        seasons.resolve(seasonId);
        if (dismissed != settings.bureauLegacyDismissed()) {
            settings.updateBureauLegacyDismissed(dismissed);
            changeLog.note(dismissed ? "Administration › Comptes et bureau : rappel des anciennes fonctions masqué"
                    : "Administration › Comptes et bureau : rappel des anciennes fonctions affiché de nouveau");
        }
        return bureauLegacy(seasonId);
    }

    private static String fullName(String lastName, String firstName) {
        return ((lastName == null ? "" : lastName.strip()) + " " + (firstName == null ? "" : firstName.strip())).strip();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /**
     * Charge de chaque nom cité dans la saison (clé {@link MemberNames#key}) ; tâches restantes : ni faites ni annulées ;
     * les « À faire », sans saison : les non faits.
     */
    private Map<String, Charge> charges(long seasonId) {
        Map<String, Charge> byName = new HashMap<>();
        jdbc.query("SELECT t.id, t.responsible, t.status FROM planning_tasks t JOIN association_events e ON e.id = t.event_id "
                + "WHERE e.season_id = ? ORDER BY t.id", rs -> {
            Charge charge = byName.computeIfAbsent(MemberNames.key(rs.getString(2)), k -> new Charge());
            charge.tasks.add(rs.getLong(1));
            if (!TaskStatus.isClosed(rs.getString(3))) {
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
     * Comptes reliés à chaque membre de la saison (identifiant du membre → comptes) : lien fixé par un administrateur
     * vers la personne du membre ({@link MemberIdentity}), jamais deviné. Un compte retiré de la liste n'y est pas.
     */
    private Map<Long, List<LinkedAccount>> accounts(long seasonId) {
        Map<String, String> shown = new LinkedHashMap<>();
        jdbc.query("SELECT username, display_name, custom_name FROM app_users WHERE hidden = FALSE ORDER BY username", rs -> {
            String custom = rs.getString("custom_name");
            String name = rs.getString("display_name");
            shown.put(rs.getString("username"), custom != null && !custom.isBlank() ? custom : name != null && !name.isBlank() ? name
                    : rs.getString("username"));
        });
        Map<Long, List<LinkedAccount>> byMember = new HashMap<>();
        Map<String, MyTasksService.LinkedMember> linked = myTasks.linkedMembers(seasonId);
        shown.forEach((username, name) -> {
            String key = username.toLowerCase(Locale.ROOT);
            MyTasksService.LinkedMember member = linked.get(key);
            if (member != null) {
                byMember.computeIfAbsent(member.memberId(), k -> new ArrayList<>()).add(new LinkedAccount(key, name));
            }
        });
        byMember.values().forEach(accounts -> accounts.sort(Comparator.comparing(LinkedAccount::displayName, String.CASE_INSENSITIVE_ORDER)));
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

    /**
     * Fait entrer le membre au bureau, change sa fonction, ou l'en fait sortir ({@code bureau} faux : la fonction est
     * vidée). Membre (pas participant) d'une saison modifiable, pas seulement celle d'aujourd'hui ; un membre désactivé
     * n'entre pas au bureau, mais peut en sortir ou changer de fonction. Fonction : une ligne, 100 caractères au plus,
     * vide = aucune. Déjà dans cet état : rien n'est écrit. Rend la liste à jour de la saison du membre.
     */
    public MembersDto setBureau(long id, Boolean bureau, String function) {
        if (bureau == null) {
            throw new IllegalArgumentException("Indiquez si ce membre fait partie du bureau");
        }
        String wanted = bureau ? bureauFunction(function) : null;
        Row member = bureauEditable(id, bureau);
        if (member.bureau() != bureau || !Objects.equals(member.bureauFunction(), wanted)) {
            changeLog.record(bureauLabel(member, bureau, wanted), () -> {
                Row current = bureauEditable(id, bureau);
                jdbc.update("UPDATE members SET bureau = ?, bureau_function = ? WHERE id = ?", bureau, wanted, current.id());
            });
        }
        return list(member.seasonId());
    }

    private static String bureauLabel(Row member, boolean bureau, String function) {
        String suffix = function == null ? "" : " (" + function + ")";
        if (!bureau) {
            return "Bureau : « " + member.name() + " » ne fait plus partie du bureau";
        }
        return member.bureau() ? "Bureau : fonction de « " + member.name() + " » : " + (function == null ? "aucune" : function)
                : "Bureau : « " + member.name() + " » entre au bureau" + suffix;
    }

    /** Fonction au bureau saisie : sans espaces de bord, vide = aucune, une ligne, 100 caractères au plus. */
    static String bureauFunction(String function) {
        if (function == null || function.isBlank()) {
            return null;
        }
        String value = function.strip();
        if (value.chars().anyMatch(c -> Character.isISOControl(c) || c == '\u2028' || c == '\u2029')) {
            throw new IllegalArgumentException("La fonction au bureau tient sur une seule ligne");
        }
        if (value.length() > MAX_FUNCTION_LENGTH) {
            throw new IllegalArgumentException("La fonction au bureau ne dépasse pas " + MAX_FUNCTION_LENGTH + " caractères");
        }
        return value;
    }

    /**
     * Le membre dont le poste au bureau change : il existe (404), sa saison n'est pas terminée (409), ce n'est pas un
     * participant supplémentaire ; pour entrer au bureau, il est actif.
     */
    private Row bureauEditable(long id, boolean bureau) {
        Row member = find(id);
        seasons.requireEditable(member.seasonId());
        if (!member.member()) {
            throw new IllegalArgumentException("« " + member.name() + " » est un participant supplémentaire : seul un membre fait partie du bureau");
        }
        if (bureau && !member.bureau() && member.inactive()) {
            throw new IllegalArgumentException("« " + member.name() + " » est désactivé : réactivez-le avant de le faire entrer au bureau");
        }
        return member;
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
            move(charge, taker.name(), taker.personId());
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
            move(charge, name, created);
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
        Row member = find(id);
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

    private Row find(long id) {
        return jdbc.query("SELECT " + ROW_COLUMNS + " FROM members m WHERE m.id = ?", MemberAdminService::row, id)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Membre introuvable"));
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
     * Donne à {@code name} — et à sa personne, {@code person} ({@link MemberIdentity}) — tout ce que cite la charge. Rien
     * n'est écrit si l'une de ces lignes est ouverte par quelqu'un d'autre ; une écriture qui échoue annule les
     * précédentes (transaction de l'Historique).
     */
    private void move(Charge charge, String name, long person) {
        charge.tasks.forEach(task -> locks.checkNotLockedByOther(Type.TASK, task));
        charge.events.forEach(event -> locks.checkNotLockedByOther(Type.EVENT, event));
        charge.todos.forEach(todo -> locks.checkNotLockedByOther(Type.TODO, todo));
        for (Long task : charge.tasks) {
            jdbc.update("UPDATE planning_tasks SET responsible = ?, responsible_person_id = ? WHERE id = ?", name, person, task);
        }
        for (Long event : charge.events) {
            jdbc.update("UPDATE association_events SET global_responsible = ?, global_responsible_person_id = ? WHERE id = ?",
                    name, person, event);
        }
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        for (Long todo : charge.todos) {
            jdbc.update("UPDATE todo_items SET responsible = ?, responsible_person_id = ?, updated_at = ? WHERE id = ?",
                    name, person, now, todo);
        }
    }
}
