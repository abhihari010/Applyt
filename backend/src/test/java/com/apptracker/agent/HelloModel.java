package com.apptracker.agent;

import java.util.ArrayList;
import java.util.List;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;

public class HelloModel {
    private static final String GEMINI_API_KEY = System.getenv("GEMINI_API_KEY");

    public static String getFakeAnalytics() {
        return """
                {"statusCounts": {"APPLIED": 12, "INTERVIEW": 3, "REJECTED": 5}}
                """;
    }

    public static void main(String[] args) {
        if (GEMINI_API_KEY == null || GEMINI_API_KEY.isEmpty()) {
            throw new IllegalStateException("Please set the GEMINI_API_KEY environment variable.");
        }
        ChatModel gemini = GoogleAiGeminiChatModel.builder()
                .apiKey(GEMINI_API_KEY)
                .modelName("gemini-3.8-flash")
                .returnThinking(true)
                .sendThinking(true)
                .build();

        SystemMessage systemMessage = SystemMessage.from("You are a job search assistant. Answer in one sentence.");
        UserMessage userMessage = UserMessage.from("Hows my job search going?");

        ToolSpecification toolSpecification = ToolSpecification.builder()
                .name("getFakeAnalytics")
                .description(
                        "Returns analytics data about job applications for a user."
                                + " Call this tool when a user asks about their job search progress.")
                .build();

        List<ChatMessage> messages = new ArrayList<ChatMessage>();
        messages.add(systemMessage);
        messages.add(userMessage);

        for (int i = 0; i < 5; i++) {
            ChatRequest chatRequest = ChatRequest.builder()
                    .messages(messages)
                    .toolSpecifications(List.of(toolSpecification))
                    .build();
            AiMessage response = gemini.chat(chatRequest).aiMessage();
            if (!(response.hasToolExecutionRequests())) {
                System.out.println(response.text());
                return;
            }
            messages.add(response);
            for (ToolExecutionRequest req : response.toolExecutionRequests()) {
                if (req.name().equals("getFakeAnalytics")) {
                    String toolResponse = HelloModel.getFakeAnalytics();
                    System.out.println("Tool response: " + toolResponse);
                    ToolExecutionResultMessage toolExecutionResultMessage = ToolExecutionResultMessage.from(req,
                            toolResponse);
                    messages.add(toolExecutionResultMessage);

                } else {
                    System.out.println("Unknown tool requested: " + req.name());
                    ToolExecutionResultMessage toolExecutionResultMessage = ToolExecutionResultMessage.from(req,
                            "Unknown tool requested: " + req.name());
                    messages.add(toolExecutionResultMessage);
                }
            }
        }
        System.out.println("Stopped: no answer after 5 rounds.");
    }

}
