package asso.gestion.photo;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import asso.gestion.photo.PhotoStoreException.Reason;
import asso.gestion.sharepoint.GraphFiles;
import asso.gestion.sharepoint.SharePointException;
import asso.gestion.settings.SettingsService;

/**
 * Photos dans SharePoint (Microsoft Graph, au nom du membre connecté : ses droits SharePoint s'appliquent), sous le
 * dossier des photos du dossier racine configuré : celui choisi par les administrateurs ({@code SettingsService
 * .photosFolder()}), « Photos » par défaut.
 */
@Component
public class SharePointPhotoStore implements PhotoStore {

    /** Profondeur de la relecture sous le dossier des photos (année, activité, sous-dossiers d'une activité…). */
    private static final int SCAN_DEPTH = 5;
    private static final int SMALL_BOX = 400;
    private static final int LARGE_BOX = 1600;

    private record Folder(String id, List<String> path) {}

    private final GraphFiles files;
    private final SettingsService settings;

    public SharePointPhotoStore(GraphFiles files, SettingsService settings) {
        this.files = files;
        this.settings = settings;
    }

    @Override
    public boolean enabled() {
        return files.enabled();
    }

    @Override
    public Stored put(List<String> folders, String fileName, String contentType, InputStream content, long size) {
        return run(() -> stored(files.upload(files.ensureFolder(under(folders)), fileName, contentType, content, size)));
    }

    @Override
    public Stored replace(String itemId, String contentType, InputStream content, long size) {
        return run(() -> stored(files.replace(itemId, contentType, content, size)));
    }

    @Override
    public String move(String itemId, List<String> folders) {
        return run(() -> files.move(itemId, files.ensureFolder(under(folders))));
    }

    @Override
    public String rename(String itemId, String fileName) {
        return run(() -> files.rename(itemId, fileName));
    }

    @Override
    public void delete(String itemId) {
        try {
            run(() -> {
                files.delete(itemId);
                return null;
            });
        } catch (PhotoStoreException e) {
            if (e.getReason() != Reason.NOT_FOUND) {
                throw e;
            }
        }
    }

    @Override
    public boolean exists(String itemId) {
        return run(() -> files.exists(itemId));
    }

    @Override
    public void thumbnail(String itemId, ThumbSize size, OutputStream out) {
        run(() -> {
            files.thumbnail(itemId, size == ThumbSize.SMALL ? SMALL_BOX : LARGE_BOX, out);
            return null;
        });
    }

    @Override
    public void content(String itemId, long from, Long to, OutputStream out) {
        run(() -> {
            files.content(itemId, from, to, out);
            return null;
        });
    }

    @Override
    public List<Found> scan(int max) {
        return run(() -> {
            List<Found> found = new ArrayList<>();
            Optional<String> root = files.findFolder(under(List.of()));
            Deque<Folder> queue = new ArrayDeque<>();
            root.ifPresent(id -> queue.add(new Folder(id, List.of())));
            while (!queue.isEmpty() && found.size() < max) {
                Folder folder = queue.poll();
                for (GraphFiles.Entry entry : files.children(folder.id())) {
                    if (entry.folder()) {
                        if (folder.path().size() < SCAN_DEPTH) {
                            List<String> path = new ArrayList<>(folder.path());
                            path.add(entry.name());
                            queue.add(new Folder(entry.id(), List.copyOf(path)));
                        }
                    } else if (found.size() < max && ImageSignature.fromName(entry.name()).isPresent()) {
                        found.add(new Found(entry.id(), entry.name(), entry.size(), folder.path(), entry.modifiedBy(), entry.modifiedAt()));
                    }
                }
            }
            return found;
        });
    }

    /** Chemin sous le dossier des photos, depuis le dossier racine. */
    private List<String> under(List<String> folders) {
        List<String> path = new ArrayList<>(GraphFiles.path(settings.photosFolder()));
        path.addAll(folders);
        return path;
    }

    private static Stored stored(GraphFiles.FileRef ref) {
        return new Stored(ref.id(), ref.name(), ref.size());
    }

    private <T> T run(Supplier<T> action) {
        if (!files.enabled()) {
            throw new PhotoStoreException(Reason.DISABLED, "Bibliothèque SharePoint non configurée");
        }
        try {
            return action.get();
        } catch (SharePointException e) {
            HttpStatus status = e.getStatus();
            Reason reason = status == HttpStatus.UNAUTHORIZED ? Reason.SIGNED_OUT
                    : status == HttpStatus.FORBIDDEN ? Reason.DENIED
                    : status == HttpStatus.NOT_FOUND ? Reason.NOT_FOUND : Reason.UNAVAILABLE;
            throw new PhotoStoreException(reason, e.getMessage());
        }
    }
}
