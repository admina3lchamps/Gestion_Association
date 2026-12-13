package asso.gestion.settings;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import asso.gestion.security.Roles;

import java.util.function.Consumer;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Les préférences personnelles vivent dans UN enregistrement par appareil ({@code PUT /api/me/appearance}) : thème,
 * couleurs des évènements ({@code eventColors}), animations, taille du texte, taille des vignettes, disposition des blocs de l'Accueil ({@code homeLayout}) et nombre
 * de lignes de chacun ({@code homeRows}), menu rangé ({@code navLayout}, ordinateur). L'interface renvoie l'enregistrement ENTIER à chaque réglage : ce que le
 * serveur rend par {@code GET /api/me} doit donc toujours être accepté tel quel, sinon un réglage sans rapport (le
 * thème) serait refusé et perdu à cause d'un autre champ.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class PersonalPreferencesTogetherTests {

    private static final String HOME = "[[\"todos\"],[\"myTasks\",\"favorites\",\"bureau\",\"myEvents\",\"upcoming\",\"activity\"]]";
    /** Menu rangé qui cite aussi des rubriques réservées : ranger ne donne aucun droit, et ne doit rien faire refuser */
    private static final String NAV = "{\"order\":[\"home\",\"people\",\"planning\",\"resources\",\"comms\",\"bureau\",\"admin\"],"
            + "\"moves\":{\"resources:notes\":\"people\",\"bureau:gym\":\"planning\"}}";
    private static final String DESKTOP = "{\"dark\":true,\"density\":\"comfort\",\"fontScale\":120,\"detailNav\":\"sides\","
            + "\"photoSize\":\"small\",\"motion\":\"reduced\",\"eventColors\":false,\"homeLayout\":" + HOME + ",\"homeRows\":{\"myTasks\":12,\"upcoming\":2},"
            + "\"navLayout\":" + NAV + "}";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor account(String prenom, String... roles) {
        SimpleGrantedAuthority[] authorities = java.util.Arrays.stream(roles).map(SimpleGrantedAuthority::new)
                .toArray(SimpleGrantedAuthority[]::new);
        return oidcLogin().idToken(t -> t.claim("preferred_username", prenom + "@association.example").claim("name", prenom))
                .authorities(authorities);
    }

    private static RequestPostProcessor membre() {
        return account("colette", "ROLE_MEMBRE");
    }

    private JsonNode appearance(RequestPostProcessor who, String device) throws Exception {
        return json.readTree(mvc.perform(get("/api/me").with(who)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).get(device + "Appearance");
    }

    private ResultActions save(RequestPostProcessor who, String device, String appearance) throws Exception {
        return mvc.perform(put("/api/me/appearance").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"device\":\"" + device + "\",\"appearance\":" + appearance + "}"));
    }

    /** Un réglage de l'interface : l'enregistrement rendu par le serveur, renvoyé entier avec un seul champ changé. */
    private void change(RequestPostProcessor who, String device, Consumer<ObjectNode> change) throws Exception {
        ObjectNode sent = (ObjectNode) appearance(who, device).deepCopy();
        change.accept(sent);
        save(who, device, sent.toString()).andExpect(status().isOk());
        assertEquals(sent, appearance(who, device));
    }

    @Test
    void lesPreferencesViventEnsembleEtCeQuiEstRenduEstToujoursAccepte() throws Exception {
        // Ordinateur, membre : tout ensemble, puis chaque réglage à son tour — aucun n'efface ni ne fait refuser les autres
        save(membre(), "desktop", DESKTOP).andExpect(status().isOk());
        assertEquals(json.readTree(DESKTOP), appearance(membre(), "desktop"));
        change(membre(), "desktop", a -> a.put("dark", false));
        change(membre(), "desktop", a -> a.remove("dark"));
        change(membre(), "desktop", a -> a.put("motion", "on"));
        change(membre(), "desktop", a -> a.remove("motion"));
        change(membre(), "desktop", a -> a.put("motionAuto", true));
        change(membre(), "desktop", a -> { a.remove("motionAuto"); a.put("motion", "reduced"); });
        change(membre(), "desktop", a -> a.put("photoSize", "xlarge"));
        change(membre(), "desktop", a -> a.put("fontScale", 150));
        change(membre(), "desktop", a -> a.put("density", "compact"));
        change(membre(), "desktop", a -> a.remove("eventColors"));
        change(membre(), "desktop", a -> a.put("eventColors", false));
        change(membre(), "desktop", a -> a.set("homeLayout", json.readTree("[[\"favorites\",\"myTasks\",\"todos\"],[\"bureau\",\"myEvents\",\"upcoming\",\"activity\"]]")));
        change(membre(), "desktop", a -> a.set("navLayout", json.readTree("{\"order\":[\"comms\",\"home\"],\"moves\":{}}")));
        change(membre(), "desktop", a -> a.remove("navLayout"));
        change(membre(), "desktop", a -> a.remove("homeLayout"));
        change(membre(), "desktop", a -> a.set("homeRows", json.readTree("{\"todos\":1,\"activity\":30}")));
        change(membre(), "desktop", a -> a.remove("homeRows"));
        change(membre(), "desktop", a -> { a.set("homeLayout", json.readTree(HOME)); a.set("navLayout", json.readTree(NAV)); });

        // Une valeur que le serveur ne connaît pas (taille du texte hors liste) : refusée avec un message, rien n'est perdu
        JsonNode before = appearance(membre(), "desktop");
        ObjectNode refused = (ObjectNode) before.deepCopy();
        refused.put("fontScale", 125);
        save(membre(), "desktop", refused.toString()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("Taille du texte")));
        assertEquals(before, appearance(membre(), "desktop"));

        // Smartphone, même compte : son enregistrement à lui ; un menu rangé qui y serait joint est ignoré, pas refusé
        String mobile = "{\"dark\":false,\"fontScale\":135,\"photoSize\":\"xsmall\",\"motion\":\"on\","
                + "\"homeLayout\":[[\"upcoming\",\"myTasks\",\"todos\"],[\"favorites\",\"bureau\",\"myEvents\",\"activity\"]],"
                + "\"homeRows\":{\"favorites\":3},\"closeMode\":\"swipe\",\"subNav\":\"menu\",\"detailSwipe\":true}";
        ObjectNode sentMobile = (ObjectNode) json.readTree(mobile).deepCopy();
        sentMobile.set("navLayout", json.readTree(NAV));
        save(membre(), "mobile", sentMobile.toString()).andExpect(status().isOk());
        assertEquals(json.readTree(mobile), appearance(membre(), "mobile"));
        change(membre(), "mobile", a -> a.put("dark", true));
        change(membre(), "mobile", a -> a.remove("homeLayout"));
        change(membre(), "mobile", a -> a.set("homeRows", json.readTree("{\"favorites\":3,\"myEvents\":2}")));
        change(membre(), "mobile", a -> a.put("closeMode", "cross"));
        change(membre(), "mobile", a -> a.put("eventColors", false));
        assertEquals(before, appearance(membre(), "desktop"));

        // Membre du bureau et administrateur : mêmes règles, chacun son enregistrement
        RequestPostProcessor bureau = account("lucette", "ROLE_MEMBRE", "ROLE_BUREAU");
        RequestPostProcessor admin = account("admin", "ROLE_MEMBRE", "ROLE_BUREAU", "ROLE_ADMIN", Roles.ADMIN_ACCOUNT_AUTHORITY);
        for (RequestPostProcessor who : new RequestPostProcessor[] { bureau, admin }) {
            save(who, "desktop", DESKTOP).andExpect(status().isOk());
            change(who, "desktop", a -> a.put("dark", false));
            change(who, "desktop", a -> a.remove("navLayout"));
            save(who, "mobile", mobile).andExpect(status().isOk());
            change(who, "mobile", a -> a.put("motion", "reduced"));
        }
        assertEquals(before, appearance(membre(), "desktop"));

        // « Vue : membre » (profil simulé par un administrateur) : ce sont toujours SES préférences, elles s'enregistrent
        MockHttpSession session = new MockHttpSession();
        mvc.perform(get("/api/me").session(session).with(admin)).andExpect(status().isOk());
        mvc.perform(post("/api/me/view-as").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"MEMBRE\"}")).andExpect(status().isOk());
        ObjectNode asMember = (ObjectNode) appearance(admin, "desktop").deepCopy();
        asMember.set("navLayout", json.readTree(NAV));
        mvc.perform(put("/api/me/appearance").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"device\":\"desktop\",\"appearance\":" + asMember + "}")).andExpect(status().isOk());
        assertEquals(asMember, appearance(admin, "desktop"));

        // Enregistrement ancien ou abîmé (bloc retiré de l'Accueil depuis, doublon, colonne en trop, nombre de lignes hors
        // bornes, « Automatique » illisible ou gardé avec un choix d'animations) : ce qui n'est plus
        // valable est écarté à la lecture, pour que le réglage suivant — le thème — ne soit pas refusé à cause de lui
        jdbc.update("UPDATE app_users SET desktop_appearance = ? WHERE username = ?",
                "{\"dark\":true,\"homeLayout\":[[\"todos\",\"ancien\",\"todos\"],[\"myTasks\",7,\"favorites\"],[\"bureau\"]],"
                        + "\"homeRows\":{\"myTasks\":12,\"ancien\":4,\"todos\":0,\"upcoming\":\"2\",\"bureau\":3,\"activity\":31},"
                        + "\"motion\":\"on\",\"motionAuto\":true,"
                        + "\"navLayout\":{\"order\":[\"people\",\"ancien\"],\"moves\":{}}}", "colette@association.example");
        assertEquals(json.readTree("{\"dark\":true,\"homeLayout\":[[\"todos\"],[\"myTasks\",\"favorites\"]],"
                + "\"homeRows\":{\"myTasks\":12},\"motion\":\"on\","
                + "\"navLayout\":{\"order\":[\"people\"],\"moves\":{}}}"), appearance(membre(), "desktop"));
        change(membre(), "desktop", a -> a.put("dark", false));
        jdbc.update("UPDATE app_users SET mobile_appearance = ? WHERE username = ?",
                "{\"subNav\":\"menu\",\"homeLayout\":\"todos\",\"homeRows\":[8],\"motionAuto\":\"oui\"}", "colette@association.example");
        assertFalse(appearance(membre(), "mobile").has("homeLayout"));
        assertFalse(appearance(membre(), "mobile").has("homeRows"));
        assertFalse(appearance(membre(), "mobile").has("motionAuto"));
        change(membre(), "mobile", a -> a.put("dark", false));
    }
}
