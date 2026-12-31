package com.apptracker.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import org.hibernate.validator.constraints.URL;

public class CreateContactRequest {
    @NotBlank(message = "Contact name is required")
    private String name;

    private String title;

    @Email(message = "Email must be valid")
    private String email;

    @URL(regexp = "^$|^https?://.*", flags = Pattern.Flag.CASE_INSENSITIVE,
            message = "LinkedIn must be a valid http or https URL")
    private String linkedinUrl;

    private String phone;

    private String notes;

    // Getters and Setters
    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getLinkedinUrl() {
        return linkedinUrl;
    }

    public void setLinkedinUrl(String linkedinUrl) {
        this.linkedinUrl = linkedinUrl;
    }

    public String getPhone() {
        return phone;
    }

    public void setPhone(String phone) {
        this.phone = phone;
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }
}
