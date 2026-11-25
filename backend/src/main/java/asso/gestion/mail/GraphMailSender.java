package asso.gestion.mail;

import asso.gestion.config.GraphAppTokenProvider;
import asso.gestion.config.Organization;
import asso.gestion.config.OrganizationLogo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Envoi des mails par Microsoft Graph ({@code POST /users/{expéditeur}/sendMail}) avec le jeton d'application
 * ({@link GraphAppTokenProvider} : flux client_credentials, permission d'application Mail.Send, même certificat que la
 * connexion Microsoft 365). Une configuration incomplète (tests, poste de développement) n'empêche pas le démarrage de
 * l'application : l'envoi échoue alors avec un message.
 * <p>
 * Environnement de développement : {@link MailEnvironmentGuard} remplace les destinataires ou annule l'envoi.
 * <p>
 * Expéditeur : boîte {@code asso.mail.sender} ({@code ORG_MAIL_SENDER}, obligatoire, ex. contact@association.example). Dans les tests, ce composant est remplacé
 * par un faux {@link MailSender}.
 */
@Component
public class GraphMailSender implements MailSender {

    private static final String SEND_MAIL_URL = "https://graph.microsoft.com/v1.0/users/{sender}/sendMail";
    private static final Logger log = LoggerFactory.getLogger(GraphMailSender.class);

    private final GraphAppTokenProvider tokens;
    private final String sender;
    private final MailEnvironmentGuard guard;
    private final RestClient restClient = RestClient.create();
    /** Logo choisi par les administrateurs, joint aux mails dont l'en-tête le montre ; rend null pour le logo d'origine. */
    private final Supplier<byte[]> customLogo;

    @Autowired
    public GraphMailSender(GraphAppTokenProvider tokens, @Value("${asso.mail.sender:}") String sender,
                           MailEnvironmentGuard guard, Organization organization, OrganizationLogo logo) {
        this(tokens, sender, guard, () -> {
            try {
                return logo.png(organization.logoVersion());
            } catch (RuntimeException e) {
                // Le mail part quand même, sans le logo
                log.warn("Logo de l'association illisible, non joint au mail : {}", e.toString());
                return null;
            }
        });
    }

    /** Sans logo choisi : seules les images d'origine sont jointes. */
    public GraphMailSender(GraphAppTokenProvider tokens, String sender, MailEnvironmentGuard guard) {
        this(tokens, sender, guard, () -> null);
    }

    private GraphMailSender(GraphAppTokenProvider tokens, String sender, MailEnvironmentGuard guard, Supplier<byte[]> customLogo) {
        this.guard = guard;
        this.tokens = tokens;
        this.sender = sender;
        this.customLogo = customLogo;
    }

    /** Mail à une seule personne, non conservé dans les éléments envoyés de la boîte de l'association. */
    @Override
    public void send(String to, String subject, String html) {
        MailEnvironmentGuard.Routed routed = guard.route(List.of(to), subject, html);
        if (routed == null) {
            log.info("Environnement de développement : mail « {} » non envoyé (1 destinataire)", subject);
            return;
        }
        to = routed.recipients().get(0);
        subject = routed.subject();
        html = routed.html();
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("subject", subject);
        message.put("body", Map.of("contentType", "HTML", "content", html));
        message.put("toRecipients", List.of(Map.of("emailAddress", Map.of("address", to))));
        List<Map<String, Object>> files = graphAttachments(html, List.of(), customLogo);
        if (!files.isEmpty()) {
            message.put("attachments", files);
        }
        postSendMail(Map.of("message", message, "saveToSentItems", false));
        log.info("Mail « {} » envoyé à {} (expéditeur {})", subject, to, sender);
    }

    /**
     * Mail à plusieurs personnes en copie cachée ; destinataire visible : la boîte de l'association elle-même.
     * Conservé dans les éléments envoyés (trace des mails du bureau).
     */
    @Override
    public void sendToMany(List<String> bcc, String subject, String html, String replyTo, List<Attachment> attachments) {
        Map<String, Object> request = manyRequest(bcc, subject, html, replyTo, attachments);
        if (request == null) {
            log.info("Environnement de développement : mail « {} » non envoyé ({} destinataire(s))", subject, bcc.size());
            return;
        }
        postSendMail(request);
        log.info("Mail « {} » envoyé à {} destinataire(s) en copie cachée, {} pièce(s) jointe(s)", subject, bcc.size(),
                attachments.size());
    }

