package asso.gestion.member;

import asso.gestion.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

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
 * Administration › Comptes, « Membres » : désactiver ou réactiver un membre, transférer ce dont il a la charge, le
 * remplacer par un nouvel arrivant, le supprimer ({@code /api/admin/members}).
 * <ul>
 *   <li>réservé aux administrateurs (profil affiché) ; chaque action est une seule action de l'Historique, annulable ;</li>
 *   <li>un transfert passe <b>tout</b> — tâches de la saison, faites ou non, événements, « À faire » non faits — ou
 *       rien, et ne touche ni une autre saison ni un champ qui cite deux noms ;</li>
 *   <li>rien n'est jamais perdu : ni tâche sans responsable, ni présence effacée.</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class MemberAdminTests extends MemberTestSupport {

    private static final String ROUTE = "/api/admin/members";

    private long alix;
    private long bertille;
    private long guest;
    private long event;
    private long doneTask;
    private long openTask;
    private long todo;
    private long doneTodo;

    /** Alix a la charge de deux tâches (une faite), d'un événement et de deux « À faire » (un fait) ; elle était présente. */
    private void charge() throws Exception {
        alix = addMember("Alix", "MEMBRE");
        bertille = addMember("Bertille", "MEMBRE");
        guest = addMember("Renfort d'un jour", "BENEVOLE");
        event = addEvent("Loto d'essai", "Alix");
        doneTask = read(send(post("/api/tasks"), membre(), task(event, "Réserver la salle", "Alix", "Fait")).andExpect(status().isOk()))
                .get("id").asLong();
        openTask = addTask(event, "Commander les lots", "Alix");
        todo = addTodo("Acheter les lots", "Alix");
        doneTodo = read(send(post("/api/todos"), membre(), todo("Ranger la salle", "Alix", true)).andExpect(status().isOk()))
                .get("id").asLong();
        attend(alix, event, "Présent");
    }

    @Test
    void onlyAdministratorsReachTheseActionsAndTheListSaysWhatEachMemberHolds() throws Exception {
        charge();
        jdbc.update("INSERT INTO app_users (username, display_name) VALUES ('alix.martin@association.example', 'Alix Martin')");
        jdbc.update("INSERT INTO user_member_links (username, member_name, person_id, admin_confirmed) "
                + "VALUES ('alix.martin@association.example', 'Alix', ?, TRUE)", alix);
        jdbc.update("INSERT INTO app_users (username, display_name) VALUES ('alix.devine@association.example', 'Alix Devine')");
        jdbc.update("INSERT INTO app_users (username, display_name) VALUES ('tresorerie@association.example', 'La trésorière')");
        jdbc.update("INSERT INTO user_member_links (username, member_name, person_id, admin_confirmed) "
                + "VALUES ('tresorerie@association.example', 'Bertille', ?, TRUE)", bertille);
        jdbc.update("INSERT INTO app_users (username, display_name, hidden) VALUES ('alix.ancien@association.example', 'Alix Ancien', TRUE)");
        jdbc.update("INSERT INTO user_member_links (username, member_name, person_id, admin_confirmed) "
                + "VALUES ('alix.ancien@association.example', 'Alix', ?, TRUE)", alix);
        List<String> before = state();
        int changes = changes();

        List<Supplier<AbstractMockHttpServletRequestBuilder<?>>> writes = List.of(
                () -> put(ROUTE + "/" + alix + "/inactive").contentType(MediaType.APPLICATION_JSON).content("{\"inactive\":true}"),
                () -> post(ROUTE + "/" + alix + "/transfer").contentType(MediaType.APPLICATION_JSON).content("{\"toMemberId\":" + bertille + "}"),
                () -> post(ROUTE + "/" + alix + "/replace").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Daphné\"}"),
                () -> delete(ROUTE + "/" + bertille));

        // Sans connexion
        mvc.perform(get(ROUTE)).andExpect(status().isUnauthorized());
        for (var write : writes) {
            mvc.perform(write.get().with(csrf())).andExpect(status().isUnauthorized());
        }
        // Simple membre, bureau : ni lecture ni écriture
        for (RequestPostProcessor who : List.of(membre(), bureau())) {
            mvc.perform(get(ROUTE).with(who)).andExpect(status().isForbidden());
            for (var write : writes) {
                mvc.perform(write.get().with(who).with(csrf())).andExpect(status().isForbidden());
            }
        }
        // Administrateur sans jeton CSRF
        for (var write : writes) {
            mvc.perform(write.get().with(admin())).andExpect(status().isForbidden());
        }
        // Administrateur en « Vue : Bureau », puis en « Vue comme une personne » : le profil affiché décide
        MockHttpSession session = new MockHttpSession();
        var login = oidcLogin().idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        mvc.perform(get("/api/me").session(session).with(login)).andExpect(status().isOk());
        mvc.perform(get(ROUTE).session(session)).andExpect(status().isOk());
        for (String view : List.of("{\"profile\":\"BUREAU\"}", "{\"profile\":\"MEMBRE\",\"username\":\"alix.martin@association.example\"}")) {
            mvc.perform(post("/api/me/view-as").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(view))
                    .andExpect(status().isOk());
            mvc.perform(get(ROUTE).session(session)).andExpect(status().isForbidden());
            for (var write : writes) {
                mvc.perform(write.get().session(session).with(csrf())).andExpect(status().isForbidden());
            }
        }
        assertEquals(before, state(), "aucun refus n'a rien changé");
        assertEquals(changes, changes(), "ni rien inscrit dans l'Historique");

        // Administrateur : les membres de la saison d'aujourd'hui (pas les participants), ce dont chacun a la charge, son compte
        JsonNode list = read(mvc.perform(get(ROUTE).with(admin())).andExpect(status().isOk()));
        assertEquals(season, list.get("seasonId").asLong());
        assertFalse(list.get("seasonLabel").asText().isBlank());
        assertNull(line(list, guest), "un participant supplémentaire n'est pas un membre");
        JsonNode hers = line(list, alix);
        assertEquals("Alix", hers.get("name").asText());
        assertFalse(hers.get("inactive").asBoolean());
        assertEquals(2, hers.get("tasks").asInt());
        assertEquals(1, hers.get("openTasks").asInt());
        // Tâche annulée : comptée dans sa charge, mais plus à faire
        jdbc.update("UPDATE planning_tasks SET status = 'Annulé' WHERE id = ?", openTask);
        JsonNode cancelled = line(read(mvc.perform(get(ROUTE).with(admin())).andExpect(status().isOk())), alix);
        assertEquals(2, cancelled.get("tasks").asInt());
        assertEquals(0, cancelled.get("openTasks").asInt(), "une tâche annulée n'est plus à faire");
        jdbc.update("UPDATE planning_tasks SET status = 'À faire' WHERE id = ?", openTask);
        assertEquals(1, hers.get("events").asInt());
        assertEquals(1, hers.get("todos").asInt(), "seuls les « À faire » non faits sont à sa charge");
        assertEquals(1, hers.get("attendances").asInt());
        assertEquals("[\"Alix Martin\"]", hers.get("accounts").toString(), "compte relié à sa personne ; ni le compte retiré, ni un compte non relié qui porte son nom");
        JsonNode other = line(list, bertille);
        assertEquals(0, other.get("tasks").asInt() + other.get("events").asInt() + other.get("todos").asInt() + other.get("attendances").asInt());
        assertEquals("[\"La trésorière\"]", other.get("accounts").toString(), "compte relié par un administrateur");
        int members = jdbc.queryForObject("SELECT COUNT(*) FROM members WHERE season_id = ? AND category = 'MEMBRE'", Integer.class, season);
        assertEquals(members, list.get("members").size());
        assertEquals(before, state(), "la lecture ne change rien");
    }

    @Test
    void deactivatingKeepsEverythingAndIsUndone() throws Exception {
        charge();
        List<String> before = state();
        int changes = changes();

        JsonNode list = read(send(put(ROUTE + "/" + alix + "/inactive"), admin(), "{\"inactive\":true}").andExpect(status().isOk()));
        assertTrue(line(list, alix).get("inactive").asBoolean());
        assertEquals(2, line(list, alix).get("tasks").asInt(), "elle garde ce dont elle a la charge");
        assertEquals(alix, list.get("members").get(list.get("members").size() - 1).get("id").asLong(), "les membres désactivés en dernier");
        assertTrue(inactive(alix));
        assertEquals(changes + 1, changes());
        assertEquals("Désactivation du membre « Alix »", lastChangeLabel());
        List<String> after = state();
        assertEquals(before.size(), after.size());
        assertEquals(1, differences(before, after), "seul son état a changé : ni tâche, ni présence, ni « À faire »");

        // Redemander le même état : rien de plus dans l'Historique
        send(put(ROUTE + "/" + alix + "/inactive"), admin(), "{\"inactive\":true}").andExpect(status().isOk());
        assertEquals(changes + 1, changes());
        // Demande sans état : refusée
        send(put(ROUTE + "/" + alix + "/inactive"), admin(), "{}").andExpect(status().isBadRequest());

        // Son auteur l'annule par la flèche « Annuler »
        JsonNode last = read(mvc.perform(get("/api/my-changes/last").with(admin())).andExpect(status().isOk()));
        assertEquals("Désactivation du membre « Alix »", last.get("label").asText());
        send(post("/api/my-changes/" + last.get("id").asLong() + "/undo"), admin(), null).andExpect(status().isOk());
        assertEquals(before, state());

        // Réactivation, annulée cette fois depuis l'Historique
        jdbc.update("UPDATE members SET inactive = TRUE WHERE id = ?", alix);
        list = read(send(put(ROUTE + "/" + alix + "/inactive"), admin(), "{\"inactive\":false}").andExpect(status().isOk()));
        assertFalse(line(list, alix).get("inactive").asBoolean());
        assertEquals("Réactivation du membre « Alix »", lastChangeLabel());
        send(post("/api/changes/" + jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class) + "/undo"), admin(), null)
                .andExpect(status().isOk());
        assertTrue(inactive(alix));
        jdbc.update("UPDATE members SET inactive = FALSE WHERE id = ?", alix);

        // Ce qui n'est pas un membre de la saison d'aujourd'hui
        int refused = changes();
        send(put(ROUTE + "/" + guest + "/inactive"), admin(), "{\"inactive\":true}").andExpect(status().isBadRequest());
        send(put(ROUTE + "/999999/inactive"), admin(), "{\"inactive\":true}").andExpect(status().isNotFound());
        long next = read(send(post("/api/seasons/next"), admin(), null).andExpect(status().isOk())).get("id").asLong();
        long nextAlix = jdbc.queryForObject("SELECT id FROM members WHERE season_id = ? AND name = 'Alix'", Long.class, next);
        refused = changes();
        String refusal = message(send(put(ROUTE + "/" + nextAlix + "/inactive"), admin(), "{\"inactive\":true}").andExpect(status().isBadRequest()));
        assertTrue(refusal.contains("saison en cours"), refusal);
        // Sa fiche est ouverte par quelqu'un d'autre
        mvc.perform(put("/api/locks/member/" + alix).with(user("marie").roles("MEMBRE")).with(csrf())).andExpect(status().isOk());
        send(put(ROUTE + "/" + alix + "/inactive"), admin(), "{\"inactive\":true}").andExpect(status().isConflict());
        assertFalse(inactive(alix));
        assertFalse(inactive(nextAlix));
        assertEquals(refused, changes());
    }

    @Test
    void aTransferMovesTheWholeChargeOrNothing() throws Exception {
        charge();
        // Le même nom, autrement écrit ; un champ qui cite deux noms ; une autre saison
        jdbc.update("UPDATE planning_tasks SET responsible = ' alix ' WHERE id = ?", openTask);
        jdbc.update("UPDATE association_events SET global_responsible = 'ALIX' WHERE id = ?", event);
        long shared = addTask(event, "Installer les tables", "Alix et Bertille");
        long next = read(send(post("/api/seasons/next"), admin(), null).andExpect(status().isOk())).get("id").asLong();
        long elsewhere = jdbc.queryForObject("SELECT MIN(t.id) FROM planning_tasks t JOIN association_events e ON e.id = t.event_id "
                + "WHERE e.season_id = ?", Long.class, next);
        jdbc.update("UPDATE planning_tasks SET responsible = 'Alix' WHERE id = ?", elsewhere);
        long nextBertille = jdbc.queryForObject("SELECT id FROM members WHERE season_id = ? AND name = 'Bertille'", Long.class, next);
        // (préparer la saison suivante retire les « À faire » déjà faits : celui d'Alix est refait)
        doneTodo = read(send(post("/api/todos"), membre(), todo("Ranger la salle", "Alix", true)).andExpect(status().isOk())).get("id").asLong();
        long idle = addMember("Camille", "MEMBRE");
        long gone = addMember("Daphné", "MEMBRE");
        jdbc.update("UPDATE members SET inactive = TRUE WHERE id = ?", gone);
        List<String> before = state();
        int changes = changes();

        // Refus : rien à faire de ces demandes
        for (String body : List.of("{}", "{\"toMemberId\":" + alix + "}", "{\"toMemberId\":" + gone + "}", "{\"toMemberId\":" + guest + "}",
                "{\"toMemberId\":" + nextBertille + "}", "{\"toMemberId\":999999}")) {
            String refusal = message(send(post(ROUTE + "/" + alix + "/transfer"), admin(), body).andExpect(status().isBadRequest()));
            assertFalse(refusal.isBlank(), body);
        }
        String nothing = message(send(post(ROUTE + "/" + idle + "/transfer"), admin(), "{\"toMemberId\":" + bertille + "}")
                .andExpect(status().isBadRequest()));
        assertTrue(nothing.contains("rien"), nothing);
        // Une tâche concernée est ouverte par quelqu'un d'autre
        mvc.perform(put("/api/locks/task/" + openTask).with(user("marie").roles("MEMBRE")).with(csrf())).andExpect(status().isOk());
        send(post(ROUTE + "/" + alix + "/transfer"), admin(), "{\"toMemberId\":" + bertille + "}").andExpect(status().isConflict());
        mvc.perform(delete("/api/locks/task/" + openTask).with(user("marie").roles("MEMBRE")).with(csrf())).andExpect(status().is2xxSuccessful());
        // La dernière écriture échoue : rien n'est transféré
        jdbc.execute("ALTER TABLE todo_items ADD CONSTRAINT refuse_bertille CHECK (responsible <> 'Bertille')");
        failed(post(ROUTE + "/" + alix + "/transfer"), "{\"toMemberId\":" + bertille + "}");
        jdbc.execute("ALTER TABLE todo_items DROP CONSTRAINT refuse_bertille");
        assertEquals(before, state(), "aucun refus n'a rien changé");
        assertEquals(changes, changes(), "ni rien inscrit dans l'Historique");

        // Le transfert : tout, en une action
        JsonNode list = read(send(post(ROUTE + "/" + alix + "/transfer"), admin(), "{\"toMemberId\":" + bertille + "}").andExpect(status().isOk()));
        assertEquals("Bertille", taskResponsible(doneTask), "les tâches faites aussi");
        assertEquals("Bertille", taskResponsible(openTask));
        assertEquals("Bertille", eventResponsible(event));
        assertEquals("Bertille", todoResponsible(todo));
        assertEquals("Alix", todoResponsible(doneTodo), "un « À faire » fait garde le nom de qui l'a fait");
        assertEquals("Alix et Bertille", taskResponsible(shared));
        assertEquals("Alix", taskResponsible(elsewhere), "une autre saison n'est pas touchée");
        assertFalse(inactive(alix), "transférer ne désactive pas");
        assertEquals("Présent", attendance(alix, event), "ses présences restent les siennes");
        assertNull(attendance(bertille, event));
        assertEquals(changes + 1, changes());
        assertEquals("Transfert de la charge de « Alix » à « Bertille »", lastChangeLabel());
        assertEquals(0, line(list, alix).get("tasks").asInt() + line(list, alix).get("events").asInt() + line(list, alix).get("todos").asInt());
        assertEquals(2, line(list, bertille).get("tasks").asInt());
        assertEquals(1, line(list, bertille).get("events").asInt());
        assertEquals(1, line(list, bertille).get("todos").asInt());

        // Annulé depuis l'Historique : tout revient, à la lettre près
        send(post("/api/changes/" + jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class) + "/undo"), admin(), null)
                .andExpect(status().isOk());
        assertEquals(before, state());
    }

    @Test
    void aNewcomerTakesThePlaceAndTheChargeOfTheFormerMember() throws Exception {
        charge();
        jdbc.update("INSERT INTO app_users (username, display_name) VALUES ('compte@association.example', 'Compte relié')");
        jdbc.update("INSERT INTO user_member_links (username, member_name, person_id, admin_confirmed) "
                + "VALUES ('compte@association.example', 'Alix', ?, TRUE)", alix);
        List<String> before = state();
        int changes = changes();
        int members = jdbc.queryForObject("SELECT COUNT(*) FROM members", Integer.class);

        // Nom vide, réservé, ou déjà porté dans la saison (membre, participant, elle-même) : rien n'est créé
        for (String name : List.of("", "   ", "All", "à définir", " bertille ", "RENFORT D'UN JOUR", "alix")) {
            String refusal = message(send(post(ROUTE + "/" + alix + "/replace"), admin(), "{\"name\":\"" + name + "\"}")
                    .andExpect(status().isBadRequest()));
            assertFalse(refusal.isBlank(), name);
        }
        send(post(ROUTE + "/" + alix + "/replace"), admin(), "{}").andExpect(status().isBadRequest());
        send(post(ROUTE + "/" + guest + "/replace"), admin(), "{\"name\":\"Daphné\"}").andExpect(status().isBadRequest());
        // La dernière écriture échoue : ni nouvel arrivant, ni transfert, ni désactivation
        jdbc.execute("ALTER TABLE todo_items ADD CONSTRAINT refuse_daphne CHECK (responsible <> 'Daphné')");
        failed(post(ROUTE + "/" + alix + "/replace"), "{\"name\":\"Daphné\"}");
        jdbc.execute("ALTER TABLE todo_items DROP CONSTRAINT refuse_daphne");
        assertEquals(before, state(), "aucun refus n'a rien changé");
        assertEquals(changes, changes());

        JsonNode list = read(send(post(ROUTE + "/" + alix + "/replace"), admin(), "{\"name\":\"  Daphné \"}").andExpect(status().isOk()));
        long daphne = jdbc.queryForObject("SELECT id FROM members WHERE season_id = ? AND name = 'Daphné'", Long.class, season);
        assertEquals(members + 1, jdbc.queryForObject("SELECT COUNT(*) FROM members", Integer.class));
        assertEquals("MEMBRE", jdbc.queryForObject("SELECT category FROM members WHERE id = ?", String.class, daphne));
        assertFalse(inactive(daphne));
        assertEquals(jdbc.queryForObject("SELECT display_order FROM members WHERE id = ?", Integer.class, alix),
                jdbc.queryForObject("SELECT display_order FROM members WHERE id = ?", Integer.class, daphne), "à la place de l'ancienne dans la liste");
        assertTrue(inactive(alix), "l'ancienne est désactivée");
        assertEquals("Daphné", taskResponsible(doneTask));
        assertEquals("Daphné", taskResponsible(openTask));
        assertEquals("Daphné", eventResponsible(event));
        assertEquals("Daphné", todoResponsible(todo));
        assertEquals("Alix", todoResponsible(doneTodo));
        assertEquals("Présent", attendance(alix, event), "ses présences passées restent les siennes");
        assertNull(attendance(daphne, event), "la nouvelle n'hérite d'aucune présence");
        assertEquals("Alix", jdbc.queryForObject("SELECT member_name FROM user_member_links WHERE username = 'compte@association.example'",
                String.class), "le compte de l'ancienne reste le sien");
        assertEquals(alix, jdbc.queryForObject("SELECT person_id FROM user_member_links WHERE username = 'compte@association.example'",
                Long.class), "relié à la même personne, pas au nouvel arrivant");
        assertEquals(changes + 1, changes());
        assertEquals("Remplacement du membre « Alix » par « Daphné »", lastChangeLabel());
        assertEquals(2, line(list, daphne).get("tasks").asInt());
        assertTrue(line(list, alix).get("inactive").asBoolean());

        // Annulé depuis l'Historique : la nouvelle n'existe plus, l'ancienne retrouve sa charge et son état
        send(post("/api/changes/" + jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class) + "/undo"), admin(), null)
                .andExpect(status().isOk());
        assertEquals(before, state());

        // Un membre déjà désactivé, ou qui n'a la charge de rien, se remplace de même
        jdbc.update("UPDATE members SET inactive = TRUE WHERE id = ?", bertille);
        send(post(ROUTE + "/" + bertille + "/replace"), admin(), "{\"name\":\"Élise\"}").andExpect(status().isOk());
        assertTrue(inactive(bertille));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM members WHERE season_id = ? AND name = 'Élise' AND inactive = FALSE",
                Integer.class, season));
    }

    @Test
    void onlyAMemberAddedByMistakeIsDeleted() throws Exception {
        charge();
        List<String> before = state();
        int changes = changes();

        // Elle a la charge de quelque chose : le refus dit quoi
        String refusal = message(send(delete(ROUTE + "/" + alix), admin(), null).andExpect(status().isBadRequest()));
        assertTrue(refusal.contains("2 tâches") && refusal.contains("1 événement") && refusal.contains("À faire"), refusal);
        // Plus de charge, mais une présence notée
        send(post(ROUTE + "/" + alix + "/transfer"), admin(), "{\"toMemberId\":" + bertille + "}").andExpect(status().isOk());
        List<String> transferred = state();
        refusal = message(send(delete(ROUTE + "/" + alix), admin(), null).andExpect(status().isBadRequest()));
        assertTrue(refusal.contains("présence"), refusal);
        send(delete(ROUTE + "/" + guest), admin(), null).andExpect(status().isBadRequest());
        send(delete(ROUTE + "/999999"), admin(), null).andExpect(status().isNotFound());
        assertEquals(transferred, state());
        assertEquals(changes + 1, changes());

        // Ajoutée par erreur : ni charge (un « À faire » fait ne compte pas), ni présence notée (une présence remise à « — » non plus)
        attend(alix, event, "");
        int noted = changes();
        JsonNode list = read(send(delete(ROUTE + "/" + alix), admin(), null).andExpect(status().isOk()));
        assertNull(line(list, alix));
        assertFalse(exists(alix));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM member_attendances WHERE member_id = ?", Integer.class, alix));
        assertEquals("Alix", todoResponsible(doneTodo));
        assertEquals(noted + 1, changes());
        assertEquals("Suppression du membre « Alix »", lastChangeLabel());

        // Annulée depuis l'Historique : elle revient, avec sa ligne de présence
        send(post("/api/changes/" + jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class) + "/undo"), admin(), null)
                .andExpect(status().isOk());
        assertTrue(exists(alix));
        assertEquals("", attendance(alix, event));
        assertEquals(before.size(), state().size());
    }

    @Test
    void theBackupCarriesTheStateAndAFileFromBeforeMakesEveryoneActive() throws Exception {
        charge();
        jdbc.update("UPDATE members SET inactive = TRUE WHERE id = ?", alix);
        String exported = mvc.perform(post("/api/backup/export").with(admin()).with(csrf())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        // Fichier d'aujourd'hui : l'état est rendu
        jdbc.update("UPDATE members SET inactive = FALSE");
        send(post("/api/backup/import"), admin(), exported).andExpect(status().isOk());
        assertTrue(inactive(alix));
        assertFalse(inactive(bertille));

        // Fichier d'avant cette version (sans la colonne) : tous les membres sont actifs
        JsonNode file = json.readTree(exported);
        file.get("tables").get("members").forEach(row -> ((ObjectNode) row).remove("inactive"));
        send(post("/api/backup/import"), admin(), json.writeValueAsString(file)).andExpect(status().isOk());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM members WHERE inactive = TRUE", Integer.class));
        assertTrue(exists(alix));
        assertEquals("Alix", taskResponsible(openTask));
    }

    // ------------------------------------------------------------------------------------------------

    /** Ligne d'un membre dans la liste rendue ; absente : {@code null}. */
    private static JsonNode line(JsonNode list, long member) {
        List<JsonNode> lines = new ArrayList<>();
        list.get("members").forEach(lines::add);
        return lines.stream().filter(l -> l.get("id").asLong() == member).findFirst().orElse(null);
    }

    private static int differences(List<String> before, List<String> after) {
        int n = 0;
        for (int i = 0; i < before.size(); i++) {
            n += before.get(i).equals(after.get(i)) ? 0 : 1;
        }
        return n;
    }

    /** Écriture d'un administrateur qui échoue en cours de route (contrainte de la base) : erreur, jamais un succès. */
    private void failed(AbstractMockHttpServletRequestBuilder<?> request, String body) {
        int status;
        try {
            status = send(request, admin(), body).andReturn().getResponse().getStatus();
        } catch (Exception thrown) {
            return;
        }
        assertTrue(status >= 400, "l'écriture aurait dû échouer : " + status);
    }
}
