package asso.gestion.accounting;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        long season = currentSeason();
        long member = member(season, "Membre de test", false);
        long other = member(season, "Autre membre", false);
        designateEditor("bureau", false);
        designateEditor("non-confirme", false);
        designateEditor("ancien-lien", false);
        link("bureau", "Membre de test", member, true);
        link("non-confirme", "Autre membre", other, false);
        // Lien confirmé d'avant l'identifiant de personne, au nom exact d'un membre : rien ne se rapproche par le nom
        link("ancien-lien", "Autre membre", null, true);

        JsonNode accounts = ok(mvc.perform(get("/api/accounting-editors").with(admin())));
        JsonNode confirmed = account(accounts, "bureau");

        assertEquals("Membre de test", confirmed.hasNonNull("memberName") ? confirmed.get("memberName").asText() : null);
        assertTrue(confirmed.get("memberId").isNull(), "relié, mais pas membre du bureau");
        for (String username : List.of("non-confirme", "ancien-lien")) {
            JsonNode unlinked = account(accounts, username);
            assertTrue(unlinked.has("memberName") && unlinked.get("memberName").isNull(), username);
            assertTrue(unlinked.get("memberId").isNull(), username);
        }
    }

    /**
     * Les anciennes fiches adhérents du bureau ne désignent plus aucun compte : ni par l'adresse, ni par le nom, ni par
     * un lien au prénom ; seul le compte relié à la personne d'un membre du bureau porte ce membre.
     */
    @Test
    void bureauAccountsAreNeverMatchedByNameOrEmail() throws Exception {
        long season = currentSeason();
        bureauAdherent(season, "Clarisse", "Martin", null);
        bureauAdherent(season, "Joël", "Durand", null);
        bureauAdherent(season, "Odile", "Petit", "Odile.Petit@association.example");
        long clarisse = member(season, "Clarisse", true);
        designateEditor("c.martin@association.example", false);
        designateEditor("jd@association.example", false);
        jdbc.update("UPDATE app_users SET display_name = 'Joel DURAND' WHERE username = 'jd@association.example'");
        designateEditor("odile.petit@association.example", false);
        designateEditor("clarisse@association.example", false);
        // Lien confirmé par le seul nom (d'avant l'identifiant de personne) : ne compte plus
        link("c.martin@association.example", "Clarisse", null, true);
        link("clarisse@association.example", "Clarisse", clarisse, true);

        JsonNode accounts = ok(mvc.perform(get("/api/accounting-editors").param("seasonId", String.valueOf(season)).with(admin())));

        for (String username : List.of("c.martin@association.example", "jd@association.example", "odile.petit@association.example")) {
            assertTrue(account(accounts, username).get("memberId").isNull(), username);
            assertFalse(account(accounts, username).has("adherentId"), username);
        }
        assertEquals(clarisse, account(accounts, "clarisse@association.example").get("memberId").asLong());
    }

    private void bureauAdherent(long season, String firstName, String lastName, String email) {
        jdbc.update("INSERT INTO adherents (season_id, last_name, first_name, email, role) VALUES (?, ?, ?, ?, 'BUREAU')",
                season, lastName, firstName, email);
    }

    /** Membre de la saison (ajouté s'il n'y est pas ; sa personne : lui-même), au bureau ou non. */
    private long member(long season, String name, boolean bureau) {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM members WHERE season_id = ? AND name = ?", Integer.class, season, name) == 0) {
            jdbc.update("INSERT INTO members (season_id, name, category) VALUES (?, ?, 'MEMBRE')", season, name);
        }
        long id = jdbc.queryForObject("SELECT id FROM members WHERE season_id = ? AND name = ?", Long.class, season, name);
        jdbc.update("UPDATE members SET person_id = id, bureau = ? WHERE id = ?", bureau, id);
        return id;
    }

    private void link(String username, String memberName, Long personId, boolean confirmed) {
        jdbc.update("INSERT INTO user_member_links (username, member_name, person_id, updated_at, admin_confirmed, confirmed_by) "
                + "VALUES (?, ?, ?, CURRENT_TIMESTAMP, ?, ?)", username, memberName, personId, confirmed, confirmed ? "admin" : null);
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
        // Le droit ne s'ouvre qu'au compte relié à un membre du bureau de la saison
        assertEquals(400, statusOf(put("/api/accounting-editors"), admin(), Map.of("username", "bureau", "editor", true)));
        link("bureau", "Trésorière", member(currentSeason(), "Trésorière", true), true);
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
