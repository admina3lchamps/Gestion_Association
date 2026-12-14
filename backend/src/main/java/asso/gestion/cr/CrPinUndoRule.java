package asso.gestion.cr;

import asso.gestion.history.ChangeConflictException;
import asso.gestion.history.ChangeListener;
import asso.gestion.history.OwnUndoRule;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * « Annuler » de son auteur (barre du haut) ne remet pas une épingle quand un autre compte rendu a été épinglé depuis :
 * un seul l'est à la fois. Annuler la suppression d'un compte rendu épinglé reste permis — le compte rendu revient ; son
 * épingle ne compte que si aucune n'est plus récente ({@link CrPinController}). L'Historique des administrateurs n'y
 * est pas soumis : la plus récente seule compte alors aussi.
 */
@Component
class CrPinUndoRule implements OwnUndoRule {

    private final JdbcTemplate jdbc;

    CrPinUndoRule(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public RuntimeException refusal(List<ChangeListener.Row> rows) {
        boolean restoresPin = rows.stream().anyMatch(r -> "cr_pins".equals(r.table()) && r.before() != null);
        if (!restoresPin || rows.stream().anyMatch(r -> "cr_links".equals(r.table()))) {
            return null;
        }
        Set<Long> undone = rows.stream().filter(r -> "cr_pins".equals(r.table())).map(ChangeListener.Row::id)
                .collect(Collectors.toSet());
        return jdbc.query("SELECT p.id, c.title FROM cr_pins p JOIN cr_links c ON c.id = p.cr_link_id ORDER BY p.id DESC",
                        (rs, i) -> undone.contains(rs.getLong("id")) ? null : rs.getString("title"))
                .stream().filter(Objects::nonNull).findFirst()
                .map(title -> (RuntimeException) new ChangeConflictException("Un autre compte rendu a été épinglé depuis (« "
                        + title + " ») : un seul l'est à la fois. Désépinglez-le d'abord.", List.of()))
                .orElse(null);
    }
}
