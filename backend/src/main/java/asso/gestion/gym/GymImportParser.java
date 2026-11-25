package asso.gestion.gym;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lecture de la liste des participants de la Gym depuis un classeur Excel (.xls, .xlsx) ou un fichier CSV.
 * <p>
 * Les colonnes sont reconnues par leur titre, sans tenir compte des majuscules, des accents ni des retours à la ligne :
 * Nom, Prénom, Tel, Email, Lieu dit / Adresse, Commune, B Adh (bulletin d'adhésion), Certificat médical, Date (du
 * certificat), Total payé, Assurance, Mode PMT, Cotisation, D N (date de naissance). Une seconde feuille contenant
 * Nom, Prénom et la date de naissance complète la liste principale (la feuille la plus complète), sans y ajouter de
 * participant. Les lignes sans prénom (« TOTAL ») sont ignorées.
 */
public final class GymImportParser {

    /** Ligne lue ; {@code null} = cellule vide (la valeur existante est conservée à l'import). */
    public record ImportRow(String lastName, String firstName, String phone, String email, String address, String city,
                            Boolean registrationForm, Boolean medicalCertificate, LocalDate certificateDate,
                            BigDecimal paid, BigDecimal insurance, String mode, boolean coach, LocalDate birthDate,
                            BigDecimal feeDue) {}

    public record Parsed(List<ImportRow> rows, List<String> warnings) {}

    private static final int MAX_ROWS = 1000;
    private static final int HEADER_SEARCH_ROWS = 15;
    private static final Pattern PLAIN_AMOUNT = Pattern.compile("^\\d+(\\.\\d+)?$");
    private static final Pattern DIFF_AMOUNT = Pattern.compile("^(\\d+(?:\\.\\d+)?)-(\\d+(?:\\.\\d+)?)$");
    private static final Pattern DATE_FR = Pattern.compile("^(\\d{1,2})[/.-](\\d{1,2})[/.-](\\d{2}|\\d{4})$");

    private GymImportParser() {}

    public static Parsed parse(String fileName, byte[] content) {
        String name = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        List<List<List<String>>> sheets;
        if (name.endsWith(".csv") || name.endsWith(".txt")) {
            sheets = List.of(parseCsv(content));
        } else {
            try (Workbook workbook = WorkbookFactory.create(new ByteArrayInputStream(content))) {
                sheets = readWorkbook(workbook);
            } catch (IOException | RuntimeException e) {
                throw new IllegalArgumentException("Fichier illisible : un classeur Excel (.xls, .xlsx) ou un fichier CSV est attendu");
            }
        }
        return toRows(sheets);
    }

    // ===== Lignes → participants =====

    private static Parsed toRows(List<List<List<String>>> sheets) {
        List<String> warnings = new ArrayList<>();
        Map<String, Map<String, String>> byName = new LinkedHashMap<>();
        // La feuille la plus complète (liste principale) d'abord : ses valeurs l'emportent sur celles des autres feuilles
        List<List<List<String>>> ordered = new ArrayList<>(sheets);
        ordered.sort((x, y) -> Integer.compare(recognizedColumns(y), recognizedColumns(x)));
        boolean primary = true;
        for (List<List<String>> sheet : ordered) {
            int headerIndex = -1;
            Map<String, Integer> columns = Map.of();
            for (int i = 0; i < Math.min(sheet.size(), HEADER_SEARCH_ROWS); i++) {
                Map<String, Integer> found = columns(sheet.get(i));
                if (found.containsKey("lastName") && found.containsKey("firstName")) {
                    headerIndex = i;
                    columns = found;
                    break;
                }
            }
            if (headerIndex < 0) {
                continue;
            }
            for (int i = headerIndex + 1; i < sheet.size(); i++) {
                List<String> row = sheet.get(i);
                String lastName = cell(row, columns.get("lastName"));
                String firstName = cell(row, columns.get("firstName"));
                if (lastName == null || firstName == null) {
                    continue;
                }
                String key = normalize(lastName) + "|" + normalize(firstName);
                // Les autres feuilles (dates de naissance…) complètent la liste principale sans y ajouter personne
                Map<String, String> values = primary ? byName.computeIfAbsent(key, k -> new HashMap<>()) : byName.get(key);
                if (values == null) {
                    continue;
                }
                values.putIfAbsent("lastName", lastName);
                values.putIfAbsent("firstName", firstName);
                for (Map.Entry<String, Integer> column : columns.entrySet()) {
                    String value = cell(row, column.getValue());
                    if (value != null) {
                        values.putIfAbsent(column.getKey(), value);
                    }
                }
            }
            primary = false;
        }
        if (byName.size() > MAX_ROWS) {
            throw new IllegalArgumentException("Fichier trop long : " + MAX_ROWS + " participants au maximum");
        }
        List<ImportRow> rows = new ArrayList<>();
        for (Map<String, String> v : byName.values()) {
            String who = v.get("lastName") + " " + v.get("firstName");
            String rawMode = v.get("mode");
            String upperMode = rawMode == null ? "" : rawMode.toUpperCase(Locale.ROOT);
            boolean coach = upperMode.contains("COACH") || upperMode.contains("ANIMAT");
            rows.add(new ImportRow(limit(v.get("lastName"), 100), limit(v.get("firstName"), 100), limit(v.get("phone"), 40),
                    email(v.get("email"), who, warnings), limit(v.get("address"), 200), limit(v.get("city"), 120),
                    yesNo(v.get("registrationForm")), yesNo(v.get("medicalCertificate")),
                    date(v.get("certificateDate"), who, warnings), amount(v.get("paid"), who, "total payé", warnings),
                    amount(v.get("insurance"), who, "assurance", warnings), coach ? null : mode(upperMode), coach,
                    date(v.get("birthDate"), who, warnings), amount(v.get("feeDue"), who, "cotisation", warnings)));
        }
        return new Parsed(rows, warnings);
    }

