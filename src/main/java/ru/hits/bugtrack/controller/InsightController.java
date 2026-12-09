package ru.hits.bugtrack.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import ru.hits.bugtrack.dto.InsightDtos.*;
import ru.hits.bugtrack.model.*;
import ru.hits.bugtrack.service.*;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class InsightController {
    private final InsightService insights;
    private final NotificationService notifications;
    private final SessionService sessions;
    public InsightController(InsightService insights, NotificationService notifications, SessionService sessions) {
        this.insights = insights; this.notifications = notifications; this.sessions = sessions;
    }
    @GetMapping("/notifications")
    public NotificationPage notifications(@RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "false") boolean unreadOnly, HttpServletRequest r) {
        return notifications.list(sessions.requireUser(r), page, unreadOnly);
    }
    @PostMapping("/notifications/{id}/open")
    public NotificationTarget open(@PathVariable UUID id, HttpServletRequest r) {
        return notifications.open(sessions.requireUser(r), id);
    }
    @PostMapping("/notifications/read-all")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void readAll(HttpServletRequest r) { notifications.readAll(sessions.requireUser(r)); }
    @GetMapping("/projects/{projectId}/summary")
    public SummaryView summary(@PathVariable UUID projectId, @RequestParam(required = false) UUID releaseId, HttpServletRequest r) {
        return insights.summary(sessions.requireUser(r), projectId, releaseId);
    }
    @GetMapping("/projects/{projectId}/bug-list")
    public ListBugPage list(@PathVariable UUID projectId, @RequestParam(required = false) String query,
            @RequestParam(required = false) BugStatus status, @RequestParam(required = false) Priority priority,
            @RequestParam(required = false) UUID assigneeId, @RequestParam(required = false) UUID releaseId,
            @RequestParam(defaultValue = "false") boolean overdue,
            @RequestParam(defaultValue = "0") int page, HttpServletRequest r) {
        return insights.list(sessions.requireUser(r), projectId, query, status, priority, assigneeId, releaseId, overdue, page);
    }
}
