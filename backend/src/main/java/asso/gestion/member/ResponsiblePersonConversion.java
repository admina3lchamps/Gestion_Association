package asso.gestion.member;

import asso.gestion.service.SeasonService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/**
 * Conversion <b>unique</b> des responsables d'avant l'identité de la personne (V67) : responsable d'une tâche
 * ({@code planning_tasks.responsible}), responsable global d'un événement ({@code association_events.global_responsible}),
 * responsable d'un « À faire » ({@code todo_items.responsible}), référent d'une entrée de l'Administratif
 * ({@code admin_accounts.administrator}) et d'une fiche administrative de la fête
 * ({@code festival_admin_entries.administrator}). C'est la <b>seule</b> fois où un nom sert à désigner la personne d'un
 * responsable : une ligne sans identité dont le nom est <em>exactement</em> (égalité Java stricte : casse et espaces
 * compris) celui d'un <em>unique</em> membre (membre ou participant) de <em>la même saison</em> reçoit l'identité de ce
 * membre ({@link MemberIdentity}). Saison de la ligne : celle de son événement (tâche, événement) ; pour ce qui n'a pas
 * de saison (« À faire », Administratif, fête), celle d'aujourd'hui, comme {@link InactiveMembers#requireDesignableToday}.
 * Toute autre ligne reste sans identité : sa pastille garde les initiales jusqu'à ce que quelqu'un choisisse le
 * responsable dans la liste ({@link ResponsiblePersons}). Un nom vide ou réservé (« À définir », « All »… :
 * {@link MemberNames#reserved}) ne désigne personne. Le nom n'est jamais touché.
 * <p>
 * <b>Chaque ligne n'est regardée qu'une fois</b> : le passage est noté dans {@code app_settings} — {@link #CONVERTED_AT},
 * date et heure (Paris, comme les dates de modification qu'écrit l'application) ; {@link #CONVERTED_IDS}, plus grand
 * identifiant des tâches et des événements à ce moment — dès qu'un passage trouve une ligne à regarder. Tant qu'il n'est
 * pas noté, toutes les lignes sont regardées ; ensuite, seulement celles écrites <em>après</em> le passage précédent :
 * celles qu'une version précédente a écrites après un retour arrière (elle ignore l'identité et n'écrit que le nom) :
 * <ul>
 *   <li>« À faire », Administratif et fête : date de modification ({@code updated_at}) postérieure au passage
 *       précédent ;</li>
 *   <li>tâches et événements, qui n'ont pas de date de modification : lignes ajoutées depuis (identifiant plus grand
 *       que celui noté), et lignes dont l'identité ne va plus avec le nom (ci-dessous) — cette version-ci écrit toujours,
 *       avec une identité, le nom du membre qui la porte, et renommer un membre garde l'identité avec le nom.</li>
 * </ul>
 * <b>Retour arrière</b> : la version précédente peut changer le nom d'un responsable sans toucher à l'identité, qui
 * devient fausse. Pour ces lignes, une identité dont le membre de cette saison ne porte plus ce nom est retirée, puis la
 * ligne est convertie comme les autres. « Ce nom » se compare comme l'application compare les noms des responsables
 * ({@link MemberNames#same} : sans la casse ni les espaces de bord) — un renommage qui ne change que la casse ne recopie
 * pas le nom sur les tâches, et ne doit pas faire perdre l'identité ; deux personnes d'une saison ont toujours des noms
 * distincts à cette comparaison près. Une ligne restée sans identité n'est donc jamais reliée plus tard à qui prendrait
 * ce nom (nouveau membre, renommage, saison suivante). Un passage qui ne trouve rien n'écrit rien.
 * <p>
 * Base où aucun compte n'a encore ouvert l'application ({@code app_users} vide : base neuve et ses données d'exemple,
 * que {@code setup.FirstStart} doit retrouver telles que les migrations les ont laissées) : rien n'est regardé ni noté,
 * la conversion se fait au premier démarrage qui suit la première connexion.
 * <p>
 * Après l'import d'une sauvegarde ({@code BackupService.importAll}, {@link #afterImport}) : seules les lignes d'un
 * fichier d'avant V67 (sans la colonne de l'identité) sont converties ; un fichier récent ne convertit rien. Dans les
 * deux cas, s'il reste des lignes sans identité, le passage est noté de nouveau : le contenu importé n'est plus regardé
 * aux démarrages suivants. Les réglages sont propres à la base (comme le marqueur de premier démarrage) : ils ne
 * voyagent pas avec la sauvegarde ({@code BackupService.IGNORED_SETTINGS}).
 * <p>
 * Une transaction par passage, hors de l'Historique (comme une migration : rien à annuler). Lancée au démarrage après
 * {@code FirstStart} (un {@link ApplicationRunner} passe après la création de tous les composants). Une erreur est
 * seulement journalisée : le démarrage, comme l'import, n'est jamais bloqué.
 */
