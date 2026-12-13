package asso.gestion.security;

import asso.gestion.mytasks.MyTasksService;
import asso.gestion.photo.ImageSignature;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Image de profil montrée aux autres membres (pastille ronde à côté d'un nom). L'image que chacun choisit dans
 * « Mon compte » ({@link ProfileController}, {@code app_users.avatar}) est visible de tous les membres connectés.
 * <p>
 * Deux lectures, pour ne jamais alourdir les autres réponses : un annuaire léger « noms → image », sans les images,
 * et l'image elle-même, servie à part sous une adresse qui change avec elle (le navigateur la garde en cache).
 * L'identifiant d'une image ne dit pas le compte. Un compte retiré de la liste par un administrateur
 * ({@code hidden}) n'y figure plus. Le type renvoyé est lu dans le contenu ({@link ImageSignature}) : ce qui n'est pas
 * une image JPEG, PNG ou WebP n'est jamais servi.
 */
@RestController
public class AvatarController {

    /**
     * Une image : identifiant de son adresse (c'est aussi la clé du compte, {@link #keyOf}), version (change quand
     * l'image change), noms sous lesquels la personne peut être affichée — nom du compte Microsoft, nom choisi par un
     * administrateur, nom du membre du planning relié au compte par un administrateur ({@link MyTasksService#linkedMembers} :
     * identifiant de personne, jamais le nom) — et personne reliée au compte par un administrateur
     * ({@code user_member_links.person_id}, null sans lien confirmé). Les entrées sont rangées du compte ouvert le plus
     * récemment au plus ancien : une personne reliée à plusieurs comptes qui ont chacun une image prend celle du premier.
     */
    public record Entry(String id, String v, List<String> names, Long person) {}

    private static final Pattern DATA_URL = Pattern.compile("^data:image/(?:jpeg|png|webp);base64,([A-Za-z0-9+/=]+)$");

    private final JdbcTemplate jdbc;
    private final MyTasksService myTasks;

    public AvatarController(JdbcTemplate jdbc, MyTasksService myTasks) {
        this.jdbc = jdbc;
        this.myTasks = myTasks;
    }

    /** Annuaire des images de profil : une entrée par compte qui en a choisi une. */
    @GetMapping("/api/avatars")
    public List<Entry> directory() {
        List<Entry> entries = new ArrayList<>();
        Map<String, MyTasksService.LinkedMember> linked = myTasks.linkedMembers();
        // Personne reliée par un administrateur, même absente de la saison en cours (lien confirmé seulement)
        Map<String, Long> persons = new HashMap<>();
        jdbc.query("SELECT username, person_id FROM user_member_links WHERE admin_confirmed = TRUE AND person_id IS NOT NULL",
                rs -> {
                    persons.put(rs.getString("username").strip().toLowerCase(Locale.ROOT), rs.getLong("person_id"));
                });
        jdbc.query("SELECT username, display_name, custom_name, CHAR_LENGTH(avatar) AS size, RIGHT(avatar, 24) AS tail "
                + "FROM app_users WHERE avatar IS NOT NULL AND hidden = FALSE "
                + "ORDER BY CASE WHEN last_seen IS NULL THEN 1 ELSE 0 END, last_seen DESC, username", rs -> {
            String username = rs.getString("username");
            String microsoftName = rs.getString("display_name");
            String chosenName = rs.getString("custom_name");
            Set<String> names = new LinkedHashSet<>();
            for (String name : new String[] {microsoftName, chosenName}) {
                if (name != null && !name.isBlank()) {
                    names.add(name.trim());
                }
            }
            // Membre du planning relié au compte par un administrateur (rien n'est deviné)
            Optional.ofNullable(linked.get(username.toLowerCase(Locale.ROOT))).map(m -> m.name().trim())
                    .filter(name -> !name.isEmpty()).ifPresent(names::add);
            String version = Integer.toHexString((rs.getInt("size") + ":" + rs.getString("tail")).hashCode());
            entries.add(new Entry(keyOf(username), version, List.copyOf(names),
                    persons.get(username.strip().toLowerCase(Locale.ROOT))));
        });
        return entries;
    }

    /** Image d'un compte, désignée par l'identifiant de l'annuaire ; gardée en cache par le navigateur. */
    @GetMapping("/api/avatars/{id}")
    public ResponseEntity<byte[]> image(@PathVariable String id) {
        for (String username : jdbc.queryForList(
                "SELECT username FROM app_users WHERE avatar IS NOT NULL AND hidden = FALSE", String.class)) {
            if (!id.equals(keyOf(username))) {
                continue;
            }
            List<String> stored = jdbc.queryForList("SELECT avatar FROM app_users WHERE username = ?", String.class, username);
            Matcher image = stored.isEmpty() || stored.get(0) == null ? null : DATA_URL.matcher(stored.get(0));
            if (image != null && image.matches()) {
                try {
                    // Type lu dans le contenu, jamais dans l'en-tête fourni à l'enregistrement : ce qui n'est pas une
                    // image JPEG, PNG ou WebP n'est pas servi
                    byte[] content = Base64.getDecoder().decode(image.group(1));
                    Optional<String> type = ImageSignature.detect(content);
                    if (type.isPresent()) {
                        return ResponseEntity.ok()
                                .contentType(MediaType.parseMediaType(type.get()))
                                .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePrivate().immutable())
                                .body(content);
                    }
                } catch (IllegalArgumentException invalid) {
                    // Base64 invalide : introuvable
                }
                break;
            }
        }
        throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    /**
     * Clé de l'image d'un compte (identifiant de l'annuaire), portée par les réponses qui nomment ce compte (auteur
     * d'un commentaire, d'une modification, d'un message…) : la pastille retrouve l'image par le compte, pas par le nom
     * affiché. Calculée qu'il ait une image ou non ; null sans compte.
     */
    public static String keyOf(String username) {
        return username == null || username.isBlank() ? null : idOf(username.strip().toLowerCase(Locale.ROOT));
    }

    /** Identifiant stable d'une image, qui ne permet pas de retrouver le compte. */
    static String idOf(String username) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(("avatar:" + username).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 20);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
