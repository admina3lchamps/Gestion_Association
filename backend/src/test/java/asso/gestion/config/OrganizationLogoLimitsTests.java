package asso.gestion.config;

import org.junit.jupiter.api.Test;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Logo de l'association : la mémoire que demande le décodage de l'image reçue est bornée par son nombre de pixels.
 * <p>
 * Un JPEG progressif se décode en gardant tous ses coefficients en mémoire, hors du tas de Java (2 octets par pixel et
 * par composante), quelle que soit la réduction demandée : un fichier de 400 Ko en 8192 × 8192 en demandait plus de
 * 200 Mo (mesuré), dans un conteneur de 1 Gio. Une telle image est refusée à la lecture de son en-tête, sans être décodée.
 */
class OrganizationLogoLimitsTests {

    static {
        System.setProperty("java.awt.headless", "true");
    }

    @Test
    void anImageWithTooManyPixelsIsRefusedBeforeBeingDecoded() throws IOException {
        // 67 millions de pixels dans un fichier bien en dessous de la limite de 1 Mo
        byte[] bomb = progressiveJpeg(8192, 8192);
        assertTrue(bomb.length < OrganizationLogo.MAX_BYTES / 2, "fichier de " + bomb.length + " octets");
        IllegalArgumentException refusal = assertThrows(IllegalArgumentException.class, () -> OrganizationLogo.normalize(bomb));
        assertTrue(refusal.getMessage().startsWith("Logo : image trop grande (8192 × 8192"), refusal.getMessage());
        // Même refus juste au-dessus de la limite, quelle que soit la forme de l'image
        assertThrows(IllegalArgumentException.class, () -> OrganizationLogo.normalize(progressiveJpeg(4097, 4096)));

        // Une photo de téléphone (12 millions de pixels) et une image à la limite restent acceptées
        OrganizationLogo.Image photo = OrganizationLogo.normalize(progressiveJpeg(4000, 3000));
        assertEquals(512, photo.width());
        assertEquals(384, photo.height());
        assertEquals(512, OrganizationLogo.normalize(progressiveJpeg(8192, 2048)).width());
    }

    /** JPEG progressif uni, en niveaux de gris (une seule composante : l'image de l'essai tient dans peu de mémoire). */
    private static byte[] progressiveJpeg(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setProgressiveMode(ImageWriteParam.MODE_DEFAULT);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (MemoryCacheImageOutputStream stream = new MemoryCacheImageOutputStream(out)) {
                writer.setOutput(stream);
                writer.write(null, new IIOImage(image, null, null), param);
            }
            return out.toByteArray();
        } finally {
            writer.dispose();
        }
    }
}
