package asso.gestion.setup;

import asso.gestion.backup.BackupService;
import asso.gestion.crypto.PasswordCipher;
import asso.gestion.settings.SettingsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Premier démarrage de l'application sur une base de données : pose le marqueur « base déjà mise en service » et, si
 * {@code ORG_START_EMPTY=true} ({@code asso.org.start-empty}) sur une base réellement neuve, retire les données
 * d'exemple que les migrations Flyway y ont mises (fictives : saison 2026–2027, activités,
 * tâches, membres, présences, onglet Administratif, notes, articles de stock) pour qu'une autre association parte
 * d'une application vide. Le paramétrage reste (catégories de l'onglet Administratif, seuils de présence, fil commun
 * de la messagerie) et la saison en cours est créée, vide. Sans la variable — cas par défaut — rien n'est retiré.
 * <p>
 * <b>Garde-fous</b> (aucune donnée d'une base en service ne peut être supprimée) : le vidage n'a lieu que si toutes
 * ces conditions sont réunies, vérifiées dans la transaction qui supprime.
 * <ol>
 *   <li>{@code ORG_START_EMPTY} vaut exactement {@code true} ;</li>
 *   <li>la base ne porte pas le marqueur ({@link SettingsService#FIRST_START}). Il est posé au premier démarrage
 *       <em>dans tous les cas</em>, avec ou sans vidage : poser la variable plus tard sur une base déjà ouverte par
 *       cette version n'a aucun effet ;</li>
 *   <li>aucun compte n'a jamais ouvert l'application ({@code app_users} vide) et l'Historique est vide ;</li>
 *   <li>chaque table que les migrations remplissent contient exactement leurs lignes (nombre et empreinte du
 *       contenu), et <em>toute autre table de la base est vide</em> ({@link MigrationData}) ;</li>
 *   <li>le schéma examiné est bien celui de l'application (toutes ses tables y figurent) : l'examen ne peut pas
 *       porter sur d'autres tables que celles qui seraient vidées.</li>
 * </ol>
 * Le marqueur n'est donc pas le seul rempart : s'il venait à manquer (base d'une version antérieure, retour à la
 * version précédente puis import), une base en service reste refusée par les conditions 3 et 4. Sur une telle base,
 * l'examen s'arrête aux nombres de lignes : aucun contenu n'est lu.
 * <p>
 * <b>Écriture pendant l'opération</b> (une instance d'une version précédente, qui ne connaît pas le marqueur, sert
 * encore la base et quelqu'un s'y connecte entre la vérification et la suppression) : chaque suppression doit retirer
 * exactement le nombre de lignes des migrations, et les nombres de lignes de toutes les tables sont relus après la
 * dernière ; au moindre écart, tout est annulé et le démarrage échoue. Au démarrage suivant, la base n'est plus neuve.
 * <p>
 * Une condition manque : rien n'est supprimé, une ligne du journal dit pourquoi (noms de tables et nombres de lignes,
 * jamais une donnée), le marqueur est posé et l'application démarre normalement.
 * <p>
 * <b>Une seule transaction</b> : marqueur, vérifications, suppressions et création de la saison. En cas d'erreur, tout
 * est annulé (marqueur compris : l'opération sera retentée) et <b>le démarrage échoue</b> — l'association a demandé une
 * base vide ; démarrer quand même lui montrerait les données d'une autre, et dès la première connexion le vidage
 * deviendrait impossible. Une base neuve n'a encore aucun utilisateur à qui ce refus de démarrer nuirait. Sans la
 * variable, à l'inverse, une erreur ici est seulement journalisée : le démarrage d'une base en service n'est jamais
 * bloqué.
 * <p>
 * <b>Plusieurs instances</b> qui démarrent ensemble : le marqueur est inséré en premier (clé primaire de
 * {@code app_settings}) ; la seconde instance attend la fin de la transaction de la première, trouve la clé prise et ne
 * fait rien.
 * <p>
 * Exécuté quand tous les composants sont créés — donc après les migrations Flyway — et avant que le serveur web
 * n'accepte de requêtes. Ni le marqueur ni le vidage ne passent par l'Historique ; le marqueur n'est ni exporté ni
 * remplacé par l'import d'une sauvegarde ({@code BackupService.IGNORED_SETTINGS}).
 */
@Component
public class FirstStart implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(FirstStart.class);
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final String VARIABLE = "ORG_START_EMPTY";
    private static final String CHANGED_MEANWHILE = "La base a été modifiée pendant le retrait des données d'exemple (";

    /** Ce que le démarrage a trouvé ou fait (premier mot de la valeur du marqueur, sauf {@link #ALREADY_IN_SERVICE}). */
    public enum Outcome {
        /** Marqueur déjà présent : rien n'est fait, quelle que soit la variable. */
        ALREADY_IN_SERVICE(null),
        /** Premier démarrage sans la variable : données d'exemple conservées. */
        SAMPLE_DATA_KEPT("kept"),
        /** Premier démarrage sur une base neuve avec la variable : données d'exemple retirées. */
        EMPTIED("emptied"),
        /** Variable posée sur une base qui n'est pas neuve : rien n'est supprimé. */
        REFUSED("refused");

        private final String code;

        Outcome(String code) {
            this.code = code;
        }
    }

    /**
     * @param detail marqueur trouvé ({@link Outcome#ALREADY_IN_SERVICE}), raisons du refus ({@link Outcome#REFUSED}),
     *               lignes retirées et saison créée ({@link Outcome#EMPTIED}) ; sans aucune donnée de la base
     */
    public record Result(Outcome outcome, String detail) {}

    /** Une autre instance a posé le marqueur pendant que celle-ci démarrait. */
    private static final class MarkedMeanwhile extends RuntimeException {
        MarkedMeanwhile(Throwable cause) {
            super(cause);
        }
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final PasswordCipher cipher;
    private final boolean startEmpty;

    @Autowired
    public FirstStart(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, PasswordCipher cipher,
                      @Value("${asso.org.start-empty:false}") String startEmpty) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.transaction = new TransactionTemplate(transactionManager);
        this.startEmpty = requested(startEmpty);
    }

    /** Seule la valeur {@code true} demande une base vide ; toute autre valeur que {@code false} est signalée. */
    static boolean requested(String value) {
        String text = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        if (text.equals("true")) {
            return true;
        }
        if (!text.isEmpty() && !text.equals("false")) {
            log.warn("{} : valeur « {} » non reconnue (true ou false attendu) : les données d'exemple sont conservées", VARIABLE, text);
        }
        return false;
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (startEmpty) {
            run(true);
            return;
        }
        try {
            run(false);
        } catch (RuntimeException e) {
            log.error("Marqueur « base déjà mise en service » non enregistré (nouvel essai au prochain démarrage) : {}", e.getMessage(), e);
        }
    }

    /**
     * Le premier démarrage, dans une transaction (appelé aussi par les tests).
     *
     * @param empty base vide demandée ({@code ORG_START_EMPTY=true})
     * @throws IllegalStateException base vide demandée et erreur pendant l'opération : rien n'est modifié
     */
    public Result run(boolean empty) {
        Result result;
        try {
            result = transaction.execute(status -> firstStart(empty));
        } catch (MarkedMeanwhile e) {
            result = new Result(Outcome.ALREADY_IN_SERVICE, marker());
        } catch (RuntimeException e) {
            if (!empty) {
                throw e;
            }
            throw new IllegalStateException(VARIABLE + "=true : la base neuve n'a pas pu être vidée de ses données d'exemple ; rien n'a été "
                    + "supprimé ni marqué, l'opération sera retentée au prochain démarrage. Démarrage interrompu.", e);
        }
        report(result, empty);
        return result;
    }

    private Result firstStart(boolean empty) {
        String marker = marker();
        if (marker != null) {
            return new Result(Outcome.ALREADY_IN_SERVICE, marker);
        }
        // Le marqueur d'abord : il réserve l'opération à cette instance jusqu'à la fin de la transaction
        try {
            jdbc.update("INSERT INTO app_settings (setting_key, setting_value) VALUES (?, ?)", SettingsService.FIRST_START, "…");
        } catch (DuplicateKeyException e) {
            throw new MarkedMeanwhile(e);
        }
        if (!empty) {
            return mark(Outcome.SAMPLE_DATA_KEPT, "");
        }
        List<String> obstacles = MigrationData.obstacles(jdbc, this::decrypt);
        if (!obstacles.isEmpty()) {
            return mark(Outcome.REFUSED, String.join(" ; ", obstacles));
        }
        int removed = removeSampleData();
        int year = createCurrentSeason();
        return mark(Outcome.EMPTIED, removed + " ligne(s) retirée(s), saison " + year + "–" + (year + 1) + " créée");
    }

    /**
     * Vide les tables de données d'exemple, enfants d'abord (ordre des clés étrangères de la sauvegarde). Les autres
     * tables ne sont pas touchées : elles sont vides ({@link MigrationData#obstacles}) ou portent le paramétrage.
     * <p>
     * Chaque suppression doit retirer exactement le nombre de lignes des migrations, et un second examen suit la
     * dernière : si la base a été modifiée depuis le premier (compte, Historique, ligne en plus ou en moins), une
     * erreur annule tout.
     *
     * @throws IllegalStateException la base a été modifiée pendant l'opération
     */
    int removeSampleData() {
        Set<String> sample = MigrationData.sampleTables();
        List<String> ordered = BackupService.tablesChildrenFirst().stream().filter(sample::contains).toList();
        if (ordered.size() != sample.size()) {
            throw new IllegalStateException("Tables de données d'exemple absentes de la sauvegarde : ordre de suppression inconnu");
        }
        int removed = 0;
        for (String table : ordered) {
            int rows = jdbc.update("DELETE FROM " + table);
            if (rows != MigrationData.migratedRows(table)) {
                throw new IllegalStateException(CHANGED_MEANWHILE + table + " : " + rows + " ligne(s) au lieu de "
                        + MigrationData.migratedRows(table) + "). Tout est annulé.");
            }
            removed += rows;
        }
        List<String> changes = MigrationData.changesSinceExamined(jdbc);
        if (!changes.isEmpty()) {
            throw new IllegalStateException(CHANGED_MEANWHILE + String.join(" ; ", changes) + "). Tout est annulé.");
        }
        return removed;
    }

    /** Crée la saison qui contient la date du jour (1er août → 31 juillet) ; renvoie son année de début. */
    int createCurrentSeason() {
        LocalDate today = LocalDate.now(PARIS);
        int year = today.getMonthValue() >= 8 ? today.getYear() : today.getYear() - 1;
        jdbc.update("INSERT INTO seasons (start_year) VALUES (?)", year);
        return year;
    }

    /** Mot de passe d'exemple, en clair ou déjà chiffré par l'application ; null s'il est illisible (clé changée, absente). */
    private String decrypt(String password) {
        try {
            return cipher.decrypt(password);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private Result mark(Outcome outcome, String detail) {
        jdbc.update("UPDATE app_settings SET setting_value = ? WHERE setting_key = ?",
                outcome.code + " " + LocalDateTime.now(PARIS).withNano(0), SettingsService.FIRST_START);
        return new Result(outcome, detail);
    }

    private String marker() {
        List<String> values = jdbc.queryForList("SELECT setting_value FROM app_settings WHERE setting_key = ?", String.class,
                SettingsService.FIRST_START);
        return values.isEmpty() ? null : values.get(0);
    }

    /** Une ligne dans le journal, sans donnée de la base. */
    private static void report(Result result, boolean empty) {
        switch (result.outcome()) {
            case EMPTIED -> log.info("{}=true : base neuve vidée de ses données d'exemple ({})", VARIABLE, result.detail());
            case REFUSED -> log.warn("{}=true ignoré, aucune donnée n'a été supprimée : cette base n'est pas neuve ({}). Elle est "
                    + "désormais marquée comme mise en service : la variable n'aura plus d'effet sur elle.", VARIABLE, result.detail());
            case SAMPLE_DATA_KEPT -> log.info("Premier démarrage de cette version sur cette base : elle est marquée comme mise en service");
            case ALREADY_IN_SERVICE -> {
                if (empty) {
                    log.info("{}=true est sans effet : cette base est déjà en service (marqueur « {} ») ; aucune donnée n'est supprimée",
                            VARIABLE, result.detail());
                }
            }
        }
    }
}
