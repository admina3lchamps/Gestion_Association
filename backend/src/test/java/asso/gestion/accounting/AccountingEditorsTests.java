package asso.gestion.accounting;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Le bureau consulte la comptabilité ; seuls les administrateurs et les comptes désignés la modifient. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountingEditorsTests extends AccountingTestSupport {

    @Test
    void bureauReadsButOnlyDesignatedAccountsWrite() throws Exception {
        enable();
        designateEditor("bureau", false);

        assertEquals(false, ok(mvc.perform(get(URL).with(bureau()))).get("canWrite").asBoolean());
        assertEquals(403, statusOf(post(URL + "/accounts"), bureau(), Map.of("name", "Livret", "kind", "BANK", "openingBalance", 0)));
        assertEquals(403, statusOf(post(URL + "/defaults"), bureau(), null));
        // Le classeur d'export ne modifie rien
        assertTrue(statusOf(post(URL + "/export"), bureau(), null) != 403);

        designateEditor("bureau", true);
        assertEquals(true, ok(mvc.perform(get(URL).with(bureau()))).get("canWrite").asBoolean());
        assertEquals(200, statusOf(post(URL + "/accounts"), bureau(), Map.of("name", "Livret", "kind", "BANK", "openingBalance", 0)));
    }

    @Test
    void administratorsAlwaysWriteAndOnlyTheyDesignate() throws Exception {
        enable();
        designateEditor("bureau", false);
        assertEquals(true, ok(mvc.perform(get(URL).with(admin()))).get("canWrite").asBoolean());

        assertEquals(403, statusOf(put("/api/accounting-editors"), bureau(), Map.of("username", "bureau", "editor", true)));
        assertEquals(403, statusOf(put("/api/accounting-editors"), membre(), Map.of("username", "bureau", "editor", true)));
        mvc.perform(get("/api/accounting-editors").with(bureau())).andExpect(status().isForbidden());

        ok(send(put("/api/accounting-editors"), admin(), Map.of("username", "bureau", "editor", true)));
        assertEquals(true, ok(mvc.perform(get(URL).with(bureau()))).get("canWrite").asBoolean());
        ok(send(put("/api/accounting-editors"), admin(), Map.of("username", "bureau", "editor", false)));
        assertEquals(false, ok(mvc.perform(get(URL).with(bureau()))).get("canWrite").asBoolean());
    }
}
