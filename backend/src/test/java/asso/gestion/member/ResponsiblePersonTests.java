package asso.gestion.member;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Responsables désignés par l'identité de la personne du membre choisi (V67) : responsable d'une tâche, responsable
 * global d'un événement, responsable d'un « À faire », référent d'une entrée de l'Administratif et d'une fiche de la fête.
 * <ul>
 *   <li>le choix dans la liste enregistre l'identité du membre et son nom (le nom découle de l'identité) ; une personne
 *       qui n'est pas membre de la saison de l'élément est refusée ; « À définir » : aucune identité ; un nom seul
 *       n'est jamais rapproché d'un membre ;</li>
 *   <li>recopies, renommage, transfert, remplacement et « Annuler » gardent l'identité avec le nom ;</li>
 *   <li>conversion unique des responsables déjà enregistrés ({@link ResponsiblePersonConversion}) : nom exact d'un
 *       unique membre de la même saison, une fois, retour arrière et import d'une sauvegarde d'avant V67 compris.</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class ResponsiblePersonTests extends MemberTestSupport {

    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");

    /** Colonnes du nom et de l'identité du responsable, par table. */
    private static final Map<String, String> COLUMNS = Map.of(
            "planning_tasks", "responsible, responsible_person_id",
            "association_events", "global_responsible, global_responsible_person_id",
            "todo_items", "responsible, responsible_person_id",
            "admin_accounts", "administrator, administrator_person_id",
            "festival_admin_entries", "administrator, administrator_person_id");

    @Autowired private ResponsiblePersonConversion conversion;

    @Test
    void theChosenMemberIsRecordedByThePersonOfTheMemberAndANameAloneIsNeverMatched() throws Exception {
        long monique = memberId(season, "Monique");
        long moniquePerson = person(monique);
        long alix = addMember("Alix", "MEMBRE");
        long alixPerson = person(alix);
        // Personne qui n'est membre que d'une autre saison (la suivante)
        long next = read(send(post("/api/seasons/next"), admin(), null).andExpect(status().isOk())).get("id").asLong();
        long zelie = read(send(post("/api/members").param("seasonId", String.valueOf(next)), bureau(),
                "{\"name\":\"Zélie\",\"category\":\"MEMBRE\"}").andExpect(status().isOk())).get("id").asLong();
        long elsewhere = person(zelie);
        String date = LocalDate.now().plusDays(20).toString();

        // Événement : le responsable global choisi dans la liste ; le nom enregistré est celui du membre
        JsonNode event = read(send(post("/api/events").param("template", "aucun"), bureau(), "{\"name\":\"Kermesse\",\"dateJ\":\""
                + date + "\",\"globalResponsible\":\"Autre nom\",\"globalResponsiblePersonId\":" + alixPerson
                + ",\"trackAttendance\":true}").andExpect(status().isOk()));
        long ev = event.get("id").asLong();
        assertEquals(alixPerson, event.get("globalResponsiblePersonId").asLong());
        assertEquals("Alix", event.get("globalResponsible").asText(), "le nom découle de l'identité");
        assertEquals("Alix|" + alixPerson, responsible("association_events", ev));
        String refused = message(send(put("/api/events/" + ev), bureau(), eventBody("Kermesse", date, "Zélie", elsewhere))
                .andExpect(status().isBadRequest()));
        assertTrue(refused.contains("n'est pas un membre de la saison"), refused);
        assertEquals("Alix|" + alixPerson, responsible("association_events", ev), "refus : rien n'a changé");
        send(put("/api/events/" + ev), bureau(), eventBody("Kermesse", date, "Alix", moniquePerson)).andExpect(status().isOk());
        assertEquals("Monique|" + moniquePerson, responsible("association_events", ev));
        // Nom seul (ancien onglet, appel direct) : jamais rapproché d'un membre ; le même nom garde l'identité
        send(put("/api/events/" + ev), bureau(), eventBody("Kermesse", date, "Monique", null)).andExpect(status().isOk());
        assertEquals("Monique|" + moniquePerson, responsible("association_events", ev), "responsable inchangé");
        send(put("/api/events/" + ev), bureau(), eventBody("Kermesse", date, "Alix", null)).andExpect(status().isOk());
        assertEquals("Alix|null", responsible("association_events", ev), "nom seul : aucune identité");
        send(put("/api/events/" + ev), bureau(), eventBody("Kermesse", date, "À définir", null)).andExpect(status().isOk());
        assertEquals("À définir|null", responsible("association_events", ev));

        // Tâche : création, changement de responsable, statut changé par un ancien onglet, nom seul, « À définir »
        JsonNode created = read(send(post("/api/tasks"), membre(), taskBody(ev, "Tenir la buvette", "Monique ", moniquePerson, "À faire"))
                .andExpect(status().isOk()));
        long task = created.get("id").asLong();
        assertEquals(moniquePerson, created.get("responsiblePersonId").asLong());
        assertEquals("Monique|" + moniquePerson, responsible("planning_tasks", task));
        send(put("/api/tasks/" + task), membre(), taskBody(ev, "Tenir la buvette", "Monique", alixPerson, "À faire")).andExpect(status().isOk());
        assertEquals("Alix|" + alixPerson, responsible("planning_tasks", task));
        send(put("/api/tasks/" + task), membre(), taskBody(ev, "Tenir la buvette", "Alix", null, "En cours")).andExpect(status().isOk());
        assertEquals("Alix|" + alixPerson, responsible("planning_tasks", task), "statut changé, responsable inchangé : identité gardée");
        for (long foreign : List.of(elsewhere, 987654L)) {
            refused = message(send(put("/api/tasks/" + task), membre(), taskBody(ev, "Tenir la buvette", "Zélie", foreign, "En cours"))
                    .andExpect(status().isBadRequest()));
            assertTrue(refused.contains("n'est pas un membre de la saison"), refused);
            refused = message(send(post("/api/tasks"), membre(), taskBody(ev, "Autre tâche", "Zélie", foreign, "À faire"))
                    .andExpect(status().isBadRequest()));
            assertTrue(refused.contains("n'est pas un membre de la saison"), refused);
        }
        assertEquals("Alix|" + alixPerson, responsible("planning_tasks", task));
        send(put("/api/tasks/" + task), membre(), taskBody(ev, "Tenir la buvette", "Monique", null, "En cours")).andExpect(status().isOk());
        assertEquals("Monique|null", responsible("planning_tasks", task), "nom seul : jamais rapproché de Monique");
        send(put("/api/tasks/" + task), membre(), taskBody(ev, "Tenir la buvette", "À définir", null, "En cours")).andExpect(status().isOk());
        assertEquals("À définir|null", responsible("planning_tasks", task));
        send(put("/api/tasks/" + task), membre(), taskBody(ev, "Tenir la buvette", "", alixPerson, "En cours")).andExpect(status().isOk());

        // Le tableau de bord porte l'identité des responsables
        JsonNode board = dashboard();
        assertEquals(alixPerson, find(board.get("tasks"), task).get("responsiblePersonId").asLong());
        assertTrue(find(board.get("events"), ev).get("globalResponsiblePersonId").isNull());
        assertTrue(find(board.get("tasks"), taskOf("Monique")).get("responsiblePersonId").isNull(), "rien n'est encore converti");

        // « À faire » (sans saison : les membres de la saison d'aujourd'hui)
        JsonNode todo = read(send(post("/api/todos"), membre(), "{\"title\":\"Acheter des gobelets\",\"responsible\":\"\","
                + "\"responsiblePersonId\":" + alixPerson + ",\"done\":false}").andExpect(status().isOk()));
        long todoId = todo.get("id").asLong();
        assertEquals(alixPerson, todo.get("responsiblePersonId").asLong());
        assertEquals("Alix|" + alixPerson, responsible("todo_items", todoId));
        JsonNode listed = read(mvc.perform(get("/api/todos").with(membre())).andExpect(status().isOk()));
        assertEquals(alixPerson, find(listed, todoId).get("responsiblePersonId").asLong());
        refused = message(send(put("/api/todos/" + todoId), membre(), todoBody("Acheter des gobelets", "Zélie", elsewhere, false))
                .andExpect(status().isBadRequest()));
        assertTrue(refused.contains("n'est pas un membre de la saison"), refused);
        send(put("/api/todos/" + todoId), membre(), todoBody("Acheter des gobelets", "Alix", null, true)).andExpect(status().isOk());
        assertEquals("Alix|" + alixPerson, responsible("todo_items", todoId), "fait, responsable inchangé : identité gardée");
        send(put("/api/todos/" + todoId), membre(), todoBody("Acheter des gobelets", "Monique", null, true)).andExpect(status().isOk());
        assertEquals("Monique|null", responsible("todo_items", todoId));
        send(put("/api/todos/" + todoId), membre(), todoBody("Acheter des gobelets", "À définir", null, false)).andExpect(status().isOk());
        assertEquals("À définir|null", responsible("todo_items", todoId));

        // Administratif : référent choisi dans la liste
        JsonNode entry = read(send(post("/api/admin-accounts"), membre(), "{\"name\":\"Banque en ligne bis\",\"administrator\":\"x\","
                + "\"administratorPersonId\":" + moniquePerson + "}").andExpect(status().isOk()));
        long entryId = entry.get("id").asLong();
        assertEquals(moniquePerson, entry.get("administratorPersonId").asLong());
        assertEquals("Monique|" + moniquePerson, responsible("admin_accounts", entryId));
        assertEquals(moniquePerson, find(dashboard().get("adminAccounts"), entryId).get("administratorPersonId").asLong());
        refused = message(send(put("/api/admin-accounts/" + entryId), membre(), adminBody("Banque en ligne bis", "Zélie", elsewhere))
                .andExpect(status().isBadRequest()));
        assertTrue(refused.contains("n'est pas un membre de la saison"), refused);
        send(put("/api/admin-accounts/" + entryId), membre(), adminBody("Banque en ligne bis", "Monique", null)).andExpect(status().isOk());
        assertEquals("Monique|" + moniquePerson, responsible("admin_accounts", entryId), "référent inchangé : identité gardée");
        send(put("/api/admin-accounts/" + entryId), membre(), adminBody("Banque en ligne bis", "Alix", null)).andExpect(status().isOk());
        assertEquals("Alix|null", responsible("admin_accounts", entryId));
        send(put("/api/admin-accounts/" + entryId), membre(), adminBody("Banque en ligne bis", null, null)).andExpect(status().isOk());
        assertEquals("null|null", responsible("admin_accounts", entryId));

        // Fête : fiche administrative
        JsonNode fiche = read(send(post("/api/festival/administrative"), admin(), "{\"name\":\"Mairie\",\"administrator\":\"\","
                + "\"administratorPersonId\":" + alixPerson + "}").andExpect(status().isOk()));
        long ficheId = fiche.get("id").asLong();
        assertEquals(alixPerson, fiche.get("administratorPersonId").asLong());
        assertEquals("Alix|" + alixPerson, responsible("festival_admin_entries", ficheId));
        refused = message(send(put("/api/festival/administrative/" + ficheId), admin(), adminBody("Mairie", "Zélie", elsewhere))
                .andExpect(status().isBadRequest()));
        assertTrue(refused.contains("n'est pas un membre de la saison"), refused);
        send(put("/api/festival/administrative/" + ficheId), admin(), adminBody("Mairie", "Monique", null)).andExpect(status().isOk());
        assertEquals("Monique|null", responsible("festival_admin_entries", ficheId));

        // Un membre désactivé ne se désigne plus, par son identité non plus
        send(put("/api/admin/members/" + alix + "/inactive"), admin(), "{\"inactive\":true}").andExpect(status().isOk());
        refused = message(send(post("/api/tasks"), membre(), taskBody(ev, "Ranger", "Alix", alixPerson, "À faire"))
                .andExpect(status().isBadRequest()));
        assertTrue(refused.contains("est désactivé"), refused);
    }

    @Test
    void copiesRenamingTransferReplacementAndUndoKeepThePersonWithTheName() throws Exception {
        long monique = memberId(season, "Monique");
        long moniquePerson = person(monique);
        long alix = addMember("Alix", "MEMBRE");
        long alixPerson = person(alix);
        String date = LocalDate.now().plusDays(20).toString();
        long ev = read(send(post("/api/events").param("template", "aucun"), bureau(), eventBody("Kermesse", date, "Alix", alixPerson))
                .andExpect(status().isOk())).get("id").asLong();
        long task = read(send(post("/api/tasks"), membre(), taskBody(ev, "Tenir la buvette", "Alix", alixPerson, "Fait"))
                .andExpect(status().isOk())).get("id").asLong();

        // Duplication d'un événement : la copie et ses tâches gardent l'identité avec le nom
        long copy = read(send(post("/api/events/" + ev + "/duplicate"), bureau(), null).andExpect(status().isOk())).get("id").asLong();
        assertEquals("Alix|" + alixPerson, responsible("association_events", copy));
        long copiedTask = jdbc.queryForObject("SELECT id FROM planning_tasks WHERE event_id = ?", Long.class, copy);
        assertEquals("Alix|" + alixPerson, responsible("planning_tasks", copiedTask));

        // Renommage : le nom suit, l'identité reste
        send(put("/api/members/" + alix), bureau(), "{\"name\":\"Alixe\",\"category\":\"MEMBRE\"}").andExpect(status().isOk());
        for (long id : List.of(task, copiedTask)) {
            assertEquals("Alixe|" + alixPerson, responsible("planning_tasks", id));
        }
        assertEquals("Alixe|" + alixPerson, responsible("association_events", ev));

        // « Annuler » (bouton de la barre du haut, puis Historique) remet le nom et l'identité d'avant
        send(put("/api/tasks/" + task), membre(), taskBody(ev, "Tenir la buvette", "Monique", moniquePerson, "Fait")).andExpect(status().isOk());
        assertEquals("Monique|" + moniquePerson, responsible("planning_tasks", task));
        send(post("/api/my-changes/" + lastChange() + "/undo"), membre(), null).andExpect(status().isOk());
        assertEquals("Alixe|" + alixPerson, responsible("planning_tasks", task), "Annuler remet aussi l'identité");
        send(put("/api/events/" + ev), bureau(), eventBody("Kermesse", date, "Monique", moniquePerson)).andExpect(status().isOk());
        long eventChange = lastChange();
        send(post("/api/changes/" + eventChange + "/undo"), admin(), null).andExpect(status().isOk());
        assertEquals("Alixe|" + alixPerson, responsible("association_events", ev));
        // L'identité est une colonne technique : l'Historique dit le changement de nom, pas le numéro de la personne
        String details = read(mvc.perform(get("/api/changes").param("limit", "10").with(admin())).andExpect(status().isOk())).toString();
        assertTrue(details.contains("responsable global"), details);
        assertFalse(details.contains("person_id"), details);

        // Participant retiré : ce qu'on lui avait confié repasse à « À définir », sans identité
        long paul = addMember("Paul", "BENEVOLE");
        long paulTask = read(send(post("/api/tasks"), membre(), taskBody(ev, "Installer les tables", "Paul", person(paul), "À faire"))
                .andExpect(status().isOk())).get("id").asLong();
        assertEquals("Paul|" + person(paul), responsible("planning_tasks", paulTask));
        send(delete("/api/members/" + paul), bureau(), null).andExpect(status().isNoContent());
        assertEquals("À définir|null", responsible("planning_tasks", paulTask));

        // Transfert : la charge passe à Monique, nom et identité
        long todo = read(send(post("/api/todos"), membre(), todoBody("Rendre les clés", "Alixe", alixPerson, false))
                .andExpect(status().isOk())).get("id").asLong();
        send(post("/api/admin/members/" + alix + "/transfer"), admin(), "{\"toMemberId\":" + monique + "}").andExpect(status().isOk());
        assertEquals("Monique|" + moniquePerson, responsible("planning_tasks", task));
        assertEquals("Monique|" + moniquePerson, responsible("planning_tasks", copiedTask));
        assertEquals("Monique|" + moniquePerson, responsible("association_events", ev));
        assertEquals("Monique|" + moniquePerson, responsible("association_events", copy));
        assertEquals("Monique|" + moniquePerson, responsible("todo_items", todo));

        // Remplacement : le nouvel arrivant est une nouvelle personne, qui reçoit la charge avec son identité
        send(post("/api/admin/members/" + monique + "/replace"), admin(), "{\"name\":\"Nadia\"}").andExpect(status().isOk());
        long nadiaPerson = person(memberId(season, "Nadia"));
        assertTrue(nadiaPerson != moniquePerson);
        assertEquals("Nadia|" + nadiaPerson, responsible("planning_tasks", task));
        assertEquals("Nadia|" + nadiaPerson, responsible("association_events", ev));
        assertEquals("Nadia|" + nadiaPerson, responsible("todo_items", todo));

        // Saison suivante : tâches et événements recopiés « À définir » (ou « All »), sans identité, comme le nom
        long next = read(send(post("/api/seasons/next"), admin(), null).andExpect(status().isOk())).get("id").asLong();
        List<String> copied = jdbc.query("SELECT t.responsible, t.responsible_person_id FROM planning_tasks t "
                + "JOIN association_events e ON e.id = t.event_id WHERE e.season_id = ?", (rs, n) -> rs.getString(1) + "|" + rs.getObject(2), next);
        assertFalse(copied.isEmpty());
        assertTrue(copied.stream().allMatch(r -> r.equals("À définir|null") || r.equals("All|null")), copied.toString());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM association_events WHERE season_id = ? "
                + "AND (global_responsible <> 'À définir' OR global_responsible_person_id IS NOT NULL)", Integer.class, next));
    }

    @Test
    void conversionGivesTheExactNameOfASingleMemberOfTheSameSeasonOnce() throws Exception {
        // Démarrage sur une base où aucun compte n'a encore ouvert l'application : rien n'est regardé ni écrit
        assertEquals(0, noted());
        assertEquals(0, conversion.convert());
        assertEquals(0, noted(), "base neuve : laissée telle que les migrations l'ont faite");
        long odileTask = jdbc.queryForObject("SELECT MIN(id) FROM planning_tasks WHERE responsible = 'Odile'", Long.class);
        assertEquals("Odile|null", responsible("planning_tasks", odileTask));

        long odile = person(memberId(season, "Odile"));
        long monique = person(memberId(season, "Monique"));
        long joel = person(memberId(season, "Joël"));
        long maelle = person(memberId(season, "Maëlle"));
        long sebastien = person(memberId(season, "Sébastien"));
        long cyril = person(memberId(season, "Cyril"));
        long forum = jdbc.queryForObject("SELECT id FROM association_events WHERE name = 'Forum des associations'", Long.class);
        long bank = jdbc.queryForObject("SELECT id FROM admin_accounts WHERE name = 'Banque en ligne'", Long.class);
        // Saison suivante (membres recopiés), puis un membre qui n'est que de la saison d'aujourd'hui
        long next = read(send(post("/api/seasons/next"), admin(), null).andExpect(status().isOk())).get("id").asLong();
        long zelie = person(addMember("Zélie", "MEMBRE"));
        long nextEvent = jdbc.queryForObject("SELECT MIN(id) FROM association_events WHERE season_id = ?", Long.class, next);
        // Homonymes dans la saison (lignes d'avant la règle du nom unique)
        jdbc.execute("ALTER TABLE members DROP CONSTRAINT uq_member_season_name");
        addRawMember("Jumeau", "MEMBRE");
        addRawMember("Jumeau", "BENEVOLE");

        // Responsables d'avant V67, écrits par leur nom seul
        long casse = rawTask(forum, "odile");
        long espaces = rawTask(forum, "Odile ");
        long inconnu = rawTask(forum, "Personne Inconnue");
        long jumeau = rawTask(forum, "Jumeau");
        long autreSaison = rawTask(nextEvent, "Zélie");
        long participant = rawTask(forum, "Cyril");
        long reserved = rawTask(forum, "All");
        long todoZelie = rawTodo("Réserver la salle", "Zélie", now());
        long todoCasse = rawTodo("Acheter du café", "monique", now());
        long fiche = rawFestival("Préfecture", "Monique", now());

        jdbc.update("INSERT INTO app_users (username, display_name) VALUES ('marie@association.example', 'Marie')");
        int converted = conversion.convert();
        assertTrue(converted > 50, "données d'exemple converties : " + converted);
        assertEquals("Odile|" + odile, responsible("planning_tasks", odileTask));
        assertEquals("Sébastien|" + sebastien, responsible("association_events", forum));
        assertEquals("Maëlle|" + maelle, responsible("admin_accounts", bank));
        assertEquals("Zélie|" + zelie, responsible("todo_items", todoZelie), "sans saison : les membres de la saison d'aujourd'hui");
        assertEquals("Monique|" + monique, responsible("festival_admin_entries", fiche));
        assertEquals("Cyril|" + cyril, responsible("planning_tasks", participant), "un participant de la saison est un membre de la saison");
        for (long untouched : List.of(casse, espaces, inconnu, jumeau, autreSaison, reserved)) {
            assertEquals("null", responsible("planning_tasks", untouched).split("\\|")[1], responsible("planning_tasks", untouched));
        }
        assertEquals("monique|null", responsible("todo_items", todoCasse));
        assertEquals(2, noted(), "passage noté (date, et plus grands identifiants des tâches et des événements)");
        assertEquals(0, conversion.convert(), "idempotente");

        // Une seule fois : un membre prend plus tard exactement le nom d'un responsable resté sans identité
        addMember("Personne Inconnue", "MEMBRE");
        send(put("/api/members/" + memberId(season, "Monique")), bureau(), "{\"name\":\"monique\",\"category\":\"MEMBRE\"}")
                .andExpect(status().isOk());
        assertEquals(0, conversion.convert());
        assertEquals("Monique|" + monique, responsible("planning_tasks", taskOf("Monique")),
                "renommage qui ne change que la casse (les tâches gardent leur nom) : l'identité reste");
        assertEquals("Personne Inconnue|null", responsible("planning_tasks", inconnu), "jamais relié à un nouveau membre de ce nom");
        assertEquals("monique|null", responsible("todo_items", todoCasse), "jamais relié à un membre renommé de ce nom");
        send(put("/api/members/" + memberId(season, "monique")), bureau(), "{\"name\":\"Monique\",\"category\":\"MEMBRE\"}")
                .andExpect(status().isOk());

        // Retour arrière : la version précédente (qui ignore l'identité) écrit après le passage — simulée en SQL
        jdbc.update("UPDATE planning_tasks SET responsible = 'Monique' WHERE id = ?", odileTask);
        jdbc.update("UPDATE association_events SET global_responsible = 'Personne Ailleurs' WHERE id = ?", forum);
        long added = rawTask(forum, "Joël");
        jdbc.update("UPDATE todo_items SET responsible = 'Monique', updated_at = ? WHERE id = ?", now(), todoZelie);
        jdbc.update("UPDATE admin_accounts SET administrator = 'Joël', updated_at = ? WHERE id = ?", now(), bank);
        jdbc.update("UPDATE festival_admin_entries SET administrator = 'Quelqu''un', updated_at = ? WHERE id = ?", now(), fiche);
        assertEquals(6, conversion.convert());
        assertEquals("Monique|" + monique, responsible("planning_tasks", odileTask), "identité devenue fausse : corrigée");
        assertEquals("Personne Ailleurs|null", responsible("association_events", forum), "identité retirée, aucun membre de ce nom");
        assertEquals("Joël|" + joel, responsible("planning_tasks", added), "ligne ajoutée par la version précédente : convertie");
        assertEquals("Monique|" + monique, responsible("todo_items", todoZelie));
        assertEquals("Joël|" + joel, responsible("admin_accounts", bank));
        assertEquals("Quelqu'un|null", responsible("festival_admin_entries", fiche));
        assertEquals("Personne Inconnue|null", responsible("planning_tasks", inconnu));
        assertEquals(0, conversion.convert());

        // Sauvegarde : le passage ne voyage pas avec elle
        String exported = read(send(post("/api/backup/export"), admin(), null).andExpect(status().isOk())).toString();
        assertFalse(exported.contains(ResponsiblePersonConversion.CONVERTED_AT), exported.length() + " caractères");
        assertFalse(exported.contains(ResponsiblePersonConversion.CONVERTED_IDS));

        // Sauvegarde récente : rien n'est converti, ni à l'import ni au démarrage suivant
        JsonNode recent = json.readTree(exported);
        for (JsonNode row : recent.get("tables").get("planning_tasks")) {
            if (row.get("id").asLong() == odileTask) {
                ((ObjectNode) row).putNull("responsible_person_id");
            }
        }
        send(post("/api/backup/import"), admin(), recent.toString()).andExpect(status().isOk());
        assertEquals("Monique|null", responsible("planning_tasks", odileTask), "fichier récent : laissé tel quel");
        assertEquals("Joël|" + joel, responsible("planning_tasks", added));
        assertEquals(0, conversion.convert());
        assertEquals("Monique|null", responsible("planning_tasks", odileTask));

        // Sauvegarde d'avant V67 (sans les colonnes de l'identité) : ses responsables sont convertis, une fois
        JsonNode legacy = json.readTree(exported);
        COLUMNS.forEach((table, columns) -> {
            for (JsonNode row : legacy.get("tables").get(table)) {
                ((ObjectNode) row).remove(columns.split(", ")[1]);
            }
        });
        send(post("/api/backup/import"), admin(), legacy.toString()).andExpect(status().isOk());
        assertEquals("Monique|" + monique, responsible("planning_tasks", odileTask));
        assertEquals("Joël|" + joel, responsible("planning_tasks", added));
        assertEquals("Personne Ailleurs|null", responsible("association_events", forum));
        assertEquals("Monique|" + monique, responsible("todo_items", todoZelie));
        assertEquals("Joël|" + joel, responsible("admin_accounts", bank));
        assertEquals("Personne Inconnue|" + person(memberId(season, "Personne Inconnue")), responsible("planning_tasks", inconnu),
                "le fichier ne portait pas l'identité : le nom exact la donne");
        assertEquals("odile|null", responsible("planning_tasks", casse));
        assertEquals(0, conversion.convert(), "le contenu importé n'est plus regardé aux démarrages suivants");
    }

    // ----- Aides

    @Test
    void anActionRecordedBeforeThePersonColumnStillUndoesOnceItIsConverted() throws Exception {
        long alix = addMember("Alix", "MEMBRE");
        long monique = memberId(season, "Monique");
        String date = LocalDate.now().plusDays(20).toString();
        long ev = read(send(post("/api/events").param("template", "aucun"), bureau(), eventBody("Kermesse", date, "Alix", person(alix)))
                .andExpect(status().isOk())).get("id").asLong();
        long task = read(send(post("/api/tasks"), membre(), taskBody(ev, "Tenir la buvette", "Alix", person(alix), "À faire"))
                .andExpect(status().isOk())).get("id").asLong();
        send(put("/api/tasks/" + task), membre(), taskBody(ev, "Tenir la buvette", "Monique", person(monique), "À faire"))
                .andExpect(status().isOk());
        long change = lastChange();
        // Action enregistrée par une version d'avant V67 : ses états ne portent pas l'identité, que la conversion a posée
        // depuis sur la ligne (hors de l'Historique)
        jdbc.query("SELECT id, before_json, after_json FROM change_log_row WHERE change_id = ? AND table_name = 'planning_tasks'",
                rs -> {
                    ObjectNode before = (ObjectNode) json.readTree(rs.getString("before_json"));
                    ObjectNode after = (ObjectNode) json.readTree(rs.getString("after_json"));
                    before.remove("responsible_person_id");
                    after.remove("responsible_person_id");
                    jdbc.update("UPDATE change_log_row SET before_json = ?, after_json = ? WHERE id = ?",
                            before.toString(), after.toString(), rs.getLong("id"));
                }, change);
        assertEquals("Monique|" + person(monique), responsible("planning_tasks", task));

        // L'identité posée par la conversion ne dit pas que la ligne a été modifiée depuis : « Annuler » reste possible,
        // et remet l'état d'avant tel qu'il était enregistré, sans identité (le nom seul garde les initiales)
        send(post("/api/changes/" + change + "/undo"), admin(), null).andExpect(status().isOk());
        assertEquals("Alix|null", responsible("planning_tasks", task));
    }

    private long memberId(long seasonId, String name) {
        return jdbc.queryForObject("SELECT id FROM members WHERE season_id = ? AND name = ?", Long.class, seasonId, name);
    }

    /** Identité de la personne du membre ({@link MemberIdentity}). */
    private long person(long member) {
        return jdbc.queryForObject("SELECT " + MemberIdentity.PERSON + " FROM members m WHERE m.id = ?", Long.class, member);
    }

    /** « nom|identité » du responsable enregistré (identité absente : « null »). */
    private String responsible(String table, long id) {
        return jdbc.queryForObject("SELECT " + COLUMNS.get(table) + " FROM " + table + " WHERE id = ?",
                (rs, n) -> rs.getString(1) + "|" + rs.getObject(2), id);
    }

    private long taskOf(String responsible) {
        return jdbc.queryForObject("SELECT MIN(id) FROM planning_tasks WHERE responsible = ?", Long.class, responsible);
    }

    private long lastChange() {
        return jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class);
    }

    private int noted() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM app_settings WHERE setting_key IN (?, ?)", Integer.class,
                ResponsiblePersonConversion.CONVERTED_AT, ResponsiblePersonConversion.CONVERTED_IDS);
    }

    private static Timestamp now() {
        return Timestamp.valueOf(LocalDateTime.now(PARIS));
    }

    private static JsonNode find(JsonNode list, long id) {
        for (JsonNode item : list) {
            if (item.get("id").asLong() == id) {
                return item;
            }
        }
        throw new AssertionError("introuvable : " + id);
    }

    private static String personValue(Long personId) {
        return personId == null ? "null" : String.valueOf(personId);
    }

    private static String eventBody(String name, String date, String responsible, Long personId) {
        return "{\"name\":\"" + name + "\",\"dateJ\":\"" + date + "\",\"globalResponsible\":\"" + responsible
                + "\",\"globalResponsiblePersonId\":" + personValue(personId) + ",\"trackAttendance\":true}";
    }

    private static String taskBody(long event, String description, String responsible, Long personId, String status) {
        return "{\"eventId\":" + event + ",\"description\":\"" + description + "\",\"responsible\":\"" + responsible
                + "\",\"responsiblePersonId\":" + personValue(personId) + ",\"status\":\"" + status + "\"}";
    }

    private static String todoBody(String title, String responsible, Long personId, boolean done) {
        return "{\"title\":\"" + title + "\",\"responsible\":\"" + responsible + "\",\"responsiblePersonId\":" + personValue(personId)
                + ",\"done\":" + done + "}";
    }

    private static String adminBody(String name, String administrator, Long personId) {
        return "{\"name\":\"" + name + "\",\"administrator\":" + (administrator == null ? "null" : "\"" + administrator + "\"")
                + ",\"administratorPersonId\":" + personValue(personId) + "}";
    }

    /** Ligne écrite directement (version précédente, données d'avant V67) : sans identité. */
    private long rawTask(long event, String responsible) {
        jdbc.update("INSERT INTO planning_tasks (event_id, description, offset_value, offset_unit, status, responsible, dayjtask, "
                + "display_order) VALUES (?, ?, 0, 'jours', 'À faire', ?, FALSE, 99)", event, "Tâche de " + responsible, responsible);
        return jdbc.queryForObject("SELECT MAX(id) FROM planning_tasks", Long.class);
    }

    private long rawTodo(String title, String responsible, Timestamp updatedAt) {
        jdbc.update("INSERT INTO todo_items (title, responsible, done, updated_at) VALUES (?, ?, FALSE, ?)", title, responsible, updatedAt);
        return jdbc.queryForObject("SELECT MAX(id) FROM todo_items", Long.class);
    }

    private long rawFestival(String name, String administrator, Timestamp updatedAt) {
        jdbc.update("INSERT INTO festival_admin_entries (name, administrator, updated_at) VALUES (?, ?, ?)", name, administrator, updatedAt);
        return jdbc.queryForObject("SELECT MAX(id) FROM festival_admin_entries", Long.class);
    }

    private void addRawMember(String name, String category) {
        jdbc.update("INSERT INTO members (season_id, name, category, display_order) VALUES (?, ?, ?, 99)", season, name, category);
    }
}
