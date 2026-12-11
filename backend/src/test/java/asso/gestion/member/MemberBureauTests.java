package asso.gestion.member;

import asso.gestion.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Bureau porté par les membres de la saison : composition et fonction réglées par les administrateurs
 * ({@code PUT /api/admin/members/{id}/bureau}), droit de modifier la comptabilité par le compte relié au membre (par
 * l'identifiant de la personne, jamais par le nom), rappel des anciennes fonctions des fiches adhérents, lecture du
 * Suivi par le bureau.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class MemberBureauTests extends MemberTestSupport {

    private static final String ROUTE = "/api/admin/members";

    private String bureauBody(Boolean bureau, String function) {
        return "{\"bureau\":" + bureau + ",\"function\":" + (function == null ? "null" : json.valueToTree(function).toString()) + "}";
    }

    private JsonNode line(JsonNode list, long member) {
        for (JsonNode line : list.get("members")) {
            if (line.get("id").asLong() == member) {
                return line;
            }
        }
        throw new AssertionError("Membre absent de la liste : " + member);
    }

    private String bureauState() {
        return String.join(";", jdbc.query("SELECT id, bureau, bureau_function FROM members ORDER BY id",
                (rs, n) -> rs.getLong(1) + "|" + rs.getBoolean(2) + "|" + rs.getString(3)));
    }

    private boolean bureau(long member) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT bureau FROM members WHERE id = ?", Boolean.class, member));
    }

    private String function(long member) {
        return jdbc.queryForObject("SELECT bureau_function FROM members WHERE id = ?", String.class, member);
    }

    private long pastSeason() {
        int year = jdbc.queryForObject("SELECT start_year FROM seasons WHERE id = ?", Integer.class, season);
        jdbc.update("INSERT INTO seasons (start_year) VALUES (?)", year - 3);
        return jdbc.queryForObject("SELECT id FROM seasons WHERE start_year = ?", Long.class, year - 3);
    }

    private long insertMember(long seasonId, String name, Long personId, boolean bureau, String function) {
        jdbc.update("INSERT INTO members (season_id, name, category, person_id, bureau, bureau_function) VALUES (?, ?, 'MEMBRE', ?, ?, ?)",
                seasonId, name, personId, bureau, function);
        return jdbc.queryForObject("SELECT id FROM members WHERE season_id = ? AND name = ?", Long.class, seasonId, name);
    }

    private void account(String username, String displayName) {
        jdbc.update("INSERT INTO app_users (username, display_name) VALUES (?, ?)", username, displayName);
    }

    private void link(String username, String memberName, Long personId, boolean confirmed) {
        jdbc.update("INSERT INTO user_member_links (username, member_name, person_id, updated_at, admin_confirmed) "
                + "VALUES (?, ?, ?, CURRENT_TIMESTAMP, ?)", username, memberName, personId, confirmed);
    }

    private JsonNode editor(JsonNode accounts, String username) {
        for (JsonNode account : accounts) {
            if (username.equals(account.get("username").asText())) {
                return account;
            }
        }
        throw new AssertionError("Compte absent : " + username);
    }

    @Test
    void administratorsSetAndRemoveABureauPostAndNobodyElseCan() throws Exception {
        long alix = addMember("Alix", "MEMBRE");
        long bertille = addMember("Bertille", "MEMBRE");
        long guest = addMember("Renfort d'un jour", "BENEVOLE");
        String before = bureauState();
        int changes = changes();

        // Sans connexion, simple membre, bureau : refusé, rien ne change
        send(put(ROUTE + "/" + alix + "/bureau"), csrfOnly(), bureauBody(true, "Présidente")).andExpect(status().isUnauthorized());
        for (RequestPostProcessor who : List.of(membre(), bureau())) {
            send(put(ROUTE + "/" + alix + "/bureau"), who, bureauBody(true, "Présidente")).andExpect(status().isForbidden());
            mvc.perform(get(ROUTE).with(who)).andExpect(status().isForbidden());
        }
        assertEquals(before, bureauState());
        assertEquals(changes, changes());

        // L'administrateur l'ajoute au bureau ; la réponse est la liste à jour
        JsonNode list = read(send(put(ROUTE + "/" + alix + "/bureau"), admin(), bureauBody(true, "  Présidente  ")).andExpect(status().isOk()));
        JsonNode alixLine = line(list, alix);
        assertTrue(alixLine.get("bureau").asBoolean());
        assertEquals("Présidente", alixLine.get("bureauFunction").asText());
        assertEquals(alix, alixLine.get("personId").asLong());
        assertTrue(alixLine.get("linkedAccounts").isArray());
        assertFalse(line(list, bertille).get("bureau").asBoolean());
        assertTrue(bureau(alix));
        assertEquals("Présidente", function(alix));
        assertEquals(changes + 1, changes());
        assertTrue(lastChangeLabel().contains("Alix") && lastChangeLabel().contains("bureau"), lastChangeLabel());
        JsonNode entry = read(mvc.perform(get("/api/changes").with(admin()))).get(0);
        assertTrue(entry.get("details").toString().contains("membre du bureau"), entry.toString());

        // Changement de fonction, puis fonction vide = aucune
        read(send(put(ROUTE + "/" + alix + "/bureau"), admin(), bureauBody(true, "Trésorière")).andExpect(status().isOk()));
        assertEquals("Trésorière", function(alix));
        read(send(put(ROUTE + "/" + alix + "/bureau"), admin(), bureauBody(true, "   ")).andExpect(status().isOk()));
        assertTrue(bureau(alix));
        assertNull(function(alix));
        read(send(put(ROUTE + "/" + alix + "/bureau"), admin(), bureauBody(true, "Secrétaire")).andExpect(status().isOk()));

        // Refus : fonction trop longue ou sur plusieurs lignes, état absent, participant, membre absent
        String snapshot = bureauState();
        int count = changes();
        assertTrue(message(send(put(ROUTE + "/" + alix + "/bureau"), admin(), bureauBody(true, "x".repeat(101)))
                .andExpect(status().isBadRequest())).contains("100"));
        send(put(ROUTE + "/" + alix + "/bureau"), admin(), bureauBody(true, "Président\nTrésorier")).andExpect(status().isBadRequest());
        send(put(ROUTE + "/" + alix + "/bureau"), admin(), "{\"function\":\"Présidente\"}").andExpect(status().isBadRequest());
        send(put(ROUTE + "/" + alix + "/bureau"), admin(), null).andExpect(status().isBadRequest());
        send(put(ROUTE + "/" + guest + "/bureau"), admin(), bureauBody(true, "Présidente")).andExpect(status().isBadRequest());
        send(put(ROUTE + "/999999/bureau"), admin(), bureauBody(true, "Présidente")).andExpect(status().isNotFound());
        assertEquals(snapshot, bureauState());
        assertEquals(count, changes());
        // 100 caractères : accepté
        read(send(put(ROUTE + "/" + alix + "/bureau"), admin(), bureauBody(true, "y".repeat(100))).andExpect(status().isOk()));
        assertEquals(100, function(alix).length());

        // Un membre désactivé n'entre pas au bureau ; il peut en sortir
        read(send(put(ROUTE + "/" + bertille + "/inactive"), admin(), "{\"inactive\":true}").andExpect(status().isOk()));
        snapshot = bureauState();
        assertTrue(message(send(put(ROUTE + "/" + bertille + "/bureau"), admin(), bureauBody(true, "Secrétaire"))
                .andExpect(status().isBadRequest())).contains("désactivé"));
        assertEquals(snapshot, bureauState());
        read(send(put(ROUTE + "/" + alix + "/inactive"), admin(), "{\"inactive\":true}").andExpect(status().isOk()));
        read(send(put(ROUTE + "/" + alix + "/bureau"), admin(), bureauBody(true, "Vice-présidente")).andExpect(status().isOk()));
        assertEquals("Vice-présidente", function(alix));

        // Sortie du bureau : la fonction est vidée, même si elle est envoyée
        list = read(send(put(ROUTE + "/" + alix + "/bureau"), admin(), bureauBody(false, "Trésorière")).andExpect(status().isOk()));
        assertFalse(line(list, alix).get("bureau").asBoolean());
        assertTrue(line(list, alix).get("bureauFunction").isNull());
        assertFalse(bureau(alix));
        assertNull(function(alix));
        assertTrue(lastChangeLabel().contains("Alix"), lastChangeLabel());

        // Annulation par l'Historique : le poste revient
        send(post("/api/changes/" + jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class) + "/undo"), admin(), null)
                .andExpect(status().isOk());
        assertTrue(bureau(alix));
        assertEquals("Vice-présidente", function(alix));

        // Saison terminée : lecture permise, écriture refusée (409), rien ne change
        long past = pastSeason();
        long ancien = insertMember(past, "Ancien", null, false, null);
        JsonNode pastList = read(mvc.perform(get(ROUTE).param("seasonId", String.valueOf(past)).with(admin())).andExpect(status().isOk()));
        assertEquals(past, pastList.get("seasonId").asLong());
        assertEquals(ancien, line(pastList, ancien).get("personId").asLong());
        snapshot = bureauState();
        count = changes();
        send(put(ROUTE + "/" + ancien + "/bureau"), admin(), bureauBody(true, "Présidente")).andExpect(status().isConflict());
        assertEquals(snapshot, bureauState());
        assertEquals(count, changes());
    }

    private static RequestPostProcessor csrfOnly() {
        return request -> request;
    }

    @Test
    void undoingABureauChangeIsReservedToAdministrators() throws Exception {
        long alix = addMember("Alix", "MEMBRE");
        MockHttpSession session = new MockHttpSession();
        var login = oidcLogin().idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        mvc.perform(get("/api/me").session(session).with(login)).andExpect(status().isOk());
        mvc.perform(put(ROUTE + "/" + alix + "/bureau").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(bureauBody(true, "Présidente"))).andExpect(status().isOk());
        long change = jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class);

        // Le bureau n'annule pas par l'Historique
        send(post("/api/changes/" + change + "/undo"), bureau(), null).andExpect(status().isForbidden());
        // L'administrateur en « Vue : Bureau » n'annule pas lui-même ce changement de poste
        mvc.perform(post("/api/me/view-as").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"BUREAU\"}")).andExpect(status().isOk());
        JsonNode last = read(mvc.perform(get("/api/my-changes/last").session(session)));
        assertTrue(last == null || last.isNull() || last.path("id").asLong() != change, String.valueOf(last));
        mvc.perform(post("/api/my-changes/" + change + "/undo").session(session).with(csrf())).andExpect(status().isForbidden());
        assertTrue(bureau(alix));

        // Revenu à son profil d'administrateur, il l'annule
        mvc.perform(post("/api/me/view-as").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"ADMIN\"}")).andExpect(status().isOk());
        assertEquals(change, read(mvc.perform(get("/api/my-changes/last").session(session))).get("id").asLong());
        mvc.perform(post("/api/my-changes/" + change + "/undo").session(session).with(csrf())).andExpect(status().isOk());
        assertFalse(bureau(alix));
        assertNull(function(alix));
    }

    @Test
    void theAccountingRightGoesOnlyThroughTheAccountLinkedToTheBureauMember() throws Exception {
        long alix = addMember("Alix", "MEMBRE");
        long bertille = addMember("Bertille", "MEMBRE");
        long camille = addMember("Camille", "MEMBRE");
        read(send(put(ROUTE + "/" + alix + "/bureau"), admin(), bureauBody(true, "Présidente")).andExpect(status().isOk()));
        read(send(put(ROUTE + "/" + bertille + "/bureau"), admin(), bureauBody(true, "Trésorière")).andExpect(status().isOk()));
        account("alix.compte@association.example", "Compte d'Alix");
        link("alix.compte@association.example", "Alix", alix, true);
        // Bertille : un compte à son nom et à l'adresse de son ancienne fiche adhérent, jamais relié — aucun rapprochement
        account("bertille@association.example", "Bertille");
        link("bertille@association.example", "Bertille", bertille, false);
        jdbc.update("INSERT INTO adherents (season_id, last_name, first_name, email, role, bureau_function) "
                + "VALUES (?, 'Durand', 'Bertille', 'bertille@association.example', 'BUREAU', 'Trésorière')", season);
        // Camille : relié, mais pas au bureau
        account("camille@association.example", "Camille");
        link("camille@association.example", "Camille", camille, true);

        JsonNode accounts = read(mvc.perform(get("/api/accounting-editors").with(admin())).andExpect(status().isOk()));
        assertEquals(alix, editor(accounts, "alix.compte@association.example").get("memberId").asLong());
        assertEquals("Alix", editor(accounts, "alix.compte@association.example").get("memberName").asText());
        assertTrue(editor(accounts, "bertille@association.example").get("memberId").isNull());
        assertTrue(editor(accounts, "bertille@association.example").get("memberName").isNull());
        assertTrue(editor(accounts, "camille@association.example").get("memberId").isNull());
        assertEquals("Camille", editor(accounts, "camille@association.example").get("memberName").asText());
        assertFalse(editor(accounts, "alix.compte@association.example").has("adherentId"));

        // Membre du bureau sans compte relié : signalé par la liste des membres (aucun compte relié)
        JsonNode list = read(mvc.perform(get(ROUTE).with(admin())).andExpect(status().isOk()));
        assertTrue(line(list, bertille).get("bureau").asBoolean());
        assertEquals(0, line(list, bertille).get("linkedAccounts").size());
        JsonNode alixAccounts = line(list, alix).get("linkedAccounts");
        assertEquals(1, alixAccounts.size());
        assertEquals("alix.compte@association.example", alixAccounts.get(0).get("username").asText());
        assertEquals("Compte d'Alix", alixAccounts.get(0).get("displayName").asText());

        // Le droit ne s'ouvre qu'au compte relié à un membre du bureau de la saison
        for (String other : List.of("bertille@association.example", "camille@association.example")) {
            send(put("/api/accounting-editors"), admin(), "{\"username\":\"" + other + "\",\"editor\":true}").andExpect(status().isBadRequest());
            assertFalse(Boolean.TRUE.equals(jdbc.queryForObject("SELECT accounting_editor FROM app_users WHERE username = ?", Boolean.class, other)));
        }
        accounts = read(send(put("/api/accounting-editors"), admin(), "{\"username\":\"alix.compte@association.example\",\"editor\":true}")
                .andExpect(status().isOk()));
        assertTrue(editor(accounts, "alix.compte@association.example").get("editor").asBoolean());
        // Un droit resté sur un compte qui n'est plus relié se retire toujours
        jdbc.update("UPDATE app_users SET accounting_editor = TRUE WHERE username = 'camille@association.example'");
        read(send(put("/api/accounting-editors"), admin(), "{\"username\":\"camille@association.example\",\"editor\":false}")
                .andExpect(status().isOk()));
        assertFalse(Boolean.TRUE.equals(jdbc.queryForObject("SELECT accounting_editor FROM app_users WHERE username = 'camille@association.example'", Boolean.class)));

        // L'ancienne route des fiches adhérents ne change ni la composition ni la comptabilité
        long adherent = jdbc.queryForObject("SELECT id FROM adherents WHERE last_name = 'Durand'", Long.class);
        String composition = bureauState();
        send(put("/api/adherents/" + adherent + "/bureau"), admin(), "{\"member\":true,\"function\":\"Présidente\"}")
                .andExpect(status().isOk());
        assertEquals(composition, bureauState());
        assertTrue(editor(read(mvc.perform(get("/api/accounting-editors").with(admin()))), "bertille@association.example").get("memberId").isNull());

        // Saison demandée : la même personne, au bureau ou non dans cette saison-là
        long past = pastSeason();
        long pastAlix = insertMember(past, "Alix", (long) alix, false, null);
        accounts = read(mvc.perform(get("/api/accounting-editors").param("seasonId", String.valueOf(past)).with(admin())));
        assertTrue(editor(accounts, "alix.compte@association.example").get("memberId").isNull());
        assertEquals("Alix", editor(accounts, "alix.compte@association.example").get("memberName").asText());
        jdbc.update("UPDATE members SET bureau = TRUE WHERE id = ?", pastAlix);
        accounts = read(mvc.perform(get("/api/accounting-editors").param("seasonId", String.valueOf(past)).with(admin())));
        assertEquals(pastAlix, editor(accounts, "alix.compte@association.example").get("memberId").asLong());
        JsonNode pastList = read(mvc.perform(get(ROUTE).param("seasonId", String.valueOf(past)).with(admin())));
        assertEquals("alix.compte@association.example", line(pastList, pastAlix).get("linkedAccounts").get(0).get("username").asText());
    }

    @Test
    void oldFunctionsAreRecalledUntilDismissedAndTheBureauReadsItsTeam() throws Exception {
        long alix = addMember("Alix", "MEMBRE");
        addMember("Bertille", "MEMBRE");
        addMember("Renfort d'un jour", "BENEVOLE");
        read(send(put(ROUTE + "/" + alix + "/bureau"), admin(), bureauBody(true, "Présidente")).andExpect(status().isOk()));
        jdbc.update("INSERT INTO adherents (season_id, last_name, first_name, role, bureau_function) "
                + "VALUES (?, 'Durand', 'Bertille', 'BUREAU', 'Trésorière')", season);
        jdbc.update("INSERT INTO adherents (season_id, last_name, first_name, role) VALUES (?, 'Martin', 'Alix', 'BUREAU')", season);
        jdbc.update("INSERT INTO adherents (season_id, last_name, first_name, role) VALUES (?, 'Petit', 'Odile', 'MEMBRE')", season);
        long past = pastSeason();
        jdbc.update("INSERT INTO adherents (season_id, last_name, first_name, role, bureau_function) "
                + "VALUES (?, 'Ancien', 'Paul', 'BUREAU', 'Secrétaire')", past);

        // Rappel des anciennes fonctions : administrateurs, lecture seule
        String legacy = ROUTE + "/bureau-legacy";
        for (RequestPostProcessor who : List.of(membre(), bureau())) {
            mvc.perform(get(legacy).with(who)).andExpect(status().isForbidden());
            send(put(legacy), who, "{\"dismissed\":true}").andExpect(status().isForbidden());
        }
        JsonNode recall = read(mvc.perform(get(legacy).with(admin())).andExpect(status().isOk()));
        assertFalse(recall.get("dismissed").asBoolean());
        List<String> names = new ArrayList<>();
        recall.get("members").forEach(m -> names.add(m.get("name").asText() + "|" + (m.get("function").isNull() ? "" : m.get("function").asText())));
        names.sort(String::compareTo);
        assertEquals(List.of("Durand Bertille|Trésorière", "Martin Alix|"), names);
        recall = read(mvc.perform(get(legacy).param("seasonId", String.valueOf(past)).with(admin())));
        assertEquals(1, recall.get("members").size());
        assertEquals("Ancien Paul", recall.get("members").get(0).get("name").asText());

        // Masqué : la liste rend vide ; le réglage se rétablit
        recall = read(send(put(legacy), admin(), "{\"dismissed\":true}").andExpect(status().isOk()));
        assertTrue(recall.get("dismissed").asBoolean());
        assertEquals(0, recall.get("members").size());
        recall = read(mvc.perform(get(legacy).with(admin())));
        assertTrue(recall.get("dismissed").asBoolean());
        assertEquals(0, recall.get("members").size());
        send(put(legacy), admin(), "{}").andExpect(status().isBadRequest());
        recall = read(send(put(legacy), admin(), "{\"dismissed\":false}").andExpect(status().isOk()));
        assertEquals(2, recall.get("members").size());

        // Suivi : le bureau lit les membres du bureau (sans donnée de compte) ; un simple membre, non
        account("alix.compte@association.example", "Compte d'Alix");
        link("alix.compte@association.example", "Alix", alix, true);
        mvc.perform(get("/api/members/bureau")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/members/bureau").with(membre())).andExpect(status().isForbidden());
        JsonNode team = read(mvc.perform(get("/api/members/bureau").with(bureau())).andExpect(status().isOk()));
        assertEquals(1, team.size());
        assertEquals(alix, team.get(0).get("id").asLong());
        assertEquals(alix, team.get(0).get("personId").asLong());
        assertEquals("Alix", team.get(0).get("name").asText());
        assertEquals("Présidente", team.get(0).get("function").asText());
        assertFalse(team.toString().contains("alix.compte"), team.toString());
        assertFalse(team.toString().contains("Bertille"));
        long pastBureau = insertMember(past, "Ancienne", null, true, "Secrétaire");
        team = read(mvc.perform(get("/api/members/bureau").param("seasonId", String.valueOf(past)).with(bureau())).andExpect(status().isOk()));
        assertEquals(1, team.size());
        assertEquals(pastBureau, team.get(0).get("id").asLong());
        assertEquals(pastBureau, team.get(0).get("personId").asLong());
    }
}
