package asso.gestion.photo;

import asso.gestion.config.Organization;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Galerie photos. Lecture, dépôt, commentaires et réactions : tous les membres ; modification et suppression : le
 * déposant ou le bureau (vérifié par les services). Vignettes et originaux sont relayés ici : le navigateur ne charge
 * rien depuis SharePoint.
 */
@RestController
@RequestMapping("/api/photos")
public class PhotoController {

    /** Adresse versionnée ({@code ?v=<révision>}) : le contenu ne change plus, le navigateur le garde. */
    private static final String CACHE_VERSIONED = "private, max-age=31536000, immutable";
    private static final String CACHE_SHORT = "private, max-age=300";

    public record CommentPayload(String body) {}

    public record ReactionPayload(String emoji) {}

    public record FavoritePayload(boolean favorite) {}

    /** @param keepAlbum faux : « Autre (sans activité) » choisi pour une photo dont l'activité a été supprimée */
    public record UpdatePayload(String caption, Integer seasonYear, Long eventId, LocalDateTime takenAt, Boolean keepAlbum) {}

    /** Une seule plage d'octets : « a-b », « a- » ou « -n » (dix-huit chiffres au plus). */
    private static final java.util.regex.Pattern RANGE = java.util.regex.Pattern.compile("bytes=(\\d{0,18})-(\\d{0,18})");

    private final PhotoService photos;
    private final PhotoSocialService social;
    private final Organization organization;

    public PhotoController(PhotoService photos, PhotoSocialService social, Organization organization) {
        this.organization = organization;
        this.photos = photos;
        this.social = social;
    }

    @GetMapping("/config")
    public PhotoService.Config config() {
        return photos.config();
    }

    /**
     * Fil par tranches. Suite : {@code before} et {@code beforeId} ({@code takenAt} et {@code id} de la dernière photo
     * reçue), prioritaires sur {@code offset}, gardé pour l'interface de la version précédente.
     */
    @GetMapping
    public PhotoService.Page list(@RequestParam(required = false) Integer season,
                                  @RequestParam(required = false) String album, @RequestParam(required = false) String uploader,
                                  @RequestParam(required = false) String kind, @RequestParam(required = false) String q,
                                  @RequestParam(defaultValue = "false") boolean favorite, @RequestParam(required = false) String until,
                                  @RequestParam(required = false) String before, @RequestParam(required = false) Long beforeId,
                                  @RequestParam(defaultValue = "0") int offset, @RequestParam(defaultValue = "60") int limit) {
        return photos.list(new PhotoService.Filter(season, album, uploader, kind, q, favorite, until),
                PhotoService.cursor(before, beforeId), offset, limit);
    }

    /** Mois qui ont des photos, pour le défilement par date (mêmes filtres que le fil). */
    @GetMapping("/months")
    public List<PhotoService.Month> months(@RequestParam(required = false) Integer season,
                                           @RequestParam(required = false) String album, @RequestParam(required = false) String uploader,
                                           @RequestParam(required = false) String kind, @RequestParam(required = false) String q,
                                           @RequestParam(defaultValue = "false") boolean favorite) {
        return photos.months(new PhotoService.Filter(season, album, uploader, kind, q, favorite, null));
    }

    @GetMapping("/memories")
    public List<PhotoService.Memory> memories() {
        return photos.memories();
    }

