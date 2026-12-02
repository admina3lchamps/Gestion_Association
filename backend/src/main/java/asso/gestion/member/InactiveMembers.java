package asso.gestion.member;

import asso.gestion.service.SeasonService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.Set;

/**
 * Membres désactivés d'une saison, et la règle qui en découle partout où un responsable se choisit (tâche, événement,
 * « À faire ») : un membre désactivé <b>ne se désigne plus</b>, mais ce qu'il porte déjà s'enregistre encore — son
 * nom reste sur ses tâches tant qu'un administrateur ne les a pas transférées. La règle vaut pour le serveur, pas
 * seulement pour les listes de l'écran : un écran resté ouvert le propose encore.
 */
@Component
public class InactiveMembers {

    private final JdbcTemplate jdbc;
    private final SeasonService seasons;

    public InactiveMembers(JdbcTemplate jdbc, SeasonService seasons) {
        this.jdbc = jdbc;
        this.seasons = seasons;
    }

    /** Clés ({@link MemberNames#key}) des membres désactivés de la saison. */
    public Set<String> keys(long seasonId) {
        Set<String> keys = new HashSet<>();
        jdbc.query("SELECT name FROM members WHERE season_id = ? AND inactive = TRUE", rs -> {
            keys.add(MemberNames.key(rs.getString(1)));
        }, seasonId);
        return keys;
    }

    /**
     * Refuse de désigner un membre désactivé de la saison.
     *
     * @param wanted  responsable demandé (absent, « À définir », « All » : rien à vérifier)
     * @param current responsable d'avant : le garder n'est pas le désigner
     */
    public void requireDesignable(long seasonId, String wanted, String current) {
        String key = MemberNames.key(wanted);
        if (key.isEmpty() || key.equals(MemberNames.key(current))) {
            return;
        }
        if (keys(seasonId).contains(key)) {
            throw new IllegalArgumentException("« " + wanted.strip() + " » est désactivé : choisissez un autre responsable");
        }
    }

    /** Même règle pour ce qui n'a pas de saison (« À faire ») : les membres sont ceux de la saison d'aujourd'hui. */
    public void requireDesignableToday(String wanted, String current) {
        requireDesignable(seasons.resolve(null).getId(), wanted, current);
    }
}
