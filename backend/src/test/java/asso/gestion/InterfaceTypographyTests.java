package asso.gestion;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Typographie de l'interface : un nombre n'est jamais séparé de son unité par une espace ordinaire — la ligne pourrait
 * se couper entre eux (« dans 8 » en fin de ligne, « j » seul au début de la suivante). Les gabarits et les textes de
 * l'interface portent une espace insécable : {@code &nbsp;} dans un gabarit, {@code NBSP}
 * ({@code utils/typography.ts}) ou {@code \u00a0} dans une chaîne.
 *
 * <p>Le contrôle lit les sources de l'interface, ligne à ligne, commentaires écartés ; il est ignoré quand elles sont
 * absentes (image de production). Les phrases composées par le serveur, elles, sont reprises à l'affichage
 * ({@code keepUnits}).
 */
class InterfaceTypographyTests {

    private static final String UNIT = "(?:j|h|min|s|€|%|o|[Kk]o|Mo|Go|px|km|kg|cm|ans?|jours?|mois|semaines?|heures?|minutes?|secondes?)";

    /** Un chiffre ou l'accolade qui ferme une interpolation, une espace ordinaire, puis une unité qui n'est pas le début d'un mot. */
    private static final Pattern LOOSE = Pattern.compile("(?:\\d|\\})[ ]" + UNIT + "(?![\\p{L}\\d'’-])");
    private static final Pattern END_OF_LINE_COMMENT = Pattern.compile("(^|\\s)//");

    @Test
    void aNumberIsNeverSeparatedFromItsUnitByAnOrdinarySpace() throws IOException {
        Path app = Path.of(System.getProperty("basedir", "."), "..", "frontend", "src", "app").normalize();
        assumeTrue(Files.isDirectory(app), "sources de l'interface absentes");
        List<String> found = new ArrayList<>();
        int read = 0;
        List<Path> sources;
        try (Stream<Path> files = Files.walk(app)) {
            sources = files.filter(f -> f.toString().endsWith(".html") || f.toString().endsWith(".ts")).sorted().toList();
        }
        for (Path file : sources) {
            read++;
            boolean script = file.toString().endsWith(".ts");
            boolean block = false;
            boolean markup = false;
            int number = 0;
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                number++;
                String stripped = line.strip();
                // Commentaires du code : un bloc « /* … */ » commence une ligne (jamais cherché au milieu d'une ligne :
                // « image/* » n'en est pas un) ; une ligne « // … » ; la fin de ligne après « // » précédé d'une espace
                if (script) {
                    if (block) {
                        block = !stripped.contains("*/");
                        continue;
                    }
                    if (stripped.startsWith("/*")) {
                        block = !stripped.contains("*/");
                        continue;
                    }
                    if (stripped.startsWith("//")) {
                        continue;
                    }
                    Matcher tail = END_OF_LINE_COMMENT.matcher(line);
                    if (tail.find()) {
                        line = line.substring(0, tail.start());
                    }
                }
                // Commentaires d'un gabarit (fichier .html, ou gabarit écrit dans un composant) : « <!-- … --> », sur une ou plusieurs lignes
                StringBuilder text = new StringBuilder();
                int at = 0;
                while (at < line.length()) {
                    if (markup) {
                        int close = line.indexOf("-->", at);
                        if (close < 0) {
                            break;
                        }
                        markup = false;
                        at = close + 3;
                    } else {
                        int open = line.indexOf("<!--", at);
                        if (open < 0) {
                            text.append(line, at, line.length());
                            break;
                        }
                        text.append(line, at, open);
                        markup = true;
                        at = open + 4;
                    }
                }
                Matcher m = LOOSE.matcher(text);
                while (m.find()) {
                    String excerpt = text.substring(Math.max(0, m.start() - 40), Math.min(text.length(), m.end() + 20)).strip();
                    found.add(app.relativize(file) + ":" + number + " … " + excerpt);
                }
            }
        }
        assertTrue(read > 50, "sources de l'interface introuvables sous " + app + " (" + read + " fichiers lus)");
        assertTrue(found.isEmpty(), "Un nombre est séparé de son unité par une espace ordinaire : la ligne peut se couper entre eux. Écrire "
                + "&nbsp; dans un gabarit, NBSP (utils/typography.ts) ou \\u00a0 dans une chaîne.\n" + String.join("\n", found));
    }
}
