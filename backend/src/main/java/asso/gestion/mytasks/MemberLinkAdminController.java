package asso.gestion.mytasks;

import asso.gestion.config.Organization;
import asso.gestion.admin.AdminEntryService;
import asso.gestion.mail.ExternalEmail;
import asso.gestion.notification.DeviceNotificationService;
import asso.gestion.security.OrgSecurityProperties;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.*;

/**
 * Administration › Comptes (administrateurs) : relie chaque compte Microsoft 365 à un membre de l'association
 * (colonne « Responsable »). Un lien confirmé par un administrateur n'est plus demandé à l'utilisateur
 * (fenêtre « Mes tâches ») et ne peut plus être modifié par lui.
 * <p>
 * Permet aussi de renommer un compte, de saisir son adresse personnelle (mail récapitulatif) et de le retirer de la
 * liste. Administrateurs uniquement (SecurityConfig, {@code /api/member-links/**}). Tables : {@code app_users}
 * (comptes) et {@code user_member_links} (liens compte → membre).
 */
@RestController
@RequestMapping("/api/member-links")
public class MemberLinkAdminController {

    /**
     * @param status  {@code admin} : confirmé par un administrateur ; {@code user} : choisi par l'utilisateur ;
     *                {@code guess} : deviné (non confirmé) ; {@code none} : aucun
     * @param linked  un lien est enregistré ({@code memberName} null : « pas dans la liste »)
     */
    public record AccountLink(String username, String displayName, LocalDateTime lastSeen, String memberName, boolean linked,
                              String status, String guess, String confirmedBy, String externalEmail,
                              String externalEmailSource, String mailFrequency) {}

    public record LinksDto(List<String> members, List<AccountLink> accounts) {}

    /** {@code memberName} null : la personne n'est pas un membre de l'association. */
    public record LinkPayload(String memberName, String displayName) {}

    /** Nom d'affichage choisi par un administrateur (vide : nom Microsoft 365). */
    public record NamePayload(String displayName) {}

    /** Adresse personnelle du mail récapitulatif saisie par un administrateur (vide : effacée). */
    public record EmailPayload(String externalEmail) {}

    /** Longueur maximale d'un identifiant ou d'un nom de compte (colonnes de app_users). */
    private static final int MAX_NAME_LENGTH = 255;

    private final JdbcTemplate jdbc;
    private final MyTasksService myTasks;
    private final AdminEntryService adminEntries;
    private final CurrentUserService currentUser;
    private final OrgSecurityProperties securityProperties;
    private final DeviceNotificationService deviceNotifications;
    private final Organization organization;

    public MemberLinkAdminController(JdbcTemplate jdbc, MyTasksService myTasks, AdminEntryService adminEntries,
                                     CurrentUserService currentUser, OrgSecurityProperties securityProperties,
                                     DeviceNotificationService deviceNotifications, Organization organization) {
        this.organization = organization;
        this.deviceNotifications = deviceNotifications;
        this.jdbc = jdbc;
        this.myTasks = myTasks;
        this.adminEntries = adminEntries;
        this.currentUser = currentUser;
        this.securityProperties = securityProperties;
    }

    /**
     * Comptes connus (ayant ouvert l'application, modifié des données, possédant une entrée administrative ou déjà
     * reliés), sauf ceux retirés de la liste, avec leur lien, le membre deviné et leurs préférences de mail.
     */
    @GetMapping
    public LinksDto list() {
        List<String> members = myTasks.currentMembers();
        Map<String, String[]> accounts = new TreeMap<>(); // username → [nom affiché, dernière ouverture]
        Set<String> hidden = new HashSet<>();
        Map<String, String> customNames = new HashMap<>();
        Map<String, String[]> mails = new HashMap<>(); // username → [adresse externe, source, fréquence]
        jdbc.query("SELECT username, display_name, custom_name, last_seen, hidden, external_email, external_email_source, "
                + "mail_frequency FROM app_users", rs -> {
            String key = rs.getString("username").toLowerCase(Locale.ROOT);
            mails.put(key, new String[]{rs.getString("external_email"), rs.getString("external_email_source"),
                    rs.getString("mail_frequency")});
            if (rs.getBoolean("hidden")) {
                hidden.add(key);
            }
            if (rs.getString("custom_name") != null) {
                customNames.put(key, rs.getString("custom_name"));
            }
            accounts.put(key,
                    new String[]{rs.getString("display_name"), rs.getTimestamp("last_seen") == null ? null
                            : rs.getTimestamp("last_seen").toLocalDateTime().toString()});
        });
        // Personnes ayant déjà modifié des données ou propriétaires d'entrées administratives
        for (AdminEntryService.OwnerOption o : adminEntries.ownerOptions()) {
            accounts.putIfAbsent(o.username().toLowerCase(Locale.ROOT), new String[]{o.displayName(), null});
        }
        Map<String, String[]> links = new HashMap<>(); // username → [membre, admin_confirmed, confirmed_by]
        jdbc.query("SELECT username, member_name, admin_confirmed, confirmed_by FROM user_member_links", rs -> {
            links.put(rs.getString("username").toLowerCase(Locale.ROOT), new String[]{rs.getString("member_name"),
                    String.valueOf(rs.getBoolean("admin_confirmed")), rs.getString("confirmed_by")});
            accounts.putIfAbsent(rs.getString("username").toLowerCase(Locale.ROOT), new String[]{null, null});
        });

        accounts.keySet().removeAll(hidden);
        List<AccountLink> result = new ArrayList<>();
        accounts.forEach((username, info) -> {
            String displayName = customNames.getOrDefault(username, info[0] == null || info[0].isBlank() ? username : info[0]);
            String[] link = links.get(username);
            String guess = MyTasksService.guess(new CurrentUser(username, displayName, true, false, false, false, null), members)
                    .orElse(null);
            String status = link == null ? (guess == null ? "none" : "guess") : Boolean.parseBoolean(link[1]) ? "admin" : "user";
            String[] mail = mails.getOrDefault(username, new String[]{null, null, "NEVER"});
            result.add(new AccountLink(username, displayName, info[1] == null ? null : LocalDateTime.parse(info[1]),
                    link == null ? null : link[0], link != null, status, guess, link == null ? null : link[2],
                    mail[0], mail[1], mail[2]));
        });
        result.sort(Comparator.comparing(AccountLink::displayName, String.CASE_INSENSITIVE_ORDER));
        return new LinksDto(members, result);
    }

