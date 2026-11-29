package asso.gestion.stock;

import asso.gestion.history.ChangeLogService;
import asso.gestion.safety.ActivityMonitor;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.text.Collator;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Catégories des Stocks, gérées dans la fenêtre « Catégories… » : ajouter, renommer, ordonner, supprimer.
 * <p>
 * La catégorie d'un article reste le texte de {@code stock_items.category} (la version précédente de l'application
 * continue de fonctionner sur la même base) ; la table {@code stock_categories} ne garde que la liste ordonnée des
 * catégories enregistrées, vide tant que personne n'a rien rangé. La liste rendue ({@link #list()}) est : les
 * catégories enregistrées, dans l'ordre choisi, puis celles que des articles portent sans y figurer — écrites depuis
 * la fiche d'un article, par la version précédente ou par une annulation —, par ordre alphabétique. Une catégorie
 * enregistrée reste donc listée sans article ; une autre disparaît avec son dernier article.
 * <p>
 * Une catégorie se désigne par son nom : égalité exacte pour la retrouver (comme les filtres de l'écran), comparaison
 * sans casse pour refuser un doublon. Toute écriture commence par enregistrer la liste telle qu'elle est affichée
 * ({@link #settle}) : la catégorie ajoutée arrive à la fin, une catégorie renommée garde sa place. Ajouter, renommer,
 * ordonner : membres ; supprimer : bureau (SecurityConfig), et seulement une catégorie sans article. Chaque écriture
 * est UNE action de l'Historique. Un simple membre, qui ne peut pas supprimer, ajoute au plus
 * {@value #MEMBER_CATEGORIES_PER_DAY} catégories par 24 heures (comptées par personne, {@link ActivityMonitor}).
 */
@Service
public class StockCategoryService {

    static final int MAX_NAME = 80;
    static final int MAX_CATEGORIES = 200;
    /** Nombre de noms qu'un seul déplacement peut citer */
    private static final int MAX_ORDERED = 500;
    /** Catégories qu'un simple membre peut ajouter en 24 heures */
    static final int MEMBER_CATEGORIES_PER_DAY = 20;
    private static final String CATEGORY_CREATED = "STOCK_CATEGORY";

    public record NamePayload(String name) {}

    public record RenamePayload(String from, String to) {}

    /** Glisser-déposer : noms dans l'ordre voulu. */
    public record OrderPayload(List<String> names) {}

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final CurrentUserService currentUser;
    private final ActivityMonitor monitor;

    public StockCategoryService(JdbcTemplate jdbc, ChangeLogService changeLog, CurrentUserService currentUser,
                                ActivityMonitor monitor) {
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.currentUser = currentUser;
        this.monitor = monitor;
    }

    /** Toutes les catégories, dans l'ordre affiché. */
    public List<String> list() {
        List<String> names = new ArrayList<>(
                jdbc.queryForList("SELECT name FROM stock_categories ORDER BY display_order, id", String.class));
        Set<String> registered = new HashSet<>(names);
        jdbc.queryForList("SELECT DISTINCT category FROM stock_items", String.class).stream()
                .filter(c -> c != null && !c.isBlank() && !registered.contains(c))
                .sorted(alphabetical())
                .forEach(names::add);
        return names;
    }

    public List<String> add(String rawName) {
        String name = clean(rawName);
        CurrentUser author = currentUser.current();
        boolean limited = monitor.monitored(author);
        if (limited && monitor.count(author.username(), CATEGORY_CREATED, Duration.ofHours(24)) >= MEMBER_CATEGORIES_PER_DAY) {
            monitor.alert(author.username(), ActivityMonitor.Signal.WRITES,
                    "limite de " + MEMBER_CATEGORIES_PER_DAY + " catégories de stock créées en 24 heures atteinte");
            throw new IllegalArgumentException("Vous avez déjà créé " + MEMBER_CATEGORIES_PER_DAY + " catégories en 24 heures : réessayez demain");
        }
        changeLog.record("Stocks : ajout de la catégorie « " + name + " »", () -> {
            List<String> listed = list();
            if (taken(listed, name, null)) {
                throw new IllegalArgumentException("Cette catégorie existe déjà");
            }
            if (listed.size() >= MAX_CATEGORIES) {
                throw new IllegalArgumentException("Trop de catégories (" + MAX_CATEGORIES + " au plus)");
            }
            listed.add(name);
            settle(listed);
        });
        if (limited) {
            monitor.record(author.username(), CATEGORY_CREATED, 1);
        }
        return list();
    }

    /** Les articles de la catégorie suivent ; un nom porté par une autre catégorie est refusé (pas de fusion). */
    public List<String> rename(String from, String rawTo) {
        String to = clean(rawTo);
        changeLog.record("Stocks : catégorie « " + from + " » renommée en « " + to + " »", () -> {
            List<String> listed = list();
            int place = listed.indexOf(from);
            if (place < 0) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Catégorie introuvable");
            }
            if (to.equals(from)) {
                return;
            }
            if (taken(listed, to, from)) {
                throw new IllegalArgumentException("Une catégorie porte déjà ce nom");
            }
            settle(listed);
            jdbc.update("UPDATE stock_categories SET name = ? WHERE name = ?", to, from);
            jdbc.update("UPDATE stock_items SET category = ? WHERE category = ?", to, from);
        });
        return list();
    }

    /**
     * Les noms cités prennent l'ordre donné, les autres catégories suivent dans leur ordre ; un nom qui n'est pas
     * (ou plus) une catégorie est ignoré.
     */
    public List<String> reorder(List<String> names) {
        if (names == null || names.isEmpty() || names.size() > MAX_ORDERED
                || names.stream().anyMatch(n -> n == null || n.isBlank()) || new HashSet<>(names).size() != names.size()) {
            throw new IllegalArgumentException("Ordre des catégories incorrect");
        }
        changeLog.record("Stocks : nouvel ordre des catégories", () -> {
            List<String> listed = list();
            List<String> wanted = new ArrayList<>(names.stream().filter(listed::contains).toList());
            listed.stream().filter(n -> !wanted.contains(n)).forEach(wanted::add);
            settle(wanted);
        });
        return list();
    }

    /** Seulement une catégorie sans article : supprimer ne retire jamais un article. */
    public void delete(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Catégorie à supprimer absente");
        }
        changeLog.record("Stocks : suppression de la catégorie « " + name + " »", () -> {
            List<String> listed = list();
            if (!listed.remove(name)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Catégorie introuvable");
            }
            Integer articles = jdbc.queryForObject("SELECT COUNT(*) FROM stock_items WHERE category = ?", Integer.class, name);
            if (articles != null && articles > 0) {
                throw new IllegalArgumentException(articles == 1
                        ? "Cette catégorie contient encore 1 article : déplacez-le d'abord"
                        : "Cette catégorie contient encore " + articles + " articles : déplacez-les d'abord");
            }
            jdbc.update("DELETE FROM stock_categories WHERE name = ?", name);
            settle(listed);
        });
    }

    /**
     * Enregistre la liste telle qu'elle est affichée : le rang d'une catégorie est sa place dans la liste. Seules les
     * lignes qui changent sont écrites (l'Historique ne retient que ce que l'action a vraiment changé).
     */
    private void settle(List<String> listed) {
        Map<String, Integer> ranks = new HashMap<>();
        jdbc.query("SELECT name, display_order FROM stock_categories", rs -> {
            ranks.put(rs.getString("name"), rs.getInt("display_order"));
        });
        for (int i = 0; i < listed.size(); i++) {
            String name = listed.get(i);
            Integer rank = ranks.get(name);
            if (rank == null) {
                jdbc.update("INSERT INTO stock_categories (name, display_order) VALUES (?, ?)", name, i);
            } else if (rank != i) {
                jdbc.update("UPDATE stock_categories SET display_order = ? WHERE name = ?", i, name);
            }
        }
    }

    /** Nom déjà porté, sans tenir compte de la casse, par une autre catégorie que {@code except}. */
    private static boolean taken(List<String> listed, String name, String except) {
        return listed.stream().anyMatch(n -> !n.equals(except) && n.equalsIgnoreCase(name));
    }

    private static String clean(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Le nom de la catégorie est obligatoire");
        }
        String name = raw.strip();
        if (name.length() > MAX_NAME) {
            throw new IllegalArgumentException("Nom de catégorie trop long (" + MAX_NAME + " caractères au plus)");
        }
        return name;
    }

    /** Ordre alphabétique français sans accent ni casse (celui de l'écran), puis ordre des caractères pour départager. */
    private static Comparator<String> alphabetical() {
        Collator french = Collator.getInstance(Locale.FRENCH);
        french.setStrength(Collator.PRIMARY);
        Comparator<String> byLetters = french::compare;
        return byLetters.thenComparing(Comparator.naturalOrder());
    }
}
