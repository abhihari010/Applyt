package com.apptracker.repository;

import com.apptracker.model.ChatExchange;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Repository
public interface ChatExchangeRepository extends JpaRepository<ChatExchange, Long> {
    /** Newest first. */
    List<ChatExchange> findTop10ByUserIdAndConversationIdOrderByIdDesc(UUID userId, UUID conversationId);

    @Modifying
    @Query("DELETE FROM ChatExchange e WHERE e.createdAt < :cutoff")
    void deleteOlderThan(@Param("cutoff") OffsetDateTime cutoff);
}
