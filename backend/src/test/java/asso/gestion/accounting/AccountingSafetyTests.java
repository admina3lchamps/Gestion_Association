package asso.gestion.accounting;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Comptabilité, Historique et sauvegarde : rien de confidentiel dans l'Historique, annulation par l'auteur arrêtée aux
 * exercices clos, fichier de sauvegarde en clair et base rechiffrée à l'import.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(InMemoryReceiptStore.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountingSafetyTests extends AccountingTestSupport {

    private static final List<String> TABLES = List.of("accounting_accounts", "accounting_categories", "accounting_exercises",
            "accounting_entries", "accounting_attachments");

    private String detail(String label) throws Exception {
        return change(label).get("details").get(0).asText();
    }

    @Test
    void historyShowsNothingConfidential() throws Exception {
        enable();
        JsonNode start = overview();
        long courant = accountId(start, "Compte courant");
        long caisse = accountId(start, "Caisse");
        long achats = categoryId(start, "Achats");
        long divers = categoryId(start, "Divers");
        send(put(URL + "/accounts/" + courant), bureau(), Map.of("openingBalance", new BigDecimal("1234.56"))).andExpect(status().isOk());
        long first = openExercise(day(400));
        long expense = add(entry("EXPENSE", day(300), courant, "84.37", "Lots du loto", "categoryId", achats, "party", "Bazar du centre",
                "reference", "FAC-778"));

        // Ni les libellés de l'Historique, ni ses détails, ni ses lignes en base ne portent un montant ou un texte saisi
        String shown = changes().toString();
        String stored = jdbc.queryForList("SELECT before_json, after_json FROM change_log_row").toString()
                + jdbc.queryForList("SELECT label FROM change_log");
        for (String secret : List.of("Lots du loto", "84.37", "Bazar du centre", "FAC-778", "1234.56")) {
            assertFalse(shown.contains(secret), "Historique affiché : " + secret);
            assertFalse(stored.contains(secret), "Historique en base : " + secret);
        }
        List<String> labels = history();
        assertTrue(labels.containsAll(List.of("Comptabilité : ajout d'une dépense", "Comptabilité : compte « Compte courant » modifié",
                "Comptabilité : comptes et natures de départ", "Comptabilité ouverte au bureau")), labels.toString());
        assertTrue(labels.stream().anyMatch(l -> l.startsWith("Comptabilité : ouverture de l'exercice « ")), labels.toString());
        JsonNode added = change("Comptabilité : ajout d'une dépense");
        assertTrue(added.get("requiresBureau").asBoolean(), "annulation réservée au bureau");
        assertEquals(1, added.get("inserts").asInt());
        assertEquals("Ajout — Écriture comptable du « " + day(300) + " »", added.get("details").get(0).asText());
        assertEquals("Modification — Compte comptable « Compte courant » (solde de départ : (vide) → ••••)",
                detail("Comptabilité : compte « Compte courant » modifié"));
        String opened = change(labels.stream().filter(l -> l.startsWith("Comptabilité : ouverture")).findFirst().orElseThrow())
                .get("details").get(0).asText();
        assertTrue(opened.startsWith("Ajout — Exercice comptable « "), opened);

        // Un champ modifié seul : le détail ne dit pas que les autres ont changé (une valeur rechiffrée paraîtrait modifiée)
        send(put(URL + "/entries/" + expense), bureau(), entry("EXPENSE", day(300), courant, "84.37", "Lots de la tombola", "categoryId", achats,
                "party", "Bazar du centre", "reference", "FAC-778")).andExpect(status().isOk());
        assertEquals("Modification — Écriture comptable du « " + day(300) + " » (libellé : •••• → ••••)",
                detail("Comptabilité : modification d'une dépense"));
        send(put(URL + "/accounts/" + courant), bureau(), Map.of("name", "Compte chèques")).andExpect(status().isOk());
        assertEquals("Modification — Compte comptable « Compte chèques » (nom : « Compte courant » → « Compte chèques »)",
                detail("Comptabilité : compte « Compte courant » modifié"));
        // Compte et nature : désignés par leur nom
        send(put(URL + "/entries/" + expense), bureau(), entry("EXPENSE", day(300), caisse, "84.37", "Lots de la tombola", "categoryId", divers,
                "party", "Bazar du centre", "reference", "FAC-778")).andExpect(status().isOk());
        assertEquals("Modification — Écriture comptable du « " + day(300) + " » (compte : « Compte chèques » → « Caisse » ; "
                + "nature : « Achats » → « Divers »)", detail("Comptabilité : modification d'une dépense"));
        send(put(URL + "/entries/" + expense + "/reconciled"), bureau(), Map.of("reconciled", true)).andExpect(status().isOk());
        assertEquals("Modification — Écriture comptable du « " + day(300) + " » (pointé : non → oui)", detail("Comptabilité : écriture pointée"));
        // Clôture : dates de l'exercice nommées pour ce qu'elles sont
        closeExercise(first, day(100));
        String closed = change(history().stream().filter(l -> l.startsWith("Comptabilité : clôture")).findFirst().orElseThrow())
                .get("details").get(0).asText();
        assertTrue(closed.contains("clôturé : non → oui") && closed.contains("fin (assemblée générale) : (vide) → « " + day(100) + " »"), closed);
        ok(send(post(URL + "/exercises/" + first + "/reopen"), admin(), null));

        // « Annuler » par l'auteur, action après action
        JsonNode last = lastOwn();
        assertEquals("Comptabilité : écriture pointée", last.get("label").asText());
        undoOwn(last.get("id").asLong()).andExpect(status().isOk());
        assertFalse(byId(overview(first).get("entries"), expense).get("reconciled").asBoolean());
        JsonNode previous = lastOwn();
        assertEquals("Comptabilité : modification d'une dépense", previous.get("label").asText());
        undoOwn(previous.get("id").asLong()).andExpect(status().isOk());
        JsonNode restored = byId(overview(first).get("entries"), expense);
        assertEquals(courant, restored.get("accountId").asLong());
        assertEquals(achats, restored.get("categoryId").asLong());
        assertEquals("Lots de la tombola", restored.get("label").asText());
        assertMoney("84.37", restored.get("amount"), "montant après annulation");

        // Ni un simple membre, ni l'action d'un autre ; l'Historique est aux administrateurs, qui y annulent tout
        mvc.perform(get("/api/changes").with(membre())).andExpect(status().isForbidden());
        mvc.perform(get("/api/changes").with(bureau())).andExpect(status().isForbidden());
        long creation = added.get("id").asLong();
        mvc.perform(post("/api/my-changes/" + creation + "/undo").with(membre()).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(post("/api/changes/" + creation + "/undo").param("force", "true").with(admin()).with(csrf())).andExpect(status().isOk());
        assertEquals(0, overview(first).get("entries").size());
        assertMoney("1234.56", byId(overview(first).get("accounts"), courant).get("balance"), "solde après annulation de la dépense");
    }

    @Test
    void ownUndoStopsAtClosedExercises() throws Exception {
        enable();
        JsonNode start = overview();
        long courant = accountId(start, "Compte courant");
        long cheques = accountId(start, "Chèques à déposer");
        long first = openExercise(day(400));
        String name = overview(first).get("exercise").get("label").asText();
        long expense = add(entry("EXPENSE", day(300), courant, "20.00", "Timbres"));
        long cheque = add(entry("INCOME", day(299), cheques, "15.00", "Cotisation", "paymentMode", "CHEQUE"));
        send(put(URL + "/entries/" + expense), bureau(), entry("EXPENSE", day(300), courant, "25.00", "Timbres")).andExpect(status().isOk());
        long edit = lastChangeId();
        send(put(URL + "/accounts/" + courant), bureau(), Map.of("openingBalance", new BigDecimal("500.00"))).andExpect(status().isOk());
        long opening = lastChangeId();
        uploadTicket(expense).andExpect(status().isOk());
        long receipt = lastChangeId();

        // Exercice : son nom se défait ; sa date de début se corrige dans sa fenêtre, pas par « Annuler »
        send(put(URL + "/exercises/" + first), bureau(), Map.of("startDate", day(410))).andExpect(status().isOk());
        undoOwn(lastChangeId()).andExpect(status().isConflict());
        send(put(URL + "/exercises/" + first), bureau(), Map.of("label", "Exercice A")).andExpect(status().isOk());
        JsonNode renaming = lastOwn();
        assertEquals("Comptabilité : exercice « " + name + " » modifié", renaming.get("label").asText());
        undoOwn(renaming.get("id").asLong()).andExpect(status().isOk());
        assertEquals(name, overview(first).get("exercise").get("label").asText());
        assertEquals(day(410), overview(first).get("exercise").get("startDate").asText());

        // Écriture datée après l'assemblée générale : elle attend l'exercice suivant, et ne se défait plus tant qu'il n'est
        // pas ouvert. La clôture, elle, se défait par son auteur (erreur de date) tant qu'aucun exercice ne la suit
        add(entry("INCOME", day(50), courant, "3.00", "Après l'AG"));
        long waiting = lastChangeId();
        closeExercise(first, day(100));
        undoOwn(waiting).andExpect(status().isConflict());
        assertEquals(1, overview(first).get("waiting").asInt());
        JsonNode closing = lastOwn();
        assertTrue(closing.get("label").asText().startsWith("Comptabilité : clôture de l'exercice"), closing.toString());
        undoOwn(closing.get("id").asLong()).andExpect(status().isOk());
        assertFalse(overview(first).get("exercise").get("closed").asBoolean());
        assertTrue(overview(first).get("exercise").get("endDate").isNull());
        undoOwn(waiting).andExpect(status().isOk());
        assertEquals(List.of(cheque, expense), ids(overview(first).get("entries")));
        closeExercise(first, day(100));
        long closed = lastChangeId();

        // Exercice clos : ni l'écriture, ni son justificatif, ni le solde de départ ne se défont par « Annuler »
        for (long id : List.of(edit, opening, receipt)) {
            undoOwn(id).andExpect(status().isConflict()).andExpect(jsonPath("$.message").value(containsString("exercice clos")));
        }
        JsonNode frozen = overview(first);
        assertMoney("25.00", byId(frozen.get("entries"), expense).get("amount"), "montant inchangé");
        assertEquals(1, byId(frozen.get("entries"), expense).get("attachments").size());
        assertMoney("500.00", byId(frozen.get("accounts"), courant).get("openingBalance"), "solde de départ inchangé");
        assertEquals(closed, lastOwn().get("id").asLong(), "« Annuler » propose l'action d'avant qui se défait encore");

        // Le pointage d'une écriture d'un exercice clos se défait
        send(put(URL + "/entries/" + expense + "/reconciled"), bureau(), Map.of("reconciled", true)).andExpect(status().isOk());
        JsonNode pointed = lastOwn();
        assertEquals("Comptabilité : écriture pointée", pointed.get("label").asText());
        undoOwn(pointed.get("id").asLong()).andExpect(status().isOk());
        assertFalse(byId(overview(first).get("entries"), expense).get("reconciled").asBoolean());

        // L'ouverture de l'exercice suivant se défait tant qu'il est vide ; sa suppression ne se défait pas (on le rouvre)
        openExercise(null);
        JsonNode opened = lastOwn();
        assertTrue(opened.get("label").asText().startsWith("Comptabilité : ouverture de l'exercice"), opened.toString());
        undoOwn(opened.get("id").asLong()).andExpect(status().isOk());
        assertEquals(1, overview().get("exercises").size());
        long mistaken = openExercise(null);
        send(delete(URL + "/exercises/" + mistaken), bureau(), null).andExpect(status().isOk());
        undoOwn(lastChangeId()).andExpect(status().isConflict());
        assertEquals(1, overview().get("exercises").size());
        long second = openExercise(null);
        long reopening = lastChangeId();
        // Exercice suivant ouvert : la clôture du précédent ne se défait plus par « Annuler » (rouvrir : administrateurs)
        undoOwn(closed).andExpect(status().isConflict());
        assertTrue(overview(first).get("exercise").get("closed").asBoolean());
        // Remise, dans l'exercice ouvert, d'un chèque de l'exercice clos : elle se défait (seul le lien du chèque change)…
        send(post(URL + "/deposits"), bureau(), Map.of("date", day(50), "toAccountId", courant, "chequeIds", List.of(cheque))).andExpect(status().isOk());
        JsonNode deposit = lastOwn();
        assertEquals("Comptabilité : remise de chèques", deposit.get("label").asText());
        // … mais plus l'ouverture de l'exercice, qui porte maintenant une écriture
        undoOwn(reopening).andExpect(status().isConflict());
        assertEquals(2, overview().get("exercises").size());
        undoOwn(deposit.get("id").asLong()).andExpect(status().isOk());
        assertTrue(byId(overview(first).get("entries"), cheque).get("depositId").isNull());
        assertEquals(0, overview(second).get("entries").size());

        // La comptabilité ne suit pas les saisons de l'application : une écriture rattachée à un événement d'une saison
        // terminée se défait comme les autres
        long old = event(season(2001), "Fête d'autrefois");
        add(entry("EXPENSE", day(40), courant, "9.00", "Facture tardive", "eventId", old));
        JsonNode late = lastOwn();
        assertEquals("Comptabilité : ajout d'une dépense", late.get("label").asText());
        undoOwn(late.get("id").asLong()).andExpect(status().isOk());
        assertEquals(0, overview(second).get("entries").size());

        // L'Historique des administrateurs garde la main, exercice clos compris
        mvc.perform(post("/api/changes/" + edit + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        assertMoney("20.00", byId(overview(first).get("entries"), expense).get("amount"), "annulé par un administrateur");
        // Un administrateur défait sa réouverture : l'exercice est de nouveau clos, à la même date
        ok(send(post(URL + "/exercises/" + first + "/reopen"), admin(), null));
        mvc.perform(post("/api/my-changes/" + lastChangeId() + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        JsonNode again = overview(first).get("exercise");
        assertTrue(again.get("closed").asBoolean());
        assertEquals(day(100), again.get("endDate").asText());
    }

    /**
     * Défaire une réouverture, c'est reclôturer l'exercice : comme une clôture, cela ne se fait ni avec une dépense en
     * attente ou en cours dedans (elle n'est comptée nulle part : un exercice clos n'en contient jamais), ni derrière un
     * exercice précédent resté ouvert.
     */
    @Test
    void undoingAReopeningClosesTheExerciseUnderTheRulesOfAClosure() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        long first = openExercise(day(400));
        add(entry("EXPENSE", day(300), courant, "20.00", "Timbres"));
        closeExercise(first, day(100));

        // Un administrateur rouvre l'exercice ; un membre du bureau y saisit une dépense en attente
        ok(send(post(URL + "/exercises/" + first + "/reopen"), admin(), null));
        long reopening = lastChangeId();
        long waiting = add(entry("EXPENSE", day(200), courant, "150.00", "Réparation du four", "pending", "ATTENTE"));
        // La réouverture ne se défait plus : l'exercice se retrouverait clos avec cette dépense dedans
        undoAsAdmin(reopening).andExpect(status().isConflict()).andExpect(jsonPath("$.message").value(containsString("en attente ou en cours")));
        assertFalse(overview(first).get("exercise").get("closed").asBoolean());
        // Une dépense en attente datée du jour de la clôture ou après n'y change rien : elle attend l'exercice suivant
        send(put(URL + "/entries/" + waiting), bureau(), entry("EXPENSE", day(100), courant, "150.00", "Réparation du four", "pending", "ATTENTE"))
                .andExpect(status().isOk());
        undoAsAdmin(reopening).andExpect(status().isOk());
        JsonNode again = overview(first).get("exercise");
        assertTrue(again.get("closed").asBoolean());
        assertEquals(day(100), again.get("endDate").asText());

        // Deux exercices clos, rouverts l'un après l'autre (le dernier d'abord) : la réouverture du second ne se défait
        // pas tant que le premier est ouvert — un exercice ne se clôt pas derrière un exercice resté ouvert
        long second = openExercise(null);
        send(delete(URL + "/entries/" + waiting), bureau(), null).andExpect(status().isOk());
        closeExercise(second, day(50));
        ok(send(post(URL + "/exercises/" + second + "/reopen"), admin(), null));
        long secondReopened = lastChangeId();
        ok(send(post(URL + "/exercises/" + first + "/reopen"), admin(), null));
        long firstReopened = lastChangeId();
        undoAsAdmin(secondReopened).andExpect(status().isConflict()).andExpect(jsonPath("$.message").value(containsString("exercice précédent")));
        assertFalse(overview(second).get("exercise").get("closed").asBoolean());
        // Dans l'ordre — la dernière réouverture d'abord — elles se défont toutes les deux
        undoAsAdmin(firstReopened).andExpect(status().isOk());
        undoAsAdmin(secondReopened).andExpect(status().isOk());
        assertTrue(overview(first).get("exercise").get("closed").asBoolean());
        assertTrue(overview(second).get("exercise").get("closed").asBoolean());
        assertEquals(day(50), overview(second).get("exercise").get("endDate").asText());
    }

    private org.springframework.test.web.servlet.ResultActions undoAsAdmin(long changeId) throws Exception {
        return mvc.perform(post("/api/my-changes/" + changeId + "/undo").with(admin()).with(csrf()));
    }

    private JsonNode importFile(JsonNode file, int expectedStatus) throws Exception {
        String body = mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(file.toString())).andExpect(status().is(expectedStatus)).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(body);
    }

    private int rows(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    @Test
    void backupCarriesClearValuesAndTheDatabaseStaysEncrypted() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        send(put(URL + "/accounts/" + courant), bureau(), Map.of("openingBalance", new BigDecimal("1000.00"))).andExpect(status().isOk());
        long first = openExercise(day(400));
        long expense = add(entry("EXPENSE", day(300), courant, "84.30", "Lots du loto", "party", "Bazar", "reference", "FAC-1"));
        uploadTicket(expense).andExpect(status().isOk());
        closeExercise(first, day(100));
        // Ouverte au bureau, onglet masqué sur smartphone : l'état que le fichier doit rendre tel quel
        mask("mobile", true);

        // Le fichier (administrateurs) porte la comptabilité en clair, comme les mots de passe de l'Administratif
        ObjectNode file = (ObjectNode) json.readTree(mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        JsonNode tables = file.get("tables");
        JsonNode exported = tables.get("accounting_entries").get(0);
        assertEquals("84.30", exported.get("amount_enc").asText());
        assertEquals("Lots du loto", exported.get("label_enc").asText());
        assertEquals("Bazar", exported.get("party_enc").asText());
        assertEquals("FAC-1", exported.get("reference_enc").asText());
        assertEquals("1000.00", byId(tables.get("accounting_accounts"), courant).get("opening_enc").asText());
        assertEquals(List.of(5, 11, 1, 1, 1), TABLES.stream().map(t -> tables.get(t).size()).toList());

        // Import : tout revient, rechiffré en base ; les compteurs d'identifiants repartent après les lignes importées
        openExercise(null);
        add(entry("EXPENSE", day(50), courant, "1.00", "Après l'export"));
        importFile(file, 200);
        assertEquals(List.of(5, 11, 1, 1, 1), TABLES.stream().map(this::rows).toList());
        Map<String, Object> row = jdbc.queryForMap("SELECT amount_enc, label_enc, party_enc, reference_enc FROM accounting_entries WHERE id = ?", expense);
        row.forEach((column, value) -> assertTrue(String.valueOf(value).startsWith("enc:v1:"), column + " rechiffré : " + value));
        assertTrue(jdbc.queryForObject("SELECT opening_enc FROM accounting_accounts WHERE id = ?", String.class, courant).startsWith("enc:v1:"));
        JsonNode back = overview(first);
        assertTrue(back.get("exercise").get("closed").asBoolean());
        assertMoney("915.70", byId(back.get("accounts"), courant).get("balance"), "solde après l'import");
        JsonNode entry = byId(back.get("entries"), expense);
        assertEquals("Lots du loto", entry.get("label").asText());
        assertEquals("Bazar", entry.get("party").asText());
        assertEquals(1, entry.get("attachments").size());
        long second = openExercise(null);
        assertTrue(second > first);
        assertTrue(add(entry("EXPENSE", day(50), courant, "2.00", "Après l'import")) > expense);

        // Fichier retouché à la main : montant illisible, texte qui imite une valeur chiffrée — refusés, rien ne change
        ObjectNode broken = file.deepCopy();
        ((ObjectNode) broken.get("tables").get("accounting_entries").get(0)).put("amount_enc", "beaucoup");
        assertTrue(importFile(broken, 400).get("message").asText().contains("comptabilité"));
        ObjectNode disguised = file.deepCopy();
        ((ObjectNode) disguised.get("tables").get("accounting_entries").get(0)).put("label_enc", "enc:v1:AAAA");
        importFile(disguised, 400);
        ObjectNode balance = file.deepCopy();
        ((ObjectNode) byId(balance.get("tables").get("accounting_accounts"), courant)).put("opening_enc", "mille");
        importFile(balance, 400);
        assertEquals(2, rows("accounting_entries"));
        assertEquals(2, rows("accounting_exercises"));

        // Valeur illisible en base (clé de chiffrement remplacée) : l'écran de son exercice dit pourquoi ; importer une
        // sauvegarde rétablit tout
        jdbc.update("UPDATE accounting_entries SET label_enc = ? WHERE id = ?", "enc:v1:" + "A".repeat(44), expense);
        mvc.perform(get(URL).param("exerciseId", String.valueOf(first)).with(bureau())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("illisible")));
        // La refermer au bureau puis la lui rouvrir reste possible : ce réglage ne lit aucune valeur chiffrée
        jdbc.update("UPDATE accounting_accounts SET opening_enc = ? WHERE id = ?", "enc:v1:" + "A".repeat(44), courant);
        close();
        mvc.perform(get(URL).with(bureau())).andExpect(status().isForbidden());
        enable();
        assertEquals(5, rows("accounting_accounts"));
        // L'import rend aussi l'état du fichier : ouverte au bureau, onglet masqué sur smartphone seulement
        importFile(file, 200);
        JsonNode restored = ok(mvc.perform(get("/api/settings").with(membre())));
        assertTrue(restored.get("accountingEnabled").asBoolean());
        assertEquals("[]", restored.get("hiddenNav").toString());
        assertEquals("[\"bureau:accounting\"]", restored.get("hiddenNavMobile").toString());
        assertEquals("Lots du loto", byId(overview(first).get("entries"), expense).get("label").asText());

        // Fichier d'avant la comptabilité : ni tables ni réglage — tout est vide, la comptabilité est éteinte, rien ne plante
        ObjectNode former = file.deepCopy();
        TABLES.forEach(((ObjectNode) former.get("tables"))::remove);
        ArrayNode settings = (ArrayNode) former.get("tables").get("app_settings");
        for (int i = settings.size() - 1; i >= 0; i--) {
            if ("accounting_enabled".equals(settings.get(i).get("setting_key").asText())) {
                settings.remove(i);
            }
        }
        importFile(former, 200);
        assertEquals(List.of(0, 0, 0, 0, 0), TABLES.stream().map(this::rows).toList());
        assertFalse(ok(mvc.perform(get("/api/settings").with(membre()))).get("accountingEnabled").asBoolean());
        mvc.perform(get(URL).with(bureau())).andExpect(status().isForbidden());
        enable();
        assertEquals(5, overview().get("accounts").size());
        assertTrue(overview().get("exercise").isNull());
    }
}
