package geofence.store;

import geofence.domain.Alert;
import geofence.domain.AlertStatus;
import geofence.domain.AuditEntry;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Alert store contract with a per-alert append-only audit trail.
 *
 * <p>Two implementations, selected by Spring profile:
 * <ul>
 *   <li>{@link InMemoryAlertStore} (default) — seeded with one OPEN alert so the
 *       RBAC / ownership flow can be exercised end-to-end without a DB.</li>
 *   <li>{@code JdbcAlertStore} ({@code persistence} profile) — PostgreSQL-backed;
 *       R3 (one OPEN/CLAIMED alert per asset+zone) is enforced by the partial
 *       unique index {@code alerts_one_active_per_asset_zone_uk}, and the audit
 *       trail is made append-only by a trigger on {@code alert_audit}.</li>
 * </ul>
 */
public interface AlertStore {

    /**
     * Resets the store (used by tests).
     */
    void reset();

    Optional<Alert> find(String id);

    List<Alert> all();

    void appendAudit(String alertId, AuditEntry entry);

    List<AuditEntry> auditFor(String alertId);

    /**
     * R3: is there an OPEN or CLAIMED alert for this (asset, zone)?
     */
    boolean hasActive(String assetId, String zoneId);

    /**
     * Opens a new OPEN alert with a generated id and appends the OPENED audit
     * entry (actor {@code system}) in the same logical operation. The caller is
     * responsible for checking {@link #hasActive} first (R3). The JDBC impl makes
     * this race-safe via {@code ON CONFLICT ... DO NOTHING} against the partial
     * unique index, returning {@code null} when an active alert already exists.
     */
    Alert open(String assetId, String zoneId,
               String triggerReportId, Instant triggerObservedAt, Instant openedAt);

    /**
     * A pending alert-open: the trigger report and the instant the alert is
     * opened. Batched R3 opens share one {@code openedAt} (a single ingest pass).
     */
    record OpenRequest(String assetId, String zoneId, String triggerReportId,
                       Instant triggerObservedAt, Instant openedAt) {
    }

    /**
     * Batched R3 open: attempt to open several alerts in one pass, returning the
     * alerts actually opened. An {@code ON CONFLICT} against the partial unique
     * index suppresses a request when an OPEN/CLAIMED alert already exists for
     * that (asset, zone), so the result may be shorter than the input. The JDBC
     * impl uses a single multi-row {@code INSERT ... ON CONFLICT ... DO NOTHING
     * RETURNING}; the in-memory default loops {@link #open}.
     */
    default List<Alert> openBatch(List<OpenRequest> requests) {
        List<Alert> opened = new ArrayList<>();
        for (OpenRequest r : requests) {
            Alert a = open(r.assetId(), r.zoneId(), r.triggerReportId(),
                    r.triggerObservedAt(), r.openedAt());
            if (a != null) {
                opened.add(a);
            }
        }
        return opened;
    }

    /**
     * Atomic OPEN → CLAIMED compare-and-set: the row is updated only when it is
     * still {@code OPEN}, so concurrent claims from two instances cannot both
     * succeed. Returns the number of rows changed (1 on success, 0 when the
     * alert is missing or not {@code OPEN}). The caller appends the audit entry
     * and re-reads the alert when this returns 1.
     */
    int claim(String alertId, String username, Instant now);

    /**
     * Atomic CLAIMED → OPEN compare-and-set; only the current owner or a
     * SUPERVISOR may release. Returns the number of rows changed (1 on success,
     * 0 when the alert is missing, not {@code CLAIMED}, or owned by someone
     * else and the caller is not a SUPERVISOR).
     */
    int release(String alertId, String username, boolean isSupervisor);

    /**
     * Atomic CLAIMED → RESOLVED compare-and-set; only the current owner or a
     * SUPERVISOR may resolve. Returns the number of rows changed (1 on success,
     * 0 when the alert is missing, not {@code CLAIMED}, or owned by someone
     * else and the caller is not a SUPERVISOR).
     */
    int resolve(String alertId, String username, boolean isSupervisor, Instant now, String note);

    /**
     * In-memory alert store with a per-alert append-only audit trail. Seeded with
     * one OPEN alert so the RBAC / ownership flow can be exercised end-to-end
     * without a DB. The full deployment persists these in PostgreSQL via Flyway
     * migrations, where R3 (one active alert per asset+zone) is enforced by a
     * partial unique index; here {@link #hasActive} provides the same check for the
     * single-instance skeleton.
     */
    @Component
    @Profile("!persistence")
    class InMemoryAlertStore implements AlertStore {

