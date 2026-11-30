package asso.gestion.accounting;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.sql.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Écritures de la comptabilité : recettes, dépenses et mouvements entre comptes, soldes reportés d'un exercice au
 * suivant, bilan par nature, par événement et pour la Gym, chèques reçus et remises à la banque, exercice clos.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountingEntriesTests extends AccountingTestSupport {

    @Test
    void entriesAndBalances() throws Exception {
        enable();
        JsonNode start = overview();
        long courant = accountId(start, "Compte courant");
        long caisse = accountId(start, "Caisse");
        long livret = accountId(start, "Livret A");
        long achats = categoryId(start, "Achats");
        long subventions = categoryId(start, "Subventions");
        long salaires = categoryId(start, "Salaires et charges");
        send(put(URL + "/accounts/" + courant), bureau(), Map.of("openingBalance", new BigDecimal("1000.00"))).andExpect(status().isOk());
        send(put(URL + "/accounts/" + caisse), bureau(), Map.of("openingBalance", new BigDecimal("50.00"))).andExpect(status().isOk());
        long parts = accountId(start, "Parts sociales");
        send(put(URL + "/accounts/" + parts), bureau(), Map.of("openingBalance", new BigDecimal("15.00"))).andExpect(status().isOk());
        long season = currentSeason();
        long loto = event(season, "Loto de test");
        long past = season(2001);
        long old = event(past, "Fête d'autrefois");
        long forgottenEvent = event(past, "Kermesse d'autrefois");
        long first = openExercise(day(400));
        String firstId = String.valueOf(first);

        // Refus : rien n'est enregistré
        List<Map<String, Object>> invalid = new ArrayList<>(List.of(
                entry("DON", day(390), courant, "10.00", "Type inconnu"),
                entry("INCOME", day(390), courant, "0", "Montant nul"),
                entry("INCOME", day(390), courant, "-5.00", "Montant négatif"),
                entry("INCOME", day(390), courant, "1.234", "Trois décimales"),
                entry("INCOME", day(390), courant, "10000000.00", "Montant trop grand"),
                entry("INCOME", day(390), courant, "10.00", " "),
                entry("INCOME", day(390), courant, "10.00", "x".repeat(201)),
                entry("INCOME", day(390), courant, "10.00", "Tiers trop long", "party", "x".repeat(121)),
                entry("INCOME", day(390), courant, "10.00", "Référence trop longue", "reference", "x".repeat(61)),
                entry("INCOME", day(390), 999999, "10.00", "Compte inconnu"),
                entry("INCOME", day(390), courant, "10.00", "Nature inconnue", "categoryId", 999999),
                entry("INCOME", day(390), courant, "10.00", "Événement inconnu", "eventId", 999999),
                entry("INCOME", day(390), courant, "10.00", "Gym et événement à la fois", "gym", true, "eventId", loto),
                entry("INCOME", day(390), courant, "10.00", "Mode inconnu", "paymentMode", "BITCOIN"),
                entry("TRANSFER", day(390), courant, "10.00", "Mouvement sans destination"),
                entry("TRANSFER", day(390), courant, "10.00", "Mouvement vers le même compte", "toAccountId", courant),
                entry("TRANSFER", day(390), courant, "10.00", "Mouvement vers un compte inconnu", "toAccountId", 999999),
                entry("INCOME", day(-1), courant, "10.00", "Date de demain"),
                // Un texte qui imite une valeur chiffrée serait pris pour telle à la relecture
                entry("INCOME", day(390), courant, "10.00", "enc:v1:AAAA"),
                entry("INCOME", day(390), courant, "10.00", "Tiers qui imite une valeur chiffrée", "party", " enc:v1:AAAA"),
                entry("INCOME", day(390), courant, "10.00", "Référence qui imite une valeur chiffrée", "reference", "enc:v1:AAAA")));
        for (String missing : List.of("date", "amount", "kind", "accountId")) {
            Map<String, Object> body = entry("INCOME", day(390), courant, "10.00", "Sans " + missing);
            body.remove(missing);
            invalid.add(body);
        }
        for (Map<String, Object> bad : invalid) {
            assertEquals(400, statusOf(post(URL + "/entries"), bureau(), bad), String.valueOf(bad.get("label")));
        }
        send(post(URL + "/entries"), membre(), entry("INCOME", day(390), courant, "10.00", "Par un membre")).andExpect(status().isForbidden());
        assertEquals(0, entryCount());

        // Recettes, dépenses, mouvement entre comptes
        long grant = add(entry("INCOME", day(390), courant, "200.00", "Subvention de la mairie", "categoryId", subventions,
                "paymentMode", "VIREMENT", "party", " Mairie ", "reference", "VIR-12"));
        long prizes = add(entry("EXPENSE", day(380), courant, "84.30", "Lots du loto", "categoryId", achats, "eventId", loto,
                "paymentMode", "CARTE"));
        long salary = add(entry("EXPENSE", day(370), courant, "300.00", "Salaire du professeur", "categoryId", salaires, "gym", true,
                "paymentMode", "VIREMENT"));
        long fees = add(entry("INCOME", day(365), courant, "120.00", "Cotisations de la gym", "gym", true));
        // Un mouvement n'a ni nature ni rattachement, même envoyés
        long cash = add(entry("TRANSFER", day(360), caisse, "30.00", "Dépôt d'espèces", "toAccountId", courant, "paymentMode", "ESPECES",
                "categoryId", achats, "eventId", loto, "gym", true));
        long bar = add(entry("INCOME", day(350), caisse, "15.50", "Buvette du loto", "eventId", loto, "paymentMode", "ESPECES"));
        long souvenir = add(entry("EXPENSE", day(340), caisse, "5.00", "Souvenir", "eventId", old));

        // En base : montant, libellé, tiers et référence chiffrés
        Map<String, Object> row = jdbc.queryForMap("SELECT amount_enc, label_enc, party_enc, reference_enc FROM accounting_entries WHERE id = ?", grant);
        for (Map.Entry<String, Object> column : row.entrySet()) {
            assertTrue(String.valueOf(column.getValue()).startsWith("enc:v1:"), column.getKey() + " chiffré : " + column.getValue());
        }
        assertFalse(row.toString().contains("Subvention") || row.toString().contains("Mairie") || row.toString().contains("VIR-12"), row.toString());
        assertNull(jdbc.queryForObject("SELECT party_enc FROM accounting_entries WHERE id = ?", String.class, prizes), "tiers absent : rien");

        JsonNode o = overview(first);
        assertEquals(List.of(souvenir, bar, cash, fees, salary, prizes, grant), ids(o.get("entries")), "de la plus récente à la plus ancienne");
        JsonNode read = byId(o.get("entries"), grant);
        assertEquals("Subvention de la mairie", read.get("label").asText());
        assertEquals("Mairie", read.get("party").asText());
        assertEquals("VIR-12", read.get("reference").asText());
        assertEquals("VIREMENT", read.get("paymentMode").asText());
        assertEquals("INCOME", read.get("kind").asText());
        assertEquals(day(390), read.get("date").asText());
        assertEquals(subventions, read.get("categoryId").asLong());
        assertEquals(courant, read.get("accountId").asLong());
        assertMoney("200.00", read.get("amount"), "montant");
        assertFalse(read.get("reconciled").asBoolean());
        assertEquals("bureau", read.get("updatedBy").asText());
        assertEquals(0, read.get("attachments").size());
        JsonNode moved = byId(o.get("entries"), cash);
        assertTrue(moved.get("categoryId").isNull() && moved.get("eventId").isNull() && !moved.get("gym").asBoolean(), moved.toString());
        assertEquals(courant, moved.get("toAccountId").asLong());
        assertTrue(byId(o.get("entries"), salary).get("gym").asBoolean());
        assertEquals(loto, byId(o.get("entries"), bar).get("eventId").asLong());

        // Soldes : début de l'exercice, recettes, dépenses, mouvements reçus moins émis, fin
        JsonNode bank = byId(o.get("accounts"), courant);
        assertMoney("1000.00", bank.get("opening"), "compte courant, début");
        assertMoney("320.00", bank.get("income"), "compte courant, recettes");
        assertMoney("384.30", bank.get("expense"), "compte courant, dépenses");
        assertMoney("30.00", bank.get("transfers"), "compte courant, mouvements");
        assertMoney("965.70", bank.get("balance"), "compte courant, solde");
        assertEquals(5, bank.get("entryCount").asInt());
        JsonNode till = byId(o.get("accounts"), caisse);
        assertMoney("50.00", till.get("opening"), "caisse, début");
        assertMoney("15.50", till.get("income"), "caisse, recettes");
        assertMoney("5.00", till.get("expense"), "caisse, dépenses");
        assertMoney("-30.00", till.get("transfers"), "caisse, mouvements");
        assertMoney("30.50", till.get("balance"), "caisse, solde");
        assertEquals(3, till.get("entryCount").asInt());
        assertMoney("0", byId(o.get("accounts"), livret).get("balance"), "livret");
        assertEquals(0, byId(o.get("accounts"), livret).get("entryCount").asInt());
        assertEquals(1, byId(o.get("categories"), achats).get("entryCount").asInt(), "le mouvement n'a pas gardé la nature");

        // Bilan : total, fonctionnement général, Gym, par événement, par nature — les mouvements n'y comptent pas
        JsonNode summary = o.get("summary");
        assertTotals("335.50", "389.30", summary.get("total"), "total");
        assertTotals("200.00", "0", summary.get("general"), "fonctionnement général");
        assertTotals("120.00", "300.00", summary.get("gym"), "Gym");
        assertEquals(2, summary.get("byEvent").size());
        assertTotals("15.50", "84.30", byKey(summary.get("byEvent"), "eventId", loto), "loto");
        assertTotals("0", "5.00", byKey(summary.get("byEvent"), "eventId", old), "fête d'autrefois");
        assertEquals(4, summary.get("byCategory").size());
        assertTotals("200.00", "0", byKey(summary.get("byCategory"), "categoryId", subventions), "subventions");
        assertTotals("0", "84.30", byKey(summary.get("byCategory"), "categoryId", achats), "achats");
        assertTotals("0", "300.00", byKey(summary.get("byCategory"), "categoryId", salaires), "salaires");
        assertTotals("135.50", "5.00", byKey(summary.get("byCategory"), "categoryId", null), "sans nature");

        // Événements proposés : ceux des saisons proches de l'exercice, et ceux que citent ses écritures
        List<Long> events = ids(o.get("events"));
        assertTrue(events.contains(loto) && events.contains(old), "événement de la saison et événement ancien cité : " + events);
        assertFalse(events.contains(forgottenEvent), "événement ancien que rien ne cite");
        JsonNode listed = byId(o.get("events"), loto);
        assertEquals("Loto de test", listed.get("name").asText());
        int seasonYear = jdbc.queryForObject("SELECT start_year FROM seasons WHERE id = ?", Integer.class, season);
        assertEquals(seasonYear + "–" + (seasonYear + 1), listed.get("season").asText());

        // Modification : montant, compte, date, mode ; les soldes suivent
        JsonNode changed = ok(send(put(URL + "/entries/" + prizes).param("exerciseId", firstId), bureau(), entry("EXPENSE", day(379), caisse,
                "90.00", "Lots du loto, en espèces", "categoryId", achats, "eventId", loto, "paymentMode", "ESPECES")));
        JsonNode edited = byId(changed.get("entries"), prizes);
        assertEquals("Lots du loto, en espèces", edited.get("label").asText());
        assertEquals(day(379), edited.get("date").asText());
        assertEquals("ESPECES", edited.get("paymentMode").asText());
        assertMoney("1050.00", byId(changed.get("accounts"), courant).get("balance"), "compte courant après modification");
        assertMoney("-59.50", byId(changed.get("accounts"), caisse).get("balance"), "caisse après modification");
        send(put(URL + "/entries/999999"), bureau(), entry("EXPENSE", day(379), caisse, "90.00", "Fantôme")).andExpect(status().isNotFound());
        send(put(URL + "/entries/" + prizes), bureau(), entry("EXPENSE", day(379), caisse, "0", "Montant nul")).andExpect(status().isBadRequest());
        send(put(URL + "/entries/" + prizes), bureau(), entry("EXPENSE", day(500), caisse, "90.00", "Avant le premier exercice"))
                .andExpect(status().isBadRequest());
        send(put(URL + "/entries/" + prizes), membre(), entry("EXPENSE", day(379), caisse, "1.00", "Par un membre")).andExpect(status().isForbidden());
        assertMoney("90.00", byId(overview(first).get("entries"), prizes).get("amount"), "refus sans effet");

        // Pointage : la ligne figure sur le relevé
        JsonNode pointed = ok(send(put(URL + "/entries/" + grant + "/reconciled").param("exerciseId", firstId), bureau(), Map.of("reconciled", true)));
        assertTrue(byId(pointed.get("entries"), grant).get("reconciled").asBoolean());
        assertEquals("Subvention de la mairie", byId(pointed.get("entries"), grant).get("label").asText());
        send(put(URL + "/entries/999999/reconciled"), bureau(), Map.of("reconciled", true)).andExpect(status().isNotFound());
        send(put(URL + "/entries/" + grant + "/reconciled"), bureau(), Map.of()).andExpect(status().isBadRequest());
        send(put(URL + "/entries/" + grant + "/reconciled"), membre(), Map.of("reconciled", false)).andExpect(status().isForbidden());

        // Compte ou nature portés par des écritures : pas de suppression
        send(delete(URL + "/accounts/" + caisse), bureau(), null).andExpect(status().isBadRequest());
        send(delete(URL + "/categories/" + achats), bureau(), null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("1 écriture")));
        // Événement supprimé : ses écritures restent, en fonctionnement général
        jdbc.update("DELETE FROM association_events WHERE id = ?", loto);
        JsonNode orphan = overview(first);
        assertTrue(byId(orphan.get("entries"), prizes).get("eventId").isNull());
        assertTotals("215.50", "90.00", orphan.get("summary").get("general"), "fonctionnement général sans l'événement");
        assertEquals(1, orphan.get("summary").get("byEvent").size());

        // Suppression
        JsonNode lighter = ok(send(delete(URL + "/entries/" + souvenir).param("exerciseId", firstId), bureau(), null));
        assertFalse(ids(lighter.get("entries")).contains(souvenir));
        assertFalse(ids(lighter.get("events")).contains(old), "l'événement ancien n'est plus cité");
        send(delete(URL + "/entries/" + souvenir), bureau(), null).andExpect(status().isNotFound());
        send(delete(URL + "/entries/" + bar), membre(), null).andExpect(status().isForbidden());

        // Exercice suivant : il repart des soldes de fin du précédent
        closeExercise(first, day(100));
        long second = openExercise(null);
        long rent = add(entry("EXPENSE", day(90), courant, "50.00", "Location de la salle"));
        JsonNode next = overview(second);
        assertEquals(List.of(rent), ids(next.get("entries")));
        assertMoney("1050.00", byId(next.get("accounts"), courant).get("opening"), "report du compte courant");
        assertMoney("1000.00", byId(next.get("accounts"), courant).get("balance"), "compte courant, exercice suivant");
        assertMoney("-54.50", byId(next.get("accounts"), caisse).get("opening"), "report de la caisse");
        assertMoney("1000.00", byId(next.get("accounts"), courant).get("openingBalance"), "solde de départ inchangé");
        assertTotals("0", "50.00", next.get("summary").get("total"), "exercice suivant");
        assertMoney("1050.00", byId(overview(first).get("accounts"), courant).get("balance"), "l'exercice clos garde ses chiffres");

        // Exercice clos : solde de départ figé (le nom se change toujours), écritures figées, sauf le pointage
        send(put(URL + "/accounts/" + courant), bureau(), Map.of("openingBalance", new BigDecimal("1.00"))).andExpect(status().isConflict());
        send(put(URL + "/accounts/" + courant), bureau(), Map.of("name", "Compte chèques", "openingBalance", new BigDecimal("1000")))
                .andExpect(status().isOk());
        // … ni par un compte ajouté ou supprimé avec un solde de départ : il entrerait dans les soldes de l'exercice clos, ou en sortirait
        send(post(URL + "/accounts"), bureau(), Map.of("name", "Livret B", "openingBalance", new BigDecimal("500.00"))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(containsString("mouvement")));
        long livretB = accountId(ok(send(post(URL + "/accounts"), bureau(), Map.of("name", "Livret B", "kind", "SAVINGS", "openingBalance", 0))), "Livret B");
        send(delete(URL + "/accounts/" + parts), bureau(), null).andExpect(status().isConflict());
        assertMoney("15.00", byId(overview(first).get("accounts"), parts).get("balance"), "parts sociales toujours là");
        send(delete(URL + "/accounts/" + livretB), bureau(), null).andExpect(status().isOk());
        send(put(URL + "/entries/" + grant), bureau(), entry("INCOME", day(390), courant, "201.00", "Subvention")).andExpect(status().isConflict());
        send(delete(URL + "/entries/" + grant), bureau(), null).andExpect(status().isConflict());
        send(put(URL + "/entries/" + grant), bureau(), entry("INCOME", day(80), courant, "200.00", "Vers l'exercice ouvert"))
                .andExpect(status().isConflict());
        send(put(URL + "/entries/" + rent), bureau(), entry("EXPENSE", day(200), courant, "50.00", "Vers l'exercice clos"))
                .andExpect(status().isConflict());
        assertEquals(day(390), byId(overview(first).get("entries"), grant).get("date").asText());
        assertEquals(day(90), byId(overview(second).get("entries"), rent).get("date").asText());
        assertTrue(byId(ok(send(put(URL + "/entries/" + bar + "/reconciled").param("exerciseId", firstId), bureau(), Map.of("reconciled", true)))
                .get("entries"), bar).get("reconciled").asBoolean(), "le pointage reste permis");

        // Pour mémoire : cotisations notées payées pendant chaque exercice dans les onglets Adhérents et Gym
        JsonNode before1 = overview(first).get("reminders");
        JsonNode before2 = overview(second).get("reminders");
        String adherent = "INSERT INTO adherents (season_id, last_name, fee_paid, fee_paid_at, fee_amount) VALUES (?, ?, ?, ?, ?)";
        jdbc.update(adherent, season, "Premier exercice", true, Date.valueOf(day(300)), new BigDecimal("25.00"));
        jdbc.update(adherent, season, "Second exercice", true, Date.valueOf(day(50)), new BigDecimal("30.00"));
        jdbc.update(adherent, season, "Non payée", false, Date.valueOf(day(300)), new BigDecimal("99.00"));
        jdbc.update(adherent, season, "Avant le premier exercice", true, Date.valueOf(day(450)), new BigDecimal("40.00"));
        jdbc.update("INSERT INTO gym_participants (season_id, last_name) VALUES (?, 'Participant de test')", season);
        long participant = jdbc.queryForObject("SELECT MAX(id) FROM gym_participants", Long.class);
        String payment = "INSERT INTO gym_payments (participant_id, paid_on, amount, mode) VALUES (?, ?, ?, 'CHEQUE')";
        jdbc.update(payment, participant, Date.valueOf(day(300)), new BigDecimal("60.00"));
        jdbc.update(payment, participant, Date.valueOf(day(50)), new BigDecimal("45.00"));
        jdbc.update(payment, participant, null, new BigDecimal("10.00"));
        JsonNode after1 = overview(first).get("reminders");
        JsonNode after2 = overview(second).get("reminders");
        assertEquals(0, new BigDecimal("25.00").compareTo(gained(before1, after1, "adherentFees")), "cotisations, premier exercice");
        assertEquals(0, new BigDecimal("60.00").compareTo(gained(before1, after1, "gymPayments")), "paiements Gym, premier exercice");
        assertEquals(0, new BigDecimal("30.00").compareTo(gained(before2, after2, "adherentFees")), "cotisations, second exercice");
        assertEquals(0, new BigDecimal("45.00").compareTo(gained(before2, after2, "gymPayments")), "paiements Gym, second exercice");

        // Écriture ajoutée après coup dans l'exercice rouvert par un administrateur : le report de l'exercice suivant suit
        ok(send(post(URL + "/exercises/" + first + "/reopen"), admin(), null));
        add(entry("EXPENSE", day(200), courant, "40.00", "Facture oubliée"));
        assertMoney("1010.00", byId(overview(second).get("accounts"), courant).get("opening"), "report après l'écriture ajoutée");
        assertMoney("960.00", byId(overview(second).get("accounts"), courant).get("balance"), "solde après l'écriture ajoutée");
    }

    private static BigDecimal gained(JsonNode before, JsonNode after, String field) {
        return new BigDecimal(after.get(field).asText()).subtract(new BigDecimal(before.get(field).asText()));
    }

    @Test
    void chequesAndDeposits() throws Exception {
        enable();
        JsonNode start = overview();
        long cheques = accountId(start, "Chèques à déposer");
        long courant = accountId(start, "Compte courant");
        long caisse = accountId(start, "Caisse");
        long otherCheques = accountId(ok(send(post(URL + "/accounts"), bureau(), Map.of("name", "Chèques vacances", "kind", "CHEQUES"))),
                "Chèques vacances");
        long first = openExercise(day(400));
        String firstId = String.valueOf(first);
        long a = add(entry("INCOME", day(300), cheques, "20.00", "Cotisation A", "paymentMode", "CHEQUE", "reference", "0001"));
        long b = add(entry("INCOME", day(299), cheques, "35.00", "Cotisation B", "paymentMode", "CHEQUE"));
        long fete = event(season(2001), "Fête d'autrefois");
        long c = add(entry("INCOME", day(120), cheques, "15.00", "Cotisation C", "paymentMode", "CHEQUE", "eventId", fete));
        long holiday = add(entry("INCOME", day(300), otherCheques, "50.00", "Chèque vacances"));
        long transfer = add(entry("INCOME", day(300), courant, "10.00", "Virement reçu"));
        long issued = add(entry("EXPENSE", day(298), courant, "42.00", "Assurance", "paymentMode", "CHEQUE", "reference", "7001"));
        JsonNode o = overview(first);
        assertEquals(List.of(c, b, holiday, a), ids(o.get("chequesToDeposit")), "chèques reçus pas encore remis");
        assertEquals(List.of(issued), ids(o.get("chequesIssued")), "chèque émis pas encore débité");
        assertMoney("70.00", byId(o.get("accounts"), cheques).get("balance"), "chèques en attente");

        // Remise refusée : rien n'est enregistré
        String deposits = URL + "/deposits";
        for (Map<String, Object> bad : List.<Map<String, Object>>of(
                Map.of("date", day(290), "toAccountId", courant, "chequeIds", List.of()),
                Map.of("date", day(290), "toAccountId", courant),
                Map.of("date", day(290), "toAccountId", courant, "chequeIds", List.of(a, a)),
                Map.of("date", day(290), "toAccountId", courant, "chequeIds", List.of(999999)),
                Map.of("date", day(290), "toAccountId", courant, "chequeIds", List.of(transfer)),
                Map.of("date", day(290), "toAccountId", courant, "chequeIds", List.of(issued)),
                Map.of("date", day(290), "toAccountId", courant, "chequeIds", List.of(a, holiday)),
                Map.of("date", day(290), "toAccountId", cheques, "chequeIds", List.of(a)),
                Map.of("date", day(290), "toAccountId", otherCheques, "chequeIds", List.of(a)),
                Map.of("date", day(290), "toAccountId", 999999, "chequeIds", List.of(a)),
                Map.of("date", day(290), "chequeIds", List.of(a)),
                Map.of("toAccountId", courant, "chequeIds", List.of(a)),
                Map.of("date", day(301), "toAccountId", courant, "chequeIds", List.of(a)),
                Map.of("date", day(-1), "toAccountId", courant, "chequeIds", List.of(a)),
                Map.of("date", day(290), "toAccountId", courant, "chequeIds", List.of(a), "reference", "x".repeat(61)))) {
            assertEquals(400, statusOf(post(deposits), bureau(), bad), bad.toString());
        }
        send(post(deposits), membre(), Map.of("date", day(290), "toAccountId", courant, "chequeIds", List.of(a, b))).andExpect(status().isForbidden());
        assertEquals(6, entryCount());

        // Remise de deux chèques : un mouvement du total vers la banque, auquel les chèques sont liés
        JsonNode done = ok(send(post(deposits).param("exerciseId", firstId), bureau(),
                Map.of("date", day(290), "toAccountId", courant, "chequeIds", List.of(a, b), "reference", "BR-1")));
        long deposit = lastEntry();
        JsonNode slip = byId(done.get("entries"), deposit);
        assertEquals("TRANSFER", slip.get("kind").asText());
        assertEquals(cheques, slip.get("accountId").asLong());
        assertEquals(courant, slip.get("toAccountId").asLong());
        assertMoney("55.00", slip.get("amount"), "total de la remise");
        assertEquals("Remise de 2 chèques", slip.get("label").asText());
        // La remise dit combien de chèques elle porte (l'écran fige alors son montant et ses comptes) ; une autre écriture : aucun
        assertEquals(2, slip.get("chequeCount").asInt());
        assertEquals(0, byId(done.get("entries"), a).get("chequeCount").asInt());
        assertEquals(0, byId(done.get("entries"), issued).get("chequeCount").asInt());
        assertEquals("CHEQUE", slip.get("paymentMode").asText());
        assertEquals("BR-1", slip.get("reference").asText());
        assertEquals(day(290), slip.get("date").asText());
        assertEquals(deposit, byId(done.get("entries"), a).get("depositId").asLong());
        assertEquals(deposit, byId(done.get("entries"), b).get("depositId").asLong());
        assertTrue(byId(done.get("entries"), c).get("depositId").isNull());
        assertEquals(List.of(c, holiday), ids(done.get("chequesToDeposit")));
        assertMoney("15.00", byId(done.get("accounts"), cheques).get("balance"), "chèques restants");
        assertMoney("23.00", byId(done.get("accounts"), courant).get("balance"), "banque après la remise");

        // Chèque remis : montant, compte et type figés, suppression refusée ; le reste se corrige
        send(put(URL + "/entries/" + a), bureau(), entry("INCOME", day(300), cheques, "21.00", "Cotisation A")).andExpect(status().isBadRequest());
        send(put(URL + "/entries/" + a), bureau(), entry("INCOME", day(300), courant, "20.00", "Cotisation A")).andExpect(status().isBadRequest());
        send(put(URL + "/entries/" + a), bureau(), entry("EXPENSE", day(300), cheques, "20.00", "Cotisation A")).andExpect(status().isBadRequest());
        send(put(URL + "/entries/" + a), bureau(), entry("INCOME", day(280), cheques, "20.00", "Daté après sa remise")).andExpect(status().isBadRequest());
        send(put(URL + "/entries/" + a), bureau(), entry("INCOME", day(300), cheques, "20.00", "Cotisation de A", "paymentMode", "CHEQUE",
                "reference", "0001")).andExpect(status().isOk());
        JsonNode kept = byId(overview(first).get("entries"), a);
        assertEquals("Cotisation de A", kept.get("label").asText());
        assertEquals(deposit, kept.get("depositId").asLong(), "le lien avec la remise est gardé");
        send(delete(URL + "/entries/" + a), bureau(), null).andExpect(status().isBadRequest());
        send(post(deposits), bureau(), Map.of("date", day(280), "toAccountId", courant, "chequeIds", List.of(a))).andExpect(status().isBadRequest());
        // La remise : montant, comptes et type figés ; date (jamais avant un de ses chèques), libellé et référence se corrigent
        send(put(URL + "/entries/" + deposit), bureau(), entry("TRANSFER", day(290), cheques, "50.00", "Remise", "toAccountId", courant))
                .andExpect(status().isBadRequest());
        send(put(URL + "/entries/" + deposit), bureau(), entry("TRANSFER", day(290), cheques, "55.00", "Remise", "toAccountId", caisse))
                .andExpect(status().isBadRequest());
        send(put(URL + "/entries/" + deposit), bureau(), entry("INCOME", day(290), cheques, "55.00", "Remise")).andExpect(status().isBadRequest());
        send(put(URL + "/entries/" + deposit), bureau(), entry("TRANSFER", day(305), cheques, "55.00", "Remise", "toAccountId", courant))
                .andExpect(status().isBadRequest());
        send(put(URL + "/entries/" + deposit), bureau(), entry("TRANSFER", day(289), cheques, "55.00", "Remise du lundi", "toAccountId", courant,
                "paymentMode", "CHEQUE")).andExpect(status().isOk());
        assertEquals("Remise du lundi", byId(overview(first).get("entries"), deposit).get("label").asText());

        // Chèque émis : « à débiter » tant qu'il n'est pas pointé
        send(put(URL + "/entries/" + issued + "/reconciled"), bureau(), Map.of("reconciled", true)).andExpect(status().isOk());
        assertEquals(0, overview(first).get("chequesIssued").size());

        // Supprimer la remise libère ses chèques
        JsonNode released = ok(send(delete(URL + "/entries/" + deposit).param("exerciseId", firstId), bureau(), null));
        assertEquals(List.of(c, b, holiday, a), ids(released.get("chequesToDeposit")));
        assertTrue(byId(released.get("entries"), a).get("depositId").isNull());
        assertMoney("70.00", byId(released.get("accounts"), cheques).get("balance"), "chèques de nouveau en attente");

        // D'un exercice à l'autre : un chèque reçu avant l'AG et pas encore remis reste à déposer dans l'exercice suivant
        send(post(deposits), bureau(), Map.of("date", day(290), "toAccountId", courant, "chequeIds", List.of(a, b))).andExpect(status().isOk());
        long firstDeposit = lastEntry();
        send(post(deposits), bureau(), Map.of("date", day(290), "toAccountId", courant, "chequeIds", List.of(holiday))).andExpect(status().isOk());
        closeExercise(first, day(100));
        long second = openExercise(null);
        String secondId = String.valueOf(second);
        long d = add(entry("INCOME", day(80), cheques, "12.00", "Cotisation D", "paymentMode", "CHEQUE"));
        JsonNode next = overview(second);
        assertEquals(List.of(d, c), ids(next.get("chequesToDeposit")));
        assertEquals(List.of(c), ids(overview(first).get("chequesToDeposit")), "exercice clos : jusqu'à sa date de fin");
        assertTrue(ids(next.get("events")).contains(fete), "événement ancien cité par un chèque encore à déposer : " + next.get("events"));
        assertMoney("15.00", byId(next.get("accounts"), cheques).get("opening"), "report du compte des chèques");
        // La remise se date dans l'exercice ouvert, même pour un chèque de l'exercice clos
        send(post(deposits), bureau(), Map.of("date", day(110), "toAccountId", courant, "chequeIds", List.of(c))).andExpect(status().isConflict());
        JsonNode late = ok(send(post(deposits).param("exerciseId", secondId), bureau(),
                Map.of("date", day(90), "toAccountId", courant, "chequeIds", List.of(c))));
        long secondDeposit = lastEntry();
        assertEquals(List.of(d), ids(late.get("chequesToDeposit")));
        assertEquals("Remise de 1 chèque", byId(late.get("entries"), secondDeposit).get("label").asText());
        assertEquals(1, byId(late.get("entries"), secondDeposit).get("chequeCount").asInt(), "chèque d'un exercice précédent compté");
        assertEquals(secondDeposit, byId(overview(first).get("entries"), c).get("depositId").asLong());
        assertMoney("12.00", byId(late.get("accounts"), cheques).get("balance"), "compte des chèques après la remise");
        // Le chèque de l'exercice clos reste figé, sauf le pointage ; la remise de l'exercice clos ne se supprime plus
        send(put(URL + "/entries/" + c), bureau(), entry("INCOME", day(120), cheques, "15.00", "Autre libellé")).andExpect(status().isConflict());
        send(delete(URL + "/entries/" + c), bureau(), null).andExpect(status().isConflict());
        send(put(URL + "/entries/" + c + "/reconciled"), bureau(), Map.of("reconciled", true)).andExpect(status().isOk());
        send(delete(URL + "/entries/" + firstDeposit), bureau(), null).andExpect(status().isConflict());
        assertEquals(firstDeposit, byId(overview(first).get("entries"), a).get("depositId").asLong());
        // La remise de l'exercice ouvert se supprime : le chèque de l'exercice clos redevient « à déposer »
        JsonNode undone = ok(send(delete(URL + "/entries/" + secondDeposit).param("exerciseId", secondId), bureau(), null));
        assertEquals(List.of(d, c), ids(undone.get("chequesToDeposit")));
        assertTrue(byId(overview(first).get("entries"), c).get("depositId").isNull());
        assertTrue(byId(overview(first).get("entries"), c).get("reconciled").asBoolean());
    }
}
