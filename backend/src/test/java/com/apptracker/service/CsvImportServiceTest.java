package com.apptracker.service;

import com.apptracker.dto.ApplicationDTO;
import com.apptracker.dto.CreateApplicationRequest;
import com.apptracker.dto.CsvImportResult;
import com.apptracker.dto.ImportError;
import com.apptracker.dto.ImportPreview;
import com.apptracker.dto.ImportPreview.Field;
import com.apptracker.exception.BadRequestException;
import com.apptracker.model.ApplicationEntity;
import com.apptracker.repository.ApplicationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CsvImportServiceTest {

    private final UUID userId = UUID.randomUUID();
    private ApplicationService applicationService;
    private final NoteService notes = mock(NoteService.class);
    private final ApplicationRepository applications = mock(ApplicationRepository.class);
    private CsvImportService service;

    @BeforeEach
    void setUp() {
        applicationService = mock(ApplicationService.class);
        when(applicationService.createApplication(any(), any())).thenReturn(new ApplicationDTO());
        service = new CsvImportService(applicationService, notes, applications, mock(PlatformTransactionManager.class));
    }

    private CsvImportResult importCsv(String csv) {
        return service.importApplications(userId, file(csv.getBytes(StandardCharsets.UTF_8)), null, null, null);
    }

    private static MockMultipartFile file(byte[] content) {
        return new MockMultipartFile("file", "apps.csv", "text/csv", content);
    }

    /** The notes saved with the only imported row. */
    @SuppressWarnings("unchecked")
    private List<String> savedNotes() {
        ArgumentCaptor<List<String>> captor = ArgumentCaptor.forClass(List.class);
        verify(notes).createNotes(eq(userId), any(), captor.capture());
        return captor.getValue();
    }

    /** Imports a single row and returns the request handed to ApplicationService. */
    private CreateApplicationRequest importedRow(String csv) {
        assertThat(importCsv(csv).getErrors()).isEmpty();
        ArgumentCaptor<CreateApplicationRequest> captor = ArgumentCaptor.forClass(CreateApplicationRequest.class);
        verify(applicationService).createApplication(eq(userId), captor.capture());
        return captor.getValue();
    }

    @Test
    void importsAllFieldsForTheAuthenticatedUser() {
        CreateApplicationRequest request = importedRow("""
                company,role,location,job_url,date_applied,status,priority
                Acme,Engineer,Remote,https://acme.test/job,2024-03-15,interview,high
                """);

        assertThat(request.getCompany()).isEqualTo("Acme");
        assertThat(request.getRole()).isEqualTo("Engineer");
        assertThat(request.getLocation()).isEqualTo("Remote");
        assertThat(request.getJobUrl()).isEqualTo("https://acme.test/job");
        assertThat(request.getDateApplied()).isEqualTo(OffsetDateTime.of(2024, 3, 15, 0, 0, 0, 0, ZoneOffset.UTC));
        assertThat(request.getStatus()).isEqualTo("INTERVIEW");
        assertThat(request.getPriority()).isEqualTo("HIGH");
    }

    @Test
    void defaultsOptionalFields() {
        CreateApplicationRequest request = importedRow("company,role\nAcme,Engineer\n");

        assertThat(request.getStatus()).isEqualTo("APPLIED");
        assertThat(request.getPriority()).isEqualTo("MEDIUM");
        assertThat(request.getLocation()).isNull();
        assertThat(request.getDateApplied()).isNull(); // Not today: we don't know
        verify(notes, never()).createNotes(any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"role", "position", "job_title", "title", "ROLE", "Job Title", "Position"})
    void acceptsRoleHeaderAliasesInAnyCase(String header) {
        assertThat(importedRow("Company," + header + "\nAcme,Engineer\n").getRole()).isEqualTo("Engineer");
    }

    @Test
    void trimsWhitespaceAroundValues() {
        CreateApplicationRequest request = importedRow("company,role\n  Acme  ,  Engineer  \n");
        assertThat(request.getCompany()).isEqualTo("Acme");
        assertThat(request.getRole()).isEqualTo("Engineer");
    }

    @Test
    void handlesQuotedCommas() {
        assertThat(importedRow("company,role\n\"Acme, Inc\",Engineer\n").getCompany()).isEqualTo("Acme, Inc");
    }

    @ParameterizedTest
    @CsvSource({
            "2024-03-15, 2024, 3, 15",
            "03/15/2024, 2024, 3, 15",
            "15/03/2024, 2024, 3, 15", // day can't be a month, so falls through to dd/MM
            "01/02/2024, 2024, 1, 2", // ambiguous dates are read as US month-first
            "3/4/2024, 2024, 3, 4",
            "3/4/24, 2024, 3, 4",
            "4.3.2024, 2024, 3, 4", // dots are day first
            "2024/03/04, 2024, 3, 4",
            "3/4/2024 14:30, 2024, 3, 4",
            "2024-03-04 09:15:00, 2024, 3, 4",
            "4-Mar-24, 2024, 3, 4",
            "4 March 2024, 2024, 3, 4",
            "Mar 4 2024, 2024, 3, 4",
            "'Monday, March 4th, 2024', 2024, 3, 4"
    })
    void parsesSupportedDateFormats(String date, int year, int month, int day) {
        OffsetDateTime parsed = importedRow("company,role,date\nAcme,Engineer,\"" + date + "\"\n").getDateApplied();
        assertThat(parsed).isEqualTo(OffsetDateTime.of(year, month, day, 0, 0, 0, 0, ZoneOffset.UTC));
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-date", "02/30/2024", "sometime 5"})
    void aDateWeCannotReadIsKeptInTheNoteInsteadOfBecomingToday(String date) {
        CsvImportResult result = importCsv("company,role,date\nAcme,Engineer," + date + "\n");
        assertThat(result.getSuccessCount()).isEqualTo(1);
        assertThat(result.getWarnings()).hasSize(1);
        assertThat(savedNotes()).containsExactly("Date applied: " + date);
    }

    @Test
    void aDateWithoutAYearIsTheLastTimeItHappened() {
        LocalDate day = LocalDate.now().plusDays(40);
        OffsetDateTime parsed = importedRow("company,role,date\nAcme,Engineer,"
                + day.getMonthValue() + "/" + day.getDayOfMonth() + "\n").getDateApplied();
        assertThat(parsed.toLocalDate()).isBefore(LocalDate.now()).isAfter(LocalDate.now().minusYears(1));
    }

    @Test
    void oneDayFirstDateSettlesTheWholeColumn() {
        importCsv("company,role,date\nAcme,Engineer,05/03/2024\nGlobex,Analyst,25/03/2024\n");
        ArgumentCaptor<CreateApplicationRequest> captor = ArgumentCaptor.forClass(CreateApplicationRequest.class);
        verify(applicationService, times(2)).createApplication(any(), captor.capture());
        assertThat(captor.getAllValues()).extracting(request -> request.getDateApplied().toLocalDate())
                .containsExactly(LocalDate.of(2024, 3, 5), LocalDate.of(2024, 3, 25));
    }

    @ParameterizedTest
    @CsvSource({
            "applied, APPLIED",
            "Application Submitted, APPLIED",
            "Phone Screen, INTERVIEW",
            "interviewing, INTERVIEW",
            "Offer Received, OFFER",
            "Not Selected, REJECTED",
            "declined, REJECTED",
            "saved, SAVED",
            "oa, OA",
            "something else, APPLIED",
            "Rejected after interview, REJECTED",
            "Not applied yet, SAVED",
            "Wishlist, SAVED",
            "Online Assessment, OA",
            "2nd round, INTERVIEW",
            "Ghosted, APPLIED"
    })
    void normalizesStatuses(String input, String expected) {
        assertThat(importedRow("company,role,status\nAcme,Engineer," + input + "\n").getStatus()).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"accepted, ACCEPTED", "hired, ACCEPTED", "withdrawn, REJECTED", "cancelled, REJECTED"})
    void statusesWithNoExactMatchMapToTheClosestOne(String input, String expected) {
        String status = importedRow("company,role,status\nAcme,Engineer," + input + "\n").getStatus();
        assertThat(status).isEqualTo(expected);
        assertThatCode(() -> ApplicationEntity.Status.valueOf(status)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource({"l, LOW", "1, LOW", "med, MEDIUM", "2, MEDIUM", "H, HIGH", "3, HIGH", "urgent, MEDIUM"})
    void normalizesPriorities(String input, String expected) {
        assertThat(importedRow("company,role,priority\nAcme,Engineer," + input + "\n").getPriority()).isEqualTo(expected);
    }

    @Test
    void reportsBadRowsWithTheirFileLineAndKeepsImportingTheRest() {
        CsvImportResult result = importCsv("""
                company,role
                Acme,Engineer
                ,Engineer
                Acme,
                Globex,Analyst
                """);

        assertThat(result.getSuccessCount()).isEqualTo(2);
        assertThat(result.getErrorCount()).isEqualTo(2);
        assertThat(result.getTotalProcessed()).isEqualTo(4);
        assertThat(result.getErrors().get(0).getRowNumber()).isEqualTo(3);
        assertThat(result.getErrors().get(0).getMessage()).contains("Company");
        assertThat(result.getErrors().get(1).getRowNumber()).isEqualTo(4);
        assertThat(result.getErrors().get(1).getMessage()).contains("Role");
    }

    @Test
    void reportsAMissingRequiredColumnOnce() {
        CsvImportResult result = importCsv("name,title\nAcme,Engineer\nGlobex,Analyst\n");
        assertThat(result.getSuccessCount()).isZero();
        assertThat(result.getErrorCount()).isEqualTo(1);
        verify(applicationService, never()).createApplication(any(), any());
    }

    @Test
    void reportsServiceFailureAsARowError() {
        when(applicationService.createApplication(any(), any())).thenThrow(new IllegalStateException("db down"));
        CsvImportResult result = importCsv("company,role\nAcme,Engineer\n");
        assertThat(result.getSuccessCount()).isZero();
        assertThat(result.getErrors().get(0).getMessage()).isEqualTo("db down");
    }

    @Test
    void reportsUnparseableFileAsRowZero() {
        // An unterminated quote makes commons-csv fail part-way through the file.
        CsvImportResult result = importCsv("company,role\n\"Acme,Engineer\n");
        assertThat(result.getErrors()).hasSize(1);
        assertThat(result.getErrors().get(0).getRowNumber()).isZero();
        assertThat(result.getErrors().get(0).getMessage()).startsWith("Failed to parse CSV file");
    }

    @Test
    void headerOnlyFileImportsNothing() {
        CsvImportResult result = importCsv("company,role\n");
        assertThat(result.getTotalProcessed()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"2024-03-15T10:30:00Z", "2024-03-15T10:30:00", "2024-03-15T12:30:00+02:00"})
    void keepsTheTimeOfFullTimestamps(String timestamp) {
        OffsetDateTime parsed = importedRow("company,role,date\nAcme,Engineer," + timestamp + "\n").getDateApplied();
        assertThat(parsed).isAtSameInstantAs(OffsetDateTime.of(2024, 3, 15, 10, 30, 0, 0, ZoneOffset.UTC));
    }

    @ParameterizedTest
    @ValueSource(strings = {"javascript:alert(1)", "data:text/html,x", "Applied on LinkedIn"})
    void keepsTheRowButNotTheLinkWhenItIsNotAWebAddress(String url) {
        CsvImportResult result = importCsv("company,role,job_url\nAcme,Engineer,\"" + url + "\"\n");
        assertThat(result.getSuccessCount()).isEqualTo(1);
        assertThat(result.getWarnings()).hasSize(1);
        ArgumentCaptor<CreateApplicationRequest> captor = ArgumentCaptor.forClass(CreateApplicationRequest.class);
        verify(applicationService).createApplication(any(), captor.capture());
        assertThat(captor.getValue().getJobUrl()).isNull();
        assertThat(savedNotes()).containsExactly("Link: " + url);
    }

    @Test
    void addsTheMissingStartOfALink() {
        assertThat(importedRow("company,role,link\nAcme,Engineer,acme.test/jobs/1\n").getJobUrl())
                .isEqualTo("https://acme.test/jobs/1");
    }

    @Test
    void keepsEverythingThatHasNoFieldOfItsOwn() {
        CreateApplicationRequest request = importedRow("""
                Company Name,Job Title,Stage,Salary,Recruiter,Notes,Job Description
                Acme,Engineer,Phone Screen,$120k,Sam Lee,"Call back, Friday",Build APIs
                """);
        assertThat(request.getStatus()).isEqualTo("INTERVIEW");
        assertThat(request.getJobDescription()).isEqualTo("Build APIs");
        assertThat(savedNotes()).containsExactly("Salary: $120k", "Recruiter: Sam Lee", "Call back, Friday", "Status: Phone Screen");
    }

    @Test
    void findsTheHeadersUnderATitle() {
        assertThat(importedRow("My job search,,\n,,\nEmployer,Position,City\nAcme,Engineer,Austin\n").getLocation())
                .isEqualTo("Austin");
    }

    static Stream<byte[]> otherTextFiles() {
        String text = "company\trole\tlocation\nAcme\tEngineer\tMontréal\n";
        return Stream.of(text.getBytes(StandardCharsets.UTF_8),
                ("\uFEFF" + text).getBytes(StandardCharsets.UTF_8),
                ("\uFEFF" + text).getBytes(StandardCharsets.UTF_16LE),
                text.replace('\t', ';').getBytes(Charset.forName("windows-1252")));
    }

    @ParameterizedTest
    @MethodSource("otherTextFiles")
    void readsOtherSeparatorsAndEncodings(byte[] content) {
        assertThat(service.importApplications(userId, file(content), null, null, null).getErrors()).isEmpty();
        ArgumentCaptor<CreateApplicationRequest> captor = ArgumentCaptor.forClass(CreateApplicationRequest.class);
        verify(applicationService).createApplication(any(), captor.capture());
        assertThat(captor.getValue().getCompany()).isEqualTo("Acme");
        assertThat(captor.getValue().getLocation()).isEqualTo("Montréal");
    }

    @Test
    void skipsWhatTheUserAlreadyHas() {
        ApplicationEntity existing = new ApplicationEntity();
        existing.setCompany("Acme");
        existing.setRole("Engineer");
        existing.setDateApplied(OffsetDateTime.of(2024, 3, 5, 0, 0, 0, 0, ZoneOffset.UTC));
        when(applications.findByUserId(userId)).thenReturn(List.of(existing));

        CsvImportResult result = importCsv("""
                company,role,date
                ACME,Engineer,2024-03-05
                Acme,Engineer,2024-09-01
                """);
        assertThat(result.getSkippedCount()).isEqualTo(1);
        assertThat(result.getSuccessCount()).isEqualTo(1);
    }

    @Test
    void theUserCanChooseWhereColumnsGo() throws Exception {
        MockMultipartFile file = file("name,what,city,state,junk\nAcme,Engineer,Austin,TX,x\n".getBytes(StandardCharsets.UTF_8));
        assertThat(service.preview(file, null).columns()).extracting(ImportPreview.Column::field)
                .containsExactly(Field.NOTE, Field.NOTE, Field.LOCATION, Field.NOTE, Field.NOTE);

        service.importApplications(userId, file, null,
                List.of(Field.COMPANY, Field.ROLE, Field.LOCATION, Field.LOCATION, Field.SKIP), null);
        ArgumentCaptor<CreateApplicationRequest> captor = ArgumentCaptor.forClass(CreateApplicationRequest.class);
        verify(applicationService).createApplication(any(), captor.capture());
        assertThat(captor.getValue().getLocation()).isEqualTo("Austin, TX");
        verify(notes, never()).createNotes(any(), any(), any());
    }

    @Test
    void refusesFilesWithTooManyRows() {
        CsvImportResult result = importCsv("company,role\n" + "Acme,Engineer\n".repeat(5001));
        assertThat(result.getErrors()).singleElement().extracting(ImportError::getMessage).asString().contains("5000 rows");
        verify(applicationService, never()).createApplication(any(), any());
    }

    /** The parts of an Excel file that matter: two sheets, a real date, a checkbox and a link behind a cell. */
    private static byte[] excel() throws IOException {
        String ns = "xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\""
                + " xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"";
        String rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/";
        String rels = "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">";
        Map<String, String> parts = new LinkedHashMap<>();
        parts.put("[Content_Types].xml", "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                + "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>"
                + "<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>"
                + "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>"
                + "<Override PartName=\"/xl/worksheets/sheet2.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/></Types>");
        parts.put("_rels/.rels", rels + "<Relationship Id=\"rId1\" Type=\"" + rel + "officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>");
        parts.put("xl/workbook.xml", "<workbook " + ns + "><sheets><sheet name=\"Ideas\" sheetId=\"1\" r:id=\"rId1\"/>"
                + "<sheet name=\"Applications\" sheetId=\"2\" r:id=\"rId2\"/></sheets></workbook>");
        parts.put("xl/_rels/workbook.xml.rels", rels
                + "<Relationship Id=\"rId1\" Type=\"" + rel + "worksheet\" Target=\"worksheets/sheet1.xml\"/>"
                + "<Relationship Id=\"rId2\" Type=\"" + rel + "worksheet\" Target=\"worksheets/sheet2.xml\"/>"
                + "<Relationship Id=\"rId3\" Type=\"" + rel + "styles\" Target=\"styles.xml\"/></Relationships>");
        parts.put("xl/styles.xml", "<styleSheet " + ns + "><cellXfs count=\"2\"><xf numFmtId=\"0\"/><xf numFmtId=\"14\"/></cellXfs></styleSheet>");
        parts.put("xl/worksheets/sheet1.xml", "<worksheet " + ns + "><sheetData><row r=\"1\">" + text("A1", "Learn Go")
                + "</row></sheetData></worksheet>");
        parts.put("xl/worksheets/sheet2.xml", "<worksheet " + ns + "><sheetData><row r=\"1\">" + text("A1", "Company")
                + text("B1", "Role") + text("C1", "Date") + text("D1", "Referral") + text("E1", "Pay") + text("F1", "Follow up") + "</row><row r=\"3\">"
                + text("A3", "Acme") + text("B3", "Engineer") + "<c r=\"C3\" s=\"1\"><v>45356</v></c>"
                + "<c r=\"D3\" t=\"b\"><v>1</v></c><c r=\"E3\"><v>42.5</v></c>"
                + "<c r=\"F3\" s=\"1\"><f>DATE(2024,3,6)</f><v>45357</v></c></row></sheetData>"
                + "<hyperlinks><hyperlink ref=\"B3\" r:id=\"rId1\"/></hyperlinks></worksheet>");
        parts.put("xl/worksheets/_rels/sheet2.xml.rels", rels + "<Relationship Id=\"rId1\" Type=\"" + rel
                + "hyperlink\" Target=\"https://acme.test/jobs/1\" TargetMode=\"External\"/></Relationships>");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, String> part : parts.entrySet()) {
                zip.putNextEntry(new ZipEntry(part.getKey()));
                zip.write(part.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
        return bytes.toByteArray();
    }

    private static String text(String cell, String text) {
        return "<c r=\"" + cell + "\" t=\"inlineStr\"><is><t>" + text + "</t></is></c>";
    }

    @Test
    void readsExcelFiles() throws Exception {
        ImportPreview preview = service.preview(file(excel()), null);
        assertThat(preview.sheets()).containsExactly("Ideas", "Applications");
        assertThat(preview.sheet()).isEqualTo(1); // The one that looks like applications
        assertThat(preview.rowCount()).isEqualTo(1);

        CsvImportResult result = service.importApplications(userId, file(excel()), null, null, null);
        assertThat(result.getErrors()).isEmpty();
        ArgumentCaptor<CreateApplicationRequest> captor = ArgumentCaptor.forClass(CreateApplicationRequest.class);
        verify(applicationService).createApplication(any(), captor.capture());
        assertThat(captor.getValue().getDateApplied()).isEqualTo("2024-03-05T00:00:00Z");
        assertThat(captor.getValue().getJobUrl()).isEqualTo("https://acme.test/jobs/1");
        assertThat(savedNotes()).containsExactly("Referral: Yes", "Pay: 42.5", "Follow up: 2024-03-06");
    }

    @Test
    void refusesAnExcelFileThatUnpacksToSomethingHuge() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("xl/sharedStrings.xml"));
            byte[] megabyte = new byte[1024 * 1024];
            for (int i = 0; i < 61; i++) {
                zip.write(megabyte);
            }
        }
        assertThatThrownBy(() -> service.preview(file(bytes.toByteArray()), null))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("too large");
    }

    @Test
    void aRowMissingItsRoleCanBeFilledInAndOnlyThatRowIsImported() {
        String csv = "company,role\nAcme,Engineer\nGlobex,\n,Analyst\n";
        assertThat(importCsv(csv).getErrors()).extracting(ImportError::getRowNumber, ImportError::isFixable,
                ImportError::getCompany, ImportError::getRole).containsExactly(
                        org.assertj.core.groups.Tuple.tuple(3, true, "Globex", null),
                        org.assertj.core.groups.Tuple.tuple(4, true, null, "Analyst"));

        org.mockito.Mockito.clearInvocations(applicationService);
        CsvImportResult result = service.importApplications(userId, file(csv.getBytes(StandardCharsets.UTF_8)), null, null,
                java.util.Map.of(3, new CsvImportService.Fix("Ignored", " Designer ")));

        assertThat(result.getSuccessCount()).isEqualTo(1);
        assertThat(result.getErrors()).isEmpty();
        ArgumentCaptor<CreateApplicationRequest> saved = ArgumentCaptor.forClass(CreateApplicationRequest.class);
        verify(applicationService).createApplication(eq(userId), saved.capture());
        assertThat(saved.getValue().getCompany()).isEqualTo("Globex");
        assertThat(saved.getValue().getRole()).isEqualTo("Designer");
    }
}
