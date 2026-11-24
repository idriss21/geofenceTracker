package geofence;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end tests for the asset read endpoints ({@code GET /api/v1/assets},
 * {@code GET /api/v1/assets/{id}}, {@code GET /api/v1/assets/{id}/track})
 * against the real ingest state. Reports are ingested as the INGEST user, then
 * the assets endpoints are queried as an OPERATOR — the same two-role flow the
 * console uses.
 *
 * <p>Covers: ordering by assetId, bbox filtering (normal box + a box crossing
 * the ±180° meridian), the {@code truncated} flag, malformed bbox / limit
 * validation (400), one-position 404, track oldest-first ordering (including a
 * late report), {@code from}/{@code to} range filtering, track limit
 * truncation, and an unknown-asset track returning an empty page.
 */
@SpringBootTest
@AutoConfigureMockMvc
class AssetTests {

    private static final ObjectMapper M = new ObjectMapper();
    private static final String T0 = "2025-01-01T00:00:00Z";
    private static final String T1 = "2025-01-01T00:00:01Z";
    private static final String T2 = "2025-01-01T00:00:02Z";
    private static final String T3 = "2025-01-01T00:00:03Z";

    @Autowired
    MockMvc mvc;
    @Autowired
    AlertStore alertStore;
    @Autowired
    AssetStore assetStore;

    @BeforeEach
    void resetStores() {
        alertStore.reset();
        assetStore.reset();
    }

