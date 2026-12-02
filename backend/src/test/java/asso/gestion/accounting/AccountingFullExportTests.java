package asso.gestion.accounting;

import asso.gestion.config.Organization;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.formula.ConditionalFormattingEvaluator;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.ConditionalFormatting;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.FontScheme;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * « Tout exporter (Excel) » ({@code POST /api/accounting/export?all=true}) : un seul classeur pour toutes les
 * comptabilités et tous leurs exercices, qui se suffit à lui-même quand l'application ne répond pas — chaque écriture,
 * le solde de chaque compte, ce qui est en attente. Et la présentation commune aux deux classeurs.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(InMemoryReceiptStore.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountingFullExportTests extends AccountingTestSupport {

    private static final String HEADER_BLUE = "FF1F4E78";

    @Autowired private Organization organization;

    @Test
    void theFullWorkbookStandsOnItsOwn() throws Exception {
        enable();
        JsonNode start = overview();
        long courant = accountId(start, "Compte courant");
        long livret = accountId(start, "Livret A");
        long cheques = accountId(start, "Chèques à déposer");
        long achats = categoryId(start, "Achats");
        send(put(URL + "/accounts/" + courant), bureau(), Map.of("openingBalance", new BigDecimal("1000.00"))).andExpect(status().isOk());
        long first = openExercise(day(400));
        long danse = addScope("Danse");
        ok(send(put(URL + "/scopes/" + danse), bureau(), Map.of("tracked", true, "openingBalance", new BigDecimal("200.00"))));
        String vacances = byName(ok(send(post(URL + "/payment-modes"), bureau(), Map.of("name", "Chèque vacances"))).get("paymentModes"),
                "Chèque vacances").get("code").asText();
        // Premier exercice, clos ensuite
        add(entry("INCOME", day(390), courant, "500.00", "Subvention"));
        add(entry("EXPENSE", day(380), courant, "120.00", "=SOMME(A1)", "categoryId", achats));
        add(entry("TRANSFER", day(370), courant, "300.00", "Vers le livret", "toAccountId", livret));
        long cheque = add(entry("INCOME", day(360), cheques, "45.00", "Chèque d'un adhérent", "paymentMode", "CHEQUE"));
        send(post(URL + "/deposits"), bureau(), Map.of("date", day(350), "toAccountId", courant, "chequeIds", List.of(cheque))).andExpect(status().isOk());
        add(entry("INCOME", day(340), courant, "60.00", "Stage de danse", "scopeId", danse, "paymentMode", vacances));
        closeExercise(first, day(300));
        long second = openExercise(null);
        // Second exercice, en cours : chèque reçu pas encore remis, chèque émis pas encore débité, dépenses en attente
        add(entry("INCOME", day(200), cheques, "30.00", "Chèque non remis", "paymentMode", "CHEQUE", "party", "Mme Martin"));
        add(entry("EXPENSE", day(190), courant, "80.00", "Chèque émis", "paymentMode", "CHEQUE", "reference", "0001234"));
        add(entry("EXPENSE", day(180), courant, "150.00", "Devis du traiteur", "pending", "ATTENTE"));
        add(entry("EXPENSE", day(170), courant, "25.00", "Costumes", "scopeId", danse, "pending", "EN_COURS"));
        add(entry("EXPENSE", day(160), courant, "40.00", "Location de la salle", "scopeId", danse));
        // Comptabilité à part : un exercice clos, et une écriture qui attend l'ouverture du suivant
        long kermesse = createBook("Kermesse");
        long kCourant = accountId(defaultsIn(kermesse), "Compte courant");
        long kExercise = openExerciseIn(kermesse, day(100));
        addIn(kermesse, entry("INCOME", day(90), kCourant, "75.00", "Buvette"));
        addIn(kermesse, entry("EXPENSE", day(50), kCourant, "20.00", "Affiches"));
        ok(send(in(post(URL + "/exercises/" + kExercise + "/close"), kermesse), bureau(), Map.of("date", day(60))));
        // Comptabilité à part sans aucun exercice
        defaultsIn(createBook("Brocante"));
        String firstLabel = byId(overview().get("exercises"), first).get("label").asText();
        String secondLabel = byId(overview().get("exercises"), second).get("label").asText();
        String kermesseLabel = overviewOf(kermesse).get("exercise").get("label").asText();

        // Droits : ceux du classeur d'un exercice — bureau, comptabilité ouverte ; permis en lecture seule
        mvc.perform(post(URL + "/export").param("all", "true").with(membre()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(URL + "/export").param("all", "true").with(csrf())).andExpect(status().isUnauthorized());
        close();
        mvc.perform(post(URL + "/export").param("all", "true").with(bureau()).with(csrf())).andExpect(status().isForbidden());
        enable();
        settings(Map.of("readOnlyMode", true));
        MvcResult exported = mvc.perform(post(URL + "/export").param("all", "true").with(bureau()).with(csrf())).andExpect(status().isOk()).andReturn();
        settings(Map.of("readOnlyMode", false));
        assertEquals("attachment; filename=\"comptabilite-complete-" + today() + ".xlsx\"", exported.getResponse().getHeader("Content-Disposition"));
        assertEquals(AccountingExportService.CONTENT_TYPE, exported.getResponse().getContentType());

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(exported.getResponse().getContentAsByteArray()))) {
            List<String> sheets = new ArrayList<>();
            workbook.forEach(sheet -> sheets.add(sheet.getSheetName()));
            assertEquals(List.of("Synthèse", "Journal", "Comptes", "Rattachements", "Natures", "En attente"), sheets);

            // ----- Synthèse : une ligne par comptabilité et par exercice
            Sheet summary = workbook.getSheet("Synthèse");
            assertEquals("Comptabilité — copie complète", summary.getRow(0).getCell(0).getStringCellValue());
            assertEquals(organization.name(), summary.getRow(1).getCell(0).getStringCellValue());
            assertTrue(summary.getRow(2).getCell(0).getStringCellValue().startsWith("Exportée le " + french(today()) + " à "),
                    summary.getRow(2).getCell(0).getStringCellValue());
            assertEquals(List.of("Comptabilité", "Exercice", "Du", "Au", "État", "Recettes", "Dépenses", "Résultat", "Trésorerie au début",
                    "Trésorerie à la fin"), texts(summary.getRow(4)));
            Row one = summary.getRow(5);
            assertEquals(List.of("Principale", firstLabel), texts(one).subList(0, 2));
            assertEquals(today().minusDays(400), one.getCell(2).getLocalDateTimeCellValue().toLocalDate());
            assertEquals(today().minusDays(300), one.getCell(3).getLocalDateTimeCellValue().toLocalDate());
            assertEquals("Clos", one.getCell(4).getStringCellValue());
            assertAmounts(one, 5, 605.00, 120.00, 485.00, 1000.00, 1485.00);
            Row two = summary.getRow(6);
            assertEquals(List.of("Principale", secondLabel), texts(two).subList(0, 2));
            assertEquals("en cours", two.getCell(3).getStringCellValue());
            assertEquals("En cours", two.getCell(4).getStringCellValue());
            assertAmounts(two, 5, 30.00, 120.00, -90.00, 1485.00, 1395.00);
            Row three = summary.getRow(7);
            assertEquals(List.of("Kermesse", kermesseLabel), texts(three).subList(0, 2));
            assertAmounts(three, 5, 75.00, 0.00, 75.00, 0.00, 75.00);
            // Ce qui est daté après la clôture du dernier exercice attend le suivant : une période à part, pour que la
            // trésorerie « à ce jour » se lise sans l'application
            Row pending = summary.getRow(8);
            assertEquals(List.of("Kermesse", "en attente d'exercice"), texts(pending).subList(0, 2));
            assertEquals(today().minusDays(60), pending.getCell(2).getLocalDateTimeCellValue().toLocalDate());
            assertEquals("À ouvrir", pending.getCell(4).getStringCellValue());
            assertAmounts(pending, 5, 0.00, 20.00, -20.00, 75.00, 55.00);
            // Sans exercice : les comptes y sont, à leur solde de départ
            Row none = summary.getRow(9);
            assertEquals(List.of("Brocante", "aucun exercice"), texts(none).subList(0, 2));
            assertAmounts(none, 5, 0.00, 0.00, 0.00, 0.00, 0.00);
            assertTrue(summary.getRow(10) == null || texts(summary.getRow(10)).stream().allMatch(String::isEmpty), "une ligne vide sous le tableau");
            assertEquals("Dans ce classeur", summary.getRow(11).getCell(0).getStringCellValue());
            // Les mêmes chiffres que l'écran de chaque exercice
            for (Object[] line : new Object[][]{{one, overview(first)}, {two, overview(second)}, {three, overviewOf(kermesse)}}) {
                JsonNode screen = (JsonNode) line[1];
                JsonNode total = screen.get("summary").get("total");
                double opening = 0;
                double balance = 0;
                for (JsonNode account : screen.get("accounts")) {
                    opening += account.get("opening").asDouble();
                    balance += account.get("balance").asDouble();
                }
                assertAmounts((Row) line[0], 5, total.get("income").asDouble(), total.get("expense").asDouble(),
                        total.get("income").asDouble() - total.get("expense").asDouble(), opening, balance);
            }

            // ----- Journal : toutes les écritures, de toutes les comptabilités
            Sheet journal = workbook.getSheet("Journal");
            assertEquals(List.of("Comptabilité", "Exercice", "Date", "Type", "Libellé", "Tiers", "Nature", "Rattachement", "Mode", "Référence",
                    "Compte", "Vers le compte", "Recette", "Dépense", "Mouvement", "Dépense non comptée", "État", "Pointé", "Justificatifs"),
                    texts(journal.getRow(2)));
            assertEquals(entryCount(), journal.getLastRowNum() - 2, "une ligne par écriture enregistrée");
            assertEquals(13, entryCount());
            assertEquals(3, journal.getPaneInformation().getHorizontalSplitPosition(), "titre, totaux et en-têtes restent affichés");
            Row grant = journal.getRow(3);
            assertEquals(List.of("Principale", firstLabel), texts(grant).subList(0, 2));
            assertEquals(CellType.NUMERIC, grant.getCell(2).getCellType(), "une vraie date : elle se trie et se filtre");
            assertEquals(today().minusDays(390), grant.getCell(2).getLocalDateTimeCellValue().toLocalDate());
            assertEquals("Recette", grant.getCell(3).getStringCellValue());
            assertEquals("Subvention", grant.getCell(4).getStringCellValue());
            assertEquals(500.00, grant.getCell(12).getNumericCellValue(), 0.001);
            Row trap = journal.getRow(4);
            assertEquals(CellType.STRING, trap.getCell(4).getCellType());
            assertEquals("'=SOMME(A1)", trap.getCell(4).getStringCellValue(), "un libellé n'est jamais une formule");
            assertEquals("Achats", trap.getCell(6).getStringCellValue());
            assertEquals(120.00, trap.getCell(13).getNumericCellValue(), 0.001);
            Row move = journal.getRow(5);
            assertEquals(List.of("Mouvement", "Vers le livret"), texts(move).subList(3, 5));
            assertEquals(List.of("Compte courant", "Livret A"), texts(move).subList(10, 12));
            assertEquals(300.00, move.getCell(14).getNumericCellValue(), 0.001);
            Row course = rowOf(journal, 4, "Stage de danse");
            assertEquals(List.of("Danse", "Chèque vacances"), texts(course).subList(7, 9));
            Row quote = rowOf(journal, 4, "Devis du traiteur");
            assertEquals(secondLabel, quote.getCell(1).getStringCellValue());
            assertTrue(blank(quote.getCell(13)), "une dépense en attente n'est pas dans la colonne « Dépense »");
            assertEquals(150.00, quote.getCell(15).getNumericCellValue(), 0.001);
            assertEquals("En attente", quote.getCell(16).getStringCellValue());
            assertEquals("En cours", rowOf(journal, 4, "Costumes").getCell(16).getStringCellValue());
            assertEquals("0001234", rowOf(journal, 4, "Chèque émis").getCell(9).getStringCellValue());
            Row posters = rowOf(journal, 4, "Affiches");
            assertEquals(List.of("Kermesse", "en attente d'exercice"), texts(posters).subList(0, 2));
            assertEquals(journal.getLastRowNum(), posters.getRowNum(), "comptabilités dans l'ordre, puis dates croissantes");
            // Totaux, au-dessus des en-têtes : ils suivent les filtres, et portent déjà leur valeur
            Row totals = journal.getRow(1);
            assertEquals("Totaux des lignes affichées", totals.getCell(0).getStringCellValue());
            for (Object[] expected : new Object[][]{{12, "M", 710.00}, {13, "N", 260.00}, {14, "O", 345.00}, {15, "P", 175.00}}) {
                Cell cell = totals.getCell((int) expected[0]);
                assertEquals(CellType.FORMULA, cell.getCellType());
                assertEquals("SUBTOTAL(109," + expected[1] + "4:" + expected[1] + "1048576)", cell.getCellFormula());
                assertEquals((double) expected[2], cell.getNumericCellValue(), 0.001, "colonne " + expected[1]);
            }

            // Aucune écriture hors des périodes : recettes et dépenses de la Synthèse sont celles du Journal
            double incomes = 0;
            double expenses = 0;
            for (int r = 5; r <= 9; r++) {
                incomes += summary.getRow(r).getCell(5).getNumericCellValue();
                expenses += summary.getRow(r).getCell(6).getNumericCellValue();
            }
            assertEquals(710.00, incomes, 0.001, "recettes de la Synthèse");
            assertEquals(260.00, expenses, 0.001, "dépenses de la Synthèse");

            // ----- Comptes : chaque compte du début à la fin, le total, puis les soldes suivis
            Sheet accounts = workbook.getSheet("Comptes");
            assertEquals(List.of("Comptabilité", "Exercice", "Compte", "Type", "Début", "Recettes", "Dépenses", "Mouvements", "Fin"),
                    texts(accounts.getRow(0)));
            Row current = line(accounts, "Principale", firstLabel, "Compte courant");
            assertEquals("Compte bancaire", current.getCell(3).getStringCellValue());
            assertAmounts(current, 4, 1000.00, 560.00, 120.00, -255.00, 1185.00);
            assertAmounts(line(accounts, "Principale", firstLabel, "Total"), 4, 1000.00, 605.00, 120.00, 0.00, 1485.00);
            Row share = line(accounts, "Principale", firstLabel, "dont Danse");
            assertAmounts(share, 4, 200.00, 60.00, 0.00);
            assertTrue(blank(share.getCell(7)), "un solde suivi n'a pas de mouvements");
            assertEquals(260.00, share.getCell(8).getNumericCellValue(), 0.001);
            assertAmounts(line(accounts, "Principale", secondLabel, "Compte courant"), 4, 1185.00, 0.00, 120.00, 0.00, 1065.00);
            Row later = line(accounts, "Principale", secondLabel, "dont Danse");
            assertAmounts(later, 4, 260.00, 0.00, 40.00);
            assertEquals(220.00, later.getCell(8).getNumericCellValue(), 0.001, "la dépense en cours n'y compte pas");
            assertAmounts(line(accounts, "Kermesse", kermesseLabel, "Total"), 4, 0.00, 75.00, 0.00, 0.00, 75.00);
            assertAmounts(line(accounts, "Kermesse", "en attente d'exercice", "Compte courant"), 4, 75.00, 0.00, 20.00, 0.00, 55.00);
            assertAmounts(line(accounts, "Brocante", "aucun exercice", "Total"), 4, 0.00, 0.00, 0.00, 0.00, 0.00);

            // ----- Rattachements et natures de chaque exercice
            Sheet scopes = workbook.getSheet("Rattachements");
            assertEquals(List.of("Comptabilité", "Exercice", "Rattachement", "Recettes", "Dépenses", "Résultat"), texts(scopes.getRow(0)));
            assertAmounts(line(scopes, "Principale", firstLabel, "Fonctionnement général"), 3, 545.00, 120.00, 425.00);
            assertAmounts(line(scopes, "Principale", firstLabel, "Danse"), 3, 60.00, 0.00, 60.00);
            assertAmounts(line(scopes, "Principale", secondLabel, "Danse"), 3, 0.00, 40.00, -40.00);
            assertAmounts(line(scopes, "Kermesse", "en attente d'exercice", "Fonctionnement général"), 3, 0.00, 20.00, -20.00);
            Sheet natures = workbook.getSheet("Natures");
            assertEquals(List.of("Comptabilité", "Exercice", "Nature", "Recettes", "Dépenses", "Résultat"), texts(natures.getRow(0)));
            assertAmounts(line(natures, "Principale", firstLabel, "Achats"), 3, 0.00, 120.00, -120.00);
            assertAmounts(line(natures, "Principale", firstLabel, "Sans nature"), 3, 605.00, 0.00, 605.00);

            // ----- En attente, à ce jour
            Sheet waiting = workbook.getSheet("En attente");
            assertEquals(List.of("Comptabilité", "Quoi", "Date", "Libellé", "Tiers", "Référence", "Compte", "Montant"), texts(waiting.getRow(0)));
            List<String> what = new ArrayList<>();
            for (int r = 1; r <= waiting.getLastRowNum(); r++) {
                Row row = waiting.getRow(r);
                what.add(row.getCell(0).getStringCellValue() + " | " + row.getCell(1).getStringCellValue() + " | " + row.getCell(3).getStringCellValue()
                        + " | " + row.getCell(7).getNumericCellValue());
            }
            assertEquals(List.of("Principale | Chèque reçu à déposer | Chèque non remis | 30.0", "Principale | Chèque émis non débité | Chèque émis | 80.0",
                    "Principale | Dépense en attente | Devis du traiteur | 150.0", "Principale | Dépense en cours | Costumes | 25.0"), what);
            Row unpaid = waiting.getRow(1);
            assertEquals(today().minusDays(200), unpaid.getCell(2).getLocalDateTimeCellValue().toLocalDate());
            assertEquals(List.of("Mme Martin", "", "Chèques à déposer"), texts(unpaid).subList(4, 7));
        }
    }

    /**
     * Le Journal du classeur complet porte toutes les écritures, même celle qu'aucun exercice ne couvre plus : un
     * administrateur qui défait, par l'Historique, l'avancement du début du premier exercice laisse derrière lui les
     * écritures saisies entre-temps — l'écran ne les montre dans aucun exercice (elles entrent dans les soldes de début).
     */
    @Test
    void nothingIsLeftOutOfTheJournal() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        long exercise = openExercise(day(100));
        String label = overview().get("exercise").get("label").asText();
        add(entry("INCOME", day(90), courant, "70.00", "Dans l'exercice"));
        ok(send(put(URL + "/exercises/" + exercise), bureau(), Map.of("startDate", day(200))));
        long moved = lastChangeId();
        add(entry("EXPENSE", day(150), courant, "40.00", "Avant le début rétabli"));
        add(entry("EXPENSE", day(140), courant, "15.00", "Devis d'avant", "pending", "ATTENTE"));
        mvc.perform(post("/api/changes/" + moved + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        JsonNode screen = overview();
        assertEquals(today().minusDays(100).toString(), screen.get("exercise").get("startDate").asText(), "le début de l'exercice est revenu");
        assertEquals(1, screen.get("entries").size(), "l'écran ne montre plus que l'écriture de l'exercice");
        assertEquals(3, entryCount());

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(excel(post(URL + "/export").param("all", "true"))))) {
            Sheet journal = workbook.getSheet("Journal");
            assertEquals(3, journal.getLastRowNum() - 2, "une ligne par écriture enregistrée");
            assertEquals(List.of("Principale", "hors exercice", "", "Dépense", "Avant le début rétabli"), texts(journal.getRow(3)).subList(0, 5));
            assertEquals(40.00, journal.getRow(3).getCell(13).getNumericCellValue(), 0.001);
            assertEquals(List.of("Principale", "hors exercice", "", "Dépense", "Devis d'avant"), texts(journal.getRow(4)).subList(0, 5));
            assertEquals(List.of("Principale", label, "", "Recette", "Dans l'exercice"), texts(journal.getRow(5)).subList(0, 5));
            // Les chiffres restent ceux de l'écran : la dépense d'avant l'exercice est dans le solde de début du compte
            assertAmounts(line(workbook.getSheet("Comptes"), "Principale", label, "Compte courant"), 4, -40.00, 70.00, 0.00, 0.00, 30.00);
            assertAmounts(workbook.getSheet("Synthèse").getRow(5), 5, 70.00, 0.00, 70.00, -40.00, 30.00);
            // Et ce qui est en attente y est, quelle que soit sa date
            Sheet waiting = workbook.getSheet("En attente");
            assertEquals(1, waiting.getLastRowNum());
            assertEquals(List.of("Principale", "Dépense en attente", "", "Devis d'avant"), texts(waiting.getRow(1)).subList(0, 4));
        }
    }

    /**
     * Le solde suivi de la « Section Gym » figure dans les classeurs là où l'écran le montre : tant que la section
     * existe, ou que l'exercice porte encore des écritures qui y sont rattachées — plus ensuite.
     */
    @Test
    void theGymShareFollowsTheScreen() throws Exception {
        String block = "Soldes suivis (parts des comptes, non ajoutées au total)";
        enable();
        long courant = accountId(overview(), "Compte courant");
        long first = openExercise(day(100));
        ok(send(put(URL + "/scopes/gym"), bureau(), Map.of("tracked", true, "openingBalance", new BigDecimal("100.00"))));
        add(entry("INCOME", day(90), courant, "40.00", "Cotisations de la Gym", "gym", true));
        // Une comptabilité devient celle de la Gym : la principale n'a plus de « Section Gym », mais son exercice en
        // porte encore une écriture ; l'exercice suivant, lui, n'en porte plus
        long gym = createBook("Gym");
        ok(send(in(put(URL + "/books/" + gym), gym), bureau(), Map.of("gym", true)));
        closeExercise(first, day(50));
        long second = openExercise(null);
        // Deux exercices commencés la même année porteraient le même nom proposé : ils sont nommés ici
        String firstLabel = "Avant";
        String secondLabel = "Après";
        ok(send(put(URL + "/exercises/" + first), bureau(), Map.of("label", firstLabel)));
        ok(send(put(URL + "/exercises/" + second), bureau(), Map.of("label", secondLabel)));
        assertEquals(false, overview(second).get("gymSection").asBoolean());

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(excel(post(URL + "/export").param("exerciseId", String.valueOf(first)))))) {
            assertAmounts(rowAfter(workbook.getSheet("Bilan"), block, "Section Gym"), 1, 100.00, 40.00, 0.00, 140.00);
        }
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(excel(post(URL + "/export").param("exerciseId", String.valueOf(second)))))) {
            assertTrue(!cells(workbook.getSheet("Bilan"), 0).contains(block), "exercice sans écriture de la section : pas de solde suivi à montrer");
        }
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(excel(post(URL + "/export").param("all", "true"))))) {
            Sheet accounts = workbook.getSheet("Comptes");
            Row share = line(accounts, "Principale", firstLabel, "dont Section Gym");
            assertAmounts(share, 4, 100.00, 40.00, 0.00);
            assertEquals(140.00, share.getCell(8).getNumericCellValue(), 0.001);
            for (Row row : accounts) {
                assertTrue(!List.of("Principale", secondLabel, "dont Section Gym").equals(texts(row).subList(0, Math.min(3, texts(row).size()))),
                        "second exercice : pas de ligne « dont Section Gym »");
            }
        }
    }

    @Test
    void bothWorkbooksAreDressed() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        openExercise(day(100));
        add(entry("INCOME", day(90), courant, "200.00", "Subvention"));
        add(entry("EXPENSE", day(80), courant, "350.00", "Sonorisation"));
        add(entry("INCOME", day(70), courant, "15.00", "Don"));

        try (XSSFWorkbook full = new XSSFWorkbook(new ByteArrayInputStream(excel(post(URL + "/export").param("all", "true"))));
             XSSFWorkbook one = new XSSFWorkbook(new ByteArrayInputStream(excel(post(URL + "/export"))))) {
            // Classeur d'un exercice : chaque cellule reste à sa place, seule la présentation change
            Sheet balance = one.getSheet("Bilan");
            assertEquals("Exercice", balance.getRow(0).getCell(0).getStringCellValue());
            Sheet journal = one.getSheet("Journal");
            assertEquals("Date", journal.getRow(0).getCell(0).getStringCellValue());
            assertEquals("Subvention", journal.getRow(1).getCell(2).getStringCellValue());
            assertEquals(1, journal.getPaneInformation().getHorizontalSplitPosition());
            assertEquals(0, journal.getRepeatingRows().getFirstRow(), "les en-têtes sont répétés sur chaque page imprimée");
            assertTrue(journal.getRow(1).getCell(2).getCellStyle().getWrapText(), "un long libellé passe à la ligne au lieu d'être coupé");
            // À l'impression, chaque page dit de qui et de quoi il s'agit — sans déplacer une seule cellule
            String label = overview().get("exercise").get("label").asText();
            for (Sheet sheet : List.of(balance, journal)) {
                assertEquals(organization.name(), sheet.getHeader().getLeft());
                assertEquals("Comptabilité — exercice " + label, sheet.getHeader().getRight());
            }
            dressed(one, journal, 0, 1, 16);
            Row account = rowAfter(balance, "Compte", "Compte courant");
            assertEquals(HEADER_BLUE, fill(balance.getRow(account.getRowNum() - 1).getCell(0)));
            assertTrue(account.getCell(5).getCellStyle().getDataFormatString().contains("[Red]"), account.getCell(5).getCellStyle().getDataFormatString());
            assertEquals(-135.00, account.getCell(5).getNumericCellValue(), 0.001, "solde négatif : en rouge par le format");
            printable(balance);

            // Colonnes courtes (pointé, justificatifs, état) : centrées, en-tête compris — elles ne collent pas aux montants voisins
            for (int c : new int[]{13, 14, 15}) {
                assertEquals(HorizontalAlignment.CENTER, journal.getRow(0).getCell(c).getCellStyle().getAlignment(), "en-tête de la colonne " + (c + 1));
            }
            assertEquals(HorizontalAlignment.CENTER, journal.getRow(1).getCell(13).getCellStyle().getAlignment());
            aligned(journal.getRow(1));
            aligned(account);

            // Classeur complet
            Sheet all = full.getSheet("Journal");
            assertEquals(2, all.getRepeatingRows().getFirstRow());
            for (int c : new int[]{16, 17, 18}) {
                assertEquals(HorizontalAlignment.CENTER, all.getRow(2).getCell(c).getCellStyle().getAlignment(), "en-tête de la colonne " + (c + 1));
            }
            aligned(all.getRow(3));
            aligned(full.getSheet("Comptes").getRow(1));
            aligned(full.getSheet("Synthèse").getRow(5));
            // Polices explicites : la même partout, sans renvoi à un thème que le classeur ne porte pas (Excel et
            // LibreOffice n'y mettraient pas la même)
            for (XSSFWorkbook workbook : List.of(one, full)) {
                for (int i = 0; i < workbook.getNumberOfFonts(); i++) {
                    assertEquals("Arial", workbook.getFontAt(i).getFontName(), "police n° " + i);
                    assertEquals(FontScheme.NONE, workbook.getFontAt(i).getScheme(), "police n° " + i);
                }
            }
            assertTrue(all.getRow(3).getCell(4).getCellStyle().getWrapText());
            assertEquals(organization.name(), all.getHeader().getLeft());
            assertEquals("Comptabilité — copie complète du " + french(today()), all.getHeader().getRight());
            dressed(full, all, 2, 3, 18);
            for (String name : List.of("Synthèse", "Comptes", "Rattachements", "Natures", "En attente")) {
                printable(full.getSheet(name));
            }
            dressed(full, full.getSheet("Rattachements"), 0, 1, 5);
            assertEquals(0, full.getSheet("Comptes").getSheetConditionalFormatting().getNumConditionalFormattings(),
                    "« Comptes » : pas de bandes, les lignes « Total » séparent les exercices");
            assertNotEquals("", fill(full.getSheet("Comptes").getRow(6).getCell(0)), "la ligne « Total » a un fond, sur toute sa largeur");
            assertEquals(fill(full.getSheet("Comptes").getRow(6).getCell(0)), fill(full.getSheet("Comptes").getRow(6).getCell(8)));
            assertEquals("", fill(full.getSheet("Comptes").getRow(5).getCell(0)));
            assertEquals(HEADER_BLUE, fill(full.getSheet("Synthèse").getRow(4).getCell(0)));
            assertEquals(HEADER_BLUE, fill(full.getSheet("Comptes").getRow(0).getCell(0)));
            assertTrue(full.getFontAt(full.getSheet("Comptes").getRow(6).getCell(2).getCellStyle().getFontIndex()).getBold(), "la ligne « Total » est en gras");
            assertEquals("Total", full.getSheet("Comptes").getRow(6).getCell(2).getStringCellValue());
        }
    }

    /**
     * En-têtes blancs et gras sur fond bleu, une ligne de données sur deux sur fond clair — par une mise en forme
     * conditionnelle, pour que les bandes restent régulières quand on trie —, montants en euros (négatifs en rouge),
     * feuille prête à imprimer.
     */
    private static void dressed(XSSFWorkbook workbook, Sheet sheet, int headerRow, int firstData, int lastColumn) {
        Cell header = sheet.getRow(headerRow).getCell(0);
        assertEquals(HEADER_BLUE, fill(header));
        assertTrue(workbook.getFontAt(header.getCellStyle().getFontIndex()).getBold(), "en-tête en gras");
        assertEquals(IndexedColors.WHITE.getIndex(), workbook.getFontAt(header.getCellStyle().getFontIndex()).getColor(), "en-tête en blanc");
        assertEquals(1, sheet.getSheetConditionalFormatting().getNumConditionalFormattings(), "une seule règle : les bandes");
        ConditionalFormatting bands = sheet.getSheetConditionalFormatting().getConditionalFormattingAt(0);
        assertEquals(new CellRangeAddress(firstData, sheet.getLastRowNum(), 0, lastColumn).formatAsString(),
                bands.getFormattingRanges()[0].formatAsString(), "toutes les lignes de données, sur toute leur largeur");
        assertEquals("FFF2F6FA", ((XSSFColor) bands.getRule(0).getPatternFormatting().getFillBackgroundColorColor()).getARGBHex());
        // L'effet : une ligne sur deux, la première sans fond, et le fond sur toute la largeur — cellules vides comprises
        ConditionalFormattingEvaluator evaluator = new ConditionalFormattingEvaluator(workbook, workbook.getCreationHelper().createFormulaEvaluator());
        List<Boolean> banded = new ArrayList<>();
        for (int r = headerRow; r <= firstData + 3; r++) {
            for (int c : new int[]{0, lastColumn}) {
                banded.add(!evaluator.getConditionalFormattingForCell(new CellReference(sheet.getSheetName(), r, c, false, false)).isEmpty());
            }
        }
        List<Boolean> expected = new ArrayList<>();
        for (int r = headerRow; r <= firstData + 3; r++) {
            boolean band = r >= firstData && r <= sheet.getLastRowNum() && (r - firstData) % 2 == 1;
            expected.addAll(List.of(band, band));
        }
        assertEquals(expected, banded, "bandes de la feuille « " + sheet.getSheetName() + " »");
        Cell amount = null;
        for (int c = 0; c <= lastColumn && amount == null; c++) {
            Cell cell = sheet.getRow(firstData).getCell(c);
            amount = cell != null && cell.getCellType() == CellType.NUMERIC && cell.getCellStyle().getDataFormatString().contains("€") ? cell : null;
        }
        String format = amount == null ? "aucun montant dans la première ligne" : amount.getCellStyle().getDataFormatString();
        assertTrue(format.contains("[Red]") && format.contains("€") && format.contains("#,##0.00"), format);
        printable(sheet);
    }

    /** Toutes les cellules d'une ligne de données sont calées en haut : un libellé sur deux lignes ne désaligne pas sa ligne. */
    private static void aligned(Row row) {
        for (Cell cell : row) {
            assertEquals(VerticalAlignment.TOP, cell.getCellStyle().getVerticalAlignment(),
                    "feuille « " + row.getSheet().getSheetName() + " », ligne " + (row.getRowNum() + 1) + ", colonne " + (cell.getColumnIndex() + 1));
        }
    }

    private static void printable(Sheet sheet) {
        assertTrue(sheet.getPrintSetup().getLandscape(), sheet.getSheetName() + " : paysage");
        assertTrue(sheet.getFitToPage(), sheet.getSheetName() + " : ajustée à la page");
        assertEquals(1, sheet.getPrintSetup().getFitWidth(), sheet.getSheetName() + " : une page de large");
        assertEquals(0, sheet.getPrintSetup().getFitHeight(), sheet.getSheetName() + " : autant de pages de haut qu'il en faut");
        assertTrue(sheet.getFooter().getCenter().contains("&P") && sheet.getFooter().getCenter().contains("&N"), sheet.getFooter().getCenter());
    }

    /** Couleur de fond d'une cellule (« FFRRVVBB ») ; vide : sans fond. */
    private static String fill(Cell cell) {
        XSSFColor color = ((XSSFCellStyle) cell.getCellStyle()).getFillForegroundColorColor();
        return cell.getCellStyle().getFillPattern() == FillPatternType.SOLID_FOREGROUND && color != null ? color.getARGBHex() : "";
    }

    private static boolean blank(Cell cell) {
        return cell == null || cell.getCellType() == CellType.BLANK;
    }

    private static String french(LocalDate date) {
        return String.format("%02d/%02d/%d", date.getDayOfMonth(), date.getMonthValue(), date.getYear());
    }

    /** Textes des cellules d'une ligne ; vide pour une cellule absente ou qui ne porte pas de texte. */
    private static List<String> texts(Row row) {
        List<String> texts = new ArrayList<>();
        for (int c = 0; c < row.getLastCellNum(); c++) {
            Cell cell = row.getCell(c);
            texts.add(cell != null && cell.getCellType() == CellType.STRING ? cell.getStringCellValue() : "");
        }
        return texts;
    }

    /** Première ligne d'une feuille dont la cellule de cette colonne porte ce texte. */
    private static Row rowOf(Sheet sheet, int column, String text) {
        for (Row row : sheet) {
            Cell cell = row.getCell(column);
            if (cell != null && cell.getCellType() == CellType.STRING && text.equals(cell.getStringCellValue())) {
                return row;
            }
        }
        throw new AssertionError("ligne « " + text + " » absente de la feuille « " + sheet.getSheetName() + " »");
    }

    /** Ligne d'une feuille par ses trois premières cellules : comptabilité, exercice, intitulé. */
    private static Row line(Sheet sheet, String book, String exercise, String title) {
        for (Row row : sheet) {
            if (row.getLastCellNum() >= 3 && List.of(book, exercise, title).equals(texts(row).subList(0, 3))) {
                return row;
            }
        }
        throw new AssertionError("ligne « " + book + " / " + exercise + " / " + title + " » absente de la feuille « " + sheet.getSheetName() + " »");
    }

    private static void assertAmounts(Row row, int from, double... expected) {
        for (int i = 0; i < expected.length; i++) {
            Cell cell = row.getCell(from + i);
            assertTrue(cell != null && cell.getCellType() == CellType.NUMERIC, "montant attendu, ligne " + (row.getRowNum() + 1) + ", colonne " + (from + i + 1));
            assertEquals(expected[i], cell.getNumericCellValue(), 0.001, "ligne " + (row.getRowNum() + 1) + ", colonne " + (from + i + 1));
        }
    }
}
