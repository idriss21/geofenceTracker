package geofence.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.List;
import java.util.Map;

/**
 * Loads the zone catalogue at start-up. The GeoJSON {@code FeatureCollection}
 * is read from {@code geofence.zones-file} (env {@code ZONES_FILE}); the value
 * may be a {@code classpath:} or {@code file:} resource.
 *
 * <p>There is <strong>no fallback</strong>: if the file does not exist or cannot
 * be parsed, start-up fails fast with an {@link IllegalStateException} and the
 * application does not start. Zones are required for alert evaluation, so
 * running without them is unsafe.
 *
 * <p>The default {@code classpath:zones.geojson} is the bundled copy of
 * {@code candidate-pack/zones.geojson}; production deployments override it with
 * a filesystem path via {@code ZONES_FILE}.
 */
@Component
public class ZonesLoader {

    private static final Logger log = LoggerFactory.getLogger(ZonesLoader.class);

    private final ObjectMapper mapper;
    private final ZoneStore zoneStore;
    private final ZoneIndex zoneIndex;
    private final ZonesPersister zonesPersister;
    private final Resource zonesResource;

    public ZonesLoader(ObjectMapper mapper,
                       ZoneStore zoneStore,
                       ZoneIndex zoneIndex,
                       ZonesPersister zonesPersister,
                       @Value("${geofence.zones-file}") Resource zonesResource) {
        this.mapper = mapper;
        this.zoneStore = zoneStore;
        this.zoneIndex = zoneIndex;
        this.zonesPersister = zonesPersister;
        this.zonesResource = zonesResource;
    }

    @PostConstruct
    void load() {
        if (zonesResource == null || !zonesResource.exists()) {
            throw new IllegalStateException("geofence.zones-file does not exist or is not readable: "
                    + (zonesResource != null ? zonesResource.getDescription() : "<null>"));
        }
        Map<String, Object> collection;
        try (InputStream in = zonesResource.getInputStream()) {
            @SuppressWarnings("unchecked")
            Map<String, Object> parsed = mapper.readValue(in, Map.class);
            collection = parsed;
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Failed to read/parse zones file: " + zonesResource.getDescription(), e);
        }
        if (!"FeatureCollection".equals(collection.get("type"))) {
            throw new IllegalStateException(
                    "Zones file is not a GeoJSON FeatureCollection: " + zonesResource.getDescription());
        }
        Object features = collection.get("features");
        int count = features instanceof List<?> list ? list.size() : 0;
        zoneStore.store(collection);
        zoneIndex.load(collection);
        // Under the persistence profile this upserts every zone into the
        // `zones` table so the catalogue is durable; otherwise it is a no-op.
        zonesPersister.persist(collection);
        log.info("Loaded {} zone(s) from {}", count, zonesResource.getDescription());
    }
}
