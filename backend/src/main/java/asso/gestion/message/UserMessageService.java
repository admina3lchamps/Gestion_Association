package asso.gestion.message;

import asso.gestion.security.AvatarController;
import asso.gestion.security.CurrentUserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Messages du bureau aux utilisateurs.
 * <ul>
 *   <li>affichés entre la date de début et la date de fin incluses (heure de Paris) ;</li>
 *   <li>fenêtre à l'ouverture de l'application, avec « Ne plus afficher » mémorisé par utilisateur ;</li>
 *   <li>un seul message épinglé à la fois, affiché sous le bandeau ; chacun peut le fermer pour lui-même ;</li>
 *   <li>si le titre ou le texte change, le message est de nouveau présenté à tout le monde ;</li>
 *   <li>chaque utilisateur retrouve les messages déjà parus (même terminés) dans son historique (📢)
 *       et peut les effacer un à un ou tous : un message effacé ne s'affiche plus du tout pour lui.</li>
 * </ul>
 * Ce que chaque personne a masqué ou effacé est enregistré dans la table {@code user_message_dismissals}
 * (une ligne par message, personne et {@link DismissKind}).
 */
@Service
public class UserMessageService {

    /**
     * Message tel qu'affiché à un utilisateur.
     *
     * @param current dans ses dates d'affichage aujourd'hui (sinon : terminé, conservé dans l'historique)
     */
    public record ActiveMessageDto(Long id, String title, String body, LocalDate startDate, LocalDate endDate,
                                   boolean pinned, boolean popupDismissed, boolean pinDismissed, boolean current) {}

    /**
     * Message tel que géré par le bureau.
     *
     * @param createdByKey clé de l'image de profil de l'auteur ({@link AvatarController#keyOf} ; null : compte inconnu)
     */
    public record MessageDto(Long id, String title, String body, LocalDate startDate, LocalDate endDate, boolean pinned,
                             String createdBy, String createdByKey, LocalDateTime createdAt, String state) {}

    public record MessagePayload(String title, String body, LocalDate startDate, LocalDate endDate, Boolean pinned) {}

    /** POPUP : « Ne plus afficher » ; PINNED : bandeau fermé ; DELETED : effacé de l'historique (plus aucun affichage). */
    public enum DismissKind { POPUP, PINNED, DELETED }

    static final ZoneId PARIS = ZoneId.of("Europe/Paris");

    private final UserMessageRepository repository;
    private final JdbcTemplate jdbc;
    private final CurrentUserService currentUser;
    private final Clock clock;

    public UserMessageService(UserMessageRepository repository, JdbcTemplate jdbc, CurrentUserService currentUser) {
        this.repository = repository;
        this.jdbc = jdbc;
        this.currentUser = currentUser;
        this.clock = Clock.system(PARIS);
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    /** Messages à afficher aujourd'hui à l'utilisateur courant (fenêtre, bandeau). */
    @Transactional(readOnly = true)
    public List<ActiveMessageDto> active() {
        LocalDate today = today();
        return visibleToCurrentUser(m -> m.isActiveOn(today));
    }

    /** Historique de l'utilisateur : messages déjà parus (date de début atteinte), même terminés, non effacés. */
    @Transactional(readOnly = true)
    public List<ActiveMessageDto> inbox() {
        LocalDate today = today();
        return visibleToCurrentUser(m -> m.getStartDate() == null || !today.isBefore(m.getStartDate()));
    }

    /** Efface de l'historique de l'utilisateur courant tous les messages déjà parus. */
    @Transactional
    public int clearInbox() {
        List<ActiveMessageDto> all = inbox();
        all.forEach(m -> dismiss(m.id(), DismissKind.DELETED));
        return all.size();
    }

    /** Messages retenus par {@code filter}, sauf ceux effacés par l'utilisateur courant, avec ce qu'il a déjà masqué. */
    private List<ActiveMessageDto> visibleToCurrentUser(Predicate<UserMessage> filter) {
        String username = currentUser.current().username();
        Set<String> dismissed = new HashSet<>(jdbc.queryForList(
                "SELECT CAST(message_id AS VARCHAR(30)) || ':' || kind FROM user_message_dismissals WHERE LOWER(username) = ?",
                String.class, username.toLowerCase(Locale.ROOT)));
        LocalDate today = today();
        return repository.findAllByOrderByIdDesc().stream()
                .filter(filter)
                .filter(m -> !dismissed.contains(m.getId() + ":" + DismissKind.DELETED))
                .map(m -> new ActiveMessageDto(m.getId(), m.getTitle(), m.getBody(), m.getStartDate(), m.getEndDate(),
                        m.isPinned(),
                        dismissed.contains(m.getId() + ":" + DismissKind.POPUP),
                        dismissed.contains(m.getId() + ":" + DismissKind.PINNED),
                        m.isActiveOn(today)))
                .toList();
    }

    /** Masque (ou efface) un message pour l'utilisateur courant uniquement ; sans effet si c'est déjà fait. */
    @Transactional
    public void dismiss(Long id, DismissKind kind) {
        if (!repository.existsById(id)) {
            throw new IllegalArgumentException("Message introuvable : " + id);
        }
        String username = currentUser.current().username().toLowerCase(Locale.ROOT);
        Integer already = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_message_dismissals WHERE message_id = ? AND username = ? AND kind = ?",
                Integer.class, id, username, kind.name());
        if (already == null || already == 0) {
            jdbc.update("INSERT INTO user_message_dismissals (message_id, username, kind) VALUES (?, ?, ?)",
                    id, username, kind.name());
        }
    }

