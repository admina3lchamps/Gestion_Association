package asso.gestion.accounting;

import org.junit.jupiter.api.Test;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Historique chiffré des taux par activité Gym et prévision des séances depuis le début de la saison courante.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(InMemoryReceiptStore.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountingForecastTests extends AccountingTestSupport {

    private static final String FORECAST = URL + "/gym-forecast";
    @Test
    void ratesAreAppliedByActivityAndSessionDate() throws Exception {
        enable();
        long legacy = legacyActivity();
        long dance = createActivity("Danse");
        LocalDate start = seasonStart();
        LocalDate currentMonth = today().withDayOfMonth(1);
        session(legacy, currentSeason(), start.plusDays(1), false);
        session(legacy, currentSeason(), currentMonth.plusDays(1), false);
        session(dance, currentSeason(), currentMonth.plusDays(2), false);
        session(dance, currentSeason(), currentMonth.plusDays(3), true);

        setRate(legacy, start, 20);
        setRate(legacy, currentMonth, 30);
        setRate(dance, start, 50);

        JsonNode forecast = overview().get("gymForecast");
        JsonNode legacyForecast = activityForecast(forecast, legacy);
        JsonNode danceForecast = activityForecast(forecast, dance);
        assertEquals("Gym", legacyForecast.get("name").asText());
        assertEquals("Danse", danceForecast.get("name").asText());
        assertEquals(List.of(start.toString(), currentMonth.toString()),
                texts(legacyForecast.get("rates"), "effectiveFrom"));
        assertMoney("20.00", monthForecast(legacyForecast, YearMonth.from(start)).get("amount"), "avant le changement");
        assertMoney("30.00", monthForecast(legacyForecast, YearMonth.from(currentMonth)).get("amount"), "après le changement");
        assertMoney("50.00", monthForecast(danceForecast, YearMonth.from(currentMonth)).get("amount"),
                "taux distinct de l'activité");
        assertEquals(1, danceForecast.get("sessions").asInt(), "une séance annulée est exclue");
        assertEquals(0, danceForecast.get("unknownRateSessions").asInt());
        assertMoney("100.00", forecast.get("total"), "total des activités");
    }

    @Test
    void sameEffectiveDateUpdatesOneRate() throws Exception {
        enable();
        long activity = legacyActivity();
        LocalDate effectiveFrom = seasonStart();

        setRate(activity, effectiveFrom, 25);
        long rowId = jdbc.queryForObject("SELECT id FROM accounting_gym_salary_rates WHERE activity_id = ? AND effective_from = ?",
                Long.class, activity, Date.valueOf(effectiveFrom));
        setRate(activity, effectiveFrom, 27);

        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_gym_salary_rates WHERE activity_id = ? AND effective_from = ?",
                Integer.class, activity, Date.valueOf(effectiveFrom)));
        assertEquals(rowId, jdbc.queryForObject("SELECT id FROM accounting_gym_salary_rates WHERE activity_id = ? AND effective_from = ?",
                Long.class, activity, Date.valueOf(effectiveFrom)));
        assertMoney("27.00", activityForecast(overview().get("gymForecast"), activity)
                .get("rates").get(0).get("sessionRate"), "le taux daté est remplacé");
    }

    @Test
    void activityWithSalaryRatesCannotBeDeleted() throws Exception {
        enable();
        long activity = createActivity("Danse");
        setRate(activity, seasonStart(), 25);

        send(delete("/api/gym/activities/" + activity), bureau(), null)
                .andExpect(status().isBadRequest());

        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM gym_activities WHERE id = ?", Integer.class, activity));
    }

    @Test
    void rateHistoryIsMigratedFromSeasonStart() {
        String url = "jdbc:h2:mem:forecast_migration_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1";
        DriverManagerDataSource source = new DriverManagerDataSource(url, "sa", "");
        JdbcTemplate database = new JdbcTemplate(source);
        String encryptedRate = "enc:v1:migration-test";
        try {
            database.execute("CREATE TABLE seasons (id BIGINT PRIMARY KEY, start_year INTEGER NOT NULL)");
            database.update("INSERT INTO seasons (id, start_year) VALUES (1, ?)", seasonStart().getYear());
            database.execute("CREATE TABLE gym_activities (id BIGINT PRIMARY KEY, name VARCHAR(80) NOT NULL, "
                    + "name_key VARCHAR(160) NOT NULL, display_order INTEGER NOT NULL, active BOOLEAN NOT NULL, legacy_storage BOOLEAN NOT NULL)");
            database.update("INSERT INTO gym_activities (id, name, name_key, display_order, active, legacy_storage) "
                    + "VALUES (41, 'Gym', 'gym', 0, TRUE, TRUE)");
            database.execute("CREATE TABLE accounting_gym_forecast (id BIGINT PRIMARY KEY, session_rate_enc TEXT, "
                    + "updated_at TIMESTAMP, updated_by VARCHAR(255))");
            database.update("INSERT INTO accounting_gym_forecast (id, session_rate_enc, updated_at, updated_by) "
                    + "VALUES (1, ?, CURRENT_TIMESTAMP, 'Trésorier')", encryptedRate);

            Flyway.configure().dataSource(source).locations("classpath:db/migration")
                    .baselineVersion(MigrationVersion.fromVersion("56")).baselineOnMigrate(true)
                    .target(MigrationVersion.fromVersion("57")).load().migrate();

            LocalDate start = seasonStart();
            assertEquals(1, database.queryForObject("SELECT COUNT(*) FROM accounting_gym_salary_rates WHERE activity_id = 41",
                    Integer.class));
            assertEquals(start, database.queryForObject("SELECT effective_from FROM accounting_gym_salary_rates WHERE activity_id = 41",
                    Date.class).toLocalDate());
            assertEquals(encryptedRate, database.queryForObject(
                    "SELECT session_rate_enc FROM accounting_gym_salary_rates WHERE activity_id = 41", String.class));
            assertEquals(encryptedRate, database.queryForObject(
                    "SELECT session_rate_enc FROM accounting_gym_forecast WHERE id = 1", String.class));
        } finally {
            database.execute("DROP ALL OBJECTS");
        }
    }

    @Test
    void futureRateIsRefusedWithoutHistoryEntry() throws Exception {
        enable();
        long activity = legacyActivity();
        LocalDate tomorrow = today().plusDays(1);

        send(put(FORECAST), bureau(), ratePayload(activity, tomorrow, 32))
                .andExpect(status().isBadRequest());

        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_gym_salary_rates WHERE activity_id = ?",
                Integer.class, activity));
        assertEquals(0, count("accounting_gym_forecast"));
    }

    @Test
    void missingRateMakesActivityAndOverallTotalsUnknown() throws Exception {
        enable();
        long legacy = legacyActivity();
        long dance = createActivity("Danse");
        LocalDate start = seasonStart();
        session(legacy, currentSeason(), start.plusDays(1), false);
        session(dance, currentSeason(), start.plusDays(2), false);
        session(dance, currentSeason(), start.plusDays(3), true);
        setRate(dance, start, 40);

        JsonNode forecast = overview().get("gymForecast");
        JsonNode legacyForecast = activityForecast(forecast, legacy);
        JsonNode danceForecast = activityForecast(forecast, dance);
        assertEquals(1, legacyForecast.get("unknownRateSessions").asInt());
        assertTrue(legacyForecast.get("total").isNull(), legacyForecast.toString());
        assertEquals(0, danceForecast.get("unknownRateSessions").asInt());
        assertMoney("40.00", danceForecast.get("total"), "le total de l'activité connue");
        assertEquals(1, forecast.get("unknownRateSessions").asInt());
        assertTrue(forecast.get("total").isNull(), forecast.toString());
    }

    @Test
    void forecastIncludesCurrentSeasonAndFutureHorizon() throws Exception {
        enable();
        long activity = legacyActivity();
        LocalDate start = seasonStart();
        YearMonth current = YearMonth.from(today());
        session(activity, currentSeason(), start.minusDays(1), false);
        session(activity, currentSeason(), start, false);
        session(activity, currentSeason(), current.atDay(1), false);
        session(activity, currentSeason(), current.plusMonths(23).atDay(2), false);
        session(activity, currentSeason(), current.plusMonths(23).atDay(3), true);
        session(activity, currentSeason(), current.plusMonths(24).atDay(1), false);
        setRate(activity, start, 10);

        JsonNode activityForecast = activityForecast(overview().get("gymForecast"), activity);
        JsonNode months = activityForecast.get("months");
        assertEquals(YearMonth.from(start).toString(), months.get(0).get("month").asText());
        assertEquals(current.plusMonths(23).toString(), months.get(months.size() - 1).get("month").asText());
        assertEquals(3, activityForecast.get("sessions").asInt());
        assertMoney("30.00", activityForecast.get("total"), "saison courante et horizon de vingt-quatre mois");
    }

    @Test
    void plannedSessionsTimesTheRateMonthByMonth() throws Exception {
        enable();
        long activity = legacyActivity();
        LocalDate start = seasonStart();
        LocalDate currentMonth = today().withDayOfMonth(1);
        JsonNode empty = activityForecast(forecast(), activity);
        assertEquals(0, empty.get("months").size());
        assertEquals(0, empty.get("sessions").asInt());
        assertMoney("0.00", empty.get("total"), "aucune séance");

        session(start.minusDays(1), false);
        session(start, false);
        LocalDate previousMonth = currentMonth.minusDays(1);
        if (!previousMonth.isBefore(start)) {
            session(previousMonth, false);
        }
        session(currentMonth, false);
        session(currentMonth.plusMonths(1).plusDays(3), false);
        long second = session(currentMonth.plusMonths(1).plusDays(10), false);
        session(currentMonth.plusMonths(1).plusDays(17), true);
        session(currentMonth.plusMonths(3).plusDays(5), false);
        JsonNode unpriced = activityForecast(forecast(), activity);
        assertEquals(YearMonth.from(start).toString(), unpriced.get("months").get(0).get("month").asText());
        assertEquals(YearMonth.from(currentMonth.plusMonths(3)).toString(),
                unpriced.get("months").get(unpriced.get("months").size() - 1).get("month").asText());
        assertEquals(1 + (previousMonth.isBefore(start) ? 0 : 1) + 1 + 1 + 1 + 1, unpriced.get("sessions").asInt());
        assertTrue(unpriced.get("total").isNull(), "sans taux effectif, le total est inconnu");

        setRate(activity, start, 32.5);
        setRate(activity, currentMonth, 35);
        JsonNode priced = activityForecast(forecast(), activity);
        assertEquals(List.of(start.toString(), currentMonth.toString()), texts(priced.get("rates"), "effectiveFrom"));
        assertMoney("32.50", priced.get("rates").get(0).get("sessionRate"), "taux historique");
        assertMoney("35.00", priced.get("rates").get(1).get("sessionRate"), "taux courant");
        assertTrue(rate().startsWith("enc:v1:") && !rate().equals("35.00"), rate());
        assertEquals(jdbc.queryForObject("SELECT session_rate_enc FROM accounting_gym_salary_rates "
                        + "WHERE activity_id = ? AND effective_from = ?", String.class, activity, Date.valueOf(currentMonth)),
                rate(), "la table historique reste synchronisée pour les anciennes versions");
        assertEquals(1, count("accounting_gym_forecast"));
        String changed = history().getFirst();
        assertTrue(changed.contains("tarif par séance de « Gym »"), changed);
        String details = change(changed).get("details").toString();
        assertTrue(details.contains("••••"), details);
        assertFalse(details.contains("32.50") || details.contains("35.00"), "le montant ne sort pas dans l'Historique");

        long last = lastChangeId();
        String kept = rate();
        setRate(activity, currentMonth, 35.00);
        assertEquals(last, lastChangeId());
        assertEquals(kept, rate());

        send(put("/api/gym/sessions/" + second), bureau(),
                Map.of("sessionDate", currentMonth.plusMonths(1).plusDays(10).toString(), "label", "Séance", "cancelled", true))
                .andExpect(status().isOk());
        JsonNode fewer = activityForecast(forecast(), activity);
        assertEquals(unpriced.get("sessions").asInt() - 1, fewer.get("sessions").asInt());
        assertEquals(1, monthForecast(fewer, YearMonth.from(currentMonth.plusMonths(1))).get("sessions").asInt());

        long beforeRefusals = lastChangeId();
        for (Number wrong : List.of(12.345, -5, 0, 10_000_000)) {
            String refusal = send(put(FORECAST), bureau(), ratePayload(activity, start, wrong))
                    .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertTrue(refusal.contains("Tarif par séance incorrect"), refusal);
        }
        mvc.perform(put(FORECAST).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest());
        assertEquals(kept, rate());
        assertEquals(beforeRefusals, lastChangeId());

        LocalDate later = currentMonth.plusMonths(23).plusDays(2);
        long otherSeason = season(later.getMonthValue() >= 8 ? later.getYear() : later.getYear() - 1);
        assertTrue(otherSeason != currentSeason(), "le 23e mois est dans une autre saison");
        session(otherSeason, later, false);
        session(currentMonth.plusMonths(24), false);
        JsonNode far = activityForecast(forecast(), activity);
        assertEquals(YearMonth.from(currentMonth.plusMonths(23)).toString(),
                far.get("months").get(far.get("months").size() - 1).get("month").asText());
        assertEquals(unpriced.get("sessions").asInt(), far.get("sessions").asInt());

        send(delete(FORECAST).param("activityId", String.valueOf(activity)).param("effectiveFrom", currentMonth.toString()),
                bureau(), null).andExpect(status().isOk());
        JsonNode fallback = activityForecast(forecast(), activity);
        assertEquals(1, fallback.get("rates").size());
        assertMoney("32.50", fallback.get("rates").get(0).get("sessionRate"), "suppression : le taux antérieur reste applicable");
        assertEquals(jdbc.queryForObject("SELECT session_rate_enc FROM accounting_gym_salary_rates "
                        + "WHERE activity_id = ? AND effective_from = ?", String.class, activity, Date.valueOf(start)),
                rate(), "l'ancienne table reflète le dernier taux encore applicable aujourd'hui");
        send(delete(FORECAST).param("activityId", String.valueOf(activity)).param("effectiveFrom", start.toString()),
                bureau(), null).andExpect(status().isOk());
        assertTrue(activityForecast(forecast(), activity).get("total").isNull());
        assertNull(rate());
    }

    @Test
    void keptWhereTheGymIsKeptAndReservedToTheBureau() throws Exception {
        enable();
        long activity = legacyActivity();
        Map<String, Object> thirty = ratePayload(activity, seasonStart(), 30);
        // Droits : ceux de la comptabilité — bureau, une fois qu'elle lui est ouverte, hors lecture seule
        send(put(FORECAST), membre(), thirty).andExpect(status().isForbidden());
        mvc.perform(put(FORECAST).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(thirty)))
                .andExpect(status().isUnauthorized());
        designateEditor("bureau", false);
        send(put(FORECAST), bureau(), thirty).andExpect(status().isForbidden());
        designateEditor("bureau", true);
        mvc.perform(put(FORECAST).with(bureau()).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(thirty)))
                .andExpect(status().isForbidden());
        settings(Map.of("readOnlyMode", true));
        send(put(FORECAST), bureau(), thirty).andExpect(status().isForbidden());
        settings(Map.of("readOnlyMode", false));
        close();
        send(put(FORECAST), bureau(), thirty).andExpect(status().isForbidden());
        assertEquals(0, count("accounting_gym_forecast"), "aucun de ces refus n'a rien écrit");
        ok(send(put(FORECAST), admin(), thirty));
        enable();
        assertMoney("30.00", activityForecast(forecast(), activity).get("rates").get(0).get("sessionRate"),
                "tarif enregistré par l'administrateur");

        // Une comptabilité à part qui n'est pas celle de la Gym : ni prévision, ni réglage
        long kermesse = createBook("Kermesse");
        assertTrue(overviewOf(kermesse).get("gymForecast").isNull());
        String refusal = send(in(put(FORECAST), kermesse), bureau(), ratePayload(activity, today(), 99)).andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(refusal.contains("comptabilité de la Gym"), refusal);
        assertMoney("30.00", activityForecast(forecast(), activity).get("rates").get(0).get("sessionRate"), "rien n'a changé");

        // La Gym a sa comptabilité : la prévision y passe, avec le même tarif ; la principale ne l'a plus
        long gym = ok(send(post(URL + "/books"), bureau(), Map.of("name", "Gym", "gym", true))).get("bookId").asLong();
        assertTrue(overview().get("gymForecast").isNull(), "la principale ne tient plus la Gym");
        assertMoney("30.00", activityForecast(overviewOf(gym).get("gymForecast"), activity)
                .get("rates").get(0).get("sessionRate"), "le tarif suit la Gym");
        ok(send(in(put(FORECAST), gym), bureau(), ratePayload(activity, seasonStart(), 31)));
        assertTrue(history().get(0).startsWith("Comptabilité « Gym » : tarif par séance de « Gym »"), history().get(0));
        send(put(FORECAST), bureau(), ratePayload(activity, today(), 40)).andExpect(status().isBadRequest());
        // … et y revient quand cette comptabilité, vide, est supprimée
        send(in(delete(URL + "/books/" + gym), gym), bureau(), null).andExpect(status().isOk());
        assertMoney("31.00", activityForecast(forecast(), activity).get("rates").get(0).get("sessionRate"),
                "le tarif est celui de la Gym, où qu'elle soit tenue");
    }

    @Test
    void theRateIsUndoneBackedUpAndRestored() throws Exception {
        enable();
        long activity = legacyActivity();
        LocalDate effectiveFrom = seasonStart();
        // Tarif saisi, défait dans l'Historique par un administrateur, puis saisi de nouveau : défaire cette annulation
        // remettrait l'ancien tarif à la place du nouveau. C'est un conflit, et il est dit — le tarif tient toujours
        // dans la même ligne, l'Historique compare donc la bonne (deux lignes, et la plus ancienne l'emportait en silence)
        setRate(activity, effectiveFrom, 30);
        mvc.perform(post("/api/changes/" + lastChangeId() + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        long undone = lastChangeId();
        assertEquals(0, activityForecast(forecast(), activity).get("rates").size(), "saisie défaite : plus de tarif");
        assertEquals(0, count("accounting_gym_salary_rates"));
        setRate(activity, effectiveFrom, 40);
        mvc.perform(post("/api/changes/" + undone + "/undo").with(admin()).with(csrf())).andExpect(status().isConflict());
        assertEquals(1, count("accounting_gym_salary_rates"), "une ligne par activité et date");
        assertMoney("40.00", activityForecast(forecast(), activity).get("rates").get(0).get("sessionRate"),
                "le tarif saisi en dernier reste");

        setRate(activity, effectiveFrom, 28);
        setRate(activity, effectiveFrom, 30);
        // « Annuler » : le tarif d'avant revient
        long change = lastChangeId();
        assertEquals(change, lastOwn().get("id").asLong());
        undoOwn(change).andExpect(status().isOk());
        assertMoney("28.00", activityForecast(forecast(), activity).get("rates").get(0).get("sessionRate"), "tarif d'avant");

        // Sauvegarde : en clair dans le fichier (comme le reste de la comptabilité), rechiffré à l'import
        ObjectNode file = backup();
        assertEquals("28.00", file.get("tables").get("accounting_gym_salary_rates").get(0).get("session_rate_enc").asText());
        setRate(activity, effectiveFrom, 45);
        restore(file);
        assertMoney("28.00", activityForecast(forecast(), activity).get("rates").get(0).get("sessionRate"), "tarif du fichier");
        assertTrue(rate().startsWith("enc:v1:"), rate());
        // Une valeur qui ne se lit pas comme un montant fait refuser tout l'import
        ObjectNode bad = file.deepCopy();
        ((ObjectNode) bad.get("tables").get("accounting_gym_salary_rates").get(0)).put("session_rate_enc", "trente");
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(bad.toString()))
                .andExpect(status().isBadRequest());
        assertMoney("28.00", activityForecast(forecast(), activity).get("rates").get(0).get("sessionRate"),
                "import refusé : rien n'a changé");
        // Une sauvegarde de la version précédente garde le tarif courant, mais ne connaît pas encore l'historique daté
        ObjectNode beforeRateHistory = file.deepCopy();
        ((ObjectNode) beforeRateHistory.get("tables")).remove("accounting_gym_salary_rates");
        restore(beforeRateHistory);
        assertEquals(1, count("accounting_gym_salary_rates"), "le tarif historique est repris depuis la sauvegarde précédente");
        assertMoney("28.00", activityForecast(forecast(), activity).get("rates").get(0).get("sessionRate"),
                "tarif repris depuis la version précédente");
        // Un fichier d'avant l'historique des taux s'importe sans la prévision courante
        ObjectNode old = file.deepCopy();
        ((ObjectNode) old.get("tables")).remove("accounting_gym_forecast");
        ((ObjectNode) old.get("tables")).remove("accounting_gym_salary_rates");
        restore(old);
        assertEquals(0, activityForecast(forecast(), activity).get("rates").size());
        assertEquals(0, count("accounting_gym_forecast"));
        assertEquals(0, count("accounting_gym_salary_rates"));

        // Comptabilité refermée au bureau : il n'y défait plus rien
        setRate(activity, effectiveFrom, 33);
        long closedChange = lastChangeId();
        close();
        undoOwn(closedChange).andExpect(status().isForbidden());
        enable();
        assertMoney("33.00", activityForecast(forecast(), activity).get("rates").get(0).get("sessionRate"),
                "annulation refusée : le tarif n'a pas changé");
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

    /** Séance d'une activité, écrite dans son stockage correspondant. */
    private long session(long activityId, long season, LocalDate date, boolean cancelled) {
        boolean legacy = Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT legacy_storage FROM gym_activities WHERE id = ?", Boolean.class, activityId));
        if (legacy) {
            jdbc.update("INSERT INTO gym_sessions (season_id, session_date, label, cancelled) VALUES (?, ?, 'Séance', ?)",
                    season, Date.valueOf(date), cancelled);
            return jdbc.queryForObject("SELECT MAX(id) FROM gym_sessions", Long.class);
        }
        jdbc.update("INSERT INTO gym_activity_sessions (activity_id, season_id, session_date, label, cancelled) "
                        + "VALUES (?, ?, ?, 'Séance', ?)", activityId, season, Date.valueOf(date), cancelled);
        return jdbc.queryForObject("SELECT MAX(id) FROM gym_activity_sessions", Long.class);
    }

    private long legacyActivity() {
        return jdbc.queryForObject("SELECT id FROM gym_activities WHERE legacy_storage = TRUE", Long.class);
    }

    private long createActivity(String name) throws Exception {
        return ok(send(post("/api/gym/activities"), bureau(), Map.of("name", name))).get("id").asLong();
    }

    private JsonNode setRate(long activityId, LocalDate effectiveFrom, Number amount) throws Exception {
        return ok(send(put(FORECAST), bureau(), ratePayload(activityId, effectiveFrom, amount)));
    }

    private static Map<String, Object> ratePayload(long activityId, LocalDate effectiveFrom, Number amount) {
        return Map.of("activityId", activityId, "effectiveFrom", effectiveFrom.toString(), "sessionRate", amount);
    }

    private static JsonNode activityForecast(JsonNode forecast, long activityId) {
        for (JsonNode activity : forecast.get("activities")) {
            if (activity.get("activityId").asLong() == activityId) {
                return activity;
            }
        }
        throw new AssertionError("Activité " + activityId + " absente de la prévision : " + forecast);
    }

    private static JsonNode monthForecast(JsonNode activityForecast, YearMonth month) {
        for (JsonNode item : activityForecast.get("months")) {
            if (month.toString().equals(item.get("month").asText())) {
                return item;
            }
        }
        throw new AssertionError("Mois " + month + " absent de " + activityForecast);
    }

    private static LocalDate seasonStart() {
        LocalDate current = today();
        return LocalDate.of(current.getMonthValue() >= 8 ? current.getYear() : current.getYear() - 1, 8, 1);
    }

    /** Tarif tel qu'il est en base (null : aucun). */
    private String rate() {
        return jdbc.queryForObject("SELECT session_rate_enc FROM accounting_gym_forecast", String.class);
    }

    private static List<String> texts(JsonNode list, String field) {
        List<String> values = new ArrayList<>();
        list.forEach(item -> values.add(item.get(field).asText()));
        return values;
    }
}
