package asso.gestion.accounting;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
 * Réunir une comptabilité à part avec la principale ({@code /api/accounting/books/{id}/merge}) : ses écritures y
 * passent sans ressaisie, sur les comptes du même type ; son solde de départ — de l'argent déjà compté dans les comptes
 * de la principale — n'y est jamais ajouté et ne s'affiche pas : il est gardé avec le rattachement choisi, dont le
 * solde n'est suivi que si le trésorier le demande.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(InMemoryReceiptStore.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountingMergeTests extends AccountingTestSupport {

    private static final String PREPARED = "Comptabilité : natures et rattachements repris de « %s »";
    private static final String MERGED = "Comptabilité : comptabilité « %s » réunie avec la principale";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    @Test
    void mergingTheGymBookIntoTheMain() throws Exception {
        enable();
        JsonNode main = overview();
        long courant = accountId(main, "Compte courant");
        long cheques = accountId(main, "Chèques à déposer");
        long cotisations = categoryId(main, "Cotisations");
        openExercise(day(400));
        add(entry("INCOME", day(390), courant, "500.00", "Subvention"));
        long gala = event(currentSeason(), "Gala");

        // La comptabilité de la Gym, tenue à part : son compte courant part de 2 000,00
        long gym = ok(send(post(URL + "/books"), bureau(), Map.of("name", "Gym", "gym", true))).get("bookId").asLong();
        JsonNode g = defaultsIn(gym);
        long gCourant = accountId(g, "Compte courant");
        long gCheques = accountId(g, "Chèques à déposer");
        long gCotisations = categoryId(g, "Cotisations");
        send(in(put(URL + "/categories/" + gCotisations), gym), bureau(), Map.of("name", "cotisations")).andExpect(status().isOk());
        long gSalaire = categoryId(ok(send(in(post(URL + "/categories"), gym), bureau(), Map.of("name", "Salaire du professeur"))), "Salaire du professeur");
        long gStage = scopeId(ok(send(in(post(URL + "/scopes"), gym), bureau(), Map.of("name", "Stage"))), "Stage");
        send(in(put(URL + "/accounts/" + gCourant), gym), bureau(), Map.of("openingBalance", new BigDecimal("2000.00"))).andExpect(status().isOk());
        openExerciseIn(gym, day(380));
        long fees = addIn(gym, entry("INCOME", day(370), gCourant, "120.00", "Cotisations de la Gym", "categoryId", gCotisations));
        long salary = addIn(gym, entry("EXPENSE", day(360), gCourant, "300.00", "Salaire", "categoryId", gSalaire));
        long cheque = addIn(gym, entry("INCOME", day(350), gCheques, "45.00", "Chèque d'un adhérent", "paymentMode", "CHEQUE"));
        send(in(post(URL + "/deposits"), gym), bureau(), Map.of("date", day(340), "toAccountId", gCourant, "chequeIds", List.of(cheque)))
                .andExpect(status().isOk());
        long deposit = lastEntry();
        long party = addIn(gym, entry("EXPENSE", day(330), gCourant, "20.00", "Décor du gala", "eventId", gala));
        long course = addIn(gym, entry("INCOME", day(320), gCourant, "60.00", "Stage d'été", "scopeId", gStage));
        uploadTicketIn(gym, salary).andExpect(status().isOk());
        long receipt = jdbc.queryForObject("SELECT MAX(id) FROM accounting_attachments", Long.class);
        assertMoney("1905.00", byId(overviewOf(gym).get("accounts"), gCourant).get("balance"), "solde de la Gym avant la réunion");

        // Ce qui va se passer, avant de le faire
        JsonNode plan = planOf(gym);
        assertEquals("Gym", plan.get("name").asText());
        assertEquals(6, plan.get("entryCount").asInt());
        assertMoney("2000.00", plan.get("opening"), "solde de départ à garder");
        assertEquals("gym", plan.get("suggestedScope").asText());
        assertEquals(List.of("gym", "general", "new"), keys(plan));
        assertTrue(choice(plan, "gym").get("refusal").isNull());
        assertEquals("Section Gym", choice(plan, "gym").get("label").asText());
        assertFalse(choice(plan, "general").get("refusal").isNull(), "le fonctionnement général n'a pas de solde de départ");
        assertEquals(2, plan.get("accounts").size(), "seulement les comptes qui portent des écritures");
        JsonNode moveCourant = byId(plan.get("accounts"), gCourant);
        assertEquals(courant, moveCourant.get("suggested").asLong());
        assertEquals(5, moveCourant.get("entryCount").asInt());
        assertEquals(List.of(courant), ids(moveCourant.get("targets")));
        assertEquals(cheques, byId(plan.get("accounts"), gCheques).get("suggested").asLong());
        assertEquals(List.of("Salaire du professeur"), texts(plan.get("newCategories")), "« cotisations » est retrouvée sans tenir compte de la casse");
        assertEquals(List.of("Stage"), texts(plan.get("newScopes")));
        assertEquals(2, plan.get("keptCount").asInt());
        assertMoney("40.00", plan.get("keptNet"), "résultat des écritures qui gardent leur rattachement");
        assertEquals(0, plan.get("blockers").size());
        assertEquals(1, count("accounting_books"), "l'aperçu ne change rien");

        // La réunion : la réponse montre la principale
        JsonNode merged = ok(send(post(URL + "/books/" + gym + "/merge"), bureau(), payload("gym", gCourant, courant, gCheques, cheques)));
        assertTrue(merged.get("bookId").isNull());
        assertEquals(0, merged.get("books").size());
        assertTrue(merged.get("gymSection").asBoolean(), "la principale retrouve sa « Section Gym »");
        assertEquals(7, merged.get("entries").size());
        // Les comptes de la principale reçoivent les écritures — pas le solde de départ, qui y est déjà
        JsonNode mainCourant = byId(merged.get("accounts"), courant);
        assertMoney("0.00", mainCourant.get("openingBalance"), "solde de départ du compte courant inchangé");
        assertMoney("405.00", mainCourant.get("balance"), "solde du compte courant");
        assertMoney("0.00", byId(merged.get("accounts"), cheques).get("balance"), "chèque reçu puis remis");
        assertEquals(5, merged.get("accounts").size(), "aucun compte de plus");
        // Rien ne s'affiche à part : la réunion ne fait pas suivre le solde de la « Section Gym », dont on lit les
        // recettes et les dépenses ; le solde de départ de la Gym est gardé avec elle, pour qui suivrait son solde
        JsonNode gymScope = merged.get("gymScope");
        assertFalse(gymScope.get("tracked").asBoolean(), "la réunion ne coche pas « Suivre son solde »");
        assertTrue(gymScope.get("opening").isNull() && gymScope.get("balance").isNull(), "aucun solde de la Gym affiché : " + gymScope);
        assertMoney("2000.00", gymScope.get("openingBalance"), "solde de départ de la Gym, gardé");
        assertMoney("165.00", gymScope.get("income"), "recettes de la Gym");
        assertMoney("300.00", gymScope.get("expense"), "dépenses de la Gym");
        assertTotals("165.00", "300.00", merged.get("summary").get("gym"), "Section Gym");
        // Chaque écriture : son compte du même type, sa nature retrouvée ou créée, son rattachement gardé
        JsonNode entries = merged.get("entries");
        assertTrue(byId(entries, fees).get("gym").asBoolean());
        assertEquals(courant, byId(entries, fees).get("accountId").asLong());
        assertEquals(cotisations, byId(entries, fees).get("categoryId").asLong());
        assertEquals(1, names(merged.get("categories")).stream().filter(name -> name.equalsIgnoreCase("cotisations")).count());
        assertEquals(categoryId(merged, "Salaire du professeur"), byId(entries, salary).get("categoryId").asLong());
        assertEquals(12, merged.get("categories").size());
        assertEquals(gala, byId(entries, party).get("eventId").asLong());
        assertFalse(byId(entries, party).get("gym").asBoolean(), "l'écriture d'un événement le garde");
        long stage = scopeId(merged, "Stage");
        assertNotEquals(gStage, stage);
        assertEquals(stage, byId(entries, course).get("scopeId").asLong());
        assertMoney("60.00", scope(merged, "Stage").get("income"), "recettes du rattachement repris");
        // Le chèque reste lié à sa remise, sur les comptes du même type
        assertEquals(deposit, byId(entries, cheque).get("depositId").asLong());
        assertEquals(cheques, byId(entries, cheque).get("accountId").asLong());
        assertEquals(1, byId(entries, deposit).get("chequeCount").asInt());
        assertEquals(cheques, byId(entries, deposit).get("accountId").asLong());
        assertEquals(courant, byId(entries, deposit).get("toAccountId").asLong());
        // Le justificatif suit son écriture
        assertEquals(1, byId(entries, salary).get("attachments").size());
        mvc.perform(get(URL + "/attachments/" + receipt + "/content").with(bureau())).andExpect(status().isOk());
        // Rien ne reste de la comptabilité réunie
        assertEquals(0, count("accounting_books"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_accounts WHERE book_id IS NOT NULL", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_scopes WHERE book_id IS NOT NULL", Integer.class));
        mvc.perform(in(get(URL), gym).with(bureau())).andExpect(status().isNotFound());

        // Historique : les créations, puis la réunion ; « Annuler » ne propose ni l'une ni l'autre
        assertEquals(List.of(String.format(MERGED, "Gym"), String.format(PREPARED, "Gym")), history().subList(0, 2));
        long merging = change(String.format(MERGED, "Gym")).get("id").asLong();
        long preparing = change(String.format(PREPARED, "Gym")).get("id").asLong();
        long proposed = lastOwn().get("id").asLong();
        assertTrue(proposed != merging && proposed != preparing, "ni la réunion ni ses créations ne se défont par « Annuler »");
        undoOwn(merging).andExpect(status().isConflict());
        undoOwn(preparing).andExpect(status().isConflict());
        assertEquals(0, count("accounting_books"));

        // Un administrateur annule la réunion par l'Historique : tout revient
        mvc.perform(post("/api/changes/" + merging + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        JsonNode back = overview();
        assertEquals(List.of("Gym"), names(back.get("books")));
        assertFalse(back.get("gymSection").asBoolean());
        assertMoney("500.00", byId(back.get("accounts"), courant).get("balance"), "compte courant de la principale");
        assertEquals(1, back.get("entries").size());
        assertFalse(back.get("gymScope").get("tracked").asBoolean());
        assertMoney("0.00", back.get("gymScope").get("openingBalance"), "solde de départ de la « Section Gym » retiré");
        JsonNode again = overviewOf(gym);
        assertEquals(6, again.get("entries").size());
        assertMoney("2000.00", byId(again.get("accounts"), gCourant).get("openingBalance"), "solde de départ de la Gym");
        assertMoney("1905.00", byId(again.get("accounts"), gCourant).get("balance"), "solde de la Gym");
        assertEquals(gStage, byId(again.get("entries"), course).get("scopeId").asLong());
        assertEquals(gCotisations, byId(again.get("entries"), fees).get("categoryId").asLong());
        assertEquals(deposit, byId(again.get("entries"), cheque).get("depositId").asLong());
    }

    @Test
    void aMergeIsRefusedRatherThanGuessed() throws Exception {
        enable();
        JsonNode main = overview();
        long courant = accountId(main, "Compte courant");
        long caisse = accountId(main, "Caisse");
        long first = openExercise(day(300));

        // Écriture antérieure au premier exercice de la principale
        long brocante = createBook("Brocante");
        long bCourant = accountId(defaultsIn(brocante), "Compte courant");
        openExerciseIn(brocante, day(400));
        addIn(brocante, entry("INCOME", day(350), bCourant, "10.00", "Emplacements"));
        JsonNode plan = planOf(brocante);
        assertEquals(1, plan.get("blockers").size(), plan.toString());
        assertTrue(plan.get("blockers").get(0).asText().startsWith("1 écriture, datée du " + DAY.format(today().minusDays(350))
                + ", précède le premier exercice de la principale, qui commence le " + DAY.format(today().minusDays(300))), plan.toString());
        refused(brocante, payload("general", bCourant, courant));
        long bScope = scopeId(ok(send(in(post(URL + "/scopes"), brocante), bureau(), Map.of("name", "Vide-grenier"))), "Vide-grenier");

        // Type de compte absent de la principale
        long loto = createBook("Loto");
        JsonNode l = defaultsIn(loto);
        long lCourant = accountId(l, "Compte courant");
        long lCaisse = accountId(l, "Caisse");
        openExerciseIn(loto, day(200));
        addIn(loto, entry("INCOME", day(100), lCaisse, "30.00", "Cartons", "paymentMode", "ESPECES"));
        addIn(loto, entry("EXPENSE", day(90), lCourant, "12.00", "Lots"));
        send(delete(URL + "/accounts/" + caisse), bureau(), null).andExpect(status().isOk());
        plan = planOf(loto);
        assertEquals(1, plan.get("blockers").size(), plan.toString());
        assertTrue(plan.get("blockers").get(0).asText().contains("Caisse"), plan.toString());
        assertEquals(0, byId(plan.get("accounts"), lCaisse).get("targets").size());
        assertTrue(byId(plan.get("accounts"), lCaisse).get("suggested").isNull());
        refused(loto, payload("general", lCourant, courant, lCaisse, courant));
        caisse = accountId(ok(send(post(URL + "/accounts"), bureau(), Map.of("name", "Caisse", "kind", "CASH"))), "Caisse");
        assertEquals(0, planOf(loto).get("blockers").size());

        // Deux comptes du même type : il en faut autant dans la principale, et chacun va vers le sien
        send(in(post(URL + "/accounts"), loto), bureau(), Map.of("name", "Compte bis", "kind", "BANK")).andExpect(status().isOk());
        long lBis = accountId(overviewOf(loto), "Compte bis");
        addIn(loto, entry("EXPENSE", day(80), lBis, "5.00", "Frais"));
        plan = planOf(loto);
        assertEquals(1, plan.get("blockers").size(), plan.toString());
        long bis = accountId(ok(send(post(URL + "/accounts"), bureau(), Map.of("name", "Compte bis", "kind", "BANK"))), "Compte bis");
        plan = planOf(loto);
        assertEquals(0, plan.get("blockers").size(), plan.toString());
        assertEquals(courant, byId(plan.get("accounts"), lCourant).get("suggested").asLong());
        assertEquals(bis, byId(plan.get("accounts"), lBis).get("suggested").asLong());
        refused(loto, payload("general", lCourant, courant, lBis, courant, lCaisse, caisse));
        refused(loto, payload("general", lCourant, courant, lCaisse, caisse));
        refused(loto, payload("general", lCourant, bis, lBis, courant, lCaisse, 999999L));
        // Ni le compte ni le rattachement d'une autre comptabilité à part : seulement ceux de la principale
        refused(loto, payload("general", lCourant, bCourant, lBis, bis, lCaisse, caisse));
        refused(loto, payload("scope:" + bScope, lCourant, courant, lBis, bis, lCaisse, caisse));
        // Tous différents et tous connus, mais pas du même type : la caisse irait sur un compte bancaire
        refused(loto, payload("general", lCourant, courant, lBis, caisse, lCaisse, bis));
        // Rattachement inconnu, ou absent
        refused(loto, payload("bidule", lCourant, courant, lBis, bis, lCaisse, caisse));
        refused(loto, payload("scope:999999", lCourant, courant, lBis, bis, lCaisse, caisse));
        refused(loto, payload(null, lCourant, courant, lBis, bis, lCaisse, caisse));

        // Solde de départ non nul : jamais vers le fonctionnement général, qui n'a pas de solde de départ où le garder
        send(in(put(URL + "/accounts/" + lCourant), loto), bureau(), Map.of("openingBalance", new BigDecimal("150.00"))).andExpect(status().isOk());
        plan = planOf(loto);
        assertMoney("150.00", plan.get("opening"), "solde de départ à garder");
        assertFalse(choice(plan, "general").get("refusal").isNull());
        assertEquals("new", plan.get("suggestedScope").asText());
        refused(loto, payload("general", lCourant, courant, lBis, bis, lCaisse, caisse));

        // « Section Gym » : pas quand une autre comptabilité est celle de la Gym
        assertTrue(keys(plan).contains("gym"));
        long gym = ok(send(post(URL + "/books"), bureau(), Map.of("name", "Gym", "gym", true))).get("bookId").asLong();
        assertFalse(keys(planOf(loto)).contains("gym"));
        refused(loto, payload("gym", lCourant, courant, lBis, bis, lCaisse, caisse));
        assertTrue(keys(planOf(gym)).contains("gym"), "la comptabilité de la Gym, elle, peut y aller");

        // Solde de départ non nul et exercice clos dans la principale : le solde de départ d'un rattachement n'y bouge plus
        closeExercise(first, day(250));
        openExercise(null);
        plan = planOf(loto);
        assertEquals(1, plan.get("blockers").size(), plan.toString());
        assertTrue(plan.get("blockers").get(0).asText().contains("clos"), plan.toString());
        refused(loto, payload("new", lCourant, courant, lBis, bis, lCaisse, caisse));

        // Écriture datée dans un exercice clos de la principale
        long tombola = createBook("Tombola");
        long tCourant = accountId(defaultsIn(tombola), "Compte courant");
        openExerciseIn(tombola, day(290));
        addIn(tombola, entry("INCOME", day(280), tCourant, "7.00", "Billets"));
        plan = planOf(tombola);
        assertEquals(1, plan.get("blockers").size(), plan.toString());
        assertTrue(plan.get("blockers").get(0).asText().startsWith("1 écriture, datée du " + DAY.format(today().minusDays(280))
                + ", n'est dans aucun exercice ouvert de la principale"), plan.toString());
        refused(tombola, payload("general", tCourant, courant));
        // Deux écritures : l'une avant le premier exercice, l'autre dans l'exercice clos — deux raisons, chacune dite
        addIn(brocante, entry("EXPENSE", day(260), bCourant, "4.00", "Rubalise"));
        addIn(brocante, entry("EXPENSE", day(340), bCourant, "6.00", "Affiches"));
        plan = planOf(brocante);
        assertEquals(2, plan.get("blockers").size(), plan.toString());
        assertTrue(plan.get("blockers").get(0).asText().startsWith("2 écritures, datées du " + DAY.format(today().minusDays(350)) + " au "
                + DAY.format(today().minusDays(340)) + ", précèdent le premier exercice"), plan.toString());
        assertTrue(plan.get("blockers").get(1).asText().startsWith("1 écriture, datée du " + DAY.format(today().minusDays(260))), plan.toString());

        // Exercice clos dans la comptabilité à réunir : ses écritures ne changent plus par aucune route — la réunion
        // attend qu'un administrateur le rouvre
        long stage = createBook("Stage");
        long sCourant = accountId(defaultsIn(stage), "Compte courant");
        long sExercise = openExerciseIn(stage, day(240));
        long fee = addIn(stage, entry("INCOME", day(230), sCourant, "25.00", "Inscription"));
        ok(send(in(post(URL + "/exercises/" + sExercise + "/close"), stage), bureau(), Map.of("date", day(220))));
        plan = planOf(stage);
        assertEquals(1, plan.get("blockers").size(), plan.toString());
        assertTrue(plan.get("blockers").get(0).asText().startsWith("L'exercice « " + overviewOf(stage).get("exercise").get("label").asText()
                + " » de cette comptabilité est clos"), plan.toString());
        refused(stage, payload("general", sCourant, courant));
        ok(send(in(post(URL + "/exercises/" + sExercise + "/reopen"), stage), admin(), null));
        assertEquals(0, planOf(stage).get("blockers").size());
        JsonNode reunited = ok(send(post(URL + "/books/" + stage + "/merge"), bureau(), payload("general", sCourant, courant)));
        assertEquals(courant, byId(reunited.get("entries"), fee).get("accountId").asLong());

        // Droits, comptabilité inconnue
        mvc.perform(get(URL + "/books/" + loto + "/merge").with(membre())).andExpect(status().isForbidden());
        send(post(URL + "/books/" + loto + "/merge"), membre(), payload("new", lCourant, courant, lBis, bis, lCaisse, caisse)).andExpect(status().isForbidden());
        mvc.perform(get(URL + "/books/999999/merge").with(bureau())).andExpect(status().isNotFound());
        send(post(URL + "/books/999999/merge"), bureau(), payload("general")).andExpect(status().isNotFound());

        // Sans solde de départ, plus rien ne l'empêche : c'était bien la seule raison
        send(in(put(URL + "/accounts/" + lCourant), loto), bureau(), Map.of("openingBalance", BigDecimal.ZERO)).andExpect(status().isOk());
        assertEquals(0, planOf(loto).get("blockers").size());
        JsonNode merged = ok(send(post(URL + "/books/" + loto + "/merge"), bureau(), payload("general", lCourant, courant, lBis, bis, lCaisse, caisse)));
        assertFalse(names(merged.get("books")).contains("Loto"));
        assertEquals(4, merged.get("entries").size(), "les trois écritures de « Loto », après celle de « Stage »");
        assertMoney("30.00", byId(merged.get("accounts"), caisse).get("balance"), "caisse de la principale");
        assertMoney("-5.00", byId(merged.get("accounts"), bis).get("balance"), "second compte bancaire");
    }

    @Test
    void mergingIntoANewScope() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        // Principale sans aucun exercice : la réunion d'une comptabilité qui porte des écritures attend qu'il y en ait un
        long early = createBook("Vide-grenier");
        long eCourant = accountId(defaultsIn(early), "Compte courant");
        openExerciseIn(early, day(500));
        addIn(early, entry("INCOME", day(450), eCourant, "9.00", "Emplacements"));
        JsonNode waiting = planOf(early);
        assertEquals(1, waiting.get("blockers").size(), waiting.toString());
        assertTrue(waiting.get("blockers").get(0).asText().startsWith("La principale n'a aucun exercice"), waiting.toString());
        refused(early, payload("general", eCourant, courant));
        openExercise(day(400));

        // Vers un rattachement neuf, au nom de la comptabilité : il reçoit les écritures ; le solde de départ n'entre dans
        // aucun compte et ne s'affiche pas — il est gardé avec ce rattachement, qui ne suit pas son solde
        long kermesse = createBook("Kermesse");
        long kCourant = accountId(defaultsIn(kermesse), "Compte courant");
        send(in(put(URL + "/accounts/" + kCourant), kermesse), bureau(), Map.of("openingBalance", new BigDecimal("150.00"))).andExpect(status().isOk());
        openExerciseIn(kermesse, day(300));
        long stand = addIn(kermesse, entry("INCOME", day(200), kCourant, "80.00", "Stand de crêpes"));
        JsonNode plan = planOf(kermesse);
        assertEquals("new", plan.get("suggestedScope").asText());
        assertEquals("Nouveau rattachement « Kermesse »", choice(plan, "new").get("label").asText());
        assertEquals(0, plan.get("newScopes").size());
        JsonNode merged = ok(send(post(URL + "/books/" + kermesse + "/merge"), bureau(), payload("new", kCourant, courant)));
        assertEquals(List.of("Kermesse"), names(merged.get("scopes")));
        JsonNode share = scope(merged, "Kermesse");
        long shareId = share.get("id").asLong();
        assertFalse(share.get("tracked").asBoolean(), "la réunion ne coche pas « Suivre son solde »");
        assertTrue(share.get("opening").isNull() && share.get("balance").isNull(), "aucun solde affiché à part : " + share);
        assertMoney("150.00", share.get("openingBalance"), "solde de départ gardé avec le rattachement");
        assertEquals(shareId, byId(merged.get("entries"), stand).get("scopeId").asLong());
        assertMoney("80.00", byId(merged.get("accounts"), courant).get("balance"), "le solde de départ n'entre pas dans le compte");
        assertEquals(List.of(String.format(MERGED, "Kermesse"), String.format(PREPARED, "Kermesse")), history().subList(0, 2));
        // Le trésorier coche « Suivre son solde » : le solde part du solde de départ gardé, sans rien changer aux comptes
        share = scope(ok(send(put(URL + "/scopes/" + shareId), bureau(), Map.of("tracked", true))), "Kermesse");
        assertMoney("150.00", share.get("opening"), "solde au début de l'exercice");
        assertMoney("230.00", share.get("balance"), "solde suivi");
        assertMoney("80.00", byId(overview().get("accounts"), courant).get("balance"), "suivre un solde ne change pas un compte");

        // Sans solde de départ, vers le fonctionnement général : rien à créer, donc une seule action
        long brocante = createBook("Brocante");
        long bCourant = accountId(defaultsIn(brocante), "Compte courant");
        openExerciseIn(brocante, day(300));
        long pitch = addIn(brocante, entry("EXPENSE", day(100), bCourant, "15.00", "Barnum"));
        assertTrue(choice(planOf(brocante), "general").get("refusal").isNull());
        merged = ok(send(post(URL + "/books/" + brocante + "/merge"), bureau(), payload("general", bCourant, courant)));
        JsonNode moved = byId(merged.get("entries"), pitch);
        assertTrue(moved.get("scopeId").isNull() && moved.get("eventId").isNull() && !moved.get("gym").asBoolean(), moved.toString());
        assertTotals("0.00", "15.00", merged.get("summary").get("general"), "fonctionnement général");
        assertEquals(List.of("Kermesse"), names(merged.get("scopes")));
        assertEquals(String.format(MERGED, "Brocante"), history().get(0));
        assertNotEquals(String.format(PREPARED, "Brocante"), history().get(1));

        // Vers un rattachement de la principale, que le trésorier suit : il le reste, et les soldes de départ s'ajoutent ;
        // un rattachement suivi de la comptabilité réunie garde son suivi et son solde de départ, même sans écriture
        long tournoi = createBook("Tournoi");
        long tCourant = accountId(defaultsIn(tournoi), "Compte courant");
        send(in(put(URL + "/accounts/" + tCourant), tournoi), bureau(), Map.of("openingBalance", new BigDecimal("20.00"))).andExpect(status().isOk());
        long buvette = scopeId(ok(send(in(post(URL + "/scopes"), tournoi), bureau(), Map.of("name", "Buvette"))), "Buvette");
        ok(send(in(put(URL + "/scopes/" + buvette), tournoi), bureau(), Map.of("tracked", true, "openingBalance", new BigDecimal("5.00"))));
        openExerciseIn(tournoi, day(300));
        addIn(tournoi, entry("INCOME", day(90), tCourant, "40.00", "Inscriptions"));
        plan = planOf(tournoi);
        assertEquals(List.of("gym", "general", "scope:" + shareId, "new"), keys(plan));
        assertEquals("new", plan.get("suggestedScope").asText());
        assertEquals(List.of("Buvette"), texts(plan.get("newScopes")));
        merged = ok(send(post(URL + "/books/" + tournoi + "/merge"), bureau(), payload("scope:" + shareId, tCourant, courant)));
        assertTrue(scope(merged, "Kermesse").get("tracked").asBoolean(), "un rattachement déjà suivi le reste");
        assertMoney("170.00", scope(merged, "Kermesse").get("openingBalance"), "soldes de départ ajoutés");
        assertMoney("290.00", scope(merged, "Kermesse").get("balance"), "solde suivi après la seconde réunion");
        assertTrue(scope(merged, "Buvette").get("tracked").asBoolean());
        assertMoney("5.00", scope(merged, "Buvette").get("openingBalance"), "solde de départ du rattachement repris");

        // Une comptabilité qui porte le nom d'un rattachement de la principale : c'est lui qui est proposé
        long homonym = createBook("kermesse");
        plan = planOf(homonym);
        assertEquals("scope:" + shareId, plan.get("suggestedScope").asText());
        assertFalse(keys(plan).contains("new"));
        assertEquals(0, plan.get("entryCount").asInt());
        // Une comptabilité dont le nom commence par « Gym », sans que sa case soit cochée : la « Section Gym » est proposée
        long gymnastique = createBook("Gymnastique");
        assertEquals("gym", planOf(gymnastique).get("suggestedScope").asText());
        // Réunie vers la « Section Gym » : le compte courant reçoit ses recettes et ses dépenses, pas son solde de départ,
        // et rien ne s'affiche à part
        long gCourant = accountId(defaultsIn(gymnastique), "Compte courant");
        send(in(put(URL + "/accounts/" + gCourant), gymnastique), bureau(), Map.of("openingBalance", new BigDecimal("500.00"))).andExpect(status().isOk());
        openExerciseIn(gymnastique, day(300));
        addIn(gymnastique, entry("INCOME", day(60), gCourant, "300.00", "Cotisations"));
        addIn(gymnastique, entry("EXPENSE", day(50), gCourant, "120.00", "Salaire"));
        assertMoney("105.00", byId(overview().get("accounts"), courant).get("balance"), "compte courant avant la réunion");
        merged = ok(send(post(URL + "/books/" + gymnastique + "/merge"), bureau(), payload("gym", gCourant, courant)));
        assertMoney("285.00", byId(merged.get("accounts"), courant).get("balance"), "compte courant : recettes et dépenses de la Gym en plus");
        assertMoney("0.00", byId(merged.get("accounts"), courant).get("openingBalance"), "solde de départ du compte courant inchangé");
        JsonNode section = merged.get("gymScope");
        assertFalse(section.get("tracked").asBoolean(), "la réunion ne coche pas « Suivre son solde »");
        assertTrue(section.get("opening").isNull() && section.get("balance").isNull(), "aucun solde de la Gym affiché : " + section);
        assertTotals("300.00", "120.00", merged.get("summary").get("gym"), "Section Gym");
        // « Suivre son solde », coché par le trésorier : le solde de la Gym part de son solde de départ, gardé
        section = ok(send(put(URL + "/scopes/gym"), bureau(), Map.of("tracked", true))).get("gymScope");
        assertMoney("500.00", section.get("opening"), "solde de la Gym au début de l'exercice");
        assertMoney("680.00", section.get("balance"), "solde de la Gym");
        assertMoney("285.00", byId(overview().get("accounts"), courant).get("balance"), "suivre un solde ne change pas un compte");
        // Décoché : plus rien à part, et le solde de départ reste gardé
        section = ok(send(put(URL + "/scopes/gym"), bureau(), Map.of("tracked", false))).get("gymScope");
        assertTrue(section.get("balance").isNull(), section.toString());
        assertMoney("500.00", section.get("openingBalance"), "solde de départ toujours gardé");

        // Vers un rattachement de la principale que personne ne suit : il le reste, le solde de départ gardé avec lui
        long loto = addScope("Loto");
        long loterie = createBook("Loterie");
        long lCourant = accountId(defaultsIn(loterie), "Compte courant");
        send(in(put(URL + "/accounts/" + lCourant), loterie), bureau(), Map.of("openingBalance", new BigDecimal("30.00"))).andExpect(status().isOk());
        openExerciseIn(loterie, day(300));
        addIn(loterie, entry("INCOME", day(40), lCourant, "12.00", "Grilles"));
        merged = ok(send(post(URL + "/books/" + loterie + "/merge"), bureau(), payload("scope:" + loto, lCourant, courant)));
        assertFalse(scope(merged, "Loto").get("tracked").asBoolean(), "un rattachement non suivi le reste");
        assertTrue(scope(merged, "Loto").get("balance").isNull(), scope(merged, "Loto").toString());
        assertMoney("30.00", scope(merged, "Loto").get("openingBalance"), "solde de départ gardé avec le rattachement choisi");
        assertMoney("12.00", scope(merged, "Loto").get("income"), "recettes du rattachement choisi");

        // Le rattachement choisi est aussi celui que la comptabilité réunie suivait, sous le même nom : déjà là dans la
        // principale, non suivi, il devient suivi comme elle le voulait — et son solde compte alors les deux soldes de départ
        long tirage = addScope("Tirage");
        long tombola = createBook("Tombola");
        long oCourant = accountId(defaultsIn(tombola), "Compte courant");
        send(in(put(URL + "/accounts/" + oCourant), tombola), bureau(), Map.of("openingBalance", new BigDecimal("8.00"))).andExpect(status().isOk());
        long oTirage = scopeId(ok(send(in(post(URL + "/scopes"), tombola), bureau(), Map.of("name", "tirage"))), "tirage");
        ok(send(in(put(URL + "/scopes/" + oTirage), tombola), bureau(), Map.of("tracked", true, "openingBalance", new BigDecimal("7.00"))));
        openExerciseIn(tombola, day(300));
        addIn(tombola, entry("INCOME", day(30), oCourant, "5.00", "Billets"));
        plan = planOf(tombola);
        assertEquals(0, plan.get("newScopes").size(), "« tirage » est retrouvé dans la principale, sans tenir compte de la casse");
        merged = ok(send(post(URL + "/books/" + tombola + "/merge"), bureau(), payload("scope:" + tirage, oCourant, courant)));
        assertTrue(scope(merged, "Tirage").get("tracked").asBoolean(), "le rattachement que la comptabilité réunie suivait est suivi");
        assertMoney("15.00", scope(merged, "Tirage").get("openingBalance"), "solde de départ des comptes et du rattachement suivi");
        assertMoney("20.00", scope(merged, "Tirage").get("balance"), "solde suivi");
        assertMoney("302.00", byId(merged.get("accounts"), courant).get("balance"), "les soldes de départ n'entrent jamais dans le compte");
    }

    private JsonNode planOf(long bookId) throws Exception {
        return ok(mvc.perform(get(URL + "/books/" + bookId + "/merge").with(bureau())));
    }

    /** Corps d'une réunion : le rattachement choisi, puis des paires « compte de la comptabilité, compte de la principale ». */
    private static Map<String, Object> payload(String scope, long... accounts) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (scope != null) {
            body.put("scope", scope);
        }
        Map<String, Long> moves = new LinkedHashMap<>();
        for (int i = 0; i + 1 < accounts.length; i += 2) {
            moves.put(String.valueOf(accounts[i]), accounts[i + 1]);
        }
        body.put("accounts", moves);
        return body;
    }

    /** La réunion est refusée (400 ou 409), et rien n'a changé dans la comptabilité. */
    private void refused(long bookId, Map<String, Object> payload) throws Exception {
        String before = accountingState();
        int status = statusOf(post(URL + "/books/" + bookId + "/merge"), bureau(), payload);
        assertTrue(status == 400 || status == 409, "réunion refusée attendue, reçu " + status);
        assertEquals(before, accountingState(), "un refus ne change rien");
    }

    private static List<String> keys(JsonNode plan) {
        List<String> keys = new ArrayList<>();
        plan.get("scopes").forEach(choice -> keys.add(choice.get("key").asText()));
        return keys;
    }

    private static JsonNode choice(JsonNode plan, String key) {
        for (JsonNode choice : plan.get("scopes")) {
            if (key.equals(choice.get("key").asText())) {
                return choice;
            }
        }
        throw new AssertionError("choix « " + key + " » absent de " + plan.get("scopes"));
    }

    private static List<String> texts(JsonNode list) {
        List<String> texts = new ArrayList<>();
        list.forEach(item -> texts.add(item.asText()));
        return texts;
    }
}
