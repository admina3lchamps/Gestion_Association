package asso.gestion.accounting;

import asso.gestion.accounting.ReceiptStoreException.Reason;
import asso.gestion.config.AppEnvironment;
import asso.gestion.sharepoint.GraphFiles;
import asso.gestion.sharepoint.SharePointBackupFolder;
import asso.gestion.sharepoint.SharePointException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Pièces jointes dans SharePoint, sous « Comptabilite » (justificatifs) ou « Taches » (fichiers des tâches,
 * {@link ReceiptStore.Area}) dans le dossier réservé aux sauvegardes de l'application
 * ({@link SharePointBackupFolder}) : ce dossier est à la racine de la bibliothèque, hors de l'arborescence que les
 * membres parcourent, masqué et refusé à toute opération faite au nom d'un utilisateur, et réservé aux administrateurs
 * dans SharePoint. Dépôt et lecture se font donc <em>au nom de l'application</em> : le bureau ne voit un justificatif,
 * un membre le fichier d'une tâche, que par l'application, qui ne lit rien hors du sous-dossier demandé (un
 * justificatif ne se lit pas comme fichier d'une tâche). Le retrait d'un fichier déposé mais non indexé suit la même
 * règle : rien n'est retiré hors du sous-dossier demandé. L'environnement de développement dépose sous
 * « Comptabilite/dev » et « Taches/dev ».
 */
@Component
public class SharePointReceiptStore implements ReceiptStore {

    /** Sous-dossier des justificatifs dans le dossier réservé. */
    static final String FOLDER = Area.ACCOUNTING.folder();
    /** Sous-dossier des dépôts de l'environnement de développement (lus par les deux environnements). */
    static final String DEV_FOLDER = "dev";

    private static final Logger log = LoggerFactory.getLogger(SharePointReceiptStore.class);

    private final SharePointBackupFolder reserved;
    private final AppEnvironment environment;

    public SharePointReceiptStore(SharePointBackupFolder reserved, AppEnvironment environment) {
        this.reserved = reserved;
        this.environment = environment;
    }

    @Override
    public boolean enabled() {
        return reserved.enabled();
    }

    @Override
    public Stored put(Area area, List<String> folders, String fileName, String contentType, byte[] content) {
        List<String> path = new ArrayList<>(List.of(area.folder()));
        // L'application de développement partage la bibliothèque de la production : ses essais ont leur dossier
        if (environment.dev()) {
            path.add(DEV_FOLDER);
        }
        path.addAll(folders);
        return run(false, () -> {
            GraphFiles.FileRef file = reserved.putUnder(path, fileName, contentType, content);
            return new Stored(file.id(), file.name());
        });
    }

    @Override
    public void content(Area area, String itemId, OutputStream out) {
        run(true, () -> {
            reserved.content(List.of(area.folder()), itemId, out);
            return null;
        });
    }

    @Override
    public void delete(Area area, String itemId) {
        run(true, () -> {
            reserved.deleteUnder(List.of(area.folder()), itemId);
            return null;
        });
    }

    /**
     * Un refus de SharePoint (401, 403) tient à l'accès de l'application au dossier, pas à la personne : il sort en
     * « indisponible », jamais en refus — les refus répétés alertent les administrateurs.
     *
     * @param reading une lecture ou un retrait : un fichier absent est « introuvable » (pour un dépôt, c'est une panne)
     */
    private <T> T run(boolean reading, Supplier<T> action) {
        if (!reserved.enabled()) {
            throw new ReceiptStoreException(Reason.DISABLED, "Bibliothèque SharePoint non configurée");
        }
        try {
            return action.get();
        } catch (SharePointException e) {
            HttpStatus status = e.getStatus();
            if (reading && status == HttpStatus.NOT_FOUND) {
                throw new ReceiptStoreException(Reason.NOT_FOUND, "Fichier introuvable dans SharePoint");
            }
            log.warn("Pièces jointes : SharePoint a répondu {} ({})", status.value(), e.getMessage());
            throw new ReceiptStoreException(Reason.UNAVAILABLE, status == HttpStatus.UNAUTHORIZED || status == HttpStatus.FORBIDDEN
                    ? "L'application n'a pas accès au dossier réservé de SharePoint : à régler par un administrateur (Administration › Sauvegarde)"
                    : "SharePoint ne répond pas : réessayez dans un instant");
        } catch (IllegalArgumentException e) {
            log.warn("Pièces jointes : dossier ou nom refusé ({})", e.getMessage());
            throw new ReceiptStoreException(Reason.UNAVAILABLE, "Le fichier n'a pas pu être rangé dans SharePoint");
        }
    }
}
