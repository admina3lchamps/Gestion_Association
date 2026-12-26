package asso.gestion.accounting;

import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.ConditionalFormattingRule;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.FontScheme;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.PatternFormatting;
import org.apache.poi.ss.usermodel.PrintSetup;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.SheetConditionalFormatting;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/**
 * Présentation commune aux classeurs de la comptabilité et du journal de connexion : en-têtes blancs sur bleu, montants en euros (négatifs en
 * rouge), dates, lignes de total, une ligne sur deux sur fond clair, mise en page d'impression.
 *
 * <p>Tout est explicite, pour s'afficher de même dans Excel et dans LibreOffice : une seule police, nommée (celle du
 * classeur ne renvoie plus à un thème qu'il ne porte pas — chaque tableur y mettait la sienne), des styles de cellule
 * et une mise en forme conditionnelle. Toutes les cellules de données sont calées en haut : un libellé qui passe sur
 * deux lignes ne désaligne pas sa ligne. Les styles sont créés une fois par classeur (un classeur n'en accepte qu'un
 * nombre limité).
 */
public final class WorkbookLook {

    /** « 1 234,56 € » dans un tableur réglé en français ; négatif en rouge */
    static final String MONEY_FORMAT = "#,##0.00\\ \"€\";[Red]\\-#,##0.00\\ \"€\"";
    private static final String DATE_FORMAT = "dd/mm/yyyy";
    /** Présente, ou remplacée par une police de mêmes mesures, sur tous les postes */
    private static final String FONT = "Arial";
    private static final short SIZE = 10;
    /** Couleurs (rouge, vert, bleu) : en-têtes, bandes, lignes de total, texte discret */
    private static final int[] HEADER_FILL = {0x1F, 0x4E, 0x78};
    private static final int[] BAND_FILL = {0xF2, 0xF6, 0xFA};
    private static final int[] TOTAL_FILL = {0xDD, 0xE6, 0xF0};
    private static final int[] MUTED = {0x5B, 0x63, 0x75};

    /** Titre d'une feuille, puis ce qui le précise (nom de l'association, date de l'export) */
    final CellStyle title;
    final CellStyle subtitle;
    final CellStyle note;
    /** En-tête de colonne : blanc, gras, sur bleu */
    public final CellStyle header;
    /** En-tête d'une colonne de montants : le même, aligné à droite comme eux */
    final CellStyle headerRight;
    /** En-tête d'une colonne courte (état, pointé, justificatifs) : centré, comme ses valeurs */
    final CellStyle headerCenter;
    final CellStyle strong;
    final CellStyle money;
    final CellStyle strongMoney;
    final CellStyle date;
    /** Texte d'un journal : sur plusieurs lignes plutôt que coupé */
    public final CellStyle wrapped;
    /** Valeur courte d'un journal (état, pointé, nombre de justificatifs) : centrée dans sa colonne */
    final CellStyle centered;
    /** Ligne de total : gras, sur fond, d'un bout à l'autre de la ligne */
    final CellStyle total;
    final CellStyle totalMoney;
    /** Ligne « dont … » : une part de ce qui précède */
    final CellStyle part;
    final CellStyle partMoney;

    public WorkbookLook(XSSFWorkbook workbook) {
        // Police et style des cellules sans style propre
        XSSFFont base = workbook.getFontAt(0);
        base.setFontName(FONT);
        base.setFontHeightInPoints(SIZE);
        base.setScheme(FontScheme.NONE);
        workbook.getCellStyleAt(0).setVerticalAlignment(VerticalAlignment.TOP);

        short moneyFormat = workbook.createDataFormat().getFormat(MONEY_FORMAT);
        XSSFFont bold = font(workbook, SIZE);
        bold.setBold(true);
        XSSFFont white = font(workbook, SIZE);
        white.setBold(true);
        white.setColor(IndexedColors.WHITE.getIndex());
        XSSFFont large = font(workbook, (short) 16);
        large.setBold(true);
        XSSFFont medium = font(workbook, (short) 12);
        medium.setBold(true);
        XSSFFont grey = font(workbook, SIZE);
        grey.setColor(color(MUTED));
        XSSFFont italic = font(workbook, SIZE);
        italic.setItalic(true);

        title = style(workbook, large);
        subtitle = style(workbook, medium);
        note = style(workbook, grey);

        header = headerStyle(workbook, white, HorizontalAlignment.LEFT);
        headerRight = headerStyle(workbook, white, HorizontalAlignment.RIGHT);
        headerCenter = headerStyle(workbook, white, HorizontalAlignment.CENTER);

        strong = style(workbook, bold);
        money = style(workbook, null);
        money.setDataFormat(moneyFormat);
        strongMoney = style(workbook, bold);
        strongMoney.setDataFormat(moneyFormat);
        date = style(workbook, null);
        date.setDataFormat(workbook.createDataFormat().getFormat(DATE_FORMAT));
        date.setAlignment(HorizontalAlignment.LEFT);
        wrapped = style(workbook, null);
        wrapped.setWrapText(true);
        centered = style(workbook, null);
        centered.setWrapText(true);
        centered.setAlignment(HorizontalAlignment.CENTER);

        total = totalStyle(workbook, bold);
        totalMoney = totalStyle(workbook, bold);
        totalMoney.setDataFormat(moneyFormat);
        part = style(workbook, italic);
        partMoney = style(workbook, italic);
        partMoney.setDataFormat(moneyFormat);
    }

