package asso.gestion.mail;

import asso.gestion.accounting.WeeklyExportService;
import asso.gestion.backup.SharePointBackupService;
import asso.gestion.config.Organization;
import asso.gestion.security.OrgSecurityProperties;
import asso.gestion.settings.SettingsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

import java.sql.Timestamp;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

/**
 * Rapport hebdomadaire aux administrateurs (le lundi, si activé dans Paramètres) : comptes sans connexion depuis un mois,
 * nombre de personnes connectées par semaine (8 dernières semaines) et nombre d'ouvertures de l'application par personne
 * et par semaine (4 dernières semaines). Envoyé à l'adresse personnelle de chaque administrateur, sinon à son adresse
 * Microsoft 365. Il commence par un avertissement quand la sauvegarde quotidienne dans SharePoint n'a pas réussi depuis
 * plus de trois jours, et par un autre quand l'export planifié de la comptabilité n'a encore jamais été déposé, que
 * son dernier essai a échoué ou qu'il n'a pas réussi depuis plus longtemps que sa fréquence ne le permet (un passage
 * manqué).
 */
@Service
public class AdminReportService {

    /** Nombre de semaines du tableau « Personnes connectées par semaine ». */
    static final int WEEKS_USERS = 8;
    /** Nombre de semaines du tableau « Ouvertures par personne et par semaine ». */
    static final int WEEKS_ACCESSES = 4;
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("dd/MM");
    private static final Logger log = LoggerFactory.getLogger(AdminReportService.class);

    public record Report(String subject, String html) {}

    private final JdbcTemplate jdbc;
    private final MailSender mailSender;
    private final SettingsService settings;
    private final OrgSecurityProperties security;
    private final ObjectProvider<Clock> clockProvider;
    private final SharePointBackupService backups;
    private final WeeklyExportService accountingExports;
    private final String appUrl;
    private final Organization organization;

