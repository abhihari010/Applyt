package com.apptracker.controller;

import java.util.Map;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.apptracker.dto.ChatRequestDTO;
import com.apptracker.service.AgentService;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private final AgentService agentService;

    public AgentController(AgentService agentService) {
        this.agentService = agentService;
    }

    @PostMapping("/chat")
    public ResponseEntity<Map<String, Object>> chat(@AuthenticationPrincipal UUID userId,
            @RequestBody @Valid ChatRequestDTO chatRequestDTO) {
        String userMessage = chatRequestDTO.getUserMessage();
        String response = agentService.chat(userId, userMessage);
        return ResponseEntity.ok(Map.of("response", response));

    }
}
