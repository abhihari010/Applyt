package com.apptracker.controller;

import com.apptracker.dto.CsvImportResult;
import com.apptracker.dto.ImportPreview.Field;
import com.apptracker.exception.BadRequestException;
import com.apptracker.util.AppLogger;
import com.apptracker.service.CsvImportService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import com.apptracker.service.CsvImportService.Fix;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/applications/import")
public class CsvImportController {

    private final CsvImportService csvImportService;
    private final ObjectMapper json;

    public CsvImportController(CsvImportService csvImportService, ObjectMapper json) {
        this.csvImportService = csvImportService;
        this.json = json;
    }

    /** Shows how we'd read the file. Saves nothing. */
    @PostMapping("/preview")
    public ResponseEntity<?> preview(
            @RequestParam("file") MultipartFile file,
            @RequestParam(required = false) Integer sheet) {
        String problem = checkFile(file);
        if (problem != null) {
            return ResponseEntity.badRequest().body(Map.of("error", problem));
        }
        try {
            return ResponseEntity.ok(csvImportService.preview(file, sheet));
        } catch (BadRequestException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            AppLogger.error("Could not read an import file: " + e.getClass().getSimpleName());
            return ResponseEntity.badRequest().body(Map.of("error",
                    "We couldn't read this file. Try saving it as CSV and uploading that"));
        }
    }

    /**
     * @param sheet which sheet of an Excel file, counting from 0
     * @param fields where each column goes, in order, like "COMPANY,ROLE,NOTE". Goes by the headers if left out
     * @param fixes imports only these rows, by number, like {"6": {"role": "Engineer"}}
     */
    @PostMapping("/csv")
    public ResponseEntity<?> importCsv(
            @AuthenticationPrincipal UUID userId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(required = false) Integer sheet,
            @RequestParam(required = false) String fields,
            @RequestParam(required = false) String fixes) {
        String problem = checkFile(file);
        if (problem != null) {
            return ResponseEntity.badRequest().body(Map.of("error", problem));
        }
        // An unknown field is answered with a 400 by GlobalExceptionHandler.
        List<Field> chosen = fields == null ? null
                : Arrays.stream(fields.split(",")).map(Field::valueOf).toList();
        Map<Integer, Fix> fixedRows = null;
        if (fixes != null) {
            try {
                fixedRows = json.readValue(fixes, new TypeReference<>() {
                });
            } catch (JsonProcessingException e) {
                return ResponseEntity.badRequest().body(Map.of("error", "We couldn't read the rows you filled in"));
            }
        }
        CsvImportResult result = csvImportService.importApplications(userId, file, sheet, chosen, fixedRows);

        Map<String, Object> response = new HashMap<>();
        response.put("successCount", result.getSuccessCount());
        response.put("errorCount", result.getErrorCount());
        response.put("skippedCount", result.getSkippedCount());
        response.put("totalProcessed", result.getTotalProcessed());
        response.put("applications", result.getSuccessfulImports());
        response.put("errors", result.getErrors());
        response.put("warnings", result.getWarnings());

        if (result.getErrorCount() > 0 && result.getSuccessCount() == 0) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
        } else if (result.getErrorCount() > 0) {
            return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT).body(response);
        }
        return ResponseEntity.ok(response);
    }

    /** What's wrong with the file, or null. */
    private static String checkFile(MultipartFile file) {
        if (file.isEmpty()) {
            return "File is empty";
        }
        String filename = file.getOriginalFilename();
        if (filename == null || !filename.toLowerCase().matches(".*\\.(csv|tsv|txt|xlsx|xls)")) {
            return "Only CSV and Excel files are supported";
        }
        return file.getSize() > 5 * 1024 * 1024 ? "File size exceeds 5MB limit" : null;
    }
}
