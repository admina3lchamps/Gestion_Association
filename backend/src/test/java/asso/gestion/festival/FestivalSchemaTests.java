package asso.gestion.festival;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Schéma de la fête complété par V62 : catégories, fiches administratives complètes, associations et rôles. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class FestivalSchemaTests {
    private static final List<String> NEW_TABLES = List.of("festival_stock_categories", "festival_admin_categories",
            "festival_references");
    private final RequestPostProcessor admin = user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void theMigrationCreatesTheOriginalCategoriesAndGuardsTheReferences() {
        assertEquals(List.of("Contacts", "Administratif"), adminCategories());
        assertEquals(0, count("festival_stock_categories"));
        assertEquals(0, count("festival_references"));

        jdbc.update("INSERT INTO festival_stock_categories (name, display_order) VALUES ('Buvette', 1)");
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO festival_stock_categories (name, display_order) VALUES ('Buvette', 2)"));

        jdbc.update("INSERT INTO festival_references (kind, name) VALUES ('organizations', 'Comité exemple')");
        jdbc.update("INSERT INTO festival_references (kind, name) VALUES ('roles', 'Comité exemple')");
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO festival_references (kind, name) VALUES ('autre', 'Accueil')"));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO festival_references (kind, name) VALUES ('roles', 'Comité exemple')"));
        assertEquals(2, count("festival_references"));

        // Colonnes facultatives : une fiche d'avant V62 reste valable, une fiche complète cite une catégorie existante
        jdbc.update("INSERT INTO festival_admin_entries (name) VALUES ('Fiche ancienne')");
        long category = categoryId("Contacts");
        jdbc.update("""
                INSERT INTO festival_admin_entries (name, email, phone, website, identifier, password, administrator,
                    owner_username, owner_name, updated_at, category_id, display_order)
                VALUES ('Fiche complète', 'contact@association.example', '01 23 45 67 89', 'https://association.example',
                    'identifiant', 'secret', 'Bureau', 'membre@association.example', 'Membre Exemple', CURRENT_TIMESTAMP, ?, 3)
                """, category);
        assertNull(jdbc.queryForObject("SELECT category_id FROM festival_admin_entries WHERE name = 'Fiche ancienne'", Long.class));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO festival_admin_entries (name, category_id) VALUES ('Sans catégorie', ?)", category + 1000));
    }

    @Test
    void theBackupCarriesTheNewTablesAndAnOlderFileGetsTheOriginalCategories() throws Exception {
        jdbc.update("INSERT INTO festival_stock_categories (name, display_order) VALUES ('Buvette', 1)");
        jdbc.update("INSERT INTO festival_references (kind, name) VALUES ('organizations', 'Comité exemple')");
        jdbc.update("INSERT INTO festival_references (kind, name) VALUES ('roles', 'Accueil')");
        jdbc.update("INSERT INTO festival_admin_entries (name, email, category_id, display_order) VALUES (?, ?, ?, 1)",
                "Mairie exemple", "mairie@association.example", categoryId("Administratif"));
        jdbc.update("UPDATE festival_admin_categories SET name = 'Partenaires' WHERE name = 'Contacts'");

        String exported = mvc.perform(post("/api/backup/export").with(admin).with(csrf())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode tables = json.readTree(exported).get("tables");
        assertEquals(List.of(1, 2, 2), NEW_TABLES.stream().map(table -> tables.get(table).size()).toList());

        // Fichier d'aujourd'hui : tout revient tel quel
        jdbc.update("DELETE FROM festival_admin_entries");
        NEW_TABLES.forEach(table -> jdbc.update("DELETE FROM " + table));
        importFile(exported);
        assertEquals(List.of("Partenaires", "Administratif"), adminCategories());
        assertEquals(List.of(1, 2, 2), NEW_TABLES.stream().map(this::count).toList());
        Map<String, Object> entry = jdbc.queryForMap("SELECT email, category_id FROM festival_admin_entries");
        assertEquals("mairie@association.example", entry.get("email"));
        assertEquals(categoryId("Administratif"), ((Number) entry.get("category_id")).longValue());

        // Fichier d'avant V62 (ni ces tables, ni ces colonnes) : catégories d'origine, aucune référence
        JsonNode older = json.readTree(exported);
        NEW_TABLES.forEach(((ObjectNode) older.get("tables"))::remove);
        older.get("tables").get("festival_admin_entries").forEach(row -> ((ObjectNode) row).remove(List.of("email",
                "phone", "website", "identifier", "password", "administrator", "owner_username", "owner_name", "updated_at",
                "category_id", "display_order")));
        importFile(json.writeValueAsString(older));
        assertEquals(List.of("Contacts", "Administratif"), adminCategories());
        assertEquals(List.of(0, 2, 0), NEW_TABLES.stream().map(this::count).toList());
        assertEquals(1, count("festival_admin_entries"));
        assertNull(jdbc.queryForObject("SELECT category_id FROM festival_admin_entries", Long.class));
    }

    private void importFile(String file) throws Exception {
        mvc.perform(post("/api/backup/import").with(admin).with(csrf()).contentType(APPLICATION_JSON).content(file))
                .andExpect(status().isOk());
    }

    private List<String> adminCategories() {
        return jdbc.queryForList("SELECT name FROM festival_admin_categories ORDER BY display_order, id", String.class);
    }

    private long categoryId(String name) {
        return jdbc.queryForObject("SELECT id FROM festival_admin_categories WHERE name = ?", Long.class, name);
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}
