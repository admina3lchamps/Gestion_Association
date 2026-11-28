package asso.gestion.backup;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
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
    private final BackupName name;

    public BackupController(BackupService backup, SharePointBackupService sharePointBackup, BackupName name) {
        this.backup = backup;
        this.sharePointBackup = sharePointBackup;
        this.name = name;
    }

    /**
     * Fichier JSON téléchargé (« <nom>-AAAAMMJJ-HHMM.json », {@link BackupName}), jamais mis en cache. Par POST (jeton CSRF exigé) : un
     * simple lien vers cette adresse, ouvert par un administrateur, ne déclenche pas le téléchargement de toutes les données.
     */
    @PostMapping("/export")
    public ResponseEntity<ObjectNode> export() {
        String file = name.value() + "-" + LocalDateTime.now(ZoneId.of("Europe/Paris"))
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

    /**
     * Import fait, reprise propre à l'installation en échec (rappels Flyway en erreur) : 500 (un script qui appelle
     * l'API voit un échec) avec un message qui dit de ne PAS redémarrer et d'importer la sauvegarde d'avant, et {@code "imported": true} —
     * seule réponse d'erreur de l'import à le porter : les données SONT remplacées, l'écran les relit et garde
     * l'avertissement affiché.
     */
    @ExceptionHandler(BackupService.RemindersFailedException.class)
    public ResponseEntity<Map<String, Object>> remindersFailed(BackupService.RemindersFailedException e) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("message", e.getMessage(), "imported", true));
    }
}
