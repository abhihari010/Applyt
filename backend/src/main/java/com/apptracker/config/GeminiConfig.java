package com.apptracker.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.apptracker.agent.AgentTools;
import com.apptracker.agent.Assistant;

import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import dev.langchain4j.service.AiServices;

@Configuration
public class GeminiConfig {

    private static final Logger logger = LoggerFactory.getLogger(GeminiConfig.class);

    @Value("${gemini.api-key}")
    private String geminiApiKey;

    @Bean
    public ChatModel geminiChatModel() {
        ChatModel gemini = GoogleAiGeminiChatModel.builder()
                .apiKey(geminiApiKey)
                .modelName("gemini-3.8-flash")
                .returnThinking(true)
                .sendThinking(true)
                .build();
        return gemini;
    }

    @Bean
    public Assistant assistant(ChatModel gemini, AgentTools agentTools) {
        return AiServices.builder(Assistant.class)
                .chatModel(gemini)
                .tools(agentTools)
                // AgentService passes the memory itself, already holding the earlier messages.
                .chatMemoryProvider(conversation -> (ChatMemory) conversation)
                .maxToolCallingRoundTrips(5)
                // Never log execution.result(): it holds the user's applications and notes.
                .afterToolExecution(execution -> {
                    logger.info("Agent tool {} took {}ms failed={}", execution.request().name(),
                            execution.duration().toMillis(), execution.hasFailed());
                    // Arguments can include what the user searched for, so keep them at debug.
                    logger.debug("Agent tool {} args={}", execution.request().name(),
                            execution.request().arguments());
                })
                .build();
    }

}
