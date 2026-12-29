package com.apptracker.service;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Transactional;

import com.apptracker.agent.Assistant;
import com.apptracker.agent.AssistantUsage;
import com.apptracker.agent.PendingAction;
import com.apptracker.agent.PendingActionStore;
import com.apptracker.dto.CreateNoteRequest;
import com.apptracker.dto.CreateReminderRequest;
import com.apptracker.model.ChatExchange;
import com.apptracker.repository.ChatExchangeRepository;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.invocation.InvocationParameters;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;

@Service
public class AgentService {

    public record Reply(String response, List<PendingAction> pendingActions) {
    }

    private static final Logger logger = LoggerFactory.getLogger(AgentService.class);

    /** The privacy policy states this, so change both together. */
    static final int KEEP_CHATS_DAYS = 90;

    /** With the weekday, such as "Sunday, 2026-12-27T21:51:00-05:00", so the model need not work it out. */
    private static final DateTimeFormatter NOW =
            DateTimeFormatter.ofPattern("EEEE, yyyy-MM-dd'T'HH:mm:ssxxx", Locale.ENGLISH);

    private final Assistant assistant;
    private final PendingActionStore pendingActions;
    private final ApplicationService appService;
    private final NoteService noteService;
    private final ReminderService reminderService;
    private final ChatExchangeRepository exchanges;
    private final AssistantUsage usage;

    public AgentService(Assistant assistant, PendingActionStore pendingActions, ApplicationService appService,
            NoteService noteService, ReminderService reminderService, ChatExchangeRepository exchanges,
            AssistantUsage usage) {
        this.assistant = assistant;
        this.pendingActions = pendingActions;
        this.appService = appService;
        this.noteService = noteService;
        this.reminderService = reminderService;
        this.exchanges = exchanges;
        this.usage = usage;
    }

    public Reply chat(UUID userId, String userMessage, ZoneId zone, UUID conversationId) {
        // Before the model runs, and not given back if it fails: a failed message can still cost money.
        usage.countMessage(userId);
        // The write tools add what they propose here, so the reply can carry the Confirm buttons.
        List<PendingAction> proposed = new ArrayList<>();
        InvocationParameters params = InvocationParameters.from(Map.of(
                "userId", userId,
                "proposedActions", proposed));
        // The model needs today's date, in the user's zone, to turn "next Monday" into a reminder time.
        String now = ZonedDateTime.now(zone).truncatedTo(ChronoUnit.MINUTES)
                .format(NOW);
        ChatMemory conversation = loadConversation(userId, conversationId);
        String response;
        try {
            response = assistant.chat(conversation, userMessage, now, params);
        } catch (RuntimeException e) {
            response = answerAfterFailure(e, proposed);
        } finally {
            // The database keeps the conversation. Without this the assistant would hold every one in memory.
            assistant.evictChatMemory(conversation);
        }
        // Not reached if the message failed with nothing to show, so that leaves nothing behind.
        save(userId, conversationId, userMessage, response);
        return new Reply(response, proposed);
    }

    /** Keeps proposals made before the failure, which the user could otherwise never confirm. */
    private static String answerAfterFailure(RuntimeException e, List<PendingAction> proposed) {
        // LangChain4j has no exception type for this, only the message.
        boolean outOfRounds = e.getMessage() != null && e.getMessage().contains("maxToolCallingRoundTrips");
        if (proposed.isEmpty() && !outOfRounds) {
            throw e;
        }
        // No message or stack trace: they can contain what the user wrote.
        logger.warn("Assistant stopped early: {} outOfRounds={} proposals={}", e.getClass().getSimpleName(),
                outOfRounds, proposed.size());
        return proposed.isEmpty()
                ? "I couldn't work that out. Could you try again and be more specific?"
                : "I ran into a problem before I could finish, but this is ready for you to check and confirm.";
    }

    private ChatMemory loadConversation(UUID userId, UUID conversationId) {
        // At most 10 exchanges are loaded. The rest is room for tool calls: a full window drops the oldest
        // message, which could split a tool call from the message that asked for it.
        ChatMemory conversation = MessageWindowChatMemory.builder()
                .maxMessages(100)
                .alwaysKeepSystemMessageFirst(true)
                .build();
        List<ChatExchange> newestFirst =
                exchanges.findTop10ByUserIdAndConversationIdOrderByIdDesc(userId, conversationId);
        for (int i = newestFirst.size() - 1; i >= 0; i--) {
            conversation.add(UserMessage.from(newestFirst.get(i).getQuestion()));
            conversation.add(AiMessage.from(newestFirst.get(i).getAnswer()));
        }
        return conversation;
    }

    /** Saves only the question and answer: tool results go stale, so the model should look things up again. */
    private void save(UUID userId, UUID conversationId, String question, String answer) {
        if (answer == null || answer.isBlank()) {
            return;
        }
        try {
            exchanges.save(new ChatExchange(userId, conversationId, question, answer));
        } catch (DataAccessException | TransactionException e) {
            // Forgetting one exchange is better than losing the answer and its Confirm buttons.
            // Log no message or stack trace: they can contain what the user wrote.
            logger.error("Could not save a chat exchange: {}", e.getClass().getSimpleName());
        }
    }

    @Scheduled(cron = "0 45 3 * * *")
    @Transactional
    public void deleteOldChats() {
        exchanges.deleteOlderThan(OffsetDateTime.now().minusDays(KEEP_CHATS_DAYS));
        pendingActions.deleteExpired();
    }

    /**
     * Runs a pending action. The services check ownership of the application again. Removing the action and
     * making the change are one transaction: it runs exactly once, and if it fails the user can try again.
     */
    @Transactional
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
