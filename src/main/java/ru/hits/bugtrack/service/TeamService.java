package ru.hits.bugtrack.service;

import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hits.bugtrack.dto.TeamDtos.*;
import ru.hits.bugtrack.model.*;
import ru.hits.bugtrack.repository.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

@Service
@Transactional
public class TeamService {
    private final ProjectRepository projects;
    private final MemberRepository members;
    private final UserRepository users;
    private final BugRepository bugs;
    private final FixRepository fixes;
    private final InvitationRepository invitations;
    private final HistoryEntryRepository history;
    private final ProjectService access;
    private final EntityManager em;
    private final JdbcTemplate jdbc;
    private final NotificationService notifications;
    private final SecureRandom random = new SecureRandom();

    public TeamService(ProjectRepository projects, MemberRepository members,
                       UserRepository users, BugRepository bugs, FixRepository fixes,
                       InvitationRepository invitations, HistoryEntryRepository history,
                       ProjectService access, EntityManager em, JdbcTemplate jdbc, NotificationService notifications) {
        this.projects = projects;
        this.members = members;
        this.users = users;
        this.bugs = bugs;
        this.fixes = fixes;
        this.invitations = invitations;
        this.history = history;
        this.access = access;
        this.em = em;
        this.jdbc = jdbc;
        this.notifications = notifications;
    }

    private Member manager(UUID actorId, UUID projectId) {
        Member actor = access.requireMember(actorId, projectId);
        if (!actor.getRoles().contains(Role.MANAGER)) throw ApiException.forbidden();
        return actor;
    }

    private Project lock(UUID projectId) {
        return projects.lockById(projectId).orElseThrow(ApiException::notFound);
    }

    private Set<Role> validRoles(Set<Role> roles) {
        if (roles == null || roles.isEmpty() || roles.stream().anyMatch(Objects::isNull)) {
            throw ApiException.validation("roles", "Выберите хотя бы одну роль");
        }
        return Set.copyOf(roles);
    }

    @Transactional(readOnly = true)
    public List<TeamMemberView> list(UUID actorId, UUID projectId) {
        access.requireMember(actorId, projectId);
        return members.findByProjectIdAndActiveTrueOrderByUserNameAsc(projectId)
                .stream().map(this::view).toList();
    }

    @Transactional(readOnly = true)
    public MemberImpact impact(UUID actorId, UUID projectId, UUID memberId) {
        manager(actorId, projectId);
        Member member = activeMember(projectId, memberId);
        return new MemberImpact(view(member), affected(projectId, memberId).stream()
                .map(b -> new AssignmentView(b.getId(),
                        b.getProject().getKey() + "-" + b.getNumber(),
                        b.getStatus().name(), same(b.getAssignee(), member),
                        same(b.getReviewer(), member),
                        b.getAssignee() == null ? null : b.getAssignee().getId()))
                .toList());
    }

    public InviteView invite(UUID actorId, UUID projectId, InviteRequest data) {
        Project project = lock(projectId);
        Member actor = manager(actorId, projectId);
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Invitation invite = invitations.save(new Invitation(project, actor, hash(token),
                validRoles(data.roles()), Instant.now()));
        return view(invite, token);
    }

    @Transactional(readOnly = true)
    public List<InviteView> invitations(UUID actorId, UUID projectId) {
        manager(actorId, projectId);
        return invitations.findByProjectIdOrderByCreatedAtDesc(projectId).stream()
                .map(i -> view(i, null)).toList();
    }

    public void revoke(UUID actorId, UUID projectId, UUID invitationId) {
        lock(projectId);
        manager(actorId, projectId);
        invitations.findByIdAndProjectId(invitationId, projectId)
                .orElseThrow(ApiException::notFound).revoke();
    }

    @Transactional(readOnly = true)
    public InviteView preview(String token) {
        Invitation invite = byToken(token);
        requireUsable(invite);
        return view(invite, null);
    }

