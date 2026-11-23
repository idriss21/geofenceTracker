package geofence.api.error;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.servlet.NoHandlerFoundException;

/**
 * Single exception barrier: turns every error, including framework errors, into
 * {@code application/problem+json} with a catalogue code. Never leaks stack
 * traces, SQL or internal names.
 */
@RestControllerAdvice
public class ProblemHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemHandler.class);

    private final ProblemFactory factory;

    public ProblemHandler(ProblemFactory factory) {
        this.factory = factory;
    }

    @ExceptionHandler(ProblemException.class)
    public ResponseEntity<ProblemResponse> onProblem(ProblemException ex, HttpServletRequest req) {
        ProblemResponse body = factory.create(ex.code(), ex.detail(), instance(req));
        return ResponseEntity.status(ex.code().status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ProblemResponse> onAccessDenied(AccessDeniedException ex, HttpServletRequest req) {
        // Role failures reach here when raised inside a controller; the filter chain
        // uses ProblemAccessDeniedHandler for URL-level denials.
        ProblemResponse body = factory.create(ProblemCode.FORBIDDEN, null, instance(req));
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ProblemResponse> onUnsupportedMedia(HttpMediaTypeNotSupportedException ex, HttpServletRequest req) {
        ProblemResponse body = factory.create(ProblemCode.UNSUPPORTED_MEDIA_TYPE, null, instance(req));
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    @ExceptionHandler({
            MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class,
            MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class,
            IllegalArgumentException.class
    })
    public ResponseEntity<ProblemResponse> onValidation(Exception ex, HttpServletRequest req) {
        ProblemResponse body = factory.create(ProblemCode.VALIDATION_FAILED, null, instance(req));
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    @ExceptionHandler(NoHandlerFoundException.class)
    public ResponseEntity<ProblemResponse> onNoHandler(NoHandlerFoundException ex, HttpServletRequest req) {
        // Unknown route (e.g. an optional endpoint the backend does not expose,
        // such as /api/v1/stream/alerts). Return 404, not 500 — the catalogue
        // already defines NOT_FOUND, and clients are expected to fall back.
        ProblemResponse body = factory.create(ProblemCode.NOT_FOUND, null, instance(req));
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemResponse> onAny(Exception ex, HttpServletRequest req) {
        log.error("Unhandled error on {} {}", req.getMethod(), req.getRequestURI(), ex);
        ProblemResponse body = factory.create(ProblemCode.INTERNAL_ERROR, null, instance(req));
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    private String instance(HttpServletRequest req) {
        return req == null ? null : req.getRequestURI();
    }
}
