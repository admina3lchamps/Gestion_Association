package asso.gestion.sharepoint;

/** Jeton d'accès Microsoft Graph (délégué) de l'utilisateur connecté. */
public interface GraphTokenProvider {

    /**
     * @return le jeton d'accès valide (renouvelé si nécessaire)
     * @throws SharePointException 401 si aucun jeton valide n'est disponible (session Microsoft expirée)
     */
    String accessToken();
}
