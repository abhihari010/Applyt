package com.apptracker.dto;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZoneOffset;

import com.apptracker.exception.BadRequestException;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public class ChatRequestDTO {
    @NotBlank(message = "User message is required")
    @Size(max = 2000, message = "User message must not exceed 2000 characters")
    private String userMessage;

    // The browser's IANA zone, e.g. America/New_York, from Intl.DateTimeFormat().resolvedOptions().timeZone.
    @Size(max = 64, message = "Time zone must not exceed 64 characters")
    private String timeZone;

    public ChatRequestDTO() {
    }

    public ChatRequestDTO(String userMessage) {
        this.userMessage = userMessage;
    }

    public String getUserMessage() {
        return userMessage;
    }

    public void setUserMessage(String userMessage) {
        this.userMessage = userMessage;
    }

    public String getTimeZone() {
        return timeZone;
    }

    public void setTimeZone(String timeZone) {
        this.timeZone = timeZone;
    }

    /** The user's zone, UTC when the client sent none. */
    public ZoneId zoneId() {
        if (timeZone == null || timeZone.isBlank()) {
            return ZoneOffset.UTC;
        }
        try {
            return ZoneId.of(timeZone);
        } catch (DateTimeException e) {
            throw new BadRequestException("Invalid time zone");
        }
    }
}
