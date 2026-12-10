package asso.gestion.festival;

import asso.gestion.crypto.PasswordCipher;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
 * Administratif de la fête : mêmes droits que l'Administratif général (création par les membres, modification par le
 * propriétaire, le bureau et les administrateurs, suppression par le bureau, propriétaire changé par les
 * administrateurs, mot de passe réservé au bureau), sur ses propres tables.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class FestivalAdminTests {
    private static final String ENTRIES = "/api/festival/administrative";
    private static final String CATEGORIES = ENTRIES + "/categories";
    private final RequestPostProcessor marie = user("marie").roles("MEMBRE");
    private final RequestPostProcessor justine = user("justine").roles("MEMBRE");
    private final RequestPostProcessor bureau = user("bureau").roles("MEMBRE", "BUREAU");
    private final RequestPostProcessor admin = user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PasswordCipher cipher;

    @Test
    void membersCreateAndEditTheirEntriesWithPasswordsReservedToTheBureau() throws Exception {
        enable();
        long contacts = categoryId("Contacts");
        JsonNode created = read(send(post(ENTRIES), marie, body(Map.of("name", "Mairie", "contactPerson", "Secrétariat",
                "email", "mairie@association.example", "password", "secret", "comment", "Dossier à déposer",
                "categoryId", contacts))));
        long id = created.get("id").longValue();
        assertEquals("marie", created.get("ownerUsername").stringValue());
        assertTrue(created.get("editable").booleanValue());
        assertTrue(created.get("password").isNull());
        assertEquals("Secrétariat", created.get("contactPerson").stringValue());
        assertEquals("Dossier à déposer", created.get("comment").stringValue());
        assertEquals(contacts, created.get("categoryId").longValue());
        assertEquals("Contacts", created.get("categoryName").stringValue());
        // Mot de passe d'un membre ignoré ; interlocuteur et commentaire chiffrés
        assertNull(stored(id, "password"));
        assertTrue(stored(id, "contact_enc").startsWith("enc:v1:"));
        assertTrue(stored(id, "notes_enc").startsWith("enc:v1:"));

        send(put(ENTRIES + "/{id}", id), marie, body(Map.of("name", "Mairie", "phone", "01 02 03 04 05",
                "password", "pirate", "comment", "Dossier déposé")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.phone").value("01 02 03 04 05"))
                .andExpect(jsonPath("$.categoryId").value(contacts));
        assertNull(stored(id, "password"));

        // Fiche d'une autre personne : refusée, rien ne change
        send(put(ENTRIES + "/{id}", id), justine, body(Map.of("name", "Piraté", "phone", "00")))
                .andExpect(status().isForbidden());
        assertEquals("Mairie", stored(id, "name"));
        assertEquals("01 02 03 04 05", stored(id, "phone"));

        // Le bureau renseigne le mot de passe : chiffré en base, rendu au bureau seulement
        send(put(ENTRIES + "/{id}", id), bureau, body(Map.of("name", "Mairie", "password", "Secret-1",
                "comment", "Dossier déposé")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.password").value("Secret-1"));
        String password = stored(id, "password");
        assertTrue(password.startsWith("enc:v1:"), password);
        assertEquals("Secret-1", cipher.decrypt(password));
        send(put(ENTRIES + "/{id}", id), bureau, body(Map.of("name", "Mairie", "password", "Secret-1")))
                .andExpect(status().isOk());
        assertEquals(password, stored(id, "password"), "mot de passe inchangé : pas de modification fantôme");
        send(put(ENTRIES + "/{id}", id), marie, body(Map.of("name", "Mairie", "comment", "Signé")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.password").doesNotExist());
        assertEquals(password, stored(id, "password"), "un membre n'efface pas le mot de passe");
        send(put(ENTRIES + "/{id}", id), bureau, body(Map.of("name", "Mairie", "password", "x".repeat(201))))
                .andExpect(status().isBadRequest());

        JsonNode forMarie = list(marie).get(0);
        assertTrue(forMarie.get("password").isNull());
        assertTrue(forMarie.get("editable").booleanValue());
        assertFalse(list(justine).get(0).get("editable").booleanValue());
        assertEquals("Secret-1", list(bureau).get(0).get("password").stringValue());
        assertEquals("Signé", list(bureau).get(0).get("comment").stringValue());

        // Propriétaire : administrateurs uniquement
        String owner = "{\"username\":\"justine\",\"displayName\":\"Justine Exemple\"}";
        send(put(ENTRIES + "/{id}/owner", id), marie, owner).andExpect(status().isForbidden());
        send(put(ENTRIES + "/{id}/owner", id), bureau, owner).andExpect(status().isForbidden());
        mvc.perform(get(ENTRIES + "/owners").with(bureau)).andExpect(status().isForbidden());
        send(put(ENTRIES + "/{id}/owner", id), admin, owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.ownerName").value("Justine Exemple"));
        assertTrue(read(mvc.perform(get(ENTRIES + "/owners").with(admin))).toString().contains("Justine Exemple"));

        // Verrou d'édition : droit de la fiche ; une écriture sur la fiche verrouillée par une autre personne → 409
        mvc.perform(put("/api/locks/festival_admin/{id}", id).with(marie).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(put("/api/locks/festival_admin/{id}", id).with(justine).with(csrf())).andExpect(status().isOk());
        send(put(ENTRIES + "/{id}", id), bureau, body(Map.of("name", "Mairie annexe"))).andExpect(status().isConflict());
        mvc.perform(delete(ENTRIES + "/{id}", id).with(bureau).with(csrf())).andExpect(status().isConflict());
        assertEquals("Mairie", stored(id, "name"));
        send(put(ENTRIES + "/{id}", id), justine, body(Map.of("name", "Mairie annexe"))).andExpect(status().isOk());
        mvc.perform(delete("/api/locks/festival_admin/{id}", id).with(justine).with(csrf())).andExpect(status().isNoContent());
        send(put(ENTRIES + "/{id}", id), marie, body(Map.of("name", "Mairie"))).andExpect(status().isForbidden());

        // Suppression : bureau uniquement
        mvc.perform(delete(ENTRIES + "/{id}", id).with(justine).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete(ENTRIES + "/{id}", id).with(bureau).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(delete(ENTRIES + "/{id}", id).with(bureau).with(csrf())).andExpect(status().isNotFound());
        assertEquals(0, list(bureau).size());
    }

    @Test
    void categoriesAndEntriesStaySeparateFromTheGeneralAdministrative() throws Exception {
        mvc.perform(get(ENTRIES).with(bureau)).andExpect(status().isNotFound());
        mvc.perform(get(CATEGORIES).with(bureau)).andExpect(status().isNotFound());
        enable();
        JsonNode categories = read(mvc.perform(get(CATEGORIES).with(marie)));
        assertEquals(List.of("Contacts", "Administratif"), names(categories));

        send(post(CATEGORIES), marie, "{\"name\":\"Sécurité\"}").andExpect(status().isForbidden());
        long security = read(send(post(CATEGORIES), bureau, "{\"name\":\"Sécurité\"}")).get("id").longValue();
        mvc.perform(get("/api/admin-categories").with(bureau)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", not(hasItem("Sécurité"))));
        send(put(CATEGORIES + "/{id}", security), marie, "{\"name\":\"Secours\"}").andExpect(status().isForbidden());
        send(put(CATEGORIES + "/{id}", security), bureau, "{\"name\":\"Sécurité et secours\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Sécurité et secours"));
        send(put(CATEGORIES + "/order"), bureau, "{\"ids\":[" + security + "]}").andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("Sécurité et secours"));

        long festivalEntry = read(send(post(ENTRIES), bureau, body(Map.of("name", "Préfecture", "categoryId", security))))
                .get("id").longValue();
        mvc.perform(get(CATEGORIES).with(marie)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].entryCount").value(1));
        mvc.perform(delete(CATEGORIES + "/{id}", security).with(bureau).with(csrf())).andExpect(status().isBadRequest());
        long administratif = categoryId("Administratif");
        mvc.perform(delete(CATEGORIES + "/{id}", administratif).with(marie).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete(CATEGORIES + "/{id}", administratif).with(bureau).with(csrf())).andExpect(status().isNoContent());
        // Une catégorie de l'Administratif général n'existe pas pour la fête
        Long generalCategory = jdbc.queryForObject("SELECT MIN(id) FROM admin_categories WHERE id NOT IN "
                + "(SELECT id FROM festival_admin_categories)", Long.class);
        assertNotNull(generalCategory);
        send(put(ENTRIES + "/{id}", festivalEntry), bureau, body(Map.of("name", "Préfecture", "categoryId", generalCategory)))
                .andExpect(status().isBadRequest());

        // Fiches séparées : une fiche générale est introuvable sur les routes de la fête, et inversement
        long generalEntry = read(send(post("/api/admin-accounts"), bureau, body(Map.of("name", "Banque générale"))))
                .get("id").longValue();
        mvc.perform(get("/api/admin-accounts").with(bureau)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", not(hasItem("Préfecture"))));
        mvc.perform(get(ENTRIES).with(bureau)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", not(hasItem("Banque générale"))));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM festival_admin_entries WHERE id = ?", Integer.class,
                generalEntry), "identifiant propre à l'Administratif général");
        send(put(ENTRIES + "/{id}", generalEntry), bureau, body(Map.of("name", "Détournée"))).andExpect(status().isNotFound());
        send(put(ENTRIES + "/{id}/owner", generalEntry), admin, "{\"username\":\"marie\"}").andExpect(status().isNotFound());
        mvc.perform(delete(ENTRIES + "/{id}", generalEntry).with(bureau).with(csrf())).andExpect(status().isNotFound());
        assertEquals("Banque générale", jdbc.queryForObject("SELECT name FROM admin_accounts WHERE id = ?", String.class, generalEntry));
        long festivalOnly = jdbc.queryForObject("SELECT MAX(id) FROM admin_accounts", Long.class) + 100;
        jdbc.update("INSERT INTO festival_admin_entries (id, name) VALUES (?, 'Fiche de la fête seule')", festivalOnly);
        send(put("/api/admin-accounts/{id}", festivalOnly), bureau, body(Map.of("name", "Détournée")))
                .andExpect(status().isBadRequest());
        mvc.perform(delete("/api/admin-accounts/{id}", festivalOnly).with(bureau).with(csrf()));
        assertEquals("Fiche de la fête seule",
                jdbc.queryForObject("SELECT name FROM festival_admin_entries WHERE id = ?", String.class, festivalOnly));
    }

    @Test
    void backupKeepsPasswordsInClearAndEncryptsThemAgainOnImport() throws Exception {
        enable();
        long id = read(send(post(ENTRIES), bureau, body(Map.of("name", "Assurance de la fête", "password", "Secret-1",
                "comment", "À renouveler")))).get("id").longValue();
        assertTrue(stored(id, "password").startsWith("enc:v1:"));
        JsonNode backup = read(send(post("/api/backup/export"), admin, ""));
        JsonNode row = backup.path("tables").path("festival_admin_entries").get(0);
        assertEquals("Secret-1", row.path("password").stringValue());
        assertEquals("À renouveler", row.path("notes_enc").stringValue());

        send(post("/api/backup/import"), admin, backup.toString()).andExpect(status().isOk());
        String password = stored(id, "password");
        assertTrue(password.startsWith("enc:v1:"), password);
        assertEquals("Secret-1", cipher.decrypt(password));
        JsonNode entry = list(bureau).get(0);
        assertEquals("Secret-1", entry.get("password").stringValue());
        assertEquals("À renouveler", entry.get("comment").stringValue());
        assertTrue(list(marie).get(0).get("password").isNull());
    }

    private void enable() throws Exception {
        send(put("/api/settings"), admin, "{\"festivalEnabled\":true}").andExpect(status().isOk());
    }

    private long categoryId(String name) {
        return jdbc.queryForObject("SELECT id FROM festival_admin_categories WHERE name = ?", Long.class, name);
    }

    private String stored(long id, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM festival_admin_entries WHERE id = ?", String.class, id);
    }

    private JsonNode list(RequestPostProcessor who) throws Exception {
        return read(mvc.perform(get(ENTRIES).with(who)));
    }

    private static List<String> names(JsonNode array) {
        List<String> names = new ArrayList<>();
        array.forEach(node -> names.add(node.get("name").stringValue()));
        return names;
    }

    private String body(Map<String, ?> values) throws Exception {
        return json.writeValueAsString(values);
    }

    private ResultActions send(MockHttpServletRequestBuilder request, RequestPostProcessor who, String body) throws Exception {
        return mvc.perform(request.with(who).with(csrf()).contentType(APPLICATION_JSON).content(body));
    }

    private JsonNode read(ResultActions actions) throws Exception {
        return json.readTree(actions.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }
}
