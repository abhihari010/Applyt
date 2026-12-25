package com.apptracker.dto;

import java.util.List;

import com.apptracker.model.Note;

public record ApplicationDetail(
        String id, String company, String role, String location, String status, String priority,
        String dateApplied, String jobUrl,
        boolean archived,
        String updatedAt,
        int totalNotes, List<NoteSummary> notes) {

    public static ApplicationDetail from(ApplicationDTO dto, List<Note> notes) {
        return new ApplicationDetail(
                dto.getId().toString(),
                dto.getCompany(),
                dto.getRole(),
                dto.getLocation(),
                dto.getStatus(),
                dto.getPriority(),
                dto.getDateApplied() == null ? null : dto.getDateApplied().toLocalDate().toString(),
                dto.getJobUrl(),
                dto.isArchived(),
                dto.getUpdatedAt() == null ? null : dto.getUpdatedAt().toLocalDate().toString(),
                notes.size(),
                notes.stream().map(NoteSummary::from).toList().subList(0, Math.min(10, notes.size())));
    }

}