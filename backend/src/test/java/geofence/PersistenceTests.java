package geofence;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import geofence.domain.SourceType;
import geofence.domain.TrackPoint;
import geofence.service.IngestCounter;
import geofence.store.AlertStore;
import geofence.store.AssetStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import static geofence.domain.SourceType.GROUND;
import static geofence.domain.SourceType.MOBILE;
import static geofence.domain.SourceType.SATELLITE;
import static geofence.domain.SourceType.UNKNOWN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end persistence tests against a real PostgreSQL 16 spun up by
 * Testcontainers, under the {@code persistence} profile (Flyway V1 + JDBC
 * stores). Verifies the database is the authority for the ingest rules:
 *
 * <ul>
 *   <li>R1 — {@code UNIQUE(report_id)}: a repeated {@code reportId} inserts no
 *       second row and is counted as a duplicate.</li>
 *   <li>R2 — conditional asset upsert: a late report never moves the current
 *       position.</li>
 *   <li>R3 — partial unique index: entry into a RESTRICTED zone opens one alert;
 *       a second open while one is active inserts nothing.</li>
 *   <li>audit append-only trigger — {@code UPDATE} on {@code alert_audit} is
 *       rejected.</li>
 *   <li>stats — counters are in-memory per instance (logged; not persisted).</li>
 * </ul>
 *
 * <p>Gated behind {@code PERSISTENCE_TESTS=true} so {@code ./gradlew test} stays
 * green on machines without Docker. Run with:
 * <pre>
 *   PERSISTENCE_TESTS=true ./gradlew test --tests geofence.PersistenceTests
 * </pre>
 * (requires a running Docker daemon).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("persistence")
@TestPropertySource(properties = "geofence.security.enabled=false")
@Testcontainers
@EnabledIfEnvironmentVariable(named = "PERSISTENCE_TESTS", matches = "true")
class PersistenceTests {

    private static final ObjectMapper M = new ObjectMapper();
    private static final String T0 = "2025-01-01T00:00:00Z";
    private static final String T1 = "2025-01-01T00:00:01Z";
    private static final String T2 = "2025-01-01T00:00:02Z";
    private static final String T3 = "2025-01-01T00:00:03Z";

    // Z-01: inside (38.3, 168.4), outside (38.3, 167.0) — same as IngestTests.
    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    AssetStore assetStore;
    @Autowired
    AlertStore alertStore;
    @Autowired
    IngestCounter counters;

    @BeforeEach
    void reset() {
        alertStore.reset();
        assetStore.reset();
        counters.reset();
    }

