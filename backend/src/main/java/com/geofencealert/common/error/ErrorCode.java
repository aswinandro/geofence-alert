package com.geofencealert.common.error;

import org.springframework.http.HttpStatus;

/** The problem codes from the catalogue in openapi.yaml, each with its HTTP status. */
public enum ErrorCode {
    VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "Validation failed"),
    UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "Authentication required"),
    FORBIDDEN(HttpStatus.FORBIDDEN, "Forbidden"),
    NOT_ALERT_OWNER(HttpStatus.FORBIDDEN, "Not the owner of the alert"),
    NOT_FOUND(HttpStatus.NOT_FOUND, "Not found"),
    ALERT_ALREADY_CLAIMED(HttpStatus.CONFLICT, "Alert already claimed"),
    INVALID_STATE(HttpStatus.CONFLICT, "Invalid state"),
    PAYLOAD_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "Payload too large"),
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type"),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "Internal error");

    private final HttpStatus status;
    private final String title;

    ErrorCode(HttpStatus status, String title) {
        this.status = status;
        this.title = title;
    }

    public HttpStatus status() {
        return status;
    }

    public String title() {
        return title;
    }

    /**
     * The catalogue code for a status raised by the framework rather than by our own code.
     * The catalogue has no code for 405 or 406; they map to the closest meaning while the
     * HTTP status itself stays correct.
     */
    public static ErrorCode forStatus(int status) {
        return switch (status) {
            case 401 -> UNAUTHENTICATED;
            case 403 -> FORBIDDEN;
            case 404, 405 -> NOT_FOUND;
            case 413 -> PAYLOAD_TOO_LARGE;
            case 415 -> UNSUPPORTED_MEDIA_TYPE;
            default -> status >= 500 ? INTERNAL_ERROR : VALIDATION_FAILED;
        };
    }
}
