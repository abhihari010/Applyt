package com.apptracker.service;

import com.apptracker.exception.BadRequestException;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.dhatim.fastexcel.reader.Cell;
import org.dhatim.fastexcel.reader.CellType;
import org.dhatim.fastexcel.reader.ReadableWorkbook;
import org.dhatim.fastexcel.reader.ReadingOptions;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Reads a CSV, tab-separated or Excel (.xlsx) file as rows of plain text. */
final class SpreadsheetReader {

    static final int MAX_ROWS = 5000;
    /** An Excel file is a zip, so a small one can unpack to something huge. */
    private static final int MAX_UNZIPPED = 60 * 1024 * 1024;
    private static final Pattern HYPERLINK = Pattern.compile("(?i)HYPERLINK\\(\"(https?://[^\"]+)\"");

    /**
     * @param number the row's number as the user sees it in their spreadsheet
     * @param link the first link behind a cell's text, or null
     */
    record Row(int number, List<String> cells, String link) {
        String cell(int column) {
            return column < cells.size() ? cells.get(column) : "";
        }

        boolean isBlank() {
            return cells.stream().allMatch(String::isBlank);
        }
    }

    record Sheet(String name, List<Row> rows) {
    }

    private SpreadsheetReader() {
    }

    /** Leaves out blank rows and empty sheets. */
    static List<Sheet> read(byte[] file) throws IOException {
        byte[] start = java.util.Arrays.copyOf(file, 8);
        if (ReadableWorkbook.isOLE2Header(start)) {
            throw new BadRequestException(
                    "This is an older Excel file (.xls) or has a password. Save it as .xlsx or CSV and try again");
        }
        List<Sheet> sheets = ReadableWorkbook.isOOXMLZipHeader(start) ? readExcel(file) : List.of(readText(file));
        return sheets.stream().filter(sheet -> !sheet.rows().isEmpty()).toList();
    }

    private static Sheet readText(byte[] file) throws IOException {
        String text = decode(file);
        CSVFormat format = CSVFormat.DEFAULT.builder().setDelimiter(delimiter(text)).setIgnoreEmptyLines(false)
                .setTrim(true).setTrailingData(true).get();
        List<Row> rows = new ArrayList<>();
        for (CSVRecord record : format.parse(new StringReader(text))) {
            add(rows, new Row((int) record.getRecordNumber(), List.of(record.values()), null));
        }
        return new Sheet("", rows);
    }

    private static void add(List<Row> rows, Row row) {
        if (row.isBlank()) {
            return;
        }
        if (rows.size() > MAX_ROWS) { // One more than the limit, for the headers
            throw new BadRequestException("That's over " + MAX_ROWS + " rows. Split the file and import each part");
        }
        rows.add(row);
    }

