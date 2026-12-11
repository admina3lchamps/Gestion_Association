package asso.gestion.mail;

import asso.gestion.config.Organization;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import asso.gestion.sharepoint.SharePointService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.util.HtmlUtils;
import asso.gestion.note.NoteHtmlSanitizer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Mail du bureau à tous les membres (Messages › Envoyer un e-mail) : objet, texte, pièces jointes (fichiers de
 * l'appareil) et liens vers des documents de la bibliothèque SharePoint. Un seul envoi depuis la boîte de l'association, destinataires en copie
 * cachée ; les réponses vont à la personne du bureau qui a envoyé le mail.
 * <p>
 * Destinataires : comptes de l'application ayant une adresse personnelle, sauf les comptes retirés et ceux indiqués
 * « pas membre de l'association ». Taille totale des pièces jointes limitée à {@link #MAX_ATTACHMENTS_BYTES} (limite de
 * Microsoft Graph pour un envoi direct) ; un document SharePoint n'est jamais joint, le mail porte un lien vers lui.
 */
@Service
public class BureauMailService {

    /** Taille totale maximale des pièces jointes : 3 Mo (limite de Graph pour un envoi en une seule requête). */
    public static final long MAX_ATTACHMENTS_BYTES = 3L * 1024 * 1024;
    /** Nombre maximal de pièces jointes (fichiers de l'appareil + fichiers SharePoint). */
    static final int MAX_ATTACHMENTS = 10;
    /** Longueurs maximales de l'objet et du texte (en caractères). */
    static final int MAX_SUBJECT = 200;
    static final int MAX_BODY = 60_000;
    private static final Logger log = LoggerFactory.getLogger(BureauMailService.class);

    /** @param withoutEmail noms des membres sans adresse personnelle (ils ne recevront pas le mail) */
    public record Recipients(int count, List<String> withoutEmail) {}

    /** @param linkedFiles documents SharePoint, ajoutés au mail sous forme de liens */
    public record SendResult(int sent, int attachments, List<String> linkedFiles) {}

    private final JdbcTemplate jdbc;
    private final MailSender mailSender;
    private final CurrentUserService currentUser;
    private final SharePointService sharePoint;
    private final String appUrl;
    private final Organization organization;

    /** Textes de l'e-mail au nom de l'association par défaut. */
    public BureauMailService(JdbcTemplate jdbc, MailSender mailSender, CurrentUserService currentUser,
                             SharePointService sharePoint, String appUrl) {
        this(jdbc, mailSender, currentUser, sharePoint, appUrl, Organization.defaults());
    }

    @Autowired
    public BureauMailService(JdbcTemplate jdbc, MailSender mailSender, CurrentUserService currentUser,
                             SharePointService sharePoint, @Value("${asso.mail.app-url:}") String appUrl,
                             Organization organization) {
        this.organization = organization;
        this.jdbc = jdbc;
        this.mailSender = mailSender;
        this.currentUser = currentUser;
        this.sharePoint = sharePoint;
        this.appUrl = appUrl == null ? "" : appUrl.strip();
    }

    /**
     * Fin de requête commune : comptes visibles, sauf ceux indiqués « pas membre de l'association »
     * (lien vers aucun membre — ni personne ni nom enregistré — dans Administration › Comptes).
     */
    private static final String MEMBERS = "FROM app_users u WHERE u.hidden = FALSE AND NOT EXISTS (SELECT 1 FROM user_member_links l "
            + "WHERE LOWER(l.username) = LOWER(u.username) AND l.member_name IS NULL AND l.person_id IS NULL)";

    /** Nombre de destinataires et comptes sans adresse personnelle (qui ne recevront pas le mail). */
    public Recipients recipients() {
        List<String> emails = emails();
        List<String> without = jdbc.queryForList("SELECT COALESCE(u.custom_name, u.display_name, u.username) " + MEMBERS
                + " AND (u.external_email IS NULL OR u.external_email = '') ORDER BY 1", String.class);
        return new Recipients(emails.size(), without);
    }

    private List<String> emails() {
        return jdbc.queryForList("SELECT DISTINCT LOWER(u.external_email) " + MEMBERS
                + " AND u.external_email IS NOT NULL AND u.external_email <> ''", String.class);
    }

