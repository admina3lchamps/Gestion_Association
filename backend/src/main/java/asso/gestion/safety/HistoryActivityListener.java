package asso.gestion.safety;

import asso.gestion.history.ChangeListener;
import asso.gestion.safety.ActivityMonitor.Signal;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * Suppressions et modifications en série d'un simple membre, vues par l'Historique : les administrateurs sont prévenus,
 * l'action n'est pas bloquée (elle reste annulable depuis l'Historique). Le bureau n'est pas surveillé.
 */
@Component
public class HistoryActivityListener implements ChangeListener {

    /** Lignes supprimées en dix minutes */
    static final int DELETIONS_THRESHOLD = 10;
    /** Modifications enregistrées en dix minutes (un pointage de présences complet reste en dessous) */
    static final int WRITES_THRESHOLD = 150;
    /** Modifications enregistrées en vingt-quatre heures */
    static final int DAILY_WRITES_THRESHOLD = 600;
    private static final String DELETE = "DELETE";
    private static final String WRITE = "WRITE";

    private final ActivityMonitor monitor;
    private final CurrentUserService currentUser;

    public HistoryActivityListener(ActivityMonitor monitor, CurrentUserService currentUser) {
        this.monitor = monitor;
        this.currentUser = currentUser;
    }

    @Override
    public void onChanges(String label, List<Row> rows) {
        CurrentUser user = currentUser.current();
        if (!monitor.monitored(user)) {
            return;
        }
        String username = user.username();
        int deleted = (int) rows.stream().filter(r -> r.after() == null).count();
        monitor.record(username, WRITE, 1);
        if (deleted > 0) {
            monitor.record(username, DELETE, deleted);
            int recent = monitor.count(username, DELETE, Duration.ofMinutes(10));
            if (recent >= DELETIONS_THRESHOLD) {
                monitor.alert(username, Signal.DELETIONS, recent + " lignes supprimées en dix minutes");
            }
        }
        int writes = monitor.count(username, WRITE, Duration.ofMinutes(10));
        if (writes >= WRITES_THRESHOLD) {
            monitor.alert(username, Signal.WRITES, writes + " modifications enregistrées en dix minutes");
        } else {
            int daily = monitor.count(username, WRITE, Duration.ofHours(24));
            if (daily >= DAILY_WRITES_THRESHOLD) {
                monitor.alert(username, Signal.WRITES, daily + " modifications enregistrées en vingt-quatre heures");
            }
        }
    }
}
