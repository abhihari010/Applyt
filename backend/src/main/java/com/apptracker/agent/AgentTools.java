package com.apptracker.agent;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import com.apptracker.dto.ApplicationDTO;
import com.apptracker.dto.ApplicationDetail;
import com.apptracker.dto.ApplicationSummary;
import com.apptracker.dto.OpenJob;
import com.apptracker.dto.OpenJobSummary;
import com.apptracker.exception.BadRequestException;
import com.apptracker.model.ApplicationEntity;
import com.apptracker.model.Note;
import com.apptracker.service.AnalyticsService;
import com.apptracker.service.ApplicationService;
import com.apptracker.service.NoteService;
import com.apptracker.service.ScheduledTaskService;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.invocation.InvocationParameters;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Component
public class AgentTools {

    private final ApplicationService appService;
    private final AnalyticsService analyticsService;
    private final ScheduledTaskService scheduledTaskService;
    private final NoteService noteService;
    private final PendingActionStore pendingActions;
    private static final Logger logger = LoggerFactory.getLogger(AgentTools.class);

    // In the offset the model gave, which is the user's, so "9:00 AM" means their 9am.
    private static final DateTimeFormatter REMINDER_TIME =
            DateTimeFormatter.ofPattern("EEE, MMM d, yyyy 'at' h:mm a", Locale.ENGLISH);

    /**
     * What a write tool tells the model. from and to are set for status changes only;
     * the summary describes every type.
     */
    public record Proposal(String pendingActionId, String state, PendingAction.Type type,
            String from, String to, String summary) {
    }

    public AgentTools(ApplicationService appService, AnalyticsService analyticsService,
            ScheduledTaskService scheduledTaskService, NoteService noteService, PendingActionStore pendingActions) {
        this.appService = appService;
        this.analyticsService = analyticsService;
        this.scheduledTaskService = scheduledTaskService;
        this.noteService = noteService;
        this.pendingActions = pendingActions;
    }

    @Tool(name = "getAnalytics", description = "Returns analytics data about job applications for a user."
            + " Call this tool when a user asks about their job search progress.")
    public Map<String, Object> getAnalytics(InvocationParameters params) {
        UUID userId = params.get("userId");
        return analyticsService.getAnalytics(userId);
    }

    @Tool(name = "searchApplications", description = "Lists the user's job applications, with company, role, status, priority, and date applied."
            + " Optionally filter by status, priority, or by text in the company or role."
            + " Use this for questions about specific applications. Returns at most 20, total is the full count")
    public Map<String, Object> searchApplications(
            @P(value = "Only return this status: SAVED, APPLIED, OA, INTERVIEW, OFFER, ACCEPTED or REJECTED", required = false) String status,
            @P(value = "Only return this priority: LOW, MEDIUM or HIGH", required = false) String priority,
            @P(value = "Only return applications where the company or role contains this text", required = false) String query,
            InvocationParameters params) {

        UUID userId = params.get("userId");
        Page<ApplicationDTO> page = appService.getApplications(userId, status, priority, query, null, null, false,
                PageRequest.of(0, 20, Sort.by("createdAt").descending()));
        List<ApplicationSummary> applications = page.map(ApplicationSummary::from).getContent();
        return Map.of("applications", applications, "total", page.getTotalElements());
    }

    @Tool(name = "getApplication", description = "Returns details about a specific job application by ID."
            + " Use this for questions about a specific application. The ID should be a UUID string that comes"
            + " from the searchApplications tool. Also returns the 10 most recent notes for the application, if any."
            + " Total notes is the full count.")
    public ApplicationDetail getApplication(
            @P("The application's ID, a UUID from searchApplications results") String applicationId,
            InvocationParameters params) {
        UUID userId = params.get("userId");
        UUID appId = parseApplicationId(applicationId);
        ApplicationDTO dto = appService.getApplicationById(userId, appId);
        List<Note> notes = noteService.getNotes(userId, appId);
        return ApplicationDetail.from(dto, notes);
    }

