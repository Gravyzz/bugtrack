package ru.hits.bugtrack.service;

import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hits.bugtrack.dto.ApiDtos.*;
import ru.hits.bugtrack.model.*;
import ru.hits.bugtrack.repository.*;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

@Service
public class BugService {
    private final BugRepository bugs;
    private final ProjectRepository projects;
    private final HistoryEntryRepository history;
    private final ProjectService access;
    private final ReleaseRepository releases;
    private final MemberRepository members;

    public BugService(BugRepository bugs, ProjectRepository projects,
                      HistoryEntryRepository history, ProjectService access, ReleaseRepository releases,
                      MemberRepository members) {
        this.bugs = bugs;
        this.projects = projects;
        this.history = history;
        this.access = access;
        this.releases = releases;
        this.members = members;
    }

    @Transactional
    public BugView create(UUID actorId, UUID projectId, CreateBugRequest data) {
        Project project = projects.lockById(projectId).orElseThrow(ApiException::notFound);
        Member actor = access.requireMember(actorId, projectId);
        if (!actor.canCreateBug()) throw ApiException.forbidden();
        Instant now = Instant.now();
        Bug bug = new Bug(UUID.randomUUID(), project, project.allocateBugNumber(), actor,
            actor.canReview() ? actor : null, data.title().strip(), data.description().strip(),
            data.steps().strip(), data.expected().strip(), data.actual().strip(),
            data.environment() == null ? null : data.environment().strip(),
            data.severity(), data.priority(), BugStatus.NEW, 0, now);
        bugs.save(bug);
        history.save(new HistoryEntry(UUID.randomUUID(), bug, actor, now, "CREATED", "status", null, "NEW", null));
        return view(bug);
    }

    @Transactional
    public BugView confirm(UUID actorId, UUID bugId, ConfirmBugRequest data) {
        Bug bug = bugs.findById(bugId).orElseThrow(ApiException::notFound);
        UUID projectId = bug.getProject().getId();
        Member actor = access.requireMember(actorId,projectId);
        if (!actor.getRoles().contains(Role.MANAGER)) {
            throw ApiException.forbidden();
        }

        if (bug.getRevision()!= data.expectedRevision()) {
            throw  ApiException.conflict("Карточка устарела. Обновите её");
        }
        if (bug.getStatus()!= BugStatus.NEW) {
            throw  ApiException.conflict("Подтверить можно только новый баг");
        }
        Release release = releases.findByIdAndProjectId(data.targetReleaseId(), projectId)
                .filter(candidate -> !candidate.isReleased())
                .orElseThrow(() -> ApiException.validation("targetReleaseId", "Выберете невыпущенный релиз этого проекта."));
        LocalDate today = LocalDate.now(ZoneId.of("Europe/Moscow"));
        if (data.deadline().isBefore(today) ||
        data.deadline().isAfter(release.getPlannedDate())) {
            throw ApiException.validation("deadline", "Дедлайн должен быть от сегодня до даты релиза включительно");
        }
        Member reviewer = members.findByIdAndProjectIdAndActiveTrue(data.reviewerId(), projectId)
                .filter(Member::canReview)
                .orElseThrow(() -> ApiException.validation("reviewerId","Выберите активного тестировщика или руководителя"));
        Member assignee = null;
        if (data.assigneeId() != null) {
            assignee = members.findByIdAndProjectIdAndActiveTrue(data.assigneeId(), projectId)
                    .filter(member -> member.getRoles().contains(Role.DEVELOPER))
                    .orElseThrow(() -> ApiException.validation("assigneeId", "Выберите активного разработчика"));
            if (assignee.getUser().getId().equals(reviewer.getUser().getId())) {
                throw ApiException.validation("assigneeId", "Исполнитель и проверяющий должны быть разными людьми");
            }
        }

        String basis = data.basis().strip();
        bug.confirmPlan(release,data.deadline(),basis,data.priority(),reviewer,assignee,data.blocksRelease());

        try {
            bugs.flush();
        } catch (OptimisticLockingFailureException e) {
            throw ApiException.conflict("Баг уже изменился. Обновите карточку");
        }
        history.save(new HistoryEntry(UUID.randomUUID(), bug, actor, Instant.now(),"CONFIRMED", "status",
                "NEW","OPEN", basis));
        return view(bug);
    }


    @Transactional(readOnly = true)
    public BugView get(UUID actorId, UUID bugId) { return view(requireBug(actorId, bugId)); }

    @Transactional(readOnly = true)
    public List<HistoryView> history(UUID actorId, UUID bugId) {
        requireBug(actorId, bugId);
        return history.findByBugIdOrderByCreatedAtAsc(bugId).stream().map(h -> new HistoryView(
            h.getId(), h.getActor().getUser().getName(), h.getCreatedAt(), h.getAction(),
            h.getField(), h.getBefore(), h.getAfter(), h.getComment())).toList();
    }

    @Transactional(readOnly = true)
    public BugPage list(UUID actorId, UUID projectId, String query, BugStatus status, Priority priority, int page) {
        access.requireMember(actorId, projectId);
        if (page < 0 || page > 100000) throw new ApiException(org.springframework.http.HttpStatus.BAD_REQUEST, "VALIDATION", "Некорректная страница.");
        Specification<Bug> spec = (root, q, cb) -> cb.equal(root.get("project").get("id"), projectId);
        if (status != null) spec = spec.and((root, q, cb) -> cb.equal(root.get("status"), status));
        if (priority != null) spec = spec.and((root, q, cb) -> cb.equal(root.get("priority"), priority));
        if (query != null && !query.isBlank()) {
            if (query.length() > 200) throw new ApiException(org.springframework.http.HttpStatus.BAD_REQUEST, "VALIDATION", "Поисковая строка слишком длинная.");
            String text = query.strip().toLowerCase(Locale.ROOT);
            String escaped = text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            spec = spec.and((root, q, cb) -> cb.or(
                cb.like(cb.lower(root.get("title")), "%" + escaped + "%", '\\'),
                cb.equal(cb.lower(cb.concat(cb.concat(root.get("project").get("key"), "-"), root.get("number").as(String.class))), text)));
        }
        var result = bugs.findAll(spec, PageRequest.of(page, 25, Sort.by(Sort.Direction.DESC, "number")));
        return new BugPage(result.getContent().stream().map(this::view).toList(), result.getTotalElements(), page, result.getTotalPages());
    }

    private Bug requireBug(UUID actorId, UUID bugId) {
        Bug bug = bugs.findById(bugId).orElseThrow(ApiException::notFound);
        access.requireMember(actorId, bug.getProject().getId());
        return bug;
    }

    private BugView view(Bug b) {
        Member reviewer = b.getReviewer();
        Member assignee = b.getAssignee();
        Release release = b.getTargetRelease();

        return new BugView(b.getId(), b.getProject().getId(), b.getProject().getKey() + "-" + b.getNumber(),
            b.getTitle(), b.getDescription(), b.getSteps(), b.getExpected(), b.getActual(), b.getEnvironment(),
            b.getSeverity(), b.getPriority(), b.getStatus(), b.getAuthor().getUser().getName(),
            b.getReviewer() == null ? null : b.getReviewer().getUser().getName(), b.getCreatedAt(), b.getRevision(),
                reviewer == null ? null : reviewer.getId(), assignee == null ? null : assignee.getId(),
                assignee == null ? null : assignee.getUser().getName(), release == null ? null : release.getId(),
                release == null ? null : release.getVersion(),b.getDeadline(),b.getBasis(),b.isBlocksRelease());
    }
}
