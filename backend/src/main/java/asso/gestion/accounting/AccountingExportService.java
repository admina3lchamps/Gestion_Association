package asso.gestion.accounting;

import asso.gestion.accounting.AccountingService.AccountDto;
import asso.gestion.accounting.AccountingService.BookDto;
import asso.gestion.accounting.AccountingService.CategoryTotals;
import asso.gestion.accounting.AccountingService.EntryDto;
import asso.gestion.accounting.AccountingService.EventTotals;
import asso.gestion.accounting.AccountingService.ExerciseDto;
import asso.gestion.accounting.AccountingService.Overview;
import asso.gestion.accounting.AccountingService.ScopeDto;
import asso.gestion.accounting.AccountingService.Totals;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Export Excel (.xlsx) d'un exercice, réservé au bureau : feuille « Bilan » (soldes par compte, résultat, par
 * rattachement, par nature, rappel des cotisations) et feuille « Journal » (une ligne par écriture, dans l'ordre des
 * dates). C'est le bilan financier que le trésorier présente à l'assemblée générale. Demandé par POST : un lien
 * ouvert par mégarde ne télécharge rien.
 */
@Service
public class AccountingExportService {

    public static final String CONTENT_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final Map<String, String> KINDS = Map.of("INCOME", "Recette", "EXPENSE", "Dépense", "TRANSFER", "Mouvement");
    private static final Map<String, String> PENDING = Map.of("ATTENTE", "En attente", "EN_COURS", "En cours");
    /** Rattachement à la Gym, comme à l'écran : il ne se confond pas avec un événement qui porterait le nom « Gym » */
    private static final String GYM_SECTION = AccountingService.GYM_SCOPE;

    private final AccountingService accounting;

    public AccountingExportService(AccountingService accounting) {
        this.accounting = accounting;
    }

    /** Classeur de l'exercice ; {@code name} : « comptabilite-2026-2027.xlsx ». */
    public record Export(String name, byte[] bytes) {}

