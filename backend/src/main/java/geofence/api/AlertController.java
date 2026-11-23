package geofence.api;

import geofence.api.error.ProblemCode;
import geofence.api.error.ProblemException;
import geofence.domain.Alert;
import geofence.domain.AuditEntry;
import geofence.service.AlertService;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Alert endpoints — role OPERATOR / SUPERVISOR (enforced in the security chain).
 * Ownership (R4) is enforced inside {@link AlertService}.
 */
@Tag(name = "Alerts", description = "Alert lifecycle and ownership (role: OPERATOR / SUPERVISOR)")
@SecurityRequirement(name = geofence.config.OpenApiConfig.BEARER_SCHEME)
@RestController
@RequestMapping("/api/v1/alerts")
public class AlertController {

    private final AlertService alertService;
    private final geofence.security.SecurityUtil securityUtil;

    public AlertController(AlertService alertService, geofence.security.SecurityUtil securityUtil) {
        this.alertService = alertService;
        this.securityUtil = securityUtil;
    }

    @GetMapping
    public List<Alert> list() {
        return alertService.list();
    }

    @GetMapping("/{id}")
    public Alert one(@PathVariable String id) {
        return alertService.get(id);
    }

    @GetMapping("/{id}/audit")
    public List<AuditEntry> audit(@PathVariable String id) {
        return alertService.audit(id);
    }

    @PostMapping("/{id}/claim")
    public Alert claim(@PathVariable String id) {
        return alertService.claim(id, securityUtil.currentUsername());
    }

    @PostMapping("/{id}/release")
    public Alert release(@PathVariable String id) {
        return alertService.release(id, securityUtil.currentUsername(), securityUtil.currentRole());
    }

    @PostMapping("/{id}/resolve")
    public Alert resolve(@PathVariable String id, @RequestBody(required = false) Map<String, String> body) {
        String note = body == null ? null : body.get("note");
        if (note == null || note.isBlank() || note.length() > 500) {
            throw new ProblemException(ProblemCode.VALIDATION_FAILED, "note must be 1..500 chars");
        }
        return alertService.resolve(id, securityUtil.currentUsername(), securityUtil.currentRole(), note);
    }

}
