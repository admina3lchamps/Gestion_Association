package asso.gestion.gym;

import asso.gestion.history.ChangeLogService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;

import java.sql.PreparedStatement;
import java.util.List;
import java.util.Locale;

/** Registre des activités de Gym ; les données métier de chaque activité sont gérées séparément. */
@Service
public class GymActivityService {

    private static final int MAX_NAME_LENGTH = 80;

    public record ActivityDto(long id, String name, int displayOrder, boolean active, boolean legacyStorage) {}

    public record ActivityPayload(String name, Integer displayOrder, Boolean active) {}

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;

    public GymActivityService(JdbcTemplate jdbc, ChangeLogService changeLog) {
        this.jdbc = jdbc;
        this.changeLog = changeLog;
    }

    public List<ActivityDto> list() {
        return jdbc.query("SELECT id, name, display_order, active, legacy_storage FROM gym_activities "
                        + "ORDER BY display_order, id",
                (rs, row) -> new ActivityDto(rs.getLong("id"), rs.getString("name"), rs.getInt("display_order"),
                        rs.getBoolean("active"), rs.getBoolean("legacy_storage")));
    }

    public ActivityDto resolve(Long id) {
        if (id != null) {
            return require(id);
        }
        return jdbc.query("SELECT id, name, display_order, active, legacy_storage FROM gym_activities "
                        + "WHERE legacy_storage = TRUE",
                        (rs, row) -> new ActivityDto(rs.getLong("id"), rs.getString("name"), rs.getInt("display_order"),
                                rs.getBoolean("active"), rs.getBoolean("legacy_storage")))
                .stream().findFirst().orElseThrow(() -> new IllegalStateException("L'activité historique est absente"));
    }

    public ActivityDto create(ActivityPayload payload) {
        if (payload == null) {
            throw new IllegalArgumentException("Activité manquante");
        }
        String name = checkedName(payload.name());
        String nameKey = nameKey(name);
        try {
            return changeLog.record("Gym : ajout de l'activité « " + name + " »", () -> {
                requireNameAvailable(nameKey, null);
                Integer displayOrder = jdbc.queryForObject(
                        "SELECT COALESCE(MAX(display_order), -1) + 1 FROM gym_activities", Integer.class);
                GeneratedKeyHolder keys = new GeneratedKeyHolder();
                jdbc.update(connection -> {
                    PreparedStatement statement = connection.prepareStatement(
                            "INSERT INTO gym_activities (name, name_key, display_order, active, legacy_storage) "
                                    + "VALUES (?, ?, ?, TRUE, FALSE)", new String[]{"id"});
                    statement.setString(1, name);
                    statement.setString(2, nameKey);
                    statement.setInt(3, displayOrder);
                    return statement;
                }, keys);
                long id = keys.getKeyList().getFirst().entrySet().stream()
                        .filter(entry -> entry.getKey().equalsIgnoreCase("id"))
                        .map(entry -> ((Number) entry.getValue()).longValue())
                        .findFirst().orElseThrow();
                return require(id);
            });
        } catch (DuplicateKeyException duplicate) {
            throw new IllegalArgumentException("Une activité porte déjà ce nom", duplicate);
        }
    }

    public ActivityDto update(long id, ActivityPayload payload) {
        if (payload == null || (payload.name() == null && payload.displayOrder() == null && payload.active() == null)) {
            throw new IllegalArgumentException("Modification d'activité manquante");
        }
        String requestedName = payload.name() == null ? null : checkedName(payload.name());
        if (payload.displayOrder() != null && payload.displayOrder() < 0) {
            throw new IllegalArgumentException("L'ordre d'affichage ne peut pas être négatif");
        }
        try {
            return changeLog.record("Gym : modification d'une activité", () -> {
                ActivityDto current = require(id);
                String name = requestedName == null ? current.name() : requestedName;
                String key = nameKey(name);
                int displayOrder = payload.displayOrder() == null ? current.displayOrder() : payload.displayOrder();
                boolean active = payload.active() == null ? current.active() : payload.active();
                if (current.legacyStorage() && !active) {
                    throw new IllegalArgumentException("L'activité historique ne peut pas être archivée");
                }
                requireNameAvailable(key, id);
                jdbc.update("UPDATE gym_activities SET name = ?, name_key = ?, display_order = ?, active = ? WHERE id = ?",
                        name, key, displayOrder, active, id);
                return require(id);
            });
        } catch (DuplicateKeyException duplicate) {
            throw new IllegalArgumentException("Une activité porte déjà ce nom", duplicate);
        }
    }

    public void delete(long id) {
        ActivityDto activity = require(id);
        if (activity.legacyStorage()) {
            throw new IllegalArgumentException("L'activité historique ne peut pas être supprimée");
        }
        changeLog.record("Gym : suppression de l'activité « " + activity.name() + " »", () -> {
            ActivityDto current = require(id);
            if (current.legacyStorage()) {
                throw new IllegalArgumentException("L'activité historique ne peut pas être supprimée");
            }
            Integer participants = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM gym_activity_participants WHERE activity_id = ?", Integer.class, id);
            Integer sessions = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM gym_activity_sessions WHERE activity_id = ?", Integer.class, id);
            Integer salaryRates = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM accounting_gym_salary_rates WHERE activity_id = ?", Integer.class, id);
            if ((participants != null && participants > 0) || (sessions != null && sessions > 0)
                    || (salaryRates != null && salaryRates > 0)) {
                throw new IllegalArgumentException("Une activité contenant des données ne peut pas être supprimée");
            }
            jdbc.update("DELETE FROM gym_activities WHERE id = ?", id);
        });
    }

    private ActivityDto require(long id) {
        return jdbc.query("SELECT id, name, display_order, active, legacy_storage FROM gym_activities WHERE id = ?",
                        (rs, row) -> new ActivityDto(rs.getLong("id"), rs.getString("name"), rs.getInt("display_order"),
                                rs.getBoolean("active"), rs.getBoolean("legacy_storage")), id)
                .stream().findFirst().orElseThrow(() -> new IllegalArgumentException("Activité introuvable"));
    }

    private void requireNameAvailable(String nameKey, Long exceptId) {
        Integer count = exceptId == null
                ? jdbc.queryForObject("SELECT COUNT(*) FROM gym_activities WHERE name_key = ?", Integer.class, nameKey)
                : jdbc.queryForObject("SELECT COUNT(*) FROM gym_activities WHERE name_key = ? AND id <> ?",
                        Integer.class, nameKey, exceptId);
        if (count != null && count > 0) {
            throw new IllegalArgumentException("Une activité porte déjà ce nom");
        }
    }

    private static String checkedName(String name) {
        String trimmed = name == null ? "" : name.strip();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Le nom de l'activité est obligatoire");
        }
        if (trimmed.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("Le nom de l'activité ne peut pas dépasser " + MAX_NAME_LENGTH + " caractères");
        }
        return trimmed;
    }

    private static String nameKey(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
