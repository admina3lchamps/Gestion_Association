package asso.gestion.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import asso.gestion.CleanDatabaseTestConfig;
import asso.gestion.crypto.PasswordCipher;
import asso.gestion.crypto.PasswordEncryptionMigration;
import asso.gestion.repository.AdminAccountRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Onglet « Administratif » : droits du propriétaire, du bureau et des administrateurs, chiffrement des anciens mots de passe. */
@SpringBootTest
@ActiveProfiles("test")
@Import(CleanDatabaseTestConfig.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AdminEntryRightsTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private AdminAccountRepository repository;

    private static RequestPostProcessor marie() {
        return user("marie").roles("MEMBRE");
    }

    private static RequestPostProcessor justine() {
        return user("justine").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    @Test
    void memberCreatesAndEditsOwnEntryButCannotDeleteNorSeePasswords() throws Exception {
        // Création par un membre : il devient propriétaire ; le mot de passe qu'il enverrait est ignoré
        JsonNode created = json.readTree(mvc.perform(post("/api/admin-accounts").with(marie()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Traiteur Dupont", "phone", "06 39 98 00 00",
                                "password", "secret", "comment", "Devis demandé"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownerUsername").value("marie"))
                .andExpect(jsonPath("$.editable").value(true))
                .andExpect(jsonPath("$.comments[0].body").value("Devis demandé"))
                .andReturn().getResponse().getContentAsString());
        long id = created.get("id").asLong();
        assertNull(repository.findById(id).orElseThrow().getPassword());

        // Le propriétaire modifie son entrée ; un autre membre ne peut pas
        mvc.perform(put("/api/admin-accounts/" + id).with(marie()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Traiteur Dupont", "phone", "06 39 98 11 11"))))
                .andExpect(status().isOk());
        assertEquals("06 39 98 11 11", repository.findById(id).orElseThrow().getPhone());
        mvc.perform(put("/api/admin-accounts/" + id).with(justine()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Piraté"))))
                .andExpect(status().isForbidden());
        // Entrées reprises du classeur (sans propriétaire) : bureau uniquement
        mvc.perform(put("/api/admin-accounts/1").with(marie()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "X"))))
                .andExpect(status().isForbidden());

        // Suppression réservée au bureau
        mvc.perform(delete("/api/admin-accounts/" + id).with(marie()).with(csrf())).andExpect(status().isForbidden());

        // Le bureau renseigne le mot de passe ; le propriétaire (membre) ne le voit pas et ne l'efface pas en modifiant
        mvc.perform(put("/api/admin-accounts/" + id).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Traiteur Dupont", "comment", "Devis reçu",
                                "password", "Mdp-2026"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.password").value("Mdp-2026"));
        mvc.perform(put("/api/admin-accounts/" + id).with(marie()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Traiteur Dupont", "comment", "Signé"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.password").doesNotExist());
        // Stocké chiffré (en base comme dans l'historique), transmis en clair au bureau
        String stored = repository.findById(id).orElseThrow().getPassword();
        assertTrue(stored.startsWith("enc:v1:"), stored);
        assertEquals("Mdp-2026", cipher.decrypt(stored));
        var history = new org.springframework.jdbc.core.JdbcTemplate(dataSource).queryForList(
                "SELECT COALESCE(before_json, '') || COALESCE(after_json, '') FROM change_log_row WHERE table_name = 'admin_accounts'",
                String.class);
        assertFalse(history.isEmpty());
        assertTrue(history.stream().noneMatch(h -> h.contains("Mdp-2026")), "aucun mot de passe en clair dans l'historique");
        // Mot de passe inchangé : valeur chiffrée conservée (pas de modification fantôme)
        mvc.perform(put("/api/admin-accounts/" + id).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Traiteur Dupont", "password", "Mdp-2026"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.password").value("Mdp-2026"));
        assertEquals(stored, repository.findById(id).orElseThrow().getPassword());

        JsonNode forMember = entry(marie(), id);
        assertTrue(forMember.get("password").isNull(), "mot de passe jamais transmis à un membre");
        assertTrue(forMember.get("editable").asBoolean());
        assertFalse(entry(justine(), id).get("editable").asBoolean());
        JsonNode assureur = findByName(dashboard(marie()), "Assureur");
        assertTrue(assureur.get("password").isNull());
        assertEquals("Exemple-MotDePasse", findByName(dashboard(bureau()), "Assureur").get("password").asText());

        mvc.perform(delete("/api/admin-accounts/" + id).with(bureau()).with(csrf())).andExpect(status().isNoContent());
    }

    @Test
    void onlyAdminsChangeTheOwner() throws Exception {
        mvc.perform(put("/api/admin-accounts/1/owner").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"justine\",\"displayName\":\"Justine Masson\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin-accounts/owners").with(bureau())).andExpect(status().isForbidden());

        mvc.perform(put("/api/admin-accounts/1/owner").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"justine\",\"displayName\":\"Justine Masson\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownerName").value("Justine Masson"));

        // Justine peut désormais modifier (et verrouiller) l'entrée 1
        mvc.perform(put("/api/locks/admin/1").with(justine()).with(csrf())).andExpect(status().isOk());
        mvc.perform(put("/api/admin-accounts/1").with(justine()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Banque en ligne", "comment", "Mis à jour par Justine"))))
                .andExpect(status().isOk());

        JsonNode owners = json.readTree(mvc.perform(get("/api/admin-accounts/owners").with(admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertTrue(owners.toString().contains("Justine Masson"), owners.toString());

        // Retrait du propriétaire : de nouveau réservé au bureau
        mvc.perform(put("/api/admin-accounts/1/owner").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"\"}"))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/locks/admin/1").with(justine()).with(csrf()));
        mvc.perform(put("/api/admin-accounts/1").with(justine()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Banque en ligne"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void oldContactChangesCannotBeUndoneButAreStillListed() throws Exception {
        // Historique d'avant la fusion : une ligne de l'ancienne table « contacts »
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO change_log (created_at, username, display_name, label) VALUES (CURRENT_TIMESTAMP, 'bureau', 'Bureau', 'Modification du contact « Imprimeur »')");
        Long changeId = jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class);
        jdbc.update("INSERT INTO change_log_row (change_id, table_name, row_id, before_json, after_json) VALUES (?, 'contacts', 2, ?, ?)",
                changeId, "{\"id\":2,\"name\":\"Imprimeur\",\"phone\":\"1\"}", "{\"id\":2,\"name\":\"Imprimeur\",\"phone\":\"2\"}");

        JsonNode changes = json.readTree(mvc.perform(get("/api/changes").with(admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertTrue(changes.get(0).get("details").toString().contains("Contact"), changes.get(0).toString());
        mvc.perform(post("/api/changes/" + changeId + "/undo").with(admin()).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("fusionné dans Administratif")));
    }

    @Test
    void legacyPlaintextPasswordsAreEncryptedInTableAndHistory() throws Exception {
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(dataSource);
        // Données reprises au démarrage : déjà chiffrées
        String assureur = jdbc.queryForObject("SELECT password FROM admin_accounts WHERE name = 'Assureur'", String.class);
        assertTrue(assureur.startsWith("enc:v1:"), assureur);

        // Anciennes valeurs en clair (table et historique)
        jdbc.update("UPDATE admin_accounts SET password = 'Ancien-Mdp' WHERE id = 1");
        jdbc.update("INSERT INTO change_log (created_at, username, display_name, label) VALUES (CURRENT_TIMESTAMP, 'bureau', 'Bureau', 'Modification')");
        Long changeId = jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class);
        jdbc.update("INSERT INTO change_log_row (change_id, table_name, row_id, before_json, after_json) VALUES (?, 'admin_accounts', 1, ?, ?)",
                changeId, "{\"id\":1,\"name\":\"Banque en ligne\",\"password\":null}",
                "{\"id\":1,\"name\":\"Banque en ligne\",\"password\":\"Ancien-Mdp\"}");
        // Historique d'une création : pas d'état « avant » (NULL), ne doit pas interrompre la migration
        jdbc.update("INSERT INTO change_log_row (change_id, table_name, row_id, before_json, after_json) VALUES (?, 'admin_accounts', 2, NULL, ?)",
                changeId, "{\"id\":2,\"name\":\"Nouveau\",\"password\":null}");
        assertEquals("Ancien-Mdp", entry(bureau(), 1).get("password").asText(), "valeur en clair toujours lisible");

        assertEquals(new PasswordEncryptionMigration.Result(1, 1), migration.migrate());
        String stored = jdbc.queryForObject("SELECT password FROM admin_accounts WHERE id = 1", String.class);
        assertTrue(stored.startsWith("enc:v1:"), stored);
        JsonNode after = json.readTree(jdbc.queryForObject(
                "SELECT after_json FROM change_log_row WHERE change_id = ? AND row_id = 1", String.class, changeId));
        assertEquals("Ancien-Mdp", cipher.decrypt(after.get("password").asText()));
        assertEquals("Banque en ligne", after.get("name").asText());
        assertEquals("Ancien-Mdp", entry(bureau(), 1).get("password").asText());
        assertTrue(entry(marie(), 1).get("password").isNull());

        // Idempotent
        assertEquals(new PasswordEncryptionMigration.Result(0, 0), migration.migrate());
        assertEquals(stored, jdbc.queryForObject("SELECT password FROM admin_accounts WHERE id = 1", String.class));
    }

    @Autowired private javax.sql.DataSource dataSource;
    @Autowired private PasswordCipher cipher;
    @Autowired private PasswordEncryptionMigration migration;

    private JsonNode dashboard(RequestPostProcessor who) throws Exception {
        return json.readTree(mvc.perform(get("/api/dashboard").with(who)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode entry(RequestPostProcessor who, long id) throws Exception {
        for (JsonNode a : dashboard(who).get("adminAccounts")) {
            if (a.get("id").asLong() == id) return a;
        }
        throw new AssertionError("Entrée " + id + " absente");
    }

    private static JsonNode findByName(JsonNode dashboard, String name) {
        for (JsonNode a : dashboard.get("adminAccounts")) {
            if (a.get("name").asText().equals(name)) return a;
        }
        throw new AssertionError(name + " absent");
    }
}
