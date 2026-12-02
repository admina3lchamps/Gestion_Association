package asso.gestion.accounting;

import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Modes de paiement ajoutés par le trésorier ({@code /api/accounting/payment-modes} : chèque vacances, coupon sport…),
 * communs à toutes les comptabilités, à côté des six modes d'origine.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(InMemoryReceiptStore.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountingModesTests extends AccountingTestSupport {

    private static final List<String> ORIGINAL = List.of("CHEQUE", "ESPECES", "VIREMENT", "CARTE", "PRELEVEMENT", "AUTRE");

    @Test
    void customPaymentModes() throws Exception {
        enable();
        JsonNode start = overview();
        long courant = accountId(start, "Compte courant");
        assertEquals(ORIGINAL, codes(start));
        assertEquals(List.of("Chèque", "Espèces", "Virement", "Carte", "Prélèvement", "Autre"), names(start.get("paymentModes")));
        start.get("paymentModes").forEach(mode -> assertFalse(mode.get("custom").asBoolean(), mode.toString()));
        long exercise = openExercise(day(400));

        // Ajout : nom nettoyé, placé avant « Autre », sans écriture
        JsonNode added = ok(send(post(URL + "/payment-modes"), bureau(), Map.of("name", "  Chèque vacances ")));
        JsonNode mode = byName(added.get("paymentModes"), "Chèque vacances");
        String code = mode.get("code").asText();
        long id = Long.parseLong(code.substring(1));
        assertTrue(code.matches("M\\d+"), code);
        assertTrue(mode.get("custom").asBoolean());
        assertEquals(0, mode.get("entryCount").asInt());
        assertEquals(List.of("CHEQUE", "ESPECES", "VIREMENT", "CARTE", "PRELEVEMENT", code, "AUTRE"), codes(added));
        assertEquals("Comptabilité : ajout du mode de paiement « Chèque vacances »", history().get(0));
        long creation = lastChangeId();
        // Refus : nom d'un mode d'origine ou d'un mode ajouté (sans tenir compte de la casse), vide, trop long
        for (String name : List.of("chèque", "CHÈQUE VACANCES", " ", "x".repeat(41))) {
            send(post(URL + "/payment-modes"), bureau(), Map.of("name", name)).andExpect(status().isBadRequest());
        }
        send(post(URL + "/payment-modes"), membre(), Map.of("name", "Coupon sport")).andExpect(status().isForbidden());
        mvc.perform(post(URL + "/payment-modes").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Coupon sport\"}"))
                .andExpect(status().isUnauthorized());
        assertEquals(1, count("accounting_payment_modes"));

        // Une écriture le porte, par son code ; il vaut dans toutes les comptabilités
        long stage = add(entry("INCOME", day(300), courant, "60.00", "Stage", "paymentMode", code));
        JsonNode o = overview();
        assertEquals(code, byId(o.get("entries"), stage).get("paymentMode").asText());
        assertEquals(1, byName(o.get("paymentModes"), "Chèque vacances").get("entryCount").asInt());
        long kermesse = createBook("Kermesse");
        long kCourant = accountId(defaultsIn(kermesse), "Compte courant");
        openExerciseIn(kermesse, day(100));
        assertEquals(codes(o), codes(overviewOf(kermesse)), "la même liste dans une comptabilité à part");
        long ticket = addIn(kermesse, entry("INCOME", day(50), kCourant, "12.00", "Entrée", "paymentMode", code));
        assertEquals(2, byName(overview().get("paymentModes"), "Chèque vacances").get("entryCount").asInt(), "toutes comptabilités confondues");
        for (String unknown : List.of("M999999", "X", "M", "m" + id, "M" + id + "x")) {
            send(post(URL + "/entries"), bureau(), entry("INCOME", day(290), courant, "5.00", "Mode inconnu", "paymentMode", unknown))
                    .andExpect(status().isBadRequest());
        }
        // L'ajout d'un mode porté par une écriture ne se défait plus par « Annuler » : il resterait un code sans nom
        undoOwn(creation).andExpect(status().isConflict());
        assertNotEquals(creation, lastOwn().get("id").asLong());

        // Classeur : le nom du mode, pas son code
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(excel(post(URL + "/export"))))) {
            Sheet journal = workbook.getSheet("Journal");
            assertEquals("Mode", journal.getRow(0).getCell(6).getStringCellValue());
            assertEquals("Chèque vacances", journal.getRow(1).getCell(6).getStringCellValue());
        }

        // Renommage : les écritures gardent leur code
        JsonNode renamed = ok(send(put(URL + "/payment-modes/" + id), bureau(), Map.of("name", "Chèques-vacances (papier)")));
        assertEquals(code, byName(renamed.get("paymentModes"), "Chèques-vacances (papier)").get("code").asText());
        assertEquals("Comptabilité : mode de paiement « Chèque vacances » renommé en « Chèques-vacances (papier) »", history().get(0));
        assertEquals(code, byId(overview().get("entries"), stage).get("paymentMode").asText());
        send(put(URL + "/payment-modes/" + id), bureau(), Map.of("name", "Espèces")).andExpect(status().isBadRequest());
        send(put(URL + "/payment-modes/999999"), bureau(), Map.of("name", "Inconnu")).andExpect(status().isNotFound());
        send(delete(URL + "/payment-modes/999999"), bureau(), null).andExpect(status().isNotFound());

        // Sauvegarde : la table y est, et revient à l'import
        ObjectNode file = backup();
        assertEquals("Chèques-vacances (papier)", byId(file.get("tables").get("accounting_payment_modes"), id).get("name").asText());

        // Suppression : jamais un mode porté par une écriture, même d'un exercice clos
        String refusal = send(delete(URL + "/payment-modes/" + id), bureau(), null).andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(refusal.contains("2 écritures"), refusal);
        send(in(delete(URL + "/entries/" + ticket), kermesse), bureau(), null).andExpect(status().isOk());
        long ticketDeletion = lastChangeId();
        closeExercise(exercise, day(200));
        refusal = send(delete(URL + "/payment-modes/" + id), bureau(), null).andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(refusal.contains("1 écriture"), refusal);
        // L'écriture change de mode : le mode se supprime, la liste retrouve ses six modes
        ok(send(post(URL + "/exercises/" + exercise + "/reopen"), admin(), null));
        ok(send(put(URL + "/entries/" + stage), bureau(), entry("INCOME", day(300), courant, "60.00", "Stage", "paymentMode", "VIREMENT")));
        JsonNode left = ok(send(delete(URL + "/payment-modes/" + id), bureau(), null));
        assertEquals(ORIGINAL, codes(left));
        assertEquals("Comptabilité : suppression du mode de paiement « Chèques-vacances (papier) »", history().get(0));
        long deletion = lastChangeId();
        // L'écriture supprimée qui le portait ne se rétablit plus par « Annuler » : son mode n'existe plus
        String gone = undoOwn(ticketDeletion).andExpect(status().isConflict()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(gone.contains("n'existe plus"), gone);
        // La suppression du mode, elle, se défait : il revient avec son code
        undoOwn(deletion).andExpect(status().isOk());
        assertEquals(code, byName(overview().get("paymentModes"), "Chèques-vacances (papier)").get("code").asText());
        undoOwn(ticketDeletion).andExpect(status().isOk());
        assertEquals(1, overviewOf(kermesse).get("entries").size());

        // Import : la liste du fichier ; un fichier d'avant les modes ajoutés s'importe (les six modes d'origine)
        ok(send(put(URL + "/payment-modes/" + id), bureau(), Map.of("name", "Renommé depuis")));
        restore(file);
        assertEquals("Chèques-vacances (papier)", byId(backup().get("tables").get("accounting_payment_modes"), id).get("name").asText());
        assertEquals(code, byId(overview().get("entries"), stage).get("paymentMode").asText(), "l'écriture du fichier porte son mode");
        ObjectNode old = backup();
        ((ObjectNode) old.get("tables")).remove(List.of("accounting_scopes", "accounting_payment_modes"));
        old.get("tables").get("accounting_entries").forEach(entry -> {
            ((ObjectNode) entry).remove(List.of("scope_id", "pending"));
            ((ObjectNode) entry).put("payment_mode", "VIREMENT");
        });
        restore(old);
        assertEquals(ORIGINAL, codes(overview()));
        assertEquals(0, count("accounting_payment_modes"));

        // Trente modes ajoutés au plus
        for (int i = 1; i <= 30; i++) {
            send(post(URL + "/payment-modes"), bureau(), Map.of("name", "Coupon " + i)).andExpect(status().isOk());
        }
        send(post(URL + "/payment-modes"), bureau(), Map.of("name", "Coupon 31")).andExpect(status().isBadRequest());
        assertEquals(36, overview().get("paymentModes").size());
        assertEquals("AUTRE", overview().get("paymentModes").get(35).get("code").asText(), "« Autre » reste en dernier");
    }

    private static List<String> codes(JsonNode overview) {
        List<String> codes = new ArrayList<>();
        overview.get("paymentModes").forEach(mode -> codes.add(mode.get("code").asText()));
        return codes;
    }
}
