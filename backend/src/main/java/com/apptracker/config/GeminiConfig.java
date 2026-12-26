package com.apptracker.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.apptracker.agent.AgentTools;
import com.apptracker.agent.Assistant;
import com.apptracker.exception.BadRequestException;
import com.apptracker.exception.ResourceNotFoundException;
import com.apptracker.exception.UnauthorizedException;

import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.ToolArgumentsErrorHandler;
import dev.langchain4j.service.tool.ToolErrorContext;
import dev.langchain4j.service.tool.ToolErrorHandlerResult;
import dev.langchain4j.service.tool.ToolExecutionErrorHandler;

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
                // The arguments weren't valid JSON. The model wrote them, so it can see why and try again.
                .toolArgumentsErrorHandler(ToolArgumentsErrorHandler.sendExceptionMessageToLlm())
                .toolExecutionErrorHandler(GeminiConfig::handleToolError)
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

    /** We wrote these messages, so the model may see them. Any other could hold SQL or a user's data. */
    private static ToolErrorHandlerResult handleToolError(Throwable error, ToolErrorContext context) {
        if (error instanceof BadRequestException || error instanceof ResourceNotFoundException
                || error instanceof UnauthorizedException) {
            return ToolErrorHandlerResult.text(error.getMessage());
        }
        return ToolExecutionErrorHandler.failInvocation().handle(error, context);
    }

}
