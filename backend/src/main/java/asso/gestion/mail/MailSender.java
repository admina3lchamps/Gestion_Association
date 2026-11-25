package asso.gestion.mail;

import java.util.List;

/**
 * Envoi d'un mail HTML (Microsoft Graph en production, faux expéditeur dans les tests).
 * Implémentation : {@link GraphMailSender}. Utilisé par {@link MailDigestService}, {@link BureauMailService} et
 * {@link AdminReportService}.
 */
public interface MailSender {

    /** Pièce jointe d'un mail. */
    record Attachment(String name, String contentType, byte[] content) {}

    /**
     * @param to      adresse du destinataire
     * @param subject objet du mail
     * @param html    contenu HTML
     */
    void send(String to, String subject, String html);

    /**
     * Mail du bureau à tous les membres : un seul envoi, destinataires en copie cachée (adresses non visibles des autres).
     *
     * @param bcc         adresses des destinataires
     * @param replyTo     adresse de réponse (personne du bureau qui envoie), ou null
     * @param attachments pièces jointes (taille totale limitée par l'appelant)
     */
    void sendToMany(List<String> bcc, String subject, String html, String replyTo, List<Attachment> attachments);
}
