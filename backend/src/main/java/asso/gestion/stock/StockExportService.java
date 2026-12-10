package asso.gestion.stock;

import asso.gestion.sharepoint.SharePointService;
import asso.gestion.stock.StockService.Inventory;
import asso.gestion.stock.StockService.StockItemDto;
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
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Export du stock au format Excel (.xlsx), réservé au bureau : téléchargé sur l'appareil, ou déposé dans le dossier
 * SharePoint « Stocks » (créé au besoin) au nom de la personne connectée. Le stock de la fête se télécharge sous la même
 * présentation ({@link #workbook(Inventory)}), sans dépôt SharePoint.
 */
@Service
public class StockExportService {

    public static final String CONTENT_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    /** Dossier SharePoint (à la racine des documents de l'association) qui reçoit les exports */
    static final String SHAREPOINT_FOLDER = "Stocks";
    /** Nom fixe du fichier déposé dans SharePoint : chaque export remplace le précédent */
    static final String SHAREPOINT_FILE = "Stocks.xlsx";

    private static final String[] HEADERS = {"Catégorie", "Sous-catégorie", "Article", "Quantité", "Unité", "Seuil d'alerte",
            "À racheter", "Rangement", "Emprunté par", "Emprunté depuis le", "Précisions", "Modifié le", "Modifié par"};
    private static final int[] WIDTHS = {24, 26, 38, 10, 12, 14, 12, 26, 22, 18, 44, 18, 22};
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    /** Fichier déposé dans SharePoint. */
    public record SharePointExport(String name, String folder, String webUrl) {}

    private final StockService stocks;
    private final SharePointService sharePoint;

    public StockExportService(StockService stocks, SharePointService sharePoint) {
        this.stocks = stocks;
        this.sharePoint = sharePoint;
    }

    /** Nom du fichier téléchargé sur l'appareil : « stocks-2026-11-15.xlsx » */
    public String fileName() {
        return fileName(Inventory.GENERAL);
    }

    /** Nom du fichier téléchargé : « stocks-2026-11-15.xlsx », ou « stock-fete-2026-11-15.xlsx » pour la fête. */
    public String fileName(Inventory scope) {
        String prefix = scope == Inventory.FESTIVAL ? "stock-fete-" : "stocks-";
        return prefix + LocalDate.now(ZoneId.of("Europe/Paris")) + ".xlsx";
    }

    /** Classeur d'une feuille « Stocks » : une ligne par article, dans l'ordre de l'onglet, avec filtres et en-tête figé. */
    public byte[] workbook() {
        return workbook(Inventory.GENERAL);
    }

    /** Même classeur pour le stock donné ; sa feuille porte le nom du stock (« Stocks », « Stock de la fête »). */
    public byte[] workbook(Inventory scope) {
        List<StockItemDto> items = stocks.listAll(scope);
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet(scope.label);
            Font bold = workbook.createFont();
            bold.setBold(true);
            CellStyle header = workbook.createCellStyle();
            header.setFont(bold);
            header.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            CellStyle alert = workbook.createCellStyle();
            alert.setFont(bold);

            Row head = sheet.createRow(0);
            for (int c = 0; c < HEADERS.length; c++) {
                Cell cell = head.createCell(c);
                cell.setCellValue(HEADERS[c]);
                cell.setCellStyle(header);
                sheet.setColumnWidth(c, WIDTHS[c] * 256);
            }
            int r = 1;
            for (StockItemDto item : items) {
                Row row = sheet.createRow(r++);
                row.createCell(0).setCellValue(text(item.category()));
                row.createCell(1).setCellValue(text(item.subcategory()));
                row.createCell(2).setCellValue(text(item.name()));
                row.createCell(3).setCellValue(item.quantity());
                row.createCell(4).setCellValue(text(item.unit()));
                row.createCell(5).setCellValue(item.minQuantity());
                Cell low = row.createCell(6);
                low.setCellValue(item.lowStock() ? "Oui" : "");
                low.setCellStyle(alert);
                row.createCell(7).setCellValue(text(item.location()));
                row.createCell(8).setCellValue(text(item.borrowedBy()));
                row.createCell(9).setCellValue(item.borrowedSince() == null ? "" : item.borrowedSince().format(DAY));
                row.createCell(10).setCellValue(text(item.notes()));
                row.createCell(11).setCellValue(item.updatedAt() == null ? "" : item.updatedAt().format(DAY_TIME));
                row.createCell(12).setCellValue(text(item.updatedBy()));
            }
            sheet.createFreezePane(0, 1);
            sheet.setAutoFilter(new CellRangeAddress(0, Math.max(0, items.size()), 0, HEADERS.length - 1));
            workbook.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Dépose l'export dans le dossier SharePoint « Stocks » : le fichier « Stocks.xlsx » déjà présent est remplacé. */
    public SharePointExport exportToSharePoint() {
        SharePointService.Item item = sharePoint.uploadGenerated(SHAREPOINT_FOLDER, SHAREPOINT_FILE, CONTENT_TYPE, workbook());
        return new SharePointExport(item.name(), SHAREPOINT_FOLDER, item.webUrl());
    }

    /** Texte d'une cellule ; une valeur commençant par =, +, - ou @ est précédée d'une apostrophe (pas de formule). */
    private static String text(String value) {
        if (value == null) {
            return "";
        }
        return !value.isEmpty() && "=+-@".indexOf(value.charAt(0)) >= 0 ? "'" + value : value;
    }
}
