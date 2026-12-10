package asso.gestion.stock;

import asso.gestion.history.ChangeLogService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.text.Collator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

@Service
public class StockReferenceService {
    public enum Kind {
        LOCATIONS("locations", "location", 160, null),
        UNITS("units", "unit", 40, "unités");

        final String key;
        final String column;
        final int maxLength;
        final String defaultName;

        Kind(String key, String column, int maxLength, String defaultName) {
            this.key = key;
            this.column = column;
            this.maxLength = maxLength;
            this.defaultName = defaultName;
        }

        static Kind fromPath(String path) {
            return switch (path) {
                case "locations" -> LOCATIONS;
                case "units" -> UNITS;
                default -> throw new IllegalArgumentException("Liste de stock inconnue");
            };
        }
    }

    private final JdbcTemplate jdbc;
    private final ChangeLogService history;

    public StockReferenceService(JdbcTemplate jdbc, ChangeLogService history) {
        this.jdbc = jdbc;
        this.history = history;
    }

    public List<String> list(Kind kind) {
        var names = new LinkedHashSet<>(jdbc.queryForList(
                "SELECT name FROM stock_references WHERE kind = ?", String.class, kind.key));
        names.addAll(jdbc.queryForList("SELECT DISTINCT " + kind.column + " FROM stock_items WHERE "
                + kind.column + " IS NOT NULL", String.class));
        names.addAll(jdbc.queryForList("SELECT DISTINCT " + kind.column + " FROM festival_stock_items WHERE "
                + kind.column + " IS NOT NULL", String.class));
        if (kind.defaultName != null) {
            names.add(kind.defaultName);
        }
        return names.stream().filter(name -> !name.isBlank()).sorted(Collator.getInstance(Locale.FRENCH)).toList();
    }

    public List<String> add(Kind kind, String rawName) {
        String name = checked(kind, rawName);
        return history.record("Ajout d'un choix de stock « " + name + " »", () -> {
            requireAvailable(kind, name, null);
            jdbc.update("INSERT INTO stock_references(kind, name) VALUES (?, ?)", kind.key, name);
            return list(kind);
        });
    }

    public List<String> rename(Kind kind, String from, String rawTo) {
        String to = checked(kind, rawTo);
        return history.record("Renommage d'un choix de stock « " + from + " »", () -> {
            requireEditable(kind, from);
            requireAvailable(kind, to, from);
            if (!to.equals(from)) {
                if (jdbc.update("UPDATE stock_references SET name = ? WHERE kind = ? AND name = ?", to, kind.key, from) == 0) {
                    jdbc.update("INSERT INTO stock_references(kind, name) VALUES (?, ?)", kind.key, to);
                }
                jdbc.update("UPDATE stock_items SET " + kind.column + " = ? WHERE " + kind.column + " = ?", to, from);
                jdbc.update("UPDATE festival_stock_items SET " + kind.column + " = ? WHERE " + kind.column + " = ?", to, from);
            }
            return list(kind);
        });
    }

    public void delete(Kind kind, String name) {
        history.record("Suppression d'un choix de stock « " + name + " »", () -> {
            requireEditable(kind, name);
            Long count = jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM stock_items WHERE " + kind.column
                    + " = ?) + (SELECT COUNT(*) FROM festival_stock_items WHERE " + kind.column + " = ?)",
                    Long.class, name, name);
            if (count != null && count > 0) {
                throw new IllegalArgumentException("Ce choix est utilisé par des articles. Réaffectez-les avant de le supprimer.");
            }
            jdbc.update("DELETE FROM stock_references WHERE kind = ? AND name = ?", kind.key, name);
        });
    }

    private void requireAvailable(Kind kind, String name, String except) {
        if (list(kind).stream().anyMatch(value -> !value.equals(except) && value.equalsIgnoreCase(name))) {
            throw new IllegalArgumentException("Ce nom est déjà utilisé");
        }
    }

    private void requireEditable(Kind kind, String name) {
        if (name == null || !list(kind).contains(name)) {
            throw new IllegalArgumentException("Ce choix n'existe pas");
        }
        if (Objects.equals(kind.defaultName, name)) {
            throw new IllegalArgumentException("L'unité par défaut ne se renomme pas et ne se supprime pas");
        }
    }

    private static String checked(Kind kind, String input) {
        String text = input == null ? "" : input.strip();
        if (text.isEmpty() || text.length() > kind.maxLength || text.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Saisissez un nom sur une ligne (" + kind.maxLength + " caractères au plus)");
        }
        return text;
    }
}
