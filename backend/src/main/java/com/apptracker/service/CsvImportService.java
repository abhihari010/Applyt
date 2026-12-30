package com.apptracker.service;

import com.apptracker.dto.ApplicationDTO;
import com.apptracker.dto.CreateApplicationRequest;
import com.apptracker.dto.CsvImportResult;
import com.apptracker.dto.ImportPreview;
import com.apptracker.dto.ImportPreview.Column;
import com.apptracker.dto.ImportPreview.Field;
import com.apptracker.exception.BadRequestException;
import com.apptracker.model.ApplicationEntity;
import com.apptracker.repository.ApplicationRepository;
import com.apptracker.service.SpreadsheetReader.Row;
import com.apptracker.service.SpreadsheetReader.Sheet;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Imports a CSV or Excel file of applications. Nothing in the file is dropped quietly: whatever doesn't fit one of
 * the app's fields becomes a note on the application, and a row that can't be saved is reported.
 */
@Service
public class CsvImportService {

    private static final int MAX_DESCRIPTION = 20000;
    /** How far down to look for the headers, since many spreadsheets start with a title. */
    private static final int HEADER_SEARCH_ROWS = 10;

    // The headers people use, best match first, written without spaces, punctuation or capitals.
    private static final Map<Field, List<String>> HEADERS = new EnumMap<>(Map.of(
            Field.COMPANY, List.of("company", "companyname", "employer", "organization", "organisation", "firm"),
            Field.ROLE, List.of("role", "position", "jobtitle", "title", "job", "roletitle", "jobrole",
                    "positiontitle", "jobposition", "roleposition", "positionrole", "jobname", "opening"),
            Field.LOCATION, List.of("location", "city", "loc", "joblocation", "office", "citystate", "locations"),
            Field.STATUS, List.of("status", "stage", "applicationstatus", "currentstatus", "currentstage",
                    "progress", "outcome", "result"),
            Field.DATE_APPLIED, List.of("dateapplied", "applieddate", "appliedon", "applicationdate", "applied",
                    "datesubmitted", "submitted", "submissiondate", "dateofapplication", "applydate", "date"),
            Field.PRIORITY, List.of("priority", "importance", "interestlevel"),
            Field.JOB_URL, List.of("joburl", "url", "link", "joblink", "postinglink", "postingurl", "jobposting",
                    "jobpostingurl", "jobpostinglink", "applicationlink", "applicationurl", "listing", "posting"),
            Field.JOB_DESCRIPTION, List.of("jobdescription", "description", "jd", "roledescription", "jobdetails")));

    // Checked in order, so "Rejected after interview" is a rejection and "Not applied yet" isn't an application.
    private static final Map<ApplicationEntity.Status, Pattern> STATUSES = new LinkedHashMap<>();
    static {
        // No withdrawn status exists, so treat it as closed
        status(ApplicationEntity.Status.REJECTED, "reject|declin|withdr|cancel|closed|den(y|ied)|unsuccessful|turned down"
                + "|not (selected|accepted|moving|hired)|no longer|failed");
        status(ApplicationEntity.Status.ACCEPTED, "accept|hired|signed");
        status(ApplicationEntity.Status.OFFER, "offer");
        status(ApplicationEntity.Status.INTERVIEW, "interview|screen|on ?site|round|phone|panel|super ?day");
        status(ApplicationEntity.Status.OA, "\\boa\\b|assessment|hackerrank|codesignal|take ?home|coding|challenge");
        status(ApplicationEntity.Status.SAVED, "saved?\\b|wish ?list|to ?apply|to ?do\\b|not (yet|applied|started|submitted)"
                + "|interested|bookmark|plan|draft");
        status(ApplicationEntity.Status.APPLIED, "appl|submit|sent|pending|waiting|review|progress|ghost|no (response|reply)");
    }

    private static void status(ApplicationEntity.Status status, String words) {
        STATUSES.put(status, Pattern.compile(words));
    }

