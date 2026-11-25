package asso.gestion.settings;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Préférences d'apparence propres à chaque utilisateur, gérées séparément pour l'ordinateur ({@code desktop}) et pour
 * le smartphone ({@code mobile}). L'application détecte automatiquement le type d'appareil et applique uniquement le
 * thème correspondant. La taille des vignettes de la galerie photos ({@code photoSize}), choisie dans l'écran Photos,
 * y est gardée de la même façon : une valeur par appareil, absente tant que la personne suit la taille par défaut.
 */
@Service
public class UserAppearanceService {

    private static final Set<String> DEVICES = Set.of("desktop", "mobile");
    private static final Set<String> DENSITIES = Set.of("compact", "comfort");
    private static final Set<String> CLOSE_MODES = Set.of("both", "cross", "swipe");
    /** Onglets d'une rubrique sur smartphone : barre défilante, ou bouton ☰ qui déroule leur liste */
    private static final Set<String> SUB_NAVS = Set.of("tabs", "menu");
    private static final Set<Integer> FONT_SCALES = Set.of(85, 100, 110, 120, 135, 150);
    private static final Set<String> DETAIL_NAVS = Set.of("top", "sides", "none");
    /**
     * Taille des vignettes de la galerie photos, de la plus petite à la plus grande : les trois tailles du réglage des
     * administrateurs pour le smartphone ({@code SettingsService.PHOTO_THUMB_SIZES}) et une plus petite.
     */
    private static final Set<String> PHOTO_SIZES = Set.of("xsmall", "small", "large", "xlarge");

    public record DeviceAppearancePayload(String device, Map<String, Object> appearance) {}

    public record UserAppearances(Map<String, Object> desktop, Map<String, Object> mobile) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public UserAppearanceService(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public UserAppearances load(String username) {
        if (username == null || username.isBlank()) {
            return new UserAppearances(null, null);
        }
        String key = username.toLowerCase(Locale.ROOT);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT desktop_appearance, mobile_appearance FROM app_users WHERE username = ?", key);
        if (rows.isEmpty()) {
            return new UserAppearances(null, null);
        }
        Map<String, Object> row = rows.getFirst();
        return new UserAppearances(
                parseJson((String) row.get("desktop_appearance")),
                parseJson((String) row.get("mobile_appearance")));
    }

    public UserAppearances save(String username, String displayName, DeviceAppearancePayload payload) {
        if (payload == null || payload.device() == null) {
            throw new IllegalArgumentException("Type d'appareil manquant (desktop ou mobile)");
        }
        String device = payload.device().strip().toLowerCase(Locale.ROOT);
        if (!DEVICES.contains(device)) {
            throw new IllegalArgumentException("Type d'appareil inconnu : " + payload.device());
        }
        boolean mobile = "mobile".equals(device);
        String serialized = sanitizeAndSerialize(payload.appearance(), mobile);

        String key = username.toLowerCase(Locale.ROOT);
        String column = mobile ? "mobile_appearance" : "desktop_appearance";
        if (jdbc.update("UPDATE app_users SET " + column + " = ? WHERE username = ?", serialized, key) == 0) {
            jdbc.update("INSERT INTO app_users (username, display_name, last_seen, " + column + ") VALUES (?, ?, ?, ?)",
                    key, displayName, Timestamp.valueOf(LocalDateTime.now()), serialized);
        }
        return load(username);
    }

    private String sanitizeAndSerialize(Map<String, Object> raw, boolean mobile) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        Map<String, Object> clean = new LinkedHashMap<>();
        if (raw.get("dark") instanceof Boolean dark) {
            clean.put("dark", dark);
        }
        if (raw.containsKey("density") && raw.get("density") != null) {
            String density = String.valueOf(raw.get("density")).strip().toLowerCase(Locale.ROOT);
            if (!DENSITIES.contains(density)) {
                throw new IllegalArgumentException("Densité inconnue : " + density);
            }
            clean.put("density", density);
        }
        if (raw.get("fontScale") instanceof Number n) {
            int scale = n.intValue();
            if (!FONT_SCALES.contains(scale)) {
                throw new IllegalArgumentException("Taille du texte invalide : " + scale);
            }
            clean.put("fontScale", scale);
        }
        if (raw.containsKey("detailNav") && raw.get("detailNav") != null) {
            String detailNav = String.valueOf(raw.get("detailNav")).strip().toLowerCase(Locale.ROOT);
            if (!DETAIL_NAVS.contains(detailNav)) {
                throw new IllegalArgumentException("Position des flèches inconnue : " + detailNav);
            }
            clean.put("detailNav", detailNav);
        }
        if (raw.containsKey("photoSize") && raw.get("photoSize") != null) {
            if (!(raw.get("photoSize") instanceof String photoSize) || !PHOTO_SIZES.contains(photoSize)) {
                throw new IllegalArgumentException("Taille des vignettes inconnue");
            }
            clean.put("photoSize", photoSize);
        }
        // Paramètres spécifiques au smartphone uniquement enregistrés dans le profil mobile
        if (mobile) {
            if (raw.containsKey("closeMode") && raw.get("closeMode") != null) {
                String closeMode = String.valueOf(raw.get("closeMode")).strip().toLowerCase(Locale.ROOT);
                if (!CLOSE_MODES.contains(closeMode)) {
                    throw new IllegalArgumentException("Mode de fermeture inconnu : " + closeMode);
                }
                clean.put("closeMode", closeMode);
            }
            if (raw.containsKey("subNav") && raw.get("subNav") != null) {
                String subNav = String.valueOf(raw.get("subNav")).strip().toLowerCase(Locale.ROOT);
                if (!SUB_NAVS.contains(subNav)) {
                    throw new IllegalArgumentException("Disposition des onglets inconnue : " + subNav);
                }
                clean.put("subNav", subNav);
            }
            if (raw.get("detailSwipe") instanceof Boolean swipe) {
                clean.put("detailSwipe", swipe);
            }
        }
        if (clean.isEmpty()) {
            return null;
        }
        try {
            return json.writeValueAsString(clean);
        } catch (Exception e) {
            throw new IllegalArgumentException("Préférences d'apparence invalides", e);
        }
    }

    private Map<String, Object> parseJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return json.readValue(raw, new TypeReference<>() {});
        } catch (Exception e) {
            return null;
        }
    }
}