    public Export export(Long bookId, Long exerciseId) {
        Overview overview = accounting.overview(bookId, exerciseId);
        ExerciseDto exercise = overview.exercise();
        if (exercise == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Aucun exercice");
        }
        // Comptabilité à part : nommée dans le classeur et dans le nom du fichier ; la principale ne l'est pas
        String book = overview.books().stream().filter(b -> b.id().equals(overview.bookId())).map(BookDto::name).findFirst().orElse(null);
        Map<Long, String> accounts = new HashMap<>();
        overview.accounts().forEach(a -> accounts.put(a.id(), a.name()));
        Map<Long, String> categories = new HashMap<>();
        overview.categories().forEach(c -> categories.put(c.id(), c.name()));
        Map<Long, String> events = new HashMap<>();
        overview.events().forEach(e -> events.put(e.id(), e.name()));
        Map<Long, String> scopes = new HashMap<>();
        overview.scopes().forEach(s -> scopes.put(s.id(), s.name()));
        Map<String, String> modes = new HashMap<>();
        overview.paymentModes().forEach(m -> modes.put(m.code(), m.name()));
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Font bold = workbook.createFont();
            bold.setBold(true);
            CellStyle header = workbook.createCellStyle();
            header.setFont(bold);
            header.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            CellStyle strong = workbook.createCellStyle();
            strong.setFont(bold);
            CellStyle money = workbook.createCellStyle();
            money.setDataFormat(workbook.createDataFormat().getFormat("#,##0.00"));

            // ----- Bilan
            Sheet summary = workbook.createSheet("Bilan");
            int[] widths = {44, 16, 16, 16, 16, 16};
            for (int c = 0; c < widths.length; c++) {
                summary.setColumnWidth(c, widths[c] * 256);
            }
            int r = 0;
            if (book != null) {
                pair(summary.createRow(r++), strong, "Comptabilité", book);
            }
            pair(summary.createRow(r++), strong, "Exercice", exercise.label());
            pair(summary.createRow(r++), strong, "Période", exercise.endDate() == null
                    ? "depuis le " + date(exercise.startDate()) + " (en cours)"
                    : "du " + date(exercise.startDate()) + " à l'assemblée générale du " + date(exercise.endDate()));
            pair(summary.createRow(r++), strong, "État", !exercise.closed() ? "En cours"
                    : "Clos le " + date(exercise.closedAt() == null ? null : exercise.closedAt().toLocalDate())
                            + (exercise.closedBy() == null ? "" : " par " + exercise.closedBy()));
            r++;
            head(summary.createRow(r++), header, "Compte", "Solde au début", "Recettes", "Dépenses", "Mouvements", "Solde de fin");
            BigDecimal[] sums = {BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
            for (AccountDto a : overview.accounts()) {
                BigDecimal[] values = {a.opening(), a.income(), a.expense(), a.transfers(), a.balance()};
                amounts(summary.createRow(r++), null, money, a.name(), values);
                for (int i = 0; i < sums.length; i++) {
                    sums[i] = sums[i].add(values[i]);
                }
            }
            amounts(summary.createRow(r++), strong, money, "Total des comptes", sums);
            r++;
            head(summary.createRow(r++), header, "Recettes et dépenses", "Recettes", "Dépenses", "Résultat");
            result(summary.createRow(r++), strong, money, "Résultat de l'exercice", overview.summary().total());
            result(summary.createRow(r++), null, money, "Fonctionnement général", overview.summary().general());
            // Seulement s'il reste des écritures rattachées à la « Section Gym » (la Gym peut avoir sa propre comptabilité)
            Totals gym = overview.summary().gym();
            if (gym.income().signum() != 0 || gym.expense().signum() != 0) {
                result(summary.createRow(r++), null, money, GYM_SECTION, gym);
            }
            // Rattachements ajoutés, dans leur ordre : ceux qui portent des écritures dans l'exercice
            for (ScopeDto s : overview.scopes()) {
                if (s.income().signum() != 0 || s.expense().signum() != 0) {
                    result(summary.createRow(r++), null, money, s.name(), new Totals(s.income(), s.expense()));
                }
            }
            for (EventTotals e : overview.summary().byEvent()) {
                result(summary.createRow(r++), null, money, events.getOrDefault(e.eventId(), "Événement"), new Totals(e.income(), e.expense()));
            }
            // Dépenses en attente ou en cours : listées dans le Journal, comptées nulle part
            List<EntryDto> pendings = overview.entries().stream().filter(e -> e.pending() != null).toList();
            if (!pendings.isEmpty()) {
                amounts(summary.createRow(r++), null, money, pendings.size() == 1 ? "Pour mémoire : 1 dépense en attente ou en cours, non comptée"
                        : "Pour mémoire : " + pendings.size() + " dépenses en attente ou en cours, non comptées",
                        pendings.stream().map(EntryDto::amount).reduce(BigDecimal.ZERO, BigDecimal::add));
            }
            // Soldes suivis : la part de chaque rattachement dans l'argent des comptes — jamais ajoutée à leur total
            List<ScopeDto> shares = new ArrayList<>();
            if (overview.gymScope() != null && overview.gymScope().tracked()) {
                shares.add(overview.gymScope());
            }
            overview.scopes().stream().filter(ScopeDto::tracked).forEach(shares::add);
            if (!shares.isEmpty()) {
                r++;
                head(summary.createRow(r++), header, "Soldes suivis (parts des comptes, non ajoutées au total)", "Solde au début", "Recettes",
                        "Dépenses", "Solde de fin");
                for (ScopeDto s : shares) {
                    amounts(summary.createRow(r++), null, money, s.name(), s.opening(), s.income(), s.expense(), s.balance());
                }
            }
            r++;
            head(summary.createRow(r++), header, "Par nature", "Recettes", "Dépenses");
            for (CategoryTotals c : overview.summary().byCategory()) {
                amounts(summary.createRow(r++), null, money, c.categoryId() == null ? "Sans nature" : categories.getOrDefault(c.categoryId(), "Nature"),
                        c.income(), c.expense());
            }
            // Rappels : seulement ceux qui sont à faire dans cette comptabilité (adhérents dans la principale, Gym dans celle
            // de la Gym) — un rappel absent n'est pas un rappel à zéro
            BigDecimal adherentFees = overview.reminders().adherentFees();
            BigDecimal gymPayments = overview.reminders().gymPayments();
            if (adherentFees != null || gymPayments != null) {
                r++;
                head(summary.createRow(r++), header, "Pour mémoire : cotisations notées payées pendant l'exercice", "Montant");
                if (adherentFees != null) {
                    amounts(summary.createRow(r++), null, money, "Adhérents (onglet Adhérents)", adherentFees);
                }
                if (gymPayments != null) {
                    amounts(summary.createRow(r), null, money, "Gym (onglet Gym)", gymPayments);
                }
            }

            // ----- Journal, dans l'ordre des dates
            Sheet journal = workbook.createSheet("Journal");
            // Une dépense en attente ou en cours a son montant dans la dernière colonne : la somme de « Dépense » reste celle du Bilan
            String[] columns = {"Date", "Type", "Libellé", "Tiers", "Nature", "Pour", "Mode", "Référence", "Compte", "Vers le compte",
                    "Recette", "Dépense", "Mouvement", "Pointé", "Justificatifs", "État", "Dépense non comptée"};
            int[] journalWidths = {12, 12, 40, 24, 24, 24, 14, 16, 22, 22, 12, 12, 12, 9, 13, 12, 20};
            Row top = journal.createRow(0);
            for (int c = 0; c < columns.length; c++) {
                Cell cell = top.createCell(c);
                cell.setCellValue(columns[c]);
                cell.setCellStyle(header);
                journal.setColumnWidth(c, journalWidths[c] * 256);
            }
            List<EntryDto> entries = overview.entries().reversed();
            int line = 1;
            for (EntryDto e : entries) {
                Row row = journal.createRow(line++);
                text(row, 0, date(e.date()));
                text(row, 1, KINDS.getOrDefault(e.kind(), e.kind()));
                text(row, 2, e.label());
                text(row, 3, e.party());
                text(row, 4, e.categoryId() == null ? "" : categories.getOrDefault(e.categoryId(), ""));
                text(row, 5, e.gym() ? GYM_SECTION : e.scopeId() != null ? scopes.getOrDefault(e.scopeId(), "")
                        : e.eventId() == null ? "" : events.getOrDefault(e.eventId(), ""));
                text(row, 6, e.paymentMode() == null ? "" : modes.getOrDefault(e.paymentMode(), e.paymentMode()));
                text(row, 7, e.reference());
                text(row, 8, accounts.getOrDefault(e.accountId(), ""));
                text(row, 9, e.toAccountId() == null ? "" : accounts.getOrDefault(e.toAccountId(), ""));
                amount(row, "INCOME".equals(e.kind()) ? 10 : !"EXPENSE".equals(e.kind()) ? 12 : e.pending() == null ? 11 : 16, e.amount(), money);
                text(row, 13, e.reconciled() ? "oui" : "");
                if (!e.attachments().isEmpty()) {
                    row.createCell(14).setCellValue(e.attachments().size());
                }
                if (e.pending() != null) {
                    text(row, 15, PENDING.getOrDefault(e.pending(), e.pending()));
                }
            }
            journal.createFreezePane(0, 1);
            journal.setAutoFilter(new CellRangeAddress(0, Math.max(0, line - 1), 0, columns.length - 1));

            workbook.write(out);
            return new Export("comptabilite-" + (book == null ? "" : slug(book, overview.bookId()) + "-")
                    + exercise.label().replaceAll("[^0-9A-Za-z]+", "-").replaceAll("^-|-$", "") + ".xlsx", out.toByteArray());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Nom d'une comptabilité à part dans un nom de fichier : lettres sans accent et chiffres, en minuscules, séparés par
     * des tirets ; s'il n'en reste rien, son numéro (le fichier ne prend pas le nom de celui de la principale).
     */
    private static String slug(String name, Long bookId) {
        String slug = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT)
                .replaceAll("[^0-9a-z]+", "-").replaceAll("^-|-$", "");
        return slug.isEmpty() ? String.valueOf(bookId) : slug;
    }

    private static void head(Row row, CellStyle style, String... titles) {
        for (int c = 0; c < titles.length; c++) {
            Cell cell = row.createCell(c);
            cell.setCellValue(titles[c]);
            cell.setCellStyle(style);
        }
    }

    private static void pair(Row row, CellStyle style, String title, String value) {
        row.createCell(0).setCellValue(title);
        row.getCell(0).setCellStyle(style);
        text(row, 1, value);
    }

    /** Ligne « intitulé, montants » ; {@code style} : mise en valeur de l'intitulé (total). */
    private static void amounts(Row row, CellStyle style, CellStyle money, String title, BigDecimal... values) {
        Cell first = text(row, 0, title);
        if (style != null) {
            first.setCellStyle(style);
        }
        for (int i = 0; i < values.length; i++) {
            amount(row, i + 1, values[i], money);
        }
    }

    /** Recettes, dépenses et leur différence. */
    private static void result(Row row, CellStyle style, CellStyle money, String title, Totals totals) {
        amounts(row, style, money, title, totals.income(), totals.expense(), totals.income().subtract(totals.expense()));
    }

    /** Texte d'une cellule ; une valeur commençant par =, +, - ou @ est précédée d'une apostrophe (jamais une formule). */
    private static Cell text(Row row, int column, String value) {
        Cell cell = row.createCell(column);
        String v = value == null ? "" : value;
        cell.setCellValue(!v.isEmpty() && "=+-@".indexOf(v.charAt(0)) >= 0 ? "'" + v : v);
        return cell;
    }

    private static void amount(Row row, int column, BigDecimal value, CellStyle money) {
        Cell cell = row.createCell(column);
        cell.setCellValue(value == null ? 0 : value.doubleValue());
        cell.setCellStyle(money);
    }

    private static String date(LocalDate date) {
        return date == null ? "" : date.format(DAY);
    }
}
