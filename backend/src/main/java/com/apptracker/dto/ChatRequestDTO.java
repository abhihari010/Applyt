package com.apptracker.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public class ChatRequestDTO {
    @NotBlank(message = "User message is required")
    @Size(max = 2000, message = "User message must not exceed 2000 characters")
    private String userMessage;

    public ChatRequestDTO() {
    }

    public ChatRequestDTO(String userMessage) {
        this.userMessage = userMessage;
    }

    public String getUserMessage() {
        return userMessage;
    }

    public void setUserMessage(String userMessage) {
        this.userMessage = userMessage;
    }
}