    /** Excel on Windows saves CSV files in windows-1252, and "Unicode Text" in UTF-16. */
    private static String decode(byte[] file) {
        if (file.length >= 2 && ((file[0] == (byte) 0xFF && file[1] == (byte) 0xFE)
                || (file[0] == (byte) 0xFE && file[1] == (byte) 0xFF))) {
            return new String(file, StandardCharsets.UTF_16);
        }
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(file)).toString();
            return text.startsWith("\uFEFF") ? text.substring(1) : text;
        } catch (CharacterCodingException e) {
            return new String(file, Charset.forName("windows-1252"));
        }
    }

    /** Whichever splits the first line that can be split into the most parts. */
    private static char delimiter(String text) {
        return text.lines().limit(20).filter(line -> line.matches(".*[,;\t].*")).findFirst()
                .map(line -> {
                    String unquoted = line.replaceAll("\"[^\"]*\"", "");
                    char best = ',';
                    for (char option : new char[] {';', '\t'}) {
                        if (count(unquoted, option) > count(unquoted, best)) {
                            best = option;
                        }
                    }
                    return best;
                }).orElse(',');
    }

    private static long count(String text, char wanted) {
        return text.chars().filter(c -> c == wanted).count();
    }

    private static List<Sheet> readExcel(byte[] file) throws IOException {
        Map<String, Map<Integer, String>> links = readLinks(file);
        List<Sheet> sheets = new ArrayList<>();
        try (ReadableWorkbook workbook = new ReadableWorkbook(new ByteArrayInputStream(file),
                new ReadingOptions(true, true))) {
            for (org.dhatim.fastexcel.reader.Sheet sheet : workbook.getSheets().toList()) {
                List<Row> rows = new ArrayList<>();
                Map<Integer, String> sheetLinks = links.getOrDefault(sheet.getName(), Map.of());
                try (Stream<org.dhatim.fastexcel.reader.Row> stream = sheet.openStream()) {
                    stream.forEach(row -> {
                        List<String> cells = new ArrayList<>();
                        String link = sheetLinks.get(row.getRowNum());
                        for (int i = 0; i < row.getCellCount(); i++) {
                            Cell cell = row.getCell(i);
                            cells.add(cell == null ? "" : text(cell).strip());
                            Matcher formula = HYPERLINK.matcher(
                                    cell == null || cell.getFormula() == null ? "" : cell.getFormula());
                            if (link == null && formula.find()) {
                                link = formula.group(1);
                            }
                        }
                        add(rows, new Row(row.getRowNum(), cells, link));
                    });
                }
                sheets.add(new Sheet(sheet.getName(), rows));
            }
        }
        return sheets;
    }

    private static String text(Cell cell) {
        if (cell.getType() == CellType.EMPTY || cell.getType() == CellType.ERROR || cell.getRawValue() == null) {
            return "";
        }
        if (cell.getType() == CellType.BOOLEAN) {
            return cell.asBoolean() ? "Yes" : "No";
        }
        // A formula's result is only given as text, so =TODAY() would come out as its number.
        if (cell.getType() == CellType.FORMULA && isDate(cell) && cell.getRawValue().matches("\\d{1,6}(\\.\\d+)?")) {
            return LocalDate.of(1899, 12, 30).plusDays((long) Double.parseDouble(cell.getRawValue())).toString();
        }
        if (cell.getType() == CellType.NUMBER) {
            if (isDate(cell)) {
                var date = cell.asDate();
                return date.toLocalTime().equals(LocalTime.MIDNIGHT) ? date.toLocalDate().toString() : date.toString();
            }
            return cell.asNumber().stripTrailingZeros().toPlainString();
        }
        return cell.getText();
    }

    /** Excel stores a date as a number, and only the cell's format says it's a date. */
    private static boolean isDate(Cell cell) {
        String format = cell.getDataFormatString();
        Integer id = cell.getDataFormatId();
        if (id != null && id >= 14 && id <= 17 || id != null && id == 22) {
            return true;
        }
        // Leave out quoted text, colors and currencies: [Red], [$USD]
        return format != null && format.replaceAll("\"[^\"]*\"|\\[[^\\]]*\\]|\\\\.", "").matches("(?i).*(yy|d).*");
    }

    /** The reader doesn't give us links behind cell text, so find each row's first one ourselves. */
    private static Map<String, Map<Integer, String>> readLinks(byte[] file) throws IOException {
        Map<String, String> parts = new HashMap<>();
        long unzipped = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(file))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                byte[] content = zip.readNBytes((int) (MAX_UNZIPPED - unzipped + 1));
                unzipped += content.length;
                if (unzipped > MAX_UNZIPPED) {
                    throw new BadRequestException("This file is too large to read. Save it as CSV and try again");
                }
                String name = entry.getName();
                if (name.endsWith(".rels") || name.equals("xl/workbook.xml")) {
                    parts.put(name, new String(content, StandardCharsets.UTF_8));
                } else if (name.startsWith("xl/worksheets/")) {
                    String xml = new String(content, StandardCharsets.UTF_8);
                    int at = xml.lastIndexOf("<hyperlinks");
                    parts.put(name, at < 0 ? "" : xml.substring(at));
                }
            }
        }
        Map<String, Map<Integer, String>> links = new HashMap<>();
        Map<String, String> sheetFiles = targets(parts.get("xl/_rels/workbook.xml.rels"));
        for (Element sheet : xml(parts.get("xl/workbook.xml")).select("sheet")) {
            String path = "xl/" + sheetFiles.getOrDefault(sheet.attr("r:id"), "").replaceFirst("^/xl/", "");
            Map<String, String> urls = targets(parts.get(path.replaceFirst("([^/]+)$", "_rels/$1.rels")));
            Map<Integer, String> rows = new HashMap<>();
            for (Element link : xml(parts.get(path)).select("hyperlink")) {
                String url = urls.getOrDefault(link.attr("r:id"), "");
                String row = link.attr("ref").replaceAll("^[A-Z]+|:.*", "");
                if (url.matches("(?i)https?://.+") && row.matches("\\d{1,7}")) {
                    rows.putIfAbsent(Integer.parseInt(row), url);
                }
            }
            links.put(sheet.attr("name"), rows);
        }
        return links;
    }

    private static Map<String, String> targets(String rels) {
        Map<String, String> targets = new HashMap<>();
        xml(rels).select("Relationship").forEach(rel -> targets.put(rel.attr("Id"), rel.attr("Target")));
        return targets;
    }

    private static Document xml(String text) {
        return Jsoup.parse(text == null ? "" : text, "", Parser.xmlParser());
    }
}
