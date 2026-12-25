package com.apptracker.dto;

import java.time.OffsetDateTime;

public record OpenJobSummary(String role,
        String company,
        String jobUrl,
        String location,
        String datePosted) {
    public static OpenJobSummary from(OpenJob dto) {
        return new OpenJobSummary(
                dto.getRole(),
                dto.getCompany(),
                dto.getJobUrl(),
                dto.getLocation(),
                dto.getDatePosted() == null ? null : dto.getDatePosted().toLocalDate().toString());
    }
}
