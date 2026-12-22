package com.apptracker.dto;

public record ApplicationSummary(
        String id, String company, String role, String location, String status, String priority,
        String dateApplied) {

    public static ApplicationSummary from(ApplicationDTO dto) {
        return new ApplicationSummary(
                dto.getId().toString(),
                dto.getCompany(),
                dto.getRole(),
                dto.getLocation(),
                dto.getStatus(),
                dto.getPriority(),
                dto.getDateApplied() == null ? null : dto.getDateApplied().toLocalDate().toString());
    }
}
