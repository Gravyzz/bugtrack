package ru.hits.bugtrack.service;

import org.hibernate.exception.ConstraintViolationException;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;

import java.util.Map;

public class ApiException extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    private final Map<String, String> fields;
    public ApiException(HttpStatus status, String code, String message, Map<String, String> fields) {
        super(message);
        this.status = status;
        this.code = code;
        this.fields = fields;
    }
    public ApiException(HttpStatus status, String code, String message) {
        this(status,code,message, Map.of());
    }
    public HttpStatus getStatus() { return status; }
    public String getCode() { return code; }

    public static ApiException unauthorized() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Сеанс завершён. Войдите снова.");
    }
    public static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Данные не найдены или недоступны.");
    }
    public static ApiException forbidden() {
        return new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Для этого действия недостаточно прав.");
    }

    public Map<String, String> getFields() {
        return fields;
    }

    public static ApiException validation(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION", message, Map.of(field,message));
    }

    static RuntimeException duplicateField(DataIntegrityViolationException error, String constraint,
                                           String field, String message) {
        for (Throwable cause = error.getCause(); cause != null; cause = cause.getCause()) {
            boolean hibernateMatch = cause instanceof ConstraintViolationException violation
                    && constraint.equals(violation.getConstraintName());
            boolean postgresMatch = cause instanceof PSQLException postgres && "23505".equals(postgres.getSQLState())
                    && postgres.getServerErrorMessage() != null
                    && constraint.equals(postgres.getServerErrorMessage().getConstraint());
            if (hibernateMatch || postgresMatch) {
                return new ApiException(HttpStatus.CONFLICT, "CONFLICT", message, Map.of(field, message));
            }
        }
        return error;
    }

    public static ApiException conflict(String message) {
        return new ApiException(HttpStatus.CONFLICT, "CONFLICT", message);
    }
}
