package ru.hits.bugtrack.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import ru.hits.bugtrack.dto.ApiDtos.*;
import ru.hits.bugtrack.model.*;
import ru.hits.bugtrack.repository.BugRepository;
import ru.hits.bugtrack.repository.HistoryEntryRepository;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;

@Service
public class BugDetailsService {
    private static final int MAX_FILES = 10;
    private static final long MAX_FILE_BYTES = 20L * 1024 * 1024;
    private static final Map<String, String> MIME_TYPES = Map.of(
        "png", "image/png", "jpg", "image/jpeg", "jpeg", "image/jpeg",
        "pdf", "application/pdf", "txt", "text/plain", "log", "text/plain"
    );

    private final BugRepository bugs;
    private final BugService workflow;
    private final ProjectService access;
    private final HistoryEntryRepository history;
    private final JdbcTemplate jdbc;
    private final NotificationService notifications;

    public BugDetailsService(BugRepository bugs, BugService workflow, ProjectService access,
                             HistoryEntryRepository history, JdbcTemplate jdbc, NotificationService notifications) {
        this.bugs = bugs;
        this.workflow = workflow;
        this.access = access;
        this.history = history;
        this.jdbc = jdbc;
        this.notifications = notifications;
    }

    @Transactional
    public BugView createWithAttachments(UUID userId, UUID projectId, CreateBugRequest data, List<MultipartFile> files) {
        access.requireMember(userId, projectId);
        BugView bug = workflow.create(userId, projectId, data);
        bugs.flush();
        if (files != null && !files.isEmpty()) addAttachments(userId, bug.id(), files);
        return bug;
    }

    @Transactional
    public BugView editDescription(UUID userId, UUID bugId, EditBugDescriptionRequest data) {
        var context = editContext(userId, bugId);
        Bug bug = context.bug();
        if (bug.getRevision() != data.expectedRevision()) {
            throw ApiException.conflict("Карточка устарела. Загрузите актуальные данные.");
        }
        String before = bug.getDescription();
        String description = data.description().strip();
        if (description.equals(before)) return workflow.get(userId, bugId);
        bug.editDescription(description);
        bugs.flush();
        record(bug, context.actor(), "DESCRIPTION_EDITED", "description", before, description, null);
        return workflow.get(userId, bugId);
    }

    @Transactional
    public void addComment(UUID userId, UUID bugId, AddBugCommentRequest data) {
        Member actor = requireAccess(userId, bugId);
        Bug bug = bugs.getReferenceById(bugId);
        record(bug, actor, "COMMENT_ADDED", null, null, null, data.text().strip());
        notifications.emit(bug, "COMMENT_ADDED", null);
    }

    @Transactional
    public BugView reviewWithAttachments(UUID userId, UUID bugId, ReviewFixRequest data, List<MultipartFile> files) {
        if (data.accepted() && files != null && !files.isEmpty()) {
            throw ApiException.validation("files", "Вложения допустимы только при возврате");
        }
        BugView result = workflow.review(userId, bugId, data);
        if (files != null && !files.isEmpty()) {
            appendAttachments(bugId, files, new EditContext(bugs.getReferenceById(bugId), requireAccess(userId, bugId)));
        }
        return result;
    }

    @Transactional(readOnly = true)
    public List<AttachmentView> attachments(UUID userId, UUID bugId) {
        requireAccess(userId, bugId);
        return jdbc.query("""
            select id, filename, media_type, size_bytes, created_at
            from bug_attachments where bug_id = ? order by created_at, id
            """, (row, index) -> new AttachmentView(row.getObject("id", UUID.class),
                row.getString("filename"), row.getString("media_type"), row.getInt("size_bytes"),
                row.getObject("created_at", OffsetDateTime.class).toInstant()), bugId);
    }

    @Transactional
    public List<AttachmentView> addAttachments(UUID userId, UUID bugId, List<MultipartFile> files) {
        return appendAttachments(bugId, files, editContext(userId, bugId));
    }

    private List<AttachmentView> appendAttachments(UUID bugId, List<MultipartFile> files, EditContext context) {
        Integer existing = jdbc.queryForObject("select count(*) from bug_attachments where bug_id = ?", Integer.class, bugId);
        if (files.isEmpty() || files.size() > MAX_FILES - existing) {
            throw ApiException.validation("files", "У бага может быть не больше 10 вложений.");
        }

        List<AttachmentView> added = new ArrayList<>();
        for (MultipartFile file : files) {
            String name = attachmentName(file.getOriginalFilename());
            byte[] bytes = fileBytes(file, name);
            String mime = verifyType(name, file.getContentType(), bytes);
            UUID id = UUID.randomUUID();
            Instant now = Instant.now();
            jdbc.update("""
                insert into bug_attachments (id, bug_id, filename, media_type, size_bytes, created_at, payload)
                values (?, ?, ?, ?, ?, ?, ?)
                """, id, bugId, name, mime, bytes.length, now.atOffset(ZoneOffset.UTC), bytes);
            record(context.bug(), context.actor(), "ATTACHMENT_ADDED", "attachment", null, name, null);
            added.add(new AttachmentView(id, name, mime, bytes.length, now));
        }
        return List.copyOf(added);
    }

