package com.apptracker.service;

import com.apptracker.dto.OpenJob;
import com.apptracker.model.ApplicationEntity;
import com.apptracker.model.ApplicationEntity.Status;
import com.apptracker.model.User;
import com.apptracker.repository.ApplicationRepository;
import com.apptracker.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ScheduledTaskServiceTest {

    private final ApplicationRepository applications = mock(ApplicationRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    // The constructor makes no network call. Only the @PostConstruct does, and Spring isn't involved here.
    private final ScheduledTaskService service = new ScheduledTaskService(applications, users);

    private User userWithAutoArchive(boolean enabled) {
        User user = new User();
        user.setAutoArchiveOldApps(enabled);
        when(users.findAll()).thenReturn(List.of(user));
        return user;
    }

    private ApplicationEntity app(User owner, Status status, int daysSinceUpdate) {
        ApplicationEntity app = new ApplicationEntity();
        app.setUserId(owner.getId());
        app.setStatus(status);
        app.setUpdatedAt(OffsetDateTime.now().minusDays(daysSinceUpdate));
        return app;
    }

    @Test
    void archivesRejectedApplicationsOlderThanThirtyDays() {
        User user = userWithAutoArchive(true);
        ApplicationEntity old = app(user, Status.REJECTED, 31);
        when(applications.findAll()).thenReturn(List.of(old));

        service.autoArchiveOldRejectedApplications();

        assertThat(old.isArchived()).isTrue();
        verify(applications).save(old);
    }

    @Test
    void leavesRecentOrActiveApplicationsAlone() {
        User user = userWithAutoArchive(true);
        ApplicationEntity recentRejection = app(user, Status.REJECTED, 29);
        ApplicationEntity oldButActive = app(user, Status.INTERVIEW, 90);
        when(applications.findAll()).thenReturn(List.of(recentRejection, oldButActive));

        service.autoArchiveOldRejectedApplications();

        assertThat(recentRejection.isArchived()).isFalse();
        assertThat(oldButActive.isArchived()).isFalse();
        verify(applications, never()).save(any());
    }

    @Test
    void doesNotArchiveForUsersWithThePreferenceOff() {
        User user = userWithAutoArchive(false);
        ApplicationEntity old = app(user, Status.REJECTED, 90);
        when(applications.findAll()).thenReturn(List.of(old));

        service.autoArchiveOldRejectedApplications();

        assertThat(old.isArchived()).isFalse();
    }

    @Test
    void removesOnlyUnverifiedUsersPastTheSevenDayCutoff() {
        List<User> stale = List.of(new User());
        when(users.findByEmailVerifiedFalseAndCreatedAtBefore(any())).thenAnswer(call -> {
            OffsetDateTime cutoff = call.getArgument(0);
            assertThat(cutoff).isBetween(OffsetDateTime.now().minusDays(7).minusMinutes(1),
                    OffsetDateTime.now().minusDays(7).plusMinutes(1));
            return stale;
        });

        service.removeUnverifiedUsers();

        verify(users).deleteAll(stale);
    }

    @Test
    void cachedJobsStartEmptyAndCannotBeMutatedByCallers() {
        assertThat(service.getCachedOpenJobs()).isEmpty();
        service.getCachedOpenJobs().add(new OpenJob());
        assertThat(service.getCachedOpenJobs()).isEmpty();
    }

    private static String listing(String company, String url, long posted) {
        return """
                {"company_name": "%s", "title": "Engineer", "url": "%s", "locations": ["Allen, TX", "Springfield, MO"],
                 "date_posted": %d, "active": true, "is_visible": true, "season": "Summer"}"""
                .formatted(company, url, posted);
    }

    @Test
    void readsAPosting() throws Exception {
        List<OpenJob> jobs = ScheduledTaskService.parseJobs(
                "[" + listing("Acme", "https://acme.test", 1798571252) + "]", OpenJob.Type.NEW_GRAD);

        assertThat(jobs).singleElement().satisfies(job -> {
            assertThat(job.getType()).isEqualTo(OpenJob.Type.NEW_GRAD);
            assertThat(job.getCompany()).isEqualTo("Acme");
            assertThat(job.getRole()).isEqualTo("Engineer");
            assertThat(job.getLocation()).isEqualTo("Allen, TX; Springfield, MO");
            assertThat(job.getJobUrl()).isEqualTo("https://acme.test");
            assertThat(job.getDatePosted()).isEqualTo("2026-12-29T19:07:32Z");
        });
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "\"active\": true | \"active\": false",
            "\"is_visible\": true | \"is_visible\": false",
            "\"Acme\" | \" \"",
            "\"Engineer\" | null",
            "https://acme.test | javascript:alert(1)"
    })
    void dropsPostingsThatAreClosedOrUnusable(String from, String to) throws Exception {
        String good = "[" + listing("Acme", "https://acme.test", 1) + "]";
        assertThat(good).contains(from);
        assertThat(ScheduledTaskService.parseJobs(good.replace(from, to), OpenJob.Type.INTERNSHIP)).isEmpty();
    }

    @Test
    void mergesBothListsNewestFirstAndKeepsTheLastGoodCopyOfEach() {
        ScheduledTaskService service = spy(this.service);
        doReturn("[" + listing("Old intern", "https://a.test", 100) + "," + listing("New intern", "https://b.test", 300) + "]")
                .when(service).fetch(contains("Internships"));
        doReturn("[" + listing("Grad", "https://c.test", 200) + "]").when(service).fetch(contains("New-Grad"));
        service.refreshOpenJobsCache();
        assertThat(service.getCachedOpenJobs()).extracting(OpenJob::getCompany)
                .containsExactly("New intern", "Grad", "Old intern");

        doThrow(new RuntimeException("GitHub is down")).when(service).fetch(contains("Internships"));
        doReturn("[" + listing("Newer grad", "https://d.test", 400) + "]").when(service).fetch(contains("New-Grad"));
        service.refreshOpenJobsCache();
        assertThat(service.getCachedOpenJobs()).extracting(OpenJob::getCompany)
                .containsExactly("Newer grad", "New intern", "Old intern");

        doReturn("[]").when(service).fetch(contains("New-Grad"));
        service.refreshOpenJobsCache();
        assertThat(service.getCachedOpenJobs()).hasSize(3);
    }
}
