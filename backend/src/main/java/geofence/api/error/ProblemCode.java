package geofence.api.error;

/**
 * Catalogue of problem codes (RFC 9457 {@code application/problem+json}).
 * Each carries its HTTP status and a short title. Never include stack traces,
 * SQL or internal names in a response.
 */
public enum ProblemCode {

    VALIDATION_FAILED(400, "Validation failed"),
    UNAUTHENTICATED(401, "Unauthenticated"),
    FORBIDDEN(403, "Forbidden"),
    NOT_ALERT_OWNER(403, "Not alert owner"),
    NOT_FOUND(404, "Not found"),
    ALERT_ALREADY_CLAIMED(409, "Alert already claimed"),
    INVALID_STATE(409, "Invalid state"),
    PAYLOAD_TOO_LARGE(413, "Payload too large"),
    UNSUPPORTED_MEDIA_TYPE(415, "Unsupported media type"),
    INTERNAL_ERROR(500, "Internal error");

    public final int status;
    public final String title;

    ProblemCode(int status, String title) {
        this.status = status;
        this.title = title;
    }
}