    private JsonNode postBatch(String ndjson) throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/reports/batch")
                        .contentType(MediaType.APPLICATION_NDJSON)
                        .content(ndjson))
                .andExpect(status().isOk())
                .andReturn();
        return M.readTree(r.getResponse().getContentAsString());
    }

    private String line(String reportId, String assetId, String observedAt, double lat, double lon) {
        return "{\"reportId\":\"" + reportId + "\",\"assetId\":\"" + assetId
                + "\",\"observedAt\":\"" + observedAt + "\",\"lat\":" + lat
                + ",\"lon\":" + lon + "}";
    }

    /** One report line that also carries a {@code source} (for CR-1 source-type tests). */
    private String line(String reportId, String assetId, String observedAt, double lat, double lon, String source) {
        return "{\"reportId\":\"" + reportId + "\",\"assetId\":\"" + assetId
                + "\",\"observedAt\":\"" + observedAt + "\",\"lat\":" + lat
                + ",\"lon\":" + lon + ",\"source\":\"" + source + "\"}";
    }

    private long tableCount(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }

    // ---- schema ----------------------------------------------------------

    @Test
    void flyway_migratedAllTables() {
        // V1 baseline + V2 create these tables.
        List<String> tables = jdbc.queryForList(
                "SELECT table_name FROM information_schema.tables "
                        + "WHERE table_schema = 'public' ORDER BY table_name",
                String.class);
        assertThat(tables).contains(
                "reports", "assets", "zones", "alerts", "alert_audit",
                "rejected_lines", "users");
    }

    // ---- users & zones persisted at start-up ----------------------------

    @Test
    void users_persistedAtStartupFromUsersSecret() {
        // UsersFileLoader ran at @PostConstruct and upserted the bundled
        // dev-users.json (USERS_FILE unset) into the `users` table.
        assertThat(tableCount("users")).isEqualTo(22);
        assertThat(jdbc.queryForObject(
                "SELECT role FROM users WHERE username = 'feed'", String.class))
                .isEqualTo("INGEST");
        // Passwords are stored as bcrypt hashes, never cleartext.
        String hash = jdbc.queryForObject(
                "SELECT password_hash FROM users WHERE username = 'feed'", String.class);
        assertThat(hash).startsWith("$2");
    }

    @Test
    void zones_persistedAtStartupFromZonesFile() {
        // ZonesLoader upserted every zone from zones.geojson into `zones`.
        assertThat(tableCount("zones")).isEqualTo(12);
        assertThat(jdbc.queryForObject(
                "SELECT class FROM zones WHERE zone_id = 'Z-01'", String.class))
                .isEqualTo("RESTRICTED");
        // Geometry is stored as GeoJSON text.
        String geom = jdbc.queryForObject(
                "SELECT geometry FROM zones WHERE zone_id = 'Z-01'", String.class);
        assertThat(geom).startsWith("{");
    }

    // ---- R1 --------------------------------------------------------------

    @Test
    void r1_duplicateReportId_insertsNoSecondRow() throws Exception {
        postBatch(line("dup-1", "ASSET-DUP", T1, 0, 0));
        JsonNode second = postBatch(line("dup-1", "ASSET-DUP", T2, 1, 1));

        assertThat(second.get("duplicates").asInt()).isEqualTo(1);
        assertThat(second.get("accepted").asInt()).isEqualTo(0);
        assertThat(tableCount("reports")).isEqualTo(1);
        // The duplicate did not move the current position (still the first report).
        assertThat(assetStore.current("ASSET-DUP").orElseThrow().lat()).isEqualTo(0.0);
        // Track holds exactly the one accepted report.
        assertThat(assetStore.track("ASSET-DUP")).hasSize(1);
    }

    // ---- R2 --------------------------------------------------------------

    @Test
    void r2_lateReportDoesNotMoveCurrentPosition() throws Exception {
        postBatch(line("late-1", "ASSET-LATE", T2, 2, 2));
        postBatch(line("late-2", "ASSET-LATE", T1, 9, 9)); // older, late

        assertThat(assetStore.current("ASSET-LATE").orElseThrow().observedAt().toString())
                .isEqualTo(T2);
        assertThat(assetStore.current("ASSET-LATE").orElseThrow().lat()).isEqualTo(2.0);
        // Both accepted reports are in the track, oldest first.
        assertThat(assetStore.track("ASSET-LATE")).hasSize(2);
        assertThat(assetStore.track("ASSET-LATE").get(0).observedAt().toString()).isEqualTo(T1);
    }

    // ---- R3 --------------------------------------------------------------

    @Test
    void r3_entryOpensAlert_andPartialIndexPreventsDuplicate() throws Exception {
        // outside Z-01 -> no alert
        postBatch(line("r3-1", "ASSET-R3", T1, 38.3, 167.0));
        assertThat(tableCount("alerts")).isEqualTo(0);
        // inside Z-01 -> one OPEN alert
        postBatch(line("r3-2", "ASSET-R3", T2, 38.3, 168.4));
        assertThat(tableCount("alerts")).isEqualTo(1);
        String alertId = jdbc.queryForObject(
                "SELECT alert_id FROM alerts WHERE asset_id = 'ASSET-R3'", String.class);
        // still inside (newer) -> the partial unique index blocks a second active alert
        postBatch(line("r3-3", "ASSET-R3", T3, 38.4, 168.5));
        assertThat(tableCount("alerts")).isEqualTo(1);
        // audit trail recorded the single OPENED entry
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM alert_audit WHERE alert_id = ?", Long.class, alertId))
                .isEqualTo(1);
    }

    // ---- batched statements ---------------------------------------------

    @Test
    void batchIngest_usesSingleMultiRowStatements() throws Exception {
        // One batch exercising the batched markSeen/setCurrent/open statements:
        // outside -> inside (opens one alert) -> still inside -> duplicate id.
        String body = line("bb-1", "ASSET-BB", T1, 38.3, 167.0) + "\n"
                + line("bb-2", "ASSET-BB", T2, 38.3, 168.4) + "\n"
                + line("bb-3", "ASSET-BB", T3, 38.4, 168.5) + "\n"
                + line("bb-1", "ASSET-BB", T1, 38.3, 167.0); // duplicate

        JsonNode res = postBatch(body);
        assertThat(res.get("accepted").asInt()).isEqualTo(3);
        assertThat(res.get("duplicates").asInt()).isEqualTo(1);

        assertThat(tableCount("reports")).isEqualTo(3);
        assertThat(tableCount("assets")).isEqualTo(1);
        assertThat(tableCount("alerts")).isEqualTo(1);
        assertThat(tableCount("alert_audit")).isEqualTo(1);
    }

    // ---- alert lifecycle + append-only audit ----------------------------

    @Test
    void alertLifecycle_persistsAndAuditIsAppendOnly() throws Exception {
        postBatch(line("lc-1", "ASSET-LC", T1, 38.3, 168.4)); // inside Z-01 -> alert
        String alertId = jdbc.queryForObject(
                "SELECT alert_id FROM alerts WHERE asset_id = 'ASSET-LC'", String.class);

        // claim (security disabled -> runs as "dev")
        mvc.perform(post("/api/v1/alerts/" + alertId + "/claim"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLAIMED"))
                .andExpect(jsonPath("$.claimedBy").value("dev"));

        // resolve
        mvc.perform(post("/api/v1/alerts/" + alertId + "/resolve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"false positive\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVED"));

        // status transitions persisted
        String status = jdbc.queryForObject(
                "SELECT status FROM alerts WHERE alert_id = ?", String.class, alertId);
        assertThat(status).isEqualTo("RESOLVED");
        // audit has OPENED + CLAIMED + RESOLVED
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM alert_audit WHERE alert_id = ?", Long.class, alertId))
                .isEqualTo(3);

        // the append-only trigger rejects UPDATE on alert_audit
        assertThatThrownBy(() -> jdbc.execute(
                "UPDATE alert_audit SET actor = 'tampered' WHERE alert_id = '"
                        + alertId + "'"))
                .isInstanceOf(DataAccessException.class);
    }

    // ---- stats -----------------------------------------------------------

    @Test
    void stats_reflectedInStatsEndpoint() throws Exception {
        postBatch(line("st-1", "ASSET-ST", T1, 0, 0)
                + "\n" + line("st-1", "ASSET-ST", T1, 0, 0) // duplicate reportId
                + "\n" + "{\"reportId\":\"st-bad\",\"assetId\":\"bad!\",\"observedAt\":\"x\",\"lat\":0,\"lon\":0}"); // rejected

        MvcResult r = mvc.perform(get("/api/v1/stats"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andReturn();
        JsonNode stats = M.readTree(r.getResponse().getContentAsString());
        assertThat(stats.get("received").asInt()).isEqualTo(3);
        assertThat(stats.get("accepted").asInt()).isEqualTo(1);
        assertThat(stats.get("duplicates").asInt()).isEqualTo(1);
        assertThat(stats.get("rejected").asInt()).isEqualTo(1);
        assertThat(stats.get("assets").asInt()).isEqualTo(1);
        // Counters are in-memory only (logged, not persisted): there is no
        // stats_counters row to verify.
    }

    // ---- CR-1: source_type (V2 migration + trigger + read fallback) --------

    @Test
    void cr1_sourceType_derivedByTriggerAndReadFallback() throws Exception {
        postBatch(
                line("src-1", "ASSET-SRC", T1, 0, 0, "SAT-IRIDIUM-1") + "\n"
                        + line("src-2", "ASSET-SRC", T2, 0, 0, "GND-RADAR-7") + "\n"
                        + line("src-3", "ASSET-SRC", T3, 0, 0, "MOB-APP-2") + "\n"
                        + line("src-4", "ASSET-SRC", T0, 0, 0)); // no source -> UNKNOWN

        // V2 added the column; the BEFORE INSERT trigger populated source_type
        // on every row from `source` (oldest first: T0, T1, T2, T3).
        assertThat(jdbc.queryForList(
                "SELECT source_type FROM reports WHERE asset_id = 'ASSET-SRC' "
                        + "ORDER BY observed_at, report_id",
                String.class))
                .containsExactly("UNKNOWN", "SATELLITE", "GROUND", "MOBILE");

        // The track read surfaces sourceType on every point (coalesce: column wins).
        List<TrackPoint> track = assetStore.track("ASSET-SRC");
        assertThat(track).hasSize(4);
        assertThat(track.get(0).sourceType()).isEqualTo(UNKNOWN);
        assertThat(track.get(1).sourceType()).isEqualTo(SATELLITE);
        assertThat(track.get(2).sourceType()).isEqualTo(GROUND);
        assertThat(track.get(3).sourceType()).isEqualTo(MOBILE);

        // Simulate a pre-backfill row whose source_type is still NULL: disable the
        // trigger, insert a row with an explicit NULL source_type, re-enable. The
        // read-side coalesce fallback must still derive the source type from
        // `source` so old rows are correct before AND after the backfill.
        jdbc.execute("ALTER TABLE reports DISABLE TRIGGER reports_before_insert_source_type");
        jdbc.update("INSERT INTO reports (report_id, asset_id, observed_at, lat, lon, source, source_type) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                "src-old", "ASSET-SRC", Timestamp.from(Instant.parse("2024-12-31T23:59:59Z")),
                1.0, 1.0, "SAT-LEGACY", null);
        jdbc.execute("ALTER TABLE reports ENABLE TRIGGER reports_before_insert_source_type");

        // The legacy row's source_type column is NULL in the database...
        assertThat(jdbc.queryForObject(
                "SELECT source_type FROM reports WHERE report_id = 'src-old'", String.class))
                .isNull();
        // ...but the read derives SATELLITE from its `source`.
        TrackPoint legacy = assetStore.track("ASSET-SRC").stream()
                .filter(p -> p.reportId().equals("src-old")).findFirst().orElseThrow();
        assertThat(legacy.sourceType()).isEqualTo(SATELLITE);
    }
}
