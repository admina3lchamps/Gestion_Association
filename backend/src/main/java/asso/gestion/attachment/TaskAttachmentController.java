package asso.gestion.attachment;

import asso.gestion.accounting.ReceiptStoreException;
import asso.gestion.attachment.TaskAttachmentService.TaskAttachments;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Pièces jointes d'une tâche ({@link TaskAttachmentService}). Droits par adresse (SecurityConfig) : lecture par tous les
 * membres ({@code GET /api/**}), ajout et retrait par tous les membres ({@code /api/tasks/**}) ; saison terminée,
 * verrou d'édition et limite des simples membres vérifiés par le service.
 */
@RestController
@RequestMapping("/api/tasks/{taskId}/attachments")
public class TaskAttachmentController {

    private final TaskAttachmentService attachments;

    public TaskAttachmentController(TaskAttachmentService attachments) {
        this.attachments = attachments;
    }

    @GetMapping
    public TaskAttachments list(@PathVariable long taskId) {
        return attachments.list(taskId);
    }

    /** Photo, PDF ou document (Word, Excel, PowerPoint, OpenDocument, texte) — 10 Mo, 5 par tâche : champ « file ». */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public TaskAttachments add(@PathVariable long taskId, @RequestParam("file") MultipartFile file) throws IOException {
        if (file.getSize() > AttachmentFiles.MAX_BYTES) {
            throw new IllegalArgumentException(AttachmentFiles.TOO_BIG);
        }
        attachments.add(taskId, file.getOriginalFilename(), file.getBytes());
        return attachments.list(taskId);
    }

    /**
     * Fichier d'une pièce jointe, toujours en téléchargement ({@code attachment} ; {@code nosniff} et {@code no-store} :
     * en-têtes de SecurityConfig, sur toutes les réponses) : l'écran affiche lui-même une photo, et enregistre un PDF ou
     * un document sur l'appareil — jamais rendu dans l'origine de l'application.
     */
    @GetMapping("/{id}/content")
    public ResponseEntity<byte[]> content(@PathVariable long taskId, @PathVariable long id) {
        AttachmentFiles.Content file = attachments.read(taskId, id);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.name(), StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.parseMediaType(file.contentType()))
                .body(file.bytes());
    }

    @DeleteMapping("/{id}")
    public TaskAttachments remove(@PathVariable long taskId, @PathVariable long id) {
        attachments.remove(taskId, id);
        return attachments.list(taskId);
    }

    /**
     * Échec du stockage. Jamais un 403 : il tient à SharePoint ou à l'accès de l'application, pas à la personne, et les
     * refus répétés alertent les administrateurs.
     */
    @ExceptionHandler(ReceiptStoreException.class)
    public ResponseEntity<Map<String, Object>> storeError(ReceiptStoreException e) {
        return switch (e.getReason()) {
            case DISABLED -> error(HttpStatus.CONFLICT, "Les pièces jointes demandent une bibliothèque SharePoint, qui n'est pas configurée");
            case NOT_FOUND -> error(HttpStatus.NOT_FOUND, "Fichier introuvable dans SharePoint");
            case UNAVAILABLE -> error(HttpStatus.BAD_GATEWAY, e.getMessage());
        };
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("message", message));
    }
}
