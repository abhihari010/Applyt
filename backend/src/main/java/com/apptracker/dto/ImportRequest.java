package com.apptracker.dto;

public class ImportRequest {
    private String externalSource;
    /** The job's text, pasted in because we can't read the link. */
    private String text;
    /** The user already has the other fields, so don't pay to find them. */
    private boolean descriptionOnly;

    // Getters and Setters
    public String getExternalSource() {
        return externalSource;
    }

    public void setExternalSource(String externalSource) {
        this.externalSource = externalSource;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }

    public boolean isDescriptionOnly() {
        return descriptionOnly;
    }

    public void setDescriptionOnly(boolean descriptionOnly) {
        this.descriptionOnly = descriptionOnly;
    }

}
