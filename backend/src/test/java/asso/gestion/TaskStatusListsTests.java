package asso.gestion;

import asso.gestion.model.TaskStatus;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Statuts d'une tâche dans l'interface : une seule liste, {@code TASK_STATUSES} de {@code utils/task-status.ts}, la même
 * que {@link TaskStatus}. Toute liste de choix, colonne ou couleur de statut en dérive : un statut ajouté
 * (« Annulé ») paraît alors partout d'un coup — il manquait aux listes écrites à la main (création d'une tâche,
 * À venir).
 *
 * <p>Le contrôle lit les sources de l'interface, commentaires écartés ; il est ignoré quand elles sont absentes (image
 * de production). Il refuse un choix {@code <option value="Fait">} écrit à la main, et tout fichier qui écrit les trois
 * statuts « À faire », « En cours » et « Fait » entre guillemets : c'est une liste (ou une table de couleurs) recopiée.
 */
class TaskStatusListsTests {

    private static final Pattern STATUS = Pattern.compile("À faire|En cours|Fait|Annulé");
    private static final Pattern HAND_WRITTEN_OPTION = Pattern.compile("<option\\b[^>]*\\bvalue\\s*=\\s*\"(?:" + STATUS + ")\"");
    private static final Pattern QUOTED_STATUS = Pattern.compile("(['\"])(" + STATUS + ")\\1");
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/|<!--.*?-->", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("(^|\\s)//.*$", Pattern.MULTILINE);

    private static Path app() {
        return Path.of(System.getProperty("basedir", "."), "..", "frontend", "src", "app").normalize();
    }

    private static String code(Path file) throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        return LINE_COMMENT.matcher(BLOCK_COMMENT.matcher(text).replaceAll(" ")).replaceAll("$1");
    }

    /** Ce qu'un fichier de l'interface fait de travers : choix écrits à la main, liste des statuts recopiée. */
    static List<String> faults(String code) {
        List<String> found = new ArrayList<>();
        Matcher option = HAND_WRITTEN_OPTION.matcher(code);
        while (option.find()) {
            found.add("choix écrit à la main : " + option.group());
        }
        Set<String> quoted = new HashSet<>();
        Matcher m = QUOTED_STATUS.matcher(code);
        while (m.find()) {
            quoted.add(m.group(2));
        }
        if (quoted.containsAll(List.of(TaskStatus.TODO, TaskStatus.IN_PROGRESS, TaskStatus.DONE))) {
            found.add("liste des statuts recopiée " + quoted + " : la dériver de TASK_STATUSES (utils/task-status.ts)");
        }
        return found;
    }

    /** La garde elle-même : ce qu'elle refuse, ce qu'elle laisse passer. */
    @Test
    void theCheckSeesAHandWrittenStatusList() {
        for (String wrong : List.of(
                "<select [(ngModel)]=\"task.status\">\n  <option value=\"À faire\">À faire</option>",
                "<option value=\"Annulé\">Annulé</option>",
                "readonly statuses = [{ value: 'À faire' }, { value: 'En cours' }, { value: 'Fait' }];",
                "[ngClass]=\"{ 'st-done': task.status === 'Fait', 'st-prog': task.status === 'En cours', 'st-todo': task.status === 'À faire' }\"")) {
            assertTrue(!faults(wrong).isEmpty(), "aurait dû être refusé : " + wrong);
        }
        for (String right : List.of(
                "<option *ngFor=\"let s of taskStatuses\" [value]=\"s\">{{ s }}</option>",
                "<option value=\"EN_COURS\">En cours</option>",
                "return task.status === 'Fait';",
                "const PENDING = { ATTENTE: 'En attente', EN_COURS: 'En cours' };",
                "<input type=\"checkbox\" aria-label=\"Fait\" /> <th>À faire</th>")) {
            assertEquals(List.of(), faults(right), "aurait dû passer : " + right);
        }
    }

    /** La liste de l'interface est celle du serveur, dans l'ordre d'affichage. */
    @Test
    void theSharedListIsTheServerOne() throws IOException {
        Path file = app().resolve("utils/task-status.ts");
        assumeTrue(Files.isRegularFile(file), "sources de l'interface absentes");
        String code = code(file);
        Map<String, String> constants = new LinkedHashMap<>();
        Matcher c = Pattern.compile("export const (TASK_\\w+) = '([^']*)';").matcher(code);
        while (c.find()) {
            constants.put(c.group(1), c.group(2));
        }
        Matcher list = Pattern.compile("export const TASK_STATUSES\\b[^=]*=\\s*\\[([^\\]]*)]").matcher(code);
        assertTrue(list.find(), "TASK_STATUSES introuvable dans utils/task-status.ts");
        List<String> values = Stream.of(list.group(1).split(","))
                .map(String::strip).filter(s -> !s.isEmpty()).map(constants::get).toList();
        assertEquals(List.of(TaskStatus.TODO, TaskStatus.IN_PROGRESS, TaskStatus.DONE, TaskStatus.CANCELLED), values);
    }

    /** Aucune autre liste des statuts dans l'interface. */
    @Test
    void everyStatusListComesFromTheSharedOne() throws IOException {
        Path app = app();
        assumeTrue(Files.isDirectory(app), "sources de l'interface absentes");
        Path shared = app.resolve("utils/task-status.ts");
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(app)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".ts") || f.toString().endsWith(".html"))
                    .filter(f -> !f.equals(shared)).sorted().toList()) {
                for (String fault : faults(code(file))) {
                    found.add(app.relativize(file) + " : " + fault);
                }
            }
        }
        assertEquals(List.of(), found);
    }
}
