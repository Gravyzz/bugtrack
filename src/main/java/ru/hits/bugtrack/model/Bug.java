package ru.hits.bugtrack.model;

import jakarta.persistence.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "bugs")
public class Bug {
    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "project_id")
    private Project project;

    @Column(nullable = false)
    private int number;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "author_id")
    private Member author;

    @Embedded
    private Plan plan;


    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "fixed_release_id")
    private Release fixedRelease;

    @Column(name = "reopen_count", nullable = false)
    private int reopenCount;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(nullable = false, columnDefinition = "text")
    private String description;

    @Column(nullable = false, columnDefinition = "text")
    private String steps;

    @Column(nullable = false, columnDefinition = "text")
    private String expected;

    @Column(nullable = false, columnDefinition = "text")
    private String actual;

    @Column(columnDefinition = "text")
    private String environment;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Severity severity;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private BugStatus status;

    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private Resolution resolution;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "related_bug_id")
    private Bug relatedBug;

    @Version
    private long revision;

    @Column(nullable = false)
    private Instant createdAt;

    protected Bug() {}

    public Bug(UUID id, Project project, int number, Member author, Member reviewer, String title, String description, String steps, String expected, String actual, String environment, Severity severity, Priority priority, BugStatus status, long revision, Instant createdAt) {
        this.id = id;
        this.project = project;
        this.number = number;
        this.author = author;
        this.plan = new Plan(priority, reviewer);
        this.title = title;
        this.description = description;
        this.steps = steps;
        this.expected = expected;
        this.actual = actual;
        this.environment = environment;
        this.severity = severity;
        this.status = status;
        this.revision = revision;
        this.createdAt = createdAt;
    }

    public UUID getId() { return id; }
    public Project getProject() { return project; }
    public int getNumber() { return number; }
    public Member getAuthor() { return author; }
    public Member getReviewer() { return plan.reviewer; }
    public String getTitle() { return title; }
    public String getDescription() { return description; }
    public String getSteps() { return steps; }
    public String getExpected() { return expected; }
    public String getActual() { return actual; }
    public String getEnvironment() { return environment; }
    public Severity getSeverity() { return severity; }
    public Priority getPriority() { return plan.priority; }
    public BugStatus getStatus() { return status; }
    public long getRevision() { return revision; }
    public Instant getCreatedAt() { return createdAt; }
    public Release getTargetRelease() { return plan.targetRelease; }
    public Member getAssignee() { return plan.assignee; }
    public LocalDate getDeadline() { return plan.deadline; }
    public boolean isBlocksRelease() { return plan.blockRelease; }
    public String getBasis() { return plan.basis; }


    public void confirmPlan(Release targetRelease, LocalDate deadline, String basis, Priority priority, Member reviewer,
                            Member assignee, boolean blockRelease) {
        updatePlan(targetRelease,deadline,basis,priority,reviewer,assignee,blockRelease);
        this.status = BugStatus.OPEN;

    }

    public void take(Member assignee) {
        plan.assignee = assignee;
        this.status = BugStatus.IN_PROGRESS;
    }
    public void refuse() {
        plan.assignee = null;
        this.status = BugStatus.OPEN;
    }

    public void replaceReviewer(Member reviewer) {
        plan.reviewer = reviewer;
    }

    public void submit() {
        this.status = BugStatus.IN_REVIEW;
    }

    public void resume() {
        this.status = BugStatus.IN_PROGRESS;
    }


    public void updatePlan(Release targetRelease, LocalDate deadline, String basis, Priority priority, Member reviewer,
                            Member assignee, boolean blockRelease) {
        plan.targetRelease = targetRelease;
        plan.deadline = deadline;
        plan.basis = basis;
        plan.priority = priority;
        plan.reviewer = reviewer;
        plan.assignee = assignee;
        plan.blockRelease = blockRelease;
    }

    public void editDescription(String description) {
        this.description = description;
    }

    public Release getFixedRelease() { return fixedRelease; }

    public int getReopenCount() { return reopenCount; }

    public void moveToRelease(Release release) {
        plan.targetRelease = release;
        if (plan.deadline != null && plan.deadline.isAfter(release.getPlannedDate())) {
            plan.deadline = release.getPlannedDate();
        }
    }

    public void acceptFix(Release release) {
        status = BugStatus.CLOSED;
        resolution = Resolution.FIXED;
        fixedRelease = release;
    }

    public void returnFix() {
        status = BugStatus.RETURNED;
        reopenCount++;
    }

    public void reopen() {
        status = BugStatus.OPEN;
        resolution = null;
        fixedRelease = null;
        reopenCount++;
    }

    public void clearRejection() {
        resolution = null;
        relatedBug = null;
    }

    public void linkRecurrence(Bug original) {
        relatedBug = original;
    }

    public Resolution getResolution() {
        return resolution;
    }

    public Bug getRelatedBug() {
        return relatedBug;
    }

    public void reject(Resolution resolution, Bug relatedBug) {
        this.resolution = resolution;
        this.relatedBug = relatedBug;
        this.status = BugStatus.REJECTED;
    }

}
