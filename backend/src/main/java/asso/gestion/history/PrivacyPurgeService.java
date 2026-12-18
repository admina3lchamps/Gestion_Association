package asso.gestion.history;

import asso.gestion.security.CurrentUserService;
import asso.gestion.service.SeasonService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Purge manuelle des coordonnées des anciennes fiches. L'identité et les paiements restent en place.
 * Effacer aussi les deux états de chaque modification : ni une annulation ni un retour à date ne doit
 * pouvoir rétablir les champs effacés.
 */
@Service
public class PrivacyPurgeService {

    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final int YEARS = 3;

    /** Activité absente : fiche d'adhérent. Aucune des valeurs à effacer ne quitte le serveur. */
    public record Proposal(String token, long id, String season, String name, Long personId, String activity,
                           List<String> categories, boolean historyOnly) {}

    private record Field(String column, String category, Object cleared) {}
    private static final List<Field> CONTACT = List.of(new Field("email", "E-mail", null),
            new Field("phone", "Téléphone", null), new Field("comment", "Commentaire", null));
    private static final List<Field> SPORT = List.of(new Field("address", "Adresse postale", null),
            new Field("city", "Adresse postale", null), new Field("birth_date", "Date de naissance", null),
            new Field("medical_certificate", "Certificat médical", false),
            new Field("certificate_date", "Certificat médical", null));

    private enum Source {
        ADHERENT("adherents"), GYM("gym_participants"), ACTIVITY("gym_activity_participants");

        final String table;
        final List<Field> fields;

        Source(String table) {
            this.table = table;
            List<Field> columns = new ArrayList<>(CONTACT);
            if (!table.equals("adherents")) columns.addAll(SPORT);
            fields = List.copyOf(columns);
        }
    }

    private record Version(long id, String before, String after) {}
    private record Plan(Proposal proposal, Source source, List<Version> changes) {}

    private final NamedParameterJdbcTemplate jdbc;
    private final ChangeLogService history;
    private final SeasonService seasons;
    private final CurrentUserService currentUser;
    private final Clock clock;

    public PrivacyPurgeService(NamedParameterJdbcTemplate jdbc, ChangeLogService history, SeasonService seasons,
                               CurrentUserService currentUser, ObjectProvider<Clock> clocks) {
        this.jdbc = jdbc;
        this.history = history;
        this.seasons = seasons;
        this.currentUser = currentUser;
        this.clock = clocks.getIfUnique(() -> Clock.system(PARIS)).withZone(PARIS);
    }

    private void requireAdmin() {
        if (!currentUser.current().admin() || currentUser.viewAs() != null) {
            throw new AccessDeniedException("Purge réservée aux administrateurs, hors « Vue comme ».");
        }
    }

    public List<Proposal> preview() {
        requireAdmin();
        return history.untracked(() -> plans().stream().map(Plan::proposal)
                .sorted(Comparator.comparing(Proposal::season).thenComparing(Proposal::activity,
                        Comparator.nullsFirst(String.CASE_INSENSITIVE_ORDER)).thenComparing(Proposal::name, String.CASE_INSENSITIVE_ORDER))
                .toList());
    }

    public int purge(List<String> tokens, boolean confirm) {
        requireAdmin();
        if (!confirm || tokens == null || tokens.isEmpty() || tokens.stream().anyMatch(t -> t == null || t.isBlank())
                || new HashSet<>(tokens).size() != tokens.size()) {
            throw new IllegalArgumentException("Sélectionnez les fiches à purger puis confirmez la purge.");
        }
        Set<String> selected = Set.copyOf(tokens);
        // Même verrou et même transaction que l'Historique, mais surtout pas de nouvelle copie « avant ».
        return history.untracked(() -> {
            List<Plan> chosen = plans().stream().filter(p -> selected.contains(p.proposal().token())).toList();
            if (chosen.size() != selected.size()) {
                throw new ChangeConflictException("L'aperçu n'est plus à jour. Rien n'a été effacé. "
                        + "Vérifiez les fiches et refaites votre sélection.", List.of());
            }
            for (Source source : Source.values()) {
                List<Long> ids = chosen.stream().filter(p -> p.source() == source && !p.proposal().historyOnly())
                        .map(p -> p.proposal().id()).toList();
                if (ids.isEmpty()) continue;
                String assignments = source.fields.stream().map(f -> f.column() + (f.cleared() == null ? " = NULL" : " = FALSE"))
                        .collect(Collectors.joining(", "));
                jdbc.update("UPDATE " + source.table + " SET " + assignments + " WHERE id IN (:ids)", Map.of("ids", ids));
            }
            List<Object[]> updates = chosen.stream().flatMap(p -> p.changes().stream())
                    .map(v -> new Object[]{v.before(), v.after(), v.id()}).toList();
            if (!updates.isEmpty()) {
                jdbc.getJdbcTemplate().batchUpdate("UPDATE change_log_row SET before_json = ?, after_json = ? WHERE id = ?", updates);
            }
            history.note("Purge RGPD : " + chosen.size() + (chosen.size() == 1 ? " fiche traitée" : " fiches traitées"));
            return chosen.size();
        });
    }

