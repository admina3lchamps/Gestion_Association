package asso.gestion.history;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Bouton « Annuler » de la barre du haut : chaque membre choisit une de ses propres actions récentes
 * ({@link ChangeLogService#undoableOwn(int)}, {@link ChangeLogService#undoOwn(long)}). L'Historique complet et
 * l'annulation des actions d'autrui restent réservés aux administrateurs ({@code /api/changes}).
 * <p>
 * Hors de {@code /api/me/} à dessein : ces routes écrivent des données métier, la lecture seule doit les refuser
 * ({@code ReadOnlyModeFilter} laisse passer {@code /api/me/**}).
 */
@RestController
@RequestMapping("/api/my-changes")
public class MyChangesController {

    /** Action annulée et, s'il en reste une, la plus récente encore annulable. */
    public record Undone(OwnChangeDto undone, OwnChangeDto next) {}

    private final ChangeLogService changeLog;

    public MyChangesController(ChangeLogService changeLog) {
        this.changeLog = changeLog;
    }

    /** Ma dernière action encore annulable ; 204 s'il n'y en a pas. */
    @GetMapping("/last")
    public ResponseEntity<OwnChangeDto> last() {
        return changeLog.lastUndoableOwn().map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    /** Mes dix dernières actions encore annulables, à l'ouverture du menu. */
    @GetMapping("/recent")
    public List<OwnChangeDto> recent() {
        return changeLog.undoableOwn(10);
    }

    /** Annule une de mes actions ; 404 si elle n'est pas à moi, 409 si ses données ont changé depuis. */
    @PostMapping("/{id}/undo")
    public Undone undo(@PathVariable long id) {
        OwnChangeDto undone = changeLog.undoOwn(id);
        return new Undone(undone, changeLog.lastUndoableOwn().orElse(null));
    }
}
