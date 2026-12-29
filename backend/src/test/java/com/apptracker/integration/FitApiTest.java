package com.apptracker.integration;

import com.apptracker.model.ApplicationEntity;
import com.apptracker.model.User;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.exception.InternalServerException;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

import java.time.LocalDate;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Resume matching with a fake Gemini, so everything around the model is real, including reading its JSON. */
@ExtendWith(OutputCaptureExtension.class)
class FitApiTest extends IntegrationTestBase {

    private static final String RESUME = "Jane Doe\n• Built payment APIs in Java,\n  serving 2M users\n• Led a team of 3";

    @Autowired JdbcTemplate jdbc;
    @MockBean(name = "fitChatModel") ChatModel gemini;

    private User user;
    private String app;

    @BeforeEach
    void setUp() {
        user = verifiedUser();
        app = "/api/apps/" + applicationOwnedBy(user).getId();
        when(gemini.supportedCapabilities()).thenReturn(Set.of(Capability.RESPONSE_FORMAT_JSON_SCHEMA));
        when(gemini.chat(any(ChatRequest.class))).thenReturn(answer("""
                {"matches": [
                   {"requirement": "Java", "lines": [2]},
                   {"requirement": "Kubernetes", "lines": [12]},
                   {"requirement": "Python", "lines": [3]}],
                 "gaps": ["Kafka"],
                 "optionalGaps": ["Go"],
                 "rewrites": [
                   {"lines": [3], "suggestion": "Led 3 engineers", "reason": "Clearer."},
                   {"lines": [2], "suggestion": "Built payment APIs in Java on AWS", "reason": "Cloud."},
                   {"lines": [9], "suggestion": "Won two awards", "reason": "Invented."}]}
                """), answer("""
                {"matches": [{"number": 1, "shown": true, "reason": "You built payment APIs in Java."}, {"number": 3, "shown": false, "reason": "This shows leading, not Python."}], "rewrites": [2], "summary": "A good fit."}"""));
    }

    private static ChatResponse answer(String text) {
        return ChatResponse.builder().aiMessage(AiMessage.from(text)).build();
    }

    private ResultActions saveResume(String text) throws Exception {
        return mvc.perform(withJson(as(user, put("/api/resume")), Map.of("content", text)));
    }

    private ResultActions saveDescription(String text) throws Exception {
        return mvc.perform(withJson(as(user, put(app + "/job-description")), Map.of("content", text)));
    }

    private ResultActions check() throws Exception {
        return mvc.perform(as(user, post(app + "/fit")));
    }

    private ResultActions fit() throws Exception {
        return mvc.perform(as(user, get(app + "/fit"))).andExpect(status().isOk());
    }

    @Test
    void savesTheMatchAndSetsAsideWhatItCannotConfirm() throws Exception {
        saveResume(RESUME).andExpect(status().isNoContent());
        saveDescription("Java, Kubernetes and Kafka").andExpect(status().isNoContent());

        check().andExpect(status().isOk());

        fit().andExpect(jsonPath("$.jobDescription").value("Java, Kubernetes and Kafka"))
                .andExpect(jsonPath("$.outdated").value(false))
                .andExpect(jsonPath("$.result.summary").value("A good fit."))
                .andExpect(jsonPath("$.result.matches.length()").value(1))
                .andExpect(jsonPath("$.result.matches[0].requirement").value("Java"))
                .andExpect(jsonPath("$.result.matches[0].reason").value("You built payment APIs in Java."))
                .andExpect(jsonPath("$.result.matches[0].evidence[0]").value("Built payment APIs in Java, serving 2M users"))
                .andExpect(jsonPath("$.result.unconfirmed[0].requirement").value("Kubernetes"))
                .andExpect(jsonPath("$.result.unconfirmed[0].reason").value(org.hamcrest.Matchers.startsWith("We couldn't find")))
                .andExpect(jsonPath("$.result.unconfirmed[1].requirement").value("Python"))
                .andExpect(jsonPath("$.result.unconfirmed[1].reason").value("This shows leading, not Python."))
                .andExpect(jsonPath("$.result.optionalGaps[0]").value("Go"))
                .andExpect(jsonPath("$.result.gaps[0]").value("Kafka"))
                .andExpect(jsonPath("$.result.rewrites.length()").value(1))
                .andExpect(jsonPath("$.result.rewrites[0].original").value("Led a team of 3"));
        mvc.perform(as(user, get("/api/agent/usage"))).andExpect(jsonPath("$.used").value(1));

        ArgumentCaptor<ChatRequest> request = ArgumentCaptor.forClass(ChatRequest.class);
        verify(gemini, times(2)).chat(request.capture());
        ChatRequest first = request.getAllValues().get(0);
        assertThat(request.getValue().messages().toString()).contains("3. Requirement: Python", "- Kubernetes")
                .doesNotContain("Requirement: Kubernetes");
        assertThat(first.messages().toString()).contains("Engineer at Acme", "Java, Kubernetes and Kafka",
                "[1] Jane Doe\n[2] • Built payment APIs in Java, serving 2M users\n[3] • Led a team of 3");
        assertThat(request.getAllValues()).allSatisfy(sent ->
                assertThat(sent.messages().get(0).toString()).contains("Today is " + LocalDate.now()));
        assertThat(first.responseFormat().type()).isEqualTo(ResponseFormatType.JSON);
        assertThat(first.responseFormat().jsonSchema()).isNotNull();
    }

