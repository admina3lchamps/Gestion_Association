package asso.gestion.mail;

import asso.gestion.config.Organization;
import asso.gestion.dto.DashboardResponseDto;
import asso.gestion.dto.MemberMatrixDto;
import asso.gestion.dto.PlanningTaskDto;
import asso.gestion.message.UserMessage;
import asso.gestion.message.UserMessageRepository;
import asso.gestion.model.AssociationEvent;
import asso.gestion.model.Season;
import asso.gestion.model.TaskStatus;
import asso.gestion.mytasks.MyTasksService;
import asso.gestion.service.PlanningService;
import asso.gestion.service.SeasonService;
import asso.gestion.settings.SettingsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Mail récapitulatif envoyé à l'adresse externe de chaque utilisateur (fréquence choisie par lui) :
 * ses tâches à venir et en retard, les commentaires ajoutés depuis le dernier récapitulatif, ses éléments
 * « À faire », les réponses aux activités proches (« Présences »), les messages du bureau en cours et le dernier
 * compte rendu.
 * <p>
 * Si l'adresse de l'application est configurée ({@code asso.mail.app-url}), chaque titre de rubrique (et chaque tâche)
 * est un lien qui ouvre directement le bon écran : {@code <app-url>/?ouvrir=presences}, {@code ?ouvrir=a-venir},
 * {@code ?ouvrir=a-faire}, {@code ?ouvrir=messages}, {@code ?ouvrir=cr} ou {@code ?ouvrir=tache&id=123} (fiche d'une
 * tâche). Ces paramètres sont lus au démarrage par l'application Angular (services/deep-link.service.ts).
 * <p>
 * Le traitement quotidien ({@link MailDigestScheduler}) n'envoie rien si l'envoi des mails est désactivé dans les
 * paramètres ; un récapitulatif sans tâche, sans commentaire, sans « À faire » et sans message n'est pas envoyé.
 * <p>
 * Les préférences (fréquence, adresse) sont enregistrées dans {@code app_users} par {@link NotificationController} ;
 * la date du dernier envoi ({@code last_digest_at}) délimite les commentaires « nouveaux ». Les mails partent par
 * {@link MailSender} (Microsoft Graph en production).
 */
@Service
public class MailDigestService {

    /** Fréquence d'envoi et horizon des tâches à venir. */
    public enum Frequency {
        NEVER(0), DAILY(7), WEEKLY(14), MONTHLY(31);

        final int horizonDays;

        Frequency(int horizonDays) {
            this.horizonDays = horizonDays;
        }

        public static Frequency parse(String value) {
            try {
                return valueOf(value.strip().toUpperCase(Locale.ROOT));
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("Fréquence inconnue : " + value + " (NEVER, DAILY, WEEKLY ou MONTHLY)");
            }
        }

        /** Début de la période couverte par un récapitulatif envoyé maintenant (sans récapitulatif précédent). */
        LocalDateTime periodStart(LocalDateTime now) {
            return switch (this) {
                case MONTHLY -> now.minusMonths(1);
                case WEEKLY -> now.minusDays(7);
                default -> now.minusDays(1);
            };
        }
    }

    /** Destinataire : compte de l'application ayant une adresse externe. */
    public record Recipient(String username, String displayName, String email, Frequency frequency,
                            LocalDateTime lastDigestAt) {}

    record TaskLine(Long id, LocalDate date, String description, String eventName, String status, boolean late) {}

    /** {@code taskId} : tâche commentée (null pour un commentaire d'« À faire »). */
    record CommentLine(String kind, Long taskId, String title, String author, LocalDateTime createdAt, String body) {}

    /**
     * Ligne du tableau « Présences » : réponses des membres (catégorie MEMBRE, comme le total « Membres » de l'onglet
     * Présences ; les bénévoles ne sont pas comptés) à une activité dont la présence est suivie.
     *
     * @param unknown membres sans réponse (« Non renseigné »)
     * @param mine    réponse du destinataire ("" : pas encore répondu ; null : compte relié à aucun membre)
     */
    record AttendanceLine(String name, LocalDate date, int present, int absent, int maybe, int unknown, String mine) {}

    record TodoLine(String title, LocalDate dueDate, String responsible) {}

    record UnassignedEventLine(String name, LocalDate dateJ, String periodLabel) {}

    /**
     * {@code relevant} : au moins une tâche, un commentaire, un « À faire » ou un message du bureau en cours
     * (sinon pas d'envoi automatique).
     */
    record Digest(String subject, String html, boolean relevant) {}

    /** Bilan d'un traitement : mails envoyés, comptes ignorés (pas le jour, rien de nouveau), erreurs. */
    public record RunResult(int sent, int skipped, int errors) {}

