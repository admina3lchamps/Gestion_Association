package asso.gestion.mail;

import asso.gestion.config.Organization;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.util.HtmlUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * En-tête commun à tous les mails envoyés par l'application : à gauche le nom de l'association, à droite le logo.
 * Les images sont jointes au mail (« inline », référencées par {@code cid:}) : elles s'affichent même quand la
 * messagerie bloque les images distantes. {@link GraphMailSender} les joint à tout mail qui contient l'en-tête.
 * <p>
 * Le nom est toujours écrit en texte ; le logo est celui de l'application ({@code static/logo.png}) ou celui choisi par
 * les administrateurs.
 */
public final class MailLayout {

    static final String LOGO_CID = "org-logo";
    /** Logo choisi par les administrateurs (les octets sont fournis par {@code OrganizationLogo} à l'envoi). */
    static final String CUSTOM_LOGO_CID = "org-choix-logo";
    /** Place du logo dans l'en-tête, en pixels : le logo par défaut (256 × 226) y fait 59 × 52 ; un logo choisi y tient en entier. */
    private static final int LOGO_HEIGHT = 52;
    private static final int DEFAULT_LOGO_WIDTH = 59;
    private static final int LOGO_MAX_WIDTH = 120;

    /** Image jointe au mail et référencée par son identifiant ({@code cid:}). */
    record InlineImage(String contentId, String name, byte[] content) {}

    private static volatile List<InlineImage> images;

    private MailLayout() {}

    /**
     * En-tête à placer en haut du cadre blanc du mail (mise en page par tableau, fiable dans les messageries) : le nom
     * de l'association en texte, et le logo, dont le texte de remplacement porte le sigle.
     */
    public static String header(Organization organization) {
        String name = HtmlUtils.htmlEscape(organization.name(), "UTF-8");
        String logoAlt = "alt=\"Logo " + HtmlUtils.htmlEscape(organization.shortName(), "UTF-8") + "\"";
        String left = "<span style=\"font-size:18px;line-height:1.3;font-weight:bold;color:#1e293b\">" + name + "</span>";
        String logo;
        Organization.Custom custom = organization.custom();
        if (custom.logoVersion() == 0 || custom.logoWidth() <= 0 || custom.logoHeight() <= 0) {
            logo = "<img src=\"cid:" + LOGO_CID + "\" " + logoAlt + " width=\"" + DEFAULT_LOGO_WIDTH + "\" height=\"" + LOGO_HEIGHT
                    + "\" style=\"display:inline-block;border:0\">";
        } else {
            double scale = Math.min(LOGO_HEIGHT / (double) custom.logoHeight(), LOGO_MAX_WIDTH / (double) custom.logoWidth());
            logo = "<img src=\"cid:" + CUSTOM_LOGO_CID + "\" " + logoAlt + " width=\"" + Math.max(1, Math.round(custom.logoWidth() * scale))
                    + "\" height=\"" + Math.max(1, Math.round(custom.logoHeight() * scale)) + "\" style=\"display:inline-block;border:0\">";
        }
        return "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" "
                + "style=\"margin:0 0 16px;border-bottom:1px solid #e2e8f0\"><tr>"
                + "<td align=\"left\" valign=\"middle\" style=\"padding:0 0 12px\">" + left + "</td>"
                + "<td align=\"right\" valign=\"middle\" style=\"padding:0 0 12px\">" + logo + "</td>"
                + "</tr></table>";
    }

    /** Logo par défaut, s'il est référencé par ce mail (rien si le mail n'utilise pas l'en-tête). */
    static List<InlineImage> inlineImages(String html) {
        return inlineImages(html, () -> null);
    }

    /**
     * Images de l'en-tête référencées par ce mail : le logo par défaut ou celui choisi par les administrateurs.
     *
     * @param customLogo logo choisi, en PNG ; rend null s'il a été retiré depuis l'écriture du mail (il n'est pas joint)
     */
    static List<InlineImage> inlineImages(String html, Supplier<byte[]> customLogo) {
        List<InlineImage> used = new ArrayList<>();
        if (html != null) {
            for (InlineImage image : images()) {
                if (html.contains("cid:" + image.contentId())) {
                    used.add(image);
                }
            }
            if (html.contains("cid:" + CUSTOM_LOGO_CID)) {
                byte[] logo = customLogo.get();
                if (logo != null) {
                    used.add(new InlineImage(CUSTOM_LOGO_CID, "logo.png", logo));
                }
            }
        }
        return used;
    }

    private static List<InlineImage> images() {
        List<InlineImage> loaded = images;
        if (loaded == null) {
            loaded = List.of(new InlineImage(LOGO_CID, "logo.png", read("static/logo.png")));
            images = loaded;
        }
        return loaded;
    }

    private static byte[] read(String path) {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("Logo du mail introuvable : " + path, e);
        }
    }
}
