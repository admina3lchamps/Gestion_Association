package asso.gestion.signin;

import java.util.regex.Pattern;

public enum SignInReason {
    NO_ACCESS("Compte sans accès"),
    DENIED("Connexion refusée ou annulée"),
    EXPIRED("Demande expirée"),
    INVALID("Réponse ou demande invalide"),
    RIGHTS_UNREADABLE("Droits illisibles"),
    OTHER("Autre erreur");

    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9_.-]{1,64}");
    private static final Pattern MICROSOFT_CODE = Pattern.compile("AADSTS[0-9]{2,10}");
    final String label;

    SignInReason(String label) {
        this.label = label;
    }

    public static String safeCode(String code) {
        return code != null && CODE.matcher(code).matches() ? code : "erreur";
    }

    /** Numéro d'erreur de Microsoft (« AADSTS65004 ») cité par une description, sans rien d'autre de celle-ci. */
    public static String microsoftCode(String description) {
        var found = MICROSOFT_CODE.matcher(description == null ? "" : description);
        return found.find() ? found.group() : "";
    }

    /** Motif enregistré ; celui d'une version plus récente (retour arrière) se lit « Autre erreur ». */
    static SignInReason stored(String name) {
        for (SignInReason reason : values()) if (reason.name().equals(name)) return reason;
        return OTHER;
    }

    public static SignInReason fromCode(String code) {
        return switch (code) {
            case "access_denied" -> DENIED;
            case "authorization_request_not_found" -> EXPIRED;
            case "graph_groups_error" -> RIGHTS_UNREADABLE;
            default -> code.startsWith("invalid_") || code.startsWith("missing_") ? INVALID : OTHER;
        };
    }
}
