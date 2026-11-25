package asso.gestion.history;

import asso.gestion.CleanDatabaseTestConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

import java.sql.Timestamp;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Historique : seules les 100 dernières modifications de chaque personne sont conservées. */
@SpringBootTest
@ActiveProfiles("test")
@Import(CleanDatabaseTestConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class HistoryPruneTests {

    @Autowired private JdbcTemplate jdbc;
    @Autowired private ChangeLogService changeLog;

    private long add(String username, String label, Long revertOf, int daysAgo) {
        jdbc.update("INSERT INTO change_log (created_at, username, display_name, label, revert_of_id) VALUES (?, ?, ?, ?, ?)",
                Timestamp.valueOf(LocalDateTime.now().minusDays(daysAgo)), username, username, label, revertOf);
        long id = jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class);
        jdbc.update("INSERT INTO change_log_row (change_id, table_name, row_id, before_json, after_json) VALUES (?, 'seasons', 1, NULL, NULL)", id);
        return id;
    }

    @Test
    void oldChangesBeyondTheLast100AreRemovedButRecentOnesAreKept() {
        // Marie : 105 modifications de plus de trente jours, puis une annulation récente de la première
        long first = add("marie", "Modification 0", null, 40);
        for (int i = 1; i < 105; i++) {
            add("marie", "Modification " + i, null, 40);
        }
        long undo = add("marie", "Annulation : Modification 0", first, 0);
        jdbc.update("UPDATE change_log SET reverted_by_id = ? WHERE id = ?", undo, first);
        for (int i = 0; i < 5; i++) {
            add("justine", "Modification de Justine " + i, null, 40);
        }
        // Zoé : une suppression récente suivie de 120 petites écritures — elle ne peut pas effacer sa trace
        long deletion = add("zoe", "Suppression de la tâche", null, 0);
        for (int i = 0; i < 120; i++) {
            add("zoe", "Stock " + i, null, 0);
        }
        // Léa : volume borné même pour des modifications récentes
        for (int i = 0; i < ChangeLogService.HARD_MAX_ENTRIES_PER_USER + 5; i++) {
            add("lea", "Écriture " + i, null, 0);
        }

        changeLog.pruneAll();

        assertEquals(100, jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE username = 'marie'", Integer.class));
        assertEquals(5, jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE username = 'justine'", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE label IN ('Modification 0', 'Modification 5')", Integer.class));
        assertNull(jdbc.queryForObject("SELECT revert_of_id FROM change_log WHERE id = ?", Long.class, undo));
        assertEquals(121, jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE username = 'zoe'", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE id = ?", Integer.class, deletion));
        assertEquals(ChangeLogService.HARD_MAX_ENTRIES_PER_USER,
                jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE username = 'lea'", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE label = 'Écriture 0'", Integer.class));
    }
}
