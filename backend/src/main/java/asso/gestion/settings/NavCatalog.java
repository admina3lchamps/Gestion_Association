package asso.gestion.settings;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Menus (rubriques) et onglets (sous-rubriques) de l'application, tels que les décrit l'interface
 * ({@code frontend/src/app/services/nav.service.ts}) : identifiants, libellés d'origine, et ce qui peut être déplacé.
 * Le serveur s'en sert pour valider les réglages des administrateurs ({@link NavLayout}, libellés) et nommer les
 * changements dans l'Historique. <b>Toute rubrique ou sous-rubrique ajoutée à l'interface s'ajoute ici</b>
 * (vérifié par {@code NavLayoutTests.serverCatalogMatchesTheInterface}).
 * <p>
 * L'identité d'un onglet est sa clé d'origine « rubrique:sous-rubrique » : elle ne change jamais, même quand les
 * administrateurs l'affichent dans un autre menu. Ce qui ne se déplace pas :
 * <ul>
 *   <li>l'Accueil n'a pas d'onglet et n'en reçoit pas (c'est un écran à lui seul) ;</li>
 *   <li>Paramètres est ouvert depuis le menu du compte : il n'est pas dans le menu, ses onglets (personnels) n'en
 *       sortent pas et il n'en reçoit pas ; seuls ses libellés se règlent ;</li>
 *   <li>« Accès et affichage » (qui porte ces réglages) reste dans Administration, où il se réordonne : les
 *       administrateurs le retrouvent toujours au même endroit.</li>
 * </ul>
 * Un onglet ajouté après coup (« Administration › Identité », {@code admin:identity}) n'est cité par aucun ordre déjà
 * enregistré : {@link NavLayout} le place alors après les onglets cités de son menu, sans rien déplacer d'autre, et
 * la version précédente ignore sa clé (retour arrière). Aucun réglage enregistré n'est à récrire.
 */
final class NavCatalog {

    /**
     * @param key     clé « rubrique:sous-rubrique » (identité de l'onglet)
     * @param page    rubrique d'origine
     * @param movable peut être affiché dans un autre menu
     */
    record Tab(String key, String label, String page, boolean movable) {}

    /**
     * @param staff  groupe « Bureau » du menu (sinon : menu principal)
     * @param listed figure dans le menu (réordonnable, reçoit des onglets s'il en a) ; faux pour Paramètres
     */
    record Menu(String id, String label, boolean staff, boolean listed, List<Tab> tabs) {
        /** Menu dans lequel un onglet peut être déposé. */
        boolean holdsTabs() {
            return listed && !tabs.isEmpty();
        }
    }

    /** Onglet qui porte les réglages des menus : il ne quitte pas Administration. */
    static final String SETTINGS_TAB = "admin:access";

    static final List<Menu> MENUS = List.of(
            menu("home", "Accueil", false, true),
            menu("planning", "Planning", false, true,
                    "list", "Liste", "timeline", "Chronologie", "board", "Tableau", "upcoming", "À venir", "todo", "À faire"),
            menu("people", "Présences", false, true, "presences", "Présences"),
            menu("resources", "Ressources", false, true,
                    "stocks", "Stocks", "docs", "Documents", "cr", "Comptes rendus", "admin", "Administratif", "notes", "Notes"),
            menu("comms", "Échanges", false, true, "chat", "Messagerie", "polls", "Sondages", "messages", "Messages", "photos", "Photos"),
            menu("festival", "Fête patronale", false, true,
                    "participants", "Participants", "stocks", "Stocks", "administrative", "Administratif"),
            menu("bureau", "Espace bureau", true, true,
                    "overview", "Suivi", "events", "Événements", "adherents", "Adhérents", "gym", "Gym", "accounting", "Comptabilité",
                    "messages", "Messages", "email", "E-mail groupé"),
            menu("admin", "Administration", true, true,
                    "overview", "Vue d'ensemble", "identity", "Identité", "accounts", "Comptes", "bureau", "Bureau",
                    "access", "Accès et affichage", "mail", "E-mails", "season", "Saison et seuils", "backup", "Sauvegarde",
                    "history", "Historique"),
            menu("settings", "Paramètres", false, false, "appearance", "Apparence", "notifications", "Notifications"));

    private static final Map<String, Menu> MENU_BY_ID = new LinkedHashMap<>();
    private static final Map<String, Tab> TAB_BY_KEY = new LinkedHashMap<>();

    static {
        for (Menu menu : MENUS) {
            MENU_BY_ID.put(menu.id(), menu);
            menu.tabs().forEach(tab -> TAB_BY_KEY.put(tab.key(), tab));
        }
    }

    private NavCatalog() {}

    /** @param tabs identifiant et libellé de chaque onglet, deux à deux */
    private static Menu menu(String id, String label, boolean staff, boolean listed, String... tabs) {
        List<Tab> list = new ArrayList<>();
        for (int i = 0; i < tabs.length; i += 2) {
            String key = id + ":" + tabs[i];
            list.add(new Tab(key, tabs[i + 1], id, listed && !key.equals(SETTINGS_TAB)));
        }
        return new Menu(id, label, staff, listed, List.copyOf(list));
    }

    static Menu menu(String id) {
        return id == null ? null : MENU_BY_ID.get(id);
    }

    static Tab tab(String key) {
        return key == null ? null : TAB_BY_KEY.get(key);
    }

    /** Tous les onglets, dans l'ordre d'origine. */
    static List<Tab> tabs() {
        return List.copyOf(TAB_BY_KEY.values());
    }

    /** Libellé d'origine d'un menu (« Planning ») ou d'un onglet avec sa rubrique (« Ressources › Stocks ») ; null si inconnu. */
    static String describe(String key) {
        Menu menu = menu(key);
        if (menu != null) {
            return menu.label();
        }
        Tab tab = tab(key);
        return tab == null ? null : MENU_BY_ID.get(tab.page()).label() + " › " + tab.label();
    }

    /** Libellé d'origine seul (« Planning », « Stocks ») ; null si la clé est inconnue. */
    static String defaultLabel(String key) {
        Menu menu = menu(key);
        if (menu != null) {
            return menu.label();
        }
        Tab tab = tab(key);
        return tab == null ? null : tab.label();
    }
}
