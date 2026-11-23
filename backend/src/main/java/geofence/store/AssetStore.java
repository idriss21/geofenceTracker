package geofence.store;

import geofence.domain.AssetPosition;
import geofence.domain.Report;
import geofence.domain.TrackPoint;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Ingest state contract: the exactly-once key (R1), the current position per
 * asset (R2 newest {@code observedAt}), and the per-asset track history.
 *
 * <p>Two implementations coexist, selected by Spring profile:
 * <ul>
 *   <li>{@link InMemoryAssetStore} (default) — a {@code ConcurrentHashMap}-backed
 *       skeleton store used when no database is configured.</li>
 *   <li>{@code JdbcAssetStore} ({@code persistence} profile) — backed by
 *       PostgreSQL, where R1 is the {@code UNIQUE(report_id)} constraint and the
 *       track history is the {@code reports} table.</li>
 * </ul>
 *
 * <p>{@link #markSeen} records a report and is the exactly-once gate: it returns
 * {@code true} for a new report (accept it) and {@code false} for a duplicate
 * (change nothing). The in-memory impl dedupes on {@code reportId}; the JDBC
 * impl inserts into {@code reports} with {@code ON CONFLICT (report_id) DO
 * NOTHING RETURNING}, which is what makes two instances agree (R1).
 */
public interface AssetStore {

    /**
     * Resets all ingest state (used by tests).
     */
    void reset();

    /**
     * Records the report as seen.
     *
     * @return {@code true} if this is a new report (accept it); {@code false} if
     * its {@code reportId} was already present (duplicate — change
     * nothing, R1).
     */
    boolean markSeen(Report report);

    Optional<AssetPosition> current(String assetId);

    void setCurrent(AssetPosition position);

    /**
     * Batched R1 gate: records a whole batch of reports and returns a per-report
     * accepted flag (index {@code i} is {@code true} iff
     * {@code reports.get(i).reportId()} was new). The JDBC impl collapses this
     * into a single multi-row {@code INSERT ... ON CONFLICT (report_id) DO
     * NOTHING RETURNING report_id}; the in-memory default loops {@link #markSeen}.
     */
    default boolean[] markSeenBatch(List<Report> reports) {
        boolean[] accepted = new boolean[reports.size()];
        for (int i = 0; i < reports.size(); i++) {
            accepted[i] = markSeen(reports.get(i));
        }
        return accepted;
    }

    /**
     * Batched R2 read: the current position for every requested asset in one
     * query. Assets with no known position are omitted from the result.
     */
    default Map<String, AssetPosition> currentBatch(Collection<String> assetIds) {
        Map<String, AssetPosition> out = new HashMap<>();
        for (String id : assetIds) {
            current(id).ifPresent(p -> out.put(id, p));
        }
        return out;
    }

    /**
     * Batched R2 write: upsert one current position per asset in a single
     * statement. The JDBC impl uses a conditional multi-row upsert
     * ({@code WHERE assets.observed_at < excluded.observed_at}); the in-memory
     * default loops {@link #setCurrent}.
     */
    default void setCurrentBatch(List<AssetPosition> positions) {
        for (AssetPosition p : positions) {
            setCurrent(p);
        }
    }

    void addTrack(String assetId, TrackPoint point);

    List<TrackPoint> track(String assetId);

    /**
     * Number of assets with a known current position (feeds {@code GET /stats}).
     */
    int assetCount();

    List<AssetPosition> allPositions();

    /**
     * In-memory state for the ingest pipeline: the set of seen report IDs (R1
     * exactly-once key), the current position per asset (R2 event-time newest),
     * and the per-asset track history.
     *
     * <p>The {@code reportId} dedupe uses a concurrent set, so {@link #markSeen}
     * is atomic: it returns {@code false} if the ID was already present (a
     * duplicate). This is sufficient for the single-instance skeleton; the full
     * deployment enforces exactly-once with a PostgreSQL {@code UNIQUE(report_id)}
     * constraint so two instances agree.
     */
    @Component
    @Profile("!persistence")
    class InMemoryAssetStore implements AssetStore {

        private final Set<String> seenReportIds = ConcurrentHashMap.newKeySet();
        private final ConcurrentMap<String, AssetPosition> current = new ConcurrentHashMap<>();
        private final ConcurrentMap<String, List<TrackPoint>> tracks = new ConcurrentHashMap<>();

        @Override
        public synchronized void reset() {
            seenReportIds.clear();
            current.clear();
            tracks.clear();
        }

        @Override
        public boolean markSeen(Report report) {
            return seenReportIds.add(report.reportId());
        }

        @Override
        public Optional<AssetPosition> current(String assetId) {
            return Optional.ofNullable(current.get(assetId));
        }

        @Override
        public void setCurrent(AssetPosition position) {
            current.put(position.assetId(), position);
        }

        @Override
        public void addTrack(String assetId, TrackPoint point) {
            tracks.computeIfAbsent(assetId, k -> Collections.synchronizedList(new ArrayList<>()))
                    .add(point);
        }

        @Override
        public List<TrackPoint> track(String assetId) {
            List<TrackPoint> list = tracks.get(assetId);
            return list == null ? List.of() : new ArrayList<>(list);
        }

        @Override
        public int assetCount() {
            return current.size();
        }

        @Override
        public List<AssetPosition> allPositions() {
            return new ArrayList<>(current.values());
        }
    }
}

