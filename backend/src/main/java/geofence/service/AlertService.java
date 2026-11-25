package geofence.service;

import geofence.api.error.ProblemCode;
import geofence.api.error.ProblemException;
import geofence.domain.Alert;
import geofence.domain.AlertStatus;
import geofence.domain.AuditEntry;
import geofence.store.AlertStore;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * Alert lifecycle with runtime ownership enforcement (rule R4). The coarse role
 * gate (OPERATOR / SUPERVISOR) is enforced in the security filter chain; this
 * service enforces the per-alert ownership rule that a URL rule cannot express:
 *
 * <ul>
 *   <li>{@code claim} — alert must be OPEN; idempotent if already claimed by the
 *       same user; otherwise becomes CLAIMED.</li>
 *   <li>{@code release} — alert must be CLAIMED; only the owner (or a
 *       SUPERVISOR) may release; otherwise {@code 403 NOT_ALERT_OWNER}.</li>
 *   <li>{@code resolve} — alert must be CLAIMED; only the owner (or a
 *       SUPERVISOR) may resolve; otherwise {@code 403 NOT_ALERT_OWNER}.</li>
 * </ul>
 * <p>
 * Every state change appends an audit entry in the same logical operation.
 */
@Service
public class AlertService {

    private final AlertStore store;
    private final geofence.events.AlertEventPublisher events;

    public AlertService(AlertStore store, geofence.events.AlertEventPublisher events) {
        this.store = store;
        this.events = events;
    }

    public java.util.List<Alert> list() {
        return store.all();
    }

    public Alert get(String id) {
        return store.find(id).orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
    }

    public java.util.List<AuditEntry> audit(String id) {
        get(id); // 404 if missing
        return store.auditFor(id);
    }

    public Alert claim(String id, String username) {
        Instant now = Instant.now();
        // Atomic OPEN -> CLAIMED compare-and-set: exactly one concurrent caller wins.
        if (store.claim(id, username, now) == 1) {
            store.appendAudit(id, new AuditEntry(now, username, "CLAIMED", "OPEN", "CLAIMED"));
            Alert claimed = store.find(id).orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
            events.publish(claimed);
            return claimed;
        }
        // 0 rows: reload once and decide the precise failure.
        Alert a = store.find(id).orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
        if (a.status() == AlertStatus.CLAIMED) {
            if (username.equals(a.claimedBy())) {
                return a; // idempotent: already claimed by this caller
            }
            throw new ProblemException(ProblemCode.ALERT_ALREADY_CLAIMED);
        }
        throw new ProblemException(ProblemCode.INVALID_STATE, "alert is " + a.status());
    }

    public Alert release(String id, String username, geofence.domain.Role role) {
        Instant now = Instant.now();
        boolean supervisor = role == geofence.domain.Role.SUPERVISOR;
        // Atomic CLAIMED -> OPEN compare-and-set; owner or SUPERVISOR only.
        if (store.release(id, username, supervisor) == 1) {
            store.appendAudit(id, new AuditEntry(now, username, "RELEASED", "CLAIMED", "OPEN"));
            Alert released = store.find(id).orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
            events.publish(released);
            return released;
        }
        Alert a = store.find(id).orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
        if (a.status() != AlertStatus.CLAIMED) {
            throw new ProblemException(ProblemCode.INVALID_STATE, "alert is " + a.status());
        }
        // CLAIMED but the caller is neither the owner nor a SUPERVISOR.
        throw new ProblemException(ProblemCode.NOT_ALERT_OWNER);
    }

    public Alert resolve(String id, String username, geofence.domain.Role role, String note) {
        Instant now = Instant.now();
        boolean supervisor = role == geofence.domain.Role.SUPERVISOR;
        // Atomic CLAIMED -> RESOLVED compare-and-set; owner or SUPERVISOR only.
        if (store.resolve(id, username, supervisor, now, note) == 1) {
            store.appendAudit(id, new AuditEntry(now, username, "RESOLVED", "CLAIMED", "RESOLVED"));
            Alert resolved = store.find(id).orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
            events.publish(resolved);
            return resolved;
        }
        Alert a = store.find(id).orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
        if (a.status() == AlertStatus.RESOLVED) {
            if (username.equals(a.resolvedBy())) {
                return a; // idempotent: already resolved by this caller
            }
            throw new ProblemException(ProblemCode.INVALID_STATE, "alert is RESOLVED");
        }
        if (a.status() != AlertStatus.CLAIMED) {
            throw new ProblemException(ProblemCode.INVALID_STATE, "alert is " + a.status());
        }
        // CLAIMED but the caller is neither the owner nor a SUPERVISOR.
        throw new ProblemException(ProblemCode.NOT_ALERT_OWNER);
    }
}
