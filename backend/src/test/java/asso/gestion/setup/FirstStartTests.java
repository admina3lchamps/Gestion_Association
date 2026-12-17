package asso.gestion.setup;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import asso.gestion.crypto.PasswordCipher;
import asso.gestion.setup.FirstStart.Outcome;
import asso.gestion.setup.FirstStart.Result;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Sans {@code ORG_START_EMPTY}, une base neuve garde ses données d'exemple et reçoit le marqueur « déjà
 * mise en service ». Demander ensuite une base vide n'a plus aucun effet ; et sur une base sans marqueur (celle d'une
 * version antérieure), le moindre signe d'usage empêche toute suppression.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class FirstStartTests {

    /** Lignes laissées par les migrations, table par table (les tables absentes d'ici sont vides). */
    private static final Map<String, Integer> MIGRATED = Map.ofEntries(
            Map.entry("seasons", 1), Map.entry("association_events", 13), Map.entry("planning_tasks", 143),
            Map.entry("members", 24), Map.entry("member_attendances", 64), Map.entry("admin_accounts", 18),
            Map.entry("comments", 8), Map.entry("note_sections", 3), Map.entry("note_pages", 1),
            Map.entry("stock_items", 4), Map.entry("admin_categories", 4), Map.entry("app_settings", 5),
            Map.entry("chat_conversations", 1), Map.entry("gym_activities", 1), Map.entry("festival_admin_categories", 2));

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private PasswordCipher cipher;
    @Autowired private FirstStart firstStart;
    @Autowired private DataSource dataSource;

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    /** Nombre de lignes de chaque table non vide de la base. */
    private Map<String, Integer> rows() {
        Map<String, Integer> rows = new LinkedHashMap<>();
        for (String table : MigrationData.tables(jdbc)) {
            int count = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
            if (count > 0) {
                rows.put(table, count);
            }
        }
        return rows;
    }

    private String marker() {
        List<String> values = jdbc.queryForList("SELECT setting_value FROM app_settings WHERE setting_key = 'first_start'", String.class);
        return values.isEmpty() ? null : values.get(0);
    }

    /** Base d'une version antérieure de l'application : pas encore de marqueur. */
    private void forgetMarker() {
        jdbc.update("DELETE FROM app_settings WHERE setting_key = 'first_start'");
    }

    /** Une base en service à laquelle on demande de démarrer vide : refus motivé, rien n'est supprimé, marqueur posé. */
    private void assertRefused(String expectedReason, CapturedOutput output) {
        forgetMarker();
        Map<String, Integer> before = rows();
        String tasks = MigrationData.fingerprint(jdbc, "SELECT id, description, status, responsible FROM planning_tasks", cipher::decrypt);
        Result result = firstStart.run(true);
        assertEquals(new Result(Outcome.REFUSED, expectedReason), result);
        before.merge("app_settings", 1, Integer::sum);
        assertEquals(before, rows(), "rien n'est supprimé : " + expectedReason);
        assertEquals(tasks, MigrationData.fingerprint(jdbc, "SELECT id, description, status, responsible FROM planning_tasks", cipher::decrypt));
        assertTrue(marker().startsWith("refused "), marker());
        assertTrue(output.getAll().contains("ORG_START_EMPTY=true ignoré, aucune donnée n'a été supprimée : cette base n'est pas neuve ("
                + expectedReason + ")"), "message journalisé : " + expectedReason);
    }

    @Test
    void withoutTheVariableNothingChangesAndABaseInServiceIsNeverEmptied(CapturedOutput output) throws Exception {
        // (b) Sans la variable : les données d'exemple sont là comme aujourd'hui, le marqueur est posé sans bruit
        assertEquals(MIGRATED, rows());
        assertTrue(marker().startsWith("kept "), marker());
        assertEquals(2026, jdbc.queryForObject("SELECT start_year FROM seasons", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM change_log", Integer.class), "rien dans l'Historique");
        assertFalse(output.getAll().contains("ORG_START_EMPTY"), "aucun message sur la variable quand elle n'est pas posée");

        // Les empreintes de MigrationData sont bien celles d'une base neuve (à mettre à jour avec une migration de données)
        List<String> outdated = new ArrayList<>();
        for (MigrationData.Seed seed : MigrationData.SEEDS) {
            MigrationData.State state = MigrationData.state(jdbc, seed, cipher::decrypt);
            if (!state.equals(new MigrationData.State(seed.rows(), seed.sha256()))) {
                outdated.add(seed.table() + " : " + state.rows() + ", \"" + state.sha256() + "\"");
            }
        }
        assertEquals(List.of(), outdated, "MigrationData.SEEDS à mettre à jour (table : lignes, empreinte)");
        assertEquals(List.of(), MigrationData.obstacles(jdbc, cipher::decrypt));

        // Le marqueur n'est ni dans la sauvegarde ni remplacé par un import, même s'il figure dans le fichier
        String exported = mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertFalse(exported.contains("first_start"), "marqueur absent de la sauvegarde");
        String markerBefore = marker();
        String forged = exported.replace("\"app_settings\":[", "\"app_settings\":[{\"setting_key\":\"first_start\",\"setting_value\":\"faux\"},");
        assertTrue(forged.contains("faux"));
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(forged))
                .andExpect(status().isOk());
        assertEquals(markerBefore, marker(), "un import ne touche pas au marqueur");
        jdbc.update("DELETE FROM change_log_row");
        jdbc.update("DELETE FROM change_log");
        assertEquals(List.of(), MigrationData.obstacles(jdbc, cipher::decrypt), "l'import a remis exactement les mêmes données");

        // (d) Second démarrage, cette fois avec ORG_START_EMPTY=true : aucun effet, la base est déjà marquée
        Result second = firstStart.run(true);
        assertEquals(Outcome.ALREADY_IN_SERVICE, second.outcome());
        assertEquals(markerBefore, second.detail());
        assertEquals(MIGRATED, rows());
        assertEquals(markerBefore, marker());
        assertTrue(output.getAll().contains("ORG_START_EMPTY=true est sans effet"), "message journalisé");

        // (c) Base en service sans marqueur (version antérieure de l'application) : chaque signe d'usage suffit au refus
        jdbc.update("INSERT INTO app_users (username, display_name) VALUES ('marie@asso.example', 'Marie Masson')");
        assertRefused("des comptes ont déjà ouvert l'application (app_users : 1 ligne(s))", output);
        jdbc.update("DELETE FROM app_users");
        assertFalse(output.getAll().contains("Marie"), "aucune donnée personnelle dans le journal");

        String responsible = jdbc.queryForObject("SELECT responsible FROM planning_tasks WHERE id = 5", String.class);
        jdbc.update("UPDATE planning_tasks SET responsible = 'Camille' WHERE id = 5");
        assertRefused("planning_tasks : contenu modifié depuis les migrations", output);
        jdbc.update("UPDATE planning_tasks SET responsible = ? WHERE id = 5", responsible);

        jdbc.update("UPDATE app_settings SET setting_value = '80' WHERE setting_key = 'members_warn_pct'");
        assertRefused("app_settings : contenu modifié depuis les migrations", output);
        jdbc.update("UPDATE app_settings SET setting_value = '75' WHERE setting_key = 'members_warn_pct'");

        jdbc.update("INSERT INTO adherents (season_id, last_name, fee_paid) VALUES (1, 'Masson', FALSE)");
        assertRefused("adherents n'est pas vide (1 ligne(s))", output);
        jdbc.update("DELETE FROM adherents");

        jdbc.update("INSERT INTO members (season_id, name, category, display_order) VALUES (1, 'Nouvelle Personne', 'MEMBRE', 99)");
        assertRefused("members : 25 ligne(s) au lieu de 24", output);
        jdbc.update("DELETE FROM members WHERE name = 'Nouvelle Personne'");

        // Historique non vide : une vraie modification faite par le bureau (une action « À faire »), puis retirée à la main
        mvc.perform(post("/api/todos").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"Acheter des nappes\"}")).andExpect(status().isOk());
        forgetMarker();
        Result used = firstStart.run(true);
        assertEquals(Outcome.REFUSED, used.outcome());
        assertEquals("l'Historique n'est pas vide (change_log : 1 ligne(s)) ; change_log_row n'est pas vide (1 ligne(s)) ; "
                + "member_activity n'est pas vide (1 ligne(s)) ; todo_items n'est pas vide (1 ligne(s))", used.detail());
        jdbc.update("DELETE FROM todo_items");
        jdbc.update("DELETE FROM member_activity");
        assertRefused("l'Historique n'est pas vide (change_log : 1 ligne(s)) ; change_log_row n'est pas vide (1 ligne(s))", output);
        jdbc.update("DELETE FROM change_log_row");
        jdbc.update("DELETE FROM change_log");
        assertEquals(MIGRATED, rows());

        // (e) Base neuve, mais une erreur survient à la fin du vidage : tout est annulé, marqueur compris, et l'erreur
        // interrompt le démarrage
        forgetMarker();
        FirstStart failing = new FirstStart(jdbc, transactions, cipher, "true") {
            @Override
            int createCurrentSeason() {
                super.createCurrentSeason();
                throw new IllegalStateException("panne simulée");
            }
        };
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> failing.run(true));
        assertTrue(failure.getMessage().contains("rien n'a été supprimé"), failure.getMessage());
        assertEquals("panne simulée", failure.getCause().getMessage());
        assertThrows(IllegalStateException.class, failing::afterSingletonsInstantiated, "le démarrage est interrompu");
        assertNull(marker(), "pas de marqueur : l'opération sera retentée au démarrage suivant");
        Map<String, Integer> untouched = new LinkedHashMap<>(MIGRATED);
        untouched.put("app_settings", 4);
        assertEquals(untouched, rows(), "rien n'est supprimé");
        assertEquals(List.of(), MigrationData.obstacles(jdbc, cipher::decrypt));

        // Base neuve au moment de la vérification, mais une autre instance (version précédente, qui ne connaît pas le
        // marqueur) la met en service avant la fin de la transaction : tout est annulé, ce qui vient d'être créé reste
        for (String written : List.of(
                "INSERT INTO app_users (username, display_name) VALUES ('marie@asso.example', 'Marie Masson')",
                "INSERT INTO members (season_id, name, category, display_order) VALUES (1, 'Nouvelle Personne', 'MEMBRE', 99)")) {
            FirstStart raced = new FirstStart(jdbc, transactions, cipher, "true") {
                @Override
                int removeSampleData() {
                    // Autre connexion (les transactions sont liées au fil d'exécution) : écriture validée aussitôt
                    java.util.concurrent.CompletableFuture.runAsync(() -> jdbc.update(written)).join();
                    return super.removeSampleData();
                }
            };
            IllegalStateException interrupted = assertThrows(IllegalStateException.class, () -> raced.run(true), written);
            assertTrue(interrupted.getCause().getMessage().startsWith("La base a été modifiée pendant le retrait des données d'exemple"),
                    interrupted.getCause().getMessage());
            assertFalse(interrupted.getCause().getMessage().contains("Marie") || interrupted.getCause().getMessage().contains("Nouvelle"));
            assertNull(marker(), "pas de marqueur");
            Map<String, Integer> kept = new LinkedHashMap<>(untouched);
            kept.merge(written.contains("app_users") ? "app_users" : "members", 1, Integer::sum);
            assertEquals(kept, rows(), "rien n'est supprimé, l'écriture de l'autre instance reste : " + written);
            // Au démarrage suivant, cette base n'est plus neuve
            assertRefused(written.contains("app_users") ? "des comptes ont déjà ouvert l'application (app_users : 1 ligne(s))"
                    : "members : 25 ligne(s) au lieu de 24", output);
            jdbc.update("DELETE FROM app_users");
            jdbc.update("DELETE FROM members WHERE name = 'Nouvelle Personne'");
            forgetMarker();
        }
        assertEquals(untouched, rows());

        // Démarrage suivant, deux instances en même temps : une seule vide la base, l'autre la trouve déjà marquée
        CyclicBarrier together = new CyclicBarrier(2);
        ExecutorService instances = Executors.newFixedThreadPool(2);
        List<Future<Result>> starts = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            starts.add(instances.submit(() -> {
                together.await(10, TimeUnit.SECONDS);
                return firstStart.run(true);
            }));
        }
        List<Outcome> outcomes = new ArrayList<>();
        for (Future<Result> start : starts) {
            outcomes.add(start.get(30, TimeUnit.SECONDS).outcome());
        }
        instances.shutdown();
        outcomes.sort(null);
        assertEquals(List.of(Outcome.ALREADY_IN_SERVICE, Outcome.EMPTIED), outcomes);
        assertEquals(Map.of("seasons", 1, "admin_categories", 4, "app_settings", 5, "chat_conversations", 1,
                "gym_activities", 1, "festival_admin_categories", 2), rows());
        assertTrue(marker().startsWith("emptied "), marker());

        // L'empreinte ne dépend pas du type rendu par la base (H2 ou PostgreSQL) pour une même valeur
        assertEquals("true", MigrationData.canonical(Boolean.TRUE));
        assertEquals("12", MigrationData.canonical(12));
        assertEquals("12", MigrationData.canonical(12L));
        assertEquals("12", MigrationData.canonical(new java.math.BigDecimal("12.00")));
        assertEquals("0", MigrationData.canonical(new java.math.BigDecimal("0.00")));
        assertEquals("2026-09-05", MigrationData.canonical(java.sql.Date.valueOf("2026-09-05")));
        assertEquals("2026-09-05", MigrationData.canonical(LocalDate.of(2026, 9, 5)));
        assertEquals("a\nb", MigrationData.canonical("a\r\nb"));
        assertEquals("\u0000", MigrationData.canonical(null));
        assertEquals("", MigrationData.canonical(""));

        // Une valeur autre que « true » ne demande rien
        assertTrue(FirstStart.requested(" TRUE "));
        assertFalse(FirstStart.requested("false"));
        assertFalse(FirstStart.requested(""));
        assertFalse(FirstStart.requested(null));
        assertFalse(FirstStart.requested("oui"));
        assertTrue(output.getAll().contains("ORG_START_EMPTY : valeur « oui » non reconnue"));
    }

    /**
     * Colonnes des tables remplies par les migrations que l'empreinte ne compare pas, avec la raison (Javadoc de
     * {@link MigrationData}). Toute autre colonne est surveillée : la modifier sur une seule ligne suffit au refus.
     * Une colonne ajoutée par une migration doit entrer dans la requête de {@code MigrationData.SEEDS} ou dans cette liste.
     */
    private static final Map<String, String> NOT_COMPARED = Map.of(
            "id", "identifiant : dépend de la base ; les lignes sont désignées par leur contenu",
            "created_at", "instant de la migration",
            "updated_at", "instant de la migration",
            "planning_tasks.category", "remplie par LOWER(…) LIKE (V32) : dépend de la langue de la base PostgreSQL",
            "admin_accounts.category_id", "remplie par LOWER(…) LIKE (V21) : dépend de la langue de la base PostgreSQL",
            "association_events.season_id", "une seule saison : pas d'autre valeur possible (l'année de la saison est comparée)",
            "members.season_id", "une seule saison : pas d'autre valeur possible (l'année de la saison est comparée)",
            "comments.todo_id", "aucune action « À faire » dans une base neuve : pas d'autre valeur possible (colonne comparée)");

    /** Une colonne d'une table remplie par les migrations ; {@code parent} : table désignée par une clé étrangère. */
    private record Column(String table, String name, int type, String parent) {
        String label() {
            return table + "." + name;
        }
    }

    private List<Column> columns(String table) {
        return jdbc.execute((ConnectionCallback<List<Column>>) connection -> {
            Map<String, String> parents = new TreeMap<>();
            Map<String, Integer> types = new TreeMap<>();
            for (String name : List.of(table, table.toUpperCase())) {
                try (ResultSet keys = connection.getMetaData().getImportedKeys(connection.getCatalog(), connection.getSchema(), name)) {
                    while (keys.next()) {
                        parents.put(keys.getString("FKCOLUMN_NAME").toLowerCase(), keys.getString("PKTABLE_NAME").toLowerCase());
                    }
                }
                try (ResultSet found = connection.getMetaData().getColumns(connection.getCatalog(), connection.getSchema(), name, "%")) {
                    while (found.next()) {
                        types.put(found.getString("COLUMN_NAME").toLowerCase(), found.getInt("DATA_TYPE"));
                    }
                }
            }
            return types.entrySet().stream().map(e -> new Column(table, e.getKey(), e.getValue(), parents.get(e.getKey()))).toList();
        });
    }

    /** Requêtes qui donnent une autre valeur à la colonne sur une seule ligne (plusieurs essais pour une clé étrangère). */
    private List<String> changes(Column column) {
        String table = column.table();
        String row = table.equals("app_settings")
                ? " WHERE setting_key = (SELECT MIN(setting_key) FROM app_settings WHERE setting_key <> 'first_start')"
                : " WHERE id = (SELECT MIN(id) FROM " + table + ")";
        String name = column.name();
        if (column.label().equals("comments.task_id")) {
            // Un commentaire porte sur un seul élément : il passe d'une entrée de l'Administratif à une tâche
            return List.of("UPDATE comments SET admin_id = NULL, task_id = (SELECT MIN(id) FROM planning_tasks)" + row);
        }
        if (column.label().equals("association_events.presence_warn_pct")
                || column.label().equals("association_events.presence_alert_pct")) {
            return List.of("UPDATE association_events SET presence_warn_pct = 80, presence_alert_pct = 60" + row);
        }
        if (column.parent() != null) {
            Long current = jdbc.queryForObject("SELECT " + name + " FROM " + table + row, Long.class);
            return jdbc.queryForList("SELECT id FROM " + column.parent() + " WHERE id <> ? ORDER BY id DESC", Long.class,
                    current == null ? -1 : current).stream().map(other -> "UPDATE " + table + " SET " + name + " = " + other + row).toList();
        }
        String value = switch (column.type()) {
            case Types.BOOLEAN, Types.BIT -> "NOT COALESCE(" + name + ", FALSE)";
            case Types.DATE -> "DATE '2001-02-03'";
            case Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE -> "TIMESTAMP '2001-02-03 04:05:06'";
            case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR, Types.CLOB, Types.NVARCHAR -> "COALESCE(" + name + ", '') || 'x'";
            default -> "COALESCE(" + name + ", 0) + 1";
        };
        return List.of("UPDATE " + table + " SET " + name + " = " + value + row);
    }

    /**
     * Applique la première modification possible dans une transaction annulée et rend ce que la vérification en dit ;
     * null : aucune modification n'a pu être faite (contrainte de la base).
     */
    private List<String> obstaclesAfter(List<String> changes) {
        TransactionTemplate transaction = new TransactionTemplate(transactions);
        for (String change : changes) {
            try {
                List<String> obstacles = transaction.execute(status -> {
                    status.setRollbackOnly();
                    return jdbc.update(change) == 1 ? MigrationData.obstacles(jdbc, cipher::decrypt) : null;
                });
                if (obstacles != null) {
                    return obstacles;
                }
            } catch (org.springframework.dao.DataAccessException refused) {
                // contrainte de la base (clé étrangère, unicité) : essai suivant
            }
        }
        return null;
    }

    @Test
    void everyColumnOfTheMigratedDataIsWatchedAndABaseInServiceIsRefusedWithoutReadingItsContent(CapturedOutput output) throws Exception {
        assertEquals(List.of(), MigrationData.obstacles(jdbc, cipher::decrypt));

        // 1. Chaque colonne de chaque table remplie par les migrations : une seule valeur changée sur une seule ligne
        // suffit au refus, sauf les colonnes annoncées comme non comparées (et celles-là seulement)
        List<String> unwatched = new ArrayList<>();
        List<String> wronglyListed = new ArrayList<>();
        List<String> retained = new ArrayList<>();
        int watched = 0;
        for (MigrationData.Seed seed : MigrationData.SEEDS) {
            List<Column> columns = columns(seed.table());
            assertTrue(columns.size() >= 2, seed.table() + " : colonnes lues dans le schéma");
            for (Column column : columns) {
                boolean listed = NOT_COMPARED.containsKey(column.label()) || NOT_COMPARED.containsKey(column.name());
                List<String> obstacles = obstaclesAfter(changes(column));
                if (listed) {
                    if (obstacles != null && !obstacles.isEmpty()) {
                        wronglyListed.add(column.label());
                    }
                } else if (obstacles == null || !obstacles.contains(seed.table() + " : contenu modifié depuis les migrations")
                        || !obstacles.stream().allMatch(obstacle -> obstacle.endsWith(" : contenu modifié depuis les migrations"))) {
                    unwatched.add(column.label() + " → " + obstacles);
                } else {
                    watched++;
                }
            }
            // Une ligne en moins (quand aucune clé étrangère ne retient la ligne) : le nombre ne correspond plus
            String last = seed.table().equals("app_settings") ? " WHERE setting_key = 'members_warn_pct'"
                    : " WHERE id = (SELECT MAX(id) FROM " + seed.table() + ")";
            List<String> fewer = obstaclesAfter(List.of("DELETE FROM " + seed.table() + last));
            if (fewer == null) {
                retained.add(seed.table());
            } else if (!fewer.contains(seed.table() + " : " + (seed.rows() - 1) + " ligne(s) au lieu de " + seed.rows())) {
                unwatched.add(seed.table() + " (une ligne en moins) → " + fewer);
            }
        }
        assertEquals(List.of("seasons", "admin_categories"), retained, "tables dont une ligne ne se supprime pas seule");
        assertEquals(List.of(), unwatched, "colonnes dont la modification passe inaperçue (à comparer dans MigrationData.SEEDS, "
                + "ou à ajouter à NOT_COMPARED avec la raison)");
        assertEquals(List.of(), wronglyListed, "colonnes annoncées comme non comparées mais qui le sont");
        assertTrue(watched >= 60, watched + " colonnes surveillées");
        assertEquals(MIGRATED, rows(), "les essais n'ont rien laissé");
        assertEquals(List.of(), MigrationData.obstacles(jdbc, cipher::decrypt));

        // 2. Base en service : le refus se décide sur des nombres de lignes, sans lire aucun contenu (ni notes, ni mots
        // de passe) — une variable posée par erreur ne charge pas les données de la production en mémoire
        AtomicInteger read = new AtomicInteger();
        java.util.function.UnaryOperator<String> spy = password -> {
            read.incrementAndGet();
            return cipher.decrypt(password);
        };
        assertEquals(List.of(), MigrationData.obstacles(jdbc, spy));
        assertTrue(read.get() > 0, "sur une base neuve, le contenu est lu (mots de passe d'exemple compris)");
        read.set(0);
        jdbc.update("INSERT INTO app_users (username, display_name) VALUES ('marie@asso.example', 'Marie Masson')");
        assertEquals(List.of("des comptes ont déjà ouvert l'application (app_users : 1 ligne(s))"), MigrationData.obstacles(jdbc, spy));
        assertEquals(0, read.get(), "aucun contenu lu sur une base en service");

        // 3. Le schéma examiné n'est pas celui des tables de l'application (PostgreSQL : schéma au nom de l'utilisateur
        // placé devant celui de l'application) : on y voit des tables vides, alors que les suppressions toucheraient les vraies
        Map<String, Integer> inService = rows();
        try (Connection connection = dataSource.getConnection()) {
            boolean h2 = connection.getMetaData().getDatabaseProductName().equals("H2");
            // Schéma de l'application : « public » en production, un schéma par contexte pour les tests sur PostgreSQL
            String schema = connection.getSchema();
            SingleConnectionDataSource single = new SingleConnectionDataSource(connection, true);
            JdbcTemplate elsewhere = new JdbcTemplate(single);
            String searchPath = h2 ? schema : elsewhere.queryForObject("SHOW search_path", String.class);
            elsewhere.execute("CREATE SCHEMA ailleurs");
            try {
                elsewhere.execute("CREATE TABLE ailleurs.brouillon (id INT)");
                elsewhere.execute(h2 ? "SET SCHEMA_SEARCH_PATH ailleurs, " + schema : "SET search_path TO ailleurs, \"" + schema + "\"");
                if (h2) {
                    elsewhere.execute("SET SCHEMA ailleurs");
                }
                assertEquals(List.of("brouillon"), MigrationData.tables(elsewhere), "le schéma examiné ne montre pas les tables de l'application");
                assertEquals(24, elsewhere.queryForObject("SELECT COUNT(*) FROM members", Integer.class), "mais elles restent atteintes");
                forgetMarker();
                Result result = new FirstStart(elsewhere, new DataSourceTransactionManager(single), cipher, "true").run(true);
                assertEquals(Outcome.REFUSED, result.outcome());
                // La première table attendue, par ordre alphabétique, est nommée
                assertEquals("le schéma examiné n'est pas celui de l'application : " + MigrationData.expectedTables().size()
                        + " table(s) introuvable(s), dont " + MigrationData.expectedTables().iterator().next(), result.detail());
            } finally {
                if (h2) {
                    elsewhere.execute("SET SCHEMA " + schema);
                }
                elsewhere.execute(h2 ? "SET SCHEMA_SEARCH_PATH " + schema : "SET search_path TO " + searchPath);
                elsewhere.execute("DROP SCHEMA ailleurs CASCADE");
            }
        }
        assertEquals(inService, rows(), "rien n'est supprimé");
        assertTrue(marker().startsWith("refused "), marker());
        jdbc.update("DELETE FROM app_users");

        // Toute table qui dépend d'une table vidée (clé étrangère, directement ou non : ses lignes partiraient avec elle
        // ou bloqueraient la suppression) fait partie des tables exigées dans le schéma examiné, donc vérifiées vides
        Map<String, List<String>> parents = new TreeMap<>();
        for (String table : MigrationData.tables(jdbc)) {
            parents.put(table, columns(table).stream().map(Column::parent).filter(java.util.Objects::nonNull).distinct().toList());
        }
        java.util.Set<String> dependents = new java.util.TreeSet<>(MigrationData.sampleTables());
        for (boolean grown = true; grown; ) {
            grown = false;
            for (Map.Entry<String, List<String>> entry : parents.entrySet()) {
                grown |= entry.getValue().stream().anyMatch(dependents::contains) && dependents.add(entry.getKey());
            }
        }
        assertTrue(dependents.containsAll(List.of("adherents", "todo_items", "photos", "gym_payments", "poll_votes")), dependents.toString());
        dependents.removeAll(MigrationData.expectedTables());
        assertEquals(java.util.Set.of(), dependents, "tables liées aux données d'exemple mais absentes de MigrationData.expectedTables "
                + "(à ajouter à la sauvegarde ou à cette liste)");

        // 4. Base d'une version antérieure qui a reçu l'import d'une sauvegarde (pas de marqueur : la sauvegarde ne
        // l'exporte pas) : l'import est dans l'Historique, rien n'est supprimé
        String exported = mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        jdbc.update("DELETE FROM member_attendances");
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(exported))
                .andExpect(status().isOk());
        forgetMarker();
        Map<String, Integer> imported = rows();
        assertEquals(MIGRATED.get("member_attendances"), imported.get("member_attendances"));
        Result afterImport = firstStart.run(true);
        assertEquals(Outcome.REFUSED, afterImport.outcome());
        assertTrue(afterImport.detail().startsWith("l'Historique n'est pas vide (change_log : 1 ligne(s))"), afterImport.detail());
        imported.merge("app_settings", 1, Integer::sum);
        assertEquals(imported, rows(), "rien n'est supprimé après un import");

        // 5. Sans la variable, une base injoignable ou une erreur ici ne bloque jamais le démarrage (base en service) ;
        // avec la variable, le démarrage s'arrête plutôt que de montrer les données d'exemple
        DataSource unreachable = new AbstractDataSource() {
            @Override
            public Connection getConnection() throws SQLException {
                throw new SQLException("base injoignable");
            }

            @Override
            public Connection getConnection(String username, String password) throws SQLException {
                return getConnection();
            }
        };
        new FirstStart(new JdbcTemplate(unreachable), new DataSourceTransactionManager(unreachable), cipher, "false").afterSingletonsInstantiated();
        assertTrue(output.getAll().contains("Marqueur « base déjà mise en service » non enregistré (nouvel essai au prochain démarrage)"));
        FirstStart requested = new FirstStart(new JdbcTemplate(unreachable), new DataSourceTransactionManager(unreachable), cipher, "true");
        assertThrows(IllegalStateException.class, requested::afterSingletonsInstantiated);
        assertEquals(imported, rows());
    }
}
