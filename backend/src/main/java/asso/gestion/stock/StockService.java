package asso.gestion.stock;

import asso.gestion.history.ChangeLogService;
import asso.gestion.security.CurrentUserService;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Gestion simple des stocks et du matériel de l'association :
 * quantités ajustables en un clic (− / +), seuil « à racheter », lieu de rangement et suivi des prêts.
 */
@Service
public class StockService {
    public enum Inventory {
        GENERAL("stock_items", "Stocks"), FESTIVAL("festival_stock_items", "Stock de la fête");

        final String table;
        final String label;

        Inventory(String table, String label) {
            this.table = table;
            this.label = label;
        }
    }

    public record StockItemDto(Long id, String name, String category, String subcategory, int quantity, String unit, int minQuantity,
                               String location, String borrowedBy, LocalDate borrowedSince, String notes,
                               LocalDateTime updatedAt, String updatedBy, boolean lowStock, Integer displayOrder) {}

    public record StockItemPayload(String name, String category, String subcategory, Integer quantity, String unit, Integer minQuantity,
                                   String location, String borrowedBy, LocalDate borrowedSince, String notes) {}

    private static final RowMapper<StockItemDto> ITEM_MAPPER = (rs, i) -> {
        int qty = rs.getInt("quantity");
        int minQty = rs.getInt("min_quantity");
        Date borrowedSince = rs.getDate("borrowed_since");
        Timestamp updatedAt = rs.getTimestamp("updated_at");
        return new StockItemDto(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("category"),
                rs.getString("subcategory"),
                qty,
                rs.getString("unit"),
                minQty,
                rs.getString("location"),
                rs.getString("borrowed_by"),
                borrowedSince != null ? borrowedSince.toLocalDate() : null,
                rs.getString("notes"),
                updatedAt != null ? updatedAt.toLocalDateTime() : null,
                rs.getString("updated_by"),
                minQty > 0 && qty <= minQty,
                rs.getObject("display_order", Integer.class));
    };

    private static final String SELECT_COLUMNS = """
            SELECT id, name, category, subcategory, quantity, unit, min_quantity, location,
                   borrowed_by, borrowed_since, notes, updated_at, updated_by, display_order
            FROM
            """;

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final CurrentUserService currentUser;

    public StockService(JdbcTemplate jdbc, ChangeLogService changeLog, CurrentUserService currentUser) {
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.currentUser = currentUser;
    }

    public List<StockItemDto> listAll() {
        return listAll(Inventory.GENERAL);
    }

    public List<StockItemDto> listAll(Inventory scope) {
        return jdbc.query(SELECT_COLUMNS + scope.table + " ORDER BY CASE WHEN display_order IS NULL THEN 1 ELSE 0 END, display_order, "
                + "LOWER(category), LOWER(subcategory), LOWER(name), id", ITEM_MAPPER);
    }

    /**
     * Ordre choisi par glisser-déposer : les articles cités prennent l'ordre de la liste (un article ajouté ensuite se
     * place après ceux déjà ordonnés).
     */
    public List<StockItemDto> reorder(List<Long> ids) {
        return reorder(Inventory.GENERAL, ids);
    }

