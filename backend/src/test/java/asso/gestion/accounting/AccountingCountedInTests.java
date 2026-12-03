package asso.gestion.accounting;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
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
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Compte « compté dans » un autre compte de la même comptabilité ({@code countedInId}) : un compte virtuel, part d'un
 * vrai compte — la section qui n'a pas de compte en banque à elle. Tout ce qui s'y passe (recettes, dépenses,
 * mouvements) compte aussi dans le solde du compte désigné, sauf son solde de départ ; lui garde sa propre vue, solde
 * de départ compris, hors du total des comptes.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(InMemoryReceiptStore.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountingCountedInTests extends AccountingTestSupport {

    private static final String EDITED = "Comptabilité : compte « Compte Gym » modifié";

    @Test
    void aVirtualAccountCountsInItsRealAccount() throws Exception {
        enable();
        JsonNode main = overview();
        long courant = accountId(main, "Compte courant");
        long caisse = accountId(main, "Caisse");
        long first = openExercise(day(400));
        ok(send(put(URL + "/accounts/" + courant), bureau(), Map.of("openingBalance", new BigDecimal("400.00"))));
        add(entry("INCOME", day(390), courant, "200.00", "Subvention"));
        add(entry("EXPENSE", day(380), courant, "50.00", "Assurance"));
        // Le compte de la section : un solde de départ à lui, ses recettes, ses dépenses, des mouvements
        long section = accountId(ok(send(post(URL + "/accounts"), bureau(),
                Map.of("name", "Compte Gym", "kind", "BANK", "openingBalance", new BigDecimal("100.00")))), "Compte Gym");
        add(entry("INCOME", day(370), section, "300.00", "Cotisations", "gym", true));
        add(entry("EXPENSE", day(360), section, "120.00", "Salaire", "gym", true));
        add(entry("TRANSFER", day(350), courant, "40.00", "Avance à la section", "toAccountId", section));
        add(entry("TRANSFER", day(340), section, "15.00", "Fond de caisse", "toAccountId", caisse));
        long quote = add(entry("EXPENSE", day(330), section, "999.00", "Devis", "pending", "EN_COURS"));

        // Tant que rien n'est réglé : deux comptes ordinaires, chacun avec ses écritures
        JsonNode apart = overview();
        assertTrue(ordinary(byId(apart.get("accounts"), section)), "compte ordinaire tant que rien n'est réglé");
        assertMoney("510.00", byId(apart.get("accounts"), courant).get("balance"), "compte courant, seul");
        assertMoney("305.00", byId(apart.get("accounts"), section).get("balance"), "compte de la section");

        // « Compté dans : Compte courant »
        JsonNode linked = ok(send(put(URL + "/accounts/" + section), bureau(), Map.of("countedInId", courant)));
        assertEquals(EDITED, history().get(0));
        JsonNode virtual = byId(linked.get("accounts"), section);
        JsonNode real = byId(linked.get("accounts"), courant);
        assertEquals(courant, virtual.get("countedInId").asLong());
        assertTrue(ordinary(real), "le vrai compte reste un compte ordinaire");
        // Le compte virtuel garde sa propre vue, solde de départ compris ; la dépense en cours n'y compte pas
        assertMoney("100.00", virtual.get("openingBalance"), "solde de départ du compte virtuel");
        assertFigures(virtual, "100.00", "300.00", "120.00", "25.00", "305.00");
        // Le vrai compte compte en plus tout ce qui s'est passé sur le compte virtuel — sauf son solde de départ
        assertMoney("400.00", real.get("openingBalance"), "solde de départ du vrai compte inchangé");
        assertFigures(real, "400.00", "500.00", "170.00", "-15.00", "715.00");
        assertMoney("15.00", byId(linked.get("accounts"), caisse).get("balance"), "caisse");
        // Rien d'autre ne change : écritures sur leur compte, recettes et dépenses de l'exercice comptées une fois
        assertEquals(7, linked.get("entries").size());
        assertEquals(section, byId(linked.get("entries"), quote).get("accountId").asLong());
        assertTotals("500.00", "170.00", linked.get("summary").get("total"), "exercice");
        assertTotals("300.00", "120.00", linked.get("summary").get("gym"), "Section Gym");

        // D'un exercice au suivant : ce qui s'est passé avant sur le compte virtuel est dans le solde de début du vrai compte
        send(delete(URL + "/entries/" + quote), bureau(), null).andExpect(status().isOk());
        closeExercise(first, day(300));
        long second = openExercise(null);
        add(entry("INCOME", day(100), section, "10.00", "Stage", "gym", true));
        JsonNode next = overview();
        assertEquals(second, next.get("exercise").get("id").asLong());
        assertFigures(byId(next.get("accounts"), courant), "715.00", "10.00", "0.00", "0.00", "725.00");
        assertFigures(byId(next.get("accounts"), section), "305.00", "10.00", "0.00", "0.00", "315.00");
        JsonNode closed = overview(first);
        assertFigures(byId(closed.get("accounts"), courant), "400.00", "500.00", "170.00", "-15.00", "715.00");
        assertFigures(byId(closed.get("accounts"), section), "100.00", "300.00", "120.00", "25.00", "305.00");

        // Un exercice est clos : le réglage entre dans ses soldes, il ne bouge plus — ni par le bureau, ni par « Annuler »
        String before = accountingState();
        send(put(URL + "/accounts/" + section), bureau(), Map.of("countedInId", 0)).andExpect(status().isConflict());
        assertEquals(before, accountingState(), "un refus ne change rien");
        undoOwn(change(EDITED).get("id").asLong()).andExpect(status().isConflict());
        assertEquals(before, accountingState(), "un refus ne change rien");
        // Son nom, lui, se modifie toujours
        ok(send(put(URL + "/accounts/" + section), bureau(), Map.of("name", "Compte de la Gym")));
        assertEquals(courant, byId(overview().get("accounts"), section).get("countedInId").asLong());

        // Classeur d'un exercice : comptes réels, total, puis le compte virtuel à part, hors du total
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(excel(post(URL + "/export"))))) {
            Sheet sheet = workbook.getSheet("Bilan");
            assertAmounts(rowAfter(sheet, "Compte", "Compte courant"), 1, 715.00, 10.00, 0.00, 0.00, 725.00);
            assertAmounts(rowAfter(sheet, "Compte", "Total des comptes"), 1, 730.00, 10.00, 0.00, 0.00, 740.00);
            String block = "Comptes comptés dans un autre (pour information, hors total)";
            assertAmounts(rowAfter(sheet, block, "Compte de la Gym, dans Compte courant"), 1, 305.00, 10.00, 0.00, 0.00, 315.00);
            List<String> titles = cells(sheet, 0);
            assertTrue(titles.indexOf("Total des comptes") < titles.indexOf(block), "le compte virtuel vient après le total : " + titles);
            assertEquals(-1, titles.indexOf("Compte de la Gym"), "il n'est pas parmi les comptes additionnés");
        }
        // Classeur complet : de même, exercice par exercice
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(excel(post(URL + "/export").param("all", "true"))))) {
            String label = next.get("exercise").get("label").asText();
            String closedLabel = closed.get("exercise").get("label").asText();
            Sheet accounts = workbook.getSheet("Comptes");
            assertAmounts(line(accounts, "Principale", closedLabel, "Compte courant"), 4, 400.00, 500.00, 170.00, -15.00, 715.00);
            assertAmounts(line(accounts, "Principale", closedLabel, "Total"), 4, 400.00, 500.00, 170.00, 0.00, 730.00);
            Row part = line(accounts, "Principale", closedLabel, "Compte de la Gym");
            assertEquals("Compté dans Compte courant (hors total)", part.getCell(3).getStringCellValue());
            assertAmounts(part, 4, 100.00, 300.00, 120.00, 25.00, 305.00);
            assertAmounts(line(accounts, "Principale", label, "Total"), 4, 730.00, 10.00, 0.00, 0.00, 740.00);
            // Synthèse : la trésorerie est celle des comptes réels
            Row summary = line(workbook.getSheet("Synthèse"), "Principale", label, null);
            assertAmounts(summary, 8, 730.00, 740.00);
        }
    }

    @Test
    void theSettingIsCheckedAndReversible() throws Exception {
        enable();
        JsonNode main = overview();
        long courant = accountId(main, "Compte courant");
        long livret = accountId(main, "Livret A");
        long cheques = accountId(main, "Chèques à déposer");
        openExercise(day(400));
        long section = accountId(ok(send(post(URL + "/accounts"), bureau(), Map.of("name", "Compte Gym", "kind", "BANK"))), "Compte Gym");
        long tournoi = accountId(ok(send(post(URL + "/accounts"), bureau(), Map.of("name", "Compte Tournoi", "kind", "BANK"))), "Compte Tournoi");
        add(entry("INCOME", day(390), section, "30.00", "Cotisations"));
        long kermesse = createBook("Kermesse");
        long kCourant = accountId(defaultsIn(kermesse), "Compte courant");

        // Droits : un simple membre ne règle rien ; sans connexion non plus
        refused(403, put(URL + "/accounts/" + section), membre(), Map.of("countedInId", courant));
        String untouched = accountingState();
        mvc.perform(put(URL + "/accounts/" + section).with(csrf()).contentType("application/json").content("{\"countedInId\":" + courant + "}"))
                .andExpect(status().isUnauthorized());
        assertEquals(untouched, accountingState());
        // Ni lui-même, ni un compte inconnu, ni le compte d'une autre comptabilité, ni le compte des chèques (d'un côté comme de l'autre)
        refused(400, put(URL + "/accounts/" + section), bureau(), Map.of("countedInId", section));
        refused(400, put(URL + "/accounts/" + section), bureau(), Map.of("countedInId", 999999));
        refused(400, put(URL + "/accounts/" + section), bureau(), Map.of("countedInId", kCourant));
        refused(400, put(URL + "/accounts/" + section), bureau(), Map.of("countedInId", cheques));
        refused(400, put(URL + "/accounts/" + cheques), bureau(), Map.of("countedInId", courant));

        // Réglé : le compte courant compte aussi les écritures du compte de la section
        JsonNode linked = ok(send(put(URL + "/accounts/" + section), bureau(), Map.of("countedInId", courant)));
        assertEquals(courant, byId(linked.get("accounts"), section).get("countedInId").asLong());
        assertMoney("30.00", byId(linked.get("accounts"), courant).get("balance"), "compte courant");
        long setting = lastOwn().get("id").asLong();
        assertEquals(EDITED, change(EDITED).get("label").asText());
        // Pas de chaîne : un compte déjà compté dans un autre n'en reçoit pas, un compte qui en reçoit n'est pas compté ailleurs
        refused(400, put(URL + "/accounts/" + tournoi), bureau(), Map.of("countedInId", section));
        refused(400, put(URL + "/accounts/" + courant), bureau(), Map.of("countedInId", livret));
        // Ni l'un ni l'autre ne devient le compte des chèques
        refused(400, put(URL + "/accounts/" + section), bureau(), Map.of("kind", "CHEQUES"));
        refused(400, put(URL + "/accounts/" + courant), bureau(), Map.of("kind", "CHEQUES"));
        // Un compte qui en reçoit un autre ne se supprime pas ; le compte compté, lui, oui
        ok(send(put(URL + "/accounts/" + tournoi), bureau(), Map.of("countedInId", livret)));
        refused(400, delete(URL + "/accounts/" + livret), bureau(), null);
        send(delete(URL + "/accounts/" + tournoi), bureau(), null).andExpect(status().isOk());
        send(delete(URL + "/accounts/" + livret), bureau(), null).andExpect(status().isOk());

        // « Annuler » défait le réglage ; le refaire, puis le retirer par la valeur 0
        undoOwn(setting).andExpect(status().isOk());
        assertTrue(ordinary(byId(overview().get("accounts"), section)), "réglage défait");
        assertMoney("0.00", byId(overview().get("accounts"), courant).get("balance"), "compte courant, seul de nouveau");
        ok(send(put(URL + "/accounts/" + section), bureau(), Map.of("countedInId", courant)));
        // Sauvegarde : le réglage est dans le fichier, et revient à l'import
        ObjectNode file = backup();
        JsonNode cleared = ok(send(put(URL + "/accounts/" + section), bureau(), Map.of("countedInId", 0)));
        assertTrue(ordinary(byId(cleared.get("accounts"), section)), "réglage retiré");
        assertMoney("0.00", byId(cleared.get("accounts"), courant).get("balance"), "réglage retiré");
        restore(file);
        JsonNode restored = overview();
        assertEquals(courant, byId(restored.get("accounts"), section).get("countedInId").asLong());
        assertMoney("30.00", byId(restored.get("accounts"), courant).get("balance"), "réglage revenu avec la sauvegarde");

        // Une référence qui ne désigne plus un compte de la même comptabilité (fichier importé, base retouchée) est ignorée
        jdbc.update("UPDATE accounting_accounts SET counted_in_id = ? WHERE id = ?", kCourant, section);
        JsonNode stray = overview();
        assertTrue(ordinary(byId(stray.get("accounts"), section)), "compte d'une autre comptabilité : ignoré");
        assertMoney("0.00", byId(stray.get("accounts"), courant).get("balance"), "rien n'est compté");
        assertMoney("0.00", byId(overviewOf(kermesse).get("accounts"), kCourant).get("balance"), "ni dans l'autre comptabilité");
        jdbc.update("UPDATE accounting_accounts SET counted_in_id = 999999 WHERE id = ?", section);
        assertTrue(ordinary(byId(overview().get("accounts"), section)), "compte disparu : ignoré");

        // Dans une comptabilité à part : même réglage, entre ses comptes seulement
        long buvette = accountId(ok(send(in(post(URL + "/accounts"), kermesse), bureau(), Map.of("name", "Compte Buvette", "kind", "BANK"))), "Compte Buvette");
        openExerciseIn(kermesse, day(300));
        addIn(kermesse, entry("INCOME", day(200), buvette, "12.00", "Boissons"));
        send(in(put(URL + "/accounts/" + buvette), kermesse), bureau(), Map.of("countedInId", courant)).andExpect(status().isBadRequest());
        JsonNode apart = ok(send(in(put(URL + "/accounts/" + buvette), kermesse), bureau(), Map.of("countedInId", kCourant)));
        assertEquals(kCourant, byId(apart.get("accounts"), buvette).get("countedInId").asLong());
        assertMoney("12.00", byId(apart.get("accounts"), kCourant).get("balance"), "compte courant de la comptabilité à part");
        assertMoney("0.00", byId(overview().get("accounts"), courant).get("balance"), "la principale n'en reçoit rien");
    }

    /**
     * Réunir avec la principale une comptabilité à part qui a un compte « compté dans » un autre : le solde de départ de
     * ce compte, déjà compris dans celui du compte qui le reçoit, n'est pas gardé une seconde fois.
     */
    @Test
    void aReunitedComptabiliteKeepsItsRealOpeningsOnly() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        long second = accountId(ok(send(post(URL + "/accounts"), bureau(), Map.of("name", "Compte de la fête", "kind", "BANK"))), "Compte de la fête");
        openExercise(day(400));
        long fete = createBook("Fête");
        long fCourant = accountId(defaultsIn(fete), "Compte courant");
        ok(send(in(put(URL + "/accounts/" + fCourant), fete), bureau(), Map.of("openingBalance", new BigDecimal("150.00"))));
        long part = accountId(ok(send(in(post(URL + "/accounts"), fete), bureau(),
                Map.of("name", "Part de la buvette", "kind", "BANK", "openingBalance", new BigDecimal("40.00")))), "Part de la buvette");
        ok(send(in(put(URL + "/accounts/" + part), fete), bureau(), Map.of("countedInId", fCourant)));
        openExerciseIn(fete, day(300));
        addIn(fete, entry("INCOME", day(200), fCourant, "80.00", "Entrées"));
        addIn(fete, entry("INCOME", day(190), part, "25.00", "Boissons"));
        assertMoney("255.00", byId(overviewOf(fete).get("accounts"), fCourant).get("balance"), "avant la réunion : 150 + 80 + 25");

        JsonNode plan = ok(mvc.perform(get(URL + "/books/" + fete + "/merge").with(bureau())));
        assertMoney("150.00", plan.get("opening"), "solde de départ à garder : celui du vrai compte, pas celui de sa part");
        JsonNode merged = ok(send(post(URL + "/books/" + fete + "/merge"), bureau(),
                Map.of("scope", "new", "accounts", Map.of(String.valueOf(fCourant), courant, String.valueOf(part), second))));
        assertMoney("150.00", scope(merged, "Fête").get("openingBalance"), "solde de départ gardé avec le rattachement");
        assertMoney("80.00", byId(merged.get("accounts"), courant).get("balance"), "écritures du vrai compte");
        assertMoney("25.00", byId(merged.get("accounts"), second).get("balance"), "écritures de sa part");
        assertTrue(ordinary(byId(merged.get("accounts"), second)), "les comptes de la principale restent ordinaires");
    }

    /**
     * Chaque écriture reste comptée une fois, et une seule, dans les comptes ordinaires : deux comptes comptés dans le
     * même, mouvement de l'un à l'autre, remise de chèques sur un compte compté, références qui ne tiennent pas.
     */
    @Test
    void everyAmountIsCountedExactlyOnce() throws Exception {
        enable();
        JsonNode main = overview();
        long courant = accountId(main, "Compte courant");
        long caisse = accountId(main, "Caisse");
        long cheques = accountId(main, "Chèques à déposer");
        openExercise(day(400));
        // « Compté dans » ne se règle pas à la création d'un compte : le champ y est ignoré
        JsonNode created = ok(send(post(URL + "/accounts"), bureau(), Map.of("name", "Compte Gym", "kind", "BANK", "countedInId", courant)));
        long section = accountId(created, "Compte Gym");
        assertTrue(ordinary(byId(created.get("accounts"), section)), "ignoré à la création");
        assertNull(stored(section), "rien d'enregistré à la création");
        long tournoi = accountId(ok(send(post(URL + "/accounts"), bureau(), Map.of("name", "Compte Tournoi", "kind", "BANK"))), "Compte Tournoi");

        // Deux comptes comptés dans le même ; un mouvement de l'un à l'autre s'annule dans le compte qui les reçoit
        ok(send(put(URL + "/accounts/" + section), bureau(), Map.of("countedInId", courant)));
        ok(send(put(URL + "/accounts/" + tournoi), bureau(), Map.of("countedInId", courant)));
        add(entry("INCOME", day(390), section, "100.00", "Cotisations"));
        add(entry("INCOME", day(380), tournoi, "40.00", "Inscriptions"));
        add(entry("TRANSFER", day(370), section, "25.00", "Avance au tournoi", "toAccountId", tournoi));
        JsonNode o = overview();
        assertFigures(byId(o.get("accounts"), courant), "0.00", "140.00", "0.00", "0.00", "140.00");
        assertFigures(byId(o.get("accounts"), section), "0.00", "100.00", "0.00", "-25.00", "75.00");
        assertFigures(byId(o.get("accounts"), tournoi), "0.00", "40.00", "0.00", "25.00", "65.00");
        assertTotal("140.00", o, "deux comptes comptés dans le compte courant");

        // Remise de chèques sur un compte compté : l'argent passe des chèques à déposer au compte qui le reçoit
        long cheque = add(entry("INCOME", day(360), cheques, "60.00", "Cotisation", "paymentMode", "CHEQUE"));
        assertTotal("200.00", overview(), "avant la remise : 140,00 et un chèque de 60,00 à déposer");
        ok(send(post(URL + "/deposits"), bureau(), Map.of("date", day(350), "toAccountId", section, "chequeIds", List.of(cheque))));
        o = overview();
        assertMoney("0.00", byId(o.get("accounts"), cheques).get("balance"), "chèques à déposer, après la remise");
        assertFigures(byId(o.get("accounts"), section), "0.00", "100.00", "0.00", "35.00", "135.00");
        assertFigures(byId(o.get("accounts"), courant), "0.00", "140.00", "0.00", "60.00", "200.00");
        assertTotal("200.00", o, "la remise ne change pas le total");

        // Chaîne (écrite en base : la saisie la refuse) — le compte qui en reçoit d'autres reste ordinaire, rien ne sort du total
        jdbc.update("UPDATE accounting_accounts SET counted_in_id = ? WHERE id = ?", caisse, courant);
        o = overview();
        assertTrue(ordinary(byId(o.get("accounts"), courant)), "chaîne : le compte qui en reçoit d'autres n'est pas compté ailleurs");
        assertEquals(courant, byId(o.get("accounts"), section).get("countedInId").asLong());
        assertMoney("200.00", byId(o.get("accounts"), courant).get("balance"), "chaîne : compte courant");
        assertMoney("0.00", byId(o.get("accounts"), caisse).get("balance"), "chaîne : la caisse ne reçoit rien");
        assertTotal("200.00", o, "chaîne");
        // Compte des chèques (écrit en base) : il ne reçoit aucun compte — chacun redevient ordinaire, avec ses écritures
        jdbc.update("UPDATE accounting_accounts SET counted_in_id = NULL, kind = 'CHEQUES' WHERE id = ?", courant);
        o = overview();
        assertTrue(ordinary(byId(o.get("accounts"), section)) && ordinary(byId(o.get("accounts"), tournoi)), "compte des chèques : il ne reçoit aucun compte");
        assertMoney("135.00", byId(o.get("accounts"), section).get("balance"), "compte des chèques : compte de la section");
        assertMoney("65.00", byId(o.get("accounts"), tournoi).get("balance"), "compte des chèques : compte du tournoi");
        assertMoney("0.00", byId(o.get("accounts"), courant).get("balance"), "compte des chèques : ses seules écritures");
        assertTotal("200.00", o, "compte des chèques");
    }

    /**
     * Une référence qui ne tient pas (ignorée à la lecture : annulation forcée par un administrateur, fichier retouché,
     * version précédente) ne prend jamais effet plus tard, sans que personne l'ait demandé : toute écriture sur les
     * comptes l'efface d'abord. Et le réglage se pose aussi peu qu'il se retire une fois un exercice clos.
     */
    @Test
    void aReferenceThatDoesNotHoldNeverTakesEffectLater() throws Exception {
        enable();
        JsonNode main = overview();
        long courant = accountId(main, "Compte courant");
        long caisse = accountId(main, "Caisse");
        long livret = accountId(main, "Livret A");
        long first = openExercise(day(400));
        long section = accountId(ok(send(post(URL + "/accounts"), bureau(), Map.of("name", "Compte Gym", "kind", "BANK"))), "Compte Gym");
        add(entry("INCOME", day(390), section, "30.00", "Cotisations"));
        ok(send(put(URL + "/accounts/" + section), bureau(), Map.of("countedInId", courant)));

        // Chaîne défaite : le compte qui recevait ne devient pas, de lui-même, « compté » dans celui que la base lui désignait
        jdbc.update("UPDATE accounting_accounts SET counted_in_id = ? WHERE id = ?", caisse, courant);
        JsonNode freed = ok(send(put(URL + "/accounts/" + section), bureau(), Map.of("countedInId", 0)));
        assertTrue(ordinary(byId(freed.get("accounts"), courant)), "le compte courant reste ordinaire : " + byId(freed.get("accounts"), courant));
        assertNull(stored(courant), "référence sans effet effacée");
        assertMoney("0.00", byId(freed.get("accounts"), caisse).get("balance"), "la caisse ne reçoit rien");

        // Compte des chèques qui change de type : la référence qu'il portait, sans effet, n'en prend pas
        long remises = accountId(ok(send(post(URL + "/accounts"), bureau(), Map.of("name", "Remises", "kind", "CHEQUES"))), "Remises");
        jdbc.update("UPDATE accounting_accounts SET counted_in_id = ? WHERE id = ?", courant, remises);
        JsonNode retyped = ok(send(put(URL + "/accounts/" + remises), bureau(), Map.of("kind", "BANK")));
        assertTrue(ordinary(byId(retyped.get("accounts"), remises)), "compte ordinaire après le changement de type");
        assertNull(stored(remises), "référence sans effet effacée");

        // Compte créé : aucune référence restée en base ne le désignera (numéro d'un compte disparu repris après un import)
        jdbc.update("UPDATE accounting_accounts SET counted_in_id = 999999 WHERE id = ?", section);
        ok(send(post(URL + "/accounts"), bureau(), Map.of("name", "Compte Tournoi", "kind", "BANK")));
        assertNull(stored(section), "référence vers un compte disparu effacée à la création d'un compte");

        // Compte que l'écran montre ordinaire : il se supprime, même si une référence sans effet le désigne encore
        jdbc.update("UPDATE accounting_accounts SET kind = 'CHEQUES', counted_in_id = ? WHERE id = ?", livret, remises);
        send(delete(URL + "/accounts/" + livret), bureau(), null).andExpect(status().isOk());
        assertNull(stored(remises), "référence sans effet effacée");

        // Exercice clos : le réglage ne se pose pas plus qu'il ne se retire ; une référence sans effet n'empêche rien
        closeExercise(first, day(300));
        refused(409, put(URL + "/accounts/" + section), bureau(), Map.of("countedInId", courant));
        jdbc.update("UPDATE accounting_accounts SET counted_in_id = 999999 WHERE id = ?", section);
        JsonNode renamed = ok(send(put(URL + "/accounts/" + section), bureau(), Map.of("name", "Compte de la Gym", "countedInId", 0)));
        assertTrue(ordinary(byId(renamed.get("accounts"), section)), "renommé, toujours ordinaire");
        assertNull(stored(section), "référence sans effet effacée, exercice clos ou non");
        // Rouvert par un administrateur : le réglage se pose de nouveau
        ok(send(post(URL + "/exercises/" + first + "/reopen"), admin(), null));
        JsonNode linked = ok(send(put(URL + "/accounts/" + section), bureau(), Map.of("countedInId", courant)));
        assertMoney("30.00", byId(linked.get("accounts"), courant).get("balance"), "exercice rouvert : réglé");
    }

    /** Valeur enregistrée de « compté dans » pour ce compte (null : aucune). */
    private Long stored(long accountId) {
        return jdbc.queryForObject("SELECT counted_in_id FROM accounting_accounts WHERE id = ?", Long.class, accountId);
    }

    /** Total des comptes ordinaires d'un écran : ce que l'écran et les classeurs additionnent. */
    private static void assertTotal(String expected, JsonNode overview, String message) {
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode account : overview.get("accounts")) {
            if (ordinary(account)) {
                sum = sum.add(account.get("balance").decimalValue());
            }
        }
        assertEquals(0, new BigDecimal(expected).compareTo(sum), message + " : total attendu " + expected + ", reçu " + sum);
    }

    /**
     * « Annuler » (par l'auteur) ne remet jamais un état que la saisie refuse. Les règles de « Compté dans » dépendent
     * des AUTRES comptes — que l'action annulée n'a pas touchés, et qui ont pu changer depuis.
     */
    @Test
    void undoNeverRestoresWhatTheScreenRefuses() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        openExercise(day(400));
        long section = accountId(ok(send(post(URL + "/accounts"), bureau(),
                Map.of("name", "Compte Gym", "kind", "BANK", "openingBalance", new BigDecimal("300.00")))), "Compte Gym");

        // a. Défaire la création d'un compte, c'est le supprimer : pas un compte qui en reçoit un autre (réglé par un autre)
        long second = accountId(ok(send(post(URL + "/accounts"), bureau(), Map.of("name", "Banque 2", "kind", "BANK"))), "Banque 2");
        long creation = lastChangeId();
        ok(send(put(URL + "/accounts/" + section), admin(), Map.of("countedInId", second)));
        assertEquals("compté dans : (vide) → « Banque 2 »", detail(change(EDITED)), "l'Historique nomme le réglage et le compte");
        notUndone(creation, "création d'un compte qui en reçoit un autre");
        assertFalse(lastOwn().path("label").asText().contains("Banque 2"), "« Annuler » ne propose pas cette création : " + lastOwn());
        ok(send(put(URL + "/accounts/" + section), admin(), Map.of("countedInId", 0)));

        // b. Un compte redevenu « Chèques à déposer » en recevrait un autre
        long remises = accountId(ok(send(post(URL + "/accounts"), bureau(), Map.of("name", "Remises", "kind", "CHEQUES"))), "Remises");
        ok(send(put(URL + "/accounts/" + remises), bureau(), Map.of("kind", "BANK")));
        long retyped = lastChangeId();
        ok(send(put(URL + "/accounts/" + section), admin(), Map.of("countedInId", remises)));
        notUndone(retyped, "type « Chèques à déposer » rendu à un compte qui en reçoit un autre");
        ok(send(put(URL + "/accounts/" + section), admin(), Map.of("countedInId", 0)));

        // c. Le réglage retiré ne revient pas si le compte qu'il désignait est, depuis, lui-même compté ailleurs…
        ok(send(put(URL + "/accounts/" + section), bureau(), Map.of("countedInId", second)));
        ok(send(put(URL + "/accounts/" + section), bureau(), Map.of("countedInId", 0)));
        long removal = lastChangeId();
        ok(send(put(URL + "/accounts/" + second), admin(), Map.of("countedInId", courant)));
        notUndone(removal, "réglage remis vers un compte lui-même compté (chaîne)");
        // … ni s'il n'existe plus
        ok(send(put(URL + "/accounts/" + second), admin(), Map.of("countedInId", 0)));
        send(delete(URL + "/accounts/" + second), admin(), null).andExpect(status().isOk());
        notUndone(removal, "réglage remis vers un compte supprimé");

        // d. Un compte supprimé alors qu'il était compté ne revient pas si le compte qui le recevait est, depuis, compté ailleurs
        long tournoi = accountId(ok(send(post(URL + "/accounts"), bureau(), Map.of("name", "Compte Tournoi", "kind", "BANK"))), "Compte Tournoi");
        ok(send(put(URL + "/accounts/" + tournoi), bureau(), Map.of("countedInId", remises)));
        send(delete(URL + "/accounts/" + tournoi), bureau(), null).andExpect(status().isOk());
        long deletion = lastChangeId();
        ok(send(put(URL + "/accounts/" + remises), admin(), Map.of("countedInId", courant)));
        notUndone(deletion, "compte rétabli compté dans un compte lui-même compté");
        // Le compte qui le recevait redevenu ordinaire : la suppression se défait, le compte revient avec son réglage
        ok(send(put(URL + "/accounts/" + remises), admin(), Map.of("countedInId", 0)));
        undoOwn(deletion).andExpect(status().isOk());
        assertEquals(remises, byId(overview().get("accounts"), tournoi).get("countedInId").asLong(), "compte rétabli, toujours compté");
    }

    /** L'annulation de cette action par son auteur est refusée (409), et rien n'a changé. */
    private void notUndone(long changeId, String what) throws Exception {
        String before = accountingState();
        undoOwn(changeId).andExpect(result -> assertEquals(409, result.getResponse().getStatus(), what));
        assertEquals(before, accountingState(), what + " : un refus ne change rien");
    }

    /** Ce que l'Historique dit d'une modification : le texte entre parenthèses de sa première ligne de détail. */
    private static String detail(JsonNode change) {
        String line = change.get("details").get(0).asText();
        return line.substring(line.indexOf('(') + 1, line.lastIndexOf(')'));
    }

    /** Le compte est un compte ordinaire : le champ est rendu, sans valeur. */
    private static boolean ordinary(JsonNode account) {
        return account.has("countedInId") && account.get("countedInId").isNull();
    }

    /** Début, recettes, dépenses, mouvements et fin d'un compte, dans l'exercice affiché. */
    private static void assertFigures(JsonNode account, String opening, String income, String expense, String transfers, String balance) {
        String name = account.get("name").asText();
        assertMoney(opening, account.get("opening"), name + ", début");
        assertMoney(income, account.get("income"), name + ", recettes");
        assertMoney(expense, account.get("expense"), name + ", dépenses");
        assertMoney(transfers, account.get("transfers"), name + ", mouvements");
        assertMoney(balance, account.get("balance"), name + ", fin");
    }

    /** La demande est refusée par ce code, et rien n'a changé dans la comptabilité. */
    private void refused(int expected, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
                         org.springframework.test.web.servlet.request.RequestPostProcessor who, Object body) throws Exception {
        String before = accountingState();
        assertEquals(expected, statusOf(request, who, body));
        assertEquals(before, accountingState(), "un refus ne change rien");
    }

    private static void assertAmounts(Row row, int from, double... expected) {
        for (int i = 0; i < expected.length; i++) {
            Cell cell = row.getCell(from + i);
            assertTrue(cell != null && cell.getCellType() == CellType.NUMERIC, "montant attendu, ligne " + (row.getRowNum() + 1) + ", colonne " + (from + i + 1));
            assertEquals(expected[i], cell.getNumericCellValue(), 0.001, "ligne " + (row.getRowNum() + 1) + ", colonne " + (from + i + 1));
        }
    }

    /** Ligne d'une feuille du classeur complet : comptabilité, exercice, puis ce titre (null : la première de l'exercice). */
    private static Row line(Sheet sheet, String book, String exercise, String title) {
        for (Row row : sheet) {
            List<String> texts = new ArrayList<>();
            for (int c = 0; c < Math.max(3, row.getLastCellNum()); c++) {
                Cell cell = row.getCell(c);
                texts.add(cell != null && cell.getCellType() == CellType.STRING ? cell.getStringCellValue() : "");
            }
            if (book.equals(texts.get(0)) && exercise.equals(texts.get(1)) && (title == null || title.equals(texts.get(2)))) {
                return row;
            }
        }
        throw new AssertionError("ligne « " + book + " / " + exercise + " / " + title + " » absente de la feuille « " + sheet.getSheetName() + " »");
    }
}
