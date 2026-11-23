package geofence;

import geofence.store.AlertStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * With {@code geofence.security.enabled=false} the RBAC filter chain is
 * disabled: protected endpoints are reachable without a JWT and ownership-aware
 * actions run as a {@code dev} principal. For local dev only — never in
 * production. Runs in its own Spring context (distinct property) so it does not
 * affect the default enabled-context tests.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "geofence.security.enabled=false")
class SecurityDisabledTests {

    @Autowired
    MockMvc mvc;

    @Autowired
    AlertStore alertStore;

    @BeforeEach
    void resetAlerts() {
        alertStore.reset();
    }

    @Test
    void statsReachableWithoutToken() throws Exception {
        mvc.perform(get("/api/v1/stats"))
                .andExpect(status().isOk());
    }

    @Test
    void zonesReachableWithoutToken() throws Exception {
        mvc.perform(get("/api/v1/zones"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.features.length()").value(12));
    }

    @Test
    void claimRunsAsDevPrincipalWithoutToken() throws Exception {
        mvc.perform(post("/api/v1/alerts/A-1001/claim"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLAIMED"))
                .andExpect(jsonPath("$.claimedBy").value("dev"));
    }

    @Test
    void loginAcceptsWrongCredentialsWhenDisabled() throws Exception {
        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"op01\",\"password\":\"wrong\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.user.username").value("op01"))
                .andExpect(jsonPath("$.user.role").value("OPERATOR"));
    }

    @Test
    void loginAcceptsBlankBodyAsDevPrincipalWhenDisabled() throws Exception {
        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.username").value("dev"))
                .andExpect(jsonPath("$.user.role").value("SUPERVISOR"));
    }
}
