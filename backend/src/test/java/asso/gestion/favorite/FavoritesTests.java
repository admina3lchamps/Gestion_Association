package asso.gestion.favorite;

import asso.gestion.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Favoris personnels (étoile des tâches, événements, « À faire », entrées administratives, notes, comptes rendus,
 * articles du stock et sondages) et bloc « Favoris » de l'Accueil : étanchéité entre comptes, saison en cours, droits
 * et onglets masqués, élément supprimé puis restauré, consultation seule, « Vue comme », sauvegarde.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class FavoritesTests {

    private static final String URL = "/api/me/favorites";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor alice() {
        return user("Alice").roles("MEMBRE");
    }

    private static RequestPostProcessor bob() {
        return user("bob").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"),
                new SimpleGrantedAuthority("ROLE_BUREAU"), new SimpleGrantedAuthority("ROLE_ADMIN"),
                new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
    }

    private JsonNode ok(MockHttpServletRequestBuilder request, RequestPostProcessor who) throws Exception {
        return json.readTree(mvc.perform(request.with(who).with(csrf())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode read(MockHttpSession session) throws Exception {
        return json.readTree(mvc.perform(get(URL).session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode star(String kind, long id, RequestPostProcessor who) throws Exception {
        return ok(put(URL + "/" + kind + "/" + id), who);
    }

    private void settings(String body) throws Exception {
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
    }

    /** « type:identifiant » de chaque ligne du bloc, dans l'ordre rendu. */
    private static List<String> rows(JsonNode favorites) {
        List<String> rows = new ArrayList<>();
        favorites.get("items").forEach(i -> rows.add(i.get("kind").asText() + ":" + i.get("id").asLong()));
        return rows;
    }

    private static List<Long> keys(JsonNode favorites, String kind) {
        List<Long> ids = new ArrayList<>();
        favorites.get("keys").path(kind).forEach(n -> ids.add(n.asLong()));
        return ids;
    }

    /** Insère une ligne et rend son identifiant (le plus grand de la table). */
    private long insert(String sql, Object... args) {
        jdbc.update(sql, args);
        return jdbc.queryForObject("SELECT MAX(id) FROM " + sql.split(" ")[2], Long.class);
    }

    private int stored() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM favorites", Integer.class);
    }

    @Test
    void starsArePersonalListedForTheCurrentSeasonAndFollowTheirItem() throws Exception {
        long season = jdbc.queryForObject("SELECT id FROM seasons WHERE start_year = 2026", Long.class);
        long event = jdbc.queryForObject("SELECT MIN(event_id) FROM planning_tasks", Long.class);
        jdbc.update("UPDATE association_events SET datej = '2026-10-31' WHERE id = ?", event);
        long task = jdbc.queryForObject("SELECT MIN(id) FROM planning_tasks WHERE event_id = ?", Long.class, event);
        long otherTask = jdbc.queryForObject("SELECT MAX(id) FROM planning_tasks WHERE event_id = ?", Long.class, event);
        long todo = insert("INSERT INTO todo_items (title, due_date, done) VALUES ('Achat d''un pétrin', '2027-01-15', FALSE)");
        long entry = jdbc.queryForObject("SELECT MIN(id) FROM admin_accounts", Long.class);
        String identifier = "IDENT-4242";
        jdbc.update("UPDATE admin_accounts SET identifier = ?, password = 'MotDePasse-4242' WHERE id = ?", identifier, entry);
        long section = jdbc.queryForObject("SELECT MIN(id) FROM note_sections", Long.class);
        long note = insert("INSERT INTO note_pages (section_id, title, body) VALUES (?, 'Recette des crêpes', '<p>Secret</p>')", section);
        long minutes = insert("INSERT INTO cr_links (title, url, meeting_date, season_id) VALUES ('CR de rentrée', 'https://comptes-rendus.example/cr', '2026-09-20', ?)", season);
        long stock = jdbc.queryForObject("SELECT MIN(id) FROM stock_items", Long.class);
        jdbc.update("UPDATE stock_items SET quantity = 2, unit = 'unités' WHERE id = ?", stock);
        long poll = insert("INSERT INTO polls (title, closed, season_id) VALUES ('Date du repas', FALSE, ?)", season);
        int history = jdbc.queryForObject("SELECT COUNT(*) FROM change_log", Integer.class);

        // Sans rien : bloc vide, aucune clé
        JsonNode empty = ok(get(URL), alice());
        assertEquals(0, empty.get("items").size());
        assertEquals(0, empty.get("keys").size());

        // Refus : sans connexion, sans rôle, type inconnu, élément inexistant
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
        mvc.perform(put(URL + "/task/" + task).with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(get(URL).with(user("invite").roles("AUTRE"))).andExpect(status().isForbidden());
        mvc.perform(put(URL + "/task/" + task).with(user("invite").roles("AUTRE")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(put(URL + "/photo/1").with(alice()).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(delete(URL + "/TASK/1").with(alice()).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(put(URL + "/task/999999").with(alice()).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(put(URL + "/note/999999").with(alice()).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(put(URL + "/task/abc").with(alice()).with(csrf())).andExpect(status().isBadRequest());
        assertEquals(0, stored());

        // Une étoile : la réponse porte les clés et le bloc ; deux fois = une seule ligne
        JsonNode one = star("task", task, alice());
        assertEquals(List.of(task), keys(one, "task"));
        assertEquals(List.of("task:" + task), rows(one));
        star("task", task, alice());
        assertEquals(1, stored());
        assertEquals("alice", jdbc.queryForObject("SELECT username FROM favorites", String.class), "compte en minuscules");
        JsonNode line = one.get("items").get(0);
        assertEquals(jdbc.queryForObject("SELECT description FROM planning_tasks WHERE id = ?", String.class, task), line.get("label").asText());
        assertEquals(jdbc.queryForObject("SELECT name FROM association_events WHERE id = ?", String.class, event), line.get("sub").asText());
        assertTrue(line.get("date").isString(), "échéance de la tâche : " + line);

        // Les huit types, dans l'ordre des types puis du plus récent au plus ancien
        star("poll", poll, alice());
        star("stock", stock, alice());
        star("minutes", minutes, alice());
        star("note", note, alice());
        star("admin", entry, alice());
        star("todo", todo, alice());
        star("event", event, alice());
        jdbc.update("UPDATE favorites SET created_at = TIMESTAMP '2026-01-01 10:00:00' WHERE kind = 'task'");
        JsonNode all = star("task", otherTask, alice());
        assertEquals(List.of("task:" + otherTask, "task:" + task, "event:" + event, "todo:" + todo, "admin:" + entry,
                "note:" + note, "minutes:" + minutes, "stock:" + stock, "poll:" + poll), rows(all));
        assertEquals(all, ok(get(URL), alice()), "la lecture rend la même chose que la bascule");
        // Ce que montre chaque ligne — jamais plus que l'écran de l'élément : ni identifiant, ni corps de note, ni adresse
        String text = all.toString();
        assertFalse(text.contains(identifier), "identifiant de l'entrée administrative");
        assertFalse(text.contains("Secret"), "corps de la note");
        assertFalse(text.contains("comptes-rendus.example"), "adresse du compte rendu");
        assertFalse(text.contains("MotDePasse-4242"), "mot de passe de l'entrée administrative (réservé au bureau)");
        for (JsonNode item : all.get("items")) {
            assertEquals(Set.of("kind", "id", "label", "sub", "date", "done", "cancelled"), new TreeSet<>(item.propertyNames()), item.toString());
        }
        assertEquals("2026-10-31", all.get("items").get(2).get("date").asText());
        assertEquals("Achat d'un pétrin", all.get("items").get(3).get("label").asText());
        assertEquals("2027-01-15", all.get("items").get(3).get("date").asText());
        assertEquals(jdbc.queryForObject("SELECT name FROM admin_accounts WHERE id = ?", String.class, entry),
                all.get("items").get(4).get("label").asText());
        assertEquals("Recette des crêpes", all.get("items").get(5).get("label").asText());
        assertEquals("2026-09-20", all.get("items").get(6).get("date").asText());
        assertEquals("2 unités", all.get("items").get(7).get("sub").asText());
        assertFalse(all.get("items").get(8).get("done").asBoolean());
        // Tâche annulée : signalée comme telle, ni faite ni à faire (l'écran la montre « Annulé », jamais en retard)
        assertFalse(all.get("items").get(0).get("cancelled").asBoolean());
        String otherStatus = jdbc.queryForObject("SELECT status FROM planning_tasks WHERE id = ?", String.class, otherTask);
        jdbc.update("UPDATE planning_tasks SET status = 'Annulé' WHERE id = ?", otherTask);
        JsonNode cancelled = ok(get(URL), alice()).get("items").get(0);
        assertEquals(otherTask, cancelled.get("id").asLong());
        assertTrue(cancelled.get("cancelled").asBoolean(), cancelled.toString());
        assertFalse(cancelled.get("done").asBoolean());
        jdbc.update("UPDATE planning_tasks SET status = ? WHERE id = ?", otherStatus, otherTask);
        // Champ par champ : libellé, précision et date de chaque ligne se lisent déjà, pour ce même membre, dans
        // l'écran de l'élément (la précision d'un article du stock réunit deux champs de cet écran)
        Map<String, String> screens = Map.of("task", "/api/dashboard", "event", "/api/dashboard", "todo", "/api/todos",
                "admin", "/api/admin-accounts", "note", "/api/notes", "minutes", "/api/cr-links", "stock", "/api/stocks",
                "poll", "/api/polls");
        for (JsonNode item : all.get("items")) {
            String kind = item.get("kind").asText();
            String screen = ok(get(screens.get(kind)), alice()).toString();
            for (String field : List.of("label", "sub", "date")) {
                JsonNode value = item.get(field);
                if (!value.isNull() && !(kind.equals("stock") && field.equals("sub"))) {
                    assertTrue(screen.contains(value.toString()), field + " absent de l'écran de l'élément : " + item);
                }
            }
            if (kind.equals("stock")) {
                assertTrue(screen.contains("\"quantity\":2") && screen.contains("\"unit\":\"unités\""), screen);
            }
        }

        // Étanche : un autre membre, le bureau et l'administrateur ne voient rien de ces favoris ; chacun a les siens
        for (RequestPostProcessor other : List.of(bob(), bureau(), admin())) {
            JsonNode theirs = ok(get(URL), other);
            assertEquals(0, theirs.get("items").size());
            assertEquals(0, theirs.get("keys").size());
        }
        assertEquals(List.of("stock:" + stock), rows(star("stock", stock, bob())));
        assertEquals(9, rows(ok(get(URL), alice())).size());
        // Aucun des huit types n'est réservé au bureau : sa ligne ne porte rien de plus que celle d'un membre
        // (le mot de passe d'une entrée administrative, que seul le bureau lit dans la fiche, n'y est pas)
        JsonNode office = star("admin", entry, bureau());
        assertEquals(all.get("items").get(4), office.get("items").get(0));
        assertFalse(office.toString().contains("MotDePasse-4242"));
        assertEquals(0, rows(ok(delete(URL + "/admin/" + entry), bureau())).size());
        // Retirer : seulement le sien ; retirer deux fois ne fait rien de plus
        assertEquals(0, rows(ok(delete(URL + "/stock/" + stock), bob())).size());
        ok(delete(URL + "/stock/" + stock), bob());
        assertEquals(9, stored());

        // Saison passée : l'étoile se pose (préférence personnelle, pas de refus « saison terminée »), reste dans les
        // clés, mais le bloc ne montre que la saison en cours
        long past = insert("INSERT INTO seasons (start_year) VALUES (2024)");
        long oldEvent = insert("INSERT INTO association_events (season_id, name, datej) VALUES (?, 'Loto 2024', '2024-11-10')", past);
        long oldTask = insert("INSERT INTO planning_tasks (event_id, description) VALUES (?, 'Réserver la salle')", oldEvent);
        long oldMinutes = insert("INSERT INTO cr_links (title, url, season_id) VALUES ('CR 2024', 'https://comptes-rendus.example/2024', ?)", past);
        long oldPoll = insert("INSERT INTO polls (title, closed, season_id) VALUES ('Sondage 2024', TRUE, ?)", past);
        star("task", oldTask, alice());
        star("event", oldEvent, alice());
        star("minutes", oldMinutes, alice());
        JsonNode withPast = star("poll", oldPoll, alice());
        assertEquals(9, rows(withPast).size());
        assertTrue(keys(withPast, "task").contains(oldTask) && keys(withPast, "event").contains(oldEvent)
                && keys(withPast, "minutes").contains(oldMinutes) && keys(withPast, "poll").contains(oldPoll), withPast.toString());
        // Compte rendu et sondage sans saison (ancienne sauvegarde) : saison en cours
        jdbc.update("UPDATE cr_links SET season_id = NULL WHERE id = ?", oldMinutes);
        jdbc.update("UPDATE polls SET season_id = NULL WHERE id = ?", oldPoll);
        JsonNode nowCurrent = ok(get(URL), alice());
        assertTrue(rows(nowCurrent).contains("minutes:" + oldMinutes) && rows(nowCurrent).contains("poll:" + oldPoll), nowCurrent.toString());
        assertTrue(nowCurrent.toString().contains("\"done\":true"), "sondage clos");

        // Élément supprimé : il disparaît du bloc et des clés, la lecture n'échoue pas ; restauré depuis l'Historique
        // (même identifiant), il retrouve son étoile
        mvc.perform(delete("/api/todos/" + todo).with(bureau()).with(csrf())).andExpect(status().is2xxSuccessful());
        int before = stored();
        JsonNode afterDelete = ok(get(URL), alice());
        assertFalse(rows(afterDelete).contains("todo:" + todo));
        assertFalse(keys(afterDelete, "todo").contains(todo));
        assertEquals(before, stored(), "la ligne du favori attend une restauration ; elle n'est purgée qu'à l'import d'une sauvegarde");
        long change = ok(get("/api/changes"), admin()).get(0).get("id").asLong();
        mvc.perform(post("/api/changes/" + change + "/undo").with(admin()).with(csrf())).andExpect(status().isOk());
        assertTrue(rows(ok(get(URL), alice())).contains("todo:" + todo));
        // Supprimer un événement emporte ses tâches : plus de ligne pour elles
        mvc.perform(delete("/api/events/" + event).with(bureau()).with(csrf())).andExpect(status().is2xxSuccessful());
        List<String> afterEvent = rows(ok(get(URL), alice()));
        assertFalse(afterEvent.contains("event:" + event) || afterEvent.contains("task:" + task), afterEvent.toString());

        // Rien de tout cela n'est écrit dans l'Historique (hors les deux suppressions et l'annulation ci-dessus)
        assertEquals(history + 3, jdbc.queryForObject("SELECT COUNT(*) FROM change_log", Integer.class));
    }

    @Test
    void hiddenTabsReadOnlyModeViewAsAndBackup() throws Exception {
        long stock = jdbc.queryForObject("SELECT MIN(id) FROM stock_items", Long.class);
        long task = jdbc.queryForObject("SELECT MIN(id) FROM planning_tasks", Long.class);
        long entry = jdbc.queryForObject("SELECT MIN(id) FROM admin_accounts", Long.class);
        star("stock", stock, alice());
        star("task", task, alice());

        // Session d'un administrateur (connexion simulée), qui a ses propres favoris
        MockHttpSession session = new MockHttpSession();
        var adminLogin = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "Chef@association.example").claim("name", "Chef"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        mvc.perform(get("/api/me").session(session).with(adminLogin)).andExpect(status().isOk());
        mvc.perform(put(URL + "/stock/" + stock).session(session).with(csrf())).andExpect(status().isOk());
        mvc.perform(put(URL + "/task/" + task).session(session).with(csrf())).andExpect(status().isOk());

        // Onglet Stocks masqué sur ordinateur seulement : toujours proposé sur smartphone, rien ne change
        settings("{\"hiddenNav\":[\"resources:stocks\"],\"hiddenNavMobile\":[]}");
        assertEquals(List.of("task:" + task, "stock:" + stock), rows(ok(get(URL), alice())));
        // Masqué partout : le type ne fuit plus par le bloc et ne s'ajoute plus, sauf pour les administrateurs ; rien n'est supprimé
        settings("{\"hiddenNav\":[\"resources:stocks\",\"resources:admin\"],\"hiddenNavMobile\":[\"resources:stocks\",\"resources:admin\"]}");
        assertEquals(List.of("task:" + task), rows(ok(get(URL), alice())));
        mvc.perform(put(URL + "/stock/" + stock).with(bob()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(put(URL + "/admin/" + entry).with(bureau()).with(csrf())).andExpect(status().isForbidden());
        // Même refus pour un identifiant qui n'existe pas : un type masqué ne dit pas ce qui existe
        mvc.perform(put(URL + "/stock/999999").with(bob()).with(csrf())).andExpect(status().isForbidden());
        ok(delete(URL + "/stock/999"), alice());
        assertEquals(4, stored());
        assertEquals(List.of("task:" + task, "stock:" + stock), rows(read(session)));
        // « Vue comme » un membre : le rôle affiché décide ; les favoris masqués ne sont pas supprimés
        mvc.perform(post("/api/me/view-as").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"MEMBRE\"}")).andExpect(status().isOk());
        assertEquals(List.of("task:" + task), rows(read(session)));
        mvc.perform(put(URL + "/stock/" + stock).session(session).with(csrf())).andExpect(status().isForbidden());
        assertEquals(4, stored());
        // … et une étoile posée dans cette vue l'est au nom de l'administrateur lui-même
        long second = jdbc.queryForObject("SELECT MAX(id) FROM planning_tasks", Long.class);
        mvc.perform(put(URL + "/task/" + second).session(session).with(csrf())).andExpect(status().isOk());
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM favorites WHERE username = 'chef@association.example'", Integer.class));
        mvc.perform(delete(URL + "/task/" + second).session(session).with(csrf())).andExpect(status().isOk());
        // « Vue comme » une personne : ses favoris ne sont pas montrés, et rien ne s'écrit en son nom
        mvc.perform(get("/api/me").with(oidcLogin().idToken(t -> t.claim("preferred_username", "alice").claim("name", "Alice"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE")))).andExpect(status().isOk());
        mvc.perform(post("/api/me/view-as").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"MEMBRE\",\"username\":\"alice\"}")).andExpect(status().isOk());
        JsonNode asAlice = read(session);
        assertEquals(0, asAlice.get("items").size());
        assertEquals(0, asAlice.get("keys").size());
        mvc.perform(put(URL + "/task/" + task).session(session).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete(URL + "/task/" + task).session(session).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/me/view-as").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"ADMIN\"}")).andExpect(status().isOk());
        assertEquals(2, rows(read(session)).size());
        settings("{\"hiddenNav\":[],\"hiddenNavMobile\":[]}");

        // Chacun des cinq types qui ont un onglet à eux, masqué à son tour. Tant qu'un appareil le propose, rien ne
        // change. Masqué partout : un membre et le bureau ne peuvent ni l'ajouter ni le relire par les favoris (pas
        // même son libellé), « Vue comme un membre » comprise ; l'administrateur le garde ; rien n'est supprimé
        long season = jdbc.queryForObject("SELECT id FROM seasons WHERE start_year = 2026", Long.class);
        long section = jdbc.queryForObject("SELECT MIN(id) FROM note_sections", Long.class);
        jdbc.update("UPDATE admin_accounts SET name = 'Favori-admin' WHERE id = ?", entry);
        jdbc.update("UPDATE stock_items SET name = 'Favori-stock' WHERE id = ?", stock);
        Map<String, Long> tabbed = new LinkedHashMap<>();
        tabbed.put("admin", entry);
        tabbed.put("note", insert("INSERT INTO note_pages (section_id, title, body) VALUES (?, 'Favori-note', '')", section));
        tabbed.put("minutes", insert("INSERT INTO cr_links (title, url, season_id) VALUES ('Favori-minutes', 'https://comptes-rendus.example/cr', ?)", season));
        tabbed.put("stock", stock);
        tabbed.put("poll", insert("INSERT INTO polls (title, closed, season_id) VALUES ('Favori-poll', FALSE, ?)", season));
        Map<String, String> tabs = Map.of("admin", "resources:admin", "note", "resources:notes", "minutes", "resources:cr",
                "stock", "resources:stocks", "poll", "comms:polls");
        for (Map.Entry<String, Long> e : tabbed.entrySet()) {
            star(e.getKey(), e.getValue(), alice());
            mvc.perform(put(URL + "/" + e.getKey() + "/" + e.getValue()).session(session).with(csrf())).andExpect(status().isOk());
        }
        for (Map.Entry<String, Long> e : tabbed.entrySet()) {
            String kind = e.getKey();
            String address = URL + "/" + kind + "/" + e.getValue();
            String row = kind + ":" + e.getValue();
            String tab = tabs.get(kind);
            settings("{\"hiddenNav\":[],\"hiddenNavMobile\":[\"" + tab + "\"]}");
            assertTrue(rows(ok(get(URL), alice())).contains(row), "masqué sur smartphone seulement : " + row);
            settings("{\"hiddenNav\":[\"" + tab + "\"],\"hiddenNavMobile\":[\"" + tab + "\"]}");
            JsonNode member = ok(get(URL), alice());
            assertEquals(5, rows(member).size(), "la tâche et les quatre autres types : " + member);
            assertFalse(rows(member).stream().anyMatch(r -> r.startsWith(kind + ":")), member.toString());
            assertFalse(member.toString().contains("Favori-" + kind), "libellé d'un type masqué : " + member);
            for (RequestPostProcessor who : List.of(alice(), bob(), bureau())) {
                mvc.perform(put(address).with(who).with(csrf())).andExpect(status().isForbidden());
            }
            assertTrue(rows(read(session)).contains(row), "l'administrateur garde le type masqué : " + row);
            mvc.perform(post("/api/me/view-as").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"profile\":\"MEMBRE\"}")).andExpect(status().isOk());
            JsonNode viewed = read(session);
            assertEquals(5, rows(viewed).size(), viewed.toString());
            assertFalse(viewed.toString().contains("Favori-" + kind), "« Vue comme un membre », type masqué : " + viewed);
            mvc.perform(put(address).session(session).with(csrf())).andExpect(status().isForbidden());
            mvc.perform(post("/api/me/view-as").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"profile\":\"ADMIN\"}")).andExpect(status().isOk());
        }
        assertEquals(12, stored(), "masquer ne supprime aucun favori");
        settings("{\"hiddenNav\":[],\"hiddenNavMobile\":[]}");
        assertEquals(6, rows(ok(get(URL), alice())).size());
        jdbc.update("DELETE FROM favorites WHERE kind IN ('admin', 'note', 'minutes', 'poll')");

        // Consultation seule : l'étoile reste une préférence personnelle, comme l'apparence
        settings("{\"readOnlyMode\":true}");
        mvc.perform(post("/api/todos").with(bob()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"refusé\"}")).andExpect(status().isForbidden());
        assertEquals(List.of("stock:" + stock), rows(star("stock", stock, bob())));
        assertEquals(0, rows(ok(delete(URL + "/stock/" + stock), bob())).size());
        settings("{\"readOnlyMode\":false}");

        // Sauvegarde : la table voyage avec le fichier ; un favori dont l'élément n'existe plus n'est pas gardé à
        // l'import (les compteurs y sont recalés : son identifiant pourrait être redonné à un autre élément)
        long gone = jdbc.queryForObject("SELECT MAX(id) FROM stock_items", Long.class);
        star("stock", gone, alice());
        jdbc.update("DELETE FROM stock_items WHERE id = ?", gone);
        JsonNode backup = ok(post("/api/backup/export"), admin());
        assertEquals(5, backup.get("tables").get("favorites").size());
        jdbc.update("DELETE FROM favorites");
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(backup))).andExpect(status().isOk());
        assertEquals(4, stored());
        assertEquals(List.of("task:" + task, "stock:" + stock), rows(ok(get(URL), alice())));
        // L'identifiant libéré est redonné à l'article suivant : l'étoile de l'ancien ne « revient » pas sur lui
        long reused = insert("INSERT INTO stock_items (name) VALUES ('Nouvel article')");
        assertEquals(gone, reused, "compteur recalé par l'import");
        assertFalse(keys(ok(get(URL), alice()), "stock").contains(reused));
        // Fichier d'avant les favoris (sans la table) : il s'importe ; les favoris, qui désigneraient d'autres éléments, sont vidés
        ObjectNode older = (ObjectNode) backup.deepCopy();
        ((ObjectNode) older.get("tables")).remove("favorites");
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(older))).andExpect(status().isOk());
        assertEquals(0, stored());
        assertEquals(0, ok(get(URL), alice()).get("items").size());
    }
}
