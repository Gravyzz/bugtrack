package ru.hits.bugtrack.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import ru.hits.bugtrack.dto.InsightDtos.*;
import ru.hits.bugtrack.model.*;
import java.util.*;

@Service
public class NotificationService {
    private final JdbcTemplate jdbc;
    public NotificationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void emit(Bug bug, String event, Member previousAssignee) {
        Set<UUID> recipients = new LinkedHashSet<>();
        switch (event) {
            case "CREATED", "REFUSED" -> recipients.addAll(roleRecipients(bug, "MANAGER"));
            case "CONFIRMED" -> {
                if (bug.getAssignee() == null) recipients.addAll(roleRecipients(bug, "DEVELOPER"));
                else add(recipients, bug.getAssignee());
            }
            case "PLAN_UPDATED", "TAKEN" -> {
                add(recipients, bug.getAssignee());
                if (previousAssignee != null && (bug.getAssignee() == null
                        || !previousAssignee.getId().equals(bug.getAssignee().getId()))) {
                    add(recipients, previousAssignee);
                }
            }
            case "FIX_SUBMITTED" -> add(recipients, bug.getReviewer());
            case "REJECTED", "RESTORED" -> add(recipients, bug.getAuthor());
            case "RETURNED", "REOPENED" -> add(recipients, bug.getAssignee());
            case "FIX_ACCEPTED" -> {
                add(recipients, bug.getAuthor());
                add(recipients, bug.getAssignee());
            }
            case "COMMENT_ADDED" -> {
                add(recipients, bug.getAuthor());
                add(recipients, bug.getAssignee());
                add(recipients, bug.getReviewer());
            }
            case "RELEASE_MOVED", "RELEASE_PUBLISHED" -> {
                add(recipients, bug.getAssignee());
                add(recipients, bug.getReviewer());
            }
            default -> throw new IllegalArgumentException("Событие пока не подключено: " + event);
        }
        for (UUID recipient : recipients) insert(bug.getProject().getId(), bug.getId(), recipient, event);
    }

    private List<UUID> roleRecipients(Bug bug, String role) {
        return jdbc.queryForList("""
                SELECT m.id FROM members m JOIN member_roles r ON r.member_id = m.id
                WHERE m.project_id = ? AND m.active = true AND r.role = ?
                """, UUID.class, bug.getProject().getId(), role);
    }

    private void add(Set<UUID> recipients, Member member) {
        if (member != null && member.isActive()) recipients.add(member.getId());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(UUID projectId, UUID bugId, UUID recipientId, String event) {
        jdbc.update("""
                INSERT INTO notifications(id, recipient_id, project_id, bug_id, event, created_at, is_read)
                VALUES (?, ?, ?, ?, ?, now(), false)
                """, UUID.randomUUID(), recipientId, projectId, bugId, event);
    }

    private static final String VISIBLE = """
            FROM notifications n JOIN members m ON m.id = n.recipient_id
            LEFT JOIN bugs b ON b.id = n.bug_id
            JOIN projects p ON p.id = COALESCE(n.project_id, b.project_id)
            WHERE m.user_id = ? AND m.active = true AND m.project_id = p.id
            """;

    @Transactional(readOnly = true)
    public NotificationPage list(UUID userId, int page) {
        return list(userId, page, false);
    }

    @Transactional(readOnly = true)
    public NotificationPage list(UUID userId, int page, boolean unreadOnly) {
        if (page < 0 || page > 100000) throw ApiException.validation("page", "Некорректная страница");
        String scope = VISIBLE + (unreadOnly ? " AND n.is_read = false" : "");
        long total = jdbc.queryForObject("SELECT count(*) " + scope, Long.class, userId);
        long unread = jdbc.queryForObject("SELECT count(*) " + VISIBLE + " AND n.is_read = false", Long.class, userId);
        var items = jdbc.query("""
                SELECT n.id, p.id project_id, n.bug_id, p.project_key || '-' || b.number code,
                    b.title, n.event, n.created_at, n.is_read
                """ + scope + " ORDER BY n.created_at DESC, n.id DESC LIMIT 25 OFFSET ?",
                (rs, row) -> new NotificationView(rs.getObject("id", UUID.class),
                    rs.getObject("project_id", UUID.class), rs.getObject("bug_id", UUID.class),
                    rs.getString("code"), rs.getString("title"), rs.getString("event"),
                    rs.getTimestamp("created_at").toInstant(), rs.getBoolean("is_read")), userId, page * 25);
        return new NotificationPage(items, total, unread, page, (int) ((total + 24) / 25));
    }

    @Transactional
    public NotificationTarget open(UUID userId, UUID id) {
        var targets = jdbc.query("SELECT p.id project_id, n.bug_id " + VISIBLE + " AND n.id = ?",
                (rs, row) -> new NotificationTarget(rs.getObject("project_id", UUID.class),
                    rs.getObject("bug_id", UUID.class)), userId, id);
        if (targets.isEmpty()) throw ApiException.notFound();
        NotificationTarget target = targets.getFirst();
        int updated = jdbc.update("""
                UPDATE notifications n SET is_read = true FROM members m
                WHERE n.id = ? AND n.recipient_id = m.id AND m.user_id = ? AND m.active = true
                """, id, userId);
        if (updated != 1) throw ApiException.notFound();
        return target;
    }

    @Transactional
    public void readAll(UUID userId) {
        jdbc.update("""
                UPDATE notifications n SET is_read = true FROM members m
                WHERE n.recipient_id = m.id AND m.user_id = ? AND m.active = true AND n.is_read = false
                """, userId);
    }

    public static String eventText(String event) {
        return switch (event) {
            case "CREATED" -> "Создан баг";
            case "CONFIRMED" -> "Баг подтверждён";
            case "PLAN_UPDATED" -> "Изменён план бага";
            case "TAKEN" -> "Баг взят в работу";
            case "REFUSED" -> "Исполнитель отказался от бага";
            case "FIX_SUBMITTED" -> "Исправление передано на проверку";
            case "REJECTED" -> "Баг отклонён";
            case "RESTORED" -> "Баг восстановлен";
            case "REOPENED" -> "Баг переоткрыт";
            case "RETURNED" -> "Исправление возвращено";
            case "FIX_ACCEPTED" -> "Исправление принято";
            case "COMMENT_ADDED" -> "Добавлен комментарий";
            case "RELEASE_MOVED" -> "Баг перенесён в следующий релиз";
            case "RELEASE_PUBLISHED" -> "Релиз выпущен";
            case "REVIEWER_REPLACED" -> "Вам передана проверка";
            case "JOINED" -> "Участник вступил в проект";
            case "REACTIVATED" -> "Участие восстановлено";
            case "MEMBER_REMOVED" -> "Участник исключён";
            case "ROLES_CHANGED" -> "Изменены роли участника";
            case "DEADLINE_TOMORROW" -> "Дедлайн бага завтра";
            case "OVERDUE" -> "Дедлайн бага просрочен";
            default -> "Изменения в проекте";
        };
    }
}
