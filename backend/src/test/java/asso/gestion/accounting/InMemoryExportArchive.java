package asso.gestion.accounting;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Double d'{@link ExportArchive} pour les tests et le serveur local ({@code DevUiApplication}) : les classeurs de
 * l'export hebdomadaire restent en mémoire, perdus à l'arrêt. Jamais livré (sources de test).
 */
public class InMemoryExportArchive implements ExportArchive {

    /** Opération dont un test simule l'échec. */
    public enum Step { PUT, LIST, DELETE }

    @TestConfiguration(proxyBeanMethods = false)
    public static class Config {
        @Bean
        @Primary
        InMemoryExportArchive inMemoryExportArchive() {
            return new InMemoryExportArchive();
        }
    }

    /** Fichiers du dossier (nom → contenu) ; l'identifiant d'un fichier est « x- » suivi de son nom. */
    private final Map<String, byte[]> files = new LinkedHashMap<>();
    private final Map<Step, RuntimeException> failures = new EnumMap<>(Step.class);
    private boolean enabled = true;
    private int attempts;

    /** Le prochain appel de cette opération échoue ainsi (puis le double redevient normal). */
    public synchronized void failNext(Step step, RuntimeException failure) {
        failures.put(step, failure);
    }

    /** Comme une installation sans SharePoint. */
    public synchronized void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** Fichier posé directement dans le dossier : ancien export, fichier déposé à la main. */
    public synchronized void plant(String name) {
        files.put(name, new byte[] {1});
    }

    public synchronized void clear() {
        files.clear();
    }

    public synchronized List<String> names() {
        return new ArrayList<>(files.keySet());
    }

    /** Contenu d'un fichier du dossier ; null s'il n'y est pas. */
    public synchronized byte[] content(String name) {
        byte[] bytes = files.get(name);
        return bytes == null ? null : bytes.clone();
    }

    /** Nombre de dépôts demandés, réussis ou non. */
    public synchronized int attempts() {
        return attempts;
    }

    @Override
    public synchronized boolean enabled() {
        return enabled;
    }

    @Override
    public String folder() {
        return "Sauvegardes_Application/Comptabilite/Exports";
    }

    @Override
    public String library() {
        return "Documents";
    }

    @Override
    public synchronized void put(String fileName, byte[] content) {
        attempts++;
        fail(Step.PUT);
        files.put(fileName, content.clone());
    }

    @Override
    public synchronized List<Stored> files() {
        fail(Step.LIST);
        return files.keySet().stream().map(name -> new Stored("x-" + name, name)).toList();
    }

    @Override
    public synchronized void delete(Stored file) {
        fail(Step.DELETE);
        if (!("x-" + file.name()).equals(file.id()) || files.remove(file.name()) == null) {
            throw new ExportArchiveException("Fichier introuvable");
        }
    }

    private void fail(Step step) {
        RuntimeException failure = failures.remove(step);
        if (failure != null) {
            throw failure;
        }
    }
}
