package geofence;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import geofence.domain.Alert;
import geofence.domain.AlertStatus;
import geofence.domain.Role;
import geofence.service.AlertService;
import geofence.store.AlertStore;
import geofence.store.AssetStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end ingest business-rule tests through {@code POST /api/v1/reports/batch}
 * against the real zone catalogue: R1 (exactly-once), R2 (event-time order),
 * R3 + the alert rule (entry into a RESTRICTED zone; holes, MultiPolygon, the
 * ±180° antimeridian, ADVISORY never-alerts, no duplicate while active, a new
 * alert after resolve) and R6 (bad input isolated and counted).
 *
 * <p>Runs in the default (security-enabled) context: batches are posted as the
 * INGEST user. Alert assertions read the injected stores directly so no second
 * role is needed.
 */
@SpringBootTest
@AutoConfigureMockMvc
class IngestTests {

    private static final ObjectMapper M = new ObjectMapper();
    private static final String T0 = "2025-01-01T00:00:00Z";
    private static final String T1 = "2025-01-01T00:00:01Z";
    private static final String T2 = "2025-01-01T00:00:02Z";
    private static final String T3 = "2025-01-01T00:00:03Z";

    // Zone reference points (lat, lon):
    // Z-01  inside (38.3, 168.4)  outside (38.3, 167.0)
    // Z-03  hole (39.6, 173.2)    outer-not-hole (39.2, 172.7)
    // Z-06  part2 (33.5, 168.1)
    // Z-08  inside (34.5, 179.5)  outside (34.5, 0.0)
    // Z-09  advisory (40.8, 169.9)

    @Autowired
    MockMvc mvc;
    @Autowired
    AlertStore alertStore;
    @Autowired
    AssetStore assetStore;
    @Autowired
    AlertService alertService;

    @BeforeEach
    void resetStores() {
        alertStore.reset();
        assetStore.reset();
    }

