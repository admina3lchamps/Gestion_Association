package asso.gestion.accounting;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Comptabilités à part ({@code /api/accounting/books}, paramètre {@code bookId}) : à côté de la principale, chacune a
 * ses comptes, ses natures, ses exercices et ses écritures ; rien ne passe de l'une à l'autre.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(InMemoryReceiptStore.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountingBooksTests extends AccountingTestSupport {

    private static final List<String> ACCOUNTS = List.of("Compte courant", "Livret A", "Parts sociales", "Caisse", "Chèques à déposer");

    @Autowired private InMemoryReceiptStore store;

    @Test
    void booksAreIndependent() throws Exception {
        enable();
        JsonNode main = overview();
        long courant = accountId(main, "Compte courant");
        assertTrue(main.get("bookId").isNull(), "sans paramètre : la principale");
        assertEquals(0, main.get("books").size());
        long mainExercise = openExercise(day(400));
        long mainExpense = add(entry("EXPENSE", day(300), courant, "10.00", "Timbres"));

        // Une comptabilité à part : rendue aussitôt, vide
        JsonNode created = ok(send(post(URL + "/books"), bureau(), Map.of("name", "  Gym ")));
        long gym = created.get("bookId").asLong();
        JsonNode listed = created.get("books").get(0);
        assertEquals(gym, listed.get("id").asLong());
        assertEquals("Gym", listed.get("name").asText());
        assertFalse(listed.get("gym").asBoolean());
        assertTrue(listed.get("deletable").asBoolean());
        assertEquals(0, created.get("accounts").size());
        assertEquals(0, created.get("categories").size());
        assertEquals(0, created.get("entries").size());
        assertEquals(0, created.get("exercises").size());
        assertTrue(created.get("exercise").isNull());
        assertTrue(created.get("canOpen").asBoolean());
        // La principale n'a pas bougé, et connaît la nouvelle
        JsonNode same = overview();
        assertTrue(same.get("bookId").isNull());
        assertEquals(List.of("Gym"), names(same.get("books")));
        assertEquals(ACCOUNTS, names(same.get("accounts")));
        assertEquals(List.of(mainExpense), ids(same.get("entries")));
        assertEquals(mainExercise, same.get("exercise").get("id").asLong());

        // Comptes et natures de départ : les siens, une seule fois
        JsonNode prepared = defaultsIn(gym);
        assertEquals(gym, prepared.get("bookId").asLong());
        assertEquals(ACCOUNTS, names(prepared.get("accounts")));
        assertEquals(11, prepared.get("categories").size());
        long gymCourant = accountId(prepared, "Compte courant");
        long gymCheques = accountId(prepared, "Chèques à déposer");
        assertNotEquals(courant, gymCourant);
        assertEquals(5, defaultsIn(gym).get("accounts").size());
        assertEquals(5, overview().get("accounts").size());
        assertEquals(11, overview().get("categories").size());

        // Exercices : chacune les siens, à ses dates. Celui de la principale ne permet rien dans « Gym »
        send(in(post(URL + "/entries"), gym), bureau(), entry("EXPENSE", day(100), gymCourant, "40.00", "Location de la salle"))
                .andExpect(status().isConflict());
        long gymExercise = openExerciseIn(gym, day(200));
        assertNotEquals(mainExercise, gymExercise);
        JsonNode g = overviewOf(gym);
        assertEquals(day(200), g.get("exercise").get("startDate").asText());
        assertEquals(1, g.get("exercises").size());
        assertEquals(day(400), overview().get("exercise").get("startDate").asText());
        assertEquals(1, overview().get("exercises").size());
        // Avant son premier exercice : refusé dans « Gym », quoique la principale soit ouverte à cette date
        send(in(post(URL + "/entries"), gym), bureau(), entry("EXPENSE", day(300), gymCourant, "40.00", "Trop tôt"))
                .andExpect(status().isBadRequest());

        // Une dépense et un chèque dans « Gym » : rien ne bouge dans la principale
        long rent = addIn(gym, entry("EXPENSE", day(100), gymCourant, "40.00", "Location de la salle"));
        long cheque = addIn(gym, entry("INCOME", day(90), gymCheques, "15.00", "Cotisation", "paymentMode", "CHEQUE"));
        g = overviewOf(gym);
        assertEquals(List.of(cheque, rent), ids(g.get("entries")));
        assertEquals("Location de la salle", byId(g.get("entries"), rent).get("label").asText());
        assertMoney("-40.00", byId(g.get("accounts"), gymCourant).get("balance"), "solde du compte courant de « Gym »");
        assertTotals("15.00", "40.00", g.get("summary").get("total"), "« Gym »");
        assertEquals(List.of(cheque), ids(g.get("chequesToDeposit")));
        JsonNode m = overview();
        assertEquals(List.of(mainExpense), ids(m.get("entries")));
        assertMoney("-10.00", byId(m.get("accounts"), courant).get("balance"), "solde du compte courant de la principale");
        assertTotals("0.00", "10.00", m.get("summary").get("total"), "principale");
        assertEquals(1, byId(m.get("accounts"), courant).get("entryCount").asInt());
        assertEquals(0, m.get("chequesToDeposit").size());
        assertFalse(m.get("books").get(0).get("deletable").asBoolean(), "« Gym » a des écritures");

        // Clôture de l'exercice de « Gym » : la principale reste ouverte ; le chèque daté après attend l'exercice suivant
        ok(send(in(post(URL + "/exercises/" + gymExercise + "/close"), gym), bureau(), Map.of("date", day(95))));
        g = overviewOf(gym);
        assertTrue(g.get("exercise").get("closed").asBoolean());
        assertFalse(g.get("editable").asBoolean());
        assertTrue(g.get("canOpen").asBoolean());
        assertEquals(day(95), g.get("nextStart").asText());
        assertEquals(1, g.get("waiting").asInt());
        m = overview();
        assertFalse(m.get("exercise").get("closed").asBoolean());
        assertTrue(m.get("editable").asBoolean());
        assertFalse(m.get("canOpen").asBoolean());
        assertEquals(0, m.get("waiting").asInt());
        // Solde de départ : figé dans « Gym », encore libre dans la principale
        send(in(put(URL + "/accounts/" + gymCourant), gym), bureau(), Map.of("openingBalance", new BigDecimal("100.00")))
                .andExpect(status().isConflict());
        send(put(URL + "/accounts/" + courant), bureau(), Map.of("openingBalance", new BigDecimal("100.00"))).andExpect(status().isOk());
        // La saisie continue dans la principale ; dans « Gym », il faut ouvrir l'exercice suivant
        send(in(post(URL + "/entries"), gym), bureau(), entry("EXPENSE", day(10), gymCourant, "5.00", "Après l'AG")).andExpect(status().isConflict());
        add(entry("EXPENSE", day(10), courant, "5.00", "Enveloppes"));
        long next = ok(send(in(post(URL + "/exercises"), gym), bureau(), Map.of())).get("exercise").get("id").asLong();
        assertEquals(day(95), overviewOf(gym).get("exercise").get("startDate").asText());
        assertEquals(2, overviewOf(gym).get("exercises").size());
        assertEquals(1, overview().get("exercises").size());
        assertNotEquals(gymExercise, next);
    }

    @Test
    void nothingCrossesBooks() throws Exception {
        enable();
        JsonNode main = overview();
        long courant = accountId(main, "Compte courant");
        long cheques = accountId(main, "Chèques à déposer");
        long dons = categoryId(main, "Dons");
        long mainExercise = openExercise(day(400));
        long mainEntry = add(entry("EXPENSE", day(300), courant, "10.00", "Timbres"));
        long mainCheque = add(entry("INCOME", day(290), cheques, "15.00", "Cotisation", "paymentMode", "CHEQUE"));
        uploadTicket(mainEntry).andExpect(status().isOk());
        long receipt = jdbc.queryForObject("SELECT MAX(id) FROM accounting_attachments", Long.class);
        long gym = createBook("Gym");
        JsonNode g = defaultsIn(gym);
        long gymCourant = accountId(g, "Compte courant");
        long gymCaisse = accountId(g, "Caisse");
        long gymCheques = accountId(g, "Chèques à déposer");
        long gymDons = categoryId(g, "Dons");
        long gymExercise = openExerciseIn(gym, day(400));
        long gymCheque = addIn(gym, entry("INCOME", day(280), gymCheques, "20.00", "Cotisation gym", "paymentMode", "CHEQUE"));
        long buvette = addScope("Buvette");
        long gymStage = scopeId(ok(send(in(post(URL + "/scopes"), gym), bureau(), Map.of("name", "Stage"))), "Stage");
        String before = accountingState();

        // Une écriture ne cite que des comptes et une nature de sa comptabilité
        for (Map<String, Object> wrong : List.of(
                entry("EXPENSE", day(100), courant, "5.00", "Compte d'une autre"),
                entry("TRANSFER", day(100), gymCourant, "5.00", "Vers une autre", "toAccountId", courant),
                entry("EXPENSE", day(100), gymCourant, "5.00", "Nature d'une autre", "categoryId", dons),
                entry("EXPENSE", day(100), gymCourant, "5.00", "Rattachement d'une autre", "scopeId", buvette))) {
            send(in(post(URL + "/entries"), gym), bureau(), wrong).andExpect(status().isBadRequest());
        }
        send(post(URL + "/entries"), bureau(), entry("EXPENSE", day(100), courant, "5.00", "Rattachement d'une autre", "scopeId", gymStage))
                .andExpect(status().isBadRequest());
        send(post(URL + "/entries"), bureau(), entry("EXPENSE", day(100), gymCourant, "5.00", "Compte d'une autre")).andExpect(status().isBadRequest());
        send(post(URL + "/entries"), bureau(), entry("TRANSFER", day(100), courant, "5.00", "Vers une autre", "toAccountId", gymCaisse))
                .andExpect(status().isBadRequest());
        send(post(URL + "/entries"), bureau(), entry("EXPENSE", day(100), courant, "5.00", "Nature d'une autre", "categoryId", gymDons))
                .andExpect(status().isBadRequest());
        // Une remise : ses chèques et le compte qui la reçoit sont de la même comptabilité
        send(in(post(URL + "/deposits"), gym), bureau(), Map.of("date", day(100), "toAccountId", gymCourant, "chequeIds", List.of(mainCheque)))
                .andExpect(status().isBadRequest());
        send(in(post(URL + "/deposits"), gym), bureau(), Map.of("date", day(100), "toAccountId", courant, "chequeIds", List.of(gymCheque)))
                .andExpect(status().isBadRequest());
        send(post(URL + "/deposits"), bureau(), Map.of("date", day(100), "toAccountId", courant, "chequeIds", List.of(gymCheque)))
                .andExpect(status().isBadRequest());

        // Ce qui n'est pas de la comptabilité à laquelle on s'adresse est introuvable
        Map<String, Object> renamed = Map.of("name", "Autre nom");
        Map<String, Object> rewritten = entry("EXPENSE", day(300), courant, "11.00", "Timbres");
        send(in(put(URL + "/accounts/" + courant), gym), bureau(), renamed).andExpect(status().isNotFound());
        send(in(delete(URL + "/accounts/" + courant), gym), bureau(), null).andExpect(status().isNotFound());
        send(put(URL + "/accounts/" + gymCourant), bureau(), renamed).andExpect(status().isNotFound());
        send(in(put(URL + "/categories/" + dons), gym), bureau(), renamed).andExpect(status().isNotFound());
        send(delete(URL + "/categories/" + gymDons), bureau(), null).andExpect(status().isNotFound());
        send(in(put(URL + "/scopes/" + buvette), gym), bureau(), renamed).andExpect(status().isNotFound());
        send(in(delete(URL + "/scopes/" + buvette), gym), bureau(), null).andExpect(status().isNotFound());
        send(put(URL + "/scopes/" + gymStage), bureau(), Map.of("tracked", true)).andExpect(status().isNotFound());
        send(delete(URL + "/scopes/" + gymStage), bureau(), null).andExpect(status().isNotFound());
        send(in(put(URL + "/entries/" + mainEntry), gym), bureau(), rewritten).andExpect(status().isNotFound());
        send(in(put(URL + "/entries/" + mainEntry + "/reconciled"), gym), bureau(), Map.of("reconciled", true)).andExpect(status().isNotFound());
        send(in(delete(URL + "/entries/" + mainEntry), gym), bureau(), null).andExpect(status().isNotFound());
        send(delete(URL + "/entries/" + gymCheque), bureau(), null).andExpect(status().isNotFound());
        // De même à plusieurs : une modification ou une suppression en lot ne touche que sa comptabilité
        send(in(put(URL + "/entries/bulk"), gym), bureau(), Map.of("ids", List.of(gymCheque, mainEntry), "reconciled", true)).andExpect(status().isNotFound());
        send(put(URL + "/entries/bulk"), bureau(), Map.of("ids", List.of(mainEntry, gymCheque), "reconciled", true)).andExpect(status().isNotFound());
        send(in(post(URL + "/entries/bulk-delete"), gym), bureau(), Map.of("ids", List.of(mainEntry))).andExpect(status().isNotFound());
        send(post(URL + "/entries/bulk-delete"), bureau(), Map.of("ids", List.of(mainEntry, gymCheque))).andExpect(status().isNotFound());
        send(put(URL + "/entries/bulk"), bureau(), Map.of("ids", List.of(mainEntry), "accountId", gymCourant)).andExpect(status().isBadRequest());
        send(put(URL + "/entries/bulk"), bureau(), Map.of("ids", List.of(mainEntry), "categoryId", gymDons)).andExpect(status().isBadRequest());
        send(put(URL + "/entries/bulk"), bureau(), Map.of("ids", List.of(mainEntry), "scope", "scope:" + gymStage)).andExpect(status().isBadRequest());
        send(in(post(URL + "/exercises/" + mainExercise + "/close"), gym), bureau(), Map.of("date", day(100))).andExpect(status().isNotFound());
        send(put(URL + "/exercises/" + gymExercise), bureau(), Map.of("label", "Autre")).andExpect(status().isNotFound());
        send(in(delete(URL + "/exercises/" + mainExercise), gym), bureau(), null).andExpect(status().isNotFound());
        send(post(URL + "/exercises/" + gymExercise + "/reopen"), admin(), null).andExpect(status().isNotFound());
        uploadTicketIn(gym, mainEntry).andExpect(status().isNotFound());
        uploadTicket(gymCheque).andExpect(status().isNotFound());
        send(in(delete(URL + "/attachments/" + receipt), gym), bureau(), null).andExpect(status().isNotFound());
        mvc.perform(in(get(URL), gym).param("exerciseId", String.valueOf(mainExercise)).with(bureau())).andExpect(status().isNotFound());
        mvc.perform(get(URL).param("exerciseId", String.valueOf(gymExercise)).with(bureau())).andExpect(status().isNotFound());
        mvc.perform(in(post(URL + "/export"), gym).param("exerciseId", String.valueOf(mainExercise)).with(bureau()).with(csrf()))
                .andExpect(status().isNotFound());
        // Comptabilité inconnue
        mvc.perform(in(get(URL), 999999).with(bureau())).andExpect(status().isNotFound());
        mvc.perform(in(get(URL), 0).with(bureau())).andExpect(status().isNotFound());
        send(in(post(URL + "/defaults"), 999999), bureau(), null).andExpect(status().isNotFound());
        send(in(post(URL + "/accounts"), 999999), bureau(), Map.of("name", "Nulle part")).andExpect(status().isNotFound());
        send(in(post(URL + "/scopes"), 999999), bureau(), Map.of("name", "Nulle part")).andExpect(status().isNotFound());
        mvc.perform(get(URL + "/books/999999/merge").with(bureau())).andExpect(status().isNotFound());
        // Un ordre qui cite les comptes, ou les rattachements, d'une autre comptabilité ne déplace rien
        send(in(put(URL + "/accounts/order"), gym), bureau(), Map.of("ids", List.of(cheques, courant))).andExpect(status().isOk());
        send(in(put(URL + "/scopes/order"), gym), bureau(), Map.of("ids", List.of(buvette, gymStage))).andExpect(status().isOk());
        send(put(URL + "/scopes/order"), bureau(), Map.of("ids", List.of(gymStage, buvette))).andExpect(status().isOk());
        // Le tarif par séance du professeur ne se règle que là où la Gym est tenue (ici la principale : « Gym » n'est qu'un nom)
        Map<String, Object> gymRate = Map.of("activityId", jdbc.queryForObject(
                "SELECT id FROM gym_activities WHERE legacy_storage = TRUE", Long.class),
                "effectiveFrom", today().toString(), "sessionRate", 30);
        send(in(put(URL + "/gym-forecast"), gym), bureau(), gymRate).andExpect(status().isBadRequest());
        send(in(put(URL + "/gym-forecast"), 999999), bureau(), gymRate).andExpect(status().isNotFound());
        assertEquals(before, accountingState(), "rien n'a changé");

        // Dans sa comptabilité, chacun de ces gestes aboutit
        send(in(post(URL + "/deposits"), gym), bureau(), Map.of("date", day(100), "toAccountId", gymCourant, "chequeIds", List.of(gymCheque)))
                .andExpect(status().isOk());
        uploadTicketIn(gym, gymCheque).andExpect(status().isOk());
        send(put(URL + "/entries/" + mainEntry), bureau(), rewritten).andExpect(status().isOk());
        assertMoney("20.00", byId(overviewOf(gym).get("accounts"), gymCourant).get("balance"), "remise reçue dans « Gym »");
        assertMoney("0.00", byId(overviewOf(gym).get("accounts"), gymCheques).get("balance"), "chèques remis dans « Gym »");
        assertMoney("15.00", byId(overview().get("accounts"), cheques).get("balance"), "chèque toujours à déposer dans la principale");
    }

    @Test
    void managingBooks() throws Exception {
        // Fermée au bureau : il n'y crée rien
        send(post(URL + "/books"), bureau(), Map.of("name", "Gym")).andExpect(status().isForbidden());
        enable();
        send(post(URL + "/books"), membre(), Map.of("name", "Gym")).andExpect(status().isForbidden());
        for (String bad : List.of("", "   ", "x".repeat(81), "principale", "  PRINCIPALE ")) {
            send(post(URL + "/books"), bureau(), Map.of("name", bad)).andExpect(status().isBadRequest());
        }
        send(post(URL + "/books"), bureau(), Map.of()).andExpect(status().isBadRequest());
        assertEquals(0, rows("accounting_books"));
        long gym = createBook("Gym");
        send(post(URL + "/books"), bureau(), Map.of("name", "gym")).andExpect(status().isBadRequest());
        long fete = createBook("Kermesse");
        assertEquals(List.of("Gym", "Kermesse"), names(overview().get("books")), "dans l'ordre de leur création");

        // Renommage : l'écran rendu est celui de la comptabilité à laquelle on s'adresse
        JsonNode renamed = ok(send(in(put(URL + "/books/" + fete), fete), bureau(), Map.of("name", " Kermesse de juin ")));
        assertEquals(fete, renamed.get("bookId").asLong());
        assertEquals(List.of("Gym", "Kermesse de juin"), names(renamed.get("books")));
        assertTrue(ok(send(put(URL + "/books/" + fete), bureau(), Map.of("name", "kermesse de JUIN"))).get("bookId").isNull(), "casse seule changée : permis");
        send(put(URL + "/books/" + fete), bureau(), Map.of("name", "GYM")).andExpect(status().isBadRequest());
        send(put(URL + "/books/" + fete), bureau(), Map.of("name", "Principale")).andExpect(status().isBadRequest());
        send(put(URL + "/books/" + fete), bureau(), Map.of("name", " ")).andExpect(status().isBadRequest());
        send(put(URL + "/books/999999"), bureau(), Map.of("name", "Fantôme")).andExpect(status().isNotFound());
        send(put(URL + "/books/" + fete), membre(), Map.of("name", "Par un membre")).andExpect(status().isForbidden());
        assertEquals(List.of("Gym", "kermesse de JUIN"), names(overview().get("books")));

        // Application en lecture seule : le bureau n'ajoute ni ne supprime rien
        settings(Map.of("readOnlyMode", true));
        send(post(URL + "/books"), bureau(), Map.of("name", "En lecture seule")).andExpect(status().isForbidden());
        send(delete(URL + "/books/" + fete), bureau(), null).andExpect(status().isForbidden());
        settings(Map.of("readOnlyMode", false));
        assertEquals(2, rows("accounting_books"));

        // Mêmes noms d'une comptabilité à l'autre, jamais deux fois dans la même
        JsonNode g = defaultsIn(gym);
        long gymCourant = accountId(g, "Compte courant");
        send(in(post(URL + "/accounts"), gym), bureau(), Map.of("name", "compte courant")).andExpect(status().isBadRequest());
        send(in(post(URL + "/categories"), gym), bureau(), Map.of("name", "DONS")).andExpect(status().isBadRequest());

        // Suppression : jamais avec une écriture
        openExerciseIn(gym, day(100));
        long rent = addIn(gym, entry("EXPENSE", day(50), gymCourant, "40.00", "Location de la salle"));
        send(in(delete(URL + "/books/" + gym), gym), bureau(), null).andExpect(status().isBadRequest());
        send(delete(URL + "/books/" + gym), membre(), null).andExpect(status().isForbidden());
        assertEquals(2, rows("accounting_books"));
        assertEquals(10, rows("accounting_accounts"));
        send(in(delete(URL + "/entries/" + rent), gym), bureau(), null).andExpect(status().isOk());
        // Sans écriture : ses comptes, ses natures et son exercice partent avec elle ; l'écran rendu est celui de la principale
        JsonNode deleted = ok(send(in(delete(URL + "/books/" + gym), gym), bureau(), null));
        assertTrue(deleted.get("bookId").isNull());
        assertEquals(List.of("kermesse de JUIN"), names(deleted.get("books")));
        assertEquals(5, deleted.get("accounts").size());
        assertEquals(1, rows("accounting_books"));
        assertEquals(5, rows("accounting_accounts"));
        assertEquals(11, rows("accounting_categories"));
        assertEquals(0, rows("accounting_exercises"));
        mvc.perform(in(get(URL), gym).with(bureau())).andExpect(status().isNotFound());
        send(delete(URL + "/books/" + gym), bureau(), null).andExpect(status().isNotFound());
        // Supprimée alors qu'une autre est affichée : l'écran reste celui de cette autre
        long other = createBook("Brocante");
        JsonNode still = ok(send(in(delete(URL + "/books/" + other), fete), bureau(), null));
        assertEquals(fete, still.get("bookId").asLong());
        assertEquals(List.of("kermesse de JUIN"), names(still.get("books")));

        // Historique : la principale garde ses libellés, une comptabilité à part est nommée
        List<String> labels = history();
        assertTrue(labels.containsAll(List.of("Comptabilité : création de la comptabilité « Gym »",
                "Comptabilité : comptabilité « Kermesse » modifiée", "Comptabilité « Gym » : comptes et natures de départ",
                "Comptabilité « Gym » : ajout d'une dépense", "Comptabilité « Gym » : suppression d'une dépense",
                "Comptabilité : suppression de la comptabilité « Gym »", "Comptabilité : comptes et natures de départ")), labels.toString());
        assertTrue(labels.stream().anyMatch(l -> l.startsWith("Comptabilité « Gym » : ouverture de l'exercice « ")), labels.toString());

        // Limites par comptabilité : 30 comptes dans la principale n'empêchent rien ailleurs
        for (int i = 6; i <= 30; i++) {
            send(post(URL + "/accounts"), bureau(), Map.of("name", "Compte " + i)).andExpect(status().isOk());
        }
        send(post(URL + "/accounts"), bureau(), Map.of("name", "Compte 31")).andExpect(status().isBadRequest());
        send(in(post(URL + "/accounts"), fete), bureau(), Map.of("name", "Compte 31")).andExpect(status().isOk());
        assertEquals(30, overview().get("accounts").size());
        assertEquals(1, overviewOf(fete).get("accounts").size());
        // 20 comptabilités à part au plus
        for (int i = 2; i <= 20; i++) {
            createBook("Comptabilité " + i);
        }
        send(post(URL + "/books"), bureau(), Map.of("name", "De trop")).andExpect(status().isBadRequest());
        assertEquals(20, overview().get("books").size());
    }

    /**
     * Une comptabilité au plus est « celle de la Gym » : elle reçoit le rappel des cotisations de l'onglet Gym, et la
     * principale n'a plus de « Section Gym ». Tant qu'aucune ne l'est, la principale garde l'une et l'autre.
     */
    @Test
    void gymBook() throws Exception {
        enable();
        JsonNode main = overview();
        long courant = accountId(main, "Compte courant");
        openExercise(day(400));
        long legacy = add(entry("EXPENSE", day(300), courant, "300.00", "Salaire du professeur", "gym", true));
        long kermesse = createBook("Kermesse");
        long kermesseCourant = accountId(defaultsIn(kermesse), "Compte courant");
        openExerciseIn(kermesse, day(400));
        long gym = createBook("Gym");
        long gymCourant = accountId(defaultsIn(gym), "Compte courant");
        openExerciseIn(gym, day(200));

        // Aucune comptabilité de la Gym : la principale garde sa « Section Gym » et ses deux rappels, les autres n'ont rien
        JsonNode m = overview();
        assertTrue(m.get("gymSection").asBoolean());
        assertTrue(m.get("reminders").get("adherentFees").isNumber());
        assertTrue(m.get("reminders").get("gymPayments").isNumber());
        for (long other : List.of(kermesse, gym)) {
            JsonNode o = overviewOf(other);
            assertFalse(o.get("gymSection").asBoolean());
            assertTrue(o.get("reminders").get("adherentFees").isNull());
            assertTrue(o.get("reminders").get("gymPayments").isNull());
        }
        send(in(post(URL + "/entries"), kermesse), bureau(), entry("EXPENSE", day(100), kermesseCourant, "5.00", "Tapis", "gym", true))
                .andExpect(status().isBadRequest());

        // « Gym » devient la comptabilité de la Gym : son nom ne change pas ; une seule peut l'être
        JsonNode flagged = ok(send(in(put(URL + "/books/" + gym), gym), bureau(), Map.of("gym", true)));
        assertTrue(byId(flagged.get("books"), gym).get("gym").asBoolean());
        assertEquals("Gym", byId(flagged.get("books"), gym).get("name").asText());
        assertFalse(byId(flagged.get("books"), kermesse).get("gym").asBoolean());
        send(put(URL + "/books/" + kermesse), bureau(), Map.of("gym", true)).andExpect(status().isBadRequest());
        send(post(URL + "/books"), bureau(), Map.of("name", "Gym bis", "gym", true)).andExpect(status().isBadRequest());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_books WHERE gym = TRUE", Integer.class));
        assertEquals(2, rows("accounting_books"));
        // La cocher de nouveau, ou renommer celle qui l'est, reste permis
        send(put(URL + "/books/" + gym), bureau(), Map.of("gym", true, "name", "Gym")).andExpect(status().isOk());

        // La principale n'a plus de « Section Gym » ni de rappel de la Gym ; celui des adhérents lui reste
        m = overview();
        assertFalse(m.get("gymSection").asBoolean());
        assertTrue(m.get("reminders").get("gymPayments").isNull());
        assertTrue(m.get("reminders").get("adherentFees").isNumber());
        // « Gym » rappelle les cotisations de l'onglet Gym datées dans SON exercice (ouvert 200 jours avant aujourd'hui)
        JsonNode before = overviewOf(gym).get("reminders");
        assertTrue(before.get("adherentFees").isNull());
        assertFalse(overviewOf(gym).get("gymSection").asBoolean());
        long season = currentSeason();
        jdbc.update("INSERT INTO gym_participants (season_id, last_name) VALUES (?, 'Participant de test')", season);
        long participant = jdbc.queryForObject("SELECT MAX(id) FROM gym_participants", Long.class);
        String payment = "INSERT INTO gym_payments (participant_id, paid_on, amount, mode) VALUES (?, ?, ?, 'CHEQUE')";
        jdbc.update(payment, participant, Date.valueOf(day(300)), new BigDecimal("60.00"));
        jdbc.update(payment, participant, Date.valueOf(day(100)), new BigDecimal("45.00"));
        JsonNode after = overviewOf(gym).get("reminders");
        assertEquals(0, new BigDecimal("45.00").compareTo(new BigDecimal(after.get("gymPayments").asText()).subtract(new BigDecimal(before.get("gymPayments").asText()))),
                "seul le paiement daté dans l'exercice de « Gym » : " + before + " → " + after);

        // Écriture déjà rattachée à la « Section Gym » : rien n'est reclassé, et elle se modifie en gardant son rattachement
        m = overview();
        assertTrue(byId(m.get("entries"), legacy).get("gym").asBoolean());
        assertTotals("0.00", "300.00", m.get("summary").get("gym"), "« Section Gym » héritée");
        Map<String, Object> kept = entry("EXPENSE", day(300), courant, "310.00", "Salaire du professeur", "gym", true);
        send(put(URL + "/entries/" + legacy), bureau(), kept).andExpect(status().isOk());
        assertTrue(byId(overview().get("entries"), legacy).get("gym").asBoolean());
        assertTotals("0.00", "310.00", overview().get("summary").get("gym"), "« Section Gym » héritée, modifiée");
        // Plus rien ne s'y rattache : ni une nouvelle écriture, ni une autre, nulle part
        send(post(URL + "/entries"), bureau(), entry("EXPENSE", day(290), courant, "5.00", "Tapis", "gym", true)).andExpect(status().isBadRequest());
        send(in(post(URL + "/entries"), gym), bureau(), entry("EXPENSE", day(100), gymCourant, "5.00", "Tapis", "gym", true))
                .andExpect(status().isBadRequest());
        long other = add(entry("EXPENSE", day(280), courant, "8.00", "Timbres"));
        send(put(URL + "/entries/" + other), bureau(), entry("EXPENSE", day(280), courant, "8.00", "Timbres", "gym", true))
                .andExpect(status().isBadRequest());
        assertEquals(2, overview().get("entries").size());
        assertEquals(0, overviewOf(gym).get("entries").size());
        // Détachée, l'écriture héritée ne s'y rattache plus non plus
        send(put(URL + "/entries/" + legacy), bureau(), entry("EXPENSE", day(300), courant, "310.00", "Salaire du professeur")).andExpect(status().isOk());
        send(put(URL + "/entries/" + legacy), bureau(), kept).andExpect(status().isBadRequest());
        assertFalse(byId(overview().get("entries"), legacy).get("gym").asBoolean());

        // La case décochée : la principale retrouve sa « Section Gym » et son rappel
        assertFalse(byId(ok(send(put(URL + "/books/" + gym), bureau(), Map.of("gym", false))).get("books"), gym).get("gym").asBoolean());
        m = overview();
        assertTrue(m.get("gymSection").asBoolean());
        assertTrue(m.get("reminders").get("gymPayments").isNumber());
        assertTrue(overviewOf(gym).get("reminders").get("gymPayments").isNull());
        send(put(URL + "/entries/" + legacy), bureau(), kept).andExpect(status().isOk());
        assertTrue(history().contains("Comptabilité : comptabilité « Gym » modifiée"));

        // « Annuler » ne fait jamais deux comptabilités de la Gym : décochée ici puis cochée ailleurs, la case ne revient pas ainsi
        send(put(URL + "/books/" + gym), bureau(), Map.of("gym", true)).andExpect(status().isOk());
        send(put(URL + "/books/" + gym), bureau(), Map.of("gym", false)).andExpect(status().isOk());
        long unchecked = lastChangeId();
        send(put(URL + "/books/" + kermesse), bureau(), Map.of("gym", true)).andExpect(status().isOk());
        undoOwn(unchecked).andExpect(status().isConflict());
        assertEquals(List.of(kermesse), jdbc.queryForList("SELECT id FROM accounting_books WHERE gym = TRUE", Long.class));
        // Plus aucune autre comptabilité de la Gym : la même annulation passe
        send(put(URL + "/books/" + kermesse), bureau(), Map.of("gym", false)).andExpect(status().isOk());
        undoOwn(unchecked).andExpect(status().isOk());
        assertEquals(List.of(gym), jdbc.queryForList("SELECT id FROM accounting_books WHERE gym = TRUE", Long.class));
        // Ni deux comptabilités du même nom : renommée, puis son ancien nom repris par une autre
        send(put(URL + "/books/" + kermesse), bureau(), Map.of("name", "Brocante")).andExpect(status().isOk());
        long renaming = lastChangeId();
        long namesake = createBook("kermesse");
        undoOwn(renaming).andExpect(status().isConflict());
        assertEquals(List.of("Brocante", "Gym", "kermesse"), names(overview().get("books")));
        send(delete(URL + "/books/" + namesake), bureau(), null).andExpect(status().isOk());
        undoOwn(renaming).andExpect(status().isOk());
        assertEquals(List.of("Kermesse", "Gym"), names(overview().get("books")));
    }

    /** Justificatifs rangés par comptabilité, classeur nommé d'après elle : noms nettoyés (accents, caractères refusés). */
    @Test
    void receiptsExportAndNames() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        openExercise(day(400));
        long mainEntry = add(entry("EXPENSE", day(300), courant, "10.00", "Timbres"));
        uploadTicket(mainEntry).andExpect(status().isOk());
        long fete = createBook("Fête / Kermesse : 2027");
        long feteCourant = accountId(defaultsIn(fete), "Compte courant");
        long feteExercise = openExerciseIn(fete, day(200));
        long drinks = addIn(fete, entry("EXPENSE", day(100), feteCourant, "84.30", "Boissons"));
        uploadTicketIn(fete, drinks).andExpect(status().isOk());
        long receipt = jdbc.queryForObject("SELECT MAX(id) FROM accounting_attachments", Long.class);

        // Dossier : celui de l'exercice pour la principale ; sous le dossier de la comptabilité pour une comptabilité à part
        List<InMemoryReceiptStore.Entry> files = store.items();
        assertEquals(List.of("Exercice du " + day(400)), files.get(0).folders());
        assertEquals(List.of("Fête _ Kermesse 2027 (" + fete + ")", "Exercice du " + day(200)), files.get(1).folders());
        send(in(delete(URL + "/attachments/" + receipt), fete), bureau(), null).andExpect(status().isOk());
        List<String> labels = history();
        assertTrue(labels.containsAll(List.of("Comptabilité : ajout d'un justificatif",
                "Comptabilité « Fête / Kermesse : 2027 » : ajout d'un justificatif",
                "Comptabilité « Fête / Kermesse : 2027 » : retrait d'un justificatif")), labels.toString());

        // Classeur d'une comptabilité à part : nommé d'après elle, et sa feuille « Bilan » la nomme
        String label = overviewOf(fete).get("exercise").get("label").asText().replaceAll("[^0-9A-Za-z]+", "-");
        MvcResult exported = mvc.perform(in(post(URL + "/export"), fete).with(bureau()).with(csrf())).andExpect(status().isOk()).andReturn();
        assertEquals("attachment; filename=\"comptabilite-fete-kermesse-2027-" + label + ".xlsx\"", exported.getResponse().getHeader("Content-Disposition"));
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(exported.getResponse().getContentAsByteArray()))) {
            Sheet summary = workbook.getSheet("Bilan");
            assertEquals("Comptabilité", summary.getRow(0).getCell(0).getStringCellValue());
            assertEquals("Fête / Kermesse : 2027", summary.getRow(0).getCell(1).getStringCellValue());
            assertEquals("Exercice", summary.getRow(1).getCell(0).getStringCellValue());
            List<String> firstCells = firstCells(summary);
            assertTrue(firstCells.contains("Fonctionnement général"), firstCells.toString());
            assertFalse(firstCells.contains("Section Gym"), "aucune écriture de la « Section Gym » : pas de ligne");
            assertFalse(firstCells.stream().anyMatch(c -> c.startsWith("Pour mémoire") || c.startsWith("Adhérents (") || c.startsWith("Gym (")),
                    "ni adhérents ni Gym à rappeler dans cette comptabilité : aucun rappel, surtout pas à zéro — " + firstCells);
            assertEquals("Boissons", workbook.getSheet("Journal").getRow(1).getCell(2).getStringCellValue());
            assertEquals(2, workbook.getSheet("Journal").getPhysicalNumberOfRows(), "le journal de cette comptabilité seulement");
        }
        // Principale : nom de fichier et première ligne inchangés ; pas de ligne « Section Gym » sans écriture de la Gym
        String mainLabel = overview().get("exercise").get("label").asText().replaceAll("[^0-9A-Za-z]+", "-");
        MvcResult mainExport = mvc.perform(post(URL + "/export").with(bureau()).with(csrf())).andExpect(status().isOk()).andReturn();
        assertEquals("attachment; filename=\"comptabilite-" + mainLabel + ".xlsx\"", mainExport.getResponse().getHeader("Content-Disposition"));
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(mainExport.getResponse().getContentAsByteArray()))) {
            assertEquals("Exercice", workbook.getSheet("Bilan").getRow(0).getCell(0).getStringCellValue());
            List<String> mainCells = firstCells(workbook.getSheet("Bilan"));
            assertFalse(mainCells.contains("Section Gym"));
            assertTrue(mainCells.containsAll(List.of("Pour mémoire : cotisations notées payées pendant l'exercice",
                    "Adhérents (onglet Adhérents)", "Gym (onglet Gym)")), "principale, aucune comptabilité de la Gym : les deux rappels — " + mainCells);
            assertEquals("Timbres", workbook.getSheet("Journal").getRow(1).getCell(2).getStringCellValue());
        }
        assertNotEquals(feteExercise, overview().get("exercise").get("id").asLong());
        // Le nom de l'exercice garde dans le nom du fichier la forme qu'il avait avant les comptabilités à part
        long mainExercise = overview().get("exercise").get("id").asLong();
        send(put(URL + "/exercises/" + mainExercise), bureau(), Map.of("label", "Exercice A")).andExpect(status().isOk());
        assertEquals("attachment; filename=\"comptabilite-Exercice-A.xlsx\"", exportedAs(post(URL + "/export")));
        // Nom dont il ne reste ni lettre ni chiffre : le numéro de la comptabilité, pour ne pas prendre le nom du classeur de la principale
        long symbols = createBook("€ & ₤");
        defaultsIn(symbols);
        openExerciseIn(symbols, day(30));
        String symbolsLabel = overviewOf(symbols).get("exercise").get("label").asText().replaceAll("[^0-9A-Za-z]+", "-");
        assertEquals("attachment; filename=\"comptabilite-" + symbols + "-" + symbolsLabel + ".xlsx\"", exportedAs(in(post(URL + "/export"), symbols)));

        // Une comptabilité devient celle de la Gym : le rappel de la Gym passe dans son classeur, seul ; celui des
        // adhérents reste, seul, dans celui de la principale (un rappel qui n'est pas à faire ici ne s'écrit pas « 0,00 »)
        send(in(put(URL + "/books/" + symbols), symbols), bureau(), Map.of("gym", true)).andExpect(status().isOk());
        List<String> gymCells = summaryCells(in(post(URL + "/export"), symbols));
        assertTrue(gymCells.contains("Gym (onglet Gym)") && !gymCells.contains("Adhérents (onglet Adhérents)"), gymCells.toString());
        List<String> mainAfter = summaryCells(post(URL + "/export"));
        assertTrue(mainAfter.contains("Adhérents (onglet Adhérents)") && !mainAfter.contains("Gym (onglet Gym)"), mainAfter.toString());
    }

    /** Première cellule de chaque ligne de la feuille « Bilan » du classeur rendu au bureau par cette demande d'export. */
    private List<String> summaryCells(MockHttpServletRequestBuilder export) throws Exception {
        byte[] file = mvc.perform(export.with(bureau()).with(csrf())).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(file))) {
            return firstCells(workbook.getSheet("Bilan"));
        }
    }

    /** En-tête qui nomme le classeur rendu au bureau par cette demande d'export. */
    private String exportedAs(MockHttpServletRequestBuilder export) throws Exception {
        return mvc.perform(export.with(bureau()).with(csrf())).andExpect(status().isOk()).andReturn().getResponse().getHeader("Content-Disposition");
    }

    /** « Annuler » (par l'auteur) suit les exercices de la comptabilité de la ligne, pas ceux d'une autre. */
    @Test
    void undoFollowsTheBook() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        long mainExercise = openExercise(day(400));

        // Création d'une comptabilité : elle se défait tant qu'elle est vide
        long brocante = createBook("Brocante");
        undoOwn(lastChangeId()).andExpect(status().isOk());
        assertEquals(0, rows("accounting_books"));
        mvc.perform(in(get(URL), brocante).with(bureau())).andExpect(status().isNotFound());
        long gym = createBook("Gym");
        long creation = lastChangeId();
        long gymCourant = accountId(defaultsIn(gym), "Compte courant");
        undoOwn(creation).andExpect(status().isConflict());
        assertEquals(1, rows("accounting_books"));

        // Exercice de « Gym » clos : son écriture ne se défait plus ; celle de la principale, ouverte, se défait toujours
        long gymExercise = openExerciseIn(gym, day(200));
        addIn(gym, entry("EXPENSE", day(100), gymCourant, "40.00", "Location de la salle"));
        long rentChange = lastChangeId();
        add(entry("EXPENSE", day(100), courant, "10.00", "Timbres"));
        long stampChange = lastChangeId();
        ok(send(in(post(URL + "/exercises/" + gymExercise + "/close"), gym), bureau(), Map.of("date", day(50))));
        long closing = lastChangeId();
        undoOwn(rentChange).andExpect(status().isConflict());
        undoOwn(stampChange).andExpect(status().isOk());
        assertEquals(1, overviewOf(gym).get("entries").size());
        assertEquals(0, overview().get("entries").size());
        // La clôture de « Gym » se défait par son auteur (aucun exercice ne la suit dans « Gym ») ; l'écriture redevient annulable
        undoOwn(closing).andExpect(status().isOk());
        assertFalse(overviewOf(gym).get("exercise").get("closed").asBoolean());

        // Et l'inverse : principale close, « Gym » ouverte
        add(entry("EXPENSE", day(90), courant, "12.00", "Enveloppes"));
        long envelopeChange = lastChangeId();
        closeExercise(mainExercise, day(50));
        undoOwn(envelopeChange).andExpect(status().isConflict());
        undoOwn(rentChange).andExpect(status().isOk());
        assertEquals(0, overviewOf(gym).get("entries").size());
        assertEquals(1, overview(mainExercise).get("entries").size());
        // Solde de départ : figé dans la principale (exercice clos), encore annulable dans « Gym »
        send(in(put(URL + "/accounts/" + gymCourant), gym), bureau(), Map.of("openingBalance", new BigDecimal("75.00"))).andExpect(status().isOk());
        undoOwn(lastChangeId()).andExpect(status().isOk());
        assertMoney("0.00", byId(overviewOf(gym).get("accounts"), gymCourant).get("openingBalance"), "solde de départ rétabli dans « Gym »");
        // Ouverture d'un exercice : elle ne se défait que dans sa comptabilité, tant qu'il y est le dernier, ouvert et vide
        long kermesse = createBook("Kermesse");
        long kermesseCourant = accountId(defaultsIn(kermesse), "Compte courant");
        openExerciseIn(kermesse, day(30));
        long opening = lastChangeId();
        addIn(kermesse, entry("EXPENSE", day(10), kermesseCourant, "3.00", "Affiches"));
        long posters = lastChangeId();
        undoOwn(opening).andExpect(status().isConflict());
        undoOwn(posters).andExpect(status().isOk());
        undoOwn(opening).andExpect(status().isOk());
        assertEquals(0, overviewOf(kermesse).get("exercises").size());

        // Suppression d'une comptabilité : elle ne se rétablit pas par « Annuler » ; l'Historique des administrateurs la rétablit entière
        send(in(delete(URL + "/books/" + kermesse), kermesse), bureau(), null).andExpect(status().isOk());
        long deletion = lastChangeId();
        assertEquals(1, rows("accounting_books"));
        undoOwn(deletion).andExpect(status().isConflict());
        mvc.perform(post("/api/changes/" + deletion + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        assertEquals(List.of("Gym", "Kermesse"), names(overview().get("books")));
        assertEquals(ACCOUNTS, names(overviewOf(kermesse).get("accounts")));
        assertEquals(11, overviewOf(kermesse).get("categories").size());
    }

    /**
     * Comptabilité vidée puis supprimée : « Annuler » ne propose plus rien de ce qu'elle portait (le rétablir échouerait :
     * ni le compte ni la comptabilité n'existent plus) et passe à l'action d'avant, dans une autre comptabilité.
     */
    @Test
    void undoSkipsWhatADeletedBookHeld() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        openExercise(day(400));
        add(entry("EXPENSE", day(100), courant, "10.00", "Timbres"));
        long stamps = lastChangeId();
        long loto = createBook("Loto");
        JsonNode lotoScreen = defaultsIn(loto);
        long lotoCourant = accountId(lotoScreen, "Compte courant");
        long livret = accountId(lotoScreen, "Livret A");
        long dons = categoryId(lotoScreen, "Dons");
        openExerciseIn(loto, day(30));
        long tickets = addIn(loto, entry("EXPENSE", day(10), lotoCourant, "5.00", "Carnets"));
        // Le bureau la vide — une écriture, une nature, un compte — puis la supprime
        send(in(delete(URL + "/entries/" + tickets), loto), bureau(), null).andExpect(status().isOk());
        long entryDeletion = lastChangeId();
        send(in(delete(URL + "/categories/" + dons), loto), bureau(), null).andExpect(status().isOk());
        long natureDeletion = lastChangeId();
        send(in(delete(URL + "/accounts/" + livret), loto), bureau(), null).andExpect(status().isOk());
        long accountDeletion = lastChangeId();
        send(in(delete(URL + "/books/" + loto), loto), bureau(), null).andExpect(status().isOk());
        long bookDeletion = lastChangeId();
        assertEquals(0, rows("accounting_books"));
        String before = accountingState();

        // La proposition saute tout cela, jusqu'à la dépense de la principale
        assertEquals(stamps, lastOwn().get("id").asLong(), "« Annuler » propose l'action d'avant la comptabilité supprimée");
        // Demandées directement, ces annulations sont refusées avec leur raison — pas par une erreur de la base
        for (long change : List.of(accountDeletion, natureDeletion, entryDeletion)) {
            String refusal = undoOwn(change).andExpect(status().isConflict()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertTrue(refusal.contains("n'existe plus"), "refus dit par la comptabilité : " + refusal);
        }
        undoOwn(bookDeletion).andExpect(status().isConflict());
        assertEquals(before, accountingState(), "rien n'a été rétabli à moitié");
        // L'action d'avant, elle, se défait toujours
        undoOwn(stamps).andExpect(status().isOk());
        assertEquals(0, overview().get("entries").size());
        // Un administrateur rétablit la comptabilité par l'Historique : ce qu'elle portait redevient annulable par son auteur
        mvc.perform(post("/api/changes/" + bookDeletion + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        assertEquals(accountDeletion, lastOwn().get("id").asLong(), "comptabilité rétablie : la suppression de son compte se défait de nouveau");
        undoOwn(accountDeletion).andExpect(status().isOk());
        assertTrue(names(overviewOf(loto).get("accounts")).contains("Livret A"));

        // Même famille, dans la principale : la nature ou l'événement d'une écriture supprimée a disparu depuis, par le
        // fait d'un autre — la rétablir échouerait de même ; « Annuler » ne la propose pas
        long tombola = categoryId(ok(send(post(URL + "/categories"), bureau(), Map.of("name", "Tombola"))), "Tombola");
        long fair = event(currentSeason(), "Kermesse");
        long prizes = add(entry("EXPENSE", day(90), courant, "20.00", "Lots", "categoryId", tombola));
        long stall = add(entry("EXPENSE", day(80), courant, "30.00", "Stand", "eventId", fair));
        send(delete(URL + "/entries/" + prizes), bureau(), null).andExpect(status().isOk());
        long prizesDeletion = lastChangeId();
        send(delete(URL + "/entries/" + stall), bureau(), null).andExpect(status().isOk());
        long stallDeletion = lastChangeId();
        send(delete(URL + "/categories/" + tombola), admin(), null).andExpect(status().isOk());
        jdbc.update("DELETE FROM association_events WHERE id = ?", fair);
        String proposed = mvc.perform(get("/api/my-changes/last").with(bureau())).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertFalse(proposed.contains("\"id\":" + stallDeletion + ",") || proposed.contains("\"id\":" + prizesDeletion + ","),
                "ni l'écriture dont l'événement a disparu, ni celle dont la nature a été supprimée : " + proposed);
        for (long change : List.of(stallDeletion, prizesDeletion)) {
            String refusal = undoOwn(change).andExpect(status().isConflict()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertTrue(refusal.contains("n'existe plus"), "refus dit par la comptabilité : " + refusal);
        }
        assertEquals(0, overview().get("entries").size());
    }

    /** La sauvegarde porte les comptabilités à part ; une sauvegarde plus ancienne n'en a aucune. */
    @Test
    void backupCarriesBooks() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        openExercise(day(400));
        add(entry("EXPENSE", day(300), courant, "10.00", "Timbres"));
        // Fichier d'avant les comptabilités à part : ni la table, ni la colonne
        ObjectNode old = exportFile();
        ((ObjectNode) old.get("tables")).remove("accounting_books");
        for (String table : List.of("accounting_accounts", "accounting_categories", "accounting_exercises")) {
            old.get("tables").get(table).forEach(row -> ((ObjectNode) row).remove("book_id"));
        }

        long gym = createBook("Gym");
        long gymCourant = accountId(defaultsIn(gym), "Compte courant");
        long gymExercise = openExerciseIn(gym, day(200));
        long rent = addIn(gym, entry("EXPENSE", day(100), gymCourant, "40.00", "Location de la salle"));
        ObjectNode file = exportFile();
        JsonNode tables = file.get("tables");
        assertEquals(1, tables.get("accounting_books").size());
        assertEquals("Gym", tables.get("accounting_books").get(0).get("name").asText());
        assertEquals(gym, byId(tables.get("accounting_accounts"), gymCourant).get("book_id").asLong());
        assertTrue(byId(tables.get("accounting_accounts"), courant).get("book_id").isNull());
        assertEquals(gym, byId(tables.get("accounting_exercises"), gymExercise).get("book_id").asLong());

        // Import : tout revient à l'identique, ce qui a été fait depuis disparaît ; les identifiants repartent après
        long later = createBook("Kermesse");
        send(in(delete(URL + "/entries/" + rent), gym), bureau(), null).andExpect(status().isOk());
        importFile(file);
        assertEquals(List.of("Gym"), names(overview().get("books")));
        JsonNode g = overviewOf(gym);
        assertEquals(ACCOUNTS, names(g.get("accounts")));
        assertEquals(List.of(rent), ids(g.get("entries")));
        assertEquals(1, overview().get("entries").size());
        assertEquals(5, overview().get("accounts").size());
        assertTrue(createBook("Kermesse") >= later, "identifiant neuf après l'import");

        // Ancien fichier : importé sans erreur ; plus aucune comptabilité à part, la principale comme elle était
        importFile(old);
        JsonNode back = overview();
        assertEquals(0, back.get("books").size());
        assertEquals(0, rows("accounting_books"));
        assertEquals(ACCOUNTS, names(back.get("accounts")));
        assertEquals(1, back.get("entries").size());
        assertEquals(5, rows("accounting_accounts"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_accounts WHERE book_id IS NOT NULL", Integer.class));
        mvc.perform(in(get(URL), gym).with(bureau())).andExpect(status().isNotFound());
    }

    private ObjectNode exportFile() throws Exception {
        return (ObjectNode) json.readTree(mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private void importFile(JsonNode file) throws Exception {
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(file.toString()))
                .andExpect(status().isOk());
    }

    /** Texte de la première cellule de chaque ligne d'une feuille. */
    private static List<String> firstCells(Sheet sheet) {
        List<String> cells = new ArrayList<>();
        for (Row row : sheet) {
            if (row.getCell(0) != null) {
                cells.add(row.getCell(0).toString());
            }
        }
        return cells;
    }

    private int rows(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

}