@Component
public class ResponsiblePersonConversion implements ApplicationRunner {

    /** Réglage : date et heure (ISO, heure de Paris) du dernier passage de la conversion. */
    public static final String CONVERTED_AT = "responsible_persons_converted_at";
    /** Réglage : plus grands identifiants des tâches et des événements au dernier passage (« planning_tasks=12,… »). */
    public static final String CONVERTED_IDS = "responsible_persons_converted_ids";

    /** Colonne de l'identité de la personne du responsable, par table (V67). */
    public static final Map<String, String> PERSON_COLUMNS = Map.of(
            "planning_tasks", "responsible_person_id", "association_events", "global_responsible_person_id",
            "todo_items", "responsible_person_id", "admin_accounts", "administrator_person_id",
            "festival_admin_entries", "administrator_person_id");

    private static final Logger log = LoggerFactory.getLogger(ResponsiblePersonConversion.class);
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");

    /**
     * Une table où un responsable est désigné.
     *
     * @param name   colonne du nom
     * @param person colonne de l'identité
     * @param select lignes : identifiant, nom, identité, saison (nulle : sans saison, celle d'aujourd'hui), date de
     *               modification (nulle : la table n'en a pas)
     * @param dated  la table a une date de modification ({@code updated_at})
     */
    private record Target(String table, String name, String person, String select, boolean dated) {}

    private static final List<Target> TARGETS = List.of(
            new Target("planning_tasks", "responsible", "responsible_person_id",
                    "SELECT t.id, t.responsible, t.responsible_person_id, e.season_id, CAST(NULL AS TIMESTAMP) FROM planning_tasks t "
                            + "JOIN association_events e ON e.id = t.event_id", false),
            new Target("association_events", "global_responsible", "global_responsible_person_id",
                    "SELECT id, global_responsible, global_responsible_person_id, season_id, CAST(NULL AS TIMESTAMP) "
                            + "FROM association_events", false),
            new Target("todo_items", "responsible", "responsible_person_id",
                    "SELECT id, responsible, responsible_person_id, CAST(NULL AS BIGINT), updated_at FROM todo_items", true),
            new Target("admin_accounts", "administrator", "administrator_person_id",
                    "SELECT id, administrator, administrator_person_id, CAST(NULL AS BIGINT), updated_at FROM admin_accounts", true),
            new Target("festival_admin_entries", "administrator", "administrator_person_id",
                    "SELECT id, administrator, administrator_person_id, CAST(NULL AS BIGINT), updated_at FROM festival_admin_entries",
                    true));

    /** Ligne lue : identifiant, nom, identité ({@code null} : aucune), saison (0 le temps de la lecture : sans saison), date de modification. */
    private record Row(long id, String name, Long person, long season, LocalDateTime updatedAt) {}

    /** Membres de chaque saison : identités par nom exact, noms par identité. */
    private record Members(Map<Long, Map<String, List<Long>>> personsByName, Map<Long, Map<Long, List<String>>> namesByPerson) {
        /** Identité du seul membre de la saison qui porte exactement ce nom ; {@code null} : aucun, ou plusieurs. */
        Long unique(long season, String name) {
            List<Long> persons = personsByName.getOrDefault(season, Map.of()).get(name);
            return persons != null && persons.size() == 1 ? persons.get(0) : null;
        }

        /** Le membre de la saison qui porte cette identité porte ce nom ({@link MemberNames#same}). */
        boolean matches(long season, long person, String name) {
            return namesByPerson.getOrDefault(season, Map.of()).getOrDefault(person, List.of()).stream()
                    .anyMatch(known -> MemberNames.same(known, name));
        }
    }

    private final JdbcTemplate jdbc;
    private final SeasonService seasons;
    private final TransactionTemplate transaction;

