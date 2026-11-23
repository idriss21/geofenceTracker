package geofence.store;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only in-memory spatial index over the zone catalogue, used by the ingest
 * pipeline to decide whether an asset's current position is inside a zone
 * (the alert rule). Built once at start-up by {@link ZonesLoader} from the same
 * GeoJSON {@code FeatureCollection} that {@link ZoneStore} serves.
 *
 * <p>Point-in-polygon uses the even-odd ray-casting algorithm and handles:
 * <ul>
 *   <li>Polygon with holes (inside the outer ring and not inside any hole),</li>
 *   <li>MultiPolygon (inside any part),</li>
 *   <li>the ±180° antimeridian: a ring whose longitude span exceeds 180° is
 *       unwrapped by adding 360° to negative longitudes, and the test point is
 *       shifted into the ring's unwrapped range.</li>
 * </ul>
 *
 * <p>This is reference data only — never a correctness lock (the full deployment
 * relies on PostgreSQL). Immutable after load; reads are safe from any thread.
 */
@Component
public class ZoneIndex {

    private static final Logger log = LoggerFactory.getLogger(ZoneIndex.class);

    /** One zone. {@code polygons} is a list of polygons; each polygon is a list of rings (ring 0 = outer, rest = holes). */
    private record Zone(String zoneId, String name, String zoneClass, List<List<double[][]>> polygons) {
    }

    private volatile Map<String, Zone> zones = Map.of();

    /** Package-private: only {@link ZonesLoader} populates the index. */
    void load(Map<String, Object> collection) {
        Map<String, Zone> built = new LinkedHashMap<>();
        Object featuresObj = collection.get("features");
        if (featuresObj instanceof List<?> features) {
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
                String type = String.valueOf(geom.get("type"));
                List<List<double[][]>> polys = new ArrayList<>();
                if ("Polygon".equals(type)) {
                    polys.add(toRings((List<?>) geom.get("coordinates")));
                } else if ("MultiPolygon".equals(type)) {
                    for (Object part : (List<?>) geom.get("coordinates")) {
                        polys.add(toRings((List<?>) part));
                    }
                }
                built.put(zoneId, new Zone(zoneId, name, cls, polys));
            }
        }
        this.zones = Map.copyOf(built);
        log.info("ZoneIndex built with {} zone(s)", built.size());
    }

    @SuppressWarnings("unchecked")
    private List<double[][]> toRings(List<?> ringsJson) {
        List<double[][]> rings = new ArrayList<>();
        for (Object ring : ringsJson) {
            List<?> pts = (List<?>) ring;
            double[][] arr = new double[pts.size()][];
            for (int i = 0; i < pts.size(); i++) {
                List<?> c = (List<?>) pts.get(i);
                arr[i] = new double[]{
                        ((Number) c.get(0)).doubleValue(),
                        ((Number) c.get(1)).doubleValue()
                };
            }
            rings.add(arr);
        }
        return rings;
    }

    public boolean contains(String zoneId, double lat, double lon) {
        Zone z = zones.get(zoneId);
        return z != null && contains(z, lat, lon);
    }

    /** Zone IDs of RESTRICTED zones whose geometry contains the point. */
    public List<String> restrictedContaining(double lat, double lon) {
        List<String> out = new ArrayList<>();
        for (Zone z : zones.values()) {
            if ("RESTRICTED".equals(z.zoneClass()) && contains(z, lat, lon)) {
                out.add(z.zoneId());
            }
        }
        return out;
    }

    private boolean contains(Zone z, double lat, double lon) {
        for (List<double[][]> polygon : z.polygons()) {
            if (polygon.isEmpty()) {
                continue;
            }
            if (pointInRing(polygon.get(0), lon, lat)) {
                boolean inHole = false;
                for (int h = 1; h < polygon.size(); h++) {
                    if (pointInRing(polygon.get(h), lon, lat)) {
                        inHole = true;
                        break;
                    }
                }
                if (!inHole) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Even-odd ray casting for a single ring. {@code ring[i]} = {lon, lat}.
     * Antimeridian-crossing rings (longitude span > 180°) are unwrapped.
     */
    private boolean pointInRing(double[][] ring, double lon, double lat) {
        int n = ring.length;
        if (n < 3) {
            return false;
        }
        double minLon = Double.POSITIVE_INFINITY;
        double maxLon = Double.NEGATIVE_INFINITY;
        for (double[] p : ring) {
            if (p[0] < minLon) minLon = p[0];
            if (p[0] > maxLon) maxLon = p[0];
        }
        boolean cross = (maxLon - minLon) > 180.0;
        double x = lon;
        if (cross && x < minLon) {
            x += 360.0;
        }
        boolean inside = false;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double xi = cross && ring[i][0] < 0 ? ring[i][0] + 360.0 : ring[i][0];
            double xj = cross && ring[j][0] < 0 ? ring[j][0] + 360.0 : ring[j][0];
            double yi = ring[i][1];
            double yj = ring[j][1];
            if ((yi > lat) != (yj > lat)) {
                double xInt = xi + (lat - yi) / (yj - yi) * (xj - xi);
                if (x < xInt) {
                    inside = !inside;
                }
            }
        }
        return inside;
    }
}