    /** Nombre de colonnes reconnues dans la ligne de titres de la feuille (0 : pas une liste de participants). */
    private static int recognizedColumns(List<List<String>> sheet) {
        for (int i = 0; i < Math.min(sheet.size(), HEADER_SEARCH_ROWS); i++) {
            Map<String, Integer> found = columns(sheet.get(i));
            if (found.containsKey("lastName") && found.containsKey("firstName")) {
                return found.size();
            }
        }
        return 0;
    }

    /** Titres de colonnes reconnus dans la ligne → indice de colonne. */
    private static Map<String, Integer> columns(List<String> header) {
        Map<String, Integer> columns = new HashMap<>();
        for (int i = 0; i < header.size(); i++) {
            String h = normalize(header.get(i));
            String field = switch (h) {
                case "nom" -> "lastName";
                case "prenom" -> "firstName";
                case "email", "e mail", "mail", "courriel", "adresse mail", "adresse email" -> "email";
                case "lieu dit", "adresse", "rue" -> "address";
                case "commune", "ville" -> "city";
                case "date", "date certificat", "date du certificat", "date certificat medical" -> "certificateDate";
                case "d n", "dn", "ne le", "nee le" -> "birthDate";
                default -> h.startsWith("tel") || h.equals("portable") ? "phone"
                        : h.contains("naissance") ? "birthDate"
                        : h.startsWith("b adh") || h.contains("bulletin") || h.contains("adhesion") ? "registrationForm"
                        : h.contains("certificat") ? "medicalCertificate"
                        : h.contains("assurance") || h.contains("ufolep") || h.contains("licence") ? "insurance"
                        : h.contains("mode") ? "mode"
                        : h.contains("cotisation") ? "feeDue"
                        : h.contains("paye") || h.contains("montant") || h.contains("regle") ? "paid"
                        : null;
            };
            if (field != null) {
                columns.putIfAbsent(field, i);
            }
        }
        return columns;
    }

    private static String normalize(String s) {
        if (s == null) {
            return "";
        }
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", " ").strip();
    }

    private static String cell(List<String> row, Integer index) {
        if (index == null || index >= row.size()) {
            return null;
        }
        String value = row.get(index);
        return value == null || value.isBlank() ? null : value.strip().replaceAll("\\s+", " ");
    }