    private List<Plan> plans() {
        LocalDate today = LocalDate.now(clock);
        Map<Long, String> eligible = new HashMap<>();
        for (SeasonService.SeasonDto season : seasons.list()) {
            if (!season.editable() && season.endDate().plusYears(YEARS).isBefore(today)) {
                eligible.put(season.id(), season.label());
            }
        }
        List<Plan> plans = new ArrayList<>();
        if (eligible.isEmpty()) return plans;
        for (Source source : Source.values()) {
            Map<String, Object> params = Map.of("seasons", eligible.keySet(), "table", source.table);
            Map<Long, List<Version>> versions = new HashMap<>();
            jdbc.query("SELECT h.id, h.row_id, h.before_json, h.after_json FROM change_log_row h JOIN " + source.table
                    + " p ON p.id = h.row_id WHERE h.table_name = :table AND p.season_id IN (:seasons) ORDER BY h.id",
                    params, rs -> {
                        versions.computeIfAbsent(rs.getLong("row_id"), k -> new ArrayList<>())
                                .add(new Version(rs.getLong("id"), rs.getString("before_json"), rs.getString("after_json")));
                    });
            String query = switch (source) {
                case ADHERENT -> "SELECT p.* FROM adherents p";
                // Une sauvegarde antérieure au registre des activités peut ne contenir que les participants.
                case GYM -> "SELECT p.*, COALESCE((SELECT name FROM gym_activities WHERE legacy_storage = TRUE), 'Gym') "
                        + "AS activity FROM gym_participants p";
                case ACTIVITY -> "SELECT p.*, a.name AS activity FROM gym_activity_participants p JOIN gym_activities a ON a.id = p.activity_id";
            };
            for (var raw : jdbc.queryForList(query + " WHERE p.season_id IN (:seasons) ORDER BY p.id", params)) {
                Map<String, Object> row = ChangeLogService.normalizeRow(raw);
                long id = (long) row.get("id");
                String season = eligible.get(row.get("season_id"));
                List<Version> previous = versions.getOrDefault(id, List.of());
                String token = HexFormat.of().formatHex(history.previewDigest(List.of(source.table, season, row, previous)).digest());
                Set<String> categories = new LinkedHashSet<>();
                boolean historyOnly = !clear(row, source, categories);
                List<Version> changes = new ArrayList<>();
                for (Version v : previous) {
                    String before = scrub(v.before(), row, source, categories);
                    String after = scrub(v.after(), row, source, categories);
                    if (!Objects.equals(before, v.before()) || !Objects.equals(after, v.after())) {
                        changes.add(new Version(v.id(), before, after));
                    }
                }
                if (categories.isEmpty()) continue;
                String name = (Objects.toString(row.get("first_name"), "") + " " + row.get("last_name")).strip();
                Proposal proposal = new Proposal(token, id, season, name, (Long) row.get("person_id"), (String) row.get("activity"),
                        List.copyOf(categories), historyOnly);
                plans.add(new Plan(proposal, source, changes));
            }
        }
        return plans;
    }

    /** Un import peut avoir réutilisé le numéro pour une autre saison ou activité, même entre « avant » et « après ». */
    private String scrub(String snapshot, Map<String, Object> current, Source source, Set<String> categories) {
        if (snapshot == null) return null;
        Map<String, Object> row = history.fromJson(snapshot);
        if (!Objects.equals(row.get("id"), current.get("id"))
                || !Objects.equals(row.get("season_id"), current.get("season_id"))
                || !Objects.equals(row.get("activity_id"), current.get("activity_id"))) return snapshot;
        return clear(row, source, categories) ? history.toJson(row) : snapshot;
    }

    private static boolean clear(Map<String, Object> row, Source source, Set<String> categories) {
        boolean changed = false;
        for (Field field : source.fields) {
            Object value = row.get(field.column());
            if (value != null && !value.equals(field.cleared())) {
                categories.add(field.category());
                row.put(field.column(), field.cleared());
                changed = true;
            }
        }
        return changed;
    }
}
