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
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

@Service
public class BugService {
    private final FixRepository fixes;
    private final NotificationService notifications;
    private final BugRepository bugs;
    private final ProjectRepository projects;
    private final HistoryEntryRepository history;
    private final ProjectService access;
    private final ReleaseRepository releases;
    private final MemberRepository members;

    public BugService(BugRepository bugs, ProjectRepository projects,
                      HistoryEntryRepository history, ProjectService access, ReleaseRepository releases,
                      MemberRepository members, FixRepository fixes,
                      NotificationService notifications) {
        this.fixes = fixes;
        this.notifications = notifications;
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
        bugs.saveAndFlush(bug);
        history.save(new HistoryEntry(UUID.randomUUID(), bug, actor, now, "CREATED", "status", null, "NEW", null));
        notifications.emit(bug, "CREATED", null);
        return view(bug);
    }

    @Transactional
    public BugView confirm(UUID actorId, UUID bugId, ConfirmBugRequest data) {
        return savePlan(actorId, bugId, data, BugStatus.NEW, null);
    }

    @Transactional
    public BugView updatePlan(UUID actorId, UUID bugId, ConfirmBugRequest data) {
        return savePlan(actorId, bugId, data, null, null);
    }
    @PersistenceContext
    private EntityManager entityManager;
    private static final List<BugStatus> ACTIVE_WORK_STATUSES = List.of(BugStatus.IN_PROGRESS, BugStatus.RETURNED);
    private record WorkContext(Member actor, Bug bug) {}


    @Transactional
    public BugView restore(UUID actorId, UUID bugId, RestoreBugRequest data) {
        return savePlan(actorId, bugId, data.plan(), BugStatus.REJECTED, data.reason().strip());
    }

    private BugView savePlan(UUID actorId, UUID bugId, ConfirmBugRequest data, BugStatus from, String reason) {
        UUID projectId = bugs.findProjectId(bugId).orElseThrow(ApiException::notFound);
        projects.lockById(projectId).orElseThrow(ApiException::notFound);

        Member actor = access.requireMember(actorId, projectId);
        if (!actor.getRoles().contains(Role.MANAGER)) {
            throw ApiException.forbidden();
        }

        Bug bug = bugs.findById(bugId).orElseThrow(ApiException::notFound);
        requireRevision(bug, data.expectedRevision());

        BugStatus status = bug.getStatus();
        boolean active = status == BugStatus.IN_PROGRESS || status == BugStatus.RETURNED;
        if (from != null && status != from) {
            throw ApiException.conflict(from == BugStatus.NEW ? "Подтвердить можно только новый баг"
                : "Восстановить можно только отклонённый баг.");
        }
        if (from == null && status != BugStatus.OPEN && !active) {
            throw ApiException.conflict("В этом статусе план изменить нельзя");
        }
        Release release = releases.findByIdAndProjectId(data.targetReleaseId(), projectId)
                .filter(candidate -> !candidate.isReleased())
                .orElseThrow(() -> ApiException.validation("targetReleaseId", "Выберете невыпущенный релиз этого проекта."));
        LocalDate today = LocalDate.now(ZoneId.of("Europe/Moscow"));
        if ((data.deadline().isBefore(today) && (from != null || !data.deadline().equals(bug.getDeadline()))) ||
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
            long activeCount = bugs.countByPlan_AssigneeIdAndStatusInAndIdNot(assignee.getId(),List.of(BugStatus.IN_PROGRESS, BugStatus.RETURNED), bugId);
            if (activeCount >= 3) {
                throw ApiException.validation("assigneeId", "У исполнителя уже три активных бага");
            }
        }

        String basis = data.basis().strip();
        if (from == null && bug.getPriority() == data.priority()
                && bug.getTargetRelease() != null && bug.getTargetRelease().getId().equals(data.targetReleaseId())
                && data.deadline().equals(bug.getDeadline())
                && basis.equals(bug.getBasis())
                && bug.getReviewer() != null && bug.getReviewer().getId().equals(data.reviewerId())
                && Objects.equals(previousAssignee == null ? null : previousAssignee.getId(), data.assigneeId())
                && bug.isBlocksRelease() == data.blocksRelease()) {
            return view(bug);
        }
        boolean restoring = from == BugStatus.REJECTED;
        String before = restoring ? rejectionSnapshot(bug) : from == null ? planSnapshot(bug) : BugStatus.NEW.name();
        if (restoring) bug.clearRejection();

        if (from != null) {
            bug.confirmPlan(release,data.deadline(),basis,data.priority(),reviewer,assignee, data.blocksRelease());
        } else {
            bug.updatePlan(release,data.deadline(),basis,data.priority(),reviewer,assignee, data.blocksRelease());
        }

        flushBug();
        history.save(new HistoryEntry(
                UUID.randomUUID(), bug, actor, Instant.now(),
                restoring ? "RESTORED" : from == null ? "PLAN_UPDATED" : "CONFIRMED",
                from == null ? "plan" : "status",
                before,
                from == null ? planSnapshot(bug) : "OPEN: " + planSnapshot(bug),
                restoring ? reason : basis));
        notifications.emit(bug, restoring ? "RESTORED" : from == null ? "PLAN_UPDATED" : "CONFIRMED", previousAssignee);
        return view(bug);
    }