    private static String limit(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    private static String email(String value, String who, List<String> warnings) {
        if (value == null) {
            return null;
        }
        if (!value.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$") || value.length() > 320) {
            warnings.add(who + " : adresse e-mail « " + value + " » incorrecte, ignorée");
            return null;
        }
        return value;
    }

    private static Boolean yesNo(String value) {
        if (value == null) {
            return null;
        }
        String v = normalize(value);
        return v.equals("oui") || v.equals("o") || v.equals("x") || v.equals("yes") || v.equals("1") || v.equals("vrai") || v.equals("ok");
    }

    private static LocalDate date(String value, String who, List<String> warnings) {
        if (value == null) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException ignored) {
            // format français ci-dessous
        }
        Matcher m = DATE_FR.matcher(value);
        if (m.matches()) {
            int year = Integer.parseInt(m.group(3));
            if (year < 100) {
                year += year > 40 ? 1900 : 2000;
            }
            try {
                return LocalDate.of(year, Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1)));
            } catch (RuntimeException ignored) {
                // date impossible : signalée ci-dessous
            }
        }
        warnings.add(who + " : date « " + value + " » non reconnue, ignorée");
        return null;
    }

    /** « 80 », « 23,45 », « 80 € » ; « 60-15 » est lu comme 60 − 15 et signalé. */
    private static BigDecimal amount(String value, String who, String field, List<String> warnings) {
        if (value == null) {
            return null;
        }
        String v = value.replace("€", "").replaceAll("[\\s\\u00A0\\u202F]", "").replace(',', '.');
        BigDecimal result = null;
        if (PLAIN_AMOUNT.matcher(v).matches()) {
            result = new BigDecimal(v);
        } else {
            Matcher m = DIFF_AMOUNT.matcher(v);
            if (m.matches()) {
                result = new BigDecimal(m.group(1)).subtract(new BigDecimal(m.group(2)));
                warnings.add(who + " : " + field + " « " + value + " » lu comme " + result.toPlainString().replace('.', ',')
                        + " € — à vérifier");
            }
        }
        if (result == null || result.signum() < 0 || result.compareTo(new BigDecimal("999999.99")) > 0) {
            warnings.add(who + " : " + field + " « " + value + " » non reconnu, ignoré");
            return null;
        }
        return result.setScale(2, RoundingMode.HALF_UP);
    }

    private static String mode(String upper) {
        String m = upper.strip();
        if (m.isEmpty()) {
            return null;
        }
        if (m.startsWith("CHQ V") || m.contains("VAC") || m.contains("ANCV")) return "CHEQUE_VACANCES";
        if (m.startsWith("CHQ") || m.startsWith("CHEQ") || m.startsWith("CHÈQ")) return "CHEQUE";
        if (m.startsWith("VIR")) return "VIREMENT";
        if (m.startsWith("ESP") || m.startsWith("LIQ")) return "ESPECES";
        return "AUTRE";
    }

    // ===== Classeur Excel =====

    private static List<List<List<String>>> readWorkbook(Workbook workbook) {
        List<List<List<String>>> sheets = new ArrayList<>();
        for (Sheet sheet : workbook) {
            List<List<String>> rows = new ArrayList<>();
            for (Row row : sheet) {
                List<String> cells = new ArrayList<>();
                for (int c = 0; c < row.getLastCellNum(); c++) {
                    cells.add(text(row.getCell(c)));
                }
                rows.add(cells);
            }
            sheets.add(rows);
        }
        return sheets;
    }

    /** Cellule en texte : date au format ISO, nombre sans zéros inutiles, formule = dernière valeur calculée. */
    private static String text(Cell cell) {
        if (cell == null) {
            return "";
        }
        CellType type = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
        return switch (type) {
            case STRING -> cell.getStringCellValue();
            case BOOLEAN -> cell.getBooleanCellValue() ? "oui" : "non";
            case NUMERIC -> DateUtil.isCellDateFormatted(cell)
                    ? cell.getLocalDateTimeCellValue().toLocalDate().toString()
                    : BigDecimal.valueOf(cell.getNumericCellValue()).setScale(4, RoundingMode.HALF_UP)
                            .stripTrailingZeros().toPlainString();
            default -> "";
        };
    }

    // ===== Fichier CSV =====

    private static List<List<String>> parseCsv(byte[] content) {
        String text = new String(content, StandardCharsets.UTF_8);
        if (text.indexOf('\uFFFD') >= 0) {
            // Fichier enregistré par Excel sans UTF-8
            text = new String(content, Charset.forName("windows-1252"));
        }
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        String firstLine = text.lines().findFirst().orElse("");
        char delimiter = count(firstLine, ';') >= count(firstLine, ',') && count(firstLine, ';') >= count(firstLine, '\t') ? ';'
                : count(firstLine, '\t') > count(firstLine, ',') ? '\t' : ',';
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < text.length() && text.charAt(i + 1) == '"') {
                    field.append('"');
                    i++;
                } else if (c == '"') {
                    quoted = false;
                } else {
                    field.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == delimiter) {
                row.add(field.toString());
                field.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                }
                row.add(field.toString());
                field.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
            } else {
                field.append(c);
            }
        }
        if (field.length() > 0 || !row.isEmpty()) {
            row.add(field.toString());
            rows.add(row);
        }
        return rows;
    }

    private static int count(String s, char c) {
        return (int) s.chars().filter(ch -> ch == c).count();
    }
}
