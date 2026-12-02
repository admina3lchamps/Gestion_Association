package asso.gestion.accounting;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Plusieurs écritures d'un geste : {@code PUT /api/accounting/entries/bulk} change ce qui les classe (rattachement,
 * nature, mode de paiement, compte, état, pointage), {@code POST /api/accounting/entries/bulk-delete} les supprime.
 * Tout ou rien, une seule action de l'Historique, les mêmes contrôles que pour une écriture — et le refus nomme
 * l'écriture qui l'a causé.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(InMemoryReceiptStore.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountingBulkTests extends AccountingTestSupport {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final String BULK = URL + "/entries/bulk";
    private static final String BULK_DELETE = URL + "/entries/bulk-delete";
    private static final String UNTOUCHED = "Rien n'a été modifié.";

    @Test
    void bulkEditIsAllOrNothing() throws Exception {
        enable();
        JsonNode start = overview();
        long courant = accountId(start, "Compte courant");
        long caisse = accountId(start, "Caisse");
        long cheques = accountId(start, "Chèques à déposer");
        long achats = categoryId(start, "Achats");
        long dons = categoryId(start, "Dons");
        long exercise = openExercise(day(200));
        long buvette = addScope("Buvette");
        String coupon = byName(ok(send(post(URL + "/payment-modes"), bureau(), Map.of("name", "Coupon sport"))).get("paymentModes"), "Coupon sport")
                .get("code").asText();
        long season = currentSeason();
        long loto = event(season, "Loto de test");
        long syrups = add(entry("EXPENSE", day(100), courant, "10.00", "Sirops"));
        long cups = add(entry("EXPENSE", day(99), courant, "20.00", "Gobelets", "categoryId", dons));
        long posters = add(entry("EXPENSE", day(98), courant, "30.00", "Affiches", "reconciled", true));
        long bar = add(entry("INCOME", day(97), courant, "40.00", "Buvette du samedi"));
        long move = add(entry("TRANSFER", day(96), courant, "50.00", "Vers la caisse", "toAccountId", caisse));
        long cheque = add(entry("INCOME", day(95), cheques, "15.00", "Cotisation", "paymentMode", "CHEQUE"));
        send(post(URL + "/deposits"), bureau(), Map.of("date", day(90), "toAccountId", courant, "chequeIds", List.of(cheque))).andExpect(status().isOk());
        long deposit = lastEntry();
        long kermesse = createBook("Kermesse");
        JsonNode other = defaultsIn(kermesse);
        long kCourant = accountId(other, "Compte courant");
        long kDons = categoryId(other, "Dons");
        openExerciseIn(kermesse, day(200));
        long kEntry = addIn(kermesse, entry("EXPENSE", day(100), kCourant, "5.00", "Affiches de la kermesse"));
        long kScope = scopeId(ok(send(in(post(URL + "/scopes"), kermesse), bureau(), Map.of("name", "Stand"))), "Stand");

        // Rattachement, nature et mode de paiement de trois écritures, d'un geste
        int traced = changes().size();
        JsonNode done = ok(edit(bulk(List.of(syrups, cups, bar), "scope", "scope:" + buvette, "categoryId", achats, "paymentMode", coupon)));
        for (long id : List.of(syrups, cups, bar)) {
            JsonNode e = byId(done.get("entries"), id);
            assertEquals(buvette, e.get("scopeId").asLong());
            assertEquals(achats, e.get("categoryId").asLong());
            assertEquals(coupon, e.get("paymentMode").asText());
            assertEquals("bureau", e.get("updatedBy").asText());
        }
        assertTrue(byId(done.get("entries"), posters).get("scopeId").isNull(), "une écriture non cochée ne change pas");
        assertEquals(traced + 1, changes().size(), "une seule action de l'Historique");
        assertEquals("Comptabilité : modification de 3 écritures", history().get(0));
        String stored = jdbc.queryForList("SELECT before_json, after_json FROM change_log_row").toString() + jdbc.queryForList("SELECT label FROM change_log");
        assertFalse(stored.contains("Sirops") || stored.contains("Gobelets"), "l'Historique ne garde rien du texte d'une écriture");
        // Son auteur la défait d'un coup
        long change = lastChangeId();
        assertEquals(change, lastOwn().get("id").asLong());
        undoOwn(change).andExpect(status().isOk());
        JsonNode undone = overview();
        assertTrue(byId(undone.get("entries"), syrups).get("scopeId").isNull() && byId(undone.get("entries"), syrups).get("paymentMode").isNull());
        assertEquals(dons, byId(undone.get("entries"), cups).get("categoryId").asLong(), "chaque écriture retrouve SA valeur d'avant");
        assertTrue(byId(undone.get("entries"), bar).get("categoryId").isNull());

        // ----- Refus : rien n'est modifié, et l'écriture en cause est nommée
        String before = accountingState();
        edit(bulk(List.of(syrups, move, cups), "categoryId", achats)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(allOf(containsString(named(96, "Vers la caisse")), containsString("mouvement entre comptes"),
                        containsString(UNTOUCHED))));
        edit(bulk(List.of(syrups, bar), "pending", "ATTENTE")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(allOf(containsString(named(97, "Buvette du samedi")), containsString("seule une dépense"),
                        containsString(UNTOUCHED))));
        edit(bulk(List.of(syrups, posters), "pending", "EN_COURS")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(allOf(containsString(named(98, "Affiches")), containsString("pointée"), containsString(UNTOUCHED))));
        edit(bulk(List.of(syrups, cheque), "accountId", caisse)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(allOf(containsString(named(95, "Cotisation")), containsString("remis à la banque"),
                        containsString(UNTOUCHED))));
        // Une écriture, un compte, une nature ou un rattachement d'une autre comptabilité ; un mode ou un événement inconnu
        edit(bulk(List.of(syrups, kEntry), "categoryId", achats)).andExpect(status().isNotFound());
        send(in(put(BULK), kermesse), bureau(), bulk(List.of(kEntry, syrups), "categoryId", kDons)).andExpect(status().isNotFound());
        edit(bulk(List.of(syrups), "accountId", kCourant)).andExpect(status().isBadRequest());
        edit(bulk(List.of(syrups), "categoryId", kDons)).andExpect(status().isBadRequest());
        edit(bulk(List.of(syrups), "scope", "scope:" + kScope)).andExpect(status().isBadRequest());
        edit(bulk(List.of(syrups), "paymentMode", "M999")).andExpect(status().isBadRequest());
        edit(bulk(List.of(syrups), "scope", "event:999999")).andExpect(status().isBadRequest());
        // Demande mal formée : refusée avant tout
        List<Long> many = new ArrayList<>();
        for (long i = 1; i <= 201; i++) {
            many.add(i);
        }
        edit(bulk(many, "reconciled", true)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("200")));
        edit(bulk(List.of(), "reconciled", true)).andExpect(status().isBadRequest());
        edit(bulk(List.of(syrups, syrups), "reconciled", true)).andExpect(status().isBadRequest());
        edit(bulk(List.of(syrups))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("Aucun changement")));
        edit(bulk(List.of(syrups), "scope", "ailleurs")).andExpect(status().isBadRequest());
        edit(bulk(List.of(syrups), "pending", "PEUT_ETRE")).andExpect(status().isBadRequest());
        edit(bulk(List.of(syrups), "paymentMode", "TROC")).andExpect(status().isBadRequest());
        edit(bulk(List.of(syrups), "pending", "ATTENTE", "reconciled", true)).andExpect(status().isBadRequest());
        send(put(BULK), bureau(), null).andExpect(status().isBadRequest());
        // Droits : bureau, comptabilité ouverte, hors lecture seule
        send(put(BULK), membre(), bulk(List.of(syrups), "reconciled", true)).andExpect(status().isForbidden());
        mvc.perform(put(BULK).with(csrf()).contentType("application/json").content("{\"ids\":[" + syrups + "],\"reconciled\":true}"))
                .andExpect(status().isUnauthorized());
        settings(Map.of("readOnlyMode", true));
        edit(bulk(List.of(syrups), "reconciled", true)).andExpect(status().isForbidden());
        settings(Map.of("readOnlyMode", false));
        close();
        edit(bulk(List.of(syrups), "reconciled", true)).andExpect(status().isForbidden());
        enable();
        assertEquals(before, accountingState(), "aucun refus n'a rien modifié");

        // ----- « Pointé » : sur tout, mouvement, chèque remis et remise compris
        JsonNode pointed = ok(edit(bulk(List.of(syrups, cups, posters, bar, move, cheque, deposit), "reconciled", true)));
        for (long id : List.of(syrups, cups, posters, bar, move, cheque, deposit)) {
            assertTrue(byId(pointed.get("entries"), id).get("reconciled").asBoolean(), "écriture " + id);
        }
        assertEquals("Comptabilité : modification de 7 écritures", history().get(0));
        assertEquals(6, changes().get(0).get("updates").asInt(), "celle qui l'était déjà n'est pas réécrite");
        ok(edit(bulk(List.of(syrups, cups, posters, bar, move, cheque, deposit), "reconciled", false)));

        // Valeurs retirées : sans nature, sans mode, fonctionnement général
        ok(edit(bulk(List.of(syrups, cups), "scope", "scope:" + buvette, "categoryId", achats, "paymentMode", "CARTE")));
        JsonNode cleared = ok(edit(bulk(List.of(syrups, cups), "scope", "general", "categoryId", 0, "paymentMode", "")));
        for (long id : List.of(syrups, cups)) {
            JsonNode e = byId(cleared.get("entries"), id);
            assertTrue(e.get("scopeId").isNull() && e.get("categoryId").isNull() && e.get("paymentMode").isNull() && !e.get("gym").asBoolean(), e.toString());
        }
        // Déjà à la valeur demandée : rien n'est écrit, rien dans l'Historique
        traced = changes().size();
        String stamp = byId(cleared.get("entries"), syrups).get("updatedAt").asText();
        JsonNode same = ok(edit(bulk(List.of(syrups, cups), "categoryId", 0)));
        assertEquals(traced, changes().size());
        assertEquals(stamp, byId(same.get("entries"), syrups).get("updatedAt").asText());
        // Une seule écriture : le libellé de l'Historique s'accorde
        ok(edit(bulk(List.of(syrups), "scope", "event:" + loto)));
        assertEquals("Comptabilité : modification d'une écriture", history().get(0));
        assertEquals(loto, byId(overview().get("entries"), syrups).get("eventId").asLong());
        // Un seul rattachement à la fois : le nouveau remplace l'ancien
        JsonNode toGym = ok(edit(bulk(List.of(syrups, cups), "scope", "gym")));
        assertTrue(byId(toGym.get("entries"), syrups).get("gym").asBoolean() && byId(toGym.get("entries"), syrups).get("eventId").isNull());
        JsonNode toScope = ok(edit(bulk(List.of(syrups), "scope", "scope:" + buvette)));
        assertTrue(!byId(toScope.get("entries"), syrups).get("gym").asBoolean() && byId(toScope.get("entries"), syrups).get("scopeId").asLong() == buvette);

        // ----- État : en attente avec le pointage retiré dans la même demande ; puis de nouveau définitive
        ok(edit(bulk(List.of(posters), "reconciled", true)));
        JsonNode waiting = ok(edit(bulk(List.of(syrups, posters), "pending", "ATTENTE", "reconciled", false)));
        assertEquals("ATTENTE", byId(waiting.get("entries"), posters).get("pending").asText());
        assertFalse(byId(waiting.get("entries"), posters).get("reconciled").asBoolean());
        assertMoney("20.00", waiting.get("summary").get("total").get("expense"), "les deux dépenses en attente ne comptent plus");
        // Une dépense en attente ne se pointe pas, même en lot
        edit(bulk(List.of(cups, syrups), "reconciled", true)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(allOf(containsString(named(100, "Sirops")), containsString("ne se pointe pas"),
                        containsString(UNTOUCHED))));
        // « Définitive » demandée pour un lot qui compte une recette : elle l'est déjà, rien à lui refuser
        JsonNode definite = ok(edit(bulk(List.of(syrups, posters, bar), "pending", "")));
        assertTrue(byId(definite.get("entries"), syrups).get("pending").isNull() && byId(definite.get("entries"), posters).get("pending").isNull());
        assertMoney("60.00", definite.get("summary").get("total").get("expense"), "elles comptent de nouveau");

        // ----- Compte : les soldes suivent
        JsonNode moved = ok(edit(bulk(List.of(syrups, bar), "accountId", caisse)));
        assertEquals(caisse, byId(moved.get("entries"), syrups).get("accountId").asLong());
        assertMoney("80.00", byId(moved.get("accounts"), caisse).get("balance"), "caisse : 50,00 reçus, 40,00 de recette, 10,00 de dépense");

        // ----- « Section Gym » : refusée dès qu'une comptabilité est celle de la Gym — sauf pour qui y est déjà
        ok(send(in(put(URL + "/books/" + kermesse), kermesse), bureau(), Map.of("gym", true)));
        edit(bulk(List.of(cups, posters), "scope", "gym")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(allOf(containsString(named(98, "Affiches")), containsString("Section Gym"), containsString(UNTOUCHED))));
        ok(edit(bulk(List.of(cups), "scope", "gym", "categoryId", dons)));
        assertTrue(byId(overview().get("entries"), cups).get("gym").asBoolean(), "celle qui y est déjà le reste");

        // ----- Exercice clos : seul le pointage se modifie encore, et son auteur le défait
        closeExercise(exercise, day(50));
        before = accountingState();
        edit(bulk(List.of(posters), "categoryId", achats)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(allOf(containsString(named(98, "Affiches")), containsString("clos"), containsString(UNTOUCHED))));
        assertEquals(before, accountingState());
        ok(send(put(BULK).param("exerciseId", String.valueOf(exercise)), bureau(), bulk(List.of(posters, cups), "reconciled", true)));
        assertTrue(byId(overview(exercise).get("entries"), posters).get("reconciled").asBoolean());
        long pointing = lastChangeId();
        assertEquals(pointing, lastOwn().get("id").asLong(), "le pointage se défait, même dans un exercice clos");
        undoOwn(pointing).andExpect(status().isOk());
        assertFalse(byId(overview(exercise).get("entries"), posters).get("reconciled").asBoolean());
    }

    @Test
    void bulkDelete() throws Exception {
        enable();
        JsonNode start = overview();
        long courant = accountId(start, "Compte courant");
        long cheques = accountId(start, "Chèques à déposer");
        long exercise = openExercise(day(200));
        long syrups = add(entry("EXPENSE", day(100), courant, "10.00", "Sirops"));
        long cups = add(entry("EXPENSE", day(99), courant, "20.00", "Gobelets"));
        long paul = add(entry("INCOME", day(98), cheques, "15.00", "Cotisation de Paul", "paymentMode", "CHEQUE"));
        long anne = add(entry("INCOME", day(97), cheques, "25.00", "Cotisation d'Anne", "paymentMode", "CHEQUE"));
        send(post(URL + "/deposits"), bureau(), Map.of("date", day(90), "toAccountId", courant, "chequeIds", List.of(paul))).andExpect(status().isOk());
        long deposit = lastEntry();
        uploadTicket(syrups).andExpect(status().isOk());
        long kermesse = createBook("Kermesse");
        long kCourant = accountId(defaultsIn(kermesse), "Compte courant");
        openExerciseIn(kermesse, day(200));
        long kEntry = addIn(kermesse, entry("EXPENSE", day(100), kCourant, "5.00", "Affiches de la kermesse"));

        // ----- Refus : rien n'est supprimé
        String before = accountingState();
        // Un chèque remis à la banque ne se supprime pas sans sa remise
        remove(List.of(cups, paul)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(allOf(containsString(named(98, "Cotisation de Paul")), containsString("remis à la banque"),
                        containsString("Rien n'a été supprimé."))));
        remove(List.of(cups, kEntry)).andExpect(status().isNotFound());
        send(in(post(BULK_DELETE), kermesse), bureau(), Map.of("ids", List.of(kEntry, cups))).andExpect(status().isNotFound());
        remove(List.of()).andExpect(status().isBadRequest());
        remove(List.of(cups, cups)).andExpect(status().isBadRequest());
        List<Long> many = new ArrayList<>();
        for (long i = 1; i <= 201; i++) {
            many.add(i);
        }
        remove(many).andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(containsString("200")));
        send(post(BULK_DELETE), bureau(), null).andExpect(status().isBadRequest());
        send(post(BULK_DELETE), membre(), Map.of("ids", List.of(cups))).andExpect(status().isForbidden());
        settings(Map.of("readOnlyMode", true));
        remove(List.of(cups)).andExpect(status().isForbidden());
        settings(Map.of("readOnlyMode", false));
        assertEquals(before, accountingState(), "aucun refus n'a rien supprimé");

        // ----- La remise et son chèque, cochés ensemble : les deux partent, dans quelque ordre qu'ils soient cités
        int traced = changes().size();
        JsonNode done = ok(remove(List.of(paul, deposit)));
        assertEquals(3, done.get("entries").size());
        assertEquals(traced + 1, changes().size());
        assertEquals("Comptabilité : suppression de 2 écritures", history().get(0));
        assertMoney("-30.00", byId(done.get("accounts"), courant).get("balance"), "la remise n'y est plus");

        // ----- Deux dépenses, dont une avec son justificatif : une action, que son auteur défait
        ok(remove(List.of(syrups, cups)));
        assertEquals("Comptabilité : suppression de 2 écritures", history().get(0));
        assertEquals(1, overview().get("entries").size(), "il ne reste que le chèque d'Anne");
        assertEquals(2, entryCount(), "et l'écriture de l'autre comptabilité, que rien n'a touchée");
        assertEquals(0, count("accounting_attachments"), "le justificatif part avec son écriture");
        long change = lastChangeId();
        assertEquals(change, lastOwn().get("id").asLong(), "« Annuler » propose de défaire la suppression");
        undoOwn(change).andExpect(status().isOk());
        JsonNode back = overview();
        assertEquals(3, back.get("entries").size());
        assertEquals("Sirops", byId(back.get("entries"), syrups).get("label").asText());
        assertEquals(1, byId(back.get("entries"), syrups).get("attachments").size(), "son justificatif revient avec elle");

        // ----- Une remise seule : ses chèques redeviennent « à déposer » ; une seule écriture : le libellé s'accorde
        send(post(URL + "/deposits"), bureau(), Map.of("date", day(80), "toAccountId", courant, "chequeIds", List.of(anne))).andExpect(status().isOk());
        long second = lastEntry();
        JsonNode freed = ok(remove(List.of(second)));
        assertEquals("Comptabilité : suppression d'une écriture", history().get(0));
        assertTrue(byId(freed.get("entries"), anne).get("depositId").isNull());
        assertEquals(1, freed.get("chequesToDeposit").size());

        // ----- Exercice clos : plus de suppression
        closeExercise(exercise, day(50));
        before = accountingState();
        remove(List.of(syrups, cups)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(allOf(containsString("clos"), containsString("Rien n'a été supprimé."))));
        assertEquals(before, accountingState());
    }

    /**
     * Une écriture supprimée emporte ses justificatifs : son auteur la rétablit par « Annuler », justificatifs compris —
     * par la suppression d'une seule écriture comme par la suppression en lot.
     */
    @Test
    void aDeletedEntryComesBackWithItsReceipts() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        openExercise(day(200));
        long syrups = add(entry("EXPENSE", day(100), courant, "10.00", "Sirops"));
        uploadTicket(syrups).andExpect(status().isOk());
        uploadTicket(syrups).andExpect(status().isOk());
        send(delete(URL + "/entries/" + syrups), bureau(), null).andExpect(status().isOk());
        assertEquals(0, count("accounting_attachments"));
        long change = lastChangeId();
        assertEquals(change, lastOwn().get("id").asLong(), "« Annuler » propose de défaire la suppression");
        undoOwn(change).andExpect(status().isOk());
        JsonNode back = byId(overview().get("entries"), syrups);
        assertEquals("Sirops", back.get("label").asText());
        assertEquals(2, back.get("attachments").size());
    }

    /** « Écriture du JJ/MM/AAAA « libellé » » : ce par quoi un refus nomme l'écriture en cause. */
    private static String named(int daysAgo, String label) {
        return "Écriture du " + today().minusDays(daysAgo).format(DAY) + " « " + label + " »";
    }

    /** Corps d'une modification en lot : les écritures, puis les champs à changer (les autres ne changent pas). */
    private static Map<String, Object> bulk(List<Long> ids, Object... changes) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ids", ids);
        for (int i = 0; i + 1 < changes.length; i += 2) {
            body.put((String) changes[i], changes[i + 1]);
        }
        return body;
    }

    private ResultActions edit(Map<String, Object> body) throws Exception {
        return send(put(BULK), bureau(), body);
    }

    private ResultActions remove(List<Long> ids) throws Exception {
        return send(post(BULK_DELETE), bureau(), Map.of("ids", ids));
    }
}