    static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    /** Statut d'une tâche terminée (exclue du récapitulatif). */
    /** Nombre minimal de prochaines tâches affichées, même au-delà de l'horizon de la fréquence. */
    static final int MIN_TASKS = 5;
    /** « Présences » : activités passées affichées pendant 7 jours (les activités à venir le sont toutes). */
    static final int ATTENDANCE_PAST_DAYS = 7;
    /** Valeurs enregistrées dans member_attendances.status (vide : non renseigné). */
    private static final String PRESENT = "Présent";
    private static final String ABSENT = "Absent";
    private static final String MAYBE = "Peut-être";
    private static final String CATEGORY_MEMBER = "MEMBRE";
    private static final Logger log = LoggerFactory.getLogger(MailDigestService.class);

    private final JdbcTemplate jdbc;
    private final MailSender mailSender;
    private final SettingsService settings;
    private final SeasonService seasonService;
    private final PlanningService planningService;
    private final MyTasksService myTasks;
    private final UserMessageRepository messages;
    private final ObjectProvider<Clock> clockProvider;
    private final String appUrl;
    private final Organization organization;

    public MailDigestService(JdbcTemplate jdbc, MailSender mailSender, SettingsService settings, SeasonService seasonService,
                             PlanningService planningService, MyTasksService myTasks, UserMessageRepository messages,
                             ObjectProvider<Clock> clockProvider, @Value("${asso.mail.app-url:}") String appUrl,
                             Organization organization) {
        this.organization = organization;
        this.jdbc = jdbc;
        this.mailSender = mailSender;
        this.settings = settings;
        this.seasonService = seasonService;
        this.planningService = planningService;
        this.myTasks = myTasks;
        this.messages = messages;
        this.clockProvider = clockProvider;
        this.appUrl = appUrl == null ? "" : appUrl.strip();
    }

    private Clock clock() {
        return clockProvider.getIfUnique(() -> Clock.system(PARIS));
    }

    LocalDateTime now() {
        return LocalDateTime.now(clock().withZone(PARIS)).withNano(0);
    }

    /**
     * Traitement quotidien : envoie le récapitulatif aux utilisateurs dont c'est le jour (sans effet si l'envoi
     * des mails est désactivé). L'échec pour un utilisateur n'empêche pas les envois suivants.
     */
    public RunResult runDue() {
        if (!settings.mailEnabled()) {
            log.debug("Mail récapitulatif : envoi des mails désactivé dans les paramètres");
            return new RunResult(0, 0, 0);
        }
        LocalDateTime now = now();
        LocalDate today = now.toLocalDate();
        DashboardResponseDto dashboard = null;
        int sent = 0;
        int skipped = 0;
        int errors = 0;
        for (Recipient r : recipients()) {
            if (!isDue(r.frequency(), r.lastDigestAt(), today)) {
                skipped++;
                continue;
            }
            try {
                if (dashboard == null) {
                    dashboard = currentDashboard();
                }
                LocalDateTime since = since(r, r.frequency(), now);
                Digest digest = build(r, since, today, dashboard.tasks(), dashboard.memberMatrix(), dashboard.events());
                if (digest.relevant()) {
                    mailSender.send(r.email(), digest.subject(), digest.html());
                    sent++;
                } else {
                    skipped++;
                }
                // Rien de nouveau : la période suivante repart d'ici (aucun commentaire n'a été écarté)
                jdbc.update("UPDATE app_users SET last_digest_at = ? WHERE username = ?", Timestamp.valueOf(now), r.username());
            } catch (RuntimeException e) {
                errors++;
                log.error("Mail récapitulatif : échec de l'envoi à {} ({})", r.username(), r.email(), e);
            }
        }
        log.info("Mail récapitulatif : {} envoyé(s), {} ignoré(s), {} erreur(s)", sent, skipped, errors);
        return new RunResult(sent, skipped, errors);
    }

    /**
     * Jour d'envoi : chaque jour (DAILY), le lundi (WEEKLY), le 1er du mois (MONTHLY), ou dès que le dernier
     * récapitulatif date de plus d'une période (rattrapage après une interruption). Jamais deux fois le même jour.
     */
    static boolean isDue(Frequency frequency, LocalDateTime lastDigestAt, LocalDate today) {
        LocalDate last = lastDigestAt == null ? null : lastDigestAt.toLocalDate();
        if (frequency == null || frequency == Frequency.NEVER || (last != null && !last.isBefore(today))) {
            return false;
        }
        return switch (frequency) {
            case DAILY -> true;
            case WEEKLY -> today.getDayOfWeek() == DayOfWeek.MONDAY || (last != null && !last.isAfter(today.minusDays(7)));
            case MONTHLY -> today.getDayOfMonth() == 1 || (last != null && !last.isAfter(today.minusMonths(1)));
            default -> false;
        };
    }