        private final ConcurrentMap<String, Alert> alerts = new ConcurrentHashMap<>();
        private final ConcurrentMap<String, List<AuditEntry>> auditByAlert = new ConcurrentHashMap<>();
        private final AtomicLong idSeq = new AtomicLong(1001);

        public InMemoryAlertStore() {
            seed();
        }

        @Override
        public synchronized void reset() {
            alerts.clear();
            auditByAlert.clear();
            idSeq.set(1001);
            seed();
        }

        private void seed() {
            Instant now = Instant.now();
            Alert seed = new Alert(
                    "A-1001", "ASSET-001", "ZONE-RESTRICTED-1", AlertStatus.OPEN,
                    now, "RPT-0001", now.minusSeconds(120),
                    null, null, null, null, null);
            alerts.put(seed.alertId(), seed);
            auditByAlert.put(seed.alertId(),
                    Collections.synchronizedList(new ArrayList<>(List.of(
                            new AuditEntry(now, "system", "OPENED", null, "OPEN")))));
        }

        @Override
        public Optional<Alert> find(String id) {
            return Optional.ofNullable(alerts.get(id));
        }

        @Override
        public List<Alert> all() {
            return new ArrayList<>(alerts.values());
        }

        @Override
        public void appendAudit(String alertId, AuditEntry entry) {
            auditByAlert.computeIfAbsent(alertId, k -> Collections.synchronizedList(new ArrayList<>()))
                    .add(entry);
        }

        @Override
        public List<AuditEntry> auditFor(String alertId) {
            List<AuditEntry> list = auditByAlert.get(alertId);
            return list == null ? List.of() : new ArrayList<>(list);
        }

        @Override
        public boolean hasActive(String assetId, String zoneId) {
            return alerts.values().stream().anyMatch(a ->
                    a.assetId().equals(assetId)
                            && a.zoneId().equals(zoneId)
                            && (a.status() == AlertStatus.OPEN || a.status() == AlertStatus.CLAIMED));
        }

        @Override
        public Alert open(String assetId, String zoneId,
                          String triggerReportId, Instant triggerObservedAt, Instant openedAt) {
            String id = String.format("A-%04d", idSeq.incrementAndGet());
            Alert alert = new Alert(id, assetId, zoneId, AlertStatus.OPEN, openedAt,
                    triggerReportId, triggerObservedAt, null, null, null, null, null);
            alerts.put(id, alert);
            appendAudit(id, new AuditEntry(openedAt, "system", "OPENED", null, "OPEN"));
            return alert;
        }

        @Override
        public synchronized int claim(String alertId, String username, Instant now) {
            Alert a = alerts.get(alertId);
            if (a == null || a.status() != AlertStatus.OPEN) {
                return 0;
            }
            alerts.put(alertId, new Alert(
                    a.alertId(), a.assetId(), a.zoneId(), AlertStatus.CLAIMED, a.openedAt(),
                    a.triggerReportId(), a.triggerObservedAt(),
                    username, now, null, null, null));
            return 1;
        }

        @Override
        public synchronized int release(String alertId, String username, boolean isSupervisor) {
            Alert a = alerts.get(alertId);
            if (a == null || a.status() != AlertStatus.CLAIMED) {
                return 0;
            }
            if (!username.equals(a.claimedBy()) && !isSupervisor) {
                return 0;
            }
            alerts.put(alertId, new Alert(
                    a.alertId(), a.assetId(), a.zoneId(), AlertStatus.OPEN, a.openedAt(),
                    a.triggerReportId(), a.triggerObservedAt(),
                    null, null, null, null, null));
            return 1;
        }

        @Override
        public synchronized int resolve(String alertId, String username, boolean isSupervisor,
                                        Instant now, String note) {
            Alert a = alerts.get(alertId);
            if (a == null || a.status() != AlertStatus.CLAIMED) {
                return 0;
            }
            if (!username.equals(a.claimedBy()) && !isSupervisor) {
                return 0;
            }
            alerts.put(alertId, new Alert(
                    a.alertId(), a.assetId(), a.zoneId(), AlertStatus.RESOLVED, a.openedAt(),
                    a.triggerReportId(), a.triggerObservedAt(),
                    a.claimedBy(), a.claimedAt(), username, now, note));
            return 1;
        }
    }
}

