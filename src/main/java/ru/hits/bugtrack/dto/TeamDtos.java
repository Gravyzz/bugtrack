package ru.hits.bugtrack.dto;

import jakarta.validation.constraints.*;
import ru.hits.bugtrack.model.Role;
import java.time.Instant;
import java.util.*;

public final class TeamDtos {
    private TeamDtos() {}

    public record InviteRequest(
            @NotEmpty @Size(max = 4) Set<@NotNull Role> roles) {}

    public record InviteView(UUID id, UUID projectId, String projectName,
            Set<Role> roles, Instant createdAt, Instant expiresAt,
            boolean revoked, String token) {}

    public record TeamMemberView(UUID id, String name, Set<Role> roles, long revision) {}

    public record AssignmentView(UUID bugId, String code, String status,
            boolean assignee, boolean reviewer, UUID assigneeId) {}

    public record MemberImpact(TeamMemberView member, List<AssignmentView> bugs) {}

    public record ChangeMemberRequest(
            @NotNull @PositiveOrZero Long expectedRevision,
            @NotEmpty @Size(max = 4) Set<@NotNull Role> roles,
            @NotNull Map<UUID, UUID> replacements) {}

    public record RemoveMemberRequest(
            @NotNull @PositiveOrZero Long expectedRevision,
            @NotBlank @Size(max = 2000) String reason,
            @NotNull Map<UUID, UUID> replacements) {}
}
