package ru.hits.bugtrack.model;

import jakarta.persistence.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "releases")
public class Release {
    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "project_id", nullable = false)
    private Project project;

    @Column(nullable = false, length = 40)
    private String version;

    @Column(name = "planned_date", nullable = false)
    private LocalDate plannedDate;

    @Column(name = "released_at")
    private Instant releasedAt;
    protected Release() {}

    public Release(UUID id, Project project, String version, LocalDate plannedDate) {
        this.id = id;
        this.project = project;
        this.version = version;
        this.plannedDate = plannedDate;
    }

    public UUID getId() {
        return id;
    }

    public String getVersion() {
        return version;
    }

    public LocalDate getPlannedDate() {
        return plannedDate;
    }

    public void changePlannedDate(LocalDate plannedDate) {
        this.plannedDate = plannedDate;
    }

    public void publish(Instant at) {
        this.releasedAt = at;
    }

    public boolean isReleased() {
        return releasedAt != null;
    }
}
