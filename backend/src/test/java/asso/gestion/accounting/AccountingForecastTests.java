package asso.gestion.accounting;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Prévision des salaires du professeur de Gym ({@code Overview.gymForecast}, {@code PUT /api/accounting/gym-forecast}) :
 * les séances prévues au calendrier de la Gym, mois par mois à partir du mois en cours, fois le tarif par séance.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(InMemoryReceiptStore.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountingForecastTests extends AccountingTestSupport {

    private static final String FORECAST = URL + "/gym-forecast";
    private static final String CHANGED = "Comptabilité : tarif par séance du professeur de Gym modifié";

    @Test
    void plannedSessionsTimesTheRateMonthByMonth() throws Exception {
        enable();
        // Ni séance ni tarif : la prévision existe (la principale tient la Gym), vide
        JsonNode empty = forecast();
        assertTrue(empty.get("sessionRate").isNull(), empty.toString());
        assertEquals(0, empty.get("months").size());
        assertEquals(0, empty.get("sessions").asInt());
        assertTrue(empty.get("total").isNull(), empty.toString());

        // Calendrier de la Gym : le mois en cours compte en entier ; ni le mois passé, ni une séance annulée
        LocalDate first = today().withDayOfMonth(1);
        session(first.minusDays(1), false);
        session(first, false);
        session(first.plusMonths(1).plusDays(3), false);
        long second = session(first.plusMonths(1).plusDays(10), false);
        session(first.plusMonths(1).plusDays(17), true);
        session(first.plusMonths(3).plusDays(5), false);
        JsonNode planned = forecast();
        assertEquals(List.of(month(0), month(1), month(2), month(3)), texts(planned.get("months"), "month"),
                "du mois en cours au dernier mois qui a une séance, mois sans séance compris");
        assertEquals(List.of(1, 2, 0, 1), counts(planned.get("months")));
        planned.get("months").forEach(m -> assertTrue(m.get("amount").isNull(), "sans tarif, pas de montant : " + m));
        assertEquals(4, planned.get("sessions").asInt());
        assertTrue(planned.get("total").isNull(), planned.toString());

        // Tarif par séance : les montants, le total
        JsonNode priced = ok(send(put(FORECAST), bureau(), Map.of("sessionRate", 32.5))).get("gymForecast");
        assertMoney("32.50", priced.get("sessionRate"), "tarif enregistré");
        assertEquals(List.of("32.50", "65.00", "0.00", "32.50"), amounts(priced.get("months")));
        assertMoney("130.00", priced.get("total"), "total des mois à venir");
        // Jamais en clair en base ; l'Historique ne dit ni le libellé d'un montant, ni sa valeur
        String stored = rate();
        assertTrue(stored.startsWith("enc:v1:") && !stored.contains("32.5"), stored);
        assertEquals(1, count("accounting_gym_forecast"));
        assertEquals(CHANGED, history().get(0));
        assertEquals("Ajout — Prévision des salaires de la Gym", change(CHANGED).get("details").get(0).asText());
        ok(send(put(FORECAST), bureau(), Map.of("sessionRate", 35)));
        assertEquals("Modification — Prévision des salaires de la Gym (tarif par séance : •••• → ••••)",
                change(CHANGED).get("details").get(0).asText());
        assertEquals(1, count("accounting_gym_forecast"), "une seule ligne : le tarif est celui de la Gym");
        // Le même tarif : rien n'est écrit (une valeur rechiffrée passerait pour une modification)
        long last = lastChangeId();
        String kept = rate();
        ok(send(put(FORECAST), bureau(), Map.of("sessionRate", 35.00)));
        assertEquals(last, lastChangeId());
        assertEquals(kept, rate());

        // Une séance annulée dans l'onglet Gym sort de la prévision
        send(put("/api/gym/sessions/" + second), bureau(),
                Map.of("sessionDate", first.plusMonths(1).plusDays(10).toString(), "label", "Séance", "cancelled", true)).andExpect(status().isOk());
        JsonNode fewer = forecast();
        assertEquals(List.of(1, 1, 0, 1), counts(fewer.get("months")));
        assertEquals(List.of("35.00", "35.00", "0.00", "35.00"), amounts(fewer.get("months")));
        assertMoney("105.00", fewer.get("total"), "total après l'annulation");

        // Tarif incorrect : refusé en le disant, rien ne change
        long beforeRefusals = lastChangeId();
        for (Object wrong : List.of(12.345, -5, 10_000_000)) {
            String refusal = send(put(FORECAST), bureau(), Map.of("sessionRate", wrong)).andExpect(status().isBadRequest())
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertTrue(refusal.contains("Tarif par séance incorrect"), refusal);
        }
        // Une demande sans corps n'est pas « plus de tarif » : refusée
        mvc.perform(put(FORECAST).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON)).andExpect(status().isBadRequest());
        assertEquals(kept, rate());
        assertEquals(beforeRefusals, lastChangeId());

        // Vingt-quatre mois au plus : une séance datée au-delà n'y entre pas. Les séances se lisent par leur date,
        // quelle que soit la saison qui les porte : celle du 23e mois est d'une autre saison que celle d'aujourd'hui
        LocalDate later = first.plusMonths(23).plusDays(2);
        long otherSeason = season(later.getMonthValue() >= 8 ? later.getYear() : later.getYear() - 1);
        assertTrue(otherSeason != currentSeason(), "le 23e mois est dans une autre saison");
        session(otherSeason, later, false);
        session(first.plusMonths(24), false);
        JsonNode far = forecast();
        assertEquals(24, far.get("months").size());
        assertEquals(month(23), far.get("months").get(23).get("month").asText());
        assertEquals(4, far.get("sessions").asInt());
        assertMoney("140.00", far.get("total"), "total sur vingt-quatre mois");

        // Tarif retiré (champ vidé, ou zéro) : les séances restent, plus de montant
        Map<String, Object> none = new HashMap<>();
        none.put("sessionRate", null);
        JsonNode cleared = ok(send(put(FORECAST), bureau(), none)).get("gymForecast");
        assertTrue(cleared.get("sessionRate").isNull(), cleared.toString());
        assertTrue(cleared.get("total").isNull(), cleared.toString());
        assertEquals(4, cleared.get("sessions").asInt());
        assertNull(rate());
        ok(send(put(FORECAST), bureau(), Map.of("sessionRate", 30)));
        assertTrue(ok(send(put(FORECAST), bureau(), Map.of("sessionRate", 0))).get("gymForecast").get("sessionRate").isNull());
        // Contrat de la route : le tarif ABSENT du corps vaut « aucun tarif », comme le tarif nul — un corps « {} » ou un
        // champ mal nommé n'est pas « inchangé » (à savoir avant d'ajouter un second champ à ce corps)
        for (String body : List.of("{}", "{\"rate\":30}")) {
            ok(send(put(FORECAST), bureau(), Map.of("sessionRate", 30)));
            JsonNode answer = ok(mvc.perform(put(FORECAST).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body)));
            assertTrue(answer.get("gymForecast").get("sessionRate").isNull(), body + " → " + answer.get("gymForecast"));
            assertNull(rate());
        }
    }

    @Test
    void keptWhereTheGymIsKeptAndReservedToTheBureau() throws Exception {
        enable();
        Map<String, Object> thirty = Map.of("sessionRate", 30);
        // Droits : ceux de la comptabilité — bureau, une fois qu'elle lui est ouverte, hors lecture seule
        send(put(FORECAST), membre(), thirty).andExpect(status().isForbidden());
        mvc.perform(put(FORECAST).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"sessionRate\":30}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(put(FORECAST).with(bureau()).contentType(MediaType.APPLICATION_JSON).content("{\"sessionRate\":30}"))
                .andExpect(status().isForbidden());
        settings(Map.of("readOnlyMode", true));
        send(put(FORECAST), bureau(), thirty).andExpect(status().isForbidden());
        settings(Map.of("readOnlyMode", false));
        close();
        send(put(FORECAST), bureau(), thirty).andExpect(status().isForbidden());
        assertEquals(0, count("accounting_gym_forecast"), "aucun de ces refus n'a rien écrit");
        ok(send(put(FORECAST), admin(), thirty));
        enable();
        assertMoney("30.00", forecast().get("sessionRate"), "tarif enregistré par l'administrateur");

        // Une comptabilité à part qui n'est pas celle de la Gym : ni prévision, ni réglage
        long kermesse = createBook("Kermesse");
        assertTrue(overviewOf(kermesse).get("gymForecast").isNull());
        String refusal = send(in(put(FORECAST), kermesse), bureau(), Map.of("sessionRate", 99)).andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(refusal.contains("comptabilité de la Gym"), refusal);
        assertMoney("30.00", forecast().get("sessionRate"), "rien n'a changé");

        // La Gym a sa comptabilité : la prévision y passe, avec le même tarif ; la principale ne l'a plus
        long gym = ok(send(post(URL + "/books"), bureau(), Map.of("name", "Gym", "gym", true))).get("bookId").asLong();
        assertTrue(overview().get("gymForecast").isNull(), "la principale ne tient plus la Gym");
        assertMoney("30.00", overviewOf(gym).get("gymForecast").get("sessionRate"), "le tarif suit la Gym");
        ok(send(in(put(FORECAST), gym), bureau(), Map.of("sessionRate", 31)));
        assertEquals("Comptabilité « Gym » : tarif par séance du professeur de Gym modifié", history().get(0));
        send(put(FORECAST), bureau(), Map.of("sessionRate", 40)).andExpect(status().isBadRequest());
        // … et y revient quand cette comptabilité, vide, est supprimée
        send(in(delete(URL + "/books/" + gym), gym), bureau(), null).andExpect(status().isOk());
        assertMoney("31.00", forecast().get("sessionRate"), "le tarif est celui de la Gym, où qu'elle soit tenue");
    }

    @Test
    void theRateIsUndoneBackedUpAndRestored() throws Exception {
        enable();
        // Tarif saisi, défait dans l'Historique par un administrateur, puis saisi de nouveau : défaire cette annulation
        // remettrait l'ancien tarif à la place du nouveau. C'est un conflit, et il est dit — le tarif tient toujours
        // dans la même ligne, l'Historique compare donc la bonne (deux lignes, et la plus ancienne l'emportait en silence)
        ok(send(put(FORECAST), bureau(), Map.of("sessionRate", 30)));
        mvc.perform(post("/api/changes/" + lastChangeId() + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        long undone = lastChangeId();
        assertTrue(forecast().get("sessionRate").isNull(), "saisie défaite : plus de tarif");
        assertEquals(0, count("accounting_gym_forecast"));
        ok(send(put(FORECAST), bureau(), Map.of("sessionRate", 40)));
        mvc.perform(post("/api/changes/" + undone + "/undo").with(admin()).with(csrf())).andExpect(status().isConflict());
        assertEquals(1, count("accounting_gym_forecast"), "une seule ligne, toujours la même");
        assertMoney("40.00", forecast().get("sessionRate"), "le tarif saisi en dernier reste");

        ok(send(put(FORECAST), bureau(), Map.of("sessionRate", 28)));
        ok(send(put(FORECAST), bureau(), Map.of("sessionRate", 30)));
        // « Annuler » : le tarif d'avant revient
        long change = lastChangeId();
        assertEquals(change, lastOwn().get("id").asLong());
        undoOwn(change).andExpect(status().isOk());
        assertMoney("28.00", forecast().get("sessionRate"), "tarif d'avant");

        // Sauvegarde : en clair dans le fichier (comme le reste de la comptabilité), rechiffré à l'import
        ObjectNode file = backup();
        assertEquals("28.00", file.get("tables").get("accounting_gym_forecast").get(0).get("session_rate_enc").asText());
        ok(send(put(FORECAST), bureau(), Map.of("sessionRate", 45)));
        restore(file);
        assertMoney("28.00", forecast().get("sessionRate"), "tarif du fichier");
        assertTrue(rate().startsWith("enc:v1:"), rate());
        // Une valeur qui ne se lit pas comme un montant fait refuser tout l'import
        ObjectNode bad = file.deepCopy();
        ((ObjectNode) bad.get("tables").get("accounting_gym_forecast").get(0)).put("session_rate_enc", "trente");
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(bad.toString()))
                .andExpect(status().isBadRequest());
        assertMoney("28.00", forecast().get("sessionRate"), "import refusé : rien n'a changé");
        // Un fichier d'avant la prévision (sans la table) s'importe : pas de tarif
        ObjectNode old = file.deepCopy();
        ((ObjectNode) old.get("tables")).remove("accounting_gym_forecast");
        restore(old);
        assertTrue(forecast().get("sessionRate").isNull());
        assertEquals(0, count("accounting_gym_forecast"));

        // Comptabilité refermée au bureau : il n'y défait plus rien
        ok(send(put(FORECAST), bureau(), Map.of("sessionRate", 33)));
        long closedChange = lastChangeId();
        close();
        undoOwn(closedChange).andExpect(status().isForbidden());
        enable();
        assertMoney("33.00", forecast().get("sessionRate"), "annulation refusée : le tarif n'a pas changé");
    }

    /** La prévision de la principale, lue par le bureau. */
    private JsonNode forecast() throws Exception {
        JsonNode forecast = overview().get("gymForecast");
        assertTrue(forecast != null && forecast.isObject(), "prévision absente : " + forecast);
        return forecast;
    }

    /** Séance du calendrier de la Gym (saison en cours), écrite en base ; rend son identifiant. */
    private long session(LocalDate date, boolean cancelled) {
        return session(currentSeason(), date, cancelled);
    }

    /** Séance rangée dans cette saison (la date d'une séance est libre : rien ne la retient dans les dates de sa saison). */
    private long session(long season, LocalDate date, boolean cancelled) {
        jdbc.update("INSERT INTO gym_sessions (season_id, session_date, label, cancelled) VALUES (?, ?, 'Séance', ?)",
                season, Date.valueOf(date), cancelled);
        return jdbc.queryForObject("SELECT MAX(id) FROM gym_sessions", Long.class);
    }

    /** Tarif tel qu'il est en base (null : aucun). */
    private String rate() {
        return jdbc.queryForObject("SELECT session_rate_enc FROM accounting_gym_forecast", String.class);
    }

    /** Mois de la prévision, à {@code ahead} mois du mois en cours : « 2027-01 ». */
    private static String month(int ahead) {
        return YearMonth.from(today()).plusMonths(ahead).toString();
    }

    private static List<String> texts(JsonNode list, String field) {
        List<String> values = new ArrayList<>();
        list.forEach(item -> values.add(item.get(field).asText()));
        return values;
    }

    private static List<Integer> counts(JsonNode months) {
        List<Integer> values = new ArrayList<>();
        months.forEach(m -> values.add(m.get("sessions").asInt()));
        return values;
    }

    private static List<String> amounts(JsonNode months) {
        List<String> values = new ArrayList<>();
        months.forEach(m -> values.add(new BigDecimal(m.get("amount").asText()).setScale(2).toPlainString()));
        return values;
    }
}
