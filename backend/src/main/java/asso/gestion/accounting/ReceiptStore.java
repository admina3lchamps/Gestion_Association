package asso.gestion.accounting;

import java.io.OutputStream;
import java.util.List;

/**
 * Stockage des pièces jointes : justificatifs de la comptabilité (tickets de caisse, factures) et fichiers joints aux
 * tâches. Chaque sorte a son dossier ({@link Area}) ; les dossiers passés sont relatifs à celui-ci (ex.
 * {@code ["Exercice du 2026-10-17"]}) : une réalisation ne lit ni n'écrit jamais ailleurs, et ne lit un fichier que
 * sous le dossier demandé. Un fichier indexé n'est jamais supprimé par l'application : retirer une pièce jointe n'en
 * retire que la ligne, qu'une annulation dans l'Historique peut rétablir. Seul un fichier déposé dont l'index n'a pas pu
 * être écrit est retiré ({@link #delete}) : sans ligne, rien ne le montrerait ni ne le compterait. Toute erreur sort en
 * {@link ReceiptStoreException}.
 */
public interface ReceiptStore {

    /** Dossier d'une sorte de pièces jointes ; sans accent : il entre dans des adresses. */
    enum Area {
        /** Justificatifs de la comptabilité */
        ACCOUNTING("Comptabilite"),
        /** Fichiers joints aux tâches du planning */
        TASKS("Taches");

        private final String folder;

        Area(String folder) {
            this.folder = folder;
        }

        public String folder() {
            return folder;
        }
    }

    record Stored(String itemId, String name) {}

    /** Les pièces jointes peuvent être déposées (stockage configuré). */
    boolean enabled();

    /** Dépose un fichier ; les dossiers sont créés au besoin, un nom déjà pris est numéroté par le stockage. */
    Stored put(Area area, List<String> folders, String fileName, String contentType, byte[] content);

    /** Copie le fichier vers {@code out} ; un fichier absent, ou hors du dossier {@code area}, est introuvable. */
    void content(Area area, String itemId, OutputStream out);

    /**
     * Retire un fichier que l'on vient de déposer et qu'aucune ligne n'indexe (index refusé ou en échec) ; un fichier
     * absent, ou hors du dossier {@code area}, est introuvable et rien n'est retiré.
     */
    void delete(Area area, String itemId);

    /** Justificatif de la comptabilité. */
    default Stored put(List<String> folders, String fileName, String contentType, byte[] content) {
        return put(Area.ACCOUNTING, folders, fileName, contentType, content);
    }

    /** Justificatif de la comptabilité. */
    default void content(String itemId, OutputStream out) {
        content(Area.ACCOUNTING, itemId, out);
    }
}
