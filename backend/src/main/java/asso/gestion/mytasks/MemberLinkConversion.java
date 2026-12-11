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

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Conversion <b>unique</b> des liens compte → membre d'avant l'identifiant de personne
 * ({@code user_member_links.person_id}, V63). C'est la <b>seule</b> fois où un nom sert à relier un compte à un
 * membre : un lien <em>confirmé par un administrateur</em>, sans personne, dont {@code member_name} est
 * <em>exactement</em> (égalité Java stricte : casse et espaces compris) le nom d'un <em>unique</em> membre (catégorie
 * {@code MEMBRE}) de la saison en cours reçoit l'identité de ce membre ({@link MemberIdentity}). Tout autre lien reste
 * tel quel : Administration › Comptes le signale « à relier » ({@code needsRelink}) et un administrateur le refait.
 * {@code member_name} n'est jamais touché.
 * <p>
 * <b>Chaque lien n'est regardé qu'une fois</b> : le passage est noté dans {@code app_settings}
 * ({@link #CONVERTED_AT}, date et heure du serveur) dès qu'un passage trouve un lien à regarder. Tant qu'il n'est
 * pas noté, tous les liens sont regardés ; ensuite, seulement ceux écrits <em>après</em> le passage précédent
 * ({@code updated_at} postérieur : liens écrits par la version précédente après un retour arrière — cette version-ci
 * n'écrit jamais de lien sans personne). Un passage qui ne trouve rien n'écrit rien. Un lien resté « à relier » n'est donc jamais relié plus tard à
 * quelqu'un qui prendrait ce nom (nouveau membre, renommage, saison suivante).
 * <p>
 * Après l'import d'une sauvegarde ({@code BackupService.importAll}, {@link #afterImport}) : seuls les liens d'un
 * fichier d'avant V63 (lignes sans {@code person_id}) sont convertis ; un fichier récent ne convertit rien. Dans les
 * deux cas, s'il reste des liens importés sans personne, le passage est noté de nouveau : le contenu importé n'est plus
 * regardé aux démarrages suivants. Le réglage
 * est propre à la base (comme le marqueur de premier démarrage) : il ne voyage pas avec la sauvegarde
 * ({@code BackupService.IGNORED_SETTINGS}).
 * <p>
 * Une transaction par passage, hors de l'Historique (la table n'y est pas suivie). Lancée au démarrage après
 * {@code FirstStart} (un {@link ApplicationRunner} passe après la création de tous les composants). Une erreur est
 * seulement journalisée : le démarrage, comme l'import, n'est jamais bloqué.
 */
@Component
public class MemberLinkConversion implements ApplicationRunner {

    /** Réglage : date et heure (ISO, heure du serveur) du dernier passage de la conversion. */
    public static final String CONVERTED_AT = "member_links_converted_at";

    private static final Logger log = LoggerFactory.getLogger(MemberLinkConversion.class);
    private static final String CATEGORY_MEMBER = "MEMBRE";
    private static final String PENDING = "SELECT username, member_name FROM user_member_links WHERE admin_confirmed = TRUE "
            + "AND person_id IS NULL AND member_name IS NOT NULL";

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
        try {
            convert();
        } catch (RuntimeException e) {
            log.error("Conversion des liens compte → membre impossible : {}", e.getMessage(), e);
        }
    }

    /**
     * Passage du démarrage : tous les liens au premier passage, puis seulement ceux écrits depuis le passage précédent ;
     * note le passage. Renvoie le nombre de liens qui ont reçu leur personne.
     */
    public int convert() {
        LocalDateTime start = LocalDateTime.now();
        Integer converted = transaction.execute(status -> {
            List<String> previous = jdbc.queryForList("SELECT setting_value FROM app_settings WHERE setting_key = ?",
                    String.class, CONVERTED_AT);
            List<String[]> pending;
            if (previous.isEmpty()) {
                pending = pending(PENDING);
            } else {
                LocalDateTime since = parse(previous.get(0));
                pending = since == null ? List.of() : pending(PENDING + " AND updated_at > ?", Timestamp.valueOf(since));
            }
            int count = convert(pending);
            // Rien à regarder : rien n'est écrit (une base neuve reste telle que le premier démarrage l'a examinée)
            if (!pending.isEmpty()) {
                note(start);
            }
            return count;
        });
        return report(converted);
    }

    /**
     * Suite d'un import : convertit les liens {@code legacyUsernames} (lignes du fichier sans {@code person_id} :
     * sauvegarde d'avant V63 ; vide pour un fichier récent, qui ne convertit rien), puis note le passage s'il reste des
     * liens sans personne. Une erreur est seulement journalisée : l'import reste fait.
     */
    public void afterImport(Collection<String> legacyUsernames) {
        LocalDateTime start = LocalDateTime.now();
        Set<String> usernames = legacyUsernames.stream().map(u -> u.strip().toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        try {
            report(transaction.execute(status -> {
                List<String[]> pending = pending(PENDING);
                int count = convert(pending.stream().filter(link -> usernames.contains(link[0].toLowerCase(Locale.ROOT))).toList());
                // Liens importés restés sans personne : jamais regardés par un démarrage suivant
                if (!pending.isEmpty()) {
                    note(start);
                }
                return count;
            }));
        } catch (RuntimeException e) {
            log.error("Conversion des liens compte → membre de la sauvegarde importée impossible : {}", e.getMessage(), e);
        }
    }

    private List<String[]> pending(String sql, Object... args) {
        List<String[]> pending = new ArrayList<>(); // [username, member_name]
        jdbc.query(sql, rs -> {
            pending.add(new String[]{rs.getString("username"), rs.getString("member_name")});
        }, args);
        return pending;
    }

    private int convert(List<String[]> pending) {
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
    }

    private void note(LocalDateTime at) {
        String value = at.toString();
        if (jdbc.update("UPDATE app_settings SET setting_value = ? WHERE setting_key = ?", value, CONVERTED_AT) == 0) {
            jdbc.update("INSERT INTO app_settings (setting_key, setting_value) VALUES (?, ?)", CONVERTED_AT, value);
        }
    }

    /** Valeur illisible : rien n'est regardé (jamais un nouveau passage sur tous les liens). */
    private static LocalDateTime parse(String value) {
        try {
            return LocalDateTime.parse(value.strip());
        } catch (DateTimeParseException | NullPointerException e) {
            log.warn("Réglage {} illisible : aucun lien n'est converti à ce passage", CONVERTED_AT);
            return null;
        }
    }

    private static int report(Integer converted) {
        int count = converted == null ? 0 : converted;
        if (count > 0) {
            log.info("Liens compte → membre convertis à l'identifiant de personne : {}", count);
        }
        return count;
    }
}
