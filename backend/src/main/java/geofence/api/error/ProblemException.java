package geofence.api.error;

/**
 * Thrown from controllers/services to produce a problem+json response with a
 * catalogue code. Handled by {@link ProblemHandler}.
 */
public class ProblemException extends RuntimeException {

    private final ProblemCode code;
    private final String detail;

    public ProblemException(ProblemCode code) {
        this(code, null);
    }

    public ProblemException(ProblemCode code, String detail) {
        super(code + (detail == null ? "" : ": " + detail));
        this.code = code;
        this.detail = detail;
    }

    public ProblemCode code() {
        return code;
    }

    public String detail() {
        return detail;
    }
}
