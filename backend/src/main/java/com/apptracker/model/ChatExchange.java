package com.apptracker.model;

import jakarta.persistence.*;
import java.time.OffsetDateTime;
import java.util.UUID;

/** A question the user asked the assistant, and its answer. */
@Entity
@Table(name = "chat_exchanges")
public class ChatExchange {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", columnDefinition = "uuid", nullable = false)
    private UUID userId;

    @Column(name = "conversation_id", columnDefinition = "uuid", nullable = false)
    private UUID conversationId;

    @Column(nullable = false, columnDefinition = "text")
    private String question;

    @Column(nullable = false, columnDefinition = "text")
    private String answer;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    protected ChatExchange() {
    }

    public ChatExchange(UUID userId, UUID conversationId, String question, String answer) {
        this.userId = userId;
        this.conversationId = conversationId;
        this.question = question;
        this.answer = answer;
    }

    public String getQuestion() {
        return question;
    }

    public String getAnswer() {
        return answer;
    }
}
