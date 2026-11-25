package asso.gestion.sharepoint;

import org.springframework.http.HttpStatus;

/** Erreur renvoyée au navigateur avec un statut HTTP et un message en français (jamais de détail technique ni de jeton). */
public class SharePointException extends RuntimeException {

    public static final String SESSION_EXPIRED = "Session Microsoft expirée : reconnectez-vous";

    private final HttpStatus status;
    /** Requête refusée et code d'erreur de Microsoft Graph (« PUT : accessDenied »), ou null ; jamais transmis aux membres */
    private String graphDetail;

    public SharePointException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public static SharePointException sessionExpired() {
        return new SharePointException(HttpStatus.UNAUTHORIZED, SESSION_EXPIRED);
    }

    public HttpStatus getStatus() { return status; }

    /** Requête et code d'erreur de Microsoft Graph à l'origine de l'erreur, pour un message destiné aux administrateurs ; null sinon. */
    public String getGraphDetail() { return graphDetail; }

    SharePointException graphDetail(String detail) {
        this.graphDetail = detail;
        return this;
    }
}
