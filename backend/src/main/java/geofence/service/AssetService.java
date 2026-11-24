package geofence.service;

import geofence.domain.AssetPosition;
import geofence.domain.SourceType;
import geofence.domain.TrackPoint;
import geofence.store.AssetStore;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Read-side queries over the ingest state held in {@link AssetStore}:
 * <ul>
 *   <li>{@code GET /api/v1/assets?bbox=&limit=} — current positions ordered by
 *       {@code assetId}, optionally filtered by a bounding box (a box whose
 *       {@code minLon > maxLon} crosses the ±180° meridian).</li>
 *   <li>{@code GET /api/v1/assets/{assetId}} — one current position.</li>
 *   <li>{@code GET /api/v1/assets/{assetId}/track?from=&to=&limit=} — track
 *       history, oldest first, optionally bounded by an {@code observedAt}
 *       range.</li>
 * </ul>
 *
 * <p>Every list endpoint returns at most {@code limit} rows and a
 * {@code truncated} flag that is {@code true} when more rows matched. Limits are
 * validated by {@link geofence.api.AssetController} (1..max, else 400).
 */
@Service
public class AssetService {

    public static final int DEFAULT_LIST_LIMIT = 1000;
    public static final int MAX_LIST_LIMIT = 5000;
    public static final int DEFAULT_TRACK_LIMIT = 500;
    public static final int MAX_TRACK_LIMIT = 5000;

    private final AssetStore assetStore;

    public AssetService(AssetStore assetStore) {
        this.assetStore = assetStore;
    }

    /**
     * A WGS84 bounding box {@code minLon,minLat,maxLon,maxLat}.
     */
    public record Bbox(double minLon, double minLat, double maxLon, double maxLat) {

        /**
         * {@code true} when {@code minLon > maxLon} (the box wraps the antimeridian).
         */
        public boolean crossesAntimeridian() {
            return minLon > maxLon;
        }

        /**
         * Whether the point (lat, lon) falls inside the box.
         */
        public boolean contains(double lat, double lon) {
            if (lat < minLat || lat > maxLat) {
                return false;
            }
            if (crossesAntimeridian()) {
                return lon >= minLon || lon <= maxLon;
            }
            return lon >= minLon && lon <= maxLon;
        }
    }

    /**
     * A page of results: the rows plus a flag for whether more matched.
     */
    public record Page<T>(List<T> items, boolean truncated) {
    }

    /**
     * Current positions ordered by {@code assetId}, optionally constrained to a
     * bounding box, truncated to {@code limit} rows.
     */
    public Page<AssetPosition> list(Bbox bbox, int limit) {
        List<AssetPosition> matched = new ArrayList<>();
        for (AssetPosition p : assetStore.allPositions()) {
            if (bbox == null || bbox.contains(p.lat(), p.lon())) {
                matched.add(p);
            }
        }
        matched.sort(Comparator.comparing(AssetPosition::assetId));
        return truncate(matched, limit);
    }

    /**
     * The current position of one asset, or empty if none is known.
     */
    public Optional<AssetPosition> one(String assetId) {
        return assetStore.current(assetId);
    }

    /**
     * Track history for one asset, oldest first, optionally bounded by an
     * {@code observedAt} range ({@code from} inclusive, {@code to} inclusive),
     * truncated to {@code limit} rows.
     *
     * <p>Track points are appended in arrival order, which is not necessarily
     * {@code observedAt} order (late reports append without moving the current
     * position — R2), so the result is sorted by {@code observedAt}.
     *
     * @param sourceType optional CR-1 filter: when non-null, only points whose
     *                   {@code sourceType} matches are returned (the derivation
     *                   is already on every {@link TrackPoint}).
     */
    public Page<TrackPoint> track(String assetId, Instant from, Instant to,
                                  SourceType sourceType, int limit) {
        List<TrackPoint> matched = new ArrayList<>();
        for (TrackPoint p : assetStore.track(assetId)) {
            if (from != null && p.observedAt().isBefore(from)) {
                continue;
            }
            if (to != null && p.observedAt().isAfter(to)) {
                continue;
            }
            if (sourceType != null && p.sourceType() != sourceType) {
                continue;
            }
            matched.add(p);
        }
        matched.sort(Comparator.comparing(TrackPoint::observedAt));
        return truncate(matched, limit);
    }

    private static <T> Page<T> truncate(List<T> rows, int limit) {
        boolean truncated = rows.size() > limit;
        if (truncated) {
            rows = new ArrayList<>(rows.subList(0, limit));
        }
        return new Page<>(rows, truncated);
    }
}
