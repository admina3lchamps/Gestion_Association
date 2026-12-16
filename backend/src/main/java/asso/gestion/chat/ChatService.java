package asso.gestion.chat;

import asso.gestion.security.AvatarController;
import com.fasterxml.jackson.annotation.JsonProperty;
import asso.gestion.safety.ActivityMonitor;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import asso.gestion.crypto.PasswordCipher;
import asso.gestion.favorite.FavoriteService;
import asso.gestion.history.ChangeLogService;
import asso.gestion.notification.DeviceNotificationService;
import asso.gestion.security.CurrentUserService;
import asso.gestion.settings.SettingsService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.net.URISyntaxException;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Messagerie instantanée interne. Règles :
 * <ul>
 *   <li>l'identité est toujours celle du compte réellement connecté ; en « Vue comme une personne », la messagerie
 *       est refusée (les conversations d'une autre personne ne sont jamais consultables) ;</li>
 *   <li>chaque accès vérifie que la personne participe à la conversation (une conversation étrangère est
 *       « introuvable ») ; le fil « Association » est ouvert à tous les membres ;</li>
 *   <li>texte, photo et nom de groupe sont chiffrés avant l'écriture en base ({@link PasswordCipher}) ; sans clé de
 *       chiffrement, l'envoi est refusé plutôt que d'écrire en clair ;</li>
 *   <li>rien n'est enregistré dans l'Historique ni dans la sauvegarde, et les notifications ne contiennent jamais le
 *       texte des messages ;</li>
 *   <li>conversations à deux et groupes désactivés par les administrateurs : seul le fil « Association » reste accessible,
 *       les autres conversations sont conservées mais refusées.</li>
 * </ul>
 */
@Service
public class ChatService {

    public record Person(String username, String name) {
        /** Clé de l'image de profil de cette personne ({@link AvatarController#keyOf}) : la pastille la retrouve par le compte. */
        @JsonProperty(access = JsonProperty.Access.READ_ONLY)
        public String key() {
            return AvatarController.keyOf(username);
        }
    }

    /**
     * Pièce jointe d'un message : sondage (POLL) ou message du bureau (MESSAGE) partagé — titre et texte copiés au
     * moment du partage —, document (FILE) ou lien interne (LINK : type, identifiant et libellé seulement).
     */
    public record Attachment(String kind, Long id, String title, String text, String url, String target) {
        Attachment(String kind, Long id, String title, String text, String url) {
            this(kind, id, title, text, url, null);
        }
    }

    /**
     * Pièce jointe demandée : type et identifiant (POLL, MESSAGE), nom et adresse du document (FILE), ou identifiants de
     * photos de la galerie (PHOTOS). Pour LINK : type de cible et identifiant, sans adresse ni contenu de fiche.
     */
    public record AttachmentPayload(String kind, Long id, String name, String url, List<Long> ids, String target) {}

    public record Message(long id, long conversationId, String sender, String senderName, String body, boolean image,
                          LocalDateTime createdAt, boolean mine, Attachment attachment) {
    /** Clé de l'image de profil de l'expéditeur ({@link AvatarController#keyOf}) : la pastille la retrouve par le compte. */
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public String senderKey() {
        return AvatarController.keyOf(sender);
    }
    }

    /** {@code canManage} : groupe géré par la personne (nom, participants, suppression). */
    public record Conversation(long id, String kind, String title, List<Person> members, boolean canManage, Message last,
                               int unread, LocalDateTime activityAt) {}

    /**
     * @param deletedIds messages supprimés parmi ceux déjà affichés (paramètre {@code from})
     * @param seenUpTo   dernier message lu par tous les autres participants (null pour le fil « Association »)
     */
    public record MessagePage(List<Message> messages, boolean hasMore, List<Long> deletedIds, Long seenUpTo) {}

    public record Unread(int total) {}

    public record Image(String contentType, byte[] bytes) {}

    static final String GENERAL = "GENERAL";
    static final String DIRECT = "DIRECT";
    static final String GROUP = "GROUP";
    static final String GENERAL_TITLE = "Association";
    static final int MAX_BODY = 4000;
    static final int MAX_TITLE = 80;
    static final int MAX_GROUP_MEMBERS = 200;
    /** Photo en « data:image/… » (Base64) : environ 2 Mo d'image. */
    static final int MAX_IMAGE_CHARS = 2_800_000;
    static final int PAGE_SIZE = 50;
    static final int MAX_NEW_MESSAGES = 200;
    private static final int PREVIEW_LENGTH = 120;
    /** Personne dont l'écran affiche la conversation (relève récente) : pas de notification sur son téléphone. */
    private static final long VIEWING_MS = 8_000;
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final Pattern DATA_URL = Pattern.compile("^data:image/(jpeg|png|webp|gif);base64,");
    private static final String MESSAGE_COLUMNS = "id, conversation_id, sender, body, "
            + "CASE WHEN image IS NULL THEN FALSE ELSE TRUE END AS has_image, created_at, attachment";
    static final String POLL = "POLL";
    static final String BUREAU_MESSAGE = "MESSAGE";
    static final String FILE = "FILE";
    static final String LINK = "LINK";
    /** Photos de la galerie : seuls leurs identifiants sont enregistrés (champ « text », séparés par des virgules). */
    static final String PHOTOS = "PHOTOS";
    static final int MAX_SHARED_PHOTOS = 10;
    private static final Pattern PHOTO_IDS = Pattern.compile("\\d{1,18}(,\\d{1,18}){0," + (MAX_SHARED_PHOTOS - 1) + "}");
    static final int MAX_FILE_NAME = 255;
    static final int MAX_URL = 1000;
    private static final String USER_NAME = "COALESCE(NULLIF(custom_name, ''), NULLIF(display_name, ''), username)";

    private record Membership(long conversationId, String kind, String createdBy, long visibleAfterId) {}

    private final JdbcTemplate jdbc;
    private final CurrentUserService currentUser;
    private final SettingsService settings;
    private final PasswordCipher cipher;
    private final DeviceNotificationService notifications;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final ActivityMonitor monitor;
    private final ChangeLogService changeLog;
    private final FavoriteService catalog;
    /**
     * Débit par expéditeur : messages par minute, photos par dix minutes. Compté par {@link ActivityMonitor} et non sur
     * les messages enregistrés : supprimer un groupe efface ses messages, pas le décompte.
     */
    static final int MAX_MESSAGES_PER_MINUTE = 30;
    /** Groupes créés par un simple membre */
    static final int MEMBER_GROUPS_PER_HOUR = 10;
    private static final String GROUP_CREATED = "CHAT_GROUP";
    static final int MAX_PHOTOS_PER_TEN_MINUTES = 10;
    private static final String MESSAGE_SENT = "CHAT_MESSAGE";
    private static final String PHOTO_SENT = "CHAT_PHOTO";
    private final Map<String, Long> viewing = new ConcurrentHashMap<>();

    public ChatService(JdbcTemplate jdbc, CurrentUserService currentUser, SettingsService settings, PasswordCipher cipher,
                       DeviceNotificationService notifications, TransactionTemplate tx, ObjectMapper json, ActivityMonitor monitor,
                       ChangeLogService changeLog, FavoriteService catalog) {
        this.catalog = catalog;
        this.changeLog = changeLog;
        this.monitor = monitor;
        this.json = json;
        this.jdbc = jdbc;
        this.currentUser = currentUser;
        this.settings = settings;
        this.cipher = cipher;
        this.notifications = notifications;
        this.tx = tx;
    }

    // ===== Lecture =====

    public List<FavoriteService.LinkTarget> links(String target, Long seasonId, Long id) {
        me();
        return catalog.linkTargets(target, seasonId, id);
    }

    /** Conversations de la personne : « Association » d'abord, puis de la plus récente à la plus ancienne. */
    public List<Conversation> conversations() {
        String me = me();
        joinGeneral(me);
        return conversations(me, null);
    }

    /** Nombre de messages non lus, toutes conversations confondues (pastille des menus). */
    public Unread unread() {
        String me = me();
        joinGeneral(me);
        return new Unread(count("SELECT COUNT(*) FROM chat_messages x JOIN chat_members m ON m.conversation_id = x.conversation_id "
                + "JOIN chat_conversations c ON c.id = x.conversation_id "
                + "WHERE m.username = ? AND m.hidden = FALSE AND x.id > m.last_read_id AND x.sender <> m.username AND x.deleted = FALSE"
                + (settings.chatPrivateEnabled() ? "" : " AND c.kind = 'GENERAL'"), me));
    }

    /** Personnes à qui écrire : comptes ayant déjà ouvert l'application (hors comptes retirés), sauf soi-même. */
    public List<Person> users() {
        String me = me();
        if (!settings.chatPrivateEnabled()) {
            return List.of();
        }
        return jdbc.query("SELECT username, " + USER_NAME + " AS name FROM app_users WHERE hidden = FALSE AND username <> ? "
                + "ORDER BY LOWER(" + USER_NAME + "), username", (rs, i) -> new Person(rs.getString(1), rs.getString(2)), me);
    }

    /**
     * Messages d'une conversation (un message supprimé n'y figure plus). Sans paramètre : les {@value #PAGE_SIZE} derniers ; {@code before} : les précédents ;
     * {@code after} : les nouveaux (relève régulière), avec dans {@code deletedIds} les messages supprimés depuis
     * {@code from} (plus ancien message affiché).
     */
    public MessagePage messages(long conversationId, Long after, Long before, Long from) {
        String me = me();
        Membership m = membership(conversationId, me);
        viewing.put(conversationId + ":" + me, System.currentTimeMillis());
        Map<String, String> names = names();
        List<Message> messages;
        boolean hasMore = false;
        List<Long> deletedIds = List.of();
        if (after != null) {
            messages = jdbc.query("SELECT " + MESSAGE_COLUMNS + " FROM chat_messages WHERE conversation_id = ? AND id > ? "
                            + "AND deleted = FALSE ORDER BY id LIMIT ?", (rs, i) -> message(rs, me, names, false),
                    conversationId, Math.max(after, m.visibleAfterId()), MAX_NEW_MESSAGES);
            if (from != null) {
                deletedIds = jdbc.queryForList("SELECT id FROM chat_messages WHERE conversation_id = ? AND deleted = TRUE "
                        + "AND id >= ? AND id <= ? AND id > ? ORDER BY id", Long.class, conversationId, from, after, m.visibleAfterId());
            }
        } else {
            List<Message> page = new ArrayList<>(jdbc.query("SELECT " + MESSAGE_COLUMNS + " FROM chat_messages "
                            + "WHERE conversation_id = ? AND id > ? AND id < ? AND deleted = FALSE ORDER BY id DESC LIMIT ?",
                    (rs, i) -> message(rs, me, names, false),
                    conversationId, m.visibleAfterId(), before == null ? Long.MAX_VALUE : before, PAGE_SIZE + 1));
            hasMore = page.size() > PAGE_SIZE;
            if (hasMore) {
                page.remove(page.size() - 1);
            }
            Collections.reverse(page);
            messages = page;
        }
        Long seenUpTo = GENERAL.equals(m.kind()) ? null : jdbc.queryForObject(
                "SELECT MIN(last_read_id) FROM chat_members WHERE conversation_id = ? AND username <> ?", Long.class, conversationId, me);
        return new MessagePage(messages, hasMore, deletedIds, seenUpTo);
    }

    /** Photo d'un message (déchiffrée), pour les seuls participants de la conversation. */
    public Image image(long messageId) {
        String me = me();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT conversation_id, image FROM chat_messages WHERE id = ? AND deleted = FALSE AND image IS NOT NULL", messageId);
        if (rows.isEmpty()) {
            throw notFound("Photo introuvable");
        }
        Membership m = membership(((Number) rows.get(0).get("conversation_id")).longValue(), me);
        if (messageId <= m.visibleAfterId()) {
            throw notFound("Photo introuvable");
        }
        String dataUrl = decrypt((String) rows.get(0).get("image"));
        Matcher matcher = dataUrl == null ? null : DATA_URL.matcher(dataUrl);
        if (matcher == null || !matcher.find()) {
            throw notFound("Photo introuvable");
        }
        return new Image("image/" + matcher.group(1), Base64.getDecoder().decode(dataUrl.substring(matcher.end())));
    }

    // ===== Conversations =====

    /** Conversation à deux : celle qui existe déjà avec cette personne, sinon une nouvelle. */
    public Conversation openDirect(String other) {
        String me = me();
        requirePrivate();
        String peer = key(other);
        if (peer.equals(me) || !knownUsers(List.of(peer)).contains(peer)) {
            throw new IllegalArgumentException("Personne inconnue");
        }
        String directKey = me.compareTo(peer) < 0 ? me + " " + peer : peer + " " + me;
        Long existing = directId(directKey);
        if (existing != null) {
            // Conversation supprimée de sa messagerie : elle revient, sans ses anciens messages
            jdbc.update("UPDATE chat_members SET hidden = FALSE WHERE conversation_id = ? AND username = ?", existing, me);
            return conversation(me, existing);
        }
        try {
            Long created = tx.execute(status -> {
                long id = insertConversation(DIRECT, null, directKey, me);
                addMember(id, me, 0);
                addMember(id, peer, 0);
                return id;
            });
            return conversation(me, Objects.requireNonNull(created));
        } catch (DuplicateKeyException e) {
            // Les deux personnes ont ouvert la conversation au même instant
            return conversation(me, Objects.requireNonNull(directId(directKey)));
        }
    }

    /** Nouveau groupe, géré par la personne qui le crée. */
    public Conversation createGroup(String title, List<String> members) {
        String me = me();
        requirePrivate();
        String name = requireTitle(title);
        Set<String> people = requireMembers(members, me);
        CurrentUserService.CurrentUser creator = currentUser.current();
        boolean limited = monitor.monitored(creator);
        if (limited && monitor.count(me, GROUP_CREATED, java.time.Duration.ofHours(1)) >= MEMBER_GROUPS_PER_HOUR) {
            monitor.alert(me, ActivityMonitor.Signal.CHAT, "limite de " + MEMBER_GROUPS_PER_HOUR + " groupes créés en une heure atteinte");
            throw new IllegalArgumentException("Trop de groupes créés en une heure : patientez un peu");
        }
        String encryptedName = encrypt(name);
        Long created = tx.execute(status -> {
            long id = insertConversation(GROUP, encryptedName, null, me);
            addMember(id, me, 0);
            people.forEach(p -> addMember(id, p, 0));
            return id;
        });
        if (limited) {
            monitor.record(me, GROUP_CREATED, 1);
        }
        return conversation(me, Objects.requireNonNull(created));
    }

    /**
     * Nom et participants d'un groupe (par la personne qui le gère ; valeurs absentes inchangées). Une personne ajoutée
     * ne voit que les messages envoyés après son arrivée.
     */
    public Conversation updateGroup(long conversationId, String title, List<String> members) {
        String me = me();
        managedGroup(conversationId, me);
        String encryptedName = title == null ? null : encrypt(requireTitle(title));
        // Un participant déjà présent reste accepté même si son compte a été retiré depuis (sinon le groupe ne
        // pourrait plus être renommé ni complété)
        Set<String> people = members == null ? null : requireMembers(members, me, new HashSet<>(
                jdbc.queryForList("SELECT username FROM chat_members WHERE conversation_id = ?", String.class, conversationId)));
        tx.executeWithoutResult(status -> {
            if (encryptedName != null) {
                jdbc.update("UPDATE chat_conversations SET title = ? WHERE id = ?", encryptedName, conversationId);
            }
            if (people != null) {
                List<String> current = jdbc.queryForList("SELECT username FROM chat_members WHERE conversation_id = ?",
                        String.class, conversationId);
                long last = maxMessageId(conversationId);
                for (String gone : current) {
                    if (!gone.equals(me) && !people.contains(gone)) {
                        jdbc.update("DELETE FROM chat_members WHERE conversation_id = ? AND username = ?", conversationId, gone);
                        notifications.chatRead(gone, conversationId);
                    }
                }
                people.stream().filter(p -> !current.contains(p)).forEach(p -> addMember(conversationId, p, last));
            }
        });
        return conversation(me, conversationId);
    }

    /**
     * Suppression d'une conversation (jamais le fil « Association »). Groupe : supprimé avec ses messages, pour tous, par
     * la personne qui le gère (les autres participants le quittent). Conversation à deux : retirée de la messagerie de
     * la personne seulement — ses messages ne lui seront plus montrés, et ceux que plus aucun des deux ne voit sont
     * effacés de la base ; elle réapparaît si l'autre personne écrit de nouveau.
     */
    public void deleteConversation(long conversationId) {
        String me = me();
        Membership m = membership(conversationId, me);
        if (GROUP.equals(m.kind())) {
            managedGroup(conversationId, me);
            tx.executeWithoutResult(status -> removeConversation(conversationId));
        } else if (DIRECT.equals(m.kind())) {
            tx.executeWithoutResult(status -> {
                long last = maxMessageId(conversationId);
                jdbc.update("UPDATE chat_members SET hidden = TRUE, visible_after_id = ?, last_read_id = ? "
                        + "WHERE conversation_id = ? AND username = ?", last, last, conversationId, me);
                Long unseenByAll = jdbc.queryForObject("SELECT MIN(visible_after_id) FROM chat_members WHERE conversation_id = ?",
                        Long.class, conversationId);
                jdbc.update("DELETE FROM chat_messages WHERE conversation_id = ? AND id <= ?", conversationId,
                        unseenByAll == null ? 0 : unseenByAll);
                notifications.chatRead(me, conversationId);
            });
        } else {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Le fil « " + GENERAL_TITLE + " » ne peut pas être supprimé");
        }
    }

    /**
     * Quitter un groupe. Si la personne le gérait, le plus ancien participant restant prend le relais ; le groupe
     * vide est supprimé avec ses messages.
     */
    public void leave(long conversationId) {
        String me = me();
        Membership m = membership(conversationId, me);
        if (!GROUP.equals(m.kind())) {
            throw new IllegalArgumentException("Seuls les groupes peuvent être quittés");
        }
        tx.executeWithoutResult(status -> {
            jdbc.update("DELETE FROM chat_members WHERE conversation_id = ? AND username = ?", conversationId, me);
            notifications.chatRead(me, conversationId);
            List<String> remaining = jdbc.queryForList(
                    "SELECT username FROM chat_members WHERE conversation_id = ? ORDER BY joined_at, username", String.class, conversationId);
            if (remaining.isEmpty()) {
                removeConversation(conversationId);
            } else if (me.equals(m.createdBy())) {
                jdbc.update("UPDATE chat_conversations SET created_by = ? WHERE id = ?", remaining.get(0), conversationId);
            }
        });
    }

    // ===== Messages =====

    /**
     * Envoi d'un message (texte, photo, pièce jointe, ou plusieurs à la fois) ; les autres participants sont prévenus
     * sur leur téléphone.
     */
    public Message send(long conversationId, String body, String image, AttachmentPayload attachmentPayload) {
        String me = me();
        Membership m = membership(conversationId, me);
        String text = body == null ? "" : body.strip();
        String photo = checkImage(image);
        Attachment attachment = attachment(attachmentPayload);
        if (text.isEmpty() && photo == null && attachment == null) {
            throw new IllegalArgumentException("Message vide");
        }
        if (text.length() > MAX_BODY) {
            throw new IllegalArgumentException("Message trop long (" + MAX_BODY + " caractères au plus)");
        }
        requireRate(me, photo != null);
        String encryptedText = encrypt(text);
        String encryptedPhoto = photo == null ? null : encrypt(photo);
        String encryptedAttachment = attachment == null ? null : encrypt(toJson(attachment));
        if (GENERAL.equals(m.kind())) {
            joinEveryoneToGeneral(conversationId);
        }
        Timestamp now = now();
        Long created = tx.execute(status -> {
            KeyHolder keys = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement("INSERT INTO chat_messages (conversation_id, sender, body, image, "
                        + "attachment, created_at, deleted) VALUES (?, ?, ?, ?, ?, ?, FALSE)", new String[]{"id"});
                ps.setLong(1, conversationId);
                ps.setString(2, me);
                ps.setString(3, encryptedText);
                ps.setString(4, encryptedPhoto);
                ps.setString(5, encryptedAttachment);
                ps.setTimestamp(6, now);
                return ps;
            }, keys);
            long id = Objects.requireNonNull(keys.getKey()).longValue();
            jdbc.update("UPDATE chat_members SET last_read_id = ? WHERE conversation_id = ? AND username = ? AND last_read_id < ?",
                    id, conversationId, me, id);
            // Conversation supprimée de sa messagerie par l'autre personne : elle y revient avec ce nouveau message
            jdbc.update("UPDATE chat_members SET hidden = FALSE WHERE conversation_id = ? AND hidden = TRUE", conversationId);
            notifyOthers(m, me);
            return id;
        });
        monitor.record(me, MESSAGE_SENT, 1);
        if (photo != null) {
            monitor.record(me, PHOTO_SENT, 1);
        }
        return new Message(Objects.requireNonNull(created), conversationId, me, names().getOrDefault(me, me), text, photo != null,
                now.toLocalDateTime(), true, attachment);
    }

    /** Conversation lue jusqu'à ce message (jamais en arrière) ; la notification du téléphone disparaît. */
    public void markRead(long conversationId, Long upTo) {
        String me = me();
        membership(conversationId, me);
        long last = Math.min(upTo == null ? Long.MAX_VALUE : upTo, maxMessageId(conversationId));
        tx.executeWithoutResult(status -> {
            jdbc.update("UPDATE chat_members SET last_read_id = ? WHERE conversation_id = ? AND username = ? AND last_read_id < ?",
                    last, conversationId, me, last);
            notifications.dismissChatIfRead(me, conversationId);
        });
    }

    /**
     * Suppression d'un message par son auteur (ou, dans le fil « Association », par un administrateur) : le texte et la
     * photo sont effacés de la base et le message disparaît des fils, sans mention. L'Historique en garde la trace
     * (qui, quand, dans quel genre de conversation), sans le contenu ni les participants.
     */
    public void deleteMessage(long messageId) {
        String me = me();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT conversation_id, sender FROM chat_messages WHERE id = ?", messageId);
        if (rows.isEmpty()) {
            throw notFound("Message introuvable");
        }
        Membership m = membership(((Number) rows.get(0).get("conversation_id")).longValue(), me);
        boolean moderator = GENERAL.equals(m.kind()) && currentUser.current().admin();
        if (messageId <= m.visibleAfterId() || !(me.equals(rows.get(0).get("sender")) || moderator)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Seul l'auteur peut supprimer ce message");
        }
        int removed = jdbc.update("UPDATE chat_messages SET deleted = TRUE, body = '', image = NULL, attachment = NULL "
                + "WHERE id = ? AND deleted = FALSE", messageId);
        if (removed > 0) {
            String sender = (String) rows.get(0).get("sender");
            String where = GENERAL.equals(m.kind()) ? "fil « " + GENERAL_TITLE + " »" : DIRECT.equals(m.kind()) ? "conversation privée" : "groupe";
            changeLog.note("Messagerie : message " + (me.equals(sender) ? "" : "de " + names().getOrDefault(sender, sender) + " ")
                    + "supprimé (" + where + ")");
        }
    }

    // ===== Interne =====

    /**
     * Envois en rafale refusés (chaque message réveille les téléphones des participants, chaque photo pèse en base),
     * quel que soit l'expéditeur : bureau et administrateurs compris.
     */
    private void requireRate(String sender, boolean photo) {
        boolean tooManyMessages = monitor.count(sender, MESSAGE_SENT, Duration.ofMinutes(1)) >= MAX_MESSAGES_PER_MINUTE;
        boolean tooManyPhotos = photo && !tooManyMessages
                && monitor.count(sender, PHOTO_SENT, Duration.ofMinutes(10)) >= MAX_PHOTOS_PER_TEN_MINUTES;
        if (tooManyMessages || tooManyPhotos) {
            monitor.alert(sender, ActivityMonitor.Signal.CHAT, tooManyMessages
                    ? MAX_MESSAGES_PER_MINUTE + " messages envoyés en une minute"
                    : MAX_PHOTOS_PER_TEN_MINUTES + " photos envoyées en dix minutes");
            throw new IllegalArgumentException(tooManyMessages
                    ? "Trop de messages envoyés en une minute : patientez un instant"
                    : "Trop de photos envoyées en dix minutes : patientez un instant");
        }
    }

    /** Compte réellement connecté ; refus si la messagerie est désactivée ou en « Vue comme une personne ». */
    private String me() {
        if (!settings.chatEnabled()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "La messagerie est désactivée");
        }
        if (currentUser.viewAs() != null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Messagerie indisponible en « Vue comme »");
        }
        String username = currentUser.authenticatedUsername();
        if (username == null || username.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Compte inconnu");
        }
        return key(username);
    }

    private static String key(String username) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("Personne inconnue");
        }
        return username.strip().toLowerCase(Locale.ROOT);
    }

    /** Participation de la personne à la conversation ; une conversation étrangère est « introuvable ». */
    private Membership membership(long conversationId, String me) {
        List<Membership> found = findMembership(conversationId, me);
        if (found.isEmpty() && Objects.equals(generalId(), conversationId)) {
            joinGeneral(me);
            found = findMembership(conversationId, me);
        }
        if (found.isEmpty()) {
            throw notFound("Conversation introuvable");
        }
        if (!GENERAL.equals(found.get(0).kind())) {
            requirePrivate();
        }
        return found.get(0);
    }

    /** Conversations à deux et groupes : refusés quand les administrateurs n'ont gardé que le fil commun. */
    private void requirePrivate() {
        if (!settings.chatPrivateEnabled()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Les conversations entre membres sont désactivées");
        }
    }

    private List<Membership> findMembership(long conversationId, String me) {
        return jdbc.query("SELECT c.id, c.kind, c.created_by, m.visible_after_id FROM chat_conversations c "
                        + "JOIN chat_members m ON m.conversation_id = c.id WHERE c.id = ? AND m.username = ?",
                (rs, i) -> new Membership(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4)),
                conversationId, me);
    }

    private Membership managedGroup(long conversationId, String me) {
        Membership m = membership(conversationId, me);
        if (!GROUP.equals(m.kind()) || !me.equals(m.createdBy())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Groupe géré par une autre personne");
        }
        return m;
    }

    private Long generalId() {
        return jdbc.queryForList("SELECT id FROM chat_conversations WHERE kind = ? ORDER BY id", Long.class, GENERAL)
                .stream().findFirst().orElse(null);
    }

    /** Première ouverture de la messagerie : la personne rejoint « Association », l'existant étant considéré comme lu. */
    private void joinGeneral(String me) {
        Long general = generalId();
        if (general != null && count("SELECT COUNT(*) FROM chat_members WHERE conversation_id = ? AND username = ?", general, me) == 0) {
            try {
                jdbc.update("INSERT INTO chat_members (conversation_id, username, joined_at, last_read_id, visible_after_id) "
                        + "VALUES (?, ?, ?, ?, 0)", general, me, now(), maxMessageId(general));
            } catch (DuplicateKeyException e) {
                // Deux requêtes simultanées de la même personne
            }
        }
    }

    /**
     * Avant un message dans « Association » : tous les comptes connus y participent (ce qui précède est considéré comme
     * lu), pour que le message compte comme non lu même pour qui n'a encore jamais ouvert la messagerie.
     */
    private void joinEveryoneToGeneral(long general) {
        try {
            jdbc.update("INSERT INTO chat_members (conversation_id, username, joined_at, last_read_id, visible_after_id) "
                    + "SELECT ?, u.username, ?, ?, 0 FROM app_users u WHERE u.hidden = FALSE AND NOT EXISTS "
                    + "(SELECT 1 FROM chat_members m WHERE m.conversation_id = ? AND m.username = u.username)",
                    general, now(), maxMessageId(general), general);
        } catch (DuplicateKeyException e) {
            // Une personne a rejoint le fil au même instant : rattrapage au message suivant
        }
    }

    private List<Conversation> conversations(String me, Long only) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT c.id, c.kind, c.title, c.created_by, c.created_at, "
                + "(SELECT MAX(x.id) FROM chat_messages x WHERE x.conversation_id = c.id AND x.id > m.visible_after_id "
                + "AND x.deleted = FALSE) AS last_id, "
                + "(SELECT COUNT(*) FROM chat_messages x WHERE x.conversation_id = c.id AND x.id > m.last_read_id "
                + "AND x.sender <> m.username AND x.deleted = FALSE) AS unread "
                + "FROM chat_conversations c JOIN chat_members m ON m.conversation_id = c.id "
                + "WHERE m.username = ? AND m.hidden = FALSE" + (settings.chatPrivateEnabled() ? "" : " AND c.kind = 'GENERAL'")
                + (only == null ? "" : " AND c.id = " + only.longValue()), me);
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<String, String> names = names();
        Map<Long, Message> lastMessages = new HashMap<>();
        List<Long> lastIds = rows.stream().map(r -> (Number) r.get("last_id")).filter(Objects::nonNull).map(Number::longValue).toList();
        if (!lastIds.isEmpty()) {
            jdbc.query("SELECT " + MESSAGE_COLUMNS + " FROM chat_messages WHERE id IN (" + placeholders(lastIds.size()) + ")",
                    (rs, i) -> message(rs, me, names, true), lastIds.toArray()).forEach(msg -> lastMessages.put(msg.id(), msg));
        }
        Map<Long, List<Person>> members = new HashMap<>();
        List<Long> closed = rows.stream().filter(r -> !GENERAL.equals(r.get("kind"))).map(r -> ((Number) r.get("id")).longValue()).toList();
        if (!closed.isEmpty()) {
            jdbc.query("SELECT conversation_id, username FROM chat_members WHERE conversation_id IN (" + placeholders(closed.size()) + ")",
                    (ResultSet rs) -> {
                        members.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                                .add(new Person(rs.getString(2), names.getOrDefault(rs.getString(2), rs.getString(2))));
                    }, closed.toArray());
        }
        List<Conversation> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            long id = ((Number) row.get("id")).longValue();
            String kind = (String) row.get("kind");
            List<Person> people = members.getOrDefault(id, List.of()).stream()
                    .sorted(Comparator.comparing((Person p) -> p.name().toLowerCase(Locale.ROOT)).thenComparing(Person::username)).toList();
            String title;
            if (GENERAL.equals(kind)) {
                title = GENERAL_TITLE;
            } else if (DIRECT.equals(kind)) {
                title = people.stream().filter(p -> !p.username().equals(me)).map(Person::name).findFirst().orElse("Conversation");
            } else {
                String name = decrypt((String) row.get("title"));
                title = name == null || name.isBlank() ? "Groupe" : name;
            }
            Message last = row.get("last_id") == null ? null : lastMessages.get(((Number) row.get("last_id")).longValue());
            LocalDateTime activity = last != null ? last.createdAt() : ((Timestamp) row.get("created_at")).toLocalDateTime();
            result.add(new Conversation(id, kind, title, people, GROUP.equals(kind) && me.equals(row.get("created_by")), last,
                    ((Number) row.get("unread")).intValue(), activity));
        }
        result.sort(Comparator.comparing((Conversation c) -> !GENERAL.equals(c.kind()))
                .thenComparing(Conversation::activityAt, Comparator.reverseOrder())
                .thenComparing(Conversation::id, Comparator.reverseOrder()));
        return result;
    }

    private Conversation conversation(String me, long id) {
        return conversations(me, id).stream().findFirst().orElseThrow(() -> notFound("Conversation introuvable"));
    }

    private Message message(ResultSet rs, String me, Map<String, String> names, boolean preview) throws SQLException {
        String body = decrypt(rs.getString("body"));
        if (body == null) {
            body = "(message illisible)";
        } else if (preview && body.length() > PREVIEW_LENGTH) {
            body = body.substring(0, PREVIEW_LENGTH - 1) + "…";
        }
        String sender = rs.getString("sender");
        return new Message(rs.getLong("id"), rs.getLong("conversation_id"), sender, names.getOrDefault(sender, sender), body,
                rs.getBoolean("has_image"), rs.getTimestamp("created_at").toLocalDateTime(), sender.equals(me),
                fromJson(decrypt(rs.getString("attachment"))));
    }

    /** Notification (sans le texte du message) des autres participants qui n'ont pas la conversation sous les yeux. */
    private void notifyOthers(Membership m, String me) {
        long limit = System.currentTimeMillis() - VIEWING_MS;
        viewing.values().removeIf(seen -> seen < limit);
        List<String> recipients = jdbc.queryForList("SELECT username FROM chat_members WHERE conversation_id = ? AND username <> ?",
                String.class, m.conversationId(), me).stream().filter(u -> !viewing.containsKey(m.conversationId() + ":" + u)).toList();
        String name = names().getOrDefault(me, me);
        String text = GENERAL.equals(m.kind()) ? name + " a écrit dans « " + GENERAL_TITLE + " »"
                : GROUP.equals(m.kind()) ? name + " a écrit dans un groupe" : name + " vous a écrit";
        notifications.chatMessage(recipients, m.conversationId(), text);
    }

    private long insertConversation(String kind, String title, String directKey, String me) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO chat_conversations (kind, title, direct_key, created_by, created_at) "
                    + "VALUES (?, ?, ?, ?, ?)", new String[]{"id"});
            ps.setString(1, kind);
            ps.setString(2, title);
            ps.setString(3, directKey);
            ps.setString(4, me);
            ps.setTimestamp(5, now());
            return ps;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    private void addMember(long conversationId, String username, long visibleAfter) {
        jdbc.update("INSERT INTO chat_members (conversation_id, username, joined_at, last_read_id, visible_after_id) VALUES (?, ?, ?, ?, ?)",
                conversationId, username, now(), visibleAfter, visibleAfter);
    }

    private void removeConversation(long conversationId) {
        jdbc.queryForList("SELECT username FROM chat_members WHERE conversation_id = ?", String.class, conversationId)
                .forEach(user -> notifications.chatRead(user, conversationId));
        jdbc.update("DELETE FROM chat_messages WHERE conversation_id = ?", conversationId);
        jdbc.update("DELETE FROM chat_members WHERE conversation_id = ?", conversationId);
        jdbc.update("DELETE FROM chat_conversations WHERE id = ?", conversationId);
    }

    private Long directId(String directKey) {
        return jdbc.queryForList("SELECT id FROM chat_conversations WHERE direct_key = ?", Long.class, directKey)
                .stream().findFirst().orElse(null);
    }

    private long maxMessageId(long conversationId) {
        Long max = jdbc.queryForObject("SELECT MAX(id) FROM chat_messages WHERE conversation_id = ?", Long.class, conversationId);
        return max == null ? 0 : max;
    }

    private static String requireTitle(String title) {
        String name = title == null ? "" : title.strip();
        if (name.isEmpty() || name.length() > MAX_TITLE) {
            throw new IllegalArgumentException("Nom du groupe : 1 à " + MAX_TITLE + " caractères");
        }
        return name;
    }

    /** Participants choisis (hors soi-même), tous connus de l'application. */
    private Set<String> requireMembers(List<String> members, String me) {
        return requireMembers(members, me, Set.of());
    }

    /** @param alreadyThere participants actuels du groupe, acceptés sans vérification */
    private Set<String> requireMembers(List<String> members, String me, Set<String> alreadyThere) {
        Set<String> people = new LinkedHashSet<>();
        for (String member : members) {
            String user = key(member);
            if (!user.equals(me)) {
                people.add(user);
            }
        }
        if (people.isEmpty()) {
            throw new IllegalArgumentException("Choisissez au moins une personne");
        }
        if (people.size() >= MAX_GROUP_MEMBERS) {
            throw new IllegalArgumentException("Trop de participants (" + MAX_GROUP_MEMBERS + " au plus)");
        }
        Set<String> added = new LinkedHashSet<>(people);
        added.removeAll(alreadyThere);
        if (!knownUsers(added).containsAll(added)) {
            throw new IllegalArgumentException("Personne inconnue");
        }
        return people;
    }

    private Set<String> knownUsers(Collection<String> usernames) {
        if (usernames.isEmpty()) {
            // « IN () » est refusé par PostgreSQL (H2 l'accepte) : groupe modifié sans nouvelle personne
            return Set.of();
        }
        return new LinkedHashSet<>(jdbc.queryForList("SELECT username FROM app_users WHERE hidden = FALSE AND username IN ("
                + placeholders(usernames.size()) + ")", String.class, usernames.toArray()));
    }

    /**
     * Pièce jointe vérifiée. Sondage et message du bureau : le titre et le texte sont lus en base (jamais ceux fournis
     * par le navigateur), et un message du bureau pas encore paru n'est partageable que par le bureau. Document : nom
     * et adresse https:// (lien de partage SharePoint, par exemple).
     */
    private Attachment attachment(AttachmentPayload payload) {
        if (payload == null || payload.kind() == null) {
            return null;
        }
        switch (payload.kind()) {
            case LINK -> {
                if (payload.id() == null || payload.id() <= 0) {
                    throw new IllegalArgumentException("Choisissez un élément à partager");
                }
                var targets = catalog.linkTargets(payload.target(), null, payload.id());
                if (targets.isEmpty()) {
                    throw new IllegalArgumentException("L’élément à partager n’existe plus");
                }
                return new Attachment(LINK, payload.id(), targets.getFirst().label(), null, null, payload.target());
            }
            case POLL -> {
                List<String> titles = payload.id() == null ? List.of()
                        : jdbc.queryForList("SELECT title FROM polls WHERE id = ?", String.class, payload.id());
                if (titles.isEmpty()) {
                    throw new IllegalArgumentException("Sondage introuvable");
                }
                return new Attachment(POLL, payload.id(), titles.get(0), null, null);
            }
            case BUREAU_MESSAGE -> {
                List<Map<String, Object>> rows = payload.id() == null ? List.of()
                        : jdbc.queryForList("SELECT title, body, start_date FROM user_messages WHERE id = ?", payload.id());
                boolean published = !rows.isEmpty() && (rows.get(0).get("start_date") == null
                        || !((Date) rows.get(0).get("start_date")).toLocalDate().isAfter(LocalDate.now(PARIS)));
                if (rows.isEmpty() || !(published || currentUser.current().bureau())) {
                    throw new IllegalArgumentException("Message introuvable");
                }
                return new Attachment(BUREAU_MESSAGE, payload.id(), (String) rows.get(0).get("title"), (String) rows.get(0).get("body"), null);
            }
            case FILE -> {
                String name = payload.name() == null ? "" : payload.name().strip();
                if (name.isEmpty() || name.length() > MAX_FILE_NAME) {
                    throw new IllegalArgumentException("Nom du document : 1 à " + MAX_FILE_NAME + " caractères");
                }
                return new Attachment(FILE, null, name, null, httpsUrl(payload.url()));
            }
            case PHOTOS -> {
                List<Long> ids = payload.ids() == null ? List.of()
                        : payload.ids().stream().filter(Objects::nonNull).distinct().toList();
                if (ids.isEmpty() || ids.size() > MAX_SHARED_PHOTOS) {
                    throw new IllegalArgumentException("Partage de photos : 1 à " + MAX_SHARED_PHOTOS + " photos");
                }
                Integer known = jdbc.queryForObject("SELECT COUNT(*) FROM photos WHERE id IN (" + placeholders(ids.size()) + ")",
                        Integer.class, ids.toArray());
                if (known == null || known != ids.size()) {
                    throw new IllegalArgumentException("Photo introuvable");
                }
                // Le titre sert d'aperçu de la conversation (et à une version précédente de l'application, qui l'affiche seul)
                return new Attachment(PHOTOS, null, ids.size() == 1 ? "1 photo" : ids.size() + " photos",
                        ids.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")), null);
            }
            default -> throw new IllegalArgumentException("Pièce jointe inconnue");
        }
    }

    /** Seules des adresses https:// complètes sont acceptées (jamais javascript:, data: ni adresse relative). */
    private static String httpsUrl(String url) {
        String value = url == null ? "" : url.strip();
        try {
            URI uri = new URI(value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || value.length() > MAX_URL) {
                throw new URISyntaxException(value, "https");
            }
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Le lien du document doit être une adresse https:// valide (ex. lien de partage SharePoint)");
        }
        return value;
    }

    private String toJson(Attachment attachment) {
        try {
            return json.writeValueAsString(attachment);
        } catch (JacksonException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Pièce jointe relue ; null si elle est absente ou illisible. */
    private Attachment fromJson(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            Attachment attachment = json.readValue(value, Attachment.class);
            // Défense en profondeur : un lien enregistré n'est rendu que s'il est toujours une adresse https://
            if (PHOTOS.equals(attachment.kind())) {
                // Seule une liste d'identifiants est rendue (ils servent à construire des adresses d'images)
                return attachment.text() != null && PHOTO_IDS.matcher(attachment.text()).matches()
                        ? new Attachment(PHOTOS, null, attachment.title(), attachment.text(), null) : null;
            }
            return FILE.equals(attachment.kind()) ? new Attachment(FILE, null, attachment.title(), null, httpsUrl(attachment.url())) : attachment;
        } catch (JacksonException | IllegalArgumentException e) {
            return null;
        }
    }

    /** Photo acceptée : adresse « data: » d'une image JPEG, PNG, WebP ou GIF réellement de ce type. */
    private static String checkImage(String image) {
        if (image == null || image.isBlank()) {
            return null;
        }
        if (image.length() > MAX_IMAGE_CHARS) {
            throw new IllegalArgumentException("Photo trop volumineuse");
        }
        Matcher matcher = DATA_URL.matcher(image);
        if (!matcher.find()) {
            throw new IllegalArgumentException("Photo : format non pris en charge (JPEG, PNG, WebP ou GIF)");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(image.substring(matcher.end()));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Photo illisible");
        }
        if (!hasSignature(matcher.group(1), bytes)) {
            throw new IllegalArgumentException("Photo illisible");
        }
        return image;
    }

    private static boolean hasSignature(String type, byte[] b) {
        return switch (type) {
            case "jpeg" -> startsWith(b, 0, 0xFF, 0xD8, 0xFF);
            case "png" -> startsWith(b, 0, 0x89, 'P', 'N', 'G');
            case "gif" -> startsWith(b, 0, 'G', 'I', 'F', '8');
            default -> startsWith(b, 0, 'R', 'I', 'F', 'F') && startsWith(b, 8, 'W', 'E', 'B', 'P');
        };
    }

    private static boolean startsWith(byte[] bytes, int offset, int... signature) {
        if (bytes.length < offset + signature.length) {
            return false;
        }
        for (int i = 0; i < signature.length; i++) {
            if ((bytes[offset + i] & 0xFF) != signature[i]) {
                return false;
            }
        }
        return true;
    }

    /** Sans clé de chiffrement, rien n'est écrit (jamais de message en clair dans la base). */
    private String encrypt(String plain) {
        if (!cipher.available()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Messagerie indisponible : clé de chiffrement absente");
        }
        return cipher.encrypt(plain);
    }

    /** Valeur déchiffrée, ou null si elle est illisible (clé différente, valeur altérée). */
    private String decrypt(String value) {
        try {
            return cipher.decrypt(value);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private Map<String, String> names() {
        Map<String, String> names = new HashMap<>();
        jdbc.query("SELECT username, " + USER_NAME + " FROM app_users", (ResultSet rs) -> {
            names.put(rs.getString(1), rs.getString(2));
        });
        return names;
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private static String placeholders(int n) {
        return String.join(",", Collections.nCopies(n, "?"));
    }

    private static ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }

    private static Timestamp now() {
        return Timestamp.valueOf(LocalDateTime.now(PARIS).withNano(0));
    }
}
