package com.fitnessanalyzer.cloud.web;

import org.springframework.http.HttpStatus;

/**
 * Expected API failure with a stable machine-readable code. Messages must never echo tokens,
 * request bodies or internal exception text.
 */
public class ApiException extends RuntimeException {

    public static final String DEVICE_NOT_ACTIVE = "device_not_active";
    public static final String DEVICE_REVOKE_FAILED = "device_revoke_failed";

    // 3.5-B Lite sync codes (docs/3.5-B_Lite_同步契约.md §5).
    public static final String SYNC_NOT_ENABLED = "sync_not_enabled";
    public static final String DEVICE_MISMATCH = "device_mismatch";
    public static final String INVALID_RECORD = "invalid_record";
    public static final String INVALID_CURSOR = "invalid_cursor";
    public static final String RECEIPT_MISMATCH = "receipt_mismatch";
    public static final String PAYLOAD_TOO_LARGE = "payload_too_large";
    public static final String TOO_MANY_RECORDS = "too_many_records";
    public static final String RATE_LIMITED = "rate_limited";

    private final HttpStatus status;
    private final String code;

    public ApiException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static ApiException badRequest(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "invalid_request", message);
    }

    public static ApiException validation(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "validation_error", message);
    }

    public static ApiException unauthenticated(String message) {
        return new ApiException(HttpStatus.UNAUTHORIZED, "unauthenticated", message);
    }

    public static ApiException forbidden(String message) {
        return new ApiException(HttpStatus.FORBIDDEN, "forbidden", message);
    }

    /**
     * Stable 403 for workspace-scoped requests whose account has no ACTIVE, unexpired
     * device session for the supplied {@code X-Device-Key}.
     */
    public static ApiException deviceNotActive() {
        return new ApiException(HttpStatus.FORBIDDEN, DEVICE_NOT_ACTIVE,
                "An active device session is required (X-Device-Key); register this device or sign in again");
    }

    public static ApiException syncNotEnabled() {
        return new ApiException(HttpStatus.FORBIDDEN, SYNC_NOT_ENABLED,
                "Cloud sync is not enabled on this server");
    }

    public static ApiException deviceMismatch() {
        return new ApiException(HttpStatus.FORBIDDEN, DEVICE_MISMATCH,
                "deviceId must equal the X-Device-Key of the active device session");
    }

    public static ApiException invalidRecord(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, INVALID_RECORD, message);
    }

    public static ApiException invalidCursor(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, INVALID_CURSOR, message);
    }

    public static ApiException receiptMismatch() {
        return new ApiException(HttpStatus.CONFLICT, RECEIPT_MISMATCH,
                "receiptId was already used with a different request");
    }

    public static ApiException payloadTooLarge(String message) {
        return new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, PAYLOAD_TOO_LARGE, message);
    }

    public static ApiException tooManyRecords(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, TOO_MANY_RECORDS, message);
    }

    public static ApiException notFound(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, "not_found", message);
    }

    public static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    /** Upstream dependency (IdP admin API) failed; the operation must be retried. */
    public static ApiException dependencyUnavailable(String code, String message) {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, code, message);
    }
}