    private String loginIngest() throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"feed\",\"password\":\"5gRswt3LrrxeRj0l\"}"))
                .andExpect(status().isOk()).andReturn();
        return M.readTree(r.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private JsonNode postBatch(String token, String ndjson) throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/reports/batch")
                        .contentType(MediaType.APPLICATION_NDJSON)
                        .header("Authorization", "Bearer " + token)
                        .content(ndjson))
                .andExpect(status().isOk()).andReturn();
        return M.readTree(r.getResponse().getContentAsString());
    }

    /** One report line. Arguments are (reportId, assetId, observedAt, lat, lon). */
    private String line(String reportId, String assetId, String observedAt, double lat, double lon) {
        return "{\"reportId\":\"" + reportId + "\",\"assetId\":\"" + assetId
                + "\",\"observedAt\":\"" + observedAt + "\",\"lat\":" + lat + ",\"lon\":" + lon + "}";
    }

    private List<Alert> alertsFor(String assetId) {
        return alertStore.all().stream().filter(a -> a.assetId().equals(assetId)).toList();
    }

    // ---- R6: bad input is isolated --------------------------------------

    @Test
    void r6_badInputIsolatedAndCounted() throws Exception {
        String token = loginIngest();
        String body = String.join("\n",
                line("g1", "ASSET-G", T0, 0, 0),                 // 1 good
                "{bad json",                                      // 2 malformed
                "{\"reportId\":\"g2\",\"assetId\":\"ASSET-G\",\"observedAt\":\"" + T0 + "\",\"lat\":0}", // 3 missing lon
                "{\"reportId\":\"g3\",\"assetId\":\"ASSET-G\",\"observedAt\":\"" + T0 + "\",\"lat\":999,\"lon\":0}", // 4 invalid coord
                "{\"reportId\":\"g4\",\"assetId\":\"ASSET-G\",\"observedAt\":\"not-a-time\",\"lat\":0,\"lon\":0}",   // 5 invalid timestamp
                "{\"reportId\":\"g5\",\"assetId\":\"bad-id!\",\"observedAt\":\"" + T0 + "\",\"lat\":0,\"lon\":0}");   // 6 invalid field
        JsonNode res = postBatch(token, body);
        assertThat(res.get("received").asInt()).isEqualTo(6);
        assertThat(res.get("accepted").asInt()).isEqualTo(1);
        assertThat(res.get("rejected").asInt()).isEqualTo(5);
        assertThat(res.get("duplicates").asInt()).isZero();
        JsonNode rej = res.get("rejections");
        assertThat(rej.get(0).get("line").asInt()).isEqualTo(2);
        assertThat(rej.get(0).get("code").asText()).isEqualTo("MALFORMED_JSON");
        assertThat(rej.get(1).get("code").asText()).isEqualTo("MISSING_FIELD");
        assertThat(rej.get(2).get("code").asText()).isEqualTo("INVALID_COORDINATE");
        assertThat(rej.get(3).get("code").asText()).isEqualTo("INVALID_TIMESTAMP");
        assertThat(rej.get(4).get("code").asText()).isEqualTo("INVALID_FIELD");
        // the good line produced a track point and a current position
        assertThat(assetStore.track("ASSET-G")).hasSize(1);
        assertThat(assetStore.current("ASSET-G")).isPresent();
    }

    // ---- R1: exactly-once effect ---------------------------------------

    @Test
    void r1_duplicateReportIdChangesNothing() throws Exception {
        String token = loginIngest();
        String l = line("dup1", "ASSET-DUP", T1, 38.3, 168.4); // inside Z-01
        JsonNode res = postBatch(token, l + "\n" + l);          // delivered twice
        assertThat(res.get("received").asInt()).isEqualTo(2);
        assertThat(res.get("accepted").asInt()).isEqualTo(1);
        assertThat(res.get("duplicates").asInt()).isEqualTo(1);
        // one track point, one alert — the duplicate added neither
        assertThat(assetStore.track("ASSET-DUP")).hasSize(1);
        List<Alert> alerts = alertsFor("ASSET-DUP");
        assertThat(alerts).hasSize(1);
        assertThat(alerts.get(0).zoneId()).isEqualTo("Z-01");
        assertThat(alerts.get(0).status()).isEqualTo(AlertStatus.OPEN);
    }

    // ---- R2: event-time order ------------------------------------------

    @Test
    void r2_lateReportGoesToTrackOnly() throws Exception {
        String token = loginIngest();
        // newer inside -> opens alert, becomes current
        postBatch(token, line("rN", "ASSET-R2", T2, 38.3, 168.4));
        // older outside -> late, track only, must not move position or alert
        JsonNode res = postBatch(token, line("rL", "ASSET-R2", T1, 38.3, 167.0));
        assertThat(res.get("accepted").asInt()).isEqualTo(1);
        assertThat(assetStore.track("ASSET-R2")).hasSize(2);
        assertThat(alertsFor("ASSET-R2")).hasSize(1);
        assertThat(assetStore.current("ASSET-R2").orElseThrow().observedAt().toString())
                .isEqualTo(T2);

        // Scenario B: newer outside (no alert), older inside -> late, no alert.
        postBatch(token, line("rN2", "ASSET-R2B", T2, 38.3, 167.0));
        postBatch(token, line("rL2", "ASSET-R2B", T1, 38.3, 168.4));
        assertThat(alertsFor("ASSET-R2B")).isEmpty();
        assertThat(assetStore.current("ASSET-R2B").orElseThrow().lon()).isEqualTo(167.0);
    }

    // ---- R3 + alert rule -----------------------------------------------

    @Test
    void r3_entryFromOutsideOpensAlert() throws Exception {
        String token = loginIngest();
        postBatch(token, line("e1", "ASSET-E", T1, 38.3, 167.0)); // outside Z-01
        assertThat(alertsFor("ASSET-E")).isEmpty();
        postBatch(token, line("e2", "ASSET-E", T2, 38.3, 168.4)); // inside Z-01
        List<Alert> alerts = alertsFor("ASSET-E");
        assertThat(alerts).hasSize(1);
        assertThat(alerts.get(0).zoneId()).isEqualTo("Z-01");
        assertThat(alerts.get(0).status()).isEqualTo(AlertStatus.OPEN);
        assertThat(alerts.get(0).triggerReportId()).isEqualTo("e2");
    }

    @Test
    void r3_advisoryZoneNeverAlerts() throws Exception {
        String token = loginIngest();
        // (40.8, 169.9) is inside Z-09 which is ADVISORY -> never alerts.
        postBatch(token, line("a1", "ASSET-A", T1, 40.8, 169.9));
        assertThat(alertsFor("ASSET-A")).isEmpty();
    }

    @Test
    void r3_pointInHoleIsNotInside() throws Exception {
        String token = loginIngest();
        // inside the hole of Z-03 -> not inside the zone -> no alert
        postBatch(token, line("h1", "ASSET-H1", T1, 39.6, 173.2));
        assertThat(alertsFor("ASSET-H1")).isEmpty();
        // inside Z-03 outer ring but outside the hole -> alert
        postBatch(token, line("h2", "ASSET-H2", T1, 39.2, 172.7));
        List<Alert> alerts = alertsFor("ASSET-H2");
        assertThat(alerts).hasSize(1);
        assertThat(alerts.get(0).zoneId()).isEqualTo("Z-03");
    }

    @Test
    void r3_multipolygonAndAntimeridian() throws Exception {
        String token = loginIngest();
        // Z-06 is a MultiPolygon; (33.5, 168.1) is inside its second part.
        postBatch(token, line("m1", "ASSET-MP", T1, 33.5, 168.1));
        assertThat(alertsFor("ASSET-MP")).hasSize(1);
        assertThat(alertsFor("ASSET-MP").get(0).zoneId()).isEqualTo("Z-06");

        // Z-08 crosses the ±180° meridian; 179.5 is inside, 0 is outside.
        postBatch(token, line("am1", "ASSET-AM", T1, 34.5, 179.5));
        assertThat(alertsFor("ASSET-AM")).hasSize(1);
        assertThat(alertsFor("ASSET-AM").get(0).zoneId()).isEqualTo("Z-08");

        postBatch(token, line("am2", "ASSET-AM-OUT", T1, 34.5, 0.0));
        assertThat(alertsFor("ASSET-AM-OUT")).isEmpty();
    }

    @Test
    void r3_reentryWhileActiveDoesNotDuplicate() throws Exception {
        String token = loginIngest();
        postBatch(token, line("re1", "ASSET-RE", T1, 38.3, 167.0)); // outside
        postBatch(token, line("re2", "ASSET-RE", T2, 38.3, 168.4)); // inside -> alert
        postBatch(token, line("re3", "ASSET-RE", T3, 38.4, 168.5)); // still inside -> no new alert
        List<Alert> alerts = alertsFor("ASSET-RE");
        assertThat(alerts).hasSize(1);
        assertThat(alerts.get(0).zoneId()).isEqualTo("Z-01");
    }

    @Test
    void r3_afterResolveNextEntryOpensNewAlert() throws Exception {
        String token = loginIngest();
        // inside -> alert1
        postBatch(token, line("rs1", "ASSET-RS", T1, 38.3, 168.4));
        List<Alert> alerts = alertsFor("ASSET-RS");
        assertThat(alerts).hasSize(1);
        Alert first = alerts.get(0);
        // an operator claims and resolves it (ownership path)
        alertService.claim(first.alertId(), "op01");
        alertService.resolve(first.alertId(), "op01", Role.OPERATOR, "false positive");
        // leave the zone, then re-enter -> a new alert
        postBatch(token, line("rs2", "ASSET-RS", T2, 38.3, 167.0)); // outside (newer)
        postBatch(token, line("rs3", "ASSET-RS", T3, 38.4, 168.5)); // inside (newer) -> alert2
        List<Alert> after = alertsFor("ASSET-RS");
        assertThat(after).hasSize(2);
        assertThat(after).filteredOn(a -> a.status() == AlertStatus.RESOLVED).hasSize(1);
        assertThat(after).filteredOn(a -> a.status() == AlertStatus.OPEN).hasSize(1);
    }

    // ---- batching --------------------------------------------------------

    @Test
    void largeBatch_batchingIsCorrect() throws Exception {
        String token = loginIngest();
        StringBuilder sb = new StringBuilder();
        // 5 assets × 10 reports = 50 accepted reports.
        for (int a = 0; a < 5; a++) {
            String asset = "ASSET-B" + a;
            for (int i = 0; i < 10; i++) {
                sb.append(line("b" + a + "-" + i, asset,
                        "2025-01-01T00:00:" + String.format("%02d", i) + "Z", 0, 0))
                        .append('\n');
            }
        }
        // one duplicate reportId + one rejected line.
        sb.append(line("b0-0", "ASSET-B0", "2025-01-01T00:00:00Z", 0, 0)).append('\n');
        sb.append("{\"reportId\":\"bad\",\"assetId\":\"x!\",\"observedAt\":\"2025-01-01T00:00:00Z\",\"lat\":0,\"lon\":0}")
                .append('\n');

        JsonNode res = postBatch(token, sb.toString());
        assertThat(res.get("received").asInt()).isEqualTo(52);
        assertThat(res.get("accepted").asInt()).isEqualTo(50);
        assertThat(res.get("duplicates").asInt()).isEqualTo(1);
        assertThat(res.get("rejected").asInt()).isEqualTo(1);

        for (int a = 0; a < 5; a++) {
            String asset = "ASSET-B" + a;
            assertThat(assetStore.track(asset)).hasSize(10);
            assertThat(assetStore.current(asset).orElseThrow().observedAt().toString())
                    .isEqualTo("2025-01-01T00:00:09Z");
        }
    }

    // ---- limits --------------------------------------------------------

    @Test
    void tooManyLines_isPayloadTooLarge() throws Exception {
        String token = loginIngest();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 1001; i++) {
            sb.append(line("x" + i, "ASSET-X", T0, 0, 0)).append('\n');
        }
        mvc.perform(post("/api/v1/reports/batch")
                        .contentType(MediaType.APPLICATION_NDJSON)
                        .header("Authorization", "Bearer " + token)
                        .content(sb.toString()))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
    }
}
