package asso.gestion.mail;

import asso.gestion.config.Organization;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.util.HtmlUtils;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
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
 * Le logo est celui de l'application ({@code static/logo.png}) ou celui choisi par les administrateurs. Le nom est
 * écrit en texte, sauf si l'installation apporte une bannière ({@code static/banniere.png}, facultative) : image du
 * nom, dessinée pour accompagner son logo, elle le remplace tant que les administrateurs n'ont pas choisi de logo et
 * que le nom reste celui de la configuration (aucun nom saisi, ou ce nom-là).
 */
public final class MailLayout {

    private static final Logger log = LoggerFactory.getLogger(MailLayout.class);

    /** Bannière de l'installation ({@code static/banniere.png}), si elle en apporte une. */
    static final String BANNER_CID = "org-banniere";
    static final String LOGO_CID = "org-logo";
    /** Logo choisi par les administrateurs (les octets sont fournis par {@code OrganizationLogo} à l'envoi). */
    static final String CUSTOM_LOGO_CID = "org-choix-logo";
    /**
     * Hauteur des images dans l'en-tête, en pixels ; leur largeur suit les proportions du fichier : le logo par défaut
     * (256 × 226) y fait 59 × 52. Un logo choisi par les administrateurs tient en entier dans 120 × 52.
     */
    private static final int LOGO_HEIGHT = 52;
    /** Largeur du logo dont le fichier est illisible : celle du logo par défaut. */
    private static final int DEFAULT_LOGO_WIDTH = 59;
    private static final int LOGO_MAX_WIDTH = 120;
    private static final int BANNER_HEIGHT = 44;

    /** Image jointe au mail et référencée par son identifiant ({@code cid:}). */
    record InlineImage(String contentId, String name, byte[] content) {}

    /**
     * Images de l'en-tête apportées par l'installation, et leur largeur dans l'en-tête.
     *
     * @param banner bannière, en PNG ; null : l'installation n'en apporte pas
     */
    record Images(byte[] logo, int logoWidth, byte[] banner, int bannerWidth) {

        /**
         * Les dimensions sont lues dans les fichiers. Une image illisible ne coupe jamais les e-mails : le logo garde
         * la largeur du logo par défaut, la bannière est tenue pour absente, et le journal le dit.
         */
        static Images of(byte[] logoPng, byte[] bannerPngOrNull) {
            int logoWidth = widthAtHeight(logoPng, LOGO_HEIGHT);
            if (logoWidth == 0) {
                log.warn("En-tête des e-mails : static/logo.png illisible (image PNG attendue), montré en {} × {} px",
                        DEFAULT_LOGO_WIDTH, LOGO_HEIGHT);
                logoWidth = DEFAULT_LOGO_WIDTH;
            }
            int bannerWidth = bannerPngOrNull == null ? 0 : widthAtHeight(bannerPngOrNull, BANNER_HEIGHT);
            if (bannerPngOrNull != null && bannerWidth == 0) {
                log.warn("En-tête des e-mails : static/banniere.png illisible (image PNG attendue), le nom reste écrit en texte");
            }
            return new Images(logoPng, logoWidth, bannerWidth == 0 ? null : bannerPngOrNull, bannerWidth);
        }

        /** Largeur de l'image ramenée à cette hauteur ; 0 : image illisible. */
        private static int widthAtHeight(byte[] png, int height) {
            try {
                BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
                return image == null ? 0 : (int) Math.max(1, Math.round(image.getWidth() * (double) height / image.getHeight()));
            } catch (IOException | RuntimeException e) {
                return 0;
            }
        }
    }

    private static volatile Images images;

    private MailLayout() {}

    /**
     * En-tête à placer en haut du cadre blanc du mail (mise en page par tableau, fiable dans les messageries) : le nom
     * de l'association — en texte, ou porté par la bannière de l'installation, dont il est le texte de remplacement —
     * et le logo, dont le texte de remplacement porte le sigle.
     */
    public static String header(Organization organization) {
        return header(organization, images());
    }

    /** @param images images de l'installation (celles du chemin des classes, ou celles d'un test) */
    static String header(Organization organization, Images images) {
        String name = HtmlUtils.htmlEscape(organization.name(), "UTF-8");
        String logoAlt = "alt=\"Logo " + HtmlUtils.htmlEscape(organization.shortName(), "UTF-8") + "\"";
        Organization.Custom custom = organization.custom();
        // La bannière porte le nom de la configuration : elle vaut tant que le nom en vigueur est celui-là
        boolean configuredName = custom.name().isEmpty() || custom.name().equals(organization.configured().name());
        String left;
        if (images.banner() != null && custom.logoVersion() == 0 && configuredName) {
            left = "<img src=\"cid:" + BANNER_CID + "\" alt=\"" + name + "\" width=\"" + images.bannerWidth() + "\" height=\""
                    + BANNER_HEIGHT + "\" style=\"display:block;border:0\">";
        } else {
            left = "<span style=\"font-size:18px;line-height:1.3;font-weight:bold;color:#1e293b\">" + name + "</span>";
        }
        String logo;
        if (custom.logoVersion() == 0 || custom.logoWidth() <= 0 || custom.logoHeight() <= 0) {
            logo = "<img src=\"cid:" + LOGO_CID + "\" " + logoAlt + " width=\"" + images.logoWidth() + "\" height=\"" + LOGO_HEIGHT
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

    /**
     * Images de l'en-tête référencées par ce mail : la bannière et le logo de l'installation, ou le logo choisi par les
     * administrateurs.
     *
     * @param customLogo logo choisi, en PNG ; rend null s'il a été retiré depuis l'écriture du mail (il n'est pas joint)
     */
    static List<InlineImage> inlineImages(String html, Supplier<byte[]> customLogo) {
        return inlineImages(html, customLogo, images());
    }

    /** @param images images de l'installation (celles du chemin des classes, ou celles d'un test) */
    static List<InlineImage> inlineImages(String html, Supplier<byte[]> customLogo, Images images) {
        List<InlineImage> used = new ArrayList<>();
        if (html != null) {
            if (images.banner() != null && html.contains("cid:" + BANNER_CID)) {
                used.add(new InlineImage(BANNER_CID, "banniere.png", images.banner()));
            }
            if (html.contains("cid:" + LOGO_CID)) {
                used.add(new InlineImage(LOGO_CID, "logo.png", images.logo()));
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

    /** Images du chemin des classes, lues une fois : {@code static/logo.png} et, s'il existe, {@code static/banniere.png}. */
    private static Images images() {
        Images loaded = images;
        if (loaded == null) {
            ClassPathResource banner = new ClassPathResource("static/banniere.png");
            loaded = Images.of(read(new ClassPathResource("static/logo.png")), banner.exists() ? read(banner) : null);
            images = loaded;
        }
        return loaded;
    }

    private static byte[] read(ClassPathResource image) {
        try (InputStream in = image.getInputStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("Image du mail introuvable : " + image.getPath(), e);
        }
    }
}
