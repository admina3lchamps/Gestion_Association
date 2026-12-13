package asso.gestion.sharepoint;

import asso.gestion.config.JsonValues;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

import tools.jackson.databind.JsonNode;

/**
 * Opérations sur des fichiers de la bibliothèque SharePoint désignés par leur identifiant (galerie photos) : dépôt et
 * remplacement en flux, déplacement, suppression, vignettes, contenu. S'appuie sur {@link SharePointService} (jeton de
 * l'utilisateur connecté, lecteur, dossier racine, traduction des erreurs de Graph en {@link SharePointException}).
 *
 * <p>Les chemins sont relatifs au dossier racine configuré. Les identifiants d'éléments viennent de l'appelant : il lui
 * revient de ne passer que ceux qu'il a lui-même obtenus ici (jamais un identifiant reçu du navigateur).
 *
 * <p>Les opérations publiques agissent au nom de l'utilisateur connecté. Leurs variantes qui reçoivent un jeton
 * (accès du paquet) servent aussi {@link SharePointBackupFolder}, avec le jeton d'application.
 */
@Component
public class GraphFiles {

    public record FileRef(String id, String name, long size) {}

    public record Entry(String id, String name, boolean folder, long size, String modifiedBy, Instant modifiedAt) {}

    private static final Logger log = LoggerFactory.getLogger(GraphFiles.class);
    private static final Pattern ITEM_ID = Pattern.compile("[A-Za-z0-9!._-]{1,200}");
    private static final String FILE_NOT_FOUND = "Fichier SharePoint introuvable";
    private static final int MAX_PAGES = 50;
    private static final String NAME_TAKEN = "Un fichier du même nom existe déjà dans le dossier de destination";
    private static final int MAX_NAME_TRIES = 30;

    private final SharePointService sharePoint;
    private final SharePointProperties properties;

    public GraphFiles(SharePointService sharePoint, SharePointProperties properties) {
        this.sharePoint = sharePoint;
        this.properties = properties;
    }

    public boolean enabled() {
        return properties.isEnabled();
    }

    /** Découpe et valide un chemin de dossiers (« Photos » ou « Médias/Photos »). */
    public static List<String> path(String folder) {
        return SharePointService.segments(folder);
    }

    /** Identifiant du dossier, s'il existe et que l'utilisateur le voit. */
    public Optional<String> findFolder(List<String> path) {
        return findFolder(sharePoint.accessToken(), full(path));
    }

    /** @param segments chemin depuis la racine de la bibliothèque */
    Optional<String> findFolder(String token, List<String> segments) {
        try {
            return Optional.of(sharePoint.folderId(sharePoint.drive(token), token, segments));
        } catch (SharePointException e) {
            if (e.getStatus() == HttpStatus.NOT_FOUND) {
                return Optional.empty();
            }
            throw e;
        }
    }

    /** Identifiant du dossier, créé avec ses parents s'il manque. */
    public String ensureFolder(List<String> path) {
        sharePoint.requireNotReserved(path);
        String token = sharePoint.accessToken();
        return ensureFolder(token, sharePoint.rootSegments(), () -> sharePoint.root(token).id(), path);
    }

    /**
     * @param base   dossier de départ, depuis la racine de la bibliothèque (il doit exister)
     * @param baseId son identifiant, demandé seulement si un dossier est à créer
     */
    String ensureFolder(String token, List<String> base, Supplier<String> baseId, List<String> path) {
        path.forEach(SharePointService::validName);
        Optional<String> existing = findFolder(token, SharePointService.concat(base, path));
        if (existing.isPresent()) {
            return existing.get();
        }
        String parent = baseId.get();
        List<String> walked = new ArrayList<>(base);
        for (String name : path) {
            walked.add(name);
            Optional<String> found = findFolder(token, walked);
            parent = found.isPresent() ? found.get() : createFolder(token, parent, name, List.copyOf(walked));
        }
        return parent;
    }

    /** Dépose un fichier dans le dossier ; un nom déjà pris est renommé par SharePoint. */
    public FileRef upload(String folderId, String name, String contentType, InputStream content, long size) {
        return upload(sharePoint.accessToken(), folderId, name, "rename", contentType, content, size);
    }

    /** @param conflictBehavior nom déjà pris dans le dossier : « rename » (nom numéroté) ou « replace » (fichier remplacé) */
    FileRef upload(String token, String folderId, String name, String conflictBehavior, String contentType,
                   InputStream content, long size) {
        String target = items(token) + "/" + id(folderId) + ":/" + SharePointService.seg(SharePointService.validName(name)) + ":";
        return send(token, target + "/content?@microsoft.graph.conflictBehavior=" + conflictBehavior,
                target + "/createUploadSession", conflictBehavior, contentType, content, size);
    }

