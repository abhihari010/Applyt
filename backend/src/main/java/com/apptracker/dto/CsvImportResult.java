package com.apptracker.dto;

import java.util.ArrayList;
import java.util.List;

public class CsvImportResult {
    // Result class
    private List<ApplicationDTO> successfulImports = new ArrayList<>();
    private List<ImportError> errors = new ArrayList<>();

    private final List<ImportError> warnings = new ArrayList<>();
    private int skippedCount;

    /** The row was saved, but something in it needs a look. */
    public void addWarning(int rowNumber, String message) {
        warnings.add(new ImportError(rowNumber, message));
    }

    public List<ImportError> getWarnings() {
        return warnings;
    }

    /** The user already has this one. */
    public void addSkipped() {
        skippedCount++;
    }

    public int getSkippedCount() {
        return skippedCount;
    }

    public void addSuccess(ApplicationDTO app) {
        successfulImports.add(app);
    }

    public void addError(int rowNumber, String message) {
        errors.add(new ImportError(rowNumber, message));
    }

    public void addFixableError(int rowNumber, String message, String company, String role) {
        errors.add(new ImportError(rowNumber, message, company, role));
    }

    public List<ApplicationDTO> getSuccessfulImports() {
        return successfulImports;
    }

    public List<ImportError> getErrors() {
        return errors;
    }

    public int getSuccessCount() {
        return successfulImports.size();
    }

    public int getErrorCount() {
        return errors.size();
    }

    public int getTotalProcessed() {
        return successfulImports.size() + errors.size() + skippedCount;
    }

}
