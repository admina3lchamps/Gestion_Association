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

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 *
 * <p><b>Ce qu'il ne voit pas</b> (à relire à la main) : une unité elle-même calculée ({@code {{ n }} {{ unite }}},
 * {@code `${n} ${unite}`}), un texte coupé sur deux lignes du gabarit entre le nombre et l'unité, un texte composé
 * hors de {@code frontend/src/app}.
 */
class InterfaceTypographyTests {

    /** La même liste que {@code UNIT} de {@code utils/typography.ts} (vérifié plus bas) : une unité ajoutée l'est aux deux. */
    private static final String UNIT = "(?:j|h|min|s|€|%|o|[Kk]o|Mo|Go|px|km|kg|cm|ans?|jours?|mois|semaines?|heures?|minutes?|secondes?)";
    /** … qui n'est pas le début d'un autre mot (« 3 jouets », « les 2 s'ouvrent ») */
    private static final String NOT_A_WORD = "(?![\\p{L}\\d'’-])";

    /** Les formes fautives : une espace ordinaire là où la ligne ne doit pas se couper. */
    private static final List<Pattern> LOOSE = List.of(
            // Un chiffre ou l'accolade qui ferme une interpolation, une ou plusieurs espaces ordinaires, puis l'unité
            Pattern.compile("(?:\\d|\\})[ ]+" + UNIT + NOT_A_WORD),
            // Texte composé par concaténation : la chaîne ajoutée au nombre commence par l'espace et l'unité
            // (« taille + ' Mo' »). Un attribut de gabarit (« min="0" ») n'en est pas une, « " s'ouvrent" » non plus
            Pattern.compile("['\"`][ ]+" + UNIT + "(?![\\p{L}\\d’=-]|'\\p{L})"),
            // Une balise fermée entre le nombre et l'unité : « <b>{{ n }}</b> jours », « <b>3</b> jours » — pas un mot
            // mis en valeur avant un nom (« <b>Tous les</b> jours »)
            Pattern.compile("(?:\\d|\\})\\s*(?:</[A-Za-z][\\w-]*>)+[ ]+" + UNIT + NOT_A_WORD),
            // Heure et minutes : l'espace après le « h », une fois celui-ci collé à son nombre (« 7&nbsp;h 30 »)
            Pattern.compile("(?:&nbsp;|\\\\u00a0|\\x{a0}|NBSP\\})h[ ]+(?:\\d|\\$\\{|\\{\\{)"));
    private static final Pattern END_OF_LINE_COMMENT = Pattern.compile("(^|\\s)//");

    private static Path app() {
        return Path.of(System.getProperty("basedir", "."), "..", "frontend", "src", "app").normalize();
    }

    /** Extraits fautifs d'un texte (une ligne de source, commentaires écartés). */
    private static List<String> faults(CharSequence text) {
        List<String> found = new ArrayList<>();
        for (Pattern loose : LOOSE) {
            Matcher m = loose.matcher(text);
            while (m.find()) {
                found.add(text.subSequence(Math.max(0, m.start() - 40), Math.min(text.length(), m.end() + 20)).toString().strip());
            }
        }
        return found;
    }

    /** La garde elle-même : ce qu'elle doit refuser, ce qu'elle doit laisser passer. */
    @Test
    void theCheckSeesEveryWayOfWritingALooseUnit() {
        for (String wrong : List.of(
                "<span>dans 8 j</span>", "<td>{{ n }} jours</td>", "const label = `${count} Mo`;", "atteint 100 %",
                // texte composé par concaténation : la chaîne ajoutée au nombre commence par l'espace et l'unité
                "return bytes + ' o';", "return (bytes / 1024).toFixed(0) + \" Ko\";", "const text = size + ' Mo au plus';",
                "return n + (n > 1 ? ' jours' : ' jour');", "const age = `${years}` + ` ans`;",
                // une balise entre le nombre et l'unité
                "<p><b>{{ n }}</b> jours de retard</p>", "<td><strong><span>12</span></strong> mois</td>",
                // deux espaces
                "<td>{{ n }}  min</td>",
                // heure et minutes : l'espace après le « h »
                "<span>à 7&nbsp;h 30</span>", "return `${h}${NBSP}h ${m}`;", "const at = '7\\u00a0h 30';")) {
            assertTrue(!faults(wrong).isEmpty(), "forme fautive non vue : " + wrong);
        }
        for (String right : List.of(
                "<span>dans 8&nbsp;j</span>", "const label = `${count}${NBSP}Mo`;", "return bytes + NBSP + 'o';", "const at = '7\\u00a0h\\u00a030';",
                "<span>à 7&nbsp;h&nbsp;30</span>", "3 jouets", "les 2 s'ouvrent", "<b>{{ n }}</b> membres", "<b>Tous les</b> jours",
                "<b>{{ n }}</b>&nbsp;jours",
                "<input type=\"number\" min=\"0\" step=\"0.01\" [attr.max]=\"sizeMax\" />", "if (a > s || b > h) { return ' ou '; }",
                "const sep = ' ';", "return n > 1 ? 's' : '';", "padding: 0 8px; margin: 0 auto;")) {
            assertEquals(List.of(), faults(right), "forme correcte refusée : " + right);
        }
    }

    /** Les unités que l'écran garde avec leur nombre ({@code keepUnits}) sont celles que ce contrôle surveille. */
    @Test
    void theScreenAndThisCheckKnowTheSameUnits() throws IOException {
        Path file = app().resolve("utils").resolve("typography.ts");
        assumeTrue(Files.isRegularFile(file), "sources de l'interface absentes");
        Matcher m = Pattern.compile("const UNIT = '([^']+)';").matcher(Files.readString(file, StandardCharsets.UTF_8));
        assertTrue(m.find(), "liste des unités introuvable dans " + file);
        assertEquals(UNIT, m.group(1), "la liste des unités de utils/typography.ts et celle de ce contrôle doivent rester les mêmes");
    }

    @Test
    void aNumberIsNeverSeparatedFromItsUnitByAnOrdinarySpace() throws IOException {
        Path app = app();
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
                for (String excerpt : faults(text)) {
                    found.add(app.relativize(file) + ":" + number + " … " + excerpt);
                }
            }
        }
        assertTrue(read > 50, "sources de l'interface introuvables sous " + app + " (" + read + " fichiers lus)");
        assertTrue(found.isEmpty(), "Un nombre est séparé de son unité par une espace ordinaire : la ligne peut se couper entre eux. Écrire "
                + "&nbsp; dans un gabarit, NBSP (utils/typography.ts) ou \\u00a0 dans une chaîne.\n" + String.join("\n", found));
    }
}
