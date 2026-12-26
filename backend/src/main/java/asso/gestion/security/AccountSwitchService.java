package asso.gestion.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Comptes Microsoft 365 déjà ouverts sur un même appareil (navigateur ou application Android), permettant de passer
 * d'un compte à l'autre (geste vers le bas sur l'image du compte ou menu du compte) sans revenir sur l'écran de choix
 * de compte Microsoft.
 * <p>
 * Sécurité :
 * <ul>
 * <li>la liste mémorisée ({@code device_accounts}, cookie {@code HttpOnly} {@value #COOKIE_NAME} dont seule l'empreinte
 *     SHA-256 est en base) ne donne AUCUN droit : elle sert à afficher les comptes et à indiquer à Microsoft lequel
 *     reconnecter ({@code login_hint}) ;</li>
 * <li>le passage immédiat n'est possible que vers un compte qui s'est authentifié auprès de Microsoft dans la session
 *     HTTP en cours (son authentification complète y est conservée) ; sinon l'interface repasse par Microsoft, qui
 *     revalide le compte et ses groupes (un rôle retiré ou un compte désactivé ne peut donc pas être repris) ;</li>
 * <li>un cookie que le serveur n'a pas émis (inconnu en base) est remplacé par un jeton neuf à la connexion.</li>
 * </ul>
 * <p>
 * Nom du cookie : {@value #COOKIE_NAME}, sauf réglage {@code asso.security.accounts-cookie} (ORG_ACCOUNTS_COOKIE) —
 * utile quand plusieurs installations partagent un même hôte (les cookies ne distinguent pas les ports), ou pour
 * garder le nom sous lequel les appareils d'une installation existante ont déjà leurs comptes.
 */
@Service
public class AccountSwitchService {

    public static final String COOKIE_NAME = "ORG_ACCOUNTS";
    private static final Pattern COOKIE_NAME_PATTERN = Pattern.compile("^[A-Za-z][A-Za-z0-9_-]{0,63}$");
    /** Attribut de requête : jeton neuf émis pendant cette requête (le cookie reçu ne le porte pas encore). */
    private static final String REQUEST_TOKEN_ATTR = "org.accountsToken";
    private static final String SESSION_ACCOUNTS_ATTR = "org.sessionAccounts";
    private static final Duration COOKIE_MAX_AGE = Duration.ofDays(180);
    private static final int MAX_ACCOUNTS_PER_DEVICE = 5;
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final Pattern TOKEN_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{40,200}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Compte choisi et, s'il s'est authentifié dans la session en cours, son authentification (sinon null : repasser par Microsoft). */
    public record SwitchResult(String username, Authentication authentication) {}

    public record ConnectedAccount(String username, String displayName, String role, String avatar, boolean current) {}

    private record StoredAccount(long id, String username) {}

    private final JdbcTemplate jdbc;
    private final CurrentUserService currentUserService;
    private final String cookieName;

    public AccountSwitchService(JdbcTemplate jdbc, CurrentUserService currentUserService,
                                @Value("${asso.security.accounts-cookie:}") String cookieName) {
        this.jdbc = jdbc;
        this.currentUserService = currentUserService;
        this.cookieName = cookieName == null || cookieName.isBlank() ? COOKIE_NAME : cookieName.strip();
        if (!COOKIE_NAME_PATTERN.matcher(this.cookieName).matches() || "JSESSIONID".equalsIgnoreCase(this.cookieName)
                || "XSRF-TOKEN".equalsIgnoreCase(this.cookieName)) {
            throw new IllegalStateException("ORG_ACCOUNTS_COOKIE : nom de cookie « " + this.cookieName
                    + " » refusé (lettres, chiffres, « _ » et « - », 64 caractères au plus, hors JSESSIONID et XSRF-TOKEN)");
        }
    }

    /**
     * Mémorise le compte réellement connecté sur cet appareil (hors « Vue comme… »).
     */
    @Transactional
    public void rememberCurrent(CurrentUserService.CurrentUser user, Authentication auth,
                                HttpServletRequest request, HttpServletResponse response) {
        if (!user.member() || user.username() == null || user.username().isBlank()
                || "anonyme".equalsIgnoreCase(user.username())) {
            return;
        }
        // Jeton présenté mais inconnu du serveur (jamais émis, ou appareil oublié) : remplacé par un jeton neuf, jamais adopté
        String token = readToken(request)
                .filter(t -> request.getAttribute(REQUEST_TOKEN_ATTR) != null || known(t))
                .orElseGet(() -> issueToken(request, response));
        String hash = hash(token);
        String username = user.username().strip().toLowerCase(Locale.ROOT);
        boolean realAdmin = user.adminAccount() || user.admin();
        boolean realBureau = realAdmin || user.bureau();
        String msName = Optional.ofNullable(currentUserService.microsoftDisplayName())
                .filter(s -> !s.isBlank()).orElse(user.displayName());
        Timestamp now = now();

        // membre : plus lue, écrite pour la version précédente de l'application (retour arrière), qui ne garde que les lignes à TRUE
        if (jdbc.update("UPDATE device_accounts SET display_name = ?, membre = TRUE, bureau = ?, admin = ?, "
                        + "last_used_at = ? WHERE switcher_hash = ? AND username = ?",
                msName, realBureau, realAdmin, now, hash, username) == 0) {
            jdbc.update("INSERT INTO device_accounts (switcher_hash, username, display_name, membre, bureau, admin, "
                            + "created_at, last_used_at) VALUES (?, ?, ?, TRUE, ?, ?, ?, ?)",
                    hash, username, msName, realBureau, realAdmin, now, now);
        }

        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM device_accounts WHERE switcher_hash = ? ORDER BY last_used_at DESC, id DESC",
                Long.class, hash);
        ids.stream().skip(MAX_ACCOUNTS_PER_DEVICE).forEach(id -> jdbc.update("DELETE FROM device_accounts WHERE id = ?", id));

        // Conserve l'authentification complète dans la session HTTP tant qu'elle est active (jetons SharePoint préservés)
        if (auth != null && (!user.adminAccount() || user.admin())) {
            HttpSession session = request.getSession(false);
            if (session != null) {
                sessionAccounts(session).put(username, auth);
            }
        }
    }

    /** Comptes connectés sur cet appareil, dans un ordre stable pour que le geste alterne toujours dans le même sens. */
    public List<ConnectedAccount> listAccounts(HttpServletRequest request, String currentUsername) {
        Optional<String> token = readToken(request);
        if (token.isEmpty()) {
            return List.of();
        }
        String current = currentUsername == null ? "" : currentUsername.strip().toLowerCase(Locale.ROOT);
        return jdbc.query(
                "SELECT d.username, COALESCE(u.custom_name, u.display_name, d.display_name) AS name, "
                        + "d.admin, d.bureau, u.avatar "
                        + "FROM device_accounts d LEFT JOIN app_users u ON u.username = d.username "
                        + "WHERE d.switcher_hash = ? ORDER BY d.id ASC",
                (rs, i) -> {
                    String username = rs.getString("username");
                    boolean admin = rs.getBoolean("admin");
                    boolean bureau = rs.getBoolean("bureau");
                    String role = admin ? "Admin" : bureau ? "Bureau" : "Membre";
                    return new ConnectedAccount(username, rs.getString("name"), role, rs.getString("avatar"),
                            username.equalsIgnoreCase(current));
                },
                hash(token.get()));
    }

    /** Tout membre peut oublier un autre compte mémorisé sur cet appareil, même absent de la session. */
    @Transactional
    public List<ConnectedAccount> removeAccount(String targetUsername, HttpServletRequest request) {
        if (!currentUserService.current().member() || currentUserService.viewAs() != null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        String current = currentUserService.authenticatedUsername().strip().toLowerCase(Locale.ROOT);
        String hash = knownDeviceHash(request).orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        List<ConnectedAccount> accounts = listAccounts(request, current);
        if (accounts.stream().noneMatch(ConnectedAccount::current)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        String target = targetUsername == null ? "" : targetUsername.strip().toLowerCase(Locale.ROOT);
        if (target.equals(current)) {
            throw new IllegalArgumentException("Le compte en cours ne peut pas être retiré de cet appareil.");
        }
        if (target.isEmpty() || jdbc.update("DELETE FROM device_accounts WHERE switcher_hash = ? AND username = ?",
                hash, target) == 0) {
            throw new IllegalArgumentException("Compte non mémorisé sur cet appareil");
        }
        // Le téléphone reçoit aussi les notifications du compte qui l'a enregistré, même absent de la liste.
        jdbc.update("UPDATE user_devices SET username = ? WHERE switcher_hash = ? AND username = ?", current, hash, target);
        HttpSession session = request.getSession(false);
        if (session != null) {
            sessionAccounts(session).remove(target);
        }
        return accounts.stream().filter(a -> !a.username().equals(target)).toList();
    }

    /**
     * Compte demandé (ou compte suivant sur cet appareil si {@code targetUsername} est vide) : renvoie son
     * authentification si ce compte s'est authentifié auprès de Microsoft dans la session HTTP en cours ; sinon vide —
     * l'appelant renvoie alors vers Microsoft, qui reconnecte ce compte (devenu le « dernier utilisé », donc transmis en
     * {@code login_hint}). Aucun droit n'est jamais reconstruit à partir de la liste mémorisée.
     */
    @Transactional
    public SwitchResult switchAccount(String targetUsername, String currentUsername,
                                        HttpServletRequest request, HttpServletResponse response) {
        String token = readToken(request)
                .orElseThrow(() -> new IllegalArgumentException("Aucun autre compte connecté sur cet appareil"));
        String hash = hash(token);
        List<StoredAccount> accounts = jdbc.query(
                "SELECT id, username FROM device_accounts WHERE switcher_hash = ? ORDER BY id ASC",
                (rs, i) -> new StoredAccount(rs.getLong("id"), rs.getString("username")),
                hash);

        String current = currentUsername == null ? "" : currentUsername.strip().toLowerCase(Locale.ROOT);
        StoredAccount chosen;
        if (targetUsername != null && !targetUsername.isBlank()) {
            String wanted = targetUsername.strip().toLowerCase(Locale.ROOT);
            chosen = accounts.stream().filter(a -> a.username().equals(wanted)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Compte non connecté sur cet appareil"));
        } else {
            if (accounts.size() < 2) {
                throw new IllegalArgumentException("Aucun autre compte connecté sur cet appareil");
            }
            int idx = -1;
            for (int i = 0; i < accounts.size(); i++) {
                if (accounts.get(i).username().equals(current)) {
                    idx = i;
                    break;
                }
            }
            chosen = accounts.get((idx + 1) % accounts.size());
        }

        if (jdbc.update("UPDATE device_accounts SET last_used_at = ? WHERE id = ?", now(), chosen.id()) == 0) {
            throw new IllegalArgumentException("Compte non connecté sur cet appareil");
        }
        writeCookie(request, response, token, COOKIE_MAX_AGE);

        HttpSession session = request.getSession(false);
        return new SwitchResult(chosen.username(), session == null ? null : sessionAccounts(session).get(chosen.username()));
    }

    /** Empreinte du cookie des comptes mémorisés, sans consulter la base : rien ne dit que le serveur le connaît. */
    public Optional<String> deviceHash(HttpServletRequest request) {
        return readToken(request).map(AccountSwitchService::hash);
    }

    /** Dernier compte utilisé sous cette empreinte, sans tenir compte d'un identifiant passé dans l'adresse de retour. */
    public Optional<String> lastUsername(String deviceHash) {
        return jdbc.queryForList(
                "SELECT username FROM device_accounts WHERE switcher_hash = ? ORDER BY last_used_at DESC, id DESC LIMIT 1",
                String.class, deviceHash).stream().findFirst();
    }

    /** Dernier compte utilisé sur cet appareil : transmis en {@code login_hint} lors d'une reconnexion silencieuse. */
    public Optional<String> lastUsedUsername(HttpServletRequest request) {
        return readToken(request).flatMap(token -> {
            List<String> usernames = jdbc.queryForList(
                    "SELECT username FROM device_accounts WHERE switcher_hash = ? ORDER BY last_used_at DESC, id DESC",
                    String.class, hash(token));
            // Changement de compte (?compte=…) : le compte demandé, s'il fait partie des comptes de cet appareil
            String wanted = Optional.ofNullable(request.getParameter("compte")).map(c -> c.strip().toLowerCase(Locale.ROOT)).orElse("");
            return usernames.contains(wanted) ? Optional.of(wanted) : usernames.stream().findFirst();
        });
    }

    /**
     * Empreinte du cookie des comptes mémorisés présenté par la requête, si le serveur connaît ce cookie (au moins un
     * compte mémorisé) ; vide s'il est absent, forgé ou oublié. Elle relie l'appareil des notifications aux comptes
     * ouverts sur lui (DeviceNotificationService) ; le jeton lui-même ne sort jamais de cette classe.
     */
    public Optional<String> knownDeviceHash(HttpServletRequest request) {
        return readToken(request).filter(this::known).map(AccountSwitchService::hash);
    }

    /**
     * Déconnexion explicite : oublie tous les comptes mémorisés sur cet appareil et efface le cookie.
     */
    @Transactional
    public void clearDeviceAccounts(HttpServletRequest request, HttpServletResponse response, Authentication auth) {
        cookieToken(request).ifPresent(token ->
                jdbc.update("DELETE FROM device_accounts WHERE switcher_hash = ?", hash(token)));
        writeCookie(request, response, "", Duration.ZERO);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Authentication> sessionAccounts(HttpSession session) {
        Object existing = session.getAttribute(SESSION_ACCOUNTS_ATTR);
        if (existing instanceof Map<?, ?> map) {
            return (Map<String, Authentication>) map;
        }
        Map<String, Authentication> created = new HashMap<>();
        session.setAttribute(SESSION_ACCOUNTS_ATTR, created);
        return created;
    }

    /** Jeton des comptes mémorisés de la requête : celui émis pendant cette requête, sinon celui du cookie. */
    private Optional<String> readToken(HttpServletRequest request) {
        if (request == null) {
            return Optional.empty();
        }
        if (request.getAttribute(REQUEST_TOKEN_ATTR) instanceof String attr && TOKEN_PATTERN.matcher(attr).matches()) {
            return Optional.of(attr);
        }
        return cookieToken(request);
    }

    /** Jeton bien formé présenté par le cookie de la requête. */
    private Optional<String> cookieToken(HttpServletRequest request) {
        Cookie[] cookies = request == null ? null : request.getCookies();
        if (cookies == null) {
            return Optional.empty();
        }
        for (Cookie cookie : cookies) {
            if (cookieName.equals(cookie.getName()) && cookie.getValue() != null
                    && TOKEN_PATTERN.matcher(cookie.getValue()).matches()) {
                return Optional.of(cookie.getValue());
            }
        }
        return Optional.empty();
    }

    /** Vrai si le serveur a émis ce jeton et y a mémorisé au moins un compte. */
    private boolean known(String token) {
        Integer accounts = jdbc.queryForObject("SELECT COUNT(*) FROM device_accounts WHERE switcher_hash = ?", Integer.class, hash(token));
        return accounts != null && accounts > 0;
    }

    private String issueToken(HttpServletRequest request, HttpServletResponse response) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        request.setAttribute(REQUEST_TOKEN_ATTR, token);
        writeCookie(request, response, token, COOKIE_MAX_AGE);
        return token;
    }

    /**
     * Écrit le cookie (ou l'efface : valeur vide, durée nulle), sans attribut {@code Domain} (cookie propre à l'hôte
     * qui l'a posé).
     */
    private void writeCookie(HttpServletRequest request, HttpServletResponse response,
                             String value, Duration maxAge) {
        if (response == null) {
            return;
        }
        ResponseCookie cookie = ResponseCookie.from(cookieName, value)
                .httpOnly(true)
                .secure(request != null && request.isSecure())
                .sameSite("Lax")
                .path("/")
                .maxAge(maxAge)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Timestamp now() {
        return Timestamp.valueOf(LocalDateTime.now(PARIS).withNano(0));
    }
}
