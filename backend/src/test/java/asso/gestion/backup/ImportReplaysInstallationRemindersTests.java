package asso.gestion.backup;

import asso.gestion.setup.InstallationReminders;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Import d'une sauvegarde sur une installation qui a ses rappels Flyway (second emplacement de
 * {@code spring.flyway.locations}) : les données importées sont réconciliées par ces rappels aussitôt, sans attendre
 * le démarrage suivant. Le rappel d'essai ({@code src/test/resources/db/essai-rappel/h2/afterMigrate.sql}) reprend
 * l'entrée {@code essai:ancienne} des rubriques masquées sous le nom de la rubrique Gym, dont le serveur refuse les
 * écritures quand elle est masquée ({@code HiddenNavFilter}).
 */
@SpringBootTest(properties = "spring.flyway.locations=classpath:db/migration,classpath:db/essai-rappel/{vendor}")
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@ExtendWith(OutputCaptureExtension.class)
class ImportReplaysInstallationRemindersTests {

    private static final String OLD_ENTRY = "essai:ancienne";
    private static final String FAILING_ENTRY = "essai:fautive";
    /** Rubrique que pose le rappel d'essai : Gym, routes {@code /api/gym}. */
    private static final String RECONCILED = "bureau:gym";
    /** Ligne où le rappel d'essai ajoute un « x » à chacun de ses passages. */
    private static final String RUNS = "essai_rappel_passages";
    /** Réglage qui fait insérer au rappel d'essai une entrée administrative, sans identifiant choisi. */
    private static final String INSERTING = "essai_rappel_insertion";
    private static final String INSERTED = "Ligne du rappel";
    private static final String PARTICIPANT = "{\"lastName\":\"Blanc\",\"firstName\":\"Zoé\"}";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Value("${spring.datasource.url}") private String databaseUrl;

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    /** Le rappel d'essai est écrit pour H2 : une autre base ({@code ORG_TEST_DB_URL}) ne le lit pas. */
    @BeforeEach
    void theTestReminderIsWrittenForH2() {
        assumeTrue(databaseUrl.startsWith("jdbc:h2:"), "rappel d'essai écrit pour H2");
    }

    @Test
    void anImportedBackupIsReconciledByTheInstallationRemindersWithoutRestart() throws Exception {
        // Avant l'import : la Gym n'est pas masquée, le bureau y écrit
        mvc.perform(post("/api/gym/participants").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(PARTICIPANT)).andExpect(status().isOk());

        ObjectNode file = export();
        setting(file, "hidden_nav", OLD_ENTRY);
        setting(file, "hidden_nav_mobile", OLD_ENTRY);
        importing(file).andExpect(status().isOk());

        // Aussitôt, sans redémarrage : le rappel a repris l'ancienne entrée…
        assertEquals(RECONCILED, stored("hidden_nav"));
        assertEquals(RECONCILED, stored("hidden_nav_mobile"));
        // … et le réglage d'accès de l'administrateur est appliqué
        mvc.perform(post("/api/gym/participants").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(PARTICIPANT))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Rubrique masquée par un administrateur : action indisponible"));
    }

    @Test
    void theRemindersRunOnceAfterTheImportIsCommitted() throws Exception {
        int migrations = migrations();

        ObjectNode file = export();
        setting(file, "hidden_nav", OLD_ENTRY);
        setting(file, RUNS, "aucun:");
        importing(file).andExpect(status().isOk());

        // Flyway travaille sur sa propre connexion : il n'a pu voir ces lignes, que seul le fichier apporte, qu'une
        // fois la transaction de l'import validée
        assertEquals(RECONCILED, stored("hidden_nav"), "le rappel a vu les données importées");
        assertEquals("aucun:x", stored(RUNS), "un seul passage du rappel");
        assertEquals(migrations, migrations(), "aucune migration ajoutée au journal de Flyway");
    }

