package asso.gestion.mytasks;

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
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
 * Lien compte ↔ membre par l'identifiant de personne ({@code user_member_links.person_id}) : jamais par le nom.
 * <ul>
 *   <li>conversion unique au démarrage ({@link MemberLinkConversion}) : seul un lien confirmé dont {@code member_name}
 *       est exactement le nom d'un unique membre de la saison en cours reçoit la personne de ce membre ;</li>
 *   <li>le lien suit la personne : renommage, saison suivante ;</li>
 *   <li>un compte sans lien n'est relié à personne (plus de supposition par le nom affiché) ;</li>
 *   <li>Administration › Comptes relie par l'identifiant de personne et signale les liens « à relier ».</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class MemberLinkIdentityTests {

    private static final String PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private MemberLinkConversion conversion;
    @Autowired private MyTasksService myTasks;

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").authorities(
                new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
    }

    private static RequestPostProcessor person(String login, String fullName) {
        return oidcLogin()
                .idToken(t -> t.claim("preferred_username", login).claim("name", fullName))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"));
    }

    @Test
    void conversionLinksOnlyTheExactNameOfASingleMemberOfTheCurrentSeason() throws Exception {
        long season = currentSeason();
        // Membre d'avant V63 (données d'exemple, person_id absent) et membre créé ensuite (person_id = id)
        long monique = memberId(season, "Monique");
        assertNull(jdbc.queryForObject("SELECT person_id FROM members WHERE id = ?", Long.class, monique));
        long alix = read(send(post("/api/members"), bureau(), "{\"name\":\"Alix\",\"category\":\"MEMBRE\"}")
                .andExpect(status().isOk())).get("id").asLong();
        String volunteer = jdbc.queryForObject("SELECT MIN(name) FROM members WHERE season_id = ? AND category = 'BENEVOLE'",
                String.class, season);

        // Démarrage sur une base sans lien à convertir : rien n'est écrit. On simule ensuite le premier démarrage après
        // la mise à jour, liens d'avant V63 en place
        assertEquals(0, convertedAtNoted());
        link("exact@association.example", "Monique", true, null);
        link("nouveau@association.example", "Alix", true, null);
        link("casse@association.example", "monique", true, null);
        link("espaces@association.example", "Monique ", true, null);
        link("absent@association.example", "Personne Inconnue", true, null);
        link("non-confirme@association.example", "Monique", false, null);
        link("pas-membre@association.example", null, true, null);
        link("benevole@association.example", volunteer, true, null);
        link("deja@association.example", "Monique", true, 424242L);
        link("parti@association.example", "Christophe Parti", true, null);

        assertEquals(2, conversion.convert());
        assertEquals(monique, linkedPerson("exact@association.example"), "membre d'avant V63 : son identifiant");
        assertEquals(alix, linkedPerson("nouveau@association.example"));
        for (String untouched : List.of("casse", "espaces", "absent", "non-confirme", "pas-membre", "benevole", "parti")) {
            assertNull(linkedPerson(untouched + "@association.example"), untouched + " : jamais deviné");
        }
        assertEquals(424242L, linkedPerson("deja@association.example"), "lien déjà converti : inchangé");
        assertEquals("Monique", jdbc.queryForObject("SELECT member_name FROM user_member_links WHERE username = ?",
                String.class, "exact@association.example"), "member_name reste écrit (retour arrière)");
        assertEquals(1, convertedAtNoted(), "passage noté");
        assertEquals(0, conversion.convert(), "idempotente");

        // Conversion unique : un membre prend plus tard exactement le nom d'un lien resté « à relier » (création,
        // renommage) — les démarrages suivants ne le relient pas
        send(post("/api/members"), bureau(), "{\"name\":\"Personne Inconnue\",\"category\":\"MEMBRE\"}").andExpect(status().isOk());
        send(put("/api/members/" + memberId(season, "Christophe")), bureau(), "{\"name\":\"Christophe Parti\",\"category\":\"MEMBRE\"}")
                .andExpect(status().isOk());
        // … seul un lien écrit après le passage (version précédente, après un retour arrière) est regardé
        jdbc.update("INSERT INTO user_member_links (username, member_name, admin_confirmed, updated_at) VALUES (?, 'Alix', TRUE, ?)",
                "ancienne-version@association.example", Timestamp.valueOf(LocalDateTime.now()));
        assertEquals(1, conversion.convert(), "nouveau démarrage : seul le lien écrit depuis le passage précédent");
        assertEquals(alix, linkedPerson("ancienne-version@association.example"));
        assertNull(linkedPerson("absent@association.example"), "jamais relié à un nouveau membre du même nom");
        assertNull(linkedPerson("parti@association.example"), "jamais relié à un membre renommé de ce nom");
        assertEquals(0, conversion.convert());

        assertEquals(Optional.of("Monique"), myTasks.memberOf("exact@association.example"));
        assertEquals(Optional.empty(), myTasks.memberOf("casse@association.example"));
        assertEquals(Optional.empty(), myTasks.memberOf("non-confirme@association.example"));

        // Administration › Comptes : personne reliée, et liens confirmés à relier de nouveau
        JsonNode links = read(mvc.perform(get("/api/member-links").with(admin())).andExpect(status().isOk()));
        JsonNode exact = account(links, "exact@association.example");
        assertEquals(monique, exact.get("personId").asLong());
        assertEquals("Monique", exact.get("memberName").asText());
        assertFalse(exact.get("needsRelink").asBoolean());
        for (String relink : List.of("casse", "espaces", "absent", "benevole", "deja", "parti")) {
            assertTrue(account(links, relink + "@association.example").get("needsRelink").asBoolean(), relink);
        }
        assertFalse(account(links, "pas-membre@association.example").get("needsRelink").asBoolean(), "pas membre : rien à relier");
        assertTrue(account(links, "pas-membre@association.example").get("linked").asBoolean());
        assertFalse(account(links, "non-confirme@association.example").get("needsRelink").asBoolean(), "lien non confirmé");
        // Choix proposés : les membres de la saison en cours, désignés par leur identifiant de personne
        boolean offered = false;
        for (JsonNode choice : links.get("choices")) {
            if (choice.get("name").asText().equals("Alix")) {
                offered = choice.get("personId").asLong() == alix && choice.get("memberId").asLong() == alix;
            }
        }
        assertTrue(offered, links.get("choices").toString());

        // Sauvegarde récente (clé person_id présente) : rien n'est converti, ni à l'import ni au démarrage suivant
        String exported = read(send(post("/api/backup/export"), admin(), null).andExpect(status().isOk())).toString();
        assertFalse(exported.contains(MemberLinkConversion.CONVERTED_AT), "le passage ne voyage pas avec la sauvegarde");
        JsonNode recent = json.readTree(exported);
        for (JsonNode row : recent.get("tables").get("user_member_links")) {
            if (row.get("username").asText().equals("exact@association.example")) {
                ((ObjectNode) row).putNull("person_id");
            }
        }
        send(post("/api/backup/import"), admin(), recent.toString()).andExpect(status().isOk());
        assertNull(linkedPerson("exact@association.example"), "fichier récent : lien laissé « à relier »");
        assertEquals(alix, linkedPerson("nouveau@association.example"));
        assertEquals(0, conversion.convert());
        assertNull(linkedPerson("exact@association.example"));

        // Sauvegarde d'avant V63 (liens sans person_id) : les liens du fichier sont convertis, une fois
        JsonNode legacy = json.readTree(exported);
        for (JsonNode row : legacy.get("tables").get("user_member_links")) {
            ((ObjectNode) row).remove("person_id");
        }
        send(post("/api/backup/import"), admin(), legacy.toString()).andExpect(status().isOk());
        assertEquals(monique, linkedPerson("exact@association.example"));
        assertEquals(alix, linkedPerson("nouveau@association.example"));
        assertEquals(monique, linkedPerson("deja@association.example"), "le fichier ne portait pas la personne : le nom exact la donne");
        assertNull(linkedPerson("casse@association.example"));
        assertEquals(0, conversion.convert(), "le contenu importé n'est plus regardé aux démarrages suivants");
    }

    @Test
    void theLinkFollowsThePersonAndNothingIsGuessedFromTheAccountName() throws Exception {
        long season = currentSeason();
        long patrice = memberId(season, "Patrice");
        String target = "/api/member-links/monique.dupont@association.example";

        // Refus : simple membre, bureau ; ancien corps (nom de membre) ; personne qui n'est pas un membre de la saison
        send(put(target), user("membre").roles("MEMBRE"), "{\"personId\":" + patrice + "}").andExpect(status().isForbidden());
        send(put(target), bureau(), "{\"personId\":" + patrice + "}").andExpect(status().isForbidden());
        send(put(target), admin(), "{\"memberName\":\"Patrice\"}").andExpect(status().isBadRequest());
        send(put(target), admin(), "{\"personId\":999999}").andExpect(status().isBadRequest());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM user_member_links", Integer.class));

        // Compte sans lien : aucun membre, même si son nom affiché commence par celui d'un membre
        RequestPostProcessor monique = person("monique.dupont@association.example", "Monique Dupont");
        mvc.perform(get("/api/me").with(monique)).andExpect(status().isOk());
        assertTrue(tasks(monique).get("memberName").isNull(), "plus de supposition par le nom affiché");
        assertEquals(Optional.empty(), myTasks.memberOf("monique.dupont@association.example"));
        JsonNode links = read(mvc.perform(get("/api/member-links").with(admin())).andExpect(status().isOk()));
        assertEquals("none", account(links, "monique.dupont@association.example").get("status").asText());

        // Lien fixé par un administrateur : identifiant de personne ET nom (retour arrière)
        links = read(send(put(target), admin(), "{\"personId\":" + patrice + "}").andExpect(status().isOk()));
        JsonNode linked = account(links, "monique.dupont@association.example");
        assertEquals(patrice, linked.get("personId").asLong());
        assertEquals("Patrice", linked.get("memberName").asText());
        assertEquals("admin", linked.get("status").asText());
        assertFalse(linked.get("needsRelink").asBoolean());
        assertEquals(patrice, linkedPerson("monique.dupont@association.example"));
        assertEquals("Patrice", jdbc.queryForObject("SELECT member_name FROM user_member_links WHERE username = ?", String.class,
                "monique.dupont@association.example"));
        assertEquals("Patrice", tasks(monique).get("memberName").asText());

        // Renommage du membre : le lien suit l'identifiant, le nom enregistré suit pour le retour arrière
        send(put("/api/members/" + patrice), bureau(), "{\"name\":\"Patrice D.\",\"category\":\"MEMBRE\"}").andExpect(status().isOk());
        assertEquals("Patrice D.", tasks(monique).get("memberName").asText());
        assertEquals("Patrice D.", jdbc.queryForObject("SELECT member_name FROM user_member_links WHERE username = ?", String.class,
                "monique.dupont@association.example"));

        // Un autre membre prend l'ancien nom : le compte reste relié à la même personne
        long other = memberId(season, "Monique");
        send(put("/api/members/" + other), bureau(), "{\"name\":\"Patrice\",\"category\":\"MEMBRE\"}").andExpect(status().isOk());
        assertEquals("Patrice D.", tasks(monique).get("memberName").asText());

        // Saison suivante préparée puis en cours : le compte est relié à la même personne dans la nouvelle saison
        long next = read(send(post("/api/seasons/next"), admin(), null).andExpect(status().isOk())).get("id").asLong();
        // La saison d'origine passe dans le passé : la plus récente, celle préparée, devient la saison en cours
        jdbc.update("UPDATE seasons SET start_year = 2019 WHERE id = ?", season);
        assertEquals(next, currentSeason());
        long nextPatrice = memberId(next, "Patrice D.");
        assertTrue(nextPatrice != patrice);
        assertEquals("Patrice D.", tasks(monique).get("memberName").asText());
        links = read(mvc.perform(get("/api/member-links").with(admin())).andExpect(status().isOk()));
        assertFalse(account(links, "monique.dupont@association.example").get("needsRelink").asBoolean());

        // « Pas membre de l'association » puis retrait du lien
        links = read(send(put(target), admin(), "{\"personId\":null}").andExpect(status().isOk()));
        assertTrue(account(links, "monique.dupont@association.example").get("memberName").isNull());
        assertTrue(account(links, "monique.dupont@association.example").get("linked").asBoolean());
        assertNull(linkedPerson("monique.dupont@association.example"));
        assertTrue(tasks(monique).get("memberName").isNull());
        links = read(send(delete(target), admin(), null).andExpect(status().isOk()));
        assertEquals("none", account(links, "monique.dupont@association.example").get("status").asText());
        assertTrue(tasks(monique).get("memberName").isNull(), "lien retiré : rien n'est deviné");
    }

    @Test
    void avatarsSignaturesAndRecipientsFollowTheIdentity() throws Exception {
        long season = currentSeason();
        long odile = memberId(season, "Odile");
        RequestPostProcessor membre = user("membre").roles("MEMBRE");
        send(put("/api/me/avatar"), membre, "{\"image\":\"data:image/png;base64," + PNG + "\"}").andExpect(status().isOk());
        send(put("/api/member-links/membre"), admin(), "{\"personId\":" + odile + "}").andExpect(status().isOk());
        assertEquals(odile, avatarPerson("membre"), "image retrouvée par la personne reliée");
        send(put("/api/members/" + odile), bureau(), "{\"name\":\"Odile M.\",\"category\":\"MEMBRE\"}").andExpect(status().isOk());
        assertEquals(odile, avatarPerson("membre"), "même personne après le renommage du membre");

        // Compte sans lien dont l'identifiant est le nom d'un membre : rien n'est deviné
        send(put("/api/me/avatar"), user("christophe").roles("MEMBRE"), "{\"image\":\"data:image/png;base64," + PNG + "\"}")
                .andExpect(status().isOk());
        assertNull(avatarPerson("christophe"));

        // Signature d'un vote : nom du membre relié ; compte sans lien : son nom affiché
        JsonNode poll = read(send(post("/api/polls"), bureau(), "{\"title\":\"Réunion\",\"pollType\":\"CHOICE\",\"allowMultiple\":true,"
                + "\"options\":[{\"label\":\"Mardi\"},{\"label\":\"Jeudi\"}]}").andExpect(status().isOk()));
        long option = poll.get("options").get(0).get("id").asLong();
        send(post("/api/polls/" + poll.get("id").asLong() + "/vote"), membre, "{\"optionId\":" + option + ",\"voteValue\":\"YES\"}")
                .andExpect(status().isOk());
        assertEquals("Odile M.", jdbc.queryForObject("SELECT voter_name FROM poll_votes WHERE voter_username = 'membre'", String.class));
        jdbc.update("UPDATE user_member_links SET person_id = NULL, admin_confirmed = TRUE WHERE username = 'membre'");
        send(post("/api/polls/" + poll.get("id").asLong() + "/vote"), membre, "{\"optionId\":" + option + ",\"voteValue\":\"YES\"}")
                .andExpect(status().isOk());
        assertFalse("Odile M.".equals(jdbc.queryForObject("SELECT voter_name FROM poll_votes WHERE voter_username = 'membre'", String.class)),
                "lien sans personne : plus signé du nom enregistré");

        // E-mail du bureau : seul un lien vers aucun membre (ni nom ni personne) écarte le compte
        jdbc.update("UPDATE app_users SET external_email = 'membre@association.example' WHERE username = 'membre'");
        int withLink = read(mvc.perform(get("/api/messages/email/recipients").with(bureau())).andExpect(status().isOk())).get("count").asInt();
        jdbc.update("UPDATE user_member_links SET member_name = NULL, person_id = ? WHERE username = 'membre'", odile);
        assertEquals(withLink, read(mvc.perform(get("/api/messages/email/recipients").with(bureau()))).get("count").asInt(),
                "lien vers une personne, même sans nom enregistré : destinataire");
        jdbc.update("UPDATE user_member_links SET member_name = NULL, person_id = NULL WHERE username = 'membre'");
        assertEquals(withLink - 1, read(mvc.perform(get("/api/messages/email/recipients").with(bureau()))).get("count").asInt(),
                "pas membre de l'association : écarté");
    }

    // ----- Aides

    private void link(String username, String memberName, boolean confirmed, Long personId) {
        jdbc.update("INSERT INTO user_member_links (username, member_name, admin_confirmed, person_id) VALUES (?, ?, ?, ?)",
                username, memberName, confirmed, personId);
        jdbc.update("INSERT INTO app_users (username, display_name) VALUES (?, ?)", username, username);
    }

    private int convertedAtNoted() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM app_settings WHERE setting_key = ?", Integer.class,
                MemberLinkConversion.CONVERTED_AT);
    }

    private Long linkedPerson(String username) {
        return jdbc.queryForObject("SELECT person_id FROM user_member_links WHERE username = ?", Long.class, username);
    }

    private long currentSeason() throws Exception {
        return read(mvc.perform(get("/api/dashboard").with(user("membre").roles("MEMBRE"))).andExpect(status().isOk()))
                .get("season").get("id").asLong();
    }

    private long memberId(long season, String name) {
        return jdbc.queryForObject("SELECT id FROM members WHERE season_id = ? AND name = ?", Long.class, season, name);
    }

    /** Personne de l'entrée de l'annuaire des images du compte (null : aucune) ; l'annuaire ne porte aucun nom. */
    private Long avatarPerson(String username) throws Exception {
        String key = asso.gestion.security.AvatarController.keyOf(username);
        for (JsonNode entry : read(mvc.perform(get("/api/avatars").with(user("autre").roles("MEMBRE"))).andExpect(status().isOk()))) {
            assertFalse(entry.has("names"), entry.toString());
            if (key.equals(entry.get("id").asText())) {
                return entry.get("person").isNull() ? null : entry.get("person").asLong();
            }
        }
        throw new AssertionError("compte absent de l'annuaire : " + username);
    }

    private JsonNode tasks(RequestPostProcessor who) throws Exception {
        return read(mvc.perform(get("/api/me/tasks").with(who)).andExpect(status().isOk()));
    }

    private static JsonNode account(JsonNode links, String username) {
        for (JsonNode a : links.get("accounts")) {
            if (a.get("username").asText().equals(username)) {
                return a;
            }
        }
        throw new AssertionError(username + " absent : " + links);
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
