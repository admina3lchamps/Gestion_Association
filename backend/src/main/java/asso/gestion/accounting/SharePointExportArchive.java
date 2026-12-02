package asso.gestion.accounting;

import asso.gestion.config.AppEnvironment;
import asso.gestion.sharepoint.GraphFiles;
import asso.gestion.sharepoint.SharePointBackupFolder;
import asso.gestion.sharepoint.SharePointException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.function.Supplier;

/**
 * Exports hebdomadaires de la comptabilité dans SharePoint, sous « Comptabilite/Exports » du dossier réservé aux
 * sauvegardes de l'application ({@link SharePointBackupFolder}) : à la racine de la bibliothèque, hors de
 * l'arborescence que les membres parcourent, masqué et refusé à toute opération faite au nom d'un utilisateur, et
 * réservé aux administrateurs dans SharePoint. Tout se fait <em>au nom de l'application</em> : le passage planifié
 * n'a pas d'utilisateur connecté. L'environnement de développement, qui partage la bibliothèque de la production,
 * a son dossier (« Comptabilite/dev/Exports ») : il ne voit, ne remplace ni ne retire jamais un export de la
 * production.
 */
@Component
public class SharePointExportArchive implements ExportArchive {

    /**
     * Sous-dossier du dossier de la comptabilité ; sans accent : il entre dans des adresses. Aucun dossier de
     * justificatifs ne porte ce nom (« Exercice du … », ou le nom d'une comptabilité suivi de son identifiant).
     */
    static final String FOLDER = "Exports";

    private static final Logger log = LoggerFactory.getLogger(SharePointExportArchive.class);

    private final SharePointBackupFolder reserved;
    /** Chemin du dossier des exports, sous le dossier réservé */
    private final List<String> path;

    public SharePointExportArchive(SharePointBackupFolder reserved, AppEnvironment environment) {
        this.reserved = reserved;
        this.path = environment.dev()
                ? List.of(SharePointReceiptStore.FOLDER, SharePointReceiptStore.DEV_FOLDER, FOLDER)
                : List.of(SharePointReceiptStore.FOLDER, FOLDER);
    }

    @Override
    public boolean enabled() {
        return reserved.enabled();
    }

    @Override
    public String folder() {
        return reserved.name() + "/" + String.join("/", path);
    }

    @Override
    public String library() {
        return reserved.library();
    }

    @Override
    public void put(String fileName, byte[] content) {
        run(() -> reserved.replaceUnder(path, fileName, AccountingExportService.CONTENT_TYPE, content));
    }

    @Override
    public List<Stored> files() {
        return run(() -> reserved.filesUnder(path).stream().map(file -> new Stored(file.id(), file.name())).toList());
    }

    @Override
    public void delete(Stored file) {
        run(() -> {
            reserved.delete(new GraphFiles.Entry(file.id(), file.name(), false, 0, null, null));
            return null;
        });
    }

    /** Une erreur de SharePoint sort en phrase pour les administrateurs ({@link SharePointBackupFolder#explain}). */
    private <T> T run(Supplier<T> action) {
        try {
            return action.get();
        } catch (SharePointException e) {
            log.warn("Export de la comptabilité : SharePoint a répondu {} ({})", e.getStatus().value(), e.getMessage());
            throw new ExportArchiveException(reserved.explain(e));
        }
    }
}
