package asso.gestion.gym;

import asso.gestion.gym.GymService.Overview;
import asso.gestion.gym.GymService.ParticipantDto;
import asso.gestion.gym.GymService.PaymentDto;
import asso.gestion.gym.GymService.SessionDto;
import asso.gestion.service.SeasonService;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Export Excel (.xlsx) de l'onglet « Gym » d'une saison, réservé au bureau : feuilles Participants, Paiements et
 * Séances. La feuille « Participants » reprend les colonnes reconnues par l'import ({@link GymImportParser}) : le
 * fichier exporté peut être corrigé dans Excel puis réimporté.
 */
@Service
public class GymExportService {

    public static final String CONTENT_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final Map<String, String> MODES = Map.of("CHEQUE", "Chèque", "VIREMENT", "Virement",
            "CHEQUE_VACANCES", "Chèques-vacances", "ESPECES", "Espèces", "AUTRE", "Autre");

    private final GymService gym;
    private final SeasonService seasons;
    private final GymActivityService activities;

    public GymExportService(GymService gym, SeasonService seasons, GymActivityService activities) {
        this.gym = gym;
        this.seasons = seasons;
        this.activities = activities;
    }

    /** « gym-2026-2027.xlsx » */
    public String fileName(Long seasonId, Long activityId) {
        GymActivityService.ActivityDto activity = activities.resolve(activityId);
        String prefix = "gym";
        if (!activity.legacyStorage()) {
            String slug = activity.name().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-")
                    .replaceAll("^-|-$", "");
            prefix += "-" + (slug.isEmpty() ? "activite-" + activity.id() : slug);
        }
        return prefix + "-" + seasons.resolve(seasonId).getLabel().replaceAll("[^0-9A-Za-z]+", "-") + ".xlsx";
    }

    public byte[] workbook(Long seasonId, Long activityId) {
        Overview overview = gym.overview(seasonId, activityId);
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Font bold = workbook.createFont();
            bold.setBold(true);
            CellStyle header = workbook.createCellStyle();
            header.setFont(bold);
            header.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            header.setFillPattern(FillPatternType.SOLID_FOREGROUND);

            // ----- Participants (colonnes de l'import)
            Sheet participants = sheet(workbook, header, "Participants", new String[]{"Nom", "Prénom", "Téléphone", "E-mail",
                            "Adresse", "Commune", "Date de naissance", "Bulletin d'adhésion", "Certificat médical", "Date du certificat",
                            "Cotisation", "Total payé", "Reste à payer", "Assurance UFOLEP", "Mode de paiement", "Commentaire"},
                    new int[]{20, 18, 16, 30, 26, 20, 16, 16, 16, 16, 12, 12, 14, 16, 22, 40});
            int r = 1;
            for (ParticipantDto p : overview.participants()) {
                Row row = participants.createRow(r++);
                text(row, 0, p.lastName());
                text(row, 1, p.firstName());
                text(row, 2, p.phone());
                text(row, 3, p.email());
                text(row, 4, p.address());
                text(row, 5, p.city());
                text(row, 6, date(p.birthDate()));
                text(row, 7, p.registrationForm() ? "oui" : "non");
                text(row, 8, p.medicalCertificate() ? "oui" : "non");
                text(row, 9, date(p.certificateDate()));
                amount(row, 10, p.feeDue());
                amount(row, 11, p.totalPaid());
                amount(row, 12, p.coach() ? BigDecimal.ZERO : p.feeDue().subtract(p.totalPaid()).max(BigDecimal.ZERO));
                amount(row, 13, p.insuranceAmount());
                text(row, 14, p.coach() ? "Animateur" : p.payments().stream().map(pay -> MODES.getOrDefault(pay.mode(), pay.mode()))
                        .distinct().collect(Collectors.joining(", ")));
                text(row, 15, p.comment());
            }
            finish(participants, r, 16);

            // ----- Paiements
            Sheet payments = sheet(workbook, header, "Paiements", new String[]{"Nom", "Prénom", "Payé le", "Montant", "Mode", "Remarque"},
                    new int[]{20, 18, 14, 12, 20, 36});
            r = 1;
            for (ParticipantDto p : overview.participants()) {
                for (PaymentDto pay : p.payments()) {
                    Row row = payments.createRow(r++);
                    text(row, 0, p.lastName());
                    text(row, 1, p.firstName());
                    text(row, 2, date(pay.paidOn()));
                    amount(row, 3, pay.amount());
                    text(row, 4, MODES.getOrDefault(pay.mode(), pay.mode()));
                    text(row, 5, pay.note());
                }
            }
            finish(payments, r, 6);

            // ----- Séances
            Sheet sessions = sheet(workbook, header, "Séances", new String[]{"Date", "Précision", "Annulée", "Remarque"},
                    new int[]{14, 34, 10, 40});
            r = 1;
            for (SessionDto s : overview.sessions()) {
                Row row = sessions.createRow(r++);
                text(row, 0, date(s.sessionDate()));
                text(row, 1, s.label());
                text(row, 2, s.cancelled() ? "oui" : "");
                text(row, 3, s.note());
            }
            finish(sessions, r, 4);

            workbook.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Sheet sheet(XSSFWorkbook workbook, CellStyle header, String name, String[] headers, int[] widths) {
        Sheet sheet = workbook.createSheet(name);
        Row head = sheet.createRow(0);
        for (int c = 0; c < headers.length; c++) {
            Cell cell = head.createCell(c);
            cell.setCellValue(headers[c]);
            cell.setCellStyle(header);
            sheet.setColumnWidth(c, widths[c] * 256);
        }
        return sheet;
    }

    /** En-tête figé et filtres sur les colonnes. */
    private static void finish(Sheet sheet, int rows, int columns) {
        sheet.createFreezePane(0, 1);
        sheet.setAutoFilter(new CellRangeAddress(0, Math.max(0, rows - 1), 0, columns - 1));
    }

    /** Texte d'une cellule ; une valeur commençant par =, +, - ou @ est précédée d'une apostrophe (pas de formule). */
    private static Cell text(Row row, int column, String value) {
        Cell cell = row.createCell(column);
        String v = value == null ? "" : value;
        cell.setCellValue(!v.isEmpty() && "=+-@".indexOf(v.charAt(0)) >= 0 ? "'" + v : v);
        return cell;
    }

    private static Cell amount(Row row, int column, BigDecimal value) {
        Cell cell = row.createCell(column);
        cell.setCellValue(value == null ? 0 : value.doubleValue());
        return cell;
    }

    private static String date(LocalDate date) {
        return date == null ? "" : date.format(DAY);
    }
}
