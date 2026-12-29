package com.apptracker.service;

import com.apptracker.dto.OpenJob;
import com.apptracker.model.ApplicationEntity;
import com.apptracker.model.User;
import com.apptracker.repository.ApplicationRepository;
import com.apptracker.repository.UserRepository;
import jakarta.annotation.PostConstruct;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

@Service
public class ScheduledTaskService {

    private static final Logger logger = LoggerFactory.getLogger(ScheduledTaskService.class);

    private final ApplicationRepository applicationRepo;
    private final UserRepository userRepo;

    // The data behind the tables that github.com/vanshb03 publishes (MIT licensed). Each year the
    // author renames these to the next class, and GitHub sends the old address to the new one.
    private static final Map<OpenJob.Type, String> JOB_LISTS = Map.of(
            OpenJob.Type.INTERNSHIP,
            "https://raw.githubusercontent.com/vanshb03/Summer2027-Internships/main/.github/scripts/listings.json",
            OpenJob.Type.NEW_GRAD,
            "https://raw.githubusercontent.com/vanshb03/New-Grad-2027/main/.github/scripts/listings.json");

    // The last good copy of each list, and all of them together, newest first.
    // Refreshed every 12 hours by the scheduled task.
    private final Map<OpenJob.Type, List<OpenJob>> jobsByType = new EnumMap<>(OpenJob.Type.class);
    private volatile List<OpenJob> cachedOpenJobs = List.of();

    public ScheduledTaskService(ApplicationRepository applicationRepo, UserRepository userRepo) {
        this.applicationRepo = applicationRepo;
        this.userRepo = userRepo;
    }

    /**
     * Initialize the job cache on application startup
     */
    @PostConstruct
    public void initializeCache() {
        logger.info("Initializing job cache on startup");
        try {
            refreshOpenJobsCache();
            logger.info("Job cache initialized with {} entries", cachedOpenJobs.size());
        } catch (Exception e) {
            logger.error("Failed to initialize job cache on startup", e);
        }
    }

    /**
     * Runs daily at 2 AM to auto-archive rejected applications older than 30 days
     * for users who have enabled the auto-archive preference
     */
    @Scheduled(cron = "0 0 2 * * *")
    @Transactional
    public void autoArchiveOldRejectedApplications() {
        logger.info("Running scheduled task: auto-archive old rejected applications");

        try {
            // Get all users who have auto-archive enabled
            List<User> usersWithAutoArchive = userRepo.findAll().stream()
                    .filter(User::isAutoArchiveOldApps)
                    .toList();

            logger.info("Found {} users with auto-archive enabled", usersWithAutoArchive.size());

            int totalArchived = 0;

            for (User user : usersWithAutoArchive) {
                // Calculate the cutoff date (30 days ago)
                OffsetDateTime cutoffDate = OffsetDateTime.now().minusDays(30);

                // Find all rejected, non-archived applications for this user that are older
                // than 30 days
                List<ApplicationEntity> applicationsToArchive = applicationRepo.findAll().stream()
                        .filter(app -> app.getUserId().equals(user.getId()))
                        .filter(app -> app.getStatus() == ApplicationEntity.Status.REJECTED)
                        .filter(app -> !app.isArchived())
                        .filter(app -> app.getUpdatedAt() != null && app.getUpdatedAt().isBefore(cutoffDate))
                        .toList();

                // Archive them
                for (ApplicationEntity app : applicationsToArchive) {
                    app.setArchived(true);
                    applicationRepo.save(app);
                    totalArchived++;
                }
            }

            logger.info("Auto-archive task completed. Archived {} applications", totalArchived);

        } catch (Exception e) {
            logger.error("Error during auto-archive task", e);
        }
    }

    /**
     * Runs every 12 hours (12 PM and 12 AM) to fetch new postings from GitHub.
     * A list that can't be read keeps the postings it already had.
     */
    @Scheduled(cron = "0 0 */12 * * *")
    public synchronized void refreshOpenJobsCache() {
        JOB_LISTS.forEach((type, url) -> {
            try {
                List<OpenJob> jobs = parseJobs(fetch(url), type);
                if (jobs.isEmpty()) {
                    logger.warn("No open {} postings found at {}", type, url);
                    return;
                }
                jobsByType.put(type, jobs);
                logger.info("Loaded {} open {} postings", jobs.size(), type);
            } catch (Exception e) {
                logger.error("Error fetching open {} postings from {}", type, url, e);
            }
        });
        cachedOpenJobs = jobsByType.values().stream()
                .flatMap(List::stream)
                .sorted(Comparator.comparing(OpenJob::getDatePosted).reversed())
                .toList();
    }

    String fetch(String url) {
        SimpleClientHttpRequestFactory requests = new SimpleClientHttpRequestFactory();
        requests.setConnectTimeout(Duration.ofSeconds(10));
        requests.setReadTimeout(Duration.ofSeconds(30));
        return new RestTemplate(requests).getForObject(url, String.class);
    }

    @Transactional
    @Scheduled(cron = "0 0 1 * * *")
    public void removeUnverifiedUsers() {
        logger.info("Starting scheduled task: remove unverified users older than 7 days");

        try {
            List<User> unverifiedUsers = userRepo
                    .findByEmailVerifiedFalseAndCreatedAtBefore(OffsetDateTime.now().minusDays(7));
            if (!unverifiedUsers.isEmpty()) {
                userRepo.deleteAll(unverifiedUsers);
                logger.info("Removed {} unverified users older than 7 days", unverifiedUsers.size());

            } else {
                logger.info("No unverified users found for removal");
            }

        } catch (Exception e) {
            logger.error("Error removing unverified users", e);
        }
    }

    /**
     * Returns the cached open job postings from GitHub, newest first
     * This list is automatically refreshed every 12 hours
     * 
     * @return List of all job postings
     */
    public List<OpenJob> getCachedOpenJobs() {
        return new ArrayList<>(cachedOpenJobs);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Listing(@JsonProperty("company_name") String company, String title, String url,
            List<String> locations, @JsonProperty("date_posted") long datePosted, boolean active,
            @JsonProperty("is_visible") boolean visible) {

        boolean isUsable() {
            // The link is shown to users, so only a web address will do.
            return active && visible && company != null && !company.isBlank() && title != null && !title.isBlank()
                    && url != null && url.matches("(?i)https?://.+");
        }
    }

    static List<OpenJob> parseJobs(String json, OpenJob.Type type) throws JsonProcessingException {
        return Arrays.stream(new ObjectMapper().readValue(json, Listing[].class))
                .filter(Listing::isUsable)
                .map(listing -> {
                    OpenJob job = new OpenJob();
                    job.setType(type);
                    job.setCompany(listing.company().trim());
                    job.setRole(listing.title().trim());
                    // Not a comma, since each location has its own: "Allen, TX; Springfield, MO"
                    job.setLocation(listing.locations() == null ? "" : String.join("; ", listing.locations()));
                    job.setJobUrl(listing.url());
                    job.setDatePosted(Instant.ofEpochSecond(listing.datePosted()).atOffset(ZoneOffset.UTC));
                    return job;
                })
                .toList();
    }
}
