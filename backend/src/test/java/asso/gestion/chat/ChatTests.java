package asso.gestion.chat;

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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Messagerie : cloisonnement des conversations, chiffrement en base, groupes, photos, désactivation et « Vue comme ». */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class ChatTests {

    private static final String JPEG = "data:image/jpeg;base64,"
            + Base64.getEncoder().encodeToString(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3, 4});
    private static final String DEVICE_TOKEN = "appareil-de-bob-0123456789-abcdefghijklmnopqrstuvwxyz";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor alice() {
        return user("alice").roles("MEMBRE");
    }

    private static RequestPostProcessor bob() {
        return user("bob").roles("MEMBRE");
    }

    private static RequestPostProcessor carol() {
        return user("carol").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN").authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"),
                new SimpleGrantedAuthority("ROLE_BUREAU"), new SimpleGrantedAuthority("ROLE_ADMIN"),
                new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
    }

    @BeforeEach
    void accounts() {
        for (String[] account : new String[][]{{"alice", "Alice A."}, {"bob", "Bob B."}, {"carol", "Carol C."}, {"admin", "Admin"}}) {
            jdbc.update("INSERT INTO app_users (username, display_name, last_seen) VALUES (?, ?, CURRENT_TIMESTAMP)", account[0], account[1]);
        }
    }

    private JsonNode ok(MockHttpServletRequestBuilder request, RequestPostProcessor who, String body) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        String response = mvc.perform(request.with(who).with(csrf())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return response.isEmpty() ? null : json.readTree(response);
    }

    private long send(long conversation, RequestPostProcessor who, String text) throws Exception {
        return ok(post("/api/chat/conversations/" + conversation + "/messages"), who, json.writeValueAsString(Map.of("body", text))).get("id").asLong();
    }

    private JsonNode messages(long conversation, RequestPostProcessor who) throws Exception {
        return ok(get("/api/chat/conversations/" + conversation + "/messages"), who, null);
    }

    private JsonNode conversation(long id, RequestPostProcessor who) throws Exception {
        for (JsonNode c : ok(get("/api/chat/conversations"), who, null)) {
            if (c.get("id").asLong() == id) {
                return c;
            }
        }
        throw new AssertionError("conversation absente de la liste : " + id);
    }

    private int unread(RequestPostProcessor who) throws Exception {
        return ok(get("/api/chat/unread"), who, null).get("total").asInt();
    }

    private long general() {
        return jdbc.queryForObject("SELECT id FROM chat_conversations WHERE kind = 'GENERAL'", Long.class);
    }

    @Test
    void partialReadKeepsTheNotificationForTheRemainingMessages() throws Exception {
        ok(post("/api/me/notifications/devices"), bob(), "{\"token\":\"" + DEVICE_TOKEN + "\"}");
        long id = general();
        long first = send(id, alice(), "Premier");
        long last = send(id, alice(), "Deuxième");
        String path = "/api/chat/conversations/" + id + "/read";
        ok(post(path), bob(), "{\"upTo\":" + first + "}");
        assertEquals(1, unread(bob()));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM user_notifications WHERE username = 'bob' AND kind = 'CHAT_NEW' AND dismissed_at IS NULL", Integer.class));
        ok(post(path), bob(), "{\"upTo\":" + last + "}");
        assertEquals(0, unread(bob()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM user_notifications WHERE username = 'bob' AND kind = 'CHAT_NEW' AND dismissed_at IS NULL", Integer.class));
    }

    @Test
    void directConversationIsPrivateEncryptedAndNotifiesWithoutContent() throws Exception {
        // Bob a l'application Android : il sera prévenu
        ok(post("/api/me/notifications/devices"), bob(), "{\"token\":\"" + DEVICE_TOKEN + "\"}");

        JsonNode conversation = ok(post("/api/chat/conversations"), alice(), "{\"kind\":\"DIRECT\",\"members\":[\"Bob\"]}");
        long id = conversation.get("id").asLong();
        assertEquals("Bob B.", conversation.get("title").asText());
        // Une seule conversation par paire, quel que soit celui qui l'ouvre
        assertEquals(id, ok(post("/api/chat/conversations"), bob(), "{\"kind\":\"DIRECT\",\"members\":[\"alice\"]}").get("id").asLong());
        mvc.perform(post("/api/chat/conversations").with(alice()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"kind\":\"DIRECT\",\"members\":[\"inconnu\"]}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/chat/conversations").with(alice()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"kind\":\"DIRECT\",\"members\":[\"alice\"]}")).andExpect(status().isBadRequest());

        long message = send(id, alice(), "Rendez-vous secret à 18 h");
        mvc.perform(post("/api/chat/conversations/" + id + "/messages").with(alice()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"body\":\"  \"}")).andExpect(status().isBadRequest());

        // En base : contenu chiffré, jamais en clair ; ni Historique ni notification ne contiennent le texte
        String stored = jdbc.queryForObject("SELECT body FROM chat_messages WHERE id = ?", String.class, message);
        assertTrue(stored.startsWith("enc:v1:"), stored);
        assertFalse(stored.contains("secret"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM change_log", Integer.class));
        Map<String, Object> notification = jdbc.queryForMap("SELECT username, kind, title, body, link, dismissed_at FROM user_notifications");
        assertEquals("bob", notification.get("username"));
        assertEquals("CHAT_NEW", notification.get("kind"));
        assertEquals("Alice A. vous a écrit", notification.get("body"));
        assertEquals("ouvrir=messagerie&id=" + id, notification.get("link"));
        JsonNode feed = json.readTree(mvc.perform(get("/api/device/notifications").header("X-Org-Device", DEVICE_TOKEN))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(1, feed.size(), feed.toString());
        assertFalse(feed.toString().contains("secret"));

        // Bob : un message non lu, lisible en clair ; Alice voit ensuite qu'il a été lu
        assertEquals(1, unread(bob()));
        assertEquals(0, unread(alice()));
        JsonNode page = messages(id, bob());
        assertEquals("Rendez-vous secret à 18 h", page.get("messages").get(0).get("body").asText());
        assertEquals("Alice A.", page.get("messages").get(0).get("senderName").asText());
        assertFalse(page.get("messages").get(0).get("mine").asBoolean());
        assertEquals(0, messages(id, alice()).get("seenUpTo").asLong());
        ok(post("/api/chat/conversations/" + id + "/read"), bob(), "{\"upTo\":" + message + "}");
        assertEquals(0, unread(bob()));
        assertEquals(message, messages(id, alice()).get("seenUpTo").asLong());
        assertNotNull(jdbc.queryForMap("SELECT dismissed_at FROM user_notifications").get("dismissed_at"));

        // Carol (bureau) et l'administrateur n'y participent pas : conversation introuvable, en lecture comme en écriture
        for (RequestPostProcessor outsider : List.of(carol(), admin())) {
            mvc.perform(get("/api/chat/conversations/" + id + "/messages").with(outsider)).andExpect(status().isNotFound());
            mvc.perform(post("/api/chat/conversations/" + id + "/messages").with(outsider).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"coucou\"}")).andExpect(status().isNotFound());
            mvc.perform(post("/api/chat/conversations/" + id + "/read").with(outsider).with(csrf())).andExpect(status().isNotFound());
            mvc.perform(delete("/api/chat/messages/" + message).with(outsider).with(csrf())).andExpect(status().isNotFound());
            assertFalse(ok(get("/api/chat/conversations"), outsider, null).toString().contains("secret"));
        }
        mvc.perform(get("/api/chat/conversations")).andExpect(status().isUnauthorized());

        // Nouveaux messages depuis le dernier affiché, puis suppression par l'auteur seulement : contenu effacé de la base
        long reply = send(id, bob(), "D'accord");
        JsonNode fresh = ok(get("/api/chat/conversations/" + id + "/messages?after=" + message + "&from=" + message), alice(), null);
        assertEquals(1, fresh.get("messages").size());
        assertEquals(reply, fresh.get("messages").get(0).get("id").asLong());
        mvc.perform(delete("/api/chat/messages/" + message).with(bob()).with(csrf())).andExpect(status().isForbidden());
        ok(delete("/api/chat/messages/" + message), alice(), null);
        assertEquals("", jdbc.queryForObject("SELECT body FROM chat_messages WHERE id = ?", String.class, message));
        fresh = ok(get("/api/chat/conversations/" + id + "/messages?after=" + reply + "&from=" + message), bob(), null);
        assertEquals(message, fresh.get("deletedIds").get(0).asLong());
        // Supprimé sans laisser de mention dans le fil ni dans l'aperçu de la liste des conversations
        JsonNode thread = messages(id, bob()).get("messages");
        assertEquals(1, thread.size());
        assertEquals(reply, thread.get(0).get("id").asLong());
        assertFalse(thread.get(0).has("deleted"));
        assertEquals(reply, conversation(id, alice()).get("last").get("id").asLong(), "l'aperçu montre le dernier message restant");
        ok(delete("/api/chat/messages/" + reply), bob(), null);
        assertEquals(0, messages(id, alice()).get("messages").size());
        assertTrue(conversation(id, alice()).get("last").isNull());
        assertEquals(0, unread(alice()));

        // La suppression figure dans l'Historique (auteur, date), sans le contenu ni les participants ; rien à annuler
        mvc.perform(get("/api/changes").with(alice())).andExpect(status().isForbidden());
        JsonNode changes = ok(get("/api/changes"), admin(), null);
        assertEquals(2, changes.size(), changes.toString());
        assertEquals("Messagerie : message supprimé (conversation privée)", changes.get(0).get("label").asText());
        assertEquals("bob", changes.get(0).get("username").asText());
        assertEquals("alice", changes.get(1).get("username").asText());
        assertEquals(0, changes.get(0).get("inserts").asInt() + changes.get(0).get("updates").asInt() + changes.get(0).get("deletes").asInt());
        assertFalse(changes.toString().contains("secret"));
        assertFalse(changes.toString().contains("D'accord"));
        mvc.perform(post("/api/changes/" + changes.get(0).get("id").asLong() + "/undo").with(admin()).with(csrf()))
                .andExpect(status().isBadRequest());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM change_log", Integer.class), "le refus n'ajoute pas d'entrée");
    }

    @Test
    void groupsAreManagedByTheirCreatorAndNewMembersDoNotSeeEarlierMessages() throws Exception {
        mvc.perform(post("/api/chat/conversations").with(alice()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"kind\":\"GROUP\",\"title\":\" \",\"members\":[\"bob\"]}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/chat/conversations").with(alice()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"kind\":\"GROUP\",\"title\":\"Fête\",\"members\":[\"alice\"]}")).andExpect(status().isBadRequest());
        JsonNode group = ok(post("/api/chat/conversations"), alice(), "{\"kind\":\"GROUP\",\"title\":\"Fête de la châtaigne\",\"members\":[\"bob\"]}");
        long id = group.get("id").asLong();
        assertTrue(group.get("canManage").asBoolean());
        assertEquals(2, group.get("members").size());
        String storedTitle = jdbc.queryForObject("SELECT title FROM chat_conversations WHERE id = ?", String.class, id);
        assertTrue(storedTitle.startsWith("enc:v1:"), storedTitle);
        // Création de groupes par un simple membre : 10 par heure
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM member_activity WHERE username = 'alice' AND kind = 'CHAT_GROUP'", Integer.class));
        jdbc.update("INSERT INTO member_activity (username, kind, amount, created_at) VALUES ('bob', 'CHAT_GROUP', 10, CURRENT_TIMESTAMP)");
        mvc.perform(post("/api/chat/conversations").with(bob()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"kind\":\"GROUP\",\"title\":\"Encore un\",\"members\":[\"alice\"]}")).andExpect(status().isBadRequest());

        long before = send(id, alice(), "Avant l'arrivée de Carol");
        ok(post("/api/chat/conversations/" + id + "/messages"), bob(), json.writeValueAsString(Map.of("body", "", "image", JPEG)));

        // Bob ne gère pas le groupe ; Carol n'y est pas encore
        mvc.perform(put("/api/chat/conversations/" + id).with(bob()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"Piraté\"}")).andExpect(status().isForbidden());
        mvc.perform(delete("/api/chat/conversations/" + id).with(bob()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get("/api/chat/conversations/" + id + "/messages").with(carol())).andExpect(status().isNotFound());

        // Carol ajoutée : elle ne voit que la suite (ni l'ancien message, ni l'ancienne photo)
        group = ok(put("/api/chat/conversations/" + id), alice(), "{\"title\":\"Fête 2027\",\"members\":[\"bob\",\"carol\"]}");
        assertEquals("Fête 2027", group.get("title").asText());
        assertEquals(3, group.get("members").size());
        long photo = jdbc.queryForObject("SELECT id FROM chat_messages WHERE image IS NOT NULL", Long.class);
        assertEquals(0, messages(id, carol()).get("messages").size());
        mvc.perform(get("/api/chat/messages/" + photo + "/image").with(carol())).andExpect(status().isNotFound());
        mvc.perform(get("/api/chat/messages/" + photo + "/image").with(alice())).andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/jpeg"));
        long after = send(id, alice(), "Bienvenue Carol");
        JsonNode seen = messages(id, carol()).get("messages");
        assertEquals(1, seen.size());
        assertEquals(after, seen.get(0).get("id").asLong());
        assertEquals(after, ok(get("/api/chat/conversations/" + id + "/messages?after=0&from=0"), carol(), null)
                .get("messages").get(0).get("id").asLong());
        mvc.perform(delete("/api/chat/messages/" + before).with(carol()).with(csrf())).andExpect(status().isForbidden());

        // Compte de Bob retiré de l'application : le groupe reste modifiable (Bob n'est plus « connu », mais il y est déjà)
        jdbc.update("UPDATE app_users SET hidden = TRUE WHERE username = 'bob'");
        group = ok(put("/api/chat/conversations/" + id), alice(), "{\"title\":\"Fête 2028\",\"members\":[\"bob\",\"carol\"]}");
        assertEquals("Fête 2028", group.get("title").asText());
        mvc.perform(put("/api/chat/conversations/" + id).with(alice()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"members\":[\"bob\",\"carol\",\"inconnu\"]}")).andExpect(status().isBadRequest());
        jdbc.update("UPDATE app_users SET hidden = FALSE WHERE username = 'bob'");

        // Bob retiré du groupe : plus aucun accès
        ok(put("/api/chat/conversations/" + id), alice(), "{\"members\":[\"carol\"]}");
        mvc.perform(get("/api/chat/conversations/" + id + "/messages").with(bob())).andExpect(status().isNotFound());
        mvc.perform(get("/api/chat/messages/" + photo + "/image").with(bob())).andExpect(status().isNotFound());

        // Alice quitte : Carol prend le relais ; le groupe vide disparaît avec ses messages
        ok(post("/api/chat/conversations/" + id + "/leave"), alice(), null);
        mvc.perform(get("/api/chat/conversations/" + id + "/messages").with(alice())).andExpect(status().isNotFound());
        JsonNode mine = ok(get("/api/chat/conversations"), carol(), null);
        assertTrue(mine.get(1).get("canManage").asBoolean(), mine.toString());
        ok(post("/api/chat/conversations/" + id + "/leave"), carol(), null);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM chat_messages WHERE conversation_id = ?", Integer.class, id));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM chat_conversations WHERE id = ?", Integer.class, id));

        // Débit des envois (30 messages par minute, 10 photos par dix minutes) : compté à part des messages, pour que
        // supprimer un groupe ne remette pas le décompte à zéro
        String sent = "SELECT COALESCE(SUM(amount), 0) FROM member_activity WHERE username = ? AND kind = ?";
        assertEquals(2, jdbc.queryForObject(sent, Integer.class, "alice", "CHAT_MESSAGE"), "les deux messages d'Alice, bien que leur groupe ait disparu");
        assertEquals(1, jdbc.queryForObject(sent, Integer.class, "bob", "CHAT_PHOTO"));
        assertEquals(1, jdbc.queryForObject(sent, Integer.class, "bob", "CHAT_MESSAGE"), "une photo est aussi un message");
        jdbc.update("INSERT INTO member_activity (username, kind, amount, created_at) VALUES ('alice', 'CHAT_MESSAGE', 27, CURRENT_TIMESTAMP)");
        long burst = ok(post("/api/chat/conversations"), alice(), "{\"kind\":\"GROUP\",\"title\":\"Rafale\",\"members\":[\"bob\"]}").get("id").asLong();
        send(burst, alice(), "Trentième message de la minute");
        ok(delete("/api/chat/conversations/" + burst), alice(), null);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM chat_messages WHERE sender = 'alice'", Integer.class));
        long again = ok(post("/api/chat/conversations"), alice(), "{\"kind\":\"GROUP\",\"title\":\"Rafale bis\",\"members\":[\"bob\"]}").get("id").asLong();
        mvc.perform(post("/api/chat/conversations/" + again + "/messages").with(alice()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"body\":\"De trop\"}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Trop de messages envoyés en une minute : patientez un instant"));
        assertEquals(30, jdbc.queryForObject(sent, Integer.class, "alice", "CHAT_MESSAGE"), "un envoi refusé n'est pas compté");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM member_activity WHERE username = 'alice' AND kind = 'ALERT:CHAT'", Integer.class));
        // La limite vaut pour tout expéditeur, bureau compris ; celle des photos ne retient pas les messages sans photo
        jdbc.update("INSERT INTO member_activity (username, kind, amount, created_at) VALUES ('carol', 'CHAT_PHOTO', 10, CURRENT_TIMESTAMP)");
        mvc.perform(post("/api/chat/conversations/" + general() + "/messages").with(carol()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("body", "", "image", JPEG)))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Trop de photos envoyées en dix minutes : patientez un instant"));
        send(general(), carol(), "Un message sans photo passe");
    }

    @Test
    void generalThreadIsOpenToEveryMemberWithPhotosAndModeration() throws Exception {
        long general = general();
        JsonNode list = ok(get("/api/chat/conversations"), alice(), null);
        assertEquals(1, list.size());
        assertEquals("Association", list.get(0).get("title").asText());

        // Bob n'a encore jamais ouvert la messagerie : le message compte tout de même comme non lu
        long hello = send(general, alice(), "Bonjour à tous");
        assertEquals(1, unread(bob()));
        assertEquals("Bonjour à tous", ok(get("/api/chat/conversations"), bob(), null).get(0).get("last").get("body").asText());
        assertFalse(messages(general, bob()).hasNonNull("seenUpTo"));
        mvc.perform(post("/api/chat/conversations/" + general + "/leave").with(bob()).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(delete("/api/chat/conversations/" + general).with(admin()).with(csrf())).andExpect(status().isForbidden());

        // Photos : image réelle uniquement, chiffrée en base, servie aux membres avec son type
        for (String bad : List.of("data:image/svg+xml;base64,PHN2Zz48L3N2Zz4=", "data:image/jpeg;base64,PHN2Zz48L3N2Zz4=",
                "data:text/html;base64,PGI+", "https://exemple.example/photo.jpg")) {
            mvc.perform(post("/api/chat/conversations/" + general + "/messages").with(bob()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(Map.of("body", "photo", "image", bad)))).andExpect(status().isBadRequest());
        }
        long photo = ok(post("/api/chat/conversations/" + general + "/messages"), bob(),
                json.writeValueAsString(Map.of("body", "La salle", "image", JPEG))).get("id").asLong();
        assertTrue(jdbc.queryForObject("SELECT image FROM chat_messages WHERE id = ?", String.class, photo).startsWith("enc:v1:"));
        byte[] bytes = mvc.perform(get("/api/chat/messages/" + photo + "/image").with(carol())).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Type", "image/jpeg")).andReturn().getResponse().getContentAsByteArray();
        assertEquals(8, bytes.length);
        mvc.perform(get("/api/chat/messages/" + photo + "/image")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/chat/messages/" + hello + "/image").with(carol())).andExpect(status().isNotFound());

        // Suppression : l'auteur, ou un administrateur dans le fil commun (pas le bureau)
        mvc.perform(delete("/api/chat/messages/" + photo).with(carol()).with(csrf())).andExpect(status().isForbidden());
        var adminAsMember = user("admin").authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"),
                new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        mvc.perform(delete("/api/chat/messages/" + photo).with(adminAsMember).with(csrf())).andExpect(status().isForbidden());
        ok(delete("/api/chat/messages/" + photo), admin(), null);
        // Modération du fil commun : l'Historique dit de qui était le message
        assertEquals("Messagerie : message de Bob B. supprimé (fil « Association »)",
                jdbc.queryForObject("SELECT label FROM change_log ORDER BY id DESC LIMIT 1", String.class));
        assertNull(jdbc.queryForObject("SELECT image FROM chat_messages WHERE id = ?", String.class, photo));
        mvc.perform(get("/api/chat/messages/" + photo + "/image").with(bob())).andExpect(status().isNotFound());

        // Lecture seule de l'application : la messagerie reste utilisable ; la sauvegarde ne contient aucun message
        ok(put("/api/settings"), admin(), "{\"readOnlyMode\":true}");
        send(general, bob(), "Toujours là");
        String backup = mvc.perform(post("/api/backup/export").with(admin()).with(csrf())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertFalse(backup.contains("chat_"), "la sauvegarde ne doit pas contenir la messagerie");
    }

    private JsonNode attach(long conversation, RequestPostProcessor who, String attachment) throws Exception {
        return ok(post("/api/chat/conversations/" + conversation + "/messages"), who, "{\"body\":\"\",\"attachment\":" + attachment + "}");
    }

    private void refused(long conversation, RequestPostProcessor who, String attachment) throws Exception {
        mvc.perform(post("/api/chat/conversations/" + conversation + "/messages").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"body\":\"\",\"attachment\":" + attachment + "}")).andExpect(status().isBadRequest());
    }

    @Test
    void internalLinksUseOnlyTheTitleAndIdentifierOfAnAvailableItem() throws Exception {
        mvc.perform(get("/api/chat/links/task")).andExpect(status().isUnauthorized());
        long direct = ok(post("/api/chat/conversations"), alice(), "{\"kind\":\"DIRECT\",\"members\":[\"bob\"]}").get("id").asLong();
        long season = jdbc.queryForObject("SELECT id FROM seasons WHERE start_year = 2026", Long.class);
        long adminEntry = jdbc.queryForObject("SELECT MIN(id) FROM admin_accounts", Long.class);
        jdbc.update("UPDATE admin_accounts SET name = ?, identifier = ? WHERE id = ?", "Matériel", "Ne pas joindre", adminEntry);
        long section = jdbc.queryForObject("SELECT MIN(id) FROM note_sections", Long.class);
        jdbc.update("INSERT INTO note_pages (section_id, title, body) VALUES (?, 'Liste de courses', 'Contenu non partagé')", section);
        jdbc.update("INSERT INTO todo_items (title, done) VALUES ('Commander les tables', FALSE)");
        jdbc.update("INSERT INTO cr_links (title, url, meeting_date, season_id) VALUES ('Réunion', 'https://association.example/cr', '2026-10-01', ?)", season);
        jdbc.update("INSERT INTO polls (title, closed, season_id) VALUES ('Jour du repas', FALSE, ?)", season);
        for (String target : List.of("task", "event", "admin", "todo", "note", "minutes", "stock", "poll")) {
            JsonNode choices = ok(get("/api/chat/links/" + target).param("seasonId", Long.toString(season)), alice(), null);
            assertFalse(choices.isEmpty(), target);
            assertFalse(choices.toString().contains("Ne pas joindre"));
            assertFalse(choices.toString().contains("Contenu non partagé"));
            assertFalse(choices.toString().contains("https://"));
            JsonNode choice = choices.get(0);
            long id = choice.get("id").asLong();
            JsonNode sent = attach(direct, alice(), """
                    {"kind":"LINK","target":"%s","id":%d,"name":"Titre inventé","url":"https://association.example/ignore"}
                    """.formatted(target, id));
            JsonNode link = sent.get("attachment");
            assertEquals("LINK", link.get("kind").asString());
            assertEquals(target, link.get("target").asString());
            assertEquals(choice.get("label").asString(), link.get("title").asString());
            assertEquals(id, link.get("id").asLong());
            assertTrue(link.path("url").isNull() || link.path("url").isMissingNode());
            assertTrue(link.path("text").isNull() || link.path("text").isMissingNode());
            String encrypted = jdbc.queryForObject("SELECT attachment FROM chat_messages WHERE id = ?", String.class, sent.get("id").asLong());
            assertTrue(encrypted.startsWith("enc:v1:"));
            JsonNode resolved = ok(get("/api/chat/links/" + target).param("id", Long.toString(id)), bob(), null);
            assertEquals(1, resolved.size());
            assertEquals(choice, resolved.get(0));
            if (List.of("task", "event", "minutes", "poll").contains(target)) {
                assertEquals(season, choice.get("seasonId").asLong());
                assertTrue(ok(get("/api/chat/links/" + target).param("seasonId", "99999999"), bob(), null).isEmpty());
            }
        }
        var received = messages(direct, bob()).get("messages");
        assertEquals(8, received.size());
        assertEquals("task", received.get(0).get("attachment").get("target").asString());
        assertFalse(received.toString().contains("Titre inventé"));
        refused(direct, alice(), "{\"kind\":\"LINK\",\"target\":\"note\",\"id\":999999999}");
        refused(direct, alice(), "{\"kind\":\"LINK\",\"target\":\"other\",\"id\":1}");
        refused(direct, alice(), "{\"kind\":\"LINK\",\"id\":1}");
        ok(put("/api/settings"), admin(), "{\"hiddenNav\":[\"resources:admin\"],\"hiddenNavMobile\":[\"resources:admin\"]}");
        mvc.perform(get("/api/chat/links/admin").with(alice())).andExpect(status().isForbidden());
        mvc.perform(post("/api/chat/conversations/" + direct + "/messages").with(alice()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"attachment\":{\"kind\":\"LINK\",\"target\":\"admin\",\"id\":" + adminEntry + "}}"))
                .andExpect(status().isForbidden());
        assertEquals(8, messages(direct, bob()).get("messages").size());
        ok(put("/api/settings"), admin(), "{\"chatEnabled\":false}");
        mvc.perform(get("/api/chat/links/task").with(alice())).andExpect(status().isForbidden());
    }

    @Test
    void attachmentsConversationDeletionAndCommonThreadOnlyMode() throws Exception {
        long general = general();
        long direct = ok(post("/api/chat/conversations"), alice(), "{\"kind\":\"DIRECT\",\"members\":[\"bob\"]}").get("id").asLong();

        // Sondage partagé : le titre vient de la base (jamais du navigateur) ; sondage inconnu refusé
        long poll = ok(post("/api/polls"), alice(), """
                {"title":"Repas de fin d'année","description":"","pollType":"CHOICE","allowMultiple":false,
                 "options":[{"label":"Paella"},{"label":"Couscous"}]}""").get("id").asLong();
        JsonNode shared = attach(direct, alice(), "{\"kind\":\"POLL\",\"id\":" + poll + ",\"name\":\"Titre falsifié\"}").get("attachment");
        assertEquals("POLL", shared.get("kind").asText());
        assertEquals(poll, shared.get("id").asLong());
        assertEquals("Repas de fin d'année", shared.get("title").asText());
        refused(direct, alice(), "{\"kind\":\"POLL\",\"id\":999999}");
        refused(direct, alice(), "{\"kind\":\"AUTRE\",\"id\":1}");

        // Message du bureau : partageable par tous une fois paru, par le bureau seulement avant sa parution
        jdbc.update("INSERT INTO user_messages (title, body, start_date, pinned, created_by) VALUES ('Assemblée générale', 'Vendredi 20 h', NULL, FALSE, 'carol')");
        jdbc.update("INSERT INTO user_messages (title, body, start_date, pinned, created_by) VALUES ('Surprise', 'Pas encore public', ?, FALSE, 'carol')",
                java.sql.Date.valueOf(java.time.LocalDate.now().plusDays(30)));
        long published = jdbc.queryForObject("SELECT id FROM user_messages WHERE title = 'Assemblée générale'", Long.class);
        long upcoming = jdbc.queryForObject("SELECT id FROM user_messages WHERE title = 'Surprise'", Long.class);
        JsonNode bureauMessage = attach(general, bob(), "{\"kind\":\"MESSAGE\",\"id\":" + published + "}").get("attachment");
        assertEquals("Assemblée générale", bureauMessage.get("title").asText());
        assertEquals("Vendredi 20 h", bureauMessage.get("text").asText());
        refused(general, bob(), "{\"kind\":\"MESSAGE\",\"id\":" + upcoming + "}");
        assertEquals("Surprise", attach(general, carol(), "{\"kind\":\"MESSAGE\",\"id\":" + upcoming + "}").get("attachment").get("title").asText());

        // Document : lien https:// uniquement ; la pièce jointe est chiffrée en base et relue par les participants
        long file = attach(direct, bob(), "{\"kind\":\"FILE\",\"name\":\"Devis traiteur.pdf\",\"url\":\"https://association.sharepoint.example/sites/association/Devis.pdf\"}")
                .get("id").asLong();
        for (String bad : List.of("javascript:alert(1)", "http://exemple.example/a.pdf", "data:text/html;base64,PGI+", "/api/backup/export", "")) {
            refused(direct, bob(), json.writeValueAsString(Map.of("kind", "FILE", "name", "x.pdf", "url", bad)));
        }
        refused(direct, bob(), "{\"kind\":\"FILE\",\"name\":\" \",\"url\":\"https://exemple.example/a.pdf\"}");
        String stored = jdbc.queryForObject("SELECT attachment FROM chat_messages WHERE id = ?", String.class, file);
        assertTrue(stored.startsWith("enc:v1:") && !stored.contains("sharepoint"), stored);
        JsonNode seen = messages(direct, alice()).get("messages");
        assertEquals("https://association.sharepoint.example/sites/association/Devis.pdf", seen.get(seen.size() - 1).get("attachment").get("url").asText());
        assertEquals("Devis traiteur.pdf", seen.get(seen.size() - 1).get("attachment").get("title").asText());

        // Photos de la galerie : 1 à 10 photos existantes ; seuls leurs identifiants sont enregistrés, pas les images
        for (int i = 1; i <= 2; i++) {
            jdbc.update("INSERT INTO photos (item_id, name, season_year, album, content_type, uploaded_by_name, uploaded_at, taken_at, "
                    + "size_bytes, content_hash) VALUES (?, 'p.jpg', 2026, 'Autre', 'image/jpeg', 'Alice A.', CURRENT_TIMESTAMP, "
                    + "CURRENT_TIMESTAMP, 10, ?)", "element" + i, "hash" + i);
        }
        List<Long> photoIds = jdbc.queryForList("SELECT id FROM photos ORDER BY id", Long.class);
        JsonNode photos = attach(direct, alice(), "{\"kind\":\"PHOTOS\",\"ids\":" + photoIds + ",\"name\":\"Titre falsifié\"}");
        assertEquals("PHOTOS", photos.get("attachment").get("kind").asText());
        assertEquals("2 photos", photos.get("attachment").get("title").asText());
        assertEquals(photoIds.get(0) + "," + photoIds.get(1), photos.get("attachment").get("text").asText());
        assertFalse(photos.get("image").asBoolean(), "aucune image n'est recopiée dans la messagerie");
        assertEquals("1 photo", attach(direct, bob(), "{\"kind\":\"PHOTOS\",\"ids\":[" + photoIds.get(0) + "," + photoIds.get(0) + "]}")
                .get("attachment").get("title").asText(), "les doublons comptent une fois");
        refused(direct, alice(), "{\"kind\":\"PHOTOS\",\"ids\":[]}");
        refused(direct, alice(), "{\"kind\":\"PHOTOS\"}");
        refused(direct, alice(), "{\"kind\":\"PHOTOS\",\"ids\":[" + photoIds.get(0) + ",999999]}");
        refused(direct, alice(), "{\"kind\":\"PHOTOS\",\"ids\":[1,2,3,4,5,6,7,8,9,10,11]}");
        mvc.perform(post("/api/chat/conversations/" + direct + "/messages").with(carol()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"body\":\"\",\"attachment\":{\"kind\":\"PHOTOS\",\"ids\":" + photoIds + "}}")).andExpect(status().isNotFound());
        String storedPhotos = jdbc.queryForObject("SELECT attachment FROM chat_messages WHERE id = ?", String.class, photos.get("id").asLong());
        assertTrue(storedPhotos.startsWith("enc:v1:"), storedPhotos);

        // Suppression d'une conversation à deux : pour soi seulement ; le fil commun ne se supprime pas
        mvc.perform(delete("/api/chat/conversations/" + general).with(alice()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/chat/conversations/" + direct).with(carol()).with(csrf())).andExpect(status().isNotFound());
        ok(delete("/api/chat/conversations/" + direct), alice(), null);
        assertEquals(1, ok(get("/api/chat/conversations"), alice(), null).size());
        assertEquals(2, ok(get("/api/chat/conversations"), bob(), null).size());
        assertEquals(4, messages(direct, bob()).get("messages").size());
        // Bob écrit de nouveau : la conversation revient chez Alice, sans les anciens messages
        long again = send(direct, bob(), "Tu es là ?");
        assertEquals(2, ok(get("/api/chat/conversations"), alice(), null).size());
        // 2 messages du fil commun (Bob, Carol) et le nouveau message de Bob
        assertEquals(3, unread(alice()));
        JsonNode afterDelete = messages(direct, alice()).get("messages");
        assertEquals(1, afterDelete.size());
        assertEquals(again, afterDelete.get(0).get("id").asLong());
        // Supprimée des deux côtés : plus aucun message en base ; rouverte, elle est vide
        ok(delete("/api/chat/conversations/" + direct), bob(), null);
        ok(delete("/api/chat/conversations/" + direct), alice(), null);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM chat_messages WHERE conversation_id = ?", Integer.class, direct));
        assertEquals(direct, ok(post("/api/chat/conversations"), alice(), "{\"kind\":\"DIRECT\",\"members\":[\"bob\"]}").get("id").asLong());
        assertEquals(0, messages(direct, alice()).get("messages").size());

        // Groupe : supprimé pour tous par la personne qui le gère, pas par un simple participant
        long group = ok(post("/api/chat/conversations"), alice(), "{\"kind\":\"GROUP\",\"title\":\"Fête\",\"members\":[\"bob\"]}").get("id").asLong();
        send(group, alice(), "Bienvenue");
        send(direct, alice(), "Message privé");
        mvc.perform(delete("/api/chat/conversations/" + group).with(bob()).with(csrf())).andExpect(status().isForbidden());

        // Fil commun seul : réglage réservé aux administrateurs ; conversations à deux et groupes refusés mais conservés
        assertTrue(ok(get("/api/settings"), alice(), null).get("chatPrivateEnabled").asBoolean());
        mvc.perform(put("/api/settings").with(carol()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"chatPrivateEnabled\":false}")).andExpect(status().isForbidden());
        assertFalse(ok(put("/api/settings"), admin(), "{\"chatPrivateEnabled\":false}").get("chatPrivateEnabled").asBoolean());
        JsonNode only = ok(get("/api/chat/conversations"), bob(), null);
        assertEquals(1, only.size());
        assertEquals("GENERAL", only.get(0).get("kind").asText());
        assertEquals(0, ok(get("/api/chat/users"), bob(), null).size());
        // Seul le fil commun compte (message de Carol) : ni le groupe ni la conversation à deux
        assertEquals(1, unread(bob()));
        for (long conversation : List.of(direct, group)) {
            mvc.perform(get("/api/chat/conversations/" + conversation + "/messages").with(bob())).andExpect(status().isForbidden());
            mvc.perform(post("/api/chat/conversations/" + conversation + "/messages").with(bob()).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"coucou\"}")).andExpect(status().isForbidden());
        }
        mvc.perform(post("/api/chat/conversations").with(bob()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"kind\":\"DIRECT\",\"members\":[\"carol\"]}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/chat/conversations").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"kind\":\"GROUP\",\"title\":\"Bureau\",\"members\":[\"carol\"]}")).andExpect(status().isForbidden());
        send(general, bob(), "Le fil commun fonctionne toujours");
        // Réactivé : tout est retrouvé, et le gestionnaire peut supprimer son groupe
        ok(put("/api/settings"), admin(), "{\"chatPrivateEnabled\":true}");
        assertEquals(3, ok(get("/api/chat/conversations"), bob(), null).size());
        // Groupe et conversation à deux (le fil commun a été lu en y écrivant)
        assertEquals(2, unread(bob()));
        ok(delete("/api/chat/conversations/" + group), alice(), null);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM chat_conversations WHERE id = ?", Integer.class, group));
    }

    @Test
    void administratorsCanDisableChatAndViewAsNeverOpensSomeoneElsesConversations() throws Exception {
        long general = general();
        long direct = ok(post("/api/chat/conversations"), alice(), "{\"kind\":\"DIRECT\",\"members\":[\"bob\"]}").get("id").asLong();
        send(direct, alice(), "Entre nous");

        // « Vue comme Alice » : l'administrateur n'accède ni aux conversations d'Alice ni aux siennes
        MockHttpSession session = new MockHttpSession();
        var adminLogin = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        mvc.perform(get("/api/me").session(session).with(adminLogin)).andExpect(status().isOk());
        mvc.perform(get("/api/chat/conversations").session(session)).andExpect(status().isOk());
        mvc.perform(post("/api/me/view-as").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"MEMBRE\",\"username\":\"alice\"}")).andExpect(status().isOk());
        mvc.perform(get("/api/chat/conversations").session(session)).andExpect(status().isForbidden());
        mvc.perform(get("/api/chat/links/note").session(session)).andExpect(status().isForbidden());
        mvc.perform(get("/api/chat/unread").session(session)).andExpect(status().isForbidden());
        mvc.perform(get("/api/chat/conversations/" + direct + "/messages").session(session)).andExpect(status().isForbidden());
        mvc.perform(post("/api/chat/conversations/" + general + "/messages").session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"au nom d'Alice\"}")).andExpect(status().isForbidden());

        // Désactivation : réservée aux administrateurs, appliquée par le serveur à toute la messagerie
        assertTrue(ok(get("/api/settings"), alice(), null).get("chatEnabled").asBoolean());
        mvc.perform(put("/api/settings").with(carol()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"chatEnabled\":false}")).andExpect(status().isForbidden());
        assertFalse(ok(put("/api/settings"), admin(), "{\"chatEnabled\":false}").get("chatEnabled").asBoolean());
        for (RequestPostProcessor who : List.of(alice(), admin())) {
            mvc.perform(get("/api/chat/conversations").with(who)).andExpect(status().isForbidden());
            mvc.perform(get("/api/chat/unread").with(who)).andExpect(status().isForbidden());
            mvc.perform(get("/api/chat/users").with(who)).andExpect(status().isForbidden());
            mvc.perform(get("/api/chat/conversations/" + direct + "/messages").with(who)).andExpect(status().isForbidden());
            mvc.perform(post("/api/chat/conversations/" + general + "/messages").with(who).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"coucou\"}")).andExpect(status().isForbidden());
        }
        // Réactivée : les conversations sont toujours là
        ok(put("/api/settings"), admin(), "{\"chatEnabled\":true}");
        assertEquals("Entre nous", messages(direct, alice()).get("messages").get(0).get("body").asText());
    }
}