    private static final Pattern YEAR_FIRST = Pattern.compile("(\\d{4})[/. -](\\d{1,2})[/. -](\\d{1,2})");
    private static final Pattern NUMBERS = Pattern.compile("(\\d{1,2})([/.-])(\\d{1,2})(?:[/.-](\\d{4}|\\d{2}))?");
    private static final Pattern MONTH_DAY = Pattern.compile("([a-z]{3,9}) (\\d{1,2})(?: (\\d{4}|\\d{2}))?");
    private static final Pattern DAY_MONTH = Pattern.compile("(\\d{1,2}) ([a-z]{3,9})(?: (\\d{4}|\\d{2}))?");
    private static final List<String> MONTHS = List.of(
            "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec");
    private static final Pattern LINK = Pattern.compile("(?i)https?://\\S+");

    private final ApplicationService applicationService;
    /** What the user typed for a row that had no company or no role. */
    public record Fix(String company, String role) {
    }

    private final NoteService noteService;
    private final ApplicationRepository applications;
    private final TransactionTemplate transaction;

    public CsvImportService(ApplicationService applicationService, NoteService noteService,
            ApplicationRepository applications, PlatformTransactionManager transactions) {
        this.applicationService = applicationService;
        this.noteService = noteService;
        this.applications = applications;
        this.transaction = new TransactionTemplate(transactions);
    }

    /** One sheet, split into its headers and the rows under them. */
    private record Table(List<String> sheets, int sheet, List<String> headers, List<Row> rows) {
    }

    public ImportPreview preview(MultipartFile file, Integer sheet) throws IOException {
        Table table = readTable(file, sheet);
        List<Field> fields = guessFields(table.headers());
        List<Column> columns = IntStream.range(0, fields.size()).mapToObj(i -> new Column(
                table.headers().get(i),
                fields.get(i),
                table.rows().stream().map(row -> row.cell(i)).filter(value -> !value.isBlank()).distinct().limit(3)
                        .map(value -> value.length() > 80 ? value.substring(0, 80) + "\u2026" : value).toList()))
                .toList();
        return new ImportPreview(table.sheets(), table.sheet(), table.rows().size(), columns);
    }

    /**
     * @param sheet which sheet of an Excel file, or null to pick the one that looks like a list of applications
     * @param chosen the field for each column, or null to go by the headers
     */
    public CsvImportResult importApplications(UUID userId, MultipartFile file, Integer sheet, List<Field> chosen,
            Map<Integer, Fix> fixes) {
        CsvImportResult result = new CsvImportResult();
        Table table;
        try {
            table = readTable(file, sheet);
        } catch (BadRequestException e) {
            result.addError(0, e.getMessage());
            return result;
        } catch (Exception e) {
            result.addError(0, "Failed to parse CSV file: " + e.getMessage());
            return result;
        }
        List<Field> fields = chosen == null ? guessFields(table.headers()) : chosen;
        if (fields.size() != table.headers().size()) {
            result.addError(0, "The columns don't match this file. Choose the file again");
            return result;
        }
        if (table.rows().isEmpty()) {
            return result;
        }
        for (Field required : List.of(Field.COMPANY, Field.ROLE)) {
            if (!fields.contains(required)) {
                result.addError(0, "Choose which column has the " + (required == Field.COMPANY ? "company" : "role"));
                return result;
            }
        }

        // So a file can be fixed and uploaded again without doubling what already worked.
        Set<String> existing = applications.findByUserId(userId).stream()
                .map(app -> key(app.getCompany(), app.getRole(), app.getLocation(), app.getJobUrl(), app.getDateApplied()))
                .collect(Collectors.toSet());
        boolean dayFirst = isDayFirst(table.rows(), fields.indexOf(Field.DATE_APPLIED));

        for (Row row : table.rows()) {
            if (fixes != null && !fixes.containsKey(row.number())) {
                continue;
            }
            try {
                importRow(userId, table.headers(), fields, row, fixes == null ? null : fixes.get(row.number()), dayFirst,
                        existing, result);
            } catch (Exception e) {
                result.addError(row.number(), e.getMessage());
            }
        }
        return result;
    }

