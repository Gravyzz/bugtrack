package ru.hits.bugtrack.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import ru.hits.bugtrack.dto.TeamDtos.*;
import ru.hits.bugtrack.service.*;
import java.util.*;

@RestController
@RequestMapping("/api")
public class TeamController {
    private final TeamService team;
    private final SessionService sessions;

    public TeamController(TeamService team, SessionService sessions) {
        this.team = team;
        this.sessions = sessions;
    }

    @GetMapping("/projects/{projectId}/members")
    public List<TeamMemberView> members(@PathVariable UUID projectId, HttpServletRequest r) {
        return team.list(sessions.requireUser(r), projectId);
    }

    @GetMapping("/projects/{projectId}/members/{memberId}/impact")
    public MemberImpact impact(@PathVariable UUID projectId, @PathVariable UUID memberId,
                               HttpServletRequest r) {
        return team.impact(sessions.requireUser(r), projectId, memberId);
    }

    @PutMapping("/projects/{projectId}/members/{memberId}/roles")
    public TeamMemberView roles(@PathVariable UUID projectId, @PathVariable UUID memberId,
                               @Valid @RequestBody ChangeMemberRequest data, HttpServletRequest r) {
        return team.changeRoles(sessions.requireUser(r), projectId, memberId, data);
    }

    @PostMapping("/projects/{projectId}/members/{memberId}/remove")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void remove(@PathVariable UUID projectId, @PathVariable UUID memberId,
                       @Valid @RequestBody RemoveMemberRequest data, HttpServletRequest r) {
        team.remove(sessions.requireUser(r), projectId, memberId, data);
    }

    @GetMapping("/projects/{projectId}/invitations")
    public List<InviteView> invitations(@PathVariable UUID projectId, HttpServletRequest r) {
        return team.invitations(sessions.requireUser(r), projectId);
    }

    @PostMapping("/projects/{projectId}/invitations")
    public InviteView invite(@PathVariable UUID projectId, @Valid @RequestBody InviteRequest data,
                             HttpServletRequest r) {
        return team.invite(sessions.requireUser(r), projectId, data);
    }

    @PostMapping("/projects/{projectId}/invitations/{invitationId}/revoke")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable UUID projectId, @PathVariable UUID invitationId,
                       HttpServletRequest r) {
        team.revoke(sessions.requireUser(r), projectId, invitationId);
    }

    @GetMapping("/invitations/{token}")
    public InviteView preview(@PathVariable String token, HttpServletRequest r) {
        sessions.requireUser(r);
        return team.preview(token);
    }

    @PostMapping("/invitations/{token}/accept")
    public Map<String, UUID> accept(@PathVariable String token, HttpServletRequest r) {
        return Map.of("projectId", team.join(sessions.requireUser(r), token));
    }
}
