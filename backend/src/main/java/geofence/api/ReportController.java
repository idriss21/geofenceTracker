package geofence.api;

import geofence.api.error.ProblemCode;
import geofence.api.error.ProblemException;
import geofence.domain.BatchResult;
import geofence.service.IngestService;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.stream.Collectors;

/**
 * {@code POST /api/v1/reports/batch} — role INGEST. Accepts
 * {@code application/x-ndjson} (else {@code 415 UNSUPPORTED_MEDIA_TYPE}), max
 * 1000 non-empty lines and 5 MB (else {@code 413 PAYLOAD_TOO_LARGE}). The full
 * ingest pipeline lives in {@link IngestService}: exactly-once (R1), event-time
 * order (R2), alert opening (R3 + the alert rule) and bad-input isolation (R6).
 *
 * <p>The media type is enforced by inspecting the {@code Content-Type} header
 * directly and the raw NDJSON body is read from the request reader, rather than
 * using {@code consumes} + {@code @RequestBody String}. Spring has no dedicated
 * {@code HttpMessageConverter} for {@code application/x-ndjson}, so relying on
 * content negotiation fails (400) under a real servlet container; this keeps
 * the contract identical while working in both MockMvc and Tomcat.
 */
@Tag(name = "Reports", description = "Batch ingest (role: INGEST)")
@SecurityRequirement(name = geofence.config.OpenApiConfig.BEARER_SCHEME)
@RestController
@RequestMapping("/api/v1/reports")
public class ReportController {

    private final IngestService ingestService;

    public ReportController(IngestService ingestService) {
        this.ingestService = ingestService;
    }

    @PostMapping(value = "/batch")
    public BatchResult batch(HttpServletRequest request) throws IOException {
        String contentType = request.getContentType();
        if (contentType == null
                || !MediaType.APPLICATION_NDJSON_VALUE.equalsIgnoreCase(contentType)) {
            throw new ProblemException(ProblemCode.UNSUPPORTED_MEDIA_TYPE);
        }
        String body = request.getReader().lines().collect(Collectors.joining("\n"));
        return ingestService.ingest(body);
    }
}
