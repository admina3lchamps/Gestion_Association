package asso.gestion.admin;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Catégories (sous-onglets) de l'onglet « Administratif » : table admin_categories (migration V21).
 * <ul>
 *   <li>lecture : tous les membres (GET /api/admin-categories) ;</li>
 *   <li>ajout, renommage, changement d'ordre, suppression : bureau et administrateurs (règle générale /api/** de
 *       SecurityConfig) ; une catégorie ne peut être supprimée que si elle est vide, et la dernière jamais.</li>
 * </ul>
 * Une entrée sans catégorie (category_id vide : ancienne sauvegarde, catégorie supprimée…) est rangée dans la
 * catégorie par défaut ({@link #defaultCategoryId()}) : celle nommée « Administratif », sinon la première.
 */
@Service
public class AdminCategoryService {

    /** Catégories créées par la migration V21 (et recréées à l'import d'une sauvegarde qui n'en contient pas). */
    public static final List<String> DEFAULT_NAMES = List.of("Contacts", "Administratif", "IT", "Gestion association");
    /** Catégorie des entrées sans catégorie. */
    static final String DEFAULT_NAME = "Administratif";
    static final int MAX_NAME_LENGTH = 100;

    /**
     * @param displayOrder position (1 = première)
     * @param entryCount   nombre d'entrées de la catégorie (entrées sans catégorie comprises pour la catégorie par défaut)
     */
    public record CategoryDto(Long id, String name, int displayOrder, int entryCount) {}

    /** Corps des requêtes POST et PUT ; displayOrder : nouvelle position (PUT uniquement, facultatif). */
    public record CategoryPayload(String name, Integer displayOrder) {}

    /** Nombre de catégories qu'un seul déplacement peut citer */
    private static final int MAX_ORDERED = 500;

    private final JdbcTemplate jdbc;

    public AdminCategoryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Recrée les catégories par défaut (utilisé par l'import d'une ancienne sauvegarde, sans catégories). */
    public static void insertDefaults(JdbcTemplate jdbc) {
        for (int i = 0; i < DEFAULT_NAMES.size(); i++) {
            jdbc.update("INSERT INTO admin_categories (name, display_order) VALUES (?, ?)", DEFAULT_NAMES.get(i), i + 1);
        }
    }

    /** Toutes les catégories dans l'ordre d'affichage, avec le nombre d'entrées de chacune. */
    @Transactional(readOnly = true)
    public List<CategoryDto> list() {
        Long defaultId = defaultCategoryId();
        Map<Long, Integer> counts = new HashMap<>();
        jdbc.query("SELECT category_id, COUNT(*) AS n FROM admin_accounts GROUP BY category_id", rs -> {
            long id = rs.getLong("category_id");
            Long key = rs.wasNull() ? defaultId : id;
            counts.merge(key, rs.getInt("n"), Integer::sum);
        });
        return jdbc.query("SELECT id, name, display_order FROM admin_categories ORDER BY display_order, id",
                (rs, i) -> new CategoryDto(rs.getLong("id"), rs.getString("name"), rs.getInt("display_order"),
                        counts.getOrDefault(rs.getLong("id"), 0)));
    }

    /** Identifiant → nom de toutes les catégories. */
    @Transactional(readOnly = true)
    public Map<Long, String> names() {
        Map<Long, String> names = new HashMap<>();
        jdbc.query("SELECT id, name FROM admin_categories", rs -> {
            names.put(rs.getLong("id"), rs.getString("name"));
        });
        return names;
    }

    /** Catégorie des entrées sans catégorie : « Administratif » si elle existe, sinon la première (null si aucune). */
    @Transactional(readOnly = true)
    public Long defaultCategoryId() {
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM admin_categories ORDER BY CASE WHEN LOWER(name) = LOWER(?) THEN 0 ELSE 1 END, display_order, id",
                Long.class, DEFAULT_NAME);
        return ids.isEmpty() ? null : ids.get(0);
    }

    /** Nom d'une catégorie (« #id » si elle n'existe pas), pour les libellés de l'historique. */
    @Transactional(readOnly = true)
    public String name(Long id) {
        List<String> names = jdbc.queryForList("SELECT name FROM admin_categories WHERE id = ?", String.class, id);
        return names.isEmpty() ? "#" + id : names.get(0);
    }

    /** Vérifie que la catégorie existe (sinon IllegalArgumentException → 400). */
    public void checkExists(Long id) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM admin_categories WHERE id = ?", Integer.class, id);
        if (n == null || n == 0) {
            throw new IllegalArgumentException("Catégorie introuvable : " + id);
        }
    }

    /** Nouvelle catégorie, placée en dernier. */
    @Transactional
    public CategoryDto create(CategoryPayload payload) {
        String name = validName(payload == null ? null : payload.name(), null);
        Integer max = jdbc.queryForObject("SELECT MAX(display_order) FROM admin_categories", Integer.class);
        jdbc.update("INSERT INTO admin_categories (name, display_order) VALUES (?, ?)", name, (max == null ? 0 : max) + 1);
        Long id = jdbc.queryForObject("SELECT id FROM admin_categories WHERE name = ?", Long.class, name);
        return find(id);
    }

    /** Renomme la catégorie (si name est fourni) et/ou la déplace à la position displayOrder (1 = première). */
    @Transactional
    public CategoryDto update(Long id, CategoryPayload payload) {
        checkExists(id);
        if (payload != null && payload.name() != null) {
            jdbc.update("UPDATE admin_categories SET name = ? WHERE id = ?", validName(payload.name(), id), id);
        }
        if (payload != null && payload.displayOrder() != null) {
            List<Long> ids = new ArrayList<>(jdbc.queryForList(
                    "SELECT id FROM admin_categories ORDER BY display_order, id", Long.class));
            ids.remove(id);
            int position = Math.max(0, Math.min(ids.size(), payload.displayOrder() - 1));
            ids.add(position, id);
            // Positions renumérotées 1, 2, 3… : seules les lignes réellement déplacées changent (historique lisible)
            for (int i = 0; i < ids.size(); i++) {
                jdbc.update("UPDATE admin_categories SET display_order = ? WHERE id = ? AND display_order <> ?",
                        i + 1, ids.get(i), i + 1);
            }
        }
        return find(id);
    }

    /**
     * Glisser-déposer de la fenêtre « Catégories » : les catégories citées prennent l'ordre donné, les autres suivent
     * dans leur ordre ; un identifiant inconnu est ignoré. Positions renumérotées 1, 2, 3… : seules les lignes
     * réellement déplacées changent.
     */
    @Transactional
    public List<CategoryDto> reorder(List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > MAX_ORDERED || ids.contains(null)
                || new HashSet<>(ids).size() != ids.size()) {
            throw new IllegalArgumentException("Ordre des catégories incorrect");
        }
        List<Long> current = jdbc.queryForList("SELECT id FROM admin_categories ORDER BY display_order, id", Long.class);
        List<Long> wanted = new ArrayList<>(ids.stream().filter(current::contains).toList());
        current.stream().filter(id -> !wanted.contains(id)).forEach(wanted::add);
        for (int i = 0; i < wanted.size(); i++) {
            jdbc.update("UPDATE admin_categories SET display_order = ? WHERE id = ? AND display_order <> ?",
                    i + 1, wanted.get(i), i + 1);
        }
        return list();
    }

    /** Suppression d'une catégorie vide ; la dernière catégorie ne peut pas être supprimée. */
    @Transactional
    public void delete(Long id) {
        CategoryDto category = find(id);
        if (category.entryCount() > 0) {
            throw new IllegalArgumentException("La catégorie « " + category.name() + " » contient " + category.entryCount()
                    + (category.entryCount() > 1 ? " entrées" : " entrée")
                    + " : déplacez-les dans une autre catégorie avant de la supprimer.");
        }
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM admin_categories", Integer.class);
        if (total != null && total <= 1) {
            throw new IllegalArgumentException("Impossible de supprimer la dernière catégorie.");
        }
        jdbc.update("DELETE FROM admin_categories WHERE id = ?", id);
    }

    private CategoryDto find(Long id) {
        return list().stream().filter(c -> c.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Catégorie introuvable : " + id));
    }

    /** Nom obligatoire, au plus {@link #MAX_NAME_LENGTH} caractères, unique (sans tenir compte des majuscules). */
    private String validName(String raw, Long exceptId) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Le nom de la catégorie est obligatoire");
        }
        if (name.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("Nom de catégorie trop long (" + MAX_NAME_LENGTH + " caractères au maximum)");
        }
        Integer same = jdbc.queryForObject("SELECT COUNT(*) FROM admin_categories WHERE LOWER(name) = LOWER(?) AND id <> ?",
                Integer.class, name, exceptId == null ? -1L : exceptId);
        if (same != null && same > 0) {
            throw new IllegalArgumentException("Une catégorie « " + name + " » existe déjà");
        }
        return name;
    }
}
