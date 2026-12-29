package com.apptracker.fit;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.apptracker.agent.AssistantUsage;
import com.apptracker.dto.ApplicationDTO;
import com.apptracker.exception.BadRequestException;
import com.apptracker.exception.ModelFailedException;
import com.apptracker.service.ApplicationService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;

import dev.langchain4j.exception.LangChain4jException;
import dev.langchain4j.exception.RetriableException;

/** Compares the user's resume to a job. check has no transaction: it would hold a connection while Gemini answers. */
@Service
public class FitService {

    /** outdated: the resume has changed since the check. */
    public record JobFit(String jobDescription, CheckedFit result, boolean outdated) {
    }

    private record Resume(String content, OffsetDateTime updatedAt) {
    }

    private static final Logger logger = LoggerFactory.getLogger(FitService.class);

    private final JdbcClient jdbc;
    private final ApplicationService applications;
    private final AssistantUsage usage;
    private final FitChecker checker;
    private final ObjectMapper json;
    private final ObjectReader savedFit;
    /**
     * Applications being checked, and whose they are. What a check reads can't change until it's done, because
     * that would waste the message. ponytail: one server only. With several, the UPDATE in check still refuses
     * to save a result that no longer fits, but the message is used.
     */
    private final Map<UUID, UUID> running = new ConcurrentHashMap<>();

