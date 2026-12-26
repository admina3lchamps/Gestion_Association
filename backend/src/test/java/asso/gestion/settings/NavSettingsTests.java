package asso.gestion.settings;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import asso.gestion.security.Roles;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Menus réglés par les administrateurs ({@code PUT /api/settings} : {@code navLabel}, {@code navMove},
 * {@code navReset}) : libellés, ordre par appareil, onglet changé de menu ; validation, droits, anciens réglages,
 * Historique, sauvegarde, et refus d'écriture d'un onglet masqué inchangé quand il est affiché ailleurs.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class NavSettingsTests {

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN").authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"),
                new SimpleGrantedAuthority("ROLE_BUREAU"), new SimpleGrantedAuthority("ROLE_ADMIN"),
                new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
    }

    private ResultActions save(RequestPostProcessor who, String body) throws Exception {
        return mvc.perform(put("/api/settings").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private JsonNode settings() throws Exception {
        return json.readTree(mvc.perform(get("/api/settings").with(membre())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    /**
     * Les tests partent d'une table sans réglage de navigation, quel que soit son état (base réutilisée, PostgreSQL) :
     * ils ne supposent pas que la base est vierge.
     */
    @BeforeEach
    void withoutNavSettings() {
        jdbc.update("DELETE FROM app_settings WHERE setting_key IN ('nav_order', 'nav_order_mobile', 'nav_menus', 'nav_menus_mobile', "
                + "'hidden_nav', 'hidden_nav_mobile') OR setting_key LIKE 'nav_label:%'");
    }

    /** Pose une valeur dans app_settings comme l'aurait laissée une version précédente (ou une main), que la clé existe ou non. */
    private void store(String key, String value) {
        jdbc.update("DELETE FROM app_settings WHERE setting_key = ?", key);
        jdbc.update("INSERT INTO app_settings (setting_key, setting_value) VALUES (?, ?)", key, value);
    }

    @Test
    void boardOrderIsIndependentByDeviceAndTab() throws Exception {
        String todo = "{\"boardOrder\":{\"device\":\"mobile\",\"key\":\"board:todo\",\"first\":true}}";
        save(membre(), todo).andExpect(status().isForbidden());
        save(admin(), todo).andExpect(status().isOk()).andExpect(jsonPath("$.boardFirstMobile[0]").value("board:todo"));
        save(admin(), todo.replace("mobile", "desktop").replace("todo", "upcoming")).andExpect(status().isOk());
        save(admin(), todo.replace("mobile", "other")).andExpect(status().isBadRequest());
        save(admin(), todo.replace("board:todo", "planning:list")).andExpect(status().isBadRequest());
        save(admin(), todo.replace("true", "false")).andExpect(status().isOk());
        var current = settings();
        assertTrue(current.get("boardFirstMobile").isEmpty());
        assertEquals("[\"board:upcoming\"]", current.get("boardFirst").toString());
    }

    private String stored(String key) {
        List<String> values = jdbc.queryForList("SELECT setting_value FROM app_settings WHERE setting_key = ?", String.class, key);
        return values.isEmpty() ? null : values.get(0);
    }

    private static String label(String key, String label) {
        return "{\"navLabel\":{\"key\":\"" + key + "\",\"label\":" + (label == null ? "null" : "\"" + label + "\"") + "}}";
    }

    private static String move(String device, String key, String menu, String before) {
        return "{\"navMove\":{\"device\":\"" + device + "\",\"key\":\"" + key + "\",\"menu\":" + (menu == null ? "null" : "\"" + menu + "\"")
                + ",\"before\":" + (before == null ? "null" : "\"" + before + "\"") + "}}";
    }

    private List<String> history() {
        return jdbc.queryForList("SELECT label FROM change_log ORDER BY id", String.class);
    }

    @Test
    void labelsOrderAndMenuOfATabAreValidatedSavedOneChangeAtATimeAndLogged() throws Exception {
        // Sans réglage : rien de personnalisé, rien de déplacé (l'interface garde son organisation d'origine)
        JsonNode s = settings();
        assertEquals(0, s.get("navLabels").size());
        assertEquals(0, s.get("navMenus").size());
        assertEquals(0, s.get("navMenusMobile").size());
        assertEquals(0, s.get("navOrder").size());

        // Libellés : un menu et un onglet, communs aux deux appareils ; espaces autour retirés
        save(admin(), label("planning", "  Agenda  ")).andExpect(status().isOk()).andExpect(jsonPath("$.navLabels.planning").value("Agenda"));
        save(admin(), label("resources:stocks", "Matériel")).andExpect(status().isOk())
                .andExpect(jsonPath("$.navLabels['resources:stocks']").value("Matériel")).andExpect(jsonPath("$.navLabels.planning").value("Agenda"));
        save(admin(), label("settings", "Réglages")).andExpect(status().isOk());
        save(admin(), label("home", "L'accueil « Asso » & <b>co</b>")).andExpect(status().isOk());
        assertEquals("Agenda", stored("nav_label:planning"));
        assertEquals("L'accueil « Asso » & <b>co</b>", settings().get("navLabels").get("home").asText(), "texte brut, rendu tel quel");
        // Refus : clé inconnue, trop long, plusieurs lignes ou caractère de contrôle
        save(admin(), label("inconnu", "X")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(containsString("inconnu")));
        save(admin(), label("planning:inconnu", "X")).andExpect(status().isBadRequest());
        save(admin(), label("planning", "x".repeat(31))).andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(containsString("30")));
        save(admin(), label("planning", "x".repeat(30))).andExpect(status().isOk());
        save(admin(), label("planning", "Deux\\nlignes")).andExpect(status().isBadRequest());
        save(admin(), label("planning", "Tab\\tulation")).andExpect(status().isBadRequest());
        save(admin(), label("planning", "Sens\\u202Einversé")).andExpect(status().isBadRequest());
        save(admin(), "{\"navLabel\":{\"label\":\"X\"}}").andExpect(status().isBadRequest());
        assertEquals("x".repeat(30), stored("nav_label:planning"));
        // Vide, absent, ou identique au libellé d'origine : libellé d'origine rétabli (plus rien d'enregistré)
        save(admin(), label("planning", "   ")).andExpect(status().isOk()).andExpect(jsonPath("$.navLabels.planning").doesNotExist());
        assertNull(stored("nav_label:planning"));
        save(admin(), label("resources:stocks", "Stocks")).andExpect(status().isOk());
        assertNull(stored("nav_label:resources:stocks"));
        save(admin(), label("settings", null)).andExpect(status().isOk());
        save(admin(), label("planning", "Agenda")).andExpect(status().isOk());

        // Réservé aux administrateurs : membre, bureau, sans jeton CSRF, sans connexion, « Vue comme »
        save(membre(), label("planning", "Pirate")).andExpect(status().isForbidden());
        save(bureau(), label("planning", "Pirate")).andExpect(status().isForbidden());
        save(bureau(), move("desktop", "resources:stocks", "planning", null)).andExpect(status().isForbidden());
        save(membre(), "{\"navReset\":{\"device\":\"desktop\"}}").andExpect(status().isForbidden());
        mvc.perform(put("/api/settings").with(admin()).contentType(MediaType.APPLICATION_JSON).content(label("planning", "Pirate")))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/settings").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(label("planning", "Pirate")))
                .andExpect(status().isUnauthorized());
        MockHttpSession session = new MockHttpSession();
        RequestPostProcessor realAdmin = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        mvc.perform(get("/api/me").session(session).with(realAdmin)).andExpect(status().isOk());
        mvc.perform(post("/api/me/view-as").session(session).with(realAdmin).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"profile\":\"MEMBRE\"}")).andExpect(status().isOk());
        mvc.perform(put("/api/settings").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(label("planning", "Pirate"))).andExpect(status().isForbidden());
        mvc.perform(put("/api/settings").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(move("desktop", "resources:stocks", "planning", null))).andExpect(status().isForbidden());
        assertEquals("Agenda", settings().get("navLabels").get("planning").asText());
        assertEquals(0, settings().get("navMenus").size());

        // Un onglet change de menu sur ordinateur : le smartphone, qui suivait l'ordinateur, garde ce qu'il avait
        save(admin(), move("desktop", "resources:stocks", "planning", "planning:timeline")).andExpect(status().isOk())
                .andExpect(jsonPath("$.navMenus['resources:stocks']").value("planning"))
                .andExpect(jsonPath("$.navMenusMobile").isEmpty())
                .andExpect(jsonPath("$.navOrderMobile").isEmpty());
        s = settings();
        List<String> order = json.convertValue(s.get("navOrder"), json.getTypeFactory().constructCollectionType(List.class, String.class));
        assertEquals(List.of("planning", "planning:list", "resources:stocks", "planning:timeline"), order.subList(1, 5));
        assertEquals(order.size(), order.stream().distinct().count(), "chaque menu et chaque onglet une seule fois");
        assertEquals("resources:stocks=planning", stored("nav_menus"));
        assertEquals("", stored("nav_order_mobile"));
        // Un autre administrateur, dont l'écran n'a pas suivi, change autre chose : les deux changements sont gardés
        save(admin(), move("desktop", "comms:photos", "resources", null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.navMenus['resources:stocks']").value("planning"))
                .andExpect(jsonPath("$.navMenus['comms:photos']").value("resources"));
        // Sur smartphone, séparément : ordre des menus, puis un autre onglet déplacé
        save(admin(), move("mobile", "comms", null, "planning")).andExpect(status().isOk())
                .andExpect(jsonPath("$.navOrderMobile[0]").value("home")).andExpect(jsonPath("$.navOrderMobile[1]").value("comms"))
                .andExpect(jsonPath("$.navMenusMobile").isEmpty());
        save(admin(), move("mobile", "admin:history", "bureau", null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.navMenusMobile['admin:history']").value("bureau"))
                .andExpect(jsonPath("$.navMenus['admin:history']").doesNotExist());
        // Demandes incohérentes : 400 avec un message, rien n'est enregistré
        String menusBefore = stored("nav_menus");
        String orderBefore = stored("nav_order");
        save(admin(), move("tablette", "resources:stocks", "planning", null)).andExpect(status().isBadRequest());
        save(admin(), move("desktop", "resources:inconnu", "planning", null)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("inconnu")));
        save(admin(), move("desktop", "resources:docs", "home", null)).andExpect(status().isBadRequest());
        save(admin(), move("desktop", "resources:docs", "planning", "comms:chat")).andExpect(status().isBadRequest());
        save(admin(), move("desktop", "admin:access", "planning", null)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("Administration")));
        save(admin(), move("desktop", "planning", "comms", null)).andExpect(status().isBadRequest());
        save(admin(), "{\"navMove\":{\"device\":\"desktop\"}}").andExpect(status().isBadRequest());
        save(admin(), "{\"navReset\":{\"device\":\"partout\"}}").andExpect(status().isBadRequest());
        assertEquals(menusBefore, stored("nav_menus"));
        assertEquals(orderBefore, stored("nav_order"));

        // Historique : une mention par changement, au nom de son auteur ; rien pour les demandes refusées
        List<String> log = history();
        assertTrue(log.contains("Menus : « Planning » renommé « Agenda »"), log.toString());
        assertTrue(log.contains("Menus : libellé d'origine rétabli pour « Ressources › Stocks »"), log.toString());
        assertTrue(log.contains("Menus (ordinateur) : « Ressources › Stocks » déplacé dans « Planning »"), log.toString());
        assertTrue(log.contains("Menus (smartphone) : ordre des menus modifié"), log.toString());
        assertTrue(log.contains("Menus (smartphone) : « Administration › Historique » déplacé dans « Espace bureau »"), log.toString());
        assertFalse(log.toString().contains("Pirate"), log.toString());
        assertEquals("admin", jdbc.queryForObject("SELECT MIN(username) FROM change_log WHERE label LIKE 'Menus%'", String.class));
        int entries = log.size();

        // Rétablir l'organisation d'origine d'un appareil : ordre et menus de cet appareil seulement ; libellés gardés
        save(admin(), "{\"navReset\":{\"device\":\"desktop\"}}").andExpect(status().isOk())
                .andExpect(jsonPath("$.navOrder").isEmpty()).andExpect(jsonPath("$.navMenus").isEmpty())
                .andExpect(jsonPath("$.navMenusMobile['admin:history']").value("bureau"))
                .andExpect(jsonPath("$.navOrderMobile[1]").value("comms"))
                .andExpect(jsonPath("$.navLabels.planning").value("Agenda"));
        assertEquals(entries + 1, history().size());
        assertEquals("Menus (ordinateur) : organisation d'origine rétablie", history().get(entries));
        save(admin(), "{\"navReset\":{\"device\":\"mobile\"}}").andExpect(status().isOk())
                .andExpect(jsonPath("$.navOrderMobile").isEmpty()).andExpect(jsonPath("$.navMenusMobile").isEmpty());
    }

    @Test
    void formerSettingsStayHonouredBackupCarriesMenusAndMaskedTabStaysRefusedWhereverItIsShown() throws Exception {
        // Réglages enregistrés par la version précédente (flèches, masquage) : rendus tels quels, le smartphone suit l'ordinateur
        store("nav_order", "comms,planning:todo,ancien:onglet");
        store("hidden_nav", "resources:stocks");
        JsonNode s = settings();
        assertEquals("[\"comms\",\"planning:todo\",\"ancien:onglet\"]", s.get("navOrder").toString());
        assertEquals(s.get("navOrder"), s.get("navOrderMobile"));
        assertEquals("[\"resources:stocks\"]", s.get("hiddenNav").toString());
        assertEquals("[\"resources:stocks\"]", s.get("hiddenNavMobile").toString());
        assertEquals(0, s.get("navMenus").size());
        // L'ancienne interface (encore ouverte dans un navigateur) envoie toujours la liste entière : acceptée comme avant
        save(admin(), "{\"navOrder\":[\"comms\",\"planning:todo\",\"planning:list\"]}").andExpect(status().isOk());
        // Premier changement par glisser-déposer : il part de l'ordre enregistré (Échanges reste en tête, « À faire » premier)
        save(admin(), move("desktop", "resources:stocks", "planning", null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.navOrder[0]").value("comms")).andExpect(jsonPath("$.navOrder[1]").value("comms:chat"))
                .andExpect(jsonPath("$.navOrderMobile[2]").value("ancien:onglet"));
        List<String> order = List.of(stored("nav_order").split(","));
        assertEquals(List.of("planning", "planning:todo", "planning:list", "planning:timeline", "planning:upcoming",
                "resources:stocks"), order.subList(order.indexOf("planning"), order.indexOf("planning") + 6));
        // Les clés que lit l'ancienne version gardent leur forme (retour arrière) : listes de clés séparées par des virgules
        assertTrue(stored("nav_order").matches("[a-z:,]+"), stored("nav_order"));
        assertEquals("resources:stocks", stored("hidden_nav"));
        // Valeurs enregistrées invalides (modifiées à la main) : ignorées à la lecture, sans erreur
        store("nav_menus", "resources:stocks=planning,admin:access=planning,x=y,,comms:chat=home");
        store("nav_label:ancien", "Vieux");
        store("nav_label:comms", "Vie de l'asso");
        s = settings();
        assertEquals("{\"resources:stocks\":\"planning\"}", s.get("navMenus").toString());
        assertEquals("{\"comms\":\"Vie de l'asso\"}", s.get("navLabels").toString());

        // Onglet masqué sur les deux appareils : ses écritures restent refusées, où qu'il soit affiché
        long stock = jdbc.queryForObject("SELECT MIN(id) FROM stock_items", Long.class);
        String note = "{\"notes\":\"essai\"}";
        mvc.perform(put("/api/stocks/" + stock).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(note))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value(containsString("masquée")));
        save(admin(), move("mobile", "resources:stocks", "comms", null)).andExpect(status().isOk());
        mvc.perform(put("/api/stocks/" + stock).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(note))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/stocks/" + stock).with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(note))
                .andExpect(status().isOk());
        // Réaffiché sur un appareil : de nouveau accepté, toujours sans tenir compte du menu
        save(admin(), "{\"navMask\":{\"device\":\"mobile\",\"key\":\"resources:stocks\",\"hidden\":false}}").andExpect(status().isOk());
        mvc.perform(put("/api/stocks/" + stock).with(bureau()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(note))
                .andExpect(status().isOk());
        // Un onglet réservé affiché dans un menu ouvert à tous reste réservé (les droits ne dépendent pas du menu)
        save(admin(), move("desktop", "admin:history", "planning", null)).andExpect(status().isOk());
        mvc.perform(get("/api/changes").with(membre())).andExpect(status().isForbidden());
        mvc.perform(get("/api/changes").with(bureau())).andExpect(status().isForbidden());

        // Sauvegarde : libellés, ordre et menus sont dans le fichier, et reviennent à l'import
        save(admin(), label("planning", "Agenda")).andExpect(status().isOk());
        String before = settings().toString();
        String exported = mvc.perform(post("/api/backup/export").with(admin()).with(csrf())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(exported.contains("nav_label:planning") && exported.contains("nav_menus_mobile"), "réglages des menus exportés");
        save(admin(), "{\"navReset\":{\"device\":\"desktop\"}}").andExpect(status().isOk());
        save(admin(), "{\"navReset\":{\"device\":\"mobile\"}}").andExpect(status().isOk());
        save(admin(), label("planning", "")).andExpect(status().isOk());
        save(admin(), label("comms", "")).andExpect(status().isOk());
        assertEquals(0, settings().get("navLabels").size());
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(exported))
                .andExpect(status().isOk());
        assertEquals(before, settings().toString());
        assertEquals("Agenda", stored("nav_label:planning"));
    }

    /**
     * « Administration › Identité » (le bloc « Identité de l'association », auparavant dans Paramètres › Apparence)
     * arrive dans une installation dont les menus sont déjà réglés : rien de ce qui est enregistré n'est récrit ni
     * réordonné, l'onglet se règle comme les autres onglets d'Administration (libellé, ordre, autre menu), et ses
     * routes restent réservées aux administrateurs où qu'il soit affiché.
     */
    @Test
    void identityTabJoinsAnInstallationWhoseMenusWereAlreadySet() throws Exception {
        // Réglages enregistrés AVANT l'existence de l'onglet : ordre complet de chaque appareil (glisser-déposer),
        // onglet d'Administration rangé ailleurs, onglets masqués, libellés choisis
        String desktop = "home,comms,comms:chat,comms:polls,comms:messages,comms:photos,planning,planning:todo,planning:list,"
                + "planning:timeline,planning:board,planning:upcoming,admin:history,people,people:presences,resources,resources:stocks,"
                + "resources:docs,resources:cr,resources:admin,resources:notes,admin,admin:backup,admin:overview,admin:accounts,"
                + "admin:bureau,admin:access,admin:mail,admin:season,bureau,bureau:overview,bureau:events,bureau:adherents,bureau:gym,"
                + "bureau:messages,bureau:email";
        String mobile = "home,people,people:presences,planning,planning:upcoming,admin,admin:access,admin:overview";
        store("nav_order", desktop);
        store("nav_order_mobile", mobile);
        store("nav_menus", "admin:history=planning");
        store("nav_menus_mobile", "");
        store("hidden_nav", "resources:stocks");
        store("hidden_nav_mobile", "resources:stocks,comms:polls");
        store("nav_label:admin", "Réglages");
        store("nav_label:admin:access", "Droits");

        // Lecture : tout est rendu tel quel, rien n'est récrit en base
        JsonNode s = settings();
        assertEquals(desktop, String.join(",", keys(s.get("navOrder"))));
        assertEquals(mobile, String.join(",", keys(s.get("navOrderMobile"))));
        assertEquals("{\"admin:history\":\"planning\"}", s.get("navMenus").toString());
        assertEquals("{\"admin\":\"Réglages\",\"admin:access\":\"Droits\"}", s.get("navLabels").toString());
        assertEquals("[\"resources:stocks\",\"comms:polls\"]", s.get("hiddenNavMobile").toString());
        assertEquals(desktop, stored("nav_order"));
        assertEquals(mobile, stored("nav_order_mobile"));

        // Le serveur connaît l'onglet : son libellé se choisit, sans toucher à l'ordre
        save(admin(), label("admin:identity", "Notre association")).andExpect(status().isOk())
                .andExpect(jsonPath("$.navLabels['admin:identity']").value("Notre association"))
                .andExpect(jsonPath("$.navLabels['admin:access']").value("Droits"));
        assertEquals(desktop, stored("nav_order"));
        // Premier déplacement : il part de ce qui est enregistré (l'onglet, jamais cité, était à la fin d'Administration)
        save(admin(), move("desktop", "admin:identity", "admin", "admin:overview")).andExpect(status().isOk())
                .andExpect(jsonPath("$.navMenus['admin:history']").value("planning"))
                .andExpect(jsonPath("$.navMenus['admin:identity']").doesNotExist());
        List<String> order = List.of(stored("nav_order").split(","));
        assertEquals(List.of("admin", "admin:backup", "admin:identity", "admin:overview"),
                order.subList(order.indexOf("admin"), order.indexOf("admin") + 4));
        // « Comptabilité », ajouté depuis lui aussi, vient de même à la fin de son menu (Espace bureau)
        int bureauEnd = order.indexOf("bureau:email");
        assertEquals("bureau:accounting", order.get(bureauEnd + 1));
        assertEquals(desktop.replace("admin:bureau,", "").replace("planning:board,", ""), order.stream().filter(key -> !key.equals("admin:identity") && !key.equals("bureau:accounting") && !key.equals("admin:security")
                && !key.equals("festival") && !key.startsWith("festival:"))
                .collect(java.util.stream.Collectors.joining(",")), "aucun menu ni aucun autre onglet n'a changé de place");
        assertEquals("admin:history=planning", stored("nav_menus"));
        assertEquals(mobile, stored("nav_order_mobile"), "le smartphone garde son ordre");
        // Comme les autres onglets d'Administration, il se range dans un autre menu ; « Accès et affichage » seul reste fixe
        save(admin(), move("mobile", "admin:identity", "planning", null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.navMenusMobile['admin:identity']").value("planning"))
                .andExpect(jsonPath("$.navOrderMobile[0]").value("home")).andExpect(jsonPath("$.navOrderMobile[1]").value("people"));
        save(admin(), move("mobile", "admin:access", "planning", null)).andExpect(status().isBadRequest());
        // Les onglets masqués et les libellés d'avant sont intacts
        assertEquals("resources:stocks", stored("hidden_nav"));
        assertEquals("resources:stocks,comms:polls", stored("hidden_nav_mobile"));
        assertEquals("Réglages", stored("nav_label:admin"));

        // Droits inchangés : affiché dans un menu ouvert à tous, l'écran reste celui des administrateurs
        String pirate = "{\"name\":\"Pirate\"}";
        for (RequestPostProcessor who : List.of(membre(), bureau())) {
            mvc.perform(get("/api/settings/organization").with(who)).andExpect(status().isForbidden());
            mvc.perform(put("/api/settings/organization").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(pirate))
                    .andExpect(status().isForbidden());
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/settings/organization/logo")
                    .with(who).with(csrf())).andExpect(status().isForbidden());
            save(who, label("admin:identity", "Pirate")).andExpect(status().isForbidden());
            save(who, move("desktop", "admin:identity", "planning", null)).andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/settings/organization")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/settings/organization").with(admin())).andExpect(status().isOk());
        assertEquals("Notre association", settings().get("navLabels").get("admin:identity").asText());

        // Historique : l'onglet y est nommé par son menu et son libellé d'origine
        List<String> log = history();
        assertTrue(log.contains("Menus : « Administration › Identité » renommé « Notre association »"), log.toString());
        assertTrue(log.contains("Menus (ordinateur) : ordre des onglets de « Administration » modifié"), log.toString());
        assertTrue(log.contains("Menus (smartphone) : « Administration › Identité » déplacé dans « Planning »"), log.toString());
        assertFalse(log.toString().contains("Pirate"), log.toString());

        // Organisation d'origine rétablie : l'onglet est le deuxième d'Administration ; libellé d'origine sur demande
        save(admin(), "{\"navReset\":{\"device\":\"desktop\"}}").andExpect(status().isOk()).andExpect(jsonPath("$.navOrder").isEmpty());
        save(admin(), move("desktop", "admin:history", "admin", "admin:overview")).andExpect(status().isOk());
        order = List.of(stored("nav_order").split(","));
        assertEquals(List.of("admin", "admin:history", "admin:overview", "admin:identity", "admin:accounts"),
                order.subList(order.indexOf("admin"), order.indexOf("admin") + 5));
        save(admin(), label("admin:identity", "Identité")).andExpect(status().isOk())
                .andExpect(jsonPath("$.navLabels['admin:identity']").doesNotExist());
        assertNull(stored("nav_label:admin:identity"));
    }

    private List<String> keys(JsonNode array) {
        return json.convertValue(array, json.getTypeFactory().constructCollectionType(List.class, String.class));
    }
}
