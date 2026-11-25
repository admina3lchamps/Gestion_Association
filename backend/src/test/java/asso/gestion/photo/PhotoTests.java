package asso.gestion.photo;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import asso.gestion.CleanDatabaseTestConfig;
import asso.gestion.security.Roles;

/** Galerie photos : dépôt, fil, images relayées, droits, refus de SharePoint, relecture, limites. */
@SpringBootTest
@ActiveProfiles("test")
@Import({CleanDatabaseTestConfig.class, InMemoryPhotoStore.Config.class})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class PhotoTests {

    private static final String EVENT = "Fête : 14/07 \"bal\".";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private InMemoryPhotoStore store;

    private int year;
    private long seasonId;
    private long eventId;

    static RequestPostProcessor alice() {
        return user("alice").roles("MEMBRE");
    }

    static RequestPostProcessor bob() {
        return user("bob").roles("MEMBRE");
    }

    static RequestPostProcessor carol() {
        return user("carol").roles("MEMBRE", "BUREAU");
    }

    static RequestPostProcessor admin() {
        return user("admin").roles("MEMBRE", "BUREAU", "ADMIN").authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"),
                new SimpleGrantedAuthority("ROLE_BUREAU"), new SimpleGrantedAuthority("ROLE_ADMIN"),
                new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
    }

    @BeforeEach
    void data() {
        for (String[] account : new String[][]{{"alice", "Alice A."}, {"bob", "Bob B."}, {"carol", "Carol C."}, {"admin", "Admin"}}) {
            jdbc.update("INSERT INTO app_users (username, display_name, last_seen) VALUES (?, ?, CURRENT_TIMESTAMP)", account[0], account[1]);
        }
        seasonId = jdbc.queryForObject("SELECT id FROM seasons ORDER BY start_year DESC LIMIT 1", Long.class);
        year = jdbc.queryForObject("SELECT start_year FROM seasons WHERE id = ?", Integer.class, seasonId);
        eventId = event(seasonId, EVENT);
    }

    private long event(long season, String name) {
        jdbc.update("INSERT INTO association_events (season_id, name, display_order, track_attendance) VALUES (?, ?, 99, TRUE)", season, name);
        return jdbc.queryForObject("SELECT MAX(id) FROM association_events WHERE name = ?", Long.class, name);
    }

    /** Image réelle, différente pour chaque {@code seed}. */
    static byte[] image(String format, int seed, int width, int height) throws Exception {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color((seed * 53) % 256, (seed * 97) % 256, (seed * 151) % 256));
        g.fillRect(0, 0, width, height);
        g.setColor(Color.WHITE);
        g.fillRect(seed % width, seed % height, 3, 3);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, format, out);
        return out.toByteArray();
    }

    private MockMultipartHttpServletRequestBuilder upload(String name, byte[] bytes, int seasonYear, Long event) {
        MockMultipartHttpServletRequestBuilder request = multipart("/api/photos");
        request.file(new MockMultipartFile("file", name, "application/octet-stream", bytes));
        request.param("seasonYear", String.valueOf(seasonYear));
        if (event != null) {
            request.param("eventId", String.valueOf(event));
        }
        return request;
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode list(RequestPostProcessor who, String query) throws Exception {
        return body(mvc.perform(get("/api/photos" + query).with(who)).andExpect(status().isOk()).andReturn());
    }

    /** Paramètres de la tranche qui suit la dernière photo de celle-ci. */
    private static String cursor(JsonNode page) {
        JsonNode last = page.get("items").get(page.get("items").size() - 1);
        return "&before=" + last.get("takenAt").asText() + "&beforeId=" + last.get("id").asLong();
    }

    @Test
    void depotFilEtImages() throws Exception {
        JsonNode config = body(mvc.perform(get("/api/photos/config").with(alice())).andExpect(status().isOk()).andReturn());
        assertTrue(config.get("enabled").asBoolean());
        assertEquals(25L * 1024 * 1024, config.get("maxBytes").asLong());
        assertEquals(6, config.get("emojis").size());

        // Saisons et activités proposées au dépôt
        JsonNode targets = body(mvc.perform(get("/api/photos/targets").with(alice())).andExpect(status().isOk()).andReturn());
        assertEquals(year, targets.get(0).get("seasonYear").asInt(), "la saison la plus récente d'abord");
        boolean offered = false;
        for (JsonNode e : targets.get(0).get("events")) {
            offered |= e.get("id").asLong() == eventId && EVENT.equals(e.get("name").asText());
        }
        assertTrue(offered);

        // Dépôt d'un JPEG par Alice sur une activité au nom impossible pour SharePoint, puis d'un PNG par Bob sans activité
        JsonNode first = body(mvc.perform(upload("plage.jpg", image("jpg", 1, 60, 40), year, eventId)
                .param("caption", "Le bal du soir").param("takenAt", "2020-07-14T21:30:00").param("width", "60").param("height", "40")
                .with(alice()).with(csrf())).andExpect(status().isOk()).andReturn());
        assertFalse(first.get("duplicate").asBoolean());
        JsonNode photo = first.get("photo");
        long id = photo.get("id").asLong();
        assertEquals(EVENT, photo.get("album").asText());
        assertEquals(year, photo.get("seasonYear").asInt());
        assertEquals("PHOTO", photo.get("kind").asText());
        assertEquals("Le bal du soir", photo.get("caption").asText());
        assertEquals("alice", photo.get("uploadedBy").asText());
        assertEquals("Alice A.", photo.get("uploadedByName").asText());
        assertEquals(1, photo.get("revision").asInt());
        assertTrue(photo.get("editable").asBoolean());
        assertTrue(photo.get("takenAt").asText().startsWith("2020-07-14T21:30"));
        InMemoryPhotoStore.Entry stored = store.items().get(0);
        assertEquals(List.of(year + "-" + (year + 1), "Fête 14_07 bal"), stored.folders(), "dossier nettoyé");
        assertEquals("plage.jpg", stored.name());

        JsonNode second = body(mvc.perform(upload("groupe.png", image("png", 2, 40, 40), year, null)
                .param("takenAt", "2099-01-01T00:00:00").with(bob()).with(csrf())).andExpect(status().isOk()).andReturn()).get("photo");
        assertEquals("Autre", second.get("album").asText());
        assertTrue(second.get("eventId").isNull());
        assertFalse(LocalDateTime.parse(second.get("takenAt").asText()).isAfter(LocalDateTime.now(PhotoService.PARIS).plusMinutes(1)),
                "une date dans le futur est remplacée par la date du dépôt");

        // Fil : le plus récent d'abord ; la photo d'un autre n'est pas modifiable par un simple membre
        JsonNode page = list(alice(), "");
        assertEquals(2, page.get("total").asInt());
        assertEquals("groupe.png", page.get("items").get(0).get("name").asText());
        assertFalse(page.get("items").get(0).get("editable").asBoolean());
        assertTrue(list(carol(), "").get("items").get(0).get("editable").asBoolean(), "le bureau modifie toutes les photos");
        assertEquals(1, list(alice(), "?limit=1&offset=1").get("items").size());

        // Filtres et recherche
        assertEquals(1, list(alice(), "?season=" + year + "&album=Autre").get("total").asInt());
        assertEquals(0, list(alice(), "?season=1990").get("total").asInt());
        assertEquals(1, list(alice(), "?uploader=bob").get("total").asInt());
        assertEquals(1, list(alice(), "?q=bal du").get("total").asInt(), "légende");
        assertEquals(1, list(alice(), "?q=FÊTE").get("total").asInt(), "nom de l'activité");
        assertEquals(1, list(alice(), "?q=bob b").get("total").asInt(), "nom du déposant");
        assertEquals(0, list(alice(), "?q=%25").get("total").asInt(), "les jokers SQL sont pris au pied de la lettre");
        assertEquals(0, list(alice(), "?kind=COLLAGE").get("total").asInt());

        JsonNode facets = body(mvc.perform(get("/api/photos/facets").with(alice())).andExpect(status().isOk()).andReturn());
        assertEquals(2, facets.get("albums").size());
        assertEquals(2, facets.get("uploaders").size());
        assertEquals(1, facets.get("albums").get(0).get("count").asInt());

        JsonNode detail = body(mvc.perform(get("/api/photos/" + id).with(bob())).andExpect(status().isOk()).andReturn());
        assertEquals("plage.jpg", detail.get("photo").get("name").asText());
        assertEquals(0, detail.get("comments").size());

        // Images relayées par l'application
        MvcResult thumb = mvc.perform(get("/api/photos/" + id + "/thumb?size=s&v=1").with(bob())).andExpect(status().isOk()).andReturn();
        assertEquals("image/jpeg", thumb.getResponse().getContentType());
        assertTrue(thumb.getResponse().getHeader("Cache-Control").contains("immutable"));
        assertTrue(thumb.getResponse().getHeader("Cache-Control").contains("private"));
        assertNotNull(ImageIO.read(new ByteArrayInputStream(thumb.getResponse().getContentAsByteArray())));
        MvcResult noVersion = mvc.perform(get("/api/photos/" + id + "/thumb?size=l").with(bob())).andExpect(status().isOk()).andReturn();
        assertEquals("private, max-age=300", noVersion.getResponse().getHeader("Cache-Control"));
        MvcResult original = mvc.perform(get("/api/photos/" + second.get("id").asLong() + "/content?download=1").with(alice()))
                .andExpect(status().isOk()).andReturn();
        assertEquals("image/png", original.getResponse().getContentType());
        assertTrue(original.getResponse().getHeader("Content-Disposition").startsWith("attachment"));
        assertEquals(store.items().get(1).bytes().length, original.getResponse().getContentAsByteArray().length);
        assertNull(mvc.perform(get("/api/photos/" + id + "/content").with(alice())).andExpect(status().isOk()).andReturn()
                .getResponse().getHeader("Content-Disposition"));

        // Même contenu redéposé (autre nom, autre membre) : rien n'est ajouté
        JsonNode again = body(mvc.perform(upload("copie.jpg", image("jpg", 1, 60, 40), year, null).with(bob()).with(csrf()))
                .andExpect(status().isOk()).andReturn());
        assertTrue(again.get("duplicate").asBoolean());
        assertEquals(id, again.get("photo").get("id").asLong());
        assertEquals(2, store.items().size());
        assertEquals(2, list(alice(), "").get("total").asInt());

        // Tranches par curseur : la suivante commence après la dernière photo reçue, même si la galerie a changé entre-temps
        // (deux photos à la même date : départagées par l'identifiant)
        List<Long> dated = new ArrayList<>();
        for (String[] one : new String[][]{{"c1.jpg", "2021-01-01T10:00:00"}, {"c2.jpg", "2021-01-01T10:00:00"}, {"c3.jpg", "2019-05-05T08:00:00"}}) {
            dated.add(body(mvc.perform(upload(one[0], image("jpg", 70 + dated.size(), 30, 30), year, null).param("takenAt", one[1])
                    .with(alice()).with(csrf())).andExpect(status().isOk()).andReturn()).get("photo").get("id").asLong());
        }
        JsonNode slice = list(alice(), "?limit=2");
        assertEquals(List.of("groupe.png", "c2.jpg"), slice.get("items").findValuesAsText("name"));
        // Entre deux tranches : Bob dépose une photo plus récente, le bureau supprime la dernière photo reçue
        mvc.perform(upload("nouvelle.jpg", image("jpg", 79, 30, 30), year, null).with(bob()).with(csrf())).andExpect(status().isOk());
        mvc.perform(delete("/api/photos/" + dated.get(1)).with(carol()).with(csrf())).andExpect(status().isNoContent());
        String cursor = cursor(slice);
        slice = list(alice(), "?limit=2" + cursor);
        assertEquals(List.of("c1.jpg", "plage.jpg"), slice.get("items").findValuesAsText("name"), "ni doublon, ni photo sautée");
        assertEquals(5, slice.get("total").asInt(), "le total reste celui des filtres, pas celui de la suite");
        assertEquals(List.of("c1.jpg", "plage.jpg"), list(alice(), "?limit=2&offset=4" + cursor).get("items").findValuesAsText("name"),
                "le curseur l'emporte sur le décalage (l'interface envoie les deux)");
        slice = list(alice(), "?limit=2" + cursor(slice));
        assertEquals(List.of("c3.jpg"), slice.get("items").findValuesAsText("name"));
        assertEquals(0, list(alice(), "?limit=2" + cursor(slice)).get("items").size());
        assertEquals(List.of("plage.jpg", "c3.jpg"), list(alice(), "?limit=2&until=2020-12" + cursor).get("items").findValuesAsText("name"),
                "avec un filtre");
        // L'ancien appel par décalage (interface restée ouverte, version précédente) répond toujours
        assertEquals(List.of("c1.jpg", "plage.jpg"), list(alice(), "?limit=2&offset=2").get("items").findValuesAsText("name"));
        assertEquals(List.of("c3.jpg"), list(alice(), "?limit=2&offset=4").get("items").findValuesAsText("name"));
        mvc.perform(get("/api/photos?before=hier&beforeId=1").with(alice())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/photos?before=2021-01-01T10:00:00").with(alice())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/photos?beforeId=1").with(alice())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/photos").param("before", "+999999999-12-31T23:59:59").param("beforeId", "1").with(alice()))
                .andExpect(status().isBadRequest());

        // Nom de dossier : jamais vide, sans caractère interdit, sans point ni espace final
        assertEquals("Autre", PhotoService.folderName("  "));
        assertEquals("Autre", PhotoService.folderName("..."));
        assertEquals(100, PhotoService.folderName("x".repeat(300)).length());
        assertEquals("a_b", PhotoService.folderName("~$a/b"));
    }

    @Test
    void refus() throws Exception {
        long id = body(mvc.perform(upload("a.jpg", image("jpg", 3, 30, 30), year, eventId).with(alice()).with(csrf()))
                .andExpect(status().isOk()).andReturn()).get("photo").get("id").asLong();

        // Contenu refusé : SVG, faux JPEG, fichier vide, trop gros
        byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".getBytes(StandardCharsets.UTF_8);
        mvc.perform(upload("a.svg", svg, year, null).with(alice()).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(upload("faux.jpg", "ceci n'est pas une image".getBytes(StandardCharsets.UTF_8), year, null).with(alice()).with(csrf()))
                .andExpect(status().isBadRequest());
        mvc.perform(upload("vide.jpg", new byte[0], year, null).with(alice()).with(csrf())).andExpect(status().isBadRequest());
        byte[] huge = new byte[26 * 1024 * 1024];
        System.arraycopy(image("jpg", 4, 10, 10), 0, huge, 0, 100);
        mvc.perform(upload("enorme.jpg", huge, year, null).with(alice()).with(csrf())).andExpect(status().isBadRequest());
        // Saison ou activité incohérente, type inconnu
        mvc.perform(upload("b.jpg", image("jpg", 5, 30, 30), 1990, null).with(alice()).with(csrf())).andExpect(status().isBadRequest());
        jdbc.update("INSERT INTO seasons (start_year) VALUES (?)", year - 5);
        long old = jdbc.queryForObject("SELECT id FROM seasons WHERE start_year = ?", Long.class, year - 5);
        long otherEvent = event(old, "Vieille marche");
        mvc.perform(upload("b.jpg", image("jpg", 5, 30, 30), year, otherEvent).with(alice()).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(upload("b.jpg", image("jpg", 5, 30, 30), year, null).param("kind", "VIDEO").with(alice()).with(csrf()))
                .andExpect(status().isBadRequest());
        assertEquals(1, store.items().size(), "aucun fichier déposé par une demande refusée");

        // Sans connexion, sans jeton CSRF
        mvc.perform(get("/api/photos")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/photos/" + id + "/thumb")).andExpect(status().isUnauthorized());
        mvc.perform(upload("c.jpg", image("jpg", 6, 30, 30), year, null).with(alice())).andExpect(status().isForbidden());

        // « Vue comme une personne » : aucune écriture
        MockHttpSession session = new MockHttpSession();
        var adminLogin = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        mvc.perform(get("/api/me").session(session).with(adminLogin)).andExpect(status().isOk());
        mvc.perform(post("/api/me/view-as").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"MEMBRE\",\"username\":\"alice\"}")).andExpect(status().isOk());
        mvc.perform(upload("d.jpg", image("jpg", 7, 30, 30), year, null).session(session).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/photos/" + id).session(session).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get("/api/photos").session(session)).andExpect(status().isOk());

        // Refus de SharePoint : jamais de 403 (ils déclencheraient l'alerte « refus répétés »)
        store.failNext(PhotoStoreException.Reason.DENIED);
        mvc.perform(get("/api/photos/" + id + "/thumb?size=s").with(bob())).andExpect(status().isNotFound());
        store.failNext(PhotoStoreException.Reason.NOT_FOUND);
        mvc.perform(get("/api/photos/" + id + "/content").with(bob())).andExpect(status().isNotFound());
        store.failNext(PhotoStoreException.Reason.DENIED);
        JsonNode denied = body(mvc.perform(upload("e.jpg", image("jpg", 8, 30, 30), year, null).with(bob()).with(csrf()))
                .andExpect(status().isConflict()).andReturn());
        assertEquals("Accès refusé dans SharePoint", denied.get("message").asText());
        store.failNext(PhotoStoreException.Reason.SIGNED_OUT);
        mvc.perform(get("/api/photos/" + id + "/thumb?size=s").with(bob())).andExpect(status().isUnauthorized());
        store.failNext(PhotoStoreException.Reason.UNAVAILABLE);
        mvc.perform(get("/api/photos/" + id + "/thumb?size=s").with(bob())).andExpect(status().isBadGateway());
        store.failNext(PhotoStoreException.Reason.DENIED);
        mvc.perform(delete("/api/photos/" + id).with(carol()).with(csrf())).andExpect(status().isConflict());
        assertEquals(1, list(alice(), "").get("total").asInt(), "la photo reste dans l'index quand SharePoint refuse la suppression");

        // Suppression : le bureau seulement, pas même le déposant ; une photo inconnue est introuvable
        mvc.perform(delete("/api/photos/" + id).with(bob()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/photos/" + id).with(alice()).with(csrf())).andExpect(status().isForbidden());
        assertEquals(1, store.items().size(), "le fichier du déposant est toujours là");
        JsonNode mine = list(alice(), "").get("items").get(0);
        assertTrue(mine.get("editable").asBoolean(), "le déposant modifie toujours sa fiche");
        assertFalse(mine.get("deletable").asBoolean());
        assertTrue(list(carol(), "").get("items").get(0).get("deletable").asBoolean());
        mvc.perform(delete("/api/photos/999999").with(carol()).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(get("/api/photos/999999/thumb").with(alice())).andExpect(status().isNotFound());
        mvc.perform(get("/api/photos/999999").with(alice())).andExpect(status().isNotFound());
        mvc.perform(delete("/api/photos/" + id).with(carol()).with(csrf())).andExpect(status().isNoContent());
        assertEquals(0, store.items().size());
        assertEquals(0, list(alice(), "").get("total").asInt());
    }

    @Test
    void depotAnnuleSiIndexEchoue() throws Exception {
        // L'écriture dans l'index échoue après le dépôt du fichier (identifiant SharePoint déjà indexé) : le fichier est retiré
        jdbc.update("INSERT INTO photos (item_id, name, season_year, album, content_type, uploaded_by_name, uploaded_at, taken_at, "
                + "size_bytes, content_hash) VALUES ('item1', 'ancienne.jpg', ?, 'Autre', 'image/jpeg', 'Quelqu''un', CURRENT_TIMESTAMP, "
                + "CURRENT_TIMESTAMP, 10, 'abc')", year);
        int status = mvc.perform(upload("b.jpg", image("jpg", 11, 30, 30), year, eventId).with(bob()).with(csrf())).andReturn()
                .getResponse().getStatus();
        assertTrue(status >= 400, "le dépôt est refusé (" + status + ")");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM photos", Integer.class));
        assertEquals(0, store.items().size(), "pas de fichier orphelin dans SharePoint");
        jdbc.update("DELETE FROM photos");

        // Saison terminée : le dépôt reste possible ; supprimer la saison ou l'activité ne supprime pas les photos
        jdbc.update("INSERT INTO seasons (start_year) VALUES (?)", year - 3);
        long old = jdbc.queryForObject("SELECT id FROM seasons WHERE start_year = ?", Long.class, year - 3);
        long oldEvent = event(old, "Marche d'antan");
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            ids.add(body(mvc.perform(upload("m" + i + ".jpg", image("jpg", 20 + i, 30, 30), year - 3, oldEvent).with(alice()).with(csrf()))
                    .andExpect(status().isOk()).andReturn()).get("photo").get("id").asLong());
        }
        mvc.perform(delete("/api/seasons/" + old).param("confirm", (year - 3) + "-" + (year - 2)).with(admin()).with(csrf())).andExpect(status().is2xxSuccessful());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM seasons WHERE id = ?", Integer.class, old));
        JsonNode kept = list(alice(), "?season=" + (year - 3));
        assertEquals(2, kept.get("total").asInt());
        assertEquals("Marche d'antan", kept.get("items").get(0).get("album").asText());
        assertTrue(kept.get("items").get(0).get("eventId").isNull());
        mvc.perform(get("/api/photos/" + ids.get(0) + "/thumb?size=s").with(bob())).andExpect(status().isOk());

        // Activité supprimée, saison toujours là : la fiche garde l'album tant qu'on ne choisit rien d'autre, et
        // « Autre (sans activité) » le quitte vraiment
        long gone = event(seasonId, "Éphémère");
        long orphan = body(mvc.perform(upload("o.jpg", image("jpg", 28, 30, 30), year, gone).with(alice()).with(csrf()))
                .andExpect(status().isOk()).andReturn()).get("photo").get("id").asLong();
        jdbc.update("DELETE FROM association_events WHERE id = ?", gone);
        JsonNode same = ok(put("/api/photos/" + orphan), alice(),
                json.writeValueAsString(java.util.Map.of("caption", "Légende", "seasonYear", year, "takenAt", "2021-05-01T10:00:00")));
        assertEquals("Éphémère", same.get("album").asText());
        JsonNode other = ok(put("/api/photos/" + orphan), alice(),
                json.writeValueAsString(java.util.Map.of("caption", "Légende", "seasonYear", year, "takenAt", "2021-05-01T10:00:00", "keepAlbum", false)));
        assertEquals("Autre", other.get("album").asText());

        // Deux membres déposent le même fichier au même instant : le dépôt d'Alice aboutit entre le contrôle de doublon de
        // Bob et l'écriture de sa ligne. Le dépôt de Bob se retire (fichier et ligne) et répond comme pour un doublon.
        byte[] twin = image("jpg", 31, 30, 30);
        String twinHash = PhotoService.sha256(new MockMultipartFile("file", twin));
        Runnable concurrent = () -> jdbc.update("INSERT INTO photos (item_id, name, season_year, album, content_type, uploaded_by, "
                + "uploaded_by_name, uploaded_at, taken_at, size_bytes, content_hash) VALUES (?, 'jumelle.jpg', ?, 'Autre', 'image/jpeg', "
                + "'alice', 'Alice A.', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ?, ?)",
                store.addExternal(List.of("Ailleurs"), "jumelle.jpg", twin, "Alice A."), year, twin.length, twinHash);
        int files = store.items().size();
        store.beforeNextPut(concurrent);
        JsonNode late = body(mvc.perform(upload("jumelle-bis.jpg", twin, year, null).with(bob()).with(csrf()))
                .andExpect(status().isOk()).andReturn());
        assertTrue(late.get("duplicate").asBoolean(), late.toString());
        assertEquals("jumelle.jpg", late.get("photo").get("name").asText(), "la photo rendue est celle qui est restée");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM photos WHERE content_hash = ?", Integer.class, twinHash));
        assertEquals(files + 1, store.items().size(), "un seul fichier pour ce contenu");
        assertTrue(store.items().stream().noneMatch(e -> e.name().startsWith("jumelle-bis")));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM member_activity WHERE username = 'bob' AND kind = 'PHOTO_UPLOAD'", Integer.class),
                "un doublon ne compte pas");
        // SharePoint refuse le retrait du second fichier : sa ligne reste aussi (jamais de ligne sans fichier)
        jdbc.update("DELETE FROM photos WHERE content_hash = ?", twinHash);
        store.beforeNextPut(() -> {
            concurrent.run();
            store.failNext(PhotoStoreException.Reason.DENIED);
        });
        late = body(mvc.perform(upload("jumelle-ter.jpg", twin, year, null).with(bob()).with(csrf())).andExpect(status().isOk()).andReturn());
        assertFalse(late.get("duplicate").asBoolean(), late.toString());
        assertEquals("jumelle-ter.jpg", late.get("photo").get("name").asText());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM photos WHERE content_hash = ?", Integer.class, twinHash));
        assertTrue(store.items().stream().anyMatch(e -> e.name().equals("jumelle-ter.jpg")));
    }

    private MvcResult send(MockHttpServletRequestBuilder request, RequestPostProcessor who, String content) throws Exception {
        return mvc.perform(request.with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(content)).andReturn();
    }

    private JsonNode ok(MockHttpServletRequestBuilder request, RequestPostProcessor who, String content) throws Exception {
        MvcResult result = send(request, who, content);
        assertEquals(200, result.getResponse().getStatus(), result.getResponse().getContentAsString());
        return body(result);
    }

    private int code(MockHttpServletRequestBuilder request, RequestPostProcessor who, String content) throws Exception {
        return send(request, who, content).getResponse().getStatus();
    }

    private String comment(String text) throws Exception {
        return json.writeValueAsString(java.util.Map.of("body", text));
    }

    private String reaction(String emoji) throws Exception {
        return json.writeValueAsString(java.util.Map.of("emoji", emoji));
    }

    @Test
    void commentairesReactionsEtFiche() throws Exception {
        // Alice a l'application Android : elle est prévenue de ce qui arrive à ses photos
        ok(post("/api/me/notifications/devices"), alice(), "{\"token\":\"appareil-d-alice-0123456789-abcdefghijklmnopqrstuvwxyz\"}");
        long id = body(mvc.perform(upload("a.jpg", image("jpg", 30, 30, 30), year, eventId).with(alice()).with(csrf()))
                .andExpect(status().isOk()).andReturn()).get("photo").get("id").asLong();
        String comments = "/api/photos/" + id + "/comments";
        String react = "/api/photos/" + id + "/reaction";

        // Commentaires : texte simple, 1 000 caractères au plus
        assertEquals(400, code(post(comments), bob(), comment("x".repeat(1001))));
        assertEquals(400, code(post(comments), bob(), comment("   ")));
        assertEquals(404, code(post("/api/photos/999999/comments"), bob(), comment("Bonjour")));
        JsonNode detail = ok(post(comments), bob(), comment("Belle photo <b>secrète</b> !"));
        assertEquals(1, detail.get("comments").size());
        JsonNode first = detail.get("comments").get(0);
        long commentId = first.get("id").asLong();
        assertEquals("Belle photo <b>secrète</b> !", first.get("body").asText());
        assertEquals("Bob B.", first.get("authorName").asText());
        assertTrue(first.get("deletable").asBoolean());
        assertEquals(1, detail.get("photo").get("comments").asInt());

        // Une seule notification par photo pour le déposant, sans le texte du commentaire
        String notifications = "SELECT COUNT(*) FROM user_notifications WHERE username = 'alice' AND kind = 'PHOTO_ACTIVITY'";
        assertEquals(1, jdbc.queryForObject(notifications, Integer.class));
        java.util.Map<String, Object> notification = jdbc.queryForMap("SELECT title, body, link FROM user_notifications WHERE username = 'alice'");
        assertFalse(notification.toString().contains("secrète"));
        assertEquals("ouvrir=photos&id=" + id, notification.get("link"));
        ok(post(comments), carol(), comment("Bravo"));
        assertEquals(1, jdbc.queryForObject(notifications, Integer.class));
        // Le déposant qui commente sa propre photo ne prévient personne
        ok(post(comments), alice(), comment("Merci"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM user_notifications", Integer.class));
        JsonNode seenByAlice = body(mvc.perform(get("/api/photos/" + id).with(alice())).andExpect(status().isOk()).andReturn());
        assertEquals(3, seenByAlice.get("comments").size());
        assertFalse(seenByAlice.get("comments").get(0).get("deletable").asBoolean(), "le déposant ne supprime pas le commentaire d'un autre");
        assertTrue(seenByAlice.get("comments").get(2).get("deletable").asBoolean());
        assertEquals(3, list(bob(), "").get("items").get(0).get("comments").asInt());

        // Réactions : une par membre et par photo, parmi la liste fixe
        assertEquals(400, code(put(react), bob(), reaction("🙂")));
        assertEquals(400, code(put(react), bob(), reaction("<script>")));
        JsonNode reacted = ok(put(react), bob(), reaction("👍"));
        assertEquals(1, reacted.get("photo").get("reactions").get("👍").asInt());
        assertEquals("👍", reacted.get("photo").get("myReaction").asText());
        reacted = ok(put(react), bob(), reaction("❤️"));
        assertNull(reacted.get("photo").get("reactions").get("👍"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM photo_reactions WHERE photo_id = ?", Integer.class, id));
        reacted = ok(put(react), carol(), reaction("❤️"));
        assertEquals(2, reacted.get("photo").get("reactions").get("❤️").asInt());
        assertEquals(2, reacted.get("reactions").size());
        assertEquals("Bob B.", reacted.get("reactions").get(0).get("name").asText());
        // Rechoisir la même réaction la retire
        reacted = ok(put(react), bob(), reaction("❤️"));
        assertEquals(1, reacted.get("photo").get("reactions").get("❤️").asInt());
        assertTrue(reacted.get("photo").get("myReaction").isNull());
        ok(put(react), bob(), reaction(""));
        assertEquals(1, jdbc.queryForObject(notifications, Integer.class), "les réactions mettent à jour la même notification");

        // Suppression d'un commentaire : son auteur ou le bureau
        mvc.perform(delete("/api/photos/comments/" + commentId).with(alice()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/photos/comments/999999").with(carol()).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(delete("/api/photos/comments/" + commentId).with(bob())).andExpect(status().isForbidden());
        JsonNode afterDelete = body(mvc.perform(delete("/api/photos/comments/" + commentId).with(carol()).with(csrf()))
                .andExpect(status().isOk()).andReturn());
        assertEquals(2, afterDelete.get("comments").size());

        // Fiche : légende, activité, date — par le déposant ou le bureau ; changer d'activité déplace le fichier
        String fiche = json.writeValueAsString(java.util.Map.of("caption", "Nouvelle légende", "seasonYear", year, "takenAt", "2021-05-01T10:00:00"));
        assertEquals(403, code(put("/api/photos/" + id), bob(), fiche));
        JsonNode updated = ok(put("/api/photos/" + id), alice(), fiche);
        assertEquals("Nouvelle légende", updated.get("caption").asText());
        assertEquals("Autre", updated.get("album").asText());
        assertTrue(updated.get("eventId").isNull());
        assertTrue(updated.get("takenAt").asText().startsWith("2021-05-01T10:00"));
        assertEquals(List.of(year + "-" + (year + 1), "Autre"), store.items().get(0).folders());
        JsonNode back = ok(put("/api/photos/" + id), carol(),
                json.writeValueAsString(java.util.Map.of("caption", "", "seasonYear", year, "eventId", eventId, "takenAt", "2021-05-01T10:00:00")));
        assertEquals(EVENT, back.get("album").asText());
        assertEquals("Fête 14_07 bal", store.items().get(0).folders().get(1));
        assertEquals(400, code(put("/api/photos/" + id), alice(),
                json.writeValueAsString(java.util.Map.of("caption", "x".repeat(201), "seasonYear", year, "takenAt", "2021-05-01T10:00:00"))));
        assertEquals(400, code(put("/api/photos/" + id), alice(),
                json.writeValueAsString(java.util.Map.of("caption", "", "seasonYear", year, "takenAt", "2099-05-01T10:00:00"))));
        assertEquals(400, code(put("/api/photos/" + id), alice(),
                json.writeValueAsString(java.util.Map.of("caption", "", "seasonYear", 1990, "takenAt", "2021-05-01T10:00:00"))));
        // SharePoint refuse le déplacement : la fiche ne change pas
        store.failNext(PhotoStoreException.Reason.DENIED);
        assertEquals(409, code(put("/api/photos/" + id), alice(), fiche));
        assertEquals(EVENT, list(alice(), "").get("items").get(0).get("album").asText());

        // Une photo du même nom existe déjà dans l'album de destination : le déplacement réussit, le fichier est renommé
        mvc.perform(upload("a.jpg", image("jpg", 31, 30, 30), year, null).with(bob()).with(csrf())).andExpect(status().isOk());
        JsonNode moved = ok(put("/api/photos/" + id), alice(),
                json.writeValueAsString(java.util.Map.of("caption", "", "seasonYear", year, "takenAt", "2021-05-01T10:00:00")));
        assertEquals("Autre", moved.get("album").asText());
        assertEquals("a 1.jpg", moved.get("name").asText());
        assertEquals("a 1.jpg", store.items().get(0).name());

        // « Vue comme une personne » : ni commentaire ni réaction
        MockHttpSession session = new MockHttpSession();
        var adminLogin = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        mvc.perform(get("/api/me").session(session).with(adminLogin)).andExpect(status().isOk());
        mvc.perform(post("/api/me/view-as").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"MEMBRE\",\"username\":\"alice\"}")).andExpect(status().isOk());
        mvc.perform(post(comments).session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(comment("Au nom d'Alice")))
                .andExpect(status().isForbidden());
        mvc.perform(put(react).session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(reaction("👍")))
                .andExpect(status().isForbidden());

        // La notification n'a plus lieu d'être quand la photo est supprimée ; commentaires et réactions partent avec elle
        mvc.perform(delete("/api/photos/" + id).with(carol()).with(csrf())).andExpect(status().isNoContent());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM photo_comments", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM photo_reactions", Integer.class));
        JsonNode feed = json.readTree(mvc.perform(get("/api/device/notifications")
                        .header("X-Org-Device", "appareil-d-alice-0123456789-abcdefghijklmnopqrstuvwxyz"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(0, feed.size(), feed.toString());
    }

    private MockMultipartHttpServletRequestBuilder replaceContent(long id, String name, byte[] bytes) {
        MockMultipartHttpServletRequestBuilder request = multipart(org.springframework.http.HttpMethod.PUT, "/api/photos/" + id + "/content");
        request.file(new MockMultipartFile("file", name, "application/octet-stream", bytes));
        return request;
    }

    @Test
    void retouche() throws Exception {
        byte[] original = image("jpg", 40, 60, 40);
        JsonNode photo = body(mvc.perform(upload("a.jpg", original, year, eventId).param("width", "60").param("height", "40")
                .with(alice()).with(csrf())).andExpect(status().isOk()).andReturn()).get("photo");
        long id = photo.get("id").asLong();
        String hash = jdbc.queryForObject("SELECT content_hash FROM photos WHERE id = ?", String.class, id);

        // Le déposant remplace le contenu (photo pivotée) : nouvelle révision, même fichier dans SharePoint
        byte[] rotated = image("jpg", 41, 40, 60);
        JsonNode edited = body(mvc.perform(replaceContent(id, "retouche.jpg", rotated).param("width", "40").param("height", "60")
                .with(alice()).with(csrf())).andExpect(status().isOk()).andReturn());
        assertEquals(2, edited.get("revision").asInt());
        assertEquals(40, edited.get("width").asInt());
        assertEquals(60, edited.get("height").asInt());
        assertEquals(rotated.length, edited.get("size").asLong());
        assertEquals("a.jpg", edited.get("name").asText(), "le fichier garde son nom");
        assertEquals(1, store.items().size());
        assertEquals(rotated.length, store.items().get(0).bytes().length);
        assertFalse(hash.equals(jdbc.queryForObject("SELECT content_hash FROM photos WHERE id = ?", String.class, id)));
        // L'ancien contenu n'est plus un doublon : il peut être redéposé
        assertFalse(body(mvc.perform(upload("a-bis.jpg", original, year, eventId).with(bob()).with(csrf()))
                .andExpect(status().isOk()).andReturn()).get("duplicate").asBoolean());

        // Un PNG retouché en JPEG : le type relayé suit le nouveau contenu
        long png = body(mvc.perform(upload("b.png", image("png", 42, 30, 30), year, null).with(alice()).with(csrf()))
                .andExpect(status().isOk()).andReturn()).get("photo").get("id").asLong();
        mvc.perform(replaceContent(png, "b.jpg", image("jpg", 43, 30, 30)).with(carol()).with(csrf())).andExpect(status().isOk());
        assertEquals("image/jpeg", mvc.perform(get("/api/photos/" + png + "/content").with(bob())).andReturn().getResponse().getContentType());
        assertEquals("b.jpg", jdbc.queryForObject("SELECT name FROM photos WHERE id = ?", String.class, png), "l'extension suit le contenu");
        assertEquals("b.jpg", store.items().get(2).name());

        // Refus : un autre membre, pas une image, trop gros, sans jeton, photo inconnue, refus de SharePoint
        mvc.perform(replaceContent(id, "x.jpg", image("jpg", 44, 30, 30)).with(bob()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(replaceContent(id, "x.jpg", "du texte".getBytes(StandardCharsets.UTF_8)).with(alice()).with(csrf()))
                .andExpect(status().isBadRequest());
        mvc.perform(replaceContent(id, "x.jpg", new byte[0]).with(alice()).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(replaceContent(id, "x.jpg", image("jpg", 44, 30, 30)).with(alice())).andExpect(status().isForbidden());
        mvc.perform(replaceContent(999999, "x.jpg", image("jpg", 44, 30, 30)).with(carol()).with(csrf())).andExpect(status().isNotFound());
        store.failNext(PhotoStoreException.Reason.DENIED);
        mvc.perform(replaceContent(id, "x.jpg", image("jpg", 44, 30, 30)).with(alice()).with(csrf())).andExpect(status().isConflict());
        assertEquals(2, list(alice(), "?uploader=alice").get("items").get(1).get("revision").asInt(), "rien ne change après un refus");
        assertEquals(rotated.length, store.items().get(0).bytes().length);
    }

    @Test
    void relectureSauvegardeLimitesEtMasquage() throws Exception {
        long kept = body(mvc.perform(upload("a.jpg", image("jpg", 50, 30, 30), year, eventId).with(alice()).with(csrf()))
                .andExpect(status().isOk()).andReturn()).get("photo").get("id").asLong();
        long lost = body(mvc.perform(upload("b.jpg", image("jpg", 51, 30, 30), year, eventId).with(alice()).with(csrf()))
                .andExpect(status().isOk()).andReturn()).get("photo").get("id").asLong();
        mvc.perform(post("/api/photos/" + kept + "/comments").with(bob()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(comment("À garder"))).andExpect(status().isOk());
        mvc.perform(put("/api/photos/" + kept + "/reaction").with(bob()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(reaction("👏"))).andExpect(status().isOk());

        // Dans SharePoint, hors de l'application : deux images glissées (une dans un dossier de saison et d'activité, une à
        // la racine), un document, et un fichier de la galerie supprimé
        jdbc.update("INSERT INTO seasons (start_year) VALUES (?)", year - 1);
        store.addExternal(List.of((year - 1) + "-" + year, "Marche"), "marche.jpg", image("jpg", 52, 30, 30), "Justine Masson");
        store.addExternal(List.of(), "vrac.png", image("png", 53, 30, 30), "Justine Masson");
        store.addExternal(List.of("1990-1991", "Vieux"), "ancien.webp", new byte[]{1, 2, 3}, null);
        store.removeExternal(store.items().get(1).id());

        // Relecture réservée au bureau : aperçu chiffré, puis application
        // Relecture réservée aux administrateurs, aperçu compris
        mvc.perform(get("/api/photos/rescan").with(alice())).andExpect(status().isForbidden());
        mvc.perform(post("/api/photos/rescan").with(alice()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get("/api/photos/rescan").with(carol())).andExpect(status().isForbidden());
        mvc.perform(post("/api/photos/rescan").with(carol()).with(csrf())).andExpect(status().isForbidden());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM photos", Integer.class), "rien n'a changé après les refus");
        JsonNode preview = body(mvc.perform(get("/api/photos/rescan").with(admin())).andExpect(status().isOk()).andReturn());
        assertEquals(3, preview.get("toAdd").asInt());
        assertEquals(1, preview.get("toRemove").asInt());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM photos", Integer.class), "l'aperçu ne change rien");
        JsonNode done = body(mvc.perform(post("/api/photos/rescan").with(admin()).with(csrf())).andExpect(status().isOk()).andReturn());
        assertEquals(3, done.get("added").asInt());
        assertEquals(1, done.get("removed").asInt());
        mvc.perform(get("/api/photos/" + lost).with(alice())).andExpect(status().isNotFound());
        JsonNode marche = list(alice(), "?season=" + (year - 1)).get("items").get(0);
        assertEquals("Marche", marche.get("album").asText());
        assertEquals("marche.jpg", marche.get("name").asText());
        assertEquals("Justine Masson", marche.get("uploadedByName").asText());
        assertTrue(marche.get("uploadedBy").isNull());
        assertFalse(marche.get("editable").asBoolean(), "une photo relue ne se modifie que par le bureau");
        assertTrue(list(carol(), "?season=" + (year - 1)).get("items").get(0).get("editable").asBoolean());
        // À la racine du dossier des photos : saison de la date du fichier, album « Autre »
        LocalDateTime today = LocalDateTime.now(PhotoService.PARIS);
        int currentSeason = today.getMonthValue() >= 8 ? today.getYear() : today.getYear() - 1;
        assertEquals(1, list(alice(), "?season=" + currentSeason + "&album=Autre").get("total").asInt());
        // Saison lue dans le nom du dossier, même si elle n'existe pas dans le planning ; date placée dans cette saison
        JsonNode vieux = list(alice(), "?season=1990").get("items").get(0);
        assertEquals("Vieux", vieux.get("album").asText());
        assertEquals("1991-01-01T00:00:00", vieux.get("takenAt").asText());
        // Une seconde relecture ne trouve plus rien
        JsonNode again = body(mvc.perform(post("/api/photos/rescan").with(admin()).with(csrf())).andExpect(status().isOk()).andReturn());
        assertEquals(0, again.get("added").asInt() + again.get("removed").asInt());
        // SharePoint refuse la lecture du dossier : rien n'est retiré de l'index
        store.failNext(PhotoStoreException.Reason.DENIED);
        mvc.perform(post("/api/photos/rescan").with(admin()).with(csrf())).andExpect(status().isConflict());
        assertEquals(4, jdbc.queryForObject("SELECT COUNT(*) FROM photos", Integer.class));

        // Sauvegarde : l'index, les commentaires et les réactions y sont, et reviennent à l'import
        JsonNode backup = json.readTree(mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(4, backup.get("tables").get("photos").size());
        assertEquals(1, backup.get("tables").get("photo_comments").size());
        assertEquals(1, backup.get("tables").get("photo_reactions").size());
        jdbc.update("DELETE FROM photos");
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(backup))).andExpect(status().isOk());
        JsonNode restored = body(mvc.perform(get("/api/photos/" + kept).with(alice())).andExpect(status().isOk()).andReturn());
        assertEquals("À garder", restored.get("comments").get(0).get("body").asText());
        assertEquals(1, restored.get("photo").get("reactions").get("👏").asInt());
        // Les identifiants repartent après le plus grand : un nouveau dépôt ne heurte pas une photo importée
        mvc.perform(upload("c.jpg", image("jpg", 54, 30, 30), year, null).with(carol()).with(csrf())).andExpect(status().isOk());
        mvc.perform(post("/api/photos/" + kept + "/comments").with(carol()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(comment("Après import"))).andExpect(status().isOk());
        // Sauvegarde antérieure à la galerie (sans les tables des photos) : l'index actuel est conservé, pas vidé
        int photosBefore = jdbc.queryForObject("SELECT COUNT(*) FROM photos", Integer.class);
        com.fasterxml.jackson.databind.node.ObjectNode older = backup.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) older.get("tables"))
                .remove(List.of("photos", "photo_comments", "photo_reactions", "photo_favorites"));
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(older))).andExpect(status().isOk());
        assertEquals(photosBefore, jdbc.queryForObject("SELECT COUNT(*) FROM photos", Integer.class));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM photo_comments WHERE photo_id = ?", Integer.class, kept));
        // … et chaque photo reste rattachée à son activité (les activités sont supprimées puis réinsérées par l'import)
        assertEquals(eventId, jdbc.queryForObject("SELECT event_id FROM photos WHERE id = ?", Long.class, kept));

        // Limites des simples membres : 200 dépôts par 24 heures, 60 commentaires par heure ; le bureau n'est pas limité
        jdbc.update("INSERT INTO member_activity (username, kind, amount, created_at) VALUES ('bob', 'PHOTO_UPLOAD', 199, CURRENT_TIMESTAMP)");
        mvc.perform(upload("d.jpg", image("jpg", 55, 30, 30), year, null).with(bob()).with(csrf())).andExpect(status().isOk());
        JsonNode refused = body(mvc.perform(upload("e.jpg", image("jpg", 56, 30, 30), year, null).with(bob()).with(csrf()))
                .andExpect(status().isBadRequest()).andReturn());
        assertTrue(refused.get("message").asText().contains("200"), refused.toString());
        // Un doublon ne compte pas et n'est pas refusé
        assertTrue(body(mvc.perform(upload("d-bis.jpg", image("jpg", 55, 30, 30), year, null).with(bob()).with(csrf()))
                .andExpect(status().isOk()).andReturn()).get("duplicate").asBoolean());
        jdbc.update("INSERT INTO member_activity (username, kind, amount, created_at) VALUES ('bob', 'PHOTO_COMMENT', 58, CURRENT_TIMESTAMP)"); // + « À garder »
        String comments = "/api/photos/" + kept + "/comments";
        mvc.perform(post(comments).with(bob()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(comment("60e")))
                .andExpect(status().isOk());
        mvc.perform(post(comments).with(bob()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(comment("61e")))
                .andExpect(status().isBadRequest());
        mvc.perform(post(comments).with(carol()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(comment("Bureau")))
                .andExpect(status().isOk());
        // Réactions (chacune prévient le déposant) : 120 par heure ; en retirer une reste toujours possible
        jdbc.update("INSERT INTO member_activity (username, kind, amount, created_at) VALUES ('bob', 'PHOTO_REACTION', 120, CURRENT_TIMESTAMP)");
        String react = "/api/photos/" + kept + "/reaction";
        mvc.perform(put(react).with(bob()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(reaction("👏")))
                .andExpect(status().isOk());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM photo_reactions WHERE photo_id = ? AND username = 'bob'", Integer.class, kept));
        mvc.perform(put(react).with(bob()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(reaction("👏")))
                .andExpect(status().isBadRequest());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM member_activity WHERE username = 'bob' AND kind = 'ALERT:PHOTOS'",
                Integer.class), "une alerte aux administrateurs, pas une par refus");
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM member_activity WHERE username = 'carol' AND kind LIKE 'PHOTO%'",
                Integer.class), "dépôts et commentaires du bureau ne sont pas comptés");

        // Rubrique masquée sur ordinateur et smartphone : plus d'écriture (sauf administrateurs), la lecture reste possible
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"hiddenNav\":[\"comms:photos\"],\"hiddenNavMobile\":[\"comms:photos\"]}")).andExpect(status().isOk());
        mvc.perform(upload("f.jpg", image("jpg", 57, 30, 30), year, null).with(alice()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(comments).with(alice()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(comment("Masquée")))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/photos/" + kept).with(carol()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get("/api/photos").with(alice())).andExpect(status().isOk());
        mvc.perform(get("/api/photos/" + kept + "/thumb?size=s").with(alice())).andExpect(status().isOk());
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"hiddenNav\":[\"comms:photos\"],\"hiddenNavMobile\":[]}")).andExpect(status().isOk());
        mvc.perform(upload("f.jpg", image("jpg", 57, 30, 30), year, null).with(alice()).with(csrf())).andExpect(status().isOk());
        // Masquée de nouveau sur les deux appareils, avec une autre sous-rubrique : l'envoi est refusé
        JsonNode masked = body(mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"hiddenNav\":[\"comms:photos\",\"resources:stocks\"],\"hiddenNavMobile\":[\"comms:photos\"]}"))
                .andExpect(status().isOk()).andReturn());
        assertEquals("[\"comms:photos\",\"resources:stocks\"]", masked.get("hiddenNav").toString());
        assertEquals("[\"comms:photos\"]", masked.get("hiddenNavMobile").toString());
        mvc.perform(upload("g.jpg", image("jpg", 58, 30, 30), year, null).with(alice()).with(csrf())).andExpect(status().isForbidden());
        // Réaffichée sur smartphone seulement : l'ordinateur garde son réglage
        JsonNode shown = body(mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"navMask\":{\"device\":\"mobile\",\"key\":\"comms:photos\",\"hidden\":false}}")).andExpect(status().isOk()).andReturn());
        assertEquals("[]", shown.get("hiddenNavMobile").toString());
        assertEquals("[\"comms:photos\",\"resources:stocks\"]", shown.get("hiddenNav").toString());
        mvc.perform(upload("g.jpg", image("jpg", 58, 30, 30), year, null).with(alice()).with(csrf())).andExpect(status().isOk());
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"hiddenNav\":[],\"hiddenNavMobile\":[]}")).andExpect(status().isOk());

        // SharePoint ne montre plus aucun fichier (dossier invisible pour ce compte) : la relecture ne vide pas la galerie
        store.items().forEach(e -> store.removeExternal(e.id()));
        assertEquals(0, body(mvc.perform(get("/api/photos/rescan").with(admin())).andExpect(status().isOk()).andReturn()).get("toRemove").asInt());
    }

    @Test
    void classementParDossiersAnneesFavorisSouvenirsEtZip() throws Exception {
        // Classement d'après les noms de dossiers, où que soit l'année
        assertEquals(new PhotoService.Classified(2024, null, "Fête des fleurs"), PhotoService.classify(List.of("2024", "Fête des fleurs")));
        assertEquals(new PhotoService.Classified(2023, null, "Loto"), PhotoService.classify(List.of("Loto", "2023")));
        assertEquals(new PhotoService.Classified(2019, null, "Fête des fleurs"), PhotoService.classify(List.of("Fête des fleurs 2019", "Jour 1")));
        assertEquals(new PhotoService.Classified(2022, null, "Marche"), PhotoService.classify(List.of("2022 - Marche")));
        assertEquals(new PhotoService.Classified(null, 2024, "AG"), PhotoService.classify(List.of("2024-2025", "AG")));
        assertEquals(new PhotoService.Classified(null, 2024, "AG"), PhotoService.classify(List.of("AG 2024-25")));
        assertEquals(new PhotoService.Classified(null, null, "Divers"), PhotoService.classify(List.of("Divers")));
        assertEquals(new PhotoService.Classified(null, null, null), PhotoService.classify(List.of()));
        assertEquals(new PhotoService.Classified(null, null, "Salle 12345"), PhotoService.classify(List.of("Salle 12345")), "un nombre plus long n'est pas une année");
        assertEquals(new PhotoService.Classified(null, null, "Trail 3012"), PhotoService.classify(List.of("Trail 3012")), "ni une année impossible");

        // Relecture : l'activité du planning est reconnue par son nom, l'année par le dossier
        jdbc.update("UPDATE association_events SET datej = ? WHERE id = ?", java.sql.Date.valueOf(java.time.LocalDate.of(year, 12, 14)), eventId);
        jdbc.update("UPDATE association_events SET name = 'Fête des fleurs' WHERE id = ?", eventId);
        store.addExternal(List.of(String.valueOf(year), "fête des FLEURS"), "f1.jpg", image("jpg", 60, 40, 30), "Justine Masson");
        store.addExternal(List.of("Loto 2019"), "l1.jpg", image("jpg", 61, 40, 30), "Justine Masson");
        store.addExternal(List.of("Souvenirs", "2015", "Kermesse"), "k1.jpg", image("jpg", 62, 40, 30), "Justine Masson");
        JsonNode preview = body(mvc.perform(get("/api/photos/rescan").with(admin())).andExpect(status().isOk()).andReturn());
        assertEquals(3, preview.get("toAdd").asInt());
        mvc.perform(post("/api/photos/rescan").with(admin()).with(csrf())).andExpect(status().isOk());
        JsonNode fete = list(alice(), "?album=Fête des fleurs").get("items").get(0);
        assertEquals("Fête des fleurs", fete.get("album").asText(), "nom de l'activité du planning");
        assertEquals(eventId, fete.get("eventId").asLong());
        assertEquals(year, fete.get("seasonYear").asInt());
        JsonNode loto = list(alice(), "?album=Loto").get("items").get(0);
        assertEquals("Loto", loto.get("album").asText());
        assertTrue(loto.get("eventId").isNull());
        assertEquals("2019-01-01T00:00:00", loto.get("takenAt").asText(), "année du dossier, date du fichier inconnue dans cette année");
        assertEquals(2018, loto.get("seasonYear").asInt());
        assertEquals("Souvenirs", list(alice(), "?season=2014").get("items").get(0).get("album").asText(), "premier dossier nommé");

        // Photos déjà relues avec l'ancien classement (saison la plus récente, « Autre ») : reclassées à la relecture suivante
        jdbc.update("UPDATE photos SET season_year = ?, album = 'Autre', event_id = NULL, taken_at = CURRENT_TIMESTAMP WHERE name = 'l1.jpg'", year);
        JsonNode second = body(mvc.perform(get("/api/photos/rescan").with(admin())).andExpect(status().isOk()).andReturn());
        assertEquals(0, second.get("toAdd").asInt());
        assertEquals(1, second.get("toUpdate").asInt());
        JsonNode applied = body(mvc.perform(post("/api/photos/rescan").with(admin()).with(csrf())).andExpect(status().isOk()).andReturn());
        assertEquals(1, applied.get("updated").asInt());
        assertEquals("2019-01-01T00:00:00", list(alice(), "?album=Loto").get("items").get(0).get("takenAt").asText());
        assertEquals(0, body(mvc.perform(get("/api/photos/rescan").with(admin())).andExpect(status().isOk()).andReturn()).get("toUpdate").asInt());

        // Années et mois présents, pour les filtres et le défilement par date
        // Un mois de 2020 à six mois d'aujourd'hui : jamais dans la fenêtre des souvenirs, quel que soit le jour du test
        String month2020 = String.format("2020-%02d", (LocalDateTime.now(PhotoService.PARIS).getMonthValue() + 5) % 12 + 1);
        long recent = body(mvc.perform(upload("r.jpg", image("jpg", 63, 40, 30), year, null).param("takenAt", month2020 + "-10T10:00:00")
                .with(alice()).with(csrf())).andExpect(status().isOk()).andReturn()).get("photo").get("id").asLong();
        JsonNode facets = body(mvc.perform(get("/api/photos/facets").with(alice())).andExpect(status().isOk()).andReturn());
        assertFalse(facets.has("years"), "le filtre par année civile n'existe plus : saisons seulement");
        JsonNode months = body(mvc.perform(get("/api/photos/months").with(alice())).andExpect(status().isOk()).andReturn());
        assertEquals(4, months.size());
        assertEquals(month2020, months.get(1).get("month").asText());
        assertEquals(1, months.get(1).get("count").asInt());
        assertEquals(1, body(mvc.perform(get("/api/photos/months?album=Loto").with(alice())).andExpect(status().isOk()).andReturn()).size());
        // « Aller à » un mois : le fil commence à ce mois, vers le passé
        JsonNode from = list(alice(), "?until=" + month2020);
        assertEquals(3, from.get("total").asInt());
        assertEquals("r.jpg", from.get("items").get(0).get("name").asText());
        mvc.perform(get("/api/photos?until=mars").with(alice())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/photos").param("until", "+300000-01").with(alice())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/photos").param("until", "+999999999-12").with(alice())).andExpect(status().isBadRequest());

        // Favoris : propres à chacun
        String favorite = "/api/photos/" + recent + "/favorite";
        assertTrue(ok(put(favorite), bob(), "{\"favorite\":true}").get("favorite").asBoolean());
        ok(put(favorite), bob(), "{\"favorite\":true}");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM photo_favorites", Integer.class));
        assertEquals(1, list(bob(), "?favorite=true").get("total").asInt());
        assertEquals(0, list(alice(), "?favorite=true").get("total").asInt());
        assertFalse(list(alice(), "?until=" + month2020).get("items").get(0).get("favorite").asBoolean());
        assertTrue(list(bob(), "?until=" + month2020).get("items").get(0).get("favorite").asBoolean());
        assertEquals(404, code(put("/api/photos/999999/favorite"), bob(), "{\"favorite\":true}"));
        mvc.perform(put(favorite).with(bob()).contentType(MediaType.APPLICATION_JSON).content("{\"favorite\":true}")).andExpect(status().isForbidden());
        assertFalse(ok(put(favorite), bob(), "{\"favorite\":false}").get("favorite").asBoolean());
        ok(put(favorite), bob(), "{\"favorite\":true}");
        // « Vue comme » : les favoris d'une personne ne sont pas montrés à l'administrateur
        MockHttpSession session = new MockHttpSession();
        var adminLogin = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        mvc.perform(get("/api/me").session(session).with(adminLogin)).andExpect(status().isOk());
        mvc.perform(post("/api/me/view-as").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"profile\":\"MEMBRE\",\"username\":\"bob\"}")).andExpect(status().isOk());
        assertEquals(0, body(mvc.perform(get("/api/photos?favorite=true").session(session)).andExpect(status().isOk()).andReturn()).get("total").asInt());

        // Souvenirs : photos prises ces jours-ci, les années précédentes
        LocalDateTime twoYearsAgo = LocalDateTime.now(PhotoService.PARIS).minusYears(2).minusDays(1).withNano(0);
        mvc.perform(upload("s.jpg", image("jpg", 64, 40, 30), year, null).param("takenAt", twoYearsAgo.toString())
                .with(alice()).with(csrf())).andExpect(status().isOk());
        mvc.perform(upload("t.jpg", image("jpg", 65, 40, 30), year, null).param("takenAt", twoYearsAgo.minusDays(20).toString())
                .with(alice()).with(csrf())).andExpect(status().isOk());
        JsonNode memories = body(mvc.perform(get("/api/photos/memories").with(bob())).andExpect(status().isOk()).andReturn());
        assertEquals(1, memories.size(), memories.toString());
        assertEquals(2, memories.get(0).get("yearsAgo").asInt());
        assertEquals(1, memories.get(0).get("photos").size());
        assertEquals("s.jpg", memories.get(0).get("photos").get(0).get("name").asText());

        // Téléchargement de plusieurs photos : une archive zip des originaux
        long other = list(alice(), "?album=Loto").get("items").get(0).get("id").asLong();
        MvcResult zip = mvc.perform(get("/api/photos/zip?ids=" + recent + "," + other + "," + recent).with(bob())).andExpect(status().isOk()).andReturn();
        assertEquals("application/zip", zip.getResponse().getContentType());
        assertTrue(zip.getResponse().getHeader("Content-Disposition").startsWith("attachment"));
        List<String> names = new ArrayList<>();
        try (java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(new ByteArrayInputStream(zip.getResponse().getContentAsByteArray()))) {
            for (java.util.zip.ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                names.add(e.getName() + ":" + in.readAllBytes().length);
            }
        }
        assertEquals(2, names.size(), names.toString());
        assertTrue(names.get(0).startsWith("r.jpg:") && !names.get(0).endsWith(":0"), names.toString());
        mvc.perform(get("/api/photos/zip?ids=").with(bob())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/photos/zip?ids=999999").with(bob())).andExpect(status().isNotFound());
        mvc.perform(get("/api/photos/zip?ids=1;DROP").with(bob())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/photos/zip?ids=" + "1,".repeat(101) + "1").with(bob())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/photos/zip?ids=" + recent)).andExpect(status().isUnauthorized());
        // Un fichier illisible dans SharePoint n'empêche pas l'archive : il est signalé dedans
        store.failNext(PhotoStoreException.Reason.DENIED);
        MvcResult partial = mvc.perform(get("/api/photos/zip?ids=" + recent + "," + other).with(bob())).andExpect(status().isOk()).andReturn();
        List<String> partialNames = new ArrayList<>();
        try (java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(new ByteArrayInputStream(partial.getResponse().getContentAsByteArray()))) {
            for (java.util.zip.ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                partialNames.add(e.getName());
            }
        }
        assertTrue(partialNames.contains("Photos non incluses.txt") && partialNames.contains("l1.jpg"), partialNames.toString());

        // Dossier des photos : réglage des administrateurs ; les nouvelles photos y vont, les anciennes restent visibles
        assertEquals("Photos", body(mvc.perform(get("/api/settings").with(alice())).andExpect(status().isOk()).andReturn()).get("photosFolder").asText());
        mvc.perform(put("/api/settings").with(carol()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"photosFolder\":\"Images\"}")).andExpect(status().isForbidden());
        for (String bad : List.of("../Compta", "/Photos", "a\\\\b", "a/../b", "x".repeat(201), "a/b/c/d/e")) {
            mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(java.util.Map.of("photosFolder", bad)))).andExpect(status().isBadRequest());
        }
        JsonNode saved = body(mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"photosFolder\":\" Médias/Photos association/ \"}")).andExpect(status().isOk()).andReturn());
        assertEquals("Médias/Photos association", saved.get("photosFolder").asText());
        // Présentation de la galerie et taille des miniatures sur smartphone : choisies par les administrateurs
        JsonNode defaults = body(mvc.perform(get("/api/settings").with(alice())).andExpect(status().isOk()).andReturn());
        assertEquals("immich", defaults.get("photoLayout").asText());
        assertEquals("large", defaults.get("photoThumbsMobile").asText());
        mvc.perform(put("/api/settings").with(carol()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"photoLayout\":\"google\"}")).andExpect(status().isForbidden());
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"photoLayout\":\"mosaic\"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"photoThumbsMobile\":\"huge\"}")).andExpect(status().isBadRequest());
        JsonNode chosen = body(mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"photoLayout\":\"google\",\"photoThumbsMobile\":\"xlarge\"}")).andExpect(status().isOk()).andReturn());
        assertEquals("google", chosen.get("photoLayout").asText());
        assertEquals("xlarge", chosen.get("photoThumbsMobile").asText());
        assertEquals("Médias/Photos association", chosen.get("photosFolder").asText(), "les autres réglages ne bougent pas");

        // Vide : retour au dossier par défaut
        assertEquals("Photos", body(mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"photosFolder\":\"\"}")).andExpect(status().isOk()).andReturn()).get("photosFolder").asText());
    }

    /** Faux fichier vidéo : boîte « ftyp » d'un MP4 / MOV, ou en-tête EBML d'un WebM, puis des octets reconnaissables. */
    static byte[] video(String brand, int length) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (i * 7 + brand.hashCode());
        }
        byte[] head = brand.equals("webm") ? new byte[]{0x1A, 0x45, (byte) 0xDF, (byte) 0xA3}
                : ("\0\0\0\u0018ftyp" + brand).getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(head, 0, bytes, 0, head.length);
        return bytes;
    }

    @Test
    void videos() throws Exception {
        byte[] mp4 = video("mp42", 2000);
        JsonNode up = body(mvc.perform(upload("Bal du 14.mp4", mp4, year, eventId).with(alice()).with(csrf())
                .param("width", "1920").param("height", "1080")).andExpect(status().isOk()).andReturn()).get("photo");
        long id = up.get("id").asLong();
        assertEquals("VIDEO", up.get("kind").asText());
        assertEquals("Bal du 14.mp4", up.get("name").asText());
        assertEquals(100L * 1024 * 1024, body(mvc.perform(get("/api/photos/config").with(alice())).andReturn()).get("maxVideoBytes").asLong());

        // Lecture entière, puis par morceaux (avance rapide du lecteur)
        MvcResult whole = mvc.perform(get("/api/photos/" + id + "/content").with(bob())).andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "video/mp4")).andExpect(header().string("Accept-Ranges", "bytes")).andReturn();
        assertArrayEquals(mp4, whole.getResponse().getContentAsByteArray());
        MvcResult part = mvc.perform(get("/api/photos/" + id + "/content").header("Range", "bytes=10-19").with(bob()))
                .andExpect(status().isPartialContent()).andExpect(header().string("Content-Range", "bytes 10-19/2000"))
                .andExpect(header().string("Content-Length", "10")).andReturn();
        assertArrayEquals(java.util.Arrays.copyOfRange(mp4, 10, 20), part.getResponse().getContentAsByteArray());
        MvcResult end = mvc.perform(get("/api/photos/" + id + "/content").header("Range", "bytes=1990-").with(bob()))
                .andExpect(status().isPartialContent()).andExpect(header().string("Content-Range", "bytes 1990-1999/2000")).andReturn();
        assertArrayEquals(java.util.Arrays.copyOfRange(mp4, 1990, 2000), end.getResponse().getContentAsByteArray());
        MvcResult suffix = mvc.perform(get("/api/photos/" + id + "/content").header("Range", "bytes=-5").with(bob()))
                .andExpect(status().isPartialContent()).andExpect(header().string("Content-Range", "bytes 1995-1999/2000")).andReturn();
        assertArrayEquals(java.util.Arrays.copyOfRange(mp4, 1995, 2000), suffix.getResponse().getContentAsByteArray());
        mvc.perform(get("/api/photos/" + id + "/content").header("Range", "bytes=0-99999").with(bob()))
                .andExpect(status().isPartialContent()).andExpect(header().string("Content-Range", "bytes 0-1999/2000"));
        mvc.perform(get("/api/photos/" + id + "/content").header("Range", "bytes=5000-").with(bob()))
                .andExpect(status().isRequestedRangeNotSatisfiable()).andExpect(header().string("Content-Range", "bytes */2000"));
        // Plage illisible ou multiple : le fichier entier, comme sans plage
        mvc.perform(get("/api/photos/" + id + "/content").header("Range", "bytes=0-1,5-6").with(bob())).andExpect(status().isOk());

        // Autres formats ; une image HEIC (même boîte « ftyp ») et un fichier audio ne sont pas des vidéos
        assertEquals("VIDEO", body(mvc.perform(upload("clip.MOV", video("qt  ", 500), year, null).with(alice()).with(csrf()))
                .andExpect(status().isOk()).andReturn()).get("photo").get("kind").asText());
        JsonNode webm = body(mvc.perform(upload("clip", video("webm", 600), year, null).with(alice()).with(csrf()))
                .andExpect(status().isOk()).andReturn()).get("photo");
        assertEquals("clip.webm", webm.get("name").asText());
        mvc.perform(upload("photo.heic", video("heic", 500), year, null).with(alice()).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(upload("son.m4a", video("M4A ", 500), year, null).with(alice()).with(csrf())).andExpect(status().isBadRequest());
        // Une vidéo n'est ni un collage, ni retouchable ; une photo ne se remplace pas par une vidéo
        mvc.perform(upload("c.mp4", video("isom", 700), year, null).param("kind", "COLLAGE").with(alice()).with(csrf()))
                .andExpect(status().isBadRequest());
        mvc.perform(replaceContent(id, "x.jpg", image("jpg", 3, 40, 30)).with(alice()).with(csrf())).andExpect(status().isBadRequest());
        long photo = body(mvc.perform(upload("p.jpg", image("jpg", 4, 40, 30), year, null).with(alice()).with(csrf()))
                .andExpect(status().isOk()).andReturn()).get("photo").get("id").asLong();
        mvc.perform(replaceContent(photo, "x.mp4", video("mp42", 300)).with(alice()).with(csrf())).andExpect(status().isBadRequest());
        assertArrayEquals(mp4, mvc.perform(get("/api/photos/" + id + "/content").with(bob())).andReturn().getResponse().getContentAsByteArray());

        // Filtre « Vidéos » ; les souvenirs et la relecture
        assertEquals(3, list(alice(), "?kind=VIDEO").get("total").asInt());
        store.addExternal(List.of("2021", "Kermesse"), "film.mp4", video("mp42", 100), "Dépôt direct");
        mvc.perform(post("/api/photos/rescan").with(admin()).with(csrf())).andExpect(status().isOk());
        JsonNode found = list(alice(), "?album=Kermesse").get("items").get(0);
        assertEquals("VIDEO", found.get("kind").asText());
        mvc.perform(get("/api/photos/" + found.get("id").asLong() + "/content").header("Range", "bytes=0-9").with(bob()))
                .andExpect(status().isPartialContent()).andExpect(header().string("Content-Type", "video/mp4"));

        // Fichier remplacé directement dans SharePoint : la relecture reprend sa taille (elle borne les plages d'octets)
        // et change la révision (les adresses mises en cache par les navigateurs ne servent plus l'ancien fichier)
        int revisionBefore = found.get("revision").asInt();
        String filmItem = store.items().stream().filter(e -> e.name().equals("film.mp4")).findFirst().orElseThrow().id();
        byte[] longer = video("mp42", 150);
        store.replace(filmItem, "video/mp4", new ByteArrayInputStream(longer), longer.length);
        assertEquals(1, body(mvc.perform(get("/api/photos/rescan").with(admin())).andExpect(status().isOk()).andReturn()).get("toUpdate").asInt());
        assertEquals(1, body(mvc.perform(post("/api/photos/rescan").with(admin()).with(csrf())).andExpect(status().isOk()).andReturn())
                .get("updated").asInt());
        MvcResult tail = mvc.perform(get("/api/photos/" + found.get("id").asLong() + "/content").header("Range", "bytes=140-").with(bob()))
                .andExpect(status().isPartialContent()).andExpect(header().string("Content-Range", "bytes 140-149/150")).andReturn();
        assertArrayEquals(java.util.Arrays.copyOfRange(longer, 140, 150), tail.getResponse().getContentAsByteArray());
        assertEquals(0, body(mvc.perform(get("/api/photos/rescan").with(admin())).andExpect(status().isOk()).andReturn()).get("toUpdate").asInt());
        assertEquals(revisionBefore + 1, list(alice(), "?album=Kermesse").get("items").get(0).get("revision").asInt());

        // Activité dont le nom contient une année et une parenthèse : reconnue par le nom exact de son dossier (celui que
        // l'application crée), l'année de ce nom n'étant pas celle des photos
        long bal = event(seasonId, "Bal 2019 (salle)");
        store.addExternal(List.of(year + "-" + (year + 1), "Bal 2019 (salle)"), "bal.jpg", image("jpg", 70, 40, 30), "Justine Masson");
        mvc.perform(post("/api/photos/rescan").with(admin()).with(csrf())).andExpect(status().isOk());
        JsonNode balPhoto = list(alice(), "?album=Bal 2019 (salle)").get("items").get(0);
        assertEquals(bal, balPhoto.get("eventId").asLong());
        assertEquals(year, balPhoto.get("seasonYear").asInt());
        assertFalse(balPhoto.get("takenAt").asText().startsWith("2019"), balPhoto.get("takenAt").asText());

        // Fichiers absents de la relecture : la vérification avance d'un lot à chaque tour, tous finissent vérifiés
        java.util.Set<Integer> checked = new java.util.HashSet<>();
        for (long turn = 40; turn < 43; turn++) {
            int start = PhotoService.removalStart(700, turn);
            for (int i = 0; i < 300; i++) {
                checked.add((start + i) % 700);
            }
        }
        assertEquals(700, checked.size());
        assertEquals(0, PhotoService.removalStart(120, 41), "peu de fichiers absents : tous vérifiés à chaque relecture");
    }
}
