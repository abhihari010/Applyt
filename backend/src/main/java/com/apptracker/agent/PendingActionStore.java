package com.apptracker.agent;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.apptracker.exception.ResourceNotFoundException;

@Component
public class PendingActionStore {

    static final Duration TTL = Duration.ofMinutes(15);

    private final JdbcClient jdbc;

    public PendingActionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public PendingAction add(UUID userId, PendingAction.Type type, UUID applicationId, String summary,
            String status, String content, OffsetDateTime remindAt) {
        // Postgres keeps microseconds.
        Instant expiresAt = Instant.now().plus(TTL).truncatedTo(ChronoUnit.MICROS);
        PendingAction action = new PendingAction(UUID.randomUUID(), userId, type, applicationId, summary,
                status, content, remindAt, expiresAt);
        jdbc.sql("""
                INSERT INTO pending_actions
                  (id, user_id, application_id, type, summary, status, content, remind_at, expires_at)
                VALUES (:id, :userId, :applicationId, :type, :summary, :status, :content, :remindAt, :expiresAt)
                """)
                .param("id", action.id())
                .param("userId", userId)
                .param("applicationId", applicationId)
                .param("type", type.name())
                .param("summary", summary)
                .param("status", status)
                .param("content", content)
                .param("remindAt", remindAt, java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param("expiresAt", expiresAt.atOffset(ZoneOffset.UTC))
                .update();
        return action;
    }

    /**
     * Removes and returns the user's action, so each one can be confirmed or rejected only once: a second
     * request waits for the first one's transaction, then finds nothing.
     */
    public PendingAction take(UUID userId, UUID actionId) {
        return jdbc.sql("""
                DELETE FROM pending_actions
                WHERE id = :id AND user_id = :userId AND expires_at > :now
                RETURNING *
                """)
                .param("id", actionId)
                .param("userId", userId)
                .param("now", OffsetDateTime.now())
                .query(PendingActionStore::fromRow)
                .optional()
                // Another user's action gets the same answer as a missing one, so IDs can't be probed.
                .orElseThrow(() -> new ResourceNotFoundException("Pending action not found or expired"));
    }

    public void deleteExpired() {
        jdbc.sql("DELETE FROM pending_actions WHERE expires_at < :now").param("now", OffsetDateTime.now()).update();
    }

    private static PendingAction fromRow(ResultSet row, int rowNumber) throws SQLException {
        return new PendingAction(
                row.getObject("id", UUID.class),
                row.getObject("user_id", UUID.class),
                PendingAction.Type.valueOf(row.getString("type")),
                row.getObject("application_id", UUID.class),
                row.getString("summary"),
                row.getString("status"),
                row.getString("content"),
                row.getObject("remind_at", OffsetDateTime.class),
                row.getObject("expires_at", OffsetDateTime.class).toInstant());
    }
}
