package asso.gestion.sharepoint;

import asso.gestion.config.JsonValues;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.Collator;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Accès à un dossier d'une bibliothèque de documents SharePoint via Microsoft Graph, au nom de l'utilisateur connecté.
 * Les chemins reçus du navigateur sont relatifs au dossier racine configuré et ne peuvent jamais en sortir.
 * <p>
 * Le jeton Graph est celui de l'utilisateur ({@link GraphTokenProvider}) : chacun ne voit et ne modifie que ce que
 * SharePoint lui permet. Le site, la bibliothèque (« drive ») et le dossier racine sont résolus au premier appel puis
 * gardés en mémoire. Les erreurs Graph sont traduites en {@link SharePointException} (message en français).
 * Utilisé par {@link SharePointController} et par le mail du bureau (pièces jointes SharePoint).
 * <p>
 * Le dossier des sauvegardes de l'application ({@link SharePointBackupFolder}, à la racine de la bibliothèque) contient
 * des mots de passe : aucune opération faite ici au nom d'un utilisateur ne le liste, ne le parcourt, n'y dépose, ni ne
 * rend un de ses fichiers (recherche, lien de partage, pièce jointe), même quand le dossier racine des documents est la
 * racine de la bibliothèque. Les droits du dossier dans SharePoint restent le vrai garde-fou.
 */
@Service
public class SharePointService {

    /** Fichier ou dossier ; {@code path} : chemin du dossier parent, relatif au dossier racine. */
    public record Item(String id, String name, boolean folder, Long size, String lastModified, String lastModifiedBy,
                       String webUrl, Integer childCount, String path) {}

    /** Élément du fil d'Ariane (« Documents › Compta › 2026 »). */
    public record Crumb(String name, String path) {}

    public record Listing(String path, List<Crumb> breadcrumb, List<Item> items) {}

    public record SearchResult(String query, List<Item> items) {}

    public record Config(boolean enabled, String rootLabel, String webUrl) {}

    static final String NOT_CONFIGURED = "Bibliothèque SharePoint non configurée";
    static final String FOLDER_NOT_FOUND = "Dossier introuvable";
    static final String ACCESS_DENIED = "Accès refusé dans SharePoint";
    private static final String FILE_NOT_FOUND = "Fichier SharePoint introuvable";
    /** Au-delà, envoi par session de téléversement (limite Graph de l'envoi simple : 4 Mo). */
    static final long SIMPLE_UPLOAD_MAX = 4L * 1024 * 1024;
    /** Taille des morceaux d'une session de téléversement : multiple de 320 Kio exigé par Graph. */
    static final int CHUNK_SIZE = 16 * 320 * 1024;
    /** Nombre maximal de résultats d'une recherche. */
    static final int SEARCH_LIMIT = 50;
    /** Longueur maximale du texte recherché. */
    private static final int MAX_QUERY_LENGTH = 200;
    /** Longueur maximale d'un nom de fichier ou de dossier. */
    private static final int MAX_NAME_LENGTH = 255;

    private static final Logger log = LoggerFactory.getLogger(SharePointService.class);
    private static final String ITEM_SELECT =
            "$select=id,name,size,lastModifiedDateTime,lastModifiedBy,webUrl,folder,file,parentReference";
    private static final Pattern INVALID_NAME_CHARS = Pattern.compile("[\"*:<>?/\\\\|\\p{Cntrl}]");
    /** Garde-fou : nombre maximal de pages Graph lues pour une même liste (évite une boucle sans fin). */
    private static final int MAX_PAGES = 50;

    record Drive(String id, String webUrl) {}

    record RootFolder(String id, String webUrl) {}

    private final SharePointProperties properties;
    private final GraphTokenProvider tokens;
    private final ObjectMapper json;
    private final RestClient http;
    private final String graphUrl;
    private final List<String> rootSegments;
    private final String reservedFolder;

    private volatile Drive drive;
    private volatile RootFolder rootFolder;

    public SharePointService(SharePointProperties properties, GraphTokenProvider tokens, ObjectMapper json,
                             RestClient.Builder restClientBuilder,
                             @Value("${asso.backup.sharepoint-folder:Sauvegardes_Application}") String backupFolder) {
        this.properties = properties;
        this.tokens = tokens;
        this.json = json;
        this.http = restClientBuilder.build();
        String url = properties.getGraphUrl() == null ? "" : properties.getGraphUrl().strip();
        this.graphUrl = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.rootSegments = segments(properties.getRootFolder());
        this.reservedFolder = validName(backupFolder == null || backupFolder.isBlank() ? "Sauvegardes_Application" : backupFolder);
    }

    // ---------------------------------------------------------------- opérations

