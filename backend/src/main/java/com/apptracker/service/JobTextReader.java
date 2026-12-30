package com.apptracker.service;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.apptracker.agent.JobReader;
import com.apptracker.agent.JobReader.Facts;

/** Has Gemini read a job, up to a daily limit. An import still works without it, so this never fails. */
@Component
public class JobTextReader {
    private static final Logger logger = LoggerFactory.getLogger(JobTextReader.class);
    /** The facts are near the top, and this keeps the cost of one import small. */
    private static final int MAX_SENT = 10000;
    private static final int MAX_FACT = 255; // The database's limit

    private final JdbcClient jdbc;
    private final JobReader reader;
    private final int dailyLimit;

    public JobTextReader(JdbcClient jdbc, JobReader reader, @Value("${app.import.daily-ai-reads}") int dailyLimit) {
        this.jdbc = jdbc;
        this.reader = reader;
        this.dailyLimit = dailyLimit;
    }

    /** What the text says. Anything it doesn't say, or that Gemini couldn't tell us, is blank. Empty at the daily limit. */
    public Optional<Facts> read(UUID userId, String text) {
        if (text.length() < 20) {
            return Optional.of(Facts.NONE);
        }
        if (!count(userId)) {
            return Optional.empty();
        }
        String sent = text.length() > MAX_SENT ? text.substring(0, MAX_SENT) : text;
        try {
            Facts facts = reader.read(sent);
            // Rarely, Gemini keeps copying the text past the end of an answer, and leaves another one out.
            if (facts != null && Stream.of(facts.company(), facts.role(), facts.location())
                    .anyMatch(answer -> !firstLine(answer).equals(Objects.toString(answer, "").strip()))) {
                facts = reader.read(sent);
            }
            return Optional.of(checked(facts, sent));
        } catch (RuntimeException e) {
            // Only the type: the message can quote what the user pasted.
            logger.warn("Reading a job failed: {}", e.getClass().getSimpleName());
            return Optional.of(Facts.NONE);
        }
    }

    /** One statement checks and counts, so imports at the same moment can't pass the limit together. */
    private boolean count(UUID userId) {
        return jdbc.sql("""
                INSERT INTO import_usage AS usage (user_id, day, imports)
                SELECT :userId, :today, 1 WHERE :limit > 0
                ON CONFLICT (user_id) DO UPDATE SET day = EXCLUDED.day,
                    imports = CASE WHEN usage.day = EXCLUDED.day THEN usage.imports + 1 ELSE 1 END
                WHERE usage.day <> EXCLUDED.day OR usage.imports < :limit
                """)
                .param("userId", userId)
                .param("today", LocalDate.now(ZoneOffset.UTC))
                .param("limit", dailyLimit)
                .update() > 0;
    }

    /** Drops any answer that isn't in the text, so a made-up one can't reach the form. */
    static Facts checked(Facts facts, String text) {
        if (facts == null) {
            return Facts.NONE;
        }
        String source = letters(text);
        String company = firstLine(facts.company());
        String role = firstLine(facts.role());
        String places = Arrays.stream(firstLine(facts.location()).split(";")).map(String::trim)
                // The text may say "Texas" where the answer says "TX", so check the city.
                .filter(place -> isIn(source, place.split(",")[0])).distinct().collect(Collectors.joining("; "));
        return new Facts(isIn(source, company) ? company : "", isIn(source, role) ? role : "",
                places.length() > MAX_FACT ? places.substring(0, places.lastIndexOf(';', MAX_FACT) + 1)
                        .replaceFirst(";$", "") : places);
    }

    private static boolean isIn(String source, String answer) {
        return answer.length() <= MAX_FACT && !letters(answer).isEmpty()
                && source.contains(letters(answer));
    }

    private static String firstLine(String answer) {
        return answer == null ? "" : answer.strip().lines().findFirst().orElse("").strip();
    }

    private static String letters(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }
}
