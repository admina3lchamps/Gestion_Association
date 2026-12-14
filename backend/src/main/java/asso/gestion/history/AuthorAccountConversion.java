package asso.gestion.history;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Compte de l'auteur des comptes rendus, messages du bureau et éléments « À faire » écrits avant qu'il soit enregistré
 * avec eux ({@code created_by_username}, V66) : retrouvé dans l'Historique, <b>par l'identifiant de la ligne
 * seulement</b> — jamais par le nom affiché de l'auteur ({@code created_by}), que deux comptes peuvent porter.
 * L'Historique garde le compte qui a fait chaque action ({@code change_log.username}) et l'état de chaque ligne touchée,
 * avant et après ({@code change_log_row} : pas d'état « avant » pour une création, pas d'état « après » pour une
 * suppression).
 * <p>
 * Une ligne sans compte reçoit celui de l'action qui l'a créée seulement si l'Historique ne laisse aucun doute :
 * <ul>
 *   <li>une seule création de cette ligne (même table, même identifiant), en premier, et aucune suppression ;</li>
 *   <li>cette création est l'action de son auteur : ni une annulation (« Annulation : … », qui rétablit une ligne
 *       supprimée), ni l'import d'une sauvegarde (« Import des données … » : la ligne vient du fichier) ;</li>
 *   <li>compte rendu et message : la date de création que cette action a enregistrée est celle de la ligne ;</li>
 *   <li>« À faire », qui n'a pas de date de création : l'Historique explique la ligne de sa création à aujourd'hui —
 *       chaque action la reprend telle que la précédente l'a laissée, la dernière la laisse telle qu'elle est, et aucun
 *       import n'en a changé le contenu (sous le même identifiant, un import peut amener la ligne d'une autre base).</li>
 * </ul>
 * Sinon elle reste sans compte : sa pastille garde les initiales. {@code created_by} n'est jamais modifié. L'Historique
 * ne gardant que les dernières actions de chacun, les lignes les plus anciennes restent souvent sans compte.
 * <p>
 * Passage à chaque démarrage (un {@link ApplicationRunner}, après {@code FirstStart}) et après l'import d'une sauvegarde
 * ({@code BackupService.importAll}, {@link #afterImport}) : seules les lignes encore sans compte sont regardées ; rien ne
 * s'y relie par un nom, les regarder de nouveau ne relie donc jamais une ligne à quelqu'un qui prendrait ce nom. Une
 * transaction, sous le verrou des écritures de l'Historique (aucune action en cours ne compte ces écritures parmi les
 * siennes), hors de l'Historique lui-même. Une erreur est seulement journalisée : le démarrage, comme l'import, n'est
 * jamais bloqué.
 */
@Component
public class AuthorAccountConversion implements ApplicationRunner {

    /** Compte de l'auteur (V66). */
    static final String ACCOUNT = "created_by_username";

    /** Tables dont l'auteur est gardé par son compte → colonne de leur date de création (null : aucune). */
    private static final Map<String, String> TABLES = new LinkedHashMap<>();

    static {
        TABLES.put("cr_links", "created_at");
        TABLES.put("user_messages", "created_at");
        TABLES.put("todo_items", null);
    }

    private static final String UNDO = "Annulation : ";
    private static final String IMPORT = "Import des données";
    private static final Logger log = LoggerFactory.getLogger(AuthorAccountConversion.class);

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final ObjectMapper json;

    public AuthorAccountConversion(JdbcTemplate jdbc, ChangeLogService changeLog, ObjectMapper json) {
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.json = json;
    }

    @Override
    public void run(ApplicationArguments args) {
        convertSafely("au démarrage");
    }

    /** Suite de l'import d'une sauvegarde : une erreur est seulement journalisée, l'import reste fait. */
    public void afterImport() {
        convertSafely("après l'import d'une sauvegarde");
    }

    private void convertSafely(String when) {
        try {
            convert();
        } catch (RuntimeException e) {
            log.error("Compte des auteurs non recherché dans l'Historique {} : {}", when, e.getMessage(), e);
        }
    }

    /** Un passage sur les lignes encore sans compte ; renvoie le nombre de lignes qui ont reçu celui de leur auteur. */
    public int convert() {
        Integer converted = changeLog.untracked(() -> {
            int count = 0;
            for (Map.Entry<String, String> table : TABLES.entrySet()) {
                count += convert(table.getKey(), table.getValue());
            }
            return count;
        });
        int count = converted == null ? 0 : converted;
        if (count > 0) {
            log.info("Compte de l'auteur retrouvé dans l'Historique : {} ligne(s)", count);
        }
        return count;
    }

    /** Une action de l'Historique sur une ligne : son compte, son libellé, l'état de la ligne avant et après. */
    private record Step(String username, String label, Long revertOf, Map<String, Object> before, Map<String, Object> after) {}

    private int convert(String table, String createdAt) {
        // Les noms de table et de colonne viennent de TABLES (constantes)
        Map<Long, Map<String, Object>> pending = new HashMap<>();
        for (Map<String, Object> raw : jdbc.queryForList("SELECT * FROM " + table + " WHERE " + ACCOUNT + " IS NULL")) {
            Map<String, Object> row = ChangeLogService.normalizeRow(raw);
            pending.put((Long) row.get("id"), row);
        }
        if (pending.isEmpty()) {
            return 0;
        }
        Map<Long, List<Step>> history = new HashMap<>();
        jdbc.query("SELECT r.row_id, r.before_json, r.after_json, l.username, l.label, l.revert_of_id "
                + "FROM change_log_row r JOIN change_log l ON l.id = r.change_id WHERE r.table_name = ? "
                + "AND r.row_id IN (SELECT id FROM " + table + " WHERE " + ACCOUNT + " IS NULL) ORDER BY r.change_id, r.id", rs -> {
            history.computeIfAbsent(rs.getLong("row_id"), id -> new ArrayList<>()).add(new Step(rs.getString("username"),
                    rs.getString("label"), rs.getObject("revert_of_id", Long.class), parse(rs.getString("before_json")),
                    parse(rs.getString("after_json"))));
        }, table);
        int count = 0;
        for (Map.Entry<Long, Map<String, Object>> row : pending.entrySet()) {
            String author = author(history.getOrDefault(row.getKey(), List.of()), row.getValue(), createdAt);
            if (author != null) {
                count += jdbc.update("UPDATE " + table + " SET " + ACCOUNT + " = ? WHERE id = ? AND " + ACCOUNT + " IS NULL",
                        author, row.getKey());
            }
        }
        return count;
    }

    /** Compte de l'action qui a créé la ligne, si l'Historique de la ligne ne laisse aucun doute ; sinon null. */
    private static String author(List<Step> steps, Map<String, Object> row, String createdAt) {
        List<Step> creations = steps.stream().filter(step -> step.before() == null).toList();
        if (creations.size() != 1 || steps.stream().anyMatch(step -> step.after() == null)) {
            return null;
        }
        Step creation = creations.get(0);
        if (creation != steps.get(0) || creation.revertOf() != null || creation.label() == null
                || creation.label().startsWith(UNDO) || imported(creation.label())
                || creation.username() == null || creation.username().isBlank()) {
            return null;
        }
        boolean sameRow = createdAt != null
                ? sameInstant(creation.after().get(createdAt), row.get(createdAt))
                : explained(steps, row);
        return sameRow ? creation.username() : null;
    }

    /**
     * Ligne sans date de création : chaque action la reprend telle que la précédente l'a laissée, la dernière la laisse
     * telle qu'elle est, et aucun import n'en a changé le contenu.
     */
    private static boolean explained(List<Step> steps, Map<String, Object> row) {
        for (int i = 1; i < steps.size(); i++) {
            Step step = steps.get(i);
            if (!agree(steps.get(i - 1).after(), step.before())
                    || (imported(step.label()) && !agree(step.before(), step.after()))) {
                return false;
            }
        }
        return agree(steps.get(steps.size() - 1).after(), row);
    }

    /**
     * Mêmes valeurs dans les colonnes que les deux états connaissent (une colonne ajoutée depuis n'est pas dans un état
     * ancien), compte de l'auteur mis à part : il est écrit hors de l'Historique.
     */
    private static boolean agree(Map<String, Object> earlier, Map<String, Object> later) {
        for (Map.Entry<String, Object> column : earlier.entrySet()) {
            if (!column.getKey().equals(ACCOUNT) && later.containsKey(column.getKey())
                    && !Objects.equals(column.getValue(), later.get(column.getKey()))) {
                return false;
            }
        }
        return true;
    }

    /** Même date et heure (texte enregistré par l'Historique, ligne lue de la même façon). */
    private static boolean sameInstant(Object recorded, Object current) {
        if (!(recorded instanceof String before) || !(current instanceof String now)) {
            return false;
        }
        try {
            return ChangeLogService.toTimestamp(before).equals(ChangeLogService.toTimestamp(now));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Import d'une sauvegarde, ou annulation (même répétée) d'un import. */
    private static boolean imported(String label) {
        String action = label == null ? "" : label;
        while (action.startsWith(UNDO)) {
            action = action.substring(UNDO.length());
        }
        return action.startsWith(IMPORT);
    }

    private Map<String, Object> parse(String state) {
        if (state == null) {
            return null;
        }
        try {
            return ChangeLogService.normalizeRow(json.readValue(state, new TypeReference<Map<String, Object>>() {}));
        } catch (JacksonException e) {
            throw new IllegalStateException("Historique illisible", e);
        }
    }
}