    @Test
    void anImportThatFailsReplaysNothing() throws Exception {
        // Des valeurs que le rappel modifierait s'il était rejoué
        store("hidden_nav", OLD_ENTRY);
        store(RUNS, "aucun:");
        ObjectNode file = export();

        // Fichier d'un autre format
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"hello\":\"world\"}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.imported").doesNotExist());
        assertEquals(OLD_ENTRY, stored("hidden_nav"));
        assertEquals("aucun:", stored(RUNS));

        // Transaction de l'import annulée (tâche rattachée à un événement inexistant)
        ((ObjectNode) file.get("tables").get("planning_tasks").get(0)).put("event_id", 999999);
        importing(file).andExpect(status().isBadRequest()).andExpect(jsonPath("$.imported").doesNotExist());
        assertEquals(OLD_ENTRY, stored("hidden_nav"));
        assertEquals("aucun:", stored(RUNS));
    }

    /**
     * L'import garde les identifiants du fichier sans faire avancer les compteurs : ils sont recalés AVANT le rejeu,
     * sinon un rappel qui insère recevrait l'identifiant d'une ligne importée.
     */
    @Test
    void theIdentityCountersAreResetBeforeTheRemindersRun() throws Exception {
        long last = json.readTree(mvc.perform(post("/api/admin-accounts").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Dernière entrée\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
        ObjectNode file = export();
        setting(file, INSERTING, "oui");
        // Le fichier porte l'identifiant que le compteur donnerait à la prochaine entrée créée
        ArrayNode entries = (ArrayNode) file.get("tables").get("admin_accounts");
        ObjectNode added = ((ObjectNode) entries.get(0)).deepCopy();
        added.put("id", last + 1);
        added.put("name", "Entrée importée");
        entries.add(added);

        importing(file).andExpect(status().isOk());

        assertEquals("Entrée importée", jdbc.queryForObject("SELECT name FROM admin_accounts WHERE id = ?", String.class, last + 1));
        long inserted = jdbc.queryForObject("SELECT id FROM admin_accounts WHERE name = ?", Long.class, INSERTED);
        assertTrue(inserted > last + 1, "identifiant de la ligne du rappel après ceux du fichier : " + inserted);
    }

    @Test
    void aReminderThatFailsLeavesTheImportDoneAndTellsTheAdministratorNotToRestart(CapturedOutput output) throws Exception {
        ObjectNode file = export();
        setting(file, "hidden_nav", FAILING_ENTRY);
        // Une entrée d'identifiant élevé : les compteurs d'identifiants doivent être recalés malgré l'échec du rappel
        ArrayNode entries = (ArrayNode) file.get("tables").get("admin_accounts");
        long highId = jdbc.queryForObject("SELECT MAX(id) FROM admin_accounts", Long.class) + 50;
        ObjectNode added = ((ObjectNode) entries.get(0)).deepCopy();
        added.put("id", highId);
        added.put("name", "Entrée importée");
        entries.add(added);

        importing(file)
                .andExpect(status().isInternalServerError())
                // Une erreur, mais l'import est FAIT : l'écran relit tout et garde le message affiché
                .andExpect(jsonPath("$.imported").value(true))
                // … et la consigne : surtout ne pas redémarrer (le rappel rejouerait sur les mêmes données au démarrage,
                // et l'application ne démarrerait plus) ; importer la sauvegarde d'avant cet import — réimporter le même
                // fichier échouerait de nouveau —, puis lire le journal
                .andExpect(jsonPath("$.message").value("Les données sont importées, mais la reprise propre à l'installation a échoué. "
                        + "Ne redémarrez pas l'application (elle pourrait ne plus démarrer) : importez la sauvegarde d'avant cet "
                        + "import ; si l'erreur persiste, lisez le journal du serveur avant tout redémarrage. D'ici là, certains "
                        + "réglages (les rubriques masquées, par exemple) peuvent ne pas être appliqués."));

        // L'import reste fait, et il est dans l'Historique
        assertEquals(FAILING_ENTRY, stored("hidden_nav"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM admin_accounts WHERE id = ?", Integer.class, highId));
        String changes = mvc.perform(get("/api/changes").param("limit", "5").with(admin()))
                .andReturn().getResponse().getContentAsString();
        assertTrue(changes.contains("Import des données"), changes);
        long created = json.readTree(mvc.perform(post("/api/admin-accounts").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Nouvelle entrée\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
        assertTrue(created > highId, "identifiant créé après ceux du fichier : " + created);
        // L'erreur est journalisée
        assertTrue(output.getAll().lines().anyMatch(line -> line.contains("ERROR") && line.contains("rappels")),
                "erreur du rappel absente du journal");
    }

    /** Sans Flyway ({@code spring.flyway.enabled=false}) : rien à rejouer, aucune erreur. */
    @Test
    void withoutFlywayNothingIsReplayed() {
        InstallationReminders reminders = new InstallationReminders(new StaticListableBeanFactory().getBeanProvider(Flyway.class));
        assertDoesNotThrow(reminders::replay);
    }

    private ObjectNode export() throws Exception {
        return (ObjectNode) json.readTree(mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private ResultActions importing(JsonNode file) throws Exception {
        return mvc.perform(post("/api/backup/import").with(admin()).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(file)));
    }

    /** Donne sa valeur à un paramètre dans le fichier de sauvegarde (ligne remplacée, ou ajoutée). */
    private static void setting(ObjectNode file, String key, String value) {
        ArrayNode settings = (ArrayNode) file.get("tables").get("app_settings");
        for (JsonNode row : settings) {
            if (key.equals(row.get("setting_key").asText())) {
                ((ObjectNode) row).put("setting_value", value);
                return;
            }
        }
        settings.addObject().put("setting_key", key).put("setting_value", value);
    }

    /** Valeur enregistrée d'un paramètre, null s'il n'existe pas. */
    private String stored(String key) {
        List<String> values = jdbc.queryForList("SELECT setting_value FROM app_settings WHERE setting_key = ?", String.class, key);
        return values.isEmpty() ? null : values.get(0);
    }

    private void store(String key, String value) {
        jdbc.update("DELETE FROM app_settings WHERE setting_key = ?", key);
        jdbc.update("INSERT INTO app_settings (setting_key, setting_value) VALUES (?, ?)", key, value);
    }

    private int migrations() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM \"flyway_schema_history\"", Integer.class);
    }
}
