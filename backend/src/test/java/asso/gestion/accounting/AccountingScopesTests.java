package asso.gestion.accounting;

import org.apache.poi.ss.usermodel.Row;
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
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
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
 * Rattachements ajoutés par le trésorier ({@code /api/accounting/scopes}) : propres à chaque comptabilité, portés par
 * les écritures à la place d'un événement ou de la « Section Gym », et qui peuvent suivre leur solde — une part de
 * l'argent des comptes, jamais ajoutée à leur total.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(InMemoryReceiptStore.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountingScopesTests extends AccountingTestSupport {

    @Test
    void scopesAreManagedPerBook() throws Exception {
        enable();
        JsonNode start = overview();
        long courant = accountId(start, "Compte courant");
        long livret = accountId(start, "Livret A");
        assertEquals(0, start.get("scopes").size(), "aucun rattachement ajouté au départ");
        long exercise = openExercise(day(400));

        // Ajout : nom nettoyé, sans écriture ni solde suivi
        JsonNode added = ok(send(post(URL + "/scopes"), bureau(), Map.of("name", "  Buvette ")));
        assertEquals(List.of("Buvette"), names(added.get("scopes")));
        JsonNode row = added.get("scopes").get(0);
        long buvette = row.get("id").asLong();
        assertEquals(0, row.get("entryCount").asInt());
        assertFalse(row.get("tracked").asBoolean());
        assertFalse(row.get("gym").asBoolean());
        assertTrue(row.get("opening").isNull() && row.get("balance").isNull(), "solde non suivi : ni début ni solde");
        assertTrue(history().contains("Comptabilité : ajout du rattachement « Buvette »"), history().toString());
        // Refus : doublon sans tenir compte de la casse, noms d'origine, vide, trop long
        for (String name : List.of("buvette", "Section Gym", "fonctionnement général", " ", "x".repeat(81))) {
            send(post(URL + "/scopes"), bureau(), Map.of("name", name)).andExpect(status().isBadRequest());
        }
        send(post(URL + "/scopes"), membre(), Map.of("name", "Tombola")).andExpect(status().isForbidden());
        mvc.perform(post(URL + "/scopes").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Tombola\"}"))
                .andExpect(status().isUnauthorized());
        assertEquals(1, count("accounting_scopes"));

        // Ordre : une seule action de l'Historique
        long tournoi = addScope("Tournoi");
        assertEquals(List.of("Buvette", "Tournoi"), names(overview().get("scopes")));
        JsonNode ordered = ok(send(put(URL + "/scopes/order"), bureau(), Map.of("ids", List.of(tournoi, buvette))));
        assertEquals(List.of("Tournoi", "Buvette"), names(ordered.get("scopes")));
        assertEquals("Comptabilité : nouvel ordre des rattachements", history().get(0));
        send(put(URL + "/scopes/order"), bureau(), Map.of("ids", List.of())).andExpect(status().isBadRequest());

        // Renommage : sur place ; jamais vers le nom d'un autre
        JsonNode renamed = ok(send(put(URL + "/scopes/" + buvette), bureau(), Map.of("name", "Buvette d'été")));
        assertEquals(List.of("Tournoi", "Buvette d'été"), names(renamed.get("scopes")));
        assertEquals("Comptabilité : rattachement « Buvette » renommé en « Buvette d'été »", history().get(0));
        send(put(URL + "/scopes/" + buvette), bureau(), Map.of("name", "TOURNOI")).andExpect(status().isBadRequest());
        send(put(URL + "/scopes/" + buvette), bureau(), Map.of("name", "Section gym")).andExpect(status().isBadRequest());
        send(put(URL + "/scopes/999999"), bureau(), Map.of("name", "Inconnu")).andExpect(status().isNotFound());

        // Une écriture porte un rattachement ajouté : il a ses recettes, hors du fonctionnement général
        long sale = add(entry("INCOME", day(300), courant, "50.00", "Ventes de la buvette", "scopeId", buvette));
        JsonNode o = overview();
        assertEquals(buvette, byId(o.get("entries"), sale).get("scopeId").asLong());
        JsonNode b = byId(o.get("scopes"), buvette);
        assertMoney("50.00", b.get("income"), "recettes du rattachement");
        assertMoney("0.00", b.get("expense"), "dépenses du rattachement");
        assertEquals(1, b.get("entryCount").asInt());
        assertTotals("0.00", "0.00", o.get("summary").get("general"), "fonctionnement général");
        assertTotals("50.00", "0.00", o.get("summary").get("total"), "total de l'exercice");
        assertEquals(0, o.get("summary").get("byEvent").size());
        // Un seul rattachement par écriture ; un mouvement n'en a pas ; un rattachement doit exister ici
        long fair = event(currentSeason(), "Kermesse");
        send(post(URL + "/entries"), bureau(), entry("INCOME", day(290), courant, "5.00", "Deux à la fois", "scopeId", buvette, "eventId", fair))
                .andExpect(status().isBadRequest());
        send(post(URL + "/entries"), bureau(), entry("INCOME", day(290), courant, "5.00", "Deux à la fois", "scopeId", buvette, "gym", true))
                .andExpect(status().isBadRequest());
        send(post(URL + "/entries"), bureau(), entry("INCOME", day(290), courant, "5.00", "Inconnu", "scopeId", 999999)).andExpect(status().isBadRequest());
        long move = add(entry("TRANSFER", day(290), courant, "20.00", "Vers le livret", "toAccountId", livret, "scopeId", buvette));
        assertTrue(byId(overview().get("entries"), move).get("scopeId").isNull(), "un mouvement entre comptes n'a pas de rattachement");
        // Le rattachement d'une écriture se change, et se retire
        ok(send(put(URL + "/entries/" + sale), bureau(), entry("INCOME", day(300), courant, "50.00", "Ventes de la buvette", "scopeId", tournoi)));
        assertEquals(tournoi, byId(overview().get("entries"), sale).get("scopeId").asLong());
        ok(send(put(URL + "/entries/" + sale), bureau(), entry("INCOME", day(300), courant, "50.00", "Ventes de la buvette")));
        assertTrue(byId(overview().get("entries"), sale).get("scopeId").isNull());
        assertTotals("50.00", "0.00", overview().get("summary").get("general"), "sans rattachement : fonctionnement général");
        ok(send(put(URL + "/entries/" + sale), bureau(), entry("INCOME", day(300), courant, "50.00", "Ventes de la buvette", "scopeId", buvette)));

        // Suppression : jamais un rattachement porté par une écriture, même d'un exercice clos
        String refusal = send(delete(URL + "/scopes/" + buvette), bureau(), null).andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(refusal.contains("1 écriture"), refusal);
        closeExercise(exercise, day(200));
        send(delete(URL + "/scopes/" + buvette), bureau(), null).andExpect(status().isBadRequest());
        JsonNode left = ok(send(delete(URL + "/scopes/" + tournoi), bureau(), null));
        assertEquals(List.of("Buvette d'été"), names(left.get("scopes")));
        assertEquals("Comptabilité : suppression du rattachement « Tournoi »", history().get(0));

        // Chaque comptabilité a les siens (ce qui est d'une autre y est introuvable : AccountingBooksTests.nothingCrossesBooks)
        long kermesse = createBook("Kermesse");
        assertEquals(0, overviewOf(kermesse).get("scopes").size());
        assertTrue(overviewOf(kermesse).get("gymScope").isNull(), "la « Section Gym » n'existe que dans la principale");
        assertFalse(overview().get("gymScope").isNull());
        JsonNode there = ok(send(in(post(URL + "/scopes"), kermesse), bureau(), Map.of("name", "Buvette d'été")));
        long stand = scopeId(there, "Buvette d'été");
        assertNotEquals(buvette, stand);
        assertEquals("Comptabilité « Kermesse » : ajout du rattachement « Buvette d'été »", history().get(0));
        assertEquals(List.of("Buvette d'été"), names(overview().get("scopes")), "la principale n'a que le sien");
        long kCourant = accountId(defaultsIn(kermesse), "Compte courant");
        openExerciseIn(kermesse, day(100));
        long crepes = addIn(kermesse, entry("INCOME", day(50), kCourant, "8.00", "Crêpes", "scopeId", stand));
        assertEquals(stand, byId(overviewOf(kermesse).get("entries"), crepes).get("scopeId").asLong());
        assertMoney("8.00", scope(overviewOf(kermesse), "Buvette d'été").get("income"), "recettes du rattachement de la comptabilité à part");
        assertMoney("50.00", scope(overview(exercise), "Buvette d'été").get("income"), "celles de son homonyme de la principale n'ont pas bougé");

        // Cinquante au plus par comptabilité
        for (int i = 2; i <= 50; i++) {
            send(in(post(URL + "/scopes"), kermesse), bureau(), Map.of("name", "Stand " + i)).andExpect(status().isOk());
        }
        send(in(post(URL + "/scopes"), kermesse), bureau(), Map.of("name", "Stand 51")).andExpect(status().isBadRequest());
        assertEquals(50, overviewOf(kermesse).get("scopes").size());
    }

    @Test
    void aTrackedScopeKeepsItsOwnBalance() throws Exception {
        enable();
        JsonNode start = overview();
        long courant = accountId(start, "Compte courant");
        long livret = accountId(start, "Livret A");
        send(put(URL + "/accounts/" + courant), bureau(), Map.of("openingBalance", new BigDecimal("1000.00"))).andExpect(status().isOk());
        long first = openExercise(day(400));

        // Solde suivi : solde de départ + recettes − dépenses rattachées
        long danse = addScope("Danse");
        JsonNode tracked = ok(send(put(URL + "/scopes/" + danse), bureau(), Map.of("tracked", true, "openingBalance", new BigDecimal("200.00"))));
        long setting = lastChangeId();
        JsonNode d = byId(tracked.get("scopes"), danse);
        assertTrue(d.get("tracked").asBoolean());
        assertMoney("200.00", d.get("openingBalance"), "solde de départ");
        assertMoney("200.00", d.get("opening"), "solde au début de l'exercice");
        assertMoney("200.00", d.get("balance"), "solde");
        // L'Historique ne montre aucun montant
        JsonNode logged = change("Comptabilité : rattachement « Danse » modifié");
        assertTrue(logged.get("details").toString().contains("••••") && !logged.get("details").toString().contains("200"), logged.toString());
        assertTrue(jdbc.queryForObject("SELECT opening_enc FROM accounting_scopes WHERE id = ?", String.class, danse).startsWith("enc:v1:"),
                "solde de départ chiffré en base");

        add(entry("INCOME", day(300), courant, "50.00", "Cours", "scopeId", danse));
        add(entry("EXPENSE", day(290), courant, "30.00", "Salle", "scopeId", danse));
        add(entry("INCOME", day(280), courant, "500.00", "Subvention"));
        add(entry("TRANSFER", day(270), courant, "100.00", "Vers le livret", "toAccountId", livret));
        JsonNode o = overview();
        d = byId(o.get("scopes"), danse);
        assertMoney("50.00", d.get("income"), "recettes");
        assertMoney("30.00", d.get("expense"), "dépenses");
        assertMoney("220.00", d.get("balance"), "solde suivi");
        assertEquals(0, new BigDecimal("1520.00").compareTo(balances(o)), "le solde de départ du rattachement n'entre dans aucun compte : " + balances(o));

        // « Section Gym » : ses réglages ont une ligne à eux, créée au besoin ; ses écritures gardent leur marque
        JsonNode gymStart = o.get("gymScope");
        assertTrue(gymStart.get("id").isNull() && !gymStart.get("tracked").asBoolean() && gymStart.get("balance").isNull(), gymStart.toString());
        assertEquals("Section Gym", gymStart.get("name").asText());
        JsonNode withGym = ok(send(put(URL + "/scopes/gym"), bureau(), Map.of("tracked", true, "openingBalance", new BigDecimal("2000.00"))));
        JsonNode gym = withGym.get("gymScope");
        long gymRow = gym.get("id").asLong();
        assertTrue(gym.get("tracked").asBoolean() && gym.get("gym").asBoolean());
        assertMoney("2000.00", gym.get("openingBalance"), "solde de départ de la Gym");
        assertMoney("2000.00", gym.get("balance"), "solde de la Gym");
        assertEquals("Comptabilité : rattachement « Section Gym » modifié", history().get(0));
        assertEquals(List.of("Danse"), names(withGym.get("scopes")), "la ligne de la Gym n'est pas un rattachement ajouté");
        add(entry("EXPENSE", day(260), courant, "300.00", "Salaire", "gym", true));
        o = overview();
        assertMoney("1700.00", o.get("gymScope").get("balance"), "solde de la Gym après une dépense");
        assertMoney("300.00", o.get("gymScope").get("expense"), "dépenses de la Gym");
        assertEquals(1, o.get("gymScope").get("entryCount").asInt());
        assertTotals("0.00", "300.00", o.get("summary").get("gym"), "Section Gym");
        assertEquals(0, new BigDecimal("1220.00").compareTo(balances(o)), "ni le départ de la Gym ni celui de la Danse dans les comptes : " + balances(o));
        ok(send(put(URL + "/scopes/gym"), bureau(), Map.of("tracked", true)));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_scopes WHERE gym = TRUE", Integer.class));
        // La ligne de la Gym ne se renomme pas, ne se supprime pas et ne se choisit pas comme un rattachement ajouté
        send(put(URL + "/scopes/" + gymRow), bureau(), Map.of("name", "Gymnastique")).andExpect(status().isNotFound());
        send(delete(URL + "/scopes/" + gymRow), bureau(), null).andExpect(status().isNotFound());
        send(post(URL + "/entries"), bureau(), entry("INCOME", day(250), courant, "5.00", "Par la ligne", "scopeId", gymRow)).andExpect(status().isBadRequest());
        long kermesse = createBook("Kermesse");
        send(in(put(URL + "/scopes/gym"), kermesse), bureau(), Map.of("tracked", true)).andExpect(status().isBadRequest());

        // D'un exercice à l'autre : le solde de fin devient le solde de début, comme pour un compte
        long yoga = addScope("Yoga");
        ok(send(put(URL + "/scopes/" + yoga), bureau(), Map.of("tracked", true, "openingBalance", new BigDecimal("10.00"))));
        closeExercise(first, day(200));
        long second = openExercise(null);
        JsonNode now = overview();
        assertEquals(second, now.get("exercise").get("id").asLong());
        d = byId(now.get("scopes"), danse);
        assertMoney("220.00", d.get("opening"), "début du second exercice");
        assertMoney("0.00", d.get("income"), "recettes du second exercice");
        assertMoney("220.00", d.get("balance"), "solde, second exercice");
        assertMoney("1700.00", now.get("gymScope").get("opening"), "Gym, début du second exercice");
        JsonNode before = overview(first);
        assertMoney("200.00", byId(before.get("scopes"), danse).get("opening"), "début du premier exercice");
        assertMoney("220.00", byId(before.get("scopes"), danse).get("balance"), "fin du premier exercice");
        assertMoney("2000.00", before.get("gymScope").get("opening"), "Gym, début du premier exercice");

        // Exercice clos : le solde de départ ne bouge plus, ni par une modification ni par « Annuler »
        send(put(URL + "/scopes/" + danse), bureau(), Map.of("openingBalance", new BigDecimal("500.00"))).andExpect(status().isConflict());
        send(put(URL + "/scopes/gym"), bureau(), Map.of("openingBalance", new BigDecimal("1.00"))).andExpect(status().isConflict());
        undoOwn(setting).andExpect(status().isConflict());
        send(put(URL + "/scopes/" + danse), bureau(), Map.of("openingBalance", new BigDecimal("200.00"))).andExpect(status().isOk());
        assertMoney("200.00", byId(overview().get("scopes"), danse).get("openingBalance"), "solde de départ inchangé");
        // Un solde suivi qui a un solde de départ, montré dans l'exercice clos, ne se supprime plus ; sans suivi, si
        send(delete(URL + "/scopes/" + yoga), bureau(), null).andExpect(status().isConflict());
        ok(send(put(URL + "/scopes/" + yoga), bureau(), Map.of("tracked", false)));
        send(delete(URL + "/scopes/" + yoga), bureau(), null).andExpect(status().isOk());
        // Le suivi, lui, se retire et se remet : le solde de départ est gardé
        JsonNode off = ok(send(put(URL + "/scopes/" + danse), bureau(), Map.of("tracked", false)));
        d = byId(off.get("scopes"), danse);
        assertTrue(!d.get("tracked").asBoolean() && d.get("opening").isNull() && d.get("balance").isNull(), d.toString());
        JsonNode on = ok(send(put(URL + "/scopes/" + danse), bureau(), Map.of("tracked", true)));
        assertMoney("200.00", byId(on.get("scopes"), danse).get("openingBalance"), "solde de départ retrouvé");
        assertMoney("220.00", byId(on.get("scopes"), danse).get("balance"), "solde retrouvé");
        // Montant incorrect
        send(in(post(URL + "/scopes"), kermesse), bureau(), Map.of("name", "Stand")).andExpect(status().isOk());
        long stand = scopeId(overviewOf(kermesse), "Stand");
        send(in(put(URL + "/scopes/" + stand), kermesse), bureau(), Map.of("openingBalance", new BigDecimal("1.234"))).andExpect(status().isBadRequest());
        ok(send(in(put(URL + "/scopes/" + stand), kermesse), bureau(), Map.of("tracked", true, "openingBalance", new BigDecimal("-15.50"))));
        assertMoney("-15.50", scope(overviewOf(kermesse), "Stand").get("balance"), "un solde de départ peut être négatif");
    }

    @Test
    void scopesFollowHistoryBackupAndExport() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        openExercise(day(400));

        // « Annuler » : l'ajout se défait tant que le rattachement est libre
        long loto = addScope("Loto");
        undoOwn(lastChangeId()).andExpect(status().isOk());
        assertEquals(0, overview().get("scopes").size());
        assertNotEquals(loto, addScope("Buvette"));
        long buvette = scopeId(overview(), "Buvette");
        long creation = lastChangeId();
        assertEquals(creation, lastOwn().get("id").asLong());
        long sale = add(entry("INCOME", day(300), courant, "50.00", "Ventes", "scopeId", buvette));
        long saleChange = lastChangeId();
        undoOwn(creation).andExpect(status().isConflict());
        assertEquals(saleChange, lastOwn().get("id").asLong(), "l'ajout d'un rattachement porté par une écriture n'est plus proposé");
        // Une suppression se défait : le rattachement revient, à sa place
        long tournoi = addScope("Tournoi");
        send(delete(URL + "/scopes/" + tournoi), bureau(), null).andExpect(status().isOk());
        undoOwn(lastChangeId()).andExpect(status().isOk());
        assertEquals(List.of("Buvette", "Tournoi"), names(overview().get("scopes")));
        assertEquals(tournoi, scopeId(overview(), "Tournoi"));
        // Écriture supprimée, puis son rattachement : « Annuler » ne propose plus la suppression de l'écriture
        long lots = add(entry("EXPENSE", day(290), courant, "12.00", "Lots", "scopeId", tournoi));
        send(delete(URL + "/entries/" + lots), bureau(), null).andExpect(status().isOk());
        long lotsDeletion = lastChangeId();
        send(delete(URL + "/scopes/" + tournoi), admin(), null).andExpect(status().isOk());
        String gone = undoOwn(lotsDeletion).andExpect(status().isConflict()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(gone.contains("n'existe plus"), gone);
        mvc.perform(post("/api/changes/" + lastChangeId() + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());

        // Sauvegarde : rattachements (solde de départ en clair dans le fichier) et rattachement de chaque écriture
        ok(send(put(URL + "/scopes/" + buvette), bureau(), Map.of("tracked", true, "openingBalance", new BigDecimal("75.50"))));
        ObjectNode file = backup();
        JsonNode tables = file.get("tables");
        assertEquals(2, tables.get("accounting_scopes").size());
        JsonNode saved = byId(tables.get("accounting_scopes"), buvette);
        assertEquals("Buvette", saved.get("name").asText());
        assertTrue(saved.get("tracked").asBoolean());
        assertEquals(0, new BigDecimal("75.50").compareTo(new BigDecimal(saved.get("opening_enc").asText())), saved.toString());
        assertEquals(buvette, byId(tables.get("accounting_entries"), sale).get("scope_id").asLong());
        ok(send(put(URL + "/scopes/" + buvette), bureau(), Map.of("name", "Bar", "tracked", false)));
        send(delete(URL + "/scopes/" + tournoi), bureau(), null).andExpect(status().isOk());
        restore(file);
        JsonNode back = overview();
        assertEquals(List.of("Buvette", "Tournoi"), names(back.get("scopes")));
        assertMoney("125.50", byId(back.get("scopes"), buvette).get("balance"), "solde suivi rétabli");
        assertEquals(buvette, byId(back.get("entries"), sale).get("scopeId").asLong());
        assertTrue(addScope("Après l'import") > tournoi, "identifiant neuf après l'import");
        send(delete(URL + "/scopes/" + scopeId(overview(), "Après l'import")), bureau(), null).andExpect(status().isOk());

        // Classeur : le rattachement dans le Bilan et le Journal, et le bloc des soldes suivis
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(excel(post(URL + "/export"))))) {
            Sheet summary = workbook.getSheet("Bilan");
            List<String> titles = cells(summary, 0);
            assertTrue(titles.contains("Buvette") && !titles.contains("Tournoi"), "seuls les rattachements qui portent des écritures : " + titles);
            assertTrue(titles.indexOf("Fonctionnement général") < titles.indexOf("Buvette"), titles.toString());
            assertTrue(titles.indexOf("Buvette") < titles.indexOf("Soldes suivis (parts des comptes, non ajoutées au total)"), titles.toString());
            Row share = rowAfter(summary, "Soldes suivis (parts des comptes, non ajoutées au total)", "Buvette");
            assertEquals(75.50, share.getCell(1).getNumericCellValue(), 0.001, "solde au début");
            assertEquals(50.00, share.getCell(2).getNumericCellValue(), 0.001, "recettes");
            assertEquals(0.00, share.getCell(3).getNumericCellValue(), 0.001, "dépenses");
            assertEquals(125.50, share.getCell(4).getNumericCellValue(), 0.001, "solde de fin");
            Sheet journal = workbook.getSheet("Journal");
            assertEquals("Pour", journal.getRow(0).getCell(5).getStringCellValue());
            assertEquals("Buvette", journal.getRow(1).getCell(5).getStringCellValue());
        }

        // Comptabilité à part vidée puis supprimée : ses rattachements partent avec elle ; l'Historique la rétablit entière
        long kermesse = createBook("Kermesse");
        send(in(post(URL + "/scopes"), kermesse), bureau(), Map.of("name", "Stand")).andExpect(status().isOk());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_scopes WHERE book_id = ?", Integer.class, kermesse));
        send(in(delete(URL + "/books/" + kermesse), kermesse), bureau(), null).andExpect(status().isOk());
        long deletion = lastChangeId();
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_scopes WHERE book_id = ?", Integer.class, kermesse));
        mvc.perform(post("/api/changes/" + deletion + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        assertEquals(List.of("Stand"), names(overviewOf(kermesse).get("scopes")));

        // Fichier d'avant les rattachements : ni les tables, ni les colonnes — importé sans erreur
        ObjectNode old = backup();
        ((ObjectNode) old.get("tables")).remove(List.of("accounting_scopes", "accounting_payment_modes"));
        old.get("tables").get("accounting_entries").forEach(entry -> ((ObjectNode) entry).remove(List.of("scope_id", "pending")));
        restore(old);
        JsonNode plain = overview();
        assertEquals(0, plain.get("scopes").size());
        assertEquals(0, count("accounting_scopes"));
        assertTrue(byId(plain.get("entries"), sale).get("scopeId").isNull());
        assertTotals("50.00", "0.00", plain.get("summary").get("general"), "sans rattachement : fonctionnement général");
    }

    /** Somme des soldes des comptes : la trésorerie de la comptabilité. */
    private static BigDecimal balances(JsonNode overview) {
        BigDecimal total = BigDecimal.ZERO;
        for (JsonNode account : overview.get("accounts")) {
            total = total.add(new BigDecimal(account.get("balance").asText()));
        }
        return total;
    }
}