    private Table readTable(MultipartFile file, Integer wanted) throws IOException {
        List<Sheet> sheets = SpreadsheetReader.read(file.getBytes());
        if (sheets.isEmpty()) {
            throw new BadRequestException("This file has no rows");
        }
        if (wanted != null && (wanted < 0 || wanted >= sheets.size())) {
            throw new BadRequestException("That sheet isn't in this file");
        }
        int chosen = wanted != null ? wanted : IntStream.range(0, sheets.size()).boxed()
                .max((a, b) -> {
                    int byHeaders = Integer.compare(known(headerRow(sheets.get(a))), known(headerRow(sheets.get(b))));
                    return byHeaders != 0 ? byHeaders : Integer.compare(b, a); // The first, if they're as good
                }).orElseThrow();
        List<Row> rows = sheets.get(chosen).rows();
        Row header = headerRow(sheets.get(chosen));
        List<Row> data = rows.subList(rows.indexOf(header) + 1, rows.size());

        // Some rows are longer than the headers, and that data counts too.
        int width = Math.max(header.cells().size(), data.stream().mapToInt(row -> row.cells().size()).max().orElse(0));
        List<String> headers = new ArrayList<>();
        List<Integer> used = new ArrayList<>();
        for (int i = 0; i < width; i++) {
            int column = i;
            if (!header.cell(i).isBlank() || data.stream().anyMatch(row -> !row.cell(column).isBlank())) {
                headers.add(header.cell(i).isBlank() ? "Column " + (i + 1) : header.cell(i));
                used.add(i);
            }
        }
        List<Row> trimmed = data.stream()
                .map(row -> new Row(row.number(), used.stream().map(row::cell).toList(), row.link())).toList();
        return new Table(sheets.stream().map(Sheet::name).toList(), chosen, headers, trimmed);
    }

    private static Row headerRow(Sheet sheet) {
        Row best = sheet.rows().get(0);
        for (Row row : sheet.rows().subList(0, Math.min(HEADER_SEARCH_ROWS, sheet.rows().size()))) {
            if (known(row) > Math.max(1, known(best))) { // One match could be a title, like "Job"
                best = row;
            }
        }
        return best;
    }

    private static int known(Row row) {
        return (int) guessFields(row.cells()).stream().filter(field -> field != Field.NOTE).count();
    }

    private static List<Field> guessFields(List<String> headers) {
        List<String> names = headers.stream().map(CsvImportService::plain).toList();
        List<Field> fields = new ArrayList<>(Collections.nCopies(headers.size(), Field.NOTE));
        HEADERS.forEach((field, aliases) -> aliases.stream().filter(names::contains).findFirst()
                .ifPresent(alias -> fields.set(names.indexOf(alias), field)));
        return fields;
    }

