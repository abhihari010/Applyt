package com.apptracker.integration;

import com.apptracker.model.User;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Map;
import java.util.Set;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Interview prep with a fake Gemini. FitApiTest covers what it shares with resume match. */
class PrepApiTest extends IntegrationTestBase {

    private static final String FIT = "{\"gaps\": [\"Kafka\"]}";
    private static final String PREP = """
            {"questions": [
               {"question": "How do you build APIs?", "why": "To see depth.", "lines": [2, 40], "tip": "Explain one."},
               {"question": "Have you used Kafka?", "why": "They need it.", "lines": [], "tip": "Say it's new to you."},
               {"question": " ", "lines": [2]}, null]}""";

    @MockBean(name = "fitChatModel") ChatModel gemini;

    private User user;
    private String app;

    @BeforeEach
    void setUp() throws Exception {
        user = verifiedUser();
        app = "/api/apps/" + applicationOwnedBy(user).getId();
        when(gemini.supportedCapabilities()).thenReturn(Set.of(Capability.RESPONSE_FORMAT_JSON_SCHEMA));
        answers(PREP);
    }

    private void answers(String text) {
        doAnswer(call -> ChatResponse.builder().aiMessage(AiMessage.from(text)).build())
                .when(gemini).chat(any(ChatRequest.class));
    }

    private void saveBoth() throws Exception {
        save("/api/resume", "Jane Doe\n• Built payment APIs in Java").andExpect(status().isNoContent());
        save(app + "/job-description", "Java and Kafka").andExpect(status().isNoContent());
    }

    private ResultActions save(String path, String text) throws Exception {
        return mvc.perform(withJson(as(user, put(path)), Map.of("content", text)));
    }

    private ResultActions write() throws Exception {
        return mvc.perform(as(user, post(app + "/prep")));
    }

    private ResultActions prep() throws Exception {
        return mvc.perform(as(user, get(app + "/prep"))).andExpect(status().isOk());
    }

    private void used(int messages) throws Exception {
        mvc.perform(as(user, get("/api/agent/usage"))).andExpect(jsonPath("$.used").value(messages));
    }

    @Test
    void savesQuestionsWithTheResumesOwnLines() throws Exception {
        saveBoth();
        write().andExpect(status().isOk());

        prep().andExpect(jsonPath("$.outdated").value(false))
                .andExpect(jsonPath("$.result.questions.length()").value(2))
                .andExpect(jsonPath("$.result.questions[0].story.length()").value(1))
                .andExpect(jsonPath("$.result.questions[0].story[0]").value("Built payment APIs in Java"))
                .andExpect(jsonPath("$.result.questions[1].story.length()").value(0));
        used(1);
    }

    @Test
    void needsAResumeAndADescriptionBeforeCostingAMessage() throws Exception {
        write().andExpect(status().isBadRequest());
        verify(gemini, never()).chat(any(ChatRequest.class));
        used(0);
    }

    @Test
    void anAnswerWithoutQuestionsIsNotSaved() throws Exception {
        saveBoth();
        answers("{\"questions\": []}");
        write().andExpect(status().isServiceUnavailable());
        prep().andExpect(jsonPath("$.result").isEmpty());
    }

    @Test
    void keepsItApartFromTheResumeMatch() throws Exception {
        saveBoth();
        write();
        answers(FIT);
        mvc.perform(as(user, post(app + "/fit"))).andExpect(status().isOk());
        prep().andExpect(jsonPath("$.result.questions.length()").value(2));

        // Each remembers which resume it was for.
        save("/api/resume", "Jane Doe\n• Built payment APIs in Go");
        mvc.perform(as(user, post(app + "/fit"))).andExpect(jsonPath("$.outdated").value(false));
        prep().andExpect(jsonPath("$.outdated").value(true));
    }

    @Test
    void aNewDescriptionOrADeletedResumeClearsIt() throws Exception {
        saveBoth();
        write();
        save(app + "/job-description", "Python");
        prep().andExpect(jsonPath("$.result").isEmpty()).andExpect(jsonPath("$.jobDescription").value("Python"));

        write().andExpect(status().isOk());
        mvc.perform(as(user, delete("/api/resume"))).andExpect(status().isNoContent());
        prep().andExpect(jsonPath("$.result").isEmpty());
    }

    @Test
    void waitsForARunningResumeMatch() throws Exception {
        saveBoth();
        doAnswer(call -> {
            write().andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(containsString("still working")));
            return ChatResponse.builder().aiMessage(AiMessage.from(FIT)).build();
        }).when(gemini).chat(any(ChatRequest.class));
        mvc.perform(as(user, post(app + "/fit"))).andExpect(status().isOk());
        used(1);
    }

    @Test
    void cannotReachAnotherUsersPrep() throws Exception {
        saveBoth();
        write();
        User attacker = verifiedUser();
        mvc.perform(as(attacker, get(app + "/prep"))).andExpect(status().isForbidden());
        mvc.perform(as(attacker, post(app + "/prep"))).andExpect(status().isForbidden());
    }
}
