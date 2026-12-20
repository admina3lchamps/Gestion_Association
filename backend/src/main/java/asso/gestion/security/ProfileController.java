package asso.gestion.security;

import asso.gestion.config.AppEnvironment;
import asso.gestion.config.SourceCode;
import asso.gestion.settings.UserAppearanceService;
import asso.gestion.settings.UserAppearanceService.DeviceAppearancePayload;
import asso.gestion.settings.UserAppearanceService.UserAppearances;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Menu de l'utilisateur : « Mon compte » (profil, image), « Thème » personnel par appareil et « À propos » (version,
 * adresse du code source).
 * Données lues et écrites dans la table {@code app_users} ; chacun ne modifie que son propre profil.
 */
@RestController
public class ProfileController {

    /** Image recadrée par le navigateur (JPEG ou PNG, 256 × 256), en « data URL ». */
    private static final Pattern AVATAR = Pattern.compile("^data:image/(jpeg|png|webp);base64,[A-Za-z0-9+/=]+$");
    /** Longueur maximale de la « data URL » (≈ 200 Ko d'image une fois décodée du Base64). */
    private static final int MAX_AVATAR_LENGTH = 300_000;

    public record AvatarPayload(String image) {}

    private final JdbcTemplate jdbc;
    private final CurrentUserService currentUser;
    private final UserAppearanceService userAppearance;
    private final String version;
    private final AppEnvironment environment;
    private final SourceCode sourceCode;

    public ProfileController(JdbcTemplate jdbc, CurrentUserService currentUser,
                             UserAppearanceService userAppearance,
                             @Value("${asso.version:dev}") String version, AppEnvironment environment,
                             SourceCode sourceCode) {
        this.environment = environment;
        this.sourceCode = sourceCode;
        this.jdbc = jdbc;
        this.currentUser = currentUser;
        this.userAppearance = userAppearance;
        this.version = version;
    }

    /**
     * Version de l'application, environnement (« prod » ou « dev » : bandeau de l'application de développement), auteur et
     * adresse du code source, proposée à tous les membres dans « À propos » (licence AGPL-3.0, {@link SourceCode}).
     * Sans le champ {@code sourceUrl} quand l'association a masqué le lien : « À propos » ne l'affiche alors pas.
     */
    @GetMapping("/api/version")
    public Map<String, String> version() {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("version", version);
        body.put("environment", environment.name());
        body.put("author", sourceCode.author());
        if (sourceCode.linkShown()) {
            body.put("sourceUrl", sourceCode.url());
        }
        return body;
    }

    /** Nom, rôle, identifiant Microsoft, connexion précédente et image. */
    @GetMapping("/api/me/profile")
    public Map<String, Object> profile() {
        CurrentUserService.CurrentUser u = currentUser.current();
        String key = u.username().toLowerCase(Locale.ROOT);
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("username", u.username());
        profile.put("displayName", u.displayName());
        profile.put("role", u.admin() ? "Admin" : u.bureau() ? "Bureau" : "Membre");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT display_name, avatar, previous_seen, last_seen FROM app_users WHERE username = ?", key);
        Map<String, Object> row = rows.isEmpty() ? Map.of() : rows.get(0);
        profile.put("microsoftName", row.getOrDefault("display_name", u.displayName()));
        profile.put("avatar", row.get("avatar"));
        profile.put("previousLogin", toDate(row.get("previous_seen")));
        profile.put("lastSeen", toDate(row.get("last_seen")));
        return profile;
    }

    /** Remplace l'image du compte (format et taille vérifiés). */
    @PutMapping("/api/me/avatar")
    public Map<String, Object> setAvatar(@RequestBody AvatarPayload payload) {
        String image = payload == null ? null : payload.image();
        if (image == null || image.length() > MAX_AVATAR_LENGTH || !AVATAR.matcher(image).matches()) {
            throw new IllegalArgumentException("Image invalide ou trop lourde (JPEG, PNG ou WebP, 200 Ko au maximum)");
        }
        save(image);
        return profile();
    }

    @DeleteMapping("/api/me/avatar")
    public ResponseEntity<Map<String, Object>> removeAvatar() {
        save(null);
        return ResponseEntity.ok(profile());
    }

    /** Enregistre le thème personnel de l'utilisateur pour l'appareil courant ({@code desktop} ou {@code mobile}). */
    @PutMapping("/api/me/appearance")
    public UserAppearances setAppearance(@RequestBody DeviceAppearancePayload payload) {
        CurrentUserService.CurrentUser u = currentUser.current();
        return userAppearance.save(u.username(), u.displayName(), payload);
    }

    /** Enregistre l'image (ou null) ; crée la ligne app_users si le compte n'y est pas encore. */
    private void save(String image) {
        CurrentUserService.CurrentUser u = currentUser.current();
        String key = u.username().toLowerCase(Locale.ROOT);
        if (jdbc.update("UPDATE app_users SET avatar = ? WHERE username = ?", image, key) == 0) {
            jdbc.update("INSERT INTO app_users (username, display_name, last_seen, avatar) VALUES (?, ?, ?, ?)",
                    key, u.displayName(), Timestamp.valueOf(LocalDateTime.now()), image);
        }
    }

    private static Object toDate(Object value) {
        return value instanceof Timestamp t ? t.toLocalDateTime().toString() : value;
    }
}
