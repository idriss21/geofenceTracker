package geofence.store.jdbc;

import geofence.domain.AssetPosition;
import geofence.domain.Report;
import geofence.domain.SourceType;
import geofence.domain.TrackPoint;
import geofence.store.AssetStore;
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
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * PostgreSQL-backed {@link AssetStore}, active under the {@code persistence}
 * profile. The {@code reports} table is both the exactly-once key (R1, via
 * {@code UNIQUE(report_id)}) and the track history; {@code assets} holds the
 * one-row-per-asset current position and is advanced only when the new report
 * is newer (R2, via a conditional upsert).
 */
@Repository
@Profile("persistence")
public class JdbcAssetStore implements AssetStore {

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcAssetStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void reset() {
        // RESTART IDENTITY resets the reports.seq identity; CASCADE clears
        // dependents. assets has no FK referencing reports, so both are listed.
        jdbc.getJdbcTemplate().execute(
                "TRUNCATE TABLE reports, assets RESTART IDENTITY CASCADE");
    }

    /**
     * R1 exactly-once: insert the report with {@code ON CONFLICT (report_id) DO
     * NOTHING RETURNING report_id}. A returned row means accepted (new); no row
     * means the {@code reportId} was already stored (duplicate). The same insert
     * is what populates the track history, so {@link #addTrack} is a no-op here.
     */
    @Override
    public boolean markSeen(Report report) {
        SqlParameterSource p = new MapSqlParameterSource()
                .addValue("reportId", report.reportId())
                .addValue("assetId", report.assetId())
                .addValue("observedAt", Timestamp.from(report.observedAt()))
                .addValue("lat", report.lat())
                .addValue("lon", report.lon())
                .addValue("kind", report.kind())
                .addValue("speedKn", report.speedKn())
                .addValue("headingDeg", report.headingDeg())
                .addValue("source", report.source());
        List<String> inserted = jdbc.queryForList(
                "INSERT INTO reports (report_id, asset_id, observed_at, lat, lon, "
                        + "kind, speed_kn, heading_deg, source) "
                        + "VALUES (:reportId, :assetId, :observedAt, :lat, :lon, "
                        + ":kind, :speedKn, :headingDeg, :source) "
                        + "ON CONFLICT (report_id) DO NOTHING "
                        + "RETURNING report_id",
                p, String.class);
        return !inserted.isEmpty();
    }