    /**
     * Requête Graph d'un mail à plusieurs personnes, ou {@code null} s'il ne doit pas partir. Détourné en dev, il
     * n'atteint que l'adresse du dev : ni la boîte de l'association, ni ses éléments envoyés.
     */
    Map<String, Object> manyRequest(List<String> bcc, String subject, String html, String replyTo,
                                    List<Attachment> attachments) {
        MailEnvironmentGuard.Routed routed = guard.route(bcc, subject, html);
        if (routed == null) {
            return null;
        }
        boolean redirected = guard.redirects();
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("subject", routed.subject());
        message.put("body", Map.of("contentType", "HTML", "content", routed.html()));
        if (redirected) {
            message.put("toRecipients", addresses(routed.recipients()));
        } else {
            message.put("toRecipients", addresses(List.of(sender)));
            message.put("bccRecipients", addresses(routed.recipients()));
        }
        if (replyTo != null && !replyTo.isBlank()) {
            message.put("replyTo", addresses(List.of(replyTo)));
        }
        List<Map<String, Object>> files = graphAttachments(routed.html(), attachments, customLogo);
        if (!files.isEmpty()) {
            message.put("attachments", files);
        }
        return Map.of("message", message, "saveToSentItems", !redirected);
    }

    private static List<Map<String, Object>> addresses(List<String> list) {
        return list.stream().map(a -> Map.<String, Object>of("emailAddress", Map.of("address", a))).toList();
    }

    /**
     * Pièces jointes au format Graph : les logos de l'en-tête ({@link MailLayout}) référencés par le mail, affichés
     * dans le texte ({@code isInline}), puis les fichiers joints.
     */
    static List<Map<String, Object>> graphAttachments(String html, List<Attachment> attachments) {
        return graphAttachments(html, attachments, () -> null);
    }

    /** @param customLogo logo choisi par les administrateurs (PNG), joint si l'en-tête du mail le montre */
    static List<Map<String, Object>> graphAttachments(String html, List<Attachment> attachments, Supplier<byte[]> customLogo) {
        List<Map<String, Object>> files = new ArrayList<>();
        for (MailLayout.InlineImage image : MailLayout.inlineImages(html, customLogo)) {
            Map<String, Object> file = new LinkedHashMap<>();
            file.put("@odata.type", "#microsoft.graph.fileAttachment");
            file.put("name", image.name());
            file.put("contentType", "image/png");
            file.put("contentId", image.contentId());
            file.put("isInline", true);
            file.put("contentBytes", Base64.getEncoder().encodeToString(image.content()));
            files.add(file);
        }
        for (Attachment a : attachments) {
            Map<String, Object> file = new LinkedHashMap<>();
            file.put("@odata.type", "#microsoft.graph.fileAttachment");
            file.put("name", a.name());
            file.put("contentType", a.contentType() == null ? "application/octet-stream" : a.contentType());
            file.put("contentBytes", Base64.getEncoder().encodeToString(a.content()));
            files.add(file);
        }
        return files;
    }

    /** Appel Graph {@code sendMail} ; une erreur HTTP lève une {@code RestClientException}. */
    private void postSendMail(Map<String, Object> body) {
        String token = accessToken();
        URI uri = UriComponentsBuilder.fromUriString(SEND_MAIL_URL).buildAndExpand(sender).encode().toUri();
        restClient.post()
                .uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toBodilessEntity();
    }

    /** Jeton d'application Graph ; sans inscription Entra ID ni certificat, l'erreur dit que l'envoi n'est pas configuré. */
    private String accessToken() {
        try {
            return tokens.accessToken();
        } catch (GraphAppTokenProvider.NotConfiguredException e) {
            throw new IllegalStateException("Envoi de mails non configuré (identifiant d'application ou certificat Entra ID manquant)");
        }
    }
}
