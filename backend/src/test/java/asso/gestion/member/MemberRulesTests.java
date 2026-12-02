package asso.gestion.member;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Membres : ce que les routes d'avant ne permettent plus, et ce que vaut un membre désactivé.
 * <ul>
 *   <li>le bureau ne retire plus un membre — ni par l'ancienne route, ni en en faisant d'abord un participant, ni en
 *       retirant un participant du même nom : rien de ce dont il a la charge ne repasse à « À définir » ;</li>
 *   <li>un membre désactivé garde tout (tâches, événements, « À faire », présences), ne se désigne plus, ne compte plus
 *       dans les présences et n'est pas recopié dans la saison suivante.</li>
 * </ul>
 * Les quatre actions des administrateurs : {@code MemberAdminTests}.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class MemberRulesTests extends MemberTestSupport {

    @Test
    void theBureauNoLongerRemovesAMemberNorEmptiesTheirPlanning() throws Exception {
        long alix = addMember("Alix", "MEMBRE");
        long event = addEvent("Loto d'essai", "Alix");
        long task = addTask(event, "Réserver la salle", "Alix");
        long todo = addTodo("Acheter les lots", "Alix");
        attend(alix, event, "Présent");
        List<String> before = state();
        int changes = changes();

        // L'ancienne route : refusée au bureau comme à un administrateur, et le refus dit où aller
        for (var who : List.of(bureau(), admin())) {
            String refusal = message(send(delete("/api/members/" + alix), who, null).andExpect(status().isBadRequest()));
            assertTrue(refusal.contains("Administration"), refusal);
        }
        // En faire d'abord un participant, que le bureau retire : la catégorie d'un membre ne change plus
        send(put("/api/members/" + alix), bureau(), "{\"name\":\"Alix\",\"category\":\"BENEVOLE\"}").andExpect(status().isBadRequest());
        // Créer un participant du même nom, puis le retirer : un nom ne se porte qu'une fois dans la saison
        for (String name : List.of("Alix", " alix ", "ALIX")) {
            send(post("/api/members"), bureau(), "{\"name\":\"" + name + "\",\"category\":\"BENEVOLE\"}").andExpect(status().isBadRequest());
            send(post("/api/members"), bureau(), "{\"name\":\"" + name + "\"}").andExpect(status().isBadRequest());
        }
        // Un nom qui ne désigne personne
        for (String name : List.of("", "   ", "All", "à définir", "À DÉFINIR", "Non attribué")) {
            send(post("/api/members"), bureau(), "{\"name\":\"" + name + "\"}").andExpect(status().isBadRequest());
        }
        assertEquals(before, state(), "aucun refus n'a rien changé");
        assertEquals(changes, changes(), "ni rien inscrit dans l'Historique");

        // Homonyme d'avant ces règles (à la casse près) : le retirer ne touche pas à ce dont le membre a la charge
        jdbc.update("INSERT INTO members (season_id, name, category, display_order) VALUES (?, 'ALIX', 'BENEVOLE', 99)", season);
        long namesake = jdbc.queryForObject("SELECT id FROM members WHERE season_id = ? AND name = 'ALIX'", Long.class, season);
        send(delete("/api/members/" + namesake), bureau(), null).andExpect(status().isNoContent());
        assertFalse(exists(namesake));
        assertEquals(before, state(), "le membre garde ses tâches, son événement, son « À faire » et ses présences");

        // Un participant, lui, se retire toujours ; ce qu'on lui avait confié par l'API repasse à « À définir »
        long guest = addMember("Renfort d'un jour", "BENEVOLE");
        long given = addTask(event, "Tenir la buvette", "Renfort d'un jour");
        send(delete("/api/members/" + guest), membre(), null).andExpect(status().isForbidden());
        send(delete("/api/members/" + guest), bureau(), null).andExpect(status().isNoContent());
        assertFalse(exists(guest));
        assertEquals("À définir", taskResponsible(given));
        assertEquals("Alix", taskResponsible(task));
        assertEquals("Alix", eventResponsible(event));
        assertEquals("Alix", todoResponsible(todo));

        // Un membre ajouté ou modifié par ces routes est toujours actif, quoi que dise la fiche envoyée
        long bertille = read(send(post("/api/members"), bureau(), "{\"name\":\"Bertille\",\"inactive\":true}")
                .andExpect(status().isOk())).get("id").asLong();
        assertFalse(inactive(bertille));
        send(put("/api/members/" + bertille), bureau(), "{\"name\":\"Bertille B.\",\"inactive\":true}").andExpect(status().isOk());
        assertFalse(inactive(bertille));
        assertEquals("Bertille B.", memberName(bertille));
        // Prendre le nom d'un autre : refusé ; changer la casse du sien : accepté
        send(put("/api/members/" + bertille), bureau(), "{\"name\":\"aLIX\"}").andExpect(status().isBadRequest());
        send(put("/api/members/" + bertille), bureau(), "{\"name\":\" all \"}").andExpect(status().isBadRequest());
        send(put("/api/members/" + bertille), bureau(), "{\"name\":\"BERTILLE B.\"}").andExpect(status().isOk());
        assertEquals("BERTILLE B.", memberName(bertille));
        // Un participant peut devenir membre (il ne se retire alors plus) ; l'inverse, jamais
        long promoted = addMember("Camille", "BENEVOLE");
        send(put("/api/members/" + promoted), bureau(), "{\"name\":\"Camille\",\"category\":\"MEMBRE\"}").andExpect(status().isOk());
        send(delete("/api/members/" + promoted), bureau(), null).andExpect(status().isBadRequest());
        assertTrue(exists(promoted));
    }

    @Test
    void aDeactivatedMemberKeepsEverythingButIsNoLongerChosen() throws Exception {
        long alix = addMember("Alix", "MEMBRE");
        long bertille = addMember("Bertille", "MEMBRE");
        long event = addEvent("Loto d'essai", "Alix");
        long otherEvent = addEvent("Kermesse d'essai", "Bertille");
        long hers = addTask(event, "Réserver la salle", "Alix");
        long other = addTask(event, "Commander les lots", "Bertille");
        long todo = addTodo("Acheter les lots", "Alix");
        long otherTodo = addTodo("Imprimer les affiches", "Bertille");
        attend(alix, event, "Présent");
        attend(bertille, event, "Présent");
        int members = total("totalMembersPresentByEvent", event);
        int everyone = total("totalAllPresentByEvent", event);
        assertEquals(2, members);

        jdbc.update("UPDATE members SET inactive = TRUE WHERE id = ?", alix);
        List<String> kept = state();

        // La ligne dit son état, ses présences passées se lisent, et elle ne compte plus
        assertTrue(row(alix).get("inactive").asBoolean());
        assertFalse(row(bertille).get("inactive").asBoolean());
        assertEquals("Présent", row(alix).get("attendances").get(String.valueOf(event)).asText());
        assertEquals(members - 1, total("totalMembersPresentByEvent", event));
        assertEquals(everyone - 1, total("totalAllPresentByEvent", event));

        // Ses présences ne se modifient plus
        String refusal = message(send(put("/api/attendances"), membre(),
                "{\"memberId\":" + alix + ",\"eventId\":" + event + ",\"status\":\"Absent\"}").andExpect(status().isBadRequest()));
        assertTrue(refusal.contains("désactivé"), refusal);

        // Il ne se désigne plus — tâche, événement, « À faire », à la création comme à la modification, et quelle que
        // soit l'écriture de son nom (écran resté ouvert, qui le propose encore)
        for (String name : List.of("Alix", " alix ", "ALIX")) {
            refusal = message(send(post("/api/tasks"), membre(), task(event, "Nouvelle tâche", name, "À faire")).andExpect(status().isBadRequest()));
            assertTrue(refusal.contains("désactivé"), refusal);
            send(put("/api/tasks/" + other), membre(), task(event, "Commander les lots", name, "À faire")).andExpect(status().isBadRequest());
            send(post("/api/events").param("template", "aucun"), bureau(), event("Brocante d'essai", name)).andExpect(status().isBadRequest());
            send(put("/api/events/" + otherEvent), bureau(), event("Kermesse d'essai", name)).andExpect(status().isBadRequest());
            send(post("/api/todos"), membre(), todo("Nouvel élément", name, false)).andExpect(status().isBadRequest());
            send(put("/api/todos/" + otherTodo), membre(), todo("Imprimer les affiches", name, false)).andExpect(status().isBadRequest());
        }
        assertEquals(kept, state(), "aucun refus n'a rien changé");

        // Ce qu'il porte déjà s'enregistre encore : sa tâche faite, la date de son événement, son « À faire » fait
        send(put("/api/tasks/" + hers), membre(), task(event, "Réserver la salle", "Alix", "Fait")).andExpect(status().isOk());
        send(put("/api/events/" + event), bureau(), event("Loto d'essai (reporté)", "Alix")).andExpect(status().isOk());
        send(put("/api/todos/" + todo), membre(), todo("Acheter les lots", "Alix", true)).andExpect(status().isOk());
        assertEquals("Alix", taskResponsible(hers));
        assertEquals("Alix", eventResponsible(event));
        assertEquals("Alix", todoResponsible(todo));
        // … et il se remplace par quelqu'un d'actif
        send(put("/api/tasks/" + hers), membre(), task(event, "Réserver la salle", "Bertille", "Fait")).andExpect(status().isOk());
        assertEquals("Bertille", taskResponsible(hers));
        send(put("/api/tasks/" + hers), membre(), task(event, "Réserver la salle", "Alix", "Fait")).andExpect(status().isBadRequest());

        // Copie d'un événement : elle ne lui confie rien
        jdbc.update("UPDATE planning_tasks SET responsible = 'Alix' WHERE id = ?", hers);
        JsonNode copy = read(send(post("/api/events/" + event + "/duplicate"), bureau(), null).andExpect(status().isOk()));
        assertEquals("À définir", copy.get("globalResponsible").asText());
        List<String> copied = new ArrayList<>(jdbc.queryForList("SELECT description || ' : ' || responsible FROM planning_tasks "
                + "WHERE event_id = ?", String.class, copy.get("id").asLong()));
        copied.sort(null);
        assertEquals(List.of("Commander les lots : Bertille", "Réserver la salle : À définir"), copied);

        // Saison suivante : il n'y est pas recopié, les autres le sont
        JsonNode next = read(send(post("/api/seasons/next"), admin(), null).andExpect(status().isOk()));
        List<String> names = jdbc.queryForList("SELECT name FROM members WHERE season_id = ?", String.class, next.get("id").asLong());
        assertTrue(names.contains("Bertille"), names.toString());
        assertFalse(names.contains("Alix"), names.toString());
        assertEquals(jdbc.queryForObject("SELECT COUNT(*) FROM members WHERE season_id = ? AND inactive = FALSE", Integer.class, season),
                names.size(), "tous les membres actifs et les participants, et eux seuls");
    }

    private JsonNode row(long member) throws Exception {
        List<JsonNode> rows = new ArrayList<>();
        dashboard().get("memberMatrix").get("rows").forEach(rows::add);
        return rows.stream().filter(r -> r.get("id").asLong() == member).findFirst().orElseThrow();
    }

    private int total(String field, long event) throws Exception {
        return dashboard().get("memberMatrix").get(field).get(String.valueOf(event)).asInt();
    }
}
