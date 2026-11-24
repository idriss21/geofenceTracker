package geofence;

import geofence.domain.SourceType;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for {@link SourceType#derive(String)} — the CR-1 derivation rules
 * (SAT*→SATELLITE, GND*→GROUND, MOB*→MOBILE, else/no-source→UNKNOWN) and the
 * contract that it is the Java mirror of the SQL {@code geofence_source_type}
 * function created by the V2 migration.
 */
class SourceTypeTest {

    @Test
    void satellitePrefix() {
        assertThat(SourceType.derive("SAT-IRIDIUM-1")).isEqualTo(SourceType.SATELLITE);
        assertThat(SourceType.derive("SAT")).isEqualTo(SourceType.SATELLITE);
        assertThat(SourceType.derive("SATELLITE")).isEqualTo(SourceType.SATELLITE);
    }

    @Test
    void groundPrefix() {
        assertThat(SourceType.derive("GND-RADAR-7")).isEqualTo(SourceType.GROUND);
        assertThat(SourceType.derive("GND")).isEqualTo(SourceType.GROUND);
    }

    @Test
    void mobilePrefix() {
        assertThat(SourceType.derive("MOB-APP-2")).isEqualTo(SourceType.MOBILE);
        assertThat(SourceType.derive("MOBILE-PHONE")).isEqualTo(SourceType.MOBILE);
    }

    @Test
    void unknownWhenNoPrefixMatch() {
        assertThat(SourceType.derive("WIDGET")).isEqualTo(SourceType.UNKNOWN);
        assertThat(SourceType.derive("sat-1")).isEqualTo(SourceType.UNKNOWN); // case-sensitive
        assertThat(SourceType.derive("")).isEqualTo(SourceType.UNKNOWN);
    }

    @Test
    void unknownWhenSourceNull() {
        assertThat(SourceType.derive(null)).isEqualTo(SourceType.UNKNOWN);
    }

    @Test
    void everyValueIsOneOfTheFour() {
        for (SourceType st : SourceType.values()) {
            assertThat(st.name()).isIn("SATELLITE", "GROUND", "MOBILE", "UNKNOWN");
        }
    }
}
