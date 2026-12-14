package asso.gestion.notification;

import asso.gestion.dto.PlanningTaskDto;
import asso.gestion.history.ChangeListener;
import asso.gestion.model.PlanningTask;
import asso.gestion.model.TaskStatus;
import asso.gestion.mytasks.MyTasksService;
import asso.gestion.repository.PlanningTaskRepository;
import asso.gestion.security.CurrentUserService;
import asso.gestion.service.PlanningService;
import asso.gestion.service.SeasonService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

/**
 * Notifications de l'application Android : nouvelle tâche attribuée, désignation comme responsable global d'un
 * événement, nouveau sondage, nouveau message du bureau, tâche à faire dans les sept jours, nouveau commentaire sur une
 * de ses tâches ou un de ses éléments « À faire », nouveau compte rendu (ou compte rendu épinglé par le bureau, qui
 * prévient les membres), élément « À faire » arrivé à échéance sans être
 * fait, nouveau message dans la messagerie, commentaire ou réaction sur une de ses photos, Jour J d'un événement.
 * <p>
 * Fonctionnement : l'application Android vient chercher ses notifications ({@link #feed}) avec le jeton de l'appareil,
 * enregistré par la personne connectée à chaque ouverture de l'application ({@link #registerDevice}). Dès qu'une
 * notification est à afficher, le serveur envoie à l'appareil un signal de réveil « push » sans contenu
 * ({@link #dispatchPending}, {@link PushSender}) ; sans push configuré, ou pour un appareil sans jeton de push,
 * l'application interroge le serveur périodiquement.
 * Les notifications sont créées au fil des écritures ({@link #onChanges}, appelé par l'Historique) et chaque matin
 * ({@link #runDaily}), uniquement pour les personnes qui ont un appareil enregistré. « Me le rappeler demain » repousse
 * l'affichage au lendemain 9 h ; « Ne plus me le rappeler » ou l'ouverture de la notification la termine. Une
 * notification devenue sans objet (tâche faite ou réattribuée, sondage clos…) n'est plus affichée.
 * <p>
 * Comptes d'un appareil : un appareil reçoit les notifications de tous les comptes ouverts sur lui, quel que soit le
 * compte affiché — son propriétaire ({@code user_devices.username}, dernier compte à l'avoir enregistré) et les comptes
 * mémorisés pour le changement de compte ({@code device_accounts}) sous le cookie présenté à l'enregistrement, dont
 * l'empreinte est rangée dans {@code user_devices.switcher_hash}. Un compte retiré par un administrateur n'en fait jamais
 * partie ; « Se déconnecter » oublie les comptes mémorisés (seul le propriétaire reçoit encore, jusqu'à l'enregistrement
 * suivant). Chaque compte garde ses réglages de types ; la notification d'un compte qui n'est pas celui affiché porte
 * la mention « — compte de … ». Un même événement signalé à plusieurs comptes de l'appareil n'y est affiché qu'une fois.
 */
@Service
public class DeviceNotificationService implements ChangeListener {

    /** Types de notification, dans l'ordre d'affichage des réglages. */
    public enum Kind {
        TASK_ASSIGNED("Une tâche m'est attribuée"),
        EVENT_RESPONSIBLE("Je suis désigné responsable d'un événement"),
        POLL_NEW("Nouveau sondage"),
        TASK_DUE("Une de mes tâches est à faire dans les 7 jours"),
        TODO_DUE("Un élément « À faire » dont je suis responsable arrive à échéance"),
        MESSAGE_NEW("Nouveau message du bureau"),
        COMMENT_NEW("Nouveau commentaire sur une de mes tâches"),
        CR_NEW("Nouveau compte rendu publié"),
        CHAT_NEW("Nouveau message dans la messagerie"),
        PHOTO_ACTIVITY("Commentaire ou réaction sur une de mes photos"),
        EVENT_DAY_J("Jour J d'un événement");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** Notification renvoyée à l'appareil ; {@code link} : paramètres du lien direct (« ouvrir=tache&id=12 »). */
    public record Item(long id, String kind, String title, String body, String link, String remindAt) {}

    public record KindSetting(String id, String label, boolean enabled) {}

    /**
     * Réglages de la personne : types activés, nombre d'appareils qui reçoivent ses notifications (elle en est
     * propriétaire ou y est mémorisée), {@code pushAvailable} si le serveur peut envoyer le signal « push », et
     * {@code instant} si au moins un de ces appareils le reçoit.
     */
    public record Preferences(List<KindSetting> kinds, int devices, boolean pushAvailable, boolean instant) {}

    /**
     * Appareil reconnu par son jeton : {@code owner}, dernier compte à l'avoir enregistré (le compte affiché), et
     * {@code accounts}, tous les comptes dont il reçoit les notifications (comptes retirés exclus).
     */
    public record Device(String owner, List<String> accounts) {}

    private static final Logger log = LoggerFactory.getLogger(DeviceNotificationService.class);
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM");
    private static final DateTimeFormatter FULL_DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final Pattern TOKEN = Pattern.compile("^[A-Za-z0-9_-]{40,200}$");
    private static final Pattern PUSH_TOKEN = Pattern.compile("^[A-Za-z0-9_:.-]{20,4096}$");
    /** Signal de réveil en échec : réessayé tant que la notification date de moins d'une heure */
    private static final int PUSH_RETRY_MINUTES = 60;
    private static final String UNASSIGNED = "À définir";
    private static final int MAX_FEED = 20;
    private static final int MAX_BODY = 500;
    private static final int MAX_DEVICES_PER_USER = 10;
    private static final int DUE_DAYS = 7;
    /**
     * Un appareil est oublié s'il n'a pas été enregistré de nouveau par une session connectée depuis ce nombre de jours
     * (l'application le fait à chaque ouverture) : un appareil qui se contente d'interroger le serveur ne prolonge rien.
     */
    private static final int DEVICE_MAX_DAYS = 180;

    private final JdbcTemplate jdbc;
    private final CurrentUserService currentUser;
    private final MyTasksService myTasks;
    private final PlanningService planning;
    private final PlanningTaskRepository planningTasks;
    private final SeasonService seasons;
    private final PushSender push;
    private final TransactionTemplate tx;
    private final Executor pushExecutor;
    private final ReentrantLock dispatchLock = new ReentrantLock();

