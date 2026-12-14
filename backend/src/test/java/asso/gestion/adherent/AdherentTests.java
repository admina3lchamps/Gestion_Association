package asso.gestion.adherent;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import asso.gestion.model.Season;
import asso.gestion.repository.SeasonRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Onglet « Adhérents » : droits, données personnelles masquées, cotisation, saisons, historique et sauvegarde. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AdherentTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private SeasonRepository seasonRepository;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    private JsonNode create(String body) throws Exception {
        return json.readTree(mvc.perform(post("/api/adherents").with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private JsonNode list(RequestPostProcessor who, String query) throws Exception {
        return json.readTree(mvc.perform(get("/api/adherents" + query).with(who)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private static final String PNG = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==";

    /**
     * Issue #26 : un adhérent n'est jamais rapproché d'un membre ni d'un compte par son nom ou son adresse. Même s'il
     * porte exactement le nom d'un membre relié à un compte avec image, ou l'adresse d'un compte avec image, il n'a ni
     * personne ni compte tant que le bureau ne l'a pas relié à un membre.
     */
    @Test
    void adherentIsNeverLinkedByItsNameOrItsEmail() throws Exception {
        JsonNode first = create("{\"lastName\":\"Masson\",\"firstName\":\"Justine\",\"email\":\"justine@example.org\"}");
        long season = first.get("seasonId").asLong();
        jdbc.update("INSERT INTO app_users (username, display_name, last_seen, avatar) VALUES ('justine@example.org', 'Justine M.', CURRENT_TIMESTAMP, ?)", PNG);
        jdbc.update("INSERT INTO members (season_id, name, category, display_order) VALUES (?, 'Rose Lenoir', 'MEMBRE', 90)", season);
        long rose = personOf(season, "Rose Lenoir");
        jdbc.update("INSERT INTO app_users (username, display_name, last_seen, avatar) VALUES ('rose@association.example', 'Rose Lenoir', CURRENT_TIMESTAMP, ?)", PNG);
        jdbc.update("INSERT INTO user_member_links (username, member_name, person_id, updated_at, admin_confirmed, confirmed_by) "
                + "VALUES ('rose@association.example', 'Rose Lenoir', ?, CURRENT_TIMESTAMP, TRUE, 'admin')", rose);
        long clarisse = personOf(season, "Clarisse");
        jdbc.update("INSERT INTO app_users (username, display_name, last_seen, avatar) VALUES ('clarisse@association.example', 'Clarisse', CURRENT_TIMESTAMP, ?)", PNG);
        jdbc.update("INSERT INTO user_member_links (username, member_name, person_id, updated_at, admin_confirmed, confirmed_by) "
                + "VALUES ('clarisse@association.example', 'Clarisse', ?, CURRENT_TIMESTAMP, TRUE, 'admin')", clarisse);

        JsonNode rosePosted = create("{\"lastName\":\"Lenoir\",\"firstName\":\"Rose\",\"email\":\"rose@association.example\"}");
        assertTrue(rosePosted.get("personId").isNull(), "réponse de l'écriture : " + rosePosted);
        create("{\"lastName\":\"Rose\",\"firstName\":\"Lenoir\"}");
        create("{\"lastName\":\"Dupont\",\"firstName\":\"Clarisse\",\"role\":\"MEMBRE\"}");

        for (RequestPostProcessor who : List.of(bureau(), membre())) {
            for (JsonNode a : list(who, "?seasonId=" + season)) {
                assertTrue(a.get("personId").isNull(), "aucun lien deviné : " + a);
                assertFalse(a.has("avatarKey"), "plus d'image tirée de l'adresse : " + a);
            }
        }
    }

    /**
     * Le bureau (et les administrateurs) relie un adhérent à un membre de l'association, par l'identité de sa personne,
     * dans la fiche : pose, changement, effacement, inscrits dans l'Historique ; refus d'une personne inconnue, d'un
     * participant (bénévole), d'une personne déjà reliée à un autre adhérent de la saison, et d'un simple membre.
     */
    @Test
    void bureauLinksAnAdherentToAMemberOfTheAssociation() throws Exception {
        JsonNode first = create("{\"lastName\":\"Masson\",\"firstName\":\"Justine\"}");
        long season = first.get("seasonId").asLong();
        long clarisse = personOf(season, "Clarisse");
        long karine = personOf(season, "Karine");
        long cyril = personOf(season, "Cyril");
        assertEquals("BENEVOLE", jdbc.queryForObject("SELECT category FROM members WHERE season_id = ? AND name = 'Cyril'", String.class, season));

        // Pose à la création, réponse et liste (visible des membres : c'est un identifiant)
        JsonNode dupont = create("{\"lastName\":\"Dupont\",\"firstName\":\"Anne\",\"personId\":" + clarisse + "}");
        assertEquals(clarisse, dupont.get("personId").asLong());
        assertEquals("Clarisse", dupont.get("personName").asText());
        long id = dupont.get("id").asLong();
        assertEquals(clarisse, byName(list(membre(), "?seasonId=" + season), "Dupont").get("personId").asLong());
        assertEquals(clarisse, jdbc.queryForObject("SELECT person_id FROM adherents WHERE id = ?", Long.class, id));

        // Simple membre : refusé
        mvc.perform(put("/api/adherents/" + id).with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"lastName\":\"Dupont\",\"personId\":" + karine + "}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/adherents").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"lastName\":\"Autre\",\"personId\":" + karine + "}")).andExpect(status().isForbidden());

        // Personne inconnue, participant, déjà reliée à un autre adhérent de la saison : refus avec message
        long masson = first.get("id").asLong();
        for (long refused : new long[] {999_999L, cyril, clarisse}) {
            mvc.perform(put("/api/adherents/" + masson).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"lastName\":\"Masson\",\"personId\":" + refused + "}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").isNotEmpty());
        }
        mvc.perform(post("/api/adherents").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lastName\":\"Autre\",\"personId\":" + clarisse + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Dupont Anne")));
        assertNull(jdbc.queryForObject("SELECT person_id FROM adherents WHERE id = ?", Long.class, masson));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM adherents WHERE last_name = 'Autre'", Integer.class));

        // Changement par un administrateur, inscrit dans l'Historique avec le nom du membre
        mvc.perform(put("/api/adherents/" + id).with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lastName\":\"Dupont\",\"firstName\":\"Anne\",\"personId\":" + karine + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.personId").value(karine));
        JsonNode change = json.readTree(mvc.perform(get("/api/changes").with(admin())).andReturn().getResponse()
                .getContentAsString()).get(0);
        assertEquals("Adhérents : modification de « Dupont Anne »", change.get("label").asText());
        StringBuilder details = new StringBuilder();
        change.get("details").forEach(d -> details.append(d.asText()).append('\n'));
        assertTrue(details.toString().contains("membre de l'association : « Clarisse » → « Karine »"), details.toString());

        // La personne libérée se relie à un autre adhérent ; « aucun » efface le lien
        mvc.perform(put("/api/adherents/" + masson).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lastName\":\"Masson\",\"personId\":" + clarisse + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.personId").value(clarisse));
        mvc.perform(put("/api/adherents/" + id).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lastName\":\"Dupont\",\"firstName\":\"Anne\",\"personId\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.personId").isEmpty());
        assertNull(jdbc.queryForObject("SELECT person_id FROM adherents WHERE id = ?", Long.class, id));

        // La cotisation et l'import ne touchent pas au lien
        mvc.perform(put("/api/adherents/" + masson + "/fee").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"paid\":true}")).andExpect(status().isOk()).andExpect(jsonPath("$.personId").value(clarisse));
        mvc.perform(post("/api/adherents/import").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"adherents\":[{\"lastName\":\"Masson\",\"phone\":\"0600000000\"}]}")).andExpect(status().isOk());
        assertEquals(clarisse, jdbc.queryForObject("SELECT person_id FROM adherents WHERE id = ?", Long.class, masson));

        // Une personne reliée qui n'est plus membre de la saison reste en place quand on modifie le reste de la fiche
        jdbc.update("UPDATE adherents SET person_id = 424242 WHERE id = ?", id);
        mvc.perform(put("/api/adherents/" + id).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lastName\":\"Dupont\",\"phone\":\"0611111111\",\"personId\":424242}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.personId").value(424242));
    }

    private long personOf(long season, String name) {
        return jdbc.queryForObject("SELECT COALESCE(person_id, id) FROM members WHERE season_id = ? AND name = ?", Long.class, season, name);
    }

    private static JsonNode byName(JsonNode list, String lastName) {
        for (JsonNode a : list) {
            if (lastName.equals(a.get("lastName").asText())) {
                return a;
            }
        }
        throw new AssertionError(lastName + " absent : " + list);
    }

    @Test
    void bureauManagesAdherentsAndMembersOnlySeeNamesAndFee() throws Exception {
        JsonNode masson = create("{\"lastName\":\" Masson \",\"firstName\":\"Justine\",\"email\":\"justine@example.org\","
                + "\"phone\":\"06 39 98 56 78\",\"feeAmount\":15,\"comment\":\"Nouveau\"}");
        assertEquals("Masson", masson.get("lastName").asText());
        assertFalse(masson.get("feePaid").asBoolean());
        assertTrue(masson.get("feePaidAt").isNull());
        create("{\"lastName\":\"DUPONT\",\"firstName\":\"anne-MARIE\",\"feePaid\":true,\"feePaidAt\":\"2026-09-01\"}");

        // Tri par nom sans tenir compte de la casse ; saison en cours par défaut
        JsonNode full = list(bureau(), "");
        assertEquals("Dupont", full.get(0).get("lastName").asText(), "une majuscule au début");
        assertEquals("Anne-Marie", full.get(0).get("firstName").asText(), "prénom composé");
        assertEquals("2026-09-01", full.get(0).get("feePaidAt").asText());
        assertEquals("justine@example.org", full.get(1).get("email").asText());
        assertEquals(15.0, full.get(1).get("feeAmount").asDouble());

        // Membres : noms et cotisation payée ou non uniquement
        JsonNode names = list(membre(), "?seasonId=" + masson.get("seasonId").asLong());
        assertEquals(2, names.size());
        assertTrue(names.get(0).get("feePaid").asBoolean(), "cotisation visible des membres");
        JsonNode m = names.get(1);
        assertEquals("Justine", m.get("firstName").asText());
        assertFalse(m.get("feePaid").asBoolean());
        for (String field : new String[]{"email", "phone", "feePaidAt", "feeAmount", "comment", "updatedBy"}) {
            assertTrue(m.get(field).isNull(), field + " masqué");
        }

        // Écritures (et verrou d'édition) réservées au bureau
        long id = masson.get("id").asLong();
        mvc.perform(post("/api/adherents").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"lastName\":\"X\"}")).andExpect(status().isForbidden());
        mvc.perform(put("/api/adherents/" + id).with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"lastName\":\"X\"}")).andExpect(status().isForbidden());
        mvc.perform(put("/api/adherents/" + id + "/fee").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"paid\":true}")).andExpect(status().isForbidden());
        mvc.perform(delete("/api/adherents/" + id).with(membre()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(put("/api/locks/adherent/" + id).with(membre()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(put("/api/locks/adherent/" + id).with(bureau()).with(csrf())).andExpect(status().isOk());
        mvc.perform(delete("/api/locks/adherent/" + id).with(bureau()).with(csrf())).andExpect(status().isNoContent());

        // Modification, puis cotisation payée (date du jour) et de nouveau non payée
        mvc.perform(put("/api/adherents/" + id).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lastName\":\"Masson\",\"firstName\":\"Justine\",\"phone\":\"0639980000\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phone").value("0639980000"))
                .andExpect(jsonPath("$.email").isEmpty());
        mvc.perform(put("/api/adherents/" + id + "/fee").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paid\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.feePaid").value(true))
                .andExpect(jsonPath("$.feePaidAt").value(LocalDate.now(ZoneId.of("Europe/Paris")).toString()));
        mvc.perform(get("/api/changes").with(admin()))
                .andExpect(jsonPath("$[0].label").value("Adhérents : cotisation de « Masson Justine » payée"));
        mvc.perform(put("/api/adherents/" + id + "/fee").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paid\":false}"))
                .andExpect(jsonPath("$.feePaid").value(false))
                .andExpect(jsonPath("$.feePaidAt").isEmpty());

        // Annulation par l'historique (cotisation de nouveau payée), puis suppression
        JsonNode lastChange = json.readTree(mvc.perform(get("/api/changes").with(admin())).andReturn().getResponse()
                .getContentAsString()).get(0);
        assertTrue(lastChange.get("requiresBureau").asBoolean());
        mvc.perform(post("/api/changes/" + lastChange.get("id").asLong() + "/undo").with(admin()).with(csrf()))
                .andExpect(status().isOk());
        assertTrue(jdbc.queryForObject("SELECT fee_paid FROM adherents WHERE id = ?", Boolean.class, id));
        mvc.perform(delete("/api/adherents/" + id).with(bureau()).with(csrf())).andExpect(status().isNoContent());
        assertEquals(1, list(bureau(), "").size());
    }

    @Test
    void validationErrorsAreRejected() throws Exception {
        for (String body : new String[]{"{\"lastName\":\"  \"}", "{\"firstName\":\"Justine\"}",
                "{\"lastName\":\"" + "a".repeat(101) + "\"}", "{\"lastName\":\"Masson\",\"email\":\"pas-un-email\"}",
                "{\"lastName\":\"Masson\",\"feeAmount\":-5}", "{\"lastName\":\"Masson\",\"feeAmount\":1.234}"}) {
            mvc.perform(post("/api/adherents").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").isNotEmpty());
        }
        long id = create("{\"lastName\":\"Masson\"}").get("id").asLong();
        mvc.perform(put("/api/adherents/" + id + "/fee").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isBadRequest());
    }

    @Test
    void finishedSeasonIsReadOnly() throws Exception {
        Season old = seasonRepository.save(new Season(2020));
        mvc.perform(post("/api/adherents").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"seasonId\":" + old.getId() + ",\"lastName\":\"Masson\"}")).andExpect(status().isConflict());
        jdbc.update("INSERT INTO adherents (season_id, last_name) VALUES (?, 'Ancien')", old.getId());
        long id = jdbc.queryForObject("SELECT id FROM adherents WHERE last_name = 'Ancien'", Long.class);
        mvc.perform(put("/api/adherents/" + id + "/fee").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"paid\":true}")).andExpect(status().isConflict());
        mvc.perform(delete("/api/adherents/" + id).with(bureau()).with(csrf())).andExpect(status().isConflict());
        // Le lien avec un membre ne se pose pas non plus sur une saison terminée
        long clarisse = jdbc.queryForObject("SELECT COALESCE(person_id, id) FROM members WHERE name = 'Clarisse' ORDER BY id LIMIT 1", Long.class);
        mvc.perform(put("/api/adherents/" + id).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"lastName\":\"Ancien\",\"personId\":" + clarisse + "}")).andExpect(status().isConflict());
        assertNull(jdbc.queryForObject("SELECT person_id FROM adherents WHERE id = ?", Long.class, id));
        assertEquals(1, list(membre(), "?seasonId=" + old.getId()).size(), "consultation toujours possible");
    }

    @Test
    void nextSeasonCopiesAdherentsWithUnpaidFee() throws Exception {
        JsonNode masson = create("{\"lastName\":\"Masson\",\"email\":\"justine@example.org\",\"feePaid\":true,\"feeAmount\":15}");
        long clarisse = personOf(masson.get("seasonId").asLong(), "Clarisse");
        create("{\"lastName\":\"Dupont\",\"personId\":" + clarisse + "}");
        JsonNode season = json.readTree(mvc.perform(post("/api/seasons/next").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        JsonNode copied = list(bureau(), "?seasonId=" + season.get("id").asLong());
        assertEquals(2, copied.size());
        JsonNode copiedMasson = byName(copied, "Masson");
        assertEquals("justine@example.org", copiedMasson.get("email").asText());
        assertFalse(copiedMasson.get("feePaid").asBoolean());
        assertTrue(copiedMasson.get("feePaidAt").isNull());
        assertTrue(copiedMasson.get("feeAmount").isNull());
        assertTrue(copiedMasson.get("personId").isNull());
        assertEquals(clarisse, byName(copied, "Dupont").get("personId").asLong(), "le lien avec le membre est recopié");
        assertTrue(byName(list(bureau(), "?seasonId=1"), "Masson").get("feePaid").asBoolean(), "saison précédente inchangée");
    }

    @Test
    void backupIncludesAdherents() throws Exception {
        JsonNode masson = create("{\"lastName\":\"Masson\",\"feeAmount\":12.5}");
        long clarisse = personOf(masson.get("seasonId").asLong(), "Clarisse");
        mvc.perform(put("/api/adherents/" + masson.get("id").asLong()).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"lastName\":\"Masson\",\"feeAmount\":12.5,\"personId\":" + clarisse + "}")).andExpect(status().isOk());
        String exported = mvc.perform(post("/api/backup/export").with(admin()).with(csrf())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode rows = json.readTree(exported).get("tables").get("adherents");
        assertEquals(1, rows.size());
        assertEquals(clarisse, rows.get(0).get("person_id").asLong(), "lien sauvegardé");
        jdbc.update("DELETE FROM adherents");
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(exported)).andExpect(status().isOk());
        assertEquals(12.5, list(bureau(), "").get(0).get("feeAmount").asDouble());
        assertEquals(clarisse, list(bureau(), "").get(0).get("personId").asLong(), "lien restauré");
        // Compteur d'identifiants recalé après l'import : un nouvel ajout ne heurte pas l'identifiant importé
        create("{\"lastName\":\"Durand\"}");
        assertEquals(2, list(bureau(), "").size());

        // Sauvegarde d'avant V65 (sans la colonne person_id) : se restaure, sans lien
        tools.jackson.databind.node.ObjectNode file = (tools.jackson.databind.node.ObjectNode) json.readTree(exported);
        ((tools.jackson.databind.node.ObjectNode) file.get("tables").get("adherents").get(0)).remove("person_id");
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(file.toString())).andExpect(status().isOk());
        JsonNode restored = list(bureau(), "");
        assertEquals(1, restored.size());
        assertTrue(restored.get(0).get("personId").isNull());
    }

    @Test
    void importAddsNewAdherentsAndUpdatesExistingOnes() throws Exception {
        create("{\"lastName\":\"Masson\",\"firstName\":\"Marie\",\"phone\":\"0639980000\"}");
        String body = """
                {"adherents":[
                  {"lastName":"masson","firstName":"MARIE","email":"marie@messagerie.example","feePaid":true},
                  {"lastName":"Dupont","firstName":"Bruno","feeAmount":15}]}""";
        mvc.perform(post("/api/adherents/import").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isForbidden());
        JsonNode result = json.readTree(mvc.perform(post("/api/adherents/import").with(bureau()).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(1, result.get("created").asInt());
        assertEquals(1, result.get("updated").asInt());
        JsonNode list = json.readTree(mvc.perform(get("/api/adherents").with(bureau())).andReturn().getResponse().getContentAsString());
        assertEquals(2, list.size());
        JsonNode marie = list.get(1);
        assertEquals("Masson", marie.get("lastName").asText());
        assertEquals("marie@messagerie.example", marie.get("email").asText());
        assertEquals("0639980000", marie.get("phone").asText(), "colonne vide : valeur existante conservée");
        assertTrue(marie.get("feePaid").asBoolean());

        // Une ligne invalide : rien n'est importé, le numéro de ligne du fichier est indiqué
        String bad = mvc.perform(post("/api/adherents/import").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"adherents\":[{\"lastName\":\"Petit\"},{\"lastName\":\"Durand\",\"email\":\"pas-un-mail\"}]}"))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertTrue(bad.contains("Ligne 3"), bad);
        assertEquals(2, json.readTree(mvc.perform(get("/api/adherents").with(bureau())).andReturn().getResponse().getContentAsString()).size());
    }

    @Test
    void roleAndBureauFunctionAreSavedAndVisibleToMembers() throws Exception {
        JsonNode plain = create("{\"lastName\":\"Simple\"}");
        assertEquals("ADHERENT", plain.get("role").asText(), "statut par défaut");
        JsonNode pres = create("{\"lastName\":\"Durand\",\"role\":\"bureau\",\"bureauFunction\":\" Présidente \"}");
        assertEquals("BUREAU", pres.get("role").asText());
        assertEquals("Présidente", pres.get("bureauFunction").asText());
        // La fonction n'a de sens que pour le bureau
        JsonNode member = create("{\"lastName\":\"Petit\",\"role\":\"MEMBRE\",\"bureauFunction\":\"Trésorier\"}");
        assertTrue(member.get("bureauFunction").isNull());
        mvc.perform(post("/api/adherents").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"lastName\":\"X\",\"role\":\"ROI\"}")).andExpect(status().isBadRequest());

        JsonNode seen = list(membre(), "");
        JsonNode durand = seen.get(0);
        assertEquals("Durand", durand.get("lastName").asText());
        assertEquals("BUREAU", durand.get("role").asText(), "statut visible des membres");
        assertEquals("Présidente", durand.get("bureauFunction").asText());

        // Import : colonne statut vide → statut conservé
        mvc.perform(post("/api/adherents/import").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"adherents\":[{\"lastName\":\"Durand\"},{\"lastName\":\"Simple\",\"role\":\"MEMBRE\"}]}"))
                .andExpect(status().isOk());
        assertEquals("BUREAU", jdbc.queryForObject("SELECT role FROM adherents WHERE last_name = 'Durand'", String.class));
        assertEquals("Présidente", jdbc.queryForObject("SELECT bureau_function FROM adherents WHERE last_name = 'Durand'", String.class));
        assertEquals("MEMBRE", jdbc.queryForObject("SELECT role FROM adherents WHERE last_name = 'Simple'", String.class));
    }

    @Test
    void administratorsManageTheBureauComposition() throws Exception {
        long id = create("{\"lastName\":\"Durand\",\"firstName\":\"Alice\",\"phone\":\"06 39 98 03 04\",\"feePaid\":true,\"role\":\"ADHERENT\"}").get("id").asLong();
        String url = "/api/adherents/" + id + "/bureau";

        // Réservé aux administrateurs : ni un membre ni le bureau
        for (RequestPostProcessor who : List.of(membre(), bureau())) {
            mvc.perform(put(url).with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"member\":true,\"function\":\"Présidente\"}")).andExpect(status().isForbidden());
        }
        assertEquals("ADHERENT", jdbc.queryForObject("SELECT role FROM adherents WHERE id = ?", String.class, id));

        // Ajout au bureau avec une fonction : les autres champs de la fiche ne changent pas
        JsonNode added = json.readTree(mvc.perform(put(url).with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"member\":true,\"function\":\"  Présidente \"}")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("BUREAU", added.get("role").asText());
        assertEquals("Présidente", added.get("bureauFunction").asText());
        assertEquals("06 39 98 03 04", added.get("phone").asText());
        assertTrue(added.get("feePaid").asBoolean());
        // Visible de tous les membres
        assertTrue(list(membre(), "").toString().contains("Présidente"));

        // Changement de fonction, puis valeurs refusées
        mvc.perform(put(url).with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"member\":true,\"function\":\"Trésorière\"}")).andExpect(status().isOk());
        assertEquals("Trésorière", jdbc.queryForObject("SELECT bureau_function FROM adherents WHERE id = ?", String.class, id));
        mvc.perform(put(url).with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"function\":\"x\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put(url).with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"member\":true,\"function\":\"" + "a".repeat(101) + "\"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/adherents/999999/bureau").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"member\":true}")).andExpect(status().is4xxClientError());

        // Retrait : la personne redevient membre actif, sans fonction
        JsonNode removed = json.readTree(mvc.perform(put(url).with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"member\":false,\"function\":\"ignorée\"}")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("MEMBRE", removed.get("role").asText());
        assertTrue(removed.get("bureauFunction").isNull());

        // Historique : ajout, fonction, retrait
        List<String> labels = jdbc.queryForList("SELECT label FROM change_log WHERE label LIKE 'Bureau :%' ORDER BY id", String.class);
        assertEquals(List.of("Bureau : ajout de « Durand Alice »", "Bureau : fonction de « Durand Alice »", "Bureau : retrait de « Durand Alice »"), labels);
    }

    @Test
    void importWithoutFeeColumnKeepsFeeAndPaidWithoutDateKeepsPaymentDate() throws Exception {
        create("{\"lastName\":\"Durand\",\"feePaid\":true,\"feePaidAt\":\"2026-09-01\"}");
        // Pas de colonne cotisation (feePaid absent), puis « oui » sans date : payée le 01/09 dans les deux cas
        for (String row : java.util.List.of("{\"lastName\":\"Durand\",\"phone\":\"0639980304\"}", "{\"lastName\":\"Durand\",\"feePaid\":true}")) {
            mvc.perform(post("/api/adherents/import").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"adherents\":[" + row + "]}")).andExpect(status().isOk());
            assertTrue(jdbc.queryForObject("SELECT fee_paid FROM adherents WHERE last_name = 'Durand'", Boolean.class));
            assertEquals("2026-09-01", jdbc.queryForObject("SELECT fee_paid_at FROM adherents WHERE last_name = 'Durand'", java.sql.Date.class).toString());
        }
        // « non » dans le fichier : cotisation remise à non payée
        mvc.perform(post("/api/adherents/import").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"adherents\":[{\"lastName\":\"Durand\",\"feePaid\":false}]}")).andExpect(status().isOk());
        assertFalse(jdbc.queryForObject("SELECT fee_paid FROM adherents WHERE last_name = 'Durand'", Boolean.class));
    }
}