    /** Remplace le contenu d'un fichier (SharePoint garde la version précédente). */
    public FileRef replace(String itemId, String contentType, InputStream content, long size) {
        String token = sharePoint.accessToken();
        String target = items(token) + "/" + id(itemId);
        return send(token, target + "/content", target + "/createUploadSession", "replace", contentType, content, size);
    }

    /** Déplace un fichier ; si son nom est déjà pris dans le dossier de destination, il reçoit un nom libre. @return le nom obtenu */
    public String move(String itemId, String folderId) {
        return patch(itemId, folderId, null);
    }

    /** Renomme un fichier dans son dossier ; un nom déjà pris est numéroté (« plage (1).jpg »). @return le nom obtenu */
    public String rename(String itemId, String name) {
        return patch(itemId, null, SharePointService.validName(name));
    }

    /**
     * Déplacement ou renommage. SharePoint refuse un nom déjà pris dans le dossier (409) : la demande est refaite avec
     * un nom numéroté, comme il le fait lui-même à l'envoi d'un fichier.
     */
    private String patch(String itemId, String folderId, String name) {
        String token = sharePoint.accessToken();
        String url = items() + "/" + id(itemId);
        String wanted = name;
        for (int attempt = 0; ; attempt++) {
            String candidate = wanted == null || attempt == 0 ? wanted : numbered(wanted, attempt);
            Map<String, Object> body = new LinkedHashMap<>();
            if (folderId != null) {
                body.put("parentReference", Map.of("id", folderId));
            }
            if (candidate != null) {
                body.put("name", candidate);
            }
            try {
                JsonNode item = sharePoint.call(HttpMethod.PATCH, url, token, body, MediaType.APPLICATION_JSON, FILE_NOT_FOUND, NAME_TAKEN);
                String result = SharePointService.text(item, "name");
                return result == null ? candidate : result;
            } catch (SharePointException e) {
                // Un fichier verrouillé répond aussi par un conflit, mais avec un autre message : il n'est pas retenté
                if (e.getStatus() != HttpStatus.CONFLICT || !NAME_TAKEN.equals(e.getMessage()) || attempt >= MAX_NAME_TRIES) {
                    throw e;
                }
                if (wanted == null) {
                    wanted = SharePointService.text(sharePoint.call(HttpMethod.GET, url + "?$select=id,name", token, null, null,
                            FILE_NOT_FOUND, null), "name");
                    if (wanted == null) {
                        throw e;
                    }
                }
            }
        }
    }

    private static String numbered(String name, int n) {
        int dot = name.lastIndexOf('.');
        return dot <= 0 ? name + " (" + n + ")" : name.substring(0, dot) + " (" + n + ")" + name.substring(dot);
    }

    /** Envoie le fichier à la corbeille de SharePoint (404 s'il n'existe plus). */
    public void delete(String itemId) {
        delete(sharePoint.accessToken(), itemId);
    }

    void delete(String token, String itemId) {
        sharePoint.call(HttpMethod.DELETE, items(token) + "/" + id(itemId), token, null, null, FILE_NOT_FOUND, null);
    }

    /** Le fichier existe encore dans la bibliothèque, où qu'il soit (faux s'il a été supprimé). */
    public boolean exists(String itemId) {
        if (itemId == null || !ITEM_ID.matcher(itemId).matches()) {
            return false;
        }
        try {
            sharePoint.call(HttpMethod.GET, items() + "/" + id(itemId) + "?$select=id", sharePoint.accessToken(), null, null,
                    FILE_NOT_FOUND, null);
            return true;
        } catch (SharePointException e) {
            if (e.getStatus() == HttpStatus.NOT_FOUND) {
                return false;
            }
            throw e;
        }
    }

    /** Vignette JPEG qui tient dans un carré de {@code box} pixels, produite par SharePoint. */
    public void thumbnail(String itemId, int box, OutputStream out) {
        String spec = "c" + box + "x" + box;
        JsonNode sets = sharePoint.call(HttpMethod.GET, items() + "/" + id(itemId) + "/thumbnails?select=" + spec,
                sharePoint.accessToken(), null, null, FILE_NOT_FOUND, null);
        String url = SharePointService.text(sets.path("value").path(0).path(spec), "url");
        if (url == null) {
            throw new SharePointException(HttpStatus.NOT_FOUND, "Vignette indisponible dans SharePoint");
        }
        stream(url, out);
    }