    /** Archive zip des originaux de plusieurs photos ({@code ids} séparés par des virgules, 100 au plus). */
    @GetMapping("/zip")
    public void zip(@RequestParam(defaultValue = "") String ids, HttpServletResponse response) throws IOException {
        List<PhotoService.Row> rows = photos.zipRows(ids);
        response.setContentType("application/zip");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                .filename("Photos " + organization.fileLabel() + " " + java.time.LocalDate.now(PhotoService.PARIS) + ".zip", StandardCharsets.UTF_8).build().toString());
        photos.writeZip(rows, response.getOutputStream());
    }

    @GetMapping("/facets")
    public PhotoService.Facets facets() {
        return photos.facets();
    }

    @GetMapping("/targets")
    public List<PhotoService.Target> targets() {
        return photos.targets();
    }

    /** Relecture de SharePoint (bureau) : ce qu'elle ferait, à confirmer. */
    @GetMapping("/rescan")
    public PhotoService.RescanPreview rescanPreview() {
        return photos.rescanPreview();
    }

    @PostMapping("/rescan")
    public PhotoService.RescanResult rescan() {
        return photos.rescan();
    }

    @GetMapping("/{id}")
    public PhotoSocialService.Detail detail(@PathVariable long id) {
        return social.detail(id);
    }

    @PutMapping("/{id}")
    public PhotoService.Photo update(@PathVariable long id, @RequestBody UpdatePayload payload) {
        return photos.update(id, payload.caption(), payload.seasonYear(), payload.eventId(), payload.takenAt(),
                !Boolean.FALSE.equals(payload.keepAlbum()));
    }

    @PutMapping("/{id}/favorite")
    public PhotoService.Photo favorite(@PathVariable long id, @RequestBody FavoritePayload payload) {
        return photos.favorite(id, payload.favorite());
    }

    @PostMapping("/{id}/comments")
    public PhotoSocialService.Detail comment(@PathVariable long id, @RequestBody CommentPayload payload) {
        return social.comment(id, payload.body());
    }

    @DeleteMapping("/comments/{commentId}")
    public PhotoSocialService.Detail deleteComment(@PathVariable long commentId) {
        return social.deleteComment(commentId);
    }

    @PutMapping("/{id}/reaction")
    public PhotoSocialService.Detail react(@PathVariable long id, @RequestBody ReactionPayload payload) {
        return social.react(id, payload.emoji());
    }

    /** Vignette ({@code size=s}) ou vue de la visionneuse ({@code size=l}), toujours en JPEG. */
    @GetMapping("/{id}/thumb")
    public ResponseEntity<byte[]> thumb(@PathVariable long id, @RequestParam(defaultValue = "s") String size,
                                        @RequestParam(required = false) String v) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        photos.writeThumb(id, "l".equals(size) ? PhotoStore.ThumbSize.LARGE : PhotoStore.ThumbSize.SMALL, out);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG)
                .header(HttpHeaders.CACHE_CONTROL, v == null ? CACHE_SHORT : CACHE_VERSIONED).body(out.toByteArray());
    }

    /**
     * Original, relayé en flux ; {@code download=1} : proposé en téléchargement. Une plage d'octets ({@code Range}) est
     * servie en 206 : le lecteur vidéo du navigateur s'en sert pour avancer dans le film sans tout charger.
     */
    @GetMapping("/{id}/content")
    public void content(@PathVariable long id, @RequestParam(required = false) String download,
                        @RequestParam(required = false) String v, @RequestHeader(value = HttpHeaders.RANGE, required = false) String range,
                        HttpServletResponse response) throws IOException {
        PhotoService.FileInfo file = photos.file(id);
        long size = file.size();
        long from = 0;
        Long to = null;
        java.util.regex.Matcher m = range == null || size <= 0 ? null : RANGE.matcher(range.strip());
        if (m != null && m.matches() && !(m.group(1).isEmpty() && m.group(2).isEmpty())) {
            if (m.group(1).isEmpty()) {
                // « -n » : les n derniers octets
                long last = Long.parseLong(m.group(2));
                from = Math.max(0, size - last);
                to = last == 0 ? -1 : size - 1;
            } else {
                from = Long.parseLong(m.group(1));
                to = m.group(2).isEmpty() ? size - 1 : Math.min(Long.parseLong(m.group(2)), size - 1);
            }
            if (from >= size || to < from) {
                response.setStatus(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE.value());
                response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes */" + size);
                return;
            }
            response.setStatus(HttpStatus.PARTIAL_CONTENT.value());
            response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes " + from + "-" + to + "/" + size);
            response.setContentLengthLong(to - from + 1);
        }
        response.setContentType(file.contentType());
        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
        response.setHeader(HttpHeaders.CACHE_CONTROL, v == null ? CACHE_SHORT : CACHE_VERSIONED);
        if (download != null) {
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    ContentDisposition.attachment().filename(file.name(), StandardCharsets.UTF_8).build().toString());
        }
        photos.writeContent(id, from, to, response.getOutputStream());
    }

    @PostMapping
    public PhotoService.Upload upload(@RequestParam("file") MultipartFile file, @RequestParam int seasonYear,
                                      @RequestParam(required = false) Long eventId, @RequestParam(required = false) String caption,
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime takenAt,
                                      @RequestParam(required = false) Integer width, @RequestParam(required = false) Integer height,
                                      @RequestParam(required = false) String kind) {
        return photos.upload(file, seasonYear, eventId, caption, takenAt, width, height, kind);
    }

    /** Photo retouchée dans le navigateur (pivotée, recadrée) : remplace le contenu. */
    @PutMapping("/{id}/content")
    public PhotoService.Photo replaceContent(@PathVariable long id, @RequestParam("file") MultipartFile file,
                                             @RequestParam(required = false) Integer width,
                                             @RequestParam(required = false) Integer height) {
        return photos.replaceContent(id, file, width, height);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id) {
        photos.delete(id);
        return ResponseEntity.noContent().build();
    }

    /**
     * Échec du stockage. Un refus de SharePoint ne sort jamais en 403 (ces refus seraient comptés comme une activité
     * suspecte) : une image illisible est « introuvable », une écriture refusée est un conflit expliqué.
     */
    @ExceptionHandler(PhotoStoreException.class)
    public ResponseEntity<Map<String, Object>> storeError(PhotoStoreException e, HttpServletRequest request,
                                                          HttpServletResponse response) {
        if (response.isCommitted()) {
            return null;
        }
        // En-têtes de l'image (cache, téléchargement) déjà posés : ils ne valent pas pour une erreur
        response.reset();
        boolean read = "GET".equals(request.getMethod());
        return switch (e.getReason()) {
            case SIGNED_OUT -> error(HttpStatus.UNAUTHORIZED, "Session Microsoft expirée : reconnectez-vous");
            case DISABLED -> error(HttpStatus.CONFLICT, "Bibliothèque SharePoint non configurée");
            case DENIED -> read ? error(HttpStatus.NOT_FOUND, "Photo indisponible")
                    : error(HttpStatus.CONFLICT, "Accès refusé dans SharePoint");
            case NOT_FOUND -> error(HttpStatus.NOT_FOUND, "Photo introuvable dans SharePoint");
            // Le stockage explique l'échec en clair (fichier verrouillé, SharePoint surchargé…)
            case UNAVAILABLE -> error(HttpStatus.BAD_GATEWAY, e.getMessage() == null || e.getMessage().isBlank()
                    ? "SharePoint ne répond pas : réessayez dans un instant" : e.getMessage());
        };
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(Map.of("message", message));
    }
}
