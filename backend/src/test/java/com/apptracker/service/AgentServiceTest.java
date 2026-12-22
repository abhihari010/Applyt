package com.apptracker.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import com.apptracker.agent.AgentTools;
import com.apptracker.config.GeminiConfig;
import com.apptracker.dto.ApplicationDTO;
import com.apptracker.dto.OpenJob;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;

public class AgentServiceTest {

        private final ChatModel gemini = mock(ChatModel.class);
        private final AnalyticsService analyticsService = mock(AnalyticsService.class);
        private final NoteService noteService = mock(NoteService.class);
        private final ApplicationService appService = mock(ApplicationService.class);
        private final ScheduledTaskService scheduledTaskService = mock(ScheduledTaskService.class);
        private final AgentService agentService = new AgentService(
                        new GeminiConfig().assistant(gemini,
                                        new AgentTools(appService, analyticsService, scheduledTaskService,
                                                        noteService)));

        private ChatResponse fakeToolRequest(String toolName, String arguments) {
                ToolExecutionRequest toolExecutionRequest = ToolExecutionRequest.builder()
                                .id("call-1")
                                .arguments(arguments)
                                .name(toolName)
                                .build();
                return ChatResponse.builder()
                                .aiMessage(AiMessage.from(toolExecutionRequest))
                                .build();
        }

        private ChatResponse fakeChatResult(String text) {
                AiMessage aiMessage = AiMessage.from(text);
                return ChatResponse.builder()
                                .aiMessage(aiMessage)
                                .build();
        }

        private ToolExecutionResultMessage toolResultSentToModel() {
                ArgumentCaptor<ChatRequest> chatRequestCaptor = ArgumentCaptor.forClass(ChatRequest.class);
                verify(gemini, times(2)).chat(chatRequestCaptor.capture());
                List<ChatMessage> secondMessages = chatRequestCaptor.getAllValues().get(1).messages();
                assertEquals(4, secondMessages.size());
                return assertInstanceOf(ToolExecutionResultMessage.class, secondMessages.get(3));
        }

        @Test
        void sendsQuestionRunsToolAndReturnsAnswer() {
                UUID userId = UUID.randomUUID();
                when(gemini.chat(any(ChatRequest.class))).thenReturn(fakeToolRequest("getAnalytics", "{}"),
                                fakeChatResult("You have applied to 10 jobs and received 2 offers."));
                when(analyticsService.getAnalytics(userId)).thenReturn(Map.of("total", 42));

                String answer = agentService.chat(userId, "How am I doing in my job search?");
                assertEquals("You have applied to 10 jobs and received 2 offers.", answer);
                verify(analyticsService).getAnalytics(userId);
                ToolExecutionResultMessage toolResult = toolResultSentToModel();
                assertEquals("call-1", toolResult.id());
                assertEquals("{\"total\":42}", toolResult.text());
        }

        @Test
        void stopsAfterFiveAttempts() {
                UUID userId = UUID.randomUUID();
                when(gemini.chat(any(ChatRequest.class))).thenReturn(fakeToolRequest("getAnalytics", "{}"));
                assertThrows(RuntimeException.class,
                                () -> agentService.chat(userId, "How am I doing in my job search?"));
                verify(gemini, times(6)).chat(any(ChatRequest.class));
                verify(analyticsService, times(5)).getAnalytics(userId);
        }

        @Test
        void testSearchingForApplications() {
                UUID userId = UUID.randomUUID();
                when(gemini.chat(any(ChatRequest.class))).thenReturn(
                                fakeToolRequest("searchApplications",
                                                "{\"status\": \"APPLIED\", \"query\": \"stripe\"}"),

                                fakeChatResult("You have 1 application."));
                ApplicationDTO stripe = new ApplicationDTO();
                stripe.setId(UUID.randomUUID());
                stripe.setCompany("Stripe");
                stripe.setRole("Software Engineer");
                stripe.setLocation("San Francisco");
                stripe.setStatus("APPLIED");
                stripe.setPriority("HIGH");
                when(appService.getApplications(eq(userId), eq("APPLIED"), isNull(), eq("stripe"), isNull(), isNull(), eq(false),
                                any(Pageable.class)))
                                .thenReturn(new PageImpl<>(List.of(stripe)));

                String answer = agentService.chat(userId, "List my applications.");
                assertEquals("You have 1 application.", answer);
                verify(appService).getApplications(eq(userId), eq("APPLIED"), isNull(), eq("stripe"), isNull(), isNull(),
                                eq(false),
                                any(Pageable.class));
                ToolExecutionResultMessage toolResult = toolResultSentToModel();
                assertEquals("call-1", toolResult.id());
                assertTrue(toolResult.text().contains("Stripe"), toolResult.text());
                assertTrue(toolResult.text().contains("\"total\":1"), toolResult.text());
        }