    public UUID join(UUID actorId, String token) {
        Invitation invite = byToken(token);
        UUID projectId = invite.getProject().getId();
        lock(projectId);
        // Отзыв мог завершиться, пока запрос ожидал блокировку проекта.
        em.refresh(invite);
        requireUsable(invite);
        Member member = members.findByUserIdAndProjectId(actorId, projectId).orElse(null);
        if (member != null && member.isActive()) return projectId;
        String action;
        Set<Role> before = member == null ? Set.of() : member.getRoles();
        if (member == null) {
            member = members.save(new Member(UUID.randomUUID(),
                    users.findById(actorId).orElseThrow(ApiException::unauthorized),
                    invite.getProject(), true, invite.getRoles()));
            action = "JOINED";
        } else {
            member.activate(invite.getRoles());
            action = "REACTIVATED";
        }
        em.flush();
        event(member, member, action, before, member.getRoles(), null);
        notifyManagers(projectId, action, null);
        return projectId;
    }

    public TeamMemberView changeRoles(UUID actorId, UUID projectId, UUID memberId,
                                      ChangeMemberRequest data) {
        return change(actorId, projectId, memberId, data.expectedRevision(),
                validRoles(data.roles()), false, null, data.replacements());
    }

    public void remove(UUID actorId, UUID projectId, UUID memberId, RemoveMemberRequest data) {
        String reason = data.reason() == null ? "" : data.reason().strip();
        if (reason.isBlank() || reason.length() > 2000) {
            throw ApiException.validation("reason", "Укажите причину от 1 до 2000 символов");
        }
        change(actorId, projectId, memberId, data.expectedRevision(),
                Set.of(), true, reason, data.replacements());
    }

    private TeamMemberView change(UUID actorId, UUID projectId, UUID memberId,
                                  Long revision, Set<Role> roles, boolean removing,
                                  String reason, Map<UUID, UUID> replacements) {
        lock(projectId);
        Member actor = manager(actorId, projectId);
        Member member = activeMember(projectId, memberId);
        members.lockById(memberId).orElseThrow(ApiException::notFound);
        if (revision == null || member.getRevision() != revision) {
            throw ApiException.conflict("Участник изменился. Обновите страницу");
        }
        if (replacements == null) {
            throw ApiException.validation("replacements", "Передайте выбранные замены");
        }

        Set<Role> before = member.getRoles();
        List<Member> team = members.findByProjectIdAndActiveTrueOrderByUserNameAsc(projectId);
        boolean losesManager = before.contains(Role.MANAGER) && !roles.contains(Role.MANAGER);
        if (losesManager && team.stream()
                .filter(m -> m.getRoles().contains(Role.MANAGER)).count() == 1) {
            throw ApiException.conflict("Нельзя исключить последнего руководителя или снять его роль");
        }
        boolean losesDeveloper = removing ||
                before.contains(Role.DEVELOPER) && !roles.contains(Role.DEVELOPER);
        boolean losesReviewer = removing ||
                member.canReview() && !roles.contains(Role.MANAGER) && !roles.contains(Role.TESTER);
        List<Bug> affected = affected(projectId, memberId);
        if (!removing && affected.stream().anyMatch(bug ->
                (losesDeveloper && same(bug.getAssignee(), member))
                        || (losesReviewer && same(bug.getReviewer(), member)))) {
            throw ApiException.conflict("Сначала передайте назначения другому участнику");
        }
        Map<UUID, Member> selected = new HashMap<>();

        // Сначала проверяем ВСЕ замены; только затем меняем данные.
        for (Bug bug : affected) {
            if (!losesReviewer || !same(bug.getReviewer(), member)) continue;
            UUID replacementId = replacements.get(bug.getId());
            Member replacement = team.stream()
                    .filter(m -> m.getId().equals(replacementId))
                    .filter(Member::canReview)
                    .filter(m -> !same(m, member))
                    .filter(m -> !same(m, bug.getAssignee()))
                    .findFirst().orElseThrow(() -> ApiException.validation("replacements",
                            "Для " + bug.getProject().getKey() + "-" + bug.getNumber()
                                    + " выберите другого активного тестировщика или руководителя,"
                                    + " который не является исполнителем"));
            selected.put(bug.getId(), replacement);
        }

        for (Bug bug : affected) {
            boolean free = losesDeveloper && same(bug.getAssignee(), member);
            Member replacement = selected.get(bug.getId());
            if (!free && replacement == null) continue;
            String beforeState = snapshot(bug);
            List<String> comments = new ArrayList<>();
            if (free) {
                if (bug.getStatus() == BugStatus.IN_REVIEW) {
                    Fix attempt = fixes.findByBugIdOrderByOrdinalDesc(bug.getId()).stream()
                            .findFirst().orElseThrow(() -> ApiException.conflict("Не найдена текущая попытка"));
                    if (attempt.getAccepted() != null) {
                        throw ApiException.conflict("Текущая попытка уже проверена");
                    }
                    comments.add("Попытка №" + attempt.getOrdinal()
                            + " прервана. Результат не определён. Требуется новая попытка.");
                }
                bug.refuse();
                comments.add("Исполнитель снят, план сохранён.");
            }
            if (replacement != null) {
                bug.replaceReviewer(replacement);
                comments.add("Проверка передана: " + replacement.getUser().getName());
                notifyMember(replacement, "REVIEWER_REPLACED", bug.getId());
            }
            history.save(new HistoryEntry(UUID.randomUUID(), bug, actor, Instant.now(),
                    "MEMBERSHIP_CHANGED", "assignment", beforeState, snapshot(bug),
                    String.join(" ", comments) + (reason == null ? "" : " Причина: " + reason)));
        }

        if (removing) member.deactivate();
        else member.changeRoles(roles);
        em.flush();
        String action = removing ? "MEMBER_REMOVED" : "ROLES_CHANGED";
        event(actor, member, action, before, removing ? Set.of() : roles, reason);
        notifyManagers(projectId, action, null);
        return view(member);
    }

