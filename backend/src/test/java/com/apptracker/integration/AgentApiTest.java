package com.apptracker.integration;

import com.apptracker.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

import java.net.URI;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AgentApiTest extends IntegrationTestBase {

    @Autowired JdbcTemplate jdbc;

    /** An empty message is refused after the rate limiter and before the model, so nothing calls Gemini. */
    private ResultActions chat(User user, String path) throws Exception {
        return mvc.perform(as(user, post(URI.create(path))).with(freshIp())
                .contentType(MediaType.APPLICATION_JSON).content("{\"userMessage\": \"\"}"));
    }

    @Test
    void chatNeedsAConversationId() throws Exception {
        mvc.perform(withJson(as(verifiedUser(), post("/api/agent/chat")), Map.of("userMessage", "Hi")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void theMonthlyLimitAnswers429WithAMessageForTheUser() throws Exception {
        User user = verifiedUser();
        jdbc.update("""
                INSERT INTO assistant_usage (user_id, month, messages)
                VALUES (?, date_trunc('month', now() AT TIME ZONE 'UTC'), 30)
                """, user.getId());

        mvc.perform(withJson(as(user, post("/api/agent/chat")),
                Map.of("userMessage", "Hi", "conversationId", UUID.randomUUID(), "timeZone", "UTC")))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.startsWith("You've used all 30")))
                .andExpect(jsonPath("$.code").value("MONTHLY_LIMIT"));
    }

    @Test
    void usageShowsOnlyTheUsersOwnCount() throws Exception {
        User user = verifiedUser();
        jdbc.update("""
                INSERT INTO assistant_usage (user_id, month, messages)
                VALUES (?, date_trunc('month', now() AT TIME ZONE 'UTC'), 12)
                """, user.getId());

        mvc.perform(as(user, get("/api/agent/usage"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.used").value(12)).andExpect(jsonPath("$.limit").value(30));
        mvc.perform(as(verifiedUser(), get("/api/agent/usage"))).andExpect(jsonPath("$.used").value(0));
        mvc.perform(browser(get("/api/agent/usage"))).andExpect(status().isUnauthorized());
    }

    @Test
    void chatIsLimitedPerUserWhateverTheirIp() throws Exception {
        User user = verifiedUser();
        for (int i = 0; i < 10; i++) {
            chat(user, "/api/agent/chat").andExpect(status().isBadRequest());
        }
        chat(user, "/api/agent/chat").andExpect(status().isTooManyRequests());
        chat(user, "/api/agent/cha%74").andExpect(status().isTooManyRequests());

        chat(verifiedUser(), "/api/agent/chat").andExpect(status().isBadRequest());
    }
}
