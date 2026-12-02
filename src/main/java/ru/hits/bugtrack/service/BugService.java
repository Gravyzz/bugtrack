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
        return savePlan(actorId,bugId,data,true);
    }

    @Transactional
    public BugView updatePlan(UUID actorId, UUID bugId, ConfirmBugRequest data) {
        return savePlan(actorId,bugId,data,false);
    }


    private BugView savePlan(UUID actorId, UUID bugId, ConfirmBugRequest data, boolean confirming) {
        Bug bug = bugs.findById(bugId).orElseThrow(ApiException::notFound);
        UUID projectId = bug.getProject().getId();
        Member actor = access.requireMember(actorId, projectId);
        if (!actor.getRoles().contains(Role.MANAGER)) {
            throw ApiException.forbidden();
        }

        if (bug.getRevision() != data.expectedRevision()) {
            throw ApiException.conflict("Карточка устарела. Обновите её");
        }
        BugStatus status = bug.getStatus();
        boolean active = status == BugStatus.IN_PROGRESS || status == BugStatus.RETURNED;
        if (confirming && status != BugStatus.NEW) {
            throw ApiException.conflict("Подтвердить можно только новый баг");
        }
        if (!confirming && status != BugStatus.OPEN && !active) {
            throw ApiException.conflict("В этом статусе план изменить нельзя");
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
                .orElseThrow(() -> ApiException.validation("reviewerId", "Выберите активного тестировщика или руководителя"));
        Member assignee = null;
        if (data.assigneeId() != null) {
            assignee = members.findByIdAndProjectIdAndActiveTrue(data.assigneeId(), projectId)
                    .filter(member -> member.getRoles().contains(Role.DEVELOPER))
                    .orElseThrow(() -> ApiException.validation("assigneeId", "Выберите активного разработчика"));
            if (assignee.getUser().getId().equals(reviewer.getUser().getId())) {
                throw ApiException.validation("assigneeId", "Исполнитель и проверяющий должны быть разными людьми");
            }
        }

        if (active && assignee == null) {
            throw ApiException.validation("assigneeId", "У активного бага должен быть исполнитель");
        }
        Member previousAssignee = bug.getAssignee();
        if (active && (previousAssignee == null || !previousAssignee.getId().equals(assignee.getId()))) {
            members.lockById(assignee.getId()).orElseThrow(ApiException::notFound);
            long activeCount = bugs.countByassigneeIdAndStatusInAndIdNot(assignee.getId(),List.of(BugStatus.IN_PROGRESS, BugStatus.RETURNED), bugId);
            if (activeCount >= 3) {
                throw ApiException.validation("assigneeId", "У исполнителя уже три активных бага");
            }
        }

        String basis = data.basis().strip();
        String before = confirming ? null : planSnapshot(bug);

        if (confirming) {
            bug.confirmPlan(release,data.deadline(),basis,data.priority(),reviewer,assignee, data.blocksRelease());
        } else {
            bug.updatePlan(release,data.deadline(),basis,data.priority(),reviewer,assignee, data.blocksRelease());
        }

        flushBug();
        history.save(new HistoryEntry(
                UUID.randomUUID(), bug, actor, Instant.now(),
                confirming ? "CONFIRMED" : "PLAN_UPDATED",
                confirming ? "status" : "plan",
                confirming ? "NEW" : before,
                confirming ? "OPEN" : planSnapshot(bug),
                basis));
        return view(bug);
    }

    private void flushBug() {
        try {
            bugs.flush();
        } catch (OptimisticLockingFailureException exception){
            throw ApiException.conflict("Баг уже изменился. Обновите карточку");
        }
    }

    private String planSnapshot(Bug bug) {
        Release release = bug.getTargetRelease();
        Member reviewer = bug.getReviewer();
        Member assignee = bug.getAssignee();

        return "Релиз: %s; дедлайн %s; приоритет: %s; проверяющий: %s; ".concat(
                "исполнитель: %s; мешает выпуску: %s; основание: %s;").formatted(release == null ? "-" : release.getVersion(),
                bug.getDeadline(), bug.getPriority(), memberName(reviewer), memberName(assignee), bug.isBlocksRelease()
        ? "Да" : "Нет", bug.getBasis());
    }

    private String memberName(Member member) {
        return member == null ? "-" : member.getUser().getName() + " (" + member.getId() + ")";
    }

    @Transactional
    public BugView reject(UUID actorId, UUID bugId, RejectBugRequest data) {
        UUID projectId = bugs.findProjectId(bugId).orElseThrow(ApiException::notFound);
        Member actor = access.requireMember(actorId, projectId);
        if (!actor.getRoles().contains(Role.MANAGER)) {
            throw ApiException.forbidden();
        }
        Project project = projects.lockById(projectId).orElseThrow(ApiException::notFound);
        Bug bug = bugs.findById(bugId).orElseThrow(ApiException::notFound);
        if (bug.getRevision() != data.expectedRevision()) {
            throw ApiException.conflict("Карточка устарела. Обновите её");
        }
        if (bug.getStatus() != BugStatus.NEW) {
            throw ApiException.conflict("Отклонить можно только новый баг");
        }
        if (data.resolution() == Resolution.FIXED) {
            throw ApiException.validation("resolution", "Выберите резолюцию отклонения");
        }
        Bug related = null;
        if (data.resolution() == Resolution.DUPLICATE) {
            related = findDuplicateTarget(project, bugId, data.duplicateCode());
        }

        bug.reject(data.resolution(), related);
        flushBug();
        String decision = data.resolution().name();
        if (related != null) {
            decision += " " + bugCode(related);
        }
        history.save(new HistoryEntry(UUID.randomUUID(), bug, actor, Instant.now(),
                "REJECTED", "status", "NEW", "REJECTED",
                decision + "\n" + data.reason().strip()));
        return view(bug);
    }
    private Bug findDuplicateTarget(Project project, UUID bugId, String rawCode) {
        String prefix = project.getKey() + "-";
        String code = rawCode == null ? "" : rawCode.strip().toUpperCase(Locale.ROOT);
        if (!code.startsWith(prefix)) {
            throw ApiException.validation("duplicateCode", "Укажите номер бага этого проекта");
        }
        int number;
        try {
            number = Integer.parseInt(code.substring(prefix.length()));
        } catch (NumberFormatException e) {
            throw ApiException.validation("duplicateCode", "Неверный номер бага");
        }
        Bug related = bugs.findByProjectIdAndNumber(project.getId(), number)
                .orElseThrow(() -> ApiException.validation("duplicateCode", "Исходный баг не найден"));
        Set<UUID> visited = new HashSet<>();
        visited.add(bugId);
        for (Bug current = related; current != null; current = current.getRelatedBug()) {
            if (!visited.add(current.getId())) {
                throw ApiException.validation("duplicateCode", "Эта ссылка образует цикл дубликатов");
            }
        }
        return related;
    }
        private String bugCode(Bug bug) {
            return bug.getProject().getKey() + "-" + bug.getNumber();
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
                release == null ? null : release.getVersion(),b.getDeadline(),b.getBasis(),b.isBlocksRelease(),b.getResolution(),
                b.getRelatedBug() == null ? null : b.getRelatedBug().getId(),
                b.getRelatedBug() == null ? null : bugCode(b.getRelatedBug()));
    }
}