    private String rejectionSnapshot(Bug bug) {
        Bug related = bug.getRelatedBug();
        return "REJECTED: " + bug.getResolution() + (related == null ? "" : " " + bugCode(related));
    }

    @Transactional
    public BugView reopen(UUID actorId, UUID bugId, RepeatBugRequest data) {
        UUID projectId = bugs.findProjectId(bugId).orElseThrow(ApiException::notFound);
        projects.lockById(projectId).orElseThrow(ApiException::notFound);
        Member actor = access.requireMember(actorId, projectId);
        if (!actor.canReview()) throw ApiException.forbidden();
        Bug bug = bugs.findById(bugId).orElseThrow(ApiException::notFound);
        Release fixed = requireClosedRelease(bug, data.expectedRevision());
        if (fixed.isReleased()) throw ApiException.conflict("После выпуска создайте новый связанный баг.");

        bug.reopen();
        flushBug();
        history.save(new HistoryEntry(UUID.randomUUID(), bug, actor, Instant.now(), "REOPENED", "status",
            "CLOSED: " + fixed.getVersion(), "OPEN", data.reason().strip()));
        notifications.emit(bug, "REOPENED", null);
        return view(bug);
    }

    @Transactional
    public BugView reportRecurrence(UUID actorId, UUID bugId, RepeatBugRequest data) {
        UUID projectId = bugs.findProjectId(bugId).orElseThrow(ApiException::notFound);
        Project project = projects.lockById(projectId).orElseThrow(ApiException::notFound);
        Member actor = access.requireMember(actorId, projectId);
        if (!actor.canCreateBug()) throw ApiException.forbidden();
        Bug original = bugs.findById(bugId).orElseThrow(ApiException::notFound);
        if (!requireClosedRelease(original, data.expectedRevision()).isReleased()) {
            throw ApiException.conflict("Релиз ещё не выпущен. Переоткройте исходный баг.");
        }

        Instant now = Instant.now();
        Bug recurrence = new Bug(UUID.randomUUID(), project, project.allocateBugNumber(), actor,
            actor.canReview() ? actor : null, original.getTitle(), original.getDescription(), original.getSteps(),
            original.getExpected(), original.getActual(), original.getEnvironment(), original.getSeverity(),
            original.getPriority(), BugStatus.NEW, 0, now);
        recurrence.linkRecurrence(original);
        bugs.saveAndFlush(recurrence);
        history.save(new HistoryEntry(UUID.randomUUID(), recurrence, actor, now, "RECURRENCE_REPORTED",
            "relatedBug", null, bugCode(original), data.reason().strip()));
        notifications.emit(recurrence, "CREATED", null);
        return view(recurrence);
    }

