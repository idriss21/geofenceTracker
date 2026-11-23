package geofence.store.jdbc;

import geofence.domain.Alert;
import geofence.domain.AlertStatus;
import geofence.domain.AuditEntry;
import geofence.store.AlertStore;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * PostgreSQL-backed {@link AlertStore}, active under the {@code persistence}
 * profile. R3 (one OPEN/CLAIMED alert per asset+zone) is enforced by the
 * partial unique index {@code alerts_one_active_per_asset_zone_uk}: {@link #open}
 * inserts with {@code ON CONFLICT ... DO NOTHING} against it and returns
 * {@code null} when an active alert already exists, so concurrent opens from two
 * instances cannot duplicate. The audit trail is append-only by trigger.
 */
@Repository
@Profile("persistence")
public class JdbcAlertStore implements AlertStore {

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcAlertStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void reset() {
        // Order matters: alert_audit first, then alerts. RESTART IDENTITY
        // resets both seq columns; the standalone alert_id_seq is reset too so
        // the first generated alert id is A-1001 again.
        jdbc.getJdbcTemplate().execute(
                "TRUNCATE TABLE alert_audit, alerts RESTART IDENTITY CASCADE");
        jdbc.getJdbcTemplate().execute("ALTER SEQUENCE alert_id_seq RESTART WITH 1001");
    }

    @Override
    public Optional<Alert> find(String id) {
        List<Alert> rows = jdbc.query(
                "SELECT alert_id, asset_id, zone_id, status, opened_at, "
                        + "trigger_report_id, trigger_observed_at, claimed_by, claimed_at, "
                        + "resolved_by, resolved_at, resolution_note "
                        + "FROM alerts WHERE alert_id = :alertId",
                new MapSqlParameterSource("alertId", id),
                JdbcAlertStore::mapAlert);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<Alert> all() {
        return jdbc.query(
                "SELECT alert_id, asset_id, zone_id, status, opened_at, "
                        + "trigger_report_id, trigger_observed_at, claimed_by, claimed_at, "
                        + "resolved_by, resolved_at, resolution_note "
                        + "FROM alerts ORDER BY seq",
                new MapSqlParameterSource(),
                JdbcAlertStore::mapAlert);
    }

    /**
     * Atomic OPEN → CLAIMED compare-and-set. Returns the number of rows changed
     * (1 on success, 0 when the alert is missing or not OPEN). The row-level
     * lock + {@code WHERE status = 'OPEN'} guarantee exactly one concurrent
     * caller wins, so two instances can never both claim the same alert.
     */
    @Override
    public int claim(String alertId, String username, Instant now) {
        return jdbc.update(
                "UPDATE alerts SET status = 'CLAIMED', claimed_by = :username, claimed_at = :now "
                        + "WHERE alert_id = :alertId AND status = 'OPEN'",
                new MapSqlParameterSource()
                        .addValue("username", username)
                        .addValue("now", Timestamp.from(now))
                        .addValue("alertId", alertId));
    }

    /**
     * Atomic CLAIMED → OPEN compare-and-set; owner or SUPERVISOR only. Returns
     * the number of rows changed (1 on success, 0 when the alert is missing,
     * not CLAIMED, or owned by someone else and the caller is not a SUPERVISOR).
     */
    @Override
    public int release(String alertId, String username, boolean isSupervisor) {
        return jdbc.update(
                "UPDATE alerts SET status = 'OPEN', claimed_by = NULL, claimed_at = NULL "
                        + "WHERE alert_id = :alertId AND status = 'CLAIMED' "
                        + "AND (claimed_by = :username OR :isSupervisor = true)",
                new MapSqlParameterSource()
                        .addValue("alertId", alertId)
                        .addValue("username", username)
                        .addValue("isSupervisor", isSupervisor));
    }

    /**
     * Atomic CLAIMED → RESOLVED compare-and-set; owner or SUPERVISOR only.
     * Returns the number of rows changed (1 on success, 0 when the alert is
     * missing, not CLAIMED, or owned by someone else and the caller is not a
     * SUPERVISOR).
     */
    @Override
    public int resolve(String alertId, String username, boolean isSupervisor,
                       Instant now, String note) {
        return jdbc.update(
                "UPDATE alerts SET status = 'RESOLVED', resolved_by = :username, "
                        + "resolved_at = :now, resolution_note = :note "
                        + "WHERE alert_id = :alertId AND status = 'CLAIMED' "
                        + "AND (claimed_by = :username OR :isSupervisor = true)",
                new MapSqlParameterSource()
                        .addValue("alertId", alertId)
                        .addValue("username", username)
                        .addValue("isSupervisor", isSupervisor)
                        .addValue("now", Timestamp.from(now))
                        .addValue("note", note));
    }

    @Override
    public void appendAudit(String alertId, AuditEntry entry) {
        SqlParameterSource p = new MapSqlParameterSource()
                .addValue("alertId", alertId)
                .addValue("at", Timestamp.from(entry.at()))
                .addValue("actor", entry.actor())
                .addValue("action", entry.action())
                .addValue("fromStatus", entry.fromStatus())
                .addValue("toStatus", entry.toStatus());
        jdbc.update(
                "INSERT INTO alert_audit (alert_id, at, actor, action, from_status, to_status) "
                        + "VALUES (:alertId, :at, :actor, :action, :fromStatus, :toStatus)",
                p);
    }

    @Override
    public List<AuditEntry> auditFor(String alertId) {
        return jdbc.query(
                "SELECT at, actor, action, from_status, to_status "
                        + "FROM alert_audit WHERE alert_id = :alertId ORDER BY seq",
                new MapSqlParameterSource("alertId", alertId),
                (rs, row) -> new AuditEntry(
                        rs.getTimestamp("at").toInstant(),
                        rs.getString("actor"),
                        rs.getString("action"),
                        rs.getString("from_status"),
                        rs.getString("to_status")));
    }

    @Override
    public boolean hasActive(String assetId, String zoneId) {
        Boolean exists = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM alerts "
                        + "WHERE asset_id = :assetId AND zone_id = :zoneId "
                        + "AND status IN ('OPEN', 'CLAIMED'))",
                new MapSqlParameterSource()
                        .addValue("assetId", assetId)
                        .addValue("zoneId", zoneId),
                Boolean.class);
        return Boolean.TRUE.equals(exists);
    }

    /**
     * R3 race-safe open: insert with {@code ON CONFLICT (asset_id, zone_id) WHERE
     * status IN ('OPEN','CLAIMED') DO NOTHING RETURNING} the generated alert_id.
     * When the partial unique index matches (an active alert already exists) no
     * row is returned and this returns {@code null}. The {@code alert_id} default
     * ('A-' || nextval(...)) supplies the public id.
     */
    @Override
    public Alert open(String assetId, String zoneId,
                      String triggerReportId, Instant triggerObservedAt, Instant openedAt) {
        SqlParameterSource p = new MapSqlParameterSource()
                .addValue("assetId", assetId)
                .addValue("zoneId", zoneId)
                .addValue("openedAt", Timestamp.from(openedAt))
                .addValue("triggerReportId", triggerReportId)
                .addValue("triggerObservedAt", Timestamp.from(triggerObservedAt));
        List<Alert> inserted = jdbc.query(
                "INSERT INTO alerts (asset_id, zone_id, status, opened_at, "
                        + "trigger_report_id, trigger_observed_at) "
                        + "VALUES (:assetId, :zoneId, 'OPEN', :openedAt, "
                        + ":triggerReportId, :triggerObservedAt) "
                        + "ON CONFLICT (asset_id, zone_id) WHERE status IN ('OPEN', 'CLAIMED') "
                        + "DO NOTHING "
                        + "RETURNING alert_id, asset_id, zone_id, status, opened_at, "
                        + "trigger_report_id, trigger_observed_at, claimed_by, claimed_at, "
                        + "resolved_by, resolved_at, resolution_note",
                p, JdbcAlertStore::mapAlert);
        if (inserted.isEmpty()) {
            return null; // an OPEN/CLAIMED alert already exists for this (asset, zone)
        }
        Alert alert = inserted.get(0);
        appendAudit(alert.alertId(),
                new AuditEntry(openedAt, "system", "OPENED", null, "OPEN"));
        return alert;
    }

    /**
     * Batched R3 open: a single multi-row {@code INSERT ... ON CONFLICT
     * (asset_id, zone_id) WHERE status IN ('OPEN','CLAIMED') DO NOTHING
     * RETURNING ...}. Requests that collide with an already-active alert are
     * silently dropped, so the returned list (one alert per actually-opened
     * row) may be shorter than the input; an OPENED audit entry is appended for
     * each opened alert only.
     */
    @Override
    public List<Alert> openBatch(List<OpenRequest> requests) {
        if (requests.isEmpty()) {
            return List.of();
        }
        StringBuilder sql = new StringBuilder(
                "INSERT INTO alerts (asset_id, zone_id, status, opened_at, "
                        + "trigger_report_id, trigger_observed_at) VALUES ");
        List<Object> args = new ArrayList<>();
        for (int i = 0; i < requests.size(); i++) {
            OpenRequest r = requests.get(i);
            if (i > 0) {
                sql.append(", ");
            }
            sql.append("(?,?,?,?,?,?)");
            args.add(r.assetId());
            args.add(r.zoneId());
            args.add("OPEN");
            args.add(Timestamp.from(r.openedAt()));
            args.add(r.triggerReportId());
            args.add(Timestamp.from(r.triggerObservedAt()));
        }
        sql.append(" ON CONFLICT (asset_id, zone_id) WHERE status IN ('OPEN', 'CLAIMED') ")
                .append("DO NOTHING RETURNING alert_id, asset_id, zone_id, status, opened_at, ")
                .append("trigger_report_id, trigger_observed_at, claimed_by, claimed_at, ")
                .append("resolved_by, resolved_at, resolution_note");
        List<Alert> inserted = jdbc.getJdbcTemplate().query(
                sql.toString(), JdbcAlertStore::mapAlert, args.toArray());
        for (Alert a : inserted) {
            appendAudit(a.alertId(),
                    new AuditEntry(a.openedAt(), "system", "OPENED", null, "OPEN"));
        }
        return inserted;
    }

    private static Alert mapAlert(ResultSet rs, int row) throws SQLException {
        return new Alert(
                rs.getString("alert_id"),
                rs.getString("asset_id"),
                rs.getString("zone_id"),
                AlertStatus.valueOf(rs.getString("status")),
                rs.getTimestamp("opened_at").toInstant(),
                rs.getString("trigger_report_id"),
                rs.getTimestamp("trigger_observed_at").toInstant(),
                rs.getString("claimed_by"),
                instant(rs.getTimestamp("claimed_at")),
                rs.getString("resolved_by"),
                instant(rs.getTimestamp("resolved_at")),
                rs.getString("resolution_note"));
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
