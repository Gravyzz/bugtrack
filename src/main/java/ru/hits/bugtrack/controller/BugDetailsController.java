package ru.hits.bugtrack.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import ru.hits.bugtrack.dto.ApiDtos.*;
import ru.hits.bugtrack.service.BugDetailsService;
import ru.hits.bugtrack.service.SessionService;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class BugDetailsController {
    private final BugDetailsService details;
    private final SessionService sessions;

    public BugDetailsController(BugDetailsService details, SessionService sessions) {
        this.details = details;
        this.sessions = sessions;
    }

    @PostMapping(value = "/projects/{projectId}/bugs/with-attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public BugView createWithAttachments(@PathVariable UUID projectId, @Valid @RequestPart CreateBugRequest data,
                                         @RequestPart(value = "files", required = false) List<MultipartFile> files, HttpServletRequest request) {
        return details.createWithAttachments(sessions.requireUser(request), projectId, data, files);
    }

    @PostMapping(value = "/bugs/{bugId}/review", consumes = MediaType.APPLICATION_JSON_VALUE)
    public BugView review(@PathVariable UUID bugId, @Valid @RequestBody ReviewFixRequest data,
                          HttpServletRequest request) {
        return details.reviewWithAttachments(sessions.requireUser(request), bugId, data, List.of());
    }

    @PostMapping(value = "/bugs/{bugId}/review", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public BugView reviewWithAttachments(@PathVariable UUID bugId, @Valid @RequestPart ReviewFixRequest data,
                                         @RequestPart(value = "files", required = false) List<MultipartFile> files,
                                         HttpServletRequest request) {
        return details.reviewWithAttachments(sessions.requireUser(request), bugId, data, files);
    }

    @PatchMapping("/bugs/{bugId}/description")
    public BugView editDescription(@PathVariable UUID bugId, @Valid @RequestBody EditBugDescriptionRequest data,
                                   HttpServletRequest request) {
        return details.editDescription(sessions.requireUser(request), bugId, data);
    }

    @PostMapping("/bugs/{bugId}/comments")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void comment(@PathVariable UUID bugId, @Valid @RequestBody AddBugCommentRequest data,
                        HttpServletRequest request) {
        details.addComment(sessions.requireUser(request), bugId, data);
    }

    @GetMapping("/bugs/{bugId}/attachments")
    public List<AttachmentView> attachments(@PathVariable UUID bugId, HttpServletRequest request) {
        return details.attachments(sessions.requireUser(request), bugId);
    }

    @PostMapping(value = "/bugs/{bugId}/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public List<AttachmentView> addAttachments(@PathVariable UUID bugId, @RequestPart("files") List<MultipartFile> files,
                                               HttpServletRequest request) {
        return details.addAttachments(sessions.requireUser(request), bugId, files);
    }

    @GetMapping("/bugs/{bugId}/attachments/{attachmentId}")
    public ResponseEntity<byte[]> download(@PathVariable UUID bugId, @PathVariable UUID attachmentId,
                                           HttpServletRequest request) {
        var file = details.download(sessions.requireUser(request), bugId, attachmentId);
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType(file.mediaType()))
            .header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(file.filename(), StandardCharsets.UTF_8).build().toString())
            .body(file.bytes());
    }
}