    /** Configuration affichée par l'interface (onglet désactivé si aucun site n'est configuré). */
    public Config config() {
        if (!properties.isEnabled()) {
            return new Config(false, null, null);
        }
        String webUrl = null;
        try {
            webUrl = root(tokens.accessToken()).webUrl();
        } catch (SharePointException e) {
            log.debug("Adresse du dossier SharePoint indisponible : {}", e.getMessage());
        }
        return new Config(true, rootLabel(), webUrl);
    }

    /** Contenu d'un dossier (dossiers d'abord, puis ordre alphabétique) et fil d'Ariane. */
    public Listing list(String path) {
        requireEnabled();
        List<String> rel = segments(path);
        requireVisible(rel);
        String token = tokens.accessToken();
        Drive d = drive(token);
        List<Item> items = new ArrayList<>();
        String relPath = String.join("/", rel);
        String next = graphUrl + "/drives/" + seg(d.id()) + "/" + childrenRef(concat(rootSegments, rel)) + "?$top=999&" + ITEM_SELECT;
        for (int page = 0; next != null && page < MAX_PAGES; page++) {
            JsonNode body = call(HttpMethod.GET, next, token, null, null, FOLDER_NOT_FOUND, null);
            for (JsonNode n : body.path("value")) {
                if (!reservedName(rel, text(n, "name"))) {
                    items.add(toItem(n, relPath));
                }
            }
            next = text(body, "@odata.nextLink");
        }
        Collator collator = Collator.getInstance(Locale.FRENCH);
        collator.setStrength(Collator.SECONDARY);
        items.sort(Comparator.comparing((Item i) -> !i.folder()).thenComparing(Item::name, collator));
        return new Listing(relPath, breadcrumb(rel), items);
    }

    private List<Crumb> breadcrumb(List<String> rel) {
        List<Crumb> breadcrumb = new ArrayList<>();
        breadcrumb.add(new Crumb(rootLabel(), ""));
        for (int i = 0; i < rel.size(); i++) {
            breadcrumb.add(new Crumb(rel.get(i), String.join("/", rel.subList(0, i + 1))));
        }
        return breadcrumb;
    }

    /** Recherche Graph dans le dossier racine et ses sous-dossiers (les résultats hors du dossier racine sont écartés). */
    public SearchResult search(String query) {
        requireEnabled();
        String q = query == null ? "" : query.strip();
        if (q.isEmpty()) {
            throw new IllegalArgumentException("Saisissez un texte à rechercher");
        }
        if (q.length() > MAX_QUERY_LENGTH) {
            throw new IllegalArgumentException("Texte de recherche trop long (" + MAX_QUERY_LENGTH + " caractères au maximum)");
        }
        String token = tokens.accessToken();
        Drive d = drive(token);
        String scope = rootSegments.isEmpty() ? "root" : "items/" + seg(root(token).id());
        String url = graphUrl + "/drives/" + seg(d.id()) + "/" + scope + "/search(q='" + seg(q.replace("'", "''")) + "')?$top="
                + SEARCH_LIMIT + "&" + ITEM_SELECT;
        JsonNode body = call(HttpMethod.GET, url, token, null, null, FOLDER_NOT_FOUND, null);
        String rootId = rootSegments.isEmpty() ? null : rootFolder.id();
        List<Item> items = new ArrayList<>();
        for (JsonNode n : body.path("value")) {
            if (items.size() >= SEARCH_LIMIT) {
                break;
            }
            if ((rootId != null && rootId.equals(text(n, "id"))) || inReservedFolder(n)) {
                continue;
            }
            String parent = text(n.path("parentReference"), "path");
            String rel = null;
            if (parent != null) {
                rel = relativeToRoot(parent);
                if (rel == null) {
                    continue; // hors du dossier racine
                }
            }
            items.add(toItem(n, rel));
        }
        return new SearchResult(q, items);
    }

    /** Taille maximale d'un document déposé (la limite multipart du serveur, plus haute, est celle des vidéos de la galerie). */
    static final long MAX_UPLOAD_BYTES = 50L * 1024 * 1024;

