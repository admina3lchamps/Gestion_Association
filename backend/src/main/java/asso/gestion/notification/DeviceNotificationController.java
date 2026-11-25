package asso.gestion.notification;

import asso.gestion.notification.DeviceNotificationService.Device;
import asso.gestion.notification.DeviceNotificationService.Item;
import asso.gestion.notification.DeviceNotificationService.Preferences;
import asso.gestion.security.AccountSwitchService;
import asso.gestion.security.CurrentUserService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Notifications de l'application Android.
 * <ul>
 *   <li>{@code /api/me/notifications/push} et {@code /api/me/notifications/devices} : réglages et enregistrement de
 *       l'appareil par la personne connectée (session, tout membre). L'enregistrement note aussi, par son empreinte, le
 *       cookie des comptes mémorisés sur l'appareil (changement de compte) ;</li>
 *   <li>{@code /api/device/notifications} et {@code /api/device/push-token} : appels de l'application Android en arrière-plan, sans session ni cookie,
 *       authentifiés par le jeton de l'appareil (en-tête {@value #DEVICE_HEADER}). Ils ne donnent accès qu'aux
 *       notifications des comptes de l'appareil : celui qui l'a enregistré et ceux qui ont été ouverts sur lui (comptes
 *       mémorisés sous ce cookie), quel que soit le compte affiché (SecurityConfig : accès libre, sans jeton CSRF).</li>
 * </ul>
 */
@RestController
public class DeviceNotificationController {

    static final String DEVICE_HEADER = "X-Org-Device";

    public record DevicePayload(String token, String label) {}

    public record PreferencesPayload(List<String> disabledKinds) {}

    public record PushTokenPayload(String token) {}

    private final DeviceNotificationService notifications;
    private final CurrentUserService currentUser;
    private final AccountSwitchService accountSwitch;
    private final JdbcTemplate jdbc;

    public DeviceNotificationController(DeviceNotificationService notifications, CurrentUserService currentUser,
                                        AccountSwitchService accountSwitch, JdbcTemplate jdbc) {
        this.notifications = notifications;
        this.currentUser = currentUser;
        this.accountSwitch = accountSwitch;
        this.jdbc = jdbc;
    }

    // ===== Personne connectée =====

    @GetMapping("/api/me/notifications/push")
    public Preferences preferences() {
        return notifications.preferences(account());
    }

    @PutMapping("/api/me/notifications/push")
    public Preferences updatePreferences(@RequestBody PreferencesPayload payload) {
        return notifications.updatePreferences(account(), payload == null ? null : payload.disabledKinds());
    }

    @PostMapping("/api/me/notifications/devices")
    public Preferences registerDevice(@RequestBody DevicePayload payload, HttpServletRequest request) {
        if (payload == null) {
            throw new IllegalArgumentException("Appareil manquant");
        }
        return notifications.registerDevice(account(), payload.token(), payload.label(),
                accountSwitch.knownDeviceHash(request).orElse(null));
    }

    @PostMapping("/api/me/notifications/devices/unregister")
    public Preferences unregisterDevice(@RequestBody DevicePayload payload) {
        if (payload == null) {
            throw new IllegalArgumentException("Appareil manquant");
        }
        return notifications.unregisterDevice(account(), payload.token());
    }

    // ===== Application Android (jeton de l'appareil) =====

    @GetMapping("/api/device/notifications")
    public List<Item> feed(HttpServletRequest request) {
        return notifications.feed(device(deviceToken(request)));
    }

    @PostMapping("/api/device/notifications/{id}/dismiss")
    public Map<String, Boolean> dismiss(HttpServletRequest request, @PathVariable long id) {
        return Map.of("done", notifications.dismiss(device(deviceToken(request)), id));
    }

    @PostMapping("/api/device/notifications/{id}/snooze")
    public Map<String, Boolean> snooze(HttpServletRequest request, @PathVariable long id) {
        return Map.of("done", notifications.snooze(device(deviceToken(request)), id));
    }

    /** Jeton de push (Firebase) de l'appareil : il reçoit alors ses notifications immédiatement. */
    @PutMapping("/api/device/push-token")
    public Map<String, Boolean> pushToken(HttpServletRequest request,
                                          @RequestBody(required = false) PushTokenPayload payload) {
        String token = deviceToken(request);
        device(token);
        return Map.of("done", notifications.registerPushToken(token, payload == null ? null : payload.token()));
    }

    // ------------------------------------------------------------------------------------------------

    /** Jeton de l'appareil : en-tête {@value #DEVICE_HEADER}. */
    private static String deviceToken(HttpServletRequest request) {
        return request.getHeader(DEVICE_HEADER);
    }

    private Device device(String token) {
        return notifications.device(token)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Appareil inconnu"));
    }

    /** Compte de la personne connectée (ligne app_users créée si besoin) ; refusé en « Vue comme une autre personne ». */
    private String account() {
        String username = currentUser.current().username();
        if (username == null || username.isBlank() || "anonyme".equalsIgnoreCase(username)) {
            throw new IllegalArgumentException("Compte inconnu");
        }
        if (currentUser.viewAs() != null) {
            throw new IllegalArgumentException("Les notifications se règlent depuis votre propre compte");
        }
        String key = username.strip().toLowerCase(Locale.ROOT);
        Integer known = jdbc.queryForObject("SELECT COUNT(*) FROM app_users WHERE username = ?", Integer.class, key);
        if (known == null || known == 0) {
            try {
                jdbc.update("INSERT INTO app_users (username, display_name, last_seen) VALUES (?, ?, NULL)", key,
                        currentUser.current().displayName() == null ? key : currentUser.current().displayName());
            } catch (DataAccessException e) {
                // Ajouté entre-temps par une autre requête
            }
        }
        return key;
    }
}
