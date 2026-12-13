package asso.gestion.mytasks;

import asso.gestion.security.AvatarController;
import com.fasterxml.jackson.annotation.JsonProperty;
import asso.gestion.config.Organization;
import asso.gestion.admin.AdminEntryService;
import asso.gestion.mail.ExternalEmail;
import asso.gestion.notification.DeviceNotificationService;
import asso.gestion.security.OrgSecurityProperties;
import asso.gestion.security.CurrentUserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.*;

/**
 * Administration › Comptes (administrateurs) : relie chaque compte Microsoft 365 à une personne parmi les membres de
 * la saison en cours, par son identifiant de personne ({@code user_member_links.person_id}, {@link
 * asso.gestion.member.MemberIdentity}) — jamais par le nom. Sans lien fixé ici, le compte n'est relié à aucun membre.
 * <p>
 * Contrat de {@code PUT /api/member-links/{username}} : corps {@code {"personId": <identité>|null, "displayName": "…"}}.
 * {@code personId} est l'identité d'un membre de la saison en cours tel que la liste le propose
 * ({@link LinksDto#choices()}) ; null ou absent : « pas membre de l'association ». Un corps qui nomme un membre
 * ({@code memberName}) sans {@code personId} est refusé (400) : le nom ne désigne plus personne.
 * <p>
 * Permet aussi de renommer un compte, de saisir son adresse personnelle (mail récapitulatif) et de le retirer de la
 * liste. Administrateurs uniquement (SecurityConfig, {@code /api/member-links/**}). Tables : {@code app_users}
 * (comptes) et {@code user_member_links} (liens compte → personne).
 */
@RestController
@RequestMapping("/api/member-links")
public class MemberLinkAdminController {

    /**
     * @param memberName  membre relié dans la saison en cours ; lien à relier ({@code needsRelink}) : dernier nom
     *                    enregistré ; null avec {@code linked} : « pas membre de l'association »
     * @param personId    personne reliée ({@code user_member_links.person_id}) ; null : aucune
     * @param linked      un lien est enregistré
     * @param needsRelink lien confirmé qui ne désigne aucun membre de la saison en cours : sans personne (lien d'avant
     *                    l'identifiant de personne, non converti) ou personne sans membre dans cette saison — à relier
     * @param status      {@code admin} : confirmé par un administrateur ; {@code user} : ancien choix de l'utilisateur
     *                    (sans effet) ; {@code none} : aucun lien
     */
    public record AccountLink(String username, String displayName, LocalDateTime lastSeen, String memberName, Long personId,
                              boolean linked, boolean needsRelink, String status, String confirmedBy, String externalEmail,
                              String externalEmailSource, String mailFrequency) {
    /** Clé de l'image de profil du compte ({@link AvatarController#keyOf}) : la pastille la retrouve par le compte. */
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public String key() {
        return AvatarController.keyOf(username);
    }
    }

    /**
     * @param members noms des membres de la saison en cours (dans l'ordre de la liste)
     * @param choices les mêmes membres, avec l'identifiant de personne à envoyer pour relier un compte
     */
    public record LinksDto(List<String> members, List<MyTasksService.MemberChoice> choices, List<AccountLink> accounts) {}

    /**
     * {@code personId} null : la personne n'est pas un membre de l'association. {@code memberName} n'est lu que pour
     * refuser l'ancien corps (désignation par le nom).
     */
    public record LinkPayload(Long personId, String memberName, String displayName) {}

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
     * reliés), sauf ceux retirés de la liste, avec leur lien, la personne reliée et leurs préférences de mail.
     */
    @GetMapping
    public LinksDto list() {
        List<MyTasksService.MemberChoice> choices = myTasks.memberChoices();
        Map<String, MyTasksService.LinkedMember> resolved = myTasks.linkedMembers();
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
        Map<String, StoredLink> links = new HashMap<>();
        jdbc.query("SELECT username, member_name, person_id, admin_confirmed, confirmed_by FROM user_member_links", rs -> {
            String key = rs.getString("username").toLowerCase(Locale.ROOT);
            links.put(key, new StoredLink(rs.getString("member_name"), (Long) rs.getObject("person_id", Long.class),
                    rs.getBoolean("admin_confirmed"), rs.getString("confirmed_by")));
            accounts.putIfAbsent(key, new String[]{null, null});
        });

        accounts.keySet().removeAll(hidden);
        List<AccountLink> result = new ArrayList<>();
        accounts.forEach((username, info) -> {
            String displayName = customNames.getOrDefault(username, info[0] == null || info[0].isBlank() ? username : info[0]);
            StoredLink link = links.get(username);
            MyTasksService.LinkedMember member = resolved.get(username);
            boolean designates = link != null && (link.personId() != null || link.memberName() != null);
            boolean needsRelink = link != null && link.adminConfirmed() && designates && member == null;
            String memberName = member != null ? member.name() : link == null ? null : link.memberName();
            String status = link == null ? "none" : link.adminConfirmed() ? "admin" : "user";
            String[] mail = mails.getOrDefault(username, new String[]{null, null, "NEVER"});
            result.add(new AccountLink(username, displayName, info[1] == null ? null : LocalDateTime.parse(info[1]),
                    memberName, link == null ? null : link.personId(), link != null, needsRelink, status,
                    link == null ? null : link.confirmedBy(), mail[0], mail[1], mail[2]));
        });
        result.sort(Comparator.comparing(AccountLink::displayName, String.CASE_INSENSITIVE_ORDER));
        return new LinksDto(choices.stream().map(MyTasksService.MemberChoice::name).toList(), choices, result);
    }

    /** Lien enregistré d'un compte ({@code user_member_links}). */
    private record StoredLink(String memberName, Long personId, boolean adminConfirmed, String confirmedBy) {}

    /**
     * Relie le compte à la personne {@code personId} (membre de la saison en cours), ou le marque « pas membre de
     * l'association » ({@code personId} null) ; compte ajouté à la liste s'il n'a pas encore ouvert l'application.
     */
    @PutMapping("/{username}")
    public LinksDto confirm(@PathVariable String username, @RequestBody LinkPayload payload) {
        String key = validateUsername(username);
        if (payload.personId() == null && payload.memberName() != null && !payload.memberName().isBlank()) {
            throw new IllegalArgumentException("Choisissez le membre dans la liste : il est désigné par son identifiant, plus par son nom");
        }
        // Membre vérifié avant toute écriture (refus : rien n'est enregistré)
        myTasks.save(key, payload.personId(), currentUser.current().displayName());
        if (payload.displayName() != null && !payload.displayName().isBlank()
                && jdbc.queryForObject("SELECT COUNT(*) FROM app_users WHERE username = ?", Integer.class, key) == 0) {
            jdbc.update("INSERT INTO app_users (username, display_name, last_seen) VALUES (?, ?, ?)", key,
                    payload.displayName().strip(), null);
        }
        jdbc.update("UPDATE app_users SET hidden = FALSE WHERE username = ?", key);
        return list();
    }

    /** Retire le lien : le compte n'est plus relié à aucun membre (rien n'est deviné). */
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
