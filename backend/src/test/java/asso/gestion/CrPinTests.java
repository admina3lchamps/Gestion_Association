package asso.gestion;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Compte rendu épinglé : un seul à la fois, par le bureau ; en tête de la liste et en haut de l'Accueil de chacun, qui
 * peut fermer le bandeau pour lui ; écrit dans l'Historique (Annuler) ; possible pour un compte rendu d'une saison
 * terminée ; retiré avec le compte rendu ; gardé par la sauvegarde.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class CrPinTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor autreBureau() {
        return user("bureau2").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN");
    }

    @Test
    void bureauPinsOneMinutesAtATimeAndEveryMemberSeesIt() throws Exception {
        long a = addCr("CR de l'assemblée", "2026-09-24");
        long b = addCr("CR de la réunion du loto", "2026-10-08");
        pinned(membre()).andExpect(status().isNoContent());

        JsonNode pin = read(pin(a, false, bureau()).andExpect(status().isOk()));
        assertEquals(a, pin.get("id").asLong());
        assertEquals("CR de l'assemblée", pin.get("title").asText());
        assertFalse(pin.get("notified").asBoolean());
        assertTrue(pin.get("pinnedByMe").asBoolean(), "épinglé par le bureau, vu par le bureau");

        JsonNode seen = read(pinned(membre()).andExpect(status().isOk()));
        assertEquals(a, seen.get("id").asLong());
        assertFalse(seen.get("pinnedByMe").asBoolean());
        assertFalse(seen.get("dismissed").asBoolean());
        assertEquals("2026-09-24", seen.get("meetingDate").asText());

        JsonNode list = read(mvc.perform(get("/api/cr-links").with(membre())).andExpect(status().isOk()));
        assertEquals(a, list.get(0).get("id").asLong(), "l'épinglé en tête, même plus ancien");
        assertTrue(list.get(0).get("pinned").asBoolean());
        assertEquals(b, list.get(1).get("id").asLong());
        assertFalse(list.get(1).get("pinned").asBoolean());

        read(pin(b, true, bureau()).andExpect(status().isOk()));
        JsonNode replaced = read(pinned(membre()).andExpect(status().isOk()));
        assertEquals(b, replaced.get("id").asLong(), "un seul à la fois : B remplace A");
        assertTrue(replaced.get("notified").asBoolean());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM cr_pins", Integer.class));
    }

    @Test
    void membersCloseTheBannerForThemselvesUntilItIsPinnedAgain() throws Exception {
        long a = addCr("CR de l'assemblée", "2026-09-24");
        pin(a, false, bureau()).andExpect(status().isOk());
        long pinId = read(pinned(membre()).andExpect(status().isOk())).get("pinId").asLong();

        dismiss(pinId, membre()).andExpect(status().isNoContent());
        assertTrue(read(pinned(membre()).andExpect(status().isOk())).get("dismissed").asBoolean(), "fermé pour lui");
        assertFalse(read(pinned(bureau()).andExpect(status().isOk())).get("dismissed").asBoolean(), "pas pour les autres");
        dismiss(pinId, membre()).andExpect(status().isNoContent());
        dismiss(999999, membre()).andExpect(status().isNoContent());

        pin(a, false, bureau()).andExpect(status().isOk());
        JsonNode again = read(pinned(membre()).andExpect(status().isOk()));
        assertNotEquals(pinId, again.get("pinId").asLong());
        assertFalse(again.get("dismissed").asBoolean(), "épinglé de nouveau : le bandeau revient");
    }

    @Test
    void onlyTheBureauPinsOrUnpins() throws Exception {
        long a = addCr("CR de l'assemblée", "2026-09-24");
        pin(a, false, membre()).andExpect(status().isForbidden());
        pin(a, false, bureau()).andExpect(status().isOk());
        unpin(a, membre()).andExpect(status().isForbidden());
        mvc.perform(get("/api/cr-links/pinned")).andExpect(status().isUnauthorized());

        unpin(a, bureau()).andExpect(status().isNoContent());
        pinned(membre()).andExpect(status().isNoContent());
        unpin(a, bureau()).andExpect(status().isNoContent());
        assertTrue(message(pin(999999, false, bureau()).andExpect(status().isBadRequest())).contains("Compte rendu introuvable"));
    }

    @Test
    void pinIsRecordedInTheHistoryAndUndone() throws Exception {
        long a = addCr("CR de l'assemblée", "2026-09-24");
        long b = addCr("CR de la réunion du loto", "2026-10-08");
        pin(a, false, bureau()).andExpect(status().isOk());
        pin(b, false, bureau()).andExpect(status().isOk());
        JsonNode last = lastChange();
        assertEquals("Compte rendu épinglé : « CR de la réunion du loto »", last.get("label").asText());
        undo(last);
        assertEquals(a, read(pinned(membre()).andExpect(status().isOk())).get("id").asLong(), "Annuler remet l'épingle d'avant");

        unpin(a, bureau()).andExpect(status().isNoContent());
        last = lastChange();
        assertEquals("Compte rendu désépinglé : « CR de l'assemblée »", last.get("label").asText());
        undo(last);
        assertEquals(a, read(pinned(membre()).andExpect(status().isOk())).get("id").asLong());
    }

    @Test
    void aMinutesOfAFinishedSeasonCanStillBePinnedAndDeletingItRemovesThePin() throws Exception {
        long old = addCr("CR de l'assemblée de juin", "2026-06-20");
        // La saison de départ devient celle de l'an dernier, puis la suivante est préparée : elle est terminée
        long past = jdbc.queryForObject("SELECT MAX(id) FROM seasons", Long.class);
        LocalDate today = LocalDate.now();
        int currentStart = today.getMonthValue() >= 8 ? today.getYear() : today.getYear() - 1;
        jdbc.update("UPDATE seasons SET start_year = ? WHERE id = ?", currentStart - 1, past);
        mvc.perform(post("/api/seasons/next").with(admin()).with(csrf())).andExpect(status().isOk());
        mvc.perform(put("/api/cr-links/" + old).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"Renommé\",\"url\":\"https://association.sharepoint.example/cr\"}"))
                .andExpect(status().isConflict());

        pin(old, true, bureau()).andExpect(status().isOk());
        JsonNode pin = read(pinned(membre()).andExpect(status().isOk()));
        assertEquals(old, pin.get("id").asLong(), "l'épingle ne modifie pas le compte rendu : saison terminée acceptée");
        assertEquals(past, pin.get("seasonId").asLong());

        long current = addCr("CR de rentrée", "2026-09-10");
        pin(current, false, bureau()).andExpect(status().isOk());
        mvc.perform(delete("/api/cr-links/" + current).with(bureau()).with(csrf())).andExpect(status().isNoContent());
        pinned(membre()).andExpect(status().isNoContent());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM cr_pins", Integer.class));
    }

    @Test
    void undoingTheDeletionOfAPinnedMinutesBringsItBackPinned() throws Exception {
        long a = addCr("CR de l'assemblée", "2026-09-24");
        pin(a, true, bureau()).andExpect(status().isOk());
        mvc.perform(delete("/api/cr-links/" + a).with(bureau()).with(csrf())).andExpect(status().isNoContent());
        pinned(membre()).andExpect(status().isNoContent());

        JsonNode last = lastChange();
        assertEquals("Suppression du compte rendu « CR de l'assemblée »", last.get("label").asText());
        undo(last);
        JsonNode back = read(pinned(membre()).andExpect(status().isOk()));
        assertEquals(a, back.get("id").asLong(), "le compte rendu revient, épinglé");
        assertTrue(back.get("notified").asBoolean(), "avec sa date de « Prévenir les membres »");
    }

    @Test
    void undoNeverLeavesTwoMinutesPinned() throws Exception {
        long a = addCr("CR de l'assemblée", "2026-09-24");
        long b = addCr("CR de la réunion du loto", "2026-10-08");
        pin(a, false, bureau()).andExpect(status().isOk());
        unpin(a, bureau()).andExpect(status().isNoContent());
        long unpinA = lastChange().get("id").asLong();
        pin(b, false, autreBureau()).andExpect(status().isOk());

        // « Annuler » de son auteur : refusé, B reste le seul épinglé
        String refused = message(mvc.perform(post("/api/my-changes/" + unpinA + "/undo").with(bureau()).with(csrf()))
                .andExpect(status().isConflict()));
        assertTrue(refused.contains("« CR de la réunion du loto »"), refused);
        assertEquals(b, read(pinned(membre()).andExpect(status().isOk())).get("id").asLong());

        // L'Historique des administrateurs n'est pas soumis à cette règle : l'ancienne épingle revient, sans compter
        undo(unpinA);
        assertEquals(b, read(pinned(membre()).andExpect(status().isOk())).get("id").asLong(), "la plus récente seule compte");
        JsonNode list = read(mvc.perform(get("/api/cr-links").with(membre())).andExpect(status().isOk()));
        assertEquals(2, list.size());
        assertEquals(b, list.get(0).get("id").asLong());
        assertTrue(list.get(0).get("pinned").asBoolean());
        assertFalse(list.get(1).get("pinned").asBoolean(), "une seule punaise");

        // Désépingler retire toutes les épingles : l'ancienne ne revient pas
        unpin(b, bureau()).andExpect(status().isNoContent());
        pinned(membre()).andExpect(status().isNoContent());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM cr_pins", Integer.class));

        // Le même compte rendu épinglé de nouveau, puis son désépinglage d'avant annulé : il n'apparaît qu'une fois
        pin(a, false, bureau()).andExpect(status().isOk());
        unpin(a, bureau()).andExpect(status().isNoContent());
        long unpinAgain = lastChange().get("id").asLong();
        pin(a, false, autreBureau()).andExpect(status().isOk());
        undo(unpinAgain);
        list = read(mvc.perform(get("/api/cr-links").with(membre())).andExpect(status().isOk()));
        assertEquals(2, list.size(), "pas de doublon dans la liste");
        assertEquals(a, list.get(0).get("id").asLong());
        assertTrue(list.get(0).get("pinned").asBoolean());
    }

    @Test
    void membersCloseTheBannerWhenTheAppIsReadOnlyOrTheTabHidden() throws Exception {
        long a = addCr("CR de l'assemblée", "2026-09-24");
        pin(a, false, bureau()).andExpect(status().isOk());
        long pinId = read(pinned(membre()).andExpect(status().isOk())).get("pinId").asLong();

        settings("{\"readOnlyMode\":true}");
        pin(a, false, bureau()).andExpect(status().isForbidden());
        dismiss(pinId, membre()).andExpect(status().isNoContent());
        assertTrue(read(pinned(membre()).andExpect(status().isOk())).get("dismissed").asBoolean(), "fermé en lecture seule");
        settings("{\"readOnlyMode\":false}");

        settings("{\"hiddenNav\":[\"resources:cr\"],\"hiddenNavMobile\":[\"resources:cr\"]}");
        unpin(a, bureau()).andExpect(status().isForbidden());
        dismiss(pinId, bureau()).andExpect(status().isNoContent());
        assertTrue(read(pinned(bureau()).andExpect(status().isOk())).get("dismissed").asBoolean(), "fermé, rubrique masquée");
    }

    @Test
    void thePinTravelsWithTheBackup() throws Exception {
        long a = addCr("CR de l'assemblée", "2026-09-24");
        pin(a, false, bureau()).andExpect(status().isOk());
        long pinId = read(pinned(membre()).andExpect(status().isOk())).get("pinId").asLong();
        dismiss(pinId, membre()).andExpect(status().isNoContent());

        ObjectNode file = (ObjectNode) json.readTree(mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(a, file.get("tables").get("cr_pins").get(0).get("cr_link_id").asLong());
        assertEquals(1, file.get("tables").get("cr_pin_dismissals").size());

        jdbc.update("DELETE FROM cr_pins");
        importFile(file);
        JsonNode restored = read(pinned(membre()).andExpect(status().isOk()));
        assertEquals(a, restored.get("id").asLong());
        assertTrue(restored.get("dismissed").asBoolean(), "bandeau fermé : gardé aussi");

        // Fichier d'avant l'épingle : il s'importe, sans compte rendu épinglé
        ((ObjectNode) file.get("tables")).remove("cr_pins");
        ((ObjectNode) file.get("tables")).remove("cr_pin_dismissals");
        importFile(file);
        pinned(membre()).andExpect(status().isNoContent());
    }

    private long addCr(String title, String meetingDate) throws Exception {
        return read(mvc.perform(post("/api/cr-links").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"" + title + "\",\"url\":\"https://association.sharepoint.example/cr-" + meetingDate
                                + "\",\"meetingDate\":\"" + meetingDate + "\"}"))
                .andExpect(status().isOk())).get("id").asLong();
    }

    private ResultActions pinned(RequestPostProcessor who) throws Exception {
        return mvc.perform(get("/api/cr-links/pinned").with(who));
    }

    private ResultActions pin(long id, boolean notify, RequestPostProcessor who) throws Exception {
        return mvc.perform(put("/api/cr-links/" + id + "/pin").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"notify\":" + notify + "}"));
    }

    private ResultActions unpin(long id, RequestPostProcessor who) throws Exception {
        return mvc.perform(delete("/api/cr-links/" + id + "/pin").with(who).with(csrf()));
    }

    private ResultActions dismiss(long pinId, RequestPostProcessor who) throws Exception {
        return mvc.perform(post("/api/cr-links/pinned/" + pinId + "/dismiss").with(who).with(csrf()));
    }

    private JsonNode lastChange() throws Exception {
        return read(mvc.perform(get("/api/changes").param("limit", "1").with(admin())).andExpect(status().isOk())).get(0);
    }

    private void undo(JsonNode change) throws Exception {
        undo(change.get("id").asLong());
    }

    /** Annulation par l'Historique des administrateurs. */
    private void undo(long changeId) throws Exception {
        mvc.perform(post("/api/changes/" + changeId + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
    }

    private void settings(String body) throws Exception {
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
    }

    private void importFile(JsonNode file) throws Exception {
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(file))).andExpect(status().isOk());
    }

    private JsonNode read(ResultActions answer) throws Exception {
        return json.readTree(answer.andReturn().getResponse().getContentAsString());
    }

    private static String message(ResultActions answer) throws Exception {
        return answer.andReturn().getResponse().getContentAsString();
    }
}
