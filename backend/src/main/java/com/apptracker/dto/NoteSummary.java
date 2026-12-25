package com.apptracker.dto;

import com.apptracker.model.Note;

public record NoteSummary(
        String content,
        String createdAt) {

    public static NoteSummary from(Note dto) {
        return new NoteSummary(
                dto.getContent(),
                dto.getCreatedAt() == null ? null : dto.getCreatedAt().toLocalDate().toString());
    }
}
