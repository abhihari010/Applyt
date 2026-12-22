package com.apptracker.agent;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * A change the agent proposed but has not made. It runs only when the user confirms it.
 * Only the fields its type needs are set; the rest are null.
 */
public record PendingAction(
        UUID id,
        @JsonIgnore UUID userId,
        Type type,
        UUID applicationId,
        String summary, // what the user is asked to confirm, written by the server, not the model
        String status, // UPDATE_STATUS
        String content, // ADD_NOTE: the note; CREATE_REMINDER: the reminder message
        OffsetDateTime remindAt, // CREATE_REMINDER
        Instant expiresAt) {

    public enum Type {
        UPDATE_STATUS, ADD_NOTE, CREATE_REMINDER
    }
}
