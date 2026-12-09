package ru.hits.bugtrack.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import ru.hits.bugtrack.dto.ApiDtos.*;
import ru.hits.bugtrack.service.*;
import java.util.*;

@RestController
@RequestMapping("/api/projects")
public class ProjectController {
    private final ProjectService projects;
    private final SessionService sessions;
    public ProjectController(ProjectService projects, SessionService sessions) { this.projects = projects; this.sessions = sessions; }

    @GetMapping
    public List<ProjectView> list(HttpServletRequest request) { return projects.listMine(sessions.requireUser(request)); }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ProjectView create(@Valid @RequestBody CreateProjectRequest data, HttpServletRequest request) {
        return projects.create(sessions.requireUser(request), data);
    }

    @GetMapping("/{projectId}")
    public ProjectView get(@PathVariable UUID projectId, HttpServletRequest request) {
        return projects.get(sessions.requireUser(request), projectId);
    }

    @PatchMapping("/{projectId}/releases/{releaseId}")
    public ReleaseView updateRelease(@PathVariable UUID projectId, @PathVariable UUID releaseId,
                                     @Valid @RequestBody UpdateReleaseRequest data, HttpServletRequest request) {
        return projects.updateRelease(sessions.requireUser(request), projectId, releaseId, data.plannedDate());
    }

    @GetMapping("/{projectId}/releases/{releaseId}/preview")
    public ReleasePreview previewRelease(@PathVariable UUID projectId, @PathVariable UUID releaseId,
                                         HttpServletRequest request) {
        return projects.previewRelease(sessions.requireUser(request), projectId, releaseId);
    }

    @PostMapping("/{projectId}/releases/{releaseId}/publish")
    public ReleaseView publishRelease(@PathVariable UUID projectId, @PathVariable UUID releaseId,
                                      @Valid @RequestBody PublishReleaseRequest data, HttpServletRequest request) {
        return projects.publishRelease(sessions.requireUser(request), projectId, releaseId, data);
    }

    @GetMapping("/{projectId}/releases")
    public List<ReleaseView> releases(@PathVariable UUID projectId,
                                      HttpServletRequest request) {
        return projects.listReleases(sessions.requireUser(request),projectId);
    }

    @PostMapping(value = "/{projectId}/releases", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ReleaseView createRelease(@PathVariable UUID projectId, @Valid @RequestBody CreateReleaseRequest data,
                                     HttpServletRequest request) {
        return projects.createRelease(sessions.requireUser(request), projectId, data);
    }
}
