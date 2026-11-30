package asso.gestion.accounting;

import asso.gestion.accounting.AccountingService.Exercise;
import asso.gestion.history.ChangeListener.Row;
import asso.gestion.history.OwnUndoRule;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Ce que la comptabilité interdit de défaire par « Annuler » (annulation par l'auteur, 24 heures) : les limites mêmes
 * de la saisie, que l'annulation contournerait en remettant les lignes dans leur état d'avant.
 * <ul>
 *   <li>rien, pour le bureau, tant que la comptabilité ne lui est pas ouverte (refermée depuis son action) ;</li>
 *   <li>écriture ou justificatif : seulement si un exercice ouvert couvre sa date (avant et après l'action) ; le
 *       pointage et le lien d'un chèque avec sa remise se défont toujours ;</li>
 *   <li>compte : pas son solde de départ dès qu'un exercice est clos ;</li>
 *   <li>exercice : son nom ; son ouverture tant qu'il est le dernier, ouvert et sans écriture ; sa clôture tant
 *       qu'aucun exercice ne le suit (rouvrir derrière un autre : administrateurs). Ni sa date de début, ni sa
 *       suppression : cela se refait dans l'écran, où les règles sont vérifiées.</li>
 * </ul>
 * L'Historique des administrateurs n'y est pas soumis.
 */
@Component
class AccountingUndoRule implements OwnUndoRule {

    private static final String CLOSED = "Cette action de la comptabilité ne se défait plus ici : elle concerne un exercice clos, ou une "
            + "date qu'aucun exercice ouvert ne couvre. Un administrateur peut rouvrir l'exercice.";
    /** Ce qui se modifie encore dans un exercice clos */
    private static final Set<String> FREE_COLUMNS = Set.of("reconciled", "deposit_id");

    private final AccountingService accounting;

    AccountingUndoRule(AccountingService accounting) {
        this.accounting = accounting;
    }

    @Override
    public RuntimeException refusal(List<Row> rows) {
        if (rows.stream().noneMatch(row -> row.table().startsWith("accounting_"))) {
            return null;
        }
        if (!accounting.accessible()) {
            // Refermée au bureau depuis : il n'y défait plus rien, pas plus qu'il n'y lit ou n'y écrit
            return new AccessDeniedException("La comptabilité n'est pas ouverte au bureau");
        }
        List<Exercise> exercises = accounting.exercises();
        for (Row row : rows) {
            String reason = switch (row.table()) {
                case "accounting_entries" -> entry(row, exercises);
                case "accounting_attachments" -> attachment(row, exercises);
                case "accounting_accounts" -> account(row, exercises);
                case "accounting_exercises" -> exercise(row, exercises);
                default -> null;
            };
            if (reason != null) {
                return new AccountingClosedException(reason);
            }
        }
        return null;
    }

    private static String entry(Row row, List<Exercise> exercises) {
        if (row.before() != null && row.after() != null && FREE_COLUMNS.containsAll(changed(row))) {
            return null;
        }
        for (Map<String, Object> state : Arrays.asList(row.before(), row.after())) {
            if (state != null && !(state.get("entry_date") instanceof String day && AccountingService.writable(exercises, LocalDate.parse(day)))) {
                return CLOSED;
            }
        }
        return null;
    }

    private String attachment(Row row, List<Exercise> exercises) {
        Map<String, Object> state = row.after() != null ? row.after() : row.before();
        LocalDate date = state.get("entry_id") instanceof Number entry ? accounting.entryDate(entry.longValue()) : null;
        return date != null && AccountingService.writable(exercises, date) ? null : CLOSED;
    }

    private String account(Row row, List<Exercise> exercises) {
        if (exercises.stream().noneMatch(Exercise::closed)) {
            return null;
        }
        try {
            return accounting.sameOpening(opening(row.before()), opening(row.after())) ? null : CLOSED;
        } catch (IllegalArgumentException e) {
            return CLOSED;
        }
    }

    private static String opening(Map<String, Object> state) {
        return state != null && state.get("opening_enc") instanceof String stored ? stored : null;
    }

    private String exercise(Row row, List<Exercise> exercises) {
        Exercise last = exercises.isEmpty() ? null : exercises.get(exercises.size() - 1);
        boolean isLast = last != null && last.id() == row.id();
        if (row.after() == null) {
            return "Un exercice supprimé ne se rétablit pas par « Annuler » : ouvrez-le de nouveau.";
        }
        if (row.before() == null) {
            // Défaire une ouverture, c'est supprimer l'exercice : le dernier, encore ouvert et sans écriture
            return isLast && !last.closed() && !accounting.hasEntriesFrom(last.start()) ? null
                    : "L'ouverture de cet exercice ne se défait plus : il a des écritures, ou un autre exercice le suit.";
        }
        if (!Objects.equals(row.before().get("start_date"), row.after().get("start_date"))) {
            return "La date de début d'un exercice se corrige dans sa fenêtre, pas par « Annuler ».";
        }
        boolean reopens = Boolean.TRUE.equals(row.after().get("closed")) && !Boolean.TRUE.equals(row.before().get("closed"));
        return reopens && !isLast ? "L'exercice suivant est ouvert : seul un administrateur peut rouvrir celui-ci." : null;
    }

    /** Colonnes dont la valeur diffère entre les deux états de la ligne. */
    private static Set<String> changed(Row row) {
        Set<String> columns = new HashSet<>(row.before().keySet());
        columns.addAll(row.after().keySet());
        columns.removeIf(column -> Objects.equals(row.before().get(column), row.after().get(column)));
        return columns;
    }
}
