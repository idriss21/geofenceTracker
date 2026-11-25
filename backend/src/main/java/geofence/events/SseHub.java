package geofence.events;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Registry of live SSE emitters for {@code GET /api/v1/stream/alerts}, plus the
 * fan-out that turns an {@link AlertChangedEvent} into an SSE frame of the form
 *
 * <pre>
 *   id:&lt;seq&gt;
 *   data:&lt;alert json&gt;
 * </pre>
 *
 * <p>Dead emitters are removed lazily: any I/O failure on
 * {@link SseEmitter#send(Object)} triggers removal from the registry so a
 * disconnected client does not keep the server working. A 15 s comment
 * heartbeat keeps proxies from timing the idle connection out and lets the
 * client detect a dead link promptly.
 *
 * <p>The emitter timeout is configurable via {@code geofence.stream.timeout-ms}
 * (default 30 minutes). On timeout the emitter completes and is dropped.
 */
@Component
public class SseHub {

    private static final Logger log = LoggerFactory.getLogger(SseHub.class);

    /** SSE comment heartbeat interval. */
    private static final long HEARTBEAT_MS = 15_000L;

    private final long timeoutMs;
    private final AlertEventPublisher publisher;

    private final CopyOnWriteArrayList<SseEmitter> emitters = new CopyOnWriteArrayList<>();

    public SseHub(@org.springframework.context.annotation.Lazy AlertEventPublisher publisher,
                  @Value("${geofence.stream.timeout-ms:1800000}") long timeoutMs) {
        // publisher is injected lazily: AlertEventPublisher depends on this hub, so a
        // plain constructor injection would be a cycle. @Lazy gives SseHub a proxy that
        // resolves to the real publisher on first use (subscribe() time), after both beans
        // are fully initialized.
        this.publisher = publisher;
        this.timeoutMs = timeoutMs;
    }

    /**
     * Create a new SSE emitter for one client. If {@code lastEventId} is
     * present, buffered events newer than it are replayed <em>first</em>, then
     * the emitter is registered for live events. Replay-before-register
     * prevents a gap: events published between the replay read and the
     * registration would otherwise be lost.
     */
    public SseEmitter subscribe(String lastEventId) {
        SseEmitter emitter = new SseEmitter(timeoutMs);
        emitter.onCompletion(() -> remove(emitter));
        emitter.onTimeout(() -> {
            emitter.complete();
            remove(emitter);
        });
        emitter.onError(ex -> remove(emitter));

        // Replay missed events (if any) before registering for live ones.
        if (lastEventId != null && !lastEventId.isBlank()) {
            try {
                long since = Long.parseLong(lastEventId.trim());
                publisher.replaySince(since, event -> sendEvent(emitter, event));
            } catch (NumberFormatException ignored) {
                // Malformed Last-Event-ID: skip replay, just go live.
            }
        }

        emitters.add(emitter);
        return emitter;
    }

    /** Fan an alert change out to every live client. */
    public void send(AlertChangedEvent event) {
        if (emitters.isEmpty()) return;
        for (SseEmitter e : emitters) {
            sendEvent(e, event);
        }
        log.trace("fanned out alert seq={} to {} clients", event.seq(), emitters.size());
    }

    /** Send a single framed event to one emitter, dropping it on I/O failure. */
    private void sendEvent(SseEmitter emitter, AlertChangedEvent event) {
        try {
            emitter.send(SseEmitter.event()
                    .id(Long.toString(event.seq()))
                    .data(event.alert(), org.springframework.http.MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException ex) {
            remove(emitter);
        }
    }

    /** Periodic heartbeat: a bare SSE comment keeps the connection alive. */
    public void heartbeat() {
        for (SseEmitter e : emitters) {
            try {
                e.send(SseEmitter.event().comment("keep-alive"));
            } catch (IOException | IllegalStateException ex) {
                remove(e);
            }
        }
    }

    public int clientCount() {
        return emitters.size();
    }

    // ---- internals ---------------------------------------------------------

    private void remove(SseEmitter emitter) {
        emitters.remove(emitter);
    }

    /** Spring scheduling hook driving {@link #heartbeat()} every 15 s. */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = HEARTBEAT_MS)
    public void scheduledHeartbeat() {
        heartbeat();
    }
}