    /**
     * Octets {@code from} à {@code to} compris du fichier ({@code to} absent : jusqu'à la fin), copiés en flux (jamais
     * chargés en entier en mémoire).
     */
    public void content(String itemId, long from, Long to, OutputStream out) {
        JsonNode item = sharePoint.call(HttpMethod.GET, items() + "/" + id(itemId), sharePoint.accessToken(), null, null,
                FILE_NOT_FOUND, null);
        String url = SharePointService.text(item, "@microsoft.graph.downloadUrl");
        if (url == null || item.has("folder")) {
            throw new SharePointException(HttpStatus.NOT_FOUND, FILE_NOT_FOUND);
        }
        stream(url, from, to, out);
    }

    /**
     * Fichier lu avec ce jeton, seulement s'il se trouve sous {@code under} (chemin depuis la racine de la
     * bibliothèque) : le jeton de l'application voit toute la bibliothèque, un identifiant ne suffit donc pas à
     * désigner ce qui peut être lu. Ailleurs, le fichier est « introuvable ».
     */
    void content(String token, String itemId, List<String> under, OutputStream out) {
        String url = SharePointService.text(fileUnder(token, itemId, under), "@microsoft.graph.downloadUrl");
        if (url == null) {
            throw new SharePointException(HttpStatus.NOT_FOUND, FILE_NOT_FOUND);
        }
        stream(url, out);
    }

    /**
     * Envoie à la corbeille un fichier, seulement s'il se trouve sous {@code under} (chemin depuis la racine de la
     * bibliothèque), comme {@link #content(String, String, List, OutputStream)} ; ailleurs, il est « introuvable ».
     */
    void delete(String token, String itemId, List<String> under) {
        fileUnder(token, itemId, under);
        delete(token, itemId);
    }

    /** Fichier (pas un dossier) rangé sous {@code under} ; « introuvable » sinon. */
    private JsonNode fileUnder(String token, String itemId, List<String> under) {
        JsonNode item = sharePoint.call(HttpMethod.GET, items(token) + "/" + id(itemId), token, null, null, FILE_NOT_FOUND, null);
        String parent = SharePointService.text(item.path("parentReference"), "path");
        String folder = parent == null ? null : SharePointService.libraryPath(parent);
        String prefix = String.join("/", under);
        boolean inside = folder != null && (folder.equalsIgnoreCase(prefix)
                || folder.regionMatches(true, 0, prefix + "/", 0, prefix.length() + 1));
        if (item.has("folder") || !inside) {
            throw new SharePointException(HttpStatus.NOT_FOUND, FILE_NOT_FOUND);
        }
        return item;
    }

    /** Contenu direct d'un dossier. */
    public List<Entry> children(String folderId) {
        return children(sharePoint.accessToken(), folderId);
    }

    List<Entry> children(String token, String folderId) {
        List<Entry> entries = new ArrayList<>();
        String next = items(token) + "/" + id(folderId)
                + "/children?$top=999&$select=id,name,size,folder,lastModifiedDateTime,lastModifiedBy";
        for (int page = 0; next != null && page < MAX_PAGES; page++) {
            JsonNode body = sharePoint.call(HttpMethod.GET, next, token, null, null, SharePointService.FOLDER_NOT_FOUND, null);
            for (JsonNode n : body.path("value")) {
                entries.add(new Entry(SharePointService.text(n, "id"), SharePointService.text(n, "name"), n.has("folder"),
                        JsonValues.asLong(n.path("size"), 0),
                        SharePointService.text(n.path("lastModifiedBy").path("user"), "displayName"),
                        instant(SharePointService.text(n, "lastModifiedDateTime"))));
            }
            next = SharePointService.text(body, "@odata.nextLink");
        }
        return entries;
    }

    // ---------------------------------------------------------------- détails

