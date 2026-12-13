package asso.gestion.accounting;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Double de {@link ReceiptStore} pour les tests et le serveur local ({@code DevUiApplication}) : les justificatifs et
 * les fichiers des tâches restent en mémoire, perdus à l'arrêt. Comme SharePoint, un fichier ne se lit que dans le
 * dossier où il a été déposé. Jamais livré (sources de test).
 */
public class InMemoryReceiptStore implements ReceiptStore {

    /** Fichier déposé ; {@code folders} est relatif au dossier {@code area}. */
    public record Entry(String id, String name, List<String> folders, String contentType, byte[] bytes, Area area) {}

    @TestConfiguration(proxyBeanMethods = false)
    public static class Config {
        @Bean
        @Primary
        InMemoryReceiptStore inMemoryReceiptStore() {
            return new InMemoryReceiptStore();
        }
    }

    private final Map<String, Entry> items = new LinkedHashMap<>();
    private int sequence;
    private boolean enabled = true;
    private ReceiptStoreException.Reason failNext;
    private volatile Runnable beforePut;

    /** Le prochain appel échoue avec ce motif (puis le double redevient normal). */
    public synchronized void failNext(ReceiptStoreException.Reason reason) {
        this.failNext = reason;
    }

    /** Comme une installation sans SharePoint. */
    public synchronized void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /**
     * Action jouée au début de chaque dépôt, hors du verrou du double (null : aucune) : pour tenir des envois
     * simultanés au moment du dépôt, ou changer la base pendant un envoi.
     */
    public void beforePut(Runnable hook) {
        this.beforePut = hook;
    }

    public synchronized List<Entry> items() {
        return new ArrayList<>(items.values());
    }

    @Override
    public synchronized boolean enabled() {
        return enabled;
    }

    @Override
    public Stored put(Area area, List<String> folders, String fileName, String contentType, byte[] content) {
        Runnable hook = beforePut;
        if (hook != null) {
            hook.run();
        }
        return store(area, folders, fileName, contentType, content);
    }

    private synchronized Stored store(Area area, List<String> folders, String fileName, String contentType, byte[] content) {
        fail();
        if (!enabled) {
            throw new ReceiptStoreException(ReceiptStoreException.Reason.DISABLED, "Aucun stockage");
        }
        // Comme SharePoint : un nom déjà pris dans le dossier est numéroté
        String name = fileName;
        for (int n = 1; taken(area, folders, name); n++) {
            int dot = fileName.lastIndexOf('.');
            name = dot < 0 ? fileName + " " + n : fileName.substring(0, dot) + " " + n + fileName.substring(dot);
        }
        String id = "r" + ++sequence;
        items.put(id, new Entry(id, name, List.copyOf(folders), contentType, content.clone(), area));
        return new Stored(id, name);
    }

    @Override
    public synchronized void content(Area area, String itemId, OutputStream out) {
        fail();
        Entry entry = items.get(itemId);
        if (entry == null || entry.area() != area) {
            throw new ReceiptStoreException(ReceiptStoreException.Reason.NOT_FOUND, "Fichier introuvable");
        }
        try {
            out.write(entry.bytes());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public synchronized void delete(Area area, String itemId) {
        fail();
        Entry entry = items.get(itemId);
        if (entry == null || entry.area() != area) {
            throw new ReceiptStoreException(ReceiptStoreException.Reason.NOT_FOUND, "Fichier introuvable");
        }
        items.remove(itemId);
    }

    private boolean taken(Area area, List<String> folders, String name) {
        return items.values().stream().anyMatch(e -> e.area() == area && e.folders().equals(folders) && e.name().equalsIgnoreCase(name));
    }

    private void fail() {
        if (failNext != null) {
            ReceiptStoreException.Reason reason = failNext;
            failNext = null;
            throw new ReceiptStoreException(reason, "Panne simulée");
        }
    }
}
