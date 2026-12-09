package ru.hits.bugtrack.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.*;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnProperty(name = "bugtrack.mail.enabled", havingValue = "true")
public class NotificationMailWorker {
    private final JdbcTemplate jdbc;
    private final JavaMailSender mail;
    private final TransactionTemplate transactions;
    private final String from;
    private final String publicUrl;
    public NotificationMailWorker(JdbcTemplate jdbc, JavaMailSender mail, TransactionTemplate transactions,
            @Value("${bugtrack.mail.from}") String from, @Value("${bugtrack.public-url}") String publicUrl) {
        this.jdbc = jdbc; this.mail = mail; this.transactions = transactions;
        this.from = from; this.publicUrl = publicUrl.replaceAll("/+$", "");
    }
    @Scheduled(fixedDelayString = "${bugtrack.mail.poll-ms:10000}")
    public void tick() {
        for (int i = 0; i < 20; i++) {
            if (!Boolean.TRUE.equals(transactions.execute(tx -> sendOne()))) break;
        }
    }
    private boolean sendOne() {
        var rows = jdbc.queryForList("""
                SELECT n.id, n.event, n.bug_id, u.email, p.id project_id, p.name project_name,
                    p.project_key || '-' || b.number code
                FROM notifications n JOIN members m ON m.id = n.recipient_id
                JOIN app_users u ON u.id = m.user_id LEFT JOIN bugs b ON b.id = n.bug_id
                JOIN projects p ON p.id = COALESCE(n.project_id, b.project_id)
                WHERE n.email_pending = true AND n.email_next_attempt_at <= now()
                AND m.active = true AND m.project_id = p.id
                ORDER BY n.created_at, n.id LIMIT 1 FOR UPDATE OF n, m SKIP LOCKED
                """);
        if (rows.isEmpty()) return false;
        var row = rows.getFirst();
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from); message.setTo((String) row.get("email"));
        String title = NotificationService.eventText((String) row.get("event"));
        message.setSubject("BugTrack: " + title);
        String target = row.get("bug_id") == null ? "project/" + row.get("project_id") : "bug/" + row.get("bug_id");
        message.setText(title + "\nПроект: " + row.get("project_name") + "\n"
                + (row.get("code") == null ? "" : row.get("code") + "\n") + publicUrl + "/#" + target);
        try {
            mail.send(message);
            jdbc.update("UPDATE notifications SET email_pending = false, email_sent_at = now(), email_attempts = email_attempts + 1 WHERE id = ?", row.get("id"));
        } catch (MailException failure) {
            jdbc.update("UPDATE notifications SET email_attempts = email_attempts + 1, email_next_attempt_at = now() + interval '5 minutes' WHERE id = ?", row.get("id"));
        }
        return true;
    }
}
