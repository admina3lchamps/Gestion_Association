package asso.gestion.attachment;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Fichiers d'essai, construits comme le feraient Word, Excel, LibreOffice ou un éditeur de texte. */
public final class SampleFiles {

    private static final long ENTRY_TIME = Instant.parse("2026-01-01T12:00:00Z").toEpochMilli();

    private SampleFiles() {
    }

    public static byte[] jpeg() {
        return head(2048, 0xFF, 0xD8, 0xFF, 0xE0);
    }

    public static byte[] png() {
        return head(300, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A);
    }

    public static byte[] webp() {
        return head(300, 'R', 'I', 'F', 'F', 1, 2, 3, 4, 'W', 'E', 'B', 'P');
    }

    public static byte[] pdf() {
        return head(300, '%', 'P', 'D', 'F', '-', '1', '.', '7', '\n');
    }

    public static byte[] docx() {
        return zip(null, "[Content_Types].xml", "_rels/.rels", "word/document.xml", "word/styles.xml");
    }

    public static byte[] xlsx() {
        return zip(null, "[Content_Types].xml", "_rels/.rels", "xl/workbook.xml", "xl/worksheets/sheet1.xml");
    }

    public static byte[] pptx() {
        return zip(null, "[Content_Types].xml", "_rels/.rels", "ppt/presentation.xml", "ppt/slides/slide1.xml");
    }

    public static byte[] odt() {
        return zip("application/vnd.oasis.opendocument.text", "content.xml", "styles.xml", "META-INF/manifest.xml");
    }

    public static byte[] ods() {
        return zip("application/vnd.oasis.opendocument.spreadsheet", "content.xml", "styles.xml", "META-INF/manifest.xml");
    }

    public static byte[] txt() {
        return "Liste des courses\n- nappes\n- gobelets (éco)\n".getBytes(StandardCharsets.UTF_8);
    }

    /** Document Word avec macros (.docm renommé en .docx). */
    public static byte[] docxWithMacros() {
        return zip(null, "[Content_Types].xml", "_rels/.rels", "word/document.xml", "word/vbaProject.bin");
    }

    /** Archive ZIP quelconque, sans les parties d'un document Office. */
    public static byte[] plainZip() {
        return zip(null, "photos/1.jpg", "lisezmoi.txt");
    }

    /** Archive qui a « [Content_Types].xml » mais pas la partie principale d'un document Word, Excel ou PowerPoint. */
    public static byte[] fakeDocx() {
        return zip(null, "[Content_Types].xml", "_rels/.rels", "autre/document.xml");
    }

    /** Archive dont le premier fichier « mimetype » annonce un type non accepté. */
    public static byte[] odfTemplate() {
        return zip("application/vnd.oasis.opendocument.text-template", "content.xml", "META-INF/manifest.xml");
    }

    public static byte[] html() {
        return "<!DOCTYPE html><html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8);
    }

    public static byte[] svg() {
        return "\n  <svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".getBytes(StandardCharsets.UTF_8);
    }

    /** Programme Windows : en-tête « MZ » suivi d'octets nuls. */
    public static byte[] exe() {
        return head(512, 'M', 'Z', 0x90, 0, 3, 0, 0, 0);
    }

    /** Ancien format de Word ou d'Excel (.doc, .xls : conteneur OLE2). */
    public static byte[] legacyDoc() {
        return head(1024, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1, 0, 0);
    }

    /** Fichier de cette taille, qui commence par ces octets. */
    public static byte[] head(int length, int... head) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (i < head.length ? head[i] : i * 7);
        }
        return bytes;
    }

    /**
     * Archive ZIP ; avec {@code mimetype}, un premier fichier « mimetype » non compressé, comme OpenDocument. Date des
     * fichiers fixe : deux appels rendent les mêmes octets, même à cheval sur un changement de seconde.
     */
    private static byte[] zip(String mimetype, String... names) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            if (mimetype != null) {
                byte[] type = mimetype.getBytes(StandardCharsets.US_ASCII);
                ZipEntry entry = new ZipEntry("mimetype");
                entry.setMethod(ZipEntry.STORED);
                entry.setSize(type.length);
                CRC32 crc = new CRC32();
                crc.update(type);
                entry.setCrc(crc.getValue());
                entry.setTime(ENTRY_TIME);
                zip.putNextEntry(entry);
                zip.write(type);
                zip.closeEntry();
            }
            for (String name : names) {
                ZipEntry entry = new ZipEntry(name);
                entry.setTime(ENTRY_TIME);
                zip.putNextEntry(entry);
                zip.write(("<contenu de " + name + "/>").getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }
}