    @Transactional(readOnly = true)
    public AttachmentContent download(UUID userId, UUID bugId, UUID attachmentId) {
        requireAccess(userId, bugId);
        return jdbc.query("select filename, media_type, payload from bug_attachments where bug_id = ? and id = ?",
            (row, index) -> new AttachmentContent(row.getString("filename"), row.getString("media_type"),
                row.getBytes("payload")), bugId, attachmentId).stream().findFirst().orElseThrow(ApiException::notFound);
    }

    public record AttachmentContent(String filename, String mediaType, byte[] bytes) {}

    private record EditContext(Bug bug, Member actor) {}

    private EditContext editContext(UUID userId, UUID bugId) {
        Member actor = requireAccess(userId, bugId);
        Bug bug = bugs.lockById(bugId).orElseThrow(ApiException::notFound);
        if (!actor.getRoles().contains(Role.MANAGER) && !actor.getId().equals(bug.getAuthor().getId())) {
            throw ApiException.forbidden();
        }
        return new EditContext(bug, actor);
    }

    private Member requireAccess(UUID userId, UUID bugId) {
        UUID projectId = bugs.findProjectId(bugId).orElseThrow(ApiException::notFound);
        return access.requireMember(userId, projectId);
    }

    private void record(Bug bug, Member actor, String action, String field, String before, String after, String comment) {
        history.save(new HistoryEntry(UUID.randomUUID(), bug, actor, Instant.now(), action, field, before, after, comment));
    }

    private String attachmentName(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 255 || raw.indexOf('/') >= 0 || raw.indexOf('\\') >= 0
                || raw.chars().anyMatch(Character::isISOControl)) {
            throw ApiException.validation("files", "Недопустимое имя файла.");
        }
        return raw;
    }

    private byte[] fileBytes(MultipartFile file, String name) {
        if (file.isEmpty() || file.getSize() > MAX_FILE_BYTES) {
            throw ApiException.validation("files", "Файл «" + name + "» должен занимать от 1 байта до 20 МиБ.");
        }
        try (var stream = file.getInputStream()) {
            byte[] bytes = stream.readNBytes((int) MAX_FILE_BYTES + 1);
            if (bytes.length != file.getSize()) {
                throw ApiException.validation("files", "Размер файла «" + name + "» не совпал с заявленным.");
            }
            return bytes;
        } catch (IOException error) {
            throw ApiException.validation("files", "Не удалось прочитать файл «" + name + "».");
        }
    }

    private String verifyType(String name, String declared, byte[] bytes) {
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        String mime = name.contains(".") ? MIME_TYPES.get(extension) : null;
        String reported = declared == null ? "" : declared.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        boolean reportedMatches = reported.isEmpty() || reported.equals("application/octet-stream") || reported.equals(mime);
        if (mime == null || !reportedMatches || !matchesContent(mime, bytes)) {
            throw ApiException.validation("files", "Формат файла «" + name + "» не совпадает с содержимым или не поддерживается.");
        }
        return mime;
    }

    private boolean matchesContent(String mime, byte[] bytes) {
        return switch (mime) {
            case "image/png" -> hasImageHeader("png", bytes);
            case "image/jpeg" -> hasImageHeader("JPEG", bytes);
            case "application/pdf" -> bytes.length >= 12
                && new String(bytes, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")
                && new String(bytes, Math.max(0, bytes.length - 1024), Math.min(1024, bytes.length),
                    StandardCharsets.US_ASCII).stripTrailing().endsWith("%%EOF");
            case "text/plain" -> isUtf8Text(bytes);
            default -> false;
        };
    }

    private boolean hasImageHeader(String format, byte[] bytes) {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return false;
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                return reader.getFormatName().equalsIgnoreCase(format) && reader.getWidth(0) > 0 && reader.getHeight(0) > 0;
            } finally {
                reader.dispose();
            }
        } catch (IOException error) {
            return false;
        }
    }

    private boolean isUtf8Text(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).chars()
                .noneMatch(c -> Character.isISOControl(c) && c != '\r' && c != '\n' && c != '\t' && c != '\f');
        } catch (CharacterCodingException error) {
            return false;
        }
    }
}
