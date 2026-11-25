package geofence.events;

import geofence.domain.Alert;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Assigns a monotonically increasing {@code seq} to every alert change and
 * fans the resulting {@link AlertChangedEvent} out to a bounded replay buffer
 * plus the live {@link SseHub}.
 *
 * <p>The {@code seq} is used as the SSE event {@code id}. On reconnect a client
 * sends {@code Last-Event-ID}; {@link #replaySince(long, java.util.function.LongConsumer)}
 * replays every buffered event whose {@code seq} is greater than that id, in
 * order, so a brief disconnect loses no alert. The buffer is bounded (default
 * 256): once full the oldest entry is evicted, so a client that falls too far
 * behind will miss events and must reconcile via a fresh list load (the console
 * already does this on reconnect).
 *
 * <p>This is an in-process mechanism (single JVM). It works in the default
 * no-DB dev profile and in the persistence profile alike. A future task can
 * replace/augment it with PostgreSQL {@code LISTEN/NOTIFY} so multiple backend
 * instances share one event bus.
 */
@Component
public class AlertEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(AlertEventPublisher.class);

    /** Bounded replay buffer for {@code Last-Event-ID} reconnects. */
    private static final int BUFFER_SIZE = 256;

    private final SseHub hub;
    private final java.util.concurrent.atomic.AtomicLong seq = new java.util.concurrent.atomic.AtomicLong(0);
    private final Deque<AlertChangedEvent> buffer = new ArrayDeque<>();
    private final Object lock = new Object();

    public AlertEventPublisher(SseHub hub) {
        this.hub = hub;
    }

    /**
     * Assign the next seq, append to the replay buffer (evicting the oldest if
     * full), and push to all live SSE clients.
     */
    public void publish(Alert alert) {
        if (alert == null) return;
        long id = seq.incrementAndGet();
        AlertChangedEvent event = new AlertChangedEvent(id, alert);
        synchronized (lock) {
            buffer.addLast(event);
            while (buffer.size() > BUFFER_SIZE) {
                buffer.removeFirst();
            }
        }
        hub.send(event);
        log.debug("published alert change seq={} alert={} status={}", id, alert.alertId(), alert.status());
    }

    /**
     * Replay every buffered event with {@code seq > lastSeenId} to the given
     * consumer, in ascending seq order. Used by {@link SseHub} on reconnect
     * <em>before</em> the emitter is registered for live events, so there is no
     * gap between replay and the first live event.
     */
    public void replaySince(long lastSeenId, java.util.function.Consumer<AlertChangedEvent> sink) {
        synchronized (lock) {
            for (AlertChangedEvent e : buffer) {
                if (e.seq() > lastSeenId) {
                    sink.accept(e);
                }
            }
        }
    }

    /** Test/diagnostic accessor for the highest seq assigned so far. */
    public long lastSeq() {
        return seq.get();
    }
}
