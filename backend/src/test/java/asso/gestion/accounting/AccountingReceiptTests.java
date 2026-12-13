package asso.gestion.accounting;

import asso.gestion.attachment.SampleFiles;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Justificatifs d'une écriture (photo d'un ticket, facture en PDF, document), sur un stockage en mémoire, et export Excel d'un
 * exercice (feuilles « Bilan » et « Journal »).
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(InMemoryReceiptStore.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountingReceiptTests extends AccountingTestSupport {

    private static final int[] JPEG = {0xFF, 0xD8, 0xFF, 0xE0};
    private static final int[] PNG = {0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
    private static final int[] WEBP = {'R', 'I', 'F', 'F', 1, 2, 3, 4, 'W', 'E', 'B', 'P'};
    private static final int[] PDF = {'%', 'P', 'D', 'F', '-', '1', '.', '7', '\n'};

    @Autowired private InMemoryReceiptStore store;
    @Autowired private SharePointReceiptStore sharePoint;

    /** Fichier de cette taille, qui commence par ces octets. */
    private static byte[] file(int length, int... head) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (i < head.length ? head[i] : i * 7);
        }
        return bytes;
    }

    private ResultActions upload(long entryId, RequestPostProcessor who, String name, String type, byte[] bytes) throws Exception {
        return mvc.perform(multipart(URL + "/entries/" + entryId + "/attachments").file(new MockMultipartFile("file", name, type, bytes))
                .with(who).with(SecurityMockMvcRequestPostProcessors.csrf()));
    }

    private int attachmentRows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM accounting_attachments", Integer.class);
    }

    @Test
    void envoisSimultanesSurUneEcriturePresquePleine() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        openExercise(day(400));
        long expense = add(entry("EXPENSE", day(300), courant, "84.30", "Lots du loto"));
        for (int i = 0; i < 4; i++) {
            ok(upload(expense, bureau(), "ticket.jpg", "image/jpeg", file(100, JPEG)));
        }
        // Quatre envois simultanés pour la dernière place : chacun attend les autres au moment du dépôt
        CountDownLatch arrived = new CountDownLatch(4);
        store.beforePut(() -> {
            arrived.countDown();
            try {
                arrived.await(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Integer> statuses = new ArrayList<>();
        try {
            List<Future<Integer>> sent = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                sent.add(pool.submit(() -> upload(expense, bureau(), "ticket.jpg", "image/jpeg", file(100, JPEG))
                        .andReturn().getResponse().getStatus()));
            }
            for (Future<Integer> response : sent) {
                statuses.add(response.get(30, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
            store.beforePut(null);
        }
        assertEquals(List.of(200, 400, 400, 400), statuses.stream().sorted().toList());
        assertEquals(5, attachmentRows());
        // Les envois refusés après le dépôt ne laissent aucun fichier sans ligne dans l'index
        assertEquals(attachmentRows(), store.items().size(), "fichiers déposés sans ligne dans l'index");
    }

    @Test
    void receipts() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        long first = openExercise(day(400));
        long expense = add(entry("EXPENSE", day(300), courant, "84.30", "Lots du loto"));
        assertTrue(overview().get("receipts").asBoolean(), "les justificatifs peuvent être déposés");

        // Photo du ticket : rangée dans le dossier de l'exercice, nommée d'après l'écriture ; son type est lu dans son contenu
        byte[] ticket = file(2048, JPEG);
        JsonNode added = ok(upload(expense, bureau(), "IMG 0001.PNG", "image/png", ticket));
        JsonNode receipt = byId(added.get("entries"), expense).get("attachments").get(0);
        long receiptId = receipt.get("id").asLong();
        assertEquals(day(300) + "_e" + expense + "_1.jpg", receipt.get("name").asText());
        assertEquals("image/jpeg", receipt.get("contentType").asText());
        assertEquals(2048, receipt.get("size").asLong());
        InMemoryReceiptStore.Entry stored = store.items().get(0);
        assertEquals(List.of("Exercice du " + day(400)), stored.folders());
        assertEquals("image/jpeg", stored.contentType());
        assertArrayEquals(ticket, stored.bytes());

        // Lecture par le bureau seulement : type choisi par le serveur, téléchargement, rien gardé par le navigateur
        String read = URL + "/attachments/" + receiptId + "/content";
        mvc.perform(get(read).with(bureau())).andExpect(status().isOk()).andExpect(content().bytes(ticket))
                .andExpect(header().string("Content-Type", "image/jpeg"))
                .andExpect(header().string("Content-Disposition", containsString("attachment")))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
        mvc.perform(get(read).with(membre())).andExpect(status().isForbidden());
        mvc.perform(get(read)).andExpect(status().isUnauthorized());
        mvc.perform(get(URL + "/attachments/999999/content").with(bureau())).andExpect(status().isNotFound());
        upload(expense, membre(), "ticket.jpg", "image/jpeg", ticket).andExpect(status().isForbidden());
        upload(999999, bureau(), "ticket.jpg", "image/jpeg", ticket).andExpect(status().isNotFound());

        // Facture en PDF, images PNG et WebP
        JsonNode more = null;
        for (int[] head : List.of(PDF, PNG, WEBP)) {
            more = ok(upload(expense, bureau(), "document", "application/octet-stream", file(300, head)));
        }
        List<String> names = new ArrayList<>();
        List<String> types = new ArrayList<>();
        byId(more.get("entries"), expense).get("attachments").forEach(a -> {
            names.add(a.get("name").asText().substring(a.get("name").asText().lastIndexOf('_')));
            types.add(a.get("contentType").asText());
        });
        assertEquals(List.of("_1.jpg", "_2.pdf", "_3.png", "_4.webp"), names);
        assertEquals(List.of("image/jpeg", "application/pdf", "image/png", "image/webp"), types);

        // Refusés : type non accepté (le nom et le type annoncés ne comptent pas), fichier vide, plus de 10 Mo
        for (byte[] bad : List.of(SampleFiles.exe(), SampleFiles.fakeDocx(),
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".getBytes(StandardCharsets.UTF_8),
                "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8), new byte[0])) {
            upload(expense, bureau(), "ticket.jpg", "image/jpeg", bad).andExpect(status().isBadRequest());
        }
        upload(expense, bureau(), "gros.jpg", "image/jpeg", file(10 * 1024 * 1024 + 1, JPEG)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("10 Mo")));
        assertEquals(4, store.items().size());
        // Cinq justificatifs au plus par écriture
        upload(expense, bureau(), "ticket.jpg", "image/jpeg", file(10 * 1024 * 1024, JPEG)).andExpect(status().isOk());
        upload(expense, bureau(), "ticket.jpg", "image/jpeg", ticket).andExpect(status().isBadRequest());
        assertEquals(5, attachmentRows());

        // Retrait : la ligne disparaît, le fichier reste dans le dossier (une annulation peut rétablir la ligne)
        JsonNode removed = ok(send(delete(URL + "/attachments/" + receiptId).param("exerciseId", String.valueOf(first)), bureau(), null));
        assertEquals(4, byId(removed.get("entries"), expense).get("attachments").size());
        mvc.perform(get(read).with(bureau())).andExpect(status().isNotFound());
        assertEquals(5, store.items().size());
        send(delete(URL + "/attachments/" + receiptId), bureau(), null).andExpect(status().isNotFound());
        long kept = byId(removed.get("entries"), expense).get("attachments").get(0).get("id").asLong();
        send(delete(URL + "/attachments/" + kept), membre(), null).andExpect(status().isForbidden());
        // Le numéro libéré est repris : le dossier numérote le nom déjà pris
        JsonNode again = ok(upload(expense, bureau(), "ticket.jpg", "image/jpeg", ticket));
        assertEquals(day(300) + "_e" + expense + "_5 1.jpg", byId(again.get("entries"), expense).get("attachments").get(4).get("name").asText());

        // Panne du dossier : jamais un 403 (les refus répétés alertent les administrateurs), et rien n'est enregistré
        long other = add(entry("EXPENSE", day(290), courant, "12.00", "Timbres"));
        store.failNext(ReceiptStoreException.Reason.UNAVAILABLE);
        upload(other, bureau(), "ticket.jpg", "image/jpeg", ticket).andExpect(status().isBadGateway()).andExpect(jsonPath("$.message").isNotEmpty());
        assertEquals(5, attachmentRows());
        String keptRead = URL + "/attachments/" + kept + "/content";
        store.failNext(ReceiptStoreException.Reason.UNAVAILABLE);
        mvc.perform(get(keptRead).with(bureau())).andExpect(status().isBadGateway());
        store.failNext(ReceiptStoreException.Reason.NOT_FOUND);
        mvc.perform(get(keptRead).with(bureau())).andExpect(status().isNotFound());
        mvc.perform(get(keptRead).with(bureau())).andExpect(status().isOk());

        // Exercice clos : ni dépôt ni retrait ; la lecture reste permise
        closeExercise(first, day(100));
        upload(other, bureau(), "ticket.jpg", "image/jpeg", ticket).andExpect(status().isConflict());
        send(delete(URL + "/attachments/" + kept), bureau(), null).andExpect(status().isConflict());
        mvc.perform(get(keptRead).with(bureau())).andExpect(status().isOk());
        assertEquals(5, attachmentRows());

        // Sans SharePoint : pas de justificatifs (le dépôt réel, sans site configuré, se dit indisponible)
        openExercise(null);
        long recent = add(entry("EXPENSE", day(50), courant, "5.00", "Photocopies"));
        store.setEnabled(false);
        assertFalse(overview().get("receipts").asBoolean());
        upload(recent, bureau(), "ticket.jpg", "image/jpeg", ticket).andExpect(status().isConflict());
        store.setEnabled(true);
        assertFalse(sharePoint.enabled());
        assertEquals(ReceiptStoreException.Reason.DISABLED, assertThrows(ReceiptStoreException.class,
                () -> sharePoint.put(List.of("Exercice"), "ticket.jpg", "image/jpeg", ticket)).getReason());
        assertEquals(ReceiptStoreException.Reason.DISABLED, assertThrows(ReceiptStoreException.class,
                () -> sharePoint.content("abc", new ByteArrayOutputStream())).getReason());

        // Supprimer l'écriture retire ses justificatifs de l'index ; les fichiers restent
        upload(recent, bureau(), "ticket.jpg", "image/jpeg", ticket).andExpect(status().isOk());
        assertEquals(6, attachmentRows());
        int files = store.items().size();
        send(delete(URL + "/entries/" + recent), bureau(), null).andExpect(status().isOk());
        assertEquals(5, attachmentRows());
        assertEquals(files, store.items().size());

        // Comptabilité refermée au bureau : tout lui est refusé ; un administrateur lit et dépose encore
        close();
        mvc.perform(get(keptRead).with(bureau())).andExpect(status().isForbidden());
        upload(other, bureau(), "ticket.jpg", "image/jpeg", ticket).andExpect(status().isForbidden());
        mvc.perform(get(keptRead).with(admin())).andExpect(status().isOk());
        send(post(URL + "/entries"), admin(), entry("EXPENSE", day(40), courant, "7.00", "Enveloppes")).andExpect(status().isOk());
        upload(lastEntry(), admin(), "ticket.jpg", "image/jpeg", ticket).andExpect(status().isOk());
        assertEquals(6, attachmentRows());

        // Documents : devis en Word, tableau OpenDocument, texte — reconnus par leur contenu, toujours en téléchargement
        long devisEntry = lastEntry();
        for (byte[] document : List.of(SampleFiles.docx(), SampleFiles.ods(), SampleFiles.txt())) {
            upload(devisEntry, admin(), "devis", "application/octet-stream", document).andExpect(status().isOk());
        }
        List<String> documentTypes = jdbc.queryForList("SELECT content_type FROM accounting_attachments WHERE entry_id = ? ORDER BY id",
                String.class, devisEntry);
        assertEquals(List.of("image/jpeg", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "application/vnd.oasis.opendocument.spreadsheet", "text/plain"), documentTypes);
        long docx = jdbc.queryForObject("SELECT MIN(id) FROM accounting_attachments WHERE entry_id = ? AND file_name LIKE '%.docx'",
                Long.class, devisEntry);
        mvc.perform(get(URL + "/attachments/" + docx + "/content").with(admin())).andExpect(status().isOk())
                .andExpect(content().bytes(SampleFiles.docx()))
                .andExpect(header().string("Content-Type", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                .andExpect(header().string("Content-Disposition", containsString("attachment")))
                .andExpect(header().string("Content-Disposition", containsString(".docx")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
    }

    @Test
    void excelExport() throws Exception {
        enable();
        JsonNode start = overview();
        long courant = accountId(start, "Compte courant");
        long caisse = accountId(start, "Caisse");
        send(put(URL + "/accounts/" + courant), bureau(), Map.of("openingBalance", new BigDecimal("1000.00"))).andExpect(status().isOk());
        long loto = event(currentSeason(), "Loto de test");
        long first = openExercise(day(400));
        add(entry("INCOME", day(390), courant, "200.00", "Subvention de la mairie", "categoryId", categoryId(start, "Subventions"),
                "paymentMode", "VIREMENT", "party", "Mairie", "reference", "VIR-12"));
        // Un libellé qui ressemble à une formule ne doit jamais en devenir une dans le classeur
        add(entry("EXPENSE", day(380), caisse, "84.30", "=1+1", "categoryId", categoryId(start, "Achats"), "eventId", loto,
                "paymentMode", "ESPECES"));
        add(entry("EXPENSE", day(370), courant, "300.00", "Salaire du professeur", "gym", true));
        add(entry("TRANSFER", day(360), courant, "30.00", "Retrait d'espèces", "toAccountId", caisse));
        closeExercise(first, day(100));

        String url = URL + "/export";
        mvc.perform(get(url).param("exerciseId", String.valueOf(first)).with(bureau())).andExpect(status().isMethodNotAllowed());
        mvc.perform(post(url).with(membre()).with(SecurityMockMvcRequestPostProcessors.csrf())).andExpect(status().isForbidden());
        mvc.perform(post(url).with(SecurityMockMvcRequestPostProcessors.csrf())).andExpect(status().isUnauthorized());
        mvc.perform(post(url).param("exerciseId", "999999").with(bureau()).with(SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(status().isNotFound());
        byte[] xlsx = mvc.perform(post(url).param("exerciseId", String.valueOf(first)).with(bureau()).with(SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andExpect(header().string("Content-Disposition", containsString("comptabilite-")))
                .andExpect(header().string("Content-Disposition", containsString(".xlsx")))
                .andReturn().getResponse().getContentAsByteArray();
        DateTimeFormatter french = DateTimeFormatter.ofPattern("dd/MM/yyyy");
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            assertEquals("Bilan", workbook.getSheetName(0));
            assertEquals("Journal", workbook.getSheetName(1));
            // Journal : une ligne par écriture, dans l'ordre des dates
            Sheet journal = workbook.getSheet("Journal");
            assertEquals(4, journal.getLastRowNum());
            List<String> headers = new ArrayList<>();
            journal.getRow(0).forEach(cell -> headers.add(cell.getStringCellValue()));
            assertEquals(List.of("Date", "Type", "Libellé", "Tiers", "Nature", "Pour", "Mode", "Référence", "Compte", "Vers le compte",
                    "Recette", "Dépense", "Mouvement", "Pointé", "Justificatifs", "État", "Dépense non comptée"), headers);
            Row grant = journal.getRow(1);
            assertEquals(today().minusDays(390).format(french), grant.getCell(0).getStringCellValue());
            assertEquals("Recette", grant.getCell(1).getStringCellValue());
            assertEquals("Subvention de la mairie", grant.getCell(2).getStringCellValue());
            assertEquals("Mairie", grant.getCell(3).getStringCellValue());
            assertEquals("Subventions", grant.getCell(4).getStringCellValue());
            assertEquals("Virement", grant.getCell(6).getStringCellValue());
            assertEquals("VIR-12", grant.getCell(7).getStringCellValue());
            assertEquals("Compte courant", grant.getCell(8).getStringCellValue());
            assertEquals(200.0, grant.getCell(10).getNumericCellValue(), 0.001);
            Row prizes = journal.getRow(2);
            assertEquals("'=1+1", prizes.getCell(2).getStringCellValue(), "jamais une formule");
            assertEquals("Loto de test", prizes.getCell(5).getStringCellValue());
            assertEquals(84.3, prizes.getCell(11).getNumericCellValue(), 0.001);
            assertEquals("Section Gym", journal.getRow(3).getCell(5).getStringCellValue());
            Row cash = journal.getRow(4);
            assertEquals("Mouvement", cash.getCell(1).getStringCellValue());
            assertEquals("Caisse", cash.getCell(9).getStringCellValue());
            assertEquals(30.0, cash.getCell(12).getNumericCellValue(), 0.001);

            // Bilan : soldes par compte, résultat, rattachements, natures
            Sheet summary = workbook.getSheet("Bilan");
            assertEquals("Exercice", summary.getRow(0).getCell(0).getStringCellValue());
            assertTrue(summary.getRow(1).getCell(1).getStringCellValue().contains(today().minusDays(400).format(french)));
            assertTrue(summary.getRow(2).getCell(1).getStringCellValue().startsWith("Clos"));
            assertRow(summary, "Compte courant", 1000.0, 200.0, 300.0, -30.0, 870.0);
            assertRow(summary, "Caisse", 0.0, 0.0, 84.3, 30.0, -54.3);
            assertRow(summary, "Total des comptes", 1000.0, 200.0, 384.3, 0.0, 815.7);
            assertRow(summary, "Résultat de l'exercice", 200.0, 384.3, -184.3);
            assertRow(summary, "Fonctionnement général", 200.0, 0.0, 200.0);
            assertRow(summary, "Section Gym", 0.0, 300.0, -300.0);
            assertRow(summary, "Loto de test", 0.0, 84.3, -84.3);
            assertRow(summary, "Subventions", 200.0, 0.0);
            assertRow(summary, "Achats", 0.0, 84.3);
            assertRow(summary, "Sans nature", 0.0, 300.0);
        }

        // Application en lecture seule : le classeur se demande par POST sans rien modifier, il reste donc permis au bureau
        // (le bilan se présente à l'assemblée générale) ; une écriture, elle, est toujours refusée
        settings(Map.of("readOnlyMode", true));
        mvc.perform(post(url).param("exerciseId", String.valueOf(first)).with(bureau()).with(SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(status().isOk());
        send(post(URL + "/categories"), bureau(), Map.of("name", "En lecture seule")).andExpect(status().isForbidden());
        settings(Map.of("readOnlyMode", false));
    }

    /** Ligne de la feuille dont la première cellule porte ce texte : ses cellules suivantes valent ces nombres. */
    private static void assertRow(Sheet sheet, String first, double... values) {
        for (Row row : sheet) {
            if (row.getCell(0) != null && first.equals(row.getCell(0).toString())) {
                for (int i = 0; i < values.length; i++) {
                    assertEquals(values[i], row.getCell(i + 1).getNumericCellValue(), 0.001, first + ", colonne " + (i + 1));
                }
                return;
            }
        }
        throw new AssertionError("ligne « " + first + " » absente de la feuille " + sheet.getSheetName());
    }
}
