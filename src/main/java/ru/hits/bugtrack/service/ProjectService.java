package ru.hits.bugtrack.service;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hits.bugtrack.dto.ApiDtos.*;
import ru.hits.bugtrack.model.*;
import ru.hits.bugtrack.repository.*;

import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.stream.Collectors;
import java.util.*;

@Service
public class ProjectService {
    private final MemberRepository members;
    private final ReleaseRepository releases;
    private final ProjectRepository projects;
    private final UserRepository users;
    private final BugRepository bugs;
    private final HistoryEntryRepository history;
    private final NotificationService notifications;
    private final FixRepository fixes;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    private static final List<BugStatus> UNFINISHED = List.of(
        BugStatus.NEW, BugStatus.OPEN, BugStatus.IN_PROGRESS, BugStatus.IN_REVIEW, BugStatus.RETURNED
    );

    public ProjectService(MemberRepository members, ReleaseRepository releases,
                          ProjectRepository projects, UserRepository users,
                          BugRepository bugs, HistoryEntryRepository history, NotificationService notifications,
                          FixRepository fixes, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.members = members;
        this.releases = releases;
        this.projects = projects;
        this.users = users;
        this.bugs = bugs;
        this.history = history;
        this.notifications = notifications;
        this.fixes = fixes;
        this.jdbc = jdbc;
    }

    @Transactional
    public ProjectView create(UUID userId, CreateProjectRequest data) {
        String repository = optionalText(data.repository());
        if (repository != null && !isRepositoryLink(repository)) {
            throw ApiException.validation("repository", "Укажите полный адрес репозитория с http:// или https://.");
        }
        var project = new Project(UUID.randomUUID(), data.key(), data.name().strip(),
            optionalText(data.description()), repository, 1);
        try {
            project = projects.saveAndFlush(project);
        } catch (DataIntegrityViolationException error) {
            throw ApiException.duplicateField(error, "projects_project_key_key", "key", "Проект с таким ключом уже есть.");
        }
        Member membership = members.save(new Member(UUID.randomUUID(), users.getReferenceById(userId),
            project, true, Set.of(Role.MANAGER)));
        return view(membership);
    }

