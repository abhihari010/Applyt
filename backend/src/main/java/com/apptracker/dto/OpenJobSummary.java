package com.apptracker.dto;

import java.time.OffsetDateTime;

public record OpenJobSummary(OpenJob.Type type,
        String role,
        String company,
        String jobUrl,
        String location,
        String datePosted) {
    public static OpenJobSummary from(OpenJob dto) {
        return new OpenJobSummary(
                dto.getType(),
                dto.getRole(),
                dto.getCompany(),
                dto.getJobUrl(),
                dto.getLocation(),
                dto.getDatePosted() == null ? null : dto.getDatePosted().toLocalDate().toString());
    }
}
