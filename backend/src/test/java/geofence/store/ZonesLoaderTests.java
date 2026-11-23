package geofence.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit tests for the start-up fail-fast contract of {@link ZonesLoader}.
 */
class ZonesLoaderTests {

    @Test
    void missingFile_throwsAndDoesNotPopulateStore() {
        ZoneStore store = new ZoneStore();
        ZoneIndex index = new ZoneIndex();
        ZonesLoader loader = new ZonesLoader(
                new ObjectMapper(), store, index, new NoOpZonesPersister(),
                new FileSystemResource("/does/not/exist/zones.geojson"));

        assertThatThrownBy(loader::load)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not exist");
        assertThat(store.size()).isZero();
        assertThat(store.featureCollection()).isEmpty();
    }

    @Test
    void loadsClasspathZones() {
        ZoneStore store = new ZoneStore();
        ZoneIndex index = new ZoneIndex();
        ZonesLoader loader = new ZonesLoader(
                new ObjectMapper(), store, index, new NoOpZonesPersister(),
                new ClassPathResource("zones.geojson"));

        loader.load();

        assertThat(store.featureCollection().get("type")).isEqualTo("FeatureCollection");
        assertThat((List<?>) store.featureCollection().get("features")).hasSize(12);
        assertThat(store.size()).isEqualTo(12);
        // Z-03 has a hole: a point inside the hole is NOT inside the zone.
        assertThat(index.contains("Z-03", 39.6, 173.2)).isFalse();
        // Z-03 outer, outside the hole, IS inside.
        assertThat(index.contains("Z-03", 39.2, 172.7)).isTrue();
        // Z-08 crosses the ±180° meridian: 179.5 is inside, 0 is outside.
        assertThat(index.contains("Z-08", 34.5, 179.5)).isTrue();
        assertThat(index.contains("Z-08", 34.5, 0.0)).isFalse();
        // Z-09 is ADVISORY: never reported as a restricted zone.
        assertThat(index.restrictedContaining(40.8, 169.9)).doesNotContain("Z-09");
    }
}
