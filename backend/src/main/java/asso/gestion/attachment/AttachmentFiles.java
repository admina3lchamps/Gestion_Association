package asso.gestion.attachment;

import asso.gestion.accounting.ReceiptStore;
import asso.gestion.accounting.ReceiptStore.Area;
import asso.gestion.accounting.ReceiptStoreException;
import asso.gestion.accounting.ReceiptStoreException.Reason;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Ce que les pièces jointes ont en commun — justificatifs de la comptabilité ({@code AccountingReceiptService}) et
 * fichiers des tâches ({@link TaskAttachmentService}) : limites (10 Mo par fichier, 5 par élément), type reconnu par le
 * contenu ({@link AttachmentType}), dépôt et lecture dans le {@link ReceiptStore}, chacun dans son dossier. Les droits,
 * l'index en base et l'Historique restent à chaque module ; un fichier déposé dont l'index n'est pas écrit est retiré
 * du stockage ({@link #putIndexed}).
 */
@Service
public class AttachmentFiles {

    public static final long MAX_BYTES = 10L * 1024 * 1024;
    public static final int MAX_PER_ITEM = 5;
    public static final String TOO_BIG = "Fichier trop volumineux (10 Mo au plus)";

    /** Fichier relu, prêt à être servi : type pris dans la liste fermée. */
    public record Content(String name, String contentType, byte[] bytes) {}

    private static final Logger log = LoggerFactory.getLogger(AttachmentFiles.class);

    private final ReceiptStore store;

    public AttachmentFiles(ReceiptStore store) {
        this.store = store;
    }

    /** Le stockage est configuré (SharePoint, ou mémoire en local et dans les tests). */
    public boolean enabled() {
        return store.enabled();
    }

    /** Refuse un dépôt sans stockage configuré, avant tout travail. */
    public void requireEnabled() {
        if (!store.enabled()) {
            throw new ReceiptStoreException(Reason.DISABLED, "Bibliothèque SharePoint non configurée");
        }
    }

    /** Type du fichier, lu dans son contenu ; fichier vide, trop gros ou d'un type non accepté : refusé. */
    public static AttachmentType check(byte[] content) {
        if (content == null || content.length == 0) {
            throw new IllegalArgumentException("Fichier vide");
        }
        if (content.length > MAX_BYTES) {
            throw new IllegalArgumentException(TOO_BIG);
        }
        return AttachmentType.detect(content);
    }

    /** Refuse un fichier de plus quand l'élément en porte déjà le maximum ; {@code what} : « Une écriture porte ». */
    public static void requireRoom(int already, String what, String plural) {
        if (already >= MAX_PER_ITEM) {
            throw new IllegalArgumentException(what + " " + MAX_PER_ITEM + " " + plural + " au plus");
        }
    }

    /**
     * Dépose le fichier (type déjà vérifié par {@link #check}), puis écrit son index : {@code index} reçoit le fichier
     * déposé — nom final retenu par le stockage — et écrit sa ligne. Fichier d'abord, hors du verrou de l'Historique (un
     * envoi peut durer), index ensuite. Si l'index n'est pas écrit — élément supprimé ou complet pendant l'envoi, saison
     * ou exercice terminé, panne —, le fichier est retiré du stockage avant que l'erreur ne reparte : sans ligne, rien ne
     * le montrerait, ne le compterait ni ne le retirerait plus tard. {@code indexed} dit si une ligne désigne malgré tout
     * le fichier (identifiant du stockage) : il reste alors, comme dans le doute.
     */
    public void putIndexed(Area area, List<String> folders, String fileName, AttachmentType type, byte[] content,
                           Consumer<ReceiptStore.Stored> index, Predicate<String> indexed) {
        ReceiptStore.Stored stored = store.put(area, folders, fileName, type.contentType(), content);
        try {
            index.accept(stored);
        } catch (RuntimeException e) {
            removeUnindexed(area, stored.itemId(), indexed);
            throw e;
        }
    }

    private void removeUnindexed(Area area, String itemId, Predicate<String> indexed) {
        try {
            if (!indexed.test(itemId)) {
                store.delete(area, itemId);
            }
        } catch (RuntimeException e) {
            log.warn("Pièce jointe déposée mais non indexée, et son retrait du stockage a échoué : {}", e.getMessage());
        }
    }

    /** Relit un fichier de ce dossier ; le type renvoyé reste pris dans la liste (l'index a pu venir d'une sauvegarde). */
    public Content read(Area area, String itemId, String name, String storedType) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        store.content(area, itemId, out);
        String type = AttachmentType.ofContentType(storedType).map(AttachmentType::contentType).orElse("application/octet-stream");
        return new Content(name, type, out.toByteArray());
    }
}
