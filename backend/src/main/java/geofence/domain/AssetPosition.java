package geofence.domain;

import java.time.Instant;

/**
 * The current position of an asset: the accepted report with the newest
 * {@code observedAt} (R2). Late reports never replace this.
 */
public record AssetPosition(
        String assetId,
        String reportId,
        Instant observedAt,
        double lat,
        double lon,
        String kind,
        Double speedKn,
        Double headingDeg,
        String source,
        SourceType sourceType) {
}
