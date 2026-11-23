package geofence.domain;

import java.time.Instant;

/**
 * A parsed, validated ingest report line (the fixed 1.0.0 contract). Required
 * fields are {@code reportId}, {@code assetId}, {@code observedAt}, {@code lat},
 * {@code lon}; the rest are optional and may be {@code null}.
 *
 * @param reportId   max 64 chars; the exactly-once key (R1)
 * @param assetId    matches {@code ^[A-Z0-9][A-Z0-9-]{2,31}$}
 * @param observedAt event time (ISO-8601 instant); drives current-position ordering (R2)
 * @param lat         -90..90
 * @param lon        -180..180
 * @param kind       optional free-form label
 * @param speedKn    optional speed in knots
 * @param headingDeg optional heading 0..360
 * @param source     optional source label
 */
public record Report(
        String reportId,
        String assetId,
        Instant observedAt,
        double lat,
        double lon,
        String kind,
        Double speedKn,
        Double headingDeg,
        String source) {
}
