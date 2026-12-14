package asso.gestion.history;

import asso.gestion.security.AvatarController;
import asso.gestion.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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
 * Auteur d'un compte rendu, d'un message du bureau et d'un élément « À faire » : gardé par son compte
 * ({@code created_by_username}, V66) en plus de son nom affiché, jamais retrouvé par ce nom ; la pastille reçoit la clé
 * de l'image du compte ({@code createdByKey}). « Mes tâches à venir » désigne le membre relié par sa personne
 * ({@code memberPersonId}). Ligne écrite avant : compte retrouvé dans l'Historique seulement s'il ne laisse aucun doute
 * ({@link AuthorAccountConversion}). La sauvegarde garde le compte, et une sauvegarde d'avant V66 s'importe toujours.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AuthorAccountTests {

    /** Deux comptes différents, au même nom affiché. */
    private static final String A = "camille.a@association.example";
    private static final String B = "camille.b@association.example";
    private static final String SAME_NAME = "Camille Martin";
    private static final List<String> TABLES = List.of("cr_links", "user_messages", "todo_items");

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private AuthorAccountConversion conversion;

    /** Compte Microsoft 365 du bureau, nommé « Camille Martin ». */
    private static RequestPostProcessor bureau(String login) {
        return oidcLogin()
                .idToken(t -> t.claim("preferred_username", login).claim("name", SAME_NAME))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"));
    }

    private static RequestPostProcessor admin() {
        return user("admin").authorities(
                new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
    }

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    @Test
    void eachAuthorIsKeptByItsAccountEvenUnderTheSameDisplayedName() throws Exception {
        String keyA = AvatarController.keyOf(A);
        String keyB = AvatarController.keyOf(B);
        assertNotEquals(keyA, keyB);

        // Deux comptes du même nom affiché créent chacun un compte rendu, un message du bureau et un « À faire »
        for (String login : List.of(A, B)) {
            JsonNode cr = read(send(post("/api/cr-links"), bureau(login), crBody("CR de " + login)).andExpect(status().isOk()));
            JsonNode message = read(send(post("/api/messages"), bureau(login), "{\"title\":\"Message de " + login + "\"}")
                    .andExpect(status().isOk()));
            JsonNode todo = read(send(post("/api/todos"), bureau(login), "{\"title\":\"À faire de " + login + "\"}")
                    .andExpect(status().isOk()));
            for (JsonNode created : List.of(cr, message, todo)) {
                assertEquals(SAME_NAME, created.get("createdBy").asText(), "nom affiché inchangé");
                assertEquals(AvatarController.keyOf(login), created.path("createdByKey").asText(), created.toString());
            }
        }

        // Relus par d'autres : chacun garde la clé de son compte, jamais celle de l'autre « Camille Martin »
        for (JsonNode list : List.of(read(mvc.perform(get("/api/cr-links").with(membre())).andExpect(status().isOk())),
                read(mvc.perform(get("/api/todos").with(membre())).andExpect(status().isOk())),
                read(mvc.perform(get("/api/messages").with(bureau(B))).andExpect(status().isOk())))) {
            int seen = 0;
            for (JsonNode row : list) {
                String title = row.get("title").asText();
                if (title.endsWith(" de " + A)) {
                    assertEquals(keyA, row.path("createdByKey").asText(), title);
                    seen++;
                } else if (title.endsWith(" de " + B)) {
                    assertEquals(keyB, row.path("createdByKey").asText(), title);
                    seen++;
                }
            }
            assertEquals(2, seen, list.toString());
        }

        // En base : le compte de l'auteur, en plus de son nom affiché (le nom n'est jamais relu pour trouver un compte)
        for (String table : TABLES) {
            assertEquals(List.of(A, B), jdbc.queryForList("SELECT created_by_username FROM " + table + " ORDER BY id", String.class), table);
            assertEquals(List.of(SAME_NAME, SAME_NAME), jdbc.queryForList("SELECT created_by FROM " + table + " ORDER BY id", String.class),
                    table);
        }

        // « Mes tâches à venir » : le membre relié au compte, désigné par l'identité de sa personne
        assertTrue(tasks(bureau(A)).path("memberPersonId").isNull(), "compte relié à personne");
        long monique = personOf("Monique");
        send(put("/api/member-links/" + A), admin(), "{\"personId\":" + monique + "}").andExpect(status().isOk());
        JsonNode mine = tasks(bureau(A));
        assertEquals("Monique", mine.get("memberName").asText());
        assertEquals(monique, mine.path("memberPersonId").asLong(), mine.toString());
        assertTrue(tasks(bureau(B)).path("memberPersonId").isNull(), "l'autre compte du même nom n'est relié à personne");
    }

    @Test
    void aRowWrittenBeforeGetsItsAuthorFromTheHistoryOnlyWhenItLeavesNoDoubt() throws Exception {
        // Lignes ajoutées par l'application : l'Historique nomme le compte qui a fait chaque action
        long kept = id(send(post("/api/cr-links"), bureau(A), crBody("Gardé")));
        long edited = id(send(post("/api/cr-links"), bureau(B), crBody("Modifié")));
        send(put("/api/cr-links/" + edited), bureau(A), crBody("Modifié par A")).andExpect(status().isOk());
        long twice = id(send(post("/api/cr-links"), bureau(A), crBody("Deux créations")));
        long deleted = id(send(post("/api/cr-links"), bureau(A), crBody("Une suppression")));
        long redated = id(send(post("/api/cr-links"), bureau(A), crBody("Autre date")));
        long restored = id(send(post("/api/cr-links"), bureau(A), crBody("Rétabli")));
        long creation = lastChange();
        send(delete("/api/cr-links/" + restored), bureau(B), null).andExpect(status().isNoContent());
        long deletion = lastChange();
        send(post("/api/changes/" + deletion + "/undo"), admin(), null).andExpect(status().isOk());
        long message = id(send(post("/api/messages"), bureau(A), "{\"title\":\"Message gardé\"}"));
        long messageRedated = id(send(post("/api/messages"), bureau(B), "{\"title\":\"Message d'une autre date\"}"));
        long todo = id(send(post("/api/todos"), bureau(A), "{\"title\":\"À faire gardé\"}"));
        long todoEdited = id(send(post("/api/todos"), bureau(B), "{\"title\":\"À faire modifié\"}"));
        send(put("/api/todos/" + todoEdited), bureau(A), "{\"title\":\"À faire modifié par A\",\"done\":true}").andExpect(status().isOk());
        long todoReplaced = id(send(post("/api/todos"), bureau(A), "{\"title\":\"À faire remplacé\"}"));
        long todoTwice = id(send(post("/api/todos"), bureau(A), "{\"title\":\"À faire créé deux fois\"}"));

        // Ce que l'Historique ne tranche pas : deux créations, une suppression, une autre date de création, un « À faire »
        // (sans date de création) dont le contenu a changé hors de l'Historique avant d'y être modifié, un nom seul
        history(B, "Ajout du compte rendu « Deux créations »", "cr_links", twice, null, "{\"id\":" + twice + "}");
        history(B, "Suppression du compte rendu « Une suppression »", "cr_links", deleted, "{\"id\":" + deleted + "}", null);
        history(B, "À faire : ajout de « À faire créé deux fois »", "todo_items", todoTwice, null, "{\"id\":" + todoTwice + "}");
        Timestamp otherDate = Timestamp.valueOf(LocalDateTime.of(2020, 1, 6, 18, 30));
        jdbc.update("UPDATE cr_links SET created_at = ? WHERE id = ?", otherDate, redated);
        jdbc.update("UPDATE user_messages SET created_at = ? WHERE id = ?", otherDate, messageRedated);
        jdbc.update("UPDATE todo_items SET title = 'Tout autre chose' WHERE id = ?", todoReplaced);
        send(put("/api/todos/" + todoReplaced), bureau(B), "{\"title\":\"Tout autre chose\",\"done\":true}").andExpect(status().isOk());
        jdbc.update("INSERT INTO cr_links (title, url, created_by, created_at, season_id) SELECT 'Nom seul', "
                + "'https://association.example/cr/nom', ?, created_at, season_id FROM cr_links WHERE id = ?", SAME_NAME, kept);
        long nameOnly = jdbc.queryForObject("SELECT MAX(id) FROM cr_links", Long.class);

        // Lignes et Historique comme avant V66 : aucun compte enregistré, l'Historique ne nomme le compte que de l'action
        for (String table : TABLES) {
            jdbc.update("UPDATE " + table + " SET created_by_username = NULL");
            for (String login : List.of(A, B)) {
                for (String column : List.of("before_json", "after_json")) {
                    jdbc.update("UPDATE change_log_row SET " + column + " = REPLACE(" + column + ", ?, '') WHERE table_name = ?",
                            ",\"created_by_username\":\"" + login + "\"", table);
                }
            }
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM change_log_row WHERE before_json LIKE '%\"created_by_username\":\"%' "
                + "OR after_json LIKE '%\"created_by_username\":\"%'", Integer.class));

        assertEquals(5, conversion.convert());
        assertEquals(A, accountOf("cr_links", kept));
        assertEquals(B, accountOf("cr_links", edited), "créé par B puis modifié par A : son auteur est B");
        assertEquals(A, accountOf("user_messages", message));
        assertEquals(A, accountOf("todo_items", todo));
        assertEquals(B, accountOf("todo_items", todoEdited), "créé par B puis modifié par A : son auteur est B");
        assertNull(accountOf("cr_links", twice), "deux créations");
        assertNull(accountOf("todo_items", todoTwice), "deux créations");
        assertNull(accountOf("cr_links", deleted), "une suppression");
        assertNull(accountOf("cr_links", restored), "supprimé puis rétabli par une annulation");
        assertNull(accountOf("cr_links", redated), "autre date de création");
        assertNull(accountOf("user_messages", messageRedated), "autre date de création");
        assertNull(accountOf("todo_items", todoReplaced), "contenu changé hors de l'Historique");
        assertNull(accountOf("cr_links", nameOnly), "rien dans l'Historique : le nom seul ne donne aucun compte");
        assertEquals(SAME_NAME, jdbc.queryForObject("SELECT created_by FROM cr_links WHERE id = ?", String.class, kept), "nom inchangé");

        // Réponses : la clé du compte retrouvé ; ailleurs aucune clé (initiales), même au nom de deux comptes
        JsonNode list = read(mvc.perform(get("/api/cr-links").with(membre())).andExpect(status().isOk()));
        assertEquals(AvatarController.keyOf(A), byId(list, kept).path("createdByKey").asText());
        assertEquals(AvatarController.keyOf(B), byId(list, edited).path("createdByKey").asText());
        assertTrue(byId(list, nameOnly).get("createdByKey").isNull());
        assertTrue(byId(list, twice).get("createdByKey").isNull());
        JsonNode todos = read(mvc.perform(get("/api/todos").with(membre())).andExpect(status().isOk()));
        assertEquals(AvatarController.keyOf(B), byId(todos, todoEdited).path("createdByKey").asText());
        assertTrue(byId(todos, todoReplaced).get("createdByKey").isNull());

        // Une annulation n'est jamais la création de l'auteur, même une fois la création et la suppression purgées
        jdbc.update("UPDATE change_log SET revert_of_id = NULL WHERE revert_of_id IN (?, ?)", creation, deletion);
        jdbc.update("DELETE FROM change_log WHERE id IN (?, ?)", creation, deletion);
        assertEquals(0, conversion.convert(), "à chaque démarrage, rien de plus n'est supposé");
        assertNull(accountOf("cr_links", restored));

        // « Annuler » reste possible pour l'auteur : ni la colonne ajoutée, ni le compte écrit hors de l'Historique ne
        // comptent comme une modification faite depuis
        JsonNode last = read(mvc.perform(get("/api/my-changes/last").with(bureau(A))).andExpect(status().isOk()));
        assertEquals("À faire : ajout de « À faire créé deux fois »", last.get("label").asText());
        JsonNode undone = read(send(post("/api/my-changes/" + last.get("id").asLong() + "/undo"), bureau(A), null)
                .andExpect(status().isOk()));
        assertEquals("À faire : modification de « À faire modifié »", undone.get("next").get("label").asText(),
                "ligne dont le compte a été retrouvé : son auteur peut encore annuler sa modification");
    }

    @Test
    void theAuthorAccountTravelsWithTheBackupAndAnOlderBackupStillImports() throws Exception {
        long cr = id(send(post("/api/cr-links"), bureau(A), crBody("CR sauvegardé")));
        long message = id(send(post("/api/messages"), bureau(A), "{\"title\":\"Message sauvegardé\"}"));
        long todo = id(send(post("/api/todos"), bureau(A), "{\"title\":\"À faire sauvegardé\"}"));
        long crOther = id(send(post("/api/cr-links"), bureau(B), crBody("CR repris")));
        long todoOther = id(send(post("/api/todos"), bureau(B), "{\"title\":\"À faire repris\"}"));

        // La sauvegarde porte le compte de l'auteur
        JsonNode file = read(send(post("/api/backup/export"), admin(), null).andExpect(status().isOk()));
        for (String table : TABLES) {
            for (JsonNode row : file.get("tables").get(table)) {
                assertTrue(row.hasNonNull("created_by_username"), table + " : " + row);
            }
        }
        assertEquals(A, row(file, "cr_links", cr).get("created_by_username").asText());
        assertEquals(B, row(file, "todo_items", todoOther).get("created_by_username").asText());

        // Sauvegarde récente : le compte revient du fichier
        for (String table : TABLES) {
            jdbc.update("UPDATE " + table + " SET created_by_username = 'autre@association.example'");
        }
        send(post("/api/backup/import"), admin(), file.toString()).andExpect(status().isOk());
        assertEquals(A, accountOf("cr_links", cr));
        assertEquals(A, accountOf("user_messages", message));
        assertEquals(A, accountOf("todo_items", todo));
        assertEquals(B, accountOf("cr_links", crOther));
        assertEquals(B, accountOf("todo_items", todoOther));

        // Sauvegarde d'avant V66 (sans la colonne) : elle s'importe toujours ; l'Historique redonne le compte des lignes
        // qu'il explique — le compte rendu d'une autre version a la même date de création, l'« À faire », qui n'en a
        // pas, a un autre contenu : rien n'est supposé
        ObjectNode legacy = (ObjectNode) file.deepCopy();
        for (String table : TABLES) {
            for (JsonNode row : legacy.get("tables").get(table)) {
                ((ObjectNode) row).remove("created_by_username");
            }
        }
        ((ObjectNode) row(legacy, "cr_links", crOther)).put("title", "CR repris (autre version)");
        ((ObjectNode) row(legacy, "todo_items", todoOther)).put("title", "Tout autre chose");
        send(post("/api/backup/import"), admin(), legacy.toString()).andExpect(status().isOk());
        assertEquals(A, accountOf("cr_links", cr));
        assertEquals(A, accountOf("user_messages", message));
        assertEquals(A, accountOf("todo_items", todo));
        assertEquals(B, accountOf("cr_links", crOther), "même compte rendu (même date de création) : son auteur reste");
        assertNull(accountOf("todo_items", todoOther), "contenu remplacé par l'import, sans date de création : aucun compte");
        assertEquals("Tout autre chose", jdbc.queryForObject("SELECT title FROM todo_items WHERE id = ?", String.class, todoOther));
        // … ni plus tard, l'import sorti de l'Historique (purge) : ce qui reste ne relie pas ce contenu à son auteur
        jdbc.update("DELETE FROM change_log WHERE label LIKE 'Import des données%'");
        assertEquals(0, conversion.convert());
        assertNull(accountOf("todo_items", todoOther));

        // Base neuve (ni ces lignes, ni Historique) : ce que l'import crée n'est jamais attribué à l'administrateur
        jdbc.update("DELETE FROM change_log_row");
        jdbc.update("DELETE FROM change_log");
        for (String table : TABLES) {
            jdbc.update("DELETE FROM " + table);
        }
        send(post("/api/backup/import"), admin(), legacy.toString()).andExpect(status().isOk());
        for (String table : TABLES) {
            assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class) > 0, table);
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE created_by_username IS NOT NULL",
                    Integer.class), table);
        }
    }

    // ----- Aides

    private static String crBody(String title) {
        return "{\"title\":\"" + title + "\",\"url\":\"https://association.example/cr/" + Math.abs(title.hashCode())
                + "\",\"meetingDate\":\"2026-09-24\"}";
    }

    /** Action de l'Historique écrite à la main (une seule ligne touchée). */
    private void history(String username, String label, String table, long rowId, String before, String after) {
        jdbc.update("INSERT INTO change_log (created_at, username, display_name, label) VALUES (?, ?, ?, ?)",
                Timestamp.valueOf(LocalDateTime.now()), username, SAME_NAME, label);
        jdbc.update("INSERT INTO change_log_row (change_id, table_name, row_id, before_json, after_json) VALUES (?, ?, ?, ?, ?)",
                lastChange(), table, rowId, before, after);
    }

    private long lastChange() {
        return jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class);
    }

    private static JsonNode byId(JsonNode list, long id) {
        for (JsonNode row : list) {
            if (row.get("id").asLong() == id) {
                return row;
            }
        }
        throw new AssertionError("ligne " + id + " absente : " + list);
    }

    private String accountOf(String table, long id) {
        return jdbc.queryForObject("SELECT created_by_username FROM " + table + " WHERE id = ?", String.class, id);
    }

    private long personOf(String name) throws Exception {
        long season = read(mvc.perform(get("/api/dashboard").with(membre())).andExpect(status().isOk())).get("season").get("id").asLong();
        return jdbc.queryForObject("SELECT COALESCE(person_id, id) FROM members WHERE season_id = ? AND name = ?", Long.class,
                season, name);
    }

    private JsonNode tasks(RequestPostProcessor who) throws Exception {
        return read(mvc.perform(get("/api/me/tasks").with(who)).andExpect(status().isOk()));
    }

    private static JsonNode row(JsonNode file, String table, long id) {
        for (JsonNode row : file.get("tables").get(table)) {
            if (row.get("id").asLong() == id) {
                return row;
            }
        }
        throw new AssertionError(table + " : ligne " + id + " absente");
    }

    private long id(ResultActions answer) throws Exception {
        return read(answer.andExpect(status().isOk())).get("id").asLong();
    }

    private ResultActions send(AbstractMockHttpServletRequestBuilder<?> request, RequestPostProcessor who, String body) throws Exception {
        AbstractMockHttpServletRequestBuilder<?> r = request.with(who).with(csrf());
        return mvc.perform(body == null ? r : r.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private JsonNode read(ResultActions answer) throws Exception {
        String body = answer.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(body.isEmpty() ? "null" : body);
    }
}
