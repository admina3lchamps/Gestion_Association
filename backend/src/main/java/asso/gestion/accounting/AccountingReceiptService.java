package asso.gestion.accounting;

import asso.gestion.accounting.ReceiptStoreException.Reason;
import asso.gestion.history.ChangeLogService;
import asso.gestion.photo.ImageSignature;
import asso.gestion.security.CurrentUserService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Justificatifs d'une écriture : photo d'un ticket de caisse ou d'une facture (JPEG, PNG, WebP), facture en PDF. Le
 * fichier est dans le {@link ReceiptStore}, la base n'en garde que l'index ({@code accounting_attachments}). Une route
 * ne reçoit jamais un identifiant du stockage : seulement celui d'une ligne de l'index.
 *
 * <p>Ordre des écritures : fichier d'abord — hors du verrou de l'Historique, un envoi peut durer —, index ensuite. Un
 * fichier n'est jamais supprimé : retirer un justificatif, ou supprimer son écriture, n'en retire que la ligne (une
 * annulation la rétablit) ; un dépôt dont l'index échoue laisse un fichier sans ligne, que rien ne montre.
 */
@Service
public class AccountingReceiptService {

    static final long MAX_BYTES = 10L * 1024 * 1024;
    static final int MAX_PER_ENTRY = 5;
    private static final String PDF = "application/pdf";
    /** Types acceptés, reconnus par le contenu, et extension du fichier rangé ; aucun autre type n'est jamais renvoyé. */
    private static final Map<String, String> EXTENSIONS = Map.of("image/jpeg", ".jpg", "image/png", ".png", "image/webp", ".webp", PDF, ".pdf");
    private static final byte[] PDF_MAGIC = "%PDF-".getBytes(StandardCharsets.US_ASCII);

    public record Receipt(String name, String contentType, byte[] bytes) {}

    private record Indexed(long entryId, String itemId, String name, String contentType) {}

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final AccountingService accounting;
    private final ReceiptStore store;
    private final CurrentUserService currentUser;

    public AccountingReceiptService(JdbcTemplate jdbc, ChangeLogService changeLog, AccountingService accounting, ReceiptStore store,
                                    CurrentUserService currentUser) {
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.accounting = accounting;
        this.store = store;
        this.currentUser = currentUser;
    }

    /** Ajoute un justificatif à une écriture d'un exercice ouvert. */
    public void add(Long bookId, long entryId, byte[] content) {
        AccountingService.Editable entry = accounting.editable(bookId, entryId);
        if (!store.enabled()) {
            throw new ReceiptStoreException(Reason.DISABLED, "Bibliothèque SharePoint non configurée");
        }
        String type = type(content);
        int already = count(entryId);
        requireRoom(already);
        String name = entry.date() + "_e" + entryId + "_" + (already + 1) + EXTENSIONS.get(type);
        ReceiptStore.Stored stored = store.put(entry.folders(), name, type, content);
        changeLog.record(accounting.prefix(bookId) + "ajout d'un justificatif", () -> {
            // Pendant l'envoi, l'écriture a pu être supprimée, son exercice clos, d'autres justificatifs ajoutés
            accounting.editable(bookId, entryId);
            requireRoom(count(entryId));
            jdbc.update("INSERT INTO accounting_attachments (entry_id, item_id, file_name, content_type, file_size, created_at, created_by) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?)", entryId, stored.itemId(), stored.name(), type, content.length,
                    Timestamp.valueOf(LocalDateTime.now(ZoneId.of("Europe/Paris")).withNano(0)), currentUser.current().displayName());
        });
    }

    /** Retire un justificatif d'une écriture d'un exercice ouvert ; le fichier reste dans le stockage. */
    public void remove(Long bookId, long id) {
        Indexed indexed = indexed(id);
        changeLog.record(accounting.prefix(bookId) + "retrait d'un justificatif", () -> {
            accounting.editable(bookId, indexed.entryId());
            jdbc.update("DELETE FROM accounting_attachments WHERE id = ?", id);
        });
    }

    /** Fichier d'un justificatif (lecture permise aussi dans un exercice clos). */
    public Receipt read(long id) {
        Indexed indexed = indexed(id);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        store.content(indexed.itemId(), out);
        // L'index a pu venir d'une sauvegarde importée : le type renvoyé reste pris dans la liste
        String type = EXTENSIONS.containsKey(indexed.contentType()) ? indexed.contentType() : "application/octet-stream";
        return new Receipt(indexed.name(), type, out.toByteArray());
    }

    private Indexed indexed(long id) {
        return jdbc.query("SELECT entry_id, item_id, file_name, content_type FROM accounting_attachments WHERE id = ?",
                        (rs, i) -> new Indexed(rs.getLong("entry_id"), rs.getString("item_id"), rs.getString("file_name"),
                                rs.getString("content_type")), id).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Justificatif introuvable"));
    }

    private int count(long entryId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM accounting_attachments WHERE entry_id = ?", Integer.class, entryId);
        return n == null ? 0 : n;
    }

    private static void requireRoom(int already) {
        if (already >= MAX_PER_ENTRY) {
            throw new IllegalArgumentException("Une écriture porte " + MAX_PER_ENTRY + " justificatifs au plus");
        }
    }

    /** Type lu dans le contenu, jamais dans le nom ni le type annoncés. */
    private static String type(byte[] content) {
        if (content == null || content.length == 0) {
            throw new IllegalArgumentException("Fichier vide");
        }
        if (content.length > MAX_BYTES) {
            throw new IllegalArgumentException("Fichier trop volumineux (10 Mo au plus)");
        }
        if (content.length >= PDF_MAGIC.length && Arrays.equals(content, 0, PDF_MAGIC.length, PDF_MAGIC, 0, PDF_MAGIC.length)) {
            return PDF;
        }
        return ImageSignature.detect(Arrays.copyOf(content, Math.min(content.length, 16)))
                .orElseThrow(() -> new IllegalArgumentException("Seules les photos (JPEG, PNG, WebP) et les PDF sont acceptés"));
    }
}