    /** Comme {@link #reorder(List)}, dans le stock donné : un identifiant d'un autre stock n'y change rien. */
    public List<StockItemDto> reorder(Inventory scope, List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > 5000 || ids.contains(null)
                || new java.util.HashSet<>(ids).size() != ids.size()) {
            throw new IllegalArgumentException("Ordre de la liste incorrect");
        }
        changeLog.record(scope.label + " : nouvel ordre de la liste", () -> {
            for (int i = 0; i < ids.size(); i++) {
                jdbc.update("UPDATE " + scope.table + " SET display_order = ? WHERE id = ?", i + 1, ids.get(i));
            }
            return null;
        });
        return listAll(scope);
    }

    public StockItemDto getById(long id) {
        return getById(Inventory.GENERAL, id);
    }

    private StockItemDto getById(Inventory scope, long id) {
        try {
            return jdbc.queryForObject(SELECT_COLUMNS + scope.table + " WHERE id = ?", ITEM_MAPPER, id);
        } catch (EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Article introuvable");
        }
    }

    public StockItemDto create(StockItemPayload payload) {
        return create(Inventory.GENERAL, payload);
    }

    public StockItemDto create(Inventory scope, StockItemPayload payload) {
        String name = cleanRequired(payload != null ? payload.name() : null, 160, "Le nom de l'article est obligatoire");
        String category = cleanDefault(payload.category(), 80, "Autre");
        String subcategory = cleanOptional(payload.subcategory(), 80);
        int quantity = Math.max(0, payload.quantity() != null ? payload.quantity() : 0);
        String unit = cleanDefault(payload.unit(), 40, "unités");
        int minQuantity = Math.max(0, payload.minQuantity() != null ? payload.minQuantity() : 0);
        String location = cleanOptional(payload.location(), 160);
        String borrowedBy = cleanOptional(payload.borrowedBy(), 160);
        LocalDate borrowedSince = borrowedBy.isEmpty() ? null
                : (payload.borrowedSince() != null ? payload.borrowedSince() : LocalDate.now());
        String notes = cleanOptional(payload.notes(), 1000);
        String actor = currentUser.current().displayName();

        long id = changeLog.record(scope.label + " : ajout de « " + name + " »", () -> {
            KeyHolder kh = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement("""
                        INSERT INTO %s
                            (name, category, subcategory, quantity, unit, min_quantity, location, borrowed_by, borrowed_since, notes, updated_at, updated_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, ?)
                        """.formatted(scope.table), new String[]{"id"});
                ps.setString(1, name);
                ps.setString(2, category);
                ps.setString(3, subcategory);
                ps.setInt(4, quantity);
                ps.setString(5, unit);
                ps.setInt(6, minQuantity);
                ps.setString(7, location);
                ps.setString(8, borrowedBy);
                ps.setDate(9, borrowedSince != null ? Date.valueOf(borrowedSince) : null);
                ps.setString(10, notes);
                ps.setString(11, actor);
                return ps;
            }, kh);
            return java.util.Objects.requireNonNull(kh.getKey(), "Identifiant d'article absent").longValue();
        });
        return getById(scope, id);
    }

    public StockItemDto update(long id, StockItemPayload payload) {
        return update(Inventory.GENERAL, id, payload);
    }

    public StockItemDto update(Inventory scope, long id, StockItemPayload payload) {
        return changeLog.record(scope.label + " : modification d'un article", () -> updateItem(scope, id, payload));
    }

    private StockItemDto updateItem(Inventory scope, long id, StockItemPayload payload) {
        StockItemDto existing = getById(scope, id);
        String name = payload != null && payload.name() != null
                ? cleanRequired(payload.name(), 160, "Le nom de l'article est obligatoire")
                : existing.name();
        String category = payload != null && payload.category() != null
                ? cleanDefault(payload.category(), 80, "Autre") : existing.category();
        String subcategory = payload != null && payload.subcategory() != null
                ? cleanOptional(payload.subcategory(), 80) : existing.subcategory();
        int quantity = Math.max(0, payload != null && payload.quantity() != null ? payload.quantity() : existing.quantity());
        String unit = payload != null && payload.unit() != null
                ? cleanDefault(payload.unit(), 40, "unités") : existing.unit();
        int minQuantity = Math.max(0, payload != null && payload.minQuantity() != null ? payload.minQuantity() : existing.minQuantity());
        String location = payload != null && payload.location() != null
                ? cleanOptional(payload.location(), 160) : existing.location();
        String borrowedBy = payload != null && payload.borrowedBy() != null
                ? cleanOptional(payload.borrowedBy(), 160) : existing.borrowedBy();
        LocalDate borrowedSince;
        if (borrowedBy.isEmpty()) {
            borrowedSince = null;
        } else if (payload != null && payload.borrowedSince() != null) {
            borrowedSince = payload.borrowedSince();
        } else if (existing.borrowedSince() != null && borrowedBy.equals(existing.borrowedBy())) {
            borrowedSince = existing.borrowedSince();
        } else {
            borrowedSince = LocalDate.now();
        }
        String notes = payload != null && payload.notes() != null
                ? cleanOptional(payload.notes(), 1000) : existing.notes();
        String actor = currentUser.current().displayName();

        jdbc.update("""
                    UPDATE %s
                    SET name = ?, category = ?, subcategory = ?, quantity = ?, unit = ?, min_quantity = ?, location = ?,
                        borrowed_by = ?, borrowed_since = ?, notes = ?, updated_at = CURRENT_TIMESTAMP, updated_by = ?
                    WHERE id = ?
                    """.formatted(scope.table), name, category, subcategory, quantity, unit, minQuantity, location,
                borrowedBy, borrowedSince != null ? Date.valueOf(borrowedSince) : null, notes, actor, id);
        return getById(scope, id);
    }

    public void delete(long id) {
        delete(Inventory.GENERAL, id);
    }

    public void delete(Inventory scope, long id) {
        StockItemDto existing = getById(scope, id);
        changeLog.record(scope.label + " : suppression de « " + existing.name() + " »", () -> {
            jdbc.update("DELETE FROM " + scope.table + " WHERE id = ?", id);
            return null;
        });
    }

    private static String cleanRequired(String value, int maxLen, String errorMsg) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(errorMsg);
        }
        String trimmed = value.strip();
        return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
    }

    private static String cleanDefault(String value, int maxLen, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String trimmed = value.strip();
        return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
    }

    private static String cleanOptional(String value, int maxLen) {
        if (value == null) {
            return "";
        }
        String trimmed = value.strip();
        return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
    }
}
