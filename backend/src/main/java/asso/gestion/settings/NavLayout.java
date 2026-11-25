package asso.gestion.settings;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Organisation des menus d'un appareil : ordre des menus dans leur groupe (menu principal, « Bureau ») et, pour
 * chaque menu, les onglets qu'il affiche, dans l'ordre. Elle se déduit de deux réglages :
 * <ul>
 *   <li>l'<b>ordre</b> ({@code nav_order}, {@code nav_order_mobile}) : liste à plat de clés de menus (« planning ») et
 *       d'onglets (« planning:todo ») — les éléments cités viennent d'abord, dans cet ordre, les autres ensuite dans
 *       leur ordre d'origine. C'est le format de la version précédente, inchangé : elle continue de le lire ;</li>
 *   <li>les <b>onglets affichés dans un autre menu</b> ({@code nav_menus}, {@code nav_menus_mobile}) :
 *       « onglet=menu » séparés par des virgules. Un onglet absent de cette liste est dans sa rubrique d'origine.</li>
 * </ul>
 * Chaque onglet figure donc toujours une seule fois, dans un seul menu. Les changements s'appliquent un à la fois
 * ({@link #move}), à partir de ce qui est enregistré. L'interface fait le même calcul (NavService).
 */
final class NavLayout {

    /** Menus dans l'ordre affiché : groupe principal, groupe « Bureau » */
    private final List<String> main = new ArrayList<>();
    private final List<String> staff = new ArrayList<>();
    /** Onglets affichés par menu, dans l'ordre */
    private final Map<String, List<String>> tabs = new LinkedHashMap<>();

    private NavLayout() {}

    /**
     * @param order ordre enregistré (clés inconnues ignorées)
     * @param moves onglets affichés dans un autre menu (entrées invalides ignorées)
     */
    static NavLayout of(List<String> order, Map<String, String> moves) {
        NavLayout layout = new NavLayout();
        Map<String, Integer> rank = new LinkedHashMap<>();
        for (String key : order) {
            rank.putIfAbsent(key, rank.size());
        }
        int index = 0;
        Map<String, Integer> byDefault = new LinkedHashMap<>();
        for (NavCatalog.Menu menu : NavCatalog.MENUS) {
            byDefault.put(menu.id(), index++);
            if (menu.listed()) {
                (menu.staff() ? layout.staff : layout.main).add(menu.id());
                layout.tabs.put(menu.id(), new ArrayList<>());
            }
        }
        for (NavCatalog.Tab tab : NavCatalog.tabs()) {
            byDefault.put(tab.key(), index++);
            if (NavCatalog.menu(tab.page()).listed()) {
                String wanted = moves.get(tab.key());
                layout.tabs.get(validTarget(tab, wanted) ? wanted : tab.page()).add(tab.key());
            }
        }
        // Tri stable : les éléments cités dans l'ordre enregistré d'abord, les autres dans leur ordre d'origine
        Comparator<String> byRank = Comparator.comparingInt(key -> rank.containsKey(key) ? rank.get(key) : 1000 + byDefault.get(key));
        layout.main.sort(byRank);
        layout.staff.sort(byRank);
        layout.tabs.values().forEach(list -> list.sort(byRank));
        return layout;
    }

    private static boolean validTarget(NavCatalog.Tab tab, String menuId) {
        NavCatalog.Menu menu = NavCatalog.menu(menuId);
        return menu != null && menu.holdsTabs() && tab.movable() && !menu.id().equals(tab.page());
    }

    /** Menus d'un groupe, dans l'ordre affiché. */
    List<String> menus(boolean staffGroup) {
        return List.copyOf(staffGroup ? staff : main);
    }

    /** Onglets affichés dans un menu, dans l'ordre. */
    List<String> tabs(String menu) {
        return List.copyOf(tabs.getOrDefault(menu, List.of()));
    }

    /** Menu qui affiche un onglet ; null pour un onglet hors menu (Paramètres) ou inconnu. */
    String menuOf(String tabKey) {
        return tabs.entrySet().stream().filter(e -> e.getValue().contains(tabKey)).map(Map.Entry::getKey).findFirst().orElse(null);
    }

    /**
     * Déplace un menu dans son groupe, ou un onglet dans un menu (le sien ou un autre).
     *
     * @param key    menu ou onglet déplacé
     * @param menu   menu d'arrivée d'un onglet (absent pour un menu)
     * @param before élément devant lequel le placer (un menu du même groupe, ou un onglet du menu d'arrivée) ; absent : à la fin
     * @throws IllegalArgumentException demande incohérente (rien n'est modifié)
     */
    void move(String key, String menu, String before) {
        NavCatalog.Menu movedMenu = NavCatalog.menu(key);
        if (movedMenu != null) {
            moveMenu(movedMenu, menu, before);
            return;
        }
        NavCatalog.Tab tab = NavCatalog.tab(key);
        if (tab == null) {
            throw new IllegalArgumentException("Menu ou onglet inconnu : " + key);
        }
        NavCatalog.Menu target = NavCatalog.menu(menu);
        if (target == null) {
            throw new IllegalArgumentException("Menu inconnu : " + menu);
        }
        String current = menuOf(key);
        if (current == null) {
            throw new IllegalArgumentException("« " + NavCatalog.describe(key) + " » ne se déplace pas");
        }
        if (!target.id().equals(current)) {
            if (!target.holdsTabs()) {
                throw new IllegalArgumentException("« " + target.label() + " » ne peut pas recevoir d'onglet");
            }
            if (!tab.movable()) {
                throw new IllegalArgumentException("« " + tab.label() + " » reste dans « " + NavCatalog.menu(tab.page()).label()
                        + " » : cet onglet porte les réglages des menus");
            }
        }
        List<String> destination = tabs.get(target.id());
        if (before != null && (before.equals(key) || !destination.contains(before))) {
            throw new IllegalArgumentException("Déplacement incohérent : « " + before + " » n'est pas un autre onglet de « "
                    + target.label() + " »");
        }
        tabs.get(current).remove(key);
        destination.add(before == null ? destination.size() : destination.indexOf(before), key);
    }

    private void moveMenu(NavCatalog.Menu moved, String menu, String before) {
        if (!moved.listed()) {
            throw new IllegalArgumentException("« " + moved.label() + " » ne se déplace pas");
        }
        if (menu != null && !menu.isBlank()) {
            throw new IllegalArgumentException("Un menu ne se range pas dans un autre menu");
        }
        List<String> group = moved.staff() ? staff : main;
        if (before != null && (before.equals(moved.id()) || !group.contains(before))) {
            throw new IllegalArgumentException("Déplacement incohérent : « " + before + " » n'est pas un autre menu du même groupe");
        }
        group.remove(moved.id());
        group.add(before == null ? group.size() : group.indexOf(before), moved.id());
    }

    /** Ordre complet à enregistrer : chaque menu suivi des onglets qu'il affiche. */
    List<String> order() {
        List<String> order = new ArrayList<>();
        for (List<String> group : List.of(main, staff)) {
            for (String menu : group) {
                order.add(menu);
                order.addAll(tabs.get(menu));
            }
        }
        return order;
    }

    /** Onglets affichés hors de leur rubrique d'origine : clé de l'onglet → menu. */
    Map<String, String> moves() {
        Map<String, String> moves = new TreeMap<>();
        tabs.forEach((menu, keys) -> keys.stream().filter(key -> !NavCatalog.tab(key).page().equals(menu))
                .forEach(key -> moves.put(key, menu)));
        return moves;
    }

    /** « onglet=menu,onglet=menu » (valeur de {@code nav_menus}). */
    static String format(Map<String, String> moves) {
        StringBuilder out = new StringBuilder();
        new TreeMap<>(moves).forEach((tab, menu) -> out.append(out.length() == 0 ? "" : ",").append(tab).append('=').append(menu));
        return out.toString();
    }

    /** Lecture de {@code nav_menus} : seules les entrées valides sont gardées (onglet déplaçable, menu qui reçoit des onglets). */
    static Map<String, String> parse(String stored) {
        Map<String, String> moves = new TreeMap<>();
        if (stored == null) {
            return moves;
        }
        for (String entry : stored.split(",")) {
            int equals = entry.indexOf('=');
            if (equals <= 0) {
                continue;
            }
            NavCatalog.Tab tab = NavCatalog.tab(entry.substring(0, equals).strip());
            String menu = entry.substring(equals + 1).strip();
            if (tab != null && validTarget(tab, menu)) {
                moves.put(tab.key(), menu);
            }
        }
        return moves;
    }
}
