package asso.gestion.member;

import asso.gestion.model.Member;
import asso.gestion.repository.MemberRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Identifiant de personne ({@code members.person_id}, V63) et poste au bureau porté par les membres
 * ({@code members.bureau}, {@code members.bureau_function}).
 * <ul>
 *   <li>identité effective d'un membre : {@code COALESCE(person_id, id)} ({@link MemberIdentity}) — une ligne d'avant
 *       V63 n'est jamais récrite, son identité est son identifiant ;</li>
 *   <li>tout nouveau membre est une nouvelle personne ({@code person_id = id}), que le bureau l'ajoute ou qu'un
 *       administrateur remplace un membre par un nouvel arrivant ; les routes du bureau ne lisent ni l'identifiant de
 *       personne ni le poste au bureau dans la fiche reçue ;</li>
 *   <li>la saison préparée garde la même personne, son poste et sa fonction au bureau ;</li>
 *   <li>la sauvegarde garde ces colonnes, et un fichier d'avant V63 s'importe encore.</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class PersonIdentityTests extends MemberTestSupport {

    @Autowired private MemberRepository members;

    @Test
    void aNewMemberIsANewPersonAndTheBureauRoutesNeverSetIdentityOrPost() throws Exception {
        // Ajout par le bureau, avec un identifiant de personne et un poste au bureau glissés dans la fiche : ignorés
        long alix = read(send(post("/api/members"), bureau(),
                "{\"name\":\"Alix\",\"category\":\"MEMBRE\",\"personId\":1,\"bureau\":true,\"bureauFunction\":\"Présidente\"}")
                .andExpect(status().isOk())).get("id").asLong();
        assertEquals(alix, personId(alix), "nouveau membre : person_id = id");
        assertFalse(bureau(alix));
        assertNull(bureauFunction(alix));

        // Modification par le bureau : ni l'identifiant de personne ni le poste ne changent
        send(put("/api/members/" + alix), bureau(),
                "{\"name\":\"Alix Martin\",\"category\":\"MEMBRE\",\"personId\":1,\"bureau\":true,\"bureauFunction\":\"Présidente\"}")
                .andExpect(status().isOk());
        assertEquals("Alix Martin", memberName(alix));
        assertEquals(alix, personId(alix), "renommé : même personne");
        assertFalse(bureau(alix));
        assertNull(bureauFunction(alix));

        // Remplacement par un nouvel arrivant (administrateurs) : une autre personne
        send(post("/api/admin/members/" + alix + "/replace"), admin(), "{\"name\":\"Bertille\"}").andExpect(status().isOk());
        long bertille = jdbc.queryForObject("SELECT id FROM members WHERE season_id = ? AND name = 'Bertille'", Long.class, season);
        assertEquals(bertille, personId(bertille), "nouvel arrivant : person_id = id");
        assertEquals(alix, personId(alix), "l'ancien reste la même personne");

        // Membre d'avant V63 (données d'exemple, jamais récrites) : son identité est son identifiant
        long legacy = jdbc.queryForObject("SELECT MIN(id) FROM members WHERE season_id = ?", Long.class, season);
        assertNull(jdbc.queryForObject("SELECT person_id FROM members WHERE id = ?", Long.class, legacy));
        assertEquals(legacy, jdbc.queryForObject("SELECT " + MemberIdentity.PERSON + " FROM members m WHERE m.id = ?", Long.class, legacy));
        assertEquals(legacy, MemberIdentity.personOf(members.findById(legacy).orElseThrow()));
        assertEquals(alix, MemberIdentity.personOf(members.findById(alix).orElseThrow()));
        Member unsaved = new Member("Sans ligne", "MEMBRE", 1);
        unsaved.setId(42L);
        assertEquals(42L, MemberIdentity.personOf(unsaved));
        unsaved.setPersonId(7L);
        assertEquals(7L, MemberIdentity.personOf(unsaved));
    }

    @Test
    void thePreparedSeasonKeepsThePersonAndTheBureauPost() throws Exception {
        long alix = addMember("Alix", "MEMBRE");
        long legacy = jdbc.queryForObject("SELECT MIN(id) FROM members WHERE season_id = ? AND id <> ?", Long.class, season, alix);
        jdbc.update("UPDATE members SET bureau = TRUE, bureau_function = 'Trésorière' WHERE id = ?", alix);
        jdbc.update("UPDATE members SET bureau = TRUE WHERE id = ?", legacy);

        long next = read(send(post("/api/seasons/next"), admin(), null).andExpect(status().isOk())).get("id").asLong();
        long nextAlix = jdbc.queryForObject("SELECT id FROM members WHERE season_id = ? AND name = 'Alix'", Long.class, next);
        String legacyName = memberName(legacy);
        long nextLegacy = jdbc.queryForObject("SELECT id FROM members WHERE season_id = ? AND name = ?", Long.class, next, legacyName);

        assertTrue(nextAlix != alix);
        assertEquals(alix, personId(nextAlix), "même personne d'une saison à l'autre");
        assertTrue(bureau(nextAlix));
        assertEquals("Trésorière", bureauFunction(nextAlix));
        assertEquals(legacy, personId(nextLegacy), "membre d'avant V63 : son identifiant devient l'identifiant de personne de la copie");
        assertTrue(bureau(nextLegacy));
        assertNull(bureauFunction(nextLegacy));
        assertNull(jdbc.queryForObject("SELECT person_id FROM members WHERE id = ?", Long.class, legacy), "la saison d'origine n'est pas récrite");
        // Les autres membres recopiés ne sont pas du bureau
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM members WHERE season_id = ? AND bureau = TRUE", Integer.class, next));
        // Chaque copie désigne la ligne d'origine de la même saison précédente, jamais une autre
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM members c JOIN members o ON o.id = c.person_id "
                + "WHERE c.season_id = ? AND o.name <> c.name", Integer.class, next));
    }

    @Test
    void theBackupKeepsTheNewColumnsAndAFileWithoutThemStillImports() throws Exception {
        long alix = addMember("Alix", "MEMBRE");
        jdbc.update("UPDATE members SET bureau = TRUE, bureau_function = 'Secrétaire' WHERE id = ?", alix);
        jdbc.update("INSERT INTO user_member_links (username, member_name, person_id) VALUES ('alix@association.example', 'Alix', ?)", alix);

        String exported = read(send(post("/api/backup/export"), admin(), null).andExpect(status().isOk())).toString();
        JsonNode file = json.readTree(exported);
        JsonNode row = null;
        for (JsonNode m : file.get("tables").get("members")) {
            if (m.get("id").asLong() == alix) row = m;
        }
        assertEquals(alix, row.get("person_id").asLong());
        assertTrue(row.get("bureau").asBoolean());
        assertEquals("Secrétaire", row.get("bureau_function").asText());

        // Aller-retour : les colonnes reviennent telles quelles
        jdbc.update("UPDATE members SET person_id = NULL, bureau = FALSE, bureau_function = NULL WHERE id = ?", alix);
        jdbc.update("UPDATE user_member_links SET person_id = NULL");
        send(post("/api/backup/import"), admin(), exported).andExpect(status().isOk());
        assertEquals(alix, personId(alix));
        assertTrue(bureau(alix));
        assertEquals("Secrétaire", bureauFunction(alix));
        assertEquals(alix, jdbc.queryForObject("SELECT person_id FROM user_member_links WHERE username = 'alix@association.example'", Long.class));

        // Fichier d'avant V63 : sans ces colonnes, il s'importe ; identité = identifiant, personne au bureau
        for (JsonNode m : file.get("tables").get("members")) {
            ((ObjectNode) m).remove("person_id");
            ((ObjectNode) m).remove("bureau");
            ((ObjectNode) m).remove("bureau_function");
        }
        for (JsonNode link : file.get("tables").get("user_member_links")) {
            ((ObjectNode) link).remove("person_id");
        }
        send(post("/api/backup/import"), admin(), file.toString()).andExpect(status().isOk());
        Map<String, Object> imported = jdbc.queryForMap("SELECT person_id, bureau, bureau_function, " + MemberIdentity.PERSON
                + " AS person FROM members m WHERE m.id = ?", alix);
        assertNull(imported.get("person_id"));
        assertEquals(Boolean.FALSE, imported.get("bureau"));
        assertNull(imported.get("bureau_function"));
        assertEquals(alix, ((Number) imported.get("person")).longValue());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM members WHERE bureau = TRUE", Integer.class));
        assertNull(jdbc.queryForObject("SELECT person_id FROM user_member_links WHERE username = 'alix@association.example'", Long.class));
        assertEquals("Alix", jdbc.queryForObject("SELECT member_name FROM user_member_links WHERE username = 'alix@association.example'",
                String.class));
    }

    private Long personId(long member) {
        return jdbc.queryForObject("SELECT person_id FROM members WHERE id = ?", Long.class, member);
    }

    private boolean bureau(long member) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT bureau FROM members WHERE id = ?", Boolean.class, member));
    }

    private String bureauFunction(long member) {
        return jdbc.queryForObject("SELECT bureau_function FROM members WHERE id = ?", String.class, member);
    }
}
