package asso.gestion.accounting;

/**
 * Échec du dossier des exports de la comptabilité ({@link ExportArchive}). Le message est une phrase de l'application,
 * montrée telle quelle aux administrateurs : ni montant, ni libellé, ni jeton.
 */
public class ExportArchiveException extends RuntimeException {

    public ExportArchiveException(String message) {
        super(message);
    }
}