    /**
     * Envoie le mail à tous les membres ayant une adresse personnelle (bureau uniquement, SecurityConfig).
     *
     * @param files         fichiers de l'appareil
     * @param sharePointIds identifiants de fichiers de la bibliothèque SharePoint (ajoutés au mail sous forme de liens)
     */
    public SendResult send(String subject, String body, List<MultipartFile> files, List<String> sharePointIds) {
        return send(subject, body, false, files, sharePointIds);
    }

    /**
     * @param richText le message est du texte mis en forme (HTML de l'éditeur) : nettoyé comme une page de Notes, sans
     *                 image ; sinon texte brut
     */
    public SendResult send(String subject, String body, boolean richText, List<MultipartFile> files, List<String> sharePointIds) {
        String s = subject == null ? "" : subject.strip();
        String raw = body == null ? "" : body.strip();
        checkSubjectAndBody(s, raw);
        // Texte mis en forme : balises et styles sûrs uniquement, jamais d'image incluse (bloquée par les messageries)
        String b = richText ? NoteHtmlSanitizer.sanitize(raw).replaceAll("(?i)<img[^>]*>", "").strip() : raw;
        if (richText && b.replaceAll("<[^>]*>", "").replace("&nbsp;", " ").isBlank()) {
            throw new IllegalArgumentException("L'objet et le message sont obligatoires");
        }
        List<MultipartFile> deviceFiles = files == null ? List.of() : files.stream().filter(f -> f != null && !f.isEmpty()).toList();
        List<String> spIds = sharePointIds == null ? List.of() : sharePointIds.stream().filter(id -> id != null && !id.isBlank()).distinct().toList();
        if (deviceFiles.size() + spIds.size() > MAX_ATTACHMENTS) {
            throw new IllegalArgumentException("Pas plus de " + MAX_ATTACHMENTS + " pièces jointes");
        }
        List<String> to = emails();
        if (to.isEmpty()) {
            throw new IllegalArgumentException("Aucun membre n'a d'adresse e-mail personnelle enregistrée");
        }

        List<MailSender.Attachment> attachments = new ArrayList<>();
        addDeviceFiles(deviceFiles, attachments);
        List<String[]> links = new ArrayList<>();
        addSharePointFiles(spIds, links);

        CurrentUser user = currentUser.current();
        String senderName = senderName(user);
        // Réponses : adresse personnelle de la personne qui envoie ; sans adresse personnelle, pas d'adresse de réponse,
        // donc la boîte d'envoi de l'association (ORG_MAIL_SENDER)
        String replyTo = jdbc.queryForList("SELECT external_email FROM app_users WHERE LOWER(username) = LOWER(?) "
                        + "AND external_email IS NOT NULL AND external_email <> ''", String.class, user.username())
                .stream().findFirst().map(String::strip).orElse(null);
        mailSender.sendToMany(to, s, html(s, richText ? b : esc(b).replace("\n", "<br>"), senderName, links, replyTo != null), replyTo, attachments);
        log.info("Mail du bureau « {} » envoyé par {} à {} membre(s)", s, user.username(), to.size());
        return new SendResult(to.size(), attachments.size(), links.stream().map(l -> l[0]).toList());
    }

    private static void checkSubjectAndBody(String subject, String body) {
        if (subject.isEmpty() || body.isEmpty()) {
            throw new IllegalArgumentException("L'objet et le message sont obligatoires");
        }
        if (subject.length() > MAX_SUBJECT || body.length() > MAX_BODY) {
            throw new IllegalArgumentException("Objet (" + MAX_SUBJECT + " caractères) ou message (" + MAX_BODY
                    + " caractères) trop long");
        }
    }

