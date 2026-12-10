package asso.gestion.festival;

import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Stock de la fête ({@code /api/festival/stocks}) : mêmes possibilités et mêmes droits que le stock général
 * ({@code /api/stocks}) — ajout, modification, ajustement, ordre et catégories par les membres ; suppression et export
 * par le bureau —, sur ses propres tables ({@code festival_stock_items}, {@code festival_stock_categories}).
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class FestivalStockTests {
    private static final String STOCKS = "/api/festival/stocks";
    private static final String CATEGORIES = STOCKS + "/categories";
    private final RequestPostProcessor member = user("membre").roles("MEMBRE");
    private final RequestPostProcessor bureau = user("bureau").roles("MEMBRE", "BUREAU");
    private final RequestPostProcessor admin = user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void membersManageArticlesWhileDeletionAndExportStayWithTheBureau() throws Exception {
        enable();
        long tables = read(send(post(STOCKS), member, "{\"name\":\"Tables pliantes\",\"category\":\"Mobilier\",\"quantity\":10}"))
                .get("id").longValue();
        long cups = read(send(post(STOCKS), member, "{\"name\":\"Gobelets\",\"category\":\"Buvette\",\"quantity\":300,\"minQuantity\":100}"))
                .get("id").longValue();
        send(put(STOCKS + "/{id}", tables), member, "{\"name\":\"Tables pliantes 180 cm\",\"location\":\"Garage\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Tables pliantes 180 cm"))
                .andExpect(jsonPath("$.location").value("Garage")).andExpect(jsonPath("$.quantity").value(10));
        // Ajustement rapide (− / +) : la même route, avec la seule quantité
        send(put(STOCKS + "/{id}", cups), member, "{\"quantity\":80}").andExpect(status().isOk())
                .andExpect(jsonPath("$.quantity").value(80)).andExpect(jsonPath("$.lowStock").value(true));

        // Ordre choisi en glissant : une seule action de l'Historique
        send(put(STOCKS + "/order"), member, "{\"ids\":[" + cups + "," + tables + "]}").andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(cups)).andExpect(jsonPath("$[1].id").value(tables));
        assertEquals(List.of(cups, tables), festivalIds());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE label = 'Stock de la fête : nouvel ordre de la liste'",
                Integer.class));
        send(put(STOCKS + "/order"), member, "{\"ids\":[]}").andExpect(status().isBadRequest());
        mvc.perform(get("/api/stocks").with(member)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", not(hasItem("Gobelets"))));

        // Suppression et export : bureau seulement
        mvc.perform(delete(STOCKS + "/{id}", tables).with(member).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get(STOCKS + "/export").with(member)).andExpect(status().isForbidden());
        var response = mvc.perform(get(STOCKS + "/export").with(bureau)).andExpect(status().isOk()).andReturn().getResponse();
        assertTrue(response.getHeader("Content-Disposition").matches("attachment; filename=\"stock-fete-\\d{4}-\\d{2}-\\d{2}\\.xlsx\""));
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(response.getContentAsByteArray()))) {
            Sheet sheet = workbook.getSheet("Stock de la fête");
            assertEquals("Catégorie", sheet.getRow(0).getCell(0).getStringCellValue());
            assertEquals(2, sheet.getLastRowNum(), "les deux articles de la fête, et eux seuls");
            assertEquals("Gobelets", sheet.getRow(1).getCell(2).getStringCellValue());
            assertEquals("Oui", sheet.getRow(1).getCell(6).getStringCellValue());
            assertEquals("Tables pliantes 180 cm", sheet.getRow(2).getCell(2).getStringCellValue());
        }
        mvc.perform(delete(STOCKS + "/{id}", tables).with(bureau).with(csrf())).andExpect(status().isNoContent());
        assertEquals(List.of(cups), festivalIds());

        // Un article du stock général n'existe pas sur la route de la fête, et inversement
        long general = jdbc.queryForObject("SELECT MAX(id) FROM stock_items", Long.class);
        assertFalse(festivalIds().contains(general));
        send(put(STOCKS + "/{id}", general), bureau, "{\"quantity\":1}").andExpect(status().isNotFound());
        mvc.perform(delete(STOCKS + "/{id}", general).with(bureau).with(csrf())).andExpect(status().isNotFound());
        jdbc.update("INSERT INTO festival_stock_items (id, name, category) VALUES (900001, 'Guirlandes', 'Décoration')");
        send(put("/api/stocks/{id}", 900001), bureau, "{\"quantity\":1}").andExpect(status().isNotFound());
        mvc.perform(delete("/api/stocks/{id}", 900001).with(bureau).with(csrf())).andExpect(status().isNotFound());

        // Un membre annule son propre ajout (bouton « Annuler »), comme dans le stock général
        long chairs = read(send(post(STOCKS), member, "{\"name\":\"Chaises\",\"category\":\"Mobilier\"}")).get("id").longValue();
        JsonNode last = read(mvc.perform(get("/api/my-changes/last").with(member)));
        assertEquals("Stock de la fête : ajout de « Chaises »", last.get("label").stringValue());
        send(post("/api/my-changes/{id}/undo", last.get("id").longValue()), member, "").andExpect(status().isOk());
        assertFalse(festivalIds().contains(chairs));
    }

    @Test
    void categoriesBelongToTheFestivalStockAndTheSpaceCanBeHidden() throws Exception {
        enable();
        assertEquals(List.of(), names(read(mvc.perform(get(CATEGORIES).with(member)))));
        send(post(STOCKS), member, "{\"name\":\"Fûts\",\"category\":\"Buvette\"}").andExpect(status().isOk());
        send(post("/api/stocks"), member, "{\"name\":\"Pichets\",\"category\":\"Buvette\"}").andExpect(status().isOk());

        assertEquals(List.of("Buvette", "Scène"), names(read(send(post(CATEGORIES), member, "{\"name\":\" Scène \"}"))));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM member_activity WHERE username = 'membre' AND kind = 'FESTIVAL_STOCK_CATEGORY'",
                Integer.class), "limite par membre, comme les catégories du stock général");
        send(post(CATEGORIES), member, "{\"name\":\"scène\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Cette catégorie existe déjà"));
        send(post("/api/stocks/categories"), member, "{\"name\":\"Rangement du local\"}").andExpect(status().isOk());
        mvc.perform(get("/api/stocks/categories").with(member)).andExpect(status().isOk())
                .andExpect(jsonPath("$", not(hasItem("Scène"))));
        assertFalse(names(read(mvc.perform(get(CATEGORIES).with(member)))).contains("Rangement du local"));

        assertEquals(List.of("Scène", "Buvette"),
                names(read(send(put(CATEGORIES + "/order"), member, "{\"names\":[\"Scène\",\"Buvette\"]}"))));
        assertEquals(List.of("Scène", "Bar"),
                names(read(send(put(CATEGORIES + "/rename"), member, "{\"from\":\"Buvette\",\"to\":\"Bar\"}"))));
        assertEquals("Bar", jdbc.queryForObject("SELECT category FROM festival_stock_items WHERE name = 'Fûts'", String.class));
        assertEquals("Buvette", jdbc.queryForObject("SELECT category FROM stock_items WHERE name = 'Pichets'", String.class));
        assertTrue(names(read(mvc.perform(get("/api/stocks/categories").with(member)))).contains("Buvette"));

        mvc.perform(delete(CATEGORIES).param("name", "Scène").with(member).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete(CATEGORIES).param("name", "Bar").with(bureau).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(delete(CATEGORIES).param("name", "Scène").with(bureau).with(csrf())).andExpect(status().isNoContent());
        assertEquals(List.of("Bar"), names(read(mvc.perform(get(CATEGORIES).with(member)))));

        // Espace désactivé : la fête n'existe plus, pour le bureau comme pour les membres
        send(put("/api/settings"), admin, "{\"festivalEnabled\":false}").andExpect(status().isOk());
        mvc.perform(get(CATEGORIES).with(member)).andExpect(status().isNotFound());
        send(post(STOCKS), member, "{\"name\":\"Nappes\"}").andExpect(status().isNotFound());
        send(post(CATEGORIES), member, "{\"name\":\"Nappes\"}").andExpect(status().isNotFound());
        send(put(STOCKS + "/order"), member, "{\"ids\":[1]}").andExpect(status().isNotFound());
        mvc.perform(get(STOCKS + "/export").with(bureau)).andExpect(status().isNotFound());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM festival_stock_items", Integer.class));
    }

    private List<Long> festivalIds() throws Exception {
        List<Long> ids = new ArrayList<>();
        read(mvc.perform(get(STOCKS).with(member))).forEach(item -> ids.add(item.get("id").longValue()));
        return ids;
    }

    private static List<String> names(JsonNode array) {
        List<String> names = new ArrayList<>();
        array.forEach(n -> names.add(n.stringValue()));
        return names;
    }

    private void enable() throws Exception {
        send(put("/api/settings"), admin, "{\"festivalEnabled\":true}").andExpect(status().isOk());
    }

    private ResultActions send(MockHttpServletRequestBuilder request, RequestPostProcessor who, String body) throws Exception {
        return mvc.perform(request.with(who).with(csrf()).contentType(APPLICATION_JSON).content(body));
    }

    private JsonNode read(ResultActions actions) throws Exception {
        return json.readTree(actions.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }
}
