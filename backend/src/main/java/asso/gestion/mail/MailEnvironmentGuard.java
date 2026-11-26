package asso.gestion.mail;

import asso.gestion.config.AppEnvironment;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Garde-fou de l'environnement de développement : aucun e-mail ne part vers un membre, quel que soit ce qui le
 * déclenche (récapitulatif, rapport aux administrateurs, e-mail groupé du bureau, sondage, e-mail de test) et quels
 * que soient les réglages enregistrés en base — une copie des données de production peut y avoir activé les envois.
 * <p>
 * Appelé par {@link GraphMailSender}, point unique d'envoi. En production, le message est rendu tel quel. En dev :
 * envoyé à la seule adresse {@code asso.dev.mail-to} (objet préfixé « [DEV] », destinataires d'origine rappelés en tête
 * du message), ou pas du tout si cette adresse n'est pas renseignée.
 */
@Component
public class MailEnvironmentGuard {

    /** Message à envoyer réellement : destinataires, objet et contenu. */
    public record Routed(List<String> recipients, String subject, String html) {}

    private final boolean dev;
    private final String redirectTo;

    public MailEnvironmentGuard(AppEnvironment environment, @Value("${asso.dev.mail-to:}") String redirectTo) {
        this.dev = environment.dev();
        this.redirectTo = redirectTo == null ? "" : redirectTo.strip();
    }

    /** Vrai quand les mails sont détournés vers la seule adresse du dev. */
    public boolean redirects() {
        return dev && !redirectTo.isEmpty();
    }

    /** Message à envoyer à la place de celui demandé ; {@code null} : ne rien envoyer. */
    public Routed route(List<String> recipients, String subject, String html) {
        if (!dev) {
            return new Routed(recipients, subject, html);
        }
        if (redirectTo.isEmpty()) {
            return null;
        }
        StringBuilder notice = new StringBuilder("<p style=\"border:1px solid #999;padding:8px;font-family:sans-serif;font-size:13px\">")
                .append("<b>Environnement de développement.</b> Ce message n'a pas été envoyé à ses ")
                .append(recipients.size()).append(" destinataire(s) :");
        for (String recipient : recipients) {
            notice.append("<br>").append(escape(recipient));
        }
        notice.append("</p>");
        return new Routed(List.of(redirectTo), "[DEV] " + subject, notice + (html == null ? "" : html));
    }

    private static String escape(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
