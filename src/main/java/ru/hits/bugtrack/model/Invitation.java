package ru.hits.bugtrack.model;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.*;

@Entity
@Table(name = "invitations")
public class Invitation {
    @Id private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "project_id")
    private Project project;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "creator_id")
    private Member creator;
    @Column(nullable = false, unique = true, length = 64)
    private String tokenHash;
    private Instant createdAt;
    private Instant expiresAt;
    private boolean revoked;
    @ElementCollection
    @CollectionTable(name = "invitation_roles", joinColumns = @JoinColumn(name = "invitation_id"))
    @Enumerated(EnumType.STRING)
    @Column(name = "role", length = 20)
    private Set<Role> roles = new HashSet<>();

    protected Invitation() {}

    public Invitation(Project project, Member creator, String tokenHash,
                      Set<Role> roles, Instant now) {
        this.id = UUID.randomUUID();
        this.project = project;
        this.creator = creator;
        this.tokenHash = tokenHash;
        this.roles.addAll(roles);
        this.createdAt = now;
        this.expiresAt = now.plus(java.time.Duration.ofDays(7));
    }

    public UUID getId() { return id; }
    public Project getProject() { return project; }
    public Set<Role> getRoles() { return Set.copyOf(roles); }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public boolean isRevoked() { return revoked; }
    public void revoke() { revoked = true; }
}
