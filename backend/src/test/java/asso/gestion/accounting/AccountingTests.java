package asso.gestion.accounting;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertAll;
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
 * Comptabilité du bureau ({@code /api/accounting}) : ouverture au bureau par un administrateur (affichage de son
 * onglet), droits, comptes et natures, exercices ouverts et clos à la main, écritures et soldes d'un exercice à
 * l'autre, chèques et remises.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountingTests extends AccountingTestSupport {

    private static final List<String> ACCOUNTS = List.of("Compte courant", "Livret A", "Parts sociales", "Caisse", "Chèques à déposer");
    private static final List<String> NATURES = List.of("Cotisations", "Subventions", "Dons", "Ventes et recettes d'activité", "Achats",
            "Locations", "Assurance", "Frais bancaires", "Salaires et charges", "Intérêts", "Divers");

    @Test
    void accessAndSetup() throws Exception {
        // Fermée à qui n'est pas du bureau ; au départ elle n'est pas ouverte au bureau : seuls les administrateurs y entrent
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
        mvc.perform(post(URL + "/categories").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"X\"}"))
                .andExpect(status().isUnauthorized());
        // Le bureau en lit la raison (son écran resté ouvert la lui dit) ; un simple membre, refusé avant par la règle
        // d'accès, n'en apprend rien ; un administrateur la lit, encore vide
        mvc.perform(get(URL).with(membre())).andExpect(status().isForbidden()).andExpect(jsonPath("$.message").doesNotExist());
        mvc.perform(get(URL).with(bureau())).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("La comptabilité n'est pas ouverte au bureau"));
        send(post(URL + "/categories"), bureau(), Map.of("name", "Buvette")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("La comptabilité n'est pas ouverte au bureau"));
        assertEquals(0, ok(mvc.perform(get(URL).with(admin()))).get("accounts").size());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_categories", Integer.class));
        assertFalse(ok(mvc.perform(get("/api/settings").with(membre()))).get("accountingEnabled").asBoolean());
        // Ce refus, attendu (l'écran d'un membre du bureau, ouvert avant qu'elle soit refermée, en produit), n'entre pas dans
        // ses « refus répétés », qui feraient prévenir les administrateurs ; celui d'un simple membre, si
        String refusals = "SELECT COUNT(*) FROM member_activity WHERE kind = 'REFUSAL' AND username = ?";
        assertEquals(0, jdbc.queryForObject(refusals, Integer.class, "bureau"));
        assertEquals(1, jdbc.queryForObject(refusals, Integer.class, "membre"));

        // Seul un administrateur l'ouvre au bureau, en affichant son onglet : comptes et natures de départ, puisqu'elle
        // est encore vide
        send(put("/api/settings"), bureau(), Map.of("navMask", Map.of("device", "desktop", "key", "bureau:accounting", "hidden", false)))
                .andExpect(status().isForbidden());
        assertFalse(ok(mvc.perform(get("/api/settings").with(membre()))).get("accountingEnabled").asBoolean());
        enable();
        assertTrue(ok(mvc.perform(get("/api/settings").with(membre()))).get("accountingEnabled").asBoolean());
        mvc.perform(get(URL).with(membre())).andExpect(status().isForbidden());
        JsonNode start = overview();
        assertEquals(ACCOUNTS, names(start.get("accounts")));
        assertEquals(List.of("BANK", "SAVINGS", "SHARES", "CASH", "CHEQUES"),
                start.get("accounts").findValuesAsString("kind"));
        assertEquals(NATURES, names(start.get("categories")));
        assertEquals(0, start.get("entries").size());
        // Aucun exercice encore : rien ne se saisit, un exercice peut être ouvert à la date voulue
        assertTrue(start.get("exercise").isNull());
        assertEquals(0, start.get("exercises").size());
        assertFalse(start.get("editable").asBoolean());
        assertTrue(start.get("canOpen").asBoolean());
        assertTrue(start.get("nextStart").isNull());
        int year = today().getYear();
        assertEquals(year + "–" + (year + 1), start.get("nextLabel").asText());
        mvc.perform(get(URL).param("exerciseId", "999999").with(bureau())).andExpect(status().isNotFound());

        // Comptes : ajout (en dernier, solde de départ chiffré en base), refus, renommage, ordre, suppression
        JsonNode added = ok(send(post(URL + "/accounts"), bureau(),
                Map.of("name", "  Livret jeune ", "kind", "SAVINGS", "openingBalance", new BigDecimal("120.50"))));
        JsonNode young = byName(added.get("accounts"), "Livret jeune");
        assertEquals(ACCOUNTS.size(), added.get("accounts").size() - 1);
        assertEquals("Livret jeune", added.get("accounts").get(5).get("name").asText());
        assertMoney("120.50", young.get("openingBalance"), "solde de départ");
        assertMoney("120.50", young.get("opening"), "solde au début de l'exercice");
        assertMoney("120.50", young.get("balance"), "solde");
        String stored = jdbc.queryForObject("SELECT opening_enc FROM accounting_accounts WHERE name = 'Livret jeune'", String.class);
        assertTrue(stored.startsWith("enc:v1:") && !stored.contains("120"), "solde de départ chiffré : " + stored);
        for (Map<String, Object> bad : List.<Map<String, Object>>of(Map.of("name", "  "), Map.of("name", "compte COURANT"),
                Map.of("name", "x".repeat(81)), Map.of("name", "Crypto", "kind", "CRYPTO"),
                Map.of("name", "Trois décimales", "openingBalance", new BigDecimal("1.234")),
                Map.of("name", "Trop", "openingBalance", new BigDecimal("10000000")))) {
            send(post(URL + "/accounts"), bureau(), bad).andExpect(status().isBadRequest());
        }
        long courant = accountId(start, "Compte courant");
        long youngId = young.get("id").asLong();
        JsonNode renamed = ok(send(put(URL + "/accounts/" + courant), bureau(),
                Map.of("name", "Compte courant (banque)", "kind", "BANK", "openingBalance", new BigDecimal("-12.30"))));
        assertMoney("-12.30", byId(renamed.get("accounts"), courant).get("balance"), "solde négatif accepté");
        send(put(URL + "/accounts/" + courant), bureau(), Map.of("name", "livret a")).andExpect(status().isBadRequest());
        send(put(URL + "/accounts/999999"), bureau(), Map.of("name", "Fantôme")).andExpect(status().isNotFound());
        JsonNode ordered = ok(send(put(URL + "/accounts/order"), bureau(), Map.of("ids", List.of(youngId, courant))));
        assertEquals(List.of("Livret jeune", "Compte courant (banque)", "Livret A"), names(ordered.get("accounts")).subList(0, 3));
        send(put(URL + "/accounts/order"), bureau(), Map.of("ids", List.of())).andExpect(status().isBadRequest());
        send(put(URL + "/accounts/order"), bureau(), Map.of("ids", List.of(courant, courant))).andExpect(status().isBadRequest());
        JsonNode deleted = ok(send(delete(URL + "/accounts/" + youngId), bureau(), null));
        assertFalse(names(deleted.get("accounts")).contains("Livret jeune"));
        send(delete(URL + "/accounts/" + youngId), bureau(), null).andExpect(status().isNotFound());

        // Natures : de même
        JsonNode nature = ok(send(post(URL + "/categories"), bureau(), Map.of("name", " Buvette ")));
        assertEquals("Buvette", nature.get("categories").get(NATURES.size()).get("name").asText());
        long buvette = categoryId(nature, "Buvette");
        send(post(URL + "/categories"), bureau(), Map.of("name", "achats")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Une nature porte déjà ce nom"));
        send(post(URL + "/categories"), bureau(), Map.of("name", "")).andExpect(status().isBadRequest());
        send(put(URL + "/categories/" + buvette), bureau(), Map.of("name", "DONS")).andExpect(status().isBadRequest());
        assertEquals("Buvette et repas", byId(ok(send(put(URL + "/categories/" + buvette), bureau(),
                Map.of("name", "Buvette et repas"))).get("categories"), buvette).get("name").asText());
        assertEquals("Buvette et repas", names(ok(send(put(URL + "/categories/order"), bureau(),
                Map.of("ids", List.of(buvette)))).get("categories")).get(0));
        assertEquals(NATURES, names(ok(send(delete(URL + "/categories/" + buvette), bureau(), null)).get("categories")));
        // Un simple membre n'écrit rien
        send(post(URL + "/categories"), membre(), Map.of("name", "Membre")).andExpect(status().isForbidden());
        send(delete(URL + "/categories/" + categoryId(start, "Divers")), membre(), null).andExpect(status().isForbidden());

        // Onglet masqué sur un seul appareil : elle reste ouverte au bureau (il y travaille sur l'autre)
        mask("mobile", true);
        mvc.perform(get(URL).with(bureau())).andExpect(status().isOk());
        send(post(URL + "/categories"), bureau(), Map.of("name", "Masquée sur smartphone")).andExpect(status().isOk());
        // Masqué sur les deux appareils : fermée au bureau, lecture comprise — pas aux administrateurs
        mask("desktop", true);
        mvc.perform(get(URL).with(bureau())).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("La comptabilité n'est pas ouverte au bureau"));
        send(post(URL + "/categories"), bureau(), Map.of("name", "Masquée")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("La comptabilité n'est pas ouverte au bureau"));
        send(post(URL + "/categories"), admin(), Map.of("name", "Par un administrateur")).andExpect(status().isOk());
        enable();

        // Lecture seule de l'application : le bureau lit, n'écrit plus ; les administrateurs écrivent encore
        settings(Map.of("readOnlyMode", true));
        mvc.perform(get(URL).with(bureau())).andExpect(status().isOk());
        send(post(URL + "/categories"), bureau(), Map.of("name", "En lecture seule")).andExpect(status().isForbidden());
        send(post(URL + "/exercises"), bureau(), Map.of("startDate", day(10))).andExpect(status().isForbidden());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_exercises", Integer.class));
        settings(Map.of("readOnlyMode", false));

        // Refermée au bureau : il n'y entre plus, rien n'est supprimé ; rouverte : les comptes de départ ne sont pas recréés
        close();
        mvc.perform(get(URL).with(bureau())).andExpect(status().isForbidden());
        send(post(URL + "/categories"), bureau(), Map.of("name", "Refermée")).andExpect(status().isForbidden());
        assertEquals(5, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_accounts", Integer.class));
        enable();
        assertEquals(5, overview().get("accounts").size());
        assertEquals(NATURES.size() + 2, overview().get("categories").size());
    }

    /**
     * L'onglet de la comptabilité, dans « Menus et onglets », est le seul réglage : masqué sur ordinateur ET sur
     * smartphone, elle est fermée au bureau, lecture comprise ; affiché sur l'un des deux, elle lui est ouverte. Les
     * administrateurs la gardent toujours.
     */
    @Test
    void showingItsTabOpensItAndMaskingItEverywhereClosesIt() throws Exception {
        String closed = "La comptabilité n'est pas ouverte au bureau";
        String tabOnly = "[\"bureau:accounting\"]";
        // Base neuve : fermée, sans qu'aucune liste d'onglets masqués ait à le dire
        assertTab(false, "[]", "[]");
        mvc.perform(get(URL).with(bureau())).andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value(closed));

        // L'ancien interrupteur n'existe plus : une page restée ouverte d'avant la mise à jour apprend où aller ; redire
        // l'état actuel, en revanche, ne gêne pas
        send(put("/api/settings"), admin(), Map.of("accountingEnabled", true)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("Menus et onglets")));
        settings(Map.of("accountingEnabled", false));
        assertTab(false, "[]", "[]");
        assertEquals(0, count("accounting_accounts"));
        assertEquals(List.of(), trace());

        // Affiché sur ordinateur : ouverte au bureau, comptes de départ ; le smartphone, jamais réglé, reste masqué
        mask("desktop", false);
        assertTab(true, "[]", tabOnly);
        assertEquals(ACCOUNTS, names(overview().get("accounts")));
        assertEquals(List.of("Comptabilité ouverte au bureau", "Comptabilité : comptes et natures de départ"), history().subList(0, 2));
        // Affiché aussi sur smartphone : rien ne change pour le bureau, rien de plus dans l'Historique
        mask("mobile", false);
        assertTab(true, "[]", "[]");
        assertEquals(1, trace().size());

        // Masqué sur smartphone seulement : toujours ouverte ; masqué aussi sur ordinateur : fermée, lecture comprise
        mask("mobile", true);
        assertTab(true, "[]", tabOnly);
        mvc.perform(get(URL).with(bureau())).andExpect(status().isOk());
        mask("desktop", true);
        assertFalse(settingsNow().get("accountingEnabled").asBoolean());
        mvc.perform(get(URL).with(bureau())).andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value(closed));
        send(post(URL + "/categories"), bureau(), Map.of("name", "Fermée")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(closed));
        mvc.perform(post(URL + "/export").with(bureau()).with(csrf())).andExpect(status().isForbidden());
        // Refus attendu (un écran resté ouvert au moment où elle est fermée en produit) : il n'alerte pas les administrateurs
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM member_activity WHERE kind = 'REFUSAL' AND username = ?", Integer.class, "bureau"));
        // Les administrateurs la gardent entière : ils la lisent et y écrivent
        assertEquals(ACCOUNTS, names(ok(mvc.perform(get(URL).with(admin()))).get("accounts")));
        send(post(URL + "/categories"), admin(), Map.of("name", "Par un administrateur")).andExpect(status().isOk());
        assertEquals(List.of("Comptabilité fermée au bureau", "Comptabilité ouverte au bureau"), trace());

        // Fermée : écrire les listes entières d'onglets masqués (ancienne forme de la demande) ne l'ouvre pas
        settings(Map.of("hiddenNav", List.of(), "hiddenNavMobile", List.of()));
        assertFalse(settingsNow().get("accountingEnabled").asBoolean());
        mvc.perform(get(URL).with(bureau())).andExpect(status().isForbidden());
        assertEquals(2, trace().size());

        // Affiché sur smartphone : ouverte ; l'onglet reste masqué sur ordinateur
        mask("mobile", false);
        assertTab(true, tabOnly, "[]");
        mvc.perform(get(URL).with(bureau())).andExpect(status().isOk());
        // Listes entières qui échangent l'appareil où il est masqué : à aucun moment elle n'est fermée (les deux listes
        // d'une même demande sont jugées ensemble, une fois enregistrées)
        settings(Map.of("hiddenNav", List.of(), "hiddenNavMobile", List.of("bureau:accounting")));
        assertTab(true, "[]", tabOnly);
        mvc.perform(get(URL).with(bureau())).andExpect(status().isOk());
        assertEquals(3, trace().size());

        // Listes entières qui le masquent partout : fermée ; affiché de nouveau sur un appareil : ouverte
        settings(Map.of("hiddenNav", List.of("bureau:accounting"), "hiddenNavMobile", List.of("bureau:accounting")));
        assertFalse(settingsNow().get("accountingEnabled").asBoolean());
        mvc.perform(get(URL).with(bureau())).andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value(closed));
        mvc.perform(get(URL).with(admin())).andExpect(status().isOk());
        // … et les mêmes listes, vidées, ne la rouvrent pas : seul l'affichage de son onglet l'ouvre
        settings(Map.of("hiddenNav", List.of(), "hiddenNavMobile", List.of()));
        assertFalse(settingsNow().get("accountingEnabled").asBoolean());
        mvc.perform(get(URL).with(bureau())).andExpect(status().isForbidden());
        mask("desktop", false);
        assertTab(true, "[]", tabOnly);
        mvc.perform(get(URL).with(bureau())).andExpect(status().isOk());
        // Une mention par changement réel ; les comptes de départ n'ont été créés qu'une fois
        assertEquals(List.of("Comptabilité ouverte au bureau", "Comptabilité fermée au bureau", "Comptabilité ouverte au bureau",
                "Comptabilité fermée au bureau", "Comptabilité ouverte au bureau"), trace());
        assertEquals(ACCOUNTS.size(), count("accounting_accounts"));

        // Installation dont le smartphone suit encore l'ordinateur (liste du smartphone jamais enregistrée) : afficher
        // l'onglet sur smartphone l'y affiche seul — le smartphone garde les autres onglets masqués qu'il suivait
        jdbc.update("DELETE FROM app_settings WHERE setting_key IN ('hidden_nav', 'hidden_nav_mobile', 'accounting_enabled')");
        jdbc.update("INSERT INTO app_settings (setting_key, setting_value) VALUES ('hidden_nav', 'resources:stocks')");
        assertTab(false, "[\"resources:stocks\"]", "[\"resources:stocks\"]");
        mask("mobile", false);
        assertTab(true, "[\"resources:stocks\",\"bureau:accounting\"]", "[\"resources:stocks\"]");
        // Un autre onglet masqué ou affiché ne touche pas à la comptabilité
        settings(Map.of("navMask", Map.of("device", "mobile", "key", "resources:stocks", "hidden", false)));
        assertTab(true, "[\"resources:stocks\",\"bureau:accounting\"]", "[]");
    }

    /**
     * Le réglage enregistré et les listes d'onglets masqués ne restent jamais en désaccord : une demande refusée en
     * route, ou une sauvegarde d'avant (ouverte au bureau, onglet masqué partout), laissent la comptabilité fermée pour
     * de bon — des listes entières ne la rouvrent pas ensuite.
     */
    @Test
    void aRefusedRequestOrAnOlderBackupNeverLeavesItHalfClosed() throws Exception {
        String tabOnly = "[\"bureau:accounting\"]";
        enable();
        mask("desktop", true);
        assertTab(true, tabOnly, "[]");
        // Demande dont la liste du smartphone ferme la comptabilité, puis dont la liste de l'ordinateur est refusée : ce
        // qui a été enregistré la ferme bel et bien — l'Historique le dit, et elle le reste
        send(put("/api/settings"), admin(), Map.of("hiddenNavMobile", List.of("bureau:accounting"), "hiddenNav", List.of("inconnu")))
                .andExpect(status().isBadRequest());
        assertTab(false, tabOnly, tabOnly);
        assertEquals(List.of("Comptabilité fermée au bureau", "Comptabilité ouverte au bureau"), trace());
        settings(Map.of("hiddenNav", List.of(), "hiddenNavMobile", List.of()));
        assertTab(false, "[]", "[]");
        mvc.perform(get(URL).with(bureau())).andExpect(status().isForbidden());

        // Sauvegarde d'une version précédente : ouverte au bureau, mais son onglet masqué sur les deux appareils — elle
        // est fermée (c'est ce que l'écran montre), et des listes entières vidées ensuite ne la rouvrent pas
        jdbc.update("DELETE FROM app_settings WHERE setting_key IN ('hidden_nav', 'hidden_nav_mobile', 'accounting_enabled')");
        jdbc.update("INSERT INTO app_settings (setting_key, setting_value) VALUES ('hidden_nav', 'bureau:accounting'), "
                + "('hidden_nav_mobile', 'bureau:accounting'), ('accounting_enabled', 'true')");
        assertTab(false, tabOnly, tabOnly);
        settings(Map.of("hiddenNav", List.of(), "hiddenNavMobile", List.of()));
        assertTab(false, "[]", "[]");
        mvc.perform(get(URL).with(bureau())).andExpect(status().isForbidden());
        assertEquals(2, trace().size());
        // Seul l'affichage de son onglet l'ouvre
        mask("mobile", false);
        assertTab(true, tabOnly, "[]");
        assertEquals("Comptabilité ouverte au bureau", trace().get(0));
    }

    /** Réglages lus : comptabilité ouverte au bureau ou non, onglets masqués sur ordinateur et sur smartphone. */
    private void assertTab(boolean open, String desktop, String mobile) throws Exception {
        JsonNode s = settingsNow();
        assertAll(() -> assertEquals(open, s.get("accountingEnabled").asBoolean(), "ouverte au bureau"),
                () -> assertEquals(desktop, s.get("hiddenNav").toString(), "onglets masqués sur ordinateur"),
                () -> assertEquals(mobile, s.get("hiddenNavMobile").toString(), "onglets masqués sur smartphone"));
    }

    private JsonNode settingsNow() throws Exception {
        return ok(mvc.perform(get("/api/settings").with(membre())));
    }

    /** Mentions de l'Historique « Comptabilité ouverte / fermée au bureau », de la plus récente à la plus ancienne. */
    private List<String> trace() throws Exception {
        return history().stream().filter(l -> l.startsWith("Comptabilité ") && l.endsWith(" au bureau")).toList();
    }

    /**
     * Fermée au bureau (réglage de départ, ou refermée par un administrateur), la comptabilité reste entière pour les
     * administrateurs : ils la préparent avant de l'ouvrir, et y travaillent encore une fois refermée.
     */
    @Test
    void administratorsKeepTheAccountingWhileItIsClosedToTheBureau() throws Exception {
        // Jamais ouverte au bureau : un administrateur la trouve vide et demande les comptes et natures de départ
        JsonNode empty = ok(mvc.perform(get(URL).with(admin())));
        assertEquals(0, empty.get("accounts").size());
        assertEquals(0, empty.get("categories").size());
        send(post(URL + "/defaults"), membre(), null).andExpect(status().isForbidden());
        send(post(URL + "/defaults"), bureau(), null).andExpect(status().isForbidden());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_accounts", Integer.class));
        JsonNode prepared = ok(send(post(URL + "/defaults"), admin(), null));
        assertEquals(ACCOUNTS, names(prepared.get("accounts")));
        assertEquals(NATURES, names(prepared.get("categories")));
        assertEquals("Comptabilité : comptes et natures de départ", history().get(0));
        // Redemandés alors qu'elle n'est plus vide : rien de plus, rien dans l'Historique
        int traced = changes().size();
        assertEquals(ACCOUNTS.size(), ok(send(post(URL + "/defaults"), admin(), null)).get("accounts").size());
        assertEquals(traced, changes().size());

        // Il y travaille : exercice, écriture, classeur — le bureau n'en lit ni n'en modifie rien
        long courant = accountId(prepared, "Compte courant");
        long first = ok(send(post(URL + "/exercises"), admin(), Map.of("startDate", day(200)))).get("exercise").get("id").asLong();
        JsonNode written = ok(send(post(URL + "/entries"), admin(), entry("EXPENSE", day(100), courant, "42.00", "Assurance de la salle")));
        assertEquals(1, written.get("entries").size());
        mvc.perform(post(URL + "/export").with(admin()).with(csrf())).andExpect(status().isOk());
        mvc.perform(get(URL).with(bureau())).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("La comptabilité n'est pas ouverte au bureau"));
        send(post(URL + "/entries"), bureau(), entry("INCOME", day(90), courant, "5.00", "Don")).andExpect(status().isForbidden());
        mvc.perform(post(URL + "/export").with(bureau()).with(csrf())).andExpect(status().isForbidden());
        // Rattachements, modes de paiement, réunion d'une comptabilité à part : fermés de même
        long party = ok(send(post(URL + "/books"), admin(), Map.of("name", "Kermesse"))).get("bookId").asLong();
        send(post(URL + "/scopes"), bureau(), Map.of("name", "Buvette")).andExpect(status().isForbidden());
        send(put(URL + "/scopes/gym"), bureau(), Map.of("tracked", true)).andExpect(status().isForbidden());
        send(post(URL + "/payment-modes"), bureau(), Map.of("name", "Coupon sport")).andExpect(status().isForbidden());
        mvc.perform(get(URL + "/books/" + party + "/merge").with(bureau())).andExpect(status().isForbidden());
        send(post(URL + "/books/" + party + "/merge"), bureau(), Map.of("scope", "general", "accounts", Map.of())).andExpect(status().isForbidden());
        send(delete(URL + "/books/" + party), admin(), null).andExpect(status().isOk());
        assertEquals(0, count("accounting_scopes") + count("accounting_payment_modes") + count("accounting_books"));
        assertEquals(1, entryCount());

        // Ouverte au bureau : il y trouve ce que l'administrateur a préparé, sans compte ni nature en double
        enable();
        JsonNode seen = overview(first);
        assertEquals(ACCOUNTS, names(seen.get("accounts")));
        assertEquals(NATURES, names(seen.get("categories")));
        assertEquals("Assurance de la salle", seen.get("entries").get(0).get("label").asText());
        long gift = add(entry("INCOME", day(90), courant, "5.00", "Don"));
        long giftChange = lastChangeId();
        assertEquals(giftChange, lastOwn().get("id").asLong());

        // Refermée : le bureau n'y entre plus, et « Annuler » ne lui laisse plus défaire ce qu'il y a fait
        close();
        mvc.perform(get(URL).with(bureau())).andExpect(status().isForbidden());
        mvc.perform(get("/api/my-changes/last").with(bureau())).andExpect(status().isNoContent());
        undoOwn(giftChange).andExpect(status().isForbidden());
        assertEquals(2, entryCount());
        // L'administrateur, lui, continue d'y écrire, et défait lui-même ce qu'il vient d'y faire
        ok(send(put(URL + "/entries/" + gift), admin(), entry("INCOME", day(90), courant, "6.00", "Don")));
        long correction = lastChangeId();
        assertEquals(correction, ok(mvc.perform(get("/api/my-changes/last").with(admin()))).get("id").asLong());
        mvc.perform(post("/api/my-changes/" + correction + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        JsonNode after = ok(mvc.perform(get(URL).param("exerciseId", String.valueOf(first)).with(admin())));
        assertEquals(2, after.get("entries").size());
        assertMoney("5.00", byId(after.get("entries"), gift).get("amount"), "correction défaite par l'administrateur");
    }

    @Test
    void limitsAndTrace() throws Exception {
        // Ouvrir la comptabilité au bureau et la lui refermer restent dans l'Historique, une mention par changement réel
        enable();
        enable();
        close();
        close();
        List<String> trace = history().stream().filter(l -> l.startsWith("Comptabilité ") && l.endsWith(" au bureau")).toList();

        // 30 comptes et 100 natures au plus
        enable();
        for (int i = ACCOUNTS.size() + 1; i <= 30; i++) {
            send(post(URL + "/accounts"), bureau(), Map.of("name", "Compte " + i)).andExpect(status().isOk());
        }
        int oneAccountTooMany = statusOf(post(URL + "/accounts"), bureau(), Map.of("name", "Compte 31"));
        for (int i = NATURES.size() + 1; i <= 100; i++) {
            send(post(URL + "/categories"), bureau(), Map.of("name", "Nature " + i)).andExpect(status().isOk());
        }
        int oneNatureTooMany = statusOf(post(URL + "/categories"), bureau(), Map.of("name", "Nature 101"));
        JsonNode full = overview();
        assertAll(
                () -> assertEquals(List.of("Comptabilité fermée au bureau", "Comptabilité ouverte au bureau"), trace),
                () -> assertEquals(400, oneAccountTooMany, "31e compte"),
                () -> assertEquals(30, full.get("accounts").size()),
                () -> assertEquals(400, oneNatureTooMany, "101e nature"),
                () -> assertEquals(100, full.get("categories").size()));
    }

    @Test
    void exercises() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        // Sans exercice ouvert, rien ne se saisit
        send(post(URL + "/entries"), bureau(), entry("INCOME", day(10), courant, "10.00", "Don")).andExpect(status().isConflict());

        // Premier exercice : date de début obligatoire, pas dans le futur ; bureau
        send(post(URL + "/exercises"), bureau(), Map.of()).andExpect(status().isBadRequest());
        send(post(URL + "/exercises"), bureau(), Map.of("startDate", day(-1))).andExpect(status().isBadRequest());
        send(post(URL + "/exercises"), bureau(), Map.of("startDate", day(400), "label", "x".repeat(41))).andExpect(status().isBadRequest());
        send(post(URL + "/exercises"), membre(), Map.of("startDate", day(400))).andExpect(status().isForbidden());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_exercises", Integer.class));
        JsonNode opened = ok(send(post(URL + "/exercises"), bureau(), Map.of("startDate", day(400))));
        long first = opened.get("exercise").get("id").asLong();
        int startYear = today().minusDays(400).getYear();
        assertEquals(startYear + "–" + (startYear + 1), opened.get("exercise").get("label").asText(), "nom proposé d'après l'année de début");
        assertEquals(day(400), opened.get("exercise").get("startDate").asText());
        assertTrue(opened.get("exercise").get("endDate").isNull());
        assertFalse(opened.get("exercise").get("closed").asBoolean());
        assertTrue(opened.get("editable").asBoolean());
        assertFalse(opened.get("canOpen").asBoolean());
        assertEquals(1, opened.get("exercises").size());
        // Un seul exercice se saisit à la fois : le suivant ne s'ouvre qu'après la clôture
        send(post(URL + "/exercises"), bureau(), Map.of()).andExpect(status().isBadRequest());

        // Nom, et date de début du premier exercice — jamais après sa première écriture
        JsonNode renamed = ok(send(put(URL + "/exercises/" + first), bureau(), Map.of("label", " Exercice 1 ", "startDate", day(410))));
        assertEquals("Exercice 1", renamed.get("exercise").get("label").asText());
        assertEquals(day(410), renamed.get("exercise").get("startDate").asText());
        send(put(URL + "/exercises/" + first), bureau(), Map.of("label", "")).andExpect(status().isBadRequest());
        send(put(URL + "/exercises/" + first), bureau(), Map.of("startDate", day(-1))).andExpect(status().isBadRequest());
        send(put(URL + "/exercises/999999"), bureau(), Map.of("label", "Fantôme")).andExpect(status().isNotFound());
        send(put(URL + "/exercises/" + first), membre(), Map.of("label", "Membre")).andExpect(status().isForbidden());
        long early = add(entry("INCOME", day(405), courant, "10.00", "Don"));
        send(put(URL + "/exercises/" + first), bureau(), Map.of("startDate", day(404))).andExpect(status().isBadRequest());
        assertEquals(day(406), ok(send(put(URL + "/exercises/" + first), bureau(), Map.of("startDate", day(406)))).get("exercise")
                .get("startDate").asText());
        // Une écriture ne peut pas précéder le premier exercice
        send(post(URL + "/entries"), bureau(), entry("INCOME", day(500), courant, "10.00", "Trop tôt")).andExpect(status().isBadRequest());

        // Clôture : date de l'assemblée générale, après le début, pas dans le futur ; bureau
        long late = add(entry("INCOME", day(50), courant, "20.00", "Après l'AG"));
        String close = URL + "/exercises/" + first + "/close";
        send(post(close), bureau(), Map.of()).andExpect(status().isBadRequest());
        send(post(close), bureau(), Map.of("date", day(406))).andExpect(status().isBadRequest());
        send(post(close), bureau(), Map.of("date", day(-1))).andExpect(status().isBadRequest());
        send(post(close), membre(), Map.of("date", day(100))).andExpect(status().isForbidden());
        send(post(URL + "/exercises/999999/close"), bureau(), Map.of("date", day(100))).andExpect(status().isNotFound());
        JsonNode closed = closeExercise(first, day(100));
        assertTrue(closed.get("exercise").get("closed").asBoolean());
        assertEquals(day(100), closed.get("exercise").get("endDate").asText());
        assertEquals("bureau", closed.get("exercise").get("closedBy").asText());
        assertFalse(closed.get("exercise").get("closedAt").isNull());
        assertFalse(closed.get("editable").asBoolean());
        assertTrue(closed.get("canOpen").asBoolean());
        assertEquals(day(100), closed.get("nextStart").asText(), "l'exercice suivant commencera à la date de l'AG");
        int nextYear = today().minusDays(100).getYear();
        assertEquals(nextYear + "–" + (nextYear + 1), closed.get("nextLabel").asText());
        // L'écriture datée après l'AG attend l'exercice suivant : elle n'est plus dans celui-ci
        assertEquals(1, closed.get("waiting").asInt());
        assertEquals(List.of(early), ids(closed.get("entries")));
        // Clos : plus aucune saisie, ni dans l'exercice ni après lui tant que le suivant n'est pas ouvert
        send(post(close), bureau(), Map.of("date", day(90))).andExpect(status().isBadRequest());
        send(post(URL + "/entries"), bureau(), entry("INCOME", day(200), courant, "5.00", "Dans l'exercice clos")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").isNotEmpty());
        send(post(URL + "/entries"), bureau(), entry("INCOME", day(50), courant, "5.00", "Après l'exercice clos")).andExpect(status().isConflict());
        send(put(URL + "/exercises/" + first), bureau(), Map.of("startDate", day(407))).andExpect(status().isConflict());
        assertEquals("Exercice un", ok(send(put(URL + "/exercises/" + first), bureau(), Map.of("label", "Exercice un"))).get("exercise")
                .get("label").asText(), "le nom se corrige toujours");

        // Rouvrir : administrateurs seulement ; sans exercice suivant, la date de fin est retirée
        String reopen = URL + "/exercises/" + first + "/reopen";
        send(post(reopen), bureau(), null).andExpect(status().isForbidden());
        assertTrue(overview(first).get("exercise").get("closed").asBoolean());
        JsonNode reopened = ok(send(post(reopen), admin(), null));
        assertFalse(reopened.get("exercise").get("closed").asBoolean());
        assertTrue(reopened.get("exercise").get("endDate").isNull());
        assertTrue(reopened.get("exercise").get("closedBy").isNull());
        assertEquals(List.of(late, early), ids(reopened.get("entries")));
        send(post(reopen), admin(), null).andExpect(status().isBadRequest());
        closeExercise(first, day(100));

        // Exercice suivant : il commence à la clôture du précédent, quelle que soit la date envoyée
        JsonNode second = ok(send(post(URL + "/exercises"), bureau(), Map.of("startDate", day(30), "label", "Exercice 2")));
        long secondId = second.get("exercise").get("id").asLong();
        assertEquals(day(100), second.get("exercise").get("startDate").asText());
        assertEquals("Exercice 2", second.get("exercise").get("label").asText());
        assertEquals(List.of(late), ids(second.get("entries")));
        assertEquals(0, second.get("waiting").asInt());
        assertEquals(List.of(secondId, first), ids(second.get("exercises")), "du plus récent au plus ancien");
        assertEquals(secondId, overview().get("exercise").get("id").asLong(), "sans exercice demandé : celui qui est ouvert");
        assertEquals(first, overview(first).get("exercise").get("id").asLong());
        send(put(URL + "/exercises/" + secondId), bureau(), Map.of("startDate", day(99))).andExpect(status().isBadRequest());

        // Rouvrir le dernier exercice clos alors que le suivant existe : sa date de fin reste celle de l'AG
        JsonNode again = ok(send(post(reopen), admin(), null));
        assertFalse(again.get("exercise").get("closed").asBoolean());
        assertEquals(day(100), again.get("exercise").get("endDate").asText());
        assertTrue(again.get("editable").asBoolean());
        long forgotten = add(entry("INCOME", day(200), courant, "5.00", "Oubli"));
        // L'exercice suivant ne se clôt pas avant lui ; lui se clôt sans redemander la date
        send(post(URL + "/exercises/" + secondId + "/close"), bureau(), Map.of("date", day(10))).andExpect(status().isBadRequest());
        JsonNode reclosed = ok(send(post(close), bureau(), Map.of()));
        assertTrue(reclosed.get("exercise").get("closed").asBoolean());
        assertEquals(day(100), reclosed.get("exercise").get("endDate").asText());
        assertEquals(List.of(forgotten, early), ids(reclosed.get("entries")));

        // Deux exercices clos : seul le dernier se rouvre
        closeExercise(secondId, day(10));
        send(post(reopen), admin(), null).andExpect(status().isBadRequest());
        assertTrue(ok(send(post(URL + "/exercises/" + secondId + "/reopen"), admin(), null)).get("exercise").get("endDate").isNull());

        // Supprimer : seulement le dernier exercice, ouvert et sans écriture (ouverture par erreur)
        send(delete(URL + "/exercises/" + first), bureau(), null).andExpect(status().isBadRequest());
        send(delete(URL + "/exercises/" + secondId), bureau(), null).andExpect(status().isBadRequest());
        send(delete(URL + "/entries/" + late), bureau(), null).andExpect(status().isOk());
        send(delete(URL + "/exercises/" + secondId), membre(), null).andExpect(status().isForbidden());
        send(delete(URL + "/exercises/999999"), bureau(), null).andExpect(status().isNotFound());
        JsonNode removed = ok(send(delete(URL + "/exercises/" + secondId), bureau(), null));
        assertEquals(List.of(first), ids(removed.get("exercises")));
        assertEquals(first, removed.get("exercise").get("id").asLong());
        assertTrue(removed.get("canOpen").asBoolean());
        send(delete(URL + "/exercises/" + first), bureau(), null).andExpect(status().isBadRequest());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM accounting_exercises", Integer.class));

        // Exercice rouvert par un administrateur alors que le suivant existait, puis ce suivant supprimé : de nouveau le
        // dernier, il n'a plus de fin — la date de l'assemblée générale se redonne à la clôture
        long third = openExercise(null);
        ok(send(post(reopen), admin(), null));
        send(delete(URL + "/exercises/" + third), bureau(), null).andExpect(status().isOk());
        JsonNode alone = overview(first);
        assertFalse(alone.get("exercise").get("closed").asBoolean());
        assertTrue(alone.get("exercise").get("endDate").isNull(), "plus de fin : " + alone.get("exercise"));
        assertTrue(alone.get("editable").asBoolean());
        assertFalse(alone.get("canOpen").asBoolean());
        long beyond = add(entry("INCOME", day(50), courant, "4.00", "Après l'ancienne clôture"));
        assertTrue(ids(overview(first).get("entries")).contains(beyond));
        send(post(close), bureau(), Map.of()).andExpect(status().isBadRequest());
        assertEquals(day(20), closeExercise(first, day(20)).get("exercise").get("endDate").asText());
    }

    /**
     * Une annulation dans l'Historique rend à une ligne son état d'avant : un exercice peut se retrouver sans date de fin
     * alors que le suivant existe. Il s'arrête quand même où commence le suivant : aucune écriture n'est comptée deux fois.
     */
    @Test
    void exercisesNeverOverlap() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        long first = openExercise(day(400));
        long before = add(entry("INCOME", day(300), courant, "100.00", "Premier exercice"));
        closeExercise(first, day(100));
        long second = openExercise(null);
        long after = add(entry("INCOME", day(50), courant, "7.00", "Second exercice"));
        // État laissé par l'annulation de la clôture : ouvert, sans date de fin
        jdbc.update("UPDATE accounting_exercises SET closed = FALSE, end_date = NULL WHERE id = ?", first);

        JsonNode one = overview(first);
        assertEquals(day(100), one.get("exercise").get("endDate").asText(), "il s'arrête où commence le suivant");
        assertEquals(List.of(before), ids(one.get("entries")));
        assertMoney("100.00", byName(one.get("accounts"), "Compte courant").get("balance"), "solde du premier exercice");
        JsonNode two = overview(second);
        assertEquals(List.of(after), ids(two.get("entries")));
        assertMoney("100.00", byName(two.get("accounts"), "Compte courant").get("opening"), "report");
        assertMoney("107.00", byName(two.get("accounts"), "Compte courant").get("balance"), "solde du second exercice");
        // Une écriture datée dans le second exercice y va, et lui seul décide si elle se saisit
        closeExercise(first, day(100));
        long more = add(entry("INCOME", day(40), courant, "1.00", "Encore"));
        assertEquals(List.of(more, after), ids(overview(second).get("entries")));
        assertEquals(day(100), overview(first).get("exercise").get("endDate").asText());
    }
}
