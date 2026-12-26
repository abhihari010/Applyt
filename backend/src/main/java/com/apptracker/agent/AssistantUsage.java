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

/** Counts each user's messages per month, because each one costs money. */
@Component
public class AssistantUsage {

    private final JdbcClient jdbc;
    private final int monthlyLimit;

    public AssistantUsage(JdbcClient jdbc, @Value("${app.assistant.monthly-messages}") int monthlyLimit) {
        this.jdbc = jdbc;
        this.monthlyLimit = monthlyLimit;
    }

    /** Counts one message, or throws if the user has none left this month. */
    public void countMessage(UUID userId) {
        LocalDate month = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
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
