package db.migration;

import asso.gestion.service.EventColors;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * La couleur du Jour J est désormais calculée à partir de la couleur des tâches (même teinte, plus foncée) :
 * recalcul pour les événements existants, afin que le Gantt et les pastilles suivent la même règle.
 */
public class V9__Recompute_day_j_colors extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Map<Long, String> colors = new LinkedHashMap<>();
        try (Statement st = context.getConnection().createStatement();
             ResultSet rs = st.executeQuery("SELECT id, task_color FROM association_events")) {
            while (rs.next()) {
                String task = rs.getString("task_color");
                if (task != null && task.trim().matches("#[0-9a-fA-F]{6}")) {
                    colors.put(rs.getLong("id"), task.trim());
                }
            }
        }
        try (PreparedStatement ps = context.getConnection().prepareStatement(
                "UPDATE association_events SET task_color = ?, dayjcolor = ? WHERE id = ?")) {
            for (Map.Entry<Long, String> e : colors.entrySet()) {
                String task = EventColors.normalize(e.getValue());
                ps.setString(1, task);
                ps.setString(2, EventColors.dayJColor(task));
                ps.setLong(3, e.getKey());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }
}
