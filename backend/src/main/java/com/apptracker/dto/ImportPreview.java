package com.apptracker.dto;

import java.util.List;

/** What we found in a spreadsheet, so the user can check it before anything is saved. */
public record ImportPreview(List<String> sheets, int sheet, int rowCount, List<Column> columns) {

    /** Where a column goes. Anything that isn't one of the app's own fields becomes a note on the application. */
    public enum Field {
        COMPANY, ROLE, LOCATION, STATUS, DATE_APPLIED, PRIORITY, JOB_URL, JOB_DESCRIPTION, NOTE, SKIP
    }

    public record Column(String name, Field field, List<String> samples) {
    }
}
