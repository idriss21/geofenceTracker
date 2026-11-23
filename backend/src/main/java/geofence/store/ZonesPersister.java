package geofence.store;

import java.util.Map;

/**
 * Optionally persists the zone catalogue to durable storage at start-up.
 *
 * <p>Two implementations, selected by Spring profile:
 * <ul>
 *   <li>{@link NoOpZonesPersister} (default, {@code !persistence}) — does
 *       nothing; zones live only in the in-memory {@link ZoneStore} /
 *       {@link ZoneIndex} for the DB-free runnable skeleton.</li>
 *   <li>{@code geofence.store.jdbc.JdbcZonesPersister} ({@code persistence}) —
 *       upserts each zone row into the PostgreSQL {@code zones} table so the
 *       catalogue is durable and shared across instances. The {@link ZoneIndex}
 *       is still kept in memory because point-in-polygon evaluation needs the
 *       decoded geometries.</li>
 * </ul>
 *
 * <p>The argument is the parsed GeoJSON {@code FeatureCollection} (the same map
 * {@link ZonesLoader} feeds to {@link ZoneStore} and {@link ZoneIndex}).
 */
public interface ZonesPersister {

    void persist(Map<String, Object> featureCollection);
}