    public DeviceNotificationService(JdbcTemplate jdbc, CurrentUserService currentUser, @Lazy MyTasksService myTasks,
                                     @Lazy PlanningService planning, @Lazy PlanningTaskRepository planningTasks,
                                     @Lazy SeasonService seasons, PushSender push,
                                     TransactionTemplate tx, @Value("${asso.push.async:true}") boolean asyncPush) {
        this.jdbc = jdbc;
        this.currentUser = currentUser;
        this.myTasks = myTasks;
        this.planning = planning;
        this.planningTasks = planningTasks;
        this.seasons = seasons;
        this.push = push;
        this.tx = tx;
        // Toujours hors du fil de l'écriture (connexion distincte) ; asso.push.async=false (tests) : l'écriture attend l'envoi
        this.pushExecutor = asyncPush
                ? Executors.newSingleThreadExecutor(r -> {
                    Thread thread = new Thread(r, "org-push");
                    thread.setDaemon(true);
                    return thread;
                })
                : task -> {
                    Thread thread = new Thread(task, "org-push");
                    thread.start();
                    try {
                        thread.join();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                };
    }

    // ===== Appareils et réglages (personne connectée) =====

    /**
     * Enregistre l'appareil pour la personne (un appareil déjà connu change simplement de propriétaire).
     * {@code switcherHash} : empreinte du cookie des comptes mémorisés présenté par la requête, ou null. Elle remplace
     * la précédente à chaque enregistrement (cookie renouvelé, déconnexion suivie d'une autre connexion) et n'est
     * retenue que si la personne figure elle-même parmi les comptes mémorisés sous ce cookie.
     * <p>
     * Deux transactions : l'appareil, puis les rappels d'échéance. Si les rappels échouent, l'appareil reste enregistré.
     */
    public Preferences registerDevice(String username, String token, String label, String switcherHash) {
        String user = key(username);
        String hash = hash(requireToken(token));
        String name = label == null || label.isBlank() ? null : label.strip().substring(0, Math.min(120, label.strip().length()));
        String switcher = switcherHash != null && count("SELECT COUNT(*) FROM device_accounts WHERE switcher_hash = ? AND username = ? "
                + "AND membre = TRUE", switcherHash, user) > 0 ? switcherHash : null;
        Timestamp now = now();
        tx.executeWithoutResult(status -> {
            if (jdbc.update("UPDATE user_devices SET username = ?, label = ?, last_seen_at = ?, switcher_hash = ? WHERE token_hash = ?",
                    user, name, now, switcher, hash) == 0) {
                jdbc.update("INSERT INTO user_devices (username, token_hash, label, created_at, last_seen_at, switcher_hash) VALUES (?, ?, ?, ?, ?, ?)",
                        user, hash, name, now, now, switcher);
            }
            // Au-delà de la limite, les appareils les plus anciens sont oubliés
            List<Long> ids = jdbc.queryForList("SELECT id FROM user_devices WHERE username = ? ORDER BY last_seen_at DESC, id DESC", Long.class, user);
            ids.stream().skip(MAX_DEVICES_PER_USER).forEach(id -> jdbc.update("DELETE FROM user_devices WHERE id = ?", id));
        });
        try {
            tx.executeWithoutResult(status -> createDueTaskNotifications(Set.of(user)));
        } catch (RuntimeException e) {
            log.warn("Notifications d'échéance non créées à l'enregistrement de l'appareil de {}", user, e);
        }
        return preferences(user);
    }

    /** Retire l'appareil entier (pour tous ses comptes), si la personne en fait partie. */
    @Transactional
    public Preferences unregisterDevice(String username, String token) {
        String hash = hash(requireToken(token));
        devicesOf(key(username)).stream().filter(device -> hash.equals(device.get("token_hash")))
                .forEach(device -> jdbc.update("DELETE FROM user_devices WHERE id = ?", device.get("id")));
        return preferences(username);
    }

    public Preferences preferences(String username) {
        String user = key(username);
        Set<Kind> disabled = disabledKinds(user);
        List<Map<String, Object>> devices = devicesOf(user);
        boolean instant = push.configured() && devices.stream().anyMatch(device -> device.get("push_token") != null);
        return new Preferences(Arrays.stream(Kind.values())
                .map(k -> new KindSetting(k.name(), k.label(), !disabled.contains(k))).toList(), devices.size(), push.configured(), instant);
    }

    /** Types désactivés par la personne (types inconnus refusés) ; la ligne app_users doit exister. */
    @Transactional
    public Preferences updatePreferences(String username, List<String> disabledKinds) {
        TreeSet<String> names = new TreeSet<>();
        for (String name : disabledKinds == null ? List.<String>of() : disabledKinds) {
            try {
                names.add(Kind.valueOf(name).name());
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("Type de notification inconnu : " + name);
            }
        }
        jdbc.update("UPDATE app_users SET push_disabled_kinds = ? WHERE username = ?",
                names.isEmpty() ? null : String.join(",", names), key(username));
        return preferences(username);
    }

    // ===== Appareil (authentifié par son jeton) =====

    /**
     * Appareil et ses comptes (propriétaire et comptes mémorisés sur lui) ; vide si le jeton est inconnu, si tous ces
     * comptes ont été retirés par un administrateur ou si l'appareil n'a pas été enregistré par une session connectée
     * depuis {@value #DEVICE_MAX_DAYS} jours.
     */
    public Optional<Device> device(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) {
            return Optional.empty();
        }
        String hash = hash(token);
        Timestamp limit = Timestamp.valueOf(LocalDateTime.now(PARIS).minusDays(DEVICE_MAX_DAYS));
        List<String> accounts = jdbc.queryForList("SELECT x.username FROM ("
                + "SELECT d.username FROM user_devices d WHERE d.token_hash = ? AND d.last_seen_at >= ? "
                + "UNION SELECT a.username FROM user_devices d JOIN device_accounts a ON a.switcher_hash = d.switcher_hash "
                + "WHERE d.token_hash = ? AND d.last_seen_at >= ? AND a.membre = TRUE"
                + ") x LEFT JOIN app_users u ON u.username = x.username WHERE COALESCE(u.hidden, FALSE) = FALSE ORDER BY x.username",
                String.class, hash, limit, hash, limit);
        return accounts.isEmpty() ? Optional.empty()
                : jdbc.queryForList("SELECT username FROM user_devices WHERE token_hash = ?", String.class, hash).stream().findFirst()
                .map(owner -> new Device(owner, accounts));
    }

