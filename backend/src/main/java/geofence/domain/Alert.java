package geofence.domain;

import java.time.Instant;

/**
 * An alert. Serialized to JSON with camelCase names (Jackson renders record
 * components as-is, which already matches the contract: {@code alertId},
 * {@code assetId}, {@code triggerReportId}, ...).
 */
public record Alert(
        String alertId,
        String assetId,
        String zoneId,
        AlertStatus status,
        Instant openedAt,
        String triggerReportId,
        Instant triggerObservedAt,
        String claimedBy,
        Instant claimedAt,
        String resolvedBy,
        Instant resolvedAt,
        String resolutionNote) {
}
