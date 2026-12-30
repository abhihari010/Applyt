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

/** Compares the user's resume to a job, and gets them ready for its interview. check has no transaction: it would hold a connection while Gemini answers. */
@Service
public class FitService {

    /** outdated: the resume has changed since the check. */
    public record JobCheck<T>(String jobDescription, T result, boolean outdated) {
    }

    /** Something Gemini works out for a job, and the columns of job_fits that hold it. */
    private record Kind<T>(String name, String column, String resumeColumn, ObjectReader reader, Answer<T> answer) {
    }

    private interface Answer<T> {
        T ask(ApplicationDTO job, String jobDescription, String resume);
    }

    private record Resume(String content, OffsetDateTime updatedAt) {
    }

    private static final Logger logger = LoggerFactory.getLogger(FitService.class);

    private final JdbcClient jdbc;
    private final ApplicationService applications;
    private final AssistantUsage usage;
    private final ObjectMapper json;
    private final Kind<CheckedFit> fit;
    private final Kind<CheckedPrep> prep;
    /**
     * Applications being checked, and whose they are. What a check reads can't change until it's done, because
     * that would waste the message. ponytail: one server only. With several, the UPDATE in check still refuses
     * to save a result that no longer fits, but the message is used.
     */
    private final Map<UUID, UUID> running = new ConcurrentHashMap<>();

    public FitService(JdbcClient jdbc, ApplicationService applications, AssistantUsage usage, FitChecker checker,
            PrepWriter writer, ObjectMapper json) {
        this.jdbc = jdbc;
        this.applications = applications;
        this.usage = usage;
        this.json = json;
        // Without these, a field renamed since the result was saved would quietly load as empty.
        ObjectReader strict = json.reader().with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES);
        this.fit = new Kind<>("Resume match", "result", "resume_updated_at", strict.forType(CheckedFit.class),
                (job, description, resume) -> checker
                        .check(job.getRole(), job.getCompany(), description, Fit.numbered(resume))
                        .checkedAgainst(resume,
                                claims -> checker.review(job.getRole(), job.getCompany(), description, claims)));
        this.prep = new Kind<>("Interview prep", "prep", "prep_resume_updated_at", strict.forType(CheckedPrep.class),
                (job, description, resume) -> writer
                        .write(job.getRole(), job.getCompany(), description, Fit.numbered(resume))
                        .checkedAgainst(resume));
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
                UPDATE job_fits SET result = NULL, resume_updated_at = NULL, prep = NULL, prep_resume_updated_at = NULL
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
        return new BadRequestException("Gemini is still working on this. Please try again once it's done.");
    }

    public JobCheck<CheckedFit> fit(UUID userId, UUID applicationId) {
        return get(fit, userId, applicationId);
    }

    public JobCheck<CheckedFit> checkFit(UUID userId, UUID applicationId) {
        return check(fit, userId, applicationId);
    }

    public JobCheck<CheckedPrep> prep(UUID userId, UUID applicationId) {
        return get(prep, userId, applicationId);
    }

    public JobCheck<CheckedPrep> writePrep(UUID userId, UUID applicationId) {
        return check(prep, userId, applicationId);
    }

    private <T> JobCheck<T> get(Kind<T> kind, UUID userId, UUID applicationId) {
        applications.getApplicationById(userId, applicationId); // Checks that it's the user's.
        return jdbc.sql("""
                SELECT f.job_description, f.%s AS result, r.updated_at IS DISTINCT FROM f.%s AS outdated
                FROM job_fits f LEFT JOIN resumes r ON r.user_id = :userId
                WHERE f.application_id = :id
                """.formatted(kind.column(), kind.resumeColumn()))
                .param("userId", userId)
                .param("id", applicationId)
                .query((row, n) -> {
                    T result = read(kind, row.getString("result"));
                    return new JobCheck<>(row.getString("job_description"), result,
                            result != null && row.getBoolean("outdated"));
                })
                .optional()
                .orElse(new JobCheck<>("", null, false));
    }

    private <T> JobCheck<T> check(Kind<T> kind, UUID userId, UUID applicationId) {
        ApplicationDTO application = applications.getApplicationById(userId, applicationId);
        if (running.putIfAbsent(applicationId, userId) != null) {
            throw stillChecking();
        }
        try {
            return check(kind, userId, application);
        } finally {
            running.remove(applicationId);
        }
    }

    private <T> JobCheck<T> check(Kind<T> kind, UUID userId, ApplicationDTO application) {
        UUID applicationId = application.getId();
        String jobDescription = get(kind, userId, applicationId).jobDescription();
        Resume resume = findResume(userId).orElseThrow(() -> new BadRequestException("Add your resume first"));
        if (jobDescription.isBlank()) {
            throw new BadRequestException("Add the job description first");
        }
        AssistantUsage.Counted counted = usage.countMessage(userId);
        int saved;
        try {
            T answer = kind.answer().ask(application, jobDescription, resume.content());
            // Not saved if the description changed or the resume was deleted while the model was answering.
            saved = jdbc.sql("""
                    UPDATE job_fits SET %s = CAST(:result AS jsonb), %s = :resumeUpdatedAt
                    WHERE application_id = :id AND job_description = :jobDescription
                    AND EXISTS (SELECT 1 FROM resumes WHERE user_id = :userId)
                    """.formatted(kind.column(), kind.resumeColumn()))
                    .param("result", write(answer))
                    .param("resumeUpdatedAt", resume.updatedAt())
                    .param("id", applicationId)
                    .param("jobDescription", jobDescription)
                    .param("userId", userId)
                    .update();
        } catch (RuntimeException e) {
            throw failed(kind.name(), userId, counted, e);
        }
        if (saved == 0) {
            throw new BadRequestException(
                    "Your resume or the job description changed while we were checking. Please check again.");
        }
        return get(kind, userId, applicationId);
    }

    /**
     * Gives the message back if Gemini was down, busy or too slow, or if the fault is ours. Not for an answer we can't use: Google charges
     * for those, and a job description could be written to cause them.
     */
    private RuntimeException failed(String name, UUID userId, AssistantUsage.Counted counted, RuntimeException e) {
        if (!(e instanceof LangChain4jException)) {
            // A bug of ours, not Gemini. Keeps where it happened but not the message, which could quote the resume.
            RuntimeException bug = new IllegalStateException(name + " failed: " + e.getClass().getSimpleName());
            bug.setStackTrace(e.getStackTrace());
            usage.giveBack(userId, counted);
            return bug;
        }
        boolean unavailable = e instanceof RetriableException;
        // Only the type: the message can hold the model's whole answer, which quotes the resume.
        logger.warn("{} failed: {} givenBack={}", name, e.getClass().getSimpleName(), unavailable);
        if (unavailable) {
            usage.giveBack(userId, counted);
        }
        return new ModelFailedException(unavailable
                ? "Gemini isn't answering right now. This didn't use a message. Please try again in a few minutes."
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
    private <T> T read(Kind<T> kind, String result) {
        try {
            return result == null ? null : kind.reader().readValue(result);
        } catch (JsonProcessingException e) {
            logger.warn("A saved {} can't be read: {}", kind.name(), e.getClass().getSimpleName());
            return null;
        }
    }

    private String write(Object answer) {
        try {
            return json.writeValueAsString(answer);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Gemini's answer can't be saved", e);
        }
    }
}
