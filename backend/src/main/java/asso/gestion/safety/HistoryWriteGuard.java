package asso.gestion.safety;

import asso.gestion.history.ChangeListener.Row;
import asso.gestion.safety.ActivityMonitor.Signal;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Sous le verrou et dans la transaction de l'Historique, avant l'enregistrement et les notifications.
 * Un refus annule toute l'action, même une annulation ; l'alerte reste dans sa propre transaction.
 */
@Component
public class HistoryWriteGuard {

    private static final String DELETE = "DELETE";
    private static final String WRITE = "WRITE";
    private static final Duration TEN_MINUTES = Duration.ofMinutes(10);
    private static final Duration DAY = Duration.ofHours(24);
    private static final int MIN_ACTIVE_DAYS = 3;
    private static final int MIN_DAILY_WRITES = 50;
    private static final int SURGE_FACTOR = 4;

    private record Limits(int warnWrites, int maxWrites, int warnDailyWrites, int maxDailyWrites,
                          int warnDeletes, int maxDeletes, int maxDailyDeletes) {}

    private static final Limits MEMBER = new Limits(150, 200, 600, 800, 10, 30, 100);
    private static final Limits BUREAU = new Limits(300, 400, 1200, 1600, 30, 100, 300);
    private static final Set<String> IMPORT_TABLES = Set.of("adherents", "gym_participants", "gym_payments",
            "gym_activity_participants", "gym_activity_payments");

    private final ActivityMonitor monitor;
    private final CurrentUserService currentUser;

    public HistoryWriteGuard(ActivityMonitor monitor, CurrentUserService currentUser) {
        this.monitor = monitor;
        this.currentUser = currentUser;
    }

    public void check(List<Row> rows) {
        CurrentUser user = currentUser.current();
        if (rows.isEmpty() || user.adminAccount() || user.admin() || (!user.member() && !user.bureau())) {
            return;
        }
        String username = user.username();
        Limits limits = user.bureau() ? BUREAU : MEMBER;
        boolean merge = user.bureau() && mergesBook(rows);
        int deleted = merge ? 1 : (int) rows.stream().filter(row -> row.after() == null).count();
        int writes = merge ? 1 : weight(rows, user.bureau());
        int recentDeletes = 0;
        if (deleted > 0) {
            recentDeletes = monitor.count(username, DELETE, TEN_MINUTES) + deleted;
            checkLimit(username, Signal.DELETIONS, "suppressions", recentDeletes, limits.maxDeletes(),
                    monitor.count(username, DELETE, DAY) + deleted, limits.maxDailyDeletes());
        }
        int recent = monitor.count(username, WRITE, TEN_MINUTES) + writes;
        int daily = monitor.count(username, WRITE, DAY) + writes;
        checkLimit(username, Signal.WRITES, "modifications", recent, limits.maxWrites(), daily, limits.maxDailyWrites());

        monitor.record(username, WRITE, writes);
        monitor.record(username, DELETE, deleted);
        if (recentDeletes >= limits.warnDeletes()) {
            monitor.alert(username, Signal.DELETIONS, recentDeletes + " lignes supprimées en dix minutes");
        }
        if (recent >= limits.warnWrites()) {
            monitor.alert(username, Signal.WRITES, recent + " modifications enregistrées en dix minutes");
        } else if (daily >= limits.warnDailyWrites()) {
            monitor.alert(username, Signal.WRITES, daily + " modifications enregistrées en vingt-quatre heures");
        }
        if (daily >= MIN_DAILY_WRITES) {
            ActivityMonitor.Reference past = monitor.previousWeek(username, WRITE);
            if (past.activeDays() >= MIN_ACTIVE_DAYS && (long) daily * past.activeDays() >= SURGE_FACTOR * past.total()) {
                monitor.alert(username, Signal.SURGE, daily + " modifications en vingt-quatre heures, contre "
                        + past.total() + " sur " + past.activeDays() + " jours actifs la semaine précédente");
            }
        }
    }

    private void checkLimit(String username, Signal signal, String kind, int recent, int max, int daily, int maxDaily) {
        if (recent > max || daily > maxDaily) {
            String period = daily > maxDaily ? "vingt-quatre heures" : "dix minutes";
            int limit = daily > maxDaily ? maxDaily : max;
            monitor.alert(username, signal, "Action refusée : elle dépasserait la limite de " + limit + " " + kind + " en " + period);
            throw new IllegalArgumentException("Trop de " + kind + " en " + period + ". Rien n'a été enregistré. "
                    + "Réessayez plus tard ou contactez un administrateur.");
        }
    }

    /** Réunir un livre déplace ses écritures et retire sa structure, sans supprimer une seule écriture. */
    private static boolean mergesBook(List<Row> rows) {
        return rows.stream().anyMatch(r -> r.table().equals("accounting_books") && r.after() == null)
                && rows.stream().anyMatch(r -> r.table().equals("accounting_entries") && r.before() != null && r.after() != null)
                && rows.stream().allMatch(r -> r.table().startsWith("accounting_")
                        && (r.after() != null || !r.table().equals("accounting_entries") && !r.table().equals("accounting_attachments")));
    }

    /** Une action au minimum, chaque ligne modifiée en lot sinon. Les suppressions ont leur propre plafond. */
    private static int weight(List<Row> rows, boolean bureau) {
        if (rows.size() == 1 || bureau && rows.stream().allMatch(r -> r.after() != null && IMPORT_TABLES.contains(r.table()))) {
            return 1;
        }
        return Math.max(1, (int) rows.stream().filter(HistoryWriteGuard::substantiveUpdate).count());
    }

    private static boolean substantiveUpdate(Row row) {
        if (row.before() == null || row.after() == null) {
            return false;
        }
        for (String column : row.before().keySet()) {
            if (column.equals("display_order")
                    || (row.table().equals("note_pages") && column.equals("parent_page_id"))
                    || (row.table().equals("accounting_entries") && column.equals("reconciled"))) {
                continue;
            }
            if (!Objects.equals(row.before().get(column), row.after().get(column))) {
                return true;
            }
        }
        return false;
    }
}