    /** @param path chemin du dossier à créer, depuis la racine de la bibliothèque */
    private String createFolder(String token, String parentId, String name, List<String> path) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", SharePointService.validName(name));
        body.put("folder", Map.of());
        body.put("@microsoft.graph.conflictBehavior", "fail");
        try {
            JsonNode created = sharePoint.call(HttpMethod.POST, items(token) + "/" + id(parentId) + "/children", token, body,
                    MediaType.APPLICATION_JSON, SharePointService.FOLDER_NOT_FOUND, null);
            return SharePointService.text(created, "id");
        } catch (SharePointException e) {
            if (e.getStatus() != HttpStatus.CONFLICT) {
                throw e;
            }
            // Créé entre-temps par un autre dépôt, ou nom pris par un élément que l'utilisateur ne voit pas
            return findFolder(token, path).orElseThrow(() -> new SharePointException(HttpStatus.FORBIDDEN, SharePointService.ACCESS_DENIED));
        }
    }

    /** Envoi simple jusqu'à 4 Mo, par session d'envoi au-delà (limite de Graph). */
    private FileRef send(String token, String simpleUrl, String sessionUrl, String conflictBehavior, String contentType,
                         InputStream content, long size) {
        try {
            JsonNode item;
            if (size <= SharePointService.SIMPLE_UPLOAD_MAX) {
                byte[] bytes = content.readNBytes((int) SharePointService.SIMPLE_UPLOAD_MAX + 1);
                if (bytes.length != size) {
                    throw new IllegalArgumentException("Taille du fichier incohérente");
                }
                item = sharePoint.call(HttpMethod.PUT, simpleUrl, token, bytes, SharePointService.mediaType(contentType),
                        FILE_NOT_FOUND, null);
            } else {
                JsonNode session = sharePoint.call(HttpMethod.POST, sessionUrl, token,
                        Map.of("item", Map.of("@microsoft.graph.conflictBehavior", conflictBehavior)), MediaType.APPLICATION_JSON,
                        FILE_NOT_FOUND, null);
                String uploadUrl = SharePointService.text(session, "uploadUrl");
                if (uploadUrl == null) {
                    throw new SharePointException(HttpStatus.BAD_GATEWAY, "Réponse inattendue de SharePoint lors de l'envoi du fichier");
                }
                item = sharePoint.uploadInChunks(uploadUrl, content, size);
            }
            String itemId = SharePointService.text(item, "id");
            if (itemId == null) {
                throw new SharePointException(HttpStatus.BAD_GATEWAY, "Réponse inattendue de SharePoint lors de l'envoi du fichier");
            }
            return new FileRef(itemId, SharePointService.text(item, "name"), JsonValues.asLong(item.path("size"), size));
        } catch (IOException e) {
            throw new SharePointException(HttpStatus.BAD_REQUEST, "Lecture du fichier envoyé impossible");
        }
    }

    /** Copie une adresse pré-authentifiée (donnée par Graph, sans jeton) vers {@code out}. */
    private void stream(String url, OutputStream out) {
        stream(url, 0, null, out);
    }

    private void stream(String url, long from, Long to, OutputStream out) {
        boolean partial = from > 0 || to != null;
        try {
            var get = sharePoint.http().get().uri(URI.create(url));
            if (partial) {
                get = get.header(HttpHeaders.RANGE, "bytes=" + from + "-" + (to == null ? "" : to));
            }
            get.exchange((request, response) -> {
                int status = response.getStatusCode().value();
                if (status >= 400) {
                    throw new SharePointException(status == 404 ? HttpStatus.NOT_FOUND : HttpStatus.BAD_GATEWAY,
                            status == 404 ? FILE_NOT_FOUND : "Lecture du fichier dans SharePoint impossible");
                }
                InputStream body = response.getBody();
                if (partial && status != 206) {
                    // La plage a été ignorée : le fichier entier arrive, seule la partie demandée est transmise
                    body.skipNBytes(from);
                    if (to != null) {
                        long left = to - from + 1;
                        byte[] buffer = new byte[64 * 1024];
                        int read;
                        while (left > 0 && (read = body.read(buffer, 0, (int) Math.min(buffer.length, left))) > 0) {
                            out.write(buffer, 0, read);
                            left -= read;
                        }
                        return null;
                    }
                }
                body.transferTo(out);
                return null;
            });
        } catch (SharePointException e) {
            throw e;
        } catch (RestClientException e) {
            log.warn("Lecture d'un fichier SharePoint interrompue : {}", e.getMessage());
            throw new SharePointException(HttpStatus.BAD_GATEWAY, "SharePoint est injoignable pour le moment, réessayez plus tard");
        }
    }

    private String items() {
        return items(sharePoint.accessToken());
    }

    private String items(String token) {
        return sharePoint.graphUrl() + "/drives/" + SharePointService.seg(sharePoint.drive(token).id()) + "/items";
    }

    /** Chemin depuis la racine de la bibliothèque ; le dossier des sauvegardes n'est jamais atteint au nom d'un utilisateur. */
    private List<String> full(List<String> path) {
        path.forEach(SharePointService::validName);
        sharePoint.requireNotReserved(path);
        return SharePointService.concat(sharePoint.rootSegments(), path);
    }

    private static String id(String itemId) {
        if (itemId == null || !ITEM_ID.matcher(itemId).matches()) {
            throw new SharePointException(HttpStatus.NOT_FOUND, FILE_NOT_FOUND);
        }
        return SharePointService.seg(itemId);
    }

    private static Instant instant(String value) {
        try {
            return value == null ? null : Instant.parse(value);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
