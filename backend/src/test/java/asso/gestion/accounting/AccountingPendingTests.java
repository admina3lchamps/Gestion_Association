package asso.gestion.accounting;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Dépense « en attente » ou « en cours » : notée dans le Journal, mais comptée nulle part tant qu'elle n'est pas
 * définitive — ni dans le solde de son compte, ni dans les totaux, ni dans les chèques émis ; un exercice ne se clôt
 * pas tant qu'il en contient.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(InMemoryReceiptStore.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountingPendingTests extends AccountingTestSupport {

    @Test
    void aPendingExpenseIsCountedNowhere() throws Exception {
        enable();
        JsonNode start = overview();
        long courant = accountId(start, "Compte courant");
        long livret = accountId(start, "Livret A");
        long achats = categoryId(start, "Achats");
        long exercise = openExercise(day(400));
        long danse = addScope("Danse");
        ok(send(put(URL + "/scopes/" + danse), bureau(), Map.of("tracked", true, "openingBalance", new BigDecimal("10.00"))));
        add(entry("INCOME", day(300), courant, "100.00", "Cotisations"));
        long paid = add(entry("EXPENSE", day(290), courant, "30.00", "Timbres"));
        long cheque = add(entry("EXPENSE", day(280), courant, "40.00", "Réparation (devis signé)", "paymentMode", "CHEQUE", "pending", "ATTENTE"));
        long order = add(entry("EXPENSE", day(270), courant, "25.00", "Costumes commandés", "categoryId", achats, "scopeId", danse,
                "pending", "EN_COURS"));

        // Dans le Journal, avec leur état ; comptées nulle part
        JsonNode o = overview();
        assertEquals(4, o.get("entries").size());
        assertEquals("ATTENTE", byId(o.get("entries"), cheque).get("pending").asText());
        assertEquals("EN_COURS", byId(o.get("entries"), order).get("pending").asText());
        assertTrue(byId(o.get("entries"), paid).get("pending").isNull(), "une dépense définitive n'a pas d'état");
        JsonNode account = byId(o.get("accounts"), courant);
        assertMoney("100.00", account.get("income"), "recettes du compte");
        assertMoney("30.00", account.get("expense"), "dépenses du compte");
        assertMoney("70.00", account.get("balance"), "solde du compte");
        assertTotals("100.00", "30.00", o.get("summary").get("total"), "total de l'exercice");
        assertTotals("100.00", "30.00", o.get("summary").get("general"), "fonctionnement général");
        o.get("summary").get("byCategory").forEach(row -> assertTrue(row.get("categoryId").isNull(), "aucune ligne pour la nature d'une dépense en attente : " + row));
        JsonNode scope = byId(o.get("scopes"), danse);
        assertMoney("0.00", scope.get("expense"), "dépenses du rattachement");
        assertMoney("10.00", scope.get("balance"), "solde suivi du rattachement");
        assertEquals(1, scope.get("entryCount").asInt(), "le rattachement est bien porté par une écriture");
        assertEquals(1, byId(o.get("categories"), achats).get("entryCount").asInt(), "la nature aussi");
        assertEquals(0, o.get("chequesIssued").size(), "un chèque d'une dépense en attente n'est pas un chèque émis à surveiller");

        // Refus : seule une dépense peut l'être ; état connu ; jamais pointée
        send(post(URL + "/entries"), bureau(), entry("INCOME", day(260), courant, "5.00", "Subvention promise", "pending", "ATTENTE"))
                .andExpect(status().isBadRequest());
        send(post(URL + "/entries"), bureau(), entry("TRANSFER", day(260), courant, "5.00", "Virement prévu", "toAccountId", livret, "pending", "EN_COURS"))
                .andExpect(status().isBadRequest());
        send(post(URL + "/entries"), bureau(), entry("EXPENSE", day(260), courant, "5.00", "État inconnu", "pending", "PLUS_TARD"))
                .andExpect(status().isBadRequest());
        send(post(URL + "/entries"), bureau(), entry("EXPENSE", day(260), courant, "5.00", "Pointée", "pending", "ATTENTE", "reconciled", true))
                .andExpect(status().isBadRequest());
        send(put(URL + "/entries/" + cheque + "/reconciled"), bureau(), Map.of("reconciled", true)).andExpect(status().isBadRequest());
        send(put(URL + "/entries/" + cheque + "/reconciled"), bureau(), Map.of("reconciled", false)).andExpect(status().isOk());
        // Une dépense pointée ne devient pas « en attente » sans que son pointage soit retiré
        send(put(URL + "/entries/" + paid + "/reconciled"), bureau(), Map.of("reconciled", true)).andExpect(status().isOk());
        send(put(URL + "/entries/" + paid), bureau(), entry("EXPENSE", day(290), courant, "30.00", "Timbres", "pending", "ATTENTE"))
                .andExpect(status().isBadRequest());
        ok(send(put(URL + "/entries/" + paid), bureau(), entry("EXPENSE", day(290), courant, "30.00", "Timbres", "pending", "ATTENTE", "reconciled", false)));
        assertMoney("100.00", byId(overview().get("accounts"), courant).get("balance"), "la dépense passée en attente ne compte plus");
        // Un état vide vaut « définitive »
        ok(send(put(URL + "/entries/" + paid), bureau(), entry("EXPENSE", day(290), courant, "30.00", "Timbres", "pending", "")));
        assertTrue(byId(overview().get("entries"), paid).get("pending").isNull());
        assertMoney("70.00", byId(overview().get("accounts"), courant).get("balance"), "redevenue définitive, elle compte");
        assertEquals(4, entryCount());

        // Classeur : dans le Journal avec leur état, hors de la colonne « Dépense » ; rappelées dans le Bilan
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(excel(post(URL + "/export"))))) {
            Sheet journal = workbook.getSheet("Journal");
            assertEquals("État", journal.getRow(0).getCell(15).getStringCellValue());
            assertEquals("Dépense non comptée", journal.getRow(0).getCell(16).getStringCellValue());
            Row costumes = rowAfter(journal, "Date", day(270).substring(8) + "/" + day(270).substring(5, 7) + "/" + day(270).substring(0, 4));
            assertEquals("Costumes commandés", costumes.getCell(2).getStringCellValue());
            assertEquals("En cours", costumes.getCell(15).getStringCellValue());
            assertEquals(25.00, costumes.getCell(16).getNumericCellValue(), 0.001);
            assertNull(costumes.getCell(11), "pas de montant dans la colonne « Dépense »");
            Row stamps = rowAfter(journal, "Date", day(290).substring(8) + "/" + day(290).substring(5, 7) + "/" + day(290).substring(0, 4));
            assertEquals(30.00, stamps.getCell(11).getNumericCellValue(), 0.001);
            assertTrue(stamps.getCell(15) == null || stamps.getCell(15).getStringCellValue().isEmpty(), "une dépense définitive n'a pas d'état");
            Sheet summary = workbook.getSheet("Bilan");
            // Sous leur propre en-tête, hors du bloc « Recettes et dépenses » : leur total n'est pas dans la colonne « Recettes »
            Row memo = rowAfter(summary, "Pour mémoire : dépenses non comptées", "2 dépenses en attente ou en cours");
            assertEquals(65.00, memo.getCell(1).getNumericCellValue(), 0.001);
            Row memoHead = summary.getRow(memo.getRowNum() - 1);
            assertEquals("Pour mémoire : dépenses non comptées", memoHead.getCell(0).getStringCellValue());
            assertEquals("Montant", memoHead.getCell(1).getStringCellValue());
            // Le bloc s'additionne par colonne : les recettes de ses lignes font celles de l'exercice
            Row total = rowAfter(summary, "Recettes et dépenses", "Résultat de l'exercice");
            double income = 0;
            for (int i = total.getRowNum() + 1; summary.getRow(i) != null && summary.getRow(i).getCell(0) != null
                    && !summary.getRow(i).getCell(0).toString().isEmpty(); i++) {
                income += summary.getRow(i).getCell(1).getNumericCellValue();
            }
            assertEquals(total.getCell(1).getNumericCellValue(), income, 0.001, "somme de la colonne « Recettes » du bloc");
        }

        // Clôture refusée tant que l'exercice en contient
        String refusal = send(post(URL + "/exercises/" + exercise + "/close"), bureau(), Map.of("date", day(200))).andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(refusal.contains("2 dépenses en attente ou en cours"), refusal);
        // Rendue définitive, elle compte comme toute dépense — et son chèque est à surveiller
        JsonNode settled = ok(send(put(URL + "/entries/" + cheque), bureau(),
                entry("EXPENSE", day(280), courant, "40.00", "Réparation (devis signé)", "paymentMode", "CHEQUE")));
        assertMoney("30.00", byId(settled.get("accounts"), courant).get("balance"), "solde après la dépense devenue définitive");
        assertTotals("100.00", "70.00", settled.get("summary").get("total"), "total de l'exercice");
        assertEquals(List.of(cheque), ids(settled.get("chequesIssued")));
        refusal = send(post(URL + "/exercises/" + exercise + "/close"), bureau(), Map.of("date", day(200))).andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(refusal.contains("1 dépense en attente ou en cours"), refusal);
        assertFalse(overview().get("exercise").get("closed").asBoolean());
        // Supprimée : plus rien n'empêche la clôture ; une dépense en attente datée du jour de la clôture ou après attend l'exercice suivant
        send(delete(URL + "/entries/" + order), bureau(), null).andExpect(status().isOk());
        long later = add(entry("EXPENSE", day(200), courant, "15.00", "Location prévue", "pending", "ATTENTE"));
        JsonNode closed = closeExercise(exercise, day(200));
        assertTrue(closed.get("exercise").get("closed").asBoolean());
        assertEquals(1, closed.get("waiting").asInt());
        assertMoney("30.00", byId(closed.get("accounts"), courant).get("balance"), "solde à la clôture");
        long next = openExercise(null);
        JsonNode now = overview();
        assertEquals(next, now.get("exercise").get("id").asLong());
        assertEquals("ATTENTE", byId(now.get("entries"), later).get("pending").asText());
        assertMoney("30.00", byId(now.get("accounts"), courant).get("opening"), "report de l'exercice clos");
        assertMoney("30.00", byId(now.get("accounts"), courant).get("balance"), "la dépense en attente du nouvel exercice n'est pas comptée");
    }

    /**
     * Une dépense en attente ou en cours peut être datée dans le futur (devis accepté pour le mois prochain) : elle n'est
     * comptée nulle part. Tout le reste — recette, mouvement, dépense définitive — ne l'est jamais : la rendre définitive
     * demande une date passée ou d'aujourd'hui, à l'unité comme en lot.
     */
    @Test
    void aPendingExpenseMayBeDatedInTheFuture() throws Exception {
        enable();
        JsonNode start = overview();
        long courant = accountId(start, "Compte courant");
        long livret = accountId(start, "Livret A");
        long exercise = openExercise(day(100));
        add(entry("INCOME", day(50), courant, "200.00", "Cotisations"));
        String soon = day(-20);
        String later = day(-45);

        // Refusés comme avant : recette, mouvement et dépense définitive datés dans le futur — le refus dit la règle
        for (Map<String, Object> refused : List.of(entry("INCOME", soon, courant, "50.00", "Subvention promise"),
                entry("TRANSFER", soon, courant, "50.00", "Virement prévu", "toAccountId", livret),
                entry("EXPENSE", soon, courant, "80.00", "Traiteur"),
                entry("EXPENSE", soon, courant, "80.00", "Traiteur", "pending", ""))) {
            String said = send(post(URL + "/entries"), bureau(), refused).andExpect(status().isBadRequest())
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertTrue(said.contains("futur") && said.contains("en attente ou en cours"), said);
        }
        assertEquals(1, entryCount());

        // Permise : dépense en attente, dépense en cours — notées à leur date, comptées nulle part
        long quote = add(entry("EXPENSE", soon, courant, "80.00", "Traiteur (devis accepté)", "pending", "ATTENTE"));
        long order = add(entry("EXPENSE", later, courant, "30.00", "Lots commandés", "pending", "EN_COURS"));
        JsonNode o = overview();
        assertEquals(soon, byId(o.get("entries"), quote).get("date").asText());
        assertEquals(later, byId(o.get("entries"), order).get("date").asText());
        assertEquals("ATTENTE", byId(o.get("entries"), quote).get("pending").asText());
        assertMoney("200.00", byId(o.get("accounts"), courant).get("balance"), "solde du compte : rien n'est compté");
        assertTotals("200.00", "0.00", o.get("summary").get("total"), "total de l'exercice");

        // Sa date se change pour une autre date future ; pas au-delà de cinq ans (une année mal tapée ne passe pas)
        soon = day(-30);
        ok(send(put(URL + "/entries/" + quote), bureau(), entry("EXPENSE", soon, courant, "80.00", "Traiteur (devis accepté)", "pending", "ATTENTE")));
        String limit = today().plusYears(5).toString();
        String tooFar = send(put(URL + "/entries/" + quote), bureau(),
                entry("EXPENSE", today().plusYears(5).plusDays(1).toString(), courant, "80.00", "Traiteur (devis accepté)", "pending", "ATTENTE"))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(tooFar.contains("cinq ans"), tooFar);
        long far = add(entry("EXPENSE", limit, courant, "10.00", "Bail (dernier loyer)", "pending", "ATTENTE"));
        send(delete(URL + "/entries/" + far), bureau(), null).andExpect(status().isOk());
        assertEquals(soon, byId(overview().get("entries"), quote).get("date").asText());

        // La rendre définitive sans changer sa date : refusé, rien n'est modifié
        String kept = send(put(URL + "/entries/" + quote), bureau(), entry("EXPENSE", soon, courant, "80.00", "Traiteur (devis accepté)"))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(kept.contains("futur"), kept);
        assertEquals("ATTENTE", byId(overview().get("entries"), quote).get("pending").asText());
        // En lot, « Définitive » pour les deux : refusé pour la première venue, qui est nommée — tout ou rien
        String bulk = send(put(URL + "/entries/bulk"), bureau(), Map.of("ids", List.of(quote, order), "pending", ""))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(bulk.contains("Traiteur (devis accepté)") && bulk.contains("futur") && bulk.contains("Rien n'a été modifié"), bulk);
        o = overview();
        assertEquals("ATTENTE", byId(o.get("entries"), quote).get("pending").asText());
        assertEquals("EN_COURS", byId(o.get("entries"), order).get("pending").asText());
        // En lot, un autre champ : une dépense en attente datée dans le futur se classe comme les autres
        ok(send(put(URL + "/entries/bulk"), bureau(), Map.of("ids", List.of(quote, order), "paymentMode", "CHEQUE")));
        assertEquals("CHEQUE", byId(overview().get("entries"), order).get("paymentMode").asText());
        // « En cours » redemandé en lot pour une dépense qui l'est déjà, datée dans le futur : rien à refuser
        ok(send(put(URL + "/entries/bulk"), bureau(), Map.of("ids", List.of(order), "pending", "EN_COURS")));

        // L'exercice se clôt aujourd'hui : datées après, elles ne sont pas dedans — elles attendent l'exercice suivant
        JsonNode closed = closeExercise(exercise, day(0));
        assertTrue(closed.get("exercise").get("closed").asBoolean());
        assertEquals(2, closed.get("waiting").asInt());
        openExercise(null);
        o = overview();
        assertEquals(List.of(order, quote), ids(o.get("entries")), "l'exercice suivant les contient, la plus lointaine d'abord");
        assertMoney("200.00", byId(o.get("accounts"), courant).get("balance"), "toujours comptées nulle part");

        // Rendue définitive à la date d'aujourd'hui : elle compte ; l'« Annuler » de son auteur la remet en attente, à sa date future
        JsonNode settled = ok(send(put(URL + "/entries/" + quote), bureau(), entry("EXPENSE", day(0), courant, "80.00", "Traiteur (devis accepté)")));
        assertMoney("120.00", byId(settled.get("accounts"), courant).get("balance"), "solde après la dépense devenue définitive");
        undoOwn(lastChangeId()).andExpect(status().isOk());
        JsonNode back = byId(overview().get("entries"), quote);
        assertEquals("ATTENTE", back.get("pending").asText());
        assertEquals(soon, back.get("date").asText());
        assertMoney("200.00", byId(overview().get("accounts"), courant).get("balance"), "de nouveau comptée nulle part");
    }
}
