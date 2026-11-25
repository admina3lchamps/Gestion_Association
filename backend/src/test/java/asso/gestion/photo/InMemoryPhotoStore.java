package asso.gestion.photo;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import javax.imageio.ImageIO;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Double de {@link PhotoStore} pour les tests et le serveur local ({@code DevUiApplication}) : les fichiers restent en
 * mémoire, les vignettes sont produites avec ImageIO. Jamais livré (sources de test).
 */
public class InMemoryPhotoStore implements PhotoStore {

    /** Fichier déposé ; {@code folders} est relatif au dossier des photos. */
    public record Entry(String id, String name, List<String> folders, byte[] bytes, String modifiedBy, Instant modifiedAt) {}

    @TestConfiguration(proxyBeanMethods = false)
    public static class Config {
        @Bean
        @Primary
        InMemoryPhotoStore inMemoryPhotoStore() {
            return new InMemoryPhotoStore();
        }
    }

    private final Map<String, Entry> items = new LinkedHashMap<>();
    private final AtomicLong sequence = new AtomicLong();
    private PhotoStoreException.Reason failNext;
    private Runnable beforeNextPut;

    /** Le prochain appel échoue avec ce motif (puis le double redevient normal). */
    public synchronized void failNext(PhotoStoreException.Reason reason) {
        this.failNext = reason;
    }

    /** À exécuter au début du prochain dépôt (une fois) : ce qu'une autre personne fait pendant ce dépôt. */
    public synchronized void beforeNextPut(Runnable action) {
        this.beforeNextPut = action;
    }

    public synchronized List<Entry> items() {
        return new ArrayList<>(items.values());
    }

    public synchronized Entry item(String id) {
        return items.get(id);
    }

    /** Fichier glissé directement dans SharePoint, sans passer par l'application. */
    public synchronized String addExternal(List<String> folders, String name, byte[] bytes, String modifiedBy) {
        String id = "ext" + sequence.incrementAndGet();
        items.put(id, new Entry(id, name, List.copyOf(folders), bytes, modifiedBy, Instant.now()));
        return id;
    }

    public synchronized void removeExternal(String id) {
        items.remove(id);
    }

    @Override
    public boolean enabled() {
        return true;
    }

    @Override
    public synchronized Stored put(List<String> folders, String fileName, String contentType, InputStream content, long size) {
        failIfAsked();
        if (beforeNextPut != null) {
            Runnable action = beforeNextPut;
            beforeNextPut = null;
            action.run();
        }
        byte[] bytes = read(content);
        String id = "item" + sequence.incrementAndGet();
        String name = freeName(folders, fileName, id);
        items.put(id, new Entry(id, name, List.copyOf(folders), bytes, "Double", Instant.now()));
        return new Stored(id, name, bytes.length);
    }

    @Override
    public synchronized Stored replace(String itemId, String contentType, InputStream content, long size) {
        failIfAsked();
        Entry e = require(itemId);
        byte[] bytes = read(content);
        items.put(itemId, new Entry(itemId, e.name(), e.folders(), bytes, e.modifiedBy(), Instant.now()));
        return new Stored(itemId, e.name(), bytes.length);
    }

    @Override
    public synchronized String move(String itemId, List<String> folders) {
        failIfAsked();
        Entry e = require(itemId);
        String name = freeName(folders, e.name(), itemId);
        items.put(itemId, new Entry(itemId, name, List.copyOf(folders), e.bytes(), e.modifiedBy(), e.modifiedAt()));
        return name;
    }

    /** Nom libre dans le dossier : « plage 1.jpg » si « plage.jpg » y est déjà. */
    private String freeName(List<String> folders, String fileName, String id) {
        String name = fileName;
        for (int n = 1; nameTaken(folders, name, id); n++) {
            int dot = fileName.lastIndexOf('.');
            name = dot < 0 ? fileName + " " + n : fileName.substring(0, dot) + " " + n + fileName.substring(dot);
        }
        return name;
    }

