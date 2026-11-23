package geofence.store;

import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * In-memory zone catalogue populated once at start-up by {@link ZonesLoader}
 * from the GeoJSON file referenced by {@code geofence.zones-file}. Holds the
 * parsed {@code FeatureCollection} so {@code GET /api/v1/zones} can serve it
 * without re-reading disk on every request.
 *
 * <p>Immutable after start-up (populated exactly once); reads are safe from any
 * thread. In the full deployment this is backed by PostgreSQL; here it is held
 * in memory for the runnable skeleton.
 */
@Component
public class ZoneStore {

    private volatile Map<String, Object> featureCollection = Collections.emptyMap();

    /** Package-private: only {@link ZonesLoader} populates the store. */
    void store(Map<String, Object> featureCollection) {
        // Shallow immutable copy; the nested features list is never mutated after load.
        this.featureCollection = Map.copyOf(featureCollection);
    }

    public Map<String, Object> featureCollection() {
        return featureCollection;
    }

    public int size() {
        Object features = featureCollection.get("features");
        return features instanceof List<?> list ? list.size() : 0;
    }
}
