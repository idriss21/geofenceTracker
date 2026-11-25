package geofence.api;

import geofence.config.OpenApiConfig;
import geofence.events.SseHub;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Server-sent events stream of alert changes.
 *
 * <p>{@code GET /api/v1/stream/alerts} returns a {@code text/event-stream}.
 * Each event has an {@code id} (a monotonically increasing sequence) and a
 * {@code data} line holding the Alert JSON (the post-change snapshot). On
 * reconnect the client sends {@code Last-Event-ID}; buffered events newer than
 * that id are replayed before live delivery resumes. A 15 s comment heartbeat
 * keeps the connection alive.
 *
 * <p>Role OPERATOR / SUPERVISOR (enforced in the security filter chain on
 * {@code /api/v1/stream/**}). The console reads this with {@code fetch} + a
 * stream reader because native {@code EventSource} cannot send the
 * {@code Authorization} header.
 */
@Tag(name = "Alerts", description = "Alert lifecycle and ownership (role: OPERATOR / SUPERVISOR)")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME)
@RestController
@RequestMapping("/api/v1/stream/alerts")
public class AlertStreamController {

    private final SseHub hub;

    public AlertStreamController(SseHub hub) {
        this.hub = hub;
    }

    @Operation(
            summary = "Stream alert changes (SSE)",
            description = "Server-sent events: id=<seq>, data=<Alert JSON>. Send Last-Event-ID on reconnect to replay missed events. 15s heartbeat.")
    @ApiResponse(responseCode = "200", description = "text/event-stream",
            content = @Content(mediaType = MediaType.TEXT_EVENT_STREAM_VALUE))
    @GetMapping(produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId) {
        return hub.subscribe(lastEventId);
    }
}
