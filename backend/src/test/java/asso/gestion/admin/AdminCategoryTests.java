package asso.gestion.admin;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Catégories (sous-onglets) de l'onglet « Administratif » : migration V21, droits, changement de catégorie, sauvegarde. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AdminCategoryTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor marie() {
        return user("marie").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    @Test
    void migrationSeedsCategoriesAndClassifiesExistingEntries() throws Exception {
        JsonNode categories = categories(marie());
        assertEquals(List.of("Contacts", "Administratif", "IT", "Gestion association"), names(categories));
        int total = 0;
        for (JsonNode c : categories) {
            total += c.get("entryCount").asInt();
        }
        assertEquals(18, total, "chaque entrée est dans une catégorie");

        JsonNode entries = dashboard(marie()).get("adminAccounts");
        assertEquals("Gestion association", entry(entries, "Banque en ligne").get("categoryName").asText());
        assertEquals("Gestion association", entry(entries, "Assurance").get("categoryName").asText());
        assertEquals("Gestion association", entry(entries, "Fédération (correspondante)").get("categoryName").asText(),
                "ancien contact classé d'après son nom");
        assertEquals("IT", entry(entries, "Microsoft 365").get("categoryName").asText());
        assertEquals("IT", entry(entries, "Site internet").get("categoryName").asText());
        assertEquals("Administratif", entry(entries, "Préfecture (déclarations)").get("categoryName").asText());
        assertEquals("Administratif", entry(entries, "Billetterie en ligne").get("categoryName").asText(), "aucune règle : par défaut");
        assertEquals("Contacts", entry(entries, "Animatrice Gym").get("categoryName").asText());
        assertEquals("Contacts", entry(entries, "Assureur").get("categoryName").asText());
    }

    @Test
    void entriesGetACategoryAndEditorsCanChangeIt() throws Exception {
        long it = idOf(categories(marie()), "IT");
        long contacts = idOf(categories(marie()), "Contacts");
        long administratif = idOf(categories(marie()), "Administratif");

        // Création sans catégorie : « Administratif » ; avec catégorie : celle choisie
        mvc.perform(post("/api/admin-accounts").with(marie()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Sans catégorie"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categoryId").value(administratif));
        long id = json.readTree(mvc.perform(post("/api/admin-accounts").with(marie()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Box internet", "categoryId", it))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categoryName").value("IT"))
                .andReturn().getResponse().getContentAsString()).get("id").asLong();

        // Le propriétaire peut changer la catégorie de son entrée ; catégorie inconnue refusée
        mvc.perform(put("/api/admin-accounts/" + id).with(marie()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Box internet", "categoryId", contacts))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categoryId").value(contacts));
        mvc.perform(put("/api/admin-accounts/" + id).with(marie()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Box internet", "categoryId", 9999))))
                .andExpect(status().isBadRequest());

        // Le bureau change la catégorie d'une entrée reprise du classeur ; sans categoryId, elle est conservée
        long assurance = entry(dashboard(bureau()).get("adminAccounts"), "Assurance").get("id").asLong();
        mvc.perform(put("/api/admin-accounts/" + assurance).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Assurance", "categoryId", contacts))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categoryName").value("Contacts"));
        mvc.perform(put("/api/admin-accounts/" + assurance).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Assurance"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categoryName").value("Contacts"));
        // Enregistré dans l'historique
        assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM change_log_row WHERE table_name = 'admin_accounts' AND row_id = ?",
                Integer.class, assurance) > 0);
    }

    @Test
    void onlyBureauManagesCategoriesAndNonEmptyOnesCannotBeDeleted() throws Exception {
        String body = json.writeValueAsString(Map.of("name", "Fournisseurs"));
        mvc.perform(post("/api/admin-categories").with(marie()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isForbidden());
        mvc.perform(put("/api/admin-categories/1").with(marie()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isForbidden());
        mvc.perform(delete("/api/admin-categories/1").with(marie()).with(csrf())).andExpect(status().isForbidden());

        // Ajout (en dernier), nom en double refusé
        long id = json.readTree(mvc.perform(post("/api/admin-categories").with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayOrder").value(5))
                .andReturn().getResponse().getContentAsString()).get("id").asLong();
        mvc.perform(post("/api/admin-categories").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("name", "fournisseurs")))).andExpect(status().isBadRequest());

        // Renommage puis déplacement en première position
        mvc.perform(put("/api/admin-categories/" + id).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Prestataires"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Prestataires"));
        mvc.perform(put("/api/admin-categories/" + id).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayOrder\":1}"))
                .andExpect(status().isOk());
        assertEquals(List.of("Prestataires", "Contacts", "Administratif", "IT", "Gestion association"),
                names(categories(marie())));

        // Suppression d'une catégorie non vide refusée (message), d'une catégorie vide acceptée
        long gestion = idOf(categories(marie()), "Gestion association");
        mvc.perform(delete("/api/admin-categories/" + gestion).with(bureau()).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("contient")));
        mvc.perform(delete("/api/admin-categories/" + id).with(bureau()).with(csrf())).andExpect(status().isNoContent());
        assertEquals(4, categories(marie()).size());
        assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE LOWER(label) LIKE '%catégorie administrative%'",
                Integer.class) >= 4);
    }

    @Test
    void backupIncludesCategoriesAndOldBackupsGetDefaults() throws Exception {
        long it = idOf(categories(marie()), "IT");
        mvc.perform(put("/api/admin-categories/" + it).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("name", "Informatique")))).andExpect(status().isOk());

        ObjectNode file = (ObjectNode) json.readTree(mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        ArrayNode rows = (ArrayNode) file.get("tables").get("admin_categories");
        assertEquals(4, rows.size());
        assertTrue(rows.toString().contains("Informatique"));
        assertTrue(file.get("tables").get("admin_accounts").get(0).has("category_id"));

        // Aller-retour : catégories et classement conservés
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(file.toString())).andExpect(status().isOk());
        assertEquals("Informatique", entry(dashboard(marie()).get("adminAccounts"), "Microsoft 365").get("categoryName").asText());

        // Ancienne sauvegarde (sans catégories) : catégories par défaut, entrées dans « Administratif »
        ((ObjectNode) file.get("tables")).remove("admin_categories");
        for (JsonNode a : file.get("tables").get("admin_accounts")) {
            ((ObjectNode) a).remove("category_id");
        }
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(file.toString())).andExpect(status().isOk());
        assertEquals(List.of("Contacts", "Administratif", "IT", "Gestion association"), names(categories(marie())));
        assertEquals("Administratif", entry(dashboard(marie()).get("adminAccounts"), "Microsoft 365").get("categoryName").asText());
    }

    /** Glisser-déposer de la fenêtre « Catégories » : tout l'ordre en une seule écriture, donc une seule action de l'Historique. */
    @Test
    void theBureauOrdersCategoriesInOneAction() throws Exception {
        JsonNode before = categories(bureau());
        long contacts = idOf(before, "Contacts");
        long gestion = idOf(before, "Gestion association");
        String label = "Nouvel ordre des catégories administratives";

        // Un simple membre ne range pas ; sans connexion non plus
        order(marie(), "{\"ids\":[" + gestion + "," + contacts + "]}").andExpect(status().isForbidden());
        mvc.perform(put("/api/admin-categories/order").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"ids\":[" + gestion + "]}")).andExpect(status().isUnauthorized());
        assertEquals(List.of("Contacts", "Administratif", "IT", "Gestion association"), names(categories(marie())));

        // Le bureau : les catégories citées d'abord, dans l'ordre donné ; les autres suivent ; un identifiant inconnu est ignoré
        JsonNode answer = json.readTree(order(bureau(), "{\"ids\":[" + gestion + ",999999," + contacts + "]}")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        List<String> wanted = List.of("Gestion association", "Contacts", "Administratif", "IT");
        assertEquals(wanted, names(answer), "la réponse rend les catégories dans le nouvel ordre");
        assertEquals(wanted, names(categories(marie())));
        assertEquals(List.of(1, 2, 3, 4), jdbc.queryForList("SELECT display_order FROM admin_categories ORDER BY display_order", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE label = ?", Integer.class, label));

        // Charges refusées : rien n'est écrit
        order(bureau(), "{}").andExpect(status().isBadRequest());
        order(bureau(), "{\"ids\":[]}").andExpect(status().isBadRequest());
        order(bureau(), "{\"ids\":[" + contacts + "," + contacts + "]}").andExpect(status().isBadRequest());
        order(bureau(), "{\"ids\":[" + contacts + ",null]}").andExpect(status().isBadRequest());
        assertEquals(wanted, names(categories(marie())));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE label = ?", Integer.class, label));
    }

    private org.springframework.test.web.servlet.ResultActions order(RequestPostProcessor who, String body) throws Exception {
        return mvc.perform(put("/api/admin-categories/order").with(who).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private JsonNode categories(RequestPostProcessor who) throws Exception {
        return json.readTree(mvc.perform(get("/api/admin-categories").with(who)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode dashboard(RequestPostProcessor who) throws Exception {
        return json.readTree(mvc.perform(get("/api/dashboard").with(who)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private static List<String> names(JsonNode categories) {
        List<String> names = new ArrayList<>();
        categories.forEach(c -> names.add(c.get("name").asText()));
        return names;
    }

    private static long idOf(JsonNode categories, String name) {
        for (JsonNode c : categories) {
            if (c.get("name").asText().equals(name)) return c.get("id").asLong();
        }
        throw new AssertionError(name + " absente");
    }

    private static JsonNode entry(JsonNode entries, String name) {
        for (JsonNode a : entries) {
            if (a.get("name").asText().equals(name)) return a;
        }
        throw new AssertionError(name + " absent");
    }
}
