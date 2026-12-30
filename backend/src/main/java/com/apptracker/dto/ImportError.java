package com.apptracker.dto;

public class ImportError {
    private int rowNumber;
    private String message;
    /** Set if the row only lacks a company or role, so the user can fill it in. */
    private boolean fixable;
    private String company;
    private String role;

    public ImportError(int rowNumber, String message) {
        this.rowNumber = rowNumber;
        this.message = message;
    }

    /** A row with no company or no role. */
    public ImportError(int rowNumber, String message, String company, String role) {
        this(rowNumber, message);
        this.fixable = true;
        this.company = company;
        this.role = role;
    }

    public boolean isFixable() {
        return fixable;
    }

    public String getCompany() {
        return company;
    }

    public String getRole() {
        return role;
    }

    public int getRowNumber() {
        return rowNumber;
    }

    public String getMessage() {
        return message;
    }

}
