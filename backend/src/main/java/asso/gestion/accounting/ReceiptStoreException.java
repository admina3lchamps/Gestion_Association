package asso.gestion.accounting;

/** Échec du stockage des justificatifs ; le motif décide de la réponse HTTP ({@link AccountingController}), jamais un 403. */
public class ReceiptStoreException extends RuntimeException {

    public enum Reason {
        /** Aucun stockage configuré (pas de site SharePoint) */
        DISABLED,
        NOT_FOUND,
        /** Panne, ou accès de l'application au dossier refusé : à régler par un administrateur */
        UNAVAILABLE
    }

    private final Reason reason;

    public ReceiptStoreException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }
}
