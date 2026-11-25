package geofence.events;

import geofence.domain.Alert;

/**
 * In-process signal that an alert was created or had its lifecycle state
 * changed (OPENED / CLAIMED / RELEASED / RESOLVED). Carries the post-change
 * snapshot so subscribers can push it straight onto the SSE stream without a
 * store reload.
 *
 * <p>This is a plain payload object, not a Spring
 * {@link org.springframework.context.ApplicationEvent}, published through
 * {@link AlertEventPublisher} which fans it out to the {@link SseHub}.
 */
public record AlertChangedEvent(long seq, Alert alert) {
}
