package asso.gestion.settings;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Organisation des menus ({@link NavLayout}, sans base de données) : anciens réglages honorés, déplacement d'un menu ou
 * d'un onglet, changement de menu, refus des demandes incohérentes ; et catalogue du serveur ({@link NavCatalog})
 * identique à celui de l'interface ({@code nav.service.ts}).
 */
class NavLayoutTests {

    @Test
    void accountsAndBureauKeepThePositionOfAccountsInExistingMenus() {
        NavLayout layout = NavLayout.of(List.of("resources:notes", "admin:accounts", "admin:bureau", "resources:cr"),
                Map.of("admin:accounts", "resources", "admin:bureau", "planning"));
        assertEquals(List.of("resources:notes", "admin:accounts", "resources:cr"), layout.tabs("resources").subList(0, 3));
        assertEquals(Map.of("admin:accounts", "resources"), layout.moves());
        assertFalse(layout.order().contains("admin:bureau"));
        assertEquals("Administration › Comptes et bureau", NavCatalog.describe("admin:accounts"));
    }

    @Test
    void savedOrdersAreHonouredAndOneChangeAtATimeKeepsEveryTabExactlyOnce() {
        // Sans réglage : l'organisation d'origine, rien d'enregistré comme déplacé
        NavLayout origin = NavLayout.of(List.of(), Map.of());
        assertEquals(List.of("home", "planning", "people", "resources", "comms", "festival"), origin.menus(false));
        assertEquals(List.of("bureau", "admin"), origin.menus(true));
        assertEquals(List.of("planning:list", "planning:timeline", "planning:upcoming", "planning:todo"),
                origin.tabs("planning"));
        assertTrue(origin.moves().isEmpty());
        assertEquals("home,planning,planning:list", String.join(",", origin.order().subList(0, 3)));
        assertFalse(origin.order().contains("settings"), "Paramètres n'est pas réordonnable");
        assertFalse(origin.order().contains("settings:appearance"));

        // Ordre enregistré par l'ancienne interface (flèches) : éléments cités d'abord, les autres dans leur ordre d'origine ;
        // une clé inconnue (rubrique retirée) est sans effet
        NavLayout old = NavLayout.of(List.of("comms", "planning:todo", "resources:notes", "ancien:onglet", "admin", "planning"), Map.of());
        assertEquals(List.of("comms", "planning", "home", "people", "resources", "festival"), old.menus(false));
        assertEquals(List.of("admin", "bureau"), old.menus(true));
        assertEquals(List.of("planning:todo", "planning:list", "planning:timeline", "planning:upcoming"), old.tabs("planning"));
        assertEquals("resources:notes", old.tabs("resources").get(0));
        assertTrue(old.moves().isEmpty());

        // Un onglet change de menu : placé avant l'onglet désigné, retiré de son menu d'origine, cité une seule fois
        NavLayout layout = NavLayout.of(List.of(), Map.of());
        layout.move("resources:stocks", "planning", "planning:timeline");
        assertEquals(List.of("planning:list", "resources:stocks", "planning:timeline", "planning:upcoming", "planning:todo"),
                layout.tabs("planning"));
        assertEquals(List.of("resources:docs", "resources:cr", "resources:admin", "resources:notes"), layout.tabs("resources"));
        assertEquals(Map.of("resources:stocks", "planning"), layout.moves());
        assertEquals(origin.order().size(), layout.order().size());
        assertEquals(layout.order().size(), layout.order().stream().distinct().count());
        // Relu à partir de ce qui est enregistré : même organisation
        NavLayout reread = NavLayout.of(layout.order(), layout.moves());
        assertEquals(layout.order(), reread.order());
        assertEquals(layout.moves(), reread.moves());
        // L'ancienne version (retour arrière) lit le même ordre et laisse l'onglet dans sa rubrique d'origine, à son rang
        NavLayout rolledBack = NavLayout.of(layout.order(), Map.of());
        assertEquals(origin.tabs("resources"), rolledBack.tabs("resources"));
        assertEquals(origin.tabs("planning"), rolledBack.tabs("planning"));

        // Sans « avant » : en fin de menu ; retour dans le menu d'origine : plus rien d'enregistré comme déplacé
        layout.move("resources:stocks", "people", null);
        assertEquals(List.of("people:presences", "resources:stocks"), layout.tabs("people"));
        layout.move("resources:stocks", "resources", "resources:docs");
        assertTrue(layout.moves().isEmpty());
        assertEquals(origin.order(), layout.order());
        // Ordre dans un menu, et ordre des menus dans leur groupe
        layout.move("planning:todo", "planning", "planning:list");
        assertEquals("planning:todo", layout.tabs("planning").get(0));
        layout.move("comms", null, "planning");
        assertEquals(List.of("home", "comms", "planning", "people", "resources", "festival"), layout.menus(false));
        layout.move("home", null, null);
        assertEquals(List.of("comms", "planning", "people", "resources", "festival", "home"), layout.menus(false));
        layout.move("admin", null, "bureau");
        assertEquals(List.of("admin", "bureau"), layout.menus(true));
        // Un onglet réservé peut être affiché dans un menu ouvert à tous (ses droits ne changent pas), et inversement
        layout.move("admin:history", "planning", null);
        layout.move("comms:polls", "bureau", "bureau:overview");
        assertEquals(Map.of("admin:history", "planning", "comms:polls", "bureau"), layout.moves());

        // Demandes incohérentes : refusées avec un message, rien ne change
        List<String> before = layout.order();
        for (String[] bad : new String[][] {
                {"inconnu", null, null}, {"planning:inconnu", "planning", null}, {"resources:stocks", "inconnu", null},
                {"resources:stocks", null, null},                      // onglet sans menu
                {"resources:stocks", "home", null},                    // l'Accueil n'a pas d'onglet
                {"resources:stocks", "settings", null},                // Paramètres ne reçoit rien
                {"settings:appearance", "planning", null},             // les onglets de Paramètres ne se déplacent pas
                {"settings", null, "home"},                            // Paramètres n'est pas dans le menu
                {"admin:access", "planning", null},                    // l'onglet de ces réglages reste dans Administration
                {"resources:stocks", "planning", "comms:chat"},        // « avant » un onglet d'un autre menu
                {"resources:stocks", "planning", "resources:stocks"},  // « avant » lui-même
                {"planning", "comms", null},                           // un menu ne se range pas dans un menu
                {"planning", null, "bureau"},                          // ni dans l'autre groupe
                {"planning", null, "planning"}, {"planning", null, "planning:list"}}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> layout.move(bad[0], bad[1], bad[2]),
                    String.join(" / ", String.valueOf(bad[0]), String.valueOf(bad[1]), String.valueOf(bad[2])));
            assertFalse(e.getMessage().isBlank());
        }
        assertEquals(before, layout.order());
        // L'onglet des réglages se réordonne dans Administration, sans la quitter
        layout.move("admin:access", "admin", "admin:overview");
        assertEquals("admin:access", layout.tabs("admin").get(0));

