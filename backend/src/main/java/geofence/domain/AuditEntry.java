package geofence.domain;

import java.time.Instant;

/** One row of the append-only alert audit trail. {@code actor} is "system" for OPENED. */
public record AuditEntry(
        Instant at,
        String actor,
        String action,
        String fromStatus,
        String toStatus) {
}