    private String login(String username, String password) throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk()).andReturn();
        return M.readTree(r.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private void ingest(String token, String... lines) throws Exception {
        mvc.perform(post("/api/v1/reports/batch")
                        .contentType(MediaType.APPLICATION_NDJSON)
                        .header("Authorization", "Bearer " + token)
                        .content(String.join("\n", lines)))
                .andExpect(status().isOk());
    }

    /**
     * One report line: (reportId, assetId, observedAt, lat, lon).
     */
    private String line(String reportId, String assetId, String observedAt, double lat, double lon) {
        return "{\"reportId\":\"" + reportId + "\",\"assetId\":\"" + assetId
                + "\",\"observedAt\":\"" + observedAt + "\",\"lat\":" + lat + ",\"lon\":" + lon + "}";
    }

    /** One report line that also carries a {@code source} (for CR-1 source-type tests). */
    private String line(String reportId, String assetId, String observedAt, double lat, double lon, String source) {
        return "{\"reportId\":\"" + reportId + "\",\"assetId\":\"" + assetId
                + "\",\"observedAt\":\"" + observedAt + "\",\"lat\":" + lat + ",\"lon\":" + lon
                + ",\"source\":\"" + source + "\"}";
    }

    private JsonNode getJson(String token, String path) throws Exception {
        MvcResult r = mvc.perform(get(path).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        return M.readTree(r.getResponse().getContentAsString());
    }

    // ---- list -----------------------------------------------------------

    @Test
    void list_isOrderedByAssetId_andHasFields() throws Exception {
        String ingest = login("feed", "5gRswt3LrrxeRj0l");
        String op = login("op01", "G8uy9Lg5oBlC4Gk3");
        ingest(ingest,
                line("a1", "ASSET-CC", T0, 0, 0),
                line("a2", "ASSET-AA", T0, 1, 1),
                line("a3", "ASSET-BB", T0, 2, 2));

        JsonNode res = getJson(op, "/api/v1/assets");
        assertThat(res.get("truncated").asBoolean()).isFalse();
        JsonNode items = res.get("items");
        assertThat(items).hasSize(3);
        assertThat(items.get(0).get("assetId").asText()).isEqualTo("ASSET-AA");
        assertThat(items.get(1).get("assetId").asText()).isEqualTo("ASSET-BB");
        assertThat(items.get(2).get("assetId").asText()).isEqualTo("ASSET-CC");
        // item fields present
        assertThat(items.get(0).has("lat")).isTrue();
        assertThat(items.get(0).has("lon")).isTrue();
        assertThat(items.get(0).has("reportId")).isTrue();
        assertThat(items.get(0).has("observedAt")).isTrue();
        assertThat(items.get(0).get("lat").asDouble()).isEqualTo(1.0);
    }

    @Test
    void list_bboxFiltersPositions() throws Exception {
        String ingest = login("feed", "5gRswt3LrrxeRj0l");
        String op = login("op01", "G8uy9Lg5oBlC4Gk3");
        ingest(ingest,
                line("b1", "ASSET-IN", T0, 38.3, 168.4),
                line("b2", "ASSET-OUT", T0, 38.3, 167.0));

        // lon 167.0 is below minLon 168 -> excluded
        JsonNode res = getJson(op, "/api/v1/assets?bbox=168,38,169,39");
        JsonNode items = res.get("items");
        assertThat(items).hasSize(1);
        assertThat(items.get(0).get("assetId").asText()).isEqualTo("ASSET-IN");
    }

    @Test
    void list_bboxCrossesAntimeridian() throws Exception {
        String ingest = login("feed", "5gRswt3LrrxeRj0l");
        String op = login("op01", "G8uy9Lg5oBlC4Gk3");
        ingest(ingest,
                line("c1", "ASSET-EAST", T0, 34.5, 179.5),   // lon >= 170 -> in
                line("c2", "ASSET-WEST", T0, 34.5, -175.0),  // lon <= -170 -> in
                line("c3", "ASSET-MID", T0, 38.3, 168.4));   // lon between -> out

        // minLon=170 > maxLon=-170 -> wraps the antimeridian
        JsonNode res = getJson(op, "/api/v1/assets?bbox=170,34,-170,35");
        JsonNode items = res.get("items");
        assertThat(items).hasSize(2);
        assertThat(items.get(0).get("assetId").asText()).isEqualTo("ASSET-EAST");
        assertThat(items.get(1).get("assetId").asText()).isEqualTo("ASSET-WEST");
    }

    @Test
    void list_truncatedWhenOverLimit() throws Exception {
        String ingest = login("feed", "5gRswt3LrrxeRj0l");
        String op = login("op01", "G8uy9Lg5oBlC4Gk3");
        ingest(ingest,
                line("t1", "ASSET-AA", T0, 0, 0),
                line("t2", "ASSET-BB", T0, 0, 0),
                line("t3", "ASSET-CC", T0, 0, 0));

        JsonNode res = getJson(op, "/api/v1/assets?limit=2");
        assertThat(res.get("truncated").asBoolean()).isTrue();
        assertThat(res.get("items")).hasSize(2);
        assertThat(res.get("items").get(0).get("assetId").asText()).isEqualTo("ASSET-AA");
    }

    @Test
    void list_invalidBbox_is400() throws Exception {
        String op = login("op01", "G8uy9Lg5oBlC4Gk3");
        mvc.perform(get("/api/v1/assets?bbox=1,2,3").header("Authorization", "Bearer " + op))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(get("/api/v1/assets?bbox=a,b,c,d").header("Authorization", "Bearer " + op))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        // inverted latitude (minLat > maxLat)
        mvc.perform(get("/api/v1/assets?bbox=0,40,0,30").header("Authorization", "Bearer " + op))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void list_invalidLimit_is400() throws Exception {
        String op = login("op01", "G8uy9Lg5oBlC4Gk3");
        mvc.perform(get("/api/v1/assets?limit=0").header("Authorization", "Bearer " + op))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(get("/api/v1/assets?limit=5001").header("Authorization", "Bearer " + op))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(get("/api/v1/assets?limit=abc").header("Authorization", "Bearer " + op))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    // ---- one ------------------------------------------------------------

    @Test
    void one_returnsPosition_or404() throws Exception {
        String ingest = login("feed", "5gRswt3LrrxeRj0l");
        String op = login("op01", "G8uy9Lg5oBlC4Gk3");
        ingest(ingest, line("o1", "ASSET-ONE", T1, 38.3, 168.4));

        mvc.perform(get("/api/v1/assets/ASSET-ONE").header("Authorization", "Bearer " + op))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assetId").value("ASSET-ONE"))
                .andExpect(jsonPath("$.lat").value(38.3))
                .andExpect(jsonPath("$.lon").value(168.4))
                .andExpect(jsonPath("$.reportId").value("o1"));

        mvc.perform(get("/api/v1/assets/NOPE-NOPE").header("Authorization", "Bearer " + op))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ---- track ----------------------------------------------------------

    @Test
    void track_oldestFirst_withFromToAndLimit() throws Exception {
        String ingest = login("feed", "5gRswt3LrrxeRj0l");
        String op = login("op01", "G8uy9Lg5oBlC4Gk3");
        // ingest out of observedAt order: T2, then a late T1, then T3 (newest),
        // then a late T0 -> current position stays at T3 (R2), track gets all four.
        ingest(ingest,
                line("tr1", "ASSET-TRK", T2, 0, 0),
                line("tr2", "ASSET-TRK", T1, 0, 0),
                line("tr3", "ASSET-TRK", T3, 0, 0),
                line("tr4", "ASSET-TRK", T0, 0, 0));

        JsonNode res = getJson(op, "/api/v1/assets/ASSET-TRK/track");
        assertThat(res.get("truncated").asBoolean()).isFalse();
        JsonNode items = res.get("items");
        assertThat(items).hasSize(4);
        // oldest first by observedAt
        assertThat(items.get(0).get("observedAt").asText()).isEqualTo(T0);
        assertThat(items.get(1).get("observedAt").asText()).isEqualTo(T1);
        assertThat(items.get(2).get("observedAt").asText()).isEqualTo(T2);
        assertThat(items.get(3).get("observedAt").asText()).isEqualTo(T3);
        // current position is the newest (R2), not the last-ingested late report
        assertThat(assetStore.current("ASSET-TRK").orElseThrow().observedAt().toString())
                .isEqualTo(T3);

        // from=T2 -> T2 and T3 only
        JsonNode fromRes = getJson(op, "/api/v1/assets/ASSET-TRK/track?from=" + T2);
        assertThat(fromRes.get("items")).hasSize(2);
        assertThat(fromRes.get("items").get(0).get("observedAt").asText()).isEqualTo(T2);

        // to=T1 -> T0 and T1 only
        JsonNode toRes = getJson(op, "/api/v1/assets/ASSET-TRK/track?to=" + T1);
        assertThat(toRes.get("items")).hasSize(2);
        assertThat(toRes.get("items").get(1).get("observedAt").asText()).isEqualTo(T1);

        // limit=2 -> truncated, two oldest
        JsonNode limRes = getJson(op, "/api/v1/assets/ASSET-TRK/track?limit=2");
        assertThat(limRes.get("truncated").asBoolean()).isTrue();
        assertThat(limRes.get("items")).hasSize(2);
        assertThat(limRes.get("items").get(0).get("observedAt").asText()).isEqualTo(T0);
    }

    @Test
    void track_unknownAsset_returnsEmptyPage() throws Exception {
        String op = login("op01", "G8uy9Lg5oBlC4Gk3");
        mvc.perform(get("/api/v1/assets/NOPE-NOPE/track").header("Authorization", "Bearer " + op))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.items.length()").value(0))
                .andExpect(jsonPath("$.truncated").value(false));
    }

    @Test
    void track_invalidLimit_is400() throws Exception {
        String op = login("op01", "G8uy9Lg5oBlC4Gk3");
        mvc.perform(get("/api/v1/assets/ASSET-TRK/track?limit=0").header("Authorization", "Bearer " + op))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    // ---- track: sourceType (CR-1, 1.1.0) ---------------------------------

    @Test
    void track_carriesSourceType_derivedFromSource() throws Exception {
        String ingest = login("feed", "5gRswt3LrrxeRj0l");
        String op = login("op01", "G8uy9Lg5oBlC4Gk3");
        ingest(ingest,
                line("st1", "ASSET-ST", T0, 0, 0, "SAT-IRIDIUM-1"),
                line("st2", "ASSET-ST", T1, 0, 0, "GND-RADAR-7"),
                line("st3", "ASSET-ST", T2, 0, 0, "MOB-APP-2"),
                line("st4", "ASSET-ST", T3, 0, 0, "WIDGET"),
                line("st5", "ASSET-ST", T0, 0, 0)); // no source -> UNKNOWN

        JsonNode items = getJson(op, "/api/v1/assets/ASSET-ST/track").get("items");
        assertThat(items).hasSize(5);
        // oldest first by observedAt (T0 ties ordered s1 before s5 by stable sort)
        assertThat(items.get(0).get("sourceType").asText()).isEqualTo("SATELLITE");
        assertThat(items.get(1).get("sourceType").asText()).isEqualTo("UNKNOWN");   // no source
        assertThat(items.get(2).get("sourceType").asText()).isEqualTo("GROUND");
        assertThat(items.get(3).get("sourceType").asText()).isEqualTo("MOBILE");
        assertThat(items.get(4).get("sourceType").asText()).isEqualTo("UNKNOWN");    // WIDGET

        // the current position (newest observedAt = T3 = WIDGET) also carries sourceType
        JsonNode one = getJson(op, "/api/v1/assets/ASSET-ST");
        assertThat(one.get("sourceType").asText()).isEqualTo("UNKNOWN");
    }

    @Test
    void track_sourceTypeFilter_returnsOnlyMatching() throws Exception {
        String ingest = login("feed", "5gRswt3LrrxeRj0l");
        String op = login("op01", "G8uy9Lg5oBlC4Gk3");
        ingest(ingest,
                line("fl1", "ASSET-FLT", T0, 0, 0, "SAT-1"),
                line("fl2", "ASSET-FLT", T1, 0, 0, "SAT-2"),
                line("fl3", "ASSET-FLT", T2, 0, 0, "GND-1"),
                line("fl4", "ASSET-FLT", T3, 0, 0, "MOB-1"));

        JsonNode sat = getJson(op, "/api/v1/assets/ASSET-FLT/track?sourceType=SATELLITE").get("items");
        assertThat(sat).hasSize(2);
        assertThat(sat.get(0).get("sourceType").asText()).isEqualTo("SATELLITE");
        assertThat(sat.get(1).get("sourceType").asText()).isEqualTo("SATELLITE");

        JsonNode gnd = getJson(op, "/api/v1/assets/ASSET-FLT/track?sourceType=GROUND").get("items");
        assertThat(gnd).hasSize(1);
        assertThat(gnd.get(0).get("sourceType").asText()).isEqualTo("GROUND");

        JsonNode mob = getJson(op, "/api/v1/assets/ASSET-FLT/track?sourceType=MOBILE").get("items");
        assertThat(mob).hasSize(1);
        assertThat(mob.get(0).get("sourceType").asText()).isEqualTo("MOBILE");

        // none of fl1..fl4 are UNKNOWN
        JsonNode unk = getJson(op, "/api/v1/assets/ASSET-FLT/track?sourceType=UNKNOWN").get("items");
        assertThat(unk).hasSize(0);
    }

    @Test
    void track_invalidSourceType_is400() throws Exception {
        String op = login("op01", "G8uy9Lg5oBlC4Gk3");
        mvc.perform(get("/api/v1/assets/ASSET-TRK/track?sourceType=BLIMP")
                        .header("Authorization", "Bearer " + op))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        // enum names are upper-case; a lower-case value is rejected too
        mvc.perform(get("/api/v1/assets/ASSET-TRK/track?sourceType=satellite")
                        .header("Authorization", "Bearer " + op))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
}