    /** Confirme le lien d'un compte (compte ajouté à la liste s'il n'a pas encore ouvert l'application). */
    @PutMapping("/{username}")
    public LinksDto confirm(@PathVariable String username, @RequestBody LinkPayload payload) {
        String key = validateUsername(username);
        if (payload.displayName() != null && !payload.displayName().isBlank()
                && jdbc.queryForObject("SELECT COUNT(*) FROM app_users WHERE username = ?", Integer.class, key) == 0) {
            jdbc.update("INSERT INTO app_users (username, display_name, last_seen) VALUES (?, ?, ?)", key,
                    payload.displayName().strip(), null);
        }
        jdbc.update("UPDATE app_users SET hidden = FALSE WHERE username = ?", key);
        myTasks.save(key, payload.memberName(), currentUser.current().displayName());
        return list();
    }

    /** Retire le lien : le membre est de nouveau deviné à partir du nom du compte. */
    @DeleteMapping("/{username}")
    public LinksDto remove(@PathVariable String username) {
        jdbc.update("DELETE FROM user_member_links WHERE username = ?", validateUsername(username));
        return list();
    }

    /** Modifie le nom affiché dans l'application (liste des propriétaires, comptes) ; vide : nom Microsoft 365. */
    @PutMapping("/{username}/name")
    public LinksDto rename(@PathVariable String username, @RequestBody NamePayload payload) {
        String key = validateUsername(username);
        String name = payload.displayName() == null || payload.displayName().isBlank() ? null : payload.displayName().strip();
        if (name != null && name.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("Nom trop long (" + MAX_NAME_LENGTH + " caractères au maximum)");
        }
        ensureAccount(key);
        jdbc.update("UPDATE app_users SET custom_name = ? WHERE username = ?", name, key);
        currentUser.forgetCustomName(key);
        return list();
    }

    /** Adresse personnelle à laquelle est envoyé le mail récapitulatif (prioritaire sur celle du compte Microsoft 365). */
    @PutMapping("/{username}/email")
    public LinksDto email(@PathVariable String username, @RequestBody EmailPayload payload) {
        String key = validateUsername(username);
        String email = ExternalEmail.validate(payload == null ? null : payload.externalEmail(), securityProperties.getTenantDomain());
        ensureAccount(key);
        jdbc.update("UPDATE app_users SET external_email = ?, external_email_source = ? WHERE username = ?",
                email, email == null ? null : ExternalEmail.SOURCE_ADMIN, key);
        return list();
    }

    /**
     * Retire le compte de la liste et supprime son lien avec un membre ; ses téléphones enregistrés ne reçoivent plus de
     * notifications. S'il ouvre de nouveau l'application, il réapparaît (sans lien).
     */
    @DeleteMapping("/{username}/account")
    public LinksDto deleteAccount(@PathVariable String username) {
        String key = validateUsername(username);
        jdbc.update("DELETE FROM user_member_links WHERE username = ?", key);
        ensureAccount(key);
        jdbc.update("UPDATE app_users SET hidden = TRUE WHERE username = ?", key);
        deviceNotifications.forgetAccount(key);
        return list();
    }

    /** Compte connu seulement par l'historique : ajouté à app_users pour y enregistrer le nom ou le retrait. */
    private void ensureAccount(String key) {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM app_users WHERE username = ?", Integer.class, key) == 0) {
            jdbc.update("INSERT INTO app_users (username, display_name, last_seen) VALUES (?, ?, NULL)", key, key);
        }
    }

    private String validateUsername(String username) {
        String value = username == null ? "" : username.strip().toLowerCase(Locale.ROOT);
        if (value.isEmpty() || value.length() > MAX_NAME_LENGTH || value.contains(" ")) {
            throw new IllegalArgumentException("Identifiant de compte invalide (ex. prenom.nom@" + organization.tenantDomain() + ")");
        }
        return value;
    }
}
