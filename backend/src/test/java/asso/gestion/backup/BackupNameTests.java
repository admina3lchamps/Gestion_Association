package asso.gestion.backup;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import asso.gestion.repository.PlanningTaskRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Nom de la sauvegarde ({@code ORG_BACKUP_NAME}, propriété {@code asso.backup.name}) : il nomme le fichier exporté et
 * son format, exigé à l'import ; une valeur qui ne peut pas nommer un fichier empêche le démarrage. Les fichiers
 * déposés dans SharePoint et leur purge : {@code SharePointBackupTests.AutreNom}.
 */
@SpringBootTest(properties = "asso.backup.name=essai-club")
@ActiveProfiles("test")
@AutoConfigureMockMvc
class BackupNameTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlanningTaskRepository tasks;

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    @Test
    void theConfiguredNameNamesTheFormatAndTheExport() throws Exception {
        long taskCount = tasks.count();
        assertTrue(taskCount > 100, "données de démonstration chargées");
        String exported = mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", startsWith("attachment; filename=\"essai-club-")))
                .andReturn().getResponse().getContentAsString();
        assertEquals("essai-club-backup", json.readTree(exported).get("format").asText());

        // Les données changent après l'export : un import qui aboutit les remet comme dans le fichier
        jdbc.update("DELETE FROM planning_tasks WHERE id > 100");

        // Un fichier d'un autre nom (ici celui par défaut) est refusé, et rien n'est modifié
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"format\":\"gestion-association-backup\",\"tables\":{}}")).andExpect(status().isBadRequest());
        // … même complet : le même fichier, où seul le format diffère
        ObjectNode other = (ObjectNode) json.readTree(exported);
        other.put("format", "gestion-association-backup");
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(other)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(startsWith("Ce fichier n'est pas une sauvegarde")));
        assertEquals(100, tasks.count(), "import refusé : aucune donnée modifiée");

        // Le fichier au format réglé se réimporte
        JsonNode summary = json.readTree(mvc.perform(post("/api/backup/import").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(exported))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(taskCount, summary.get("rows").get("planning_tasks").asInt());
        assertEquals(taskCount, tasks.count());
    }

    /** Sans contexte Spring : la règle est celle du constructeur, appelé au démarrage. */
    @Test
    void aNameThatIsNotAFileNamePreventsStartup() {
        // Vide, absent ou fait d'espaces : le nom par défaut ; sinon le nom réglé, sans ses espaces
        assertEquals("gestion-association", new BackupName("  ").value());
        assertEquals("gestion-association", new BackupName("").value());
        assertEquals("gestion-association", new BackupName(null).value());
        assertEquals("gestion-association-backup", new BackupName("").format());
        assertEquals("gestion-association-", new BackupName("").filePrefix(false));
        assertEquals("gestion-association-dev-", new BackupName("").filePrefix(true));
        BackupName configured = new BackupName(" essai-club ");
        assertEquals("essai-club", configured.value());
        assertEquals("essai-club-backup", configured.format());
        assertEquals("essai-club-", configured.filePrefix(false));
        assertEquals("essai-club-dev-", configured.filePrefix(true));
        assertEquals("7", new BackupName("7").value());
        assertEquals("a".repeat(40), new BackupName("a".repeat(40)).value(), "40 caractères au plus");

        // Tout ce qui ne peut pas nommer un fichier : refus qui nomme la variable, jamais une valeur remplacée en silence
        List<String> invalid = List.of("a/b", "Deux Mots", "-x", "a".repeat(41), "essai_club", "essai.club", "été", "..", "a\\b");
        for (String value : invalid) {
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> new BackupName(value), value);
            assertTrue(e.getMessage().contains("ORG_BACKUP_NAME"), e.getMessage());
        }
    }
}