    private static XSSFFont font(XSSFWorkbook workbook, short size) {
        XSSFFont font = workbook.createFont();
        font.setFontName(FONT);
        font.setFontHeightInPoints(size);
        return font;
    }

    /** Style d'une cellule de données, calée en haut ; {@code font} absente : la police du classeur. */
    private static XSSFCellStyle style(XSSFWorkbook workbook, XSSFFont font) {
        XSSFCellStyle style = workbook.createCellStyle();
        if (font != null) {
            style.setFont(font);
        }
        style.setVerticalAlignment(VerticalAlignment.TOP);
        return style;
    }

    private static CellStyle headerStyle(XSSFWorkbook workbook, XSSFFont font, HorizontalAlignment alignment) {
        XSSFCellStyle style = workbook.createCellStyle();
        style.setFont(font);
        style.setFillForegroundColor(color(HEADER_FILL));
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setAlignment(alignment);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        style.setWrapText(true);
        return style;
    }

    private static CellStyle totalStyle(XSSFWorkbook workbook, XSSFFont font) {
        XSSFCellStyle style = style(workbook, font);
        style.setFillForegroundColor(color(TOTAL_FILL));
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setBorderTop(BorderStyle.THIN);
        style.setTopBorderColor(IndexedColors.GREY_50_PERCENT.getIndex());
        return style;
    }

    /**
     * Une ligne de données sur deux sur fond clair, de la ligne {@code first} à la ligne {@code last} (la première
     * reste blanche, sous l'en-tête). Par mise en forme conditionnelle : les bandes restent régulières quand on trie,
     * et couvrent les cellules vides sans qu'il faille les créer.
     */
    public void band(Sheet sheet, int first, int last, int lastColumn) {
        if (last < first) {
            return;
        }
        SheetConditionalFormatting formatting = sheet.getSheetConditionalFormatting();
        ConditionalFormattingRule rule = formatting.createConditionalFormattingRule("MOD(ROW()-" + (first + 1) + ",2)=1");
        PatternFormatting fill = rule.createPatternFormatting();
        fill.setFillBackgroundColor(color(BAND_FILL));
        fill.setFillPattern(PatternFormatting.SOLID_FOREGROUND);
        formatting.addConditionalFormatting(new CellRangeAddress[]{new CellRangeAddress(first, last, 0, lastColumn)}, rule);
    }

    /**
     * Feuille prête à imprimer : A4 en paysage, toute la largeur sur une page, marges étroites ; en haut de chaque page,
     * de qui il s'agit et de quoi ; en pied de page, le nom du classeur et le numéro de page. Aucune cellule n'y sert.
     *
     * @param headerRow ligne d'en-têtes répétée en haut de chaque page ; −1 : aucune
     * @param owner     à gauche de l'en-tête de page : le nom de l'association
     * @param about     à droite : ce que le classeur contient
     */
    public void printable(Sheet sheet, int headerRow, String owner, String about) {
        PrintSetup setup = sheet.getPrintSetup();
        setup.setPaperSize(PrintSetup.A4_PAPERSIZE);
        setup.setLandscape(true);
        sheet.setAutobreaks(true);
        sheet.setFitToPage(true);
        setup.setFitWidth((short) 1);
        setup.setFitHeight((short) 0);
        sheet.setMargin(Sheet.LeftMargin, 0.4);
        sheet.setMargin(Sheet.RightMargin, 0.4);
        sheet.setMargin(Sheet.TopMargin, 0.7);
        sheet.setMargin(Sheet.BottomMargin, 0.7);
        sheet.getHeader().setLeft(plain(owner));
        sheet.getHeader().setRight(plain(about));
        sheet.getFooter().setCenter("&F — page &P / &N");
        if (headerRow >= 0) {
            sheet.setRepeatingRows(new CellRangeAddress(headerRow, headerRow, -1, -1));
        }
    }

    /** Texte d'un en-tête de page : « & » y annonce un code de mise en forme, il se double pour rester un « & ». */
    private static String plain(String text) {
        return text == null ? "" : text.replace("&", "&&");
    }

    /** Une couleur par usage : l'objet appartient au classeur qui le reçoit. */
    private static XSSFColor color(int[] rgb) {
        return new XSSFColor(new byte[]{(byte) rgb[0], (byte) rgb[1], (byte) rgb[2]}, null);
    }
}
