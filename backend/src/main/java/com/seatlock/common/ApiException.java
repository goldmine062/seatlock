package com.seatlock.common;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

public class ApiException extends RuntimeException {
    private final HttpStatus status;
    private final String type;
    private final HttpHeaders headers;

    private ApiException(HttpStatus status, String type, String detail) {
        this(status, type, detail, HttpHeaders.EMPTY);
    }

    private ApiException(HttpStatus status, String type, String detail, HttpHeaders headers) {
        super(detail);
        this.status = status;
        this.type = type;
        this.headers = headers;
    }

    public static ApiException validation(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "validation-error", detail);
    }

    public static ApiException notFound(String detail) {
        return new ApiException(HttpStatus.NOT_FOUND, "not-found", detail);
    }

    public static ApiException seatConflict(String detail) {
        return conflict("seat-conflict", detail);
    }

    public static ApiException forbidden(String detail) {
        return new ApiException(HttpStatus.FORBIDDEN, "forbidden", detail);
    }

    public static ApiException conflict(String type, String detail) {
        return new ApiException(HttpStatus.CONFLICT, type, detail);
    }

    public static ApiException rateLimitExceeded(long retryAfterSeconds) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds));
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "rate-limit-exceeded",
                "The hold request limit has been exceeded for this user.", headers);
    }

    public HttpStatus status() {
        return status;
    }

    String type() {
        return type;
    }

    HttpHeaders headers() {
        return headers;
    }
}
