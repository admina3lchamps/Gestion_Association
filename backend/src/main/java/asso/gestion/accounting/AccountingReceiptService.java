package asso.gestion.accounting;

import asso.gestion.accounting.ReceiptStore.Area;
import asso.gestion.attachment.AttachmentFiles;
import asso.gestion.attachment.AttachmentType;
import asso.gestion.history.ChangeLogService;
import asso.gestion.security.CurrentUserService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * Justificatifs d'une écriture : photo d'un ticket de caisse ou d'une facture (JPEG, PNG, WebP), facture en PDF,
 * document (Word, Excel, PowerPoint, OpenDocument, texte : {@link AttachmentType}). Le fichier est dans le
 * {@link ReceiptStore} (dossier « Comptabilite »), la base n'en garde que l'index ({@code accounting_attachments}).
 * Une route ne reçoit jamais un identifiant du stockage : seulement celui d'une ligne de l'index. Types, limites et
 * stockage sont communs avec les fichiers des tâches ({@link AttachmentFiles}).
 *
 * <p>Ordre des écritures : fichier d'abord — hors du verrou de l'Historique, un envoi peut durer —, index ensuite. Un
 * fichier indexé n'est jamais supprimé : retirer un justificatif, ou supprimer son écriture, n'en retire que la ligne
 * (une annulation la rétablit) ; un dépôt dont l'index échoue (écriture complète, supprimée ou exercice clos pendant
 * l'envoi, panne) est retiré du stockage ({@link AttachmentFiles#putIndexed}).
 */
@Service
public class AccountingReceiptService {

    static final long MAX_BYTES = AttachmentFiles.MAX_BYTES;
    static final int MAX_PER_ENTRY = AttachmentFiles.MAX_PER_ITEM;

    public record Receipt(String name, String contentType, byte[] bytes) {}

    private record Indexed(long entryId, String itemId, String name, String contentType) {}

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final AccountingService accounting;
    private final AttachmentFiles files;
    private final CurrentUserService currentUser;

    public AccountingReceiptService(JdbcTemplate jdbc, ChangeLogService changeLog, AccountingService accounting, AttachmentFiles files,
                                    CurrentUserService currentUser) {
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.accounting = accounting;
        this.files = files;
        this.currentUser = currentUser;
    }

    /** Ajoute un justificatif à une écriture d'un exercice ouvert. */
    public void add(Long bookId, long entryId, byte[] content) {
        AccountingService.Editable entry = accounting.editable(bookId, entryId);
        files.requireEnabled();
        AttachmentType type = AttachmentFiles.check(content);
        int already = count(entryId);
        requireRoom(already);
        String name = entry.date() + "_e" + entryId + "_" + (already + 1) + type.extension();
        files.putIndexed(Area.ACCOUNTING, entry.folders(), name, type, content, stored ->
                changeLog.record(accounting.prefix(bookId) + "ajout d'un justificatif", () -> {
                    // Pendant l'envoi, l'écriture a pu être supprimée, son exercice clos, d'autres justificatifs ajoutés
                    accounting.editable(bookId, entryId);
                    requireRoom(count(entryId));
                    jdbc.update("INSERT INTO accounting_attachments (entry_id, item_id, file_name, content_type, file_size, created_at, "
                            + "created_by) VALUES (?, ?, ?, ?, ?, ?, ?)", entryId, stored.itemId(), stored.name(), type.contentType(),
                            content.length, Timestamp.valueOf(LocalDateTime.now(ZoneId.of("Europe/Paris")).withNano(0)),
                            currentUser.current().displayName());
                }), this::indexed);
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
        AttachmentFiles.Content file = files.read(Area.ACCOUNTING, indexed.itemId(), indexed.name(), indexed.contentType());
        return new Receipt(file.name(), file.contentType(), file.bytes());
    }

    private Indexed indexed(long id) {
        return jdbc.query("SELECT entry_id, item_id, file_name, content_type FROM accounting_attachments WHERE id = ?",
                        (rs, i) -> new Indexed(rs.getLong("entry_id"), rs.getString("item_id"), rs.getString("file_name"),
                                rs.getString("content_type")), id).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Justificatif introuvable"));
    }

    /** Une ligne de l'index désigne ce fichier du stockage. */
    private boolean indexed(String itemId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM accounting_attachments WHERE item_id = ?", Integer.class, itemId);
        return n != null && n > 0;
    }

    private int count(long entryId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM accounting_attachments WHERE entry_id = ?", Integer.class, entryId);
        return n == null ? 0 : n;
    }

    private static void requireRoom(int already) {
        AttachmentFiles.requireRoom(already, "Une écriture porte", "justificatifs");
    }
}
