package asso.gestion.config;

/**
 * Jeton d'application Microsoft Graph : obtenu au nom de l'application elle-même, sans utilisateur connecté (envoi des
 * e-mails, sauvegarde quotidienne dans SharePoint). Il porte toutes les permissions d'application accordées à
 * l'inscription Entra ID. Remplacé par un faux fournisseur dans les tests.
 */
public interface GraphAppTokenProvider {

    /**
     * @return le jeton d'accès valide (mis en cache, renouvelé si nécessaire)
     * @throws NotConfiguredException si l'inscription Entra ID ou le certificat de l'application manque
     */
    String accessToken();

    /**
     * Oublie le jeton gardé en mémoire : le prochain {@link #accessToken()} en demande un nouveau à Entra ID. À appeler
     * quand Microsoft Graph refuse le jeton (401, 403) : un jeton délivré avant l'ajout d'une permission d'application
     * ne la porte pas, et resterait utilisé jusqu'à son expiration (environ une heure).
     */
    default void forget() {
    }

    /** Identifiant d'application ou certificat Entra ID absent : aucun jeton ne peut être demandé. */
    class NotConfiguredException extends IllegalStateException {
        public NotConfiguredException(String message) {
            super(message);
        }
    }
}
