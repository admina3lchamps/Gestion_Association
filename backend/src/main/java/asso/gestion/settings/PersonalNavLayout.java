package asso.gestion.settings;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Organisation PERSONNELLE du menu latéral de l'ordinateur (champ {@code navLayout} des préférences d'apparence de
 * l'ordinateur, {@link UserAppearanceService}) : chacun range son menu en glissant ses lignes, sans changer celui des
 * autres. Même forme que le réglage des administrateurs ({@link NavLayout}) :
 * <ul>
 *   <li>{@code order} : liste à plat de clés de menus (« planning ») et d'onglets (« planning:todo ») ;</li>
 *   <li>{@code moves} : onglets affichés dans un autre menu que leur rubrique d'origine (clé de l'onglet → menu).</li>
 * </ul>
 * C'est une photographie prise par l'interface au moment du déplacement : elle remplace, pour ce compte et sur
 * l'ordinateur seulement, l'organisation des administrateurs ; un écran qu'elle ne cite pas suit l'organisation des
 * administrateurs. Libellés, onglets masqués et droits ne sont pas de son ressort : ils s'appliquent à tous, et ranger
 * un onglet ne donne aucun droit (le serveur vérifie toujours les droits de chaque route).
 * <p>
 * Mêmes règles que pour les administrateurs, tirées du même catalogue ({@link NavCatalog}) : Paramètres n'est pas dans
 * le menu, l'Accueil ne reçoit pas d'onglet, « Accès et affichage » ne quitte pas Administration.
 */
final class PersonalNavLayout {

    /** Nombre de clés qu'un ordre complet peut citer : chaque menu du menu latéral et chacun de ses onglets */
    private static final int MAX_KEYS = (int) NavCatalog.MENUS.stream().filter(NavCatalog.Menu::listed)
            .mapToLong(menu -> 1 + menu.tabs().size()).sum();

    private PersonalNavLayout() {}

    /**
     * Valide ce que l'interface envoie.
     *
     * @return l'organisation à enregistrer ({@code order}, {@code moves}) ; null si elle est vide (aucun rangement)
     * @throws IllegalArgumentException forme inattendue, clé inconnue, doublon, déplacement interdit (rien n'est écrit)
     */
    static Map<String, Object> clean(Object raw) {
        return read(raw, true);
    }

    /**
     * Relit ce qui est enregistré : ce qui n'est plus valable (écran retiré de l'application depuis) est écarté sans
     * erreur, pour que l'interface ne le renvoie pas avec les autres préférences.
     *
     * @return l'organisation encore valable ; null s'il n'en reste rien
     */
    static Map<String, Object> known(Object stored) {
        return read(stored, false);
    }

    private static Map<String, Object> read(Object raw, boolean strict) {
        if (!(raw instanceof Map<?, ?> map)) {
            return refuse(strict, "forme inattendue");
        }
        Object rawOrder = map.get("order");
        Object rawMoves = map.get("moves");
        if ((rawOrder != null && !(rawOrder instanceof List<?>)) || (rawMoves != null && !(rawMoves instanceof Map<?, ?>))) {
            return refuse(strict, "forme inattendue");
        }
        List<?> orderIn = rawOrder == null ? List.of() : (List<?>) rawOrder;
        Map<?, ?> movesIn = rawMoves == null ? Map.of() : (Map<?, ?>) rawMoves;
        if (strict && (orderIn.size() > MAX_KEYS || movesIn.size() > MAX_KEYS)) {
            return refuse(true, "trop d'éléments");
        }
        Set<String> order = new LinkedHashSet<>();
        for (Object key : orderIn) {
            if (key instanceof String name && arrangeable(name) && order.size() < MAX_KEYS) {
                if (!order.add(name) && strict) {
                    return refuse(true, "« " + name + " » est cité deux fois");
                }
            } else if (strict) {
                return refuse(true, "élément inconnu ou qui ne se range pas");
            }
        }
        Map<String, String> moves = new TreeMap<>();
        for (Map.Entry<?, ?> move : movesIn.entrySet()) {
            NavCatalog.Tab tab = move.getKey() instanceof String key ? NavCatalog.tab(key) : null;
            NavCatalog.Menu menu = move.getValue() instanceof String id ? NavCatalog.menu(id) : null;
            if (tab != null && menu != null && tab.movable() && menu.holdsTabs() && !menu.id().equals(tab.page())) {
                moves.put(tab.key(), menu.id());
            } else if (strict) {
                return refuse(true, tab != null && menu != null
                        ? "« " + tab.label() + " » ne se range pas dans « " + menu.label() + " »"
                        : "onglet ou menu inconnu");
            }
        }
        if (order.isEmpty() && moves.isEmpty()) {
            return null;
        }
        Map<String, Object> clean = new LinkedHashMap<>();
        clean.put("order", new ArrayList<>(order));
        clean.put("moves", moves);
        return clean;
    }

    /** Menu du menu latéral, ou onglet d'un tel menu (Paramètres et ses onglets n'y sont pas). */
    private static boolean arrangeable(String key) {
        NavCatalog.Menu menu = NavCatalog.menu(key);
        if (menu != null) {
            return menu.listed();
        }
        NavCatalog.Tab tab = NavCatalog.tab(key);
        return tab != null && NavCatalog.menu(tab.page()).listed();
    }

    private static Map<String, Object> refuse(boolean strict, String reason) {
        if (strict) {
            throw new IllegalArgumentException("Rangement du menu refusé : " + reason);
        }
        return null;
    }
}
