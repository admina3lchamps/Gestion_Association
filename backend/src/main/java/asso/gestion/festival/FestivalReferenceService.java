package asso.gestion.festival;

import asso.gestion.history.ChangeLogService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.text.Collator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Associations et rôles proposés pour les participants de la fête (table {@code festival_references}), sur le modèle
 * des lieux et unités du stock ({@code StockReferenceService}). La liste réunit le catalogue et les valeurs déjà
 * portées par un participant, toutes saisons confondues. Un renommage se répercute sur les participants de toutes les
 * saisons, terminées comprises (comme le renommage d'une catégorie) ; une valeur encore portée ne se supprime pas.
 */
@Service
public class FestivalReferenceService {
    public enum Kind {
        ORGANIZATIONS("organizations", "organization", "Fête : ajout d'une association",
                "Fête : renommage d'une association", "Fête : suppression d'une association"),
        ROLES("roles", "role_label", "Fête : ajout d'un rôle",
                "Fête : renommage d'un rôle", "Fête : suppression d'un rôle");

        static final int MAX_LENGTH = 160;

        final String key;
        final String column;
        final String addLabel;
        final String renameLabel;
        final String deleteLabel;

        Kind(String key, String column, String addLabel, String renameLabel, String deleteLabel) {
            this.key = key;
            this.column = column;
            this.addLabel = addLabel;
            this.renameLabel = renameLabel;
            this.deleteLabel = deleteLabel;
        }

        static Kind fromPath(String path) {
            return switch (path) {
                case "organizations" -> ORGANIZATIONS;
                case "roles" -> ROLES;
                default -> throw new IllegalArgumentException("Liste de la fête inconnue");
            };
        }
    }

    private final JdbcTemplate jdbc;
    private final ChangeLogService history;

    public FestivalReferenceService(JdbcTemplate jdbc, ChangeLogService history) {
        this.jdbc = jdbc;
        this.history = history;
    }

    public List<String> list(Kind kind) {
        var names = new LinkedHashSet<>(jdbc.queryForList(
                "SELECT name FROM festival_references WHERE kind = ?", String.class, kind.key));
        names.addAll(jdbc.queryForList("SELECT DISTINCT " + kind.column + " FROM festival_participants WHERE "
                + kind.column + " IS NOT NULL", String.class));
        return names.stream().filter(name -> !name.isBlank()).sorted(Collator.getInstance(Locale.FRENCH)).toList();
    }

    public List<String> add(Kind kind, String rawName) {
        String name = checked(rawName);
        return history.record(kind.addLabel + " « " + name + " »", () -> {
            requireAvailable(kind, name, null);
            jdbc.update("INSERT INTO festival_references(kind, name) VALUES (?, ?)", kind.key, name);
            return list(kind);
        });
    }

    public List<String> rename(Kind kind, String from, String rawTo) {
        String to = checked(rawTo);
        return history.record(kind.renameLabel + " « " + from + " »", () -> {
            requireExisting(kind, from);
            requireAvailable(kind, to, from);
            if (!to.equals(from)) {
                if (jdbc.update("UPDATE festival_references SET name = ? WHERE kind = ? AND name = ?", to, kind.key, from) == 0) {
                    jdbc.update("INSERT INTO festival_references(kind, name) VALUES (?, ?)", kind.key, to);
                }
                jdbc.update("UPDATE festival_participants SET " + kind.column + " = ? WHERE " + kind.column + " = ?", to, from);
            }
            return list(kind);
        });
    }

    public void delete(Kind kind, String name) {
        history.record(kind.deleteLabel + " « " + name + " »", () -> {
            requireExisting(kind, name);
            Long count = jdbc.queryForObject("SELECT COUNT(*) FROM festival_participants WHERE " + kind.column + " = ?",
                    Long.class, name);
            if (count != null && count > 0) {
                throw new IllegalArgumentException("Ce choix est porté par des participants. Réaffectez-les avant de le supprimer.");
            }
            jdbc.update("DELETE FROM festival_references WHERE kind = ? AND name = ?", kind.key, name);
        });
    }

    private void requireAvailable(Kind kind, String name, String except) {
        if (list(kind).stream().anyMatch(value -> !value.equals(except) && value.equalsIgnoreCase(name))) {
            throw new IllegalArgumentException("Ce nom est déjà utilisé");
        }
    }

    private void requireExisting(Kind kind, String name) {
        if (name == null || !list(kind).contains(name)) {
            throw new IllegalArgumentException("Ce choix n'existe pas");
        }
    }

    private static String checked(String input) {
        String text = input == null ? "" : input.strip();
        if (text.isEmpty() || text.length() > Kind.MAX_LENGTH || text.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Saisissez un nom sur une ligne (" + Kind.MAX_LENGTH + " caractères au plus)");
        }
        return text;
    }
}
