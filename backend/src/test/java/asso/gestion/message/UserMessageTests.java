package asso.gestion.message;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import asso.gestion.CleanDatabaseTestConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Messages du bureau : dates d'affichage, « Ne plus afficher », message épinglé, historique personnel et droits. */
@SpringBootTest
@ActiveProfiles("test")
@Import(CleanDatabaseTestConfig.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class UserMessageTests {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;

    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Europe/Paris"));

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor autre() {
        return user("autre").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    @Test
    void bureauManagesMessagesShownBetweenStartAndEndDates() throws Exception {
        // Gestion réservée au bureau
        mvc.perform(post("/api/messages").with(membre()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(body("Interdit", null, null, false))).andExpect(status().isForbidden());
        mvc.perform(get("/api/messages").with(membre())).andExpect(status().isForbidden());

        long current = create("Assemblée générale", TODAY.minusDays(1), TODAY.plusDays(5), true);
        long future = create("Bientôt", TODAY.plusDays(2), null, false);
        long past = create("Terminé", TODAY.minusDays(10), TODAY.minusDays(1), false);
        long open = create("Sans dates", null, null, false);

        JsonNode active = active(membre());
        assertEquals(2, active.size(), active.toString());
        assertTrue(ids(active).contains(current));
        assertTrue(ids(active).contains(open));
        assertFalse(ids(active).contains(future));
        assertFalse(ids(active).contains(past));

        JsonNode all = json.readTree(mvc.perform(get("/api/messages").with(bureau()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(4, all.size());

        // Fin avant début : refusé
        mvc.perform(post("/api/messages").with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(body("Dates", TODAY.plusDays(3), TODAY, false))).andExpect(status().isBadRequest());
    }

    @Test
    void dismissalsArePerUserAndResetWhenTheTextChanges() throws Exception {
        long id = create("Rappel cotisation", null, null, true);

        mvc.perform(post("/api/messages/" + id + "/dismiss").param("kind", "popup").with(membre()).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/messages/" + id + "/dismiss").param("kind", "popup").with(membre()).with(csrf()))
                .andExpect(status().isNoContent());
        JsonNode mine = active(membre()).get(0);
        assertTrue(mine.get("popupDismissed").asBoolean());
        assertFalse(mine.get("pinDismissed").asBoolean(), "le message épinglé reste affiché");
        assertFalse(active(autre()).get(0).get("popupDismissed").asBoolean(), "mémorisé par utilisateur");

        mvc.perform(post("/api/messages/" + id + "/dismiss").param("kind", "pinned").with(membre()).with(csrf()))
                .andExpect(status().isNoContent());
        assertTrue(active(membre()).get(0).get("pinDismissed").asBoolean());

        // Dates seules modifiées : choix conservé ; texte modifié : message de nouveau présenté
        mvc.perform(put("/api/messages/" + id).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(body("Rappel cotisation", null, TODAY.plusDays(30), true))).andExpect(status().isOk());
        assertTrue(active(membre()).get(0).get("popupDismissed").asBoolean());
        mvc.perform(put("/api/messages/" + id).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(body("Rappel cotisation 2026", null, TODAY.plusDays(30), true))).andExpect(status().isOk());
        JsonNode reset = active(membre()).get(0);
        assertFalse(reset.get("popupDismissed").asBoolean());
        assertFalse(reset.get("pinDismissed").asBoolean());
    }

    @Test
    void pinnedMessageIsShownAgainAtTheNextLogin() throws Exception {
        long id = create("Fête de fin d'année", null, null, true);
        mvc.perform(post("/api/messages/" + id + "/dismiss").param("kind", "popup").with(membre()).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/messages/" + id + "/dismiss").param("kind", "pinned").with(membre()).with(csrf()))
                .andExpect(status().isNoContent());
        assertTrue(active(membre()).get(0).get("pinDismissed").asBoolean());

        // Nouvelle connexion (nouvelle session) : le bandeau épinglé revient, la fenêtre « Ne plus afficher » non
        org.springframework.mock.web.MockHttpSession persistedSession = new org.springframework.mock.web.MockHttpSession();
        mvc.perform(get("/api/me").session(persistedSession).with(membre())).andExpect(status().isOk());
        JsonNode mine = active(membre()).get(0);
        assertFalse(mine.get("pinDismissed").asBoolean(), "bandeau épinglé de nouveau affiché");
        assertTrue(mine.get("popupDismissed").asBoolean());

        // Session conservée sur smartphone / Android : l'ouverture avec startup=true réaffiche aussi le message épinglé
        mvc.perform(post("/api/messages/" + id + "/dismiss").param("kind", "pinned").session(persistedSession).with(membre()).with(csrf()))
                .andExpect(status().isNoContent());
        assertTrue(active(membre()).get(0).get("pinDismissed").asBoolean());
        mvc.perform(get("/api/me").param("startup", "true").session(persistedSession).with(membre())).andExpect(status().isOk());
        assertFalse(active(membre()).get(0).get("pinDismissed").asBoolean(), "bandeau épinglé réaffiché malgré la session conservée");
    }

    @Test
    void onlyOneMessageIsPinned() throws Exception {
        long first = create("Premier", null, null, true);
        long second = create("Second", null, null, true);
        JsonNode all = json.readTree(mvc.perform(get("/api/messages").with(bureau()))
                .andReturn().getResponse().getContentAsString());
        for (JsonNode m : all) {
            assertEquals(m.get("id").asLong() == second, m.get("pinned").asBoolean(), m.toString());
        }
        mvc.perform(delete("/api/messages/" + second).with(bureau()).with(csrf())).andExpect(status().isNoContent());
        assertEquals(1, active(membre()).size());
        assertEquals(first, active(membre()).get(0).get("id").asLong());
    }

    @Test
    void usersKeepAHistoryOfPublishedMessagesAndCanDeleteThem() throws Exception {
        long current = create("En cours", TODAY.minusDays(1), TODAY.plusDays(5), true);
        long expired = create("Terminé", TODAY.minusDays(10), TODAY.minusDays(1), false);
        long future = create("Pas encore paru", TODAY.plusDays(3), null, false);
        long open = create("Sans dates", null, null, false);

        JsonNode inbox = inbox(membre());
        assertEquals(java.util.List.of(open, expired, current).stream().sorted().toList(),
                ids(inbox).stream().sorted().toList(), "messages parus, y compris terminés ; pas ceux à venir");
        assertFalse(ids(inbox).contains(future));
        for (JsonNode m : inbox) {
            assertEquals(m.get("id").asLong() != expired, m.get("current").asBoolean(), m.toString());
        }

        // Effacer un message : il disparaît aussi de la fenêtre et du bandeau (pour cet utilisateur seulement)
        mvc.perform(delete("/api/messages/inbox/" + current).with(membre()).with(csrf())).andExpect(status().isNoContent());
        assertFalse(ids(inbox(membre())).contains(current));
        assertFalse(ids(active(membre())).contains(current));
        assertTrue(ids(active(autre())).contains(current));

        // Tout effacer
        mvc.perform(delete("/api/messages/inbox").with(membre()).with(csrf())).andExpect(status().isNoContent());
        assertEquals(0, inbox(membre()).size());
        assertEquals(0, active(membre()).size());
        assertEquals(3, inbox(autre()).size());

        // Les messages créés / supprimés par le bureau figurent dans l'Historique
        JsonNode changes = json.readTree(mvc.perform(get("/api/changes").param("limit", "10")
                        .with(user("admin").roles("MEMBRE", "BUREAU", "ADMIN")))
                .andReturn().getResponse().getContentAsString());
        assertTrue(changes.toString().contains("Ajout du message"), changes.toString());
    }

    private JsonNode inbox(RequestPostProcessor who) throws Exception {
        return json.readTree(mvc.perform(get("/api/messages/inbox").with(who))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private long create(String title, LocalDate start, LocalDate end, boolean pinned) throws Exception {
        return json.readTree(mvc.perform(post("/api/messages").with(bureau()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body(title, start, end, pinned)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
    }

    private String body(String title, LocalDate start, LocalDate end, boolean pinned) throws Exception {
        Map<String, Object> m = new HashMap<>();
        m.put("title", title);
        m.put("body", "Texte de « " + title + " »");
        m.put("startDate", start == null ? null : start.toString());
        m.put("endDate", end == null ? null : end.toString());
        m.put("pinned", pinned);
        return json.writeValueAsString(m);
    }

    private JsonNode active(RequestPostProcessor who) throws Exception {
        return json.readTree(mvc.perform(get("/api/messages/active").with(who))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private static java.util.List<Long> ids(JsonNode list) {
        java.util.List<Long> ids = new java.util.ArrayList<>();
        list.forEach(m -> ids.add(m.get("id").asLong()));
        return ids;
    }
}
