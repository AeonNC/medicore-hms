package com.medicore.hms.platform;

import org.springframework.http.HttpStatus;

import java.util.Map;

/** Business error rendered as RFC 9457 Problem Details with a stable machine-readable code. */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Map<String, Object> details;

    public ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, Map.of());
    }

    /** @param details extra Problem Details members, e.g. duplicate candidates or conflict options */
    public ApiException(HttpStatus status, String code, String message, Map<String, Object> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details;
    }

    public Map<String, Object> details() { return details; }

    public static ApiException notFound(String resource) {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", resource + " not found");
    }

    public HttpStatus status() { return status; }
    public String code() { return code; }
}
