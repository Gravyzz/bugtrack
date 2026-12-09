package ru.hits.bugtrack.dto;

import java.time.*;
import java.util.*;
import ru.hits.bugtrack.model.*;

public final class InsightDtos {
    private InsightDtos() {}
    public record NotificationView(UUID id, UUID projectId, UUID bugId, String code,
            String title, String event, Instant createdAt, boolean read) {}
    public record NotificationPage(List<NotificationView> items, long total, long unread,
            int page, int totalPages) {}
    public record NotificationTarget(UUID projectId, UUID bugId) {}
    public record ListBugView(UUID id, String code, String title, BugStatus status,
            Priority priority, UUID assigneeId, String assignee, LocalDate deadline, boolean overdue) {}
    public record ListBugPage(List<ListBugView> items, long total, int page, int totalPages) {}
    public record SummaryView(long total, Map<BugStatus, Long> statuses, long overdue, LocalDate nearestDeadline) {}
}
