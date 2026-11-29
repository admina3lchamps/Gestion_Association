package asso.gestion.photo;

import java.util.List;
import java.util.Optional;

/**
 * Type d'une image ou d'une vidéo reconnu par la signature de son contenu : le nom et le type annoncés par le navigateur
 * sont ignorés.
 */
public final class ImageSignature {

    static final String JPEG = "image/jpeg";
    static final String PNG = "image/png";
    static final String WEBP = "image/webp";
    static final String MP4 = "video/mp4";
    static final String QUICKTIME = "video/quicktime";
    static final String WEBM = "video/webm";
    /** Marques « ftyp » qui ne sont pas des vidéos : images HEIC / AVIF, audio, livres audio. */
    private static final List<String> NOT_VIDEO = List.of("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1", "avif",
            "avis", "crx ", "M4A ", "M4B ", "M4P ", "f4a ", "f4b ");
    /** Nombre d'octets à lire en tête de fichier. */
    static final int HEAD_LENGTH = 12;

    private static final int[] PNG_MAGIC = {0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};

    private ImageSignature() {
    }

    /** @return {@code image/jpeg}, {@code image/png} ou {@code image/webp} ; vide pour tout autre contenu */
    public static Optional<String> detect(byte[] head) {
        if (head == null) {
            return Optional.empty();
        }
        if (head.length >= 3 && u(head[0]) == 0xFF && u(head[1]) == 0xD8 && u(head[2]) == 0xFF) {
            return Optional.of(JPEG);
        }
        if (head.length >= PNG_MAGIC.length && startsWith(head, 0, PNG_MAGIC)) {
            return Optional.of(PNG);
        }
        if (head.length >= 12 && startsWith(head, 0, new int[]{'R', 'I', 'F', 'F'}) && startsWith(head, 8, new int[]{'W', 'E', 'B', 'P'})) {
            return Optional.of(WEBP);
        }
        return Optional.empty();
    }

    /** @return {@code video/mp4}, {@code video/quicktime} ou {@code video/webm} ; vide pour tout autre contenu */
    static Optional<String> detectVideo(byte[] head) {
        if (head == null) {
            return Optional.empty();
        }
        if (head.length >= 12 && startsWith(head, 4, new int[]{'f', 't', 'y', 'p'})) {
            String brand = new String(head, 8, 4, java.nio.charset.StandardCharsets.ISO_8859_1);
            if (NOT_VIDEO.contains(brand)) {
                return Optional.empty();
            }
            return Optional.of(brand.equals("qt  ") ? QUICKTIME : MP4);
        }
        if (head.length >= 4 && startsWith(head, 0, new int[]{0x1A, 0x45, 0xDF, 0xA3})) {
            return Optional.of(WEBM);
        }
        return Optional.empty();
    }

    static boolean isVideo(String type) {
        return type != null && type.startsWith("video/");
    }

    /** Type d'après l'extension, pour un fichier trouvé dans SharePoint dont le contenu n'a pas été lu. */
    static Optional<String> fromName(String name) {
        String lower = name == null ? "" : name.toLowerCase(java.util.Locale.ROOT);
        return List.of(JPEG, PNG, WEBP, MP4, QUICKTIME, WEBM).stream().filter(type -> extensions(type).stream().anyMatch(lower::endsWith)).findFirst();
    }

    /** Extensions admises pour ce type, la première étant celle ajoutée à un nom qui n'en a pas. */
    static List<String> extensions(String type) {
        return switch (type) {
            case JPEG -> List.of(".jpg", ".jpeg");
            case PNG -> List.of(".png");
            case MP4 -> List.of(".mp4", ".m4v");
            case QUICKTIME -> List.of(".mov");
            case WEBM -> List.of(".webm");
            default -> List.of(".webp");
        };
    }

    private static boolean startsWith(byte[] head, int offset, int[] magic) {
        for (int i = 0; i < magic.length; i++) {
            if (u(head[offset + i]) != magic[i]) {
                return false;
            }
        }
        return true;
    }

    private static int u(byte b) {
        return b & 0xFF;
    }
}
