package asso.gestion.backup;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * Export / import de toutes les données, sauvegarde quotidienne dans SharePoint : administrateurs uniquement
 * (voir SecurityConfig, {@code /api/backup/**}).
 */
@RestController
@RequestMapping("/api/backup")
public class BackupController {

    private final BackupService backup;
    private final SharePointBackupService sharePointBackup;

    public BackupController(BackupService backup, SharePointBackupService sharePointBackup) {
        this.backup = backup;
        this.sharePointBackup = sharePointBackup;
    }

    /**
     * Fichier JSON téléchargé (« gestion-association-AAAAMMJJ-HHMM.json »), jamais mis en cache. Par POST (jeton CSRF exigé) : un
     * simple lien vers cette adresse, ouvert par un administrateur, ne déclenche pas le téléchargement de toutes les données.
     */
    @PostMapping("/export")
    public ResponseEntity<ObjectNode> export() {
        String file = "gestion-association-" + LocalDateTime.now(ZoneId.of("Europe/Paris"))
                .format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")) + ".json";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.APPLICATION_JSON)
                .body(backup.export());
    }

    /** Remplace TOUTES les données par celles du fichier (voir BackupService#importAll). */
    @PostMapping("/import")
    public BackupService.ImportSummary importAll(@RequestBody JsonNode file) {
        return backup.importAll(file);
    }

    /** Sauvegarde quotidienne dans SharePoint : dossier, dernière réussite, dernière erreur. */
    @GetMapping("/sharepoint")
    public SharePointBackupService.Status sharePointStatus() {
        return sharePointBackup.status();
    }

    /** « Sauvegarder maintenant » : même dépôt que la tâche planifiée ; renvoie l'état mis à jour. */
    @PostMapping("/sharepoint")
    public SharePointBackupService.Status backupToSharePoint() {
        return sharePointBackup.backupNow();
    }

    /** Dépôt impossible (permission manquante, SharePoint injoignable…) : 502 avec un message affichable. */
    @ExceptionHandler(SharePointBackupService.BackupFailedException.class)
    public ResponseEntity<Map<String, Object>> backupFailed(SharePointBackupService.BackupFailedException e) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("message", e.getMessage()));
    }
}
