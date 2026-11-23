package geofence.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code GET /health} — public. Returns {@code {"status":"UP"}} with 200 only
 * when the instance is ready.
 *
 * <p>In the default (no-DB) profile readiness is UP once the user store is
 * loaded. Under the {@code persistence} profile the database must also be
 * reachable (the {@code SELECT 1} probe), matching the deployment contract that
 * {@code /health} is UP only when the DB is reachable, migrations are applied
 * and zones are loaded. On SIGTERM the full deployment flips this to 503 during
 * graceful drain (still pending).
 */
@Tag(name = "Health", description = "Liveness/readiness (public)")
@RestController
public class HealthController {

    private final ObjectProvider<NamedParameterJdbcTemplate> jdbcProvider;

    public HealthController(ObjectProvider<NamedParameterJdbcTemplate> jdbcProvider) {
        this.jdbcProvider = jdbcProvider;
    }

    @Operation(summary = "Health check")
    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        NamedParameterJdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc != null) {
            try {
                jdbc.queryForObject("SELECT 1", Map.of(), Integer.class);
                body.put("status", "UP");
                body.put("db", "UP");
                return ResponseEntity.ok(body);
            } catch (Exception e) {
                body.put("status", "DOWN");
                body.put("db", "DOWN");
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(body);
            }
        }
        body.put("status", "UP");
        return ResponseEntity.ok(body);
    }
}


