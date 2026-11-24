package geofence.domain;

import java.time.Instant;

/**
 * One point in an asset's track history. Every accepted (non-duplicate) report
 * appends a track point, including late reports that do not move the current
 * position (R2: late reports go into the track only).
 */
public record TrackPoint(
        String reportId,
        Instant observedAt,
        double lat,
        double lon,
        String source,
        SourceType sourceType) {
}
