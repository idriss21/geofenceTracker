package geofence.domain;

/**
 * The source type of a report, derived from its {@code source} field (CR-1,
 * version 1.1.0).
 *
 * <p>Derivation rules (case-sensitive prefix match, mirroring the SQL function
 * {@code geofence_source_type(source)} created by the V2 migration):
 * <ul>
 *   <li>{@code SAT*} → {@link #SATELLITE}</li>
 *   <li>{@code GND*} → {@link #GROUND}</li>
 *   <li>{@code MOB*} → {@link #MOBILE}</li>
 *   <li>anything else, or no {@code source} → {@link #UNKNOWN}</li>
 * </ul>
 *
 * <p>This is read-side metadata only: it never affects ingest behaviour, alert
 * rules or storage. On read, the persisted {@code source_type} column wins; this
 * derivation is the fallback for rows written before the backfill (whose
 * {@code source_type} is still {@code NULL}) — the Java equivalent of the SQL
 * {@code coalesce(source_type, geofence_source_type(source))}.
 */
public enum SourceType {
    SATELLITE,
    GROUND,
    MOBILE,
    UNKNOWN;

    /**
     * Derive the source type from a {@code source} string.
     *
     * @param source the report {@code source} (may be {@code null} or blank)
     * @return the derived source type, never {@code null}
     */
    public static SourceType derive(String source) {
        if (source == null) {
            return UNKNOWN;
        }
        if (source.startsWith("SAT")) {
            return SATELLITE;
        }
        if (source.startsWith("GND")) {
            return GROUND;
        }
        if (source.startsWith("MOB")) {
            return MOBILE;
        }
        return UNKNOWN;
    }
}