    public AdminReportService(JdbcTemplate jdbc, MailSender mailSender, SettingsService settings, OrgSecurityProperties security,
                              ObjectProvider<Clock> clockProvider, SharePointBackupService backups,
                              WeeklyExportService accountingExports,
                              @Value("${asso.mail.app-url:}") String appUrl, Organization organization) {
        this.organization = organization;
        this.backups = backups;
        this.accountingExports = accountingExports;
        this.jdbc = jdbc;
        this.mailSender = mailSender;
        this.settings = settings;
        this.security = security;
        this.clockProvider = clockProvider;
        this.appUrl = appUrl == null ? "" : appUrl.strip();
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clockProvider.getIfUnique(() -> Clock.system(PARIS)).withZone(PARIS)).withNano(0);
    }

    /** Envoi programmé : sans effet si le rapport est désactivé. Purge les ouvertures de plus d'un an. */
    public List<String> runWeekly() {
        jdbc.update("DELETE FROM app_access WHERE accessed_at < ?", Timestamp.valueOf(now().minusYears(1)));
        if (!settings.adminReportEnabled()) {
            return List.of();
        }
        return send();
    }

    /** Envoi immédiat à tous les administrateurs (aussi depuis Paramètres, même si le rapport est désactivé). */
    public List<String> send() {
        List<String> to = recipients();
        if (to.isEmpty()) {
            throw new IllegalArgumentException("Aucun administrateur à qui envoyer le rapport");
        }
        Report report = build();
        List<String> sent = new ArrayList<>();
        for (String address : to) {
            try {
                mailSender.send(address, report.subject(), report.html());
                sent.add(address);
            } catch (RuntimeException e) {
                log.error("Rapport hebdomadaire : échec de l'envoi à {}", address, e);
            }
        }
        if (sent.isEmpty()) {
            throw new IllegalStateException("le rapport n'a pu être envoyé à aucun administrateur");
        }
        log.info("Rapport hebdomadaire envoyé à {}", sent);
        return sent;
    }

    /** Adresse personnelle de chaque administrateur (configuration ORG_ADMINS), sinon son adresse Microsoft 365. */
    public List<String> recipients() {
        Set<String> result = new LinkedHashSet<>();
        for (String admin : security.getAdmins()) {
            String login = admin == null ? "" : admin.strip().toLowerCase(Locale.ROOT);
            if (login.isEmpty()) {
                continue;
            }
            String external = jdbc.queryForList("SELECT external_email FROM app_users WHERE LOWER(username) = ? "
                    + "AND external_email IS NOT NULL AND external_email <> ''", String.class, login).stream().findFirst().orElse(null);
            if (external != null) {
                result.add(external.toLowerCase(Locale.ROOT));
            } else if (login.contains("@")) {
                result.add(login);
            }
        }
        return List.copyOf(result);
    }

    /** Construit le rapport (objet et HTML) à la date du jour. */
    Report build() {
        LocalDateTime now = now();
        LocalDate thisMonday = now.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        String subject = organization.shortName() + " – Rapport hebdomadaire d'utilisation du " + now.toLocalDate().format(DATE);
        StringBuilder sb = new StringBuilder("<!doctype html><html lang=\"fr\"><head><meta charset=\"utf-8\"></head>"
                + "<body style=\"margin:0;padding:16px;background:#f1f5f9;font-family:Arial,Helvetica,sans-serif;font-size:14px;color:#0f172a\">"
                + "<div style=\"max-width:720px;margin:0 auto;background:#ffffff;border:1px solid #e2e8f0;border-radius:8px;padding:20px 24px\">");
        sb.append(MailLayout.header(organization));
        sb.append("<h1 style=\"font-size:20px;color:#1e3a8a;margin:0 0 12px\">").append(esc(subject)).append("</h1>");

        appendBackupWarning(sb);
        appendAccountingExportWarning(sb);
        appendInactiveAccounts(sb, now);
        appendUsersPerWeek(sb, thisMonday);
        appendAccessesPerUser(sb, thisMonday);

        sb.append("<p style=\"color:#64748b;font-size:12px;margin-top:24px\">Une ouverture = l'application ouverte ou rechargée "
                + "(au plus une par demi-heure et par personne). Rapport envoyé chaque lundi aux administrateurs ; pour ne plus le "
                + "recevoir : Administration › E-mails.");
        if (!appUrl.isEmpty()) {
            sb.append(" <a href=\"").append(esc(appUrl)).append("\" style=\"color:#64748b\">Ouvrir l'application ").append(esc(organization.shortName())).append("</a>");
        }
        sb.append("</p></div></body></html>");
        return new Report(subject, sb.toString());
    }

    /**
     * Sauvegarde quotidienne dans SharePoint attendue mais sans réussite depuis plus de trois jours : avertissement, avec
     * l'erreur survenue depuis (phrase de l'application). Rien quand tout va bien.
     */
    private void appendBackupWarning(StringBuilder sb) {
        SharePointBackupService.Late late = backups.late();
        if (late == null) {
            return;
        }
        sb.append(section("Sauvegarde quotidienne dans SharePoint"));
        sb.append("<p style=\"margin:0;padding:10px 12px;background:#fffbeb;border-left:4px solid #b45309;color:#78350f\"><strong>")
                .append(late.lastSuccessAt() == null ? "Aucune sauvegarde n'a encore réussi."
                        : "Aucune sauvegarde n'a réussi depuis le " + late.lastSuccessAt().format(DATE) + " (plus de "
                                + SharePointBackupService.LATE_AFTER_DAYS + " jours).")
                .append("</strong>");
        if (late.lastError() != null) {
            sb.append(" Dernière erreur : ").append(esc(late.lastError())).append('.');
        }
        sb.append(" Voir Administration › Sauvegarde (bouton « Sauvegarder maintenant »).</p>");
    }

    /**
     * Export planifié de la comptabilité dans SharePoint attendu, mais jamais encore déposé, ou dont le dernier
     * essai a échoué, ou sans réussite depuis plus longtemps que sa fréquence ne le permet (un passage manqué : plus
     * de trois jours en quotidien, de huit en hebdomadaire, de trente-deux en mensuel) : avertissement, avec l'erreur
     * survenue depuis — une phrase de l'application, sans montant ni libellé. Rien quand tout va bien.
     */
    private void appendAccountingExportWarning(StringBuilder sb) {
        WeeklyExportService.Late late = accountingExports.late();
        if (late == null) {
            return;
        }
        sb.append(section("Export de la comptabilité dans SharePoint"));
        boolean never = late.lastSuccessAt() == null;
        sb.append("<p style=\"margin:0;padding:10px 12px;background:#fffbeb;border-left:4px solid #b45309;color:#78350f\"><strong>")
                .append(!never ? "Aucun export n'a réussi depuis le " + late.lastSuccessAt().format(DATE)
                                + (late.overdue() ? " (plus de " + late.afterDays() + " jours)" : "") + "."
                        : late.lastError() != null ? "Aucun export n'a encore réussi." : "Aucun export n'a encore été déposé.")
                .append("</strong>");
        if (late.lastError() != null) {
            sb.append(" Dernière erreur : ").append(esc(late.lastError())).append('.');
        } else if (never) {
            // Ni réussite ni erreur : avant le premier passage dû, c'est normal ; au-delà, le passage ne se fait pas
            sb.append(" Le passage planifié n'a pas encore eu lieu, ou n'a pas abouti.");
        }
        sb.append(" Voir Administration › Sauvegarde (bouton « Exporter maintenant »).</p>");
    }

    /**
     * Comptes visibles sans connexion depuis un mois (jamais connectés en premier). La colonne « E-mails » signale ceux
     * qui reçoivent encore des e-mails de l'application à leur adresse personnelle : l'appartenance au groupe
     * Microsoft 365 n'est vérifiée qu'à la connexion, une personne qui a quitté l'association continue donc à recevoir
     * le récapitulatif et les e-mails du bureau tant que son compte n'est pas retiré.
     */
    private void appendInactiveAccounts(StringBuilder sb, LocalDateTime now) {
        LocalDateTime monthAgo = now.minusMonths(1);
        List<String[]> inactive = jdbc.query("SELECT COALESCE(custom_name, display_name, username) AS name, username, last_seen, "
                        + "external_email FROM app_users WHERE hidden = FALSE AND (last_seen IS NULL OR last_seen < ?) "
                        + "ORDER BY CASE WHEN last_seen IS NULL THEN 0 ELSE 1 END, last_seen, name",
                (rs, i) -> new String[]{rs.getString("name"), rs.getString("username"),
                        rs.getTimestamp("last_seen") == null ? "jamais" : rs.getTimestamp("last_seen").toLocalDateTime().format(DATE),
                        rs.getString("external_email")},
                Timestamp.valueOf(monthAgo));
        sb.append(section("Sans connexion depuis plus d'un mois (" + inactive.size() + ")"));
        if (inactive.isEmpty()) {
            sb.append("<p>Tout le monde s'est connecté au cours du dernier mois.</p>");
        } else {
            boolean stillMailed = false;
            sb.append(tableStart("Personne", "Compte", "Dernière connexion", "E-mails"));
            for (String[] r : inactive) {
                boolean mailed = r[3] != null && !r[3].isBlank();
                stillMailed |= mailed;
                sb.append("<tr>").append(td(esc(r[0]))).append(td(esc(r[1]))).append(td(esc(r[2])))
                        .append(td(mailed ? "<strong>reçoit encore des e-mails</strong> (" + esc(r[3]) + ")" : "—"))
                        .append("</tr>");
            }
            sb.append("</table>");
            if (stillMailed) {
                sb.append("<p>Si une de ces personnes a quitté l'association, retirez son compte dans Administration › Comptes et bureau "
                        + ": elle ne recevra alors plus le récapitulatif ni les e-mails du bureau.</p>");
            }
        }
    }

    /**
     * Personnes connectées et ouvertures par semaine : les {@link #WEEKS_USERS} dernières semaines complètes
     * (du lundi au dimanche), sans la semaine en cours.
     */
    private void appendUsersPerWeek(StringBuilder sb, LocalDate thisMonday) {
        sb.append(section("Personnes connectées par semaine"));
        sb.append(tableStart("Semaine", "Personnes", "Ouvertures"));
        for (int w = WEEKS_USERS - 1; w >= 0; w--) {
            LocalDate start = thisMonday.minusWeeks(w + 1L);
            LocalDate end = start.plusWeeks(1);
            Map<String, Object> row = jdbc.queryForMap("SELECT COUNT(DISTINCT username) AS users, COUNT(*) AS accesses "
                    + "FROM app_access WHERE accessed_at >= ? AND accessed_at < ?", ts(start), ts(end));
            sb.append("<tr>").append(td(weekLabel(start))).append(td(String.valueOf(row.get("users"))))
                    .append(td(String.valueOf(row.get("accesses")))).append("</tr>");
        }
        sb.append("</table>");
    }

    /** Tableau personne × semaine (les {@link #WEEKS_ACCESSES} dernières semaines complètes), appareils utilisés et totaux. */
    private void appendAccessesPerUser(StringBuilder sb, LocalDate thisMonday) {
        List<LocalDate> weeks = new ArrayList<>();
        for (int w = WEEKS_ACCESSES; w >= 1; w--) {
            weeks.add(thisMonday.minusWeeks(w));
        }
        Map<String, int[]> perUser = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Map<String, Set<String>> devicesPerUser = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        jdbc.query("SELECT a.username, COALESCE(u.custom_name, u.display_name, a.username) AS name, "
                        + "a.accessed_at, a.device_type "
                        + "FROM app_access a LEFT JOIN app_users u ON LOWER(u.username) = a.username "
                        + "WHERE a.accessed_at >= ? AND a.accessed_at < ?",
                rs -> {
                    LocalDate day = rs.getTimestamp("accessed_at").toLocalDateTime().toLocalDate();
                    int index = weeks.indexOf(day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)));
                    if (index >= 0) {
                        String name = rs.getString("name");
                        perUser.computeIfAbsent(name, k -> new int[WEEKS_ACCESSES])[index]++;
                        Set<String> devices = devicesPerUser.computeIfAbsent(name, k -> new TreeSet<>());
                        String device = rs.getString("device_type");
                        if ("desktop".equalsIgnoreCase(device)) {
                            devices.add("Ordinateur");
                        } else if ("mobile".equalsIgnoreCase(device)) {
                            devices.add("Smartphone");
                        }
                    }
                },
                ts(weeks.get(0)), ts(thisMonday));
        sb.append(section("Ouvertures de l'application par personne et par semaine"));
        if (perUser.isEmpty()) {
            sb.append("<p>Aucune ouverture de l'application sur les " + WEEKS_ACCESSES + " dernières semaines.</p>");
        } else {
            String[] headers = new String[WEEKS_ACCESSES + 3];
            headers[0] = "Personne";
            headers[1] = "Appareils";
            for (int i = 0; i < WEEKS_ACCESSES; i++) {
                headers[i + 2] = "Sem. du " + weeks.get(i).format(SHORT);
            }
            headers[WEEKS_ACCESSES + 2] = "Total";
            sb.append(tableStart(headers));
            int[] totals = new int[WEEKS_ACCESSES];
            for (Map.Entry<String, int[]> e : perUser.entrySet()) {
                Set<String> used = devicesPerUser.getOrDefault(e.getKey(), Set.of());
                String deviceLabel = used.isEmpty() ? "<span style=\"color:#94a3b8\">—</span>" : esc(String.join(", ", used));
                sb.append("<tr>").append(td(esc(e.getKey()))).append(td(deviceLabel));
                int sum = 0;
                for (int i = 0; i < WEEKS_ACCESSES; i++) {
                    int v = e.getValue()[i];
                    sum += v;
                    totals[i] += v;
                    sb.append(td(v == 0 ? "<span style=\"color:#94a3b8\">0</span>" : String.valueOf(v)));
                }
                sb.append(td("<strong>" + sum + "</strong>")).append("</tr>");
            }
            sb.append("<tr>").append(td("<strong>Total</strong>")).append(td(""));
            int all = 0;
            for (int t : totals) {
                all += t;
                sb.append(td("<strong>" + t + "</strong>"));
            }
            sb.append(td("<strong>" + all + "</strong>")).append("</tr></table>");
        }
    }

    private static Timestamp ts(LocalDate day) {
        return Timestamp.valueOf(day.atStartOfDay());
    }

    private static String weekLabel(LocalDate monday) {
        return "du " + monday.format(SHORT) + " au " + monday.plusDays(6).format(SHORT);
    }

    private static String section(String title) {
        return "<h2 style=\"font-size:16px;color:#1e3a8a;margin:20px 0 8px\">" + esc(title) + "</h2>";
    }

    private static String tableStart(String... headers) {
        StringBuilder sb = new StringBuilder("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" "
                + "style=\"border-collapse:collapse;font-size:14px;width:100%\"><tr>");
        for (String h : headers) {
            sb.append("<th style=\"text-align:left;padding:6px 8px;background:#eff6ff;color:#1e3a8a;border-bottom:1px solid #bfdbfe\">")
                    .append(esc(h)).append("</th>");
        }
        return sb.append("</tr>").toString();
    }

    private static String td(String html) {
        return "<td style=\"padding:6px 8px;border-bottom:1px solid #e2e8f0;vertical-align:top\">" + html + "</td>";
    }

    private static String esc(String value) {
        return value == null ? "" : HtmlUtils.htmlEscape(value, "UTF-8");
    }
}