        // Déplacements enregistrés devenus invalides (modifiés à la main, onglet retiré) : ignorés, sans erreur
        NavLayout tolerant = NavLayout.of(List.of(), Map.of("admin:access", "planning", "resources:stocks", "home",
                "ancien:onglet", "planning", "resources:docs", "resources", "comms:photos", "people"));
        assertEquals(Map.of("comms:photos", "people"), tolerant.moves());
        // Tout tient dans une valeur de app_settings (1000 caractères), même si tout est déplacé
        NavLayout all = NavLayout.of(List.of(), Map.of());
        NavCatalog.MENUS.stream().flatMap(m -> m.tabs().stream()).filter(NavCatalog.Tab::movable)
                .forEach(t -> all.move(t.key(), t.page().equals("resources") ? "planning" : "resources", null));
        assertTrue(String.join(",", all.order()).length() < 1000);
        assertTrue(NavLayout.format(all.moves()).length() < 1000, NavLayout.format(all.moves()));
        assertEquals(all.moves(), NavLayout.parse(NavLayout.format(all.moves())));
    }

    /**
     * Réglages déjà enregistrés (production) : l'ordre affiché est exactement celui que calculait la version précédente
     * (« éléments cités d'abord, dans cet ordre, puis les autres dans leur ordre par défaut », {@code NavService.sorted}),
     * pour les menus de chaque groupe et les onglets de chaque rubrique.
     */
    @Test
    void formerOrdersGiveExactlyTheFormerDisplay() {
        List<List<String>> orders = List.of(
                List.of(),
                // Liste complète écrite par les flèches de l'ancienne interface (chaque rubrique suivie de ses onglets)
                List.of("home", "comms", "comms:polls", "comms:chat", "comms:messages", "comms:photos", "planning", "planning:todo", "planning:list",
                        "planning:timeline", "planning:board", "planning:upcoming", "people", "people:presences", "resources", "resources:notes",
                        "resources:stocks", "resources:docs", "resources:cr", "resources:admin", "admin", "admin:history", "admin:overview",
                        "admin:accounts", "admin:bureau", "admin:access", "admin:mail", "admin:season", "admin:backup", "bureau", "bureau:gym",
                        "bureau:overview", "bureau:events", "bureau:adherents", "bureau:messages", "bureau:email"),
                // Ordre du smartphone : sans « Tableau » (absent du smartphone)
                List.of("home", "people", "people:presences", "planning", "planning:upcoming", "planning:list", "planning:timeline", "planning:todo",
                        "resources", "resources:stocks", "comms", "comms:messages", "comms:chat"),
                // Liste partielle, clés inconnues, doublon
                List.of("comms", "planning:todo", "resources:photos", "ancien:onglet", "admin", "comms", "planning", "resources:notes", "planning:todo"));
        for (List<String> order : orders) {
            NavLayout layout = NavLayout.of(order, Map.of());
            for (boolean staff : new boolean[] {false, true}) {
                List<String> menus = NavCatalog.MENUS.stream().filter(m -> m.listed() && m.staff() == staff).map(NavCatalog.Menu::id).toList();
                assertEquals(formerSort(menus, order), layout.menus(staff), "menus, ordre enregistré : " + order);
            }
            for (NavCatalog.Menu menu : NavCatalog.MENUS) {
                if (menu.listed()) {
                    assertEquals(formerSort(menu.tabs().stream().map(NavCatalog.Tab::key).toList(), order), layout.tabs(menu.id()),
                            "onglets de " + menu.id() + ", ordre enregistré : " + order);
                }
            }
            assertTrue(layout.moves().isEmpty());
        }
    }

    /**
     * Onglet ajouté après coup — « Administration › Identité », qui était un bloc de Paramètres › Apparence — dans une
     * installation dont les menus sont déjà réglés : il apparaît dans Administration sans qu'aucun menu ni aucun autre
     * onglet change de place, et se règle ensuite comme les autres onglets d'Administration.
     */
    @Test
    void identityTabJoinsLayoutsSavedBeforeItExistedWithoutReorderingThem() {
        String identity = "admin:identity";
        // Autre onglet ajouté depuis (Comptabilité, après Gym) : les organisations enregistrées avant lui ne le citent pas non plus
        String accounting = "bureau:accounting";
        String security = "admin:security";
        // Sans réglage : deuxième onglet d'Administration ; il se déplace comme les autres (seul « Accès et affichage » est fixe)
        NavLayout origin = NavLayout.of(List.of(), Map.of());
        assertEquals(List.of("admin:overview", identity, "admin:accounts", "admin:access", "admin:mail", "admin:season",
                "admin:backup", "admin:security", "admin:history"), origin.tabs("admin"));
        assertEquals(List.of("bureau:overview", "bureau:events", "bureau:adherents", "bureau:gym", accounting, "bureau:messages",
                "bureau:email"), origin.tabs("bureau"));
        assertEquals("Espace bureau › Comptabilité", NavCatalog.describe(accounting));
        assertTrue(NavCatalog.tab(identity).movable());
        assertFalse(NavCatalog.tab(NavCatalog.SETTINGS_TAB).movable());
        assertEquals("Administration › Identité", NavCatalog.describe(identity));

        // Organisation complète enregistrée par un glisser-déposer de la version précédente (chaque menu suivi de ses
        // onglets) : menus réordonnés, « Historique » rangé dans Planning, « Sondages » reçu dans Administration
        List<String> saved = List.of("home", "comms", "comms:chat", "comms:messages", "comms:photos", "planning", "planning:todo",
                "planning:list", "planning:timeline", "planning:board", "planning:upcoming", "admin:history", "people", "people:presences",
                "resources", "resources:stocks", "resources:docs", "resources:cr", "resources:admin", "resources:notes", "admin",
                "admin:backup", "admin:overview", "comms:polls", "admin:accounts", "admin:bureau", "admin:access", "admin:mail",
                "admin:season", "bureau", "bureau:overview", "bureau:events", "bureau:adherents", "bureau:gym", "bureau:messages",
                "bureau:email");
        Map<String, String> moved = Map.of("admin:history", "planning", "comms:polls", "admin");
        NavLayout layout = NavLayout.of(saved, moved);
        // Le nouvel onglet, que cet ordre ne cite pas, vient à la fin d'Administration ; tout le reste est à sa place
        assertEquals(List.of("admin:backup", "admin:overview", "comms:polls", "admin:accounts", "admin:access",
                "admin:mail", "admin:season", identity, security), layout.tabs("admin"));
        assertEquals(List.of("home", "comms", "planning", "people", "resources", "festival"), layout.menus(false));
        assertEquals(List.of("admin", "bureau"), layout.menus(true));
        assertEquals(moved, layout.moves());
        assertEquals(List.of("bureau:overview", "bureau:events", "bureau:adherents", "bureau:gym", "bureau:messages", "bureau:email",
                accounting), layout.tabs("bureau"));
        String[] added = {identity, accounting, security, "festival", "festival:participants", "festival:stocks", "festival:administrative"};
        List<String> retained = without(saved, "admin:bureau", "planning:board");
        assertEquals(retained, without(layout.order(), added), "aucun menu ni aucun autre onglet n'a changé de place");
        assertEquals(1, java.util.Collections.frequency(layout.order(), identity));
        assertEquals(1, java.util.Collections.frequency(layout.order(), accounting));

        // Ordre partiel écrit par les flèches de l'ancienne interface : les onglets cités d'abord, le nouveau à son rang d'origine
        NavLayout arrows = NavLayout.of(List.of("admin", "admin:history", "admin:mail"), Map.of());
        assertEquals(List.of("admin:history", "admin:mail", "admin:overview", identity, "admin:accounts", "admin:access",
                "admin:season", "admin:backup", security), arrows.tabs("admin"));
        assertEquals(List.of("admin", "bureau"), arrows.menus(true));

        // Premier changement après la mise à jour : seul l'onglet déplacé bouge, il est cité une seule fois
        layout.move(identity, "admin", "admin:overview");
        assertEquals(List.of("admin:backup", identity, "admin:overview"), layout.tabs("admin").subList(0, 3));
        assertEquals(retained, without(layout.order(), added));
        assertEquals(moved, layout.moves());
        // Il se range dans un autre menu comme les autres onglets d'Administration, et en revient
        layout.move(identity, "resources", "resources:docs");
        assertEquals(Map.of("admin:history", "planning", "comms:polls", "admin", identity, "resources"), layout.moves());
        assertEquals(retained, without(layout.order(), added));
        NavLayout reread = NavLayout.of(layout.order(), layout.moves());
        assertEquals(layout.order(), reread.order());
        assertEquals("resources", reread.menuOf(identity));
        layout.move(identity, "admin", null);
        assertEquals(moved, layout.moves());
        // La version précédente (retour arrière) ne connaît pas la clé : elle l'ignore et retrouve son affichage
        List<String> formerAdmin = List.of("admin:overview", "admin:accounts", "admin:access", "admin:mail",
                "admin:season", "admin:backup", "admin:history");
        assertEquals(formerSort(formerAdmin, saved), formerSort(formerAdmin, layout.order()));
    }

    private static List<String> without(List<String> keys, String... removed) {
        return keys.stream().filter(key -> !List.of(removed).contains(key)).toList();
    }

    /** Tri de la version précédente (nav.service.ts, « sorted ») : rang dans la liste enregistrée, sinon 1000 + rang par défaut. */
    private static List<String> formerSort(List<String> items, List<String> order) {
        List<String> sorted = new ArrayList<>(items);
        sorted.sort(java.util.Comparator.comparingInt(key -> order.indexOf(key) < 0 ? 1000 + items.indexOf(key) : order.indexOf(key)));
        return sorted;
    }

    /** Le catalogue du serveur doit suivre celui de l'interface : mêmes menus, mêmes onglets, mêmes libellés d'origine. */
    @Test
    void serverCatalogMatchesTheInterface() throws IOException {
        Path source = Path.of(System.getProperty("basedir", "."), "..", "frontend", "src", "app", "services", "nav.service.ts");
        assumeTrue(Files.exists(source), "sources de l'interface absentes");
        Pattern entry = Pattern.compile("\\{\\s*id: '([a-z]+)', label: '((?:[^'\\\\]|\\\\.)*)'");
        List<String> expected = new ArrayList<>();
        String page = null;
        String pending = null;
        for (String line : Files.readAllLines(source, StandardCharsets.UTF_8)) {
            String text = pending == null ? line : pending + " " + line.strip();
            pending = null;
            if (text.strip().equals("{")) {
                // Rubrique écrite sur deux lignes : « { » puis « id: … »
                pending = "{";
                continue;
            }
            Matcher m = entry.matcher(text);
            if (!m.find()) {
                continue;
            }
            String label = m.group(2).replace("\\'", "'");
            if (text.contains("subs:")) {
                page = m.group(1);
                expected.add(page + "|" + label + "|" + (text.contains("staff: true") ? "bureau" : text.contains("hidden: true") ? "compte" : "principal"));
            } else {
                expected.add(page + ":" + m.group(1) + "|" + label + "|" + (text.contains("pinned: true") ? "fixe" : "libre"));
            }
        }
        List<String> actual = new ArrayList<>();
        for (NavCatalog.Menu menu : NavCatalog.MENUS) {
            actual.add(menu.id() + "|" + menu.label() + "|" + (menu.staff() ? "bureau" : menu.listed() ? "principal" : "compte"));
            for (NavCatalog.Tab tab : menu.tabs()) {
                // Les onglets de Paramètres ne se déplacent pas non plus, sans marque dans l'interface (rubrique hors menu)
                actual.add(tab.key() + "|" + tab.label() + "|" + (tab.movable() || !menu.listed() ? "libre" : "fixe"));
            }
        }
        assertTrue(expected.size() > 30, "catalogue de l'interface lu : " + expected);
        assertEquals(expected, actual, "NavCatalog (serveur) et NavService (interface) doivent décrire les mêmes menus");
    }
}