    /** Envoi immédiat (« Recevoir un mail de test ») : récapitulatif actuel, ou « rien de nouveau ». */
    public String sendTest(String username) {
        Recipient r = recipient(username).filter(x -> x.email() != null)
                .orElseThrow(() -> new IllegalArgumentException("Aucune adresse mail personnelle n'est enregistrée pour votre compte"));
        Frequency frequency = r.frequency() == Frequency.NEVER ? Frequency.WEEKLY : r.frequency();
        LocalDateTime now = now();
        LocalDateTime since = since(r, frequency, now);
        DashboardResponseDto dashboard = currentDashboard();
        Digest digest = build(r, since, now.toLocalDate(), dashboard.tasks(), dashboard.memberMatrix(), dashboard.events());
        if (digest.relevant()) {
            mailSender.send(r.email(), digest.subject(), digest.html());
        } else {
            mailSender.send(r.email(), digest.subject(), nothingNew(r, now.toLocalDate()));
        }
        return r.email();
    }

    /** Début de la période des commentaires : dernier récapitulatif, sinon (premier récapitulatif) le mois écoulé. */
    static LocalDateTime since(Recipient r, Frequency frequency, LocalDateTime now) {
        if (r.lastDigestAt() != null) {
            return r.lastDigestAt();
        }
        LocalDateTime period = frequency.periodStart(now);
        LocalDateTime month = now.minusMonths(1);
        return period.isBefore(month) ? period : month;
    }

    /** Comptes visibles ayant une adresse externe et une fréquence d'envoi. */
    List<Recipient> recipients() {
        return jdbc.query("SELECT username, COALESCE(custom_name, display_name, username) AS name, external_email, "
                        + "mail_frequency, last_digest_at FROM app_users WHERE hidden = FALSE AND external_email IS NOT NULL "
                        + "AND mail_frequency <> 'NEVER' ORDER BY username",
                (rs, i) -> toRecipient(rs));
    }

    Optional<Recipient> recipient(String username) {
        return jdbc.query("SELECT username, COALESCE(custom_name, display_name, username) AS name, external_email, "
                        + "mail_frequency, last_digest_at FROM app_users WHERE username = ?",
                (rs, i) -> toRecipient(rs), username.toLowerCase(Locale.ROOT)).stream().findFirst();
    }

    private static Recipient toRecipient(ResultSet rs) throws SQLException {
        Timestamp last = rs.getTimestamp("last_digest_at");
        Frequency frequency;
        try {
            frequency = Frequency.parse(rs.getString("mail_frequency"));
        } catch (IllegalArgumentException e) {
            frequency = Frequency.NEVER;
        }
        return new Recipient(rs.getString("username"), rs.getString("name"), rs.getString("external_email"), frequency,
                last == null ? null : last.toLocalDateTime());
    }

    /** Tâches et présences de la saison en cours (même calcul que le tableau de bord). */
    private DashboardResponseDto currentDashboard() {
        Season season = seasonService.resolve(null);
        return planningService.getFullDashboard(season.getId());
    }

    /**
     * Construit le récapitulatif d'un destinataire (sans l'envoyer).
     *
     * @param since    début de la période des nouveaux commentaires
     * @param allTasks tâches de la saison en cours (calculées une fois pour tous les destinataires)
     * @param matrix   présences de la saison en cours (onglet Présences)
     * @param events   événements de la saison en cours (pour repérer ceux sans responsable global)
     */
    Digest build(Recipient r, LocalDateTime since, LocalDate today, List<PlanningTaskDto> allTasks, MemberMatrixDto matrix,
                 List<AssociationEvent> events) {
        // Membre de l'association relié au compte par un administrateur : sans lui, pas de prochaines tâches personnelles
        Optional<String> member = myTasks.memberOf(r.username());
        // Fréquence « Jamais » (e-mail demandé depuis les paramètres) : horizon d'un récapitulatif hebdomadaire
        LocalDate horizon = today.plusDays((r.frequency() == Frequency.NEVER ? Frequency.WEEKLY : r.frequency()).horizonDays);

        List<UserMessage> activeMessages = messages.findAllByOrderByIdDesc().stream().filter(m -> m.isActiveOn(today)).toList();
        List<TaskLine> tasks = member.map(name -> taskLines(name, allTasks, today, horizon)).orElse(List.of());
        List<TodoLine> todos = todoLines();
        List<CommentLine> comments = comments(since);
        List<AttendanceLine> attendance = attendanceLines(matrix, member.orElse(null), today);
        List<UnassignedEventLine> unassignedEvents = unassignedEventLines(events, today);
        Optional<String[]> latestCr = latestCr();

        String subject = subject(today);
        // Présences, événements sans responsable global et dernier CR sont des rappels : seuls, ils ne déclenchent pas d'envoi
        boolean relevant = !tasks.isEmpty() || !comments.isEmpty() || !todos.isEmpty() || !activeMessages.isEmpty();
        return new Digest(subject, html(r, today, member.orElse(null), activeMessages, tasks, todos, comments, attendance,
                unassignedEvents, latestCr.orElse(null)), relevant);
    }