    /** Ajoute les fichiers de l'appareil aux pièces jointes ; renvoie leur taille totale (refus au-delà de la limite). */
    private static long addDeviceFiles(List<MultipartFile> deviceFiles, List<MailSender.Attachment> attachments) {
        long total = 0;
        for (MultipartFile f : deviceFiles) {
            total += f.getSize();
            if (total > MAX_ATTACHMENTS_BYTES) {
                throw new IllegalArgumentException("Pièces jointes trop volumineuses (3 Mo au total) : déposez les gros fichiers "
                        + "dans SharePoint puis joignez-les depuis SharePoint (un lien sera ajouté au mail)");
            }
            try {
                attachments.add(new MailSender.Attachment(fileName(f.getOriginalFilename()), f.getContentType(), f.getBytes()));
            } catch (IOException e) {
                throw new IllegalArgumentException("Lecture de « " + f.getOriginalFilename() + " » impossible");
            }
        }
        return total;
    }

    /**
     * Ajoute les documents SharePoint : toujours sous forme de lien {nom, adresse} ajouté au corps du mail,
     * jamais en pièce jointe.
     */
    private void addSharePointFiles(List<String> spIds, List<String[]> links) {
        for (String id : spIds) {
            SharePointService.FileLink file = sharePoint.fileLink(id);
            links.add(new String[]{file.name(), file.webUrl()});
        }
    }

    /** Nom de la personne du bureau qui envoie (nom choisi par un administrateur, sinon nom Microsoft 365). */
    private String senderName(CurrentUser user) {
        return jdbc.queryForList("SELECT COALESCE(custom_name, display_name) FROM app_users WHERE LOWER(username) = ?",
                String.class, user.username().toLowerCase(Locale.ROOT)).stream().filter(n -> n != null && !n.isBlank())
                .findFirst().orElse(user.displayName());
    }

    /** Nom de fichier sans caractères interdits par les messageries / systèmes de fichiers. */
    private static String fileName(String name) {
        String n = name == null ? "" : name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").strip();
        return n.isEmpty() ? "piece-jointe" : n;
    }

    /**
     * @param bodyHtml       message déjà en HTML sûr (texte échappé, ou texte mis en forme nettoyé)
     * @param repliesToSender les réponses vont à la personne qui envoie ; sinon à la boîte d'envoi de l'association
     */
    private String html(String subject, String bodyHtml, String senderName, List<String[]> links, boolean repliesToSender) {
        StringBuilder sb = new StringBuilder("<!doctype html><html lang=\"fr\"><head><meta charset=\"utf-8\"></head>"
                + "<body style=\"margin:0;padding:16px;background:#f1f5f9;font-family:Arial,Helvetica,sans-serif;font-size:14px;color:#0f172a\">"
                + "<div style=\"max-width:680px;margin:0 auto;background:#ffffff;border:1px solid #e2e8f0;border-radius:8px;padding:20px 24px\">");
        sb.append(MailLayout.header(organization));
        sb.append("<h1 style=\"font-size:20px;color:#1e3a8a;margin:0 0 12px\">").append(esc(subject)).append("</h1>");
        sb.append("<div style=\"line-height:1.5\">").append(bodyHtml).append("</div>");
        if (!links.isEmpty()) {
            sb.append("<h2 style=\"font-size:16px;color:#1e3a8a;margin:20px 0 8px\">Documents (SharePoint)</h2><ul>");
            for (String[] l : links) {
                sb.append("<li><a href=\"").append(esc(l[1])).append("\" style=\"color:#1d4ed8\">").append(esc(l[0])).append("</a></li>");
            }
            sb.append("</ul>");
        }
        sb.append("<p style=\"color:#64748b;font-size:12px;margin-top:24px\">Message de ").append(esc(senderName))
                .append(" pour le bureau de l'association ").append(esc(organization.name()))
                .append(", envoyé à tous les membres. Répondre à ce mail écrit à ")
                .append(repliesToSender ? esc(senderName) : "la boîte de l'association (" + esc(organization.mailSender()) + ")")
                .append(".");
        if (!appUrl.isEmpty()) {
            sb.append(" <a href=\"").append(esc(appUrl)).append("\" style=\"color:#64748b\">Ouvrir l'application ").append(esc(organization.shortName())).append("</a>");
        }
        sb.append("</p></div></body></html>");
        return sb.toString();
    }

    private static String esc(String value) {
        return value == null ? "" : HtmlUtils.htmlEscape(value, "UTF-8");
    }
}
