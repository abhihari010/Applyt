package com.apptracker.agent;

import java.util.List;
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
    private static final Logger logger = LoggerFactory.getLogger(AgentTools.class);

    public AgentTools(ApplicationService appService, AnalyticsService analyticsService,
            ScheduledTaskService scheduledTaskService, NoteService noteService) {
        this.appService = appService;
        this.analyticsService = analyticsService;
        this.scheduledTaskService = scheduledTaskService;
        this.noteService = noteService;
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
        UUID appId;
        try {
            appId = UUID.fromString(applicationId);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Invalid application ID: " + applicationId);
        }
        ApplicationDTO dto = appService.getApplicationById(userId, appId);
        List<Note> notes = noteService.getNotes(userId, appId);
        return ApplicationDetail.from(dto, notes);
    }

    @Tool(name = "browseOpenJobs", description = "Returns a list of open jobs the user could apply to."
            + " These are public postings, not the jobs the user is already tracking."
            + " Use this for questions about available jobs. You can optionally filter by company or role."
            + " Returns at most 20 jobs, total is the full count.")
    public Map<String, Object> browseOpenJobs(
            @P(value = "Only return jobs where the company contains this text", required = false) String company,
            @P(value = "Only return jobs where the role contains this text", required = false) String role) {
        List<OpenJob> jobs = scheduledTaskService.getCachedOpenJobs();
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

}
