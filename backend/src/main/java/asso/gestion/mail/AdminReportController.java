package asso.gestion.mail;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** Rapport hebdomadaire d'utilisation : envoi immédiat aux administrateurs (administrateurs uniquement, SecurityConfig). */
@RestController
public class AdminReportController {

    private final AdminReportService reports;

    public AdminReportController(AdminReportService reports) {
        this.reports = reports;
    }

    /** Envoie le rapport maintenant ; renvoie les adresses auxquelles il a été envoyé. */
    @PostMapping("/api/admin/report/run")
    public Map<String, List<String>> run() {
        return Map.of("sentTo", reports.send());
    }

    /** Aucun envoi réussi (Graph injoignable, configuration incomplète) : 502 avec un message affichable. */
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> mailError(IllegalStateException e) {
        return ResponseEntity.status(502).body(Map.of("message", "Envoi impossible : " + e.getMessage()));
    }
}
