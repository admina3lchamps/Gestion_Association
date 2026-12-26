package asso.gestion.signin;

import asso.gestion.accounting.WorkbookLook;
import asso.gestion.signin.SignInFailureService.Row;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Locale;

/** Uniquement la sélection transmise, dans l'ordre affiché. Les textes sont des valeurs, jamais des formules. */
final class SignInFailureWorkbook {

    private SignInFailureWorkbook() {}

    static byte[] write(List<Row> rows, String owner) {
        String[] labels = {"Dernière tentative", "Première tentative", "Tentatives", "Motif", "Compte",
                "Compte probable", "Adresse IP", "Pays estimé", "Nom DNS", "Code"};
        int[] widths = {24, 24, 14, 34, 36, 20, 41, 24, 38, 30};
        try (var book = new XSSFWorkbook(); var output = new ByteArrayOutputStream()) {
            var sheet = book.createSheet("Connexions échouées");
            var look = new WorkbookLook(book);
            CellStyle date = book.createCellStyle();
            date.setDataFormat(book.createDataFormat().getFormat("dd/mm/yyyy hh:mm:ss"));
            var header = sheet.createRow(0);
            for (int i = 0; i < labels.length; i++) {
                var cell = header.createCell(i);
                cell.setCellStyle(look.header);
                cell.setCellValue(labels[i]);
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            int index = 0;
            for (Row item : rows) {
                var row = sheet.createRow(++index);
                row.createCell(0).setCellValue(item.lastAt());
                row.getCell(0).setCellStyle(date);
                row.createCell(1).setCellValue(item.firstAt());
                row.getCell(1).setCellStyle(date);
                row.createCell(2).setCellValue(item.attempts());
                String country = item.country().isEmpty() ? "" : Locale.of("", item.country()).getDisplayCountry(Locale.FRENCH);
                String[] fields = {item.reasonLabel(), item.username(), item.probable() ? "Oui" : "Non",
                        item.ip(), country, item.host(), item.code()};
                for (int i = 0; i < fields.length; i++) {
                    var cell = row.createCell(i + 3);
                    cell.setCellStyle(look.wrapped);
                    cell.setCellValue(fields[i]);
                }
            }
            sheet.createFreezePane(0, 1);
            sheet.setAutoFilter(new CellRangeAddress(0, index, 0, labels.length - 1));
            look.band(sheet, 1, index, labels.length - 1);
            look.printable(sheet, 0, owner, sheet.getSheetName());
            book.write(output);
            return output.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("Création du classeur impossible", e);
        }
    }
}
