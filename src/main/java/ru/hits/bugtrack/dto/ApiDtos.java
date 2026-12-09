package ru.hits.bugtrack.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import ru.hits.bugtrack.model.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

public final class ApiDtos {
    private ApiDtos() {}

    public record LoginRequest(
        @NotBlank(message = "Введите email") @Email(message = "Проверьте email") @Size(max = 254) String email,
        @NotBlank(message = "Введите пароль") @Size(max = 128) String password) {}

    public record RegisterRequest(
        @NotBlank(message = "Введите имя") @Size(max = 100, message = "Имя должно быть не длиннее 100 символов") String name,
        @NotBlank(message = "Введите email") @Email(message = "Проверьте email")
        @Size(max = 254, message = "Email должен быть не длиннее 254 символов") String email,
        @NotBlank(message = "Введите пароль")
        @Size(min = 8, max = 128, message = "Пароль должен содержать от 8 до 128 символов") String password) {}

    public record CreateProjectRequest(
        @NotBlank(message = "Введите название проекта")
        @Size(max = 120, message = "Название должно быть не длиннее 120 символов") String name,
        @NotBlank(message = "Введите ключ проекта")
        @Pattern(regexp = "[A-Z][A-Z0-9]{1,9}", message = "От 2 до 10 заглавных латинских букв или цифр, начиная с буквы") String key,
        @Size(max = 10000, message = "Описание должно быть не длиннее 10000 символов") String description,
        @Size(max = 2048, message = "Ссылка должна быть не длиннее 2048 символов") String repository) {}

    public record CreateReleaseRequest(
        @NotBlank(message = "Введите номер релиза")
        @Size(max = 40, message = "Номер релиза должен быть не длиннее 40 символов") String version,
        @NotNull(message = "Укажите плановую дату") LocalDate plannedDate) {}

    public record CreateBugRequest(
        @NotBlank(message = "Введите заголовок бага") @Size(max = 200, message = "Не больше 200 символов") String title,
        @NotBlank(message = "Введите описание") @Size(max = 10000, message = "Не больше 10000 символов") String description,
        @NotBlank(message = "Укажите шаги воспроизведения") @Size(max = 10000, message = "Не больше 10000 символов") String steps,
        @NotBlank(message = "Укажите ожидаемый результат") @Size(max = 5000, message = "Не больше 5000 символов") String expected,
        @NotBlank(message = "Укажите фактический результат") @Size(max = 5000, message = "Не больше 5000 символов") String actual,
        @Size(max = 2000, message = "Не больше 2000 символов") String environment,
        @NotNull(message = "Выберите серьёзность") Severity severity,
        @NotNull(message = "Выберите приоритет") Priority priority) {}

    public record UserView(UUID id, String name, String email, String csrfToken) {}
    public record MemberView(UUID id, String name, Set<Role> roles) {}
    public record ProjectView(UUID id, String key, String name, String description,
                              Set<Role> myRoles, boolean canCreateBug, List<MemberView> members, UUID myMemberId, long activeBugs) {}
    public record BugView(UUID id, UUID projectId, String code, String title, String description,
                          String steps, String expected, String actual, String environment,
                          Severity severity, Priority priority, BugStatus status,
                          String author, String reviewer, Instant createdAt, long revision,
                          UUID reviewerId,  UUID assigneeId, String assignee,
                          UUID targetReleaseId, String targetReleaseVersion,
                          LocalDate deadline, String basis, boolean blocksRelease, Resolution resolution,
                          UUID relatedBugId, String relatedBugCode,
                          String fixedReleaseVersion, boolean fixedReleasePublished,
                          int reopenCount, UUID authorMemberId) {}

    public record SubmitFixRequest(
            @NotNull @PositiveOrZero Long expectedRevision,
            @NotNull(message = "Выберите релиз") UUID releaseId,
            @NotBlank(message = "Опишите исправление")
            @Size(max = 5000) String description,
            @NotNull @Size(min = 1, max = 20, message = "Укажите от 1 до 20 ссылок")
            List<@NotBlank @Size(max = 2048) String> links
    ) {}

    public record ReviewFixRequest(@NotNull @PositiveOrZero Long expectedRevision,
                                   @NotNull UUID attemptId, @NotNull Boolean accepted,
                                   @Size(max = 2000) String reason) {}

    public record FixView(UUID id, int ordinal, UUID releaseId, String releaseVersion,
                          String author, String description, List<String> links,
                          Instant submittedAt, Boolean accepted, String reviewer,
                          Instant reviewedAt, String reviewComment) {}

    public record BugPage(List<BugView> items, long total, int page, int totalPages) {}
    public record HistoryView(UUID id, String actor, Instant at, String action,
                              String field, String before, String after, String comment) {}
    public record ApiError(String code, String message, Map<String, String> fields) {}
    public record EditBugDescriptionRequest(@NotNull @PositiveOrZero Long expectedRevision,
                                            @NotBlank @Size(max = 10000) String description) {}
    public record AddBugCommentRequest(@NotBlank @Size(max = 5000) String text) {}
    public record AttachmentView(UUID id, String filename, String mediaType, int sizeBytes, Instant createdAt) {}

    public record ReleaseBugView(UUID id, String code, String title, long revision) {}
    public record UpdateReleaseRequest(@NotNull LocalDate plannedDate) {}
    public record ReleasedBugView(UUID id, String code, String title, List<String> links) {}
    public record ReleasePreview(ReleaseView release, List<ReleaseBugView> remaining, List<ReleasedBugView> fixed) {}
    public record PublishReleaseRequest(UUID nextReleaseId,
                                        @NotNull Map<@NotNull UUID, @NotNull @PositiveOrZero Long> expectedRevisions) {}
    public record RepeatBugRequest(@NotNull @PositiveOrZero Long expectedRevision,
                                   @NotBlank @Size(max = 2000) String reason) {}
    public record RestoreBugRequest(@NotNull @Valid ConfirmBugRequest plan,
                                    @NotBlank @Size(max = 2000) String reason) {}

    public record ReleaseView(UUID id, String version, LocalDate plannedDate, boolean released) {}

    public record ConfirmBugRequest(
            @NotNull @PositiveOrZero Long expectedRevision,
            @NotNull Priority priority,
            @NotNull UUID targetReleaseId,
            @NotNull LocalDate deadline,
            @NotBlank @Size(max = 2000) String basis,
            @NotNull UUID reviewerId,
            UUID assigneeId,
            @NotNull Boolean blocksRelease
            ) {}

    public record RejectBugRequest(
            @NotNull @PositiveOrZero Long expectedRevision,
            @NotNull Resolution resolution,
            @NotBlank @Size(max = 2000) String reason,
            @Size(max = 32) String duplicateCode
    ) {}
    public record BugRevisionRequest (
            @NotNull(message = "Передайте версию карточки")
            @PositiveOrZero(message = "Версия не может быть отрицательной")
            Long expectedRevision
    ) {}

    public record RefuseBugRequest (
            @NotNull(message = "Передайте версию карточки")
            @PositiveOrZero (message = "Версия не может быть отрицательной")
            Long expectedRevision,
            @NotBlank(message = "Укажите причину отказа")
            @Size(max=2000, message="Не больше 2000 символов")
            String reason
    ) {}
}
