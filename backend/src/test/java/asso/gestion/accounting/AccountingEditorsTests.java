package asso.gestion.accounting;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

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
    void editorListReturnsOnlyAdministrativelyConfirmedMemberLinks() throws Exception {
        designateEditor("bureau", false);
        designateEditor("non-confirme", false);
        jdbc.update("INSERT INTO user_member_links (username, member_name, updated_at, admin_confirmed, confirmed_by) "
                        + "VALUES (?, ?, CURRENT_TIMESTAMP, ?, ?)",
                "bureau", "Membre de test", true, "admin");
        jdbc.update("INSERT INTO user_member_links (username, member_name, updated_at, admin_confirmed, confirmed_by) "
                        + "VALUES (?, ?, CURRENT_TIMESTAMP, ?, ?)",
                "non-confirme", "Autre membre", false, null);

        JsonNode accounts = ok(mvc.perform(get("/api/accounting-editors").with(admin())));
        JsonNode confirmed = account(accounts, "bureau");
        JsonNode unconfirmed = account(accounts, "non-confirme");

        assertEquals("Membre de test", confirmed.hasNonNull("memberName") ? confirmed.get("memberName").asText() : null);
        assertTrue(unconfirmed.has("memberName") && unconfirmed.get("memberName").isNull());
    }

    /** Le planning ne porte que le prénom : le compte relié à « Clarisse » est celui de la fiche « Clarisse Martin ». */
    @Test
    void bureauMembersAreMatchedToTheirAccount() throws Exception {
        long season = currentSeason();
        long linked = bureauMember(season, "Clarisse", "Martin", null);
        long byName = bureauMember(season, "Joël", "Durand", null);
        long byEmail = bureauMember(season, "Odile", "Petit", "Odile.Petit@association.example");
        bureauMember(season, "Paul", "Roux", null);
        bureauMember(season, "Paul", "Blanc", null);
        designateEditor("c.martin@association.example", false);
        designateEditor("jd@association.example", false);
        jdbc.update("UPDATE app_users SET display_name = 'Joel DURAND' WHERE username = 'jd@association.example'");
        designateEditor("odile.petit@association.example", false);
        designateEditor("paul@association.example", false);
        for (String[] link : new String[][]{{"c.martin@association.example", "Clarisse"}, {"paul@association.example", "Paul"}}) {
            jdbc.update("INSERT INTO user_member_links (username, member_name, updated_at, admin_confirmed, confirmed_by) "
                    + "VALUES (?, ?, CURRENT_TIMESTAMP, TRUE, 'admin')", link[0], link[1]);
        }

        JsonNode accounts = ok(mvc.perform(get("/api/accounting-editors").param("seasonId", String.valueOf(season)).with(admin())));

        assertEquals(linked, account(accounts, "c.martin@association.example").get("adherentId").asLong());
        assertEquals(byName, account(accounts, "jd@association.example").get("adherentId").asLong());
        assertEquals(byEmail, account(accounts, "odile.petit@association.example").get("adherentId").asLong());
        // « Paul » désigne deux fiches : aucune attribution automatique
        assertTrue(account(accounts, "paul@association.example").get("adherentId").isNull());
    }

    private long bureauMember(long season, String firstName, String lastName, String email) {
        jdbc.update("INSERT INTO adherents (season_id, last_name, first_name, email, role) VALUES (?, ?, ?, ?, 'BUREAU')",
                season, lastName, firstName, email);
        return jdbc.queryForObject("SELECT MAX(id) FROM adherents", Long.class);
    }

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

    private JsonNode account(JsonNode accounts, String username) {
        for (JsonNode account : accounts) {
            if (username.equals(account.get("username").asText())) {
                return account;
            }
        }
        throw new AssertionError("Compte absent : " + username);
    }
}
