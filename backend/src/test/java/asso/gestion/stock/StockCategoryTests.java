package asso.gestion.stock;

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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Stocks : catégories gérées dans la fenêtre « Catégories… » ({@code /api/stocks/categories}). La catégorie d'un
 * article reste un texte ; la table {@code stock_categories} ne garde que la liste ordonnée. La liste rendue est :
 * catégories enregistrées, dans l'ordre choisi, puis catégories portées par des articles sans y figurer.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class StockCategoryTests {

    private static final String URL = "/api/stocks/categories";
    /** Catégories des quatre articles d'exemple, par ordre alphabétique */
    private static final List<String> SAMPLE = List.of("Animation & jeux", "Appareils de cuisine", "Jetable & emballages", "Vaisselle");

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"),
                new SimpleGrantedAuthority("ROLE_BUREAU"), new SimpleGrantedAuthority("ROLE_ADMIN"),
                new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
    }

    @Test
    void membersAddRenameAndOrderCategories() throws Exception {
        // Rien n'est enregistré au départ : les catégories des articles, par ordre alphabétique
        assertEquals(SAMPLE, listed());
        assertEquals(0, stored().size());

        // Ajout : à la fin, et la liste affichée est alors enregistrée telle quelle (rangs 0 à 4)
        assertEquals(with(SAMPLE, "Buvette"), names(send(post(URL), membre(), Map.of("name", "  Buvette ")).andExpect(status().isOk())));
        assertEquals(with(SAMPLE, "Buvette"), stored());
        assertEquals(List.of(0, 1, 2, 3, 4), jdbc.queryForList("SELECT display_order FROM stock_categories ORDER BY display_order", Integer.class));

        // Nom déjà porté (sans tenir compte de la casse), vide ou trop long : refusé, rien n'est écrit
        for (String taken : List.of("buvette", "VAISSELLE")) {
            send(post(URL), membre(), Map.of("name", taken)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("Cette catégorie existe déjà"));
        }
        send(post(URL), membre(), Map.of("name", "   ")).andExpect(status().isBadRequest());
        send(post(URL), membre(), Map.of()).andExpect(status().isBadRequest());
        send(post(URL), membre(), Map.of("name", "x".repeat(81))).andExpect(status().isBadRequest());
        send(post(URL), membre(), Map.of("name", "x".repeat(80))).andExpect(status().isOk());
        // Seuls les ajouts faits comptent pour la limite d'un simple membre (les refus, non)
        assertEquals(2, jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM member_activity WHERE username = 'membre' AND kind = 'STOCK_CATEGORY'", Integer.class));
        send(delete(URL).param("name", "x".repeat(80)), bureau(), null).andExpect(status().isNoContent());
        assertEquals(with(SAMPLE, "Buvette"), listed());

        // Renommage : les articles suivent, la catégorie garde sa place
        assertEquals(List.of("Animation & jeux", "Appareils de cuisine", "Jetable & emballages", "Vaisselle & verres", "Buvette"),
                names(rename("Vaisselle", "Vaisselle & verres", membre()).andExpect(status().isOk())));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM stock_items WHERE category = 'Vaisselle & verres'", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM stock_items WHERE category = 'Vaisselle'", Integer.class));
        rename("Vaisselle & verres", "BUVETTE", membre()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Une catégorie porte déjà ce nom"));
        rename("Vaisselle & verres", "  ", membre()).andExpect(status().isBadRequest());
        rename("Inconnue", "Autre nom", membre()).andExpect(status().isNotFound());
        // Seule la casse change : c'est la même catégorie
        assertEquals("BUVETTE", names(rename("Buvette", "BUVETTE", membre()).andExpect(status().isOk())).get(4));
        rename("BUVETTE", "Buvette", membre()).andExpect(status().isOk());

        // Ordre : les noms cités d'abord, dans l'ordre donné ; les autres suivent ; un nom inconnu est ignoré
        List<String> ordered = List.of("Buvette", "Animation & jeux", "Appareils de cuisine", "Jetable & emballages", "Vaisselle & verres");
        assertEquals(ordered, names(send(put(URL + "/order"), membre(), Map.of("names", List.of("Buvette", "Inconnue", "Animation & jeux")))
                .andExpect(status().isOk())));
        assertEquals(ordered, stored());
        send(put(URL + "/order"), membre(), Map.of()).andExpect(status().isBadRequest());
        send(put(URL + "/order"), membre(), Map.of("names", List.of())).andExpect(status().isBadRequest());
        send(put(URL + "/order"), membre(), Map.of("names", List.of("Buvette", "Buvette"))).andExpect(status().isBadRequest());
        send(put(URL + "/order"), membre(), Map.of("names", List.of("Buvette", " "))).andExpect(status().isBadRequest());
        assertEquals(ordered, listed());

        // Catégorie écrite depuis la fiche d'un article : listée après les autres sans être enregistrée ; elle
        // disparaît avec son dernier article, alors qu'une catégorie enregistrée reste, même vide
        long loto = jdbc.queryForObject("SELECT id FROM stock_items WHERE category = 'Animation & jeux'", Long.class);
        send(put("/api/stocks/" + loto), membre(), Map.of("category", "Neuf")).andExpect(status().isOk());
        assertEquals(with(ordered, "Neuf"), listed());
        assertEquals(ordered, stored());
        send(put("/api/stocks/" + loto), membre(), Map.of("category", "Animation & jeux")).andExpect(status().isOk());
        assertEquals(ordered, listed());

        // Deux noms qui ne diffèrent que par la casse, portés par des articles : deux catégories, comme dans les filtres
        send(post("/api/stocks"), membre(), Map.of("name", "Sirop", "category", "boissons")).andExpect(status().isOk());
        send(post("/api/stocks"), membre(), Map.of("name", "Limonade", "category", "Boissons")).andExpect(status().isOk());
        assertEquals(with(with(ordered, "Boissons"), "boissons"), listed());
    }

    @Test
    void deletionIsForTheBureauAndOnlyForAnEmptyCategory() throws Exception {
        // Sans connexion : ni lecture ni écriture
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
        mvc.perform(post(URL).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Buvette\"}"))
                .andExpect(status().isUnauthorized());

        send(post(URL), membre(), Map.of("name", "Fête de l'été & co")).andExpect(status().isOk());
        // Un simple membre ne supprime pas
        send(delete(URL).param("name", "Fête de l'été & co"), membre(), null).andExpect(status().isForbidden());
        assertEquals(with(SAMPLE, "Fête de l'été & co"), listed());

        // Le bureau : jamais une catégorie qui contient encore des articles
        send(delete(URL).param("name", "Vaisselle"), bureau(), null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Cette catégorie contient encore 1 article : déplacez-le d'abord"));
        send(post("/api/stocks"), membre(), Map.of("name", "Assiettes", "category", "Vaisselle")).andExpect(status().isOk());
        send(delete(URL).param("name", "Vaisselle"), bureau(), null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Cette catégorie contient encore 2 articles : déplacez-les d'abord"));
        send(delete(URL).param("name", "Inconnue"), bureau(), null).andExpect(status().isNotFound());
        send(delete(URL), bureau(), null).andExpect(status().isBadRequest());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM stock_items WHERE category = 'Vaisselle'", Integer.class));
        assertEquals(with(SAMPLE, "Fête de l'été & co"), listed());

        // Catégorie vide : supprimée
        send(delete(URL).param("name", "Fête de l'été & co"), bureau(), null).andExpect(status().isNoContent());
        assertEquals(SAMPLE, listed());
        assertEquals(SAMPLE, stored());

        // Onglet Stocks masqué sur les deux appareils : les écritures d'un membre sont refusées
        mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"hiddenNav\":[\"resources:stocks\"],\"hiddenNavMobile\":[\"resources:stocks\"]}")).andExpect(status().isOk());
        send(post(URL), membre(), Map.of("name", "Buvette")).andExpect(status().isForbidden());
        send(put(URL + "/order"), membre(), Map.of("names", List.of("Vaisselle"))).andExpect(status().isForbidden());
        rename("Vaisselle", "Verres", membre()).andExpect(status().isForbidden());
        assertEquals(SAMPLE, stored());
    }

    @Test
    void aRenameIsOneUndoableActionAndCategoriesAreInTheBackup() throws Exception {
        rename("Vaisselle", "Verres", membre()).andExpect(status().isOk());
        String label = "Stocks : catégorie « Vaisselle » renommée en « Verres »";
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM change_log WHERE label = ?", Integer.class, label));

        // Le bouton « Annuler » de l'auteur : l'article ET la catégorie retrouvent l'ancien nom
        JsonNode last = json.readTree(mvc.perform(get("/api/my-changes/last").with(membre()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(label, last.get("label").asText());
        mvc.perform(post("/api/my-changes/" + last.get("id").asLong() + "/undo").with(membre()).with(csrf()))
                .andExpect(status().isOk());
        assertEquals(SAMPLE, listed());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM stock_items WHERE category = 'Vaisselle'", Integer.class));
        assertEquals(0, stored().size(), "l'annulation retire aussi les lignes enregistrées par l'action");

        // Sauvegarde : la table est exportée ; un fichier d'avant cette table la vide, les catégories des articles restent listées
        send(post(URL), membre(), Map.of("name", "Buvette")).andExpect(status().isOk());
        JsonNode backup = json.readTree(mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        JsonNode exported = backup.get("tables").get("stock_categories");
        assertTrue(exported != null && exported.size() == 5, "table exportée avec ses cinq lignes");

        send(put(URL + "/order"), membre(), Map.of("names", List.of("Buvette"))).andExpect(status().isOk());
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(backup))).andExpect(status().isOk());
        assertEquals(with(SAMPLE, "Buvette"), listed(), "l'import rend l'ordre du fichier");

        ((ObjectNode) backup.get("tables")).remove("stock_categories");
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(backup))).andExpect(status().isOk());
        assertEquals(0, stored().size());
        assertEquals(SAMPLE, listed());
        assertFalse(listed().contains("Buvette"));

        // Après un import, l'identifiant suivant ne heurte pas une ligne importée
        send(post(URL), membre(), Map.of("name", "Buvette")).andExpect(status().isOk());
        assertEquals(with(SAMPLE, "Buvette"), stored());
    }

    @Test
    void aSimpleMemberAddsAtMostTwentyCategoriesADay() throws Exception {
        for (int i = 1; i <= 20; i++) {
            send(post(URL), membre(), Map.of("name", "Rayon " + i)).andExpect(status().isOk());
        }
        // Un ajout refusé (doublon) n'a pas compté ; le vingt et unième est refusé, rien n'est écrit
        send(post(URL), membre(), Map.of("name", "Rayon 21")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Vous avez déjà créé 20 catégories en 24 heures : réessayez demain"));
        assertEquals(24, listed().size());

        // La limite ne se contourne pas en faisant supprimer : elle est comptée à part, par personne
        send(delete(URL).param("name", "Rayon 1"), bureau(), null).andExpect(status().isNoContent());
        send(post(URL), membre(), Map.of("name", "Rayon 21")).andExpect(status().isBadRequest());
        assertEquals(20, jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM member_activity WHERE username = 'membre' AND kind = 'STOCK_CATEGORY'", Integer.class));

        // Un autre membre a son propre compteur ; le bureau n'est pas limité
        send(post(URL), user("autre").roles("MEMBRE"), Map.of("name", "Rayon 21")).andExpect(status().isOk());
        send(post(URL), bureau(), Map.of("name", "Rayon 22")).andExpect(status().isOk());
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM member_activity WHERE username = 'bureau' AND kind = 'STOCK_CATEGORY'", Integer.class));
        assertEquals(25, listed().size());
    }

    private ResultActions send(MockHttpServletRequestBuilder request, RequestPostProcessor who, Object body) throws Exception {
        MockHttpServletRequestBuilder r = request.with(who).with(csrf());
        return mvc.perform(body == null ? r : r.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private ResultActions rename(String from, String to, RequestPostProcessor who) throws Exception {
        return send(put(URL + "/rename"), who, Map.of("from", from, "to", to));
    }

    /** Liste lue par un membre. */
    private List<String> listed() throws Exception {
        return names(mvc.perform(get(URL).with(membre())).andExpect(status().isOk()));
    }

    private List<String> names(ResultActions answer) throws Exception {
        List<String> names = new ArrayList<>();
        json.readTree(answer.andReturn().getResponse().getContentAsString()).forEach(n -> names.add(n.asText()));
        return names;
    }

    /** Catégories enregistrées en base, dans leur ordre. */
    private List<String> stored() {
        return jdbc.queryForList("SELECT name FROM stock_categories ORDER BY display_order, id", String.class);
    }

    private static List<String> with(List<String> names, String more) {
        List<String> all = new ArrayList<>(names);
        all.add(more);
        return all;
    }
}
