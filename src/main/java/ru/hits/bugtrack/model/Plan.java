package ru.hits.bugtrack.model;

import jakarta.persistence.*;
import java.time.LocalDate;

@Embeddable
public class Plan {
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reviewer_id")
    Member reviewer;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "target_release_id")
    Release targetRelease;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "assignee_id")
    Member assignee;

    @Column(name = "deadline")
    LocalDate deadline;

    @Column(length = 2000)
    String basis;

    @Column(name =  "blocks_release", nullable = false)
    boolean blockRelease;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    Priority priority;

    protected Plan() {}

    Plan(Priority priority, Member reviewer) {
        this.priority = priority;
        this.reviewer = reviewer;
    }
}
