package com.apptracker.integration;

import com.apptracker.agent.AgentTools;
import com.apptracker.agent.AssistantUsage;
import com.apptracker.agent.PendingAction;
import com.apptracker.agent.PendingActionStore;
import com.apptracker.config.GeminiConfig;
import com.apptracker.exception.MonthlyLimitException;
import com.apptracker.exception.ResourceNotFoundException;
import com.apptracker.model.ApplicationEntity;
import com.apptracker.model.Note;
import com.apptracker.model.Reminder;
import com.apptracker.model.User;
import com.apptracker.repository.ChatExchangeRepository;
import com.apptracker.repository.NoteRepository;
import com.apptracker.repository.ReminderRepository;
import com.apptracker.service.AgentService;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The real database and tools, with a fake model. */
class AgentDatabaseTest extends IntegrationTestBase {

    @Autowired AgentTools tools;
    @Autowired ChatExchangeRepository exchanges;
    @Autowired PendingActionStore pendingActions;
    @Autowired AssistantUsage usage;
    @Autowired NoteRepository notes;
    @Autowired ReminderRepository reminders;
    @Autowired JdbcTemplate jdbc;
    // The app's own bean, so confirm runs in its transaction. Its chat would call the real Gemini.
    @Autowired AgentService confirmer;

    private final ChatModel gemini = mock(ChatModel.class);
    private final UUID conversation = UUID.randomUUID();
    private AgentService agent;
    private User user;

    @BeforeEach
    void setUp() {
        agent = newAgent();
        user = verifiedUser();
    }

    /** A new one shares nothing with the last but the database, like the app after a restart. */
    private AgentService newAgent() {
        return new AgentService(new GeminiConfig().assistant(gemini, tools), pendingActions,
                null, null, null, exchanges, usage);
    }

    private static ChatResponse answer(String text) {
        return ChatResponse.builder().aiMessage(AiMessage.from(text)).build();
    }

    private static ChatResponse toolCall() {
        return toolCall("getAnalytics", "{}");
    }

    private static ChatResponse toolCall(String name, String arguments) {
        return ChatResponse.builder().aiMessage(AiMessage.from(ToolExecutionRequest.builder()
                .id("call-1").name(name).arguments(arguments).build())).build();
    }

    /** Has the model propose a change through its real tool. */
    private PendingAction propose(String tool, ApplicationEntity app, String otherArguments) {
        when(gemini.chat(any(ChatRequest.class))).thenReturn(
                toolCall(tool, "{\"applicationId\": \"" + app.getId() + "\", " + otherArguments + "}"),
                answer("Please confirm."));
        return agent.chat(user.getId(), "Do it", ZoneOffset.UTC, conversation).pendingActions().get(0);
    }

    private ApplicationEntity.Status statusOf(ApplicationEntity app) {
        return applications.findById(app.getId()).orElseThrow().getStatus();
    }

    private void ask(User asker, String message, UUID conversationId) {
        agent.chat(asker.getId(), message, ZoneOffset.UTC, conversationId);
    }

    /** The messages of the latest model call, without the system prompt. */
    private List<ChatMessage> lastMessagesSent() {
        ArgumentCaptor<ChatRequest> requests = ArgumentCaptor.forClass(ChatRequest.class);
        verify(gemini, atLeastOnce()).chat(requests.capture());
        List<ChatMessage> messages = requests.getValue().messages();
        assertThat(messages.get(0)).isInstanceOf(SystemMessage.class);
        return messages.subList(1, messages.size());
    }

    @Test
    void remembersQuestionsAndAnswersButNotToolCallsAcrossARestart() {
        when(gemini.chat(any(ChatRequest.class)))
                .thenReturn(toolCall(), answer("Which Stripe one?"), answer("Got it."));
        ask(user, "Open my Stripe application", conversation);

        agent = newAgent();
        ask(user, "The backend one", conversation);

        assertThat(lastMessagesSent()).containsExactly(UserMessage.from("Open my Stripe application"),
                AiMessage.from("Which Stripe one?"), UserMessage.from("The backend one"));
    }

