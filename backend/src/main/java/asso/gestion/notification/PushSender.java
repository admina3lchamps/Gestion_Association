package asso.gestion.notification;

/**
 * Envoi du signal de réveil « push » à un appareil Android : un message sans contenu qui lui demande de venir chercher
 * ses notifications ({@code GET /api/device/notifications}). Aucune donnée de l'association ne transite par le service
 * de push.
 */
public interface PushSender {

    enum Result {
        /** Signal accepté par le service de push */
        SENT,
        /** Jeton inconnu du service (application désinstallée, jeton renouvelé) : à oublier */
        UNREGISTERED,
        /** Échec passager (réseau, service indisponible, configuration) : à réessayer */
        FAILED
    }

    /** Faux si le push n'est pas configuré : les appareils interrogent alors le serveur périodiquement. */
    boolean configured();

    Result wake(String pushToken);
}