    @Test
    void needsAResumeAndADescriptionBeforeCostingAMessage() throws Exception {
        check().andExpect(status().isBadRequest());
        saveResume(RESUME);
        check().andExpect(status().isBadRequest());
        saveResume(" ").andExpect(status().isBadRequest());
        saveResume("x".repeat(20001)).andExpect(status().isBadRequest());

        verify(gemini, never()).chat(any(ChatRequest.class));
        mvc.perform(as(user, get("/api/agent/usage"))).andExpect(jsonPath("$.used").value(0));
    }

    @Test
    void stopsAtTheMonthlyLimit() throws Exception {
        saveResume(RESUME);
        saveDescription("Java");
        jdbc.update("""
                INSERT INTO assistant_usage (user_id, month, messages)
                VALUES (?, date_trunc('month', now() AT TIME ZONE 'UTC'), 30)
                """, user.getId());

        check().andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("MONTHLY_LIMIT"));
        verify(gemini, never()).chat(any(ChatRequest.class));
    }

    @Test
    void anUnreadableAnswerIsNotLoggedAndStillCounts(CapturedOutput output) throws Exception {
        saveResume(RESUME);
        saveDescription("Java");
        doAnswer(call -> answer("not JSON, quoting PRIVATE-LINE")).when(gemini).chat(any(ChatRequest.class));

        check().andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("We couldn't read Gemini's answer. Please try again."));

        assertThat(output.getAll()).contains("Resume match failed: OutputParsingException").doesNotContain("PRIVATE-LINE");
        mvc.perform(as(user, get("/api/agent/usage"))).andExpect(jsonPath("$.used").value(1));
    }

    @Test
    void aBugOfOursGivesTheMessageBackAndTheLogSaysWhere(CapturedOutput output) throws Exception {
        saveResume(RESUME);
        saveDescription("Java");
        doAnswer(call -> {
            throw new IllegalStateException("quoting PRIVATE-LINE");
        }).when(gemini).chat(any(ChatRequest.class));

        check().andExpect(status().isInternalServerError());

        assertThat(output.getAll()).contains("Resume match failed: IllegalStateException", "FitService.check(FitService.java:")
                .doesNotContain("PRIVATE-LINE");
        mvc.perform(as(user, get("/api/agent/usage"))).andExpect(jsonPath("$.used").value(0));
    }

    @Test
    void aResultInAnOlderFormatIsNotShown() throws Exception {
        saveResume(RESUME);
        saveDescription("Java");
        check().andExpect(status().isOk());
        jdbc.update("UPDATE job_fits SET result = result || '{\"oldName\": []}'");
        fit().andExpect(jsonPath("$.result").isEmpty()).andExpect(jsonPath("$.outdated").value(false));

        jdbc.update("UPDATE job_fits SET result = result - 'oldName' - 'gaps'");
        fit().andExpect(jsonPath("$.result").isEmpty()).andExpect(jsonPath("$.jobDescription").value("Java"));
    }

    @Test
    void givesTheMessageBackWhenGeminiIsDown() throws Exception {
        saveResume(RESUME);
        saveDescription("Java");
        doThrow(new InternalServerException("down")).when(gemini).chat(any(ChatRequest.class));

        check().andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("didn't use a message")));

        mvc.perform(as(user, get("/api/agent/usage"))).andExpect(jsonPath("$.used").value(0));
        fit().andExpect(jsonPath("$.result").isEmpty());
    }

    @Test
    void aChangedResumeMakesTheMatchOutdatedAndAChangedDescriptionClearsIt() throws Exception {
        saveResume(RESUME);
        saveDescription("Java");
        check();

        saveResume(RESUME);
        fit().andExpect(jsonPath("$.outdated").value(false));
        saveResume(RESUME + "\nKafka");
        fit().andExpect(jsonPath("$.outdated").value(true)).andExpect(jsonPath("$.result.summary").exists());

        saveDescription("Python");
        fit().andExpect(jsonPath("$.outdated").value(false)).andExpect(jsonPath("$.result").isEmpty());
    }

    @Test
    void saysSoWhenTheDescriptionChangesDuringTheCheck() throws Exception {
        saveResume(RESUME);
        saveDescription("Java");
        doAnswer(call -> {
            // Straight to the database, as another server could. This one refuses while a check runs.
            jdbc.update("UPDATE job_fits SET job_description = 'Python'");
            return answer("{\"gaps\": [\"Java\"]}");
        }).when(gemini).chat(any(ChatRequest.class));

        check().andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("changed while we were checking")));

        fit().andExpect(jsonPath("$.result").isEmpty()).andExpect(jsonPath("$.jobDescription").value("Python"));
    }

    @Test
    void nothingThatWouldWasteARunningCheckIsAllowed() throws Exception {
        saveResume(RESUME);
        saveDescription("Java");
        doAnswer(call -> {
            saveDescription("Python").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("still being checked")));
            mvc.perform(as(user, delete("/api/resume"))).andExpect(status().isBadRequest());
            check().andExpect(status().isBadRequest());
            mvc.perform(as(verifiedUser(), delete("/api/resume"))).andExpect(status().isNoContent());
            return answer("{\"gaps\": [\"Kafka\", null], \"matches\": [null]}");
        }).when(gemini).chat(any(ChatRequest.class));

        check().andExpect(status().isOk()).andExpect(jsonPath("$.result.gaps[0]").value("Kafka"));

        mvc.perform(as(user, get("/api/agent/usage"))).andExpect(jsonPath("$.used").value(1));
        saveDescription("Python").andExpect(status().isNoContent());
        mvc.perform(as(user, delete("/api/resume"))).andExpect(status().isNoContent());
    }

    @Test
    void deletingTheResumeDeletesTheMatchesThatQuoteIt() throws Exception {
        saveResume(RESUME);
        saveDescription("Java");
        check();

        mvc.perform(as(user, delete("/api/resume"))).andExpect(status().isNoContent());

        mvc.perform(as(user, get("/api/resume"))).andExpect(jsonPath("$.content").value(""));
        fit().andExpect(jsonPath("$.result").isEmpty()).andExpect(jsonPath("$.jobDescription").value("Java"));
    }

    @Test
    void keepsTheDescriptionFromANewApplicationWhenItIsEdited() throws Exception {
        String created = mvc.perform(withJson(as(user, post("/api/apps")),
                Map.of("company", "Globex", "role", "Engineer", "jobDescription", "Imported text")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        app = "/api/apps/" + json.readTree(created).get("id").asText();

        mvc.perform(withJson(as(user, put(app)), Map.of("company", "Globex", "role", "Senior Engineer")))
                .andExpect(status().isOk());

        fit().andExpect(jsonPath("$.jobDescription").value("Imported text"));
    }

    @Test
    void cannotReachAnotherUsersMatchOrResume() throws Exception {
        saveResume(RESUME);
        saveDescription("Java");
        User attacker = verifiedUser();

        mvc.perform(as(attacker, get(app + "/fit"))).andExpect(status().isForbidden());
        mvc.perform(as(attacker, post(app + "/fit"))).andExpect(status().isForbidden());
        mvc.perform(withJson(as(attacker, put(app + "/job-description")), Map.of("content", "Hacked")))
                .andExpect(status().isForbidden());
        mvc.perform(as(attacker, get("/api/resume"))).andExpect(jsonPath("$.content").value(""));
        mvc.perform(as(attacker, delete("/api/resume"))).andExpect(status().isNoContent());

        fit().andExpect(jsonPath("$.jobDescription").value("Java"));
        mvc.perform(as(user, get("/api/resume"))).andExpect(jsonPath("$.content").value(RESUME));
    }

    @Test
    void deletingTheUserDeletesTheResumeAndMatches() throws Exception {
        saveResume(RESUME);
        saveDescription("Java");

        users.deleteById(user.getId());

        assertThat(jdbc.queryForObject("SELECT count(*) FROM resumes WHERE user_id = ?", Integer.class, user.getId()))
                .isZero();
        ApplicationEntity none = applications.findAll().stream()
                .filter(a -> a.getUserId().equals(user.getId())).findAny().orElse(null);
        assertThat(none).isNull();
    }
}
