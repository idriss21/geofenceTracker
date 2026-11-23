package geofence.api;

import geofence.config.OpenApiConfig;
import geofence.store.ZoneStore;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * {@code GET /api/v1/zones} — role OPERATOR / SUPERVISOR. Returns the GeoJSON
 * FeatureCollection loaded at start-up from {@code geofence.zones-file}
 * (see {@link geofence.store.ZonesLoader}). In the full deployment this is
 * served from PostgreSQL; here it is the in-memory {@link ZoneStore}.
 */
@Tag(name = "Zones", description = "Zone catalogue (role: OPERATOR / SUPERVISOR)")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME)
@RestController
@RequestMapping("/api/v1/zones")
public class ZoneController {

    private final ZoneStore zoneStore;

    public ZoneController(ZoneStore zoneStore) {
        this.zoneStore = zoneStore;
    }

    @GetMapping
    public Map<String, Object> zones() {
        return zoneStore.featureCollection();
    }
}
