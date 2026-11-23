package geofence.store.jdbc;

import com.fasterxml.jackson.databind.ObjectMapper;
import geofence.store.ZonesPersister;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

/**
 * PostgreSQL-backed {@link ZonesPersister}, active under the {@code persistence}
 * profile. At start-up it upserts every zone from the loaded GeoJSON
 * catalogue into the {@code zones} table (V1) with
 * {@code INSERT ... ON CONFLICT (zone_id) DO UPDATE}, so the reference data is
 * durable and two instances can start together. The geometry is stored as
 * GeoJSON text; the in-memory {@link geofence.store.ZoneIndex} is still the
 * authority for point-in-polygon evaluation.
 *
 * <p>{@link DependsOnDatabaseInitialization} guarantees Flyway has created the
 * {@code zones} table before this bean initializes.
 */
@Repository
@Profile("persistence")
@DependsOnDatabaseInitialization
public class JdbcZonesPersister implements ZonesPersister {

    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public JdbcZonesPersister(NamedParameterJdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    public void persist(Map<String, Object> featureCollection) {
        Object featuresObj = featureCollection.get("features");
        if (!(featuresObj instanceof List<?> features)) {
            return;
        }
        int upserted = 0;
        for (Object f : features) {
            if (!(f instanceof Map<?, ?> feat)) {
                continue;
            }
            Map<?, ?> props = (Map<?, ?>) feat.get("properties");
            Map<?, ?> geom = (Map<?, ?>) feat.get("geometry");
            if (props == null || geom == null) {
                continue;
            }
            String zoneId = String.valueOf(props.get("zoneId"));
            String name = String.valueOf(props.get("name"));
            String cls = String.valueOf(props.get("class"));
            String geometryJson;
            try {
                geometryJson = mapper.writeValueAsString(geom);
            } catch (Exception e) {
                throw new IllegalStateException(
                        "Failed to serialize geometry for zone " + zoneId, e);
            }
            MapSqlParameterSource p = new MapSqlParameterSource()
                    .addValue("zoneId", zoneId)
                    .addValue("name", name)
                    .addValue("class", cls)
                    .addValue("geometry", geometryJson);
            jdbc.update(
                    "INSERT INTO zones (zone_id, name, class, geometry) "
                            + "VALUES (:zoneId, :name, :class, :geometry) "
                            + "ON CONFLICT (zone_id) DO UPDATE "
                            + "SET name = EXCLUDED.name, class = EXCLUDED.class, "
                            + "    geometry = EXCLUDED.geometry",
                    p);
            upserted++;
        }
    }
}