    /** Événements à venir (ou sans date) de la saison en cours dont le responsable global reste à définir. */
    static List<UnassignedEventLine> unassignedEventLines(List<AssociationEvent> events, LocalDate today) {
        if (events == null) {
            return List.of();
        }
        return events.stream()
                .filter(ev -> ev.getDateJ() == null || !ev.getDateJ().isBefore(today))
                .filter(ev -> isUnassigned(ev.getGlobalResponsible()))
                .sorted(Comparator.comparing(AssociationEvent::getDateJ, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(ev -> ev.getDisplayOrder() == null ? Integer.MAX_VALUE : ev.getDisplayOrder())
                        .thenComparing(ev -> ev.getId() == null ? Long.MAX_VALUE : ev.getId()))
                .map(ev -> new UnassignedEventLine(ev.getName(), ev.getDateJ(), ev.getPeriodLabel()))
                .toList();
    }

    private static boolean isUnassigned(String responsible) {
        return responsible == null || responsible.isBlank() || "À définir".equalsIgnoreCase(responsible.strip());
    }

    /**
     * « Présences » : toutes les activités suivies (présence) à venir de la saison, et celles des
     * {@link #ATTENDANCE_PAST_DAYS} derniers jours, par date.
     * Seuls les membres (catégorie MEMBRE) actifs sont comptés — un membre désactivé ne répondra plus ;
     * {@code member} : membre relié au compte (colonne « Vous »).
     */
    static List<AttendanceLine> attendanceLines(MemberMatrixDto matrix, String member, LocalDate today) {
        if (matrix == null) {
            return List.of();
        }
        LocalDate from = today.minusDays(ATTENDANCE_PAST_DAYS);
        List<MemberMatrixDto.MemberRowDto> members = matrix.rows().stream()
                .filter(m -> CATEGORY_MEMBER.equalsIgnoreCase(m.category()) && !m.inactive())
                .toList();
        List<AttendanceLine> lines = new ArrayList<>();
        for (MemberMatrixDto.EventColumnDto ev : matrix.events()) {
            if (ev.dateJ() == null || ev.dateJ().isEmpty()) {
                continue;
            }
            LocalDate date = LocalDate.parse(ev.dateJ());
            if (date.isBefore(from)) {
                continue;
            }
            int present = 0;
            int absent = 0;
            int maybe = 0;
            int unknown = 0;
            String mine = null;
            for (MemberMatrixDto.MemberRowDto m : members) {
                String status = m.attendances().getOrDefault(ev.id(), "");
                status = status == null ? "" : status.strip();
                if (PRESENT.equalsIgnoreCase(status)) {
                    present++;
                } else if (ABSENT.equalsIgnoreCase(status)) {
                    absent++;
                } else if (MAYBE.equalsIgnoreCase(status)) {
                    maybe++;
                } else {
                    unknown++;
                }
            }
            // Réponse de la personne : cherchée parmi toutes les lignes (elle peut être bénévole, non comptée ci-dessus)
            for (MemberMatrixDto.MemberRowDto m : matrix.rows()) {
                if (member != null && m.name() != null && m.name().strip().equalsIgnoreCase(member.strip())) {
                    String status = m.attendances().getOrDefault(ev.id(), "");
                    mine = status == null ? "" : status.strip();
                }
            }
            lines.add(new AttendanceLine(ev.name(), date, present, absent, maybe, unknown, member == null ? null : mine == null ? "" : mine));
        }
        return lines.stream().sorted(Comparator.comparing(AttendanceLine::date)).toList();
    }

    /**
     * Tâches encore à faire du membre (ni faites ni annulées) : en retard et dans l'horizon de la fréquence ; au moins les {@link #MIN_TASKS}
     * prochaines, même plus lointaines.
     */
    private static List<TaskLine> taskLines(String member, List<PlanningTaskDto> allTasks, LocalDate today, LocalDate horizon) {
        List<PlanningTaskDto> mine = allTasks.stream()
                .filter(t -> !TaskStatus.isClosed(t.status()))
                .filter(t -> t.responsible() != null && t.responsible().trim().equalsIgnoreCase(member))
                .sorted(Comparator.comparing(PlanningTaskDto::taskDate, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(PlanningTaskDto::id))
                .toList();
        List<TaskLine> tasks = new ArrayList<>();
        for (PlanningTaskDto t : mine) {
            boolean inHorizon = t.taskDate() != null && !t.taskDate().isAfter(horizon);
            if (inHorizon || tasks.size() < MIN_TASKS) {
                tasks.add(new TaskLine(t.id(), t.taskDate(), t.description(), t.eventName(), t.status(),
                        t.taskDate() != null && t.taskDate().isBefore(today)));
            }
        }
        return tasks;
    }

    /** Actions non faites dans « À faire » (toutes les actions en cours, sans échéance en dernier). */
    private List<TodoLine> todoLines() {
        return jdbc.query(
                "SELECT title, due_date, responsible FROM todo_items WHERE done = FALSE "
                        + "ORDER BY CASE WHEN due_date IS NULL THEN 1 ELSE 0 END, due_date, id",
                (rs, i) -> new TodoLine(rs.getString("title"),
                        rs.getDate("due_date") == null ? null : rs.getDate("due_date").toLocalDate(),
                        rs.getString("responsible")));
    }

    /** Dernier compte rendu : {titre, lien, date de réunion formatée ou null}. */
    private Optional<String[]> latestCr() {
        return jdbc.query("SELECT title, url, meeting_date FROM cr_links "
                        + "ORDER BY CASE WHEN meeting_date IS NULL THEN 1 ELSE 0 END, meeting_date DESC, id DESC",
                (rs, i) -> new String[]{rs.getString("title"), rs.getString("url"),
                        rs.getDate("meeting_date") == null ? null : rs.getDate("meeting_date").toLocalDate().format(DATE)})
                .stream().findFirst();
    }

    /** Objet de l'e-mail : « Asso – Récapitulatif du 24/11/2026 ». */
    private String subject(LocalDate today) {
        return organization.shortName() + " – Récapitulatif du " + today.format(DATE);
    }

    /** Commentaires des tâches de la saison en cours et des « À faire » ajoutés depuis {@code since}. */
    private List<CommentLine> comments(LocalDateTime since) {
        Long seasonId = seasonService.resolve(null).getId();
        String others = " AND c.created_at > ?";
        return jdbc.query("SELECT 'Tâche' AS kind, t.id AS task_id, t.description || ' (' || e.name || ')' AS title, c.created_by, c.created_at, c.body "
                        + "FROM comments c JOIN planning_tasks t ON t.id = c.task_id JOIN association_events e ON e.id = t.event_id "
                        + "WHERE e.season_id = ?" + others
                        + " UNION ALL SELECT 'À faire' AS kind, CAST(NULL AS BIGINT) AS task_id, i.title AS title, c.created_by, c.created_at, c.body "
                        + "FROM comments c JOIN todo_items i ON i.id = c.todo_id WHERE 1 = 1" + others
                        + " ORDER BY created_at",
                (rs, i) -> new CommentLine(rs.getString("kind"), rs.getObject("task_id") == null ? null : rs.getLong("task_id"),
                        rs.getString("title"), rs.getString("created_by"),
                        rs.getTimestamp("created_at").toLocalDateTime(), rs.getString("body")),
                seasonId, Timestamp.valueOf(since), Timestamp.valueOf(since));
    }

    // ---- Mise en page (HTML simple, styles en ligne pour les messageries) ----

    private static final String TH = "style=\"text-align:left;padding:6px 8px;background:#eff6ff;color:#1e3a8a;border-bottom:1px solid #bfdbfe\"";
    private static final String TD = "style=\"padding:6px 8px;border-bottom:1px solid #e2e8f0;vertical-align:top\"";

    private String html(Recipient r, LocalDate today, String member, List<UserMessage> activeMessages,
                        List<TaskLine> tasks, List<TodoLine> todos, List<CommentLine> comments,
                        List<AttendanceLine> attendance, List<UnassignedEventLine> unassignedEvents,
                        String[] latestCr) {
        StringBuilder sb = new StringBuilder(start());
        appendGreeting(sb, r, today);
        if (member == null) {
            sb.append("<p style=\"color:#64748b\">Votre compte n'est relié à aucun membre de l'association : vos prochaines tâches "
                    + "personnelles ne peuvent pas être affichées.</p>");
        }

        appendMessages(sb, activeMessages);
        appendTasks(sb, tasks);
        appendTodos(sb, todos, today);
        appendComments(sb, comments);
        appendAttendance(sb, attendance, today, member != null);
        appendUnassignedEvents(sb, unassignedEvents);
        appendLatestCr(sb, latestCr);
        sb.append(end(r));
        return sb.toString();
    }

    /** Titre (objet du mail) et « Bonjour … ». */
    private void appendGreeting(StringBuilder sb, Recipient r, LocalDate today) {
        sb.append("<h1 style=\"font-size:20px;color:#1e3a8a;margin:0 0 12px\">").append(esc(subject(today))).append("</h1>");
        sb.append("<p>Bonjour ").append(esc(r.displayName())).append(",</p>");
    }

    private void appendTasks(StringBuilder sb, List<TaskLine> tasks) {
        if (!tasks.isEmpty()) {
            sb.append(section("Vos prochaines tâches", link(SCREEN_UPCOMING, null)));
            sb.append(tableStart("Date", "Tâche", "Activité", "Statut"));
            for (TaskLine t : tasks) {
                String date = (t.date() == null ? "—" : esc(t.date().format(DATE))) + (t.late()
                        ? " <span style=\"color:#b91c1c;font-weight:bold\">en retard</span>" : "");
                sb.append("<tr>").append(td(date)).append(td(linked(t.description(), link(SCREEN_TASK, t.id()))))
                        .append(td(esc(t.eventName()))).append(td(esc(t.status()))).append("</tr>");
            }
            sb.append("</table>");
        }
    }

    private void appendComments(StringBuilder sb, List<CommentLine> comments) {
        if (!comments.isEmpty()) {
            sb.append(section("Nouveaux commentaires", link(SCREEN_PLANNING, null)));
            sb.append(tableStart("Élément", "Commentaire", "Auteur", "Date"));
            for (CommentLine c : comments) {
                String target = c.taskId() == null ? link(SCREEN_TODO, null) : link(SCREEN_TASK, c.taskId());
                sb.append("<tr>").append(td("<span style=\"color:#64748b\">" + esc(c.kind()) + "</span><br>" + linked(c.title(), target)))
                        .append(td(esc(c.body()).replace("\n", "<br>"))).append(td(esc(c.author())))
                        .append(td(esc(c.createdAt().format(DATE_TIME)))).append("</tr>");
            }
            sb.append("</table>");
        }
    }

    private void appendTodos(StringBuilder sb, List<TodoLine> todos, LocalDate today) {
        if (!todos.isEmpty()) {
            sb.append(section("Liste des actions dans « À faire »", link(SCREEN_TODO, null)));
            sb.append(tableStart("Échéance", "Action", "Responsable"));
            for (TodoLine t : todos) {
                String due = t.dueDate() == null ? "—" : esc(t.dueDate().format(DATE))
                        + (t.dueDate().isBefore(today) ? " <span style=\"color:#b91c1c;font-weight:bold\">dépassée</span>" : "");
                String resp = isUnassigned(t.responsible())
                        ? "<span style=\"color:#b45309;font-weight:bold\">À définir</span>"
                        : esc(t.responsible().strip());
                sb.append("<tr>").append(td(due)).append(td(esc(t.title()))).append(td(resp)).append("</tr>");
            }
            sb.append("</table>");
        }
    }

    /**
     * Tableau « Présences » : une ligne par activité proche (voir {@link #attendanceLines}), rubrique omise sans activité.
     * Colonne « Vous » si le compte est relié à un membre.
     */
    private void appendAttendance(StringBuilder sb, List<AttendanceLine> lines, LocalDate today, boolean withMine) {
        if (lines.isEmpty()) {
            return;
        }
        sb.append(section("Présences", link(SCREEN_PRESENCES, null)));
        List<String> headers = new ArrayList<>(List.of("Activité", "Présents", "Absents", "Peut-être", "Non renseigné"));
        if (withMine) {
            headers.add("Vous");
        }
        sb.append(tableStart(headers.toArray(String[]::new)));
        for (AttendanceLine a : lines) {
            boolean past = a.date().isBefore(today);
            String activity = "<strong>" + esc(a.name()) + "</strong><br><span style=\"color:#64748b\">"
                    + esc(a.date().format(DATE)) + (past ? " (passée)" : "") + "</span>";
            sb.append("<tr>").append(td(activity))
                    .append(count(a.present(), "#15803d")).append(count(a.absent(), "#b91c1c"))
                    .append(count(a.maybe(), "#b45309")).append(count(a.unknown(), "#64748b"));
            if (withMine) {
                String mine = a.mine() == null || a.mine().isEmpty()
                        ? (past ? "—" : "<span style=\"color:#b45309;font-weight:bold\">à renseigner</span>")
                        : esc(a.mine());
                sb.append(td(mine));
            }
            sb.append("</tr>");
        }
        sb.append("</table>");
    }

    /** Cellule d'un nombre (centrée, en couleur s'il n'est pas nul). */
    private static String count(int value, String color) {
        return "<td style=\"padding:6px 8px;border-bottom:1px solid #e2e8f0;vertical-align:top;text-align:center;"
                + (value > 0 ? "font-weight:bold;color:" + color : "color:#94a3b8") + "\">" + value + "</td>";
    }

    /** Contenu du mail de test quand il n'y a rien à signaler. */
    private String nothingNew(Recipient r, LocalDate today) {
        StringBuilder sb = new StringBuilder(start());
        appendGreeting(sb, r, today);
        sb.append("<p>Rien de nouveau pour vous : aucune tâche à venir, aucun nouveau commentaire, aucun « À faire » "
                + "et aucun message en cours.</p>");
        sb.append("<p style=\"color:#64748b\">Ce mail de test confirme que les récapitulatifs vous parviennent bien.</p>");
        sb.append(end(r));
        return sb.toString();
    }

    /** Messages du bureau en cours. */
    private void appendMessages(StringBuilder sb, List<UserMessage> activeMessages) {
        if (!activeMessages.isEmpty()) {
            sb.append(section("Message du bureau", link(SCREEN_MESSAGES, null)));
            for (UserMessage m : activeMessages) {
                sb.append("<div style=\"border-left:4px solid #2563eb;background:#f8fafc;padding:8px 12px;margin:0 0 8px\">")
                        .append("<strong>").append(esc(m.getTitle())).append("</strong>");
                if (m.getBody() != null) {
                    sb.append("<br>").append(esc(m.getBody()).replace("\n", "<br>"));
                }
                sb.append("</div>");
            }
        }
    }

    /** Événements à venir sans responsable global (rappel, sans effet sur le déclenchement de l'envoi). */
    private void appendUnassignedEvents(StringBuilder sb, List<UnassignedEventLine> unassignedEvents) {
        if (!unassignedEvents.isEmpty()) {
            sb.append(section("Événements sans responsable global", link(SCREEN_EVENTS, null)));
            sb.append(tableStart("Date", "Événement"));
            for (UnassignedEventLine ev : unassignedEvents) {
                String date = ev.dateJ() != null ? esc(ev.dateJ().format(DATE))
                        : (ev.periodLabel() != null && !ev.periodLabel().isBlank() ? esc(ev.periodLabel()) : "—");
                sb.append("<tr>").append(td(date)).append(td(esc(ev.name()))).append("</tr>");
            }
            sb.append("</table>");
        }
    }

    /** Dernier compte rendu (rappel, sans effet sur le déclenchement de l'envoi). */
    private void appendLatestCr(StringBuilder sb, String[] latestCr) {
        if (latestCr != null) {
            sb.append(section("Dernier compte rendu", link(SCREEN_CR, null)));
            sb.append("<p><a href=\"").append(esc(latestCr[1])).append("\" style=\"color:#1d4ed8\">").append(esc(latestCr[0]))
                    .append("</a>").append(latestCr[2] == null ? "" : " (réunion du " + esc(latestCr[2]) + ")").append("</p>");
        }
    }

    /** Début du document : mise en page par tableaux (seule méthode fiable dans les messageries). */
    private String start() {
        return "<!doctype html><html lang=\"fr\"><head><meta charset=\"utf-8\"></head>"
                + "<body style=\"margin:0;padding:0;background:#f1f5f9\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" style=\"background:#f1f5f9\"><tr><td align=\"center\" style=\"padding:16px\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" style=\"max-width:680px;background:#ffffff;"
                + "border:1px solid #e2e8f0;border-radius:8px;font-family:Arial,Helvetica,sans-serif;font-size:14px;color:#0f172a\">"
                + "<tr><td style=\"padding:20px 24px\">" + MailLayout.header(organization);
    }

    /** Bouton « Ouvrir <sigle> App » (si asso.mail.app-url est renseigné), rappel de la fréquence et fin du document. */
    private String end(Recipient r) {
        StringBuilder sb = new StringBuilder();
        sb.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\">"
                + "<tr><td height=\"28\" style=\"height:28px;font-size:0;line-height:0\">&nbsp;</td></tr></table>");
        if (!appUrl.isEmpty()) {
            sb.append("<p style=\"margin:0 0 24px\"><a href=\"").append(esc(appUrl))
                    .append("\" style=\"background:#2563eb;color:#ffffff;text-decoration:none;padding:10px 16px;border-radius:6px;"
                            + "display:inline-block\">Ouvrir ").append(esc(organization.shortName())).append(" App</a></p>");
        }
        sb.append("<p style=\"color:#64748b;font-size:12px;margin-top:20px;padding-top:16px;border-top:1px solid #e2e8f0\">");
        if (r.frequency() == Frequency.NEVER) {
            // E-mail demandé depuis les paramètres par une personne qui ne reçoit pas de récapitulatif
            sb.append("Vous ne recevez pas ce récapitulatif automatiquement : cet e-mail a été envoyé à votre demande à l'adresse ")
                    .append(esc(r.email())).append(". Pour le recevoir régulièrement : ");
        } else {
            sb.append("Vous recevez ce récapitulatif ")
                    .append(switch (r.frequency()) {
                        case DAILY -> "chaque jour";
                        case MONTHLY -> "chaque mois";
                        default -> "chaque semaine";
                    })
                    .append(" à l'adresse ").append(esc(r.email()))
                    .append(". Pour changer la fréquence ou ne plus le recevoir : ");
        }
        // Lien direct vers Paramètres › Notifications (sans asso.mail.app-url : simple indication du chemin)
        String settingsLink = link("emails", null);
        if (settingsLink == null) {
            sb.append("Paramètres › Notifications.</p>");
        } else {
            sb.append("<a href=\"").append(esc(settingsLink)).append("\" style=\"color:#1d4ed8\">Modifiez ici</a>.</p>");
        }
        sb.append("</td></tr></table></td></tr></table></body></html>");
        return sb.toString();
    }

    /**
     * Titre de rubrique précédé d'un espacement garanti (tableau de séparation compatible Outlook / Gmail / Apple Mail)
     * pour aérer nettement chaque bloc du récapitulatif.
     */
    private static String section(String title, String href) {
        String spacer = "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\">"
                + "<tr><td height=\"26\" style=\"height:26px;font-size:0;line-height:0\">&nbsp;</td></tr>"
                + "<tr><td height=\"16\" style=\"height:16px;font-size:0;line-height:0;border-top:1px solid #e2e8f0\">&nbsp;</td></tr>"
                + "</table>";
        String style = "font-size:16px;color:#1e3a8a;margin:0 0 12px";
        if (href == null) {
            return spacer + "<h2 style=\"" + style + "\">" + esc(title) + "</h2>";
        }
        return spacer + "<h2 style=\"" + style + "\"><a href=\"" + esc(href) + "\" style=\"color:#1e3a8a;text-decoration:none\">"
                + esc(title) + " <span style=\"font-size:13px;font-weight:normal;color:#2563eb\">Ouvrir ›</span></a></h2>";
    }

    /** Texte échappé, en lien si {@code href} n'est pas null. */
    private static String linked(String text, String href) {
        return href == null ? esc(text)
                : "<a href=\"" + esc(href) + "\" style=\"color:#1d4ed8;text-decoration:none\">" + esc(text) + "</a>";
    }

    // Écrans ouverts par les liens (paramètre « ouvrir », lu par frontend/src/app/services/deep-link.service.ts)
    static final String SCREEN_PLANNING = "planning";
    static final String SCREEN_UPCOMING = "a-venir";
    static final String SCREEN_TODO = "a-faire";
    static final String SCREEN_PRESENCES = "presences";
    static final String SCREEN_EVENTS = "evenements";
    static final String SCREEN_MESSAGES = "messages";
    static final String SCREEN_CR = "cr";
    static final String SCREEN_TASK = "tache";

    /**
     * Lien vers un écran de l'application ({@code <app-url>/?ouvrir=<écran>[&id=<id>]}), ou null si
     * {@code asso.mail.app-url} n'est pas renseigné. À échapper (esc) avant de l'écrire dans le HTML.
     */
    String link(String screen, Long id) {
        if (appUrl.isEmpty()) {
            return null;
        }
        String base = appUrl.replaceAll("/+$", "");
        return base + "/?ouvrir=" + URLEncoder.encode(screen, StandardCharsets.UTF_8) + (id == null ? "" : "&id=" + id);
    }

    private static String tableStart(String... headers) {
        StringBuilder sb = new StringBuilder("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" "
                + "style=\"border-collapse:collapse;font-size:14px\"><tr>");
        for (String h : headers) {
            // Colonnes de nombres (tableau « Présences ») : titre centré comme les nombres
            String th = NUMBER_HEADERS.contains(h) ? TH.replace("text-align:left", "text-align:center") : TH;
            sb.append("<th ").append(th).append(">").append(esc(h)).append("</th>");
        }
        return sb.append("</tr>").toString();
    }

    private static final Set<String> NUMBER_HEADERS = Set.of("Présents", "Absents", "Peut-être", "Non renseigné");

    private static String td(String html) {
        return "<td " + TD + ">" + html + "</td>";
    }

    private static String esc(String value) {
        return value == null ? "" : HtmlUtils.htmlEscape(value, "UTF-8");
    }
}