    /**
     * Compte retiré par un administrateur : ses notifications sont oubliées et plus rien ne lui est envoyé. Ses appareils
     * sont oubliés aussi, sauf ceux où d'autres comptes sont mémorisés : ils passent au plus récemment utilisé d'entre eux.
     */
    @Transactional
    public void forgetAccount(String username) {
        String user = key(username);
        for (Map<String, Object> device : jdbc.queryForList("SELECT id, switcher_hash FROM user_devices WHERE username = ?", user)) {
            Optional<String> heir = device.get("switcher_hash") == null ? Optional.empty() : jdbc.queryForList(
                    "SELECT a.username FROM device_accounts a LEFT JOIN app_users u ON u.username = a.username "
                            + "WHERE a.switcher_hash = ? AND a.membre = TRUE AND a.username <> ? AND COALESCE(u.hidden, FALSE) = FALSE "
                            + "ORDER BY a.last_used_at DESC, a.id DESC", String.class, device.get("switcher_hash"), user).stream().findFirst();
            if (heir.isPresent()) {
                jdbc.update("UPDATE user_devices SET username = ? WHERE id = ?", heir.get(), device.get("id"));
            } else {
                jdbc.update("DELETE FROM user_devices WHERE id = ?", device.get("id"));
            }
        }
        jdbc.update("DELETE FROM user_notifications WHERE username = ?", user);
    }

    /**
     * Jeton de push (Firebase) de l'appareil, transmis par l'application Android ; vide : l'appareil n'en a plus.
     * Faux si l'appareil est inconnu.
     */
    @Transactional
    public boolean registerPushToken(String deviceToken, String pushToken) {
        String hash = hash(requireToken(deviceToken));
        String value = pushToken == null || pushToken.isBlank() ? null : pushToken.strip();
        if (value != null && !PUSH_TOKEN.matcher(value).matches()) {
            throw new IllegalArgumentException("Jeton de notification incorrect");
        }
        if (value != null) {
            // Application réinstallée : son jeton de push ne reste pas attaché à l'ancien enregistrement
            jdbc.update("UPDATE user_devices SET push_token = NULL WHERE push_token = ? AND token_hash <> ?", value, hash);
        }
        return jdbc.update("UPDATE user_devices SET push_token = ? WHERE token_hash = ?", value, hash) > 0;
    }

    /**
     * Notifications à afficher maintenant sur l'appareil (au plus {@value #MAX_FEED}), pour tous ses comptes ; types
     * désactivés et pertinence sont évalués pour le compte de chaque notification. Celles devenues sans objet sont
     * terminées au passage. Celle d'un compte qui n'est pas le propriétaire de l'appareil porte la mention de ce compte.
     */
    @Transactional
    public List<Item> feed(Device device) {
        Map<String, Set<Kind>> disabled = new HashMap<>();
        Map<String, Optional<String>> members = new HashMap<>();
        // Même événement signalé à plusieurs comptes de l'appareil (message du bureau, sondage…) : une seule notification,
        // la première, dont l'identifiant ne change pas quand le compte affiché change
        Map<String, List<Map<String, Object>>> events = new LinkedHashMap<>();
        List<Object> args = new ArrayList<>(device.accounts());
        args.add(now());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, username, kind, ref_id, dedupe_key, title, body, link, remind_at "
                + "FROM user_notifications WHERE username IN (" + placeholders(device.accounts()) + ") AND dismissed_at IS NULL "
                + "AND remind_at <= ? ORDER BY remind_at, id", args.toArray());
        for (Map<String, Object> row : rows) {
            String user = (String) row.get("username");
            Kind kind = kindOf((String) row.get("kind"));
            Long ref = row.get("ref_id") == null ? null : ((Number) row.get("ref_id")).longValue();
            if (kind == null || !stillRelevant(kind, ref, user, members.computeIfAbsent(user, this::memberOf))) {
                jdbc.update("UPDATE user_notifications SET dismissed_at = ? WHERE id = ?", now(), row.get("id"));
            } else if (!disabled.computeIfAbsent(user, this::disabledKinds).contains(kind)) {
                events.computeIfAbsent((String) row.get("dedupe_key"), k -> new ArrayList<>()).add(row);
            }
        }
        List<Item> items = new ArrayList<>();
        for (List<Map<String, Object>> same : events.values()) {
            if (items.size() >= MAX_FEED) {
                break;
            }
            Map<String, Object> row = same.getFirst();
            String body = (String) row.get("body");
            if (same.stream().noneMatch(r -> device.owner().equals(r.get("username")))) {
                body = withAccount(body, accountName((String) row.get("username")));
            }
            items.add(new Item(((Number) row.get("id")).longValue(), kindOf((String) row.get("kind")).name(), (String) row.get("title"), body,
                    (String) row.get("link"), ((Timestamp) row.get("remind_at")).toLocalDateTime().toString()));
        }
        return items;
    }

    /** « Ne plus me le rappeler », ou notification ouverte : terminée pour tous les comptes de l'appareil qui l'ont reçue. */
    @Transactional
    public boolean dismiss(Device device, long id) {
        List<Long> ids = sameEvent(device, id);
        ids.forEach(n -> jdbc.update("UPDATE user_notifications SET dismissed_at = ? WHERE id = ? AND dismissed_at IS NULL", now(), n));
        return !ids.isEmpty();
    }

    /** « Me le rappeler demain » : nouvel affichage le lendemain à 9 h. */
    @Transactional
    public boolean snooze(Device device, long id) {
        Timestamp tomorrow = Timestamp.valueOf(LocalDate.now(PARIS).plusDays(1).atTime(9, 0));
        List<Long> ids = sameEvent(device, id);
        ids.forEach(n -> jdbc.update("UPDATE user_notifications SET remind_at = ?, pushed_at = NULL WHERE id = ? AND dismissed_at IS NULL",
                tomorrow, n));
        return !ids.isEmpty();
    }

