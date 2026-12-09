package asso.gestion.accounting;

import asso.gestion.security.Roles;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Outils communs aux tests de la comptabilité : comptes simulés, activation, exercices, lecture d'ensemble, écritures. */
abstract class AccountingTestSupport {

    static final String URL = "/api/accounting";

    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper json;
    @Autowired protected JdbcTemplate jdbc;

    static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    static RequestPostProcessor admin() {
        return user("admin").authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"),
                new SimpleGrantedAuthority("ROLE_BUREAU"), new SimpleGrantedAuthority("ROLE_ADMIN"),
                new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
    }

    ResultActions send(MockHttpServletRequestBuilder request, RequestPostProcessor who, Object body) throws Exception {
        MockHttpServletRequestBuilder r = request.with(who).with(csrf());
        return mvc.perform(body == null ? r : r.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    JsonNode ok(ResultActions result) throws Exception {
        return json.readTree(result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    void settings(Map<String, Object> change) throws Exception {
        send(put("/api/settings"), admin(), change).andExpect(status().isOk());
    }

    /**
     * Un administrateur ouvre la comptabilité au bureau : il affiche son onglet (« Menus et onglets ») sur ordinateur
     * et sur smartphone. Encore vide, elle reçoit ses comptes et natures de départ.
     */
    void enable() throws Exception {
        mask("desktop", false);
        mask("mobile", false);
        designateEditor("bureau", true);
    }

    /** Un administrateur désigne (ou retire) un compte qui peut modifier la comptabilité. */
    void designateEditor(String username, boolean editor) {
        if (jdbc.update("UPDATE app_users SET accounting_editor = ? WHERE username = ?", editor, username) == 0) {
            jdbc.update("INSERT INTO app_users (username, display_name, accounting_editor) VALUES (?, ?, ?)", username, username, editor);
        }
    }

    /** Un administrateur la ferme au bureau : onglet masqué sur ordinateur et sur smartphone. */
    void close() throws Exception {
        mask("desktop", true);
        mask("mobile", true);
    }

    /** Onglet de la comptabilité affiché ou masqué sur un appareil (« desktop », « mobile »). */
    void mask(String device, boolean hidden) throws Exception {
        settings(Map.of("navMask", Map.of("device", device, "key", "bureau:accounting", "hidden", hidden)));
    }

    /**
     * Date relative à aujourd'hui, au format de l'API : un exercice ne s'ouvre ni ne se clôt dans le futur, les tests ne
     * peuvent donc pas porter de dates fixes.
     */
    static String day(int daysAgo) {
        return today().minusDays(daysAgo).toString();
    }

    /** Aujourd'hui, à l'heure de Paris comme pour le serveur. */
    static LocalDate today() {
        return LocalDate.now(ZoneId.of("Europe/Paris"));
    }

    /** Code de la réponse à une écriture, sans rien affirmer. */
    int statusOf(MockHttpServletRequestBuilder request, RequestPostProcessor who, Object body) throws Exception {
        return send(request, who, body).andReturn().getResponse().getStatus();
    }

    /** Libellés de l'Historique (administrateur), du plus récent au plus ancien. */
    List<String> history() throws Exception {
        List<String> labels = new ArrayList<>();
        ok(mvc.perform(get("/api/changes").with(admin()))).forEach(c -> labels.add(c.get("label").asText()));
        return labels;
    }

    /** Lecture d'ensemble par le bureau : exercice en cours. */
    JsonNode overview() throws Exception {
        return ok(mvc.perform(get(URL).with(bureau())));
    }

    /** Lecture d'ensemble d'un exercice par le bureau. */
    JsonNode overview(long exerciseId) throws Exception {
        return ok(mvc.perform(get(URL).param("exerciseId", String.valueOf(exerciseId)).with(bureau())));
    }

    /** Le bureau ouvre un exercice (le premier : à la date donnée ; un suivant : à la clôture du précédent). */
    long openExercise(String startDate) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        if (startDate != null) {
            body.put("startDate", startDate);
        }
        return ok(send(post(URL + "/exercises"), bureau(), body)).get("exercise").get("id").asLong();
    }

    /** Le bureau clôt un exercice à la date de l'assemblée générale. */
    JsonNode closeExercise(long exerciseId, String date) throws Exception {
        return ok(send(post(URL + "/exercises/" + exerciseId + "/close").param("exerciseId", String.valueOf(exerciseId)),
                bureau(), Map.of("date", date)));
    }

    static JsonNode byName(JsonNode list, String name) {
        for (JsonNode n : list) {
            if (name.equals(n.get("name").asText())) {
                return n;
            }
        }
        throw new AssertionError("« " + name + " » absent de " + names(list));
    }

    static JsonNode byId(JsonNode list, long id) {
        for (JsonNode n : list) {
            if (n.get("id").asLong() == id) {
                return n;
            }
        }
        throw new AssertionError("identifiant " + id + " absent");
    }

    static List<String> names(JsonNode list) {
        List<String> names = new ArrayList<>();
        list.forEach(n -> names.add(n.get("name").asText()));
        return names;
    }

    static List<Long> ids(JsonNode list) {
        List<Long> ids = new ArrayList<>();
        list.forEach(n -> ids.add(n.get("id").asLong()));
        return ids;
    }

    long accountId(JsonNode overview, String name) {
        return byName(overview.get("accounts"), name).get("id").asLong();
    }

    long categoryId(JsonNode overview, String name) {
        return byName(overview.get("categories"), name).get("id").asLong();
    }

    /** Compare deux montants sans tenir compte de l'écriture (84.3 et 84.30). */
    static void assertMoney(String expected, JsonNode actual, String message) {
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(actual.asText())),
                message + " : attendu " + expected + ", reçu " + actual.asText());
    }

    /** Corps d'une écriture : type, date, compte, montant, libellé, puis des paires « champ, valeur ». */
    static Map<String, Object> entry(String kind, String date, long accountId, String amount, String label, Object... more) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("kind", kind);
        body.put("date", date);
        body.put("accountId", accountId);
        body.put("amount", new BigDecimal(amount));
        body.put("label", label);
        for (int i = 0; i + 1 < more.length; i += 2) {
            body.put((String) more[i], more[i + 1]);
        }
        return body;
    }

