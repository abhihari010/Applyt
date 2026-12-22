package com.apptracker.service;

import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.apptracker.agent.Assistant;

import dev.langchain4j.invocation.InvocationParameters;

@Service
public class AgentService {

    private final Assistant assistant;

    public AgentService(Assistant assistant) {
        this.assistant = assistant;
    }

    public String chat(UUID userId, String userMessage) {
        InvocationParameters params = InvocationParameters.from(Map.of(
                "userId", userId));
        return assistant.chat(userMessage, params);

    }
}