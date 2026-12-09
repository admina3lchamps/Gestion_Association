package asso.gestion.accounting;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Serveur sans clé de chiffrement (ni {@code ORG_PASSWORD_KEY} ni coffre de clés) : les mots de passe de l'onglet
 * Administratif s'y enregistrent en clair, mais jamais la comptabilité — elle ne s'active pas, et rien de confidentiel
 * ne s'y écrit.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@TestPropertySource(properties = "asso.secrets.password-key=")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountingNoKeyTests extends AccountingTestSupport {

    @Test
    void withoutAnEncryptionKeyNothingConfidentialIsStored() throws Exception {
        // L'ouvrir au bureau (afficher son onglet) est refusé, et dit ce qui manque ; rien n'est changé
        for (String device : List.of("desktop", "mobile")) {
            send(put("/api/settings"), admin(), Map.of("navMask", Map.of("device", device, "key", "bureau:accounting", "hidden", false)))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(containsString("clé de chiffrement")));
        }
        JsonNode read = ok(mvc.perform(get("/api/settings").with(membre())));
        assertFalse(read.get("accountingEnabled").asBoolean());
        assertEquals("[]", read.get("hiddenNav").toString());
        assertEquals("[]", read.get("hiddenNavMobile").toString());
        // La masquer, en revanche, ne demande pas de clé (elle est déjà fermée : rien ne change)
        mask("desktop", true);
        assertFalse(ok(mvc.perform(get("/api/settings").with(membre()))).get("accountingEnabled").asBoolean());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_accounts", Integer.class));
        mvc.perform(get(URL).with(bureau())).andExpect(status().isForbidden());
        // Un administrateur y entre sans l'ouvrir au bureau : il n'y prépare rien non plus, et lit ce qui manque
        mvc.perform(get(URL).with(admin())).andExpect(status().isOk());
        send(post(URL + "/defaults"), admin(), null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("clé de chiffrement")));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_accounts", Integer.class));

        // Clé retirée du serveur après l'ouverture au bureau : ce qui porte un montant ou un texte ne s'enregistre plus
        jdbc.update("INSERT INTO app_settings (setting_key, setting_value) VALUES ('accounting_enabled', 'true')");
        designateEditor("bureau", true);
        jdbc.update("INSERT INTO accounting_accounts (name, kind, display_order) VALUES ('Compte courant', 'BANK', 1)");
        long courant = accountId(overview(), "Compte courant");
        long first = openExercise(day(400));
        for (var refused : new Object[][]{
                {post(URL + "/accounts"), Map.of("name", "Livret", "openingBalance", new BigDecimal("10.00"))},
                {post(URL + "/accounts"), Map.of("name", "Livret")},
                {put(URL + "/accounts/" + courant), Map.of("openingBalance", new BigDecimal("10.00"))},
                {post(URL + "/entries"), entry("INCOME", day(300), courant, "10.00", "Don")}}) {
            send((org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder) refused[0], bureau(), refused[1])
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(containsString("clé de chiffrement")));
        }
        assertEquals(0, entryCount());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_accounts", Integer.class));
        assertNull(jdbc.queryForObject("SELECT opening_enc FROM accounting_accounts WHERE id = ?", String.class, courant));
        // Le nom d'un compte, lui, n'est pas confidentiel
        send(put(URL + "/accounts/" + courant), bureau(), Map.of("name", "Compte chèques")).andExpect(status().isOk());
        // De même le nom d'un rattachement ; le solde de départ de son solde suivi, lui, ne s'enregistre pas sans clé
        long buvette = addScope("Buvette");
        send(put(URL + "/scopes/" + buvette), bureau(), Map.of("tracked", true, "openingBalance", new BigDecimal("10.00")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(containsString("clé de chiffrement")));
        assertNull(jdbc.queryForObject("SELECT opening_enc FROM accounting_scopes WHERE id = ?", String.class, buvette));
        assertFalse(scope(overview(), "Buvette").get("tracked").asBoolean(), "rien n'est enregistré à moitié");
        // De même le taux daté du professeur de Gym : l'enregistrer exige une clé, même si la comptabilité est fermée
        long activity = jdbc.queryForObject("SELECT id FROM gym_activities WHERE legacy_storage = TRUE", Long.class);
        Map<String, Object> rate = Map.of("activityId", activity, "effectiveFrom", today().toString(),
                "sessionRate", new BigDecimal("30.00"));
        send(put(URL + "/gym-forecast"), bureau(), rate)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(containsString("clé de chiffrement")));
        assertEquals(0, count("accounting_gym_forecast"));
        assertEquals(0, count("accounting_gym_salary_rates"));
        mvc.perform(delete(URL + "/gym-forecast").with(bureau()).with(csrf())
                        .param("activityId", String.valueOf(activity)).param("effectiveFrom", today().toString()))
                .andExpect(status().isOk());

        // Sauvegarde qui porte une comptabilité : import refusé, rien n'est modifié
        ObjectNode file = (ObjectNode) json.readTree(mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        ((ArrayNode) file.get("tables").get("accounting_entries")).addObject().put("id", 1).put("entry_date", day(300))
                .put("kind", "INCOME").put("account_id", courant).put("amount_enc", "10.00").put("label_enc", "Don");
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(file.toString()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(containsString("clé de chiffrement")));
        assertEquals(0, entryCount());
        assertEquals(first, overview().get("exercise").get("id").asLong());
    }
}