    private String optionalText(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private boolean isRepositoryLink(String value) {
        try {
            URI link = URI.create(value);
            return link.getHost() != null && link.getUserInfo() == null
                && ("https".equalsIgnoreCase(link.getScheme()) || "http".equalsIgnoreCase(link.getScheme()));
        } catch (IllegalArgumentException error) {
            return false;
        }
    }

    @Transactional(readOnly = true)
    public Member requireMember(UUID userId, UUID projectId) {
        return members.findByUserIdAndProjectIdAndActiveTrue(userId, projectId)
            .orElseThrow(ApiException::notFound);
    }

    @Transactional(readOnly = true)
    public List<ProjectView> listMine(UUID userId) {
        return members.findByUserIdAndActiveTrueOrderByProjectNameAsc(userId).stream().map(this::view).toList();
    }

    @Transactional(readOnly = true)
    public ProjectView get(UUID userId, UUID projectId) { return view(requireMember(userId, projectId)); }

    private ProjectView view(Member membership) {
        var project = membership.getProject();
        var team = members.findByProjectIdAndActiveTrueOrderByUserNameAsc(project.getId()).stream()
            .map(m -> new MemberView(m.getId(), m.getUser().getName(), m.getRoles())).toList();
        return new ProjectView(project.getId(), project.getKey(), project.getName(), project.getDescription(),
            membership.getRoles(), membership.canCreateBug(), team, membership.getId(),
            bugs.countByPlan_AssigneeIdAndStatusIn(membership.getId(), List.of(BugStatus.IN_PROGRESS, BugStatus.RETURNED)));
    }

    @Transactional(readOnly = true)
    public List<ReleaseView> listReleases(UUID userId, UUID projectId) {
        requireMember(userId, projectId);
        return releases.findByProjectIdOrderByPlannedDateAscVersionAsc(projectId)
            .stream().map(this::releaseView).toList();
    }

    @Transactional
    public ReleaseView createRelease(UUID userId, UUID projectId, CreateReleaseRequest data) {
        Member membership = requireMember(userId, projectId);
        if (!membership.getRoles().contains(Role.MANAGER)) throw ApiException.forbidden();
        try {
            Release release = new Release(UUID.randomUUID(), membership.getProject(),
                data.version().strip(), data.plannedDate());
            return releaseView(releases.saveAndFlush(release));
        } catch (DataIntegrityViolationException error) {
            throw ApiException.duplicateField(error, "releases_project_id_version_key", "version",
                "Релиз с таким номером уже есть в проекте.");
        }
    }

    @Transactional
    public ReleaseView updateRelease(UUID userId, UUID projectId, UUID releaseId, LocalDate plannedDate) {
        projects.lockById(projectId).orElseThrow(ApiException::notFound);
        requireManager(userId, projectId);
        Release release = releases.findByIdAndProjectId(releaseId, projectId).orElseThrow(ApiException::notFound);
        if (release.isReleased()) throw ApiException.conflict("Релиз уже выпущен");
        if (plannedDate.isBefore(LocalDate.now(ZoneId.of("Europe/Moscow")))) {
            throw ApiException.validation("plannedDate", "Дата релиза не может быть раньше сегодня");
        }
        if (bugs.findByPlan_TargetReleaseIdAndStatusInOrderById(releaseId, UNFINISHED).stream()
                .anyMatch(bug -> bug.getDeadline() != null && bug.getDeadline().isAfter(plannedDate))) {
            throw ApiException.validation("plannedDate", "Сначала скорректируйте дедлайны багов этого релиза");
        }
        release.changePlannedDate(plannedDate);
        return releaseView(release);
    }

    @Transactional(readOnly = true)
    public ReleasePreview previewRelease(UUID userId, UUID projectId, UUID releaseId) {
        Member manager = requireManager(userId, projectId);
        Release release = releases.findByIdAndProjectId(releaseId, projectId).orElseThrow(ApiException::notFound);
        var remaining = bugs.findByPlan_TargetReleaseIdAndStatusInOrderById(releaseId, UNFINISHED).stream()
            .map(bug -> new ReleaseBugView(bug.getId(), manager.getProject().getKey() + "-" + bug.getNumber(),
                bug.getTitle(), bug.getRevision()))
            .toList();
        var fixed = bugs.findByFixedReleaseIdAndStatus(releaseId, BugStatus.CLOSED).stream()
                .sorted(Comparator.comparingInt(Bug::getNumber))
                .map(bug -> {
                    var links = fixes.findByBugIdOrderByOrdinalDesc(bug.getId()).stream()
                            .filter(attempt -> Boolean.TRUE.equals(attempt.getAccepted())
                                    && attempt.getRelease().getId().equals(releaseId))
                            .findFirst().map(Fix::getLinks).orElse(List.of());
                    return new ReleasedBugView(bug.getId(), manager.getProject().getKey() + "-" + bug.getNumber(),
                            bug.getTitle(), links);
                }).toList();
        return new ReleasePreview(releaseView(release), remaining, fixed);
    }

    @Transactional
    public ReleaseView publishRelease(UUID userId, UUID projectId, UUID releaseId, PublishReleaseRequest data) {
        projects.lockById(projectId).orElseThrow(ApiException::notFound);
        Member manager = requireManager(userId, projectId);
        Release release = releases.findByIdAndProjectId(releaseId, projectId).orElseThrow(ApiException::notFound);
        if (release.isReleased()) throw ApiException.conflict("Релиз уже выпущен.");

        List<Bug> remaining = bugs.lockReleaseBugs(releaseId, UNFINISHED);
        Map<UUID, Long> revisions = remaining.stream().collect(Collectors.toMap(Bug::getId, Bug::getRevision));
        if (!revisions.equals(data.expectedRevisions())) {
            throw ApiException.conflict("Список незавершённых багов изменился. Откройте выпуск заново.");
        }

        Instant now = Instant.now();
        if (!remaining.isEmpty()) {
            Release next = nextRelease(projectId, releaseId, data.nextReleaseId());
            for (Bug bug : remaining) {
                LocalDate previousDeadline = bug.getDeadline();
                bug.moveToRelease(next);
                notifications.emit(bug, "RELEASE_MOVED", null);
                history.save(new HistoryEntry(UUID.randomUUID(), bug, manager, now,
                    "RELEASE_MOVED", "targetRelease", release.getVersion(), next.getVersion(),
                    Objects.equals(previousDeadline, bug.getDeadline()) ? null
                        : "Срок: " + previousDeadline + " → " + bug.getDeadline()));
            }
        }

        for (Bug bug : bugs.findByFixedReleaseIdAndStatus(releaseId, BugStatus.CLOSED)) {
            notifications.emit(bug, "RELEASE_PUBLISHED", null);
        }
        release.publish(now);
        jdbc.update("""
                INSERT INTO release_events(id, project_id, release_id, actor_id, created_at)
                VALUES (?, ?, ?, ?, ?)
                """, UUID.randomUUID(), projectId, releaseId, manager.getId(), java.sql.Timestamp.from(now));
        return releaseView(release);
    }

    private Member requireManager(UUID userId, UUID projectId) {
        Member membership = requireMember(userId, projectId);
        if (!membership.getRoles().contains(Role.MANAGER)) throw ApiException.forbidden();
        return membership;
    }

    private Release nextRelease(UUID projectId, UUID releaseId, UUID nextReleaseId) {
        if (nextReleaseId == null || releaseId.equals(nextReleaseId)) {
            throw ApiException.validation("nextReleaseId", "Выберите другой невыпущенный релиз.");
        }
        LocalDate today = LocalDate.now(ZoneId.of("Europe/Moscow"));
        return releases.findByIdAndProjectId(nextReleaseId, projectId)
            .filter(candidate -> !candidate.isReleased() && !candidate.getPlannedDate().isBefore(today))
            .orElseThrow(() -> ApiException.validation("nextReleaseId", "Выберите невыпущенный релиз этого проекта с актуальной датой."));
    }

    private ReleaseView releaseView(Release release) {
        return new ReleaseView(release.getId(), release.getVersion(), release.getPlannedDate(), release.isReleased());
    }
}