    public FitService(JdbcClient jdbc, ApplicationService applications, AssistantUsage usage, FitChecker checker,
            ObjectMapper json) {
        this.jdbc = jdbc;
        this.applications = applications;
        this.usage = usage;
        this.checker = checker;
        this.json = json;
        // Without these, a field renamed since the result was saved would quietly load as empty.
        this.savedFit = json.readerFor(CheckedFit.class).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES);
    }

    public String resume(UUID userId) {
        return findResume(userId).map(Resume::content).orElse("");
    }

    public void saveResume(UUID userId, String content) {
        // Saving the same text again doesn't make earlier checks out of date.
        jdbc.sql("""
                INSERT INTO resumes (user_id, content) VALUES (:userId, :content)
                ON CONFLICT (user_id) DO UPDATE SET content = EXCLUDED.content, updated_at = now()
                WHERE resumes.content <> EXCLUDED.content
                """).param("userId", userId).param("content", content.strip()).update();
    }

    /** Also deletes the results, because they quote the resume. */
    @Transactional
    public void deleteResume(UUID userId) {
        if (running.containsValue(userId)) {
            throw stillChecking();
        }
        jdbc.sql("DELETE FROM resumes WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("""
                UPDATE job_fits SET result = NULL, resume_updated_at = NULL
                WHERE application_id IN (SELECT id FROM applications WHERE user_id = :userId)
                """).param("userId", userId).update();
    }

    public void saveJobDescription(UUID userId, UUID applicationId, String jobDescription) {
        applications.getApplicationById(userId, applicationId); // Checks that it's the user's.
        if (running.containsKey(applicationId)) {
            throw stillChecking();
        }
        applications.saveJobDescription(userId, applicationId, jobDescription);
    }

    private static BadRequestException stillChecking() {
        return new BadRequestException("Your fit is still being checked. Please try again once it's done.");
    }

    public JobFit get(UUID userId, UUID applicationId) {
        applications.getApplicationById(userId, applicationId); // Checks that it's the user's.
        return jdbc.sql("""
                SELECT f.job_description, f.result, r.updated_at IS DISTINCT FROM f.resume_updated_at AS outdated
                FROM job_fits f LEFT JOIN resumes r ON r.user_id = :userId
                WHERE f.application_id = :id
                """)
                .param("userId", userId)
                .param("id", applicationId)
                .query((row, n) -> {
                    CheckedFit result = read(row.getString("result"));
                    return new JobFit(row.getString("job_description"), result,
                            result != null && row.getBoolean("outdated"));
                })
                .optional()
                .orElse(new JobFit("", null, false));
    }

    public JobFit check(UUID userId, UUID applicationId) {
        ApplicationDTO application = applications.getApplicationById(userId, applicationId);
        if (running.putIfAbsent(applicationId, userId) != null) {
            throw stillChecking();
        }
        try {
            return check(userId, application);
        } finally {
            running.remove(applicationId);
        }
    }

    private JobFit check(UUID userId, ApplicationDTO application) {
        UUID applicationId = application.getId();
        String jobDescription = get(userId, applicationId).jobDescription();
        Resume resume = findResume(userId).orElseThrow(() -> new BadRequestException("Add your resume first"));
        if (jobDescription.isBlank()) {
            throw new BadRequestException("Add the job description first");
        }
        AssistantUsage.Counted counted = usage.countMessage(userId);
        int saved;
        try {
            CheckedFit fit = checker.check(application.getRole(), application.getCompany(), jobDescription,
                    Fit.numbered(resume.content())).checkedAgainst(resume.content(), claims -> checker.review(
                            application.getRole(), application.getCompany(), jobDescription, claims));
            // Not saved if the description changed or the resume was deleted while the model was answering.
            saved = jdbc.sql("""
                    UPDATE job_fits SET result = CAST(:result AS jsonb), resume_updated_at = :resumeUpdatedAt
                    WHERE application_id = :id AND job_description = :jobDescription
                    AND EXISTS (SELECT 1 FROM resumes WHERE user_id = :userId)
                    """)
                    .param("result", write(fit))
                    .param("resumeUpdatedAt", resume.updatedAt())
                    .param("id", applicationId)
                    .param("jobDescription", jobDescription)
                    .param("userId", userId)
                    .update();
        } catch (RuntimeException e) {
            throw failed(userId, counted, e);
        }
        if (saved == 0) {
            throw new BadRequestException(
                    "Your resume or the job description changed while we were checking. Please check again.");
        }
        return get(userId, applicationId);
    }

    /**
     * Gives the message back if Gemini was down, busy or too slow, or if the fault is ours. Not for an answer we can't use: Google charges
     * for those, and a job description could be written to cause them.
     */
    private RuntimeException failed(UUID userId, AssistantUsage.Counted counted, RuntimeException e) {
        if (!(e instanceof LangChain4jException)) {
            // A bug of ours, not Gemini. Keeps where it happened but not the message, which could quote the resume.
            RuntimeException bug = new IllegalStateException("Resume match failed: " + e.getClass().getSimpleName());
            bug.setStackTrace(e.getStackTrace());
            usage.giveBack(userId, counted);
            return bug;
        }
        boolean unavailable = e instanceof RetriableException;
        // Only the type: the message can hold the model's whole answer, which quotes the resume.
        logger.warn("Resume match failed: {} givenBack={}", e.getClass().getSimpleName(), unavailable);
        if (unavailable) {
            usage.giveBack(userId, counted);
        }
        return new ModelFailedException(unavailable
                ? "Gemini isn't answering right now. This check didn't use a message. Please try again in a few minutes."
                : "We couldn't read Gemini's answer. Please try again.");
    }

    private Optional<Resume> findResume(UUID userId) {
        return jdbc.sql("SELECT content, updated_at FROM resumes WHERE user_id = :userId")
                .param("userId", userId)
                .query((row, n) -> new Resume(row.getString("content"),
                        row.getObject("updated_at", OffsetDateTime.class)))
                .optional();
    }

    /** null if it was saved in an older format, so the page offers a new check instead of breaking. */
    private CheckedFit read(String result) {
        try {
            return result == null ? null : savedFit.readValue(result);
        } catch (JsonProcessingException e) {
            logger.warn("A saved resume match can't be read: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    private String write(CheckedFit fit) {
        try {
            return json.writeValueAsString(fit);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A resume match can't be saved", e);
        }
    }
}