    /** Enregistre une écriture (bureau) et rend son identifiant, lu en base (la plus récente). */
    long add(Map<String, Object> body) throws Exception {
        send(post(URL + "/entries"), bureau(), body).andExpect(status().isOk());
        return lastEntry();
    }

    long lastEntry() {
        return jdbc.queryForObject("SELECT MAX(id) FROM accounting_entries", Long.class);
    }

    int entryCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM accounting_entries", Integer.class);
    }

    /** Le bureau joint une petite photo (JPEG) à une écriture. */
    ResultActions uploadTicket(long entryId) throws Exception {
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12};
        return mvc.perform(multipart(URL + "/entries/" + entryId + "/attachments").file(new MockMultipartFile("file", "ticket.jpg", "image/jpeg", jpeg))
                .with(bureau()).with(csrf()));
    }

    /** Entrées de l'Historique (administrateur), de la plus récente à la plus ancienne. */
    JsonNode changes() throws Exception {
        return ok(mvc.perform(get("/api/changes").with(admin())));
    }

    /** Identifiant de la dernière entrée de l'Historique : l'action qui vient d'être faite. */
    long lastChangeId() throws Exception {
        return changes().get(0).get("id").asLong();
    }

    /** Entrée la plus récente de l'Historique qui porte ce libellé. */
    JsonNode change(String label) throws Exception {
        for (JsonNode c : changes()) {
            if (label.equals(c.get("label").asText())) {
                return c;
            }
        }
        throw new AssertionError("« " + label + " » absent de l'Historique : " + history());
    }

    /** Dernière action que le bureau peut encore annuler lui-même (bouton « Annuler »). */
    JsonNode lastOwn() throws Exception {
        return ok(mvc.perform(get("/api/my-changes/last").with(bureau())));
    }

    ResultActions undoOwn(long changeId) throws Exception {
        return mvc.perform(post("/api/my-changes/" + changeId + "/undo").with(bureau()).with(csrf()));
    }

    /** Saison de l'application qui contient aujourd'hui (août → juillet), créée si elle manque. */
    long currentSeason() {
        return season(today().getMonthValue() >= 8 ? today().getYear() : today().getYear() - 1);
    }

    long season(int startYear) {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM seasons WHERE start_year = ?", Integer.class, startYear) == 0) {
            jdbc.update("INSERT INTO seasons (start_year) VALUES (?)", startYear);
        }
        return jdbc.queryForObject("SELECT id FROM seasons WHERE start_year = ?", Long.class, startYear);
    }

    /** Événement nu, créé en base. */
    long event(long seasonId, String name) {
        jdbc.update("INSERT INTO association_events (season_id, name) VALUES (?, ?)", seasonId, name);
        return jdbc.queryForObject("SELECT id FROM association_events WHERE season_id = ? AND name = ?", Long.class, seasonId, name);
    }

    /** Ligne d'un total (par nature, par événement) : celle dont la clé vaut cette valeur, ou est absente si la valeur est nulle. */
    static JsonNode byKey(JsonNode list, String key, Long value) {
        for (JsonNode n : list) {
            if (value == null ? n.get(key).isNull() : !n.get(key).isNull() && n.get(key).asLong() == value) {
                return n;
            }
        }
        throw new AssertionError(key + " = " + value + " absent de " + list);
    }

    static void assertTotals(String income, String expense, JsonNode totals, String message) {
        assertMoney(income, totals.get("income"), message + ", recettes");
        assertMoney(expense, totals.get("expense"), message + ", dépenses");
    }

    // ===== Comptabilités à part (sans le paramètre « bookId » : la principale) =====

    /** La même requête, adressée à une comptabilité à part. */
    static MockHttpServletRequestBuilder in(MockHttpServletRequestBuilder request, long bookId) {
        return request.param("bookId", String.valueOf(bookId));
    }

    /** Le bureau crée une comptabilité à part ; rend son identifiant. */
    long createBook(String name) throws Exception {
        return ok(send(post(URL + "/books"), bureau(), Map.of("name", name))).get("bookId").asLong();
    }

    /** Lecture d'ensemble d'une comptabilité à part par le bureau : son exercice en cours. */
    JsonNode overviewOf(long bookId) throws Exception {
        return ok(mvc.perform(in(get(URL), bookId).with(bureau())));
    }

    /** Le bureau y crée les comptes et natures de départ. */
    JsonNode defaultsIn(long bookId) throws Exception {
        return ok(send(in(post(URL + "/defaults"), bookId), bureau(), null));
    }

    /** Le bureau y ouvre son premier exercice. */
    long openExerciseIn(long bookId, String startDate) throws Exception {
        return ok(send(in(post(URL + "/exercises"), bookId), bureau(), Map.of("startDate", startDate))).get("exercise").get("id").asLong();
    }

    /** Le bureau y enregistre une écriture ; rend son identifiant. */
    long addIn(long bookId, Map<String, Object> body) throws Exception {
        send(in(post(URL + "/entries"), bookId), bureau(), body).andExpect(status().isOk());
        return lastEntry();
    }

    /** Le bureau joint une petite photo (JPEG) à une écriture, en s'adressant à cette comptabilité. */
    ResultActions uploadTicketIn(long bookId, long entryId) throws Exception {
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12};
        return mvc.perform(multipart(URL + "/entries/" + entryId + "/attachments").file(new MockMultipartFile("file", "ticket.jpg", "image/jpeg", jpeg))
                .param("bookId", String.valueOf(bookId)).with(bureau()).with(csrf()));
    }

    // ===== Rattachements, sauvegarde, classeur, état de la base =====

    static JsonNode scope(JsonNode overview, String name) {
        return byName(overview.get("scopes"), name);
    }

    static long scopeId(JsonNode overview, String name) {
        return scope(overview, name).get("id").asLong();
    }

    /** Le bureau ajoute un rattachement à la principale ; rend son identifiant. */
    long addScope(String name) throws Exception {
        return scopeId(ok(send(post(URL + "/scopes"), bureau(), Map.of("name", name))), name);
    }

    int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    /** Fichier de sauvegarde, tel qu'un administrateur l'exporte. */
    ObjectNode backup() throws Exception {
        return (ObjectNode) json.readTree(mvc.perform(post("/api/backup/export").with(admin()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    /** Un administrateur importe ce fichier de sauvegarde. */
    void restore(JsonNode file) throws Exception {
        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(file.toString()))
                .andExpect(status().isOk());
    }

    /** Classeur Excel rendu au bureau par cette demande d'export. */
    byte[] excel(MockHttpServletRequestBuilder export) throws Exception {
        return mvc.perform(export.with(bureau()).with(csrf())).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
    }

    /** Texte de la cellule de cette colonne dans chaque ligne d'une feuille (vide : cellule absente). */
    static List<String> cells(Sheet sheet, int column) {
        List<String> cells = new ArrayList<>();
        for (Row row : sheet) {
            cells.add(row.getCell(column) == null ? "" : row.getCell(column).toString());
        }
        return cells;
    }

    /** Première ligne d'une feuille qui porte ce texte en première cellule, après la ligne qui porte cet en-tête. */
    static Row rowAfter(Sheet sheet, String header, String title) {
        boolean inside = false;
        for (Row row : sheet) {
            String first = row.getCell(0) == null ? "" : row.getCell(0).toString();
            if (inside && title.equals(first)) {
                return row;
            }
            inside = inside || header.equals(first);
        }
        throw new AssertionError("ligne « " + title + " » absente après « " + header + " » dans la feuille « " + sheet.getSheetName() + " » : "
                + cells(sheet, 0));
    }

    /** Contenu des tables de la comptabilité : pour vérifier qu'un refus n'a rien modifié. */
    String accountingState() {
        StringBuilder all = new StringBuilder();
        for (String table : List.of("accounting_books", "accounting_accounts", "accounting_categories", "accounting_scopes",
                "accounting_payment_modes", "accounting_exercises", "accounting_entries", "accounting_attachments",
                "accounting_gym_forecast", "accounting_gym_salary_rates")) {
            all.append(table).append(jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id")).append('\n');
        }
        return all.toString();
    }
}
