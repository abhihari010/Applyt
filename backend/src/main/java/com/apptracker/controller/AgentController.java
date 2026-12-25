package com.apptracker.controller;

import java.util.Map;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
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
    public ResponseEntity<AgentService.Reply> chat(@AuthenticationPrincipal UUID userId,
            @RequestBody @Valid ChatRequestDTO chatRequestDTO) {
        return ResponseEntity.ok(agentService.chat(userId, chatRequestDTO.getUserMessage(),
                chatRequestDTO.zoneId(), chatRequestDTO.getConversationId()));
    }

    @PostMapping("/actions/{actionId}/confirm")
    public ResponseEntity<Map<String, Object>> confirm(@AuthenticationPrincipal UUID userId,
            @PathVariable UUID actionId) {
        return ResponseEntity.ok(Map.of("result", agentService.confirm(userId, actionId)));
    }

    @PostMapping("/actions/{actionId}/reject")
    public ResponseEntity<Void> reject(@AuthenticationPrincipal UUID userId, @PathVariable UUID actionId) {
        agentService.reject(userId, actionId);
        return ResponseEntity.noContent().build();
    }
}