    @Tool(name = "browseOpenJobs", description = "Returns a list of open jobs the user could apply to."
            + " These are public postings, not the jobs the user is already tracking."
            + " Use this for questions about available jobs. They are internships and new grad (full-time, early career) jobs, newest first."
            + " You can optionally filter by type, company or role."
            + " Returns at most 20 jobs, total is the full count.")
    public Map<String, Object> browseOpenJobs(
            @P(value = "Only return jobs where the company contains this text", required = false) String company,
            @P(value = "Only return jobs where the role contains this text", required = false) String role,
            @P(value = "Only return this type of job: INTERNSHIP or NEW_GRAD", required = false) String type) {
        List<OpenJob> jobs = scheduledTaskService.getCachedOpenJobs();
        if (type != null && !type.isBlank()) {
            OpenJob.Type wanted;
            try {
                wanted = OpenJob.Type.valueOf(type.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                throw new BadRequestException("Invalid type: " + type);
            }
            jobs = jobs.stream().filter(job -> job.getType() == wanted).toList();
        }
        if (company != null && !company.isEmpty()) {
            jobs = jobs.stream().filter(job -> job.getCompany().toLowerCase().contains(company.toLowerCase())).toList();
        }
        if (role != null && !role.isEmpty()) {
            jobs = jobs.stream().filter(job -> job.getRole().toLowerCase().contains(role.toLowerCase())).toList();
        }
        int total = jobs.size();
        List<OpenJobSummary> summaries = jobs.subList(0, Math.min(jobs.size(), 20))
                .stream().map(OpenJobSummary::from).toList(); // Limit to 20 results
        return Map.of("jobs", summaries, "total", total);

    }

    // Write tools. None of them changes anything: each saves a PendingAction that
    // runs only
    // when the user confirms it (AgentService.confirm). The summary is written here
    // from real
    // data, not by the model, so the user confirms what will actually happen.

    @Tool(name = "updateStatus", description = "Proposes changing the status of one of the user's applications."
            + " This does NOT change anything: the user must confirm the change in the app."
            + " Get the application ID from searchApplications first.")
    public Proposal updateStatus(
            @P("The application's ID, a UUID from searchApplications results") String applicationId,
            @P("The new status: SAVED, APPLIED, OA, INTERVIEW, OFFER, ACCEPTED or REJECTED") String status,
            InvocationParameters params) {
        ApplicationDTO app = ownedApplication(applicationId, params);
        String newStatus = status == null ? "" : status.trim().toUpperCase();
        try {
            ApplicationEntity.Status.valueOf(newStatus);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Invalid status: " + status);
        }
        return propose(params, PendingAction.Type.UPDATE_STATUS, app,
                app.getStatus(), newStatus,
                "Change " + label(app) + " from " + app.getStatus() + " to " + newStatus,
                newStatus, null, null);
    }

    @Tool(name = "addNote", description = "Proposes adding a note to one of the user's applications."
            + " This does NOT change anything: the user must confirm the note in the app."
            + " Get the application ID from searchApplications first.")
    public Proposal addNote(
            @P("The application's ID, a UUID from searchApplications results") String applicationId,
            @P("The note text, keeping the user's own words") String content,
            InvocationParameters params) {
        ApplicationDTO app = ownedApplication(applicationId, params);
        if (content == null || content.isBlank()) {
            throw new BadRequestException("Note content is required");
        }
        return propose(params, PendingAction.Type.ADD_NOTE, app, null, null,
                "Add a note to " + label(app) + ": \"" + content.strip() + "\"",
                null, content.strip(), null);
    }

    @Tool(name = "createReminder", description = "Proposes a reminder for one of the user's applications."
            + " This does NOT change anything: the user must confirm the reminder in the app."
            + " Get the application ID from searchApplications first.")
    public Proposal createReminder(
            @P("The application's ID, a UUID from searchApplications results") String applicationId,
            @P("When to remind, ISO-8601 with the user's UTC offset, e.g. 2026-12-24T09:00:00-05:00."
                    + " Must be in the future.") String remindAt,
            @P("What the reminder is about, e.g. 'Follow up with the recruiter'") String message,
            InvocationParameters params) {
        ApplicationDTO app = ownedApplication(applicationId, params);
        OffsetDateTime when;
        try {
            when = OffsetDateTime.parse(remindAt);
        } catch (DateTimeParseException | NullPointerException e) {
            throw new BadRequestException("Invalid remindAt, use ISO-8601 with an offset: " + remindAt);
        }
        if (!when.isAfter(OffsetDateTime.now())) {
            throw new BadRequestException("remindAt must be in the future: " + remindAt);
        }
        if (message == null || message.isBlank()) {
            throw new BadRequestException("Reminder message is required");
        }
        return propose(params, PendingAction.Type.CREATE_REMINDER, app, null, null,
                "Remind you about " + label(app) + " on " + when.format(REMINDER_TIME) + ": \"" + message.strip() + "\"",
                null, message.strip(), when);
    }

    private Proposal propose(InvocationParameters params, PendingAction.Type type, ApplicationDTO app,
            String from, String to, String summary, String status, String content, OffsetDateTime remindAt) {
        UUID userId = params.get("userId");
        PendingAction action = pendingActions.add(userId, type, app.getId(), summary, status, content, remindAt);
        // AgentService passes this list in and returns it with the reply, for the
        // Confirm buttons.
        List<PendingAction> proposed = params.get("proposedActions");
        proposed.add(action);
        return new Proposal(action.id().toString(), "AWAITING_USER_CONFIRMATION", type, from, to, summary);
    }

    /** Loads the application, which also checks that it belongs to this user. */
    private ApplicationDTO ownedApplication(String applicationId, InvocationParameters params) {
        UUID userId = params.get("userId");
        return appService.getApplicationById(userId, parseApplicationId(applicationId));
    }

    private static UUID parseApplicationId(String applicationId) {
        try {
            return UUID.fromString(applicationId);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new BadRequestException("Invalid application ID: " + applicationId);
        }
    }

    private static String label(ApplicationDTO app) {
        return app.getCompany() + " (" + app.getRole() + ")";
    }
}