    @Test
    void conversationsAreSeparateAndAnotherUserCannotReadOne() {
        when(gemini.chat(any(ChatRequest.class))).thenReturn(answer("Hello"));
        ask(user, "My secret", conversation);

        ask(user, "Hi", UUID.randomUUID());
        assertThat(lastMessagesSent()).containsExactly(UserMessage.from("Hi"));
        ask(verifiedUser(), "Hi", conversation);
        assertThat(lastMessagesSent()).containsExactly(UserMessage.from("Hi"));
    }

    @Test
    void aFailedMessageLeavesNothingBehind() {
        when(gemini.chat(any(ChatRequest.class)))
                .thenReturn(answer("Hello"), toolCall())
                .thenThrow(new RuntimeException("Gemini is down"))
                .thenReturn(answer("Back again"));
        ask(user, "Hi", conversation);
        assertThatThrownBy(() -> ask(user, "How am I doing?", conversation)).isInstanceOf(RuntimeException.class);

        ask(user, "How am I doing?", conversation);

        assertThat(lastMessagesSent()).containsExactly(UserMessage.from("Hi"), AiMessage.from("Hello"),
                UserMessage.from("How am I doing?"));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aFailedSaveDoesNotLogWhatTheUserWrote(CapturedOutput output) {
        when(gemini.chat(any(ChatRequest.class))).thenReturn(answer("Hello"));
        // Postgres describes a broken CHECK by quoting the whole row.
        jdbc.execute("ALTER TABLE chat_exchanges ADD CONSTRAINT reject_test CHECK (question <> 'My secret') NOT VALID");
        try {
            ask(user, "My secret", conversation);
        } finally {
            jdbc.execute("ALTER TABLE chat_exchanges DROP CONSTRAINT reject_test");
        }

        // The test database prints its own server log here too. Only the app's lines matter.
        assertThat(output.toString().lines().filter(line -> !line.contains("EmbeddedPostgres")))
                .anyMatch(line -> line.contains("Could not save a chat exchange"))
                .noneMatch(line -> line.contains("My secret"));
    }

    @Test
    void sendsOnlyTheLastTenExchanges() {
        when(gemini.chat(any(ChatRequest.class))).thenReturn(answer("OK"));
        for (int i = 1; i <= 13; i++) {
            ask(user, "Message " + i, conversation);
        }

        assertThat(lastMessagesSent()).hasSize(21).startsWith(UserMessage.from("Message 3"))
                .endsWith(UserMessage.from("Message 13"));
    }

    @Test
    void deletingTheUserDeletesTheirConversations() {
        when(gemini.chat(any(ChatRequest.class))).thenReturn(answer("Hello"));
        ask(user, "Hi", conversation);
        assertThat(exchanges.findTop10ByUserIdAndConversationIdOrderByIdDesc(user.getId(), conversation)).hasSize(1);

        users.deleteById(user.getId());

        assertThat(exchanges.findTop10ByUserIdAndConversationIdOrderByIdDesc(user.getId(), conversation)).isEmpty();
    }

    @Test
    void deletesChatsAfterNinetyDaysAndExpiredActions() {
        UUID oldConversation = UUID.randomUUID();
        when(gemini.chat(any(ChatRequest.class))).thenReturn(answer("Hello"));
        ask(user, "Old", oldConversation);
        ask(user, "Recent", conversation);
        jdbc.update("UPDATE chat_exchanges SET created_at = now() - interval '91 days' WHERE conversation_id = ?",
                oldConversation);
        jdbc.update("UPDATE chat_exchanges SET created_at = now() - interval '89 days' WHERE conversation_id = ?",
                conversation);
        ApplicationEntity app = applicationOwnedBy(user);
        PendingAction expired = propose("updateStatus", app, "\"status\": \"OFFER\"");
        PendingAction current = propose("updateStatus", app, "\"status\": \"OFFER\"");
        expire(expired);

        confirmer.deleteOldChats();

        assertThat(exchanges.findTop10ByUserIdAndConversationIdOrderByIdDesc(user.getId(), oldConversation)).isEmpty();
        assertThat(exchanges.findTop10ByUserIdAndConversationIdOrderByIdDesc(user.getId(), conversation)).isNotEmpty();
        assertThat(jdbc.queryForList("SELECT id FROM pending_actions WHERE user_id = ?", UUID.class, user.getId()))
                .containsExactly(current.id());
    }

    /** Sets how many messages the user has sent in the current month, or in an earlier one. */
    private void setUsage(int monthsAgo, int messages) {
        jdbc.update("""
                INSERT INTO assistant_usage (user_id, month, messages)
                VALUES (?, date_trunc('month', now() AT TIME ZONE 'UTC') - ? * interval '1 month', ?)
                """, user.getId(), monthsAgo, messages);
    }

    @Test
    void theMonthlyLimitSurvivesARestartAndStopsBeforeTheModel() {
        when(gemini.chat(any(ChatRequest.class))).thenReturn(answer("Hello"));
        setUsage(0, 29);
        ask(user, "The 30th", conversation);

        agent = newAgent();
        assertThatThrownBy(() -> ask(user, "The 31st", conversation)).isInstanceOf(MonthlyLimitException.class)
                .hasMessageContaining("all 30 of your assistant messages");
        verify(gemini, times(1)).chat(any(ChatRequest.class));

        ask(verifiedUser(), "Someone else's first", conversation);
    }

    @Test
    void proUsersGetTheProLimit() {
        setUsage(0, 30);
        assertThat(usage.thisMonth(user.getId())).isEqualTo(new AssistantUsage.Usage(30, 30));
        assertThatThrownBy(() -> usage.countMessage(user.getId())).isInstanceOf(MonthlyLimitException.class);

        jdbc.update("UPDATE users SET plan = 'PRO' WHERE id = ?", user.getId());
        users.save(user); // Saving the profile must not reset the plan.

        // The 30 free messages don't come out of the Pro ones.
        usage.countMessage(user.getId());
        assertThat(usage.thisMonth(user.getId())).isEqualTo(new AssistantUsage.Usage(1, 300));
        jdbc.update("UPDATE assistant_usage SET pro_messages = 299 WHERE user_id = ?", user.getId());
        usage.countMessage(user.getId());
        assertThat(usage.thisMonth(user.getId())).isEqualTo(new AssistantUsage.Usage(300, 300));
        assertThatThrownBy(() -> usage.countMessage(user.getId())).isInstanceOf(MonthlyLimitException.class)
                .hasMessageContaining("all 300 of your assistant messages");
    }

    @Test
    void goingBackToFreeLeavesWhatWasLeftOfTheFreeMessages() {
        jdbc.update("UPDATE users SET plan = 'PRO' WHERE id = ?", user.getId());
        usage.countMessage(user.getId());
        jdbc.update("UPDATE assistant_usage SET messages = 10, pro_messages = 100 WHERE user_id = ?", user.getId());

        jdbc.update("UPDATE users SET plan = 'FREE' WHERE id = ?", user.getId());

        usage.countMessage(user.getId());
        assertThat(usage.thisMonth(user.getId())).isEqualTo(new AssistantUsage.Usage(11, 30));
    }

    @Test
    void lastMonthsMessagesDoNotCount() {
        when(gemini.chat(any(ChatRequest.class))).thenReturn(answer("Hello"));
        setUsage(1, 30);

        ask(user, "Hi", conversation);
    }

    @Test
    void messagesSentAtTheSameMomentCannotPassTheLimit() throws Exception {
        setUsage(0, 28);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        int counted = 0;
        try {
            List<Callable<Object>> messages = Collections.nCopies(4, () -> {
                usage.countMessage(user.getId());
                return null;
            });
            for (Future<Object> message : pool.invokeAll(messages)) {
                try {
                    message.get();
                    counted++;
                } catch (ExecutionException e) {
                    assertThat(e.getCause()).isInstanceOf(MonthlyLimitException.class);
                }
            }
        } finally {
            pool.shutdown();
        }
        assertThat(counted).isEqualTo(2);
    }

    private void expire(PendingAction action) {
        jdbc.update("UPDATE pending_actions SET expires_at = now() - interval '1 second' WHERE id = ?", action.id());
    }

    private void assertGone(UUID userId, PendingAction action) {
        assertThatThrownBy(() -> confirmer.confirm(userId, action.id())).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void confirmRunsTheActionOnce() {
        ApplicationEntity app = applicationOwnedBy(user);
        ApplicationEntity.Status before = statusOf(app);
        PendingAction action = propose("updateStatus", app, "\"status\": \"INTERVIEW\"");
        assertThat(statusOf(app)).isEqualTo(before);

        confirmer.confirm(user.getId(), action.id());

        assertThat(statusOf(app)).isEqualTo(ApplicationEntity.Status.INTERVIEW);
        assertGone(user.getId(), action);
    }

    @Test
    void confirmsAtTheSameMomentRunOnce() throws Exception {
        ApplicationEntity app = applicationOwnedBy(user);
        PendingAction action = propose("addNote", app, "\"content\": \"Recruiter is Sam\"");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Object>> clicks =
                    Collections.nCopies(4, () -> confirmer.confirm(user.getId(), action.id()));
            int succeeded = 0;
            for (Future<Object> click : pool.invokeAll(clicks)) {
                try {
                    click.get();
                    succeeded++;
                } catch (ExecutionException e) {
                    assertThat(e.getCause()).isInstanceOf(ResourceNotFoundException.class);
                }
            }
            assertThat(succeeded).isEqualTo(1);
        } finally {
            pool.shutdown();
        }
        assertThat(notes.findByApplicationIdOrderByCreatedAtDesc(app.getId())).extracting(Note::getContent)
                .containsExactly("Recruiter is Sam");
    }

    @Test
    void anActionThatFailsCanBeTriedAgain() {
        ApplicationEntity app = applicationOwnedBy(user);
        PendingAction action = propose("updateStatus", app, "\"status\": \"OFFER\"");
        jdbc.update("UPDATE pending_actions SET status = 'BROKEN' WHERE id = ?", action.id());
        assertThatThrownBy(() -> confirmer.confirm(user.getId(), action.id()))
                .isInstanceOf(IllegalArgumentException.class);
        jdbc.update("UPDATE pending_actions SET status = 'OFFER' WHERE id = ?", action.id());

        confirmer.confirm(user.getId(), action.id());

        assertThat(statusOf(app)).isEqualTo(ApplicationEntity.Status.OFFER);
    }

    @Test
    void anotherUserCannotConfirmOrRejectTheAction() {
        ApplicationEntity app = applicationOwnedBy(user);
        PendingAction action = propose("updateStatus", app, "\"status\": \"INTERVIEW\"");
        UUID other = verifiedUser().getId();

        assertGone(other, action);
        assertThatThrownBy(() -> confirmer.reject(other, action.id())).isInstanceOf(ResourceNotFoundException.class);

        // The owner still can.
        confirmer.confirm(user.getId(), action.id());
        assertThat(statusOf(app)).isEqualTo(ApplicationEntity.Status.INTERVIEW);
    }

    @Test
    void rejectedOrExpiredActionsCannotBeConfirmed() {
        ApplicationEntity app = applicationOwnedBy(user);
        ApplicationEntity.Status before = statusOf(app);
        PendingAction rejected = propose("updateStatus", app, "\"status\": \"OFFER\"");
        confirmer.reject(user.getId(), rejected.id());
        PendingAction expired = propose("updateStatus", app, "\"status\": \"OFFER\"");
        expire(expired);

        assertGone(user.getId(), rejected);
        assertGone(user.getId(), expired);
        assertThat(statusOf(app)).isEqualTo(before);
    }

    @Test
    void confirmedReminderIsCreatedForTheRightTime() {
        ApplicationEntity app = applicationOwnedBy(user);
        OffsetDateTime when = OffsetDateTime.now(ZoneOffset.ofHours(-5)).plusDays(2).withNano(0);
        PendingAction action = propose("createReminder", app,
                "\"remindAt\": \"" + when + "\", \"message\": \"Follow up\"");

        confirmer.confirm(user.getId(), action.id());

        Reminder reminder = reminders.findByApplicationIdOrderByRemindAtAsc(app.getId()).get(0);
        assertThat(reminder.getRemindAt().toInstant()).isEqualTo(when.toInstant());
        assertThat(reminder.getMessage()).isEqualTo("Follow up");
    }
}
