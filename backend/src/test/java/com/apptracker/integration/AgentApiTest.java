package com.apptracker.integration;

import com.apptracker.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.net.URI;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AgentApiTest extends IntegrationTestBase {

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
