package asso.gestion.config;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Logo de l'association choisi par les administrateurs, et les images que l'application en tire : logo du menu et des
 * e-mails, icône de l'onglet, icônes carrées de l'application installée.
 * <p>
 * L'image reçue n'est jamais gardée ni resservie telle quelle : reconnue par sa signature (PNG ou JPEG seulement),
 * décodée, réduite puis ré-encodée en PNG ({@link #normalize}). Les carrés sont produits à la demande à partir de ce
 * PNG, sans le déformer (logo entier, centré), et gardés en mémoire tant que le logo ne change pas.
 * <p>
 * Sans logo choisi, rien n'est produit : les fichiers d'origine de l'application sont servis ({@link OrganizationPages}).
 */
@Component
public class OrganizationLogo {

    /** Taille maximale du fichier reçu. */
    public static final int MAX_BYTES = 1024 * 1024;
    /** Côtés acceptés pour l'image reçue, en pixels. */
    static final int MIN_SOURCE_SIDE = 16;
    static final int MAX_SOURCE_SIDE = 8192;
    /**
     * Nombre de pixels accepté pour l'image reçue (4096 × 4096, ou 8192 × 2048). Il borne la mémoire du décodage : un
     * JPEG progressif garde tous ses coefficients en mémoire, hors du tas (2 octets par pixel et par composante),
     * quelle que soit la réduction demandée — plus de 200 Mo pour un fichier de 400 Ko en 8192 × 8192.
     */
    static final long MAX_SOURCE_PIXELS = 4096L * 4096;
    /** Plus grand côté du logo gardé (celui de la plus grande icône de l'application installée). */
    static final int MAX_SIDE = 512;
    /** Rapport maximal entre le grand et le petit côté : au-delà, le logo serait illisible dans une icône carrée. */
    static final int MAX_RATIO = 8;

    private static final int[] PNG_MAGIC = {0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};

    /** Image PNG produite par le serveur et ses dimensions. */
    public record Image(byte[] png, int width, int height) {}

    /** Carré tiré du logo : côté, part du côté laissée au logo, zone de sécurité et fond blanc imposé. */
    private record Square(int size, double room, boolean maskable, boolean white) {}

    /** Fichiers d'origine remplacés quand un logo est choisi (nom du fichier, sans dossier). */
    private static final Map<String, Square> SQUARES = Map.of(
            "favicon.png", new Square(64, 1, false, false),
            "icon-192.png", new Square(192, 0.88, false, true),
            "icon-512.png", new Square(512, 0.88, false, true),
            // Icône « maskable » : Android la rogne (rond, carré arrondi) ; seul le disque central de 80 % est toujours visible
            "icon-maskable-192.png", new Square(192, 0.76, true, true),
            "icon-maskable-512.png", new Square(512, 0.76, true, true),
            "apple-touch-icon.png", new Square(180, 0.84, false, true));
    static final String LOGO_FILE = "logo.png";

    /** Logo en vigueur et les carrés déjà produits (par nom de fichier) ; remplacé dès que le numéro du logo change. */
    private record Cache(long version, byte[] logo, Map<String, byte[]> squares) {}

    private final OrganizationStore store;
    private volatile Cache cache;

    @Autowired
    public OrganizationLogo(OrganizationStore store) {
        this.store = store;
    }

    /**
     * Image qui remplace ce fichier d'origine ({@code logo.png}, {@code favicon.png}, icônes) pour le logo de ce
     * numéro ; null : fichier sans rapport avec le logo, ou logo retiré entre-temps (le fichier d'origine est servi).
     */
    public byte[] file(String fileName, long version) {
        if (version == 0 || fileName == null || !(fileName.equals(LOGO_FILE) || SQUARES.containsKey(fileName))) {
            return null;
        }
        Cache current = cache;
        if (current == null || current.version() != version) {
            current = reload(version);
            if (current == null) {
                return null;
            }
        }
        byte[] logo = current.logo();
        return fileName.equals(LOGO_FILE) ? logo : current.squares().computeIfAbsent(fileName, name -> square(logo, SQUARES.get(name)));
    }

    /** Oublie les images gardées en mémoire (logo remplacé par l'import d'une sauvegarde, sous un numéro déjà vu). */
    public synchronized void forget() {
        cache = null;
    }

    private synchronized Cache reload(long version) {
        Cache current = cache;
        if (current == null || current.version() != version) {
            OrganizationStore.Logo logo = store.logo();
            current = logo == null ? null : new Cache(logo.version(), logo.png(), new ConcurrentHashMap<>());
            cache = current;
        }
        return current;
    }

    /** Logo choisi (PNG), pour les e-mails ; null : logo d'origine. */
    public byte[] png(long version) {
        return file(LOGO_FILE, version);
    }

    /**
     * Image reçue (fichier envoyé par un administrateur) → logo PNG gardé par l'application.
     *
     * @throws IllegalArgumentException message affichable : fichier trop lourd, ni PNG ni JPEG, illisible, trop petit ou trop grand
     */
    public static Image normalize(byte[] data) {
        if (data == null || data.length == 0) {
            throw new IllegalArgumentException("Logo : aucune image reçue");
        }
        if (data.length > MAX_BYTES) {
            throw new IllegalArgumentException("Logo : image de 1 Mo au plus");
        }
        String format = format(data);
        if (format == null) {
            throw new IllegalArgumentException("Logo : image PNG ou JPEG attendue");
        }
        BufferedImage source = decode(data, format);
        double scale = Math.min(1.0, MAX_SIDE / (double) Math.max(source.getWidth(), source.getHeight()));
        int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(source.getHeight() * scale));
        BufferedImage logo = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        draw(logo, source, 0, 0, width, height);
        return new Image(encode(logo), width, height);
    }

    /** Logo relu d'une sauvegarde (base64) : validé et ré-encodé comme une image reçue. */
    public static Image normalizeBase64(String content) {
        try {
            return normalize(Base64.getDecoder().decode(content == null ? "" : content.strip()));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(e.getMessage() != null && e.getMessage().startsWith("Logo") ? e.getMessage()
                    : "Logo : image illisible", e);
        }
    }

    /** « png » ou « jpeg » d'après la signature du contenu (jamais le nom ni le type annoncé) ; null : autre chose. */
    private static String format(byte[] data) {
        if (data.length >= 3 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8 && (data[2] & 0xFF) == 0xFF) {
            return "jpeg";
        }
        if (data.length < PNG_MAGIC.length) {
            return null;
        }
        for (int i = 0; i < PNG_MAGIC.length; i++) {
            if ((data[i] & 0xFF) != PNG_MAGIC[i]) {
                return null;
            }
        }
        return "png";
    }

    /**
     * Décode l'image avec le seul décodeur de son format ; les dimensions sont lues avant le décodage (côtés et nombre
     * de pixels bornés : {@link #MAX_SOURCE_PIXELS}), et une grande image est décodée un pixel sur n.
     */
    private static BufferedImage decode(byte[] data, String format) {
        Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName(format);
        if (!readers.hasNext()) {
            throw new IllegalArgumentException("Logo : format " + format.toUpperCase() + " non pris en charge par le serveur");
        }
        ImageReader reader = readers.next();
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            reader.setInput(in, true, true);
            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            if (Math.min(width, height) < MIN_SOURCE_SIDE || Math.max(width, height) > MAX_SOURCE_SIDE) {
                throw new IllegalArgumentException("Logo : image de " + MIN_SOURCE_SIDE + " à " + MAX_SOURCE_SIDE
                        + " pixels de côté attendue (reçue : " + width + " × " + height + ")");
            }
            if ((long) width * height > MAX_SOURCE_PIXELS) {
                throw new IllegalArgumentException("Logo : image trop grande (" + width + " × " + height + " pixels) : "
                        + MAX_SOURCE_PIXELS / 1_000_000 + " millions de pixels au plus (par exemple 4000 × 4000)");
            }
            if (Math.max(width, height) > MAX_RATIO * Math.min(width, height)) {
                throw new IllegalArgumentException("Logo : image trop allongée (" + MAX_RATIO + " fois plus large que haute au plus, "
                        + "ou l'inverse)");
            }
            ImageReadParam param = reader.getDefaultReadParam();
            int step = Math.max(1, Math.max(width, height) / (2 * MAX_SIDE));
            param.setSourceSubsampling(step, step, 0, 0);
            BufferedImage image = reader.read(0, param);
            if (image == null) {
                throw new IllegalArgumentException("Logo : image illisible");
            }
            return image;
        } catch (IOException | RuntimeException e) {
            if (e instanceof IllegalArgumentException known && known.getMessage() != null && known.getMessage().startsWith("Logo")) {
                throw known;
            }
            throw new IllegalArgumentException("Logo : image illisible (fichier abîmé ou format particulier)", e);
        } finally {
            reader.dispose();
        }
    }

    static byte[] favicon(byte[] png) {
        return square(png, SQUARES.get("favicon.png"));
    }

    /** À la taille d'un onglet, retirer les marges transparentes et choisir le fond selon les pixels visibles. */
    private static BufferedImage fitFavicon(BufferedImage image, Graphics2D background, int size) {
        int left = image.getWidth(), top = image.getHeight(), right = -1, bottom = -1;
        long brightness = 0, weight = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int pixel = image.getRGB(x, y);
                int alpha = pixel >>> 24;
                if (alpha == 0) continue;
                left = Math.min(left, x);
                right = Math.max(right, x);
                top = Math.min(top, y);
                bottom = Math.max(bottom, y);
                brightness += alpha * (299 * ((pixel >> 16) & 255) + 587 * ((pixel >> 8) & 255) + 114 * (pixel & 255));
                weight += alpha;
            }
        }
        background.setColor(brightness > 128000 * weight ? Color.DARK_GRAY : Color.WHITE);
        background.fillRect(0, 0, size, size);
        return weight == 0 ? image : image.getSubimage(left, top, right - left + 1, bottom - top + 1);
    }

    /** Carré contenant le logo entier, centré, à ses proportions. */
    private static byte[] square(byte[] logoPng, Square square) {
        BufferedImage logo;
        try {
            logo = ImageIO.read(new ByteArrayInputStream(logoPng));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        int size = square.size();
        BufferedImage canvas = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas.createGraphics();
        if (square.white()) {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, size, size);
        } else {
            logo = fitFavicon(logo, g, size);
        }
        g.dispose();
        // Icône rognée par le système : la diagonale du logo tient dans le disque toujours visible ; sinon son plus grand côté
        double scale = square.maskable()
                ? square.room() * size / Math.hypot(logo.getWidth(), logo.getHeight())
                : square.room() * size / Math.max(logo.getWidth(), logo.getHeight());
        int width = Math.max(1, Math.min(size, (int) Math.round(logo.getWidth() * scale)));
        int height = Math.max(1, Math.min(size, (int) Math.round(logo.getHeight() * scale)));
        draw(canvas, logo, (size - width) / 2, (size - height) / 2, width, height);
        return encode(canvas);
    }

    /** Dessine l'image à cette place et à cette taille ; une forte réduction se fait par moitiés successives (netteté). */
    private static void draw(BufferedImage target, BufferedImage source, int x, int y, int width, int height) {
        BufferedImage current = source;
        while (current.getWidth() / 2 >= width && current.getHeight() / 2 >= height) {
            BufferedImage half = new BufferedImage(current.getWidth() / 2, current.getHeight() / 2, BufferedImage.TYPE_INT_ARGB);
            paint(half, current, 0, 0, half.getWidth(), half.getHeight(), true);
            current = half;
        }
        paint(target, current, x, y, width, height, false);
    }

    private static void paint(BufferedImage target, BufferedImage source, int x, int y, int width, int height, boolean replace) {
        Graphics2D g = target.createGraphics();
        try {
            if (replace) {
                g.setComposite(AlphaComposite.Src);
            }
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(source, x, y, width, height, null);
        } finally {
            g.dispose();
        }
    }

    private static byte[] encode(BufferedImage image) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            if (!ImageIO.write(image, "png", out)) {
                throw new IllegalStateException("Aucun encodeur PNG sur ce serveur");
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }
}
