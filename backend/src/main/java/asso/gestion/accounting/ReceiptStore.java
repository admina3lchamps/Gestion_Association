package asso.gestion.accounting;

import java.io.OutputStream;
import java.util.List;

/**
 * Stockage des justificatifs de la comptabilité (tickets de caisse, factures). Les dossiers sont relatifs au dossier
 * réservé à la comptabilité (ex. {@code ["Exercice du 2026-10-17"]}) : une réalisation ne lit ni n'écrit jamais
 * ailleurs. Un fichier déposé n'est jamais supprimé par l'application : retirer un justificatif n'en retire que la
 * ligne, qu'une annulation dans l'Historique peut rétablir. Toute erreur sort en {@link ReceiptStoreException}.
 */
public interface ReceiptStore {

    record Stored(String itemId, String name) {}

    /** Les justificatifs peuvent être déposés (stockage configuré). */
    boolean enabled();

    /** Dépose un fichier ; les dossiers sont créés au besoin, un nom déjà pris est numéroté par le stockage. */
    Stored put(List<String> folders, String fileName, String contentType, byte[] content);

    /** Copie le fichier vers {@code out} ; un fichier absent, ou hors du dossier de la comptabilité, est introuvable. */
    void content(String itemId, OutputStream out);
}
