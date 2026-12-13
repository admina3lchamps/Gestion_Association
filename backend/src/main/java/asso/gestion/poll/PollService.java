package asso.gestion.poll;

import asso.gestion.security.AvatarController;
import com.fasterxml.jackson.annotation.JsonProperty;
import asso.gestion.config.Organization;
import asso.gestion.safety.ActivityMonitor;
import asso.gestion.history.ChangeLogService;
import asso.gestion.mail.BureauMailService;
import asso.gestion.mytasks.MyTasksService;
import asso.gestion.mail.MailLayout;
import asso.gestion.mail.MailSender;
import asso.gestion.security.CurrentUserService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.HtmlUtils;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Sondages rapides (choix d'une date de réunion ou vote sur une proposition) :
 * vote en un clic (Dispo / Peut-être pour les dates, Voter pour les choix), clôture et décision retenue.
 */
@Service
public class PollService {

    private static final Set<String> POLL_TYPES = Set.of("DATE", "CHOICE");
    private static final Set<String> VOTE_VALUES = Set.of("YES", "MAYBE");

    public record PollVoteDto(String voterUsername, String voterName, String voteValue) {}

    public record PollOptionDto(Long id, Long pollId, String label, LocalDate optionDate, int displayOrder,
                                int yesCount, int maybeCount, String myVote, List<PollVoteDto> votes) {}

    public record PollDto(Long id, String title, String description, String pollType, boolean allowMultiple,
                          boolean closed, Long winningOptionId, String createdBy, String createdByUsername,
                          LocalDateTime createdAt, LocalDateTime updatedAt, boolean canManage,
                          int totalVoters, List<PollOptionDto> options) {
    /** Clé de l'image de profil de l'auteur du sondage ({@link AvatarController#keyOf}) : la pastille la retrouve par le compte. */
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public String createdByKey() {
        return AvatarController.keyOf(createdByUsername);
    }
    }

    public record OptionInput(String label, LocalDate optionDate) {}

    public record CreatePollPayload(String title, String description, String pollType, Boolean allowMultiple,
                                    List<OptionInput> options) {}

    public record UpdatePollPayload(String title, String description, Boolean allowMultiple,
                                    List<OptionInput> newOptions) {}

    public record VotePayload(Long optionId, String voteValue) {}

    public record StatusPayload(Boolean closed, Long winningOptionId) {}

    public record PollEmailPayload(String message) {}

    public record PollEmailResult(int sent, List<String> withoutEmail) {}

    /** Adresse à laquelle le mail de test du sondage a été envoyé. */
    public record PollEmailTestResult(String sentTo) {}

    private static final Logger log = LoggerFactory.getLogger(PollService.class);
    private static final DateTimeFormatter FRENCH_DATE = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.FRENCH);
    private static final String MEMBERS_EMAIL_QUERY =
            "FROM app_users u WHERE u.hidden = FALSE AND NOT EXISTS (SELECT 1 FROM user_member_links l "
                    + "WHERE LOWER(l.username) = LOWER(u.username) AND l.member_name IS NULL AND l.person_id IS NULL)";

    private record RawPoll(long id, String title, String description, String pollType, boolean allowMultiple,
                           boolean closed, Long winningOptionId, String createdBy, String createdByUsername,
                           LocalDateTime createdAt, LocalDateTime updatedAt) {}

    private record RawOption(long id, long pollId, String label, LocalDate optionDate, int displayOrder) {}

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final CurrentUserService currentUser;
    private final MailSender mailSender;
    private final BureauMailService bureauMail;
    private final String appUrl;
    private final ActivityMonitor monitor;

    private final asso.gestion.service.SeasonService seasons;
    private final Organization organization;
    private final MyTasksService myTasks;

    /** Textes des e-mails au nom de l'association par défaut. */
    public PollService(JdbcTemplate jdbc, ChangeLogService changeLog, CurrentUserService currentUser,
                       MailSender mailSender, BureauMailService bureauMail, asso.gestion.service.SeasonService seasons,
                       String appUrl, ActivityMonitor monitor, MyTasksService myTasks) {
        this(jdbc, changeLog, currentUser, mailSender, bureauMail, seasons, appUrl, monitor, Organization.defaults(), myTasks);
    }

    @Autowired
    public PollService(JdbcTemplate jdbc, ChangeLogService changeLog, CurrentUserService currentUser,
                       MailSender mailSender, BureauMailService bureauMail, asso.gestion.service.SeasonService seasons,
                       @Value("${asso.mail.app-url:}") String appUrl, ActivityMonitor monitor, Organization organization,
                       MyTasksService myTasks) {
        this.myTasks = myTasks;
        this.organization = organization;
        this.monitor = monitor;
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.currentUser = currentUser;
        this.mailSender = mailSender;
        this.bureauMail = bureauMail;
        this.seasons = seasons;
        this.appUrl = appUrl == null ? "" : appUrl.strip().replaceAll("/+$", "");
    }

    /** Sondages de la saison demandée (par défaut la saison en cours) ; un sondage sans saison appartient à la saison en cours. */
    public List<PollDto> listAll(Long seasonId) {
        long season = seasons.resolve(seasonId).getId();
        long current = seasons.resolve(null).getId();
        CurrentUserService.CurrentUser user = currentUser.current();
        List<RawPoll> polls = jdbc.query("""
                SELECT id, title, description, poll_type, allow_multiple, closed, winning_option_id,
                       created_by, created_by_username, created_at, updated_at
                FROM polls
                WHERE COALESCE(season_id, ?) = ?
                ORDER BY closed ASC, id DESC
                """, ps -> {
            ps.setLong(1, current);
            ps.setLong(2, season);
        }, (rs, i) -> {
            Timestamp createdAt = rs.getTimestamp("created_at");
            Timestamp updatedAt = rs.getTimestamp("updated_at");
            return new RawPoll(
                    rs.getLong("id"),
                    rs.getString("title"),
                    rs.getString("description"),
                    rs.getString("poll_type"),
                    rs.getBoolean("allow_multiple"),
                    rs.getBoolean("closed"),
                    (Long) rs.getObject("winning_option_id", Long.class),
                    rs.getString("created_by"),
                    rs.getString("created_by_username"),
                    createdAt != null ? createdAt.toLocalDateTime() : null,
                    updatedAt != null ? updatedAt.toLocalDateTime() : null);
        });
        if (polls.isEmpty()) {
            return List.of();
        }
        return hydratePolls(polls, user);
    }

    public PollDto getById(long id) {
        CurrentUserService.CurrentUser user = currentUser.current();
        RawPoll poll = requireRawPoll(id);
        return hydratePolls(List.of(poll), user).getFirst();
    }

    public PollDto create(Long seasonId, CreatePollPayload payload) {
        long season = seasons.resolve(seasonId).getId();
        seasons.requireEditable(season);
        String title = cleanRequired(payload != null ? payload.title() : null, 200, "La question du sondage est obligatoire");
        String description = cleanOptional(payload.description(), 1000);
        String rawType = payload.pollType() != null ? payload.pollType().strip().toUpperCase(Locale.ROOT) : "DATE";
        if (!POLL_TYPES.contains(rawType)) {
            throw new IllegalArgumentException("Type de sondage inconnu : " + rawType);
        }
        boolean allowMultiple = payload.allowMultiple() != null ? payload.allowMultiple() : "DATE".equals(rawType);
        List<OptionInput> validOptions = cleanOptions(payload.options(), rawType);
        if (validOptions.size() < 2) {
            throw new IllegalArgumentException("Ajoutez au moins 2 propositions au sondage");
        }

        CurrentUserService.CurrentUser user = currentUser.current();
        boolean limited = monitor.monitored(user);
        if (limited && monitor.count(user.username(), POLL_CREATED, java.time.Duration.ofHours(24)) >= MEMBER_POLLS_PER_DAY) {
            monitor.alert(user.username(), ActivityMonitor.Signal.POLLS, "limite de " + MEMBER_POLLS_PER_DAY + " sondages créés en 24 heures atteinte");
            throw new IllegalArgumentException("Vous avez déjà créé " + MEMBER_POLLS_PER_DAY + " sondages en 24 heures : "
                    + "réessayez demain, ou demandez à un membre du bureau de le créer");
        }
        Long pollId = changeLog.record("Sondages : création de « " + title + " »", () -> {
            KeyHolder kh = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement("""
                        INSERT INTO polls (title, description, poll_type, allow_multiple, closed, created_by, created_by_username, created_at, updated_at, season_id)
                        VALUES (?, ?, ?, ?, FALSE, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ?)
                        """, new String[]{"id"});
                ps.setString(1, title);
                ps.setString(2, description);
                ps.setString(3, rawType);
                ps.setBoolean(4, allowMultiple);
                ps.setString(5, user.displayName());
                ps.setString(6, user.username());
                ps.setLong(7, season);
                return ps;
            }, kh);
            long createdId = kh.getKey().longValue();
            insertOptions(createdId, validOptions, 0);
            return createdId;
        });
        if (limited) {
            monitor.record(user.username(), POLL_CREATED, 1);
        }
        return getById(pollId);
    }

    /** Saison terminée : ses sondages sont en consultation seule (un sondage sans saison appartient à la saison en cours). */
    private void requireEditableSeason(long pollId) {
        Long season = jdbc.query("SELECT season_id FROM polls WHERE id = ?",
                rs -> rs.next() ? rs.getObject(1, Long.class) : null, pollId);
        seasons.requireEditable(season);
    }

    public PollDto update(long id, UpdatePollPayload payload) {
        requireEditableSeason(id);
        RawPoll existing = requireRawPoll(id);
        requireManagePermission(existing);
        String title = payload != null && payload.title() != null
                ? cleanRequired(payload.title(), 200, "La question du sondage est obligatoire")
                : existing.title();
        String description = payload != null && payload.description() != null
                ? cleanOptional(payload.description(), 1000)
                : existing.description();
        boolean allowMultiple = payload != null && payload.allowMultiple() != null
                ? payload.allowMultiple() : existing.allowMultiple();
        List<OptionInput> addedOptions = payload != null ? cleanOptions(payload.newOptions(), existing.pollType()) : List.of();

        changeLog.record("Sondages : modification de « " + title + " »", () -> {
            jdbc.update("""
                    UPDATE polls
                    SET title = ?, description = ?, allow_multiple = ?, updated_at = CURRENT_TIMESTAMP
                    WHERE id = ?
                    """, title, description, allowMultiple, id);
            if (!addedOptions.isEmpty()) {
                Integer maxOrder = jdbc.queryForObject(
                        "SELECT COALESCE(MAX(display_order), -1) FROM poll_options WHERE poll_id = ?",
                        Integer.class, id);
                insertOptions(id, addedOptions, (maxOrder != null ? maxOrder : -1) + 1);
            }
            return null;
        });
        return getById(id);
    }

    public PollDto vote(long pollId, VotePayload payload) {
        requireEditableSeason(pollId);
        RawPoll poll = requireRawPoll(pollId);
        if (poll.closed()) {
            throw new IllegalArgumentException("Ce sondage est clôturé");
        }
        if (payload == null || payload.optionId() == null) {
            throw new IllegalArgumentException("Proposition manquante");
        }
        long optionId = payload.optionId();
        Integer belongs = jdbc.queryForObject(
                "SELECT COUNT(*) FROM poll_options WHERE id = ? AND poll_id = ?",
                Integer.class, optionId, pollId);
        if (belongs == null || belongs == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Proposition introuvable dans ce sondage");
        }

        String rawVote = payload.voteValue() != null ? payload.voteValue().strip().toUpperCase(Locale.ROOT) : "";
        boolean clearVote = rawVote.isEmpty() || "NONE".equals(rawVote);
        if (!clearVote && !VOTE_VALUES.contains(rawVote)) {
            throw new IllegalArgumentException("Réponse invalide : " + rawVote);
        }
        if ("CHOICE".equals(poll.pollType()) && "MAYBE".equals(rawVote)) {
            throw new IllegalArgumentException("La réponse « Peut-être » est réservée aux sondages de dates");
        }

        CurrentUserService.CurrentUser user = currentUser.current();
        String voterUsername = user.username().toLowerCase(Locale.ROOT);
        String voterName = resolveVoterName(user);

        changeLog.record("Sondages : vote sur « " + poll.title() + " »", () -> {
            if (clearVote) {
                jdbc.update("DELETE FROM poll_votes WHERE option_id = ? AND LOWER(voter_username) = ?",
                        optionId, voterUsername);
            } else {
                if (!poll.allowMultiple()) {
                    jdbc.update("""
                            DELETE FROM poll_votes
                            WHERE LOWER(voter_username) = ?
                              AND option_id IN (SELECT id FROM poll_options WHERE poll_id = ? AND id <> ?)
                            """, voterUsername, pollId, optionId);
                }
                int updated = jdbc.update("""
                        UPDATE poll_votes
                        SET vote_value = ?, voter_name = ?, updated_at = CURRENT_TIMESTAMP
                        WHERE option_id = ? AND LOWER(voter_username) = ?
                        """, rawVote, voterName, optionId, voterUsername);
                if (updated == 0) {
                    jdbc.update("""
                            INSERT INTO poll_votes (option_id, voter_username, voter_name, vote_value, updated_at)
                            VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP)
                            """, optionId, voterUsername, voterName, rawVote);
                }
            }
            jdbc.update("UPDATE polls SET updated_at = CURRENT_TIMESTAMP WHERE id = ?", pollId);
            return null;
        });
        return getById(pollId);
    }

    public PollDto updateStatus(long pollId, StatusPayload payload) {
        requireEditableSeason(pollId);
        RawPoll poll = requireRawPoll(pollId);
        requireManagePermission(poll);
        boolean closed = payload != null && payload.closed() != null ? payload.closed() : !poll.closed();
        Long winningOptionId = closed && payload != null ? payload.winningOptionId() : null;
        if (winningOptionId != null) {
            Integer count = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM poll_options WHERE id = ? AND poll_id = ?",
                    Integer.class, winningOptionId, pollId);
            if (count == null || count == 0) {
                throw new IllegalArgumentException("Proposition retenue invalide");
            }
        }
        String action = closed ? "clôture" : "réouverture";
        changeLog.record("Sondages : " + action + " de « " + poll.title() + " »", () -> {
            jdbc.update("""
                    UPDATE polls
                    SET closed = ?, winning_option_id = ?, updated_at = CURRENT_TIMESTAMP
                    WHERE id = ?
                    """, closed, winningOptionId, pollId);
            return null;
        });
        return getById(pollId);
    }

    public void delete(long pollId) {
        requireEditableSeason(pollId);
        RawPoll poll = requireRawPoll(pollId);
        requireManagePermission(poll);
        changeLog.record("Sondages : suppression de « " + poll.title() + " »", () -> {
            jdbc.update("DELETE FROM polls WHERE id = ?", pollId);
            return null;
        });
    }

    public BureauMailService.Recipients emailRecipients() {
        return bureauMail.recipients();
    }

    /**
     * Limites d'un simple membre, comptées par personne et conservées en base ({@link ActivityMonitor}) : un e-mail de
     * sondage par heure et trois par 24 heures, quel que soit le sondage ; cinq sondages créés par 24 heures. Le bureau
     * n'est pas limité.
     */
    private static final java.time.Duration MEMBER_EMAIL_INTERVAL = java.time.Duration.ofHours(1);
    static final int MEMBER_EMAILS_PER_DAY = 3;
    static final int MEMBER_POLLS_PER_DAY = 5;
    private static final String POLL_EMAIL = "POLL_EMAIL";
    private static final String POLL_CREATED = "POLL_CREATED";

    public PollEmailResult sendEmail(long pollId, PollEmailPayload payload) {
        // Saison terminée : plus personne ne peut répondre, l'invitation à voter ne part plus
        requireEditableSeason(pollId);
        RawPoll raw = requireRawPoll(pollId);
        requireManagePermission(raw);
        PollDto poll = getById(pollId);
        CurrentUserService.CurrentUser sender = currentUser.current();
        boolean limited = monitor.monitored(sender);
        if (limited) {
            boolean tooSoon = monitor.count(sender.username(), POLL_EMAIL, MEMBER_EMAIL_INTERVAL) >= 1;
            if (tooSoon || monitor.count(sender.username(), POLL_EMAIL, java.time.Duration.ofHours(24)) >= MEMBER_EMAILS_PER_DAY) {
                monitor.alert(sender.username(), ActivityMonitor.Signal.POLLS, "nouvel envoi d'un sondage par e-mail à tous les membres refusé "
                        + "(limite : un par heure et " + MEMBER_EMAILS_PER_DAY + " par 24 heures)");
                throw new IllegalArgumentException(tooSoon
                        ? "Vous avez déjà envoyé un sondage par e-mail il y a moins d'une heure : "
                                + "réessayez plus tard, ou demandez à un membre du bureau de l'envoyer"
                        : "Vous avez déjà envoyé " + MEMBER_EMAILS_PER_DAY + " sondages par e-mail en 24 heures : "
                                + "réessayez demain, ou demandez à un membre du bureau de l'envoyer");
            }
        }

        List<String> to = jdbc.queryForList("SELECT DISTINCT LOWER(u.external_email) " + MEMBERS_EMAIL_QUERY
                + " AND u.external_email IS NOT NULL AND u.external_email <> ''", String.class);
        if (to.isEmpty()) {
            throw new IllegalArgumentException("Aucun membre n'a d'adresse e-mail personnelle enregistrée");
        }
        List<String> without = bureauMail.recipients().withoutEmail();

        String customMessage = payload != null ? cleanOptional(payload.message(), 4000) : "";
        CurrentUserService.CurrentUser user = currentUser.current();
        String senderName = resolveVoterName(user);
        String replyTo = user.username() != null && user.username().contains("@") ? user.username() : null;
        String subject = subject(poll);
        String html = buildPollEmailHtml(poll, customMessage, senderName);

        mailSender.sendToMany(to, subject, html, replyTo, List.of());
        if (limited) {
            monitor.record(sender.username(), POLL_EMAIL, 1);
        }
        log.info("Sondage « {} » (#{}) envoyé par e-mail par {} à {} membre(s)",
                poll.title(), poll.id(), user.username(), to.size());
        return new PollEmailResult(to.size(), without);
    }

    /**
     * Mail de test (bureau et administrateurs, règle générale de SecurityConfig) : le même mail que {@link #sendEmail},
     * envoyé uniquement à l'adresse personnelle de la personne connectée, pour le vérifier avant l'envoi à tous.
     */
    public PollEmailTestResult sendTestEmail(long pollId, PollEmailPayload payload) {
        requireEditableSeason(pollId);
        PollDto poll = getById(pollId);
        CurrentUserService.CurrentUser user = currentUser.current();
        String email = jdbc.queryForList("SELECT external_email FROM app_users WHERE LOWER(username) = LOWER(?)",
                        String.class, user.username()).stream()
                .filter(e -> e != null && !e.isBlank()).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Aucune adresse e-mail personnelle n'est enregistrée pour votre compte (Paramètres › Notifications)"));
        String customMessage = payload != null ? cleanOptional(payload.message(), 4000) : "";
        mailSender.send(email, "[Test] " + subject(poll),
                buildPollEmailHtml(poll, customMessage, resolveVoterName(user)));
        log.info("Mail de test du sondage #{} envoyé à {}", poll.id(), user.username());
        return new PollEmailTestResult(email);
    }

    /** Objet de l'e-mail : « [Asso Sondage] Titre ». */
    private String subject(PollDto poll) {
        return "[" + organization.shortName() + " Sondage] " + poll.title();
    }

    private String buildPollEmailHtml(PollDto poll, String customMessage, String senderName) {
        String app = esc(organization.shortName()) + " App";
        StringBuilder sb = new StringBuilder("<!doctype html><html lang=\"fr\"><head><meta charset=\"utf-8\"></head>"
                + "<body style=\"margin:0;padding:16px;background:#f1f5f9;font-family:Arial,Helvetica,sans-serif;font-size:14px;color:#0f172a\">"
                + "<div style=\"max-width:680px;margin:0 auto;background:#ffffff;border:1px solid #e2e8f0;border-radius:10px;padding:22px 24px\">");
        sb.append(MailLayout.header(organization));

        String badge = "DATE".equals(poll.pollType()) ? "📅 Sondage de date" : "🗳️ Sondage / Vote";
        sb.append("<div style=\"display:inline-block;padding:4px 10px;border-radius:999px;background:#eff6ff;color:#1d4ed8;font-size:12px;font-weight:700;margin-bottom:10px\">")
                .append(esc(badge))
                .append(poll.allowMultiple() ? " · Plusieurs réponses possibles" : " · 1 seule réponse")
                .append("</div>");
        sb.append("<h1 style=\"font-size:20px;color:#1e3a8a;margin:0 0 12px\">").append(esc(poll.title())).append("</h1>");

        if (!customMessage.isEmpty()) {
            sb.append("<div style=\"margin:0 0 14px;padding:10px 14px;background:#f8fafc;border-left:4px solid #2563eb;border-radius:4px;line-height:1.5\">")
                    .append(esc(customMessage).replace("\n", "<br>"))
                    .append("</div>");
        }
        if (poll.description() != null && !poll.description().isBlank()) {
            sb.append("<p style=\"margin:0 0 14px;color:#334155;line-height:1.5\">")
                    .append(esc(poll.description()).replace("\n", "<br>"))
                    .append("</p>");
        }

        sb.append("<h2 style=\"font-size:15px;color:#1e293b;margin:16px 0 8px\">Propositions :</h2>");
        sb.append("<ul style=\"margin:0 0 18px;padding-left:20px;line-height:1.6\">");
        for (PollOptionDto opt : poll.options()) {
            sb.append("<li style=\"margin-bottom:4px\"><strong>").append(esc(formatOptionForMail(opt, poll.pollType()))).append("</strong>");
            if (opt.yesCount() > 0 || opt.maybeCount() > 0) {
                sb.append(" <span style=\"color:#64748b;font-size:13px\">(").append(opt.yesCount())
                        .append(" vote").append(opt.yesCount() > 1 ? "s" : "");
                if (opt.maybeCount() > 0) {
                    sb.append(", ").append(opt.maybeCount()).append(" peut-être");
                }
                sb.append(")</span>");
            }
            sb.append("</li>");
        }
        sb.append("</ul>");

        if (!appUrl.isEmpty()) {
            String pollUrl = appUrl + "/?ouvrir=sondages&id=" + poll.id();
            sb.append("<p style=\"margin:20px 0\">"
                    + "<a href=\"").append(esc(pollUrl)).append("\" "
                    + "style=\"display:inline-block;padding:10px 18px;background:#1d4ed8;color:#ffffff;text-decoration:none;border-radius:8px;font-weight:700\">"
                    + "Répondre au sondage dans ").append(app).append("</a></p>");
        }

        sb.append("<p style=\"color:#64748b;font-size:12px;margin-top:24px\">Sondage partagé par ")
                .append(esc(senderName))
                .append(" pour l'association ").append(esc(organization.name())).append(".");
        if (!appUrl.isEmpty()) {
            sb.append(" <a href=\"").append(esc(appUrl)).append("\" style=\"color:#64748b\">Ouvrir ").append(app).append("</a>");
        }
        sb.append("</p></div></body></html>");
        return sb.toString();
    }

    private static String formatOptionForMail(PollOptionDto opt, String pollType) {
        if ("DATE".equals(pollType) && opt.optionDate() != null) {
            String formatted = opt.optionDate().format(FRENCH_DATE);
            formatted = Character.toUpperCase(formatted.charAt(0)) + formatted.substring(1);
            String rawIso = opt.optionDate().toString();
            if (opt.label() != null && !opt.label().isBlank() && !opt.label().equals(rawIso)) {
                return formatted + " — " + opt.label();
            }
            return formatted;
        }
        return opt.label();
    }

    private static String esc(String value) {
        return value == null ? "" : HtmlUtils.htmlEscape(value, "UTF-8");
    }

    private RawPoll requireRawPoll(long id) {
        try {
            return jdbc.queryForObject("""
                    SELECT id, title, description, poll_type, allow_multiple, closed, winning_option_id,
                           created_by, created_by_username, created_at, updated_at
                    FROM polls WHERE id = ?
                    """, (rs, i) -> {
                Timestamp createdAt = rs.getTimestamp("created_at");
                Timestamp updatedAt = rs.getTimestamp("updated_at");
                return new RawPoll(
                        rs.getLong("id"),
                        rs.getString("title"),
                        rs.getString("description"),
                        rs.getString("poll_type"),
                        rs.getBoolean("allow_multiple"),
                        rs.getBoolean("closed"),
                        (Long) rs.getObject("winning_option_id", Long.class),
                        rs.getString("created_by"),
                        rs.getString("created_by_username"),
                        createdAt != null ? createdAt.toLocalDateTime() : null,
                        updatedAt != null ? updatedAt.toLocalDateTime() : null);
            }, id);
        } catch (EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Sondage introuvable");
        }
    }

    private void requireManagePermission(RawPoll poll) {
        CurrentUserService.CurrentUser user = currentUser.current();
        if (!canManage(poll, user)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Seul l'auteur du sondage ou un membre du bureau peut effectuer cette action");
        }
    }

    private static boolean canManage(RawPoll poll, CurrentUserService.CurrentUser user) {
        if (user.bureau()) {
            return true;
        }
        return poll.createdByUsername() != null
                && poll.createdByUsername().equalsIgnoreCase(user.username());
    }

    private List<PollDto> hydratePolls(List<RawPoll> polls, CurrentUserService.CurrentUser user) {
        String myUsername = user.username().toLowerCase(Locale.ROOT);
        List<RawOption> allOptions = jdbc.query("""
                SELECT id, poll_id, label, option_date, display_order
                FROM poll_options
                ORDER BY poll_id, display_order, id
                """, (rs, i) -> {
            Date d = rs.getDate("option_date");
            return new RawOption(
                    rs.getLong("id"),
                    rs.getLong("poll_id"),
                    rs.getString("label"),
                    d != null ? d.toLocalDate() : null,
                    rs.getInt("display_order"));
        });

        Map<Long, List<PollVoteDto>> votesByOption = new HashMap<>();
        jdbc.query("""
                SELECT option_id, voter_username, voter_name, vote_value
                FROM poll_votes
                ORDER BY CASE WHEN vote_value = 'YES' THEN 0 ELSE 1 END, LOWER(voter_name), id
                """, rs -> {
            long optId = rs.getLong("option_id");
            votesByOption.computeIfAbsent(optId, k -> new ArrayList<>()).add(new PollVoteDto(
                    rs.getString("voter_username"),
                    rs.getString("voter_name"),
                    rs.getString("vote_value")));
        });

        Map<Long, List<RawOption>> optionsByPoll = new HashMap<>();
        for (RawOption opt : allOptions) {
            optionsByPoll.computeIfAbsent(opt.pollId(), k -> new ArrayList<>()).add(opt);
        }

        List<PollDto> result = new ArrayList<>(polls.size());
        for (RawPoll poll : polls) {
            List<RawOption> rawOpts = optionsByPoll.getOrDefault(poll.id(), List.of());
            List<PollOptionDto> optDtos = new ArrayList<>(rawOpts.size());
            java.util.Set<String> voters = new java.util.HashSet<>();
            for (RawOption opt : rawOpts) {
                List<PollVoteDto> votes = votesByOption.getOrDefault(opt.id(), List.of());
                int yes = 0;
                int maybe = 0;
                String myVote = null;
                for (PollVoteDto v : votes) {
                    voters.add(v.voterUsername().toLowerCase(Locale.ROOT));
                    if ("YES".equals(v.voteValue())) {
                        yes++;
                    } else if ("MAYBE".equals(v.voteValue())) {
                        maybe++;
                    }
                    if (v.voterUsername().equalsIgnoreCase(myUsername)) {
                        myVote = v.voteValue();
                    }
                }
                optDtos.add(new PollOptionDto(opt.id(), opt.pollId(), opt.label(), opt.optionDate(),
                        opt.displayOrder(), yes, maybe, myVote, votes));
            }
            result.add(new PollDto(
                    poll.id(), poll.title(), poll.description(), poll.pollType(), poll.allowMultiple(),
                    poll.closed(), poll.winningOptionId(), poll.createdBy(), poll.createdByUsername(),
                    poll.createdAt(), poll.updatedAt(), canManage(poll, user), voters.size(), optDtos));
        }
        return result;
    }

    private void insertOptions(long pollId, List<OptionInput> options, int startOrder) {
        for (int i = 0; i < options.size(); i++) {
            OptionInput opt = options.get(i);
            int order = startOrder + i;
            jdbc.update("""
                    INSERT INTO poll_options (poll_id, label, option_date, display_order)
                    VALUES (?, ?, ?, ?)
                    """, pollId, opt.label(), opt.optionDate() != null ? Date.valueOf(opt.optionDate()) : null, order);
        }
    }

    /** Signature d'un vote ou d'un e-mail : membre relié au compte par un administrateur, sinon le nom affiché du compte. */
    private String resolveVoterName(CurrentUserService.CurrentUser user) {
        return myTasks.memberOf(user.username()).filter(name -> !name.isBlank()).orElse(user.displayName());
    }

    private static List<OptionInput> cleanOptions(List<OptionInput> raw, String pollType) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<OptionInput> out = new ArrayList<>();
        for (OptionInput item : raw) {
            if (item == null) continue;
            LocalDate date = item.optionDate();
            String label = cleanOptional(item.label(), 200);
            if ("DATE".equals(pollType) && date != null && label.isEmpty()) {
                label = date.toString();
            }
            if (!label.isEmpty()) {
                out.add(new OptionInput(label, date));
            }
        }
        return out;
    }

    private static String cleanRequired(String value, int maxLen, String errorMsg) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(errorMsg);
        }
        String trimmed = value.strip();
        return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
    }

    private static String cleanOptional(String value, int maxLen) {
        if (value == null) {
            return "";
        }
        String trimmed = value.strip();
        return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
    }
}
