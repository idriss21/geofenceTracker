package geofence;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import geofence.store.AlertStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * End-to-end RBAC tests through the real Spring Security filter chain: login to
 * obtain a real HMAC JWT, then exercise every role rule and the ownership
 * (NOT_ALERT_OWNER) / supervisor-override paths.
 */
@SpringBootTest
@AutoConfigureMockMvc
class RbacSecurityTests {

    private static final ObjectMapper M = new ObjectMapper();

    @Autowired
    MockMvc mvc;

    @Autowired
    AlertStore alertStore;

    @BeforeEach
    void resetAlerts() {
        alertStore.reset();
    }

    private String login(String username, String password) throws Exception {
        String body = "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}";
        MvcResult r = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode root = M.readTree(r.getResponse().getContentAsString());
        return root.get("accessToken").asText();
    }

    // ---- authentication -------------------------------------------------

    @Test
    void noToken_isUnauthenticated() throws Exception {
        mvc.perform(get("/api/v1/stats"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void badCredentials_isUnauthenticated() throws Exception {
        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"op01\",\"password\":\"wrong\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void login_returnsBearerAndRole() throws Exception {
        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"op01\",\"password\":\"G8uy9Lg5oBlC4Gk3\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.user.role").value("OPERATOR"));
    }

    // ---- role gating ----------------------------------------------------

    @Test
    void ingest_canPostBatch_operatorCannot() throws Exception {
        String ingest = login("feed", "5gRswt3LrrxeRj0l");
        mvc.perform(post("/api/v1/reports/batch")
                        .contentType(MediaType.APPLICATION_NDJSON)
                        .header("Authorization", "Bearer " + ingest)
                        .content("{\"reportId\":\"r1\",\"assetId\":\"ASSET-001\",\"observedAt\":\"2025-01-01T00:00:00Z\",\"lat\":0,\"lon\":0}\n"))
                .andExpect(status().isOk());

        String op = login("op01", "G8uy9Lg5oBlC4Gk3");
        mvc.perform(post("/api/v1/reports/batch")
                        .contentType(MediaType.APPLICATION_NDJSON)
                        .header("Authorization", "Bearer " + op)
                        .content("{\"reportId\":\"r2\",\"assetId\":\"ASSET-001\",\"observedAt\":\"2025-01-01T00:00:01Z\",\"lat\":0,\"lon\":0}\n"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void wrongMediaType_is415() throws Exception {
        String ingest = login("feed", "5gRswt3LrrxeRj0l");
        mvc.perform(post("/api/v1/reports/batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + ingest)
                        .content("{}"))
                .andExpect(status().isUnsupportedMediaType());
    }

    @Test
    void stats_anyAuthenticatedRole() throws Exception {
        String ingest = login("feed", "5gRswt3LrrxeRj0l");
        mvc.perform(get("/api/v1/stats").header("Authorization", "Bearer " + ingest))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alerts.open").exists());
    }

    @Test
    void assets_requireOperator_notIngest() throws Exception {
        String ingest = login("feed", "5gRswt3LrrxeRj0l");
        mvc.perform(get("/api/v1/assets").header("Authorization", "Bearer " + ingest))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        String op = login("op01", "G8uy9Lg5oBlC4Gk3");
        mvc.perform(get("/api/v1/assets").header("Authorization", "Bearer " + op))
                .andExpect(status().isOk());
    }

    @Test
    void zones_requireOperatorOrSupervisor() throws Exception {
        String ingest = login("feed", "5gRswt3LrrxeRj0l");
        mvc.perform(get("/api/v1/zones").header("Authorization", "Bearer " + ingest))
                .andExpect(status().isForbidden());

        String sup = login("sup01", "8oC7ji2M0xWZhW6h");
        mvc.perform(get("/api/v1/zones").header("Authorization", "Bearer " + sup))
                .andExpect(status().isOk());
    }

    // ---- ownership (R4) -------------------------------------------------

    @Test
    void claim_then_otherOperatorGetsNotAlertOwner_then_supervisorOverride() throws Exception {
        String op1 = login("op01", "G8uy9Lg5oBlC4Gk3");
        String op2 = login("op02", "K9UFiuen8p92w08w");
        String sup = login("sup01", "8oC7ji2M0xWZhW6h");

        // op01 claims the seeded OPEN alert
        mvc.perform(post("/api/v1/alerts/A-1001/claim").header("Authorization", "Bearer " + op1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLAIMED"))
                .andExpect(jsonPath("$.claimedBy").value("op01"));

        // a second claim by op02 is rejected as already claimed
        mvc.perform(post("/api/v1/alerts/A-1001/claim").header("Authorization", "Bearer " + op2))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALERT_ALREADY_CLAIMED"));

        // op02 cannot release an alert owned by op01 -> NOT_ALERT_OWNER
        mvc.perform(post("/api/v1/alerts/A-1001/release").header("Authorization", "Bearer " + op2))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_ALERT_OWNER"));

        // supervisor releases an alert owned by op01 (override)
        mvc.perform(post("/api/v1/alerts/A-1001/release").header("Authorization", "Bearer " + sup))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPEN"));
    }

    @Test
    void resolve_requiresNote_andOwner() throws Exception {
        String op1 = login("op01", "G8uy9Lg5oBlC4Gk3");
        mvc.perform(post("/api/v1/alerts/A-1001/claim").header("Authorization", "Bearer " + op1))
                .andExpect(status().isOk());

        // missing note -> VALIDATION_FAILED
        mvc.perform(post("/api/v1/alerts/A-1001/resolve")
                        .header("Authorization", "Bearer " + op1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // owner resolves with a note
        mvc.perform(post("/api/v1/alerts/A-1001/resolve")
                        .header("Authorization", "Bearer " + op1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"false positive\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVED"))
                .andExpect(jsonPath("$.resolvedBy").value("op01"));
    }

    @Test
    void unknownAlert_is404() throws Exception {
        String op1 = login("op01", "G8uy9Lg5oBlC4Gk3");
        mvc.perform(get("/api/v1/alerts/DOES-NOT-EXIST").header("Authorization", "Bearer " + op1))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }
}