    private Release requireClosedRelease(Bug bug, Long revision) {
        requireRevision(bug, revision);
        if (bug.getStatus() != BugStatus.CLOSED || bug.getFixedRelease() == null) {
            throw ApiException.conflict("Нужен закрытый баг с указанным релизом исправления.");
        }
        return bug.getFixedRelease();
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
        Project project = projects.lockById(projectId).orElseThrow(ApiException::notFound);
        Member actor = access.requireMember(actorId, projectId);
        if (!actor.getRoles().contains(Role.MANAGER)) {
            throw ApiException.forbidden();
        }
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
        notifications.emit(bug, "REJECTED", null);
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

    @Transactional
    public BugView take(
            UUID actorId,
            UUID bugId,
            BugRevisionRequest data
    ) {
        WorkContext context = lockWorkContext(actorId, bugId);
        Member actor = context.actor();
        Bug bug = context.bug();

        requireDeveloper(actor);
        requireRevision(bug, data.expectedRevision());

        if (bug.getStatus() != BugStatus.OPEN) {
            throw ApiException.conflict("Взять в работу можно только открытый баг");
        }

        Member previousAssignee = bug.getAssignee();
        if (previousAssignee != null && ! previousAssignee.getId().equals(actor.getId())) {
            throw ApiException.conflict(("Баг уже назначен другому разработчику"));
        }

        requireIndependentReviewer(bug,actor);

        long activeCount = bugs.countByPlan_AssigneeIdAndStatusInAndIdNot(
                actor.getId(),
                ACTIVE_WORK_STATUSES,
                bug.getId());

        if (activeCount>=3) {
            throw ApiException.conflict("У вас уже три активных бага, завершите или освободите работу");
        }

        bug.take(actor);
        flushBug();

        recordStatusChange(
                bug,
                actor,
                "TAKEN",
                BugStatus.OPEN,
                BugStatus.IN_PROGRESS,
                "Исполнитель" + memberName(previousAssignee) + "->" + memberName(actor)
        );

        notifications.emit(bug, "TAKEN", previousAssignee);
        return view(bug);
    }

    @Transactional
    public BugView refuse(
            UUID actorId,
            UUID bugId,
            RefuseBugRequest data
    ) {
        WorkContext context = lockWorkContext(actorId, bugId);
        Member actor = context.actor();
        Bug bug = context.bug();

        Member previousAssignee= bug.getAssignee();

        boolean manager = actor.getRoles().contains(Role.MANAGER);
        boolean ownAssignment = previousAssignee != null && previousAssignee.getId().equals(actor.getId());

        if (!manager && !ownAssignment) {
            throw ApiException.forbidden();
        }
        requireRevision (bug, data.expectedRevision());
        if (bug.getStatus() != BugStatus.IN_PROGRESS) {
            throw ApiException.conflict("Отказаться можно только от бага в работе");
        }
        String reason = data.reason() == null ? "" : data.reason().strip();

        if (reason.isBlank() || reason.length() > 2000) {
            throw ApiException.validation("reason", "Укажите причину от 1 до 2000 символов");
        }
        bug.refuse();
        flushBug();

        recordStatusChange(
                bug,
                actor,
                "REFUSED",
                BugStatus.IN_PROGRESS,
                BugStatus.OPEN,
                reason + "\nИсполнитель: " + memberName(previousAssignee) + "-> -"
        );

        notifications.emit(bug, "REFUSED", null);
        return view(bug);
    }

    @Transactional
    public BugView resume(
            UUID actorId,
            UUID bugId,
            BugRevisionRequest data
    ) {
        WorkContext context = lockWorkContext(actorId,bugId);
        Member actor = context.actor();
        Bug bug = context.bug();

        requireDeveloper(actor);

        if(bug.getAssignee()==null || !bug.getAssignee().getId().equals(actor.getId())) {
            throw ApiException.forbidden();
        }

        requireRevision(bug, data.expectedRevision());

        if(bug.getStatus()!=BugStatus.RETURNED) {
            throw ApiException.conflict("Продолжить работу можно только над возвращённым багом");
        }

        requireIndependentReviewer(bug,actor);
        bug.resume();
        flushBug();

        recordStatusChange(
                bug,
                actor,
                "RESUMED",
                BugStatus.RETURNED,
                BugStatus.IN_PROGRESS,
                null
        );
        return view(bug);
    }


    @Transactional
    public BugView submit(UUID actorId, UUID bugId, SubmitFixRequest data) {
        WorkContext context = lockWorkContext(actorId, bugId);
        Member actor = context.actor();
        Bug bug = context.bug();
        requireDeveloper(actor);
        if (bug.getAssignee() == null || !bug.getAssignee().getId().equals(actor.getId())) {
            throw ApiException.forbidden();
        }
        requireRevision(bug, data.expectedRevision());
        if (bug.getStatus() != BugStatus.IN_PROGRESS) {
            throw ApiException.conflict("Передать исправление можно только из статуса «В работе»");
        }
        requireIndependentReviewer(bug, actor);
        String description = data.description() == null ? "" : data.description().strip();
        if (description.isBlank() || description.length() > 5000) {
            throw ApiException.validation("description", "Укажите описание от 1 до 5000 символов");
        }
        List<String> links = validateFixLinks(data.links());
        if (data.releaseId() == null) {
            throw ApiException.validation("releaseId", "Выберите релиз");
        }
        Release release = releases.lockForSubmit(data.releaseId(), bug.getProject().getId())
                .filter(candidate -> !candidate.isReleased())
                .orElseThrow(() -> ApiException.validation("releaseId",
                        "Выберите невыпущенный релиз этого проекта"));

        int ordinal = fixes.lastOrdinal(bugId) + 1;
        Instant now = Instant.now();
        fixes.save(new Fix(bug, actor, release, ordinal, description, links, now));
        bug.submit();
        flushBug();
        recordStatusChange(bug, actor, "FIX_SUBMITTED", BugStatus.IN_PROGRESS,
                BugStatus.IN_REVIEW, "Попытка №" + ordinal + ", релиз " + release.getVersion());
        notifications.emit(bug, "FIX_SUBMITTED", null);
        return view(bug);
    }

    @Transactional
    public BugView review(UUID userId, UUID bugId, ReviewFixRequest data) {
        WorkContext context = lockWorkContext(userId, bugId);
        Member actor = context.actor();
        Bug bug = context.bug();
        Member assignee = bug.getAssignee();
        if (!actor.canReview() || bug.getReviewer() == null || !actor.getId().equals(bug.getReviewer().getId())
                || assignee == null || actor.getUser().getId().equals(assignee.getUser().getId())) {
            throw ApiException.forbidden();
        }
        requireRevision(bug, data.expectedRevision());
        if (bug.getStatus() != BugStatus.IN_REVIEW) {
            throw ApiException.conflict("Баг не находится на проверке");
        }
        Fix attempt = fixes.findByBugIdOrderByOrdinalDesc(bugId).stream().findFirst()
                .orElseThrow(() -> ApiException.conflict("Текущая попытка не найдена"));
        if (!attempt.getId().equals(data.attemptId()) || attempt.getAccepted() != null) {
            throw ApiException.conflict("Проверить можно только текущую попытку без решения");
        }
        String reason = data.reason() == null ? "" : data.reason().strip();
        if (!data.accepted() && reason.isEmpty()) {
            throw ApiException.validation("reason", "Укажите причину возврата");
        }
        attempt.decide(actor, data.accepted(), reason.isEmpty() ? null : reason, Instant.now());
        if (data.accepted()) bug.acceptFix(attempt.getRelease());
        else bug.returnFix();
        flushBug();
        String event = data.accepted() ? "FIX_ACCEPTED" : "RETURNED";
        recordStatusChange(bug, actor, event, BugStatus.IN_REVIEW, bug.getStatus(),
                "Попытка №" + attempt.getOrdinal() + (reason.isEmpty() ? "" : ": " + reason));
        notifications.emit(bug, event, null);
        return view(bug);
    }

    private List<String> validateFixLinks(List<String> values) {
        if (values == null || values.isEmpty() || values.size() > 20) {
            throw ApiException.validation("links", "Укажите от 1 до 20 HTTPS-ссылок на коммиты или MR");
        }
        List<String> result = new ArrayList<>();
        for (String value : values) {
            String link = value == null ? "" : value.strip();
            try {
                java.net.URI uri = new java.net.URI(link);
                if (link.isBlank() || link.length() > 2048
                        || !"https".equalsIgnoreCase(uri.getScheme())
                        || uri.getHost() == null || uri.getUserInfo() != null) {
                    throw new java.net.URISyntaxException(link, "Invalid HTTPS URL");
                }
            } catch (java.net.URISyntaxException exception) {
                throw ApiException.validation("links", "Каждая ссылка должна быть HTTPS URL до 2048 символов");
            }
            result.add(link);
        }
        return List.copyOf(result);
    }

    @Transactional(readOnly = true)
    public List<FixView> fixes(UUID actorId, UUID bugId) {
        requireBug(actorId, bugId);
        return fixes.findByBugIdOrderByOrdinalDesc(bugId).stream().map(f -> new FixView(
                f.getId(), f.getOrdinal(), f.getRelease().getId(), f.getRelease().getVersion(),
                f.getAuthor().getUser().getName(), f.getDescription(), f.getLinks(),
                f.getSubmittedAt(), f.getAccepted(), f.getReviewer() == null ? null : f.getReviewer().getUser().getName(),
                f.getReviewedAt(), f.getReviewComment())).toList();
    }

    private WorkContext lockWorkContext(UUID actorId, UUID bugId) {
        UUID projectId = bugs.findProjectId(bugId).orElseThrow(ApiException::notFound);
        projects.lockById(projectId).orElseThrow(ApiException::notFound);
        Member actor = access.requireMember(actorId, projectId);
        members.lockById(actor.getId()).orElseThrow(ApiException::notFound);
        entityManager.refresh(actor);

        if (!actor.isActive() || !actor.getProject().getId().equals(projectId) || !actor.getUser().getId().equals(actorId)) {
            throw ApiException.notFound();
        }
        Bug bug = bugs.lockById(bugId).orElseThrow(ApiException::notFound);

        return new WorkContext(actor, bug);
    }

    private void requireDeveloper(Member actor) {
        if (!actor.getRoles().contains(Role.DEVELOPER)) {
            throw ApiException.forbidden();
        }
    }
    private void requireRevision(Bug bug, Long expectedRevision) {
        if (expectedRevision == null ||expectedRevision<0) {
            throw ApiException.validation("expectedRevision", "Передайте корректную версию карточки");
        }
        if (bug.getRevision() != expectedRevision.longValue()) {
            throw ApiException.conflict("Карточка устарела. Загрузите актуальные данные");
        }
    }
    private void requireIndependentReviewer(Bug bug, Member assignee) {
        Member reviewer = bug.getReviewer();

        if (reviewer == null || !reviewer.isActive() || !reviewer.canReview() || !reviewer.getProject().getId().equals(bug.getProject().getId())) {
            throw ApiException.conflict("У бага должен быть активный проверяющий этого проекта");
        }
        if(reviewer.getUser().getId().equals(assignee.getUser().getId())) {
            throw ApiException.conflict("Исполнитель не может проверять собственное исправление");
        }
    }

    private void recordStatusChange(
            Bug bug,
            Member actor,
            String action,
            BugStatus before,
            BugStatus after,
            String comment
    ) {
        history.save(new HistoryEntry(
                UUID.randomUUID(),
                bug,
                actor,
                Instant.now(),
                action,
                "status",
                before.name(),
                after.name(),
                comment
        ));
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
        if (priority != null) spec = spec.and((root, q, cb) -> cb.equal(root.get("plan").get("priority"), priority));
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
                b.getRelatedBug() == null ? null : bugCode(b.getRelatedBug()),
                b.getFixedRelease() == null ? null : b.getFixedRelease().getVersion(),
                b.getFixedRelease() != null && b.getFixedRelease().isReleased(), b.getReopenCount(), b.getAuthor().getId());
    }
}