    /**
     * Notification {@code id} et celles qui signalent le même événement aux autres comptes de l'appareil, non terminées.
     * Vide si elle n'appartient à aucun compte de l'appareil : rien d'autre n'est jamais modifié depuis un appareil.
     */
    private List<Long> sameEvent(Device device, long id) {
        String accounts = placeholders(device.accounts());
        List<Object> args = new ArrayList<>();
        args.add(id);
        args.addAll(device.accounts());
        args.addAll(device.accounts());
        return jdbc.queryForList("SELECT t.id FROM user_notifications n JOIN user_notifications t ON t.dedupe_key = n.dedupe_key "
                + "WHERE n.id = ? AND n.dismissed_at IS NULL AND n.username IN (" + accounts + ") "
                + "AND t.dismissed_at IS NULL AND t.username IN (" + accounts + ") ORDER BY t.id", Long.class, args.toArray());
    }

    // ===== Signal de réveil « push » =====

    /**
     * Envoie le signal de réveil aux appareils des personnes qui ont une notification à afficher maintenant et pas
     * encore signalée (création, rappel du lendemain arrivé à échéance) : tous les appareils dont le compte fait
     * partie, un seul signal par appareil et par passage. Appelé après chaque écriture qui crée une
     * notification et toutes les minutes. Un jeton refusé par le service de push est oublié ; un échec passager est
     * réessayé au passage suivant, pendant {@value #PUSH_RETRY_MINUTES} minutes.
     */
    public void dispatchPending() {
        if (!push.configured()) {
            return;
        }
        dispatchLock.lock();
        try {
            Timestamp now = now();
            Timestamp retryLimit = Timestamp.valueOf(now.toLocalDateTime().minusMinutes(PUSH_RETRY_MINUTES));
            Map<String, List<Map<String, Object>>> pending = new LinkedHashMap<>();
            jdbc.queryForList("SELECT id, username, remind_at FROM user_notifications "
                            + "WHERE pushed_at IS NULL AND dismissed_at IS NULL AND remind_at <= ? ORDER BY id", now)
                    .forEach(row -> pending.computeIfAbsent((String) row.get("username"), k -> new ArrayList<>()).add(row));
            // Appareil commun à plusieurs comptes qui ont une notification : réveillé une seule fois
            Map<Long, PushSender.Result> woken = new HashMap<>();
            pending.forEach((user, rows) -> {
                boolean failed = false;
                for (Map<String, Object> device : devicesOf(user)) {
                    if (device.get("push_token") == null) {
                        continue;
                    }
                    PushSender.Result result = woken.computeIfAbsent(((Number) device.get("id")).longValue(), deviceId -> {
                        PushSender.Result sent = push.wake((String) device.get("push_token"));
                        if (sent == PushSender.Result.UNREGISTERED) {
                            jdbc.update("UPDATE user_devices SET push_token = NULL WHERE id = ?", deviceId);
                        }
                        return sent;
                    });
                    if (result == PushSender.Result.FAILED) {
                        failed = true;
                    }
                }
                for (Map<String, Object> row : rows) {
                    if (!failed || ((Timestamp) row.get("remind_at")).before(retryLimit)) {
                        jdbc.update("UPDATE user_notifications SET pushed_at = ? WHERE id = ? AND pushed_at IS NULL", now, row.get("id"));
                    }
                }
            });
        } finally {
            dispatchLock.unlock();
        }
    }

