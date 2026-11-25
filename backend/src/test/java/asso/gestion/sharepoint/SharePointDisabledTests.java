package asso.gestion.sharepoint;

import asso.gestion.CleanDatabaseTestConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Sans site configuré (asso.sharepoint.site vide), la fonctionnalité est désactivée. */
@SpringBootTest
@ActiveProfiles("test")
@Import(CleanDatabaseTestConfig.class)
@AutoConfigureMockMvc
class SharePointDisabledTests {

    @Autowired private MockMvc mvc;

    @Test
    void disabledWithoutSite() throws Exception {
        mvc.perform(get("/api/sharepoint/config").with(user("marie").roles("MEMBRE")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.webUrl").isEmpty());
        mvc.perform(get("/api/sharepoint/items").with(user("marie").roles("MEMBRE")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Bibliothèque SharePoint non configurée"));
    }
}
