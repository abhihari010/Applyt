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

/** Counts each user's messages per month, because each one costs money. Each plan has its own limit and count. */
@Component
public class AssistantUsage {

    private final JdbcClient jdbc;
    private final int freeLimit;
    private final int proLimit;

    public record Usage(int used, int limit) {
    }

    /** Where a message was counted, so it can be given back even if the month or the plan has changed since. */
    public record Counted(LocalDate month, String plan) {
    }

    public AssistantUsage(JdbcClient jdbc, @Value("${app.assistant.monthly-messages}") int freeLimit,
            @Value("${app.assistant.pro-monthly-messages}") int proLimit) {
        this.jdbc = jdbc;
        this.freeLimit = freeLimit;
        this.proLimit = proLimit;
    }

    /** How many messages the user has sent this month, and how many their plan allows. */
    public Usage thisMonth(UUID userId) {
        String plan = planOf(userId);
        int used = jdbc.sql("SELECT " + countColumn(plan) + " FROM assistant_usage WHERE user_id = :userId AND month = :month")
                .param("userId", userId)
                .param("month", currentMonth())
                .query(Integer.class)
                .optional()
                .orElse(0);
        return new Usage(used, limitOf(plan));
    }

    public int limitOf(String plan) {
        return "PRO".equals(plan) ? proLimit : freeLimit;
    }

    private static String countColumn(String plan) {
        return "PRO".equals(plan) ? "pro_messages" : "messages";
    }

    private String planOf(UUID userId) {
        return jdbc.sql("SELECT plan FROM users WHERE id = :userId")
                .param("userId", userId)
                .query(String.class)
                .single();
    }

    private static LocalDate currentMonth() {
        return LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
    }

    /** Counts one message, or throws if the user has none left this month. */
    public Counted countMessage(UUID userId) {
        LocalDate month = currentMonth();
        String plan = planOf(userId);
        int monthlyLimit = limitOf(plan);
        // One statement checks and counts, so messages sent at the same moment can't pass the limit together.
        int counted = jdbc.sql("""
                INSERT INTO assistant_usage AS usage (user_id, month, messages, pro_messages)
                SELECT :userId, :month, :free, 1 - :free WHERE :limit > 0
                ON CONFLICT (user_id, month) DO UPDATE SET %1$s = usage.%1$s + 1
                WHERE usage.%1$s < :limit
                """.formatted(countColumn(plan)))
                .param("free", "PRO".equals(plan) ? 0 : 1)
                .param("userId", userId)
                .param("month", month)
                .param("limit", monthlyLimit)
                .update();
        if (counted == 0) {
            throw new MonthlyLimitException("You've used all " + monthlyLimit
                    + " of your assistant messages for this month. You can send more from "
                    + month.plusMonths(1).format(DateTimeFormatter.ofPattern("MMMM d", Locale.ENGLISH)) + ".");
        }
        return new Counted(month, plan);
    }

    public void giveBack(UUID userId, Counted counted) {
        jdbc.sql("UPDATE assistant_usage SET %1$s = %1$s - 1 WHERE user_id = :userId AND month = :month AND %1$s > 0"
                .formatted(countColumn(counted.plan())))
                .param("userId", userId)
                .param("month", counted.month())
                .update();
    }
}