    private static String plain(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private void importRow(UUID userId, List<String> headers, List<Field> fields, Row row, Fix fix,
            boolean dayFirst, Set<String> existing, CsvImportResult result) {
        Map<Field, String> values = new EnumMap<>(Field.class);
        List<String> notes = new ArrayList<>();
        for (int i = 0; i < fields.size(); i++) {
            String value = row.cell(i);
            Field field = fields.get(i);
            if (value.isBlank() || field == Field.SKIP) {
                continue;
            }
            if (field == Field.LOCATION && values.containsKey(field)) { // City and state in their own columns
                values.merge(field, value, (city, state) -> city + ", " + state);
            } else if (field == Field.NOTE || values.putIfAbsent(field, value) != null) {
                notes.add(plain(headers.get(i)).matches("notes?|comments?") ? value : headers.get(i) + ": " + value);
            }
        }

        String company = values.get(Field.COMPANY);
        String role = values.get(Field.ROLE);
        if (fix != null) {
            company = company == null && fix.company() != null && !fix.company().isBlank() ? fix.company().trim() : company;
            role = role == null && fix.role() != null && !fix.role().isBlank() ? fix.role().trim() : role;
        }
        if (company == null && role == null && row.cells().stream().allMatch(cell -> cell.isBlank()
                || cell.equalsIgnoreCase("false") || cell.equals("No"))) {
            return; // An unused row with only empty checkboxes
        }
        if (company == null || role == null) {
            result.addFixableError(row.number(), company == null ? "Company is required" : "Role/Position is required",
                    company, role);
            return;
        }

        CreateApplicationRequest request = new CreateApplicationRequest();
        request.setCompany(company);
        request.setRole(role);
        request.setLocation(values.get(Field.LOCATION));
        List<String> warnings = new ArrayList<>();

        String link = values.get(Field.JOB_URL);
        request.setJobUrl(parseLink(link));
        if (link != null && !link.equals(request.getJobUrl()) && !("https://" + link).equals(request.getJobUrl())) {
            notes.add("Link: " + link);
        }
        if (request.getJobUrl() == null) {
            request.setJobUrl(row.link());
            if (link != null && row.link() == null) {
                warnings.add("\"" + link + "\" isn't a web address, so we kept it as a note");
            }
        }

        String date = values.get(Field.DATE_APPLIED);
        if (date != null) {
            request.setDateApplied(parseDate(date, dayFirst));
            if (request.getDateApplied() == null) {
                notes.add("Date applied: " + date);
                warnings.add("We couldn't read the date \"" + date + "\", so we kept it as a note");
            }
        }

        String status = values.getOrDefault(Field.STATUS, "applied");
        String statusWords = status.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
        request.setStatus(STATUSES.entrySet().stream().filter(entry -> entry.getValue().matcher(statusWords).find())
                .map(entry -> entry.getKey().name()).findFirst().orElse("APPLIED"));
        if (!isSameWord(statusWords, request.getStatus())) {
            notes.add("Status: " + status);
        }

        String priority = values.getOrDefault(Field.PRIORITY, "medium");
        request.setPriority(parsePriority(priority));
        if (!isSameWord(plain(priority), request.getPriority()) && !priority.matches("(?i)[lmh123]|med")) {
            notes.add("Priority: " + priority);
        }

        String description = values.get(Field.JOB_DESCRIPTION);
        if (description != null && description.length() > MAX_DESCRIPTION) {
            notes.add("Rest of the job description: " + description.substring(MAX_DESCRIPTION));
            description = description.substring(0, MAX_DESCRIPTION);
        }
        request.setJobDescription(description);

        if (existing.contains(key(company, role, request.getLocation(), request.getJobUrl(), request.getDateApplied()))) {
            result.addSkipped();
            return;
        }
        // Both or neither, so a row that's reported as failed really wasn't saved.
        ApplicationDTO saved = transaction.execute(status_ -> {
            ApplicationDTO app = applicationService.createApplication(userId, request);
            if (!notes.isEmpty()) {
                noteService.createNotes(userId, app.getId(), notes);
            }
            return app;
        });
        result.addSuccess(saved);
        warnings.forEach(warning -> result.addWarning(row.number(), warning));
    }

    private static String key(String company, String role, String location, String link, OffsetDateTime date) {
        return Arrays.asList(company, role, location, link,
                date == null ? null : date.withOffsetSameInstant(ZoneOffset.UTC).toLocalDate()).stream()
                .map(part -> part == null ? "" : part.toString().trim().toLowerCase(Locale.ROOT))
                .collect(Collectors.joining("\n"));
    }

    /** "Interviewing" says no more than INTERVIEW does, but "Phone screen" is worth keeping. */
    private static boolean isSameWord(String text, String name) {
        String word = name.toLowerCase(Locale.ROOT);
        return text.startsWith(word) && text.length() <= word.length() + 3;
    }

    private static String parseLink(String text) {
        if (text == null) {
            return null;
        }
        Matcher link = LINK.matcher(text);
        if (link.find()) {
            return link.group();
        }
        return text.matches("[\\w-]+(\\.[\\w-]+)*\\.[a-zA-Z]{2,}([/?]\\S*)?") ? "https://" + text : null;
    }

    private static String parsePriority(String priority) {
        String text = priority.toLowerCase(Locale.ROOT).trim();
        if (text.contains("high") || text.matches("h|3")) {
            return "HIGH";
        }
        return text.contains("low") || text.matches("l|1") ? "LOW" : "MEDIUM";
    }

    /** One date like 25/12/2026 means the whole column is day first, unless another says otherwise. */
    private static boolean isDayFirst(List<Row> rows, int column) {
        if (column < 0) {
            return false;
        }
        List<Matcher> dates = rows.stream().map(row -> NUMBERS.matcher(withoutTime(row.cell(column))))
                .filter(Matcher::matches).toList();
        return dates.stream().anyMatch(date -> Integer.parseInt(date.group(1)) > 12)
                && dates.stream().noneMatch(date -> Integer.parseInt(date.group(3)) > 12);
    }

    private static String withoutTime(String text) {
        return text.trim().replaceFirst(",?\\s+(at\\s+)?\\d{1,2}:\\d{2}.*$", "");
    }

    /** Null if it isn't a date we can read. */
    static OffsetDateTime parseDate(String text, boolean dayFirst) {
        try {
            return OffsetDateTime.parse(text.trim());
        } catch (DateTimeParseException e) {
            // No offset, or not a timestamp at all
        }
        try {
            return LocalDateTime.parse(text.trim()).atOffset(ZoneOffset.UTC);
        } catch (DateTimeParseException e) {
            // Date only
        }
        String date = withoutTime(text);
        try {
            Matcher match = YEAR_FIRST.matcher(date);
            if (match.matches()) {
                return day(match.group(1), Integer.parseInt(match.group(2)), Integer.parseInt(match.group(3)));
            }
            match = NUMBERS.matcher(date);
            if (match.matches()) {
                int first = Integer.parseInt(match.group(1));
                int second = Integer.parseInt(match.group(3));
                // 25/12 can only be day first, and dates with dots, like 5.3.2026, are written that way.
                return first > 12 || (second <= 12 && (dayFirst || match.group(2).equals(".")))
                        ? day(match.group(4), second, first) : day(match.group(4), first, second);
            }
            // "Fri, March 5th, 2026" and "5-Mar-26"
            String words = date.toLowerCase(Locale.ROOT).replaceFirst("^(mon|tue|wed|thu|fri|sat|sun)[a-z]*[, ]+", "")
                    .replaceAll("(\\d)(st|nd|rd|th)\\b", "$1").replaceAll("[^a-z0-9]+", " ").trim();
            match = MONTH_DAY.matcher(words);
            if (match.matches()) {
                return day(match.group(3), month(match.group(1)), Integer.parseInt(match.group(2)));
            }
            match = DAY_MONTH.matcher(words);
            if (match.matches()) {
                return day(match.group(3), month(match.group(2)), Integer.parseInt(match.group(1)));
            }
        } catch (DateTimeException e) {
            // Like February 30
        }
        return null;
    }

    private static int month(String name) {
        return MONTHS.indexOf(name.substring(0, 3)) + 1; // 0 isn't a month, so an unknown word is refused
    }

    private static OffsetDateTime day(String year, int month, int day) {
        LocalDate today = LocalDate.now();
        LocalDate date;
        if (year == null) {
            // Nobody has applied in the future, so "Dec 3" read in January was last year.
            date = LocalDate.of(today.getYear(), month, day);
            date = date.isAfter(today.plusDays(1)) ? date.minusYears(1) : date;
        } else {
            date = LocalDate.of(Integer.parseInt(year) + (year.length() == 2 ? 2000 : 0), month, day);
        }
        return date.atStartOfDay().atOffset(ZoneOffset.UTC);
    }
}
