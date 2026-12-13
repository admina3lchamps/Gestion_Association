package asso.gestion.attachment;

import asso.gestion.photo.ImageSignature;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Types acceptés pour une pièce jointe (justificatif de la comptabilité, fichier d'une tâche), reconnus par le
 * <em>contenu</em> seul — jamais par le nom ni par le type annoncés par le navigateur. Le type MIME renvoyé au
 * navigateur est toujours pris dans cette liste fermée.
 *
 * <p>Documents Office et OpenDocument : archives ZIP dont seul le répertoire central est lu (aucune décompression :
 * une archive piégée ne coûte rien). Un document Office doit porter {@code [Content_Types].xml} et la partie
 * principale de son type ({@code word/document.xml}, {@code xl/workbook.xml}, {@code ppt/presentation.xml}) ; un
 * document OpenDocument commence par le fichier {@code mimetype}, non compressé, qui annonce son type. Les documents
 * avec macros sont refusés. Texte : UTF-8 valide, sans octet nul ni caractère de contrôle, et qui ne commence pas
 * par une balise (HTML, SVG, XML).
 */
public enum AttachmentType {

    JPEG("image/jpeg", ".jpg"),
    PNG("image/png", ".png"),
    WEBP("image/webp", ".webp"),
    PDF("application/pdf", ".pdf"),
    DOCX("application/vnd.openxmlformats-officedocument.wordprocessingml.document", ".docx"),
    XLSX("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", ".xlsx"),
    PPTX("application/vnd.openxmlformats-officedocument.presentationml.presentation", ".pptx"),
    ODT("application/vnd.oasis.opendocument.text", ".odt"),
    ODS("application/vnd.oasis.opendocument.spreadsheet", ".ods"),
    TXT("text/plain", ".txt");

    /** Liste dite à la personne dont le fichier est refusé. */
    public static final String ACCEPTED = "les photos (JPEG, PNG, WebP), les PDF, les documents Word, Excel et PowerPoint "
            + "(.docx, .xlsx, .pptx), OpenDocument (.odt, .ods) et le texte (.txt)";
    static final String REFUSED = "Type de fichier non accepté. Sont acceptés : " + ACCEPTED;

    private static final byte[] PDF_MAGIC = "%PDF-".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ZIP_MAGIC = {'P', 'K', 3, 4};
    private static final byte[] OLE2_MAGIC = {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1};
    private static final int ZIP_END = 0x06054b50;
    private static final int ZIP_CENTRAL = 0x02014b50;
    /** Au-delà, l'archive n'est pas un document ordinaire : refusée sans être parcourue. */
    private static final int MAX_ZIP_ENTRIES = 5000;

    private final String contentType;
    private final String extension;

    AttachmentType(String contentType, String extension) {
        this.contentType = contentType;
        this.extension = extension;
    }

    public String contentType() {
        return contentType;
    }

    /** Extension du fichier rangé, point compris. */
    public String extension() {
        return extension;
    }

    /** Photo : l'écran l'affiche lui-même ; tout autre fichier s'enregistre sur l'appareil. */
    public boolean image() {
        return contentType.startsWith("image/");
    }

    /** Type enregistré dans un index (qui peut venir d'une sauvegarde importée) : seulement s'il est de la liste. */
    public static Optional<AttachmentType> ofContentType(String contentType) {
        return Arrays.stream(values()).filter(t -> t.contentType.equals(contentType)).findFirst();
    }

    /** Type lu dans le contenu ; {@link IllegalArgumentException} (message en français) si le fichier n'est pas accepté. */
    static AttachmentType detect(byte[] content) {
        if (startsWith(content, PDF_MAGIC)) {
            return PDF;
        }
        Optional<String> image = ImageSignature.detect(Arrays.copyOf(content, Math.min(content.length, 16)));
        if (image.isPresent()) {
            return ofContentType(image.get()).orElseThrow(() -> new IllegalArgumentException(REFUSED));
        }
        if (startsWith(content, ZIP_MAGIC)) {
            return document(content);
        }
        if (startsWith(content, OLE2_MAGIC)) {
            throw new IllegalArgumentException("Ancien format de Word, Excel ou PowerPoint (.doc, .xls, .ppt) : enregistrez le document "
                    + "au format .docx, .xlsx ou .pptx, ou en PDF");
        }
        if (plainText(content)) {
            return TXT;
        }
        throw new IllegalArgumentException(REFUSED);
    }

    /** Document Office ou OpenDocument, d'après les noms du répertoire central de l'archive. */
    private static AttachmentType document(byte[] zip) {
        List<String> names = zipNames(zip);
        if (names == null) {
            throw new IllegalArgumentException(REFUSED);
        }
        for (String name : names) {
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith("vbaproject.bin") || lower.startsWith("basic/") || lower.startsWith("scripts/")) {
                throw new IllegalArgumentException("Les documents avec macros ne sont pas acceptés : enregistrez-le sans macros "
                        + "(.docx, .xlsx, .pptx, .odt, .ods) ou en PDF");
            }
        }
        if (names.contains("[Content_Types].xml")) {
            if (names.contains("word/document.xml")) {
                return DOCX;
            }
            if (names.contains("xl/workbook.xml")) {
                return XLSX;
            }
            if (names.contains("ppt/presentation.xml")) {
                return PPTX;
            }
        }
        String mimetype = odfMimetype(zip);
        if (mimetype != null && names.contains("content.xml")) {
            if (mimetype.equals(ODT.contentType)) {
                return ODT;
            }
            if (mimetype.equals(ODS.contentType)) {
                return ODS;
            }
        }
        throw new IllegalArgumentException(REFUSED);
    }

    /** Noms des fichiers d'une archive, lus dans son répertoire central ; {@code null} si l'archive est mal formée. */
    private static List<String> zipNames(byte[] zip) {
        int end = -1;
        for (int i = zip.length - 22; i >= Math.max(0, zip.length - 22 - 0xFFFF); i--) {
            if (u32(zip, i) == ZIP_END) {
                end = i;
                break;
            }
        }
        if (end < 0) {
            return null;
        }
        int entries = u16(zip, end + 10);
        long size = u32(zip, end + 12) & 0xFFFFFFFFL;
        long offset = u32(zip, end + 16) & 0xFFFFFFFFL;
        if (entries == 0 || entries > MAX_ZIP_ENTRIES || offset + size > end) {
            return null;
        }
        List<String> names = new ArrayList<>(entries);
        int p = (int) offset;
        for (int i = 0; i < entries; i++) {
            if (p + 46 > end || u32(zip, p) != ZIP_CENTRAL) {
                return null;
            }
            int nameLength = u16(zip, p + 28);
            int next = p + 46 + nameLength + u16(zip, p + 30) + u16(zip, p + 32);
            if (next > end) {
                return null;
            }
            names.add(new String(zip, p + 46, nameLength, StandardCharsets.UTF_8));
            p = next;
        }
        return names;
    }

    /** Contenu du premier fichier de l'archive s'il s'appelle « mimetype » et n'est pas compressé (OpenDocument). */
    private static String odfMimetype(byte[] zip) {
        if (zip.length < 30 || u16(zip, 8) != 0) {
            return null;
        }
        int size = u32(zip, 18);
        int nameLength = u16(zip, 26);
        int start = 30 + nameLength + u16(zip, 28);
        if (nameLength != 8 || !"mimetype".equals(new String(zip, 30, 8, StandardCharsets.US_ASCII))
                || size <= 0 || size > 100 || start + size > zip.length) {
            return null;
        }
        return new String(zip, start, size, StandardCharsets.US_ASCII);
    }

    /** Texte UTF-8 (marque d'ordre des octets permise), sans caractère de contrôle, qui ne commence pas par une balise. */
    private static boolean plainText(byte[] content) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(content)).toString();
        } catch (CharacterCodingException e) {
            return false;
        }
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c < 0x20 && c != '\t' && c != '\n' && c != '\r' && c != '\f') || c == 0x7F) {
                return false;
            }
        }
        return !text.strip().startsWith("<");
    }

    private static boolean startsWith(byte[] content, byte[] magic) {
        return content.length >= magic.length && Arrays.equals(content, 0, magic.length, magic, 0, magic.length);
    }

    private static int u16(byte[] b, int i) {
        return i < 0 || i + 2 > b.length ? -1 : (b[i] & 0xFF) | (b[i + 1] & 0xFF) << 8;
    }

    private static int u32(byte[] b, int i) {
        return i < 0 || i + 4 > b.length ? -1
                : (b[i] & 0xFF) | (b[i + 1] & 0xFF) << 8 | (b[i + 2] & 0xFF) << 16 | (b[i + 3] & 0xFF) << 24;
    }
}
