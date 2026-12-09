package ru.hits.bugtrack.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hits.bugtrack.dto.InsightDtos.*;
import ru.hits.bugtrack.model.*;
import java.time.*;
import java.util.*;

@Service
@Transactional(readOnly = true)
public class InsightService {
    private final JdbcTemplate jdbc;
    private final ProjectService projects;
    public InsightService(JdbcTemplate jdbc, ProjectService projects) {
        this.jdbc = jdbc;
        this.projects = projects;
    }
    public SummaryView summary(UUID userId, UUID projectId, UUID releaseId) {
        projects.requireMember(userId, projectId);
        String scope = " WHERE project_id = ?";
        List<Object> summaryArgs = new ArrayList<>();
        summaryArgs.add(projectId);
        if (releaseId != null) {
            scope += " AND " + releaseFilter("");
            summaryArgs.add(releaseId);
        }
        Map<BugStatus, Long> counts = new EnumMap<>(BugStatus.class);
        for (BugStatus status : BugStatus.values()) counts.put(status, 0L);
        jdbc.query("SELECT status, count(*) amount FROM bugs" + scope + " GROUP BY status",
                rs -> { counts.put(BugStatus.valueOf(rs.getString("status")), rs.getLong("amount")); }, summaryArgs.toArray());
        LocalDate today = LocalDate.now(ZoneId.of("Europe/Moscow"));
        summaryArgs.add(today);
        long overdue = jdbc.queryForObject("SELECT count(*) FROM bugs" + scope + " AND status NOT IN ('CLOSED', 'REJECTED') AND deadline < ?", Long.class, summaryArgs.toArray());
        LocalDate nearest = jdbc.queryForObject("SELECT min(deadline) FROM bugs" + scope + " AND status NOT IN ('CLOSED', 'REJECTED') AND deadline >= ?", (rs, row) -> rs.getObject(1, LocalDate.class), summaryArgs.toArray());
        return new SummaryView(counts.values().stream().mapToLong(Long::longValue).sum(), counts, overdue, nearest);
    }

    private String releaseFilter(String prefix) {
        return "(CASE WHEN " + prefix + "status = 'CLOSED' THEN " + prefix
                + "fixed_release_id ELSE " + prefix + "target_release_id END) = ?";
    }

    public ListBugPage list(UUID userId, UUID projectId, String query, BugStatus status,
            Priority priority, UUID assigneeId, UUID releaseId, boolean overdueOnly, int page) {
        projects.requireMember(userId, projectId);
        if (page < 0 || page > 100000) throw ApiException.validation("page", "Некорректная страница");
        if (query != null && query.length() > 200) throw ApiException.validation("query", "Не более 200 символов");
        LocalDate today = LocalDate.now(ZoneId.of("Europe/Moscow"));
        StringBuilder where = new StringBuilder(" WHERE b.project_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(projectId);
        if (query != null && !query.isBlank()) {
            where.append(" AND (position(lower(?) in lower(b.title)) > 0 OR lower(p.project_key || '-' || b.number) = lower(?))");
            args.add(query.strip()); args.add(query.strip());
        }
        if (status != null) { where.append(" AND b.status = ?"); args.add(status.name()); }
        if (priority != null) { where.append(" AND b.priority = ?"); args.add(priority.name()); }
        if (assigneeId != null) { where.append(" AND b.assignee_id = ?"); args.add(assigneeId); }
        if (releaseId != null) { where.append(" AND ").append(releaseFilter("b.")); args.add(releaseId); }
        if (overdueOnly) { where.append(" AND b.status NOT IN ('CLOSED', 'REJECTED') AND b.deadline < ?"); args.add(today); }
        String from = """
                FROM bugs b JOIN projects p ON p.id = b.project_id
                LEFT JOIN members m ON m.id = b.assignee_id LEFT JOIN app_users u ON u.id = m.user_id
                """;
        long total = jdbc.queryForObject("SELECT count(*) " + from + where, Long.class, args.toArray());
        args.add(today); args.add(page * 25);
        var items = jdbc.query("""
                SELECT b.id, p.project_key || '-' || b.number code, b.title, b.status, b.priority,
                    b.assignee_id, u.name assignee, b.deadline
                """ + from + where + "\n" + """
                ORDER BY CASE WHEN b.status NOT IN ('CLOSED', 'REJECTED') AND b.deadline < ? THEN 0 ELSE 1 END,
                    CASE b.priority WHEN 'URGENT' THEN 0 WHEN 'HIGH' THEN 1 WHEN 'NORMAL' THEN 2 ELSE 3 END,
                    b.deadline ASC NULLS LAST, b.number ASC LIMIT 25 OFFSET ?
                """, (rs, row) -> {
                    LocalDate deadline = rs.getObject("deadline", LocalDate.class);
                    BugStatus state = BugStatus.valueOf(rs.getString("status"));
                    return new ListBugView(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getString("title"), state, Priority.valueOf(rs.getString("priority")),
                        rs.getObject("assignee_id", UUID.class), rs.getString("assignee"), deadline,
                        deadline != null && deadline.isBefore(today) && state != BugStatus.CLOSED && state != BugStatus.REJECTED);
                }, args.toArray());
        return new ListBugPage(items, total, page, (int) ((total + 24) / 25));
    }
}
