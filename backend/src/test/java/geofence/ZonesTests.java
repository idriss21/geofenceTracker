package geofence;

import com.fasterxml.jackson.databind.ObjectMapper;
import geofence.store.ZoneStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies the zone catalogue ({@code candidate-pack/zones.geojson}) is loaded
 * at start-up and served by {@code GET /api/v1/zones}.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ZonesTests {

    private static final ObjectMapper M = new ObjectMapper();

    @Autowired
    MockMvc mvc;

    @Autowired
    ZoneStore zoneStore;

    private String loginSupervisor() throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"sup01\",\"password\":\"8oC7ji2M0xWZhW6h\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return M.readTree(r.getResponse().getContentAsString()).get("accessToken").asText();
    }

    @Test
    void zonesAreLoadedAtStartup() {
        assertThat(zoneStore.featureCollection().get("type")).isEqualTo("FeatureCollection");
        assertThat((List<?>) zoneStore.featureCollection().get("features")).hasSize(12);
    }

    @Test
    void zonesEndpointServesLoadedFeatures() throws Exception {
        String token = loginSupervisor();
        mvc.perform(get("/api/v1/zones").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.type").value("FeatureCollection"))
                .andExpect(jsonPath("$.features.length()").value(12))
                .andExpect(jsonPath("$.features[0].properties.zoneId").value("Z-01"))
                .andExpect(jsonPath("$.features[11].properties.zoneId").value("Z-12"));
    }
}
