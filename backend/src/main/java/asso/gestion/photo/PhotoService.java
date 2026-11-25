package asso.gestion.photo;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import asso.gestion.safety.ActivityMonitor;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;

/**
 * Index de la galerie photos : dépôt, fil, filtres, suppression. Les fichiers sont dans le {@link PhotoStore} ; chaque
 * route travaille sur l'identifiant d'une ligne de {@code photos}, jamais sur un identifiant SharePoint reçu du
 * navigateur.
 *
 * <p>Droits : tout membre voit et dépose ; seuls le déposant et le bureau modifient ou suppriment une photo (une photo
 * sans déposant connu, trouvée par la relecture de SharePoint, ne se modifie que par le bureau).
 */
@Service
public class PhotoService {

    public record Photo(long id, String name, int seasonYear, Long eventId, String album, String kind, String caption,
                        String uploadedBy, String uploadedByName, LocalDateTime uploadedAt, LocalDateTime takenAt,
                        Integer width, Integer height, long size, int revision, int comments,
                        Map<String, Integer> reactions, String myReaction, boolean editable, boolean favorite, boolean deletable) {}

    /**
     * Filtres du fil. {@code year} : année civile de la photo ; {@code until} : mois « AAAA-MM » à partir duquel le fil
     * commence (vers le passé) ; {@code favorite} : seulement les favoris de la personne connectée.
     */
    public record Filter(Integer season, String album, String uploader, String kind, String q, boolean favorite,
                         String until) {}

    /** Mois « AAAA-MM » et nombre de photos, pour le défilement par date. */
    public record Month(String month, int count) {}

    /** Souvenir : photos prises ces jours-ci, il y a {@code yearsAgo} ans. */
    public record Memory(int yearsAgo, List<Photo> photos) {}

    /** Ce que disent les noms des dossiers d'un fichier : année civile, saison (année de début), activité. */
    public record Classified(Integer year, Integer season, String album) {}

    public record Page(List<Photo> items, int total) {}

    /** Dernière photo d'une tranche du fil (date, identifiant) : la tranche suivante commence juste après elle. */
    public record Cursor(LocalDateTime before, long beforeId) {}

    public record Album(int seasonYear, String album, Long eventId, int count) {}

    public record Uploader(String username, String name, int count) {}

    public record Facets(List<Album> albums, List<Uploader> uploaders) {}

    /** {@code duplicate} : ce contenu était déjà dans la galerie, rien n'a été déposé. */
    public record Upload(Photo photo, boolean duplicate) {}

    public record Config(boolean enabled, long maxBytes, long maxVideoBytes, List<String> emojis) {}

    public record Event(long id, String name) {}

    /** Saison et ses activités, proposées au dépôt et dans la fiche d'une photo. */
    public record Target(int seasonYear, List<Event> events) {}

    /**
     * Écarts entre SharePoint et la galerie : fichiers à ajouter à l'index, photos dont le fichier n'existe plus, photos
     * à mettre à jour (photo relue dont le classement ne correspond plus à ses dossiers, fichier modifié dans SharePoint).
     */
    public record RescanPreview(int toAdd, int toRemove, int toUpdate) {}

    public record RescanResult(int added, int removed, int updated) {}

    /** Classement d'un fichier trouvé dans SharePoint. */
    private record Placement(int seasonYear, Long eventId, String album, LocalDateTime takenAt) {}

    private record EventRef(long id, String name, int seasonYear, Integer dateYear) {}

    private record Reclass(long id, Placement placement) {}

    /** {@code sizes} : photos dont le fichier a changé de taille dans SharePoint (identifiant → nouvelle taille). */
    private record RescanPlan(List<PhotoStore.Found> toAdd, List<Long> toRemove, List<Reclass> toUpdate, Map<Long, Long> sizes) {

        /** Photos à mettre à jour : reclassées, ou dont le fichier a été modifié dans SharePoint. */
        int updates() {
            java.util.Set<Long> ids = new java.util.HashSet<>(sizes.keySet());
            toUpdate.forEach(change -> ids.add(change.id()));
            return ids.size();
        }
    }

    /** Fichier d'une photo, pour le relais de l'original. */
    public record FileInfo(String name, String contentType, long size) {}

    /** Ligne de l'index ({@code itemId} ne sort jamais du serveur). */
    record Row(long id, String itemId, String name, int seasonYear, Long eventId, String album, String kind, String caption,
               String contentType, String uploadedBy, String uploadedByName, LocalDateTime uploadedAt, LocalDateTime takenAt,
               Integer width, Integer height, long size, int revision) {}

    static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    static final long MAX_BYTES = 25L * 1024 * 1024;
    static final List<String> EMOJIS = List.of("👍", "❤️", "😂", "😮", "😢", "👏");
    static final String PHOTO = "PHOTO";
    static final String COLLAGE = "COLLAGE";
    static final String VIDEO = "VIDEO";
    /** Une vidéo traverse l'application en entier avant d'arriver dans SharePoint : au-delà, l'envoi durerait trop. */
    static final long MAX_VIDEO_BYTES = 100L * 1024 * 1024;
    /** Album des photos sans activité. */
    static final String OTHER = "Autre";
    static final int MAX_CAPTION = 200;
    static final int MAX_PAGE = 120;
    /** Dépôts par simple membre et par 24 heures. */
    static final int MEMBER_UPLOADS_PER_DAY = 200;
    static final String UPLOAD = "PHOTO_UPLOAD";
    /** Nombre maximal de fichiers lus par une relecture de SharePoint. */
    static final int SCAN_MAX = 5000;
    /** Fichiers absents de la relecture dont la disparition est vérifiée un par un (les autres attendent la relecture suivante). */
    private static final int MAX_REMOVAL_CHECKS = 300;
    static final int MAX_ZIP = 100;
    private static final int MEMORY_PHOTOS = 12;
    private static final int MAX_MEMORIES = 6;
    /** « 2024-2025 », « 2024–25 », « 2024/2025 » dans un nom de dossier. */
    private static final Pattern SEASON_TOKEN =
            Pattern.compile("(?<!\\d)((?:19|20)\\d{2})\\s*[-–—/_]\\s*((?:19|20)\\d{2}|\\d{2})(?!\\d)");
    private static final Pattern YEAR_TOKEN = Pattern.compile("(?<!\\d)((?:19|20)\\d{2})(?!\\d)");
    private static final Pattern ZIP_IDS = Pattern.compile("\\d{1,18}(,\\d{1,18}){0," + (MAX_ZIP - 1) + "}");
    private static final int FIRST_YEAR = 1950;
    private static final int MAX_FOLDER_NAME = 100;
    private static final int MAX_FILE_NAME = 120;
    private static final int MAX_QUERY = 100;
    private static final int MAX_DIMENSION = 100_000;

