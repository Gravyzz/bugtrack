package ru.hits.bugtrack.model;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.*;

@Entity
@Table(name = "fixes")
public class Fix {
    @Id private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "bug_id", nullable = false, updatable = false)
    private Bug bug;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "author_id", nullable = false, updatable = false)
    private Member author;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "release_id", nullable = false, updatable = false)
    private Release release;

    @Column(nullable = false, updatable = false)
    private int ordinal;

    @Column(nullable = false, length = 5000, updatable = false)
    private String description;

    @ElementCollection
    @CollectionTable(name = "fix_links", joinColumns = @JoinColumn(name = "fix_id"))
    @OrderColumn(name = "position")
    @Column(name = "url", nullable = false, length = 2048)
    private List<String> links = new ArrayList<>();

    @Column(name = "submitted_at", nullable = false, updatable = false)
    private Instant submittedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reviewer_id")
    private Member reviewer;
    private Instant reviewedAt;
    private Boolean accepted;
    @Column(length = 2000)
    private String reviewComment;

    protected Fix() {}

    public Fix(Bug bug, Member author, Release release, int ordinal,
               String description, List<String> links, Instant submittedAt) {
        this.id = UUID.randomUUID();
        this.bug = bug;
        this.author = author;
        this.release = release;
        this.ordinal = ordinal;
        this.description = description;
        this.links = new ArrayList<>(links);
        this.submittedAt = submittedAt;
    }

    public void decide(Member reviewer, boolean accepted, String reason, Instant now) {
        this.reviewer = reviewer;
        this.accepted = accepted;
        this.reviewComment = reason;
        this.reviewedAt = now;
    }

    public Member getReviewer() { return reviewer; }
    public Instant getReviewedAt() { return reviewedAt; }
    public String getReviewComment() { return reviewComment; }
    public UUID getId() { return id; }
    public Member getAuthor() { return author; }
    public Release getRelease() { return release; }
    public int getOrdinal() { return ordinal; }
    public String getDescription() { return description; }
    public List<String> getLinks() { return List.copyOf(links); }
    public Instant getSubmittedAt() { return submittedAt; }
    public Boolean getAccepted() { return accepted; }
}