    @Override
    public synchronized String rename(String itemId, String fileName) {
        failIfAsked();
        Entry e = require(itemId);
        items.put(itemId, new Entry(itemId, fileName, e.folders(), e.bytes(), e.modifiedBy(), e.modifiedAt()));
        return fileName;
    }

    @Override
    public synchronized void delete(String itemId) {
        failIfAsked();
        items.remove(itemId);
    }

    @Override
    public synchronized boolean exists(String itemId) {
        failIfAsked();
        return items.containsKey(itemId);
    }

    @Override
    public synchronized void thumbnail(String itemId, ThumbSize size, OutputStream out) {
        failIfAsked();
        byte[] bytes = require(itemId).bytes();
        int max = size == ThumbSize.SMALL ? 400 : 1600;
        try {
            BufferedImage source = ImageIO.read(new ByteArrayInputStream(bytes));
            if (source == null) {
                // Vidéo : SharePoint en tire une image ; ici, un cadre sombre avec un triangle de lecture
                BufferedImage poster = new BufferedImage(max, max * 9 / 16, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = poster.createGraphics();
                g.setColor(new java.awt.Color(38, 50, 66));
                g.fillRect(0, 0, poster.getWidth(), poster.getHeight());
                g.setColor(new java.awt.Color(120, 150, 185));
                int cx = poster.getWidth() / 2;
                int cy = poster.getHeight() / 2;
                int r = poster.getHeight() / 5;
                g.fillPolygon(new int[]{cx - r / 2, cx - r / 2, cx + r}, new int[]{cy - r, cy + r, cy}, 3);
                g.dispose();
                ImageIO.write(poster, "jpg", out);
                return;
            }
            double ratio = Math.min(1d, (double) max / Math.max(source.getWidth(), source.getHeight()));
            int w = Math.max(1, (int) Math.round(source.getWidth() * ratio));
            int h = Math.max(1, (int) Math.round(source.getHeight() * ratio));
            BufferedImage scaled = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = scaled.createGraphics();
            g.drawImage(source, 0, 0, w, h, null);
            g.dispose();
            ImageIO.write(scaled, "jpg", out);
        } catch (IOException e) {
            throw new PhotoStoreException(PhotoStoreException.Reason.UNAVAILABLE, e.getMessage());
        }
    }

    @Override
    public synchronized void content(String itemId, long from, Long to, OutputStream out) {
        failIfAsked();
        try {
            byte[] bytes = require(itemId).bytes();
            int start = (int) Math.min(from, bytes.length);
            int end = to == null ? bytes.length : (int) Math.min(to + 1, bytes.length);
            out.write(bytes, start, Math.max(0, end - start));
        } catch (IOException e) {
            throw new PhotoStoreException(PhotoStoreException.Reason.UNAVAILABLE, e.getMessage());
        }
    }

    @Override
    public synchronized List<Found> scan(int max) {
        failIfAsked();
        return items.values().stream().limit(max)
                .map(e -> new Found(e.id(), e.name(), e.bytes().length, e.folders(), e.modifiedBy(), e.modifiedAt())).toList();
    }

    private boolean nameTaken(List<String> folders, String name, String id) {
        return items.values().stream().anyMatch(e -> !e.id().equals(id) && e.folders().equals(folders) && e.name().equalsIgnoreCase(name));
    }

    private Entry require(String itemId) {
        Entry e = items.get(itemId);
        if (e == null) {
            throw new PhotoStoreException(PhotoStoreException.Reason.NOT_FOUND, "Fichier introuvable");
        }
        return e;
    }

    private void failIfAsked() {
        if (failNext != null) {
            PhotoStoreException.Reason reason = failNext;
            failNext = null;
            throw new PhotoStoreException(reason, "Échec simulé");
        }
    }

    private static byte[] read(InputStream content) {
        try {
            return content.readAllBytes();
        } catch (IOException e) {
            throw new PhotoStoreException(PhotoStoreException.Reason.UNAVAILABLE, e.getMessage());
        }
    }
}
