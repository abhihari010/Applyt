package com.apptracker.agent;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import com.apptracker.exception.ResourceNotFoundException;

// ponytail: in memory, so pending actions are lost on restart and not shared between instances.
// Move them to a table if the backend runs on more than one instance.
@Component
public class PendingActionStore {

    static final Duration TTL = Duration.ofMinutes(15);

    private final Map<UUID, PendingAction> actions = new ConcurrentHashMap<>();

    public PendingAction add(UUID userId, PendingAction.Type type, UUID applicationId, String summary,
            String status, String content, OffsetDateTime remindAt) {
        Instant now = Instant.now();
        // ponytail: sweeps the whole map on each add; fine until there are many thousands pending.
        actions.values().removeIf(a -> a.expiresAt().isBefore(now));
        PendingAction action = new PendingAction(UUID.randomUUID(), userId, type, applicationId, summary,
                status, content, remindAt, now.plus(TTL));
        actions.put(action.id(), action);
        return action;
    }

    /** Removes and returns the user's action, so each one can be confirmed or rejected only once. */
    public PendingAction take(UUID userId, UUID actionId) {
        PendingAction action = actions.get(actionId);
        // Another user's action gets the same answer as a missing one, so IDs can't be probed.
        if (action == null || !action.userId().equals(userId)
                || action.expiresAt().isBefore(Instant.now())
                || !actions.remove(actionId, action)) {
            throw new ResourceNotFoundException("Pending action not found or expired");
        }
        return action;
    }
}
