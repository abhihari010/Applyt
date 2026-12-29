package com.apptracker.controller;

import com.apptracker.dto.OpenJob;
import com.apptracker.service.ScheduledTaskService;
import com.apptracker.util.AppLogger;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * REST controller for browsing open job postings
 * Provides endpoints to view available internships and new grad jobs
 * from GitHub repositories
 */
@RestController
@RequestMapping("/api/jobs")
public class JobBrowseController {

    private final ScheduledTaskService scheduledTaskService;

    public JobBrowseController(ScheduledTaskService scheduledTaskService) {
        this.scheduledTaskService = scheduledTaskService;
    }

    /**
     * Get open internships and new grad jobs from the cache, newest first, with pagination.
     * The path says internships because it's older than the new grad list.
     * The cache is automatically refreshed every 12 hours
     * 
     * @param type INTERNSHIP or NEW_GRAD, or leave out for both
     * @param search Only jobs with every one of these words in the company, role or location
     * @param page Page number (0-indexed, default: 0)
     * @param size Page size (default: 20)
     * @return Paginated list of job postings
     */
    @GetMapping("/open-internships")
    public ResponseEntity<Page<OpenJob>> getOpenInternships(
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "") String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {

        OpenJob.Type wanted = type == null ? null : OpenJob.Type.valueOf(type);
        String[] words = search.toLowerCase().trim().split("\\s+");
        List<OpenJob> allJobs = scheduledTaskService.getCachedOpenJobs().stream()
                .filter(job -> wanted == null || job.getType() == wanted)
                .filter(job -> {
                    String text = (job.getCompany() + " " + job.getRole() + " " + job.getLocation()).toLowerCase();
                    return Arrays.stream(words).allMatch(text::contains);
                })
                .toList();

        // Calculate pagination boundaries
        int start = page * size;
        int end = Math.min(start + size, allJobs.size());

        // Return empty page if start index is beyond the list
        if (start >= allJobs.size()) {
            return ResponseEntity.ok(new PageImpl<>(List.of(), PageRequest.of(page, size), 0));
        }

        // Get the sublist for this page
        List<OpenJob> pageContent = allJobs.subList(start, end);

        // Create a Page object
        Page<OpenJob> jobPage = new PageImpl<>(pageContent, PageRequest.of(page, size), allJobs.size());

        return ResponseEntity.ok(jobPage);
    }

    /**
     * Debug endpoint to manually refresh the job cache
     * Useful for testing without waiting for the scheduled task
     * 
     * @return Status message with number of jobs cached
     */
    @GetMapping("/refresh-cache")
    public ResponseEntity<Map<String, Object>> refreshCache() {
        try {
            scheduledTaskService.refreshOpenJobsCache();
            List<OpenJob> jobs = scheduledTaskService.getCachedOpenJobs();

            Map<String, Object> response = new HashMap<>();
            response.put("success", true);
            response.put("message", "Cache refreshed successfully");
            response.put("jobCount", jobs.size());

            return ResponseEntity.ok(response);
        } catch (Exception e) {
            AppLogger.error("Error refreshing cache", e);

            Map<String, Object> response = new HashMap<>();
            response.put("success", false);
            response.put("message", "Failed to refresh cache: " + e.getMessage());
            response.put("jobCount", 0);

            return ResponseEntity.status(500).body(response);
        }
    }
}
