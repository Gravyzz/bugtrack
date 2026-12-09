package ru.hits.bugtrack.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;
import java.util.*;

@Component
public class BugReminderWorker {
    private final JdbcTemplate jdbc;
    private final NotificationService notifications;
    private final TransactionTemplate transactions;
    public BugReminderWorker(JdbcTemplate jdbc, NotificationService notifications, TransactionTemplate transactions) {
        this.jdbc = jdbc; this.notifications = notifications; this.transactions = transactions;
    }
    @Scheduled(fixedDelayString = "${bugtrack.reminders.poll-ms:60000}")
    public void tick() {
        for (UUID project : jdbc.queryForList("SELECT id FROM projects ORDER BY id", UUID.class)) {
            transactions.executeWithoutResult(tx -> remind(project));
        }
    }
    private void remind(UUID project) {
        if (jdbc.queryForList("SELECT id FROM projects WHERE id = ? FOR UPDATE", UUID.class, project).isEmpty()) return;
        LocalDate today = LocalDate.now(ZoneId.of("Europe/Moscow"));
        var rows = jdbc.queryForList("""
                SELECT b.id, b.deadline, m.id recipient_id FROM bugs b
                JOIN members m ON m.id = CASE WHEN b.status = 'IN_REVIEW' THEN b.reviewer_id ELSE b.assignee_id END
                WHERE b.project_id = ? AND m.project_id = b.project_id AND m.active = true
                AND b.status IN ('OPEN', 'IN_PROGRESS', 'RETURNED', 'IN_REVIEW')
                AND (b.deadline < ? OR b.deadline = ?)
                """, project, today, today.plusDays(1));
        for (var row : rows) {
            UUID bug = (UUID) row.get("id"), recipient = (UUID) row.get("recipient_id");
            String kind = ((java.sql.Date) row.get("deadline")).toLocalDate().isBefore(today) ? "OVERDUE" : "DEADLINE_TOMORROW";
            int added = jdbc.update("""
                    INSERT INTO bug_reminders(bug_id, recipient_id, reminder_date, kind)
                    VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING
                    """, bug, recipient, today, kind);
            if (added == 1) notifications.insert(project, bug, recipient, kind);
        }
    }
}
