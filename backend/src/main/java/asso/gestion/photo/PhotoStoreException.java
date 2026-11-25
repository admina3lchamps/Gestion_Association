package asso.gestion.photo;

/** Échec du stockage des photos ; le motif décide de la réponse HTTP ({@link PhotoController}). */
public class PhotoStoreException extends RuntimeException {

    public enum Reason {
        /** SharePoint n'est pas configuré */
        DISABLED,
        /** Plus de jeton Microsoft valide : le membre doit se reconnecter */
        SIGNED_OUT,
        /** Le membre n'a pas les droits nécessaires dans SharePoint */
        DENIED,
        NOT_FOUND,
        UNAVAILABLE
    }

    private final Reason reason;

    public PhotoStoreException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }
}
