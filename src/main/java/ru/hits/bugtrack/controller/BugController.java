package ru.hits.bugtrack.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import ru.hits.bugtrack.dto.ApiDtos.*;
import ru.hits.bugtrack.model.*;
import ru.hits.bugtrack.service.*;
import java.net.URI;
import java.util.*;

@RestController
@RequestMapping("/api")
public class BugController {
    private final BugService bugs;
    private final SessionService sessions;
    public BugController(BugService bugs, SessionService sessions) { this.bugs = bugs; this.sessions = sessions; }

    @PostMapping("/projects/{projectId}/bugs")
    public ResponseEntity<BugView> create(@PathVariable UUID projectId, @Valid @RequestBody CreateBugRequest data, HttpServletRequest request) {
        var bug = bugs.create(sessions.requireUser(request), projectId, data);
        return ResponseEntity.created(URI.create("/api/bugs/" + bug.id())).body(bug);
    }

    @GetMapping("/projects/{projectId}/bugs")
    public BugPage list(@PathVariable UUID projectId, @RequestParam(defaultValue = "") String query,
                        @RequestParam(required = false) BugStatus status, @RequestParam(required = false) Priority priority,
                        @RequestParam(defaultValue = "0") int page, HttpServletRequest request) {
        return bugs.list(sessions.requireUser(request), projectId, query, status, priority, page);
    }

    @GetMapping("/bugs/{bugId}")
    public BugView get(@PathVariable UUID bugId, HttpServletRequest request) { return bugs.get(sessions.requireUser(request), bugId); }

    @GetMapping("/bugs/{bugId}/history")
    public List<HistoryView> history(@PathVariable UUID bugId, HttpServletRequest request) {
        return bugs.history(sessions.requireUser(request), bugId);
    }

    @PostMapping("/bugs/{bugId}/confirm")
    public BugView confirm(@PathVariable UUID bugId,
                           @Valid @RequestBody ConfirmBugRequest data,
                           HttpServletRequest request) {
        return bugs.confirm(sessions.requireUser(request), bugId, data);
    }

    @PutMapping("/bugs/{bugId}/plan")
    public BugView updatePlan(@PathVariable UUID bugId,
                              @Valid @RequestBody ConfirmBugRequest data,
                              HttpServletRequest request) {
        return bugs.updatePlan(sessions.requireUser(request), bugId,data);
    }

    @PostMapping("/bugs/{bugId}/reject")
    public BugView reject(@PathVariable UUID bugId,
                          @Valid @RequestBody RejectBugRequest data,
                          HttpServletRequest request) {
        return bugs.reject(sessions.requireUser(request),bugId,data);
    }

    @PostMapping("/bugs/{bugId}/restore")
    public BugView restore(@PathVariable UUID bugId, @Valid @RequestBody RestoreBugRequest data,
                           HttpServletRequest request) {
        return bugs.restore(sessions.requireUser(request), bugId, data);
    }

    @PostMapping("/bugs/{bugId}/reopen")
    public BugView reopen(@PathVariable UUID bugId, @Valid @RequestBody RepeatBugRequest data,
                          HttpServletRequest request) {
        return bugs.reopen(sessions.requireUser(request), bugId, data);
    }

    @PostMapping("/bugs/{bugId}/recurrence")
    @ResponseStatus(HttpStatus.CREATED)
    public BugView recurrence(@PathVariable UUID bugId, @Valid @RequestBody RepeatBugRequest data,
                              HttpServletRequest request) {
        return bugs.reportRecurrence(sessions.requireUser(request), bugId, data);}

    @PostMapping("/bugs/{bugId}/submit")
    public BugView submit(@PathVariable UUID bugId,
                          @Valid @RequestBody SubmitFixRequest data,
                          HttpServletRequest request) {
        return bugs.submit(sessions.requireUser(request), bugId, data);
    }

    @GetMapping("/bugs/{bugId}/fixes")
    public List<FixView> fixes(@PathVariable UUID bugId, HttpServletRequest request) {
        return bugs.fixes(sessions.requireUser(request), bugId);
    }

    @PostMapping("/bugs/{bugId}/take")
    public BugView take(
            @PathVariable UUID bugId,
            @Valid @RequestBody
            BugRevisionRequest data,
            HttpServletRequest request
    ) {
        return bugs.take(
                sessions.requireUser(request),
                bugId,
                data
        );
    }
    @PostMapping("/bugs/{bugId}/refuse")
    public BugView refuse(
            @PathVariable UUID bugId,
            @Valid @RequestBody
            RefuseBugRequest data,
            HttpServletRequest request
    ) {
        return bugs.refuse(
                sessions.requireUser(request), bugId, data
        );
    }
    @PostMapping("/bugs/{bugId}/resume")
    public BugView resume(
            @PathVariable UUID bugId,
            @Valid @RequestBody
            BugRevisionRequest data,
            HttpServletRequest request
    ) {
        return bugs.resume (
                sessions.requireUser(request), bugId, data
        );
    }

}
