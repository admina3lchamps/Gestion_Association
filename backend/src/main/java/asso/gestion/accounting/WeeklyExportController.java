package asso.gestion.accounting;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Export planifié de la comptabilité dans SharePoint ({@link WeeklyExportService}) : <b>administrateurs
 * uniquement</b>, lecture comprise. Les routes sont sous {@code /api/backup} à dessein — c'est la règle
 * {@code /api/backup/**} de SecurityConfig qui les réserve aux administrateurs ; sous {@code /api/accounting}, elles
 * seraient ouvertes au bureau.
 */
@RestController
@RequestMapping("/api/backup/accounting-export")
public class WeeklyExportController {

    private final WeeklyExportService exports;

    public WeeklyExportController(WeeklyExportService exports) {
        this.exports = exports;
    }

    /** Fréquence, dossier, dernier export réussi, dernière erreur. */
    @GetMapping
    public WeeklyExportService.Status status() {
        return exports.status();
    }

    /** « Exporter maintenant » : même dépôt que le passage planifié ; renvoie l'état mis à jour. */
    @PostMapping
    public WeeklyExportService.Status exportNow() {
        return exports.exportNow();
    }

    /** Dépôt impossible (permission manquante, SharePoint injoignable…) : 502 avec un message affichable. */
    @ExceptionHandler(WeeklyExportService.ExportFailedException.class)
    public ResponseEntity<Map<String, Object>> exportFailed(WeeklyExportService.ExportFailedException e) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("message", e.getMessage()));
    }
}
