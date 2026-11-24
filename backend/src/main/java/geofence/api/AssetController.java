package geofence.api;

import geofence.api.error.ProblemCode;
import geofence.api.error.ProblemException;
import geofence.domain.AssetPosition;
import geofence.domain.SourceType;
import geofence.domain.TrackPoint;
import geofence.service.AssetService;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;

/**
 * Asset read endpoints — role OPERATOR / SUPERVISOR (enforced in the security
 * chain).
 * <ul>
 *   <li>{@code GET /api/v1/assets?bbox=minLon,minLat,maxLon,maxLat&limit=}
 *       → {@code {items, truncated}} ordered by {@code assetId} (default limit
 *       1000, max 5000). When {@code minLon > maxLon} the box crosses the
 *       ±180° meridian.</li>
 *   <li>{@code GET /api/v1/assets/{assetId}} → one current position or 404.</li>
 *   <li>{@code GET /api/v1/assets/{assetId}/track?from=&to=&sourceType=&limit=}
 *       → {@code {items, truncated}}, oldest first (default limit 500, max
 *       5000). {@code sourceType} (CR-1, 1.1.0) optionally filters by the
 *       derived source type; an unknown value returns {@code 400}.</li>
 * </ul>
 *
 * <p>Malformed {@code bbox}, {@code from}/{@code to} timestamps, or a
 * {@code limit} outside {@code 1..max} (or non-integer) return
 * {@code 400 VALIDATION_FAILED}.
 */
@Tag(name = "Assets", description = "Asset current positions and track history (role: OPERATOR / SUPERVISOR)")
@SecurityRequirement(name = geofence.config.OpenApiConfig.BEARER_SCHEME)
@RestController
@RequestMapping("/api/v1/assets")
public class AssetController {

    private final AssetService assetService;

    public AssetController(AssetService assetService) {
        this.assetService = assetService;
    }

    @GetMapping
    public Map<String, Object> list(
            @RequestParam(name = "bbox", required = false) String bbox,
            @RequestParam(name = "limit", required = false) String limit) {
        AssetService.Bbox box = bbox == null ? null : parseBbox(bbox);
        int lim = parseLimit(limit, AssetService.DEFAULT_LIST_LIMIT, AssetService.MAX_LIST_LIMIT);
        AssetService.Page<AssetPosition> page = assetService.list(box, lim);
        return Map.of("items", page.items(), "truncated", page.truncated());
    }

    @GetMapping("/{assetId}")
    public AssetPosition one(@PathVariable String assetId) {
        return assetService.one(assetId)
                .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND, "asset not found"));
    }

    @GetMapping("/{assetId}/track")
    public Map<String, Object> track(
            @PathVariable String assetId,
            @RequestParam(name = "from", required = false) String from,
            @RequestParam(name = "to", required = false) String to,
            @RequestParam(name = "sourceType", required = false) String sourceType,
            @RequestParam(name = "limit", required = false) String limit) {
        Instant fromInstant = parseInstant(from, "from");
        Instant toInstant = parseInstant(to, "to");
        SourceType sourceTypeEnum = parseSourceType(sourceType);
        int lim = parseLimit(limit, AssetService.DEFAULT_TRACK_LIMIT, AssetService.MAX_TRACK_LIMIT);
        AssetService.Page<TrackPoint> page =
                assetService.track(assetId, fromInstant, toInstant, sourceTypeEnum, lim);
        return Map.of("items", page.items(), "truncated", page.truncated());
    }

    // ---- query-param parsing / validation ------------------------------

    private AssetService.Bbox parseBbox(String s) {
        String[] parts = s.split(",", -1);
        if (parts.length != 4) {
            throw new ProblemException(ProblemCode.VALIDATION_FAILED,
                    "bbox must be minLon,minLat,maxLon,maxLat");
        }
        double minLon = parseDouble(parts[0], "bbox");
        double minLat = parseDouble(parts[1], "bbox");
        double maxLon = parseDouble(parts[2], "bbox");
        double maxLat = parseDouble(parts[3], "bbox");
        if (!Double.isFinite(minLon) || !Double.isFinite(minLat)
                || !Double.isFinite(maxLon) || !Double.isFinite(maxLat)) {
            throw new ProblemException(ProblemCode.VALIDATION_FAILED, "bbox values must be finite");
        }
        if (minLat < -90 || maxLat > 90 || minLat > maxLat) {
            throw new ProblemException(ProblemCode.VALIDATION_FAILED,
                    "bbox latitude must be within [-90,90] and minLat <= maxLat");
        }
        if (minLon < -180 || minLon > 180 || maxLon < -180 || maxLon > 180) {
            throw new ProblemException(ProblemCode.VALIDATION_FAILED,
                    "bbox longitude must be within [-180,180]");
        }
        return new AssetService.Bbox(minLon, minLat, maxLon, maxLat);
    }

    private static double parseDouble(String s, String field) {
        try {
            return Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            throw new ProblemException(ProblemCode.VALIDATION_FAILED,
                    field + " values must be numbers");
        }
    }

    private int parseLimit(String s, int def, int max) {
        if (s == null || s.isBlank()) {
            return def;
        }
        int v;
        try {
            v = Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            throw new ProblemException(ProblemCode.VALIDATION_FAILED, "limit must be an integer");
        }
        if (v < 1 || v > max) {
            throw new ProblemException(ProblemCode.VALIDATION_FAILED,
                    "limit must be between 1 and " + max);
        }
        return v;
    }

    private Instant parseInstant(String s, String field) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException e) {
            throw new ProblemException(ProblemCode.VALIDATION_FAILED,
                    field + " must be an ISO-8601 instant");
        }
    }

    private SourceType parseSourceType(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return SourceType.valueOf(s);
        } catch (IllegalArgumentException e) {
            throw new ProblemException(ProblemCode.VALIDATION_FAILED,
                    "sourceType must be one of SATELLITE, GROUND, MOBILE, UNKNOWN");
        }
    }
}