        @Test
        void testGetApplicationWithBadId() {
                UUID userId = UUID.randomUUID();
                when(gemini.chat(any(ChatRequest.class))).thenReturn(
                                fakeToolRequest("getApplication", "{\"applicationId\": \"abc\"}"),
                                fakeChatResult("Sorry, I couldn't find an application for that."));

                String answer = agentService.chat(userId, "Get me my application on stripe.");
                assertEquals("Sorry, I couldn't find an application for that.", answer);
                ToolExecutionResultMessage toolResult = toolResultSentToModel();
                assertEquals("call-1", toolResult.id());
                assertTrue(toolResult.text().contains("Invalid application ID"), toolResult.text());
                verifyNoInteractions(appService, noteService);
        }

        private List<OpenJob> fakeJobs(int count) {
                List<OpenJob> jobs = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                        OpenJob job = new OpenJob();
                        job.setCompany("Company " + i);
                        job.setRole("Software Engineer Intern");
                        job.setLocation("Remote");
                        job.setJobUrl("https://example.com/jobs/" + i);
                        jobs.add(job);
                }
                return jobs;
        }

        @Test
        void testBrowseOpenJobs() throws JsonProcessingException {
                UUID userId = UUID.randomUUID();
                List<OpenJob> jobs = fakeJobs(25);
                when(gemini.chat(any(ChatRequest.class))).thenReturn(
                                fakeToolRequest("browseOpenJobs", "{}"),
                                fakeChatResult("Here are the open jobs."));

                when(scheduledTaskService.getCachedOpenJobs()).thenReturn(jobs);
                String answer = agentService.chat(userId, "Show me some open jobs I can apply to.");
                assertEquals("Here are the open jobs.", answer);
                verify(scheduledTaskService).getCachedOpenJobs();
                ToolExecutionResultMessage toolResult = toolResultSentToModel();
                JsonNode result = new ObjectMapper().readTree(toolResult.text());
                assertEquals(20, result.get("jobs").size());
                assertEquals(25, result.get("total").asInt());
                assertEquals("Company 0", result.get("jobs").get(0).get("company").asText());

        }

        @Test
        void testBrowseOpenJobsWithFilters() throws JsonProcessingException {
                UUID userId = UUID.randomUUID();
                List<OpenJob> jobs = fakeJobs(25);
                OpenJob job = new OpenJob();
                job.setCompany("Stripe");
                job.setRole("Software Engineer");
                job.setLocation("San Francisco");
                job.setJobUrl("https://example.com/jobs/stripe");
                jobs.add(job);
                // Lowercase on purpose: the tool must match regardless of case.
                when(gemini.chat(any(ChatRequest.class))).thenReturn(
                                fakeToolRequest("browseOpenJobs",
                                                "{\"company\": \"stripe\", \"role\": \"software engineer\"}"),
                                fakeChatResult("Here are the open jobs."));

                when(scheduledTaskService.getCachedOpenJobs()).thenReturn(jobs);
                String answer = agentService.chat(userId, "Show me some open jobs at Stripe for Software Engineers.");
                assertEquals("Here are the open jobs.", answer);
                verify(scheduledTaskService).getCachedOpenJobs();
                ToolExecutionResultMessage toolResult = toolResultSentToModel();
                JsonNode result = new ObjectMapper().readTree(toolResult.text());
                assertEquals(1, result.get("jobs").size());
                assertEquals(1, result.get("total").asInt());
                assertEquals("Stripe", result.get("jobs").get(0).get("company").asText());
        }
}
