package asso.gestion.service;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Couleurs des événements : la couleur du Jour J est calculée à partir de la couleur des tâches
 * (même teinte, plus foncée), comme dans le classeur d'origine (ex. #9DC3E6 → #2E75B6).
 */
public final class EventColors {

    private static final Pattern HEX = Pattern.compile("^#[0-9a-fA-F]{6}$");

    /** Part de la luminosité conservée pour la couleur du Jour J. */
    static final double DAY_J_LIGHTNESS = 0.6;

    /** Saturation minimale de la couleur du Jour J (évite un gris terne à partir d'une couleur pâle). */
    private static final double MIN_DAY_J_SATURATION = 0.45;

    private EventColors() {
    }

    /** « #9dc3e6 » → « #9DC3E6 » ; refuse tout ce qui n'est pas une couleur #RRGGBB. */
    public static String normalize(String hex) {
        if (hex == null || !HEX.matcher(hex.trim()).matches()) {
            throw new IllegalArgumentException("Couleur invalide (format attendu : #RRGGBB) : " + hex);
        }
        return hex.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * Même teinte, luminosité réduite (et saturation légèrement renforcée pour les couleurs pâles).
     * Calcul : conversion RVB → TSL (teinte, saturation, luminosité), assombrissement, puis retour en RVB.
     */
    public static String dayJColor(String taskColor) {
        String hex = normalize(taskColor);
        double r = Integer.parseInt(hex.substring(1, 3), 16) / 255.0;
        double g = Integer.parseInt(hex.substring(3, 5), 16) / 255.0;
        double b = Integer.parseInt(hex.substring(5, 7), 16) / 255.0;
        double max = Math.max(r, Math.max(g, b));
        double min = Math.min(r, Math.min(g, b));
        double l = (max + min) / 2;
        double h = 0;
        double s = 0;
        if (max != min) {
            double d = max - min;
            s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
            if (max == r) h = ((g - b) / d + (g < b ? 6 : 0)) / 6;
            else if (max == g) h = ((b - r) / d + 2) / 6;
            else h = ((r - g) / d + 4) / 6;
        }
        double darkL = l * DAY_J_LIGHTNESS;
        double darkS = s == 0 ? 0 : Math.min(1, Math.max(s, MIN_DAY_J_SATURATION));
        return toHex(h, darkS, darkL);
    }

    /** Couleur TSL (valeurs entre 0 et 1) → « #RRGGBB ». */
    private static String toHex(double h, double s, double l) {
        double r, g, b;
        if (s == 0) {
            r = g = b = l;
        } else {
            double q = l < 0.5 ? l * (1 + s) : l + s - l * s;
            double p = 2 * l - q;
            r = hue(p, q, h + 1.0 / 3);
            g = hue(p, q, h);
            b = hue(p, q, h - 1.0 / 3);
        }
        return String.format(Locale.ROOT, "#%02X%02X%02X", Math.round(r * 255), Math.round(g * 255), Math.round(b * 255));
    }

    private static double hue(double p, double q, double t) {
        if (t < 0) t += 1;
        if (t > 1) t -= 1;
        if (t < 1.0 / 6) return p + (q - p) * 6 * t;
        if (t < 1.0 / 2) return q;
        if (t < 2.0 / 3) return p + (q - p) * (2.0 / 3 - t) * 6;
        return p;
    }
}
