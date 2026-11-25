package db.migration;

import asso.gestion.adherent.AdherentController;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

/**
 * Adhérents déjà enregistrés : une majuscule au début de chaque partie du nom et du prénom, le reste en minuscules
 * (« DUPONT » → « Dupont », « pierre-yves » → « Pierre-Yves »), comme pour les nouvelles saisies
 * ({@link AdherentController#capitalizeName(String)}). Migration en Java : la fonction SQL INITCAP n'existe pas dans
 * la base H2 des tests.
 */
public class V20__Adherents_name_case extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        try (Statement st = context.getConnection().createStatement();
             ResultSet rs = st.executeQuery("SELECT id, last_name, first_name FROM adherents");
             PreparedStatement update = context.getConnection().prepareStatement(
                     "UPDATE adherents SET last_name = ?, first_name = ? WHERE id = ?")) {
            while (rs.next()) {
                update.setString(1, AdherentController.capitalizeName(rs.getString("last_name")));
                update.setString(2, AdherentController.capitalizeName(rs.getString("first_name")));
                update.setLong(3, rs.getLong("id"));
                update.addBatch();
            }
            update.executeBatch();
        }
    }
}