    public ResponsiblePersonConversion(JdbcTemplate jdbc, SeasonService seasons, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.seasons = seasons;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            convert();
        } catch (RuntimeException e) {
            log.error("Conversion des responsables à l'identité de la personne impossible : {}", e.getMessage(), e);
        }
    }

    /**
     * Passage du démarrage : toutes les lignes au premier passage, puis seulement celles écrites depuis le passage
     * précédent ; note le passage. Renvoie le nombre de lignes dont l'identité a été écrite (donnée, corrigée ou retirée).
     */
    public int convert() {
        LocalDateTime start = LocalDateTime.now(PARIS);
        Integer converted = transaction.execute(status -> {
            if (!opened()) {
                return 0;
            }
            Map<String, Long> maxIds = maxIds();
            List<String> previous = setting(CONVERTED_AT);
            LocalDateTime since = previous.isEmpty() ? null : parse(previous.get(0));
            Map<String, Long> seen = previous.isEmpty() ? Map.of() : seenIds();
            LongSupplier today = today();
            Members members = members();
            List<Row> found = new ArrayList<>();
            int count = 0;
            for (Target target : TARGETS) {
                List<Row> rows = rows(target, today);
                List<Row> pending = new ArrayList<>();
                for (Row row : rows) {
                    boolean stale = row.person() != null && !members.matches(row.season(), row.person(), row.name());
                    boolean unconverted = row.person() == null && convertible(row.name());
                    // Écrite depuis le passage précédent ; sans date de modification, une identité qui ne va plus avec le
                    // nom l'a été aussi (par la version précédente)
                    boolean written = previous.isEmpty() || writtenSince(target, row, since, seen) || (!target.dated() && stale);
                    if (written && (stale || unconverted)) {
                        pending.add(row);
                    }
                }
                found.addAll(pending);
                count += convert(target, pending, members);
            }
            // Rien à regarder : rien n'est écrit
            if (!found.isEmpty()) {
                note(start, maxIds);
            }
            return count;
        });
        return report(converted);
    }

    /**
     * Suite d'un import : convertit les lignes {@code legacyRows} (table → identifiants des lignes du fichier sans la
     * colonne de l'identité : sauvegarde d'avant V67 ; vide pour un fichier récent, qui ne convertit rien), puis note le
     * passage s'il reste des lignes sans identité. Une erreur est seulement journalisée : l'import reste fait.
     */
    public void afterImport(Map<String, List<Long>> legacyRows) {
        LocalDateTime start = LocalDateTime.now(PARIS);
        try {
            report(transaction.execute(status -> {
                if (!opened()) {
                    return 0;
                }
                Map<String, Long> maxIds = maxIds();
                LongSupplier today = today();
                Members members = members();
                boolean remaining = false;
                int count = 0;
                for (Target target : TARGETS) {
                    Set<Long> legacy = new HashSet<>(legacyRows.getOrDefault(target.table(), List.of()));
                    List<Row> pending = rows(target, today).stream()
                            .filter(row -> row.person() == null && convertible(row.name())).toList();
                    remaining |= !pending.isEmpty();
                    count += convert(target, pending.stream().filter(row -> legacy.contains(row.id())).toList(), members);
                }
                // Lignes importées restées sans identité : jamais regardées par un démarrage suivant
                if (remaining) {
                    note(start, maxIds);
                }
                return count;
            }));
        } catch (RuntimeException e) {
            log.error("Conversion des responsables de la sauvegarde importée impossible : {}", e.getMessage(), e);
        }
    }

    /** Un compte a déjà ouvert l'application : la base est en service. */
    private boolean opened() {
        Integer accounts = jdbc.queryForObject("SELECT COUNT(*) FROM app_users", Integer.class);
        return accounts != null && accounts > 0;
    }

    /** Écrite depuis le passage précédent : date de modification postérieure, ou ligne ajoutée depuis (sans date). */
    private static boolean writtenSince(Target target, Row row, LocalDateTime since, Map<String, Long> seen) {
        if (target.dated()) {
            return since != null && row.updatedAt() != null && row.updatedAt().isAfter(since);
        }
        Long known = seen.get(target.table());
        return known != null && row.id() > known;
    }

    /**
     * Donne aux lignes leur identité (nom exact d'un unique membre de leur saison), après avoir retiré celle qui ne va
     * plus avec leur nom. Chaque écriture vérifie que la ligne n'a pas changé depuis sa lecture.
     */
    private int convert(Target target, List<Row> pending, Members members) {
        int count = 0;
        for (Row row : pending) {
            Long wanted = convertible(row.name()) ? members.unique(row.season(), row.name()) : null;
            if (Objects.equals(wanted, row.person())) {
                continue;
            }
            // Ligne lue juste avant : même nom, même identité (un nombre lu dans la base, jamais saisi)
            String sql = "UPDATE " + target.table() + " SET " + target.person() + " = ? WHERE id = ? AND " + target.name() + " = ? AND "
                    + target.person() + (row.person() == null ? " IS NULL" : " = " + row.person());
            count += jdbc.update(sql, new SqlParameterValue(Types.BIGINT, wanted), row.id(), row.name());
        }
        return count;
    }

    /** Un nom qui peut être celui d'un membre : ni vide, ni réservé aux listes (« À définir », « All »…). */
    private static boolean convertible(String name) {
        return name != null && !name.isBlank() && !MemberNames.reserved(name);
    }

    /** Lignes de la table ; une ligne sans saison prend celle d'aujourd'hui (lue après la requête, une fois). */
    private List<Row> rows(Target target, LongSupplier today) {
        List<Row> rows = new ArrayList<>();
        jdbc.query(target.select(), rs -> {
            Long season = rs.getObject(4, Long.class);
            Timestamp updated = rs.getTimestamp(5);
            rows.add(new Row(rs.getLong(1), rs.getString(2), rs.getObject(3, Long.class), season == null ? 0 : season,
                    updated == null ? null : updated.toLocalDateTime()));
        });
        return rows.stream().map(row -> row.season() != 0 ? row
                : new Row(row.id(), row.name(), row.person(), today.getAsLong(), row.updatedAt())).toList();
    }

    /** Saison d'aujourd'hui, lue une fois et seulement si une ligne sans saison en a besoin. */
    private LongSupplier today() {
        long[] known = {0};
        return () -> {
            if (known[0] == 0) {
                known[0] = seasons.resolve(null).getId();
            }
            return known[0];
        };
    }

    private Members members() {
        Map<Long, Map<String, List<Long>>> personsByName = new HashMap<>();
        Map<Long, Map<Long, List<String>>> namesByPerson = new HashMap<>();
        jdbc.query("SELECT m.season_id, m.name, " + MemberIdentity.PERSON + " AS person FROM members m", rs -> {
            long season = rs.getLong(1);
            String name = rs.getString(2);
            long person = rs.getLong(3);
            personsByName.computeIfAbsent(season, k -> new HashMap<>()).computeIfAbsent(name, k -> new ArrayList<>()).add(person);
            namesByPerson.computeIfAbsent(season, k -> new HashMap<>()).computeIfAbsent(person, k -> new ArrayList<>()).add(name);
        });
        return new Members(personsByName, namesByPerson);
    }

    /** Plus grands identifiants des tables sans date de modification. */
    private Map<String, Long> maxIds() {
        Map<String, Long> ids = new LinkedHashMap<>();
        for (Target target : TARGETS) {
            if (!target.dated()) {
                Long max = jdbc.queryForObject("SELECT MAX(id) FROM " + target.table(), Long.class);
                ids.put(target.table(), max == null ? 0 : max);
            }
        }
        return ids;
    }

    /** Identifiants notés au passage précédent ; illisibles : aucune ligne ajoutée n'est regardée. */
    private Map<String, Long> seenIds() {
        Map<String, Long> seen = new HashMap<>();
        for (String value : setting(CONVERTED_IDS)) {
            for (String part : value.split(",")) {
                String[] pair = part.split("=", 2);
                try {
                    if (pair.length == 2) {
                        seen.put(pair[0].strip(), Long.parseLong(pair[1].strip()));
                    }
                } catch (NumberFormatException e) {
                    log.warn("Réglage {} illisible : les lignes ajoutées ne sont pas regardées à ce passage", CONVERTED_IDS);
                }
            }
        }
        return seen;
    }

    private List<String> setting(String key) {
        return jdbc.queryForList("SELECT setting_value FROM app_settings WHERE setting_key = ?", String.class, key);
    }

    private void note(LocalDateTime at, Map<String, Long> maxIds) {
        save(CONVERTED_AT, at.toString());
        save(CONVERTED_IDS, maxIds.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(",")));
    }

    private void save(String key, String value) {
        if (jdbc.update("UPDATE app_settings SET setting_value = ? WHERE setting_key = ?", value, key) == 0) {
            jdbc.update("INSERT INTO app_settings (setting_key, setting_value) VALUES (?, ?)", key, value);
        }
    }

    /** Valeur illisible : rien n'est regardé par date (jamais un nouveau passage sur toutes les lignes). */
    private static LocalDateTime parse(String value) {
        try {
            return LocalDateTime.parse(value.strip());
        } catch (DateTimeParseException | NullPointerException e) {
            log.warn("Réglage {} illisible : aucune ligne datée n'est regardée à ce passage", CONVERTED_AT);
            return null;
        }
    }

    private static int report(Integer converted) {
        int count = converted == null ? 0 : converted;
        if (count > 0) {
            log.info("Responsables convertis à l'identité de la personne (donnée, corrigée ou retirée) : {}", count);
        }
        return count;
    }
}
