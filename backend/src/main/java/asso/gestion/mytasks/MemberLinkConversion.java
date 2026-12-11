package asso.gestion.mytasks;

import asso.gestion.member.MemberIdentity;
import asso.gestion.service.SeasonService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Conversion unique des liens compte → membre d'avant l'identifiant de personne ({@code user_member_links.person_id},
 * V63). C'est la <b>seule</b> fois où un nom sert à relier un compte à un membre : un lien <em>confirmé par un
 * administrateur</em>, sans personne, dont {@code member_name} est <em>exactement</em> (égalité Java stricte : casse et
 * espaces compris) le nom d'un <em>unique</em> membre (catégorie {@code MEMBRE}) de la saison en cours reçoit
 * l'identité de ce membre ({@link MemberIdentity}). Tout autre lien reste tel quel : Administration › Comptes le
 * signale « à relier » ({@code needsRelink}) et un administrateur le refait. {@code member_name} n'est jamais touché.
 * <p>
 * Idempotente (un lien qui a sa personne n'est plus regardé), en une transaction, hors de l'Historique (la table n'y est
 * pas suivie). Lancée au démarrage, après {@code FirstStart} (un {@link ApplicationRunner} passe après la création de
 * tous les composants) — elle ne touche donc jamais une base que le premier démarrage examine — et après l'import d'une
 * sauvegarde ({@code BackupService.importAll}), dont les liens peuvent venir d'un fichier d'avant V63. Une erreur est
 * seulement journalisée : le démarrage n'est jamais bloqué.
 */
@Component
public class MemberLinkConversion implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(MemberLinkConversion.class);
    private static final String CATEGORY_MEMBER = "MEMBRE";

    private final JdbcTemplate jdbc;
    private final SeasonService seasons;
    private final TransactionTemplate transaction;

    public MemberLinkConversion(JdbcTemplate jdbc, SeasonService seasons, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.seasons = seasons;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public void run(ApplicationArguments args) {
        convertQuietly();
    }

    /** Conversion dont une erreur est seulement journalisée (démarrage, suite d'un import). */
    public void convertQuietly() {
        try {
            convert();
        } catch (RuntimeException e) {
            log.error("Conversion des liens compte → membre impossible : {}", e.getMessage(), e);
        }
    }

    /** Convertit ce qui peut l'être ; renvoie le nombre de liens qui ont reçu leur personne. */
    public int convert() {
        Integer converted = transaction.execute(status -> {
            List<String[]> pending = new ArrayList<>(); // [username, member_name]
            jdbc.query("SELECT username, member_name FROM user_member_links WHERE admin_confirmed = TRUE AND person_id IS NULL "
                    + "AND member_name IS NOT NULL", rs -> {
                pending.add(new String[]{rs.getString("username"), rs.getString("member_name")});
            });
            if (pending.isEmpty()) {
                return 0;
            }
            long season = seasons.resolve(null).getId();
            Map<String, List<Long>> personsByName = new HashMap<>();
            jdbc.query("SELECT m.name, " + MemberIdentity.PERSON + " AS person FROM members m WHERE m.season_id = ? AND m.category = ?",
                    rs -> {
                        personsByName.computeIfAbsent(rs.getString("name"), k -> new ArrayList<>()).add(rs.getLong("person"));
                    }, season, CATEGORY_MEMBER);
            int count = 0;
            for (String[] link : pending) {
                List<Long> persons = personsByName.get(link[1]);
                if (persons != null && persons.size() == 1) {
                    count += jdbc.update("UPDATE user_member_links SET person_id = ? WHERE username = ? AND person_id IS NULL "
                            + "AND admin_confirmed = TRUE AND member_name = ?", persons.get(0), link[0], link[1]);
                }
            }
            return count;
        });
        int count = converted == null ? 0 : converted;
        if (count > 0) {
            log.info("Liens compte → membre convertis à l'identifiant de personne : {}", count);
        }
        return count;
    }
}
