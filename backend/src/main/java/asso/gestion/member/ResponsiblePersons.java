package asso.gestion.member;

import asso.gestion.service.SeasonService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.function.LongSupplier;

/**
 * Responsable choisi dans une liste — responsable d'une tâche, responsable global d'un événement, responsable d'un
 * « À faire », référent d'une entrée de l'Administratif ou d'une fiche de la fête : ce qui s'enregistre, nom et
 * <b>identité de la personne</b> ({@link MemberIdentity}, V67). C'est l'identité qui donne à la pastille l'image du
 * compte relié à cette personne ; le nom reste écrit comme avant (logique qui compare encore des noms, version précédente
 * de l'application).
 * <ul>
 *   <li>L'écran envoie l'identité du membre <b>choisi dans la liste</b> : le serveur vérifie que cette personne est un
 *       membre (membre ou participant) de la saison de l'élément — sinon 400 — et enregistre <b>le nom de ce membre</b> :
 *       le nom découle de l'identité, jamais l'inverse. La même identité que celle enregistrée : responsable inchangé,
 *       gardé tel quel (le garder n'est pas le désigner, même s'il n'est plus membre de la saison).</li>
 *   <li>Sans identité (« À définir », aucun responsable, ancien onglet resté ouvert, appel direct de l'API) : le nom seul,
 *       jamais rapproché d'un membre — identité nulle, la pastille garde les initiales. Seule exception : le nom déjà
 *       enregistré, renvoyé tel quel (un ancien onglet qui ne change que le statut), garde l'identité enregistrée.</li>
 * </ul>
 * Saison de l'élément : celle de l'événement (tâche, événement) ; pour ce qui n'a pas de saison (« À faire »,
 * Administratif, fête), celle d'aujourd'hui, comme {@link InactiveMembers#requireDesignableToday}. La règle du membre
 * désactivé ({@link InactiveMembers}) reste à l'appelant, sur le nom rendu ici.
 */
@Component
public class ResponsiblePersons {

    /**
     * Responsable tel qu'il s'enregistre.
     *
     * @param name     nom (colonne du nom de l'élément) ; {@code null} : aucun
     * @param personId identité de la personne ; {@code null} : aucune (« À définir », nom seul)
     */
    public record Responsible(String name, Long personId) {}

    private final JdbcTemplate jdbc;
    private final SeasonService seasons;

    public ResponsiblePersons(JdbcTemplate jdbc, SeasonService seasons) {
        this.jdbc = jdbc;
        this.seasons = seasons;
    }

    /**
     * Responsable à enregistrer pour un élément de la saison {@code seasonId}.
     *
     * @param personId identité envoyée par l'écran (membre choisi dans la liste) ; {@code null} : nom seul
     * @param name     nom envoyé, déjà mis en forme par l'appelant (bords retirés, « À définir »…) ; ignoré si une
     *                 identité est envoyée
     * @param current  responsable enregistré ; {@code null} : création
     * @throws IllegalArgumentException la personne n'est pas un membre de la saison (message à dire tel quel)
     */
    public Responsible chosen(long seasonId, Long personId, String name, Responsible current) {
        return resolve(() -> seasonId, personId, name, current);
    }

    /** {@link #chosen} pour ce qui n'a pas de saison : les membres de la saison d'aujourd'hui. */
    public Responsible chosenToday(Long personId, String name, Responsible current) {
        return resolve(() -> seasons.resolve(null).getId(), personId, name, current);
    }

    private Responsible resolve(LongSupplier season, Long personId, String name, Responsible current) {
        if (personId != null) {
            if (current != null && personId.equals(current.personId())) {
                return current;
            }
            long seasonId = season.getAsLong();
            List<String> names = jdbc.queryForList("SELECT m.name FROM members m WHERE m.season_id = ? AND "
                    + MemberIdentity.PERSON + " = ?", String.class, seasonId, personId);
            if (names.size() != 1) {
                throw new IllegalArgumentException("La personne choisie n'est pas un membre de la saison "
                        + seasons.resolve(seasonId).getLabel() + " : choisissez un membre dans la liste");
            }
            return new Responsible(names.get(0), personId);
        }
        if (current != null && current.personId() != null && name != null && name.equals(current.name())) {
            return current;
        }
        return new Responsible(name, null);
    }
}