    /**
     * Envoie un fichier dans un dossier (renommé par SharePoint si le nom existe déjà). Envoi simple jusqu'à
     * {@link #SIMPLE_UPLOAD_MAX}, sinon par session de téléversement en plusieurs morceaux.
     */
    public Item upload(String path, MultipartFile file) {
        requireEnabled();
        List<String> rel = segments(path);
        requireVisible(rel);
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Le fichier est vide");
        }
        if (file.getSize() > MAX_UPLOAD_BYTES) {
            throw new IllegalArgumentException("Fichier trop volumineux : 50 Mo au plus");
        }
        String name = validName(file.getOriginalFilename());
        if (name.startsWith("~$")) {
            throw new IllegalArgumentException("Les fichiers temporaires Office (~$…) ne peuvent pas être envoyés");
        }
        requireFreeName(rel, name);
        String token = tokens.accessToken();
        Drive d = drive(token);
        String parentId = folderId(d, token, concat(rootSegments, rel));
        String target = graphUrl + "/drives/" + seg(d.id()) + "/items/" + seg(parentId) + ":/" + seg(name) + ":";
        String relPath = String.join("/", rel);
        try {
            if (file.getSize() <= SIMPLE_UPLOAD_MAX) {
                MediaType type = mediaType(file.getContentType());
                JsonNode created = call(HttpMethod.PUT, target + "/content?@microsoft.graph.conflictBehavior=rename", token,
                        file.getBytes(), type, FOLDER_NOT_FOUND, null);
                return toItem(created, relPath);
            }
            JsonNode session = call(HttpMethod.POST, target + "/createUploadSession", token,
                    Map.of("item", Map.of("@microsoft.graph.conflictBehavior", "rename")), MediaType.APPLICATION_JSON,
                    FOLDER_NOT_FOUND, null);
            String uploadUrl = text(session, "uploadUrl");
            if (uploadUrl == null) {
                throw new SharePointException(HttpStatus.BAD_GATEWAY, "Réponse inattendue de SharePoint lors de l'envoi du fichier");
            }
            return toItem(uploadInChunks(uploadUrl, file), relPath);
        } catch (IOException e) {
            throw new SharePointException(HttpStatus.BAD_REQUEST, "Lecture du fichier envoyé impossible");
        }
    }

    /**
     * Envoie un fichier produit par l'application (export) dans un dossier à la racine des documents, créé s'il n'existe
     * pas encore ; un fichier du même nom est remplacé (SharePoint en conserve les versions précédentes).
     */
    public Item uploadGenerated(String folderName, String fileName, String contentType, byte[] content) {
        requireEnabled();
        if (content == null || content.length == 0 || content.length > SIMPLE_UPLOAD_MAX) {
            throw new IllegalArgumentException("Fichier à envoyer vide ou trop volumineux");
        }
        String folder = validName(folderName);
        String name = validName(fileName);
        requireFreeName(List.of(), folder);
        String token = tokens.accessToken();
        Drive d = drive(token);
        String parentId = generatedFolderId(d, token, folder);
        String target = graphUrl + "/drives/" + seg(d.id()) + "/items/" + seg(parentId) + ":/" + seg(name) + ":";
        try {
            JsonNode created = call(HttpMethod.PUT, target + "/content?@microsoft.graph.conflictBehavior=replace", token,
                    content, mediaType(contentType), FOLDER_NOT_FOUND, null);
            return toItem(created, folder);
        } catch (SharePointException e) {
            // Remplacement refusé (409 ou 423) : le fichier est ouvert par quelqu'un
            if (e.getStatus() == HttpStatus.CONFLICT) {
                throw new SharePointException(HttpStatus.CONFLICT,
                        "« " + name + " » est ouvert ou verrouillé dans SharePoint : fermez-le puis réessayez");
            }
            throw e;
        }
    }

    /**
     * Dossier des exports, à la racine des documents : créé s'il n'existe pas. S'il est introuvable par son chemin alors
     * que son nom est déjà pris, l'erreur dit pourquoi : un fichier porte ce nom, ou le dossier existe mais la personne
     * connectée ne le voit pas (SharePoint répond alors « introuvable » à la lecture et « existe déjà » à la création).
     */
    private String generatedFolderId(Drive d, String token, String folder) {
        try {
            return folderId(d, token, concat(rootSegments, List.of(folder)));
        } catch (SharePointException e) {
            if (e.getStatus() != HttpStatus.NOT_FOUND) {
                throw e;
            }
        }
        String next = graphUrl + "/drives/" + seg(d.id()) + "/" + childrenRef(rootSegments) + "?$top=999&$select=id,name,folder";
        for (int page = 0; next != null && page < MAX_PAGES; page++) {
            JsonNode body = call(HttpMethod.GET, next, token, null, null, FOLDER_NOT_FOUND, null);
            for (JsonNode n : body.path("value")) {
                String name = text(n, "name");
                if (name != null && name.strip().equalsIgnoreCase(folder)) {
                    if (n.has("folder")) {
                        return text(n, "id");
                    }
                    throw new SharePointException(HttpStatus.CONFLICT, "Un fichier nommé « " + name + " » occupe la place du dossier « "
                            + folder + " » dans SharePoint : renommez-le ou déplacez-le, puis réessayez");
                }
            }
            next = text(body, "@odata.nextLink");
        }
        try {
            return createFolder("", folder).id();
        } catch (SharePointException e) {
            if (e.getStatus() == HttpStatus.CONFLICT) {
                log.warn("Dossier SharePoint « {} » : nom déjà pris, mais dossier invisible pour la personne connectée", folder);
                throw new SharePointException(HttpStatus.CONFLICT, "Un dossier « " + folder + " » existe déjà dans SharePoint, mais votre "
                        + "compte ne le voit pas (dossier non partagé avec vous, ou en attente d'approbation). Demandez à la personne "
                        + "qui l'a créé de le partager avec le bureau");
            }
            throw e;
        }
    }

    /** Crée un sous-dossier (409 si un élément du même nom existe déjà). */
    public Item createFolder(String path, String folderName) {
        requireEnabled();
        List<String> rel = segments(path);
        requireVisible(rel);
        String name = validName(folderName);
        requireFreeName(rel, name);
        String token = tokens.accessToken();
        Drive d = drive(token);
        String parentId = folderId(d, token, concat(rootSegments, rel));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("folder", Map.of());
        body.put("@microsoft.graph.conflictBehavior", "fail");
        JsonNode created = call(HttpMethod.POST, graphUrl + "/drives/" + seg(d.id()) + "/items/" + seg(parentId) + "/children",
                token, body, MediaType.APPLICATION_JSON, FOLDER_NOT_FOUND,
                "Un élément nommé « " + name + " » existe déjà dans ce dossier");
        return toItem(created, String.join("/", rel));
    }

    /**
     * Adresse d'ouverture d'un document à partir d'un lien SharePoint quelconque (lien de partage « Partager › Copier le
     * lien », ou adresse du document) : la même que dans la fenêtre « Documents » ({@code webUrl} de Microsoft Graph,
     * ouverte dans Word, Excel… en ligne ou dans l'application du téléphone). Utilisée par l'onglet CR.
     * Lien hors SharePoint, inaccessible ou non résolu : {@code null} (le lien d'origine est alors utilisé tel quel).
     * <p>
     * Microsoft Graph est appelé avec le jeton de l'utilisateur connecté : ses droits SharePoint s'appliquent. Le lien
     * n'est jamais ouvert par le serveur (il est seulement transmis, encodé, à Graph).
     */
    public String resolveLink(String url) {
        URI uri;
        try {
            uri = URI.create(url == null ? "" : url.strip());
        } catch (IllegalArgumentException e) {
            return null;
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || !host.endsWith(".sharepoint.com") || url.length() > 2000) {
            return null;
        }
        // Identifiant de partage Graph : « u! » + lien encodé en base64url sans remplissage
        String shareId = "u!" + Base64.getUrlEncoder().withoutPadding().encodeToString(url.strip().getBytes(StandardCharsets.UTF_8));
        try {
            JsonNode item = call(HttpMethod.GET, graphUrl + "/shares/" + seg(shareId) + "/driveItem?$select=webUrl,name,folder,parentReference",
                    tokens.accessToken(), null, null, "Document introuvable", null);
            return inReservedFolder(item) ? null : text(item, "webUrl");
        } catch (SharePointException e) {
            log.debug("Lien SharePoint non résolu ({}) : {}", e.getStatus(), e.getMessage());
            return null;
        }
    }

    /** Lien vers un document de la bibliothèque SharePoint (aucun téléchargement de contenu). */
    public record FileLink(String name, String webUrl) {}

    /**
     * Lit uniquement le nom et l'adresse web d'un fichier de la bibliothèque SharePoint (droits de l'utilisateur connecté),
     * sans jamais télécharger son contenu.
     */
    public FileLink fileLink(String itemId) {
        requireEnabled();
        if (itemId == null || !itemId.matches("[A-Za-z0-9!._-]{1,200}")) {
            throw new IllegalArgumentException("Fichier SharePoint invalide");
        }
        String token = tokens.accessToken();
        Drive d = drive(token);
        JsonNode item = call(HttpMethod.GET,
                graphUrl + "/drives/" + seg(d.id()) + "/items/" + seg(itemId) + "?$select=id,name,webUrl,folder,file,parentReference",
                token, null, null, FILE_NOT_FOUND, null);
        if (inReservedFolder(item)) {
            throw new SharePointException(HttpStatus.NOT_FOUND, FILE_NOT_FOUND);
        }
        if (item.has("folder") || !item.has("file")) {
            throw new IllegalArgumentException("Seuls des fichiers peuvent être liés");
        }
        String name = text(item, "name");
        String webUrl = text(item, "webUrl");
        if (webUrl == null || webUrl.isBlank()) {
            throw new IllegalArgumentException("Adresse SharePoint introuvable pour « " + name + " »");
        }
        return new FileLink(name, webUrl);
    }

    // ---------------------------------------------------------------- résolution du site, de la bibliothèque et du dossier racine

    /** Bibliothèque configurée (recherchée par son nom ou par la fin de son adresse), gardée en mémoire. */
    Drive drive(String token) {
        Drive cached = drive;
        if (cached != null) {
            return cached;
        }
        JsonNode site = call(HttpMethod.GET, graphUrl + "/sites/" + UriUtils.encodePath(siteRef(), StandardCharsets.UTF_8)
                + "?$select=id,webUrl", token, null, null, "Site SharePoint introuvable", null);
        String siteId = text(site, "id");
        if (siteId == null) {
            throw new SharePointException(HttpStatus.BAD_GATEWAY, "Réponse inattendue de SharePoint (site)");
        }
        String library = properties.getLibrary() == null ? "" : properties.getLibrary().strip();
        String next = graphUrl + "/sites/" + seg(siteId) + "/drives?$select=id,name,webUrl";
        for (int page = 0; next != null && page < MAX_PAGES; page++) {
            JsonNode drives = call(HttpMethod.GET, next, token, null, null, "Site SharePoint introuvable", null);
            for (JsonNode n : drives.path("value")) {
                String webUrl = text(n, "webUrl");
                String urlName = webUrl == null ? null
                        : UriUtils.decode(webUrl.substring(webUrl.lastIndexOf('/') + 1), StandardCharsets.UTF_8);
                if (library.equalsIgnoreCase(text(n, "name")) || library.equalsIgnoreCase(urlName)) {
                    Drive found = new Drive(text(n, "id"), webUrl);
                    drive = found;
                    return found;
                }
            }
            next = text(drives, "@odata.nextLink");
        }
        throw new SharePointException(HttpStatus.NOT_FOUND, "Bibliothèque SharePoint « " + library + " » introuvable ou inaccessible");
    }

    /** Dossier racine configuré (ou racine de la bibliothèque), gardé en mémoire. */
    RootFolder root(String token) {
        RootFolder cached = rootFolder;
        if (cached != null) {
            return cached;
        }
        Drive d = drive(token);
        RootFolder found;
        if (rootSegments.isEmpty()) {
            found = new RootFolder("root", d.webUrl());
        } else {
            JsonNode n = call(HttpMethod.GET, graphUrl + "/drives/" + seg(d.id()) + "/" + itemRef(rootSegments) + "?$select=id,webUrl,folder",
                    token, null, null, "Dossier racine SharePoint introuvable", null);
            found = new RootFolder(text(n, "id"), text(n, "webUrl"));
        }
        rootFolder = found;
        return found;
    }

    /** Identifiant du dossier (404 « Dossier introuvable » s'il n'existe pas : Graph créerait sinon les dossiers manquants). */
    String folderId(Drive d, String token, List<String> segments) {
        JsonNode n = call(HttpMethod.GET, graphUrl + "/drives/" + seg(d.id()) + "/" + itemRef(segments) + "?$select=id,folder",
                token, null, null, FOLDER_NOT_FOUND, null);
        if (!n.has("folder")) {
            throw new SharePointException(HttpStatus.NOT_FOUND, FOLDER_NOT_FOUND);
        }
        return text(n, "id");
    }

    /** Accepte la forme Graph {@code hôte:/chemin} ou l'adresse https:// du site. */
    private String siteRef() {
        String site = properties.getSite().strip();
        if (site.regionMatches(true, 0, "https://", 0, 8)) {
            URI uri = URI.create(site);
            String path = uri.getPath() == null ? "" : uri.getPath().replaceAll("/+$", "");
            return path.isEmpty() ? uri.getHost() : uri.getHost() + ":" + path;
        }
        return site;
    }

    private String rootLabel() {
        return rootSegments.isEmpty() ? properties.getLibrary() : rootSegments.get(rootSegments.size() - 1);
    }

    /** Chemin relatif au dossier racine d'un parentReference.path Graph ({@code /drives/{id}/root:/a/b}), ou null s'il est en dehors. */
    private String relativeToRoot(String parentPath) {
        String full = libraryPath(parentPath);
        if (full == null) {
            return null;
        }
        String root = String.join("/", rootSegments);
        if (root.isEmpty()) {
            return full;
        }
        if (full.equalsIgnoreCase(root)) {
            return "";
        }
        if (full.regionMatches(true, 0, root + "/", 0, root.length() + 1)) {
            return full.substring(root.length() + 1);
        }
        return null;
    }

    /** Chemin depuis la racine de la bibliothèque d'un parentReference.path Graph, décodé, ou null s'il n'en est pas un. */
    private static String libraryPath(String parentPath) {
        int idx = parentPath.indexOf("root:");
        if (idx < 0) {
            return null;
        }
        String full = parentPath.substring(idx + 5);
        try {
            full = UriUtils.decode(full, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ignored) {
            // chemin déjà décodé contenant un « % »
        }
        return full.replaceAll("^/+", "").replaceAll("/+$", "");
    }

    // ---------------------------------------------------------------- dossier des sauvegardes

    /**
     * Le nom désigne le dossier des sauvegardes : comparaison sans tenir compte de la casse, ni des espaces et points
     * de fin (SharePoint ne les distingue pas tous).
     */
    private boolean reserved(String name) {
        if (name == null) {
            return false;
        }
        String n = name.strip();
        while (n.endsWith(".")) {
            n = n.substring(0, n.length() - 1).strip();
        }
        return n.equalsIgnoreCase(reservedFolder);
    }

    /** Le dossier racine des documents est la racine de la bibliothèque : le dossier des sauvegardes s'y trouve. */
    private boolean reservedName(List<String> rel, String name) {
        return rootSegments.isEmpty() && rel.isEmpty() && reserved(name);
    }

    /** Chemin dans le dossier des sauvegardes : « introuvable », avant tout appel à SharePoint. */
    private void requireVisible(List<String> rel) {
        if (rootSegments.isEmpty() && !rel.isEmpty() && reserved(rel.get(0))) {
            throw new SharePointException(HttpStatus.NOT_FOUND, FOLDER_NOT_FOUND);
        }
    }

    /** Personne ne crée, au nom d'un utilisateur, un élément portant le nom du dossier des sauvegardes. */
    private void requireFreeName(List<String> rel, String name) {
        if (reservedName(rel, name)) {
            throw new IllegalArgumentException("Le nom « " + reservedFolder + " » est réservé aux sauvegardes de l'application");
        }
    }

    /** Chemin (galerie photos, {@link GraphFiles}) qui ne doit ni être ni traverser le dossier des sauvegardes. */
    void requireNotReserved(List<String> rel) {
        if (rootSegments.isEmpty() && !rel.isEmpty() && reserved(rel.get(0))) {
            throw new IllegalArgumentException("Le dossier « " + reservedFolder + " » est réservé aux sauvegardes de l'application");
        }
    }

    /**
     * L'élément Graph est le dossier des sauvegardes ou s'y trouve, d'après le chemin de son dossier parent. Sans ce
     * chemin (certains résultats de recherche), d'après son adresse : tout élément dont l'adresse traverse un dossier
     * de ce nom est écarté, quitte à masquer à tort un dossier homonyme placé ailleurs.
     */
    private boolean inReservedFolder(JsonNode n) {
        String parent = text(n.path("parentReference"), "path");
        String path = parent == null ? null : libraryPath(parent);
        if (path != null) {
            return path.isEmpty() ? reserved(text(n, "name")) : reserved(path.split("/")[0]);
        }
        if (n.has("folder") && reserved(text(n, "name"))) {
            return true;
        }
        String webUrl = text(n, "webUrl");
        try {
            String urlPath = webUrl == null ? null : URI.create(webUrl).getPath();
            return urlPath != null && Arrays.stream(urlPath.split("/")).anyMatch(this::reserved);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- envoi par morceaux

    /** Envoie le fichier par morceaux de {@link #CHUNK_SIZE} ; la session est annulée en cas d'erreur. */
    private JsonNode uploadInChunks(String uploadUrl, MultipartFile file) throws IOException {
        try (InputStream in = file.getInputStream()) {
            return uploadInChunks(uploadUrl, in, file.getSize());
        }
    }

    /** @param total nombre d'octets à lire dans {@code in} (le flux n'est pas fermé) */
    JsonNode uploadInChunks(String uploadUrl, InputStream in, long total) throws IOException {
        byte[] buffer = new byte[CHUNK_SIZE];
        long offset = 0;
        while (offset < total) {
            int len = in.readNBytes(buffer, 0, (int) Math.min(CHUNK_SIZE, total - offset));
            if (len <= 0) {
                throw new IOException("fin de fichier inattendue");
            }
            byte[] chunk = len == buffer.length ? buffer : Arrays.copyOf(buffer, len);
            String range = "bytes " + offset + "-" + (offset + len - 1) + "/" + total;
            JsonNode response;
            try {
                // L'adresse de la session est pré-authentifiée : pas d'en-tête Authorization (exigence Graph)
                response = call(HttpMethod.PUT, uploadUrl, null, chunk, MediaType.APPLICATION_OCTET_STREAM,
                        FOLDER_NOT_FOUND, null, HttpHeaders.CONTENT_RANGE, range);
            } catch (SharePointException e) {
                cancelUploadSession(uploadUrl);
                throw e;
            }
            offset += len;
            if (offset >= total) {
                return response;
            }
        }
        throw new IOException("fichier vide");
    }

    private void cancelUploadSession(String uploadUrl) {
        try {
            http.delete().uri(URI.create(uploadUrl)).retrieve().toBodilessEntity();
        } catch (RestClientException e) {
            log.debug("Annulation de la session de téléversement impossible", e);
        }
    }

    // ---------------------------------------------------------------- appels Graph

    /**
     * Appel Graph générique.
     *
     * @param token           jeton de l'utilisateur, ou null pour une adresse pré-authentifiée
     * @param notFoundMessage message de l'erreur 404 renvoyée au navigateur
     * @param conflictMessage message de l'erreur 409 (null : message générique)
     * @param extraHeaders    en-têtes supplémentaires, par paires nom / valeur
     * @return le corps JSON de la réponse (objet vide si la réponse n'a pas de corps)
     */
    JsonNode call(HttpMethod method, String url, String token, Object body, MediaType contentType,
                  String notFoundMessage, String conflictMessage, String... extraHeaders) {
        return call(true, method, url, token, body, contentType, notFoundMessage, conflictMessage, extraHeaders);
    }

    /** @param mayRetry une lecture (GET) interrompue par une erreur réseau est retentée une fois */
    private JsonNode call(boolean mayRetry, HttpMethod method, String url, String token, Object body, MediaType contentType,
                          String notFoundMessage, String conflictMessage, String... extraHeaders) {
        RestClient.RequestBodySpec spec = http.method(method).uri(URI.create(url)).accept(MediaType.APPLICATION_JSON);
        if (token != null) {
            spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        for (int i = 0; i + 1 < extraHeaders.length; i += 2) {
            spec.header(extraHeaders[i], extraHeaders[i + 1]);
        }
        if (body != null) {
            spec.contentType(contentType);
            spec.body(body);
        }
        try {
            return spec.exchange((request, response) -> {
                int status = response.getStatusCode().value();
                byte[] bytes = response.getBody().readAllBytes();
                if (status >= 400) {
                    throw graphError(method, status, bytes, notFoundMessage, conflictMessage);
                }
                try {
                    return bytes.length == 0 ? json.createObjectNode() : json.readTree(bytes);
                } catch (JacksonException e) {
                    // Réponse illisible : traitée comme une erreur de lecture (nouvel essai d'une lecture, puis « injoignable »)
                    throw new IOException(e);
                }
            });
        } catch (SharePointException e) {
            throw e;
        } catch (org.springframework.web.client.ResourceAccessException e) {
            // Erreur réseau (souvent une connexion inactive fermée par Microsoft pendant que l'application dormait) :
            // une lecture est retentée une fois, sur une nouvelle connexion, avant d'afficher une erreur
            if (method == HttpMethod.GET && mayRetry) {
                log.info("Appel Microsoft Graph interrompu ({} {}), nouvel essai : {}", method, stripQuery(url), e.getMessage());
                return call(false, method, url, token, body, contentType, notFoundMessage, conflictMessage, extraHeaders);
            }
            log.warn("Appel Microsoft Graph impossible ({} {}) : {}", method, stripQuery(url), e.getMessage());
            throw new SharePointException(HttpStatus.BAD_GATEWAY, "SharePoint est injoignable pour le moment, réessayez plus tard");
        } catch (RestClientException e) {
            log.warn("Appel Microsoft Graph impossible ({} {}) : {}", method, stripQuery(url), e.getMessage());
            throw new SharePointException(HttpStatus.BAD_GATEWAY, "SharePoint est injoignable pour le moment, réessayez plus tard");
        }
    }

    /** Statut d'erreur Graph → erreur affichable (le détail technique reste dans le journal). */
    private SharePointException graphError(HttpMethod method, int status, byte[] body, String notFoundMessage, String conflictMessage) {
        String code = null;
        String detail = null;
        try {
            JsonNode error = json.readTree(body).path("error");
            code = text(error, "code");
            detail = text(error, "message");
        } catch (RuntimeException ignored) {
            // corps non JSON
        }
        String shown = detail == null ? "" : detail.replaceAll("\\s+", " ");
        log.warn("Microsoft Graph a répondu {} ({}) à une requête {} : {}", status, code, method, shown.substring(0, Math.min(300, shown.length())));
        String graphDetail = method.name() + " : " + (code != null && code.matches("[A-Za-z0-9_.-]{1,60}") ? code : "code " + status);
        return graphStatus(status, notFoundMessage, conflictMessage).graphDetail(graphDetail);
    }

    private static SharePointException graphStatus(int status, String notFoundMessage, String conflictMessage) {
        return switch (status) {
            case 401 -> SharePointException.sessionExpired();
            case 403 -> new SharePointException(HttpStatus.FORBIDDEN, ACCESS_DENIED);
            case 404 -> new SharePointException(HttpStatus.NOT_FOUND, notFoundMessage);
            case 409 -> new SharePointException(HttpStatus.CONFLICT,
                    conflictMessage != null ? conflictMessage : "Conflit avec un élément existant dans SharePoint");
            case 423 -> new SharePointException(HttpStatus.CONFLICT, "Élément verrouillé dans SharePoint (en cours de modification ?)");
            case 429, 503 -> new SharePointException(HttpStatus.BAD_GATEWAY, "SharePoint est momentanément surchargé, réessayez dans quelques instants");
            case 507 -> new SharePointException(HttpStatus.BAD_GATEWAY, "Espace de stockage SharePoint insuffisant");
            default -> new SharePointException(HttpStatus.BAD_GATEWAY, "Erreur de SharePoint (code " + status + "), réessayez plus tard");
        };
    }

    private static String stripQuery(String url) {
        int q = url.indexOf('?');
        return q < 0 ? url : url.substring(0, q);
    }

    // ---------------------------------------------------------------- accès du paquet (GraphFiles)

    String accessToken() {
        return tokens.accessToken();
    }

    String graphUrl() {
        return graphUrl;
    }

    List<String> rootSegments() {
        return rootSegments;
    }

    RestClient http() {
        return http;
    }

    String reservedFolder() {
        return reservedFolder;
    }

    // ---------------------------------------------------------------- utilitaires

    private void requireEnabled() {
        if (!properties.isEnabled()) {
            throw new SharePointException(HttpStatus.NOT_FOUND, NOT_CONFIGURED);
        }
    }

    private Item toItem(JsonNode n, String parentPath) {
        boolean folder = n.has("folder");
        JsonNode by = n.path("lastModifiedBy");
        String byName = text(by.path("user"), "displayName");
        if (byName == null) {
            byName = text(by.path("application"), "displayName");
        }
        return new Item(text(n, "id"), text(n, "name"), folder,
                n.hasNonNull("size") ? JsonValues.asLong(n.get("size")) : null,
                text(n, "lastModifiedDateTime"), byName, text(n, "webUrl"),
                folder && n.path("folder").hasNonNull("childCount") ? JsonValues.asInt(n.path("folder").get("childCount")) : null,
                parentPath);
    }

    static String text(JsonNode n, String field) {
        JsonNode v = n == null ? null : n.get(field);
        return v == null || v.isNull() ? null : JsonValues.text(v);
    }

    /**
     * Découpe et valide un chemin relatif : ni chemin absolu, ni « .. », ni barre oblique inverse,
     * ni caractère interdit par SharePoint. Chaîne vide = dossier racine.
     */
    static List<String> segments(String path) {
        if (path == null || path.isBlank()) {
            return List.of();
        }
        if (path.startsWith("/") || path.contains("\\")) {
            throw new IllegalArgumentException("Chemin invalide");
        }
        String p = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        List<String> result = new ArrayList<>();
        for (String s : p.split("/", -1)) {
            if (s.isBlank() || s.equals(".") || s.equals("..") || INVALID_NAME_CHARS.matcher(s).find()) {
                throw new IllegalArgumentException("Chemin invalide");
            }
            result.add(s);
        }
        return List.copyOf(result);
    }

    /** Nom de fichier ou de dossier accepté par SharePoint (sinon IllegalArgumentException → 400). */
    static String validName(String rawName) {
        String name = rawName == null ? "" : rawName.strip();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Nom manquant");
        }
        if (name.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("Nom trop long (" + MAX_NAME_LENGTH + " caractères au maximum)");
        }
        if (name.equals(".") || name.equals("..") || INVALID_NAME_CHARS.matcher(name).find()) {
            throw new IllegalArgumentException("Nom invalide : les caractères \" * : < > ? / \\ | sont interdits par SharePoint");
        }
        return name;
    }

    static List<String> concat(List<String> a, List<String> b) {
        List<String> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }

    /** Référence Graph d'un élément par chemin : {@code root} ou {@code root:/a/b} (segments encodés). */
    private static String itemRef(List<String> segments) {
        if (segments.isEmpty()) {
            return "root";
        }
        StringJoiner joiner = new StringJoiner("/", "root:/", "");
        segments.forEach(s -> joiner.add(seg(s)));
        return joiner.toString();
    }

    /** Contenu d'un dossier par chemin : {@code root/children} ou {@code root:/a/b:/children}. */
    private static String childrenRef(List<String> segments) {
        return segments.isEmpty() ? "root/children" : itemRef(segments) + ":/children";
    }

    /** Encode une partie d'adresse (nom, identifiant) pour l'insérer dans une URL Graph. */
    static String seg(String value) {
        return UriUtils.encodePathSegment(value, StandardCharsets.UTF_8);
    }

    static MediaType mediaType(String contentType) {
        try {
            return contentType == null || contentType.isBlank() ? MediaType.APPLICATION_OCTET_STREAM : MediaType.parseMediaType(contentType);
        } catch (RuntimeException e) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }
}