    /** Signal de réveil dès que l'écriture en cours est validée (jamais avant : l'appareil ne trouverait rien). */
    private void dispatchAfterCommit() {
        Runnable dispatch = () -> pushExecutor.execute(() -> {
            try {
                dispatchPending();
            } catch (RuntimeException e) {
                log.warn("Signal de réveil des notifications non envoyé", e);
            }
        });
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatch.run();
                }
            });
        } else {
            dispatch.run();
        }
    }

    // ===== Création des notifications =====

    /** Écriture enregistrée dans l'Historique : notifications des personnes concernées (sauf l'auteur de l'écriture). */
    @Override
    public void onChanges(String label, List<Row> rows) {
        Map<String, String> users = deviceUsers();
        if (users.isEmpty()) {
            return;
        }
        String actor = key(currentUser.current().username());
        Map<String, List<String>> usersByMember = null;
        // Membre renommé : ses tâches et événements changent de nom de responsable sans changer de personne
        Map<String, String> renamed = new HashMap<>();
        for (Row row : rows) {
            if ("members".equals(row.table()) && row.before() != null && row.after() != null) {
                String oldName = text(row.before().get("name"));
                String newName = text(row.after().get("name"));
                if (oldName != null && newName != null && !oldName.equalsIgnoreCase(newName)) {
                    renamed.put(oldName.toLowerCase(Locale.ROOT), newName);
                }
            }
        }
        for (Row row : rows) {
            Map<String, Object> before = row.before();
            Map<String, Object> after = row.after();
            if (after == null) {
                continue;
            }
            switch (row.table()) {
                case "planning_tasks" -> {
                    String responsible = text(after.get("responsible"));
                    String previous = before == null ? null : text(before.get("responsible"));
                    if (assignable(responsible) && !sameName(responsible, previous) && !isRename(renamed, previous, responsible)
                            && !TaskStatus.isClosed(text(after.get("status")))) {
                        usersByMember = usersByMember == null ? usersByMember(users) : usersByMember;
                        String event = eventName(after.get("event_id"));
                        for (String user : usersByMember.getOrDefault(responsible.toLowerCase(Locale.ROOT), List.of())) {
                            if (!user.equals(actor)) {
                                upsert(user, Kind.TASK_ASSIGNED, row.id(), "TASK_ASSIGNED:" + row.id(), "Nouvelle tâche pour vous",
                                        "« " + text(after.get("description")) + " »" + (event == null ? "" : " — " + event),
                                        "ouvrir=tache&id=" + row.id());
                            }
                        }
                    }
                }
                case "association_events" -> {
                    String responsible = text(after.get("global_responsible"));
                    String previous = before == null ? null : text(before.get("global_responsible"));
                    if (assignable(responsible) && !sameName(responsible, previous) && !isRename(renamed, previous, responsible)) {
                        usersByMember = usersByMember == null ? usersByMember(users) : usersByMember;
                        for (String user : usersByMember.getOrDefault(responsible.toLowerCase(Locale.ROOT), List.of())) {
                            if (!user.equals(actor)) {
                                upsert(user, Kind.EVENT_RESPONSIBLE, row.id(), "EVENT_RESPONSIBLE:" + row.id(),
                                        "Vous êtes responsable d'un événement", "« " + text(after.get("name")) + " »", "ouvrir=evenements");
                            }
                        }
                    }
                }
                case "polls" -> {
                    if (before == null) {
                        for (String user : users.keySet()) {
                            if (!user.equals(actor)) {
                                upsert(user, Kind.POLL_NEW, row.id(), "POLL_NEW:" + row.id(), "Nouveau sondage",
                                        "« " + text(after.get("title")) + " » : donnez votre avis", "ouvrir=sondages&id=" + row.id());
                            }
                        }
                    }
                }
                case "user_messages" -> {
                    // Message à affichage différé : signalé le jour de son début (runDaily)
                    String start = text(after.get("start_date"));
                    if (before == null && (start == null || !LocalDate.parse(start).isAfter(LocalDate.now(PARIS)))) {
                        for (String user : users.keySet()) {
                            if (!user.equals(actor)) {
                                upsert(user, Kind.MESSAGE_NEW, row.id(), "MESSAGE_NEW:" + row.id(), "Message du bureau",
                                        text(after.get("title")), "ouvrir=messages");
                            }
                        }
                    }
                }
                case "comments" -> {
                    // Commentaire sur une tâche du planning ou un élément « À faire » dont la personne est responsable
                    if (before == null) {
                        boolean task = after.get("task_id") instanceof Number;
                        Object target = task ? after.get("task_id") : after.get("todo_id");
                        if (target instanceof Number targetId) {
                            String sql = task ? "SELECT responsible, description FROM planning_tasks WHERE id = ?"
                                    : "SELECT responsible, title FROM todo_items WHERE id = ?";
                            List<Map<String, Object>> found = jdbc.queryForList(sql, targetId.longValue());
                            String responsible = found.isEmpty() ? null : text(found.getFirst().values().iterator().next());
                            if (assignable(responsible)) {
                                usersByMember = usersByMember == null ? usersByMember(users) : usersByMember;
                                String subject = text(found.getFirst().values().stream().skip(1).findFirst().orElse(""));
                                String author = text(after.get("created_by"));
                                for (String user : usersByMember.getOrDefault(responsible.toLowerCase(Locale.ROOT), List.of())) {
                                    if (!user.equals(actor)) {
                                        upsert(user, Kind.COMMENT_NEW, row.id(), "COMMENT_NEW:" + row.id(),
                                                "Nouveau commentaire" + (author == null ? "" : " de " + author),
                                                "« " + subject + " » : " + text(after.get("body")),
                                                task ? "ouvrir=tache&id=" + targetId.longValue() : "ouvrir=a-faire");
                                    }
                                }
                            }
                        }
                    }
                }
                case "cr_links" -> {
                    if (before == null) {
                        String meeting = text(after.get("meeting_date"));
                        for (String user : users.keySet()) {
                            if (!user.equals(actor)) {
                                upsert(user, Kind.CR_NEW, row.id(), "CR_NEW:" + row.id(), "Nouveau compte rendu",
                                        text(after.get("title")) + (meeting == null ? ""
                                                : " (réunion du " + LocalDate.parse(meeting).format(FULL_DAY) + ")"),
                                        "ouvrir=cr");
                            }
                        }
                    }
                }
                default -> { }
            }
        }
        if (push.configured() && count("SELECT COUNT(*) FROM user_notifications WHERE pushed_at IS NULL AND dismissed_at IS NULL "
                + "AND remind_at <= ?", now()) > 0) {
            dispatchAfterCommit();
        }
    }

    /**
     * Compte rendu épinglé avec « Prévenir les membres » ({@code cr.CrPinController}) : sa notification — la même qu'à
     * son ajout ({@link Kind#CR_NEW}, même clé, donc jamais en double) — réapparaît sous le titre « Compte rendu à
     * lire » pour chaque compte d'un appareil, même s'il l'avait terminée, sauf {@code actor} (qui épingle) ; le réglage
     * de chacun pour ce type est respecté. Son lien ouvre l'écran des comptes rendus sur celui-ci : l'application ne
     * peut pas ouvrir le document sans un geste de la personne.
     */
    public void crPinned(long crId, String title, LocalDate meetingDate, String actor) {
        String me = key(actor);
        String body = title + (meetingDate == null ? "" : " (réunion du " + meetingDate.format(FULL_DAY) + ")");
        for (String user : deviceUsers().keySet()) {
            if (!key(user).equals(me)) {
                upsert(user, Kind.CR_NEW, crId, "CR_NEW:" + crId, "Compte rendu à lire", body, "ouvrir=cr&id=" + crId);
            }
        }
        if (push.configured() && count("SELECT COUNT(*) FROM user_notifications WHERE pushed_at IS NULL AND dismissed_at IS NULL "
                + "AND remind_at <= ?", now()) > 0) {
            dispatchAfterCommit();
        }
    }

    /**
     * Galerie photos : commentaire ou réaction sur une photo, pour son déposant s'il a un appareil. Une notification par
     * photo, mise à jour à chaque fois ; le texte ne contient jamais le commentaire.
     */
    public void photoActivity(long photoId, String owner, String album) {
        String user = key(owner);
        if (deviceUsers().containsKey(user)) {
            upsert(user, Kind.PHOTO_ACTIVITY, photoId, "PHOTO:" + photoId, "Photos",
                    "Nouveau commentaire ou nouvelle réaction sur votre photo (" + album + ")", "ouvrir=photos&id=" + photoId);
            if (push.configured()) {
                dispatchAfterCommit();
            }
        }
    }

    /**
     * Messagerie : nouveau message dans une conversation, pour ses participants ayant un appareil. Le texte indiqué ne
     * contient jamais le message lui-même (seulement « … vous a écrit »). Une notification par conversation.
     */
    public void chatMessage(Collection<String> recipients, long conversationId, String text) {
        Set<String> devices = deviceUsers().keySet();
        boolean created = false;
        for (String user : recipients) {
            if (devices.contains(user)) {
                upsert(user, Kind.CHAT_NEW, conversationId, "CHAT_NEW:" + conversationId, "Messagerie", text,
                        "ouvrir=messagerie&id=" + conversationId);
                created = true;
            }
        }
        if (created && push.configured()) {
            dispatchAfterCommit();
        }
    }

    /** Messagerie : conversation lue (ou quittée), sa notification n'a plus d'objet. */
    public void chatRead(String username, long conversationId) {
        jdbc.update("UPDATE user_notifications SET dismissed_at = ? WHERE username = ? AND dedupe_key = ? AND dismissed_at IS NULL",
                now(), username, "CHAT_NEW:" + conversationId);
    }

    /** Messagerie : termine la notification de la conversation s'il n'y reste aucun message d'autrui non lu. */
    public void dismissChatIfRead(String username, long conversationId) {
        jdbc.update("""
                UPDATE user_notifications SET dismissed_at = ?
                WHERE username = ? AND dedupe_key = ? AND dismissed_at IS NULL AND NOT EXISTS (
                    SELECT 1 FROM chat_members m JOIN chat_messages x ON x.conversation_id = m.conversation_id
                    WHERE m.conversation_id = ? AND m.username = ? AND x.id > m.last_read_id
                    AND x.sender <> m.username AND x.deleted = FALSE)
                """, now(), username, "CHAT_NEW:" + conversationId, conversationId, username);
    }

    /**
     * Chaque matin : tâches à faire dans les sept jours, éléments « À faire » arrivés à échéance, messages du bureau dont
     * l'affichage commence aujourd'hui, événements dont c'est le Jour J (pour tous),
     * puis ménage (notifications terminées depuis 30 jours ou créées depuis 90 jours, appareils non enregistrés de nouveau
     * par une session connectée depuis 6 mois).
     */
    @Transactional
    public void runDaily() {
        Map<String, String> users = deviceUsers();
        LocalDateTime now = LocalDateTime.now(PARIS);
        jdbc.update("DELETE FROM user_notifications WHERE dismissed_at < ? OR created_at < ?",
                Timestamp.valueOf(now.minusDays(30)), Timestamp.valueOf(now.minusDays(90)));
        jdbc.update("DELETE FROM user_devices WHERE last_seen_at < ?", Timestamp.valueOf(now.minusDays(DEVICE_MAX_DAYS)));
        jdbc.update("DELETE FROM device_accounts WHERE last_used_at < ?", Timestamp.valueOf(now.minusDays(180)));
        if (users.isEmpty()) {
            return;
        }
        createDueTaskNotifications(users.keySet());
        createDayJNotifications(users.keySet());
        List<Map<String, Object>> messages = jdbc.queryForList("SELECT id, title FROM user_messages WHERE start_date = ?",
                java.sql.Date.valueOf(now.toLocalDate()));
        for (Map<String, Object> message : messages) {
            long id = ((Number) message.get("id")).longValue();
            for (String user : users.keySet()) {
                insertIfAbsent(user, Kind.MESSAGE_NEW, id, "MESSAGE_NEW:" + id, "Message du bureau", (String) message.get("title"),
                        "ouvrir=messages");
            }
        }
    }

    /**
     * Tâches encore à faire (ni faites ni annulées) de ces personnes dont la date tombe dans les {@value #DUE_DAYS} jours, et éléments « À faire » non
     * faits dont elles sont responsables et dont l'échéance est atteinte, ou dépassée depuis {@value #DUE_DAYS} jours au plus
     * (une notification par élément et par date).
     */
    private void createDueTaskNotifications(Set<String> usernames) {
        Map<String, String> users = deviceUsers();
        users.keySet().retainAll(usernames);
        Map<String, List<String>> usersByMember = usersByMember(users);
        if (usersByMember.isEmpty()) {
            return;
        }
        LocalDate today = LocalDate.now(PARIS);
        LocalDate limit = today.plusDays(DUE_DAYS);
        for (PlanningTaskDto task : planning.getFullDashboard(seasons.resolve(null).getId()).tasks()) {
            if (task.taskDate() == null || task.taskDate().isBefore(today) || task.taskDate().isAfter(limit)
                    || TaskStatus.isClosed(task.status()) || !assignable(task.responsible())) {
                continue;
            }
            for (String user : usersByMember.getOrDefault(task.responsible().strip().toLowerCase(Locale.ROOT), List.of())) {
                insertIfAbsent(user, Kind.TASK_DUE, task.id(), "TASK_DUE:" + task.id() + ":" + task.taskDate(),
                        "Tâche à faire pour le " + task.taskDate().format(DAY),
                        "« " + task.description() + " »" + (task.eventName() == null ? "" : " — " + task.eventName()),
                        "ouvrir=tache&id=" + task.id());
            }
        }
        // Échéance des DUE_DAYS derniers jours seulement : au-delà, la notification terminée a été effacée par le
        // ménage (30 jours) et serait recréée
        for (Map<String, Object> todo : jdbc.queryForList("SELECT id, title, due_date, responsible FROM todo_items "
                + "WHERE done = FALSE AND due_date IS NOT NULL AND due_date <= ? AND due_date >= ? ORDER BY due_date, id",
                java.sql.Date.valueOf(today), java.sql.Date.valueOf(today.minusDays(DUE_DAYS)))) {
            String responsible = text(todo.get("responsible"));
            if (!assignable(responsible)) {
                continue;
            }
            long id = ((Number) todo.get("id")).longValue();
            LocalDate due = todo.get("due_date") instanceof java.sql.Date date ? date.toLocalDate() : LocalDate.parse(text(todo.get("due_date")));
            for (String user : usersByMember.getOrDefault(responsible.strip().toLowerCase(Locale.ROOT), List.of())) {
                insertIfAbsent(user, Kind.TODO_DUE, id, "TODO_DUE:" + id + ":" + due,
                        due.equals(today) ? "À faire : échéance aujourd'hui" : "À faire : échéance dépassée depuis le " + due.format(DAY),
                        "« " + text(todo.get("title")) + " »", "ouvrir=a-faire");
            }
        }
    }

    /**
     * Événements de la saison en cours dont le Jour J (règle de Planning › Liste, {@link #dayJDate}) est aujourd'hui :
     * une notification par événement, par personne et par date.
     */
    private void createDayJNotifications(Set<String> usernames) {
        LocalDate today = LocalDate.now(PARIS);
        var dashboard = planning.getFullDashboard(seasons.resolve(null).getId());
        for (var event : dashboard.events()) {
            // Tâches dans l'ordre du Planning : la première tâche « Jour J » de l'événement est celle de sa ligne
            Optional<PlanningTaskDto> task = dashboard.tasks().stream()
                    .filter(t -> Objects.equals(t.eventId(), event.getId()) && isDayJ(t.dayJTask(), t.description())).findFirst();
            if (event.getId() == null || !dayJDate(event.getDateJ(), task.map(PlanningTaskDto::taskDate).orElse(null),
                    task.map(PlanningTaskDto::status).orElse(null)).filter(today::equals).isPresent()) {
                continue;
            }
            for (String user : usernames) {
                insertIfAbsent(user, Kind.EVENT_DAY_J, event.getId(), "EVENT_DAY_J:" + event.getId() + ":" + today,
                        "★ Jour J — " + event.getName(), "C'est aujourd'hui !", "ouvrir=jour-j&id=" + event.getId());
            }
        }
    }

    /** Jour J de l'événement aujourd'hui (événement toujours là, date inchangée, tâche « Jour J » non annulée). */
    private boolean isDayJToday(long eventId) {
        List<LocalDate> dateJ = jdbc.queryForList("SELECT datej FROM association_events WHERE id = ?", java.sql.Date.class, eventId)
                .stream().map(d -> d == null ? null : d.toLocalDate()).toList();
        if (dateJ.isEmpty()) {
            return false;
        }
        // Même ordre que le Planning (PlanningService.sortedTasks) : date, ordre d'affichage, identifiant
        Optional<PlanningTask> task = planningTasks.findDayJTasks(eventId).stream()
                .min(Comparator.comparing(PlanningTask::getCalculatedTaskDate, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(t -> t.getDisplayOrder() == null ? Integer.MAX_VALUE : t.getDisplayOrder())
                        .thenComparing(PlanningTask::getId));
        return dayJDate(dateJ.get(0), task.map(PlanningTask::getCalculatedTaskDate).orElse(null),
                task.map(PlanningTask::getStatus).orElse(null)).filter(LocalDate.now(PARIS)::equals).isPresent();
    }

    /**
     * Jour J d'un événement, comme Planning › Liste : date de sa première tâche « Jour J » (elle a pu être déplacée),
     * sinon sa date J. Vide si cette tâche est annulée.
     */
    private static Optional<LocalDate> dayJDate(LocalDate dateJ, LocalDate dayJTaskDate, String dayJTaskStatus) {
        return TaskStatus.isCancelled(dayJTaskStatus) ? Optional.empty() : Optional.ofNullable(dayJTaskDate != null ? dayJTaskDate : dateJ);
    }

    /** Tâche « Jour J » : indicateur du serveur, sinon « JOUR J » dans la description (même règle que l'interface). */
    private static boolean isDayJ(Boolean flag, String description) {
        return flag != null ? flag : description != null && description.contains("JOUR J");
    }

    // ------------------------------------------------------------------------------------------------

    /** Notification encore utile : tâche ni faite ni annulée toujours attribuée à la personne, sondage ouvert sans sa réponse… */
    private boolean stillRelevant(Kind kind, Long ref, String user, Optional<String> member) {
        if (ref == null) {
            return true;
        }
        return switch (kind) {
            case TASK_ASSIGNED, TASK_DUE -> member.isPresent() && jdbc.queryForList(
                            "SELECT responsible FROM planning_tasks WHERE id = ? AND LOWER(status) NOT IN (LOWER(?), LOWER(?))",
                            String.class, ref, TaskStatus.DONE, TaskStatus.CANCELLED)
                    .stream().anyMatch(r -> sameName(r, member.get()));
            case TODO_DUE -> member.isPresent() && jdbc.queryForList(
                            "SELECT responsible FROM todo_items WHERE id = ? AND done = FALSE AND due_date IS NOT NULL AND due_date <= ?",
                            String.class, ref, java.sql.Date.valueOf(LocalDate.now(PARIS)))
                    .stream().anyMatch(r -> sameName(r, member.get()));
            case EVENT_RESPONSIBLE -> member.isPresent() && jdbc.queryForList(
                            "SELECT global_responsible FROM association_events WHERE id = ?", String.class, ref)
                    .stream().anyMatch(r -> sameName(r, member.get()));
            case POLL_NEW -> count("SELECT COUNT(*) FROM polls WHERE id = ? AND closed = FALSE", ref) > 0
                    && count("SELECT COUNT(*) FROM poll_votes v JOIN poll_options o ON o.id = v.option_id "
                    + "WHERE o.poll_id = ? AND LOWER(v.voter_username) = ?", ref, user) == 0;
            case MESSAGE_NEW -> count("SELECT COUNT(*) FROM user_messages WHERE id = ? AND (end_date IS NULL OR end_date >= ?)",
                    ref, java.sql.Date.valueOf(LocalDate.now(PARIS))) > 0;
            case COMMENT_NEW -> count("SELECT COUNT(*) FROM comments WHERE id = ?", ref) > 0;
            case CR_NEW -> count("SELECT COUNT(*) FROM cr_links WHERE id = ?", ref) > 0;
            case PHOTO_ACTIVITY -> count("SELECT COUNT(*) FROM photos WHERE id = ?", ref) > 0;
            case EVENT_DAY_J -> isDayJToday(ref);
            // Conversation avec un message non lu (fil « Association » : aussi pour qui ne l'a encore jamais ouvert)
            case CHAT_NEW -> count("SELECT COUNT(*) FROM chat_messages x JOIN chat_conversations c ON c.id = x.conversation_id "
                    + "LEFT JOIN chat_members m ON m.conversation_id = c.id AND m.username = ? "
                    + "WHERE c.id = ? AND x.deleted = FALSE AND x.sender <> ? "
                    + "AND ((m.username IS NULL AND c.kind = 'GENERAL') OR x.id > m.last_read_id)", user, ref, user) > 0;
        };
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    /** Événement signalé de nouveau (tâche réattribuée à la même personne…) : la notification repart de zéro. */
    private void upsert(String user, Kind kind, long ref, String dedupeKey, String title, String body, String link) {
        if (disabledKinds(user).contains(kind)) {
            return;
        }
        Timestamp now = now();
        if (jdbc.update("UPDATE user_notifications SET title = ?, body = ?, link = ?, created_at = ?, remind_at = ?, dismissed_at = NULL, "
                + "pushed_at = NULL WHERE username = ? AND dedupe_key = ?", cut(title, 200), cut(body, 500), link, now, now, user, dedupeKey) == 0) {
            insert(user, kind, ref, dedupeKey, title, body, link, now);
        }
    }

    /** Rappel quotidien : jamais recréé une fois terminé ou repoussé. */
    private void insertIfAbsent(String user, Kind kind, long ref, String dedupeKey, String title, String body, String link) {
        if (!disabledKinds(user).contains(kind)
                && count("SELECT COUNT(*) FROM user_notifications WHERE username = ? AND dedupe_key = ?", user, dedupeKey) == 0) {
            insert(user, kind, ref, dedupeKey, title, body, link, now());
        }
    }

    private void insert(String user, Kind kind, long ref, String dedupeKey, String title, String body, String link, Timestamp now) {
        jdbc.update("INSERT INTO user_notifications (username, kind, ref_id, dedupe_key, title, body, link, created_at, remind_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", user, kind.name(), ref, dedupeKey, cut(title, 200), cut(body, 500), link, now, now);
    }

    /**
     * Personnes ayant au moins un appareil enregistré, comme propriétaire ou comme compte mémorisé sur lui :
     * identifiant → nom affiché.
     */
    private Map<String, String> deviceUsers() {
        Map<String, String> users = new LinkedHashMap<>();
        jdbc.query("SELECT x.username, u.display_name FROM (SELECT d.username FROM user_devices d "
                + "UNION SELECT a.username FROM user_devices d JOIN device_accounts a ON a.switcher_hash = d.switcher_hash "
                + "WHERE a.membre = TRUE) x LEFT JOIN app_users u ON u.username = x.username "
                + "WHERE COALESCE(u.hidden, FALSE) = FALSE ORDER BY x.username", rs -> {
            users.put(rs.getString(1), rs.getString(2) == null ? rs.getString(1) : rs.getString(2));
        });
        return users;
    }

    /**
     * Appareils dont le compte fait partie : il en est propriétaire, ou il est mémorisé sur l'appareil (cookie des comptes
     * noté à l'enregistrement). Aucun pour un compte retiré par un administrateur.
     */
    private List<Map<String, Object>> devicesOf(String user) {
        return jdbc.queryForList("SELECT d.id, d.token_hash, d.push_token FROM user_devices d "
                + "WHERE (d.username = ? OR EXISTS (SELECT 1 FROM device_accounts a WHERE a.switcher_hash = d.switcher_hash "
                + "AND a.username = ? AND a.membre = TRUE)) "
                + "AND NOT EXISTS (SELECT 1 FROM app_users u WHERE u.username = ? AND u.hidden = TRUE) ORDER BY d.id", user, user, user);
    }

    /** Nom affiché du compte (nom choisi par un administrateur, sinon nom Microsoft 365). */
    private String accountName(String user) {
        return jdbc.queryForList("SELECT COALESCE(custom_name, display_name) FROM app_users WHERE username = ?", String.class, user)
                .stream().filter(name -> name != null && !name.isBlank()).findFirst().orElse(user);
    }

    /** Nom de membre (en minuscules) → comptes de {@code users} reliés à ce membre par un administrateur (identifiant de personne). */
    private Map<String, List<String>> usersByMember(Map<String, String> users) {
        Map<String, List<String>> byMember = new HashMap<>();
        Map<String, MyTasksService.LinkedMember> linked = myTasks.linkedMembers();
        users.keySet().forEach(username -> Optional.ofNullable(linked.get(username.toLowerCase(Locale.ROOT)))
                .ifPresent(member -> byMember.computeIfAbsent(member.name().strip().toLowerCase(Locale.ROOT), k -> new ArrayList<>())
                        .add(username)));
        return byMember;
    }

    private Optional<String> memberOf(String user) {
        return myTasks.memberOf(user);
    }

    private Set<Kind> disabledKinds(String user) {
        Set<Kind> disabled = new TreeSet<>();
        jdbc.queryForList("SELECT push_disabled_kinds FROM app_users WHERE username = ?", String.class, user).stream()
                .filter(Objects::nonNull).flatMap(s -> Arrays.stream(s.split(",")))
                .map(DeviceNotificationService::kindOf).filter(Objects::nonNull).forEach(disabled::add);
        return disabled;
    }

    private String eventName(Object eventId) {
        return eventId instanceof Number id
                ? jdbc.queryForList("SELECT name FROM association_events WHERE id = ?", String.class, id.longValue()).stream().findFirst().orElse(null)
                : null;
    }

    private static Kind kindOf(String name) {
        try {
            return name == null ? null : Kind.valueOf(name.strip());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean assignable(String responsible) {
        return responsible != null && !responsible.isBlank() && !UNASSIGNED.equalsIgnoreCase(responsible.strip());
    }

    /** Le responsable ne change que parce que le membre a été renommé dans la même écriture. */
    private static boolean isRename(Map<String, String> renamed, String previous, String responsible) {
        return previous != null && sameName(renamed.get(previous.strip().toLowerCase(Locale.ROOT)), responsible);
    }

    private static boolean sameName(String a, String b) {
        return a != null && b != null && a.strip().equalsIgnoreCase(b.strip());
    }

    private static String text(Object value) {
        return value == null ? null : value.toString().strip();
    }

    private static String cut(String s, int max) {
        return s == null ? "" : s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    /** Texte suivi de la mention du compte auquel la notification est adressée, dans la longueur maximale du champ. */
    private static String withAccount(String body, String name) {
        String account = cut(name.strip(), 80);
        String mention = " — compte de " + account;
        return body == null || body.isBlank() ? "Compte de " + account : cut(body, MAX_BODY - mention.length()) + mention;
    }

    private static String placeholders(Collection<?> values) {
        return String.join(", ", Collections.nCopies(values.size(), "?"));
    }

    private static String key(String username) {
        if (username == null || username.isBlank() || "anonyme".equalsIgnoreCase(username)) {
            throw new IllegalArgumentException("Compte inconnu");
        }
        return username.strip().toLowerCase(Locale.ROOT);
    }

    private static String requireToken(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) {
            throw new IllegalArgumentException("Jeton de l'appareil incorrect");
        }
        return token;
    }

    /** Empreinte SHA-256 du jeton (seule valeur conservée en base). */
    static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Timestamp now() {
        return Timestamp.valueOf(LocalDateTime.now(PARIS).withNano(0));
    }
}
