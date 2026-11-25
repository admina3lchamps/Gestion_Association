package asso.gestion.config;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Réglages de l'identité de l'association enregistrés par les administrateurs : textes dans {@code app_settings}
 * (clés {@code org_…}, une clé absente = pas de réglage) et logo choisi dans {@code org_logo} (une seule ligne, image
 * PNG en base64). {@link Organization} les lit ici — et non par {@code SettingsService}, qui dépend d'elle ;
 * {@code OrganizationSettingsService} y écrit après validation.
 */
@Component
public class OrganizationStore implements Organization.Source {

    public static final String NAME = "org_name";
    public static final String SHORT_NAME = "org_short_name";
    public static final String APP_NAME = "org_app_name";
    public static final String SINCE = "org_since";
    /** « true » : année de création masquée dans « À propos », même si une année est réglée ou configurée */
    public static final String SINCE_HIDDEN = "org_since_hidden";
    public static final String WELCOME = "org_welcome";
    public static final List<String> KEYS = List.of(NAME, SHORT_NAME, APP_NAME, SINCE, SINCE_HIDDEN, WELCOME);

    /** Logo choisi : image PNG et son numéro. */
    public record Logo(long version, byte[] png) {}

    private final JdbcTemplate jdbc;
    /** Dernier numéro de logo donné par ce serveur : un numéro ne sert jamais deux fois, même après un retrait. */
    private final AtomicLong lastVersion = new AtomicLong();

    public OrganizationStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Organization.Custom read() {
        Map<String, String> texts = new HashMap<>();
        jdbc.query("SELECT setting_key, setting_value FROM app_settings WHERE setting_key IN ('" + String.join("', '", KEYS) + "')",
                rs -> {
                    texts.put(rs.getString(1), rs.getString(2));
                });
        long[] logo = {0, 0, 0};
        jdbc.query("SELECT version, width, height FROM org_logo WHERE id = 1", rs -> {
            logo[0] = rs.getLong(1);
            logo[1] = rs.getInt(2);
            logo[2] = rs.getInt(3);
        });
        return new Organization.Custom(texts.getOrDefault(NAME, ""), texts.getOrDefault(SHORT_NAME, ""),
                texts.getOrDefault(APP_NAME, ""), texts.getOrDefault(SINCE, ""),
                Boolean.parseBoolean(texts.getOrDefault(SINCE_HIDDEN, "false")), texts.getOrDefault(WELCOME, ""),
                logo[0], (int) logo[1], (int) logo[2]);
    }

    /** Enregistre des réglages (clé → valeur déjà validée) ; une valeur vide retire le réglage. */
    @Transactional
    public void write(Map<String, String> values) {
        values.forEach((key, value) -> {
            if (!KEYS.contains(key)) {
                throw new IllegalArgumentException("Réglage inconnu : " + key);
            }
            if (value == null || value.isEmpty()) {
                jdbc.update("DELETE FROM app_settings WHERE setting_key = ?", key);
            } else if (jdbc.update("UPDATE app_settings SET setting_value = ? WHERE setting_key = ?", value, key) == 0) {
                jdbc.update("INSERT INTO app_settings (setting_key, setting_value) VALUES (?, ?)", key, value);
            }
        });
    }

    /** Logo choisi par les administrateurs ; null : logo d'origine. */
    public Logo logo() {
        return jdbc.query("SELECT version, content FROM org_logo WHERE id = 1",
                rs -> rs.next() ? new Logo(rs.getLong(1), Base64.getDecoder().decode(rs.getString(2))) : null);
    }

    /**
     * Remplace le logo par cette image PNG (produite par {@link OrganizationLogo#normalize}) et rend son numéro,
     * supérieur à tous ceux déjà donnés : l'heure de l'enregistrement, en millisecondes.
     */
    @Transactional
    public long saveLogo(OrganizationLogo.Image image, String username) {
        Long current = jdbc.query("SELECT version FROM org_logo WHERE id = 1", rs -> rs.next() ? rs.getLong(1) : null);
        long floor = Math.max(current == null ? 0 : current, lastVersion.get()) + 1;
        long version = lastVersion.updateAndGet(last -> Math.max(Math.max(last + 1, floor), System.currentTimeMillis()));
        jdbc.update("DELETE FROM org_logo");
        jdbc.update("INSERT INTO org_logo (id, version, content, width, height, updated_at, updated_by) VALUES (1, ?, ?, ?, ?, ?, ?)",
                version, Base64.getEncoder().encodeToString(image.png()), image.width(), image.height(),
                Timestamp.valueOf(LocalDateTime.now()), username);
        return version;
    }

    /**
     * Logo relu d'une sauvegarde, avec son numéro d'alors (appelé dans la transaction de l'import, table déjà vidée) ;
     * un logo choisi ensuite aura un numéro plus grand.
     */
    public void restoreLogo(long version, OrganizationLogo.Image image, LocalDateTime updatedAt, String username) {
        lastVersion.accumulateAndGet(version, Math::max);
        jdbc.update("INSERT INTO org_logo (id, version, content, width, height, updated_at, updated_by) VALUES (1, ?, ?, ?, ?, ?, ?)",
                version, Base64.getEncoder().encodeToString(image.png()), image.width(), image.height(),
                Timestamp.valueOf(updatedAt), username);
    }

    /** Retire le logo choisi (retour au logo d'origine) ; faux s'il n'y en avait pas. */
    @Transactional
    public boolean deleteLogo() {
        Long current = jdbc.query("SELECT version FROM org_logo WHERE id = 1", rs -> rs.next() ? rs.getLong(1) : null);
        if (current != null) {
            lastVersion.accumulateAndGet(current, Math::max);
        }
        return jdbc.update("DELETE FROM org_logo") > 0;
    }
}
