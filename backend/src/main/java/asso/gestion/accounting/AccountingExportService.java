package asso.gestion.accounting;

import asso.gestion.accounting.AccountingService.AccountDto;
import asso.gestion.accounting.AccountingService.Book;
import asso.gestion.accounting.AccountingService.BookDto;
import asso.gestion.accounting.AccountingService.CategoryTotals;
import asso.gestion.accounting.AccountingService.EntryDto;
import asso.gestion.accounting.AccountingService.EventTotals;
import asso.gestion.accounting.AccountingService.ExerciseDto;
import asso.gestion.accounting.AccountingService.Overview;
import asso.gestion.accounting.AccountingService.ScopeDto;
import asso.gestion.accounting.AccountingService.Totals;
import asso.gestion.config.Organization;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellReference;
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
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Classeurs Excel (.xlsx) de la comptabilité, pour qui y a accès. Demandés par POST : un lien ouvert par mégarde ne
 * télécharge rien.
 * <ul>
 *   <li>{@link #export} — <b>un exercice</b> d'une comptabilité : feuille « Bilan » (soldes par compte, résultat, par
 *       rattachement, soldes suivis, par nature, rappel des cotisations) et feuille « Journal » (une ligne par écriture,
 *       dans l'ordre des dates). C'est le bilan financier que le trésorier présente à l'assemblée générale ;</li>
 *   <li>{@link #exportAll} — <b>toutes les comptabilités et tous leurs exercices</b> : une copie complète, qui se
 *       suffit à elle-même le jour où l'application ne répond pas — chaque écriture, le solde de chaque compte, ce qui
 *       est en attente.</li>
 * </ul>
 * Les chiffres sont ceux de {@link AccountingService#overview} — les mêmes qu'à l'écran : rien n'est recalculé ici.
 * Le Journal du classeur complet, lui, part de <b>toutes</b> les écritures enregistrées, pas de ce que montrent les
 * exercices : aucune n'y manque, pas même celle qu'aucun exercice ne couvre (« hors exercice » : un administrateur
 * peut en laisser en défaisant, par l'Historique, l'avancement du début du premier exercice).
 * Les deux classeurs partagent leur présentation ({@link WorkbookLook}). Tout texte saisi passe par {@link #text} :
 * jamais une formule.
 */
@Service
public class AccountingExportService {

    public static final String CONTENT_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("dd/MM/yyyy 'à' HH:mm");
    private static final Map<String, String> KINDS = Map.of("INCOME", "Recette", "EXPENSE", "Dépense", "TRANSFER", "Mouvement");
    private static final Map<String, String> PENDING = Map.of("ATTENTE", "En attente", "EN_COURS", "En cours");
    /** Rattachement à la Gym, comme à l'écran : il ne se confond pas avec un événement qui porterait le nom « Gym » */
    private static final String GYM_SECTION = AccountingService.GYM_SCOPE;
    private static final String NO_EXERCISE = "aucun exercice";
    private static final String COUNTED_ACCOUNTS = "Comptes comptés dans un autre (pour information, hors total)";
    /** Écriture qu'aucun exercice ne couvre : datée avant le début du premier, ou dans une comptabilité sans exercice */
    private static final String OUTSIDE = "hors exercice";
    private static final String ONGOING = "en cours";
    /** Dernière ligne d'une feuille : les totaux du Journal complet la couvrent, pour qui ajoute des lignes à la main */
    private static final int LAST_SHEET_ROW = 1_048_576;

    private final AccountingService accounting;
    private final Organization organization;

    public AccountingExportService(AccountingService accounting, Organization organization) {
        this.accounting = accounting;
        this.organization = organization;
    }

    /** Classeur ; {@code name} : « comptabilite-2026-2027.xlsx », « comptabilite-complete-2026-12-02.xlsx ». */
    public record Export(String name, byte[] bytes) {}

    /** Noms de ce que citent les écritures d'un écran : comptes, natures, événements, rattachements, modes de paiement. */
    private record Names(Map<Long, String> accounts, Map<Long, String> categories, Map<Long, String> events, Map<Long, String> scopes,
                         Map<String, String> modes) {

        static Names of(Overview overview) {
            Names names = new Names(new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>());
            overview.accounts().forEach(a -> names.accounts.put(a.id(), a.name()));
            overview.categories().forEach(c -> names.categories.put(c.id(), c.name()));
            overview.events().forEach(e -> names.events.put(e.id(), e.name()));
            overview.scopes().forEach(s -> names.scopes.put(s.id(), s.name()));
            overview.paymentModes().forEach(m -> names.modes.put(m.code(), m.name()));
            return names;
        }

        String account(Long id) {
            return id == null ? "" : accounts.getOrDefault(id, "");
        }

        String category(EntryDto e) {
            return e.categoryId() == null ? "" : categories.getOrDefault(e.categoryId(), "");
        }

        /** Rattachement d'une écriture : Section Gym, rattachement ajouté ou événement ; vide : fonctionnement général. */
        String scope(EntryDto e) {
            return e.gym() ? GYM_SECTION : e.scopeId() != null ? scopes.getOrDefault(e.scopeId(), "")
                    : e.eventId() == null ? "" : events.getOrDefault(e.eventId(), "");
        }

        String mode(EntryDto e) {
            return e.paymentMode() == null ? "" : modes.getOrDefault(e.paymentMode(), e.paymentMode());
        }
    }

    // ===== Classeur d'un exercice =====

    public Export export(Long bookId, Long exerciseId) {
        Overview overview = accounting.overview(bookId, exerciseId);
        ExerciseDto exercise = overview.exercise();
        if (exercise == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Aucun exercice");
        }
        // Comptabilité à part : nommée dans le classeur et dans le nom du fichier ; la principale ne l'est pas
        String book = overview.books().stream().filter(b -> b.id().equals(overview.bookId())).map(BookDto::name).findFirst().orElse(null);
        Names names = Names.of(overview);
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            WorkbookLook look = new WorkbookLook(workbook);

            // ----- Bilan
            Sheet summary = workbook.createSheet("Bilan");
            widths(summary, 44, 16, 16, 16, 16, 16);
            int r = 0;
            if (book != null) {
                pair(summary.createRow(r++), look, "Comptabilité", book);
            }
            pair(summary.createRow(r++), look, "Exercice", exercise.label());
            pair(summary.createRow(r++), look, "Période", exercise.endDate() == null
                    ? "depuis le " + date(exercise.startDate()) + " (en cours)"
                    : "du " + date(exercise.startDate()) + " à l'assemblée générale du " + date(exercise.endDate()));
            pair(summary.createRow(r++), look, "État", !exercise.closed() ? "En cours"
                    : "Clos le " + date(exercise.closedAt() == null ? null : exercise.closedAt().toLocalDate())
                            + (exercise.closedBy() == null ? "" : " par " + exercise.closedBy()));
            r++;
            head(summary.createRow(r++), look, 1, "Compte", "Solde au début", "Recettes", "Dépenses", "Mouvements", "Solde de fin");
            for (AccountDto a : overview.accounts()) {
                if (a.countedInId() == null) {
                    amounts(summary.createRow(r++), look, false, a.name(), a.opening(), a.income(), a.expense(), a.transfers(), a.balance());
                }
            }
            amounts(summary.createRow(r++), look, true, "Total des comptes", accountTotals(overview));
            // Comptes comptés dans un autre : leur propre vue, solde de départ compris — ce qui s'y passe est déjà dans les
            // chiffres du compte qui les reçoit, ils ne s'ajoutent donc pas au total
            List<AccountDto> counted = overview.accounts().stream().filter(a -> a.countedInId() != null).toList();
            if (!counted.isEmpty()) {
                r++;
                head(summary.createRow(r++), look, 1, COUNTED_ACCOUNTS, "Solde au début", "Recettes", "Dépenses", "Mouvements", "Solde de fin");
                for (AccountDto a : counted) {
                    amounts(summary.createRow(r++), look, false, a.name() + ", dans " + receiver(overview, a), a.opening(), a.income(), a.expense(),
                            a.transfers(), a.balance());
                }
            }
            r++;
            head(summary.createRow(r++), look, 1, "Recettes et dépenses", "Recettes", "Dépenses", "Résultat");
            result(summary.createRow(r++), look, true, "Résultat de l'exercice", overview.summary().total());
            for (Line line : scopeLines(overview, names)) {
                result(summary.createRow(r++), look, false, line.title(), line.totals());
            }
            // Dépenses en attente ou en cours : listées dans le Journal, comptées nulle part — rappelées sous leur propre
            // en-tête, hors du bloc ci-dessus : leur total ne s'additionne à aucune de ses colonnes
            List<EntryDto> pendings = overview.entries().stream().filter(e -> e.pending() != null).toList();
            if (!pendings.isEmpty()) {
                r++;
                head(summary.createRow(r++), look, 1, "Pour mémoire : dépenses non comptées", "Montant");
                amounts(summary.createRow(r++), look, false, pendings.size() == 1 ? "1 dépense en attente ou en cours"
                        : pendings.size() + " dépenses en attente ou en cours",
                        pendings.stream().map(EntryDto::amount).reduce(BigDecimal.ZERO, BigDecimal::add));
            }
            // Soldes suivis : la part de chaque rattachement dans l'argent des comptes — jamais ajoutée à leur total
            List<ScopeDto> shares = shares(overview);
            if (!shares.isEmpty()) {
                r++;
                head(summary.createRow(r++), look, 1, "Soldes suivis (parts des comptes, non ajoutées au total)", "Solde au début", "Recettes",
                        "Dépenses", "Solde de fin");
                for (ScopeDto s : shares) {
                    amounts(summary.createRow(r++), look, false, s.name(), s.opening(), s.income(), s.expense(), s.balance());
                }
            }
            r++;
            head(summary.createRow(r++), look, 1, "Par nature", "Recettes", "Dépenses");
            for (CategoryTotals c : overview.summary().byCategory()) {
                amounts(summary.createRow(r++), look, false, c.categoryId() == null ? "Sans nature" : names.categories().getOrDefault(c.categoryId(), "Nature"),
                        c.income(), c.expense());
            }
            // Rappels : seulement ceux qui sont à faire dans cette comptabilité (adhérents dans la principale, Gym dans celle
            // de la Gym) — un rappel absent n'est pas un rappel à zéro
            BigDecimal adherentFees = overview.reminders().adherentFees();
            BigDecimal gymPayments = overview.reminders().gymPayments();
            if (adherentFees != null || gymPayments != null) {
                r++;
                head(summary.createRow(r++), look, 1, "Pour mémoire : cotisations notées payées pendant l'exercice", "Montant");
                if (adherentFees != null) {
                    amounts(summary.createRow(r++), look, false, "Adhérents (onglet Adhérents)", adherentFees);
                }
                if (gymPayments != null) {
                    amounts(summary.createRow(r), look, false, "Gym (onglet Gym)", gymPayments);
                }
            }
            String about = "Comptabilité — " + (book == null ? "" : book + " — ") + "exercice " + exercise.label();
            look.printable(summary, -1, organization.name(), about);

            // ----- Journal, dans l'ordre des dates
            Sheet journal = workbook.createSheet("Journal");
            // Une dépense en attente ou en cours a son montant dans la dernière colonne : la somme de « Dépense » reste celle du Bilan
            String[] columns = {"Date", "Type", "Libellé", "Tiers", "Nature", "Pour", "Mode", "Référence", "Compte", "Vers le compte",
                    "Recette", "Dépense", "Mouvement", "Pointé", "Justificatifs", "État", "Dépense non comptée"};
            widths(journal, 11, 11, 34, 18, 18, 18, 13, 15, 18, 18, 13, 13, 13, 8, 13, 11, 13);
            Row top = journal.createRow(0);
            top.setHeightInPoints(30);
            for (int c = 0; c < columns.length; c++) {
                Cell cell = top.createCell(c);
                cell.setCellValue(columns[c]);
                cell.setCellStyle((c >= 10 && c <= 12) || c == 16 ? look.headerRight : c >= 13 && c <= 15 ? look.headerCenter : look.header);
            }
            int line = 1;
            for (EntryDto e : overview.entries().reversed()) {
                Row row = journal.createRow(line++);
                styled(row, 0, date(e.date()), look.wrapped);
                styled(row, 1, KINDS.getOrDefault(e.kind(), e.kind()), look.wrapped);
                styled(row, 2, e.label(), look.wrapped);
                styled(row, 3, e.party(), look.wrapped);
                styled(row, 4, names.category(e), look.wrapped);
                styled(row, 5, names.scope(e), look.wrapped);
                styled(row, 6, names.mode(e), look.wrapped);
                styled(row, 7, e.reference(), look.wrapped);
                styled(row, 8, names.account(e.accountId()), look.wrapped);
                styled(row, 9, names.account(e.toAccountId()), look.wrapped);
                amount(row, "INCOME".equals(e.kind()) ? 10 : !"EXPENSE".equals(e.kind()) ? 12 : e.pending() == null ? 11 : 16, e.amount(), look.money);
                styled(row, 13, e.reconciled() ? "oui" : "", look.centered);
                if (!e.attachments().isEmpty()) {
                    Cell count = row.createCell(14);
                    count.setCellValue(e.attachments().size());
                    count.setCellStyle(look.centered);
                }
                if (e.pending() != null) {
                    styled(row, 15, PENDING.getOrDefault(e.pending(), e.pending()), look.centered);
                }
            }
            journal.createFreezePane(0, 1);
            journal.setAutoFilter(new CellRangeAddress(0, Math.max(0, line - 1), 0, columns.length - 1));
            look.band(journal, 1, line - 1, columns.length - 1);
            look.printable(journal, 0, organization.name(), about);

            workbook.write(out);
            return new Export("comptabilite-" + (book == null ? "" : slug(book, overview.bookId()) + "-")
                    + exercise.label().replaceAll("[^0-9A-Za-z]+", "-").replaceAll("^-|-$", "") + ".xlsx", out.toByteArray());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ===== Classeur complet =====

    /**
     * Une période d'une comptabilité : un exercice, ce qui attend l'ouverture du suivant, ou — sans exercice — ses
     * comptes à leur solde de départ.
     *
     * @param state « Clos », « En cours », « À ouvrir » ; vide sans exercice
     * @param from  début de la période ; {@code to} : sa fin (absents : sans exercice ; {@code to} absent : en cours)
     */
    private record Period(String book, String exercise, String state, LocalDate from, LocalDate to, Overview screen, Names names) {}

    /**
     * Une comptabilité entière : ses périodes, de la plus ancienne à la plus récente, et <b>toutes</b> ses écritures,
     * de la plus ancienne à la plus récente — qu'une période les montre ou non.
     *
     * @param names noms de tout ce que ses écritures citent, événements de toutes les saisons compris
     */
    private record Ledger(String book, List<Period> periods, List<EntryDto> entries, Names names) {

        /** Période qui montre cette écriture ; sinon « hors exercice ». */
        String exerciseOf(EntryDto e) {
            return periods.stream().filter(p -> p.from() != null && !e.date().isBefore(p.from()) && (p.to() == null || e.date().isBefore(p.to())))
                    .map(Period::exercise).findFirst().orElse(OUTSIDE);
        }

        /** Dernière période : ses chèques en attente sont ceux d'aujourd'hui. */
        Period last() {
            return periods.get(periods.size() - 1);
        }
    }

    /** Nom du classeur complet fait ce jour-là : celui du téléchargement, et de l'export déposé chaque semaine. */
    static String fullName(LocalDate day) {
        return "comptabilite-complete-" + day + ".xlsx";
    }

    /** Toutes les comptabilités — la principale, puis les autres dans l'ordre de leur création — et tous leurs exercices. */
    public Export exportAll() {
        List<Ledger> ledgers = new ArrayList<>();
        List<Book> books = new ArrayList<>(List.of(Book.MAIN));
        books.addAll(accounting.books());
        Map<Long, String> events = accounting.eventNames();
        for (Book book : books) {
            List<Period> periods = periods(book);
            Names own = periods.get(0).names();
            ledgers.add(new Ledger(book.name(), periods, accounting.allEntries(book),
                    new Names(own.accounts(), own.categories(), events, own.scopes(), own.modes())));
        }
        List<Period> periods = ledgers.stream().flatMap(l -> l.periods().stream()).toList();
        String about = "Comptabilité — copie complète du " + AccountingService.today().format(DAY);
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Dress dress = new Dress(new WorkbookLook(workbook), organization.name(), about);
            summarySheet(workbook.createSheet("Synthèse"), dress, periods);
            journalSheet(workbook.createSheet("Journal"), dress, ledgers);
            accountsSheet(workbook.createSheet("Comptes"), dress, periods);
            scopesSheet(workbook.createSheet("Rattachements"), dress, periods);
            naturesSheet(workbook.createSheet("Natures"), dress, periods);
            waitingSheet(workbook.createSheet("En attente"), dress, ledgers);
            workbook.write(out);
            return new Export(fullName(AccountingService.today()), out.toByteArray());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Présentation du classeur complet, et ce que chaque page imprimée rappelle : de qui il s'agit, et de quoi. */
    private record Dress(WorkbookLook look, String owner, String about) {

        void printable(Sheet sheet, int headerRow) {
            look.printable(sheet, headerRow, owner, about);
        }
    }

    /**
     * Périodes d'une comptabilité, de la plus ancienne à la plus récente : ses exercices, puis ce qui attend l'ouverture
     * du suivant ; sans exercice, une seule, qui porte ses comptes. Comptes, natures et rattachements sont ceux de la
     * comptabilité : les mêmes dans chacune de ses périodes.
     */
    private List<Period> periods(Book book) {
        Overview current = accounting.overview(book.column(), null);
        List<Overview> screens = new ArrayList<>();
        if (current.exercise() != null) {
            for (ExerciseDto x : current.exercises().reversed()) {
                screens.add(x.id().equals(current.exercise().id()) ? current : accounting.overview(book.column(), x.id()));
            }
            Overview waiting = accounting.waiting(book.column());
            if (waiting != null) {
                screens.add(waiting);
            }
        }
        if (screens.isEmpty()) {
            return List.of(new Period(book.name(), NO_EXERCISE, "", null, null, current, Names.of(current)));
        }
        List<Period> periods = new ArrayList<>();
        for (Overview screen : screens) {
            ExerciseDto x = screen.exercise();
            boolean waiting = AccountingService.WAITING_PERIOD.equals(x.label()) && x.id() == 0;
            periods.add(new Period(book.name(), x.label(), waiting ? "À ouvrir" : x.closed() ? "Clos" : "En cours", x.startDate(), x.endDate(),
                    screen, Names.of(screen)));
        }
        return periods;
    }

    private void summarySheet(Sheet sheet, Dress dress, List<Period> periods) {
        WorkbookLook look = dress.look();
        widths(sheet, 24, 24, 12, 12, 12, 16, 16, 16, 19, 19);
        styled(sheet.createRow(0), 0, "Comptabilité — copie complète", look.title).getRow().setHeightInPoints(24);
        styled(sheet.createRow(1), 0, organization.name(), look.subtitle);
        styled(sheet.createRow(2), 0, "Exportée le " + AccountingService.now().toLocalDateTime().format(MOMENT), look.note);
        int r = 4;
        head(sheet.createRow(r++), look, 5, "Comptabilité", "Exercice", "Du", "Au", "État", "Recettes", "Dépenses", "Résultat",
                "Trésorerie au début", "Trésorerie à la fin");
        int first = r;
        for (Period p : periods) {
            Row row = sheet.createRow(r++);
            put(row, 0, p.book());
            put(row, 1, p.exercise());
            if (p.from() != null) {
                day(row, 2, p.from(), look);
                if (p.to() == null) {
                    put(row, 3, ONGOING);
                } else {
                    day(row, 3, p.to(), look);
                }
            }
            put(row, 4, p.state());
            Totals total = p.screen().summary().total();
            BigDecimal[] accounts = accountTotals(p.screen());
            amount(row, 5, total.income(), look.money);
            amount(row, 6, total.expense(), look.money);
            amount(row, 7, total.income().subtract(total.expense()), look.strongMoney);
            amount(row, 8, accounts[0], look.money);
            amount(row, 9, accounts[4], look.strongMoney);
        }
        look.band(sheet, first, r - 1, 9);
        r++;
        styled(sheet.createRow(r++), 0, "Dans ce classeur", look.strong);
        for (String line : List.of(
                "Synthèse — une ligne par comptabilité et par exercice ; « Trésorerie à la fin » : à ce jour, tant que l'exercice est en cours.",
                "Journal — toutes les écritures, une ligne chacune ; les filtres des en-têtes isolent une comptabilité, un exercice, un compte…",
                "Journal — les totaux placés au-dessus des en-têtes suivent les lignes que les filtres laissent affichées.",
                "Comptes — chaque compte au début et à la fin de chaque exercice, puis leur total.",
                "Comptes — « dont … » : solde suivi d'un rattachement, une part de l'argent des comptes, qui ne s'ajoute pas au total.",
                "Rattachements, Natures — recettes, dépenses et résultat de chaque exercice.",
                "En attente — chèques reçus à déposer, chèques émis non débités, dépenses en attente ou en cours, à ce jour.",
                "Une dépense en attente ou en cours n'est comptée dans aucun total : dans le Journal, son montant a sa propre colonne.",
                "« " + AccountingService.WAITING_PERIOD + " » — écritures datées après la clôture du dernier exercice : elles entreront dans le suivant.",
                "« " + OUTSIDE + " » — écritures datées avant le début du premier exercice : elles ne comptent que dans les soldes de début.",
                "Les justificatifs (photos, PDF) ne sont pas dans ce classeur ; le Journal dit combien chaque écriture en porte.")) {
            put(sheet.createRow(r++), 0, line);
        }
        sheet.createFreezePane(0, first);
        dress.printable(sheet, first - 1);
    }

    private void journalSheet(Sheet sheet, Dress dress, List<Ledger> ledgers) {
        WorkbookLook look = dress.look();
        String[] columns = {"Comptabilité", "Exercice", "Date", "Type", "Libellé", "Tiers", "Nature", "Rattachement", "Mode", "Référence",
                "Compte", "Vers le compte", "Recette", "Dépense", "Mouvement", "Dépense non comptée", "État", "Pointé", "Justificatifs"};
        widths(sheet, 14, 13, 11, 11, 32, 16, 16, 16, 13, 15, 18, 18, 13, 13, 13, 13, 11, 8, 13);
        styled(sheet.createRow(0), 0, "Journal — toutes les écritures", look.title).getRow().setHeightInPoints(24);
        Row totals = sheet.createRow(1);
        styled(totals, 0, "Totaux des lignes affichées", look.strong);
        Row top = sheet.createRow(2);
        top.setHeightInPoints(30);
        for (int c = 0; c < columns.length; c++) {
            styled(top, c, columns[c], c >= 12 && c <= 15 ? look.headerRight : c >= 16 ? look.headerCenter : look.header);
        }
        // Recette, dépense, mouvement, dépense non comptée (en attente ou en cours) : une colonne chacun, pour que la
        // somme d'une colonne ait un sens
        BigDecimal[] sums = {BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
        int first = 3;
        int r = first;
        for (Ledger ledger : ledgers) {
            for (EntryDto e : ledger.entries()) {
                Row row = sheet.createRow(r++);
                put(row, 0, ledger.book(), look.wrapped);
                put(row, 1, ledger.exerciseOf(e), look.wrapped);
                day(row, 2, e.date(), look);
                put(row, 3, KINDS.getOrDefault(e.kind(), e.kind()), look.wrapped);
                put(row, 4, e.label(), look.wrapped);
                put(row, 5, e.party(), look.wrapped);
                put(row, 6, ledger.names().category(e), look.wrapped);
                put(row, 7, ledger.names().scope(e), look.wrapped);
                put(row, 8, ledger.names().mode(e), look.wrapped);
                put(row, 9, e.reference(), look.wrapped);
                put(row, 10, ledger.names().account(e.accountId()), look.wrapped);
                put(row, 11, ledger.names().account(e.toAccountId()), look.wrapped);
                int column = "INCOME".equals(e.kind()) ? 0 : !"EXPENSE".equals(e.kind()) ? 2 : e.pending() == null ? 1 : 3;
                amount(row, 12 + column, e.amount(), look.money);
                sums[column] = sums[column].add(e.amount());
                put(row, 16, e.pending() == null ? "" : PENDING.getOrDefault(e.pending(), e.pending()), look.centered);
                put(row, 17, e.reconciled() ? "oui" : "", look.centered);
                if (!e.attachments().isEmpty()) {
                    Cell count = row.createCell(18);
                    count.setCellValue(e.attachments().size());
                    count.setCellStyle(look.centered);
                }
            }
        }
        // Totaux au-dessus des en-têtes : ils suivent les filtres (SOUS.TOTAL) et couvrent les lignes qu'on ajouterait
        // en bas. Leur valeur est écrite avec la formule : elle s'affiche même dans un tableur qui ne recalcule pas.
        for (int i = 0; i < sums.length; i++) {
            String letter = CellReference.convertNumToColString(12 + i);
            Cell cell = totals.createCell(12 + i);
            cell.setCellFormula("SUBTOTAL(109," + letter + (first + 1) + ":" + letter + LAST_SHEET_ROW + ")");
            cell.setCellValue(sums[i].doubleValue());
            cell.setCellStyle(look.strongMoney);
        }
        sheet.createFreezePane(0, first);
        sheet.setAutoFilter(new CellRangeAddress(first - 1, Math.max(first - 1, r - 1), 0, columns.length - 1));
        look.band(sheet, first, r - 1, columns.length - 1);
        dress.printable(sheet, first - 1);
    }

    private void accountsSheet(Sheet sheet, Dress dress, List<Period> periods) {
        WorkbookLook look = dress.look();
        widths(sheet, 22, 24, 30, 20, 16, 16, 16, 16, 16);
        head(sheet.createRow(0), look, 4, "Comptabilité", "Exercice", "Compte", "Type", "Début", "Recettes", "Dépenses", "Mouvements", "Fin");
        int r = 1;
        for (Period p : periods) {
            for (AccountDto a : p.screen().accounts()) {
                if (a.countedInId() != null) {
                    continue;
                }
                Row row = sheet.createRow(r++);
                put(row, 0, p.book());
                put(row, 1, p.exercise());
                put(row, 2, a.name());
                put(row, 3, AccountingService.ACCOUNT_KIND_NAMES.getOrDefault(a.kind(), a.kind()));
                amounts(row, 4, look.money, a.opening(), a.income(), a.expense(), a.transfers(), a.balance());
            }
            // Total de la période : d'un bout à l'autre de la ligne, il sépare aussi les exercices
            Row total = sheet.createRow(r++);
            styled(total, 0, p.book(), look.total);
            styled(total, 1, p.exercise(), look.total);
            styled(total, 2, "Total", look.total);
            styled(total, 3, "", look.total);
            amounts(total, 4, look.totalMoney, accountTotals(p.screen()));
            // Comptes comptés dans un autre : après le total, où ils n'entrent pas — ce qui s'y passe est déjà dans les
            // chiffres du compte qui les reçoit
            for (AccountDto a : p.screen().accounts()) {
                if (a.countedInId() != null) {
                    Row row = sheet.createRow(r++);
                    put(row, 0, p.book());
                    put(row, 1, p.exercise());
                    styled(row, 2, a.name(), look.part);
                    styled(row, 3, "Compté dans " + receiver(p.screen(), a) + " (hors total)", look.part);
                    amounts(row, 4, look.partMoney, a.opening(), a.income(), a.expense(), a.transfers(), a.balance());
                }
            }
            // Soldes suivis : une part de ce total, jamais ajoutée — sans mouvements (un mouvement n'a pas de rattachement)
            for (ScopeDto s : shares(p.screen())) {
                Row row = sheet.createRow(r++);
                put(row, 0, p.book());
                put(row, 1, p.exercise());
                styled(row, 2, "dont " + s.name(), look.part);
                styled(row, 3, "Solde suivi", look.part);
                amounts(row, 4, look.partMoney, s.opening(), s.income(), s.expense());
                amount(row, 8, s.balance(), look.partMoney);
            }
        }
        list(sheet, dress, r - 1, 8, false);
    }

    private void scopesSheet(Sheet sheet, Dress dress, List<Period> periods) {
        WorkbookLook look = dress.look();
        widths(sheet, 22, 24, 40, 16, 16, 16);
        head(sheet.createRow(0), look, 3, "Comptabilité", "Exercice", "Rattachement", "Recettes", "Dépenses", "Résultat");
        int r = 1;
        for (Period p : periods) {
            for (Line line : scopeLines(p.screen(), p.names())) {
                r = totalsRow(sheet, look, r, p, line.title(), line.totals());
            }
        }
        list(sheet, dress, r - 1, 5, true);
    }

    private void naturesSheet(Sheet sheet, Dress dress, List<Period> periods) {
        WorkbookLook look = dress.look();
        widths(sheet, 22, 24, 40, 16, 16, 16);
        head(sheet.createRow(0), look, 3, "Comptabilité", "Exercice", "Nature", "Recettes", "Dépenses", "Résultat");
        int r = 1;
        for (Period p : periods) {
            for (CategoryTotals c : p.screen().summary().byCategory()) {
                r = totalsRow(sheet, look, r, p, c.categoryId() == null ? "Sans nature" : p.names().categories().getOrDefault(c.categoryId(), "Nature"),
                        new Totals(c.income(), c.expense()));
            }
        }
        list(sheet, dress, r - 1, 5, true);
    }

    /**
     * Ce qui reste à faire, à ce jour, comptabilité par comptabilité : chèques reçus à déposer et chèques émis non
     * débités (ceux de sa dernière période, qui les porte tous), puis dépenses pas encore définitives (lues parmi toutes
     * ses écritures).
     */
    private void waitingSheet(Sheet sheet, Dress dress, List<Ledger> ledgers) {
        WorkbookLook look = dress.look();
        widths(sheet, 22, 26, 12, 40, 24, 16, 24, 16);
        head(sheet.createRow(0), look, 7, "Comptabilité", "Quoi", "Date", "Libellé", "Tiers", "Référence", "Compte", "Montant");
        Comparator<EntryDto> oldestFirst = Comparator.comparing(EntryDto::date).thenComparing(EntryDto::id);
        int r = 1;
        for (Ledger ledger : ledgers) {
            Overview today = ledger.last().screen();
            for (EntryDto e : today.chequesToDeposit().stream().sorted(oldestFirst).toList()) {
                r = waitingRow(sheet, look, r, ledger, "Chèque reçu à déposer", e);
            }
            for (EntryDto e : today.chequesIssued().stream().sorted(oldestFirst).toList()) {
                r = waitingRow(sheet, look, r, ledger, "Chèque émis non débité", e);
            }
            for (EntryDto e : ledger.entries().stream().filter(x -> x.pending() != null).toList()) {
                r = waitingRow(sheet, look, r, ledger, "Dépense " + PENDING.getOrDefault(e.pending(), e.pending()).toLowerCase(Locale.ROOT), e);
            }
        }
        if (r == 1) {
            put(sheet.createRow(r++), 0, "Rien n'est en attente.");
        }
        list(sheet, dress, r - 1, 7, true);
    }

    private static int waitingRow(Sheet sheet, WorkbookLook look, int r, Ledger ledger, String what, EntryDto e) {
        Row row = sheet.createRow(r);
        put(row, 0, ledger.book());
        put(row, 1, what);
        day(row, 2, e.date(), look);
        put(row, 3, e.label(), look.wrapped);
        put(row, 4, e.party(), look.wrapped);
        put(row, 5, e.reference());
        put(row, 6, ledger.names().account(e.accountId()));
        amount(row, 7, e.amount(), look.money);
        return r + 1;
    }

    /** Ligne « comptabilité, exercice, intitulé, recettes, dépenses, résultat ». */
    private static int totalsRow(Sheet sheet, WorkbookLook look, int r, Period p, String title, Totals totals) {
        Row row = sheet.createRow(r);
        put(row, 0, p.book());
        put(row, 1, p.exercise());
        put(row, 2, title);
        amounts(row, 3, look.money, totals.income(), totals.expense());
        amount(row, 5, totals.income().subtract(totals.expense()), look.strongMoney);
        return r + 1;
    }

    /** Feuille en liste, en-têtes sur sa première ligne : ils restent affichés, filtrent, et se répètent à l'impression. */
    private static void list(Sheet sheet, Dress dress, int lastRow, int lastColumn, boolean bands) {
        sheet.createFreezePane(0, 1);
        sheet.setAutoFilter(new CellRangeAddress(0, Math.max(0, lastRow), 0, lastColumn));
        if (bands) {
            dress.look().band(sheet, 1, lastRow, lastColumn);
        }
        dress.printable(sheet, 0);
    }

    // ===== Ce que les deux classeurs lisent de la même façon =====

    /** Recettes et dépenses d'un rattachement, sous son nom. */
    private record Line(String title, Totals totals) {}

    /**
     * Rattachements d'un écran, dans l'ordre de l'écran : fonctionnement général, Section Gym, rattachements ajoutés,
     * événements — ceux qui portent des écritures dans la période (le fonctionnement général, toujours).
     */
    private static List<Line> scopeLines(Overview overview, Names names) {
        List<Line> lines = new ArrayList<>();
        lines.add(new Line(AccountingService.GENERAL_SCOPE, overview.summary().general()));
        // Seulement s'il reste des écritures rattachées à la « Section Gym » (la Gym peut avoir sa propre comptabilité)
        Totals gym = overview.summary().gym();
        if (gym.income().signum() != 0 || gym.expense().signum() != 0) {
            lines.add(new Line(GYM_SECTION, gym));
        }
        for (ScopeDto s : overview.scopes()) {
            if (s.income().signum() != 0 || s.expense().signum() != 0) {
                lines.add(new Line(s.name(), new Totals(s.income(), s.expense())));
            }
        }
        for (EventTotals e : overview.summary().byEvent()) {
            lines.add(new Line(names.events().getOrDefault(e.eventId(), "Événement"), new Totals(e.income(), e.expense())));
        }
        return lines;
    }

    /**
     * Soldes suivis d'un écran, comme il les montre : la « Section Gym » là où elle existe encore (section présente, ou
     * écritures de la section dans la période), puis les rattachements ajoutés.
     */
    private static List<ScopeDto> shares(Overview overview) {
        List<ScopeDto> shares = new ArrayList<>();
        ScopeDto gym = overview.gymScope();
        if (gym != null && gym.tracked() && (overview.gymSection() || overview.entries().stream().anyMatch(EntryDto::gym))) {
            shares.add(gym);
        }
        overview.scopes().stream().filter(ScopeDto::tracked).forEach(shares::add);
        return shares;
    }

    /** Nom du compte qui reçoit ce compte « compté dans » un autre. */
    private static String receiver(Overview overview, AccountDto account) {
        return overview.accounts().stream().filter(a -> a.id().equals(account.countedInId())).map(AccountDto::name).findFirst().orElse("");
    }

    /**
     * Total des comptes d'un écran : début, recettes, dépenses, mouvements, fin. Un compte « compté dans » un autre n'y
     * entre pas : ce qui s'y passe est déjà dans les chiffres du compte qui le reçoit, et son solde de départ n'est
     * l'argent d'aucun compte.
     */
    private static BigDecimal[] accountTotals(Overview overview) {
        BigDecimal[] sums = {BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
        for (AccountDto a : overview.accounts()) {
            if (a.countedInId() != null) {
                continue;
            }
            BigDecimal[] values = {a.opening(), a.income(), a.expense(), a.transfers(), a.balance()};
            for (int i = 0; i < sums.length; i++) {
                sums[i] = sums[i].add(values[i]);
            }
        }
        return sums;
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

    // ===== Cellules =====

    private static void widths(Sheet sheet, int... characters) {
        for (int c = 0; c < characters.length; c++) {
            sheet.setColumnWidth(c, characters[c] * 256);
        }
    }

    /** Ligne d'en-têtes ; à partir de la colonne {@code amountsFrom}, ce sont des montants : en-têtes alignés à droite comme eux. */
    private static void head(Row row, WorkbookLook look, int amountsFrom, String... titles) {
        for (int c = 0; c < titles.length; c++) {
            styled(row, c, titles[c], c >= amountsFrom ? look.headerRight : look.header);
        }
    }

    private static void pair(Row row, WorkbookLook look, String title, String value) {
        styled(row, 0, title, look.strong);
        text(row, 1, value);
    }

    /** Ligne « intitulé, montants » du Bilan ; {@code strong} : un total, en gras d'un bout à l'autre. */
    private static void amounts(Row row, WorkbookLook look, boolean strong, String title, BigDecimal... values) {
        Cell first = text(row, 0, title);
        if (strong) {
            first.setCellStyle(look.strong);
        }
        amounts(row, 1, strong ? look.strongMoney : look.money, values);
    }

    /** Recettes, dépenses et leur différence. */
    private static void result(Row row, WorkbookLook look, boolean strong, String title, Totals totals) {
        amounts(row, look, strong, title, totals.income(), totals.expense(), totals.income().subtract(totals.expense()));
    }

    /** Montants à la suite, à partir d'une colonne. */
    private static void amounts(Row row, int from, CellStyle style, BigDecimal... values) {
        for (int i = 0; i < values.length; i++) {
            amount(row, from + i, values[i], style);
        }
    }

    /** Texte d'une cellule ; une valeur commençant par =, +, - ou @ est précédée d'une apostrophe (jamais une formule). */
    private static Cell text(Row row, int column, String value) {
        Cell cell = row.createCell(column);
        String v = value == null ? "" : value;
        cell.setCellValue(!v.isEmpty() && "=+-@".indexOf(v.charAt(0)) >= 0 ? "'" + v : v);
        return cell;
    }

    /** Texte, s'il y en a un : une valeur absente ne crée pas de cellule. */
    private static void put(Row row, int column, String value) {
        if (value != null && !value.isEmpty()) {
            text(row, column, value);
        }
    }

    private static void put(Row row, int column, String value, CellStyle style) {
        if (value != null && !value.isEmpty()) {
            styled(row, column, value, style);
        }
    }

    private static Cell styled(Row row, int column, String value, CellStyle style) {
        Cell cell = text(row, column, value);
        cell.setCellStyle(style);
        return cell;
    }

    private static void amount(Row row, int column, BigDecimal value, CellStyle money) {
        Cell cell = row.createCell(column);
        cell.setCellValue(value == null ? 0 : value.doubleValue());
        cell.setCellStyle(money);
    }

    /** Vraie date : elle se trie et se filtre. */
    private static void day(Row row, int column, LocalDate value, WorkbookLook look) {
        Cell cell = row.createCell(column);
        cell.setCellValue(value);
        cell.setCellStyle(look.date);
    }

    private static String date(LocalDate date) {
        return date == null ? "" : date.format(DAY);
    }
}
