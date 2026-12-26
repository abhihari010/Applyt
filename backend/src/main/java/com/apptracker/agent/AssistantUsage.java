package com.apptracker.agent;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.apptracker.exception.MonthlyLimitException;

/** Counts each user's messages per month, because each one costs money. The limit depends on their plan. */
@Component
public class AssistantUsage {

    private final JdbcClient jdbc;
    private final int freeLimit;
    private final int proLimit;

    public record Usage(int used, int limit) {
    }

    public AssistantUsage(JdbcClient jdbc, @Value("${app.assistant.monthly-messages}") int freeLimit,
            @Value("${app.assistant.pro-monthly-messages}") int proLimit) {
        this.jdbc = jdbc;
        this.freeLimit = freeLimit;
        this.proLimit = proLimit;
    }

    /** How many messages the user has sent this month, and how many their plan allows. */
    public Usage thisMonth(UUID userId) {
        int used = jdbc.sql("SELECT messages FROM assistant_usage WHERE user_id = :userId AND month = :month")
                .param("userId", userId)
                .param("month", currentMonth())
                .query(Integer.class)
                .optional()
                .orElse(0);
        return new Usage(used, limitFor(userId));
    }

    private int limitFor(UUID userId) {
        String plan = jdbc.sql("SELECT plan FROM users WHERE id = :userId")
                .param("userId", userId)
                .query(String.class)
                .single();
        return "PRO".equals(plan) ? proLimit : freeLimit;
    }

    private static LocalDate currentMonth() {
        return LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
    }

    /** Counts one message, or throws if the user has none left this month. */
    public void countMessage(UUID userId) {
        LocalDate month = currentMonth();
        int monthlyLimit = limitFor(userId);
        // One statement checks and counts, so messages sent at the same moment can't pass the limit together.
        int counted = jdbc.sql("""
                INSERT INTO assistant_usage AS usage (user_id, month, messages)
                SELECT :userId, :month, 1 WHERE :limit > 0
                ON CONFLICT (user_id, month) DO UPDATE SET messages = usage.messages + 1
                WHERE usage.messages < :limit
                """)
                .param("userId", userId)
                .param("month", month)
                .param("limit", monthlyLimit)
                .update();
        if (counted == 0) {
            throw new MonthlyLimitException("You've used all " + monthlyLimit
                    + " of your assistant messages for this month. You can send more from "
                    + month.plusMonths(1).format(DateTimeFormatter.ofPattern("MMMM d", Locale.ENGLISH)) + ".");
        }
    }
}
