package asso.gestion.attachment;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Type d'une pièce jointe (justificatif de la comptabilité, fichier d'une tâche) : reconnu par le contenu seul, dans
 * une liste fermée ; tout le reste est refusé avec la liste des types acceptés.
 */
class AttachmentTypeTests {

    @Test
    void chaqueTypeAccepteEstReconnuParSonContenu() {
        Map<byte[], String[]> accepted = new LinkedHashMap<>();
        accepted.put(SampleFiles.jpeg(), new String[] {"image/jpeg", ".jpg"});
        accepted.put(SampleFiles.png(), new String[] {"image/png", ".png"});
        accepted.put(SampleFiles.webp(), new String[] {"image/webp", ".webp"});
        accepted.put(SampleFiles.pdf(), new String[] {"application/pdf", ".pdf"});
        accepted.put(SampleFiles.docx(), new String[] {"application/vnd.openxmlformats-officedocument.wordprocessingml.document", ".docx"});
        accepted.put(SampleFiles.xlsx(), new String[] {"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", ".xlsx"});
        accepted.put(SampleFiles.pptx(), new String[] {"application/vnd.openxmlformats-officedocument.presentationml.presentation", ".pptx"});
        accepted.put(SampleFiles.odt(), new String[] {"application/vnd.oasis.opendocument.text", ".odt"});
        accepted.put(SampleFiles.ods(), new String[] {"application/vnd.oasis.opendocument.spreadsheet", ".ods"});
        accepted.put(SampleFiles.txt(), new String[] {"text/plain", ".txt"});
        // Texte avec marque d'ordre des octets (Bloc-notes de Windows), tabulations et fins de ligne Windows
        accepted.put(("\uFEFFNom\tQuantité\r\nNappes\t4\r\n").getBytes(StandardCharsets.UTF_8), new String[] {"text/plain", ".txt"});
        accepted.forEach((bytes, expected) -> {
            AttachmentType type = AttachmentFiles.check(bytes);
            assertEquals(expected[0], type.contentType());
            assertEquals(expected[1], type.extension());
            assertEquals(expected[0].startsWith("image/"), type.image());
            assertEquals(type, AttachmentType.ofContentType(expected[0]).orElseThrow(), "type relu dans l'index");
        });
        assertTrue(AttachmentType.ofContentType("image/svg+xml").isEmpty());
        assertTrue(AttachmentType.ofContentType("text/html").isEmpty());
        assertTrue(AttachmentType.ofContentType(null).isEmpty());
    }

    @Test
    void toutLeResteEstRefuseAvecLaListeDesTypesAcceptes() {
        Map<String, byte[]> refused = new LinkedHashMap<>();
        refused.put("HTML", SampleFiles.html());
        refused.put("SVG", SampleFiles.svg());
        refused.put("XML", "<?xml version=\"1.0\"?><a/>".getBytes(StandardCharsets.UTF_8));
        refused.put("programme", SampleFiles.exe());
        refused.put("ZIP quelconque", SampleFiles.plainZip());
        refused.put("faux DOCX", SampleFiles.fakeDocx());
        refused.put("modèle OpenDocument", SampleFiles.odfTemplate());
        refused.put("texte UTF-16", "Bonjour".getBytes(StandardCharsets.UTF_16LE));
        refused.put("Latin-1", "Crème brûlée".getBytes(StandardCharsets.ISO_8859_1));
        refused.put("caractère de contrôle", "Bonjour\u0007".getBytes(StandardCharsets.UTF_8));
        refused.put("ZIP tronqué", java.util.Arrays.copyOf(SampleFiles.docx(), 40));
        for (Map.Entry<String, byte[]> bad : refused.entrySet()) {
            String message = assertThrows(IllegalArgumentException.class, () -> AttachmentFiles.check(bad.getValue()), bad.getKey()).getMessage();
            assertTrue(message.contains(".docx") && message.contains("PDF") && message.contains("JPEG") && message.contains(".txt"),
                    bad.getKey() + " : " + message);
        }
        assertTrue(assertThrows(IllegalArgumentException.class, () -> AttachmentFiles.check(SampleFiles.legacyDoc()))
                .getMessage().contains(".docx"), "ancien format : enregistrer en .docx ou .xlsx");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> AttachmentFiles.check(SampleFiles.docxWithMacros()))
                .getMessage().contains("macros"));
        assertEquals("Fichier vide", assertThrows(IllegalArgumentException.class, () -> AttachmentFiles.check(new byte[0])).getMessage());
        assertEquals("Fichier vide", assertThrows(IllegalArgumentException.class, () -> AttachmentFiles.check(null)).getMessage());
        byte[] big = SampleFiles.head(10 * 1024 * 1024 + 1, 0xFF, 0xD8, 0xFF, 0xE0);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> AttachmentFiles.check(big)).getMessage().contains("10 Mo"));
        assertFalse(AttachmentFiles.check(SampleFiles.head(10 * 1024 * 1024, 0xFF, 0xD8, 0xFF, 0xE0)).contentType().isEmpty());
    }
}
