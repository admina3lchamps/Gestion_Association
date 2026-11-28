package asso.gestion.backup;

import asso.gestion.settings.SettingsService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Sans site SharePoint configuré : aucune sauvegarde planifiée, et « Sauvegarder maintenant » le dit clairement. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class SharePointBackupDisabledTests {

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SharePointBackupService backups;

    @Test
    void nothingIsStoredWithoutSharePoint() throws Exception {
        RequestPostProcessor admin = user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
        backups.runDaily();
        mvc.perform(post("/api/backup/sharepoint").with(admin).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("SharePoint n'est pas configuré sur ce serveur : la sauvegarde ne peut pas y être déposée"));
        mvc.perform(get("/api/backup/sharepoint").with(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(false))
                // Le nom de sauvegarde est annoncé à l'écran même sans SharePoint : l'export et l'import n'en dépendent pas
                .andExpect(jsonPath("$.backupName").value("gestion-association"))
                .andExpect(jsonPath("$.backupFormat").value("gestion-association-backup"))
                .andExpect(jsonPath("$.lastSuccessAt").doesNotExist())
                .andExpect(jsonPath("$.lastError").doesNotExist());
        // Ni passage du jour réservé, ni erreur enregistrée : rien n'a été tenté
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM app_settings WHERE setting_key IN ('"
                + String.join("', '", SettingsService.BACKUP_STATE_KEYS) + "')", Integer.class));
    }
}
