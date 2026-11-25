package asso.gestion.gym;

import asso.gestion.gym.GymImportParser.ImportRow;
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

    /** Tout l'onglet pour une saison (renvoyé aussi après chaque écriture). */
    public record Overview(Long seasonId, boolean editable, List<ParticipantDto> participants, List<SessionDto> sessions) {}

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

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final CurrentUserService currentUser;
    private final SeasonService seasons;

    public GymService(JdbcTemplate jdbc, ChangeLogService changeLog, CurrentUserService currentUser, SeasonService seasons) {
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.currentUser = currentUser;
        this.seasons = seasons;
    }

    // ===== Lecture =====

    public Overview overview(Long seasonId) {
        long season = seasons.resolve(seasonId).getId();
        Map<Long, List<PaymentDto>> payments = new HashMap<>();
        jdbc.query("SELECT p.id, p.participant_id, p.paid_on, p.amount, p.mode, p.note FROM gym_payments p "
                        + "JOIN gym_participants g ON g.id = p.participant_id WHERE g.season_id = ? "
                        + "ORDER BY p.paid_on NULLS FIRST, p.id",
                rs -> {
                    PaymentDto p = new PaymentDto(rs.getLong("id"), rs.getLong("participant_id"),
                            rs.getObject("paid_on", LocalDate.class), rs.getBigDecimal("amount"), rs.getString("mode"),
                            rs.getString("note"));
                    payments.computeIfAbsent(p.participantId(), k -> new ArrayList<>()).add(p);
                }, season);
        List<ParticipantDto> participants = jdbc.query("SELECT * FROM gym_participants WHERE season_id = ? "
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
                }, season);
        List<SessionDto> sessions = jdbc.query("SELECT id, season_id, session_date, label, cancelled, note FROM gym_sessions "
                        + "WHERE season_id = ? ORDER BY session_date, id",
                (rs, i) -> new SessionDto(rs.getLong("id"), rs.getLong("season_id"),
                        rs.getObject("session_date", LocalDate.class), rs.getString("label"), rs.getBoolean("cancelled"),
                        rs.getString("note")), season);
        return new Overview(season, seasons.isEditable(season), participants, sessions);
    }

    // ===== Participants =====

    public Overview createParticipant(ParticipantPayload payload) {
        ParticipantPayload p = validate(payload);
        long season = editableSeason(p.seasonId());
        changeLog.record("Gym : ajout de « " + fullName(p.lastName(), p.firstName()) + " »", () -> insertParticipant(season, p));
        return overview(season);
    }

    public Overview updateParticipant(long id, ParticipantPayload payload) {
        ParticipantPayload p = validate(payload);
        long season = seasonOf("gym_participants", id, "Participant introuvable");
        changeLog.record("Gym : modification de « " + fullName(p.lastName(), p.firstName()) + " »",
                () -> jdbc.update("UPDATE gym_participants SET last_name = ?, first_name = ?, phone = ?, email = ?, address = ?, "
                                + "city = ?, birth_date = ?, registration_form = ?, medical_certificate = ?, certificate_date = ?, "
                                + "fee_due = ?, insurance_amount = ?, coach = ?, comment = ?, updated_at = ?, updated_by = ? WHERE id = ?",
                        p.lastName(), p.firstName(), p.phone(), p.email(), p.address(), p.city(), sqlDate(p.birthDate()),
                        p.registrationForm(), p.medicalCertificate(), sqlDate(p.certificateDate()), p.feeDue(),
                        p.insuranceAmount(), p.coach(), p.comment(), now(), author(), id));
        return overview(season);
    }

    public Overview deleteParticipant(long id) {
        long season = seasonOf("gym_participants", id, "Participant introuvable");
        String name = jdbc.queryForObject("SELECT last_name || ' ' || first_name FROM gym_participants WHERE id = ?", String.class, id);
        changeLog.record("Gym : suppression de « " + name.strip() + " »",
                () -> jdbc.update("DELETE FROM gym_participants WHERE id = ?", id));
        return overview(season);
    }

    // ===== Paiements =====

    public Overview addPayment(long participantId, PaymentPayload payload) {
        long season = seasonOf("gym_participants", participantId, "Participant introuvable");
        if (payload == null) {
            throw new IllegalArgumentException("Paiement manquant");
        }
        BigDecimal amount = amount(payload.amount(), "Montant du paiement", false);
        if (amount.signum() == 0) {
            throw new IllegalArgumentException("Le montant du paiement est obligatoire");
        }
        String mode = payload.mode() == null ? "CHEQUE" : payload.mode().strip().toUpperCase(Locale.ROOT);
        if (!PAYMENT_MODES.contains(mode)) {
            throw new IllegalArgumentException("Mode de paiement inconnu : " + payload.mode());
        }
        LocalDate paidOn = payload.paidOn() == null ? today() : payload.paidOn();
        String note = text(payload.note(), 255, "Note du paiement");
        String name = jdbc.queryForObject("SELECT last_name || ' ' || first_name FROM gym_participants WHERE id = ?", String.class, participantId);
        changeLog.record("Gym : paiement de " + amount.toPlainString().replace('.', ',') + " € pour « " + name.strip() + " »",
                () -> insertPayment(participantId, paidOn, amount, mode, note));
        return overview(season);
    }

    public Overview deletePayment(long paymentId) {
        List<Long> participant = jdbc.queryForList("SELECT participant_id FROM gym_payments WHERE id = ?", Long.class, paymentId);
        if (participant.isEmpty()) {
            throw new IllegalArgumentException("Paiement introuvable");
        }
        long season = seasonOf("gym_participants", participant.getFirst(), "Participant introuvable");
        changeLog.record("Gym : suppression d'un paiement", () -> jdbc.update("DELETE FROM gym_payments WHERE id = ?", paymentId));
        return overview(season);
    }

    // ===== Séances =====

    public Overview createSession(SessionPayload payload) {
        if (payload == null || payload.sessionDate() == null) {
            throw new IllegalArgumentException("La date de la séance est obligatoire");
        }
        long season = editableSeason(payload.seasonId());
        String label = orEmpty(text(payload.label(), 160, "Libellé"));
        String note = text(payload.note(), 255, "Remarque");
        changeLog.record("Gym : ajout de la séance du " + fr(payload.sessionDate()),
                () -> jdbc.update("INSERT INTO gym_sessions (season_id, session_date, label, cancelled, note) VALUES (?, ?, ?, ?, ?)",
                        season, sqlDate(payload.sessionDate()), label, Boolean.TRUE.equals(payload.cancelled()), note));
        return overview(season);
    }

    public Overview createSessionSeries(SessionSeriesPayload payload) {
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
        Set<LocalDate> existing = new HashSet<>(jdbc.query("SELECT session_date FROM gym_sessions WHERE season_id = ?",
                (rs, i) -> rs.getObject(1, LocalDate.class), season));
        List<LocalDate> dates = new ArrayList<>();
        for (LocalDate d = payload.from(); !d.isAfter(payload.to()); d = d.plusWeeks(1)) {
            if (!existing.contains(d)) {
                dates.add(d);
            }
        }
        if (dates.isEmpty()) {
            throw new IllegalArgumentException("Toutes ces séances existent déjà");
        }
        changeLog.record("Gym : ajout de " + dates.size() + " séance(s) du " + fr(dates.getFirst()) + " au " + fr(dates.getLast()),
                () -> {
                    for (LocalDate d : dates) {
                        jdbc.update("INSERT INTO gym_sessions (season_id, session_date, label, cancelled) VALUES (?, ?, ?, FALSE)",
                                season, sqlDate(d), label);
                    }
                    return null;
                });
        return overview(season);
    }

    public Overview updateSession(long id, SessionPayload payload) {
        long season = seasonOf("gym_sessions", id, "Séance introuvable");
        if (payload == null || payload.sessionDate() == null) {
            throw new IllegalArgumentException("La date de la séance est obligatoire");
        }
        String label = orEmpty(text(payload.label(), 160, "Libellé"));
        String note = text(payload.note(), 255, "Remarque");
        boolean cancelled = Boolean.TRUE.equals(payload.cancelled());
        changeLog.record("Gym : séance du " + fr(payload.sessionDate()) + (cancelled ? " annulée" : " modifiée"),
                () -> jdbc.update("UPDATE gym_sessions SET session_date = ?, label = ?, cancelled = ?, note = ? WHERE id = ?",
                        sqlDate(payload.sessionDate()), label, cancelled, note, id));
        return overview(season);
    }

    public Overview deleteSession(long id) {
        long season = seasonOf("gym_sessions", id, "Séance introuvable");
        LocalDate date = jdbc.queryForObject("SELECT session_date FROM gym_sessions WHERE id = ?", LocalDate.class, id);
        changeLog.record("Gym : suppression de la séance du " + fr(date), () -> jdbc.update("DELETE FROM gym_sessions WHERE id = ?", id));
        return overview(season);
    }

    // ===== Import d'un fichier (liste des participants) =====

    /**
     * Chaque ligne est rapprochée d'un participant de la saison par nom et prénom (sans tenir compte des majuscules) :
     * trouvé, il est complété (une cellule vide ne remplace pas la valeur existante) ; sinon il est ajouté. Le « total
     * payé » du fichier devient un paiement uniquement si le participant n'en a encore aucun (un second import ne
     * double donc pas les paiements). L'import forme une seule modification dans l'Historique.
     */
    public ImportResult importRows(Long seasonId, GymImportParser.Parsed parsed) {
        List<ImportRow> rows = parsed.rows();
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Aucun participant trouvé dans le fichier (colonnes « Nom » et « Prénom » attendues)");
        }
        long season = editableSeason(seasonId);
        BigDecimal usualFee = usualFee(rows);
        int[] counts = new int[3];
        changeLog.record("Gym : import de " + rows.size() + " participant(s)", () -> {
            for (ImportRow r : rows) {
                List<Long> found = jdbc.queryForList("SELECT id FROM gym_participants WHERE season_id = ? AND LOWER(last_name) = ? "
                                + "AND LOWER(first_name) = ? ORDER BY id", Long.class, season,
                        r.lastName().toLowerCase(Locale.ROOT), r.firstName().toLowerCase(Locale.ROOT));
                boolean paid = r.paid() != null && r.paid().signum() > 0;
                long id;
                if (found.isEmpty()) {
                    BigDecimal fee = r.feeDue() != null ? r.feeDue() : r.coach() ? BigDecimal.ZERO : paid ? r.paid() : usualFee;
                    id = insertParticipant(season, new ParticipantPayload(season, r.lastName(), r.firstName(), r.phone(),
                            r.email(), r.address(), r.city(), r.birthDate(), Boolean.TRUE.equals(r.registrationForm()),
                            Boolean.TRUE.equals(r.medicalCertificate()), r.certificateDate(), fee,
                            r.insurance() == null ? BigDecimal.ZERO : r.insurance(), r.coach(), null));
                    counts[0]++;
                } else {
                    id = found.getFirst();
                    jdbc.update("UPDATE gym_participants SET phone = COALESCE(?, phone), email = COALESCE(?, email), "
                                    + "address = COALESCE(?, address), city = COALESCE(?, city), birth_date = COALESCE(?, birth_date), "
                                    + "registration_form = COALESCE(?, registration_form), "
                                    + "medical_certificate = COALESCE(?, medical_certificate), "
                                    + "certificate_date = COALESCE(?, certificate_date), fee_due = COALESCE(?, fee_due), "
                                    + "insurance_amount = COALESCE(?, insurance_amount), coach = (coach OR ?), updated_at = ?, "
                                    + "updated_by = ? WHERE id = ?",
                            r.phone(), r.email(), r.address(), r.city(), sqlDate(r.birthDate()), r.registrationForm(),
                            r.medicalCertificate(), sqlDate(r.certificateDate()), r.feeDue(), r.insurance(), r.coach(),
                            now(), author(), id);
                    counts[1]++;
                }
                Integer existingPayments = jdbc.queryForObject("SELECT COUNT(*) FROM gym_payments WHERE participant_id = ?", Integer.class, id);
                if (paid && existingPayments != null && existingPayments == 0) {
                    insertPayment(id, null, r.paid(), r.mode() == null ? "AUTRE" : r.mode(), "Import du fichier");
                    counts[2]++;
                }
            }
            return null;
        });
        return new ImportResult(counts[0], counts[1], counts[2], parsed.warnings(), overview(season));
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

    private long insertParticipant(long season, ParticipantPayload p) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        Timestamp now = now();
        String author = author();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO gym_participants (season_id, last_name, first_name, phone, "
                    + "email, address, city, birth_date, registration_form, medical_certificate, certificate_date, fee_due, "
                    + "insurance_amount, coach, comment, created_at, updated_at, updated_by) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[]{"id"});
            ps.setLong(1, season);
            ps.setString(2, p.lastName());
            ps.setString(3, p.firstName());
            ps.setString(4, p.phone());
            ps.setString(5, p.email());
            ps.setString(6, p.address());
            ps.setString(7, p.city());
            ps.setObject(8, sqlDate(p.birthDate()), Types.DATE);
            ps.setBoolean(9, Boolean.TRUE.equals(p.registrationForm()));
            ps.setBoolean(10, Boolean.TRUE.equals(p.medicalCertificate()));
            ps.setObject(11, sqlDate(p.certificateDate()), Types.DATE);
            ps.setBigDecimal(12, p.feeDue() == null ? BigDecimal.ZERO : p.feeDue());
            ps.setBigDecimal(13, p.insuranceAmount() == null ? BigDecimal.ZERO : p.insuranceAmount());
            ps.setBoolean(14, Boolean.TRUE.equals(p.coach()));
            ps.setString(15, p.comment());
            ps.setTimestamp(16, now);
            ps.setTimestamp(17, now);
            ps.setString(18, author);
            return ps;
        }, keys);
        return keys.getKeyList().getFirst().entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase("id"))
                .map(e -> ((Number) e.getValue()).longValue())
                .findFirst().orElseThrow();
    }

    private int insertPayment(long participantId, LocalDate paidOn, BigDecimal amount, String mode, String note) {
        return jdbc.update("INSERT INTO gym_payments (participant_id, paid_on, amount, mode, note, created_at, created_by) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)", participantId, sqlDate(paidOn), amount, mode, note, now(), author());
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
                certificate ? p.certificateDate() : null, amount(p.feeDue(), "Cotisation", false),
                amount(p.insuranceAmount(), "Assurance", false), Boolean.TRUE.equals(p.coach()),
                text(p.comment(), 2000, "Commentaire"));
    }


    private static BigDecimal amount(BigDecimal value, String field, boolean negativeAllowed) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal rounded = value.setScale(2, RoundingMode.HALF_UP);
        if ((!negativeAllowed && rounded.signum() < 0) || rounded.abs().compareTo(MAX_AMOUNT) > 0) {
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

    /** Saison (modifiable) de la ligne ; {@code table} est une constante du code. */
    private long seasonOf(String table, long id, String notFound) {
        List<Long> season = jdbc.queryForList("SELECT season_id FROM " + table + " WHERE id = ?", Long.class, id);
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
