package asso.gestion.festival;

import asso.gestion.history.ChangeLogService;
import asso.gestion.service.SeasonService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.text.Collator;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Associations et rôles proposés pour les participants de la fête (table {@code festival_references}), sur le modèle
 * des lieux et unités du stock ({@code StockReferenceService}). Seules comptent les saisons modifiables
 * ({@link SeasonService#isEditable}) : la liste réunit le catalogue et les valeurs portées par leurs participants, un
 * renommage ne se répercute que sur eux, et une valeur qu'ils portent encore ne se supprime pas. Les saisons terminées,
 * en consultation seule, gardent leur texte d'origine : un renommage reste ainsi annulable par son auteur.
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
    private final SeasonService seasons;

    public FestivalReferenceService(JdbcTemplate jdbc, ChangeLogService history, SeasonService seasons) {
        this.jdbc = jdbc;
        this.history = history;
        this.seasons = seasons;
    }

    public List<String> list(Kind kind) {
        var names = new LinkedHashSet<>(jdbc.queryForList(
                "SELECT name FROM festival_references WHERE kind = ?", String.class, kind.key));
        List<Long> editable = editableSeasons();
        if (!editable.isEmpty()) {
            names.addAll(jdbc.queryForList("SELECT DISTINCT " + kind.column + " FROM festival_participants WHERE "
                    + kind.column + " IS NOT NULL AND season_id IN (" + placeholders(editable) + ")",
                    String.class, editable.toArray()));
        }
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
                List<Long> editable = editableSeasons();
                if (!editable.isEmpty()) {
                    jdbc.update("UPDATE festival_participants SET " + kind.column + " = ? WHERE " + kind.column
                            + " = ? AND season_id IN (" + placeholders(editable) + ")", withSeasons(editable, to, from));
                }
            }
            return list(kind);
        });
    }

    public void delete(Kind kind, String name) {
        history.record(kind.deleteLabel + " « " + name + " »", () -> {
            requireExisting(kind, name);
            List<Long> editable = editableSeasons();
            Long count = editable.isEmpty() ? 0L : jdbc.queryForObject("SELECT COUNT(*) FROM festival_participants WHERE "
                    + kind.column + " = ? AND season_id IN (" + placeholders(editable) + ")",
                    Long.class, withSeasons(editable, name));
            if (count != null && count > 0) {
                throw new IllegalArgumentException("Ce choix est porté par des participants. Réaffectez-les avant de le supprimer.");
            }
            jdbc.update("DELETE FROM festival_references WHERE kind = ? AND name = ?", kind.key, name);
        });
    }

    private List<Long> editableSeasons() {
        return seasons.list().stream().filter(SeasonService.SeasonDto::editable).map(SeasonService.SeasonDto::id).toList();
    }

    private static String placeholders(List<Long> ids) {
        return String.join(", ", Collections.nCopies(ids.size(), "?"));
    }

    private static Object[] withSeasons(List<Long> ids, Object... first) {
        Object[] args = new Object[first.length + ids.size()];
        System.arraycopy(first, 0, args, 0, first.length);
        for (int i = 0; i < ids.size(); i++) args[first.length + i] = ids.get(i);
        return args;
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
