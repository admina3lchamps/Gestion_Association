package asso.gestion.setup;

import asso.gestion.backup.BackupService;
import asso.gestion.settings.SettingsService;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcUtils;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * Ce que les migrations Flyway laissent dans une base neuve, et la vérification qu'une base en est toujours
 * exactement là : c'est le garde-fou de {@link FirstStart} avant de retirer les données d'exemple.
 * <p>
 * Chaque table que les migrations remplissent est décrite par un {@link Seed} : son nombre de lignes et l'empreinte
 * (SHA-256) de son contenu. <b>Toute autre table de la base doit être vide</b> — les tables sont lues dans le schéma
 * réel, pas dans une liste : une table ajoutée plus tard est donc couverte sans rien changer ici.
 * <p>
 * L'empreinte doit être la même sous H2 et sous PostgreSQL, quels que soient les réglages de la base. Elle porte donc
 * sur le <em>contenu saisi</em> dans les migrations, et laisse de côté ce qui dépend de la base ou de l'instant :
 * <ul>
 *   <li>les identifiants : une ligne désigne son parent par son nom (activité d'une tâche, membre d'une présence…),
 *       et les lignes sont triées par leur contenu ;</li>
 *   <li>les dates d'enregistrement ({@code created_at}, {@code updated_at} : l'instant de la migration) ;</li>
 *   <li>les colonnes remplies par une recherche de mots sans tenir compte des majuscules ({@code LOWER(…) LIKE},
 *       dont le résultat sur les lettres accentuées dépend de la langue de la base PostgreSQL) : catégorie d'une
 *       tâche (V32) et d'une entrée de l'onglet Administratif (V21) ;</li>
 *   <li>les fins de ligne (un dépôt extrait sous Windows écrit {@code \r\n} dans le texte de la note d'accueil) ;</li>
 *   <li>le chiffrement des mots de passe de l'onglet Administratif (colonne {@code password}) : écrits en clair par les
 *       migrations, ils sont chiffrés par l'application après le premier démarrage ; ils sont comparés déchiffrés.</li>
 * </ul>
 * Une modification de ces seules colonnes passe donc inaperçue ici ; elle est vue par les autres garde-fous (elle
 * demande un compte et s'inscrit dans l'Historique).
 * <p>
 * <b>Une nouvelle migration qui insère ou modifie des lignes</b> fait échouer {@code FirstStartTests} : décider si ce
 * sont des données d'exemple (à retirer) ou du paramétrage (à garder), puis mettre à jour {@link #SEEDS} avec le
 * nombre de lignes et l'empreinte que le test affiche. Tant que ce n'est pas fait, {@code ORG_START_EMPTY} est
 * refusé (rien n'est jamais supprimé à tort).
 */
final class MigrationData {

    /**
     * @param table   table remplie par les migrations
     * @param sample  vrai : données d'exemple (fictives), retirées par {@code ORG_START_EMPTY} ;
     *                faux : paramétrage nécessaire au fonctionnement, gardé
     * @param content requête qui rend le contenu saisi de chaque ligne (voir la classe : ni identifiant ni date)
     * @param rows    nombre de lignes après les migrations
     * @param sha256  empreinte du contenu après les migrations ({@link #fingerprint})
     */
    record Seed(String table, boolean sample, String content, int rows, String sha256) {}

    /** État d'une table : nombre de lignes et empreinte du contenu. */
    record State(int rows, String sha256) {}

    /** Colonne comparée déchiffrée (voir la classe). */
    private static final String ENCRYPTED_COLUMN = "password";

    /** Table de Flyway (journal des migrations) : jamais examinée ni touchée. */
    private static final String FLYWAY_TABLE = "flyway_schema_history";

    private static final Set<String> TABLE_TYPES = Set.of("TABLE", "BASE TABLE", "PARTITIONED TABLE");

    /** Au-delà, les raisons d'un refus ne sont plus détaillées dans le journal. */
    private static final int MAX_OBSTACLES = 6;

    static final List<Seed> SEEDS = List.of(
            // V2 : saison 2026–2027 d'exemple
            new Seed("seasons", true, "SELECT start_year FROM seasons",
                    1, "14b2be9615f1af340a9657347e0589dfcb6f46d2b70d997fcce3726284206ccc"),
            // V2 (couleurs normalisées par V9, seuils hérités depuis V58) : les 13 activités de la saison ; V67 : sans
            // identité de personne du responsable (posée par l'application seule)
            new Seed("association_events", true,
                    "SELECT s.start_year, e.name, e.datej, e.period_label, e.task_color, e.dayjcolor, e.global_responsible, "
                            + "e.display_order, e.track_attendance, e.presence_warn_pct, e.presence_alert_pct, "
                            + "e.global_responsible_person_id FROM association_events e JOIN seasons s ON s.id = e.season_id",
                    13, "7417080f76de5a360ca96648aca786282fbd653628788007fe0aea197b1763a0"),
            // V2 : les 143 tâches (V53 : Jour J fait, pour tous) de ces activités (catégorie de V32 non comparée) ; V67 :
            // sans identité de personne du responsable (posée par l'application seule)
            new Seed("planning_tasks", true,
                    "SELECT e.name, t.description, t.offset_value, t.offset_unit, t.status, t.responsible, t.dayjtask, "
                            + "t.display_order, t.fixed_date, t.responsible_person_id "
                            + "FROM planning_tasks t JOIN association_events e ON e.id = t.event_id",
                    143, "7e2b510a23a634e513c7cc4a8b4722943f7393f22cc8e9112e09631c5ab758a0"),
            // V2 : 17 membres et 7 bénévoles (prénoms inventés) ; V50 : tous actifs ; V63 : sans identifiant de
            // personne (posé par l'application seule) et hors du bureau
            new Seed("members", true,
                    "SELECT s.start_year, m.name, m.category, m.display_order, m.inactive, m.person_id, m.bureau, "
                            + "m.bureau_function FROM members m JOIN seasons s ON s.id = m.season_id",
                    24, "6205e1561696002e27e1e5e0d79be3655f16858da89a59fc31da47bff1cc30e5"),
            // V2 : présences de ces personnes aux activités
            new Seed("member_attendances", true,
                    "SELECT m.name, e.name, a.status FROM member_attendances a JOIN members m ON m.id = a.member_id "
                            + "JOIN association_events e ON e.id = a.event_id",
                    64, "8d56a8c95b4f2c23c78b388824e2613d44e3f31f090ba5a2f81c5fc3cff6aceb"),
            // V2 (11 comptes) et V7 (7 contacts fusionnés) : onglet Administratif (catégorie de V21 non comparée) ; V67 :
            // sans identité de personne du référent (posée par l'application seule)
            new Seed("admin_accounts", true,
                    "SELECT name, website, identifier, administrator, contact_person, email, phone, password, owner_username, "
                            + "owner_name, display_order, administrator_person_id FROM admin_accounts",
                    18, "78062eabf3a7196ea5e7ad165cf1ff375b5c68282b96380664e68970d29f8059"),
            // V12 : commentaires repris des entrées de l'onglet Administratif
            new Seed("comments", true,
                    "SELECT c.body, c.created_by, c.created_by_username, c.updated_by, c.updated_by_username, t.description, "
                            + "a.name, c.todo_id FROM comments c LEFT JOIN planning_tasks t ON t.id = c.task_id "
                            + "LEFT JOIN admin_accounts a ON a.id = c.admin_id",
                    8, "e6671a8dfc6d0ebf006e2a599ce7d306d6276c1ea624b5e487eeeeb6fb157ba1"),
            // V23 : sections du bloc-notes
            new Seed("note_sections", true, "SELECT name, color, display_order, updated_by FROM note_sections",
                    3, "6102cd0f208e994d78bd2ea6d9d542296f8d1ba4a30692ba2d2b85542bdcd8dc"),
            // V23 : note « Bienvenue dans le bloc-notes »
            new Seed("note_pages", true,
                    "SELECT s.name, p.title, p.body, p.display_order, p.updated_by, p.updated_by_username, p.parent_page_id "
                            + "FROM note_pages p JOIN note_sections s ON s.id = p.section_id",
                    1, "e82b43e0bd8b29fd884153bfbf76997037ba32d882a9ae552dd61dc7fdadb06e"),
            // V24 (reclassés par V28) : 4 articles de stock d'exemple
            new Seed("stock_items", true,
                    "SELECT name, category, subcategory, quantity, unit, min_quantity, location, borrowed_by, borrowed_since, "
                            + "notes, updated_by, display_order FROM stock_items",
                    4, "65b1c33f212fac95923524bcbf7546906fed7798b0631b2dfeb72c3bd5273b34"),
            // V55 : activité historique nécessaire au routage vers le stockage Gym existant
            new Seed("gym_activities", false,
                    "SELECT name, name_key, display_order, active, legacy_storage FROM gym_activities",
                    1, "af78a4446fe3dca3ad05a20832a33b66f333e7b71f8757457da11115e8c576e9"),
            // V21 : catégories de l'onglet Administratif (noms génériques ; « Administratif » reçoit les entrées sans catégorie)
            new Seed("admin_categories", false, "SELECT name, display_order FROM admin_categories",
                    4, "a2cb87a8dbcbb77a9281d54536370c7b8e907d90643482c18628787ede009ac8"),
            // V62 : catégories d'origine de l'Administratif de la fête (« Administratif » reçoit les fiches sans catégorie)
            new Seed("festival_admin_categories", false, "SELECT name, display_order FROM festival_admin_categories",
                    2, "5753b742668644041582fd324db65e2280fb27b42dadc9c578fbfac9ea6c4d30"),
            // V5 : seuils de présence par défaut (le marqueur de FirstStart n'est pas une donnée des migrations)
            new Seed("app_settings", false,
                    "SELECT setting_key, setting_value FROM app_settings WHERE setting_key <> '" + SettingsService.FIRST_START + "'",
                    4, "2ee9d5ffa21e47c19c639b25a77a8c011685d06013736b0d4b2e24b53881ecb2"),
            // V37 : fil commun de la messagerie (une seule ligne, sans message)
            new Seed("chat_conversations", false, "SELECT kind, title, direct_key, created_by FROM chat_conversations",
                    1, "217c84f7f84b0911afce5becad4e8fdbd9a0b1a203a28dff5006b091e23c366c"));

    private static final Map<String, Seed> BY_TABLE = SEEDS.stream().collect(Collectors.toUnmodifiableMap(Seed::table, Function.identity()));

    private MigrationData() {
    }

    /** Tables de données d'exemple, que {@code ORG_START_EMPTY} vide. */
    static Set<String> sampleTables() {
        return SEEDS.stream().filter(Seed::sample).map(Seed::table).collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Ce qui distingue cette base d'une base neuve, en phrases sans aucune donnée (noms de tables et nombres de lignes
     * seulement) ; liste vide : la base contient exactement ce que les migrations y ont mis, et rien d'autre.
     * <p>
     * Trois étapes, de la moins coûteuse à la plus coûteuse ; la première qui trouve une différence arrête l'examen :
     * <ol>
     *   <li>le schéma examiné est bien celui de l'application : toutes ses tables y figurent ({@link #expectedTables}) —
     *       sinon l'examen porterait sur d'autres tables que celles qui seraient vidées ;</li>
     *   <li>nombres de lignes : tables de données d'exemple et de paramétrage au compte des migrations, toute autre
     *       table vide ;</li>
     *   <li>contenu des tables remplies par les migrations (empreintes).</li>
     * </ol>
     * Le contenu n'est donc lu que sur une base qui a tout d'une base neuve : sur une base en service (comptes,
     * Historique, lignes en plus ou en moins), l'examen se limite à des {@code COUNT(*)} — ni les notes et leurs
     * images, ni les mots de passe ne sont chargés en mémoire.
     *
     * @param decrypt déchiffre un mot de passe de l'onglet Administratif (rend tel quel un mot de passe en clair, et
     *                null une valeur illisible)
     */
    static List<String> obstacles(JdbcTemplate jdbc, UnaryOperator<String> decrypt) {
        List<String> tables = tables(jdbc);
        List<String> missing = expectedTables().stream().filter(table -> !tables.contains(table)).toList();
        if (!missing.isEmpty()) {
            return List.of("le schéma examiné n'est pas celui de l'application : " + missing.size() + " table(s) introuvable(s), dont "
                    + missing.get(0));
        }
        List<String> counts = tables.stream().map(table -> rowsObstacle(jdbc, table, false)).filter(Objects::nonNull).toList();
        if (!counts.isEmpty()) {
            return limited(counts);
        }
        return limited(SEEDS.stream().sorted(Comparator.comparing(Seed::table))
                .filter(seed -> !fingerprint(jdbc, seed.content(), decrypt).equals(seed.sha256()))
                .map(seed -> seed.table() + " : contenu modifié depuis les migrations").toList());
    }

    /**
     * Second examen, juste après le retrait des données d'exemple et dans la même transaction : ce qui a été écrit
     * dans la base par quelqu'un d'autre depuis le premier examen (une autre instance, d'une version qui ne connaît
     * pas le marqueur, l'a mise en service entre-temps). Nombres de lignes seulement : tables de données d'exemple
     * vides, paramétrage au compte des migrations, toute autre table toujours vide ; liste vide : rien n'a bougé.
     */
    static List<String> changesSinceExamined(JdbcTemplate jdbc) {
        return limited(tables(jdbc).stream().map(table -> rowsObstacle(jdbc, table, true)).filter(Objects::nonNull).toList());
    }

    /** Nombre de lignes que les migrations laissent dans une table (0 : table qu'elles ne remplissent pas). */
    static int migratedRows(String table) {
        Seed seed = BY_TABLE.get(table);
        return seed == null ? 0 : seed.rows();
    }

    /**
     * Tables que le schéma de l'application contient forcément : celles que les migrations remplissent, celles de la
     * sauvegarde (dont les tables vidées par {@code ORG_START_EMPTY}), les comptes et l'Historique.
     */
    static Set<String> expectedTables() {
        Set<String> expected = new TreeSet<>(BackupService.tablesChildrenFirst());
        SEEDS.forEach(seed -> expected.add(seed.table()));
        expected.addAll(List.of("app_users", "change_log", "change_log_row", "change_restore_links"));
        return expected;
    }

    /** Les premières raisons en détail, les suivantes en nombre : la ligne du journal reste courte. */
    private static List<String> limited(List<String> obstacles) {
        if (obstacles.size() <= MAX_OBSTACLES) {
            return obstacles;
        }
        List<String> limited = new ArrayList<>(obstacles.subList(0, MAX_OBSTACLES));
        limited.add("et " + (obstacles.size() - MAX_OBSTACLES) + " autre(s) table(s)");
        return limited;
    }

    /**
     * Écart sur le nombre de lignes d'une table (aucune lecture du contenu) ; null : rien à signaler.
     *
     * @param removed les données d'exemple viennent d'être retirées : leurs tables sont attendues vides
     */
    private static String rowsObstacle(JdbcTemplate jdbc, String table, boolean removed) {
        if (!table.matches("[a-z][a-z0-9_]*")) {
            return "table inattendue";
        }
        Seed seed = BY_TABLE.get(table);
        int rows = seed == null ? count(jdbc, table) : rows(jdbc, seed);
        if (seed != null) {
            int expected = removed && seed.sample() ? 0 : seed.rows();
            return rows == expected ? null : table + " : " + rows + " ligne(s) au lieu de " + expected;
        }
        if (rows == 0) {
            return null;
        }
        return switch (table) {
            case "app_users" -> "des comptes ont déjà ouvert l'application (app_users : " + rows + " ligne(s))";
            case "change_log" -> "l'Historique n'est pas vide (change_log : " + rows + " ligne(s))";
            default -> table + " n'est pas vide (" + rows + " ligne(s))";
        };
    }

    /** Nombre de lignes et empreinte actuels de la table décrite. */
    static State state(JdbcTemplate jdbc, Seed seed, UnaryOperator<String> decrypt) {
        return new State(rows(jdbc, seed), fingerprint(jdbc, seed.content(), decrypt));
    }

    /** Nombre de lignes de la table décrite ; le marqueur de {@link FirstStart} n'est pas une ligne des migrations. */
    private static int rows(JdbcTemplate jdbc, Seed seed) {
        String count = seed.table().equals("app_settings")
                ? "SELECT COUNT(*) FROM app_settings WHERE setting_key <> '" + SettingsService.FIRST_START + "'"
                : "SELECT COUNT(*) FROM " + seed.table();
        Integer rows = jdbc.queryForObject(count, Integer.class);
        return rows == null ? 0 : rows;
    }

    /**
     * Empreinte du résultat d'une requête, indépendante de l'ordre des lignes et de la base : valeurs écrites sous une
     * forme unique ({@link #canonical}), lignes triées, SHA-256 en hexadécimal. Une colonne {@code password} est
     * déchiffrée avant d'être comparée.
     */
    static String fingerprint(JdbcTemplate jdbc, String query, UnaryOperator<String> decrypt) {
        List<String> lines = jdbc.query(query, (rs, i) -> line(rs, decrypt));
        lines.sort(null);
        MessageDigest digest = sha256();
        for (String line : lines) {
            digest.update(line.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) '\n');
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String line(ResultSet rs, UnaryOperator<String> decrypt) throws java.sql.SQLException {
        int columns = rs.getMetaData().getColumnCount();
        StringBuilder line = new StringBuilder();
        for (int i = 1; i <= columns; i++) {
            Object value = JdbcUtils.getResultSetValue(rs, i);
            if (value instanceof String text && ENCRYPTED_COLUMN.equalsIgnoreCase(rs.getMetaData().getColumnLabel(i))) {
                value = decrypt.apply(text);
            }
            // Séparateurs absents de tout texte saisi : une valeur ne peut pas déborder sur la suivante
            line.append(canonical(value)).append('\u001F');
        }
        return line.toString();
    }

    /** Une seule écriture par valeur, quel que soit le type rendu par le pilote JDBC ; absence de valeur ≠ texte vide. */
    static String canonical(Object value) {
        if (value == null) {
            return "\u0000";
        }
        if (value instanceof Boolean b) {
            return b ? "true" : "false";
        }
        if (value instanceof BigDecimal d) {
            return d.signum() == 0 ? "0" : d.stripTrailingZeros().toPlainString();
        }
        if (value instanceof Number n) {
            return value instanceof Float || value instanceof Double ? canonical(BigDecimal.valueOf(n.doubleValue()))
                    : Long.toString(n.longValue());
        }
        if (value instanceof java.sql.Date d) {
            return d.toLocalDate().toString();
        }
        return value.toString().replace("\r\n", "\n");
    }

    /** Toutes les tables du schéma de l'application (noms en minuscules), sauf le journal de Flyway. */
    static List<String> tables(JdbcTemplate jdbc) {
        List<String> tables = jdbc.execute((ConnectionCallback<List<String>>) connection -> {
            List<String> names = new ArrayList<>();
            try (ResultSet rs = connection.getMetaData().getTables(connection.getCatalog(), connection.getSchema(), "%", null)) {
                while (rs.next()) {
                    // H2 : « BASE TABLE » ; PostgreSQL : « TABLE » (ni vues, ni index, ni tables du système)
                    if (TABLE_TYPES.contains(String.valueOf(rs.getString("TABLE_TYPE")).toUpperCase(Locale.ROOT))) {
                        names.add(rs.getString("TABLE_NAME").toLowerCase(Locale.ROOT));
                    }
                }
            }
            return names;
        });
        if (tables == null || tables.isEmpty()) {
            throw new IllegalStateException("Aucune table trouvée dans le schéma de l'application");
        }
        tables.remove(FLYWAY_TABLE);
        tables.sort(null);
        return tables;
    }

    private static int count(JdbcTemplate jdbc, String table) {
        Integer rows = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return rows == null ? 0 : rows;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
