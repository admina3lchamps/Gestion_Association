package asso.gestion.config;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import asso.gestion.mail.MailLayout;
import asso.gestion.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Identité de l'association réglée par les administrateurs (Administration › Identité, {@code /api/settings/organization}),
 * sur une installation dont la configuration ne donne que l'année de création (nom et sigle par défaut) : textes et logo au-dessus de la configuration, droits,
 * échappement, pages et images servies au fil des changements, Historique, sauvegarde.
 */
@SpringBootTest(properties = "asso.org.since=1986")
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class OrganizationIdentityTests {

    private static final String ROUTE = "/api/settings/organization";
    private static final String LOGO_ROUTE = ROUTE + "/logo";
    private static final String DEFAULT = "{\"name\":\"Mon association\",\"shortName\":\"Asso\",\"appName\":\"Asso\",\"since\":1986,"
            + "\"mailSender\":\"contact@association.example\",\"tenantDomain\":\"association.example\","
            + "\"welcome\":\"Mon association. Bienvenue !\",\"logoVersion\":0}";
    /** Fichiers statiques au nom ou au logo de l'association : servis tels quels tant que l'identité est celle d'origine. */
    private static final List<String> FILES = List.of("index.html", "manifest.webmanifest", "offline.html", "sw.js", "logo.png",
            "favicon.png", "icons/icon-192.png", "icons/icon-512.png", "icons/icon-maskable-192.png",
            "icons/icon-maskable-512.png", "icons/apple-touch-icon.png");

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private Organization organization;

    /** Copie d'un fichier gardée par un navigateur, avec les en-têtes qui lui servent à demander s'il a changé. */
    private record Kept(String lastModified, String etag, byte[] content) {}

    /** Ce qu'un navigateur a gardé de chaque fichier lu ({@link #browse}). */
    private final Map<String, Kept> kept = new HashMap<>();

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

    @Test
    void adminsChooseNamesYearAndWelcomeAboveTheConfiguration() throws Exception {
        assertEquals(DEFAULT, organization().toString(), "sans réglage : l'identité par défaut");
        JsonNode form = body(mvc.perform(get(ROUTE).with(admin())).andExpect(status().isOk()));
        assertEquals("{\"name\":\"\",\"shortName\":\"\",\"appName\":\"\",\"since\":\"\",\"sinceHidden\":false,\"welcome\":\"\"}",
                form.get("custom").toString());
        assertEquals("{\"name\":\"Mon association\",\"shortName\":\"Asso\",\"appName\":\"\",\"since\":1986,\"welcome\":\"\"}",
                form.get("configured").toString());
        assertEquals(0, form.get("logoVersion").asLong());

        // Droits : administrateurs seulement, lecture du formulaire comprise ; jeton CSRF exigé
        String change = "{\"name\":\"Pirates\",\"shortName\":\"PIR\",\"welcome\":\"À l'abordage\"}";
        mvc.perform(get(ROUTE)).andExpect(status().isUnauthorized());
        mvc.perform(get(ROUTE).with(membre())).andExpect(status().isForbidden());
        mvc.perform(get(ROUTE).with(bureau())).andExpect(status().isForbidden());
        mvc.perform(put(ROUTE).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(change)).andExpect(status().isUnauthorized());
        send(put(ROUTE), membre(), change).andExpect(status().isForbidden());
        send(put(ROUTE), bureau(), change).andExpect(status().isForbidden());
        mvc.perform(put(ROUTE).with(admin()).contentType(MediaType.APPLICATION_JSON).content(change)).andExpect(status().isForbidden());
        // « Vue : Membre », « Vue : Bureau » puis « Vue comme une personne » : un administrateur n'y modifie rien
        MockHttpSession session = adminSession();
        for (String view : new String[]{"{\"profile\":\"MEMBRE\"}", "{\"profile\":\"BUREAU\"}",
                "{\"profile\":\"MEMBRE\",\"username\":\"patrice@association.example\"}"}) {
            mvc.perform(post("/api/me/view-as").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(view))
                    .andExpect(status().isOk());
            mvc.perform(put(ROUTE).session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(change))
                    .andExpect(status().isForbidden());
            mvc.perform(get(ROUTE).session(session)).andExpect(status().isForbidden());
        }
        // L'ancienne route des réglages ne change toujours pas l'identité
        send(put("/api/settings"), admin(), "{\"organization\":{\"name\":\"Pirates\",\"shortName\":\"PIR\"},\"name\":\"Pirates\"}")
                .andExpect(status().isOk());
        assertEquals(DEFAULT, organization().toString(), "aucun refus n'a eu d'effet");
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM app_settings WHERE setting_key LIKE 'org%'", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM change_log", Integer.class));

        // Un navigateur lit les fichiers d'origine et les garde
        remember();
        // Nom et sigle choisis : sur une ligne ; le nom de l'application et le texte d'accueil les suivent
        JsonNode saved = body(send(put(ROUTE), admin(), "{\"name\":\" Club  nautique\\nde l'Étang \",\"shortName\":\"CNE\"}")
                .andExpect(status().isOk()));
        assertEquals("{\"name\":\"Club nautique de l'Étang\",\"shortName\":\"CNE\",\"appName\":\"CNE\",\"since\":1986,"
                + "\"mailSender\":\"contact@association.example\",\"tenantDomain\":\"association.example\","
                + "\"welcome\":\"Club nautique de l'Étang. Bienvenue !\",\"logoVersion\":0}", saved.get("settings").get("organization").toString());
        assertEquals(saved.get("settings").get("organization"), organization(), "lu par un simple membre, sans redémarrage");
        assertEquals("Club nautique de l'Étang", saved.get("identity").get("custom").get("name").asText());
        assertEquals("Mon association", saved.get("identity").get("configured").get("name").asText());
        assertEquals("Club nautique de l'Étang", setting("org_name"));
        assertEquals("CNE", setting("org_short_name"));
        // Le navigateur qui gardait les pages d'origine reçoit celles de l'association
        assertRenewed("index.html", "manifest.webmanifest", "offline.html", "sw.js");

        // Les autres champs ; un champ absent de la demande reste inchangé
        send(put(ROUTE), admin(), "{\"appName\":\"Régates\",\"since\":\" 2004 \",\"welcome\":\"Bon vent  à tous !\"}").andExpect(status().isOk());
        JsonNode org = organization();
        assertEquals("Club nautique de l'Étang", org.get("name").asText());
        assertEquals("Régates", org.get("appName").asText());
        assertEquals(2004, org.get("since").asInt());
        assertEquals("Bon vent à tous !", org.get("welcome").asText());
        // Année masquée dans « À propos », puis de nouveau affichée : l'année choisie est gardée
        send(put(ROUTE), admin(), "{\"sinceHidden\":true}").andExpect(status().isOk());
        assertTrue(organization().get("since").isNull());
        send(put(ROUTE), admin(), "{\"sinceHidden\":false}").andExpect(status().isOk());
        assertEquals(2004, organization().get("since").asInt());

        // Un champ vidé retombe sur la configuration (ici les valeurs par défaut) ou sur la valeur qui en découle
        send(put(ROUTE), admin(), "{\"appName\":\"\",\"since\":\"\",\"welcome\":\"  \"}").andExpect(status().isOk());
        org = organization();
        assertEquals("CNE", org.get("appName").asText());
        assertEquals(1986, org.get("since").asInt());
        assertEquals("Club nautique de l'Étang. Bienvenue !", org.get("welcome").asText());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM app_settings WHERE setting_key IN ('org_app_name', 'org_since', "
                + "'org_welcome') AND setting_value <> ''", Integer.class));

        // Valeurs refusées, sans rien changer : trop longues, année invalide
        for (String refused : new String[]{"{\"name\":\"" + "n".repeat(121) + "\"}", "{\"name\":\"" + "n".repeat(500) + "\"}",
                "{\"shortName\":\"" + "s".repeat(31) + "\"}", "{\"appName\":\"" + "a".repeat(61) + "\"}",
                "{\"welcome\":\"" + "w".repeat(201) + "\"}", "{\"since\":\"abc\"}", "{\"since\":\"86\"}", "{\"since\":\"20044\"}",
                "{\"name\":\"Bon nom\",\"since\":\"-5\"}"}) {
            JsonNode error = body(send(put(ROUTE), admin(), refused).andExpect(status().isBadRequest()));
            assertFalse(error.get("message").asText().isBlank(), refused);
        }
        assertEquals(org, organization(), "une demande refusée n'enregistre aucun de ses champs");
        send(put(ROUTE), admin(), "{\"name\":\"" + "n".repeat(120) + "\",\"shortName\":\"" + "s".repeat(30) + "\"}").andExpect(status().isOk());

        // Texte hostile : rendu tel quel en JSON, échappé dans les pages et les e-mails, jamais interprété
        send(put(ROUTE), admin(), json.writeValueAsString(json.createObjectNode().put("name", "Les <b>Amis</b> & \"Cie\"")
                .put("shortName", "L<A&C").put("appName", "<i>App</i>").put("welcome", "<script>alert(1)</script> & vous"))).andExpect(status().isOk());
        org = organization();
        assertEquals("Les <b>Amis</b> & \"Cie\"", org.get("name").asText());
        assertEquals("<script>alert(1)</script> & vous", org.get("welcome").asText());
        String index = text(mvc.perform(get("/index.html").with(membre())).andExpect(status().isOk()));
        assertTrue(index.contains("<title>L&lt;A&amp;C</title>") && index.contains("content=\"L&lt;A&amp;C\""), index);
        String offline = text(mvc.perform(get("/offline.html")).andExpect(status().isOk()));
        assertTrue(offline.contains("alt=\"L&lt;A&amp;C\"") && offline.contains("L'application L&lt;A&amp;C a besoin"), offline);
        JsonNode manifest = json.readTree(text(mvc.perform(get("/manifest.webmanifest")).andExpect(status().isOk())));
        assertEquals("L<A&C – Les <b>Amis</b> & \"Cie\"", manifest.get("name").asText());
        assertEquals("L<A&C", manifest.get("short_name").asText());
        assertEquals(json.readTree(file("manifest.webmanifest")).get("icons"), manifest.get("icons"), "logo d'origine : mêmes icônes");
        String denied = text(mvc.perform(get("/acces-refuse").with(user("inconnu").roles())).andExpect(status().isForbidden()));
        assertTrue(denied.contains("<title>Accès refusé - &lt;i&gt;App&lt;/i&gt;</title>"), denied);
        // E-mails : le nom est écrit en texte, à côté du logo
        String header = MailLayout.header(organization);
        assertTrue(header.contains(">Les &lt;b&gt;Amis&lt;/b&gt; &amp; &quot;Cie&quot;<"), header);
        assertTrue(header.contains("cid:org-logo") && header.contains("alt=\"Logo L&lt;A&amp;C\""), header);
        for (String html : new String[]{index, offline, denied, header}) {
            assertFalse(html.contains("<b>Amis") || html.contains("L<A") || html.contains("\"Cie\"") || html.contains("<i>App")
                    || html.contains("<script>alert"), html);
        }

        // Historique : chaque changement y est mentionné, avec les champs touchés mais sans leur contenu
        List<String> labels = jdbc.queryForList("SELECT label FROM change_log ORDER BY id", String.class);
        assertEquals(7, labels.size(), labels.toString());
        assertEquals("Identité de l'association : nom, sigle", labels.get(0));
        assertEquals("Identité de l'association : nom de l'application, année de création, texte d'accueil", labels.get(1));
        assertEquals("Identité de l'association : année de création", labels.get(2));
        assertTrue(labels.stream().noneMatch(l -> l.contains("Amis") || l.contains("CNE")), labels.toString());
        assertEquals("admin", jdbc.queryForObject("SELECT username FROM change_log WHERE id = (SELECT MAX(id) FROM change_log)", String.class));
        // Une demande qui ne change rien n'y ajoute rien
        send(put(ROUTE), admin(), "{\"shortName\":\"L<A&C\",\"sinceHidden\":false}").andExpect(status().isOk());
        assertEquals(7, jdbc.queryForObject("SELECT COUNT(*) FROM change_log", Integer.class));

        // Retour à l'identité d'origine : mêmes réponses et mêmes fichiers qu'avant tout réglage, y compris pour le
        // navigateur qui vient de lire les pages de l'association
        remember();
        send(put(ROUTE), admin(), "{\"name\":\"\",\"shortName\":\"\",\"appName\":\"\",\"since\":\"\",\"welcome\":\"\"}").andExpect(status().isOk());
        assertEquals(DEFAULT, organization().toString());
        assertOriginalFiles();
        String original = MailLayout.header(organization);
        assertTrue(original.contains(">Mon association</span>") && original.contains("cid:org-logo\"") && original.contains("alt=\"Logo Asso\""),
                original);
    }

    @Test
    void adminsChooseTheLogoShownEverywhereAndCanRestoreTheOriginal() throws Exception {
        assertOriginalFiles();
        remember();
        byte[] wide = png(300, 150, Color.RED);

        // Droits : administrateurs seulement, jeton CSRF exigé
        mvc.perform(multipart(LOGO_ROUTE).file(logo(wide)).with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(multipart(LOGO_ROUTE).file(logo(wide)).with(membre()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(multipart(LOGO_ROUTE).file(logo(wide)).with(bureau()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(multipart(LOGO_ROUTE).file(logo(wide)).with(admin())).andExpect(status().isForbidden());
        mvc.perform(delete(LOGO_ROUTE).with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(delete(LOGO_ROUTE).with(bureau()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete(LOGO_ROUTE).with(admin())).andExpect(status().isForbidden());
        MockHttpSession session = adminSession();
        for (String view : new String[]{"{\"profile\":\"MEMBRE\"}", "{\"profile\":\"MEMBRE\",\"username\":\"patrice@association.example\"}"}) {
            mvc.perform(post("/api/me/view-as").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(view))
                    .andExpect(status().isOk());
            mvc.perform(multipart(LOGO_ROUTE).file(logo(wide)).session(session).with(csrf())).andExpect(status().isForbidden());
            mvc.perform(delete(LOGO_ROUTE).session(session).with(csrf())).andExpect(status().isForbidden());
        }

        // Fichiers refusés : reconnus par leur contenu, jamais par leur nom ni leur type annoncé
        byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".getBytes(StandardCharsets.UTF_8);
        byte[] truncated = Arrays.copyOf(wide, 40);
        byte[] heavy = Arrays.copyOf(wide, 1024 * 1024 + 1);
        for (byte[] refused : List.of(svg, "GIF89a-------------".getBytes(StandardCharsets.US_ASCII),
                "RIFF\0\0\0\0WEBPVP8 ----".getBytes(StandardCharsets.ISO_8859_1), new byte[0], truncated, heavy,
                png(9000, 16, Color.RED), png(8, 8, Color.RED))) {
            JsonNode error = body(mvc.perform(multipart(LOGO_ROUTE).file(logo(refused)).with(admin()).with(csrf()))
                    .andExpect(status().isBadRequest()));
            assertTrue(error.get("message").asText().startsWith("Logo"), error.toString());
        }
        assertEquals(0, organization().get("logoVersion").asLong(), "aucun refus n'a eu d'effet");
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM org_logo", Integer.class));
        assertOriginalFiles();

        // Logo choisi : l'image est décodée puis ré-encodée (ce qui suit l'image dans le fichier reçu n'est jamais resservi)
        byte[] tailed = Arrays.copyOf(wide, wide.length + 40);
        System.arraycopy("<script>alert(1)</script>".getBytes(StandardCharsets.US_ASCII), 0, tailed, wide.length, 25);
        JsonNode saved = body(mvc.perform(multipart(LOGO_ROUTE).file(new MockMultipartFile("file", "logo.svg", "image/svg+xml", tailed))
                .with(admin()).with(csrf())).andExpect(status().isOk()));
        long version = saved.get("settings").get("organization").get("logoVersion").asLong();
        assertTrue(version > 0);
        assertEquals(version, saved.get("identity").get("logoVersion").asLong());
        assertEquals(version, organization().get("logoVersion").asLong(), "numéro lu par tous les membres");
        assertEquals("Mon association", organization().get("name").asText(), "le nom ne change pas");

        // Le navigateur qui gardait les fichiers d'origine reçoit ceux du logo choisi (la page hors connexion ne change pas)
        assertRenewed(FILES.stream().filter(f -> !f.equals("offline.html")).toArray(String[]::new));
        // Images servies par le serveur, aux mêmes adresses et avec les mêmes règles d'accès que celles d'origine
        mvc.perform(get("/logo.png")).andExpect(status().isUnauthorized());
        MvcResult served = mvc.perform(get("/logo.png").param("v", String.valueOf(version)).with(membre())).andExpect(status().isOk()).andReturn();
        assertEquals("image/png", served.getResponse().getContentType());
        byte[] logo = served.getResponse().getContentAsByteArray();
        assertFalse(new String(logo, StandardCharsets.ISO_8859_1).contains("script"), "octets reçus jamais resservis");
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(logo));
        assertEquals(300, image.getWidth());
        assertEquals(150, image.getHeight());
        assertEquals(0xFFFF0000, image.getRGB(150, 75));
        // Carrés produits à partir du logo, sans le déformer : fond blanc opaque pour l'application installée
        for (String[] icon : new String[][]{{"icons/icon-192.png", "192"}, {"icons/icon-512.png", "512"},
                {"icons/icon-maskable-192.png", "192"}, {"icons/icon-maskable-512.png", "512"}, {"icons/apple-touch-icon.png", "180"}}) {
            int size = Integer.parseInt(icon[1]);
            BufferedImage square = image(mvc.perform(get("/" + icon[0])).andExpect(status().isOk()), size, size);
            assertEquals(0xFFFFFFFF, square.getRGB(0, 0), icon[0]);
            assertEquals(0xFFFFFFFF, square.getRGB(size / 2, 2), icon[0]);
            int[] box = redBox(square);
            assertEquals(2.0, (box[2] - box[0] + 1) / (double) (box[3] - box[1] + 1), 0.06, icon[0] + " : proportions gardées");
            assertEquals(size, box[0] + box[2] + 1, 2, icon[0] + " : centré");
            assertEquals(size, box[1] + box[3] + 1, 2, icon[0] + " : centré");
            double diagonal = Math.hypot(box[2] - box[0] + 1, box[3] - box[1] + 1);
            if (icon[0].contains("maskable")) {
                assertTrue(diagonal <= 0.8 * size, icon[0] + " : logo dans la zone toujours visible (" + diagonal + ")");
            } else {
                assertTrue(box[2] - box[0] + 1 >= 0.8 * size, icon[0] + " : logo sur presque toute la largeur");
            }
        }
        // Icône de l'onglet : fond opaque contrasté, même sur une barre d'onglets sombre.
        BufferedImage favicon = image(mvc.perform(get("/favicon.png")).andExpect(status().isOk()), 64, 64);
        assertEquals(Color.WHITE.getRGB(), favicon.getRGB(0, 0));
        assertEquals(0xFFFF0000, favicon.getRGB(32, 32));
        assertEquals(64, redBox(favicon)[2] - redBox(favicon)[0] + 1);

        // Pages : adresses des images avec le numéro du logo ; le reste est celui du fichier
        String index = text(mvc.perform(get("/index.html").with(membre())).andExpect(status().isOk()));
        assertEquals(file("index.html").replace("href=\"favicon.png\"", "href=\"favicon.png?v=" + version + "\"")
                .replace("href=\"icons/apple-touch-icon.png\"", "href=\"icons/apple-touch-icon.png?v=" + version + "\""), index);
        JsonNode manifest = json.readTree(text(mvc.perform(get("/manifest.webmanifest")).andExpect(status().isOk())));
        assertEquals("Asso – Mon association", manifest.get("name").asText());
        assertEquals(4, manifest.get("icons").size());
        for (JsonNode icon : manifest.get("icons")) {
            assertTrue(icon.get("src").asText().matches("/icons/icon-(maskable-)?(192|512)\\.png\\?v=" + version), icon.toString());
        }
        // Page hors connexion : gardée par le service worker, dont le cache change de nom avec l'identité
        assertEquals(file("offline.html"), text(mvc.perform(get("/offline.html")).andExpect(status().isOk())));
        String worker = text(mvc.perform(get("/sw.js")).andExpect(status().isOk()));
        assertTrue(worker.matches("(?s).*const CACHE = 'org-offline-v2-[0-9a-f]{8}';.*"), worker);
        assertEquals(file("sw.js").replaceAll("'org-offline-v2'", "X"), worker.replaceAll("'org-offline-v2-[0-9a-f]{8}'", "X"));

        // E-mails : logo choisi joint à la place du logo par défaut ; le nom est écrit en texte
        String header = MailLayout.header(organization);
        assertTrue(header.contains("cid:org-choix-logo") && header.contains(">Mon association<") && header.contains("alt=\"Logo Asso\""), header);
        assertFalse(header.contains("cid:org-logo\""), header);
        assertTrue(header.contains("width=\"104\" height=\"52\""), header);

        // Autre logo (JPEG, grand) : nouveau numéro, image réduite ; l'ancien n'est plus servi
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        ImageIO.write(picture(1000, 2000, Color.BLUE, BufferedImage.TYPE_INT_RGB), "jpg", jpeg);
        long second = body(mvc.perform(multipart(LOGO_ROUTE).file(logo(jpeg.toByteArray())).with(admin()).with(csrf()))
                .andExpect(status().isOk())).get("identity").get("logoVersion").asLong();
        assertTrue(second > version);
        BufferedImage tall = image(mvc.perform(get("/logo.png").with(membre())).andExpect(status().isOk()), 256, 512);
        assertTrue((tall.getRGB(128, 256) & 0xFF) > 200 && ((tall.getRGB(128, 256) >> 16) & 0xFF) < 60, "bleu");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM org_logo", Integer.class));
        assertEquals("admin", jdbc.queryForObject("SELECT updated_by FROM org_logo", String.class));
        assertTrue(text(mvc.perform(get("/index.html").with(membre())).andExpect(status().isOk())).contains("favicon.png?v=" + second + "\""));
        assertNotEquals(worker, text(mvc.perform(get("/sw.js")).andExpect(status().isOk())), "le cache de la page hors connexion est renouvelé");

        // Retour au logo d'origine : numéro 0, fichiers de nouveau servis tels quels (aussi au navigateur qui gardait
        // ceux du logo choisi), logo par défaut de nouveau joint aux e-mails
        remember();
        JsonNode removed = body(mvc.perform(delete(LOGO_ROUTE).with(admin()).with(csrf())).andExpect(status().isOk()));
        assertEquals(0, removed.get("settings").get("organization").get("logoVersion").asLong());
        assertEquals(DEFAULT, organization().toString());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM org_logo", Integer.class));
        assertOriginalFiles();
        assertTrue(MailLayout.header(organization).contains("cid:org-logo\""));
        // Un logo choisi ensuite ne reprend jamais un ancien numéro (images gardées par les navigateurs)
        long third = body(mvc.perform(multipart(LOGO_ROUTE).file(logo(wide)).with(admin()).with(csrf())).andExpect(status().isOk()))
                .get("identity").get("logoVersion").asLong();
        assertTrue(third > second);

        // Historique
        assertEquals(List.of("Logo de l'association remplacé", "Logo de l'association remplacé", "Logo d'origine rétabli",
                "Logo de l'association remplacé"), jdbc.queryForList("SELECT label FROM change_log ORDER BY id", String.class));
        mvc.perform(delete(LOGO_ROUTE).with(admin()).with(csrf())).andExpect(status().isOk());
        mvc.perform(delete(LOGO_ROUTE).with(admin()).with(csrf())).andExpect(status().isOk());
        assertEquals(5, jdbc.queryForObject("SELECT COUNT(*) FROM change_log", Integer.class), "rien à rétablir : aucune mention");
    }

    @Test
    void identityAndLogoAreExportedAndImportedWithTheBackup() throws Exception {
        // Sauvegarde d'avant tout réglage : ni texte ni logo
        ObjectNode before = (ObjectNode) body(mvc.perform(post("/api/backup/export").with(admin()).with(csrf())).andExpect(status().isOk()));
        assertEquals(0, before.get("tables").get("org_logo").size());
        assertFalse(before.toString().contains("org_name"));

        send(put(ROUTE), admin(), "{\"name\":\"Club nautique\",\"shortName\":\"CN\",\"since\":\"2004\",\"welcome\":\"Bon vent\"}").andExpect(status().isOk());
        long version = body(mvc.perform(multipart(LOGO_ROUTE).file(logo(png(120, 120, Color.GREEN))).with(admin()).with(csrf()))
                .andExpect(status().isOk())).get("identity").get("logoVersion").asLong();
        JsonNode club = organization();
        byte[] clubLogo = mvc.perform(get("/logo.png").with(membre())).andReturn().getResponse().getContentAsByteArray();
        ObjectNode backup = (ObjectNode) body(mvc.perform(post("/api/backup/export").with(admin()).with(csrf())).andExpect(status().isOk()));
        assertEquals(1, backup.get("tables").get("org_logo").size());
        assertEquals(version, backup.get("tables").get("org_logo").get(0).get("version").asLong());
        assertTrue(backup.get("tables").get("app_settings").toString().contains("{\"setting_key\":\"org_name\",\"setting_value\":\"Club nautique\"}"));

        // Import de la sauvegarde d'avant : identité et logo d'origine, tout de suite
        remember();
        send(post("/api/backup/import"), admin(), before.toString()).andExpect(status().isOk());
        assertEquals(DEFAULT, organization().toString());
        assertOriginalFiles();

        // Import de la sauvegarde du club : textes et logo retrouvés
        send(post("/api/backup/import"), admin(), backup.toString()).andExpect(status().isOk());
        assertEquals(club, organization());
        assertArrayEquals(clubLogo, mvc.perform(get("/logo.png").with(membre())).andReturn().getResponse().getContentAsByteArray());
        assertTrue(text(mvc.perform(get("/manifest.webmanifest")).andExpect(status().isOk())).contains("\"short_name\": \"CN\""));

        // Sauvegarde ancienne, sans la table du logo : elle s'importe et laisse le logo en place
        ObjectNode old = before.deepCopy();
        ((ObjectNode) old.get("tables")).remove("org_logo");
        send(post("/api/backup/import"), admin(), old.toString()).andExpect(status().isOk());
        assertEquals("Mon association", organization().get("name").asText(), "textes de l'ancienne sauvegarde");
        assertEquals(version, organization().get("logoVersion").asLong(), "logo gardé");
        assertArrayEquals(clubLogo, mvc.perform(get("/logo.png").with(membre())).andReturn().getResponse().getContentAsByteArray());

        // Fichier modifié à la main : un logo qui n'est pas une image est refusé, rien n'est importé ; des textes trop
        // longs ou sur plusieurs lignes sont ramenés à une ligne bornée
        ObjectNode forged = backup.deepCopy();
        ((ObjectNode) forged.get("tables").get("org_logo").get(0)).put("content", java.util.Base64.getEncoder().encodeToString(
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".getBytes(StandardCharsets.UTF_8)));
        JsonNode error = body(send(post("/api/backup/import"), admin(), forged.toString()).andExpect(status().isBadRequest()));
        assertTrue(error.get("message").asText().contains("Logo"), error.toString());
        assertEquals("Mon association", organization().get("name").asText());
        ObjectNode longTexts = backup.deepCopy();
        for (JsonNode row : longTexts.get("tables").get("app_settings")) {
            if (row.get("setting_key").asText().equals("org_name")) {
                ((ObjectNode) row).put("setting_value", "Club\nnautique " + "x".repeat(500));
            }
            if (row.get("setting_key").asText().equals("org_since")) {
                ((ObjectNode) row).put("setting_value", "<b>2004</b>");
            }
        }
        send(post("/api/backup/import"), admin(), longTexts.toString()).andExpect(status().isOk());
        String name = organization().get("name").asText();
        assertTrue(name.startsWith("Club nautique xxx") && name.length() == 120, name);
        assertEquals(1986, organization().get("since").asInt(), "année illisible : celle de la configuration");
    }

    // ------------------------------------------------------------------------------------------------

    @Test
    void lightFaviconFillsTheTabWithoutItsTransparentMargins() throws IOException {
        BufferedImage logo = new BufferedImage(200, 200, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = logo.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(110, 60, 40, 20);
        g.dispose();
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(logo, "png", png);
        BufferedImage icon = ImageIO.read(new ByteArrayInputStream(OrganizationLogo.favicon(png.toByteArray())));
        assertEquals(Color.DARK_GRAY.getRGB(), icon.getRGB(32, 4));
        assertEquals(Color.WHITE.getRGB(), icon.getRGB(1, 32));
        assertEquals(Color.WHITE.getRGB(), icon.getRGB(62, 32));
    }

    /** Identité lue par un simple membre ({@code GET /api/settings}). */
    private JsonNode organization() throws Exception {
        return body(mvc.perform(get("/api/settings").with(membre())).andExpect(status().isOk())).get("organization");
    }

    private String setting(String key) {
        return jdbc.queryForObject("SELECT setting_value FROM app_settings WHERE setting_key = ?", String.class, key);
    }

    /**
     * Les fichiers reçus par le navigateur sont, octet pour octet, ceux de l'application — y compris s'il en gardait
     * une autre version : il ne doit pas s'entendre répondre « inchangé » (304) pour un fichier qui a changé.
     */
    private void assertOriginalFiles() throws Exception {
        for (String file : FILES) {
            byte[] original = new ClassPathResource("static/" + file).getContentAsByteArray();
            assertArrayEquals(file.equals("favicon.png") ? OrganizationLogo.favicon(original) : original, browse(file), file);
        }
    }

    /** Le navigateur lit tous les fichiers et les garde. */
    private void remember() throws Exception {
        for (String file : FILES) {
            browse(file);
        }
    }

    /**
     * Fichier tel que l'obtient un navigateur qui garde ce qu'il a déjà lu : il renvoie les en-têtes « Last-Modified »
     * et « ETag » reçus avec sa copie, et la réutilise si le serveur répond « inchangé » (304).
     */
    private byte[] browse(String file) throws Exception {
        MockHttpServletRequestBuilder request = get("/" + file).with(membre());
        Kept copy = kept.get(file);
        if (copy != null && copy.lastModified() != null) {
            request.header("If-Modified-Since", copy.lastModified());
        }
        if (copy != null && copy.etag() != null) {
            request.header("If-None-Match", copy.etag());
        }
        MvcResult result = mvc.perform(request).andReturn();
        if (copy != null && result.getResponse().getStatus() == 304) {
            return copy.content();
        }
        assertEquals(200, result.getResponse().getStatus(), file);
        byte[] content = result.getResponse().getContentAsByteArray();
        kept.put(file, new Kept(result.getResponse().getHeader("Last-Modified"), result.getResponse().getHeader("ETag"), content));
        return content;
    }

    /** Ces fichiers ont changé : le navigateur qui gardait leur version d'origine reçoit celle de l'association. */
    private void assertRenewed(String... files) throws Exception {
        for (String file : files) {
            assertFalse(Arrays.equals(new ClassPathResource("static/" + file).getContentAsByteArray(), browse(file)),
                    file + " : le navigateur garde le fichier d'origine");
        }
    }

    /**
     * Session d'un administrateur connecté par OIDC (les changements de vue s'y enregistrent), après l'ouverture de
     * l'application par une autre personne, que l'on peut donc « voir comme ».
     */
    private MockHttpSession adminSession() throws Exception {
        mvc.perform(get("/api/me").with(oidcLogin()
                .idToken(t -> t.claim("preferred_username", "patrice@association.example").claim("name", "Patrice D."))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE")))).andExpect(status().isOk());
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/me/view-as").session(session).with(oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY)))
                .with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"profile\":\"ADMIN\"}")).andExpect(status().isOk());
        mvc.perform(get(ROUTE).session(session)).andExpect(status().isOk());
        return session;
    }

    private ResultActions send(MockHttpServletRequestBuilder request, RequestPostProcessor who, String content) throws Exception {
        return mvc.perform(request.with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(content));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(text(result));
    }

    private static String text(ResultActions result) throws Exception {
        return result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private static String file(String name) throws IOException {
        return new ClassPathResource("static/" + name).getContentAsString(StandardCharsets.UTF_8);
    }

    private static MockMultipartFile logo(byte[] content) {
        return new MockMultipartFile("file", "logo.png", "image/png", content);
    }

    private static BufferedImage picture(int width, int height, Color color, int type) {
        BufferedImage image = new BufferedImage(width, height, type);
        Graphics2D g = image.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, width, height);
        g.dispose();
        return image;
    }

    private static byte[] png(int width, int height, Color color) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(picture(width, height, color, BufferedImage.TYPE_INT_ARGB), "png", out);
        return out.toByteArray();
    }

    /** Image PNG servie, aux dimensions attendues. */
    private static BufferedImage image(ResultActions result, int width, int height) throws Exception {
        assertEquals("image/png", result.andReturn().getResponse().getContentType());
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(result.andReturn().getResponse().getContentAsByteArray()));
        assertEquals(width, image.getWidth());
        assertEquals(height, image.getHeight());
        return image;
    }

    /** Rectangle englobant des pixels rouges : { gauche, haut, droite, bas }. */
    private static int[] redBox(BufferedImage image) {
        int[] box = {Integer.MAX_VALUE, Integer.MAX_VALUE, -1, -1};
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int p = image.getRGB(x, y);
                if ((p >>> 24) > 200 && ((p >> 16) & 0xFF) > 200 && ((p >> 8) & 0xFF) < 80 && (p & 0xFF) < 80) {
                    box[0] = Math.min(box[0], x);
                    box[1] = Math.min(box[1], y);
                    box[2] = Math.max(box[2], x);
                    box[3] = Math.max(box[3], y);
                }
            }
        }
        return box;
    }
}
