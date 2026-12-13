package asso.gestion.gym;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.io.ByteArrayOutputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Onglet « Gym » : accès réservé au bureau, participants et paiements, séances, import Excel, sauvegarde. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class GymTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor membre() {
        return user("alice").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    private JsonNode send(MockHttpServletRequestBuilder request, String body) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return json.readTree(mvc.perform(request.with(bureau()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    @Test
    void gymIsReservedToBureauAndTracksParticipantsPaymentsAndSessions() throws Exception {
        // Données personnelles : même la lecture est refusée aux membres hors bureau
        mvc.perform(get("/api/gym").with(membre())).andExpect(status().isForbidden());
        mvc.perform(post("/api/gym/participants").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"lastName\":\"Durand\"}")).andExpect(status().isForbidden());
        assertEquals(0, send(get("/api/gym"), null).get("participants").size());

        // Participant et deux paiements : le total payé est la somme
        JsonNode overview = send(post("/api/gym/participants"),
                "{\"lastName\":\"DURAND\",\"firstName\":\"Marie\",\"email\":\"marie@example.org\",\"feeDue\":80,"
                        + "\"medicalCertificate\":true,\"certificateDate\":\"2026-09-04\"}");
        long id = overview.get("participants").get(0).get("id").asLong();
        send(post("/api/gym/participants/" + id + "/payments"), "{\"amount\":50,\"mode\":\"CHEQUE\",\"paidOn\":\"2026-09-10\"}");
        overview = send(post("/api/gym/participants/" + id + "/payments"), "{\"amount\":30,\"mode\":\"CHEQUE_VACANCES\"}");
        JsonNode marie = overview.get("participants").get(0);
        assertEquals(80, marie.get("totalPaid").asDouble());
        assertEquals(2, marie.get("payments").size());
        mvc.perform(post("/api/gym/participants/" + id + "/payments").with(bureau()).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":10,\"mode\":\"BITCOIN\"}"))
                .andExpect(status().isBadRequest());
        overview = send(delete("/api/gym/payments/" + marie.get("payments").get(1).get("id").asLong()), null);
        assertEquals(50, overview.get("participants").get(0).get("totalPaid").asDouble());

        // Séances hebdomadaires : une par semaine, sans doublon si la série est relancée
        overview = send(post("/api/gym/sessions/series"), "{\"from\":\"2026-09-17\",\"to\":\"2026-10-15\",\"label\":\"Cours\"}");
        assertEquals(5, overview.get("sessions").size());
        overview = send(post("/api/gym/sessions/series"), "{\"from\":\"2026-10-01\",\"to\":\"2026-10-22\"}");
        assertEquals(6, overview.get("sessions").size());
        long sessionId = overview.get("sessions").get(0).get("id").asLong();
        overview = send(put("/api/gym/sessions/" + sessionId), "{\"sessionDate\":\"2026-09-17\",\"cancelled\":true,\"note\":\"Salle indisponible\"}");
        assertTrue(overview.get("sessions").get(0).get("cancelled").asBoolean());

        // Le compte de la Gym a été retiré de l'application (ses anciennes lignes restent en base et dans la sauvegarde)
        mvc.perform(post("/api/gym/ledger").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"label\":\"Solde précédent\",\"credit\":562.63}")).andExpect(status().isNotFound());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM gym_ledger_entries", Integer.class));
        assertFalse(overview.has("ledger"));

        // Supprimer le participant supprime ses paiements ; la sauvegarde contient les tables de la Gym
        JsonNode backup = json.readTree(mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(1, backup.get("tables").get("gym_payments").size());
        assertEquals(6, backup.get("tables").get("gym_sessions").size());
        send(delete("/api/gym/participants/" + id), null);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM gym_payments", Integer.class));
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(backup))).andExpect(status().isOk());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM gym_payments", Integer.class));
    }

    @Test
    void activityListContainsLegacyGym() throws Exception {
        JsonNode activities = json.readTree(mvc.perform(get("/api/gym/activities").with(bureau()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(1, activities.size());
        JsonNode gym = activities.get(0);
        assertEquals("Gym", gym.get("name").asText());
        assertTrue(gym.get("active").asBoolean());
        assertTrue(gym.get("legacyStorage").asBoolean());
        long id = gym.get("id").asLong();

        mvc.perform(put("/api/gym/activities/" + id).with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}"))
                .andExpect(status().isBadRequest());
        mvc.perform(delete("/api/gym/activities/" + id).with(bureau()).with(csrf()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void bureauCanCreateRenameAndArchiveActivity() throws Exception {
        JsonNode created = json.readTree(mvc.perform(post("/api/gym/activities").with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Pilates\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long id = created.get("id").asLong();
        assertEquals("Pilates", created.get("name").asText());
        assertTrue(created.get("active").asBoolean());
        assertFalse(created.get("legacyStorage").asBoolean());
        mvc.perform(post("/api/gym/activities").with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"pIlAtEs\"}"))
                .andExpect(status().isBadRequest());

        JsonNode renamed = json.readTree(mvc.perform(put("/api/gym/activities/" + id).with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Yoga\",\"displayOrder\":1}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("Yoga", renamed.get("name").asText());
        assertEquals(1, renamed.get("displayOrder").asInt());

        JsonNode archived = json.readTree(mvc.perform(put("/api/gym/activities/" + id).with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertFalse(archived.get("active").asBoolean());
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM change_log_row WHERE table_name = 'gym_activities'", Integer.class));

        JsonNode backup = json.readTree(mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(2, backup.get("tables").get("gym_activities").size());
        assertEquals("Yoga", backup.get("tables").get("gym_activities").get(1).get("name").asText());
        mvc.perform(delete("/api/gym/activities/" + id).with(bureau()).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(backup)))
                .andExpect(status().isOk());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM gym_activities WHERE name = 'Yoga'", Integer.class));
    }

    @Test
    void memberCannotManageActivities() throws Exception {
        mvc.perform(get("/api/gym/activities").with(membre())).andExpect(status().isForbidden());
        mvc.perform(post("/api/gym/activities").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Yoga\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/gym/activities/1").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Yoga\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/gym/activities/1").with(membre()).with(csrf())).andExpect(status().isForbidden());
    }

    @Test
    void emptyActivityCanBeDeleted() throws Exception {
        JsonNode created = json.readTree(mvc.perform(post("/api/gym/activities").with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Yoga\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long id = created.get("id").asLong();

        mvc.perform(delete("/api/gym/activities/" + id).with(bureau()).with(csrf()))
                .andExpect(status().isNoContent());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM gym_activities WHERE id = ?", Integer.class, id));
    }

    @Test
    void activityWithDataCannotBeDeleted() throws Exception {
        JsonNode created = json.readTree(mvc.perform(post("/api/gym/activities").with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Pilates\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long activityId = created.get("id").asLong();
        send(post("/api/gym/participants").param("activityId", String.valueOf(activityId)), "{\"lastName\":\"Durand\"}");
        send(post("/api/gym/sessions").param("activityId", String.valueOf(activityId)),
                "{\"sessionDate\":\"2026-09-17\",\"label\":\"Cours\"}");

        mvc.perform(delete("/api/gym/activities/" + activityId).with(bureau()).with(csrf()))
                .andExpect(status().isBadRequest());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM gym_activity_participants WHERE activity_id = ?",
                Integer.class, activityId));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM gym_activity_sessions WHERE activity_id = ?",
                Integer.class, activityId));
    }

    @Test
    void activityDataIsIsolatedIncludingCollidingRowIds() throws Exception {
        long activityId = json.readTree(mvc.perform(post("/api/gym/activities").with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Pilates\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();

        JsonNode legacy = send(post("/api/gym/participants"), "{\"lastName\":\"Legacy\"}");
        JsonNode activity = send(post("/api/gym/participants").param("activityId", String.valueOf(activityId)),
                "{\"lastName\":\"Pilates\"}");
        long legacyParticipant = legacy.get("participants").get(0).get("id").asLong();
        long activityParticipant = activity.get("participants").get(0).get("id").asLong();
        assertEquals(legacyParticipant, activityParticipant, "les identifiants peuvent coïncider dans les deux stockages");
        assertEquals(activityId, activity.get("activityId").asLong());

        legacy = send(post("/api/gym/participants/" + legacyParticipant + "/payments"),
                "{\"amount\":25,\"mode\":\"CHEQUE\"}");
        activity = send(post("/api/gym/participants/" + activityParticipant + "/payments")
                        .param("activityId", String.valueOf(activityId)),
                "{\"amount\":40,\"mode\":\"VIREMENT\"}");
        long legacyPayment = legacy.get("participants").get(0).get("payments").get(0).get("id").asLong();
        long activityPayment = activity.get("participants").get(0).get("payments").get(0).get("id").asLong();
        assertEquals(legacyPayment, activityPayment);

        legacy = send(post("/api/gym/sessions"), "{\"sessionDate\":\"2026-09-17\",\"label\":\"Legacy\"}");
        activity = send(post("/api/gym/sessions").param("activityId", String.valueOf(activityId)),
                "{\"sessionDate\":\"2026-09-17\",\"label\":\"Pilates\"}");
        long legacySession = legacy.get("sessions").get(0).get("id").asLong();
        long activitySession = activity.get("sessions").get(0).get("id").asLong();
        assertEquals(legacySession, activitySession);

        send(delete("/api/gym/payments/" + activityPayment).param("activityId", String.valueOf(activityId)), null);
        send(delete("/api/gym/participants/" + activityParticipant).param("activityId", String.valueOf(activityId)), null);
        send(delete("/api/gym/sessions/" + activitySession).param("activityId", String.valueOf(activityId)), null);
        JsonNode legacyOverview = send(get("/api/gym"), null);
        JsonNode activityOverview = send(get("/api/gym").param("activityId", String.valueOf(activityId)), null);
        assertEquals("Legacy", legacyOverview.get("participants").get(0).get("lastName").asText());
        assertEquals(1, legacyOverview.get("participants").get(0).get("payments").size());
        assertEquals(1, legacyOverview.get("sessions").size());
        assertEquals(0, activityOverview.get("participants").size());
        assertEquals(0, activityOverview.get("sessions").size());
    }

    /**
     * Issue #24 : enregistrer la fiche d'un participant (participant importé, paiement sans date, sans date de
     * naissance) renvoyait une erreur 500. Fiche modifiée dans l'activité historique et dans une autre activité, sans
     * toucher le participant de même identifiant de l'autre stockage.
     */
    @Test
    void participantSheetIsSavedInEachActivityStorage() throws Exception {
        long activityId = json.readTree(mvc.perform(post("/api/gym/activities").with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Pilates\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
        MockMultipartFile csv = new MockMultipartFile("file", "liste.csv", "text/csv",
                "Nom;Prénom;Total payé\nDurand;Léa;80\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        JsonNode imported = json.readTree(mvc.perform(multipart("/api/gym/import").file(csv).with(bureau()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("overview");
        JsonNode lea = imported.get("participants").get(0);
        assertTrue(lea.get("payments").get(0).get("paidOn").isNull(), "paiement importé sans date");
        long legacyParticipant = lea.get("id").asLong();
        long activityParticipant = send(post("/api/gym/participants").param("activityId", String.valueOf(activityId)),
                "{\"lastName\":\"Martin\",\"feeDue\":60}").get("participants").get(0).get("id").asLong();
        assertEquals(legacyParticipant, activityParticipant, "les identifiants coïncident dans les deux stockages");

        String sheet = "{\"lastName\":\"Durand\",\"firstName\":\"Léa\",\"phone\":\"\",\"email\":\"\",\"address\":\"\","
                + "\"city\":\"\",\"birthDate\":null,\"registrationForm\":true,\"medicalCertificate\":false,"
                + "\"certificateDate\":null,\"feeDue\":80,\"insuranceAmount\":23.45,\"coach\":false,\"comment\":\"\"}";
        JsonNode saved = send(put("/api/gym/participants/" + legacyParticipant), sheet).get("participants").get(0);
        assertTrue(saved.get("registrationForm").asBoolean());
        assertEquals(23.45, saved.get("insuranceAmount").asDouble());
        assertEquals(80, saved.get("totalPaid").asDouble());

        JsonNode other = send(put("/api/gym/participants/" + activityParticipant)
                        .param("activityId", String.valueOf(activityId)),
                "{\"lastName\":\"Martin\",\"firstName\":\"Paul\",\"feeDue\":65,\"registrationForm\":true}")
                .get("participants").get(0);
        assertEquals("Paul", other.get("firstName").asText());
        assertEquals(65, other.get("feeDue").asDouble());
        assertEquals("Léa", jdbc.queryForObject("SELECT first_name FROM gym_participants WHERE id = ?",
                String.class, legacyParticipant), "l'autre stockage n'est pas touché");
    }

    @Test
    void legacyRoutesWithoutActivityIdUseOnlyGym() throws Exception {
        long activityId = json.readTree(mvc.perform(post("/api/gym/activities").with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Pilates\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
        JsonNode created = send(post("/api/gym/participants"), "{\"lastName\":\"Legacy\"}");
        long legacyId = jdbc.queryForObject("SELECT id FROM gym_activities WHERE legacy_storage = TRUE", Long.class);

        assertEquals(legacyId, created.get("activityId").asLong());
        assertEquals("Legacy", send(get("/api/gym"), null).get("participants").get(0).get("lastName").asText());
        assertEquals(0, send(get("/api/gym").param("activityId", String.valueOf(activityId)), null)
                .get("participants").size());
    }

    @Test
    void activityHistoryNamesTheActivityAndUndoStaysInItsStorage() throws Exception {
        long activityId = json.readTree(mvc.perform(post("/api/gym/activities").with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Pilates\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
        long legacyParticipant = send(post("/api/gym/participants"), "{\"lastName\":\"Legacy\"}")
                .get("participants").get(0).get("id").asLong();
        long activityParticipant = send(post("/api/gym/participants").param("activityId", String.valueOf(activityId)),
                "{\"lastName\":\"Pilates\"}").get("participants").get(0).get("id").asLong();
        assertEquals(legacyParticipant, activityParticipant);

        JsonNode history = json.readTree(mvc.perform(get("/api/changes").with(admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertTrue(history.toString().contains("Pilates"), history.toString());
        long changeId = jdbc.queryForObject("SELECT MAX(change_id) FROM change_log_row "
                + "WHERE table_name = 'gym_activity_participants' AND row_id = ?", Long.class, activityParticipant);
        mvc.perform(post("/api/changes/" + changeId + "/undo").with(admin()).with(csrf()))
                .andExpect(status().isOk());

        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM gym_participants WHERE id = ?",
                Integer.class, legacyParticipant));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM gym_activity_participants "
                + "WHERE id = ? AND activity_id = ?", Integer.class, activityParticipant, activityId));
    }

    @Test
    void activityImportAndExportStayScopedToTheSelectedActivity() throws Exception {
        long activityId = json.readTree(mvc.perform(post("/api/gym/activities").with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Pilates\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
        send(post("/api/gym/participants"), "{\"lastName\":\"Legacy\"}");
        MockMultipartFile csv = new MockMultipartFile("file", "liste.csv", "text/csv",
                "Nom;Prénom\nPilates;Jean\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        JsonNode imported = json.readTree(mvc.perform(multipart("/api/gym/import").file(csv)
                        .param("activityId", String.valueOf(activityId)).with(bureau()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(1, imported.get("created").asInt());
        assertEquals("Legacy", send(get("/api/gym"), null).get("participants").get(0).get("lastName").asText());
        assertEquals("Pilates", send(get("/api/gym").param("activityId", String.valueOf(activityId)), null)
                .get("participants").get(0).get("lastName").asText());

        byte[] exported = mvc.perform(get("/api/gym/export").param("activityId", String.valueOf(activityId)).with(bureau()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (Workbook workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(exported))) {
            Sheet participants = workbook.getSheet("Participants");
            assertEquals(1, participants.getLastRowNum());
            assertEquals("Pilates", participants.getRow(1).getCell(0).getStringCellValue());
        }
    }

    @Test
    void archivedActivityIsReadableButReadOnly() throws Exception {
        long activityId = json.readTree(mvc.perform(post("/api/gym/activities").with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Pilates\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
        send(post("/api/gym/participants").param("activityId", String.valueOf(activityId)),
                "{\"lastName\":\"Durand\"}");
        mvc.perform(put("/api/gym/activities/" + activityId).with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}"))
                .andExpect(status().isOk());

        JsonNode archived = send(get("/api/gym").param("activityId", String.valueOf(activityId)), null);
        assertEquals(1, archived.get("participants").size());
        assertFalse(archived.get("activities").get(1).get("active").asBoolean());
        mvc.perform(post("/api/gym/participants").param("activityId", String.valueOf(activityId))
                        .with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"lastName\":\"Autre\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void backupRestoresEachActivityIndependently() throws Exception {
        long activityId = json.readTree(mvc.perform(post("/api/gym/activities").with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Pilates\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
        long legacyParticipant = send(post("/api/gym/participants"), "{\"lastName\":\"Legacy\"}")
                .get("participants").get(0).get("id").asLong();
        long activityParticipant = send(post("/api/gym/participants").param("activityId", String.valueOf(activityId)),
                "{\"lastName\":\"Pilates\"}").get("participants").get(0).get("id").asLong();
        assertEquals(legacyParticipant, activityParticipant);
        send(post("/api/gym/participants/" + legacyParticipant + "/payments"),
                "{\"amount\":25,\"mode\":\"CHEQUE\"}");
        send(post("/api/gym/participants/" + activityParticipant + "/payments").param("activityId", String.valueOf(activityId)),
                "{\"amount\":40,\"mode\":\"VIREMENT\"}");
        send(post("/api/gym/sessions"), "{\"sessionDate\":\"2026-09-17\",\"label\":\"Legacy\"}");
        send(post("/api/gym/sessions").param("activityId", String.valueOf(activityId)),
                "{\"sessionDate\":\"2026-09-18\",\"label\":\"Pilates\"}");
        JsonNode backup = json.readTree(mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());

        for (String table : List.of("gym_activity_payments", "gym_activity_sessions", "gym_activity_participants",
                "gym_activities", "gym_payments", "gym_sessions", "gym_participants")) {
            jdbc.update("DELETE FROM " + table);
        }
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(backup)))
                .andExpect(status().isOk());

        assertEquals("Legacy", send(get("/api/gym"), null).get("participants").get(0).get("lastName").asText());
        JsonNode restored = send(get("/api/gym").param("activityId", String.valueOf(activityId)), null);
        assertEquals("Pilates", restored.get("participants").get(0).get("lastName").asText());
        assertEquals(activityId, restored.get("activityId").asLong());
        assertEquals(1, restored.get("participants").get(0).get("payments").size());
        assertEquals(1, restored.get("sessions").size());
        assertEquals("Pilates", restored.get("sessions").get(0).get("label").asText());
        JsonNode legacy = send(get("/api/gym"), null);
        assertEquals(1, legacy.get("participants").get(0).get("payments").size());
        assertEquals(1, legacy.get("sessions").size());
        assertEquals("Legacy", legacy.get("sessions").get(0).get("label").asText());
    }

    @Test
    void excelListIsImportedOnceWithPaymentsAndBirthDates() throws Exception {
        byte[] xls;
        try (Workbook wb = new HSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            // Feuille des dates de naissance placée avant la liste : la liste principale doit rester prioritaire
            Sheet dn = wb.createSheet("DN");
            row(dn, 0, "NOM", "Prénom", "D N", "Assurance");
            row(dn, 1, "DURAND", "Marie", "10/10/1984", 19.4);
            row(dn, 2, "ANCIEN", "Justine", "01/02/1970", 19.4);
            Sheet list = wb.createSheet("Liste");
            row(list, 0, "", "NOM", "Prénom", "Tel", "Email", "Lieu dit", "Commune", "B Adh", "Certificat \nMédical", "Date",
                    "Total \npayé", "Assurance\nUFOLEP", "Mode \nPMT");
            row(list, 1, 1, "DURAND", "Marie", "06 39 98 00 01", "marie@example.org", "Lieu-dit", "VILLE-A", "oui", "oui",
                    "04/09/2026", 80, 23.45, "CHQ");
            row(list, 2, 2, "PETIT", "Luc", "06 39 98 00 02", "luc@example.org", "", "VILLE-B", "oui", "non", "", "60-15", 23.45, "CHQ V");
            row(list, 3, 3, "MASSON", "Fred", "", "", "", "", "oui", "oui", "", 0, 23.45, "COACH");
            row(list, 4, 4, "ROUX", "Anne", "", "", "", "", "oui", "non", "", 80, 23.45, "VIR ");
            row(list, 5, "", "TOTAL", "", "", "", "", "", "", "", "", 205, 93.8, "");
            wb.write(out);
            xls = out.toByteArray();
        }
        MockMultipartFile file = new MockMultipartFile("file", "liste Gym.xls", "application/vnd.ms-excel", xls);

        mvc.perform(multipart("/api/gym/import").file(file).with(membre()).with(csrf())).andExpect(status().isForbidden());
        JsonNode result = json.readTree(mvc.perform(multipart("/api/gym/import").file(file).with(bureau()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(4, result.get("created").asInt(), "ligne TOTAL ignorée, feuille DN sans nouveau participant");
        assertEquals(3, result.get("payments").asInt(), "pas de paiement pour l'animateur");
        assertTrue(result.get("warnings").toString().contains("60-15"), result.get("warnings").toString());

        JsonNode participants = result.get("overview").get("participants");
        JsonNode marie = find(participants, "DURAND");
        assertEquals("1984-10-10", marie.get("birthDate").asText());
        assertEquals("2026-09-04", marie.get("certificateDate").asText());
        assertEquals(23.45, marie.get("insuranceAmount").asDouble(), "assurance de la liste principale, pas de la feuille DN");
        assertEquals("CHEQUE", marie.get("payments").get(0).get("mode").asText());
        assertEquals(80, marie.get("feeDue").asDouble());
        assertEquals("CHEQUE_VACANCES", find(participants, "PETIT").get("payments").get(0).get("mode").asText());
        assertEquals(45, find(participants, "PETIT").get("totalPaid").asDouble());
        assertTrue(find(participants, "MASSON").get("coach").asBoolean());
        assertEquals(0, find(participants, "MASSON").get("feeDue").asDouble());
        assertEquals("VIREMENT", find(participants, "ROUX").get("payments").get(0).get("mode").asText());

        // Export Excel (bureau) : quatre feuilles ; la feuille Participants se réimporte telle quelle
        mvc.perform(get("/api/gym/export").with(membre())).andExpect(status().isForbidden());
        byte[] exported = mvc.perform(get("/api/gym/export").with(bureau())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        try (Workbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(exported))) {
            assertEquals(3, wb.getNumberOfSheets());
            assertNull(wb.getSheet("Compte"), "le compte de la Gym n'est plus exporté");
            Sheet sheet = wb.getSheet("Participants");
            assertEquals(4, sheet.getLastRowNum());
            assertEquals("DURAND", sheet.getRow(1).getCell(0).getStringCellValue());
            assertEquals(80, sheet.getRow(1).getCell(11).getNumericCellValue());
            assertEquals("Animateur", sheet.getRow(2).getCell(14).getStringCellValue());
            assertEquals(3, wb.getSheet("Paiements").getLastRowNum());
        }
        JsonNode reimport = json.readTree(mvc.perform(multipart("/api/gym/import")
                        .file(new MockMultipartFile("file", "gym-export.xlsx", GymExportService.CONTENT_TYPE, exported)).with(bureau()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(0, reimport.get("created").asInt());
        assertEquals(4, reimport.get("updated").asInt());
        assertEquals(0, reimport.get("payments").asInt());
        assertTrue(find(reimport.get("overview").get("participants"), "MASSON").get("coach").asBoolean());

        // Second import du même fichier : mise à jour, aucun paiement en double
        result = json.readTree(mvc.perform(multipart("/api/gym/import").file(file).with(bureau()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(0, result.get("created").asInt());
        assertEquals(4, result.get("updated").asInt());
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM gym_payments", Integer.class));

        // Fichier CSV (séparateur « ; ») et fichier illisible
        MockMultipartFile csv = new MockMultipartFile("file", "gym.csv", "text/csv",
                "Nom;Prénom;Total payé;Mode PMT\nBLANC;Zoé;80;CHQ\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        result = json.readTree(mvc.perform(multipart("/api/gym/import").file(csv).with(bureau()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(1, result.get("created").asInt());
        mvc.perform(multipart("/api/gym/import").file(new MockMultipartFile("file", "x.xls", "application/vnd.ms-excel",
                "pas un classeur".getBytes())).with(bureau()).with(csrf())).andExpect(status().isBadRequest());
    }

    private static void row(Sheet sheet, int index, Object... values) {
        Row row = sheet.createRow(index);
        for (int i = 0; i < values.length; i++) {
            if (values[i] instanceof Number n) {
                row.createCell(i).setCellValue(n.doubleValue());
            } else {
                row.createCell(i).setCellValue(String.valueOf(values[i]));
            }
        }
    }

    private static JsonNode find(JsonNode participants, String lastName) {
        for (JsonNode p : participants) {
            if (lastName.equals(p.get("lastName").asText())) {
                return p;
            }
        }
        return fail("participant absent : " + lastName);
    }

    /**
     * Préparation de la saison suivante : participants de la Gym recopiés remis à zéro (ni paiement, ni certificat, ni
     * bulletin, ni séance) ; « À faire » faits et messages terminés supprimés ; comptes rendus et sondages
     * conservés avec leur saison (la nouvelle saison démarre vide).
     */
    @Test
    void nextSeasonResetsGymPurgesFinishedItemsAndKeepsCrAndPollsWithTheirSeason() throws Exception {
        long season = jdbc.queryForObject("SELECT id FROM seasons ORDER BY start_year DESC LIMIT 1", Long.class);
        jdbc.update("INSERT INTO gym_participants (season_id, last_name, first_name, registration_form, medical_certificate, "
                + "certificate_date, fee_due, insurance_amount, coach) VALUES (?, 'Durand', 'Léa', TRUE, TRUE, DATE '2026-09-10', 120, 15, FALSE)", season);
        long participant = jdbc.queryForObject("SELECT id FROM gym_participants WHERE last_name = 'Durand'", Long.class);
        jdbc.update("INSERT INTO gym_payments (participant_id, paid_on, amount, mode) VALUES (?, DATE '2026-09-12', 120, 'CHEQUE')", participant);
        jdbc.update("INSERT INTO gym_sessions (season_id, session_date, label) VALUES (?, DATE '2026-09-15', 'Séance')", season);
        jdbc.update("INSERT INTO todo_items (title, done) VALUES ('Fait', TRUE), ('À prévoir', FALSE)");
        jdbc.update("INSERT INTO user_messages (title, end_date, pinned) VALUES ('Terminé', DATE '2020-01-01', FALSE), "
                + "('À venir', DATE '2099-01-01', FALSE), ('Sans fin', NULL, FALSE)");
        jdbc.update("INSERT INTO cr_links (title, url, season_id) VALUES ('CR de rentrée', 'https://exemple.test/cr', ?)", season);
        send(post("/api/polls"), "{\"title\":\"Date AG\",\"pollType\":\"CHOICE\",\"options\":[{\"label\":\"A\"},{\"label\":\"B\"}]}");

        JsonNode created = json.readTree(mvc.perform(post("/api/seasons/next").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long next = created.get("id").asLong();

        JsonNode gym = send(get("/api/gym").param("seasonId", String.valueOf(next)), null);
        assertEquals(1, gym.get("participants").size());
        JsonNode copy = gym.get("participants").get(0);
        assertEquals("Durand", copy.get("lastName").asText());
        assertFalse(copy.get("registrationForm").asBoolean());
        assertFalse(copy.get("medicalCertificate").asBoolean());
        assertTrue(copy.get("certificateDate").isNull());
        assertEquals(120, copy.get("feeDue").asInt());
        assertEquals(0, copy.get("payments").size());
        assertEquals(0, gym.get("sessions").size());
        // La saison précédente garde tout
        JsonNode before = send(get("/api/gym").param("seasonId", String.valueOf(season)), null);
        assertEquals(1, before.get("participants").get(0).get("payments").size());
        assertEquals(1, before.get("sessions").size());

        assertEquals(List.of("À prévoir"), jdbc.queryForList("SELECT title FROM todo_items", String.class));
        // Tri fait ici et non par « ORDER BY title » : la place d'un « À » dépend de la collation de la base (H2, PostgreSQL « C » ou « en_US.utf8 »)
        assertEquals(List.of("Sans fin", "À venir"), jdbc.queryForList("SELECT title FROM user_messages", String.class).stream().sorted().toList());

        for (String path : List.of("/api/cr-links", "/api/polls")) {
            assertEquals(1, send(get(path).param("seasonId", String.valueOf(season)), null).size(), path);
            assertEquals(0, send(get(path).param("seasonId", String.valueOf(next)), null).size(), path);
        }
    }

    /** Suppression d'une saison (administrateurs, nom de la saison à saisir) et ordre des menus. */
    @Test
    void adminDeletesASeasonAfterTypingItsNameAndSetsMenuOrder() throws Exception {
        long first = jdbc.queryForObject("SELECT id FROM seasons ORDER BY start_year DESC LIMIT 1", Long.class);
        // La dernière saison ne peut pas être supprimée
        mvc.perform(delete("/api/seasons/" + first).param("confirm", "2026-2027").with(admin()).with(csrf())).andExpect(status().isBadRequest());
        jdbc.update("INSERT INTO gym_participants (season_id, last_name) VALUES (?, 'Durand')", first);
        jdbc.update("INSERT INTO cr_links (title, url, season_id) VALUES ('CR', 'https://exemple.test/cr', ?)", first);
        long next = json.readTree(mvc.perform(post("/api/seasons/next").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
        jdbc.update("INSERT INTO todo_items (title, done, event_id) VALUES ('Lié', FALSE, (SELECT MIN(id) FROM association_events WHERE season_id = ?))", next);

        mvc.perform(delete("/api/seasons/" + next).param("confirm", "2027-2028").with(bureau()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/seasons/" + next).param("confirm", "2026-2027").with(admin()).with(csrf())).andExpect(status().isBadRequest());
        JsonNode left = json.readTree(mvc.perform(delete("/api/seasons/" + next).param("confirm", " 2027 - 2028 ").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(1, left.size());
        for (String table : List.of("association_events", "members", "adherents", "gym_participants")) {
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE season_id = ?", Integer.class, next), table);
        }
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM todo_items WHERE title = 'Lié' AND event_id IS NULL", Integer.class));
        // La saison restante est intacte
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM gym_participants WHERE season_id = ?", Integer.class, first));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM cr_links WHERE season_id = ?", Integer.class, first));
        assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM planning_tasks", Integer.class) > 100);

        // Ordre des menus et onglets : administrateurs uniquement, clés valides
        String order = "{\"navOrder\":[\"planning\",\"home\",\"planning:board\",\"planning:list\"]}";
        mvc.perform(put("/api/settings").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(order)).andExpect(status().isForbidden());
        JsonNode saved = json.readTree(mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(order))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("[\"planning\",\"home\",\"planning:board\",\"planning:list\"]", saved.get("navOrder").toString());
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"navOrder\":[\"<script>\"]}")).andExpect(status().isBadRequest());

        // Ordre propre au smartphone : modifier celui de l'ordinateur ne le change pas (il était vide), et inversement
        assertEquals("[]", saved.get("navOrderMobile").toString());
        saved = json.readTree(mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"navOrderMobile\":[\"comms\",\"planning\"]}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("[\"comms\",\"planning\"]", saved.get("navOrderMobile").toString());
        assertEquals("[\"planning\",\"home\",\"planning:board\",\"planning:list\"]", saved.get("navOrder").toString());
        saved = json.readTree(mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"navOrder\":[],\"navOrderMobile\":[]}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("[]", saved.get("navOrderMobile").toString());
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"navOrderMobile\":[\"<script>\"]}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/settings").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"navOrderMobile\":[\"comms\"]}")).andExpect(status().isForbidden());
        // Installation existante (ordre réglé avant les deux blocs) : le smartphone suit l'ordinateur
        jdbc.update("DELETE FROM app_settings WHERE setting_key = 'nav_order_mobile'");
        jdbc.update("UPDATE app_settings SET setting_value = 'comms,home' WHERE setting_key = 'nav_order'");
        saved = json.readTree(mvc.perform(get("/api/settings").with(admin())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("[\"comms\",\"home\"]", saved.get("navOrderMobile").toString());
    }
}