    /** Tous les messages, pour la gestion par le bureau (état : ACTIVE, UPCOMING ou EXPIRED). */
    @Transactional(readOnly = true)
    public List<MessageDto> list() {
        LocalDate today = today();
        return repository.findAllByOrderByIdDesc().stream().map(m -> toDto(m, today)).toList();
    }

    @Transactional
    public MessageDto create(MessagePayload payload) {
        UserMessage m = new UserMessage();
        apply(payload, m);
        CurrentUserService.CurrentUser author = currentUser.current();
        m.setCreatedBy(author.displayName());
        m.setCreatedByUsername(author.username());
        m.setCreatedAt(LocalDateTime.now(clock));
        return toDto(save(m), today());
    }

    /** Modifie un message ; si le titre ou le texte change, il est de nouveau présenté à tout le monde. */
    @Transactional
    public MessageDto update(Long id, MessagePayload payload) {
        UserMessage m = repository.findById(id).orElseThrow(() -> new IllegalArgumentException("Message introuvable : " + id));
        String oldTitle = m.getTitle();
        String oldBody = m.getBody();
        boolean oldPinned = m.isPinned();
        apply(payload, m);
        if (!Objects.equals(oldTitle, m.getTitle()) || !Objects.equals(oldBody, m.getBody())) {
            // Contenu modifié : le message est de nouveau présenté à tout le monde
            jdbc.update("DELETE FROM user_message_dismissals WHERE message_id = ?", id);
        } else if (!oldPinned && m.isPinned()) {
            // Message nouvellement épinglé : le bandeau réapparaît pour tout le monde
            jdbc.update("DELETE FROM user_message_dismissals WHERE message_id = ? AND kind = ?", id, DismissKind.PINNED.name());
        }
        return toDto(save(m), today());
    }

    @Transactional
    public void delete(Long id) {
        repository.deleteById(id);
    }

    @Transactional(readOnly = true)
    public String title(Long id) {
        return repository.findById(id).map(UserMessage::getTitle).orElse("#" + id);
    }

    private UserMessage save(UserMessage m) {
        if (m.isPinned()) {
            // Un seul message épinglé à la fois
            for (UserMessage other : repository.findByPinnedTrue()) {
                if (!other.getId().equals(m.getId())) {
                    other.setPinned(false);
                    repository.save(other);
                }
            }
        }
        return repository.save(m);
    }

    /** Vérifie la saisie (titre obligatoire, longueurs, dates) et la copie dans le message. */
    private static void apply(MessagePayload p, UserMessage m) {
        String title = p.title() == null ? "" : p.title().strip();
        if (title.isEmpty()) {
            throw new IllegalArgumentException("Le titre du message est obligatoire");
        }
        if (title.length() > UserMessage.MAX_TITLE_LENGTH) {
            throw new IllegalArgumentException("Le titre est limité à " + UserMessage.MAX_TITLE_LENGTH + " caractères");
        }
        String body = p.body() == null || p.body().isBlank() ? null : p.body().strip();
        if (body != null && body.length() > UserMessage.MAX_BODY_LENGTH) {
            throw new IllegalArgumentException("Le message est limité à " + UserMessage.MAX_BODY_LENGTH + " caractères");
        }
        if (p.startDate() != null && p.endDate() != null && p.endDate().isBefore(p.startDate())) {
            throw new IllegalArgumentException("La date de fin doit être postérieure ou égale à la date de début");
        }
        m.setTitle(title);
        m.setBody(body);
        m.setStartDate(p.startDate());
        m.setEndDate(p.endDate());
        m.setPinned(Boolean.TRUE.equals(p.pinned()));
    }

    private static MessageDto toDto(UserMessage m, LocalDate today) {
        String state = m.isActiveOn(today) ? "ACTIVE"
                : m.getStartDate() != null && today.isBefore(m.getStartDate()) ? "UPCOMING" : "EXPIRED";
        return new MessageDto(m.getId(), m.getTitle(), m.getBody(), m.getStartDate(), m.getEndDate(), m.isPinned(),
                m.getCreatedBy(), AvatarController.keyOf(m.getCreatedByUsername()), m.getCreatedAt(), state);
    }
}
