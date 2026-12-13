package asso.gestion.gym;

import asso.gestion.gym.GymImportParser.ImportRow;
import asso.gestion.gym.GymActivityService.ActivityDto;
import asso.gestion.history.ChangeLogService;
import asso.gestion.security.CurrentUserService;
import asso.gestion.service.SeasonService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Onglet « Gym » : participants de la section (coordonnées, bulletin d'adhésion, certificat médical, cotisation),
 * paiements (plusieurs par participant) et calendrier des séances, par saison. Le compte de la section a été retiré de
 * l'application : la table {@code gym_ledger_entries} reste en base, dans la sauvegarde et l'Historique.
 * <p>
 * Tout l'onglet est réservé au bureau et aux administrateurs, lecture comprise (données personnelles) : règle
 * {@code /api/gym/**} de SecurityConfig. Les écritures sont enregistrées dans l'Historique (« Gym : … ») et refusées
 * sur une saison terminée.
 */
@Service
public class GymService {

    /** Modes de paiement (colonne gym_payments.mode). */
    public static final List<String> PAYMENT_MODES = List.of("CHEQUE", "VIREMENT", "CHEQUE_VACANCES", "ESPECES", "AUTRE");

    public record PaymentDto(Long id, Long participantId, LocalDate paidOn, BigDecimal amount, String mode, String note) {}

    /** @param totalPaid somme des paiements ; {@code feeDue - totalPaid} reste à payer (rien pour l'animateur) */
    public record ParticipantDto(Long id, Long seasonId, String lastName, String firstName, String phone, String email,
                                 String address, String city, LocalDate birthDate, boolean registrationForm,
                                 boolean medicalCertificate, LocalDate certificateDate, BigDecimal feeDue,
                                 BigDecimal insuranceAmount, boolean coach, String comment, LocalDateTime updatedAt,
                                 String updatedBy, BigDecimal totalPaid, List<PaymentDto> payments) {}

    public record SessionDto(Long id, Long seasonId, LocalDate sessionDate, String label, boolean cancelled, String note) {}

    /** Tout l'onglet d'une activité et d'une saison (renvoyé aussi après chaque écriture). */
    public record Overview(Long seasonId, Long activityId, boolean editable, List<ActivityDto> activities,
                           List<ParticipantDto> participants, List<SessionDto> sessions) {}

    public record ParticipantPayload(Long seasonId, String lastName, String firstName, String phone, String email,
                                     String address, String city, LocalDate birthDate, Boolean registrationForm,
                                     Boolean medicalCertificate, LocalDate certificateDate, BigDecimal feeDue,
                                     BigDecimal insuranceAmount, Boolean coach, String comment) {}

    public record PaymentPayload(LocalDate paidOn, BigDecimal amount, String mode, String note) {}

    public record SessionPayload(Long seasonId, LocalDate sessionDate, String label, Boolean cancelled, String note) {}

    /** Séances hebdomadaires du {@code from} au {@code to} (même jour de la semaine que {@code from}). */
    public record SessionSeriesPayload(Long seasonId, LocalDate from, LocalDate to, String label) {}

    /** Résultat de l'import d'un fichier, avec les remarques à vérifier (montants ambigus…). */
    public record ImportResult(int created, int updated, int payments, List<String> warnings, Overview overview) {}

    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999.99");
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    private static final int MAX_SERIES = 60;

    private record Storage(String participants, String payments, String sessions, boolean legacy) {}

    private static final Storage LEGACY_STORAGE = new Storage("gym_participants", "gym_payments", "gym_sessions", true);
    private static final Storage ACTIVITY_STORAGE = new Storage(
            "gym_activity_participants", "gym_activity_payments", "gym_activity_sessions", false);

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final CurrentUserService currentUser;
    private final SeasonService seasons;
    private final GymActivityService activities;

    public GymService(JdbcTemplate jdbc, ChangeLogService changeLog, CurrentUserService currentUser,
                      SeasonService seasons, GymActivityService activities) {
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.currentUser = currentUser;
        this.seasons = seasons;
        this.activities = activities;
    }

    // ===== Lecture =====

    public Overview overview(Long seasonId, Long activityId) {
        ActivityDto activity = activities.resolve(activityId);
        Storage storage = storage(activity);
        long season = seasons.resolve(seasonId).getId();
        Map<Long, List<PaymentDto>> payments = new HashMap<>();
        jdbc.query("SELECT p.id, p.participant_id, p.paid_on, p.amount, p.mode, p.note FROM " + storage.payments() + " p "
                        + "JOIN " + storage.participants() + " g ON g.id = p.participant_id WHERE g.season_id = ? "
                        + activityFilter(storage, "g")
                        + "ORDER BY p.paid_on NULLS FIRST, p.id",
                rs -> {
                    PaymentDto p = new PaymentDto(rs.getLong("id"), rs.getLong("participant_id"),
                            rs.getObject("paid_on", LocalDate.class), rs.getBigDecimal("amount"), rs.getString("mode"),
                            rs.getString("note"));
                    payments.computeIfAbsent(p.participantId(), k -> new ArrayList<>()).add(p);
                }, activityArgs(storage, activity.id(), season));
        List<ParticipantDto> participants = jdbc.query("SELECT * FROM " + storage.participants() + " WHERE season_id = ? "
                        + activityFilter(storage, null)
                        + "ORDER BY LOWER(last_name), LOWER(first_name), id",
                (rs, i) -> {
                    List<PaymentDto> own = payments.getOrDefault(rs.getLong("id"), List.of());
                    Timestamp updated = rs.getTimestamp("updated_at");
                    return new ParticipantDto(rs.getLong("id"), rs.getLong("season_id"), rs.getString("last_name"),
                            rs.getString("first_name"), rs.getString("phone"), rs.getString("email"),
                            rs.getString("address"), rs.getString("city"), rs.getObject("birth_date", LocalDate.class),
                            rs.getBoolean("registration_form"), rs.getBoolean("medical_certificate"),
                            rs.getObject("certificate_date", LocalDate.class), rs.getBigDecimal("fee_due"),
                            rs.getBigDecimal("insurance_amount"), rs.getBoolean("coach"), rs.getString("comment"),
                            updated == null ? null : updated.toLocalDateTime(), rs.getString("updated_by"),
                            own.stream().map(PaymentDto::amount).reduce(BigDecimal.ZERO, BigDecimal::add), own);
                }, activityArgs(storage, activity.id(), season));
        List<SessionDto> sessions = jdbc.query("SELECT id, season_id, session_date, label, cancelled, note FROM " + storage.sessions()
                        + " WHERE season_id = ? " + activityFilter(storage, null) + "ORDER BY session_date, id",
                (rs, i) -> new SessionDto(rs.getLong("id"), rs.getLong("season_id"),
                        rs.getObject("session_date", LocalDate.class), rs.getString("label"), rs.getBoolean("cancelled"),
                        rs.getString("note")), activityArgs(storage, activity.id(), season));
        return new Overview(season, activity.id(), seasons.isEditable(season), activities.list(), participants, sessions);
    }

    // ===== Participants =====

    public Overview createParticipant(Long activityId, ParticipantPayload payload) {
        ActivityDto activity = writableActivity(activityId);
        Storage storage = storage(activity);
        ParticipantPayload p = validate(payload);
        long season = editableSeason(p.seasonId());
        changeLog.record(activityPrefix(activity) + "ajout de « " + fullName(p.lastName(), p.firstName()) + " »",
                () -> insertParticipant(storage, activity.id(), season, p));
        return overview(season, activity.id());
    }

    public Overview updateParticipant(Long activityId, long id, ParticipantPayload payload) {
        ActivityDto activity = writableActivity(activityId);
        Storage storage = storage(activity);
        ParticipantPayload p = validate(payload);
        long season = seasonOf(storage.participants(), id, storage, activity.id(), "Participant introuvable");
        changeLog.record(activityPrefix(activity) + "modification de « " + fullName(p.lastName(), p.firstName()) + " »",
                () -> jdbc.update("UPDATE " + storage.participants() + " SET last_name = ?, first_name = ?, phone = ?, email = ?, address = ?, "
                                + "city = ?, birth_date = ?, registration_form = ?, medical_certificate = ?, certificate_date = ?, "
                                + "fee_due = ?, insurance_amount = ?, coach = ?, comment = ?, updated_at = ?, updated_by = ? WHERE id = ?"
                                + activityFilter(storage, null),
                        activityArgs(storage, activity.id(), p.lastName(), p.firstName(), p.phone(), p.email(),
                                p.address(), p.city(), sqlDate(p.birthDate()), p.registrationForm(),
                                p.medicalCertificate(), sqlDate(p.certificateDate()), p.feeDue(), p.insuranceAmount(),
                                p.coach(), p.comment(), now(), author(), id)));
        return overview(season, activity.id());
    }

    public Overview deleteParticipant(Long activityId, long id) {
        ActivityDto activity = writableActivity(activityId);
        Storage storage = storage(activity);
        long season = seasonOf(storage.participants(), id, storage, activity.id(), "Participant introuvable");
        String name = participantName(storage, activity.id(), id);
        changeLog.record(activityPrefix(activity) + "suppression de « " + name.strip() + " »",
                () -> jdbc.update("DELETE FROM " + storage.participants() + " WHERE id = ?" + activityFilter(storage, null),
                        activityArgs(storage, activity.id(), id)));
        return overview(season, activity.id());
    }

    // ===== Paiements =====

    public Overview addPayment(Long activityId, long participantId, PaymentPayload payload) {
        ActivityDto activity = writableActivity(activityId);
        Storage storage = storage(activity);
        long season = seasonOf(storage.participants(), participantId, storage, activity.id(), "Participant introuvable");
        if (payload == null) {
            throw new IllegalArgumentException("Paiement manquant");
        }
        BigDecimal amount = amount(payload.amount(), "Montant du paiement");
        if (amount.signum() == 0) {
            throw new IllegalArgumentException("Le montant du paiement est obligatoire");
        }
        String mode = payload.mode() == null ? "CHEQUE" : payload.mode().strip().toUpperCase(Locale.ROOT);
        if (!PAYMENT_MODES.contains(mode)) {
            throw new IllegalArgumentException("Mode de paiement inconnu : " + payload.mode());
        }
        LocalDate paidOn = payload.paidOn() == null ? today() : payload.paidOn();
        String note = text(payload.note(), 255, "Note du paiement");
        String name = participantName(storage, activity.id(), participantId);
        changeLog.record(activityPrefix(activity) + "paiement de " + amount.toPlainString().replace('.', ',')
                        + " € pour « " + name.strip() + " »",
                () -> insertPayment(storage, participantId, paidOn, amount, mode, note));
        return overview(season, activity.id());
    }

    public Overview deletePayment(Long activityId, long paymentId) {
        ActivityDto activity = writableActivity(activityId);
        Storage storage = storage(activity);
        String paymentOwner = storage.legacy()
                ? "SELECT participant_id FROM " + storage.payments() + " WHERE id = ?"
                : "SELECT p.participant_id FROM " + storage.payments() + " p JOIN " + storage.participants()
                        + " g ON g.id = p.participant_id WHERE p.id = ? AND g.activity_id = ?";
        List<Long> participant = storage.legacy()
                ? jdbc.queryForList(paymentOwner, Long.class, paymentId)
                : jdbc.queryForList(paymentOwner, Long.class, paymentId, activity.id());
        if (participant.isEmpty()) {
            throw new IllegalArgumentException("Paiement introuvable");
        }
        long season = seasonOf(storage.participants(), participant.getFirst(), storage, activity.id(), "Participant introuvable");
        String deletePayment = storage.legacy()
                ? "DELETE FROM " + storage.payments() + " WHERE id = ?"
                : "DELETE FROM " + storage.payments() + " WHERE id = ? AND participant_id IN "
                        + "(SELECT id FROM " + storage.participants() + " WHERE activity_id = ?)";
        changeLog.record(activityPrefix(activity) + "suppression d'un paiement",
                () -> jdbc.update(deletePayment, activityArgs(storage, activity.id(), paymentId)));
        return overview(season, activity.id());
    }

    // ===== Séances =====

    public Overview createSession(Long activityId, SessionPayload payload) {
        ActivityDto activity = writableActivity(activityId);
        Storage storage = storage(activity);
        if (payload == null || payload.sessionDate() == null) {
            throw new IllegalArgumentException("La date de la séance est obligatoire");
        }
        long season = editableSeason(payload.seasonId());
        String label = orEmpty(text(payload.label(), 160, "Libellé"));
        String note = text(payload.note(), 255, "Remarque");
        changeLog.record(activityPrefix(activity) + "ajout de la séance du " + fr(payload.sessionDate()),
                () -> insertSession(storage, activity.id(), season, payload.sessionDate(), label,
                        Boolean.TRUE.equals(payload.cancelled()), note));
        return overview(season, activity.id());
    }

    public Overview createSessionSeries(Long activityId, SessionSeriesPayload payload) {
        ActivityDto activity = writableActivity(activityId);
        Storage storage = storage(activity);
        if (payload == null || payload.from() == null || payload.to() == null) {
            throw new IllegalArgumentException("Indiquez la première et la dernière séance");
        }
        if (payload.to().isBefore(payload.from())) {
            throw new IllegalArgumentException("La dernière séance doit être après la première");
        }
        if (ChronoUnit.WEEKS.between(payload.from(), payload.to()) >= MAX_SERIES) {
            throw new IllegalArgumentException("Période trop longue : " + MAX_SERIES + " séances au maximum");
        }
        long season = editableSeason(payload.seasonId());
        String label = orEmpty(text(payload.label(), 160, "Libellé"));
        Set<LocalDate> existing = new HashSet<>(jdbc.query("SELECT session_date FROM " + storage.sessions()
                                + " WHERE season_id = ? " + activityFilter(storage, null),
                (rs, i) -> rs.getObject(1, LocalDate.class), activityArgs(storage, activity.id(), season)));
        List<LocalDate> dates = new ArrayList<>();
        for (LocalDate d = payload.from(); !d.isAfter(payload.to()); d = d.plusWeeks(1)) {
            if (!existing.contains(d)) {
                dates.add(d);
            }
        }
        if (dates.isEmpty()) {
            throw new IllegalArgumentException("Toutes ces séances existent déjà");
        }
        changeLog.record(activityPrefix(activity) + "ajout de " + dates.size() + " séance(s) du "
                        + fr(dates.getFirst()) + " au " + fr(dates.getLast()),
                () -> {
                    for (LocalDate d : dates) {
                        insertSession(storage, activity.id(), season, d, label, false, null);
                    }
                    return null;
                });
        return overview(season, activity.id());
    }

    public Overview updateSession(Long activityId, long id, SessionPayload payload) {
        ActivityDto activity = writableActivity(activityId);
        Storage storage = storage(activity);
        long season = seasonOf(storage.sessions(), id, storage, activity.id(), "Séance introuvable");
        if (payload == null || payload.sessionDate() == null) {
            throw new IllegalArgumentException("La date de la séance est obligatoire");
        }
        String label = orEmpty(text(payload.label(), 160, "Libellé"));
        String note = text(payload.note(), 255, "Remarque");
        boolean cancelled = Boolean.TRUE.equals(payload.cancelled());
        changeLog.record(activityPrefix(activity) + "séance du " + fr(payload.sessionDate())
                        + (cancelled ? " annulée" : " modifiée"),
                () -> jdbc.update("UPDATE " + storage.sessions()
                                + " SET session_date = ?, label = ?, cancelled = ?, note = ? WHERE id = ?"
                                + activityFilter(storage, null),
                        activityArgs(storage, activity.id(), sqlDate(payload.sessionDate()), label, cancelled, note, id)));
        return overview(season, activity.id());
    }

    public Overview deleteSession(Long activityId, long id) {
        ActivityDto activity = writableActivity(activityId);
        Storage storage = storage(activity);
        long season = seasonOf(storage.sessions(), id, storage, activity.id(), "Séance introuvable");
        LocalDate date = jdbc.queryForObject("SELECT session_date FROM " + storage.sessions()
                        + " WHERE id = ?" + activityFilter(storage, null), LocalDate.class,
                activityArgs(storage, activity.id(), id));
        changeLog.record(activityPrefix(activity) + "suppression de la séance du " + fr(date),
                () -> jdbc.update("DELETE FROM " + storage.sessions() + " WHERE id = ?" + activityFilter(storage, null),
                        activityArgs(storage, activity.id(), id)));
        return overview(season, activity.id());
    }

    // ===== Import d'un fichier (liste des participants) =====

    /**
     * Chaque ligne est rapprochée d'un participant de la saison par nom et prénom (sans tenir compte des majuscules) :
     * trouvé, il est complété (une cellule vide ne remplace pas la valeur existante) ; sinon il est ajouté. Le « total
     * payé » du fichier devient un paiement uniquement si le participant n'en a encore aucun (un second import ne
     * double donc pas les paiements). L'import forme une seule modification dans l'Historique.
     */
    public ImportResult importRows(Long activityId, Long seasonId, GymImportParser.Parsed parsed) {
        ActivityDto activity = writableActivity(activityId);
        Storage storage = storage(activity);
        List<ImportRow> rows = parsed.rows();
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Aucun participant trouvé dans le fichier (colonnes « Nom » et « Prénom » attendues)");
        }
        long season = editableSeason(seasonId);
        BigDecimal usualFee = usualFee(rows);
        int[] counts = new int[3];
        changeLog.record(activityPrefix(activity) + "import de " + rows.size() + " participant(s)", () -> {
            for (ImportRow r : rows) {
                List<Long> found = jdbc.queryForList("SELECT id FROM " + storage.participants()
                                + " WHERE season_id = ? AND LOWER(last_name) = ? AND LOWER(first_name) = ?"
                                + activityFilter(storage, null) + " ORDER BY id", Long.class,
                        activityArgs(storage, activity.id(), season, r.lastName().toLowerCase(Locale.ROOT),
                                r.firstName().toLowerCase(Locale.ROOT)));
                boolean paid = r.paid() != null && r.paid().signum() > 0;
                long id;
                if (found.isEmpty()) {
                    BigDecimal fee = r.feeDue() != null ? r.feeDue() : r.coach() ? BigDecimal.ZERO : paid ? r.paid() : usualFee;
                    id = insertParticipant(storage, activity.id(), season,
                            new ParticipantPayload(season, r.lastName(), r.firstName(), r.phone(),
                            r.email(), r.address(), r.city(), r.birthDate(), Boolean.TRUE.equals(r.registrationForm()),
                                    Boolean.TRUE.equals(r.medicalCertificate()), r.certificateDate(), fee,
                                    r.insurance() == null ? BigDecimal.ZERO : r.insurance(), r.coach(), null));
                    counts[0]++;
                } else {
                    id = found.getFirst();
                    jdbc.update("UPDATE " + storage.participants() + " SET phone = COALESCE(?, phone), email = COALESCE(?, email), "
                                    + "address = COALESCE(?, address), city = COALESCE(?, city), birth_date = COALESCE(?, birth_date), "
                                    + "registration_form = COALESCE(?, registration_form), "
                                    + "medical_certificate = COALESCE(?, medical_certificate), "
                                    + "certificate_date = COALESCE(?, certificate_date), fee_due = COALESCE(?, fee_due), "
                                    + "insurance_amount = COALESCE(?, insurance_amount), coach = (coach OR ?), updated_at = ?, "
                                    + "updated_by = ? WHERE id = ?" + activityFilter(storage, null),
                            activityArgs(storage, activity.id(), r.phone(), r.email(), r.address(), r.city(),
                                    sqlDate(r.birthDate()), r.registrationForm(), r.medicalCertificate(),
                                    sqlDate(r.certificateDate()), r.feeDue(), r.insurance(), r.coach(), now(), author(), id));
                    counts[1]++;
                }
                Integer existingPayments = jdbc.queryForObject("SELECT COUNT(*) FROM " + storage.payments()
                        + " WHERE participant_id = ?", Integer.class, id);
                if (paid && existingPayments != null && existingPayments == 0) {
                    insertPayment(storage, id, null, r.paid(), r.mode() == null ? "AUTRE" : r.mode(), "Import du fichier");
                    counts[2]++;
                }
            }
            return null;
        });
        return new ImportResult(counts[0], counts[1], counts[2], parsed.warnings(), overview(season, activity.id()));
    }

    /** Cotisation la plus fréquente parmi les montants payés du fichier (0 si aucun). */
    private static BigDecimal usualFee(List<ImportRow> rows) {
        Map<BigDecimal, Integer> counts = new HashMap<>();
        for (ImportRow r : rows) {
            if (r.paid() != null && r.paid().signum() > 0) {
                counts.merge(r.paid().setScale(2, RoundingMode.HALF_UP), 1, Integer::sum);
            }
        }
        return counts.entrySet().stream()
                .max(Map.Entry.<BigDecimal, Integer>comparingByValue().thenComparing(Map.Entry.comparingByKey(Comparator.reverseOrder())))
                .map(Map.Entry::getKey).orElse(BigDecimal.ZERO);
    }

    // ------------------------------------------------------------------------------------------------

    private long insertParticipant(Storage storage, long activityId, long season, ParticipantPayload p) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        Timestamp now = now();
        String author = author();
        jdbc.update(con -> {
            String activityColumn = storage.legacy() ? "" : "activity_id, ";
            String activityValue = storage.legacy() ? "" : "?, ";
            PreparedStatement statement = con.prepareStatement("INSERT INTO " + storage.participants() + " ("
                    + activityColumn + "season_id, last_name, first_name, phone, email, address, city, birth_date, "
                    + "registration_form, medical_certificate, certificate_date, fee_due, insurance_amount, coach, comment, "
                    + "created_at, updated_at, updated_by) VALUES (" + activityValue
                    + "?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[]{"id"});
            int index = 1;
            if (!storage.legacy()) {
                statement.setLong(index++, activityId);
            }
            statement.setLong(index++, season);
            statement.setString(index++, p.lastName());
            statement.setString(index++, p.firstName());
            statement.setString(index++, p.phone());
            statement.setString(index++, p.email());
            statement.setString(index++, p.address());
            statement.setString(index++, p.city());
            statement.setObject(index++, sqlDate(p.birthDate()), Types.DATE);
            statement.setBoolean(index++, Boolean.TRUE.equals(p.registrationForm()));
            statement.setBoolean(index++, Boolean.TRUE.equals(p.medicalCertificate()));
            statement.setObject(index++, sqlDate(p.certificateDate()), Types.DATE);
            statement.setBigDecimal(index++, p.feeDue() == null ? BigDecimal.ZERO : p.feeDue());
            statement.setBigDecimal(index++, p.insuranceAmount() == null ? BigDecimal.ZERO : p.insuranceAmount());
            statement.setBoolean(index++, Boolean.TRUE.equals(p.coach()));
            statement.setString(index++, p.comment());
            statement.setTimestamp(index++, now);
            statement.setTimestamp(index++, now);
            statement.setString(index, author);
            return statement;
        }, keys);
        return keys.getKeyList().getFirst().entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase("id"))
                .map(e -> ((Number) e.getValue()).longValue())
                .findFirst().orElseThrow();
    }

    private int insertPayment(Storage storage, long participantId, LocalDate paidOn, BigDecimal amount, String mode, String note) {
        return jdbc.update("INSERT INTO " + storage.payments() + " (participant_id, paid_on, amount, mode, note, created_at, created_by) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)", participantId, sqlDate(paidOn), amount, mode, note, now(), author());
    }

    private void insertSession(Storage storage, long activityId, long season, LocalDate date, String label,
                               boolean cancelled, String note) {
        String activityColumn = storage.legacy() ? "" : "activity_id, ";
        String activityValue = storage.legacy() ? "" : "?, ";
        String sql = "INSERT INTO " + storage.sessions() + " (" + activityColumn
                + "season_id, session_date, label, cancelled, note) VALUES (" + activityValue + "?, ?, ?, ?, ?)";
        if (storage.legacy()) {
            jdbc.update(sql, season, sqlDate(date), label, cancelled, note);
        } else {
            jdbc.update(sql, activityId, season, sqlDate(date), label, cancelled, note);
        }
    }

    private String participantName(Storage storage, long activityId, long participantId) {
        return jdbc.queryForObject("SELECT last_name || ' ' || first_name FROM " + storage.participants()
                        + " WHERE id = ?" + activityFilter(storage, null),
                String.class, activityArgs(storage, activityId, participantId));
    }

    private ParticipantPayload validate(ParticipantPayload p) {
        if (p == null) {
            throw new IllegalArgumentException("Participant manquant");
        }
        String lastName = text(p.lastName(), 100, "Nom");
        if (lastName == null) {
            throw new IllegalArgumentException("Le nom est obligatoire");
        }
        String email = text(p.email(), 320, "E-mail");
        if (email != null && !EMAIL.matcher(email).matches()) {
            throw new IllegalArgumentException("L'adresse e-mail « " + email + " » est incorrecte");
        }
        boolean certificate = Boolean.TRUE.equals(p.medicalCertificate());
        return new ParticipantPayload(p.seasonId(), lastName, orEmpty(text(p.firstName(), 100, "Prénom")),
                text(p.phone(), 40, "Téléphone"), email, text(p.address(), 200, "Adresse"), text(p.city(), 120, "Commune"),
                p.birthDate(), Boolean.TRUE.equals(p.registrationForm()), certificate,
                certificate ? p.certificateDate() : null, amount(p.feeDue(), "Cotisation"),
                amount(p.insuranceAmount(), "Assurance"), Boolean.TRUE.equals(p.coach()),
                text(p.comment(), 2000, "Commentaire"));
    }


    private static BigDecimal amount(BigDecimal value, String field) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal rounded = value.setScale(2, RoundingMode.HALF_UP);
        if (rounded.signum() < 0 || rounded.compareTo(MAX_AMOUNT) > 0) {
            throw new IllegalArgumentException(field + " : montant incorrect");
        }
        return rounded;
    }

    /** Texte nettoyé (null si vide) ; refusé au-delà de la longueur de la colonne. */
    private static String text(String value, int max, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String s = value.strip();
        if (s.length() > max) {
            throw new IllegalArgumentException(field + " trop long (" + max + " caractères au maximum)");
        }
        return s;
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    private long editableSeason(Long seasonId) {
        long season = seasons.resolve(seasonId).getId();
        seasons.requireEditable(season);
        return season;
    }

    private ActivityDto writableActivity(Long activityId) {
        ActivityDto activity = activities.resolve(activityId);
        if (!activity.active()) {
            throw new IllegalArgumentException("Cette activité est archivée");
        }
        return activity;
    }

    private static Storage storage(ActivityDto activity) {
        return activity.legacyStorage() ? LEGACY_STORAGE : ACTIVITY_STORAGE;
    }

    private static String activityFilter(Storage storage, String alias) {
        if (storage.legacy()) {
            return "";
        }
        return " AND " + (alias == null ? "" : alias + ".") + "activity_id = ? ";
    }

    private static Object[] activityArgs(Storage storage, long activityId, Object... args) {
        if (storage.legacy()) {
            return args;
        }
        Object[] scoped = Arrays.copyOf(args, args.length + 1);
        scoped[args.length] = activityId;
        return scoped;
    }

    private static String activityPrefix(ActivityDto activity) {
        return activity.legacyStorage() ? "Gym : " : "Gym (« " + activity.name() + " ») : ";
    }

    /** Saison (modifiable) de la ligne, dans le stockage de l'activité sélectionnée. */
    private long seasonOf(String table, long id, Storage storage, long activityId, String notFound) {
        List<Long> season = jdbc.queryForList("SELECT season_id FROM " + table + " WHERE id = ?"
                + activityFilter(storage, null), Long.class, activityArgs(storage, activityId, id));
        if (season.isEmpty()) {
            throw new IllegalArgumentException(notFound);
        }
        seasons.requireEditable(season.getFirst());
        return season.getFirst();
    }

    private String author() {
        return currentUser.current().displayName();
    }

    private static String fullName(String lastName, String firstName) {
        return (lastName + " " + orEmpty(firstName)).strip();
    }

    private static String fr(LocalDate d) {
        return String.format("%02d/%02d/%d", d.getDayOfMonth(), d.getMonthValue(), d.getYear());
    }

    private static Date sqlDate(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Europe/Paris"));
    }

    private static Timestamp now() {
        return Timestamp.valueOf(LocalDateTime.now(ZoneId.of("Europe/Paris")).withNano(0));
    }
}
