package asso.gestion.note;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Photos des pages de Notes : seules les images incluses (data:image, base64) sont conservées. */
class NoteImageSanitizerTests {

    @Test
    void embeddedImageIsKeptWithOnlySrcAndAlt() {
        String html = NoteHtmlSanitizer.sanitize(
                "<p>Avant</p><img src=\"data:image/jpeg;base64,AAAA/+8=\" alt=\"Salle &amp; scène\" onerror=\"alert(1)\" style=\"position:fixed\"><p>Après</p>");
        assertThat(html).isEqualTo("<p>Avant</p><img src=\"data:image/jpeg;base64,AAAA/+8=\" alt=\"Salle &amp; scène\"><p>Après</p>");
    }

    @Test
    void externalScriptOrSvgImagesAreDropped() {
        assertThat(NoteHtmlSanitizer.sanitize("<p>a<img src=\"https://exemple.test/pixel.png\">b</p>")).isEqualTo("<p>ab</p>");
        assertThat(NoteHtmlSanitizer.sanitize("<p><img src=\"javascript:alert(1)\"></p>")).isEqualTo("<p></p>");
        assertThat(NoteHtmlSanitizer.sanitize("<p><img src=\"data:image/svg+xml;base64,PHN2Zz4=\"></p>")).isEqualTo("<p></p>");
        assertThat(NoteHtmlSanitizer.sanitize("<p><img src=\"data:image/png;base64,AAAA\" onload=x><b>t</b></p>"))
                .isEqualTo("<p><img src=\"data:image/png;base64,AAAA\" alt=\"\"><b>t</b></p>");
    }

    /** Balises sans espace après leur nom (« / » comme séparateur) : elles ne passent plus pour du texte brut. */
    @Test
    void tagsWrittenWithSlashSeparatorsAreNeverReturnedAsIs() {
        for (String payload : java.util.List.of(
                "<a/href=\"https://evil.example\"/style=\"position:fixed;inset:0\">Session expirée</a>",
                "<img/src=x onerror=alert(1)>", "<svg/onload=alert(1)>",
                "<meta/http-equiv=\"refresh\"/content=\"0;url=https://evil.example\">")) {
            String html = NoteHtmlSanitizer.sanitize(payload);
            assertThat(html).doesNotContain("<a").doesNotContain("<img").doesNotContain("<svg").doesNotContain("<meta")
                    .doesNotContain("onerror").doesNotContain("onload").doesNotContain("evil.example\"");
        }
        // Texte brut sans balise : conservé tel quel
        assertThat(NoteHtmlSanitizer.sanitize("Budget < 300 € et > 100 €")).isEqualTo("Budget < 300 € et > 100 €");
    }
}
