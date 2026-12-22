package com.apptracker.service;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.apptracker.agent.Assistant;
import com.apptracker.agent.PendingAction;
import com.apptracker.agent.PendingActionStore;
import com.apptracker.dto.CreateNoteRequest;
import com.apptracker.dto.CreateReminderRequest;

import dev.langchain4j.invocation.InvocationParameters;

@Service
public class AgentService {

    public record Reply(String response, List<PendingAction> pendingActions) {
    }

    private final Assistant assistant;
    private final PendingActionStore pendingActions;
    private final ApplicationService appService;
    private final NoteService noteService;
    private final ReminderService reminderService;

    public AgentService(Assistant assistant, PendingActionStore pendingActions, ApplicationService appService,
            NoteService noteService, ReminderService reminderService) {
        this.assistant = assistant;
        this.pendingActions = pendingActions;
        this.appService = appService;
        this.noteService = noteService;
        this.reminderService = reminderService;
    }

    public Reply chat(UUID userId, String userMessage, ZoneId zone) {
        // The write tools add what they propose here, so the reply can carry the Confirm buttons.
        List<PendingAction> proposed = new ArrayList<>();
        InvocationParameters params = InvocationParameters.from(Map.of(
                "userId", userId,
                "proposedActions", proposed));
        // The model needs today's date, in the user's zone, to turn "next Monday" into a reminder time.
        String now = ZonedDateTime.now(zone).truncatedTo(ChronoUnit.MINUTES)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        String response = assistant.chat(userMessage, now, params);
        return new Reply(response, proposed);
    }

    /** Runs a pending action. The services check ownership of the application again. */
    public Object confirm(UUID userId, UUID actionId) {
        PendingAction action = pendingActions.take(userId, actionId);
        return switch (action.type()) {
            case UPDATE_STATUS -> appService.updateStatus(userId, action.applicationId(), action.status());
            case ADD_NOTE -> {
                CreateNoteRequest request = new CreateNoteRequest();
                request.setContent(action.content());
                yield noteService.createNote(userId, action.applicationId(), request);
            }
            case CREATE_REMINDER -> {
                CreateReminderRequest request = new CreateReminderRequest();
                request.setRemindAt(action.remindAt());
                request.setMessage(action.content());
                yield reminderService.createReminder(userId, action.applicationId(), request);
            }
        };
    }

    public void reject(UUID userId, UUID actionId) {
        pendingActions.take(userId, actionId);
    }
}