    private List<Bug> affected(UUID projectId, UUID memberId) {
        return bugs.findMemberAssignments(projectId, memberId);
    }

    private Member activeMember(UUID projectId, UUID memberId) {
        return members.findByIdAndProjectIdAndActiveTrue(memberId, projectId)
                .orElseThrow(ApiException::notFound);
    }

    private boolean same(Member a, Member b) {
        return a != null && b != null && a.getId().equals(b.getId());
    }

    private String snapshot(Bug bug) {
        return bug.getStatus() + "; assignee="
                + (bug.getAssignee() == null ? "-" : bug.getAssignee().getId())
                + "; reviewer=" + (bug.getReviewer() == null ? "-" : bug.getReviewer().getId());
    }

    private TeamMemberView view(Member m) {
        return new TeamMemberView(m.getId(), m.getUser().getName(), m.getRoles(), m.getRevision());
    }

    private InviteView view(Invitation i, String token) {
        return new InviteView(i.getId(), i.getProject().getId(), i.getProject().getName(),
                i.getRoles(), i.getCreatedAt(), i.getExpiresAt(), i.isRevoked(), token);
    }

    private Invitation byToken(String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) throw ApiException.notFound();
        return invitations.findByTokenHash(hash(token)).orElseThrow(ApiException::notFound);
    }

    private void requireUsable(Invitation i) {
        if (i.isRevoked() || !Instant.now().isBefore(i.getExpiresAt())) {
            throw ApiException.conflict("Приглашение отозвано или срок его действия истёк");
        }
    }

    private String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void event(Member actor, Member target, String action, Set<Role> before,
                       Set<Role> after, String reason) {
        jdbc.update("""
                INSERT INTO membership_events
                (id, project_id, actor_id, member_id, action, before_roles, after_roles, reason, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), target.getProject().getId(), actor.getId(), target.getId(),
                action, before.stream().sorted().toList().toString(),
                after.stream().sorted().toList().toString(), reason, Timestamp.from(Instant.now()));
    }

    private void notifyManagers(UUID projectId, String event, UUID bugId) {
        members.findByProjectIdAndActiveTrueOrderByUserNameAsc(projectId).stream()
                .filter(m -> m.getRoles().contains(Role.MANAGER))
                .forEach(m -> notifyMember(m, event, bugId));
    }

    private void notifyMember(Member member, String event, UUID bugId) {
        notifications.insert(member.getProject().getId(), bugId, member.getId(), event);
    }
}