    private static final Logger log = LoggerFactory.getLogger(PhotoService.class);
    private static final String COLUMNS = "id, item_id, name, season_year, event_id, album, kind, caption, content_type, "
            + "uploaded_by, uploaded_by_name, uploaded_at, taken_at, width, height, size_bytes, revision";
    private static final Pattern FOLDER_SEPARATORS = Pattern.compile("[/\\\\]");
    private static final Pattern FOLDER_FORBIDDEN = Pattern.compile("[\"*:<>?|#%~$\\p{Cntrl}]");
    private static final Pattern FILE_FORBIDDEN = Pattern.compile("[\"*:<>?|#%/\\\\\\p{Cntrl}]");
    /** Noms refusés par SharePoint pour un dossier. */
    private static final Pattern RESERVED = Pattern.compile("(?i)(con|prn|aux|nul|com\\d|lpt\\d|forms|desktop\\.ini|\\.lock|_vti_.*)");

    private final JdbcTemplate jdbc;
    private final PhotoStore store;
    private final CurrentUserService currentUser;
    private final ActivityMonitor monitor;

    public PhotoService(JdbcTemplate jdbc, PhotoStore store, CurrentUserService currentUser, ActivityMonitor monitor) {
        this.jdbc = jdbc;
        this.store = store;
        this.currentUser = currentUser;
        this.monitor = monitor;
    }

    public Config config() {
        return new Config(store.enabled(), MAX_BYTES, MAX_VIDEO_BYTES, EMOJIS);
    }

    /**
     * Fil : de la plus récente à la plus ancienne ; lit l'index seul, sans appel au stockage. La suite se demande par
     * {@code after} (dernière photo reçue) : une photo déposée ou supprimée entre deux tranches ne décale pas la suivante.
     * {@code offset} ne sert que sans curseur (interface de la version précédente). {@code total} : toutes les photos
     * des filtres, pas seulement la suite.
     */
    public Page list(Filter filter, Cursor after, int offset, int limit) {
        List<Object> params = new ArrayList<>();
        String where = where(filter, params);
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM photos" + where, Integer.class, params.toArray());
        List<Object> pageParams = new ArrayList<>(params);
        if (after != null) {
            // Même ordre que le tri ; écrit sans comparaison de lignes, pour H2 comme pour PostgreSQL
            where += " AND (taken_at < ? OR (taken_at = ? AND id < ?))";
            Timestamp before = Timestamp.valueOf(after.before());
            pageParams.add(before);
            pageParams.add(before);
            pageParams.add(after.beforeId());
        }
        pageParams.add(Math.max(1, Math.min(limit, MAX_PAGE)));
        pageParams.add(after != null ? 0 : Math.max(0, offset));
        List<Row> rows = jdbc.query("SELECT " + COLUMNS + " FROM photos" + where + " ORDER BY taken_at DESC, id DESC LIMIT ? OFFSET ?",
                (rs, n) -> row(rs), pageParams.toArray());
        return new Page(photos(rows), total == null ? 0 : total);
    }

    /** Curseur reçu du navigateur ({@code takenAt} et {@code id} de la dernière photo reçue) ; null sans curseur. */
    static Cursor cursor(String before, Long beforeId) {
        boolean noDate = before == null || before.isBlank();
        if (noDate && beforeId == null) {
            return null;
        }
        if (noDate || beforeId == null) {
            throw new IllegalArgumentException("Suite du fil : date et identifiant de la dernière photo attendus");
        }
        LocalDateTime date;
        try {
            date = LocalDateTime.parse(before.strip());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Suite du fil : date invalide");
        }
        if (date.getYear() < 1 || date.getYear() > 9999) {
            throw new IllegalArgumentException("Suite du fil : date invalide");
        }
        return new Cursor(date, beforeId);
    }

    /** Mois qui ont des photos (le plus récent d'abord), avec les mêmes filtres que le fil, sauf le mois de départ. */
    public List<Month> months(Filter filter) {
        List<Object> params = new ArrayList<>();
        String where = where(new Filter(filter.season(), filter.album(), filter.uploader(), filter.kind(), filter.q(),
                filter.favorite(), null), params);
        return jdbc.query("SELECT EXTRACT(YEAR FROM taken_at) AS y, EXTRACT(MONTH FROM taken_at) AS m, COUNT(*) AS n FROM photos" + where
                + " GROUP BY EXTRACT(YEAR FROM taken_at), EXTRACT(MONTH FROM taken_at) ORDER BY 1 DESC, 2 DESC",
                (rs, n) -> new Month(String.format("%04d-%02d", rs.getInt("y"), rs.getInt("m")), rs.getInt("n")), params.toArray());
    }

