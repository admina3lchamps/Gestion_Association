package asso.gestion.accounting;

import asso.gestion.accounting.AccountingService.Exercise;
import asso.gestion.history.ChangeListener.Row;
import asso.gestion.history.OwnUndoRule;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * Ce que la comptabilité interdit de défaire par « Annuler » (annulation par l'auteur, 24 heures) : les limites mêmes
 * de la saisie, que l'annulation contournerait en remettant les lignes dans leur état d'avant.
 * Chaque comptabilité a ses exercices : une ligne est jugée d'après ceux de la sienne.
 * <ul>
 *   <li>rien, pour le bureau, tant que la comptabilité ne lui est pas ouverte (refermée depuis son action) ;</li>
 *   <li>comptabilité à part : sa suppression ne se rétablit pas ici (sa création se défait tant qu'elle est vide :
 *       règle commune de l'Historique sur ce qui a reçu des lignes depuis) ; son nom et sa case « Gym » ne reviennent
 *       pas si une autre les a pris depuis ;</li>
 *   <li>rien de ce qui concerne une comptabilité qui n'existe plus (vidée puis supprimée), ni une écriture dont le
 *       compte, la nature, le rattachement ajouté ou l'événement a été supprimé depuis : la ligne ne pourrait pas
 *       revenir (clé étrangère), et « Annuler » doit alors proposer l'action d'avant ;</li>
 *   <li>écriture ou justificatif : seulement si un exercice ouvert couvre sa date (avant et après l'action) ; le
 *       pointage et le lien d'un chèque avec sa remise se défont toujours ; un justificatif parti avec son écriture
 *       (supprimée par la même action) revient avec elle ;</li>
 *   <li>compte, rattachement : pas leur solde de départ dès qu'un exercice est clos ;</li>
 *   <li>compte « compté dans » un autre : pas ce réglage dès qu'un exercice est clos ; et jamais un état que la saisie
 *       refuse, jugé avec les autres comptes tels qu'ils sont à cet instant — la création d'un compte qui en reçoit
 *       un autre (ce serait le supprimer), le réglage ou le compte remis vers un compte disparu, devenu le compte des
 *       chèques ou lui-même compté, le type « Chèques à déposer » rendu à un compte qui en reçoit un autre ;</li>
 *   <li>mode de paiement ajouté : pas son ajout dès qu'une écriture le porte (il resterait un code sans nom), ni une
 *       écriture dont le mode a été supprimé depuis ;</li>
 *   <li>exercice : son nom ; son ouverture tant qu'il est le dernier, ouvert et sans écriture ; sa clôture tant
 *       qu'aucun exercice ne le suit (rouvrir derrière un autre : administrateurs) ; sa réouverture aux conditions
 *       d'une clôture — aucune dépense en attente ou en cours dedans, aucun exercice précédent resté ouvert. Ni sa
 *       date de début, ni sa suppression : cela se refait dans l'écran, où les règles sont vérifiées.</li>
 * </ul>
 * L'Historique des administrateurs n'y est pas soumis.
 */
@Component
class AccountingUndoRule implements OwnUndoRule {

    private static final String CLOSED = "Cette action de la comptabilité ne se défait plus ici : elle concerne un exercice clos, ou une "
            + "date qu'aucun exercice ouvert ne couvre. Un administrateur peut rouvrir l'exercice.";
    private static final String BOOK_DELETED = "Une comptabilité supprimée ne se rétablit pas par « Annuler » : créez-la de nouveau, "
            + "ou demandez à un administrateur de la rétablir par l'Historique.";
    private static final String GONE = "Cette action de la comptabilité ne se défait plus ici : ce qu'elle concerne — compte, nature, "
            + "rattachement, mode de paiement, événement ou comptabilité — n'existe plus.";
    private static final String MODE_USED = "L'ajout de ce mode de paiement ne se défait plus ici : des écritures le portent.";
    private static final String COUNTED = "Cette action de la comptabilité ne se défait plus ici : le réglage « Compté dans » des comptes "
            + "a changé depuis, et elle remettrait un état qu'il n'accepte pas. Faites le changement dans « Réglages » › « Comptes… ».";
    private static final String PENDING_INSIDE = "La réouverture de cet exercice ne se défait plus ici : il contient une dépense en attente "
            + "ou en cours, qu'un exercice clos ne peut pas garder. Rendez-la définitive, supprimez-la ou changez sa date, puis clôturez "
            + "l'exercice dans l'écran.";
    private static final String EARLIER_OPEN = "La réouverture de cet exercice ne se défait plus ici : un exercice précédent est ouvert. "
            + "Clôturez-le d'abord.";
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
        if (rows.stream().anyMatch(row -> row.table().equals("accounting_books") && row.after() == null)) {
            return new AccountingClosedException(BOOK_DELETED);
        }
        // Exercices de chaque comptabilité concernée, lus une fois (0 : la principale)
        Map<Long, List<Exercise>> read = new HashMap<>();
        Function<Long, List<Exercise>> exercises = book -> read.computeIfAbsent(book == null ? 0L : book, key -> accounting.exercises(book));
        // Comptabilités à part encore là, vérifiées une fois chacune
        Map<Long, Boolean> known = new HashMap<>();
        Function<Row, Boolean> bookGone = row -> {
            Long book = bookOf(row);
            return book != null && !known.computeIfAbsent(book, accounting::bookExists);
        };
        // Écritures que cette action a supprimées : leurs justificatifs sont partis avec elles
        Set<Long> deleted = new HashSet<>();
        rows.stream().filter(row -> row.table().equals("accounting_entries") && row.after() == null).forEach(row -> deleted.add(row.id()));
        for (Row row : rows) {
            String reason = switch (row.table()) {
                case "accounting_entries" -> entry(row, exercises);
                case "accounting_attachments" -> attachment(row, exercises, deleted);
                case "accounting_accounts" -> bookGone.apply(row) ? GONE : account(row, exercises.apply(bookOf(row)));
                case "accounting_scopes" -> bookGone.apply(row) ? GONE : opening(row, exercises.apply(bookOf(row)));
                case "accounting_categories" -> bookGone.apply(row) ? GONE : null;
                case "accounting_exercises" -> bookGone.apply(row) ? GONE : exercise(row, bookOf(row), exercises.apply(bookOf(row)));
                case "accounting_books" -> book(row);
                case "accounting_payment_modes" -> row.before() == null && accounting.modeUsed(row.id()) ? MODE_USED : null;
                default -> null;
            };
            if (reason != null) {
                return new AccountingClosedException(reason);
            }
        }
        return null;
    }

    /**
     * Comptabilité à part renommée, ou dont la case « Gym » a changé : la remettre comme avant ne doit faire ni deux
     * comptabilités du même nom, ni deux comptabilités de la Gym (une autre a pu prendre ce nom ou cette case depuis).
     */
    private String book(Row row) {
        if (row.before() == null || row.after() == null) {
            return null;
        }
        String name = row.before().get("name") instanceof String before ? before : "";
        String clash = accounting.bookClash(row.id(), name, Boolean.TRUE.equals(row.before().get("gym")));
        return clash == null ? null : clash + " : cette action ne se défait plus ici.";
    }

    /** Comptabilité d'un compte, d'une nature, d'un rattachement ou d'un exercice, lue sur la ligne ; null : la principale. */
    private static Long bookOf(Row row) {
        Map<String, Object> state = row.after() != null ? row.after() : row.before();
        return state != null && state.get("book_id") instanceof Number book ? book.longValue() : null;
    }

    private String entry(Row row, Function<Long, List<Exercise>> exercises) {
        if (row.before() != null && row.after() != null && FREE_COLUMNS.containsAll(changed(row))) {
            return null;
        }
        for (Map<String, Object> state : Arrays.asList(row.before(), row.after())) {
            if (state == null) {
                continue;
            }
            // Compte supprimé depuis (avec sa comptabilité, vidée pour cela), nature, rattachement ou événement supprimé
            // par un autre : l'écriture ne pourrait pas revenir à cet état
            for (String column : List.of("account_id", "to_account_id")) {
                if (state.get(column) instanceof Number account && !accounting.accountExists(account.longValue())) {
                    return GONE;
                }
            }
            if (state.get("nature_id") instanceof Number nature && !accounting.categoryExists(nature.longValue())
                    || state.get("event_id") instanceof Number event && !accounting.eventExists(event.longValue())
                    || state.get("scope_id") instanceof Number scope && !accounting.scopeExists(scope.longValue())
                    || state.get("payment_mode") instanceof String mode && !accounting.modeExists(mode)) {
                return GONE;
            }
            // Une écriture appartient à la comptabilité de son compte
            Long book = state.get("account_id") instanceof Number account ? accounting.bookOfAccount(account.longValue()) : null;
            if (!(state.get("entry_date") instanceof String day && AccountingService.writable(exercises.apply(book), LocalDate.parse(day)))) {
                return CLOSED;
            }
        }
        return null;
    }

    /**
     * @param deleted écritures supprimées par l'action jugée : le justificatif parti avec l'une d'elles revient avec
     *                elle — c'est la ligne de l'écriture qui dit si son exercice le permet encore
     */
    private String attachment(Row row, Function<Long, List<Exercise>> exercises, Set<Long> deleted) {
        Map<String, Object> state = row.after() != null ? row.after() : row.before();
        if (!(state.get("entry_id") instanceof Number entry)) {
            return CLOSED;
        }
        if (row.after() == null && deleted.contains(entry.longValue())) {
            return null;
        }
        LocalDate date = accounting.entryDate(entry.longValue());
        return date != null && AccountingService.writable(exercises.apply(accounting.bookOfEntry(entry.longValue())), date) ? null : CLOSED;
    }

    /**
     * Solde de départ d'un compte ou d'un rattachement : il entre dans les soldes de tous les exercices de sa
     * comptabilité, et ne revient donc plus à sa valeur d'avant dès que l'un d'eux est clos. De même le compte dans
     * lequel un compte est « compté ».
     */
    private String opening(Row row, List<Exercise> exercises) {
        if (exercises.stream().noneMatch(Exercise::closed)) {
            return null;
        }
        if (row.before() != null && row.after() != null && !Objects.equals(countedIn(row.before()), countedIn(row.after()))) {
            return CLOSED;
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

    /**
     * Compte : son solde de départ et son réglage « Compté dans » une fois un exercice clos ({@link #opening}) ; puis ce
     * que ce réglage doit aux AUTRES comptes, que l'action n'a pas touchés et qui ont pu changer depuis. Jugé dès que
     * l'annulation supprime le compte (création défaite), le rétablit (suppression défaite), ou lui rend un autre type
     * ou un autre réglage.
     */
    private String account(Row row, List<Exercise> exercises) {
        String reason = opening(row, exercises);
        if (reason != null) {
            return reason;
        }
        Map<String, Object> back = row.before();
        if (back != null && row.after() != null && Objects.equals(back.get("kind"), row.after().get("kind"))
                && Objects.equals(countedIn(back), countedIn(row.after()))) {
            return null;
        }
        String kind = back == null ? null : back.get("kind") instanceof String stored ? stored : "";
        return accounting.countedInHolds(bookOf(row), row.id(), kind, back == null ? null : countedIn(back)) ? null : COUNTED;
    }

    private static Long countedIn(Map<String, Object> state) {
        return state.get("counted_in_id") instanceof Number id ? Long.valueOf(id.longValue()) : null;
    }

    private String exercise(Row row, Long book, List<Exercise> exercises) {
        Exercise last = exercises.isEmpty() ? null : exercises.get(exercises.size() - 1);
        boolean isLast = last != null && last.id() == row.id();
        if (row.after() == null) {
            return "Un exercice supprimé ne se rétablit pas par « Annuler » : ouvrez-le de nouveau.";
        }
        if (row.before() == null) {
            // Défaire une ouverture, c'est supprimer l'exercice : le dernier, encore ouvert et sans écriture
            return isLast && !last.closed() && !accounting.hasEntriesFrom(book, last.start()) ? null
                    : "L'ouverture de cet exercice ne se défait plus : il a des écritures, ou un autre exercice le suit.";
        }
        if (!Objects.equals(row.before().get("start_date"), row.after().get("start_date"))) {
            return "La date de début d'un exercice se corrige dans sa fenêtre, pas par « Annuler ».";
        }
        boolean closes = Boolean.TRUE.equals(row.before().get("closed")) && !Boolean.TRUE.equals(row.after().get("closed"));
        if (closes) {
            // Défaire une réouverture, c'est reclôturer l'exercice, à la date où il l'était : aux conditions d'une clôture
            if (!(row.before().get("start_date") instanceof String start && row.before().get("end_date") instanceof String end)) {
                return CLOSED;
            }
            LocalDate from = LocalDate.parse(start);
            if (exercises.stream().anyMatch(x -> x.start().isBefore(from) && !x.closed())) {
                return EARLIER_OPEN;
            }
            return accounting.pendingBetween(book, from, LocalDate.parse(end)) > 0 ? PENDING_INSIDE : null;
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