    /**
     * Batched R1: one multi-row {@code INSERT ... ON CONFLICT (report_id) DO
     * NOTHING RETURNING report_id}. The returned report_ids are the accepted
     * (new) reports; anything else in {@code reports} is a duplicate.
     */
    @Override
    public boolean[] markSeenBatch(List<Report> reports) {
        if (reports.isEmpty()) {
            return new boolean[0];
        }
        StringBuilder sql = new StringBuilder(
                "INSERT INTO reports (report_id, asset_id, observed_at, lat, lon, "
                        + "kind, speed_kn, heading_deg, source) VALUES ");
        // R1 keys on reportId, so a reportId repeated *within* the batch is a
        // duplicate: the multi-row INSERT's ON CONFLICT (report_id) DO NOTHING
        // skips the later row (it collides with the row inserted earlier in this
        // same statement), and RETURNING yields the report_id once. Track the
        // first occurrence of each reportId so only that index can be marked
        // accepted; later occurrences are duplicates regardless of DB state.
        int n = reports.size();
        Map<String, Integer> firstIndex = new HashMap<>();
        boolean[] isFirst = new boolean[n];
        for (int i = 0; i < n; i++) {
            isFirst[i] = firstIndex.putIfAbsent(reports.get(i).reportId(), i) == null;
        }
        List<Object> args = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Report r = reports.get(i);
            if (i > 0) {
                sql.append(", ");
            }
            sql.append("(?,?,?,?,?,?,?,?,?)");
            args.add(r.reportId());
            args.add(r.assetId());
            args.add(Timestamp.from(r.observedAt()));
            args.add(r.lat());
            args.add(r.lon());
            args.add(r.kind());
            args.add(r.speedKn());
            args.add(r.headingDeg());
            args.add(r.source());
        }
        sql.append(" ON CONFLICT (report_id) DO NOTHING RETURNING report_id");
        List<String> inserted = jdbc.getJdbcTemplate().query(
                sql.toString(), (rs, rowNum) -> rs.getString(1), args.toArray());
        Set<String> acceptedIds = new HashSet<>(inserted);
        boolean[] accepted = new boolean[n];
        for (int i = 0; i < n; i++) {
            accepted[i] = isFirst[i] && acceptedIds.contains(reports.get(i).reportId());
        }
        return accepted;
    }

    @Override
    public Optional<AssetPosition> current(String assetId) {
        List<AssetPosition> rows = jdbc.query(
                "SELECT asset_id, report_id, observed_at, lat, lon, kind, speed_kn, "
                        + "heading_deg, source FROM assets WHERE asset_id = :assetId",
                new MapSqlParameterSource("assetId", assetId),
                JdbcAssetStore::mapPosition);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /**
     * R2 event-time: upsert the current position, but only advance it when the
     * new report is strictly newer than the stored one. The {@code WHERE} clause
     * makes this safe even if the in-memory read in the service is stale (two
     * instances), so a late report can never move the current position.
     */
    @Override
    public void setCurrent(AssetPosition position) {
        SqlParameterSource p = new MapSqlParameterSource()
                .addValue("assetId", position.assetId())
                .addValue("reportId", position.reportId())
                .addValue("observedAt", Timestamp.from(position.observedAt()))
                .addValue("lat", position.lat())
                .addValue("lon", position.lon())
                .addValue("kind", position.kind())
                .addValue("speedKn", position.speedKn())
                .addValue("headingDeg", position.headingDeg())
                .addValue("source", position.source());
        jdbc.update(
                "INSERT INTO assets (asset_id, report_id, observed_at, lat, lon, "
                        + "kind, speed_kn, heading_deg, source) "
                        + "VALUES (:assetId, :reportId, :observedAt, :lat, :lon, "
                        + ":kind, :speedKn, :headingDeg, :source) "
                        + "ON CONFLICT (asset_id) DO UPDATE "
                        + "SET report_id = excluded.report_id, "
                        + "    observed_at = excluded.observed_at, "
                        + "    lat = excluded.lat, lon = excluded.lon, "
                        + "    kind = excluded.kind, speed_kn = excluded.speed_kn, "
                        + "    heading_deg = excluded.heading_deg, source = excluded.source "
                        + "WHERE assets.observed_at < excluded.observed_at",
                p);
    }

    /**
     * Batched R2 read: current position for every requested asset in one query.
     */
    @Override
    public Map<String, AssetPosition> currentBatch(Collection<String> assetIds) {
        if (assetIds.isEmpty()) {
            return Map.of();
        }
        List<AssetPosition> rows = jdbc.query(
                "SELECT asset_id, report_id, observed_at, lat, lon, kind, speed_kn, "
                        + "heading_deg, source FROM assets WHERE asset_id IN (:ids)",
                new MapSqlParameterSource("ids", assetIds),
                JdbcAssetStore::mapPosition);
        Map<String, AssetPosition> out = new HashMap<>();
        for (AssetPosition p : rows) {
            out.put(p.assetId(), p);
        }
        return out;
    }

    /**
     * Batched R2 write: one multi-row conditional upsert. Each asset appears at
     * most once (the service dedupes to the newest position per asset), so the
     * {@code ON CONFLICT (asset_id) DO UPDATE} never touches a row twice.
     */
    @Override
    public void setCurrentBatch(List<AssetPosition> positions) {
        if (positions.isEmpty()) {
            return;
        }
        StringBuilder sql = new StringBuilder(
                "INSERT INTO assets (asset_id, report_id, observed_at, lat, lon, "
                        + "kind, speed_kn, heading_deg, source) VALUES ");
        List<Object> args = new ArrayList<>();
        for (int i = 0; i < positions.size(); i++) {
            AssetPosition p = positions.get(i);
            if (i > 0) {
                sql.append(", ");
            }
            sql.append("(?,?,?,?,?,?,?,?,?)");
            args.add(p.assetId());
            args.add(p.reportId());
            args.add(Timestamp.from(p.observedAt()));
            args.add(p.lat());
            args.add(p.lon());
            args.add(p.kind());
            args.add(p.speedKn());
            args.add(p.headingDeg());
            args.add(p.source());
        }
        sql.append(" ON CONFLICT (asset_id) DO UPDATE ")
                .append("SET report_id = excluded.report_id, ")
                .append("    observed_at = excluded.observed_at, ")
                .append("    lat = excluded.lat, lon = excluded.lon, ")
                .append("    kind = excluded.kind, speed_kn = excluded.speed_kn, ")
                .append("    heading_deg = excluded.heading_deg, source = excluded.source ")
                .append("WHERE assets.observed_at < excluded.observed_at");
        jdbc.getJdbcTemplate().update(sql.toString(), args.toArray());
    }

    /**
     * No-op: the track history is the {@code reports} table, written by {@link #markSeen}.
     */
    @Override
    public void addTrack(String assetId, TrackPoint point) {
        // intentionally empty
    }

    @Override
    public List<TrackPoint> track(String assetId) {
        return jdbc.query(
                "SELECT report_id, observed_at, lat, lon, source, source_type FROM reports "
                        + "WHERE asset_id = :assetId "
                        + "ORDER BY observed_at, report_id",
                new MapSqlParameterSource("assetId", assetId),
                JdbcAssetStore::mapTrackPoint);
    }

    @Override
    public int assetCount() {
        Long count = jdbc.queryForObject(
                "SELECT count(*) FROM assets",
                new MapSqlParameterSource(), Long.class);
        return count == null ? 0 : count.intValue();
    }

    @Override
    public List<AssetPosition> allPositions() {
        return jdbc.query(
                "SELECT asset_id, report_id, observed_at, lat, lon, kind, speed_kn, "
                        + "heading_deg, source FROM assets ORDER BY asset_id",
                new MapSqlParameterSource(),
                JdbcAssetStore::mapPosition);
    }

    private static AssetPosition mapPosition(ResultSet rs, int row) throws SQLException {
        return new AssetPosition(
                rs.getString("asset_id"),
                rs.getString("report_id"),
                instant(rs.getTimestamp("observed_at")),
                rs.getDouble("lat"),
                rs.getDouble("lon"),
                rs.getString("kind"),
                nullableDouble(rs, "speed_kn"),
                nullableDouble(rs, "heading_deg"),
                rs.getString("source"),
                SourceType.derive(rs.getString("source")));
    }

    private static TrackPoint mapTrackPoint(ResultSet rs, int row) throws SQLException {
        // coalesce(source_type, geofence_source_type(source)): the persisted
        // column wins; for pre-backfill rows (source_type still NULL) fall back
        // to the Java derivation so old rows are correct before AND after the
        // backfill.
        String persisted = rs.getString("source_type");
        SourceType sourceType = persisted != null
                ? SourceType.valueOf(persisted)
                : SourceType.derive(rs.getString("source"));
        return new TrackPoint(
                rs.getString("report_id"),
                instant(rs.getTimestamp("observed_at")),
                rs.getDouble("lat"),
                rs.getDouble("lon"),
                rs.getString("source"),
                sourceType);
    }

    private static Double nullableDouble(ResultSet rs, String col) throws SQLException {
        double v = rs.getDouble(col);
        return rs.wasNull() ? null : v;
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
