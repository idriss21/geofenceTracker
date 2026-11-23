package geofence.service;

import geofence.domain.AlertStatus;
import geofence.store.AlertStore;
import geofence.store.AssetStore;
import org.springframework.stereotype.Service;

import java.util.Map;

/** Aggregates the {@code GET /api/v1/stats} payload. */
@Service
public class StatsService {

    private final AlertStore alerts;
    private final IngestCounter ingest;
    private final AssetStore assets;

    public StatsService(AlertStore alerts, IngestCounter ingest, AssetStore assets) {
        this.alerts = alerts;
        this.ingest = ingest;
        this.assets = assets;
    }

    public Map<String, Object> stats() {
        long open = alerts.all().stream().filter(a -> a.status() == AlertStatus.OPEN).count();
        long claimed = alerts.all().stream().filter(a -> a.status() == AlertStatus.CLAIMED).count();
        long resolved = alerts.all().stream().filter(a -> a.status() == AlertStatus.RESOLVED).count();
        return Map.of(
                "received", ingest.received(),
                "accepted", ingest.accepted(),
                "duplicates", ingest.duplicates(),
                "rejected", ingest.rejected(),
                "assets", assets.assetCount(),
                "alerts", Map.of("open", open, "claimed", claimed, "resolved", resolved));
    }
}