    private String where(Filter filter, List<Object> params) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (filter.season() != null) {
            where.append(" AND season_year = ?");
            params.add(filter.season());
        }
        if (filter.until() != null && !filter.until().isBlank()) {
            YearMonth month;
            try {
                month = YearMonth.parse(filter.until().strip());
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException("Mois invalide (attendu : AAAA-MM)");
            }
            if (month.getYear() < 1900 || month.getYear() > 2200) {
                throw new IllegalArgumentException("Mois invalide (attendu : AAAA-MM)");
            }
            where.append(" AND taken_at < ?");
            params.add(Timestamp.valueOf(month.plusMonths(1).atDay(1).atStartOfDay()));
        }
        if (filter.album() != null && !filter.album().isBlank()) {
            where.append(" AND album = ?");
            params.add(filter.album());
        }
        if (filter.uploader() != null && !filter.uploader().isBlank()) {
            where.append(" AND uploaded_by = ?");
            params.add(filter.uploader().strip().toLowerCase(Locale.ROOT));
        }
        if (filter.kind() != null && !filter.kind().isBlank()) {
            where.append(" AND kind = ?");
            params.add(filter.kind());
        }
        if (filter.favorite()) {
            String user = favoritesUser();
            if (user == null) {
                where.append(" AND 1 = 0");
            } else {
                where.append(" AND id IN (SELECT photo_id FROM photo_favorites WHERE username = ?)");
                params.add(user);
            }
        }
        String text = filter.q() == null ? "" : filter.q().strip().toLowerCase(Locale.ROOT);
        if (!text.isEmpty()) {
            if (text.length() > MAX_QUERY) {
                text = text.substring(0, MAX_QUERY);
            }
            // « ! » échappe les jokers : le texte cherché est pris au pied de la lettre
            String pattern = "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            where.append(" AND (LOWER(album) LIKE ? ESCAPE '!' OR LOWER(caption) LIKE ? ESCAPE '!'"
                    + " OR LOWER(uploaded_by_name) LIKE ? ESCAPE '!')");
            params.add(pattern);
            params.add(pattern);
            params.add(pattern);
        }
        return where.toString();
    }

    /** Albums (saison et activité) et déposants présents dans la galerie, pour les filtres. */
    public Facets facets() {
        List<Album> albums = jdbc.query("SELECT season_year, album, MAX(event_id) AS event_id, COUNT(*) AS n FROM photos "
                + "GROUP BY season_year, album ORDER BY season_year DESC, album",
                (rs, n) -> new Album(rs.getInt("season_year"), rs.getString("album"), nullableLong(rs, "event_id"), rs.getInt("n")));
        List<Uploader> uploaders = jdbc.query("SELECT uploaded_by, MAX(uploaded_by_name) AS name, COUNT(*) AS n FROM photos "
                + "WHERE uploaded_by IS NOT NULL GROUP BY uploaded_by ORDER BY name",
                (rs, n) -> new Uploader(rs.getString("uploaded_by"), rs.getString("name"), rs.getInt("n")));
        return new Facets(albums, uploaders);
    }

    /**
     * Compte dont les favoris sont montrés : celui de la personne connectée. En « Vue comme une personne », aucun (les
     * favoris sont personnels : l'administrateur ne voit pas ceux de la personne regardée).
     */
    private String favoritesUser() {
        return currentUser.viewAs() != null ? null : username(currentUser.current());
    }

    /** Ajoute la photo aux favoris de la personne connectée, ou l'en retire. */
    public Photo favorite(long id, boolean favorite) {
        require(id);
        String user = favoritesUser();
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Favoris indisponibles en « Vue comme »");
        }
        if (favorite) {
            jdbc.update("INSERT INTO photo_favorites (photo_id, username, created_at) SELECT ?, ?, ? FROM (VALUES (1)) AS one(x) "
                    + "WHERE NOT EXISTS (SELECT 1 FROM photo_favorites WHERE photo_id = ? AND username = ?)",
                    id, user, Timestamp.valueOf(now()), id, user);
        } else {
            jdbc.update("DELETE FROM photo_favorites WHERE photo_id = ? AND username = ?", id, user);
        }
        return get(id);
    }

    /**
     * Souvenirs : photos prises ces jours-ci (à trois jours près) les années précédentes, de la plus proche à la plus
     * lointaine. Les collages et les photos dont seule l'année est connue n'en font pas partie.
     */
    public List<Memory> memories() {
        LocalDate today = LocalDate.now(PARIS);
        Timestamp oldest = jdbc.queryForObject("SELECT MIN(taken_at) FROM photos", Timestamp.class);
        if (oldest == null) {
            return List.of();
        }
        List<Memory> memories = new ArrayList<>();
        int span = Math.min(80, today.getYear() - oldest.toLocalDateTime().getYear());
        for (int years = 1; years <= span && memories.size() < MAX_MEMORIES; years++) {
            LocalDate day = today.minusYears(years);
            // Les dates « année seule » (1er d'un mois à minuit, parfois des centaines) sont écartées par la requête :
            // elles ne doivent pas occuper la limite à la place des vraies photos du jour
            List<Row> rows = jdbc.query("SELECT " + COLUMNS + " FROM photos WHERE taken_at >= ? AND taken_at < ? AND kind = ? "
                    + "AND NOT (EXTRACT(DAY FROM taken_at) = 1 AND EXTRACT(HOUR FROM taken_at) = 0 AND EXTRACT(MINUTE FROM taken_at) = 0 "
                    + "AND EXTRACT(SECOND FROM taken_at) = 0) ORDER BY taken_at, id LIMIT ?", (rs, n) -> row(rs),
                    Timestamp.valueOf(day.minusDays(3).atStartOfDay()), Timestamp.valueOf(day.plusDays(4).atStartOfDay()), PHOTO,
                    MEMORY_PHOTOS);
            List<Row> dated = rows.stream().filter(r -> !yearOnly(r.takenAt())).toList();
            if (!dated.isEmpty()) {
                memories.add(new Memory(years, photos(dated)));
            }
        }
        return memories;
    }

    /** Date posée par la relecture quand seule l'année (ou la saison) est connue : le premier d'un mois, à minuit. */
    static boolean yearOnly(LocalDateTime takenAt) {
        return takenAt.getDayOfMonth() == 1 && takenAt.toLocalTime().equals(java.time.LocalTime.MIDNIGHT);
    }

    // ---------------------------------------------------------------- téléchargement de plusieurs photos

    /** Photos d'une archive, dans l'ordre demandé ({@code ids} : identifiants séparés par des virgules, 100 au plus). */
    List<Row> zipRows(String ids) {
        if (ids == null || !ZIP_IDS.matcher(ids).matches()) {
            throw new IllegalArgumentException("Sélection invalide : 1 à " + MAX_ZIP + " photos");
        }
        List<Long> wanted = java.util.Arrays.stream(ids.split(",")).map(Long::valueOf).distinct().toList();
        Map<Long, Row> found = new HashMap<>();
        jdbc.query("SELECT " + COLUMNS + " FROM photos WHERE id IN (" + "?,".repeat(wanted.size() - 1) + "?)", rs -> {
            Row row = row(rs);
            found.put(row.id(), row);
        }, wanted.toArray());
        if (found.size() != wanted.size()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Photo introuvable");
        }
        return wanted.stream().map(found::get).toList();
    }

    /**
     * Écrit l'archive zip des originaux, un fichier après l'autre (rien n'est gardé en mémoire). Un fichier illisible dans
     * SharePoint n'interrompt pas l'archive : il est cité dans « Photos non incluses.txt ».
     */
    void writeZip(List<Row> rows, OutputStream out) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(out, java.nio.charset.StandardCharsets.UTF_8)) {
            // Des images déjà compressées : les compresser de nouveau ne ferait que ralentir
            zip.setLevel(java.util.zip.Deflater.NO_COMPRESSION);
            java.util.Set<String> used = new java.util.HashSet<>();
            List<String> missing = new ArrayList<>();
            IOException[] gone = {null};
            for (Row row : rows) {
                String name = row.name();
                for (int n = 2; !used.add(name.toLowerCase(Locale.ROOT)); n++) {
                    int dot = row.name().lastIndexOf('.');
                    name = dot <= 0 ? row.name() + " (" + n + ")" : row.name().substring(0, dot) + " (" + n + ")" + row.name().substring(dot);
                }
                String entryName = name;
                // L'entrée n'est ouverte qu'au premier octet reçu : un fichier illisible ne laisse pas d'entrée vide
                boolean[] opened = {false};
                OutputStream entry = new OutputStream() {
                    @Override
                    public void write(int b) throws IOException {
                        write(new byte[]{(byte) b}, 0, 1);
                    }

                    @Override
                    public void write(byte[] bytes, int off, int len) throws IOException {
                        try {
                            if (!opened[0]) {
                                zip.putNextEntry(new ZipEntry(entryName));
                                opened[0] = true;
                            }
                            zip.write(bytes, off, len);
                        } catch (IOException e) {
                            gone[0] = e;
                            throw e;
                        }
                    }
                };
                try {
                    store.content(row.itemId(), entry);
                } catch (PhotoStoreException e) {
                    if (gone[0] != null) {
                        // Le téléchargement a été abandonné : inutile de lire les fichiers suivants
                        throw gone[0];
                    }
                    missing.add(entryName);
                }
                if (opened[0]) {
                    zip.closeEntry();
                } else if (!missing.contains(entryName)) {
                    missing.add(entryName);
                }
            }
            if (!missing.isEmpty()) {
                zip.putNextEntry(new ZipEntry("Photos non incluses.txt"));
                zip.write(("Ces photos n'ont pas pu être lues dans SharePoint (entièrement ou en partie) :\r\n"
                        + String.join("\r\n", missing) + "\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
    }

    /** Saisons (la plus récente d'abord) et leurs activités dans l'ordre du planning. */
    public List<Target> targets() {
        Map<Integer, List<Event>> bySeason = new LinkedHashMap<>();
        jdbc.query("SELECT s.start_year, e.id, e.name FROM seasons s LEFT JOIN association_events e ON e.season_id = s.id "
                + "ORDER BY s.start_year DESC, e.datej, e.name", rs -> {
            List<Event> events = bySeason.computeIfAbsent(rs.getInt("start_year"), k -> new ArrayList<>());
            long id = rs.getLong("id");
            if (!rs.wasNull()) {
                events.add(new Event(id, rs.getString("name")));
            }
        });
        return bySeason.entrySet().stream().map(e -> new Target(e.getKey(), e.getValue())).toList();
    }

    public Photo get(long id) {
        return photos(List.of(require(id))).get(0);
    }

    /**
     * Dépôt d'une photo dans le dossier de sa saison et de son activité. Le type est reconnu par la signature du contenu ;
     * un contenu déjà présent dans la galerie n'est pas déposé une seconde fois.
     */
    public Upload upload(MultipartFile file, int seasonYear, Long eventId, String caption, LocalDateTime takenAt,
                         Integer width, Integer height, String kind) {
        requireEnabled();
        String type = checkedType(file, true);
        boolean video = ImageSignature.isVideo(type);
        // Le genre « vidéo » vient du contenu, jamais de la demande
        String kindValue = kind == null || kind.isBlank() ? (video ? VIDEO : PHOTO) : kind;
        if (video ? !VIDEO.equals(kindValue) : !PHOTO.equals(kindValue) && !COLLAGE.equals(kindValue)) {
            throw new IllegalArgumentException(video ? "Un collage est une image, pas une vidéo" : "Type de photo inconnu");
        }
        String text = caption(caption);
        String album = album(seasonYear, eventId);
        String hash = sha256(file);
        List<Row> same = sameContent(hash);
        if (!same.isEmpty()) {
            return new Upload(photos(same).get(0), true);
        }
        CurrentUser me = currentUser.current();
        String username = username(me);
        boolean limited = monitor.monitored(me);
        if (limited && monitor.count(username, UPLOAD, Duration.ofHours(24)) >= MEMBER_UPLOADS_PER_DAY) {
            monitor.alert(username, ActivityMonitor.Signal.PHOTOS, "limite de " + MEMBER_UPLOADS_PER_DAY + " photos déposées en 24 heures atteinte");
            throw new IllegalArgumentException("Vous avez déjà déposé " + MEMBER_UPLOADS_PER_DAY + " photos en 24 heures : réessayez demain");
        }
        PhotoStore.Stored stored;
        try (InputStream in = file.getInputStream()) {
            stored = store.put(folders(seasonYear, album), fileName(file.getOriginalFilename(), type), type, in, file.getSize());
        } catch (IOException e) {
            throw new IllegalArgumentException("Lecture du fichier envoyé impossible");
        }
        LocalDateTime now = now();
        LocalDateTime taken = takenAt == null || takenAt.isAfter(now) ? now : takenAt.withNano(0);
        long id;
        try {
            KeyHolder keys = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement("INSERT INTO photos (item_id, name, season_year, event_id, album, kind, "
                        + "caption, content_type, uploaded_by, uploaded_by_name, uploaded_at, taken_at, width, height, size_bytes, "
                        + "content_hash) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[]{"id"});
                ps.setString(1, stored.itemId());
                ps.setString(2, stored.name());
                ps.setInt(3, seasonYear);
                ps.setObject(4, eventId, Types.BIGINT);
                ps.setString(5, album);
                ps.setString(6, kindValue);
                ps.setString(7, text);
                ps.setString(8, type);
                ps.setString(9, username);
                ps.setString(10, displayName(me, username));
                ps.setTimestamp(11, Timestamp.valueOf(now));
                ps.setTimestamp(12, Timestamp.valueOf(taken));
                ps.setObject(13, dimension(width), Types.INTEGER);
                ps.setObject(14, dimension(height), Types.INTEGER);
                ps.setLong(15, stored.size());
                ps.setString(16, hash);
                return ps;
            }, keys);
            id = keys.getKey().longValue();
        } catch (RuntimeException e) {
            // Pas de fichier dans SharePoint sans ligne dans l'index : il serait invisible dans la galerie
            deleteQuietly(stored.itemId());
            throw e;
        }
        // Le même fichier déposé au même instant par quelqu'un d'autre passe aussi le contrôle du début : des deux lignes,
        // la plus récente se retire. Fichier d'abord, comme pour une suppression : si SharePoint refuse, la photo reste
        // entière (en double) plutôt qu'une ligne sans fichier.
        List<Row> first = sameContent(hash);
        if (!first.isEmpty() && first.get(0).id() != id) {
            try {
                store.delete(stored.itemId());
                jdbc.update("DELETE FROM photos WHERE id = ?", id);
                return new Upload(photos(first).get(0), true);
            } catch (RuntimeException e) {
                log.warn("Photo {} déposée en double (même contenu que la photo {}) et son retrait a échoué : {}", id,
                        first.get(0).id(), e.getMessage());
            }
        }
        if (limited) {
            monitor.record(username, UPLOAD, 1);
        }
        return new Upload(get(id), false);
    }

    /**
     * Plus ancienne photo de la galerie qui a ce contenu. Une photo relue dans SharePoint n'en fait jamais partie (son
     * empreinte, « scan:… », n'est pas celle de son contenu).
     */
    private List<Row> sameContent(String hash) {
        return jdbc.query("SELECT " + COLUMNS + " FROM photos WHERE content_hash = ? ORDER BY id LIMIT 1", (rs, n) -> row(rs), hash);
    }

    // ---------------------------------------------------------------- relecture de SharePoint (bureau)

    /** Ce que la relecture ferait, sans rien changer : à montrer avant de confirmer. */
    public RescanPreview rescanPreview() {
        RescanPlan plan = rescanPlan();
        return new RescanPreview(plan.toAdd().size(), plan.toRemove().size(), plan.updates());
    }

    /**
     * Aligne la galerie sur SharePoint : les images déposées directement dans SharePoint entrent dans l'index (sans
     * déposant connu : seul le bureau les modifie), classées d'après les noms de leurs dossiers ; les photos dont le fichier
     * n'existe plus en sortent ; les photos déjà relues sont reclassées si leurs dossiers disent autre chose.
     */
    public RescanResult rescan() {
        RescanPlan plan = rescanPlan();
        List<EventRef> events = events();
        LocalDateTime now = now();
        int added = 0;
        for (PhotoStore.Found found : plan.toAdd()) {
            added += index(found, place(found, events, now), now);
        }
        for (Long id : plan.toRemove()) {
            jdbc.update("DELETE FROM photos WHERE id = ?", id);
        }
        for (Reclass change : plan.toUpdate()) {
            Placement p = change.placement();
            jdbc.update("UPDATE photos SET season_year = ?, event_id = ?, album = ?, taken_at = ? WHERE id = ?",
                    p.seasonYear(), p.eventId(), p.album(), Timestamp.valueOf(p.takenAt()), change.id());
        }
        // Fichier modifié dans SharePoint : la révision change aussi, pour que les navigateurs redemandent les images
        plan.sizes().forEach((id, size) -> jdbc.update("UPDATE photos SET size_bytes = ?, revision = revision + 1 WHERE id = ?", size, id));
        if (added > 0 || !plan.toRemove().isEmpty() || plan.updates() > 0) {
            log.info("Relecture des photos SharePoint par {} : {} ajoutée(s), {} retirée(s), {} mise(s) à jour",
                    username(currentUser.current()), added, plan.toRemove().size(), plan.updates());
        }
        return new RescanResult(added, plan.toRemove().size(), plan.updates());
    }

    private RescanPlan rescanPlan() {
        requireEnabled();
        List<PhotoStore.Found> found = store.scan(SCAN_MAX);
        record Indexed(long id, String itemId, int seasonYear, Long eventId, String album, LocalDateTime takenAt, boolean scanned, long size) {}
        Map<String, Indexed> indexed = new LinkedHashMap<>();
        jdbc.query("SELECT id, item_id, season_year, event_id, album, taken_at, uploaded_by, content_hash, size_bytes FROM photos ORDER BY id", rs -> {
            indexed.put(rs.getString("item_id"), new Indexed(rs.getLong("id"), rs.getString("item_id"), rs.getInt("season_year"),
                    nullableLong(rs, "event_id"), rs.getString("album"), rs.getTimestamp("taken_at").toLocalDateTime(),
                    rs.getString("uploaded_by") == null && rs.getString("content_hash").startsWith("scan:"), rs.getLong("size_bytes")));
        });
        List<EventRef> events = events();
        LocalDateTime now = now();
        List<PhotoStore.Found> toAdd = new ArrayList<>();
        List<Reclass> toUpdate = new ArrayList<>();
        Map<Long, Long> sizes = new LinkedHashMap<>();
        java.util.Set<String> present = new java.util.HashSet<>();
        for (PhotoStore.Found f : found) {
            present.add(f.itemId());
            Indexed row = indexed.get(f.itemId());
            if (row != null && f.size() > 0 && f.size() != row.size()) {
                // Fichier modifié directement dans SharePoint : la taille sert à la lecture par plages d'octets
                sizes.put(row.id(), f.size());
            }
            if (row == null) {
                if (ImageSignature.fromName(f.name()).isPresent()) {
                    toAdd.add(f);
                }
            } else if (row.scanned()) {
                // Photo venue d'une relecture : son classement suit ses dossiers. La date n'est reprise que si elle
                // contredit l'année du dossier (une date corrigée dans la fiche est gardée).
                Placement p = place(f, events, now);
                Integer year = classify(f.folders()).year();
                LocalDateTime taken = year != null && row.takenAt().getYear() != p.takenAt().getYear() ? p.takenAt() : row.takenAt();
                if (p.seasonYear() != row.seasonYear() || !java.util.Objects.equals(p.eventId(), row.eventId())
                        || !p.album().equals(row.album()) || !taken.equals(row.takenAt())) {
                    toUpdate.add(new Reclass(row.id(), new Placement(p.seasonYear(), p.eventId(), p.album(), taken)));
                }
            }
        }
        // Rien n'est retiré quand SharePoint ne montre aucun fichier (dossier invisible pour ce compte) ou quand la lecture
        // a été arrêtée à sa limite. Sinon chaque fichier absent est vérifié : déplacé hors du dossier des photos (ou resté
        // dans un ancien dossier des photos), il existe encore et reste dans la galerie.
        // Au-delà de MAX_REMOVAL_CHECKS fichiers absents (ancien dossier des photos), un lot est vérifié par relecture ; le
        // lot avance d'heure en heure (l'aperçu et l'application d'une même relecture voient le même), tous y passent.
        List<Long> toRemove = new ArrayList<>();
        if (!found.isEmpty() && found.size() < SCAN_MAX) {
            List<Indexed> missing = indexed.values().stream().filter(row -> !present.contains(row.itemId())).toList();
            int start = removalStart(missing.size(), java.time.Instant.now().getEpochSecond() / 3600);
            for (int i = 0; i < Math.min(missing.size(), MAX_REMOVAL_CHECKS); i++) {
                Indexed row = missing.get((start + i) % missing.size());
                if (!store.exists(row.itemId())) {
                    toRemove.add(row.id());
                }
            }
        }
        return new RescanPlan(toAdd, toRemove, toUpdate, sizes);
    }

    private List<EventRef> events() {
        return jdbc.query("SELECT e.id, e.name, s.start_year, e.datej FROM association_events e JOIN seasons s ON s.id = e.season_id "
                + "ORDER BY s.start_year DESC, e.id", (rs, n) -> new EventRef(rs.getLong("id"), rs.getString("name"), rs.getInt("start_year"),
                rs.getDate("datej") == null ? null : rs.getDate("datej").toLocalDate().getYear()));
    }

    /**
     * Année, saison et activité d'après les noms des dossiers, où que soit l'année : « 2024/Fête des fleurs »,
     * « Fête des fleurs/2024 », « Fête des fleurs 2024 », « 2024-2025/AG ». L'activité est le premier dossier qui porte un
     * nom (une fois l'année retirée) ; un nombre de plus de quatre chiffres ou hors de 1950 – l'an prochain n'est pas une année.
     */
    static Classified classify(List<String> folders) {
        Integer year = null;
        Integer season = null;
        String album = null;
        int maxYear = LocalDate.now(PARIS).getYear() + 1;
        for (String raw : folders == null ? List.<String>of() : folders) {
            String name = raw == null ? "" : raw.strip();
            boolean dated = false;
            java.util.regex.Matcher m = SEASON_TOKEN.matcher(name);
            if (m.find()) {
                int first = Integer.parseInt(m.group(1));
                int second = Integer.parseInt(m.group(2));
                if (m.group(2).length() == 2) {
                    second += first - first % 100;
                    second += second < first ? 100 : 0;
                }
                if (second == first + 1 && first >= FIRST_YEAR && first <= maxYear) {
                    season = season == null ? Integer.valueOf(first) : season;
                    name = name.substring(0, m.start()) + " " + name.substring(m.end());
                    dated = true;
                }
            }
            if (!dated) {
                m = YEAR_TOKEN.matcher(name);
                if (m.find()) {
                    int value = Integer.parseInt(m.group(1));
                    if (value >= FIRST_YEAR && value <= maxYear) {
                        year = year == null ? Integer.valueOf(value) : year;
                        name = name.substring(0, m.start()) + " " + name.substring(m.end());
                    }
                }
            }
            name = name.replaceAll("\\s+", " ").replaceAll("^[\\s\\-–—_.,()]+|[\\s\\-–—_.,()]+$", "");
            if (album == null && name.codePoints().anyMatch(Character::isLetter)) {
                album = name.length() > 255 ? name.substring(0, 255) : name;
            }
        }
        return new Classified(year, season, album);
    }

    /**
     * Classement d'un fichier trouvé dans SharePoint. L'activité du planning est reconnue par son nom (dans la saison ou
     * l'année indiquée) ; sans saison dans les dossiers, celle de l'activité reconnue, sinon celle de la date. Si l'année
     * du dossier n'est pas celle de la date du fichier (photos copiées plus tard), la date devient le 1er janvier de cette
     * année, affichée comme une année seule.
     */
    private Placement place(PhotoStore.Found found, List<EventRef> events, LocalDateTime now) {
        LocalDateTime date = found.modifiedAt() == null ? now : LocalDateTime.ofInstant(found.modifiedAt(), PARIS).withNano(0);
        LocalDateTime fileDate = date.isAfter(now) ? now : date;
        Classified named = classify(found.folders());
        EventRef match = null;
        // 1. Un dossier qui porte exactement le nom d'une activité (celui que l'application crée) : l'année ou la
        //    parenthèse que ce nom contient ne sont pas à interpréter ; l'année et la saison viennent des autres dossiers.
        List<String> folders = found.folders() == null ? List.of() : found.folders();
        for (int i = 0; i < folders.size() && match == null; i++) {
            String raw = folders.get(i) == null ? "" : folders.get(i).strip();
            if (raw.isEmpty()) {
                continue;
            }
            List<String> others = new ArrayList<>(folders);
            others.remove(i);
            Classified rest = classify(others);
            match = findEvent(events, raw, rest.season(), knownYear(rest.year(), fileDate, now), seasonOf(fileDate));
            if (match != null) {
                named = new Classified(rest.year(), rest.season(), match.name());
            }
        }
        Classified c = named;
        Integer year = knownYear(c.year(), fileDate, now);
        Integer season = c.season();
        // 2. Sinon le premier dossier nommé, une fois l'année retirée (« Fête des fleurs 2024 »)
        if (match == null && c.album() != null) {
            match = findEvent(events, folderName(c.album()), season, year, seasonOf(fileDate));
        }
        String album = c.album() == null ? OTHER : c.album();
        Long eventId = null;
        if (match != null) {
            eventId = match.id();
            album = match.name();
            season = match.seasonYear();
        }
        if (season == null) {
            season = year == null || year == fileDate.getYear() ? seasonOf(fileDate) : year - 1;
        }
        LocalDateTime taken = fileDate;
        if (year != null && year != fileDate.getYear()) {
            taken = LocalDateTime.of(year, 1, 1, 0, 0);
        } else if (year == null && c.season() != null && seasonOf(fileDate) != season) {
            // Date du fichier hors de la saison du dossier : une date dans cette saison, affichée comme une année seule
            LocalDateTime january = LocalDateTime.of(season + 1, 1, 1, 0, 0);
            LocalDateTime september = LocalDateTime.of(season, 9, 1, 0, 0);
            taken = !january.isAfter(now) ? january : !september.isAfter(now) ? september : fileDate;
        }
        return new Placement(season, eventId, album, taken);
    }

    /** Premier des fichiers absents à vérifier au tour {@code turn} : le lot avance d'une longueur de lot à chaque tour. */
    static int removalStart(int missing, long turn) {
        return missing <= MAX_REMOVAL_CHECKS ? 0 : (int) Math.floorMod(turn * MAX_REMOVAL_CHECKS, (long) missing);
    }

    /** Année lue dans les dossiers, ignorée si elle est dans le futur (ce n'est pas celle des photos). */
    private static Integer knownYear(Integer year, LocalDateTime fileDate, LocalDateTime now) {
        return year != null && year != fileDate.getYear() && LocalDateTime.of(year, 1, 1, 0, 0).isAfter(now) ? null : year;
    }

    /**
     * Activité du planning dont le dossier porte ce nom, dans la saison indiquée, sinon autour de l'année indiquée (de
     * préférence celle de sa date), sinon dans la saison de la date du fichier.
     */
    private static EventRef findEvent(List<EventRef> events, String key, Integer season, Integer year, int dateSeason) {
        EventRef match = null;
        for (EventRef e : events) {
            if (!folderName(e.name()).equalsIgnoreCase(key)) {
                continue;
            }
            boolean fits = season != null ? e.seasonYear() == season
                    : year != null ? java.util.Objects.equals(e.dateYear(), year) || e.seasonYear() == year - 1 || e.seasonYear() == year
                    : e.seasonYear() == dateSeason;
            boolean exact = season != null || year == null || java.util.Objects.equals(e.dateYear(), year);
            if (fits && (match == null || exact)) {
                match = e;
                if (exact) {
                    break;
                }
            }
        }
        return match;
    }

    /** Saison (année de début) d'une date : d'août à juillet. */
    private static int seasonOf(LocalDateTime date) {
        return date.getMonthValue() >= 8 ? date.getYear() : date.getYear() - 1;
    }

    /** Ajoute à l'index un fichier trouvé dans SharePoint (sans déposant : seul le bureau le modifie). */
    private int index(PhotoStore.Found found, Placement p, LocalDateTime now) {
        String by = found.modifiedBy() == null || found.modifiedBy().isBlank() ? "SharePoint" : found.modifiedBy().strip();
        // Le contenu n'est pas lu : l'empreinte est remplacée par un repère propre au fichier
        String mark = "scan:" + found.itemId();
        String type = ImageSignature.fromName(found.name()).orElse(ImageSignature.JPEG);
        return jdbc.update("INSERT INTO photos (item_id, name, season_year, event_id, album, kind, caption, content_type, uploaded_by, "
                + "uploaded_by_name, uploaded_at, taken_at, size_bytes, content_hash) SELECT ?, ?, ?, ?, ?, ?, '', ?, NULL, ?, ?, ?, ?, ? "
                + "FROM (VALUES (1)) AS one(x) WHERE NOT EXISTS (SELECT 1 FROM photos WHERE item_id = ?)",
                found.itemId(), found.name().length() > 255 ? found.name().substring(0, 255) : found.name(), p.seasonYear(), p.eventId(),
                p.album(), ImageSignature.isVideo(type) ? VIDEO : PHOTO, type, by.length() > 255 ? by.substring(0, 255) : by,
                Timestamp.valueOf(now), Timestamp.valueOf(p.takenAt()), found.size(), mark.length() > 64 ? mark.substring(0, 64) : mark,
                found.itemId());
    }

    /**
     * Fiche d'une photo (déposant ou bureau) : légende, saison et activité, date. Changer de saison ou d'activité déplace
     * le fichier dans le dossier correspondant ; si SharePoint refuse, rien ne change.
     */
    public Photo update(long id, String caption, Integer seasonYear, Long eventId, LocalDateTime takenAt) {
        return update(id, caption, seasonYear, eventId, takenAt, true);
    }

    /**
     * @param keepAlbum sans activité choisie, garder l'album d'une activité supprimée depuis le dépôt (sinon : « Autre »)
     */
    public Photo update(long id, String caption, Integer seasonYear, Long eventId, LocalDateTime takenAt, boolean keepAlbum) {
        Row row = requireEditable(id);
        String text = caption(caption);
        int season = seasonYear == null ? row.seasonYear() : seasonYear;
        boolean sameAlbum = season == row.seasonYear() && java.util.Objects.equals(eventId, row.eventId())
                && (eventId != null || keepAlbum);
        // Activité supprimée depuis le dépôt : l'album garde son nom tant qu'on n'en choisit pas un autre
        String album = sameAlbum ? row.album() : album(season, eventId);
        LocalDateTime taken = takenAt == null ? row.takenAt() : takenAt.withNano(0);
        if (taken.isAfter(now())) {
            throw new IllegalArgumentException("La date de la photo ne peut pas être dans le futur");
        }
        String name = row.name();
        if (season != row.seasonYear() || !folderName(album).equals(folderName(row.album()))) {
            String moved = store.move(row.itemId(), folders(season, album));
            name = moved == null || moved.isBlank() ? name : moved;
        }
        jdbc.update("UPDATE photos SET caption = ?, season_year = ?, event_id = ?, album = ?, taken_at = ?, name = ? WHERE id = ?",
                text, season, eventId, album, Timestamp.valueOf(taken), name.length() > 255 ? name.substring(0, 255) : name, id);
        return get(id);
    }

    /**
     * Retouche (pivoter, recadrer) par le déposant ou le bureau : le contenu du fichier est remplacé, SharePoint en garde
     * la version précédente. La révision augmente : les images mises en cache par le navigateur changent d'adresse.
     */
    public Photo replaceContent(long id, MultipartFile file, Integer width, Integer height) {
        requireEnabled();
        Row row = requireEditable(id);
        if (VIDEO.equals(row.kind())) {
            throw new IllegalArgumentException("Une vidéo ne se retouche pas");
        }
        String type = checkedType(file, false);
        String hash = sha256(file);
        PhotoStore.Stored stored;
        try (InputStream in = file.getInputStream()) {
            stored = store.replace(row.itemId(), type, in, file.getSize());
        } catch (IOException e) {
            throw new IllegalArgumentException("Lecture du fichier envoyé impossible");
        }
        String name = row.name();
        if (!type.equals(row.contentType())) {
            // Le format a changé (PNG retouché en JPEG) : l'extension du fichier suit son contenu
            try {
                name = store.rename(row.itemId(), fileName(row.name().replaceFirst("\\.[A-Za-z0-9]{1,5}$", ""), type));
            } catch (RuntimeException e) {
                log.warn("Photo {} retouchée, mais son fichier n'a pas pu être renommé : {}", id, e.getMessage());
            }
        }
        jdbc.update("UPDATE photos SET name = ?, content_type = ?, size_bytes = ?, content_hash = ?, width = ?, height = ?, "
                + "revision = revision + 1 WHERE id = ?", name, type, stored.size(), hash, dimension(width), dimension(height), id);
        return get(id);
    }

    /**
     * Suppression réservée au bureau et aux administrateurs (pas au déposant, qui peut toujours modifier la fiche et
     * retoucher sa photo) : le fichier part à la corbeille de SharePoint, puis l'index est mis à jour.
     */
    public void delete(long id) {
        Row row = require(id);
        if (!currentUser.current().bureau()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Seul le bureau supprime une photo");
        }
        store.delete(row.itemId());
        jdbc.update("DELETE FROM photos WHERE id = ?", id);
    }

    public void writeThumb(long id, PhotoStore.ThumbSize size, OutputStream out) {
        store.thumbnail(require(id).itemId(), size, out);
    }

    public FileInfo file(long id) {
        Row row = require(id);
        return new FileInfo(row.name(), row.contentType(), row.size());
    }

    /** Octets {@code from} à {@code to} compris de l'original ({@code to} absent : jusqu'à la fin). */
    public void writeContent(long id, long from, Long to, OutputStream out) {
        store.content(require(id).itemId(), from, to, out);
    }

    /**
     * Nom de dossier accepté par SharePoint pour une activité : caractères interdits retirés, {@code /} remplacé, ni
     * point ni espace en fin de nom, longueur bornée ; « Autre » s'il ne reste rien.
     */
    static String folderName(String eventName) {
        String name = eventName == null ? "" : eventName;
        name = FOLDER_SEPARATORS.matcher(name).replaceAll("_");
        name = FOLDER_FORBIDDEN.matcher(name).replaceAll("");
        name = name.replaceAll("\\s+", " ").strip();
        if (name.length() > MAX_FOLDER_NAME) {
            name = name.substring(0, MAX_FOLDER_NAME);
        }
        name = name.replaceAll("[. ]+$", "").replaceAll("^[. ]+", "");
        if (name.isEmpty()) {
            return OTHER;
        }
        return RESERVED.matcher(name).matches() ? "Activité " + name : name;
    }

    static String seasonFolder(int seasonYear) {
        return seasonYear + "-" + (seasonYear + 1);
    }

    static List<String> folders(int seasonYear, String album) {
        return List.of(seasonFolder(seasonYear), folderName(album));
    }

    static LocalDateTime now() {
        return LocalDateTime.now(PARIS).withNano(0);
    }

    Row require(long id) {
        List<Row> rows = jdbc.query("SELECT " + COLUMNS + " FROM photos WHERE id = ?", (rs, n) -> row(rs), id);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Photo introuvable");
        }
        return rows.get(0);
    }

    Row requireEditable(long id) {
        Row row = require(id);
        if (!editable(row, currentUser.current())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Seuls le déposant et le bureau modifient une photo");
        }
        return row;
    }

    void requireEnabled() {
        if (!store.enabled()) {
            throw new PhotoStoreException(PhotoStoreException.Reason.DISABLED, "Bibliothèque SharePoint non configurée");
        }
    }

    /**
     * Type reconnu par la signature ; refuse un fichier vide, trop gros, ou qui n'est ni une image admise ni (si
     * {@code videoAllowed}) une vidéo admise.
     */
    String checkedType(MultipartFile file, boolean videoAllowed) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Le fichier est vide");
        }
        try (InputStream in = file.getInputStream()) {
            byte[] head = in.readNBytes(ImageSignature.HEAD_LENGTH);
            Optional<String> image = ImageSignature.detect(head);
            Optional<String> video = videoAllowed ? ImageSignature.detectVideo(head) : Optional.empty();
            if (image.isEmpty() && video.isEmpty()) {
                throw new IllegalArgumentException(videoAllowed
                        ? "Seules les images JPEG, PNG, WebP et les vidéos MP4, MOV, WebM sont acceptées"
                        : "Seules les images JPEG, PNG et WebP sont acceptées");
            }
            if (image.isPresent() && file.getSize() > MAX_BYTES) {
                throw new IllegalArgumentException("Photo trop volumineuse : 25 Mo au plus");
            }
            if (video.isPresent() && file.getSize() > MAX_VIDEO_BYTES) {
                throw new IllegalArgumentException("Vidéo trop volumineuse : 100 Mo au plus");
            }
            return image.orElseGet(video::get);
        } catch (IOException e) {
            throw new IllegalArgumentException("Lecture du fichier envoyé impossible");
        }
    }

    static String sha256(MultipartFile file) {
        try (InputStream in = file.getInputStream()) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            for (int read = in.read(buffer); read >= 0; read = in.read(buffer)) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException e) {
            throw new IllegalArgumentException("Lecture du fichier envoyé impossible");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static Integer dimension(Integer value) {
        return value == null || value < 1 || value > MAX_DIMENSION ? null : value;
    }

    static String caption(String caption) {
        String text = caption == null ? "" : caption.strip();
        if (text.length() > MAX_CAPTION) {
            throw new IllegalArgumentException("Légende : " + MAX_CAPTION + " caractères au plus");
        }
        return text;
    }

    /** Nom de l'album : celui de l'activité, qui doit appartenir à la saison, ou « Autre ». */
    String album(int seasonYear, Long eventId) {
        Integer seasons = jdbc.queryForObject("SELECT COUNT(*) FROM seasons WHERE start_year = ?", Integer.class, seasonYear);
        if (seasons == null || seasons == 0) {
            throw new IllegalArgumentException("Saison inconnue");
        }
        if (eventId == null) {
            return OTHER;
        }
        List<String> names = jdbc.queryForList("SELECT e.name FROM association_events e JOIN seasons s ON s.id = e.season_id "
                + "WHERE e.id = ? AND s.start_year = ?", String.class, eventId, seasonYear);
        if (names.isEmpty()) {
            throw new IllegalArgumentException("Activité inconnue pour cette saison");
        }
        return names.get(0);
    }

    /** Fiches complètes (réactions, nombre de commentaires, droit de modifier) des lignes données, dans le même ordre. */
    List<Photo> photos(List<Row> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        CurrentUser me = currentUser.current();
        String username = username(me);
        String in = "(" + "?,".repeat(rows.size() - 1) + "?)";
        Object[] ids = rows.stream().map(Row::id).toArray();
        Map<Long, Integer> comments = new HashMap<>();
        jdbc.query("SELECT photo_id, COUNT(*) AS n FROM photo_comments WHERE photo_id IN " + in + " GROUP BY photo_id",
                rs -> {
                    comments.put(rs.getLong("photo_id"), rs.getInt("n"));
                }, ids);
        Map<Long, Map<String, Integer>> reactions = new HashMap<>();
        Map<Long, String> mine = new HashMap<>();
        jdbc.query("SELECT photo_id, username, emoji FROM photo_reactions WHERE photo_id IN " + in, rs -> {
            long photo = rs.getLong("photo_id");
            reactions.computeIfAbsent(photo, k -> new HashMap<>()).merge(rs.getString("emoji"), 1, Integer::sum);
            if (rs.getString("username").equals(username)) {
                mine.put(photo, rs.getString("emoji"));
            }
        }, ids);
        java.util.Set<Long> favorites = new java.util.HashSet<>();
        String favoritesOf = favoritesUser();
        if (favoritesOf != null) {
            List<Object> args = new ArrayList<>(List.of(ids));
            args.add(favoritesOf);
            jdbc.query("SELECT photo_id FROM photo_favorites WHERE photo_id IN " + in + " AND username = ?", rs -> {
                favorites.add(rs.getLong("photo_id"));
            }, args.toArray());
        }
        List<Photo> photos = new ArrayList<>();
        for (Row r : rows) {
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (String emoji : EMOJIS) {
                Integer n = reactions.getOrDefault(r.id(), Map.of()).get(emoji);
                if (n != null) {
                    counts.put(emoji, n);
                }
            }
            photos.add(new Photo(r.id(), r.name(), r.seasonYear(), r.eventId(), r.album(), r.kind(), r.caption(), r.uploadedBy(),
                    r.uploadedByName(), r.uploadedAt(), r.takenAt(), r.width(), r.height(), r.size(), r.revision(),
                    comments.getOrDefault(r.id(), 0), counts, mine.get(r.id()), editable(r, me), favorites.contains(r.id()),
                    me.bureau()));
        }
        return photos;
    }

    static String username(CurrentUser user) {
        return user.username().toLowerCase(Locale.ROOT);
    }

    /** Nom affiché d'un compte (celui de l'application s'il est connu). */
    String displayName(CurrentUser user, String username) {
        List<String> names = jdbc.queryForList("SELECT display_name FROM app_users WHERE username = ?", String.class, username);
        Optional<String> known = names.stream().filter(n -> n != null && !n.isBlank()).findFirst();
        return known.orElse(user.displayName() == null || user.displayName().isBlank() ? username : user.displayName());
    }

    private static boolean editable(Row row, CurrentUser user) {
        return user.bureau() || (row.uploadedBy() != null && row.uploadedBy().equals(username(user)));
    }

    /** Nom de fichier sûr, avec une extension qui correspond au type reconnu. */
    private static String fileName(String original, String type) {
        String name = original == null ? "" : original;
        name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
        name = FILE_FORBIDDEN.matcher(name).replaceAll("_").replaceAll("\\s+", " ").strip();
        name = name.replaceAll("^[~$. ]+", "");
        List<String> extensions = ImageSignature.extensions(type);
        String lower = name.toLowerCase(Locale.ROOT);
        String extension = extensions.stream().filter(lower::endsWith).findFirst().orElse(null);
        String base = extension == null ? name : name.substring(0, name.length() - extension.length());
        base = base.replaceAll("[. ]+$", "");
        if (base.isEmpty()) {
            base = "photo";
        }
        if (base.length() > MAX_FILE_NAME) {
            base = base.substring(0, MAX_FILE_NAME).strip();
        }
        return base + (extension == null ? extensions.get(0) : name.substring(name.length() - extension.length()));
    }

    private void deleteQuietly(String itemId) {
        try {
            store.delete(itemId);
        } catch (RuntimeException e) {
            log.warn("Photo déposée mais non indexée, et son retrait de SharePoint a échoué : {}", e.getMessage());
        }
    }

    private static Row row(ResultSet rs) throws SQLException {
        return new Row(rs.getLong("id"), rs.getString("item_id"), rs.getString("name"), rs.getInt("season_year"),
                nullableLong(rs, "event_id"), rs.getString("album"), rs.getString("kind"), rs.getString("caption"),
                rs.getString("content_type"), rs.getString("uploaded_by"), rs.getString("uploaded_by_name"),
                rs.getTimestamp("uploaded_at").toLocalDateTime(), rs.getTimestamp("taken_at").toLocalDateTime(),
                (Integer) rs.getObject("width"), (Integer) rs.getObject("height"), rs.getLong("size_bytes"), rs.getInt("revision"));
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }
}
